package service;

import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import service.MachineWorkCalendar.Window;

/** 工場→設備→計画の非稼働枠と日別調整を、既存の休日・設備稼働枠へ重ねる。 */
public final class PlanningAvailabilityService {
    private static final LocalTime DAY_START=LocalTime.of(8,30);
    private PlanningAvailabilityService() { }
    private record Block(String scope,String machine,String plan,int weekday,LocalTime start,LocalTime end) { }

    private static String planId(Map<String,String> plan) { return Objects.toString(plan.get("id"),""); }

    private static List<Window> merge(List<Window> source) {
        List<Window> sorted=new ArrayList<>(source);sorted.sort(Comparator.comparing(Window::start).thenComparing(Window::end));
        List<Window> out=new ArrayList<>();
        for(Window next:sorted) {
            if(next.end().isBefore(next.start())||next.end().equals(next.start()))continue;
            if(!out.isEmpty()&&!out.get(out.size()-1).end().isBefore(next.start())) {
                Window previous=out.remove(out.size()-1);
                out.add(new Window(previous.start(),previous.end().isAfter(next.end())?previous.end():next.end()));
            } else out.add(next);
        }
        return out;
    }

    /** 半開区間の集合差を取り、休日・停止・非稼働の重複を二重控除しない。 */
    public static List<Window> subtract(List<Window> source,List<Window> excluded) {
        List<Window> out=new ArrayList<>(),blocks=merge(excluded);
        for(Window open:merge(source)) {
            LocalDateTime cursor=open.start();
            for(Window block:blocks) {
                if(!block.end().isAfter(cursor))continue;
                if(!block.start().isBefore(open.end()))break;
                if(block.start().isAfter(cursor))out.add(new Window(cursor,block.start().isBefore(open.end())?block.start():open.end()));
                if(block.end().isAfter(cursor))cursor=block.end();
                if(!cursor.isBefore(open.end()))break;
            }
            if(cursor.isBefore(open.end()))out.add(new Window(cursor,open.end()));
        }
        return merge(out);
    }

    private static List<Window> clip(List<Window> windows,LocalDateTime from,LocalDateTime to) {
        List<Window> out=new ArrayList<>();
        for(Window w:windows) {
            LocalDateTime a=w.start().isBefore(from)?from:w.start();
            LocalDateTime b=w.end().isAfter(to)?to:w.end();
            if(b.isAfter(a))out.add(new Window(a,b));
        }
        return out;
    }

    private static long minutes(List<Window> windows) {
        return windows.stream().mapToLong(w->ChronoUnit.MINUTES.between(w.start(),w.end())).sum();
    }

