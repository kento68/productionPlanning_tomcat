package service;

import java.sql.*;
import java.time.*;
import java.util.*;
import service.MachineWorkCalendar.Window;

/** 工場DBごとの標準休日、曜日別非稼働時間、勤務帯を一つの設定経路から読む。 */
public final class FactoryCalendarPolicy {
    public static final String PREFIX="calendar.";
    public static final List<String> DEFAULT_PRIORITY=List.of("DAY","PLAN","MACHINE","FACTORY");
    public record Interval(LocalTime start,LocalTime end,boolean nextDay) { }
    private final Map<String,String> values;
    private FactoryCalendarPolicy(Map<String,String> values){this.values=Map.copyOf(values);}

    /** 未設定の工場だけ初期値を採用する。保存済みの既存設定行は書き換えない。 */
    public static FactoryCalendarPolicy load(Connection c) throws SQLException {
        Map<String,String> values=new HashMap<>();
        try(PreparedStatement p=c.prepareStatement("SELECT setting_key,setting_value FROM app_settings " +
                "WHERE deleted=0 AND setting_key LIKE 'calendar.%'");ResultSet rs=p.executeQuery()){
            while(rs.next())values.put(rs.getString(1),Objects.toString(rs.getString(2),""));
        }
        return new FactoryCalendarPolicy(values);
    }
    public String value(String key,String fallback){return values.getOrDefault(PREFIX+key,fallback);}
    public boolean has(String key){return values.containsKey(PREFIX+key);}
    public boolean enabled(){return "1".equals(value("nonwork.enabled","1"));}
    public boolean automaticPublicHolidays(){return "1".equals(value("public_holidays","0"));}
    public Set<Integer> weekdays(){
        Set<Integer> days=new HashSet<>();
        for(String token:value("holidays.weekdays","7").split(","))
            if(token.matches("[1-7]"))days.add(Integer.parseInt(token));
        return days;
    }
    public List<String> priority(){
        List<String> found=Arrays.asList(value("priority",String.join(",",DEFAULT_PRIORITY)).split(","));
        return found.size()==4 && new HashSet<>(found).equals(new HashSet<>(DEFAULT_PRIORITY))
                ?List.copyOf(found):DEFAULT_PRIORITY;
    }
    public String weekdayText(int weekday){
        String fallback=switch(weekday){
            case 1->"00:00-08:30";
            case 2,3,4,5->"06:30-08:30";
            case 6->"06:30-24:00";
            default->"NONE";
        };
        return value("nonwork."+weekday,fallback);
    }
    public List<Interval> weekdayWindows(int weekday){
        if(!enabled())return List.of();
        String text=weekdayText(weekday);
        if("OFF".equals(text)||"NONE".equals(text))return List.of();
        List<Interval> out=new ArrayList<>();
        for(String part:text.split(",")){
            String[] bounds=part.split("-",-1);
            if(bounds.length!=2)throw new IllegalArgumentException("標準非稼働時間の設定が不正です。");
            LocalTime start=parseClock(bounds[0],false),end=parseClock(bounds[1],true);
            boolean nextDay="24:00".equals(bounds[1])||!end.isAfter(start);
            if(start.equals(end)&&!"24:00".equals(bounds[1]))
                throw new IllegalArgumentException("非稼働の開始と終了が同じです。");
            out.add(new Interval(start,end,nextDay));
        }
        return out;
    }
    public static void validateWeekday(String text){
        if("OFF".equals(text)||"NONE".equals(text))return;
        if(text==null||text.isBlank()||text.length()>220)
            throw new IllegalArgumentException("曜日別の非稼働時間は220文字以内で指定してください。");
        for(String part:text.split(",",-1)){
            String[] bounds=part.split("-",-1);
            if(bounds.length!=2)throw new IllegalArgumentException("非稼働時間はHH:mm-HH:mm形式で指定してください。");
            LocalTime from=parseClock(bounds[0],false),to=parseClock(bounds[1],true);
            if(from.equals(to)&&!"24:00".equals(bounds[1]))
                throw new IllegalArgumentException("非稼働時間の開始と終了は異なる時刻にしてください。");
        }
    }
    public static LocalTime parseClock(String text,boolean allow24){
        if(allow24&&"24:00".equals(text))return LocalTime.MIDNIGHT;
        if(text==null||!text.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw new IllegalArgumentException("時刻は00:00～24:00の形式で指定してください。");
        return LocalTime.parse(text);
    }
    public LocalTime shift(String key,String fallback){return parseClock(value("shift."+key,fallback),false);}

    /** 日別の明示設定は曜日標準より優先する。休日出勤でも停止区間は別途差し引く。 */
    public Set<LocalDate> holidays(Connection c,LocalDate from,LocalDate to) throws SQLException {
        Set<LocalDate> result=new HashSet<>(),explicitWorkdays=new HashSet<>();
        Set<Integer> standardDays=weekdays();
        for(LocalDate day=from;!day.isAfter(to);day=day.plusDays(1))
            if(standardDays.contains(day.getDayOfWeek().getValue()))result.add(day);
        try(PreparedStatement p=c.prepareStatement("SELECT holiday_date FROM factory_holidays WHERE deleted=0 " +
                "AND holiday_date BETWEEN ? AND ?")){
            p.setDate(1,java.sql.Date.valueOf(from));p.setDate(2,java.sql.Date.valueOf(to));
            try(ResultSet rs=p.executeQuery()){while(rs.next())result.add(rs.getDate(1).toLocalDate());}
        }
        try(PreparedStatement p=c.prepareStatement("SELECT work_date,day_type FROM factory_calendar_exceptions " +
                "WHERE deleted=0 AND work_date BETWEEN ? AND ?")){
            p.setDate(1,java.sql.Date.valueOf(from));p.setDate(2,java.sql.Date.valueOf(to));
            try(ResultSet rs=p.executeQuery()){while(rs.next()){
                LocalDate day=rs.getDate(1).toLocalDate();
                if("WORKDAY".equals(rs.getString(2)))explicitWorkdays.add(day);
                else result.add(day);
            }}
        }
        result.removeAll(explicitWorkdays);
        return result;
    }

    /** 連続運転でも解除できない、日付で明示登録した終日休日だけを取得する。 */
    public static Set<LocalDate> explicitHolidays(Connection c,LocalDate from,LocalDate to) throws SQLException {
        Set<LocalDate> result=new HashSet<>();
        try(PreparedStatement p=c.prepareStatement("SELECT holiday_date FROM factory_holidays " +
                "WHERE deleted=0 AND holiday_date BETWEEN ? AND ?")){
            p.setDate(1,java.sql.Date.valueOf(from));p.setDate(2,java.sql.Date.valueOf(to));
            try(ResultSet rs=p.executeQuery()){while(rs.next())result.add(rs.getDate(1).toLocalDate());}
        }
        try(PreparedStatement p=c.prepareStatement("SELECT work_date,day_type FROM factory_calendar_exceptions " +
                "WHERE deleted=0 AND work_date BETWEEN ? AND ?")){
            p.setDate(1,java.sql.Date.valueOf(from));p.setDate(2,java.sql.Date.valueOf(to));
            try(ResultSet rs=p.executeQuery()){while(rs.next()){
                LocalDate day=rs.getDate(1).toLocalDate();
                if("HOLIDAY".equals(rs.getString(2)))result.add(day);else result.remove(day);
            }}
        }
        return result;
    }

    /** 休日ｶﾚﾝﾀﾞｰの部分停止は優先順位に関係なく必ず適用する。 */
    public static List<Window> stops(Connection c,LocalDateTime from,LocalDateTime to) throws SQLException {
        List<Window> out=new ArrayList<>();
        try(PreparedStatement p=c.prepareStatement("SELECT start_at,end_at FROM factory_calendar_stops " +
                "WHERE deleted=0 AND start_at<? AND end_at>? ORDER BY start_at LIMIT 10001")){
            p.setTimestamp(1,Timestamp.valueOf(to));p.setTimestamp(2,Timestamp.valueOf(from));
            try(ResultSet rs=p.executeQuery()){while(rs.next()){
                if(out.size()>=10000)throw new IllegalArgumentException("休日停止時間が多すぎます。期間を短くしてください。");
                out.add(new Window(rs.getTimestamp(1).toLocalDateTime(),rs.getTimestamp(2).toLocalDateTime()));
            }}
        }
        return out;
    }

    /** 値は検証済みのものだけ受け付ける。工場別app_settingsへ版付きで保存する。 */
    public static void save(Connection c,String key,String value,String actor) throws SQLException {
        String full=PREFIX+key;
        try(PreparedStatement p=c.prepareStatement("INSERT INTO app_settings(setting_key,setting_value,updated_by) " +
                "VALUES(?,?,?) ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value)," +
                "updated_by=VALUES(updated_by),version=version+1,deleted=0,updated_at=CURRENT_TIMESTAMP")){
            p.setString(1,full);p.setString(2,value);p.setString(3,actor);p.executeUpdate();
        }
    }
}
