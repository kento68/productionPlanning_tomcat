package service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.naming.InitialContext;
import javax.sql.DataSource;
import util.Database;
import util.Inputs;
import util.MasterConfig;
import util.FactoryConfig;

/**
 * ==================================================
 * ① 電子日報の実績取り込み
 * 対象は樹脂成形日報とｺﾞﾑ成形日報のみ。組立・仕上検査は参照しない。
 * 元日報DBは専用の読み取り専用JNDI接続 + products直接参照を使用する。
 * 元DBに更新SQLを実行せず、実績番号+明細区分で冪等に同期する。
 * 手配番号のみを完全一致で照合する。空欄や複数候補は自動接続しない。
 * ==================================================
 */
public final class DailyReportSyncService {
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final int PAGE_SIZE = 1000;
    // ==================================================
    // ② 連携元を2種類に固定（設定ﾐｽでも組立・仕上を取り込まない）
    // ==================================================
    private static final Map<String,String> SUPPORTED_SOURCES = Map.of(
            "jdbc/dailyReportResin", "RESIN_DAILY",
            "jdbc/dailyReportRubber", "RUBBER_DAILY");
    private static final String ALLOWED_ACTUALS = "('RESIN_DAILY','RUBBER_DAILY')";

    public static boolean isSupportedSystem(String system) {
        return SUPPORTED_SOURCES.containsValue(system);
    }

    public record Actual(String system, String id, String line, LocalDate date, String machine, String order,
                         String part, BigDecimal good, BigDecimal defect, BigDecimal hours, Timestamp updated) { }
    public record Result(int received, int linked, int unmatched) { }

    public static boolean enabled() {
        if ("yamaguchi".equals(FactoryConfig.code())) return false;
        return "true".equalsIgnoreCase(MasterConfig.value("PP_ACTUAL_SYNC_ENABLED", "false"));
    }

    public static List<String> sources() {
        String raw = MasterConfig.value("PP_ACTUAL_SOURCES", "");
        if (raw.isBlank()) return List.of();
        if ("yamaguchi".equals(FactoryConfig.code()))
            throw new IllegalArgumentException("山口工場の電子日報連携は未実装です。");
        List<String> sources = Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (sources.size() > 2) throw new IllegalArgumentException("樹脂・ｺﾞﾑ成形日報の2接続先のみ指定できます。");
        for (String name : sources)
            if (!SUPPORTED_SOURCES.containsKey(name))
                throw new IllegalArgumentException("連携対象は樹脂・ｺﾞﾑ成形日報のみです: " + name);
        String allowed = switch (FactoryConfig.code()) {
            case "shiga" -> "jdbc/dailyReportResin";
            case "shiga_rubber" -> "jdbc/dailyReportRubber";
            default -> null;
        };
        if (allowed != null && sources.stream().anyMatch(name -> !allowed.equals(name)))
            throw new IllegalArgumentException("工場・区分と電子日報の接続先が一致しません。PP_ACTUAL_SOURCES を確認してください。");
        return sources;
    }

