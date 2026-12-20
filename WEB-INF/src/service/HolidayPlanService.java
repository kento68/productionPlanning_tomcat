package service;

import java.math.*;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import dao.RecordDAO;
import model.*;
import model.PlanningEdit.*;
import util.Inputs;

/**
 * 休日・設備稼働の計画判定を、入力ﾌﾟﾚﾋﾞｭｰ／確定／ｶﾞﾝﾄ表示で共通化する。
 * DBの既存計画・日報ﾃﾞｰﾀを計算中に書き換えない。
 */
public final class HolidayPlanService {
    private static final Entity PLAN = Entity.byRoute("Plans");
    private HolidayPlanService() { }

    public static boolean continuous(Map<String,String> p) {
        return "CONTINUOUS".equals(p.get("holiday_operation"));
    }

    /** 手動工数を優先。計算工数がない状態は推測で補完せず、判定対象外にする。 */
    public static Long minutes(Map<String,String> p) {
        String value = p.get("manual_hours");
        if (value == null || value.isBlank()) value = p.get("calculated_hours");
        if (value == null || value.isBlank()) return null;
        try {
            BigDecimal amount = new BigDecimal(value);
            if (amount.signum() <= 0 || amount.compareTo(new BigDecimal("8760")) > 0)
                throw new IllegalArgumentException("工数は0より大きく8760時間以内で指定してください。");
            return amount.multiply(new BigDecimal("60")).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("工数の値を確認してください。");
        }
    }

    public static MachineWorkCalendar.Schedule calculate(Connection c, Map<String,String> plan) throws SQLException {
        LocalDateTime start = PlanningService.start(plan);
        Long minutes = minutes(plan);
        if (start == null || minutes == null) return null;
        return PlanningAvailabilityService.schedule(c,plan,start,minutes,continuous(plan));
    }

    /**
     * 計画の希望日時に対する補正案を作る。手動完了値は明示許可がない限り上書きしない。
     * 補正後も必ずPlanningの差分確認画面で利用者に提示する。
     */
    public static MachineWorkCalendar.Schedule apply(Connection c, Map<String,String> plan,
                                                       boolean overwriteManual) throws SQLException {
        var suggestion = calculate(c, plan);
        if (suggestion == null) return null;
        LocalDateTime desired = suggestion.desired();
        if (!desired.equals(suggestion.start())) {
            plan.put("start_date", suggestion.start().toLocalDate().toString());
            plan.put("start_time", suggestion.start().toLocalTime().toString());
        }
        boolean hasManual = plan.get("manual_end_date") != null || plan.get("manual_end_time") != null;
        if (hasManual && !overwriteManual) return suggestion;
        String prefix = hasManual ? "manual_end" : "calculated_end";
        plan.put(prefix + "_date", suggestion.end().toLocalDate().toString());
        plan.put(prefix + "_time", suggestion.end().toLocalTime().toString());
        return suggestion;
    }