    private static List<Block> blocks(Connection c,Map<String,String> plan) throws SQLException {
        List<Block> out=new ArrayList<>();
        try(PreparedStatement p=c.prepareStatement("SELECT scope_type,machine_code,plan_id,weekday_no,start_time,end_time " +
                "FROM planning_nonworking_windows WHERE deleted=0 AND (scope_type='FACTORY' OR " +
                "(scope_type='MACHINE' AND machine_code=?) OR (scope_type='PLAN' AND plan_id=?)) " +
                "ORDER BY weekday_no,scope_type,start_time")) {
            p.setString(1,plan.get("machine_code"));
            if(planId(plan).matches("[0-9]+"))p.setLong(2,Long.parseLong(planId(plan)));else p.setNull(2,Types.BIGINT);
            try(ResultSet rs=p.executeQuery()) {while(rs.next())out.add(new Block(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4),
                    rs.getTime(5).toLocalTime(),rs.getTime(6).toLocalTime()));}
        }
        return out;
    }

    private static List<Window> downtimes(Connection c,String machine,LocalDateTime from,LocalDateTime to) throws SQLException {
        List<Window> out=new ArrayList<>();
        try(PreparedStatement p=c.prepareStatement("SELECT start_at,end_at FROM equipment_downtimes " +
                "WHERE machine_code=? AND start_at<? AND end_at>? ORDER BY start_at LIMIT 10001")) {
            p.setString(1,machine);p.setTimestamp(2,Timestamp.valueOf(to));p.setTimestamp(3,Timestamp.valueOf(from));
            try(ResultSet rs=p.executeQuery()) {while(rs.next()) {
                if(out.size()>=10000)throw new IllegalArgumentException("設備停止の件数が多すぎます。期間を短くしてください。");
                out.add(new Window(rs.getTimestamp(1).toLocalDateTime(),rs.getTimestamp(2).toLocalDateTime()));
            }}
        }
        return out;
    }

    private static Map<LocalDate,Integer> overrides(Connection c,Map<String,String> plan,LocalDateTime from,LocalDateTime to) throws SQLException {
        Map<LocalDate,Integer> out=new HashMap<>();
        if(!planId(plan).matches("[0-9]+"))return out;
        try(PreparedStatement p=c.prepareStatement("SELECT work_date,work_minutes FROM planning_daily_overrides " +
                "WHERE plan_id=? AND work_date>=? AND work_date<=? ORDER BY work_date")) {
            p.setLong(1,Long.parseLong(planId(plan)));
            p.setDate(2,java.sql.Date.valueOf(from.toLocalDate().minusDays(1)));
            p.setDate(3,java.sql.Date.valueOf(to.toLocalDate()));
            try(ResultSet rs=p.executeQuery()) {while(rs.next())out.put(rs.getDate(1).toLocalDate(),rs.getInt(2));}
        }
        return out;
    }

    /** 日別目標時間を確保できない場合は登録前ﾌﾟﾚﾋﾞｭｰへ明確な理由を返す。 */
    private static List<Window> adjustDay(List<Window> standard,List<Window> hard,int target) {
        long baseline=minutes(standard),maximum=minutes(hard);
        if(target>maximum)throw new IllegalArgumentException("日別の稼働時間が休日・設備停止を除いた上限を超えます。"+maximum+"分以内にしてください。");
        if(target==baseline)return standard;
        if(target<baseline) {
            List<Window> out=new ArrayList<>();long left=target;
            for(Window w:standard) {if(left<=0)break;long take=Math.min(left,ChronoUnit.MINUTES.between(w.start(),w.end()));out.add(new Window(w.start(),w.start().plusMinutes(take)));left-=take;}
            return out;
        }
        List<Window> out=new ArrayList<>(standard),extra=subtract(hard,standard);
        LocalDateTime last=standard.isEmpty()?hard.get(0).start():standard.get(standard.size()-1).end();
        extra.sort(Comparator.comparing((Window w)->w.start().isBefore(last)?1:0).thenComparing(Window::start));
        long left=target-baseline;
        for(Window w:extra) {if(left<=0)break;long take=Math.min(left,ChronoUnit.MINUTES.between(w.start(),w.end()));out.add(new Window(w.start(),w.start().plusMinutes(take)));left-=take;}
        if(left>0)throw new IllegalArgumentException("日別の稼働時間を確保できません。設備停止を確認してください。");
        return merge(out);
    }

    /** 既存の設備稼働枠から、優先順位が最も高い非稼働枠と停止を除外する。 */
    public static List<Window> windows(Connection c,Map<String,String> plan,LocalDateTime from,LocalDateTime to) throws SQLException {
        if(from==null||to==null||!to.isAfter(from))return List.of();
        if(ChronoUnit.DAYS.between(from,to)>4000)throw new IllegalArgumentException("稼働日の検索範囲が大きすぎます。");
        // 個別設定がない計画も同じ経路で設備停止を控除し、警告との計算差をなくす。
        LocalDate firstDay=from.toLocalTime().isBefore(DAY_START)?from.toLocalDate().minusDays(1):from.toLocalDate();
        LocalDate lastDay=to.toLocalTime().isBefore(DAY_START)?to.toLocalDate().minusDays(1):to.toLocalDate();
        LocalDateTime fullFrom=firstDay.atTime(DAY_START),fullTo=lastDay.plusDays(1).atTime(DAY_START);
        var machine=Objects.toString(plan.get("machine_code"),"");
        FactoryCalendarPolicy policy=FactoryCalendarPolicy.load(c);
        var holidays=policy.holidays(c,fullFrom.toLocalDate().minusDays(1),fullTo.toLocalDate());
        var base=MachineWorkCalendar.windows(MachineWorkCalendar.rules(c,machine),holidays,fullFrom,fullTo,false);
        List<Window> hardStops=new ArrayList<>(downtimes(c,machine,fullFrom,fullTo));
        hardStops.addAll(FactoryCalendarPolicy.stops(c,fullFrom,fullTo));
        var hard=subtract(base,hardStops);
        List<Block> configured=blocks(c,plan);
        Map<LocalDate,Integer> dayOverrides=overrides(c,plan,from,to);
        Map<LocalDate,String> selectedByDate=new HashMap<>();
        List<Window> closed=new ArrayList<>();
        for(LocalDate date=fullFrom.toLocalDate().minusDays(1);!date.isAfter(fullTo.toLocalDate());date=date.plusDays(1)) {
            int weekday=date.getDayOfWeek().getValue();
            String selected=null;
            for(String scope:policy.priority()) {
                if("FACTORY".equals(scope)&&!policy.enabled())continue;
                if("DAY".equals(scope)) {
                    if(dayOverrides.containsKey(date)){selected=scope;break;}
                    continue;
                }
                if(configured.stream().anyMatch(b->b.weekday()==weekday && scope.equals(b.scope()) &&
                        !("FACTORY".equals(scope)&&policy.has("nonwork."+weekday)))) {
                    selected=scope;break;
                }
                if("FACTORY".equals(scope) && policy.enabled() && !"OFF".equals(policy.weekdayText(weekday))) {
                    selected=scope;break;
                }
            }
            selectedByDate.put(date,selected);
            if("FACTORY".equals(selected) && (policy.has("nonwork."+weekday) ||
                    configured.stream().noneMatch(b->b.weekday()==weekday && "FACTORY".equals(b.scope()))))
                for(FactoryCalendarPolicy.Interval interval:policy.weekdayWindows(weekday)) {
                    LocalDateTime a=date.atTime(interval.start());
                    LocalDateTime z=date.atTime(interval.end());
                    if(interval.nextDay())z=z.plusDays(1);
                    closed.add(new Window(a,z));
                }
            final String selectedScope=selected;
            for(Block b:configured)if(b.weekday()==weekday && Objects.equals(selectedScope,b.scope()) &&
                    !("FACTORY".equals(selectedScope)&&policy.has("nonwork."+weekday))) {
                LocalDateTime a=date.atTime(b.start()),z=date.atTime(b.end());
                if(!z.isAfter(a))z=z.plusDays(1);
                closed.add(new Window(a,z));
            }
        }
        List<Window> standard=subtract(hard,closed);
        if(dayOverrides.isEmpty())return clip(standard,from,to);
        List<Window> adjusted=new ArrayList<>();
        for(LocalDate day=firstDay;!day.isAfter(lastDay);day=day.plusDays(1)) {
            LocalDateTime start=day.atTime(DAY_START),end=start.plusDays(1);
            List<Window> standardDay=clip(standard,start,end),hardDay=clip(hard,start,end);
            // 優先順位で日別補正が選ばれない日は、保存値を残しつつ今回の計算では適用しない。
            Integer target="DAY".equals(selectedByDate.get(day))?dayOverrides.get(day):null;
            adjusted.addAll(target==null?standardDay:adjustDay(standardDay,hardDay,target));
        }
        return clip(merge(adjusted),from,to);
    }

    /** 警告・進捗表示では連続運転も保存時と同じ扱いにする。 */
    public static List<Window> runningWindows(Connection c,Map<String,String> plan,
            LocalDateTime from,LocalDateTime to) throws SQLException {
        if(from==null||to==null||!to.isAfter(from))return List.of();
        if(HolidayPlanService.continuous(plan))return continuousWindows(c,plan,from,to);
        return windows(c,plan,from,to);
    }

    /** 連続運転は曜日標準を跨げるが、明示休日・部分停止・設備停止は控除する。 */
    private static List<Window> continuousWindows(Connection c,Map<String,String> plan,
            LocalDateTime from,LocalDateTime to) throws SQLException {
        List<Window> hard=new ArrayList<>(downtimes(c,Objects.toString(plan.get("machine_code"),""),from,to));
        hard.addAll(FactoryCalendarPolicy.stops(c,from,to));
        for(LocalDate day:FactoryCalendarPolicy.explicitHolidays(c,from.toLocalDate(),to.toLocalDate()))
            hard.add(new Window(day.atStartOfDay(),day.plusDays(1).atStartOfDay()));
        return subtract(List.of(new Window(from,to)),hard);
    }

    /** 納期から計画別の実稼働分を逆算する。停止・日別調整も前向き計算と同じ条件にする。 */
    public static LocalDateTime backwards(Connection c,Map<String,String> plan,
            LocalDateTime deadline,long workMinutes) throws SQLException {
        if(deadline==null||workMinutes<1||workMinutes>8760L*60)
            throw new IllegalArgumentException("納期日時と工数を確認してください。");
        if(HolidayPlanService.continuous(plan)){
            // 逆算でも前向き計算と同じ明示停止を除く。単純減算では休日内を稼働扱いする。
            for(int span:new int[]{28,120,500,2000,4000}){
                List<Window> available=continuousWindows(c,plan,deadline.minusDays(span),deadline);
                long left=workMinutes;
                for(int i=available.size()-1;i>=0;i--){
                    Window slot=available.get(i);
                    long size=ChronoUnit.MINUTES.between(slot.start(),slot.end());
                    if(size>=left)return slot.end().minusMinutes(left);
                    left-=size;
                }
            }
            throw new IllegalArgumentException("納期前に明示停止を除いた工数を確保できません。");
        }
        for(int span:new int[]{28,120,500,2000,4000}) {
            List<Window> available=windows(c,plan,deadline.minusDays(span),deadline);
            long left=workMinutes;
            for(int i=available.size()-1;i>=0;i--) {
                Window slot=available.get(i);
                long size=ChronoUnit.MINUTES.between(slot.start(),slot.end());
                if(size>=left)return slot.end().minusMinutes(left);
                left-=size;
            }
        }
        throw new IllegalArgumentException("納期前に工数を確保できません。稼働日・休日・設備停止を確認してください。");
    }

    /** 必要工数だけ稼働枠を消費し、休日・非稼働時間を飛ばした完了日時を返す。 */
    public static MachineWorkCalendar.Schedule schedule(Connection c,Map<String,String> plan,
            LocalDateTime desired,long workMinutes,boolean continuous) throws SQLException {
        if(desired==null||workMinutes<1||workMinutes>8760L*60)throw new IllegalArgumentException("開始日時と工数を確認してください。");
        // 連続運転は曜日標準を跨げるが、明示登録した終日休日からの開始は避ける。
        Set<LocalDate> holidays=continuous?
                FactoryCalendarPolicy.explicitHolidays(c,desired.toLocalDate(),desired.toLocalDate().plusDays(4000)):
                FactoryCalendarPolicy.load(c).holidays(c,desired.toLocalDate(),desired.toLocalDate().plusDays(4000));
        LocalDateTime search=desired;
        // 休日明けを8:30に固定すると、翌日の0:00～6:30の稼働枠を失う。
        // 暦日の境界へ進め、実際の開始は設備・標準設定の稼働枠から選ぶ。
        while(holidays.contains(search.toLocalDate()))search=search.toLocalDate().plusDays(1).atStartOfDay();
        if(continuous){
            // 標準非稼働は跨ぐが、明示停止で工数を加算しない。
            for(int span:new int[]{28,120,500,2000,4000}){
                List<Window> available=continuousWindows(c,plan,search,search.plusDays(span));
                long left=workMinutes;List<Window> used=new ArrayList<>();
                for(Window slot:available){
                    long take=Math.min(left,ChronoUnit.MINUTES.between(slot.start(),slot.end()));
                    if(take<1)continue;
                    used.add(new Window(slot.start(),slot.start().plusMinutes(take)));left-=take;
                    if(left==0)break;
                }
                if(left==0){
                    LocalDateTime actual=used.get(0).start(),end=used.get(used.size()-1).end();
                    return new MachineWorkCalendar.Schedule(desired,actual,end,List.copyOf(used),workMinutes,
                            ChronoUnit.MINUTES.between(actual,end)-workMinutes,
                            actual.equals(desired)?"連続運転（明示停止は除外）":"明示停止のため次の稼働枠へ移動");
                }
            }
            throw new IllegalArgumentException("明示停止を除いた工数を確保できません。");
        }
        for(int span:new int[]{28,120,500,2000,4000}) {
            List<Window> available=windows(c,plan,search,search.plusDays(span));
            long left=workMinutes;List<Window> used=new ArrayList<>();
            for(Window w:available) {
                long take=Math.min(left,ChronoUnit.MINUTES.between(w.start(),w.end()));
                if(take<=0)continue;
                used.add(new Window(w.start(),w.start().plusMinutes(take)));
                left-=take;if(left==0)break;
            }
            if(left==0) {
                LocalDateTime actual=used.get(0).start(),end=used.get(used.size()-1).end();
                return new MachineWorkCalendar.Schedule(desired,actual,end,List.copyOf(used),workMinutes,
                        ChronoUnit.MINUTES.between(actual,end)-workMinutes,
                        actual.equals(desired)?"補正なし":"休日・非稼働時間のため次の稼働枠へ移動");
            }
        }
        throw new IllegalArgumentException("指定工数を確保できません。工場・設備・計画の日別設定を確認してください。");
    }
}
