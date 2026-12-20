package service;

import java.sql.*;
import java.time.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import com.google.gson.Gson;
import dao.RecordDAO;
import model.PlanningEdit.Change;
import model.User;
import util.Database;

/** 工場ｶﾚﾝﾀﾞｰ変更を既存計画へ適用する前に差分を検査し、確認後だけ版付きで保存する。 */
public final class CalendarReplanService {
    public record Row(String id,String machine,String name,String beforeStart,String beforeEnd,
                      String afterStart,String afterEnd) { }
    public record Preview(String fingerprint,List<Row> changes,int protectedCount,int uncalculableCount,
                          List<String> overlapDetails) { }
    private record Evaluation(Preview preview,List<Change> changes) { }
    private static final Gson JSON=new Gson();
    private CalendarReplanService(){ }

    private static String fingerprint(Connection c,String source) throws Exception {
        StringBuilder value=new StringBuilder(source);
        try(PreparedStatement p=c.prepareStatement("SELECT setting_key,setting_value,version FROM app_settings " +
                "WHERE deleted=0 AND setting_key LIKE 'calendar.%' ORDER BY setting_key");ResultSet rs=p.executeQuery()){
            while(rs.next())value.append('|').append(rs.getString(1)).append('=').append(rs.getString(2))
                    .append(':').append(rs.getLong(3));
        }
        // 件数・最終更新秒だけでは同秒の入替えを見逃すため、設定行の値を指紋に含める。
        for(String table:List.of("factory_holidays","factory_calendar_exceptions","factory_calendar_stops",
                "machine_operating_hours","equipment_downtimes",
                "planning_nonworking_windows","planning_daily_overrides")){
            try(PreparedStatement p=c.prepareStatement("SELECT * FROM "+table+" ORDER BY id LIMIT 10001");
                    ResultSet rs=p.executeQuery()){
                int count=0;ResultSetMetaData columns=rs.getMetaData();
                while(rs.next()){
                    if(++count>10000)throw new IllegalArgumentException("稼働設定が1万件を超えています。期間を指定してください。");
                    for(int i=1;i<=columns.getColumnCount();i++)
                        value.append('|').append(table).append('.').append(columns.getColumnName(i))
                                .append('=').append(rs.getString(i));
                }
            }
        }
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(hash);
    }

    private static Set<String> guarded(Connection c) throws SQLException {
        Set<String> result=new HashSet<>();
        try(PreparedStatement p=c.prepareStatement("SELECT CAST(plan_id AS CHAR) FROM plan_locks " +
                "UNION SELECT CAST(plan_id AS CHAR) FROM production_actual_links " +
                "UNION SELECT CAST(plan_id AS CHAR) FROM daily_board_entries WHERE plan_id IS NOT NULL");
                ResultSet rs=p.executeQuery()){
            while(rs.next())result.add(rs.getString(1));
        }
        return result;
    }

    private static boolean intersects(Map<String,String> plan,LocalDate date){
        if(date==null)return true;
        LocalDateTime start=PlanningService.start(plan),end=PlanningService.end(plan);
        return start!=null && (end==null || end.isAfter(date.atStartOfDay())) &&
                start.isBefore(date.plusDays(2).atStartOfDay());
    }

