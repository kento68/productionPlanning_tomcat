package service;

import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.google.gson.Gson;
import dao.RecordDAO;
import model.Entity;
import model.PlanningEdit.Change;
import model.User;

/**
 * 休日の追加を保存するﾄﾗﾝｻﾞｸｼｮﾝ内で、未着手の計画と同一設備の後続を繰り下げる。
 * 固定・実績あり・着手済みは変更せず、移動が必要なら休日登録全体をﾛｰﾙﾊﾞｯｸする。
 * 実工数と登録済み計画の保持を優先し、休日解除でも未着手計画だけを再計算する。
 */
public final class HolidayRescheduleService {
    private static final Entity PLAN = Entity.byRoute("Plans");
    private static final Gson JSON = new Gson();
    private HolidayRescheduleService() {}

    private static boolean intersects(LocalDateTime start, LocalDateTime end, Set<LocalDate> added) {
        for (LocalDate day : added)
            if (start.isBefore(day.plusDays(1).atStartOfDay()) && end.isAfter(day.atStartOfDay())) return true;
        return false;
    }
    private static void stamp(Map<String,String> row, String date, String time, LocalDateTime value) {
        row.put(date, value.toLocalDate().toString());
        row.put(time, value.toLocalTime().toString());
    }
    private static List<MachineWorkCalendar.Window> downtimes(Connection c,String machine) throws SQLException {
        var list=new ArrayList<MachineWorkCalendar.Window>();
        try(var ps=c.prepareStatement("SELECT start_at,end_at FROM equipment_downtimes WHERE machine_code=? ORDER BY start_at")) {
            ps.setString(1,machine);
            try(var rs=ps.executeQuery()) {
                while(rs.next())list.add(new MachineWorkCalendar.Window(
                        rs.getTimestamp(1).toLocalDateTime(),rs.getTimestamp(2).toLocalDateTime()));
            }
        }
        return list;
    }
    private static MachineWorkCalendar.Schedule avoidShutdowns(Connection c,Map<String,String> plan,
            List<MachineWorkCalendar.Window> stops,LocalDateTime proposed,long minutes) throws SQLException {
        boolean continuous=HolidayPlanService.continuous(plan);
        LocalDateTime cursor=proposed;
        for(int attempt=0;attempt<=stops.size()+2;attempt++) {
            var scheduled=PlanningAvailabilityService.schedule(c,plan,cursor,minutes,continuous);
            // 通常運転では停止を既に控除済み。連続運転だけ停止との交差を別途確認する。
            if(!continuous)return scheduled;
            LocalDateTime blocked=null;
            for(var stop:stops){
                boolean clashes=scheduled.running().stream().anyMatch(w ->
                        w.start().isBefore(stop.end()) && stop.start().isBefore(w.end()));
                if(clashes && (blocked==null||blocked.isBefore(stop.end())))blocked=stop.end();
            }
            if(blocked==null)return scheduled;
            if(!blocked.isAfter(cursor))throw new IllegalArgumentException("設備停止区間を迂回できません。");
            cursor=blocked;
        }
        throw new IllegalArgumentException("設備停止を避けた稼働枠が見つかりません。");
    }

    /** 終了日時がない下書きも、休日開始禁止から漏らさない。 */
    static void rejectIncompleteHolidayStart(Map<String,String> plan,Set<LocalDate> newlyAdded) {
        LocalDateTime from=PlanningService.start(plan);
        if(from!=null && PlanningService.end(plan)==null && newlyAdded.contains(from.toLocalDate()))
            throw new IllegalArgumentException("計画ID "+plan.get("id")+
                    " は新しい休日に開始しますが、完了日時が未設定です。計画を確認してから休日を登録してください。");
    }

    /** 同一DB接続・同一ﾄﾗﾝｻﾞｸｼｮﾝで実行。休日の追加がない場合は変更しない。 */
    public static int shift(Connection c, Set<LocalDate> newlyAdded, User user) throws Exception {
        return recalculate(c,newlyAdded,newlyAdded,user);
    }