    /** 実際のﾌﾟﾚﾋﾞｭｰ・ｶﾞﾝﾄ両方に返す日本語の日時根拠。 */
    public static Map<String,Object> detail(Connection c, Map<String,String> plan,
                                            LocalDateTime requested) throws SQLException {
        Map<String,Object> result = new LinkedHashMap<>();
        LocalDateTime start = PlanningService.start(plan), end = PlanningService.end(plan);
        if (start == null || end == null || !end.isAfter(start)) return result;
        boolean runningAll = continuous(plan);
        List<MachineWorkCalendar.Window> active = PlanningAvailabilityService.runningWindows(c,plan,start,end);
        long running = active.stream().mapToLong(w -> ChronoUnit.MINUTES.between(w.start(), w.end())).sum();
        long stopped = ChronoUnit.MINUTES.between(start, end) - running;
        result.put("start", start.toString());
        result.put("end", end.toString());
        result.put("requested", requested == null ? start.toString() : requested.toString());
        result.put("workMinutes", running);
        result.put("stoppedMinutes", stopped);
        result.put("continuous", runningAll);
        result.put("segments", active.stream().map(w -> Map.of("start",w.start().toString(),"end",w.end().toString())).toList());
        // 手動日時を変更せずに提出した場合も、保存前画面へ実際の開始候補を提示する。
        // 入力値はここで上書きせず、利用者が補正を選んで再ﾌﾟﾚﾋﾞｭｰする。
        if (minutes(plan) != null) {
            var candidate = PlanningAvailabilityService.schedule(c,plan,start,minutes(plan),runningAll);
            if (!candidate.start().equals(start) || !candidate.end().equals(end)) {
                result.put("suggestedStart", candidate.start().toString());
                result.put("suggestedEnd", candidate.end().toString());
                result.put("message", "休日・設備の非稼働時間に合わせた変更案があります。手動日時は未変更です。補正を選び再確認してください。");
                return result;
            }
        }
        if (requested != null && !requested.equals(start)) {
            // 年月日と時分を日本語で明記し、希望日時から変わった理由を担当者が理解できるようにする。
            String reason = FactoryCalendarPolicy.load(c).holidays(c,requested.toLocalDate(),requested.toLocalDate())
                    .contains(requested.toLocalDate())
                    ? "登録休日" : "設備の非稼働時間または先行計画";
            var format = java.time.format.DateTimeFormatter.ofPattern("M月d日 H時mm分");
            result.put("message", reason + "のため " + requested.format(format) + " から " +
                    start.format(format) + " へ移動する案です（確定前）。");
        }
        else if (stopped > 0)
            result.put("message", "休日・非稼働時間は停止して稼働時間のみを集計します。停止 " + stopped + " 分");
        else result.put("message", runningAll ? "管理者許可による連続運転" : "稼働時間内です");
        return result;
    }

    /** 既存計画の状態や表示順だけの修正では過去の日時を再評価しない。 */
    public static boolean scheduleChanged(Change change) {
        if (change.delete()) return false;
        if (change.before() == null) return true;
        Map<String,String> a = change.before(), b = change.after();
        if (b.get("_daily_override_date") != null) return true;
        for (String key : List.of("start_date","start_time","machine_code", "manual_hours",
                "calculated_hours","manual_end_date","manual_end_time","calculated_end_date",
                "calculated_end_time","holiday_operation"))
            if (!sameScheduleValue(key,a.get(key),b.get(key))) return true;
        return false;
    }

    /** DBの09:00:00と画面の09:00、43.000000と43は同じ日時・工数として判定する。 */
    private static boolean sameScheduleValue(String key,String before,String after) {
        if (Objects.equals(before,after)) return true;
        if ((before==null || before.isBlank()) && (after==null || after.isBlank())) return true;
        if (before==null || after==null || before.isBlank() || after.isBlank()) return false;
        try {
            if (key.endsWith("_time")) return LocalTime.parse(before).equals(LocalTime.parse(after));
            if (key.endsWith("_hours")) return new java.math.BigDecimal(before).compareTo(new java.math.BigDecimal(after))==0;
        } catch (RuntimeException ex) {
            // 不正な旧値は同一視せず、通常の入力検証へ渡す。
        }
        return false;
    }

    /**
     * 確定時にも同じ設備稼働ﾙｰﾙを再検証する。
     * 手動値に矛盾があれば無断変更せず、画面で再計算または管理者連続運転を選んでもらう。
     */
    public static void validate(Connection c, List<Change> changes, User user) throws SQLException {
        for (Change change : changes) {
            if (change.delete()) continue;
            Map<String,String> p = change.after();
            if (continuous(p) && !user.admin() && (change.before() == null || !continuous(change.before())))
                throw new IllegalArgumentException("休日中の連続運転は管理者のみ指定できます。");
            if (!scheduleChanged(change)) continue;
            LocalDateTime from = PlanningService.start(p), to = PlanningService.end(p);
            if (from == null) continue;
            // 工数・完了時刻が未入力でも登録休日を開始日に指定することはできない。
            // CONTINUOUSは休日を「跨ぐ」例外であり、「休日に開始する」例外ではない。
            Set<LocalDate> holidays = continuous(p)
                    ?FactoryCalendarPolicy.explicitHolidays(c,from.toLocalDate(),from.toLocalDate())
                    :FactoryCalendarPolicy.load(c).holidays(c,from.toLocalDate(),from.toLocalDate());
            if (holidays.contains(from.toLocalDate()))
                throw new IllegalArgumentException("登録休日 " + from.toLocalDate() +
                    " に計画を開始できません。翌稼働日を開始日に指定してください。");
            Long work = minutes(p);
            if (work == null || to == null) {
                if (!continuous(p) && PlanningAvailabilityService.windows(c,p,from,from.plusSeconds(1)).isEmpty())
                    throw new IllegalArgumentException("開始時刻 " + from +
                        " は設備の非稼働時間です。稼働時間帯を指定してください。");
                continue;
            }
            // 日付は工数に対して分精度で判定。分未満の端数は切り上げる。
            var expected = PlanningAvailabilityService.schedule(c,p,from,work,continuous(p));
            if (!expected.start().equals(from))
                throw new IllegalArgumentException("希望開始 " + from + " は休日または非稼働時間です。候補 " +
                        expected.start() + " へ変更するか、管理者に連続運転を相談してください。");
            if (!expected.end().equals(to))
                throw new IllegalArgumentException("指定の完了日時 " + to + " は工数 " + work + "分を休日停止で消化した結果 " +
                        expected.end() + " と一致しません。手動日時を保持したまま再計算案を確認してください。");
        }
    }