    private static Evaluation evaluate(Connection c,LocalDate date,User actor,boolean lock) throws Exception {
        List<Map<String,String>> plans=new ArrayList<>();
        String sql="SELECT * FROM production_plans WHERE deleted=0 ORDER BY id LIMIT 10001"+(lock?" FOR UPDATE":"");
        try(PreparedStatement p=c.prepareStatement(sql);ResultSet rs=p.executeQuery()){
            while(rs.next())plans.add(RecordDAO.row(rs));
        }
        if(plans.size()>10000)throw new IllegalArgumentException("計画が1万件を超えています。期間を指定してください。");
        Set<String> guards=guarded(c),protectedSets=new HashSet<>(),protectedGroups=new HashSet<>();
        for(Map<String,String> plan:plans){
            boolean protectedRow=!"未着手".equals(plan.get("status"))||guards.contains(plan.get("id"))||
                    plan.get("manual_end_date")!=null||plan.get("manual_end_time")!=null;
            if(protectedRow){
                String set=plan.get("lr_set_id"),group=plan.get("group_id");
                if(set!=null&&!set.isBlank())protectedSets.add(set);
                if(group!=null&&!group.isBlank())protectedGroups.add(group);
            }
        }
        List<Change> changes=new ArrayList<>();List<Row> rows=new ArrayList<>();
        int protectedCount=0,uncalculable=0;
        StringBuilder signature=new StringBuilder();
        for(Map<String,String> before:plans){
            if(!intersects(before,date))continue;
            String id=before.get("id"),set=before.get("lr_set_id"),group=before.get("group_id");
            boolean protectedRow=!"未着手".equals(before.get("status"))||guards.contains(id)||
                    before.get("manual_end_date")!=null||before.get("manual_end_time")!=null||
                    set!=null&&protectedSets.contains(set)||group!=null&&protectedGroups.contains(group);
            signature.append(id).append(':').append(before.get("version")).append(':').append(protectedRow).append(';');
            if(protectedRow){protectedCount++;continue;}
            LocalDateTime start=PlanningService.start(before),oldEnd=PlanningService.end(before);
            if(start==null||oldEnd==null||HolidayPlanService.minutes(before)==null){uncalculable++;continue;}
            MachineWorkCalendar.Schedule schedule;
            try{schedule=HolidayPlanService.calculate(c,before);}
            catch(IllegalArgumentException ex){uncalculable++;continue;}
            if(schedule==null||start.equals(schedule.start())&&oldEnd.equals(schedule.end()))continue;
            Map<String,String> after=new LinkedHashMap<>(before);
            after.put("start_date",schedule.start().toLocalDate().toString());
            after.put("start_time",schedule.start().toLocalTime().toString());
            after.put("calculated_end_date",schedule.end().toLocalDate().toString());
            after.put("calculated_end_time",schedule.end().toLocalTime().toString());
            changes.add(new Change(before,after,false));
            rows.add(new Row(id,Objects.toString(before.get("machine_code"),""),
                    Objects.toString(before.get("display_name"),""),start.toString(),oldEnd.toString(),
                    schedule.start().toString(),schedule.end().toString()));
            signature.append(schedule.start()).append('/').append(schedule.end()).append(';');
            if(changes.size()>1000)throw new IllegalArgumentException("変更案が1000件を超えています。期間を絞ってください。");
        }
        String overlaps=changes.isEmpty()?"":new PlanningService().checkedOverlapSignature(c,changes,actor);
        List<String> details=overlaps.isBlank()?List.of():Arrays.asList(overlaps.split("\n"));
        return new Evaluation(new Preview(fingerprint(c,signature.toString()),List.copyOf(rows),protectedCount,uncalculable,
                List.copyOf(details)),changes);
    }

    public static Preview preview(LocalDate date,User actor) throws Exception {
        try(Connection c=Database.open()){return evaluate(c,date,actor,false).preview();}
    }

    /** 対象・版・補正結果を再評価し、確認後に変化していた場合は一件も保存しない。 */
    public static Preview apply(LocalDate date,String fingerprint,User actor) throws Exception {
        return Database.transaction(c->{
            Evaluation checked=evaluate(c,date,actor,true);
            if(!checked.preview().fingerprint().equals(fingerprint))
                throw new IllegalArgumentException("計画またはｶﾚﾝﾀﾞｰの状態が変わりました。影響確認をやり直してください。");
            HolidayPlanService.validate(c,checked.changes(),actor);
            try(PreparedStatement p=c.prepareStatement("UPDATE production_plans SET start_date=?,start_time=?," +
                    "calculated_end_date=?,calculated_end_time=?,version=version+1,updated_by=?," +
                    "updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")){
                for(Change change:checked.changes()){
                    Map<String,String> before=change.before(),after=change.after();
                    p.setDate(1,java.sql.Date.valueOf(after.get("start_date")));
                    p.setTime(2,Time.valueOf(after.get("start_time")));
                    p.setDate(3,java.sql.Date.valueOf(after.get("calculated_end_date")));
                    p.setTime(4,Time.valueOf(after.get("calculated_end_time")));
                    p.setString(5,actor.id());p.setLong(6,Long.parseLong(before.get("id")));
                    p.setLong(7,Long.parseLong(before.get("version")));
                    if(p.executeUpdate()!=1)throw new IllegalArgumentException("計画が更新されています。再確認してください。");
                    RecordDAO.audit(c,actor,"production_plans",Long.parseLong(before.get("id")),"CALENDAR_SHIFT",
                            JSON.toJson(Map.of("beforeStart",PlanningService.start(before).toString(),
                                    "afterStart",PlanningService.start(after).toString(),
                                    "beforeEnd",PlanningService.end(before).toString(),
                                    "afterEnd",PlanningService.end(after).toString())));
                }
            }
            return checked.preview();
        });
    }
}