    /** 登録・解除の両方を再計算する。開始禁止の検査は追加日にだけ適用する。 */
    public static int recalculate(Connection c, Set<LocalDate> changedDays,
                                  Set<LocalDate> newlyAdded, User user) throws Exception {
        if(changedDays==null||changedDays.isEmpty())return 0;
        if(newlyAdded==null)newlyAdded=Set.of();
        // 休日更新と計画更新を同一ﾄﾗﾝｻﾞｸｼｮﾝに閉じ、途中失敗時は両方ﾛｰﾙﾊﾞｯｸ。
        try(var ps=c.prepareStatement("SELECT id FROM production_plans WHERE deleted=0 ORDER BY id FOR UPDATE")) {
            try(var rs=ps.executeQuery()){while(rs.next())rs.getLong(1);}
        }
        List<Map<String,String>> all=new RecordDAO().list(c,PLAN,"",0,10001);
        if(all.size()>10000)throw new IllegalArgumentException("休日変更時の計画が1万件を超えています。");
        Set<String> guarded=new HashSet<>();
        try(var ps=c.prepareStatement("SELECT CAST(plan_id AS CHAR) FROM plan_locks UNION SELECT CAST(plan_id AS CHAR) FROM production_actual_links " +
                "UNION SELECT CAST(plan_id AS CHAR) FROM daily_board_entries WHERE plan_id IS NOT NULL");
                var rs=ps.executeQuery()) {
            while(rs.next())guarded.add(rs.getString(1));
        }
        Map<String,List<Map<String,String>>> machines=new TreeMap<>();
        for(var p:all) {
            LocalDateTime planStart,planEnd;
            try {
                planStart=PlanningService.start(p);
                planEnd=PlanningService.end(p);
            } catch (DateTimeException ex) {
                throw new IllegalArgumentException("計画ID "+p.get("id")+
                        " の開始・完了日時が不正です。日時を修正してから休日を登録してください。",ex);
            }
            if(planStart==null)continue;
            // 工数や完了日時を推測できない下書きは登録前に補正を求める。
            if(planEnd==null)continue;
            String machine=Objects.toString(p.get("machine_code"),"").trim();
            // 設備未設定の旧計画をTreeMapへ入れると内部ｴﾗｰになるため、対象を明示して登録を止める。
            if(machine.isEmpty())continue;
            machines.computeIfAbsent(machine,k->new ArrayList<>()).add(p);
        }
        List<Change> changes=new ArrayList<>();
        for(var entry:machines.entrySet()) {
            var same=entry.getValue();
            same.sort(Comparator.comparing(PlanningService::start).thenComparingLong(p->Long.parseLong(p.get("id"))));
            var stops=downtimes(c,entry.getKey());
            LocalDateTime tail=null;
            boolean cascading=false;
            for(var old:same) {
                LocalDateTime begin=PlanningService.start(old),end=PlanningService.end(old);
                if(!end.isAfter(begin))continue;
                boolean continuous=HolidayPlanService.continuous(old);
                // 連続運転は休日を跨ぐことが許可されるが、休日当日の新規開始は禁止。
                boolean hit=(intersects(begin,end,changedDays) && !continuous)
                        || newlyAdded.contains(begin.toLocalDate());
                if(!cascading && !hit)continue;
                if(!"未着手".equals(old.get("status")) || guarded.contains(old.get("id")) ||
                        old.get("manual_end_date")!=null || old.get("manual_end_time")!=null){
                    // 保護計画は日時を保持する。後続への無断連鎖もここで止める。
                    cascading=false;tail=null;continue;
                }
                LocalDateTime desired=cascading && tail!=null && tail.isAfter(begin)?tail:begin;
                Long working=HolidayPlanService.minutes(old);
                if(working==null)throw new IllegalArgumentException("計画ID "+old.get("id")+
                        " は工数未設定のため休日補正できません。工数を入力してから休日を登録してください。");
                var candidate=avoidShutdowns(c,old,stops,desired,working);
                boolean changed=!candidate.start().equals(begin)||!candidate.end().equals(end);
                if(changed) {
                    var next=new LinkedHashMap<>(old);
                    stamp(next,"start_date","start_time",candidate.start());
                    boolean manual=old.get("manual_end_date")!=null||old.get("manual_end_time")!=null;
                    stamp(next,manual?"manual_end_date":"calculated_end_date",
                            manual?"manual_end_time":"calculated_end_time",candidate.end());
                    changes.add(new Change(old,next,false));
                    if(changes.size()>1000)
                        throw new IllegalArgumentException("休日変更の補正対象が1000件を超えています。期間を分けて登録してください。");
                }
                // 変更されない既存の空き時間はそのまま維持し、衝突した後続のみ繰り下げる。
                // 十分な空きがあり、この行自体に休日追加の影響がなければ連鎖を終了する。
                if(hit||changed)cascading=true;
                if(cascading)tail=candidate.end();
                if(!hit && !changed && !desired.isAfter(begin)) {
                    cascading=false;
                    tail=null;
                }
            }
        }
        if(changes.isEmpty())return 0;
        // 作業表の作業者割当は日付・分単位で保存される。計画だけを移して
        // 古い日の割当を孤立させないため、割当がある計画は手動調整を依頼する。
        // 作業表ﾃｰﾌﾞﾙ未導入の環境ではこの確認自体を省略する。
        try(var ps=c.prepareStatement("SELECT plan_id FROM daily_board_entries WHERE plan_id=? LIMIT 1")) {
            for(var change:changes) {
                ps.setLong(1,Long.parseLong(change.before().get("id")));
                try(var rs=ps.executeQuery()) {
                    if(rs.next())throw new IllegalArgumentException("計画ID "+change.before().get("id")+
                            " には作業者・付帯作業の割当があります。孤立を防ぐため休日の自動変更を中止しました。割当を確認してから再度休日登録してください。");
                }
            }
        } catch(SQLException ex) {
            // 1146: ﾃｰﾌﾞﾙが存在しない（作業表機能未導入）の場合だけ無視する。
            if(ex.getErrorCode()!=1146)throw ex;
        }
        // 通常の計画確定と同じｶﾚﾝﾀﾞｰ・設備重複・金型・停止区間ﾙｰﾙで再検証する。
        HolidayPlanService.validate(c,changes,user);
        new PlanningService().checkedOverlapSignature(c,changes,user);
        AdvancedPlanningService.checkLocks(c,changes);
        AdvancedPlanningService.checkMoldsAndDowntimes(c,changes);
        try(var ps=c.prepareStatement("UPDATE production_plans SET start_date=?,start_time=?,"+
                "manual_end_date=?,manual_end_time=?,calculated_end_date=?,calculated_end_time=?,"+
                "version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP " +
                "WHERE id=? AND version=? AND deleted=0")) {
            for(var change:changes){
                var old=change.before();var p=change.after();
                ps.setDate(1,java.sql.Date.valueOf(p.get("start_date")));
                ps.setTime(2,Time.valueOf(p.get("start_time")));
                if(p.get("manual_end_date")==null)ps.setNull(3,Types.DATE);
                else ps.setDate(3,java.sql.Date.valueOf(p.get("manual_end_date")));
                if(p.get("manual_end_time")==null)ps.setNull(4,Types.TIME);
                else ps.setTime(4,Time.valueOf(p.get("manual_end_time")));
                if(p.get("calculated_end_date")==null)ps.setNull(5,Types.DATE);
                else ps.setDate(5,java.sql.Date.valueOf(p.get("calculated_end_date")));
                if(p.get("calculated_end_time")==null)ps.setNull(6,Types.TIME);
                else ps.setTime(6,Time.valueOf(p.get("calculated_end_time")));
                ps.setString(7,user.id());ps.setLong(8,Long.parseLong(p.get("id")));
                ps.setLong(9,Long.parseLong(old.get("version")));
                if(ps.executeUpdate()!=1)throw new IllegalArgumentException("計画の更新競合を検出しました。再読込してください。");
                RecordDAO.audit(c,user,"production_plans",Long.parseLong(p.get("id")),"HOLIDAY_SHIFT",
                        JSON.toJson(Map.of("oldStart",PlanningService.start(old).toString(),
                        "oldEnd",PlanningService.end(old).toString(),
                        "newStart",PlanningService.start(p).toString(),
                        "newEnd",PlanningService.end(p).toString(),"source","holiday-calendar")));
            }
        }
        return changes.size();
    }
}
