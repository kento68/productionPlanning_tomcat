package service;

import java.sql.*;
import java.time.*;
import java.util.*;
import dao.RecordDAO;
import model.User;
import util.Database;
import util.Inputs;

/** 休日ｶﾚﾝﾀﾞｰの終日・勤務帯・任意時間帯を日付単位で保存する。 */
public final class FactoryCalendarService {
    public record Stop(long id,String type,String start,String end,String reason) { }
    public record Day(String date,String mode,String reason,List<Stop> stops,boolean standardHoliday) { }
    private FactoryCalendarService(){ }

    public static List<Day> month(Connection c,YearMonth month) throws SQLException {
        FactoryCalendarPolicy policy=FactoryCalendarPolicy.load(c);
        Map<LocalDate,String[]> exceptions=new HashMap<>();
        try(PreparedStatement p=c.prepareStatement("SELECT work_date,day_type,reason FROM factory_calendar_exceptions " +
                "WHERE deleted=0 AND work_date>=? AND work_date<?")){
            p.setDate(1,java.sql.Date.valueOf(month.atDay(1)));
            p.setDate(2,java.sql.Date.valueOf(month.plusMonths(1).atDay(1)));
            try(ResultSet rs=p.executeQuery()){while(rs.next())exceptions.put(rs.getDate(1).toLocalDate(),
                    new String[]{rs.getString(2),Objects.toString(rs.getString(3),"")});}
        }
        Map<LocalDate,List<Stop>> stops=new HashMap<>();
        try(PreparedStatement p=c.prepareStatement("SELECT id,work_date,stop_type,start_at,end_at,reason " +
                "FROM factory_calendar_stops WHERE deleted=0 AND work_date>=? AND work_date<? ORDER BY start_at,id")){
            p.setDate(1,java.sql.Date.valueOf(month.atDay(1)));
            p.setDate(2,java.sql.Date.valueOf(month.plusMonths(1).atDay(1)));
            try(ResultSet rs=p.executeQuery()){while(rs.next())stops.computeIfAbsent(rs.getDate(2).toLocalDate(),k->new ArrayList<>()).add(
                    new Stop(rs.getLong(1),rs.getString(3),rs.getTimestamp(4).toLocalDateTime().toString(),
                            rs.getTimestamp(5).toLocalDateTime().toString(),Objects.toString(rs.getString(6),"")));}
        }
        Map<LocalDate,String> oldFull=new HashMap<>();
        try(PreparedStatement p=c.prepareStatement("SELECT holiday_date,label FROM factory_holidays WHERE deleted=0 " +
                "AND holiday_date>=? AND holiday_date<?")){
            p.setDate(1,java.sql.Date.valueOf(month.atDay(1)));
            p.setDate(2,java.sql.Date.valueOf(month.plusMonths(1).atDay(1)));
            try(ResultSet rs=p.executeQuery()){while(rs.next())oldFull.putIfAbsent(rs.getDate(1).toLocalDate(),
                    Objects.toString(rs.getString(2),""));}
        }
        List<Day> out=new ArrayList<>();
        for(int i=1;i<=month.lengthOfMonth();i++){
            LocalDate day=month.atDay(i);
            String[] exception=exceptions.get(day);
            String mode=exception==null?(oldFull.containsKey(day)?"HOLIDAY":stops.containsKey(day)?"PARTIAL":"STANDARD")
                    :"WORKDAY".equals(exception[0])&&stops.containsKey(day)?"PARTIAL":exception[0];
            out.add(new Day(day.toString(),mode,exception==null?oldFull.getOrDefault(day,""):exception[1],
                    List.copyOf(stops.getOrDefault(day,List.of())),
                    policy.weekdays().contains(day.getDayOfWeek().getValue())));
        }
        return out;
    }

    private static LocalDateTime end(LocalDate day,String text,LocalDateTime start){
        LocalTime clock=FactoryCalendarPolicy.parseClock(text,true);
        LocalDateTime result=day.atTime(clock);
        if("24:00".equals(text)||!result.isAfter(start))result=result.plusDays(1);
        if(!result.isAfter(start))throw new IllegalArgumentException("停止の終了時刻を確認してください。");
        return result;
    }

