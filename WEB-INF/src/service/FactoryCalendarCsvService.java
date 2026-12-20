package service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;
import model.User;
import util.Database;

/** 時間帯を含む休日CSVを解析し、差分確認後に工場別DBへ一括保存する。 */
public final class FactoryCalendarCsvService {
    private FactoryCalendarCsvService(){ }
    public record Input(LocalDate date,String mode,String reason,List<FactoryCalendarService.Stop> stops) { }
    public record Preview(String token,long expiresAt,List<Input> changes,
                          Map<LocalDate,String> before,int unchanged,List<HolidayCsvBatch.Change> display) { }
    private static final Set<String> MODES=Set.of("STANDARD","HOLIDAY","WORKDAY","PARTIAL");
    private static final Set<String> STOP_TYPES=Set.of("DAY","NIGHT","CUSTOM");

    public static boolean detailed(byte[] bytes,String charset){
        List<List<String>> rows=new CsvReader().read(HolidayCsvBatch.decode(bytes,charset));
        return !rows.isEmpty()&&rows.get(0).stream().anyMatch(s->"mode".equalsIgnoreCase(s.strip())||"停止区分".equals(s.strip()));
    }
    private static Map<String,Integer> header(List<String> names){
        Map<String,Integer> columns=new HashMap<>();
        for(int i=0;i<names.size();i++){
            String name=names.get(i).strip().toLowerCase(Locale.ROOT);
            name=switch(name){
                case "日付"->"date";case "停止区分"->"mode";case "停止種別"->"stop_type";
                case "開始日時"->"start_at";case "終了日時"->"end_at";case "備考","理由"->"reason";
                default->name;
            };
            if(columns.putIfAbsent(name,i)!=null)throw new IllegalArgumentException("CSV見出しが重複しています: "+name);
        }
        for(String key:List.of("date","mode","stop_type","start_at","end_at","reason"))
            if(!columns.containsKey(key))throw new IllegalArgumentException("時間帯CSVに必要な見出しがありません: "+key);
        return columns;
    }
    private static String cell(List<String> row,Map<String,Integer> columns,String key){
        int index=columns.get(key);return index<row.size()?row.get(index).strip():"";
    }
    private static LocalDateTime time(String text){
        try{return LocalDateTime.parse(text.replace(' ','T'));}
        catch(RuntimeException ex){throw new IllegalArgumentException("日時はYYYY-MM-DDTHH:mm形式で指定してください: "+text);}
    }
    public static List<Input> parse(byte[] bytes,String charset){
        if(bytes==null||bytes.length==0||bytes.length>HolidayCsvBatch.MAX_CSV_BYTES)
            throw new IllegalArgumentException("CSVは2MB以内のﾌｧｲﾙを指定してください。");
        List<List<String>> rows=new CsvReader().read(HolidayCsvBatch.decode(bytes,charset));
        if(rows.size()<2)throw new IllegalArgumentException("時間帯CSVにﾃﾞｰﾀがありません。");
        Map<String,Integer> columns=header(rows.get(0));
        Map<LocalDate,String> modes=new LinkedHashMap<>(),reasons=new LinkedHashMap<>();
        Map<LocalDate,List<FactoryCalendarService.Stop>> stops=new LinkedHashMap<>();
        for(int n=1;n<rows.size();n++){
            List<String> row=rows.get(n);if(row.stream().allMatch(String::isBlank))continue;
            try{
                LocalDate date=LocalDate.parse(cell(row,columns,"date"));
                if(date.getYear()<2000||date.getYear()>2100)throw new IllegalArgumentException("日付は2000～2100年で指定してください。");
                String mode=cell(row,columns,"mode").toUpperCase(Locale.ROOT),
                        type=cell(row,columns,"stop_type").toUpperCase(Locale.ROOT),
                        startText=cell(row,columns,"start_at"),endText=cell(row,columns,"end_at"),
                        reason=cell(row,columns,"reason").replace('\u3000',' ').trim();
                String stopReason=columns.containsKey("stop_reason")?
                        cell(row,columns,"stop_reason").replace('\u3000',' ').trim():reason;
                if(!MODES.contains(mode))throw new IllegalArgumentException("停止区分が不正です。");
                if(reason.length()>255||reason.matches("(?s).*[<>`\\p{Cntrl}].*")||
                        stopReason.length()>255||stopReason.matches("(?s).*[<>`\\p{Cntrl}].*"))
                    throw new IllegalArgumentException("備考に不正な文字があります。");
                String previous=modes.putIfAbsent(date,mode);
                if(previous!=null&&!previous.equals(mode))throw new IllegalArgumentException("同日の停止区分が異なります。");
                if(reasons.putIfAbsent(date,reason)!=null&&!reasons.get(date).equals(reason))
                    throw new IllegalArgumentException("同日の備考が異なります。");
                List<FactoryCalendarService.Stop> group=stops.computeIfAbsent(date,key->new ArrayList<>());
                if(!type.isEmpty()||!startText.isEmpty()||!endText.isEmpty()){
                    if(!"PARTIAL".equals(mode)||!STOP_TYPES.contains(type)||startText.isEmpty()||endText.isEmpty())
                        throw new IllegalArgumentException("停止種別と開始・終了日時を確認してください。");
                    LocalDateTime start=time(startText),end=time(endText);
                    if(!start.toLocalDate().equals(date)||!end.isAfter(start)||end.isAfter(start.plusDays(1)))
                        throw new IllegalArgumentException("停止日時は指定日から24時間以内で指定してください。");
                    FactoryCalendarService.Stop stop=new FactoryCalendarService.Stop(0,type,start.toString(),end.toString(),stopReason);
                    if(group.stream().anyMatch(old->old.type().equals(type)&&old.start().equals(stop.start())
                            &&old.end().equals(stop.end())))throw new IllegalArgumentException("同じ停止時間が重複しています。");
                    group.add(stop);
                }
                if(modes.size()>HolidayCsvBatch.MAX_ROWS)throw new IllegalArgumentException("CSVは2000日以内で指定してください。");
            }catch(RuntimeException ex){throw new IllegalArgumentException((n+1)+"行目: "+ex.getMessage(),ex);}
        }
        if(modes.isEmpty())throw new IllegalArgumentException("取込対象がありません。");
        List<Input> result=new ArrayList<>();
        for(var entry:modes.entrySet()){
            List<FactoryCalendarService.Stop> period=stops.getOrDefault(entry.getKey(),List.of());
            if("PARTIAL".equals(entry.getValue())&&period.isEmpty())
                throw new IllegalArgumentException(entry.getKey()+" の部分停止に時間帯がありません。");
            if(!"PARTIAL".equals(entry.getValue())&&!period.isEmpty())
                throw new IllegalArgumentException(entry.getKey()+" の区分と停止時間が一致しません。");
            result.add(new Input(entry.getKey(),entry.getValue(),reasons.get(entry.getKey()),List.copyOf(period)));
        }
        return List.copyOf(result);
    }
    private static String state(String mode,String reason,List<FactoryCalendarService.Stop> stops){
        StringBuilder value=new StringBuilder(mode).append('|').append(reason);
        for(var stop:stops)value.append('|').append(stop.type()).append('@').append(stop.start())
                .append('>').append(stop.end()).append(':').append(stop.reason());
        return value.toString();
    }
    private static Map<LocalDate,String> current(Connection c,Collection<LocalDate> dates) throws SQLException {
        Set<YearMonth> months=new LinkedHashSet<>();for(LocalDate day:dates)months.add(YearMonth.from(day));
        Map<LocalDate,String> found=new HashMap<>();
        for(YearMonth month:months)for(var day:FactoryCalendarService.month(c,month)){
            LocalDate date=LocalDate.parse(day.date());
            found.put(date,state(day.mode(),day.reason(),day.stops()));
        }
        return found;
    }
    public static Preview preview(List<Input> inputs) throws Exception {
        try(Connection c=Database.open()){
            Map<LocalDate,String> before=current(c,inputs.stream().map(Input::date).toList());
            List<Input> changes=new ArrayList<>();List<HolidayCsvBatch.Change> display=new ArrayList<>();
            int unchanged=0;
            for(Input input:inputs){
                String old=before.get(input.date());
                String next=state(input.mode(),input.reason(),input.stops());
                if(next.equals(old)){unchanged++;continue;}
                changes.add(input);
                if(display.size()<80)display.add(new HolidayCsvBatch.Change(input.date().toString(),"変更",
                        old==null?"未登録":old,next));
            }
            return new Preview(UUID.randomUUID().toString(),System.currentTimeMillis()+900000,
                    List.copyOf(changes),Map.copyOf(before),unchanged,List.copyOf(display));
        }
    }
    /** 確定時に全対象の状態を再照合し、途中失敗なら設定変更を全件ﾛｰﾙﾊﾞｯｸする。 */
    public static int commit(Preview preview,User user) throws Exception {
        try(Connection c=Database.open()){
            try(PreparedStatement lock=c.prepareStatement("SELECT GET_LOCK(CONCAT(DATABASE(), ':holiday_calendar'),5)");
                    ResultSet rs=lock.executeQuery()){
                if(!rs.next()||rs.getInt(1)!=1)throw new IllegalArgumentException("他の担当者が休日を更新中です。");
            }
            try{
                c.setAutoCommit(false);
                Map<LocalDate,String> now=current(c,preview.before().keySet());
                if(!now.equals(preview.before()))throw new IllegalArgumentException("休日設定が更新されています。CSVを再確認してください。");
                for(Input input:preview.changes())FactoryCalendarService.saveStoredDay(c,input.date(),
                        input.mode(),input.reason(),input.stops(),user);
                c.commit();return preview.changes().size();
            }catch(Exception ex){c.rollback();throw ex;}
            finally{try(PreparedStatement unlock=c.prepareStatement("SELECT RELEASE_LOCK(CONCAT(DATABASE(), ':holiday_calendar'))")){
                unlock.executeQuery().close();}catch(SQLException ignored){/* 接続終了でも解放される */}}
        }
    }
}