    public Result synchronize() throws Exception {
        if (!RUNNING.compareAndSet(false, true))
            throw new IllegalArgumentException("現在、別の電子日報同期が動作しています。");
        long runId = 0;
        try {
            var sourceNames = sources();
            if (sourceNames.isEmpty())
                throw new IllegalArgumentException("電子日報の接続先が未設定です。PP_ACTUAL_SOURCES を設定してください。");
            runId = Database.transaction(c -> {
                try (var p = c.prepareStatement("INSERT INTO actual_sync_runs(status) VALUES('RUNNING')", Statement.RETURN_GENERATED_KEYS)) {
                    p.executeUpdate(); try (var keys = p.getGeneratedKeys()) { keys.next(); return keys.getLong(1); }
                }
            });
            final long successRunId=runId;
            // 全件の読取・更新・削除差分・再照合を一括確定。途中失敗時は旧実績を維持する。
            Result result = Database.transaction(c -> {
                int received = 0;
                for (String resource : sourceNames) {
                    DataSource ds = (DataSource) new InitialContext().lookup("java:comp/env/" + resource);
                    try (Connection report = ds.getConnection()) {
                        report.setReadOnly(true);
                        report.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                        report.setAutoCommit(false);
                        try {
                            received += syncProducts(report, c, SUPPORTED_SOURCES.get(resource));
                            report.commit();
                        } catch (Exception ex) {
                            report.rollback();
                            throw ex;
                        }
                    }
                }
                int linked = autoLink(c);
                int unmatched;
                try (var p = c.prepareStatement("SELECT COUNT(*) FROM production_actuals a LEFT JOIN production_actual_links l ON l.actual_id=a.id WHERE l.plan_id IS NULL AND a.source_system IN " + ALLOWED_ACTUALS); var rs = p.executeQuery()) {
                    rs.next(); unmatched = rs.getInt(1);
                }
                try (var p = c.prepareStatement("UPDATE actual_sync_runs SET status='SUCCESS',finished_at=NOW(),imported_count=?,linked_count=?,unmatched_count=? WHERE id=?")) {
                    p.setInt(1,received);p.setInt(2,linked);p.setInt(3,unmatched);p.setLong(4,successRunId);p.executeUpdate();
                }
                return new Result(received,linked,unmatched);
            });
            return result;
        } catch (Exception ex) {
            if (runId > 0) {
                final long failed = runId;
                try { Database.transaction(c -> {
                    try (var p = c.prepareStatement("UPDATE actual_sync_runs SET status='FAILED',finished_at=NOW(),message=? WHERE id=?")) {
                        p.setString(1, Objects.toString(ex.getMessage(), "sync failed").substring(0, Math.min(250, Objects.toString(ex.getMessage(), "sync failed").length())));
                        p.setLong(2, failed);p.executeUpdate();
                    }
                    return null;
                }); } catch (Exception ignored) { }
            }
            throw ex;
        } finally { RUNNING.set(false); }
    }

    /** 元DB名も検証し、JNDI名だけが正しい誤接続を防ぐ。 */
    public static String expectedReportSchema(String system) {
        return switch (system) {
            case "RESIN_DAILY" -> "dailymoldingwork";
            case "RUBBER_DAILY" -> "dailymoldingworkg";
            default -> throw new IllegalArgumentException("未対応の日報区分です。");
        };
    }

    public static String productsQuery(String system) {
        expectedReportSchema(system);
        String columns = "id,workperformancedate,machinecode,arrangementnumber,partnumber," +
                "numbernodefectiveproducts,totalnumberdefects,machinetime,workmantime";
        if ("RESIN_DAILY".equals(system)) columns +=
                ",arrangementnumber_R,partnumber_R,numbernodefectiveproducts_R,totalnumberdefects_R";
        return "SELECT " + columns + " FROM products WHERE id>? ORDER BY id LIMIT ?";
    }

    private record SourceKey(String id, String line) { }
    private static int syncProducts(Connection report, Connection target, String system) throws SQLException {
        try (Statement check = report.createStatement(); ResultSet rs = check.executeQuery("SELECT DATABASE()")) {
            if (!rs.next() || !expectedReportSchema(system).equalsIgnoreCase(rs.getString(1)))
                throw new SQLException("電子日報DBの接続先が工場・区分と一致しません。");
        }
        // 既存のS/R明細のうち今回取得できなかったものだけを削除候補にする。
        Map<SourceKey,Long> stale = new HashMap<>();
        try (var q = target.prepareStatement("SELECT id,source_record_id,source_line FROM production_actuals WHERE source_system=?")) {
            q.setString(1,system);
            try (var rs=q.executeQuery()) {
                while(rs.next()) stale.put(new SourceKey(rs.getString(2),rs.getString(3)),rs.getLong(1));
            }
        }
        int count=0;
        long cursor=Long.MIN_VALUE;
        try (var q=report.prepareStatement(productsQuery(system))) {
            q.setQueryTimeout(60);
            while (true) {
                q.setLong(1,cursor); q.setInt(2,PAGE_SIZE);
                int read=0;
                try (var rs=q.executeQuery()) {
                    while(rs.next()) {
                        long id=rs.getLong("id");
                        if (id<=cursor || id<=0) throw new SQLException("日報実績IDが不正です。");
                        cursor=id; read++;
                        for(Actual a:productRows(system,rs)) {
                            upsert(target,a);
                            stale.remove(new SourceKey(a.id(),a.line()));
                            count++;
                        }
                    }
                }
                if(read<PAGE_SIZE) break;
            }
        }
        // 元日報にはDELETEしない。計画側の同期済み実績とﾘﾝｸだけを除去する。
        try(var link=target.prepareStatement("DELETE FROM production_actual_links WHERE actual_id=?");
            var actual=target.prepareStatement("DELETE FROM production_actuals WHERE id=? AND source_system=?")) {
            int pending=0;
            for(long id:stale.values()) {
                link.setLong(1,id);link.addBatch();actual.setLong(1,id);actual.setString(2,system);actual.addBatch();
                if(++pending==PAGE_SIZE){link.executeBatch();actual.executeBatch();link.clearBatch();actual.clearBatch();pending=0;}
            }
            if(pending>0){link.executeBatch();actual.executeBatch();}
        }
        return count;
    }