    /** ｶﾞﾝﾄ表示の稼働区間。表示期間内だけを計算し、計画件数に比例するDB問い合わせを避ける。 */
    public static Map<String,Object> ganttCalendar(Connection c, List<Map<String,String>> plans,
                                                    LocalDate firstDay, int days) throws SQLException {
        LocalDateTime from = firstDay.atStartOfDay(), to = firstDay.plusDays(days).atStartOfDay();
        Set<String> machines = new HashSet<>();
        Map<String,Object> machineWindows = new LinkedHashMap<>(), schedules = new LinkedHashMap<>();
        Map<String,Object> machineDowntimes = new LinkedHashMap<>();
        for (Map<String,String> plan : plans) {
            String machine = plan.get("machine_code");
            if (machine == null || machine.isBlank()) continue;
            if (machines.add(machine)) {
                // 設備背景も工場・設備の非稼働と停止を反映し、計画ﾊﾞｰと食い違わせない。
                List<Map<String,String>> machineSegments = PlanningAvailabilityService.windows(c,
                        Map.of("machine_code",machine),from,to)
                        .stream().map(w -> Map.of("start",w.start().toString(),"end",w.end().toString())).toList();
                machineWindows.put(machine,machineSegments);
                // 設備停止の時間帯は曜日ｼﾌﾄとは別に描画。休日背景の上でも理由が分かるようにする。
                List<Map<String,String>> stops = new ArrayList<>();
                try (var ps=c.prepareStatement("SELECT start_at,end_at,reason FROM equipment_downtimes " +
                        "WHERE machine_code=? AND start_at<? AND end_at>? ORDER BY start_at LIMIT 300")) {
                    ps.setString(1,machine);ps.setTimestamp(2,Timestamp.valueOf(to));
                    ps.setTimestamp(3,Timestamp.valueOf(from));
                    try(var rs=ps.executeQuery()) {
                        while(rs.next()) stops.add(Map.of("start",rs.getTimestamp(1).toLocalDateTime().toString(),
                                "end",rs.getTimestamp(2).toLocalDateTime().toString(),"reason",rs.getString(3)));
                    }
                }
                machineDowntimes.put(machine,stops);
            }
            LocalDateTime start = PlanningService.start(plan), end = PlanningService.end(plan);
            if (start == null || end == null || !end.isAfter(start)) continue;
            LocalDateTime visibleStart = start.isBefore(from) ? from : start;
            LocalDateTime visibleEnd = end.isAfter(to) ? to : end;
            if (!visibleEnd.isAfter(visibleStart)) continue;
            List<MachineWorkCalendar.Window> active =
                    PlanningAvailabilityService.runningWindows(c,plan,visibleStart,visibleEnd);
            long minutes = active.stream().mapToLong(w -> ChronoUnit.MINUTES.between(w.start(),w.end())).sum();
            Map<String,Object> info = new LinkedHashMap<>();
            info.put("segments", active.stream().map(w -> Map.of("start",w.start().toString(),"end",w.end().toString())).toList());
            info.put("visibleWorkingMinutes", minutes);
            info.put("visibleStoppedMinutes", ChronoUnit.MINUTES.between(visibleStart,visibleEnd)-minutes);
            info.put("operation",continuous(plan)?"CONTINUOUS":"STOP");
            schedules.put(plan.get("id"), info);
        }
        Map<String,List<Map<String,String>>> adjustedDays=new LinkedHashMap<>();
        try(var p=c.prepareStatement("SELECT plan_id,work_date,work_minutes FROM planning_daily_overrides " +
                "WHERE work_date>=? AND work_date<? ORDER BY work_date LIMIT 20001")) {
            p.setDate(1,java.sql.Date.valueOf(firstDay.minusDays(1)));
            p.setDate(2,java.sql.Date.valueOf(firstDay.plusDays(days+1)));
            try(var rs=p.executeQuery()) {int count=0;while(rs.next()) {
                if(++count>20000)throw new IllegalArgumentException("日別調整の表示件数が多すぎます。");
                adjustedDays.computeIfAbsent(rs.getString(1),unused->new ArrayList<>()).add(Map.of(
                        "date",rs.getDate(2).toLocalDate().toString(),"minutes",Integer.toString(rs.getInt(3))));
            }}
        }
        return Map.of("schedules",schedules,"machineWindows",machineWindows,
                "machineDowntimes",machineDowntimes,"adjustedDays",adjustedDays);
    }

