package servlet;

import java.io.IOException;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.Gson;
import dao.RecordDAO;
import dao.UserDAO;
import service.HolidayPlanService;
import service.LrPlanningService;
import service.PlanningGroupService;
import model.User;
import util.Database;
import util.Inputs;

/**
 * 作業表：24時間の閲覧用ﾏﾄﾘｯｸｽ。計画の日時・設備は既存DBを毎回参照する。
 * 作業者・段取り・注意事項などの割当だけを専用ﾃｰﾌﾞﾙに保存し、計画そのものは更新しない。
 */
@WebServlet("/DailyBoard")
public final class DailyBoardServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final ZoneId JAPAN = ZoneId.of("Asia/Tokyo");
    private static final LocalTime DAY_START = LocalTime.of(8,30);
    private static final Set<String> CATEGORIES = Set.of("WORKER", "SETUP", "QUALITY", "MATERIAL", "EQUIPMENT", "SAFETY", "NOTICE", "HANDOFF");
    private final Gson gson = new Gson();

    private void json(HttpServletResponse res, Object value) throws IOException {
        res.setContentType("application/json;charset=UTF-8");
        gson.toJson(value, res.getWriter());
    }

    private void fail(HttpServletResponse res, Exception ex) throws IOException {
        getServletContext().log("DailyBoard operation failed", ex);
        res.setStatus(ex instanceof IllegalArgumentException ? 400 : 503);
        json(res, Map.of("error", ex instanceof IllegalArgumentException
                ? Objects.toString(ex.getMessage(), "入力が正しくありません。")
                : "作業表を読み書きできません。追加SQLと計画DBの接続を確認してください。"));
    }

    /** 8:30より前は前日の稼働日を選ぶ。DBの実日時は変更しない。 */
    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            LocalDateTime now=LocalDateTime.now(JAPAN);
            return now.toLocalTime().isBefore(DAY_START) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
        }
        try { return LocalDate.parse(value); }
        catch (DateTimeParseException ex) { throw new IllegalArgumentException("表示日付が正しくありません。"); }
    }

    private static String text(String raw, int maximum) {
        String s = Inputs.normalize(raw);
        Inputs.safe(s);
        if (s.isBlank() || s.length() > maximum) throw new IllegalArgumentException("入力内容は1～" + maximum + "文字で指定してください。");
        return s;
    }

    private static String category(String input) {
        if (!CATEGORIES.contains(input)) throw new IllegalArgumentException("ﾃﾝﾌﾟﾚｰﾄの種類が不正です。");
        return input;
    }

    private static long id(String value) {
        return Inputs.id(value);
    }

    /** 手動終了を優先し、未設定の時刻を勝手に補完しない。 */
    private static LocalDateTime start(Map<String, String> plan) {
        String day = plan.get("start_date");
        if (day == null) return null;
        String clock = plan.get("start_time");
        if (clock == null) return null;
        return LocalDate.parse(day).atTime(LocalTime.parse(clock));
    }

    private static LocalDateTime end(Map<String, String> plan) {
        // 既存のPlanningService.end()と同様、手動の日付・時刻を個別に優先する。
        String day = service.CompatibilityCalculator.effective(plan, "manual_end_date", "calculated_end_date");
        String clock = service.CompatibilityCalculator.effective(plan, "manual_end_time", "calculated_end_time");
        return day == null || clock == null ? null : LocalDate.parse(day).atTime(LocalTime.parse(clock));
    }

    private static boolean covers(Map<String,String> plan, LocalDate day) {
        LocalDateTime from = start(plan), to = end(plan);
        LocalDateTime dayStart = day.atTime(DAY_START);
        return from != null && to != null && to.isAfter(from)
                && from.isBefore(dayStart.plusDays(1)) && to.isAfter(dayStart);
    }

    private static List<Map<String,String>> plans(Connection c, LocalDate day) throws SQLException {
        String sql = "SELECT id,display_order,machine_code,display_name,work_type,order_no,status,remarks,left_color,bar_color," +
                "order_quantity,required_quantity,due_date,cycle_seconds,cavities,calculated_hours,manual_hours,group_id," +
                "factory_part_id,lr_set_id,start_date,start_time," +
                "manual_end_date,manual_end_time,calculated_end_date,calculated_end_time,holiday_operation,version " +
                "FROM production_plans WHERE deleted=0 AND start_date<=? " +
                "AND COALESCE(manual_end_date,calculated_end_date,start_date)>=? " +
                "ORDER BY machine_code,start_date,start_time,id LIMIT 20001";
        List<Map<String,String>> result = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setDate(1, java.sql.Date.valueOf(day.plusDays(1)));
            ps.setDate(2, java.sql.Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (result.size() >= 20000) throw new IllegalArgumentException("当日の計画が多すぎます。管理者に確認してください。");
                    Map<String,String> p = RecordDAO.row(rs);
                    LocalDateTime from,to;
                    try {
                        from=start(p);
                        to=end(p);
                    } catch (java.time.DateTimeException ex) {
                        // 作業表の対象計画を特定できるよう、旧ﾃﾞｰﾀの日時形式不正に計画IDを添える。
                        throw new IllegalArgumentException("計画ID "+p.get("id")+
                                " の開始・完了日時が不正です。工程表で日時を確認してください。",ex);
                    }
                    LocalDateTime dayStart=day.atTime(DAY_START);
                    // 読み取った日時を再解析せず、当日の稼働日(8:30～翌8:30)との交差を判定する。
                    if (from!=null && to!=null && to.isAfter(from)
                            && from.isBefore(dayStart.plusDays(1)) && to.isAfter(dayStart)) {
                        p.put("start", from.toString());
                        p.put("end", to.toString());
                        result.add(p);
                    }
                }
            }
        }
        return result;
    }

    private static Map<String,Object> load(Connection c, LocalDate day) throws Exception {
        Map<String,Object> data = new LinkedHashMap<>();
        data.put("date", day.toString());
        data.put("machines", rows(c, "SELECT code,label FROM machines WHERE deleted=0 ORDER BY code LIMIT 1000", null));
        List<Map<String,String>> dailyPlans = plans(c, day);
        data.put("plans", dailyPlans);
        data.put("groups", PlanningGroupService.list(c));
        // 工程表と同じ側ﾃｰﾌﾞﾙを参照し、同一設備1計画を表示上だけL/Rの2段にする。
        data.put("lrLabels", LrPlanningService.displayLabels(c, dailyPlans));
        // 工程表と同じ稼働ｶﾚﾝﾀﾞｰを参照し、停止時間を「生産中」の色にしない。
        data.putAll(HolidayPlanService.ganttCalendar(c, dailyPlans, day, 2));
        data.put("templates", rows(c, "SELECT id,category,label FROM daily_board_templates " +
                "WHERE active=1 ORDER BY category,id LIMIT 500", null));
        // 時間帯は作業者専用ﾃｰﾌﾞﾙに保存。旧割当はNULLで返し、画面側で計画時間に合わせて表示する。
        data.put("entries", entries(c,day));
        // 作業表も計画計算と同じ曜日標準・日別例外を参照する。
        var effectiveHolidays=service.FactoryCalendarPolicy.load(c).holidays(c,day,day.plusDays(1));
        var holidayRows=new ArrayList<Map<String,String>>();
        for(var holiday:effectiveHolidays)holidayRows.add(Map.of("holiday_date",holiday.toString(),"label","工場休日"));
        data.put("holidays",holidayRows);
        return data;
    }

    private static List<Map<String,String>> rows(Connection c, String sql, LocalDate day) throws SQLException {
        List<Map<String,String>> result = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (day != null) ps.setDate(1, java.sql.Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(RecordDAO.row(rs));
            }
        }
        return result;
    }

    private static List<Map<String,String>> rows(Connection c, String sql, LocalDate first, LocalDate last) throws SQLException {
        List<Map<String,String>> result = new ArrayList<>();
        try (PreparedStatement ps=c.prepareStatement(sql)) {
            ps.setDate(1,java.sql.Date.valueOf(first));ps.setDate(2,java.sql.Date.valueOf(last));
            try (ResultSet rs=ps.executeQuery()) { while(rs.next()) result.add(RecordDAO.row(rs)); }
        }
        return result;
    }

    /** 旧0:00起点の割当だけ表示時に変換する。登録済み分数や実績日付は変更しない。 */
    private static List<Map<String,String>> entries(Connection c, LocalDate day) throws SQLException {
        List<Map<String,String>> result=new ArrayList<>();
        try (PreparedStatement ps=c.prepareStatement("SELECT e.id,e.plan_id,e.work_date,e.time_basis,e.category,e.label,e.reference_id,e.version,"+
                "w.start_minute AS worker_start_minute,w.end_minute AS worker_end_minute,w.lane_no AS worker_lane " +
                "FROM daily_board_entries e LEFT JOIN daily_board_worker_bars w ON w.entry_id=e.id " +
                "WHERE e.work_date>=? AND e.work_date<? AND NOT EXISTS " +
                "(SELECT 1 FROM production_plans p WHERE p.id=e.plan_id AND p.deleted<>0) " +
                "ORDER BY e.category,e.id LIMIT 20001")) {
            ps.setDate(1,java.sql.Date.valueOf(day));ps.setDate(2,java.sql.Date.valueOf(day.plusDays(2)));
            try(ResultSet rs=ps.executeQuery()) {
                while(rs.next()) {
                    if(result.size()>=20000)throw new IllegalArgumentException("当日の割当が多すぎます。期間を絞ってください。");
                    Map<String,String> entry=RecordDAO.row(rs);
                    LocalDate stored=LocalDate.parse(entry.get("work_date"));
                    boolean operating="OPERATING".equals(entry.get("time_basis"));
                    if(operating && !stored.equals(day))continue;
                    String start=entry.get("worker_start_minute"),end=entry.get("worker_end_minute");
                    if(start!=null && end!=null) {
                        int offset=operating?0:stored.equals(day)?-510:930;
                        int left=Integer.parseInt(start)+offset,right=Integer.parseInt(end)+offset;
                        if(right<=0 || left>=1440)continue;
                        entry.put("worker_start_minute",Integer.toString(Math.max(0,left)));
                        entry.put("worker_end_minute",Integer.toString(Math.min(1440,right)));
                    } else if(!stored.equals(day))continue;
                    result.add(entry);
                }
            }
        }
        return result;
    }

    @Override protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        try {
            if (!"data".equals(req.getParameter("action"))) {
                req.setAttribute("dailyBoardDate", date(req.getParameter("date")).toString());
                req.getRequestDispatcher("/WEB-INF/view/daily-board.jsp").forward(req, res);
                return;
            }
            LocalDate day = date(req.getParameter("date"));
            Map<String,Object> data;
            try (Connection c = Database.open()) { data = load(c, day); }
            // ﾕｰｻﾞｰﾏｽﾀは別の読み取り専用DB。取得できなくても計画の閲覧は続けられる。
            try { data.put("workers", new UserDAO().candidatesForFactory(util.FactoryConfig.code())); }
            catch (SQLException ex) {
                getServletContext().log("DailyBoard worker directory unavailable",ex);
                data.put("workers",List.of());
                data.put("workerWarning","作業者ﾏｽﾀに接続できません。自由入力は利用できます。");
            }
            json(res,data);
        } catch (Exception ex) { fail(res,ex); }
    }

    /** 当日の計画が占める時間。8:30～翌8:30へ切り取る。 */
    private static int[] bounds(Map<String,String> plan, LocalDate day) {
        LocalDateTime from = start(plan), to = end(plan), base = day.atTime(DAY_START);
        if (from == null || to == null || !covers(plan,day))
            throw new IllegalArgumentException("計画の時刻が正しくありません。再読込してください。");
        long a=ChronoUnit.MINUTES.between(base,from), b=ChronoUnit.MINUTES.between(base,to);
        return new int[] {(int)Math.max(0, Math.min(1440,a)), (int)Math.max(0, Math.min(1440,b))};
    }

    private static Map<String,String> checkedPlan(Connection c, long planId, long version, LocalDate day) throws SQLException {
        try (PreparedStatement ps=c.prepareStatement("SELECT * FROM production_plans WHERE id=? AND deleted=0 FOR UPDATE")) {
            ps.setLong(1,planId);
            try (ResultSet rs=ps.executeQuery()) {
                if (!rs.next())throw new IllegalArgumentException("計画が削除されています。再読込してください。");
                Map<String,String> plan=RecordDAO.row(rs);
                if (!Objects.equals(plan.get("version"),Long.toString(version)))
                    throw new IllegalArgumentException("計画が更新されています。再読込してください。");
                if (!covers(plan,day))throw new IllegalArgumentException("選択日に該当する計画がありません。");
                return plan;
            }
        }
    }

    private static int valueBetween(String input, String label, int lower, int upper) {
        try {
            int val=Integer.parseInt(Objects.toString(input,""));
            if(val>=lower && val<=upper)return val;
        } catch (NumberFormatException ex) { /* 以下の入力ｴﾗｰに統一 */ }
        throw new IllegalArgumentException(label+"が正しくありません。");
    }

    /** 同じ品番・同じ表示段では時間の重複を許可しない。旧割当の仮段も判定する。 */
    private static boolean busyLane(Connection c,long planId,LocalDate day,int lane,int from,int to,long except) throws SQLException {
        List<Long> legacy = new ArrayList<>();
        Set<Integer> occupiedLanes = new HashSet<>();
        for(Map<String,String> entry:entries(c,day)) {
            if(!Long.toString(planId).equals(entry.get("plan_id")) || !"WORKER".equals(entry.get("category")))continue;
            long existingId=Long.parseLong(entry.get("id"));
            String rawLane=entry.get("worker_lane");
            if(rawLane==null){legacy.add(existingId);continue;}
            int existingLane=Integer.parseInt(rawLane);
            occupiedLanes.add(existingLane);
            int left=Integer.parseInt(entry.get("worker_start_minute")),right=Integer.parseInt(entry.get("worker_end_minute"));
            if(existingId!=except && existingLane==lane && left<to && right>from)return true;
        }
        // 時刻未設定の旧割当は計画と同じ時間幅とし、明示的な段を避けた空き段を占有する。
        int fallback=0;
        for(long oldId:legacy) {
            while(occupiedLanes.contains(fallback))fallback++;
            if(oldId!=except && fallback==lane)return true;
            occupiedLanes.add(fallback);
        }
        return false;
    }

    /** 作業・注意は品番直下の1段だけ。既存の時間帯ﾃｰﾌﾞﾙを共用し、作業者とは区別する。 */
    private record TemplateRange(long id, int start, int end) {}

    private static int[] freeTemplateRange(List<TemplateRange> occupied, int[] period, int preferred) {
        int cursor = Math.max(period[0], Math.min(period[1] - 1, preferred));
        for (int pass=0; pass<2; pass++) {
            int pos = pass==0 ? cursor : period[0];
            while (pos < period[1]) {
                int next=period[1], blocked=pos;
                for (TemplateRange r:occupied) {
                    if (r.start()<=pos && pos<r.end()) blocked=Math.max(blocked,r.end());
                    else if (r.start()>pos) next=Math.min(next,r.start());
                }
                if (blocked>pos) {pos=blocked;continue;}
                if (next>pos) return new int[]{pos,Math.min(next,pos+30)};
                break;
            }
        }
        return null;
    }

    private static List<TemplateRange> templateRanges(Connection c,long planId,LocalDate day,int[] period) throws SQLException {
        List<TemplateRange> ranges=new ArrayList<>();
        List<Long> legacy=new ArrayList<>();
        for(Map<String,String> entry:entries(c,day)) {
            if(!Long.toString(planId).equals(entry.get("plan_id")) || "WORKER".equals(entry.get("category")))continue;
            long entryId=Long.parseLong(entry.get("id"));
            if(entry.get("worker_start_minute")==null){legacy.add(entryId);continue;}
            int from=Math.max(period[0],Integer.parseInt(entry.get("worker_start_minute")));
            int to=Math.min(period[1],Integer.parseInt(entry.get("worker_end_minute")));
            if(to>from)ranges.add(new TemplateRange(entryId,from,to));
        }
        for(long entry:legacy) {
            int[] free=freeTemplateRange(ranges,period,period[0]);
            if(free!=null)ranges.add(new TemplateRange(entry,free[0],free[1]));
        }
        return ranges;
    }

    // 削除後に作業者の段番号を詰め、誰もいない段が表示に残らないようにする。
    // 同じ段にいる時間分担者はまとめて移動し、同時作業の並び順を維持。
    private static void compactWorkerLanes(Connection c,long planId,LocalDate day) throws SQLException {
        java.util.List<Integer> lanes=new java.util.ArrayList<>();
        try(PreparedStatement ps=c.prepareStatement(
          "SELECT DISTINCT w.lane_no FROM daily_board_worker_bars w " +
          "JOIN daily_board_entries e ON e.id=w.entry_id " +
          "WHERE e.plan_id=? AND e.work_date=? AND e.category='WORKER' ORDER BY w.lane_no")) {
            ps.setLong(1,planId);ps.setDate(2,java.sql.Date.valueOf(day));
            try(ResultSet rs=ps.executeQuery()){while(rs.next())lanes.add(rs.getInt(1));}
        }
        for(int newLane=0;newLane<lanes.size();newLane++) {
            int oldLane=lanes.get(newLane);
            if(oldLane==newLane)continue;
            try(PreparedStatement ps=c.prepareStatement(
              "UPDATE daily_board_worker_bars w JOIN daily_board_entries e ON e.id=w.entry_id " +
              "SET w.lane_no=? WHERE e.plan_id=? AND e.work_date=? AND e.category='WORKER' AND w.lane_no=?")) {
                ps.setInt(1,newLane);ps.setLong(2,planId);
                ps.setDate(3,java.sql.Date.valueOf(day));ps.setInt(4,oldLane);ps.executeUpdate();
            }
        }
    }

    private static int freeLane(Connection c,long planId,LocalDate day,int preferred,int start,int end) throws SQLException {
        for(int lane=preferred;lane<=12;lane++)if(!busyLane(c,planId,day,lane,start,end,0))return lane;
        throw new IllegalArgumentException("同時作業の段が上限です（13段）。");
    }

    private static void audit(Connection c, User user, long entityId, String action, String label) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("INSERT INTO audit_logs " +
                "(actor,entity_name,entity_id,action,detail_json) VALUES (?,'daily_board_entries',?,?,?)")) {
            p.setString(1,user.id());p.setLong(2,entityId);p.setString(3,action);p.setString(4,new Gson().toJson(Map.of("label",label)));
            p.executeUpdate();
        }
    }

    @Override protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
        User user = EntityServlet.user(req);
        if (user == null || !user.edit()) { res.sendError(403); return; }
        String action = Objects.toString(req.getParameter("action"),"");
        if (Set.of("templateAdd","templateDelete").contains(action) && !user.admin()) {
            res.sendError(403);return;
        }
        try {
            Map<String,Object> result = Database.transaction(c -> {
                switch(action) {
                    case "assign" -> {
                        LocalDate day=date(req.getParameter("date"));
                        long planId=id(req.getParameter("planId"));
                        long version=id(req.getParameter("planVersion"));
                        String kind=category(req.getParameter("category"));
                        String label=text(req.getParameter("label"),120);
                        String reference=Objects.toString(req.getParameter("referenceId"),"").trim();
                        if (reference.length()>100) throw new IllegalArgumentException("作業者IDが長すぎます。");
                        if (!"WORKER".equals(kind) && !reference.isEmpty())
                            throw new IllegalArgumentException("作業者IDの種類が不正です。");
                        if (!reference.isEmpty()) {
                            // 他人の名前を偽装せず、ﾛｸﾞｲﾝ用の有効ﾕｰｻﾞｰﾏｽﾀでIDを照合する。
                            String matched=null;
                            for (var candidate:new UserDAO().candidatesForFactory(util.FactoryConfig.code()))
                                if (reference.equals(candidate.get("userid"))) { matched=candidate.get("name");break; }
                            if (matched==null)throw new IllegalArgumentException("作業者が見つかりません。名簿を更新してください。");
                            label=matched;
                        }
                        Map<String,String> plan=checkedPlan(c,planId,version,day);
                        int[] period=bounds(plan,day);
                        if ("WORKER".equals(kind)) {
                            for(Map<String,String> prior:entries(c,day))
                                if(Long.toString(planId).equals(prior.get("plan_id")) && "WORKER".equals(prior.get("category")) &&
                                        (label.equals(prior.get("label")) || (!reference.isEmpty() && reference.equals(prior.get("reference_id")))))
                                    throw new IllegalArgumentException("同じ品番に同じ作業者は登録済みです。");
                        }
                        // 作業者を新規に置くと、品番の表示時刻と同じ長さのﾊﾞｰを必ず作る。
                        int workerLane=-1;
                        int[] placement=period;
                        if ("WORKER".equals(kind)) {
                            String requested=req.getParameter("workerLane");
                            int preferred=requested==null||requested.isBlank()?0:valueBetween(requested,"作業段",0,12);
                            workerLane=freeLane(c,planId,day,preferred,period[0],period[1]);
                        } else {
                            String requested=req.getParameter("startMinute");
                            int preferred=requested==null||requested.isBlank()?period[0]:valueBetween(requested,"開始時刻",0,1439);
                            placement=freeTemplateRange(templateRanges(c,planId,day,period),period,preferred);
                            if(placement==null)throw new IllegalArgumentException("作業・注意の専用行に空きがありません。既存ﾊﾞｰを短縮してください。");
                            workerLane=0;
                        }
                        long newId;
                        try (PreparedStatement p=c.prepareStatement("INSERT INTO daily_board_entries " +
                                "(plan_id,work_date,time_basis,category,label,reference_id,created_by,updated_by) VALUES (?,?,'OPERATING',?,?,?,?,?)",
                                Statement.RETURN_GENERATED_KEYS)) {
                            p.setLong(1,planId);p.setDate(2,java.sql.Date.valueOf(day));p.setString(3,kind);
                            p.setString(4,label);p.setString(5,reference);p.setString(6,user.id());p.setString(7,user.id());
                            p.executeUpdate();
                            try (ResultSet keys=p.getGeneratedKeys()) { if(!keys.next())throw new SQLException("追加結果を取得できません。");newId=keys.getLong(1); }
                        }
                        if(workerLane>=0) {
                            try(PreparedStatement p=c.prepareStatement("INSERT INTO daily_board_worker_bars " +
                              "(entry_id,start_minute,end_minute,lane_no) VALUES (?,?,?,?)")) {
                                p.setLong(1,newId);p.setInt(2,placement[0]);p.setInt(3,placement[1]);p.setInt(4,workerLane);
                                p.executeUpdate();
                            }
                        }
                        audit(c,user,newId,"ADD",label);
                        return Map.<String,Object>of("ok",true,"id",newId);
                    }
                    case "workerAutoSplit" -> {
                        // 保存は必ず確認操作から。ｻｰﾊﾞ側で計画・人数・ﾊﾞｰｼﾞｮﾝを再照合し、1ﾄﾗﾝｻﾞｸｼｮﾝで一括更新。
                        LocalDate day=date(req.getParameter("date"));
                        long planId=id(req.getParameter("planId"));
                        long planVersion=id(req.getParameter("planVersion"));
                        String snapshot=Objects.toString(req.getParameter("workerSnapshot"),"");
                        if(snapshot.length()>1500 || !snapshot.matches("[0-9]{1,16}:[0-9]{1,16}(,[0-9]{1,16}:[0-9]{1,16})*"))
                            throw new IllegalArgumentException("割当一覧を再読込してください。");
                        Map<String,String> plan=checkedPlan(c,planId,planVersion,day);
                        int[] period=bounds(plan,day);
                        record Worker(long id,long version,String label) {}
                        List<Worker> workers=new ArrayList<>();
                        for(Map<String,String> assigned:entries(c,day))
                            if(Long.toString(planId).equals(assigned.get("plan_id")) && "WORKER".equals(assigned.get("category"))) {
                                if(workers.size()>=100)throw new IllegalArgumentException("人数が多すぎるため手動で調整してください。");
                                workers.add(new Worker(Long.parseLong(assigned.get("id")),Long.parseLong(assigned.get("version")),assigned.get("label")));
                            }
                        workers.sort(Comparator.comparingLong(Worker::id));
                        if(workers.size()<2 || period[1]-period[0]<workers.size()*30)
                            throw new IllegalArgumentException("均等分担には2人以上、各人30分以上が必要です。");
                        String current=String.join(",",workers.stream().map(w->w.id()+":"+w.version()).toList());
                        if(!current.equals(snapshot))
                            throw new IllegalArgumentException("割当人数または内容が変更されています。再読込してください。");
                        int duration=period[1]-period[0],previous=period[0], count=workers.size();
                        try(PreparedStatement bar=c.prepareStatement(
                              "INSERT INTO daily_board_worker_bars (entry_id,start_minute,end_minute,lane_no) " +
                              "VALUES (?,?,?,0) ON DUPLICATE KEY UPDATE start_minute=VALUES(start_minute)," +
                              "end_minute=VALUES(end_minute),lane_no=0");
                            PreparedStatement entry=c.prepareStatement(
                              "UPDATE daily_board_entries SET work_date=?,time_basis='OPERATING',version=version+1,updated_by=? WHERE id=? AND version=?")) {
                            for(int i=1;i<=count;i++){
                                int remaining=count-i;
                                int end=i==count?period[1]:period[0]+((int)Math.round((double)duration*i/count/30d))*30;
                                if(i!=count)end=Math.max(previous+30,Math.min(period[1]-remaining*30,end));
                                if(end<=previous)throw new IllegalArgumentException("分担時間を計算できません。");
                                Worker w=workers.get(i-1);
                                bar.setLong(1,w.id());bar.setInt(2,previous);bar.setInt(3,end);bar.executeUpdate();
                                entry.setDate(1,java.sql.Date.valueOf(day));entry.setString(2,user.id());entry.setLong(3,w.id());entry.setLong(4,w.version());
                                if(entry.executeUpdate()!=1)throw new IllegalArgumentException("割当が更新されました。再読込してください。");
                                audit(c,user,w.id(),"AUTO_SPLIT",w.label()+" "+previous+"-"+end+" lane=0");
                                previous=end;
                            }
                        }
                        return Map.<String,Object>of("ok",true,"workers",count);
                    }
                    case "workerMove", "templateMove" -> {
                        boolean template="templateMove".equals(action);
                        LocalDate day=date(req.getParameter("date"));
                        long planId=id(req.getParameter("planId"));
                        long planVersion=id(req.getParameter("planVersion"));
                        long entryId=id(req.getParameter("entryId"));
                        long entryVersion=id(req.getParameter("entryVersion"));
                        int from=valueBetween(req.getParameter("startMinute"),"開始時刻",0,1439);
                        int to=valueBetween(req.getParameter("endMinute"),"終了時刻",1,1440);
                        int lane=template?0:valueBetween(req.getParameter("workerLane"),"作業段",0,12);
                        if(to<=from)throw new IllegalArgumentException("終了時刻は開始時刻より後にしてください。");
                        Map<String,String> plan=checkedPlan(c,planId,planVersion,day);
                        int[] period=bounds(plan,day);
                        if(from<period[0] || to>period[1])
                            throw new IllegalArgumentException("割当の時間帯は品番の計画時間内で指定してください。");
                        boolean visible=entries(c,day).stream().anyMatch(e->Long.toString(entryId).equals(e.get("id")) &&
                                Long.toString(planId).equals(e.get("plan_id")));
                        if(!visible)throw new IllegalArgumentException("選択日の割当が見つかりません。再読込してください。");
                        String workerLabel;
                        try(PreparedStatement p=c.prepareStatement(
                              "SELECT label FROM daily_board_entries WHERE id=? AND plan_id=? " +
                              (template?"AND category<>'WORKER' ":"AND category='WORKER' ")+"AND version=? FOR UPDATE")) {
                            p.setLong(1,entryId);p.setLong(2,planId);
                            p.setLong(3,entryVersion);
                            try(ResultSet rs=p.executeQuery()) {
                                if(!rs.next())throw new IllegalArgumentException("割当が更新されました。再読込してください。");
                                workerLabel=rs.getString(1);
                            }
                        }
                        if(template) {
                            for(TemplateRange r:templateRanges(c,planId,day,period))
                                if(r.id()!=entryId && r.start()<to && from<r.end())
                                    throw new IllegalArgumentException("作業・注意の時間が重なります。専用行の空き時間へ移動してください。");
                        } else if(busyLane(c,planId,day,lane,from,to,entryId))
                            throw new IllegalArgumentException("同じ段の作業者ﾊﾞｰと時間が重なります。横にずらすか下段に移動してください。");
                        try(PreparedStatement p=c.prepareStatement(
                             "INSERT INTO daily_board_worker_bars (entry_id,start_minute,end_minute,lane_no) " +
                             "VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE start_minute=VALUES(start_minute)," +
                             "end_minute=VALUES(end_minute),lane_no=VALUES(lane_no)")) {
                            p.setLong(1,entryId);p.setInt(2,from);p.setInt(3,to);p.setInt(4,lane);p.executeUpdate();
                        }
                        try(PreparedStatement p=c.prepareStatement(
                             "UPDATE daily_board_entries SET work_date=?,time_basis='OPERATING',version=version+1,updated_by=? " +
                             "WHERE id=? AND version=?")) {
                            p.setDate(1,java.sql.Date.valueOf(day));p.setString(2,user.id());p.setLong(3,entryId);p.setLong(4,entryVersion);
                            if(p.executeUpdate()!=1)throw new IllegalArgumentException("割当が更新されました。再読込してください。");
                        }
                        audit(c,user,entryId,"MOVE",workerLabel+" "+from+"-"+to+" lane="+lane);
                        return Map.<String,Object>of("ok",true);
                    }
                    case "entryDelete" -> {
                        long entry=id(req.getParameter("entryId"));
                        long version=id(req.getParameter("version"));
                        String oldLabel,category;
                        long planId;
                        LocalDate entryDay;
                        try (PreparedStatement p=c.prepareStatement("SELECT label,category,plan_id,work_date FROM daily_board_entries WHERE id=? AND version=? FOR UPDATE")) {
                            p.setLong(1,entry);p.setLong(2,version);
                            try (ResultSet rs=p.executeQuery()) {
                                if(!rs.next())throw new IllegalArgumentException("割当内容が変更されました。再読込してください。");
                                oldLabel=rs.getString(1);category=rs.getString(2);planId=rs.getLong(3);
                                entryDay=rs.getDate(4).toLocalDate();
                            }
                        }
                        try (PreparedStatement p=c.prepareStatement("DELETE FROM daily_board_entries WHERE id=? AND version=?")) {
                            p.setLong(1,entry);p.setLong(2,version);
                            if (p.executeUpdate()!=1)throw new IllegalArgumentException("割当内容が変更されました。再読込してください。");
                        }
                        if("WORKER".equals(category))compactWorkerLanes(c,planId,entryDay);
                        audit(c,user,entry,"DELETE",oldLabel);
                        return Map.<String,Object>of("ok",true);
                    }
                    case "templateAdd" -> {
                        String kind=category(req.getParameter("category"));
                        if ("WORKER".equals(kind))throw new IllegalArgumentException("作業者名はﾕｰｻﾞｰﾏｽﾀから選択してください。");
                        String label=text(req.getParameter("label"),120);
                        try (PreparedStatement p=c.prepareStatement("INSERT INTO daily_board_templates (category,label,created_by) VALUES (?,?,?)")) {
                            p.setString(1,kind);p.setString(2,label);p.setString(3,user.id());p.executeUpdate();
                        }
                        return Map.<String,Object>of("ok",true);
                    }
                    case "templateDelete" -> {
                        long templateId=id(req.getParameter("templateId"));
                        try (PreparedStatement p=c.prepareStatement("UPDATE daily_board_templates SET active=0 WHERE id=? AND active=1")) {
                            p.setLong(1,templateId);
                            if (p.executeUpdate()!=1) throw new IllegalArgumentException("ﾃﾝﾌﾟﾚｰﾄが見つかりません。再読込してください。");
                        }
                        return Map.<String,Object>of("ok",true);
                    }
                    default -> throw new IllegalArgumentException("未対応の操作です。");
                }
            });
            json(res,result);
        } catch(Exception ex) { fail(res,ex); }
    }
}
