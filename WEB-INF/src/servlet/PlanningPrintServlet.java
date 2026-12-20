package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.math.BigDecimal;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import dao.RecordDAO;
import service.PlanningService;
import service.DailyReportSyncService;
import util.Database;
import util.Inputs;

/** 工程表・作業表の共通印刷ﾃﾞｰﾀを工場別DBから読み取る。業務ﾃﾞｰﾀは更新しない。 */
public final class PlanningPrintServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final ZoneId JAPAN = ZoneId.of("Asia/Tokyo");
    private static final LocalTime DAY_START = LocalTime.of(8, 30);
    private static final List<String> EXCEL_COLUMNS=List.of("no","remarks","order_quantity","due_date",
            "machine_code","display_name","cycle_seconds","cavities","remaining","hours","status",
            "start_date","end_date","start_time","end_time","order_no","progress","actual","worker",
            "group_id","lr","shots","remaining_shots","remaining_hours");

    /** 8:30より前の現在時刻は、前日の稼働日に属する。 */
    public static LocalDate operatingToday() {
        LocalDateTime now = LocalDateTime.now(JAPAN);
        return now.toLocalTime().isBefore(DAY_START) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
    }

    public record PrintPlan(Map<String,String> values, LocalDateTime start, LocalDateTime end) {
        public String get(String key) { return Objects.toString(values.get(key), ""); }
        public boolean overlaps(LocalDate day) {
            if(start==null||end==null)return false;
            LocalDateTime from = day.atTime(DAY_START);
            return start.isBefore(from.plusDays(1)) && end.isAfter(from);
        }
        public double left(LocalDate day) {
            long minutes = java.time.Duration.between(day.atTime(DAY_START), start).toMinutes();
            return Math.max(0, Math.min(100, minutes * 100d / 1440d));
        }
        public double width(LocalDate day) {
            LocalDateTime from = day.atTime(DAY_START);
            LocalDateTime a = start.isBefore(from) ? from : start;
            LocalDateTime b = end.isAfter(from.plusDays(1)) ? from.plusDays(1) : end;
            return Math.max(0, java.time.Duration.between(a,b).toMinutes() * 100d / 1440d);
        }
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) return operatingToday();
        try { return LocalDate.parse(raw); }
        catch (DateTimeParseException ex) { throw new IllegalArgumentException("開始日が正しくありません。"); }
    }

    private static String allowed(String raw, String fallback, String... values) {
        String value = raw == null || raw.isBlank() ? fallback : raw;
        for (String candidate : values) if (candidate.equals(value)) return value;
        throw new IllegalArgumentException("印刷設定を確認してください。");
    }

    /** LIKEの特殊文字は文字として扱い、選択した設備は完全一致とする。 */
    private static List<PrintPlan> plans(Connection c, LocalDate from, int days,
                                         String machine, String search,String status,boolean allPeriod) throws SQLException {
        String escaped = search.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        StringBuilder sql = new StringBuilder("SELECT * FROM production_plans WHERE deleted=0");
        if(!allPeriod)sql.append(" AND start_date<=? AND COALESCE(manual_end_date,calculated_end_date,start_date)>=?");
        if (!machine.isBlank()) sql.append(" AND machine_code=?");
        if (!status.isBlank()) sql.append(" AND status=?");
        if (!search.isBlank()) sql.append(" AND (machine_code LIKE ? ESCAPE '!' OR display_name LIKE ? ESCAPE '!' " +
                "OR remarks LIKE ? ESCAPE '!' OR order_no LIKE ? ESCAPE '!')");
        sql.append(" ORDER BY machine_code,start_date,start_time,id LIMIT 50001");
        List<PrintPlan> result = new ArrayList<>();
        try (PreparedStatement p = c.prepareStatement(sql.toString())) {
            int index = 1;
            if(!allPeriod){
                p.setDate(index++, java.sql.Date.valueOf(from.plusDays(days + 1)));
                p.setDate(index++, java.sql.Date.valueOf(from));
            }
            if (!machine.isBlank()) p.setString(index++, machine);
            if (!status.isBlank()) p.setString(index++, status);
            if (!search.isBlank()) for (int i=0;i<4;i++) p.setString(index++, "%" + escaped + "%");
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next()) {
                    if (result.size() >= 50000) throw new IllegalArgumentException("印刷対象が5万件を超えます。条件を絞ってください。");
                    Map<String,String> row = RecordDAO.row(rs);
                    LocalDateTime start,end;
                    try {
                        start=PlanningService.start(row);
                        end=PlanningService.end(row);
                    } catch (java.time.DateTimeException ex) {
                        // 旧ﾃﾞｰﾀの日時不正は印刷失敗の対象計画を特定して案内する。
                        throw new IllegalArgumentException("計画ID "+row.get("id")+
                                " の開始・完了日時が不正です。工程表で日時を確認してください。",ex);
                    }
                    if(allPeriod&&(start==null||end==null))result.add(new PrintPlan(row,start,end));
                    else if (start != null && end != null && end.isAfter(start) &&
                            (allPeriod || start.isBefore(from.plusDays(days).atTime(DAY_START)) &&
                            end.isAfter(from.atTime(DAY_START)))) result.add(new PrintPlan(row,start,end));
                }
            }
        }
        return result;
    }

    /** 作業表の割当を対象期間だけ取得する。日時は既存ﾃｰﾌﾞﾙの値を変更しない。 */
    private static Map<String,List<String>> assignments(Connection c, LocalDate from, int days) throws SQLException {
        Map<String,List<String>> result = new LinkedHashMap<>();
        try (PreparedStatement p = c.prepareStatement("SELECT e.plan_id,e.work_date,e.time_basis,e.category,e.label," +
                "w.start_minute,w.end_minute FROM daily_board_entries e " +
                "LEFT JOIN daily_board_worker_bars w ON w.entry_id=e.id " +
                "WHERE e.work_date>=? AND e.work_date<=? ORDER BY e.work_date,e.plan_id,e.category,e.id LIMIT 20001")) {
            p.setDate(1,java.sql.Date.valueOf(from));
            p.setDate(2,java.sql.Date.valueOf(from.plusDays(days)));
            try (ResultSet rs = p.executeQuery()) {
                int count=0;
                while (rs.next()) {
                    if (++count>20000) throw new IllegalArgumentException("印刷対象の割当が多すぎます。期間を短くしてください。");
                    LocalDate stored=rs.getDate(2).toLocalDate();
                    String label=rs.getString(4)+"："+rs.getString(5);
                    // 旧割当の0:00～8:30は前稼働日へ投影する。DBの日時は変更しない。
                    List<LocalDate> operatingDays=new ArrayList<>();
                    if("OPERATING".equals(rs.getString(3)) || rs.getObject(6)==null || rs.getObject(7)==null) {
                        operatingDays.add(stored);
                    } else {
                        int start=rs.getInt(6),end=rs.getInt(7);
                        if(start<510 && end>0)operatingDays.add(stored.minusDays(1));
                        if(end>510 && start<1440)operatingDays.add(stored);
                    }
                    for(LocalDate day:operatingDays)if(!day.isBefore(from)&&day.isBefore(from.plusDays(days))) {
                        String key=rs.getString(1)+":"+day;
                        result.computeIfAbsent(key,unused->new ArrayList<>()).add(label);
                    }
                }
            }
        }
        return result;
    }

    /** L/Rの手配番号・数量・納期を印刷でも側別に表示し、1本ﾊﾞｰの内容を省略しない。 */
    private static Map<String,List<String>> lrSides(Connection c) throws SQLException {
        Map<String,List<String>> result=new LinkedHashMap<>();
        try(PreparedStatement p=c.prepareStatement("SELECT s.plan_id,s.side,s.order_no,s.required_quantity,s.due_date,s.order_quantity " +
                "FROM plan_lr_sides s JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 " +
                "JOIN production_plans plan ON plan.id=s.plan_id AND plan.deleted=0 ORDER BY s.plan_id,s.side LIMIT 20001");
            ResultSet rs=p.executeQuery()) {
            int count=0;
            while(rs.next()) {
                if(++count>20000)throw new IllegalArgumentException("L/Rの印刷対象が多すぎます。");
                // DBのDECIMALの末尾ゼロは帳票で省き、入力した数量の桁を読み取りやすくする。
                String quantity=rs.getString(4);
                if(quantity!=null)quantity=new BigDecimal(quantity).stripTrailingZeros().toPlainString();
                String text=rs.getString(2)+"側：手配No. "+Objects.toString(rs.getString(3),"未設定")+
                        " / 必要 "+Objects.toString(quantity,"未設定")+
                        (rs.getString(6)==null?"":" / 手配個数 "+new BigDecimal(rs.getString(6)).stripTrailingZeros().toPlainString())+
                        (rs.getDate(5)==null?"":" / 納期 "+rs.getDate(5));
                result.computeIfAbsent(rs.getString(1),unused->new ArrayList<>()).add(text);
            }
        }
        return result;
    }

    private static Map<String,Map<String,String>> groups(Connection c) throws SQLException {
        Map<String,Map<String,String>> result=new LinkedHashMap<>();
        // 案件見出しにも登録済みの色を渡し、画面と印刷の識別を一致させる。
        try(PreparedStatement p=c.prepareStatement("SELECT id,group_name,due_date,remarks,left_color,bar_color FROM planning_groups " +
                "WHERE deleted=0 ORDER BY id LIMIT 10001");ResultSet rs=p.executeQuery()) {
            while(rs.next()) {
                if(result.size()>=10000)throw new IllegalArgumentException("印刷対象の案件が多すぎます。");
                result.put(rs.getString(1),RecordDAO.row(rs));
            }
        }
        return result;
    }

    /** GETは印刷ﾌﾟﾚﾋﾞｭｰだけを生成する。印刷確定はﾌﾞﾗｳｻﾞの印刷機能で行う。 */
    @Override protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        try {
            LocalDate from = parseDate(req.getParameter("from"));
            String duration = allowed(req.getParameter("days"), "7", "1", "7", "14", "custom", "all");
            boolean allPeriod="all".equals(duration);
            int days;
            if(allPeriod)days=1;
            else if("custom".equals(duration)){
                LocalDate through=parseDate(req.getParameter("to"));
                days=(int)java.time.temporal.ChronoUnit.DAYS.between(from,through)+1;
                if(days<1||days>3660)throw new IllegalArgumentException("任意期間は開始日以降、10年以内で指定してください。");
            }else days=Integer.parseInt(duration);
            String layout = allowed(req.getParameter("layout"), "daily", "daily", "week");
            String paper = allowed(req.getParameter("paper"), "A3", "A3", "A4");
            String view = allowed(req.getParameter("view"), "plans", "plans", "daily", "excel");
            if(allPeriod&&!"excel".equals(view))throw new IllegalArgumentException("全期間印刷はExcel形式表示で選択してください。");
            String colorMode = allowed(req.getParameter("color"), "color", "color", "mono");
            Set<String> allowedFields=Set.of("order","due","quantity","molding","hours","progress","status","remarks","worker","notes","now");
            Set<String> shown=new HashSet<>();
            if(req.getParameter("fields")==null)shown.addAll(allowedFields);
            else for(String field:req.getParameter("fields").split(",")) {
                if(!field.isBlank()&&!allowedFields.contains(field))throw new IllegalArgumentException("印刷項目を確認してください。");
                if(!field.isBlank())shown.add(field);
            }
            String expand=allowed(req.getParameter("expand"),"all","all","group","current");
            // 印刷項目と幅は固定の許可ﾘｽﾄで検証し、任意CSSやHTMLを受け入れない。
            List<String> excelColumns=new ArrayList<>(EXCEL_COLUMNS.subList(0,15));
            String selectedColumns=req.getParameter("excelColumns");
            if(selectedColumns!=null){
                LinkedHashSet<String> selected=new LinkedHashSet<>();
                for(String column:selectedColumns.split(",",-1)){
                    if(!EXCEL_COLUMNS.contains(column))throw new IllegalArgumentException("Excel印刷列を確認してください。");
                    selected.add(column);
                }
                if(selected.isEmpty())throw new IllegalArgumentException("Excel印刷列を1つ以上選択してください。");
                excelColumns=new ArrayList<>();
                for(String column:EXCEL_COLUMNS)if(selected.contains(column))excelColumns.add(column);
            }
            Map<String,Integer> excelWidths=new LinkedHashMap<>();
            String widthText=Objects.toString(req.getParameter("excelWidths"),"");
            if(widthText.length()>2000)throw new IllegalArgumentException("Excel列幅の指定が長すぎます。");
            for(String part:widthText.split(","))if(!part.isBlank()){
                String[] pair=part.split(":",-1);
                if(pair.length!=2||!EXCEL_COLUMNS.contains(pair[0])||!pair[1].matches("[0-9]{2,3}"))
                    throw new IllegalArgumentException("Excel列幅を確認してください。");
                int width=Integer.parseInt(pair[1]);
                if(width<52||width>600)throw new IllegalArgumentException("Excel列幅を確認してください。");
                excelWidths.put(pair[0],width);
            }
            if ("week".equals(layout) && days == 1) layout = "daily";
            String machine = Inputs.normalize(req.getParameter("machine"));
            String search = Inputs.normalize(req.getParameter("q"));
            String status=Inputs.normalize(req.getParameter("status"));
            Inputs.safe(machine); Inputs.safe(search);
            Inputs.safe(status);
            if (machine.length() > 100 || search.length() > 100 || status.length()>30)
                throw new IllegalArgumentException("検索条件は100文字以内で指定してください。");
            List<PrintPlan> rows;
            Map<String,List<String>> assignments = Map.of();
            Map<String,List<String>> lrSides;
            Map<String,Map<String,String>> groups;
            Map<String,Map<String,String>> progress=new LinkedHashMap<>();
            Map<String,String> workerNames=new LinkedHashMap<>();
            Map<String,Integer> machineRanks=new LinkedHashMap<>();
            Set<LocalDate> holidays=new HashSet<>();
            try (Connection c = Database.open()) {
                // 画面から対象IDが届いた場合は、旧SQLのｷｰﾜｰﾄﾞ条件を重ねない。
                // ｸﾞﾙｰﾌﾟ名・作業者名で一致した計画まで印刷から欠落するため。
                rows = plans(c,from,days,machine,req.getParameter("ids")!=null?"":search,status,allPeriod);
                try(PreparedStatement ps=c.prepareStatement("SELECT m.code,s.setting_value FROM machines m " +
                        "LEFT JOIN app_settings s ON s.setting_key=CONCAT('planning.view.machine.',m.id) " +
                        "AND s.deleted=0 WHERE m.deleted=0");ResultSet rs=ps.executeQuery()){
                    while(rs.next())try{machineRanks.put(rs.getString(1),Integer.parseInt(rs.getString(2)));}
                    catch(RuntimeException ignored){/* 未設定設備は末尾へ */}
                }
                lrSides=lrSides(c);
                groups=groups(c);
                if ("daily".equals(view)) assignments = assignments(c,from,days);
                if(shown.contains("progress")||"excel".equals(view))
                    for(Map<String,String> row:DailyReportSyncService.progress(c))progress.put(row.get("plan_id"),row);
                if("excel".equals(view)&&excelColumns.contains("worker"))
                    try(PreparedStatement ps=c.prepareStatement("SELECT e.plan_id,GROUP_CONCAT(DISTINCT e.label SEPARATOR ' ') AS names " +
                            "FROM daily_board_entries e JOIN production_plans p ON p.id=e.plan_id AND p.deleted=0 " +
                            "WHERE e.category='WORKER' GROUP BY e.plan_id LIMIT 10001");ResultSet rs=ps.executeQuery()){
                        while(rs.next())workerNames.put(rs.getString(1),Objects.toString(rs.getString(2),""));
                    }
                // 印刷も工程表と同じ工場別ｶﾚﾝﾀﾞｰを参照し、標準休日と日別例外を反映する。
                if(!allPeriod)holidays.addAll(service.FactoryCalendarPolicy.load(c)
                        .holidays(c,from,from.plusDays(days)));
            }
            // POSTで渡された画面の絞り込み・2段階並び順を印刷へ適用する。
            // 検索用IDは表示選択だけに使い、SQLに連結しない。
            if(req.getParameter("ids")!=null) {
                String ids=Objects.toString(req.getParameter("ids"),"");
                if(ids.length()>100000)throw new IllegalArgumentException("印刷対象が多すぎます。条件を絞ってください。");
                Map<String,Integer> position=new LinkedHashMap<>();
                for(String id:ids.split(","))if(!id.isBlank())position.putIfAbsent(Long.toString(Inputs.id(id)),position.size());
                rows.removeIf(plan->!position.containsKey(plan.get("id")));
                rows.sort(java.util.Comparator.comparingInt(plan->position.get(plan.get("id"))));
            } else if("current".equals(expand)&&!allPeriod&&!"custom".equals(duration)) {
                // 旧GETﾘﾝｸの現在表示指定を維持する。空指定は印刷対象なしとして扱う。
                rows.clear();
            }
            if(req.getParameter("ids")==null)
                rows.sort(java.util.Comparator.comparingInt((PrintPlan plan)->
                        machineRanks.getOrDefault(plan.get("machine_code"),Integer.MAX_VALUE))
                        .thenComparing(plan->plan.get("machine_code"))
                        .thenComparing(plan->plan.start(),java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(plan->plan.get("id")));
            req.setAttribute("printFrom",from);
            req.setAttribute("printDays",days);
            req.setAttribute("printAllPeriod",allPeriod);
            req.setAttribute("printLayout",layout);
            req.setAttribute("printPaper",paper);
            req.setAttribute("printView",view);
            req.setAttribute("printColorMode",colorMode);
            req.setAttribute("printFields",shown);
            req.setAttribute("printExpand",expand);
            req.setAttribute("printMachine",machine);
            req.setAttribute("printSearch",search);
            req.setAttribute("printRows",rows);
            req.setAttribute("printExcelColumns",excelColumns);
            req.setAttribute("printExcelWidths",excelWidths);
            req.setAttribute("printWorkerNames",workerNames);
            req.setAttribute("printAssignments",assignments);
            req.setAttribute("printLrSides",lrSides);
            req.setAttribute("printGroups",groups);
            req.setAttribute("printProgress",progress);
            req.setAttribute("printHolidays",holidays);
            req.getRequestDispatcher("/WEB-INF/view/planning-print.jsp").forward(req,res);
        } catch (IllegalArgumentException ex) {
            res.sendError(400,ex.getMessage());
        } catch (SQLException ex) {
            getServletContext().log("Planning print query failed",ex);
            res.sendError(503,"印刷ﾃﾞｰﾀを取得できません。計画DBの接続を確認してください。");
        }
    }
    /** 印刷用POSTは読取専用。SecurityFilterでｾｯｼｮﾝとCSRFを検証する。 */
    @Override protected void doPost(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException { doGet(req,res); }
}