    /**
     * ﾄﾞﾗｯｸﾞ／明示的な「空き枠へ」操作で共通使用する候補探し。
     * 休日・非稼働→既存予定の順に衝突を解決し、候補が移った場合も全工数を再計算する。
     */
    public static Map<String,String> snap(Connection c,String machine,LocalDateTime desired,long minutes,
                                          Long excludedId, boolean continuous) throws Exception {
        List<Map<String,String>> rows = new RecordDAO().list(c,PLAN,"",0,10001);
        if(rows.size()>10000)throw new IllegalArgumentException("計画件数が多すぎます。期間を絞ってください。");
        // 既存計画の個別設定を保持し、設備だけ候補先へ変更する。新規は工場・設備設定を適用する。
        Map<String,String> candidate=new LinkedHashMap<>();
        if(excludedId!=null)for(var row:rows)if(Long.toString(excludedId).equals(row.get("id"))) {
            candidate.putAll(row);break;
        }
        candidate.put("machine_code",machine);
        candidate.put("holiday_operation",continuous?"CONTINUOUS":"STOP");
        // 登録設備停止も候補検索から除外する。停止区間は計画と異なり生産工数へ加算しない。
        List<MachineWorkCalendar.Window> downtimes = new ArrayList<>();
        if(continuous)try (var ps=c.prepareStatement("SELECT start_at,end_at FROM equipment_downtimes WHERE machine_code=? AND end_at>=? ORDER BY start_at")) {
            ps.setString(1,machine); ps.setTimestamp(2,Timestamp.valueOf(desired));
            try(var rs=ps.executeQuery()) {
                while(rs.next()) downtimes.add(new MachineWorkCalendar.Window(
                        rs.getTimestamp(1).toLocalDateTime(),rs.getTimestamp(2).toLocalDateTime()));
            }
        }
        LocalDateTime cursor=desired;
        MachineWorkCalendar.Schedule schedule=null;
        for(int attempt=0;attempt<rows.size()+2;attempt++) {
            schedule=PlanningAvailabilityService.schedule(c,candidate,cursor,minutes,continuous);
            LocalDateTime finish=schedule.end(), obstacle=null;
            for(Map<String,String> row:rows) {
                if(excludedId!=null && Long.toString(excludedId).equals(row.get("id")))continue;
                if(!machine.equals(row.get("machine_code")))continue;
                LocalDateTime begin=PlanningService.start(row),end=PlanningService.end(row);
                if(begin!=null && end!=null && schedule.start().isBefore(end) && begin.isBefore(finish))
                    if(obstacle==null || end.isAfter(obstacle))obstacle=end;
            }
            for(var shutdown:downtimes) {
                // 停止中の予定時間だけが当たる場合は予定を移動させない。
                boolean actuallyClashes=schedule.running().stream().anyMatch(run ->
                        run.start().isBefore(shutdown.end()) && shutdown.start().isBefore(run.end()));
                if (actuallyClashes && (obstacle==null || shutdown.end().isAfter(obstacle))) obstacle=shutdown.end();
            }
            if(obstacle==null)break;
            cursor=obstacle;
            schedule=null;
        }
        if(schedule==null)throw new IllegalArgumentException("指定設備に重複しない稼働枠を確保できませんでした。");
        return Map.of("requested",desired.toString(),"start",schedule.start().toString(),
                "end",schedule.end().toString(),"reason",schedule.start().equals(desired)?"変更なし":
                "休日・非稼働時間・他の計画を避けて候補を提示しました（未保存）");
    }