    /** productsの1行を従来のS/Rｷｰに変換。flagは承認条件が未確定のため使用しない。 */
    public static List<Actual> productRows(String system, ResultSet rs) throws SQLException {
        expectedReportSchema(system);
        java.sql.Date date=rs.getDate("workperformancedate");
        if(date==null) return List.of();
        String id=Long.toString(rs.getLong("id"));
        String machine=text(rs.getString("machinecode"),100);
        String order=text(rs.getString("arrangementnumber"),100);
        List<Actual> rows=new ArrayList<>(2);
        if(validOrder(order)) {
            BigDecimal hours=rs.getBigDecimal("machinetime");
            if(hours==null) hours=rs.getBigDecimal("workmantime");
            if(hours!=null) hours=quantity(hours.setScale(6,java.math.RoundingMode.HALF_UP));
            rows.add(new Actual(system,id,"S",date.toLocalDate(),machine,order,part(rs.getString("partnumber")),
                quantity(rs.getBigDecimal("numbernodefectiveproducts")),quantity(rs.getBigDecimal("totalnumberdefects")),hours,null));
        }
        if("RESIN_DAILY".equals(system)) {
            String right=text(rs.getString("arrangementnumber_R"),100);
            if(validOrder(right)) {
                // R側の工数は従来どおり0。設備工数の二重加算を防止。
                rows.add(new Actual(system,id,"R",date.toLocalDate(),machine,right,part(rs.getString("partnumber_R")),
                    integerQuantity(rs.getString("numbernodefectiveproducts_R")),integerQuantity(rs.getString("totalnumberdefects_R")),BigDecimal.ZERO,null));
            }
        }
        return rows;
    }

    private static String part(String value) {
        String p=text(value,150); return p.matches("0+") ? "" : p;
    }
    private static BigDecimal integerQuantity(String value) {
        String v=Objects.toString(value, "").trim();
        if(v.isEmpty()) return BigDecimal.ZERO;
        if(!v.matches("[0-9]+")) throw new IllegalArgumentException("R側の日報数量が不正です。");
        return quantity(new BigDecimal(v));
    }
    public static boolean validOrder(String value) {
        String v=normalizedOrder(value);
        return !v.isEmpty() && !v.matches("0+");
    }

