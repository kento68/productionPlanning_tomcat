package service;

import java.sql.*;
import java.time.*;
import java.util.*;
import model.User;
import util.Database;

/** 旧画面の単日・一括・CSV操作も工場ｶﾚﾝﾀﾞｰの共通判定で保存する。 */
public final class HolidayCalendarService {
    public record Day(String date,String label,long id,long version,int duplicates) { }
    public record Month(String month,List<Day> holidays) { }
    public record Result(int changed,int days,String message) { }
    public static final class StaleCalendarException extends IllegalArgumentException {
        public StaleCalendarException(){super("別の担当者が休日を変更しました。ｶﾚﾝﾀﾞｰを再読込してから操作してください。");}
    }
    public static YearMonth month(String text){
        YearMonth value;
        try{value=YearMonth.parse(text);}
        catch(Exception ex){throw new IllegalArgumentException("対象月はYYYY-MM形式で指定してください。");}
        if(value.getYear()<2000||value.getYear()>2100)
            throw new IllegalArgumentException("設定できる月は2000年から2100年までです。");
        return value;
    }
    public static LocalDate date(String text){
        LocalDate value;
        try{value=LocalDate.parse(text);}
        catch(Exception ex){throw new IllegalArgumentException("日付はYYYY-MM-DD形式で指定してください。");}
        month(YearMonth.from(value).toString());
        return value;
    }
    public static List<LocalDate> targets(YearMonth month,String pattern){
        if(!Set.of("weekend","saturday","sunday","clear").contains(Objects.toString(pattern,"")))
            throw new IllegalArgumentException("一括設定の種類が不正です。");
        List<LocalDate> dates=new ArrayList<>();
        for(int i=1;i<=month.lengthOfMonth();i++){
            LocalDate day=month.atDay(i);
            DayOfWeek weekday=day.getDayOfWeek();
            if(pattern.equals("clear")||pattern.equals("weekend")&&
                    (weekday==DayOfWeek.SATURDAY||weekday==DayOfWeek.SUNDAY)||
                    pattern.equals("saturday")&&weekday==DayOfWeek.SATURDAY||
                    pattern.equals("sunday")&&weekday==DayOfWeek.SUNDAY)dates.add(day);
        }
        return dates;
    }
    private static String label(FactoryCalendarService.Day day){
        return day.reason().isBlank()?"標準休日":day.reason();
    }
    /** 標準休日、旧終日休日、日別例外を統合して旧APIへ返す。 */
    public Month load(YearMonth month) throws SQLException {
        List<Day> holidays=new ArrayList<>();
        try(Connection c=Database.open()){
            Set<LocalDate> effective=FactoryCalendarPolicy.load(c).holidays(c,month.atDay(1),month.atEndOfMonth());
            for(var day:FactoryCalendarService.month(c,month))
                if(effective.contains(LocalDate.parse(day.date())))
                    holidays.add(new Day(day.date(),label(day),0,0,1));
        }
        return new Month(month.toString(),List.copyOf(holidays));
    }
    private static void lock(Connection c) throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT GET_LOCK(CONCAT(DATABASE(), ':holiday_calendar'), 5)");
                ResultSet rs=p.executeQuery()){
            if(!rs.next()||rs.getInt(1)!=1||rs.wasNull())
                throw new IllegalArgumentException("他の担当者が休日を更新中です。少し後に再実行してください。");
        }
    }
    private static void unlock(Connection c){
        try(PreparedStatement p=c.prepareStatement("SELECT RELEASE_LOCK(CONCAT(DATABASE(), ':holiday_calendar'))")){
            p.executeQuery().close();
        }catch(SQLException ignored){/* 接続終了時にもDBが解放する。 */}
    }
    private static boolean holiday(Connection c,LocalDate day) throws SQLException {
        return FactoryCalendarPolicy.load(c).holidays(c,day,day).contains(day);
    }
    private static String currentLabel(Connection c,LocalDate day) throws SQLException {
        for(var current:FactoryCalendarService.month(c,YearMonth.from(day)))
            if(current.date().equals(day.toString()))return label(current);
        return "";
    }
    private static int apply(Connection c,LocalDate day,boolean target,String note,
            String expected,User user) throws Exception {
        boolean current=holiday(c,day);
        if(expected!=null&&!expected.equals(current?"1":"0"))throw new StaleCalendarException();
        if(target==current)return 0;
        // 標準休日を解除するときはWORKDAY例外が必要。旧休日行だけを削除しても解除にならない。
        FactoryCalendarService.saveStoredDay(c,day,target?"HOLIDAY":"WORKDAY",
                target?Objects.toString(note,"ｶﾚﾝﾀﾞｰ登録"):"",List.of(),user);
        return 1;
    }
    public Result set(LocalDate day,boolean target,String expected,User user) throws Exception {
        if(!Set.of("0","1").contains(Objects.toString(expected,"")))
            throw new IllegalArgumentException("操作前の休日状態が不正です。画面を再読込してください。");
        return execute(List.of(day),target,expected,user);
    }
    public Result bulk(YearMonth month,String pattern,User user) throws Exception {
        return execute(targets(month,pattern),!pattern.equals("clear"),null,user);
    }
    private Result execute(List<LocalDate> days,boolean target,String expected,User user) throws Exception {
        try(Connection c=Database.open()){
            lock(c);
            try{
                c.setAutoCommit(false);
                try{
                    int changed=0;
                    for(LocalDate day:days)changed+=apply(c,day,target,null,expected,user);
                    // 保存済み計画は自動移動せず、管理画面の影響確認後に適用する。
                    c.commit();
                    return new Result(changed,days.size(),changed==0?"変更はありません。":
                            "休日ｶﾚﾝﾀﾞｰを"+changed+"日分更新しました。既存計画への適用は影響確認後に行ってください。");
                }catch(Exception ex){c.rollback();throw ex;}
            }finally{unlock(c);}
        }
    }
    /** 旧CSVの差分表示も、工場で有効な休日を基準にする。 */
    public Map<LocalDate,String> snapshot(Collection<LocalDate> dates) throws SQLException {
        if(dates.isEmpty())return Map.of();
        Set<LocalDate> wanted=new HashSet<>(dates);
        Set<YearMonth> months=new TreeSet<>();
        for(LocalDate day:wanted)months.add(YearMonth.from(day));
        Map<LocalDate,String> result=new LinkedHashMap<>();
        try(Connection c=Database.open()){
            FactoryCalendarPolicy policy=FactoryCalendarPolicy.load(c);
            for(YearMonth month:months){
                Set<LocalDate> effective=policy.holidays(c,month.atDay(1),month.atEndOfMonth());
                for(var day:FactoryCalendarService.month(c,month)){
                    LocalDate date=LocalDate.parse(day.date());
                    if(wanted.contains(date)&&effective.contains(date))result.put(date,label(day));
                }
            }
        }
        return result;
    }
    /** ﾌﾟﾚﾋﾞｭｰ時の状態と再照合し、旧CSVも全件を一括確定する。 */
    public Result importCsv(List<HolidayCsvBatch.Entry> entries,User user) throws Exception {
        if(entries==null||entries.isEmpty()||entries.size()>HolidayCsvBatch.MAX_ROWS)
            throw new IllegalArgumentException("CSV取込件数が不正です。");
        try(Connection c=Database.open()){
            lock(c);
            try{
                c.setAutoCommit(false);
                try{
                    for(var entry:entries){
                        boolean current=holiday(c,entry.date());
                        String note=current?currentLabel(c,entry.date()):"";
                        if(current!=entry.before()||!Objects.equals(note,entry.beforeLabel()))
                            throw new StaleCalendarException();
                    }
                    int changed=0;
                    for(var entry:entries){
                        int stateChange=apply(c,entry.date(),entry.holiday(),entry.label(),null,user);
                        boolean rename=entry.holiday()&&!Objects.equals(entry.label(),entry.beforeLabel());
                        if(stateChange==0&&rename)
                            FactoryCalendarService.saveStoredDay(c,entry.date(),"HOLIDAY",entry.label(),List.of(),user);
                        if(stateChange!=0||rename)changed++;
                    }
                    c.commit();
                    return new Result(changed,entries.size(),"休日CSVを取り込みました。対象"+
                            entries.size()+"日、変更"+changed+"件です。既存計画への適用は影響確認後に行ってください。");
                }catch(Exception ex){c.rollback();throw ex;}
            }finally{unlock(c);}
        }
    }
}