    /** 勤務帯は保存時に日時へ展開するため、後から標準時刻を編集しても既存停止を変えない。 */
    public static Map<String,Object> save(LocalDate day,String mode,boolean dayStop,boolean nightStop,
            String custom,String reason,User user) throws Exception {
        return saveRange(day,day,mode,dayStop,nightStop,custom,reason,user);
    }
    /** 複数日の停止設定は一つのﾄﾗﾝｻﾞｸｼｮﾝで確定し、途中失敗時は全日を戻す。 */
    public static Map<String,Object> saveRange(LocalDate first,LocalDate last,String mode,boolean dayStop,
            boolean nightStop,String custom,String reason,User user) throws Exception {
        if(first==null||last==null||last.isBefore(first)||last.isAfter(first.plusDays(30)))
            throw new IllegalArgumentException("日付範囲は開始日から31日以内で指定してください。");
        if(!Set.of("STANDARD","HOLIDAY","WORKDAY","PARTIAL").contains(mode))
            throw new IllegalArgumentException("休日区分を選択してください。");
        String note=Inputs.normalize(reason);
        // 画面以外の入力経路でも、HTML・CSV・SQLで扱いにくい記号を保存前に除外する。
        Inputs.safe(note);
        if(note.length()>255||note.matches("(?s).*[<>`].*"))
            throw new IllegalArgumentException("理由は255文字以内で、HTML記号を除いて入力してください。");
        try(Connection c=Database.open()){
            // 旧画面・CSV取込と同じ工場DB内ﾛｯｸで日別設定の同時上書きを防ぐ。
            try(PreparedStatement p=c.prepareStatement("SELECT GET_LOCK(CONCAT(DATABASE(), ':holiday_calendar'),5)");
                    ResultSet rs=p.executeQuery()){
                if(!rs.next()||rs.getInt(1)!=1)
                    throw new IllegalArgumentException("他の担当者が休日を更新中です。少し後に再実行してください。");
            }
            try{
                c.setAutoCommit(false);
                try{
                    FactoryCalendarPolicy policy=FactoryCalendarPolicy.load(c);
                    for(LocalDate day=first;!day.isAfter(last);day=day.plusDays(1))
                        saveDay(c,policy,day,mode,dayStop,nightStop,custom,note,user);
                    c.commit();
                    return Map.of("message","休日・停止時間を"+(java.time.temporal.ChronoUnit.DAYS.between(first,last)+1)+
                            "日分保存しました。登録済み計画の日時は保持しています。","date",first.toString());
                }catch(Exception ex){c.rollback();throw ex;}
            }finally{
                try(PreparedStatement p=c.prepareStatement("SELECT RELEASE_LOCK(CONCAT(DATABASE(), ':holiday_calendar'))")){
                    p.executeQuery().close();
                }catch(SQLException ignored){/* 接続終了時にもDBが解放する。 */}
            }
        }
    }
    private static void saveDay(Connection c,FactoryCalendarPolicy policy,LocalDate day,String mode,
            boolean dayStop,boolean nightStop,String custom,String note,User user) throws Exception {
                List<Stop> desired=new ArrayList<>();
                if("PARTIAL".equals(mode)){
                    if(dayStop){
                        LocalDateTime start=day.atTime(policy.shift("dayStart","08:30"));
                        desired.add(new Stop(0,"DAY",start.toString(),
                                end(day,policy.value("shift.dayEnd","17:30"),start).toString(),note));
                    }
                    if(nightStop){
                        LocalDateTime start=day.atTime(policy.shift("nightStart","19:30"));
                        desired.add(new Stop(0,"NIGHT",start.toString(),
                                end(day,policy.value("shift.nightEnd","04:30"),start).toString(),note));
                    }
                    String raw=Objects.toString(custom,"").trim();
                    if(!raw.isEmpty())for(String part:raw.split(",",-1)){
                        String[] bounds=part.trim().split("-",-1);
                        if(bounds.length!=2)throw new IllegalArgumentException("任意停止はHH:mm-HH:mm形式で指定してください。");
                        LocalTime from=FactoryCalendarPolicy.parseClock(bounds[0],false);
                        LocalDateTime start=day.atTime(from);
                        if(bounds[0].equals(bounds[1]))throw new IllegalArgumentException("停止開始と終了は異なる時刻にしてください。");
                        desired.add(new Stop(0,"CUSTOM",start.toString(),end(day,bounds[1],start).toString(),note));
                    }
                    if(desired.isEmpty())throw new IllegalArgumentException("停止時間を1つ以上選択してください。");
                }
                saveStoredDay(c,day,mode,note,desired,user);
    }