    private static String text(String value, int max) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() > max || normalized.matches("(?s).*\\p{Cntrl}.*"))
            throw new IllegalArgumentException("電子日報の文字数または制御文字に問題があります。");
        return normalized;
    }
    private static BigDecimal quantity(BigDecimal b) {
        if (b == null) return BigDecimal.ZERO;
        if (b.signum() < 0 || b.precision() > 18 || b.scale() > 6 || b.precision()-b.scale()>12)
            throw new IllegalArgumentException("電子日報に不正な数量が含まれています。");
        return b;
    }
    public static Actual fromRow(ResultSet rs) throws SQLException {
        java.sql.Date date = rs.getDate("actual_date");
        if (date == null) throw new IllegalArgumentException("実績日が空欄です。");
        String system = text(rs.getString("source_system"), 80);
        String record = text(rs.getString("source_record_id"), 180);
        String machine = text(rs.getString("machine_code"),100);
        if (!isSupportedSystem(system))
            throw new IllegalArgumentException("樹脂・ｺﾞﾑ成形日報以外の実績は連携対象外です。");
        if (system.isEmpty() || record.isEmpty())
            throw new IllegalArgumentException("日報の元ｼｽﾃﾑ・実績番号は必須です。");
        BigDecimal hours = rs.getBigDecimal("work_hours");
        if (hours != null) quantity(hours);
        return new Actual(system,record,text(rs.getString("source_line"),40),date.toLocalDate(),machine,
                text(rs.getString("order_no"),100),text(rs.getString("part_code"),150),
                quantity(rs.getBigDecimal("good_qty")),quantity(rs.getBigDecimal("defect_qty")),hours,
                rs.getTimestamp("source_updated_at"));
    }

    public static void upsert(Connection c, Actual a) throws SQLException {
        if (!isSupportedSystem(a.system()))
            throw new IllegalArgumentException("樹脂・ｺﾞﾑ成形日報以外は登録できません。");
        String sql = "INSERT INTO production_actuals(source_system,source_record_id,source_line,actual_date,machine_code,order_no,part_code," +
                "good_qty,defect_qty,work_hours,source_updated_at,raw_machine_code) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)" +
                " ON DUPLICATE KEY UPDATE actual_date=VALUES(actual_date),machine_code=VALUES(machine_code)," +
                "order_no=VALUES(order_no),part_code=VALUES(part_code),good_qty=VALUES(good_qty)," +
                "defect_qty=VALUES(defect_qty),work_hours=VALUES(work_hours),source_updated_at=VALUES(source_updated_at)," +
                "raw_machine_code=VALUES(raw_machine_code),imported_at=NOW()";
        try (var p = c.prepareStatement(sql)) {
            p.setString(1,a.system());p.setString(2,a.id());p.setString(3,a.line());
            p.setDate(4,java.sql.Date.valueOf(a.date()));p.setString(5,a.machine());p.setString(6,a.order());p.setString(7,a.part());
            String normalizedMachine=a.machine();
            try (var mapped=c.prepareStatement("SELECT plan_machine_code FROM daily_report_machine_map WHERE source_system=? AND source_machine_code=?")) {
                mapped.setString(1,a.system());mapped.setString(2,a.machine());
                try (var rs=mapped.executeQuery()) { if(rs.next())normalizedMachine=rs.getString(1); }
            }
            p.setString(5,normalizedMachine);
            p.setBigDecimal(8,a.good());p.setBigDecimal(9,a.defect());p.setBigDecimal(10,a.hours());p.setTimestamp(11,a.updated());
            p.setString(12,a.machine());
            p.executeUpdate();
        }
    }

    /**
     * 手配番号の両端の空白だけを除去する。
     * 先頭ｾﾞﾛ・英字の大小・ﾊｲﾌﾝは番号の一部なので変換しない。
     */
    private static String normalizedOrder(String order) {
        return Objects.toString(order, "").trim();
    }

    // ==================================================
    // ③ 照合ｷｰ：手配番号の完全一致だけを採用する
    // ・前後の空白は取り込み時とﾌｫｰﾑ入力時に除去する
    // ・先頭ｾﾞﾛやﾊｲﾌﾝ、英字の大小は保持する
    // ・設備・品番・品名は照合に使用しない
    // ==================================================
    public static boolean ordersMatch(String planOrder, String dailyOrder) {
        String plan = normalizedOrder(planOrder);
        String daily = normalizedOrder(dailyOrder);
        return validOrder(plan) && plan.equals(daily);
    }

    /** 同一設備L/Rの2手配番号も、品番で代替せず完全一致だけを有効ﾘﾝｸとする。 */
    private static String exactPlanOrder(String planAlias,String actualAlias) {
        return "(COALESCE(BINARY TRIM("+planAlias+".order_no)=BINARY TRIM("+actualAlias+".order_no),0) " +
                "OR EXISTS (SELECT 1 FROM plan_lr_sides s JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 " +
                "WHERE s.plan_id="+planAlias+".id AND s.order_no IS NOT NULL AND TRIM(s.order_no)<>'' " +
                "AND BINARY TRIM(s.order_no)=BINARY TRIM("+actualAlias+".order_no)))";
    }

    /** 再同期時に旧ﾙｰﾙによる不一致ﾘﾝｸを解除する。手動ﾘﾝｸも例外なく同じ条件で検査する。 */
    public static int autoLink(Connection c) throws SQLException {
        // 以前の品番・設備照合で作られたﾘﾝｸや、手配番号を削除した計画のﾘﾝｸも解除する。
        String invalid = "DELETE l FROM production_actual_links l " +
                "JOIN production_actuals a ON a.id=l.actual_id " +
                "LEFT JOIN production_plans p ON p.id=l.plan_id " +
                "WHERE a.source_system IN " + ALLOWED_ACTUALS +
                " AND (p.id IS NULL OR p.deleted<>0 OR COALESCE(p.work_type,'生産')<>'生産' " +
                "OR a.order_no IS NULL OR TRIM(a.order_no)='' OR TRIM(a.order_no) REGEXP '^[0]+$' " +
                "OR NOT " + exactPlanOrder("p","a") + ")";
        try (var stmt = c.prepareStatement(invalid)) { stmt.executeUpdate(); }
        // AUTOのみ再判定。手配番号の一致が続くMANUALﾘﾝｸは維持する。
        try (var stmt = c.prepareStatement("DELETE l FROM production_actual_links l " +
                "JOIN production_actuals a ON a.id=l.actual_id WHERE l.link_method='AUTO' " +
                "AND a.source_system IN " + ALLOWED_ACTUALS)) { stmt.executeUpdate(); }
        String sql = "SELECT a.id,a.order_no FROM production_actuals a " +
                "LEFT JOIN production_actual_links l ON a.id=l.actual_id " +
                "WHERE l.actual_id IS NULL AND a.source_system IN " + ALLOWED_ACTUALS +
                " AND a.order_no IS NOT NULL AND TRIM(a.order_no)<>'' AND TRIM(a.order_no) NOT REGEXP '^[0]+$'";
        int linked = 0;
        try (var stmt = c.prepareStatement(sql); var rs = stmt.executeQuery()) {
            while (rs.next()) {
                long planId = uniquePlan(c, rs.getString("order_no"));
                if (planId <= 0) continue;
                try (var link = c.prepareStatement("INSERT INTO production_actual_links(actual_id,plan_id,link_method,linked_by) VALUES(?,?,'AUTO','SYSTEM')")) {
                    link.setLong(1,rs.getLong("id"));link.setLong(2,planId);link.executeUpdate();linked++;
                }
            }
        }
        return linked;
    }

    /**
     * 生産計画の手配番号を登録／変更した直後、取り込み済み実績だけを再照合する。
     * 日報DBにはｱｸｾｽせず、対象手配番号の自動ﾘﾝｸのみ再生成する。
     * 呼出し元の計画保存ﾄﾗﾝｻﾞｸｼｮﾝ内で実施する（失敗時は計画保存も戻す）。
     */
    public static int relinkOrders(Connection c, Collection<String> changedOrders) throws SQLException {
        Set<String> orders = new LinkedHashSet<>();
        for (String value : changedOrders) {
            String order = normalizedOrder(value);
            if (validOrder(order)) orders.add(order);
        }
        int total = 0;
        for (String order : orders) {
            total += relinkSingleOrder(c, order);
        }
        return total;
    }

    /**
     * 手配番号1件分のﾘﾝｸを再作成する。
     * 無効ﾘﾝｸ解除 → 旧AUTOﾘﾝｸ解除 → 候補1件なら再接続、という順序が重要。
     * MANUALﾘﾝｸは手配番号が一致している場合だけ維持する。
     */
    private static int relinkSingleOrder(Connection c, String order) throws SQLException {
        int total = 0;
        // 手動ﾘﾝｸでも手配No.が変わって無効になったものは旧状態を残さない。
        String invalid = "DELETE l FROM production_actual_links l " +
                "JOIN production_actuals a ON a.id=l.actual_id " +
                "LEFT JOIN production_plans p ON p.id=l.plan_id " +
                "WHERE a.source_system IN " + ALLOWED_ACTUALS +
                " AND BINARY TRIM(a.order_no)=BINARY ? " +
                "AND (p.id IS NULL OR p.deleted<>0 OR COALESCE(p.work_type,'生産')<>'生産' " +
                "OR NOT " + exactPlanOrder("p","a") + ")";
        try (var stmt = c.prepareStatement(invalid)) {
            stmt.setString(1,order);stmt.executeUpdate();
        }
        String clearAuto = "DELETE l FROM production_actual_links l " +
                "JOIN production_actuals a ON a.id=l.actual_id " +
                "WHERE l.link_method='AUTO' AND a.source_system IN " + ALLOWED_ACTUALS +
                " AND BINARY TRIM(a.order_no)=BINARY ?";
        try (var stmt = c.prepareStatement(clearAuto)) {
            stmt.setString(1,order);stmt.executeUpdate();
        }
        // 手配No.重複時はuniquePlanが-1を返す。MANUALで選んだ行だけを残す。
        long id = uniquePlan(c, order);
        if (id <= 0) return total;
        String find = "SELECT a.id FROM production_actuals a " +
                "LEFT JOIN production_actual_links l ON l.actual_id=a.id " +
                "WHERE l.actual_id IS NULL AND a.source_system IN " + ALLOWED_ACTUALS +
                " AND BINARY TRIM(a.order_no)=BINARY ?";
        try (var stmt = c.prepareStatement(find)) {
            stmt.setString(1,order);
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    try (var link = c.prepareStatement("INSERT INTO production_actual_links" +
                            "(actual_id,plan_id,link_method,linked_by) VALUES(?,?,'AUTO','SYSTEM')")) {
                        link.setLong(1,rs.getLong(1));link.setLong(2,id);
                        link.executeUpdate();total++;
                    }
                }
            }
        }
        return total;
    }

    /** 手配番号が設定されている生産計画が1件だけなら紐づける。設備・品番は一切参照しない。 */
    public static long uniquePlan(Connection c, String order) throws SQLException {
        if (!validOrder(order)) return -1;
        String sql = "SELECT DISTINCT candidate.plan_id FROM (" +
                "SELECT p.id AS plan_id FROM production_plans p " +
                "WHERE p.deleted=0 AND COALESCE(p.work_type,'生産')='生産' " +
                "AND p.order_no IS NOT NULL AND TRIM(p.order_no)<>'' " +
                "AND TRIM(p.order_no) NOT REGEXP '^[0]+$' AND BINARY TRIM(p.order_no)=BINARY ? " +
                "UNION ALL SELECT s.plan_id FROM plan_lr_sides s " +
                "JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 " +
                "JOIN production_plans p ON p.id=s.plan_id AND p.deleted=0 " +
                "AND COALESCE(p.work_type,'生産')='生産' " +
                "WHERE s.order_no IS NOT NULL AND TRIM(s.order_no)<>'' " +
                "AND TRIM(s.order_no) NOT REGEXP '^[0]+$' " +
                "AND BINARY TRIM(s.order_no)=BINARY ?) candidate LIMIT 2";
        try (var stmt = c.prepareStatement(sql)) {
            stmt.setString(1, normalizedOrder(order));stmt.setString(2,normalizedOrder(order));
            try (var rs = stmt.executeQuery()) {
                if (!rs.next()) return -1;
                long first = rs.getLong(1);
                return rs.next() ? -1 : first; // 手配番号が重複する計画は勝手に選択しない
            }
        }
    }

    /** 管理者の手動紐づけも、空欄を許可せず手配番号の完全一致だけで検証する。 */
    public static void manualLink(Connection c, long actualId, long planId, String actor) throws SQLException {
        String sql = "SELECT a.source_system AS ss,a.order_no AS ao,p.order_no AS po," +
                exactPlanOrder("p","a") + " AS order_match " +
                "FROM production_actuals a JOIN production_plans p ON p.id=? AND p.deleted=0 " +
                "AND COALESCE(p.work_type,'生産')='生産' WHERE a.id=? FOR UPDATE";
        try (var stmt = c.prepareStatement(sql)) {
            stmt.setLong(1,planId);stmt.setLong(2,actualId);
            try (var rs = stmt.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("計画または実績が見つかりません。");
                if (!isSupportedSystem(rs.getString("ss")))
                    throw new IllegalArgumentException("成形日報以外の実績は紐づけできません。");
                if (!validOrder(rs.getString("ao")) || !rs.getBoolean("order_match"))
                    throw new IllegalArgumentException("手配番号が空欄、または不一致です。完全一致する計画だけ紐づけできます。");
            }
        }
        try (var p=c.prepareStatement("INSERT INTO production_actual_links(actual_id,plan_id,link_method,linked_by) VALUES(?,?,'MANUAL',?) " +
                "ON DUPLICATE KEY UPDATE plan_id=VALUES(plan_id),link_method='MANUAL',linked_by=VALUES(linked_by),linked_at=NOW()")) {
            p.setLong(1,actualId);p.setLong(2,planId);p.setString(3,actor);p.executeUpdate();
        }
    }

    /**
     * 集計・未照合・同期履歴の読み取りを共通化した取得処理。
     * SQLの列名をそのままJSONの項目名として返し、日報元ﾃｰﾌﾞﾙは更新しない。
     */
    public static List<Map<String,String>> rows(Connection c, String sql, int limit) throws SQLException {
        List<Map<String,String>> out = new ArrayList<>();
        try (var p=c.prepareStatement(sql)) {
            p.setInt(1,limit);
            try (var rs=p.executeQuery()) {
                while (rs.next()) {
                    Map<String,String> item = new LinkedHashMap<>();
                    for (int i=1;i<=rs.getMetaData().getColumnCount();i++) item.put(rs.getMetaData().getColumnLabel(i),rs.getString(i));
                    out.add(item);
                }
            }
        }
        return out;
    }

    public static List<Map<String,String>> unmatched(Connection c) throws SQLException {
        return rows(c,"SELECT a.id,a.source_system,a.source_record_id,a.source_line,a.actual_date,a.machine_code,a.order_no," +
                "a.part_code,a.good_qty,a.defect_qty FROM production_actuals a LEFT JOIN production_actual_links l ON a.id=l.actual_id " +
                "LEFT JOIN production_plans p ON p.id=l.plan_id AND p.deleted=0 AND COALESCE(p.work_type,'生産')='生産' " +
                "AND a.order_no IS NOT NULL AND TRIM(a.order_no)<>'' AND TRIM(a.order_no) NOT REGEXP '^[0]+$' " +
                "AND " + exactPlanOrder("p","a") + " " +
                "WHERE p.id IS NULL AND a.source_system IN " + ALLOWED_ACTUALS + " ORDER BY a.actual_date DESC,a.id DESC LIMIT ?",500);
    }

    public static List<Map<String,String>> progress(Connection c) throws SQLException {
        return rows(c,"SELECT p.id AS plan_id,p.display_name,p.machine_code,p.status,p.required_quantity,p.order_no,p.due_date," +
                "COALESCE(SUM(a.good_qty),0) AS good_qty,COALESCE(SUM(a.defect_qty),0) AS defect_qty," +
                "COALESCE(SUM(a.work_hours),0) AS actual_hours,MAX(a.actual_date) AS last_actual_date," +
                "COUNT(a.id) AS linked_count," +
                // 品番相違は確認用のみ。ﾏｽﾀ選択由来の「品番 / 品名」の場合に限り、保存済み品番を参照する。
                "SUM(CASE WHEN p.factory_part_id IS NOT NULL AND LOCATE(' / ',p.display_name)>0 " +
                "AND a.part_code IS NOT NULL AND TRIM(a.part_code)<>'' " +
                "AND BINARY TRIM(SUBSTRING_INDEX(p.display_name,' / ',1))<>BINARY TRIM(a.part_code) THEN 1 ELSE 0 END) AS part_mismatch_count," +
                "COALESCE(MAX(q.order_count),0) AS order_plan_count," +
                "COALESCE(MAX(x.actual_count),0) AS matching_actual_count," +
                "(SELECT MAX(finished_at) FROM actual_sync_runs WHERE status='SUCCESS') AS last_sync_at," +
                "CASE WHEN p.order_no IS NOT NULL AND TRIM(p.order_no)<>'' AND TRIM(p.order_no) NOT REGEXP '^[0]+$' THEN 1 ELSE 0 END AS comparison_enabled " +
                "FROM production_plans p LEFT JOIN production_actual_links l ON l.plan_id=p.id " +
                "LEFT JOIN production_actuals a ON a.id=l.actual_id AND a.source_system IN " + ALLOWED_ACTUALS +
                " AND p.order_no IS NOT NULL AND TRIM(p.order_no)<>'' AND TRIM(p.order_no) NOT REGEXP '^[0]+$' " +
                "AND a.order_no IS NOT NULL AND TRIM(a.order_no)<>'' AND TRIM(a.order_no) NOT REGEXP '^[0]+$' " +
                "AND BINARY TRIM(p.order_no)=BINARY TRIM(a.order_no) " +
                "LEFT JOIN (SELECT BINARY TRIM(order_no) AS order_key,COUNT(*) AS order_count FROM production_plans " +
                "WHERE deleted=0 AND COALESCE(work_type,'生産')='生産' AND TRIM(order_no)<>'' AND TRIM(order_no) NOT REGEXP '^[0]+$' GROUP BY BINARY TRIM(order_no)) q " +
                "ON q.order_key=BINARY TRIM(p.order_no) " +
                "LEFT JOIN (SELECT BINARY TRIM(order_no) AS order_key,COUNT(*) AS actual_count FROM production_actuals " +
                "WHERE source_system IN " + ALLOWED_ACTUALS + " AND TRIM(order_no)<>'' AND TRIM(order_no) NOT REGEXP '^[0]+$' GROUP BY BINARY TRIM(order_no)) x " +
                "ON x.order_key=BINARY TRIM(p.order_no) " +
                "WHERE p.deleted=0 AND COALESCE(p.work_type,'生産')='生産' " +
                "GROUP BY p.id ORDER BY p.display_order,p.id LIMIT ?",10000);
    }

    /** L/R各側は側別手配番号だけを集計し、ｾｯﾄの達成率は低い側で判定する。 */
    public static List<Map<String,String>> lrProgress(Connection c) throws SQLException {
        String sql="SELECT s.set_id,s.plan_id,s.side,s.item_id,s.order_no,s.required_quantity,s.due_date," +
                "COALESCE(SUM(a.good_qty),0) AS good_qty,COALESCE(SUM(a.defect_qty),0) AS defect_qty," +
                "COUNT(a.id) AS linked_count " +
                "FROM plan_lr_sides s JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 " +
                "JOIN production_plans p ON p.id=s.plan_id AND p.deleted=0 " +
                "LEFT JOIN production_actual_links l ON l.plan_id=s.plan_id " +
                "LEFT JOIN production_actuals a ON a.id=l.actual_id AND a.source_system IN " + ALLOWED_ACTUALS +
                " AND s.order_no IS NOT NULL AND TRIM(s.order_no)<>'' " +
                "AND a.order_no IS NOT NULL AND BINARY TRIM(a.order_no)=BINARY TRIM(s.order_no) " +
                "GROUP BY s.id ORDER BY s.set_id,s.side LIMIT ?";
        List<Map<String,String>> sides=rows(c,sql,20000);
        Map<String,Map<String,String>> bySet=new LinkedHashMap<>();
        for(Map<String,String> side:sides) {
            String setId=side.get("set_id");
            Map<String,String> previous=bySet.putIfAbsent(setId,side);
            if(previous==null)continue;
            for(Map<String,String> candidate:List.of(previous,side)) {
                String order=candidate.get("order_no");
                candidate.put("comparison_enabled",validOrder(order)?"1":"0");
            }
            boolean comparable="1".equals(previous.get("comparison_enabled")) &&
                    "1".equals(side.get("comparison_enabled"));
            if(comparable && previous.get("required_quantity")!=null && side.get("required_quantity")!=null &&
                    new BigDecimal(previous.get("required_quantity")).signum()>0 &&
                    new BigDecimal(side.get("required_quantity")).signum()>0) {
                BigDecimal a=new BigDecimal(previous.get("good_qty")).divide(new BigDecimal(previous.get("required_quantity")),6,RoundingMode.HALF_UP);
                BigDecimal b=new BigDecimal(side.get("good_qty")).divide(new BigDecimal(side.get("required_quantity")),6,RoundingMode.HALF_UP);
                String minimum=a.min(b).multiply(new BigDecimal("100")).setScale(1,RoundingMode.HALF_UP).toPlainString();
                String finished=a.compareTo(BigDecimal.ONE)>=0&&b.compareTo(BigDecimal.ONE)>=0?"1":"0";
                previous.put("set_progress_percent",minimum);side.put("set_progress_percent",minimum);
                previous.put("completion_candidate",finished);side.put("completion_candidate",finished);
            }
        }
        for(Map<String,String> side:sides)side.putIfAbsent("comparison_enabled",validOrder(side.get("order_no"))?"1":"0");
        return sides;
    }

    public static List<Map<String,String>> recentRuns(Connection c) throws SQLException {
        return rows(c,"SELECT * FROM actual_sync_runs ORDER BY id DESC LIMIT ?",10);
    }
}