    /**
     * 休日変更後の影響調査。未着手・実績なし・非固定の計画だけを再計算候補とする。
     * このAPIは参照専用であり、休日の保存を契機に計画を変更しない。
     */
    public static Map<String,Object> impacts(Connection c, LocalDate holidayDate) throws Exception {
        var records = new RecordDAO().list(c, PLAN, "", 0, 10001);
        if (records.size() > 10000)
            throw new IllegalArgumentException("計画が1万件を超えています。影響確認の対象を絞ってください。");
        Set<String> locked = new HashSet<>(), actuals = new HashSet<>();
        try (var s=c.createStatement(); var rs=s.executeQuery("SELECT plan_id FROM plan_locks")) {
            while(rs.next())locked.add(rs.getString(1));
        }
        try (var s=c.createStatement(); var rs=s.executeQuery("SELECT DISTINCT plan_id FROM production_actual_links")) {
            while(rs.next())actuals.add(rs.getString(1));
        }
        List<Map<String,Object>> results = new ArrayList<>();
        int total = 0, auxiliary = 0, continuousCount = 0;
        for (Map<String,String> p : records) {
            LocalDateTime a=PlanningService.start(p), b=PlanningService.end(p);
            if (a == null || b == null || !b.isAfter(holidayDate.atStartOfDay()) || !a.isBefore(holidayDate.plusDays(2).atStartOfDay())) continue;
            // 付帯作業と連続運転は自動再計算の対象外だが、確認漏れを防ぐため件数を返す。
            if (!"生産".equals(Objects.toString(p.get("work_type"),"生産"))) { auxiliary++; continue; }
            if (continuous(p)) { continuousCount++; continue; }
            total++;
            if (results.size() >= 300) continue;
            String id=p.get("id");
            boolean eligible="未着手".equals(p.get("status")) && !locked.contains(id) && !actuals.contains(id);
            // 開始日以外に休日を追加する場合も影響する可能性があるため必ず一覧に含める。
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("id",id); row.put("version",p.get("version"));
            row.put("name",p.get("display_name"));row.put("machine",p.get("machine_code"));
            row.put("oldStart",a.toString()); row.put("oldEnd",b.toString()); row.put("eligible",eligible);
            row.put("reason",eligible?"未着手：再計算候補":"稼働中・完了・固定または実績あり：自動変更不可");
            if (eligible && minutes(p)!=null) {
                try {
                    var candidate=calculate(c,p);
                    row.put("suggestedStart",candidate.start().toString());
                    row.put("suggestedEnd",candidate.end().toString());
                }
                catch (IllegalArgumentException ex){row.put("reason",ex.getMessage());}
            }
            results.add(row);
        }
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("rows", results);
        response.put("total", total);
        response.put("truncated", total > results.size());
        response.put("excludedAuxiliary", auxiliary);
        response.put("excludedContinuous", continuousCount);
        return response;
    }

    public static Proposal recalculate(Connection c,long id,long version) throws Exception {
        Map<String,String> original=new RecordDAO().find(c,PLAN,id);
        if (!Long.toString(version).equals(original.get("version")))
            throw new IllegalArgumentException("計画の版が変わりました。再読込してください。");
        if (!"未着手".equals(original.get("status")))
            throw new IllegalArgumentException("未着手の計画のみ再計算可能です。");
        try(var ps=c.prepareStatement("SELECT plan_id FROM plan_locks WHERE plan_id=? UNION SELECT plan_id FROM production_actual_links WHERE plan_id=?")) {
            ps.setLong(1,id);ps.setLong(2,id);
            try(var rs=ps.executeQuery()) {if(rs.next())throw new IllegalArgumentException("固定済みまたは実績のある計画は再計算できません。");}
        }
        var updated=new LinkedHashMap<>(original);
        if(minutes(original)==null)throw new IllegalArgumentException("工数が未設定です。計画ﾌｫｰﾑで先に設定してください。");
        apply(c,updated,true);
        // 手動日付を更新する場合でも、保存前に旧値と新値を比較して確定する。
        return new Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,
                List.of(new Change(original,updated,false)));
    }
}
