package service;

import java.math.*;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dao.RecordDAO;
import model.Entity;
import model.PlanningEdit.*;
import util.Inputs;

/**
 * ==================================================
 * ① 計画高度化：差分のﾌﾟﾚﾋﾞｭｰだけを返す
 * 計画ﾛｯｸ・金型重複・停止区間は保存直前にも検査する。
 * 自動調整は確定済みや稼働中の計画を勝手に分割しない。
 * ==================================================
 */
public final class AdvancedPlanningService {
    private static final Entity PLAN = Entity.byRoute("Plans");
    private final RecordDAO dao = new RecordDAO();

    private static Proposal proposal(List<Change> changes) {
        if (changes.isEmpty() || changes.size() > 100)
            throw new IllegalArgumentException("変更対象は1～100件で指定してください。");
        return new Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,changes);
    }

    public static boolean isProtected(Map<String,String> p) {
        return Set.of("完了", "進行中", "停止中").contains(Objects.toString(p.get("status"),""));
    }

    private static void setInterval(Map<String,String> v, LocalDateTime start, LocalDateTime end) {
        v.put("start_date",start.toLocalDate().toString());
        v.put("start_time",start.toLocalTime().toString());
        v.put("manual_end_date",end.toLocalDate().toString());
        v.put("manual_end_time",end.toLocalTime().toString());
        v.put("manual_hours",new BigDecimal(ChronoUnit.MINUTES.between(start,end)).divide(new BigDecimal(60),6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
    }

    /**
     * 新規計画を指定位置に挿入し、後続未開始計画を必要最小限後ろへずらす。
     * 同一設備のみ・更新版確認・計画固定確認は確定時に共通適用。
     */
    public Proposal insertAndShift(Connection c, Map<String,String> values, Map<String,String> old) throws SQLException {
        // 自動挿入も通常計画と同じ稼働ｶﾚﾝﾀﾞｰで終了を計算する。
        // 休日の開始は翌稼働日へ送り、途中の休日は実作業時間に含めない。
        if (HolidayPlanService.minutes(values) != null) HolidayPlanService.apply(c, values, true);
        LocalDateTime start=PlanningService.start(values), end=PlanningService.end(values);
        if (start==null || end==null || !end.isAfter(start))
            throw new IllegalArgumentException("後続自動調整には開始・完了日時が必要です。");
        String machine=values.get("machine_code");
        List<Map<String,String>> plans=dao.list(c,PLAN,"",0,10001);
        if (plans.size()>10000) throw new IllegalArgumentException("計画が1万件を超えています。");
        var same=plans.stream().filter(p->machine.equals(p.get("machine_code"))
                && (old==null || !Objects.equals(old.get("id"),p.get("id"))))
                .filter(p->PlanningService.start(p)!=null && PlanningService.end(p)!=null)
                .sorted(Comparator.comparing(PlanningService::start).thenComparing(p->p.get("id"))).toList();
        List<Change> changes = new ArrayList<>();
        changes.add(new Change(old,values,false));
        LocalDateTime cursor=end;
        for(var plan:same) {
            var a=PlanningService.start(plan);var b=PlanningService.end(plan);
            if(!b.isAfter(start))continue;
            if(a.isBefore(start) && b.isAfter(start))
                throw new IllegalArgumentException("挿入位置で稼働中の計画が跨っています。先に手動で計画を分割してください。");
            if (a.isBefore(cursor) && b.isAfter(start)) {
                if (isProtected(plan))
                    throw new IllegalArgumentException("完了済み・進行中の計画は自動繰り下げできません。");
                Map<String,String> next = new LinkedHashMap<>(plan);
                // 前工程の完了を開始候補とし、休日・設備非稼働中なら共通ｶﾚﾝﾀﾞｰで次枠に送る。
                // 元計画の手動工数は書き換えず、稼働時間に合わせて開始・完了日時を再算出する。
                if (HolidayPlanService.minutes(plan) != null) {
                    next.put("start_date", cursor.toLocalDate().toString());
                    next.put("start_time", cursor.toLocalTime().toString());
                    HolidayPlanService.apply(c, next, true);
                } else {
                    long shift = ChronoUnit.HOURS.between(a, cursor);
                    if (a.plusHours(shift).isBefore(cursor)) shift++;
                    next = PlanningService.shifted(plan, shift);
                }
                changes.add(new Change(plan,next,false));
                cursor=PlanningService.end(next);
            } else if(b.isAfter(cursor)) cursor=b;
            if(changes.size()>100)throw new IllegalArgumentException("繰り下げの対象は100件以内です。");
        }
        return proposal(changes);
    }

    /** 品目ﾏｽﾀに設定された段取工数から「型替え」を差し込み、後続の差分を返す。 */
    public Proposal autoSetup(Connection c,long id,long version) throws Exception {
        var selected=dao.find(c,PLAN,id);
        if (!Long.toString(version).equals(selected.get("version")))throw new IllegalArgumentException("計画が更新されました。");
        if (isProtected(selected))throw new IllegalArgumentException("進行中・完了済み計画の前には自動挿入できません。");
        if (selected.get("item_id")==null)throw new IllegalArgumentException("段取工数のある品目ﾏｽﾀを関連づけてください。");
        BigDecimal configured=null;
        try(var p=c.prepareStatement("SELECT setup_hours FROM item_masters WHERE id=? AND deleted=0")) {
            p.setLong(1,Inputs.id(selected.get("item_id")));
            try(var rs=p.executeQuery()) { if(rs.next())configured=rs.getBigDecimal(1); }
        }
        if(configured==null||configured.signum()<=0)
            throw new IllegalArgumentException("品目ﾏｽﾀの段取工数が未設定です。時間を登録するか、付帯作業を手動配置してください。");
        long hours=configured.setScale(0,RoundingMode.CEILING).longValueExact();
        if(hours<1||hours>168)throw new IllegalArgumentException("型替え工数は1～168時間の範囲にしてください。");
        LocalDateTime start=PlanningService.start(selected);
        if(start==null)throw new IllegalArgumentException("対象計画に開始日時を設定してください。");
        var values=new LinkedHashMap<String,String>();
        values.put("display_order",selected.get("display_order"));
        values.put("work_type","型替え");values.put("display_name","型替え / "+selected.get("display_name"));
        values.put("machine_code",selected.get("machine_code"));values.put("mold_code",selected.get("mold_code"));
        values.put("order_no",selected.get("order_no"));values.put("status","未着手");
        setInterval(values,start,start.plusHours(hours));
        var normalized=Inputs.validate(PLAN,values);
        normalized.put("manual_end_date",values.get("manual_end_date"));
        normalized.put("manual_end_time",values.get("manual_end_time"));
        PlanningService.validateInterval(normalized);
        return insertAndShift(c,normalized,null);
    }

    /**
     * 計画を指定日時で2件へ分割。製造数量の合計は変更せず、元計画の履歴を残す。
     */
    public Proposal split(Connection c,long id,long version,LocalDateTime cut) throws Exception {
        Map<String,String> before=dao.find(c,PLAN,id);
        if (!Long.toString(version).equals(before.get("version"))) throw new IllegalArgumentException("計画が更新されました。");
        if (!"生産".equals(Objects.toString(before.get("work_type"),"生産")))
            throw new IllegalArgumentException("付帯作業は分割対象外です。");
        if (isProtected(before))throw new IllegalArgumentException("完了済み・進行中の計画は手動で調整してください。");
        var a=PlanningService.start(before);var b=PlanningService.end(before);
        if(a==null||b==null||!cut.isAfter(a)||!cut.isBefore(b))
            throw new IllegalArgumentException("分割日時は開始と終了の間を指定してください。");
        if(cut.getMinute()!=0||cut.getSecond()!=0)throw new IllegalArgumentException("分割は1時間単位です。");
        Map<String,String> head=new LinkedHashMap<>(before), tail=new LinkedHashMap<>(before);
        setInterval(head,a,cut);setInterval(tail,cut,b);
        tail.remove("id");tail.remove("version");tail.remove("source_key");tail.remove("source_json");
        tail.put("parent_plan_id",Long.toString(id));tail.put("status","未着手");
        tail.put("display_order",Long.toString(Long.parseLong(before.get("display_order"))+1));
        // 1件を2件に分けても手配数・必要数の合計は変えない。
        for (String qtyField:List.of("required_quantity","order_quantity")) {
            if(before.get(qtyField)==null)continue;
            BigDecimal total=new BigDecimal(before.get(qtyField));
            long left=ChronoUnit.MINUTES.between(a,cut), entire=ChronoUnit.MINUTES.between(a,b);
            BigDecimal partial=total.multiply(BigDecimal.valueOf(left)).divide(BigDecimal.valueOf(entire),total.stripTrailingZeros().scale()<=0?0:6,RoundingMode.HALF_UP);
            head.put(qtyField,partial.stripTrailingZeros().toPlainString());
            tail.put(qtyField,total.subtract(partial).stripTrailingZeros().toPlainString());
        }
        PlanningService.validateInterval(head);PlanningService.validateInterval(tail);
        return proposal(List.of(new Change(before,head,false),new Change(null,tail,false)));
    }

    /** 曜日別稼働ﾙｰﾙに従って納期から逆算。曜日ﾙｰﾙなしは24時間（登録休日除外）。 */
    public Proposal dueBackwards(Connection c,long id,long version) throws Exception {
        var before=dao.find(c,PLAN,id);
        if(!Long.toString(version).equals(before.get("version")))throw new IllegalArgumentException("計画が更新されました。");
        if(isProtected(before))throw new IllegalArgumentException("稼働中・完了済みの計画は逆算対象外です。");
        if(before.get("due_date")==null)throw new IllegalArgumentException("納期を設定してください。");
        LocalDateTime oldA=PlanningService.start(before),oldB=PlanningService.end(before);
        // 休日停止を含む暦上の経過時間は実工数ではない。保存済み工数を必ず優先する。
        Long actualMinutes=HolidayPlanService.minutes(before);
        if(actualMinutes==null || actualMinutes<1 || actualMinutes>8760L*60)
            throw new IllegalArgumentException("有効な工数を入力してください。");
        var end=LocalDate.parse(before.get("due_date")).atTime(17,0);
        // 連続運転は管理者が許可した既存の例外ﾓｰﾄﾞを維持して逆算する。
        var start=PlanningAvailabilityService.backwards(c,before,end,actualMinutes);
        // 納期日時が休日・非稼働の場合、納期時刻そのものを完了時刻にしない。
        // 逆算で確保できた稼働枠の最後が実際の完了日時となる。
        LocalDateTime realEnd = HolidayPlanService.continuous(before) ? end :
                PlanningAvailabilityService.schedule(c,before,start,actualMinutes,false).end();
        var after=new LinkedHashMap<>(before);
        after.put("start_date",start.toLocalDate().toString());
        after.put("start_time",start.toLocalTime().toString());
        after.put("manual_end_date",realEnd.toLocalDate().toString());
        after.put("manual_end_time",realEnd.toLocalTime().toString());
        // 元工数を保持し、逆算時に休日停止の時間を工数へ加算しない。
        PlanningService.validateInterval(after);
        return proposal(List.of(new Change(before,after,false)));
    }

    /**
     * 日程や設備が同一なら、表示順・状態などの変更として扱う。
     * 金型・設備停止・実績保護の各判定で同じ比較条件を使い、判定のばらつきを防ぐ。
     */
    private static boolean sameScheduleAndMachine(Map<String, String> before, Map<String, String> after) {
        return Objects.equals(PlanningService.start(before), PlanningService.start(after))
                && Objects.equals(PlanningService.end(before), PlanningService.end(after))
                && Objects.equals(before.get("machine_code"), after.get("machine_code"));
    }

    /** 金型だけを変更したｹｰｽも、他設備との同時使用ﾁｪｯｸから漏らさない。 */
    private static boolean sameScheduleMachineAndMold(Map<String, String> before, Map<String, String> after) {
        return sameScheduleAndMachine(before, after)
                && Objects.equals(before.get("mold_code"), after.get("mold_code"));
    }

    /** 固定計画は変更案に含まれるだけでも版確認の対象。実際に変わる場合に拒否する。 */
    public static void checkLocks(Connection c,List<Change> changes) throws SQLException {
        for (Change change:changes) {
            if(change.before()==null)continue;
            if(!change.delete()&&change.before().equals(change.after()))continue;
            long planId=Inputs.id(change.before().get("id"));
            try(var p=c.prepareStatement("SELECT plan_id FROM plan_locks WHERE plan_id=? FOR UPDATE")) {
                p.setLong(1,planId);
                try(var rs=p.executeQuery()) { if(rs.next())
                    throw new IllegalArgumentException("計画ID "+planId+" は固定されています。管理者が固定を解除してください。"); }
            }
            // 日報実績が付いた計画の日程・設備・数量は勝手に繰り下げない。
            boolean scheduleChange = !sameScheduleAndMachine(change.before(), change.after())
                    || !Objects.equals(change.before().get("required_quantity"), change.after().get("required_quantity"));
            if(scheduleChange||change.delete()) {
                try(var p=c.prepareStatement("SELECT actual_id FROM production_actual_links WHERE plan_id=? LIMIT 1")) {
                    p.setLong(1,planId);
                    try(var rs=p.executeQuery()) { if(rs.next())
                        throw new IllegalArgumentException("計画ID "+planId+" には日報実績があります。計画の分割・移動前に実績との整合性を確認してください。"); }
                }
            }
        }
    }

    /** 金型は複数設備に跨って同時使用できない。保存直前の変更候補を重ねて検査。 */
    public static void checkMoldsAndDowntimes(Connection c,List<Change> changes) throws SQLException {
        Set<String> replaced=new HashSet<>();
        for(var change:changes) if(change.before()!=null)replaced.add(change.before().get("id"));
        record Slot(String id,String machine,String mold,LocalDateTime from,LocalDateTime to) { }
        List<Slot> slots=new ArrayList<>();
        try(var p=c.prepareStatement("SELECT id,machine_code,mold_code,start_date,start_time," +
                "COALESCE(manual_end_date,calculated_end_date) AS ending_date," +
                "COALESCE(manual_end_time,calculated_end_time) AS ending_time FROM production_plans WHERE deleted=0 FOR UPDATE");var rs=p.executeQuery()) {
            while(rs.next()) {
                if(replaced.contains(rs.getString("id")))continue;
                if(rs.getDate("start_date")==null||rs.getTime("start_time")==null || rs.getDate("ending_date")==null||rs.getTime("ending_time")==null)continue;
                slots.add(new Slot(rs.getString("id"),rs.getString("machine_code"),rs.getString("mold_code"),
                        rs.getDate("start_date").toLocalDate().atTime(rs.getTime("start_time").toLocalTime()),
                        rs.getDate("ending_date").toLocalDate().atTime(rs.getTime("ending_time").toLocalTime())));
            }
        }
        for(int i=0;i<changes.size();i++) {
            Change change=changes.get(i);if(change.delete())continue;
            var p=change.after();var a=PlanningService.start(p);var b=PlanningService.end(p);
            if(a==null||b==null||!b.isAfter(a))continue;
            slots.add(new Slot("new:"+i,p.get("machine_code"),p.get("mold_code"),a,b));
        }
        // 既存の重複が残っていても、無関係な状態変更・並び替えを妨げない。
        // 今回新規/日程/金型が変わる計画だけを既存+変更案へ突合する。
        List<Slot> candidates=new ArrayList<>();
        for(int i=0;i<changes.size();i++) {
            Change change=changes.get(i);if(change.delete())continue;
            boolean same = change.before() != null
                    && sameScheduleMachineAndMold(change.before(), change.after());
            if(same)continue;
            var p=change.after();var a=PlanningService.start(p);var b=PlanningService.end(p);
            if(a!=null&&b!=null&&b.isAfter(a))candidates.add(new Slot("new:"+i,p.get("machine_code"),p.get("mold_code"),a,b));
        }
        for(var a:candidates) {
            if(a.mold()==null||a.mold().isBlank())continue;
            for(var b:slots) {
                if(a.id().equals(b.id()))continue;
                if(!Objects.equals(a.machine(),b.machine()) && a.mold().equals(b.mold())
                        && a.from().isBefore(b.to()) && b.from().isBefore(a.to()))
                    throw new IllegalArgumentException("金型 "+a.mold()+" を複数設備で同時に使用できません。");
            }
        }
        // 停止時間への新規・日程変更は拒否。既存ﾃﾞｰﾀの状態更新だけは許可する。
        String query="SELECT id FROM equipment_downtimes WHERE machine_code=? AND start_at<? AND end_at>? LIMIT 1";
        try(var p=c.prepareStatement(query)) {
            for(var change:changes) {
                if(change.delete())continue;
                if (change.before() != null && sameScheduleAndMachine(change.before(), change.after())) continue;
                var v=change.after();var start=PlanningService.start(v);var end=PlanningService.end(v);
                if(start==null||end==null)continue;
                // 休日をまたぐ計画では、全経過期間でなく実際の稼働部分を設備停止と照合する。
                // 休日中に設備点検を予定していても、その計画が停止中なら衝突扱いしない。
                List<MachineWorkCalendar.Window> active =
                        PlanningAvailabilityService.runningWindows(c,v,start,end);
                for (var window : active) {
                    p.setString(1,v.get("machine_code"));
                    p.setTimestamp(2,Timestamp.valueOf(window.end()));
                    p.setTimestamp(3,Timestamp.valueOf(window.start()));
                    try(var rs=p.executeQuery()) { if(rs.next())
                        throw new IllegalArgumentException("実稼働時間が設備の停止登録と重なっています。停止明けへ移動するか計画を調整してください。"); }
                }
            }
        }
    }

    /** ｽﾅｯﾌﾟｼｮｯﾄは復元前に全件差分ﾌﾟﾚﾋﾞｭｰが必要。未登録/削除行は復元で再作成しない。 */
    public Proposal restorePreview(Connection c,long snapshotId) throws Exception {
        String json;
        try(var p=c.prepareStatement("SELECT contents_json FROM planning_snapshots WHERE id=?")) {
            p.setLong(1,snapshotId);
            try(var rs=p.executeQuery()) {
                if(!rs.next())throw new IllegalArgumentException("ｽﾅｯﾌﾟｼｮｯﾄがありません。");json=rs.getString(1);
            }
        }
        List<Map<String,String>> original=new Gson().fromJson(json,new TypeToken<List<Map<String,String>>>(){}.getType());
        if(original==null||original.isEmpty())throw new IllegalArgumentException("ｽﾅｯﾌﾟｼｮｯﾄが空です。");
        List<Change> changes=new ArrayList<>();
        for(var saved:original) {
            long id=Inputs.id(saved.get("id"));
            Map<String,String> current;
            try {current=dao.find(c,PLAN,id);}catch(IllegalArgumentException ex){continue;}
            var target=new LinkedHashMap<>(current);
            for (var field:PLAN.fields())target.put(field.name(),saved.get(field.name()));
            if(!target.equals(current))changes.add(new Change(current,target,false));
            if(changes.size()>100)throw new IllegalArgumentException("復元対象が100件を超えています。範囲を分割してください。");
        }
        return proposal(changes);
    }
}