    /** CSVで指定した開始・終了日時を保持する。勤務帯の現在設定で再展開しない。 */
    static void saveStoredDay(Connection c,LocalDate day,String mode,String note,List<Stop> desired,User user)
            throws Exception {
                note=Inputs.normalize(note);
                Inputs.safe(note);
                if(!Set.of("STANDARD","HOLIDAY","WORKDAY","PARTIAL").contains(mode))
                    throw new IllegalArgumentException("休日区分が不正です。");
                // 画面・旧CSV・詳細CSVの全入口で同じDB保存前検証を行う。
                if(note==null||note.length()>255||note.indexOf(96)>=0||
                        note.matches("(?s).*[<>\\p{Cntrl}].*"))
                    throw new IllegalArgumentException("休日理由は255文字以内の1行で入力してください。");
                if(!"PARTIAL".equals(mode)&&!desired.isEmpty())
                    throw new IllegalArgumentException("部分停止以外の区分に停止時間は登録できません。");
                if("PARTIAL".equals(mode)&&desired.isEmpty())
                    throw new IllegalArgumentException("部分停止には停止時間が必要です。");
                for(Stop stop:desired){
                    String stopReason=Inputs.normalize(stop.reason());
                    Inputs.safe(stopReason);
                    if(!Set.of("DAY","NIGHT","CUSTOM").contains(stop.type()))
                        throw new IllegalArgumentException("停止区分が不正です。");
                    if(stopReason.length()>255||stopReason.indexOf(96)>=0||
                            stopReason.matches("(?s).*[<>\\p{Cntrl}].*"))
                        throw new IllegalArgumentException("停止理由は255文字以内の1行で入力してください。");
                    LocalDateTime start=LocalDateTime.parse(stop.start()),end=LocalDateTime.parse(stop.end());
                    if(!end.isAfter(start)||!start.toLocalDate().equals(day)||end.isAfter(start.plusDays(1)))
                        throw new IllegalArgumentException("停止時間は対象日の開始から24時間以内で指定してください。");
                }
                // 旧終日休日を論理削除し、日別例外へ移す。旧行は監査のため残す。
                try(PreparedStatement p=c.prepareStatement("UPDATE factory_holidays SET deleted=1,version=version+1," +
                        "updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE holiday_date=? AND deleted=0")){
                    p.setString(1,user.id());p.setDate(2,java.sql.Date.valueOf(day));p.executeUpdate();
                }
                if("STANDARD".equals(mode)){
                    try(PreparedStatement p=c.prepareStatement("UPDATE factory_calendar_exceptions SET deleted=1," +
                            "version=version+1,updated_by=? WHERE work_date=? AND deleted=0")){
                        p.setString(1,user.id());p.setDate(2,java.sql.Date.valueOf(day));p.executeUpdate();
                    }
                }else try(PreparedStatement p=c.prepareStatement("INSERT INTO factory_calendar_exceptions " +
                        "(work_date,day_type,reason,updated_by) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE " +
                        "day_type=VALUES(day_type),reason=VALUES(reason),updated_by=VALUES(updated_by),deleted=0,version=version+1")){
                    p.setDate(1,java.sql.Date.valueOf(day));p.setString(2,"PARTIAL".equals(mode)?"WORKDAY":mode);
                    p.setString(3,note);p.setString(4,user.id());p.executeUpdate();
                }
                try(PreparedStatement p=c.prepareStatement("UPDATE factory_calendar_stops SET deleted=1," +
                        "version=version+1,updated_by=? WHERE work_date=? AND deleted=0")){
                    p.setString(1,user.id());p.setDate(2,java.sql.Date.valueOf(day));p.executeUpdate();
                }
                for(Stop stop:desired)try(PreparedStatement p=c.prepareStatement("INSERT INTO factory_calendar_stops " +
                        "(work_date,stop_type,start_at,end_at,reason,updated_by) VALUES(?,?,?,?,?,?)")){
                    p.setDate(1,java.sql.Date.valueOf(day));p.setString(2,stop.type());
                    p.setTimestamp(3,Timestamp.valueOf(LocalDateTime.parse(stop.start())));
                    p.setTimestamp(4,Timestamp.valueOf(LocalDateTime.parse(stop.end())));
                    p.setString(5,Inputs.normalize(stop.reason()));p.setString(6,user.id());p.executeUpdate();
                }
                RecordDAO.audit(c,user,"factory_calendar_exceptions",0,"SAVE","{\"date\":\""+day+"\",\"mode\":\""+mode+"\"}");
    }
}
