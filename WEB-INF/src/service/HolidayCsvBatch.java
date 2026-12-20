package service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.LocalDate;
import java.util.*;

/** 休日CSVの厳格な入力検証。CSV解析だけを担当しDBに触れない。 */
public final class HolidayCsvBatch {
    private HolidayCsvBatch() {
    }

    // CSVﾊﾟｰｽと差分ﾌﾟﾚﾋﾞｭｰの受け渡し用ﾃﾞｰﾀ。外部から値を書き換えられないrecordを使う。
    public record Input(LocalDate date, boolean holiday, String label) {
    }
    public record Entry(LocalDate date, boolean holiday, String label, boolean before, String beforeLabel) {
    }
    public record Change(String date, String operation, String before, String after) {
    }
    public record Preview(String token, long expiresAt, List<Entry> entries,
                          int additions, int removals, int renames, int unchanged, List<Change> changes) {
    }

    public static final int MAX_CSV_BYTES = 2_000_000;
    public static final int MAX_ROWS = 2000;

    /** CSVの文字化けによる誤登録を防ぐため、許可した文字ｺｰﾄﾞだけで厳格にﾃﾞｺｰﾄﾞする。 */
    static String decode(byte[] input, String charset) {
        if(!Set.of("UTF-8","MS932").contains(charset))
            throw new IllegalArgumentException("文字ｺｰﾄﾞはUTF-8またはShift_JISを指定してください。");
        Charset cs=charset.equals("MS932")?Charset.forName("windows-31j"):StandardCharsets.UTF_8;
        try {
            return cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                  .onUnmappableCharacter(CodingErrorAction.REPORT)
                  .decode(ByteBuffer.wrap(input)).toString();
        } catch(CharacterCodingException ex) {
            throw new IllegalArgumentException("CSVの文字ｺｰﾄﾞが一致しません。UTF-8 / Shift_JISを変更してください。");
        }
    }
    private static LocalDate parseDate(String value) {
        String s=value.strip().replace('/','-').replace('.','-');
        var m=java.util.regex.Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").matcher(s);
        if(!m.matches())throw new IllegalArgumentException("日付はYYYY-MM-DD形式で入力してください: "+value);
        try {return HolidayCalendarService.date(String.format(Locale.ROOT,"%04d-%02d-%02d",
            Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3))));}
        catch(Exception ex){throw new IllegalArgumentException("CSVの日付が不正です: "+value);}
    }
    private static boolean status(String value) {
        String s=value.strip().toLowerCase(Locale.ROOT);
        if(Set.of("1","休日","登録","true","yes").contains(s))return true;
        if(Set.of("0","稼働日","解除","false","no").contains(s))return false;
        throw new IllegalArgumentException("休日区分は 1（休日）または 0（稼働日）で指定してください: "+value);
    }

    /** ﾍｯﾀﾞｰ・日付重複・休日区分・件数を先にすべて検証してから変更候補を返す。 */
    public static List<Input> parse(byte[] bytes,String charset) {
        if(bytes==null||bytes.length==0)throw new IllegalArgumentException("CSVﾌｧｲﾙが空です。");
        if(bytes.length>MAX_CSV_BYTES)throw new IllegalArgumentException("CSVは2MB以内にしてください。");
        List<List<String>> all=new CsvReader().read(decode(bytes,charset));
        if(all.size()<2)throw new IllegalArgumentException("見出し行とﾃﾞｰﾀ行を含むCSVを指定してください。");
        var header=all.get(0);Map<String,Integer> columns=new HashMap<>();
        for(int i=0;i<header.size();i++){
            String name=header.get(i).strip().toLowerCase(Locale.ROOT);
            name=switch(name){case "日付","休日設定日","holiday_date"->"date";
                case "休日区分","区分","休日\u30d5\u30e9\u30b0","is_holiday"->"holiday";
                case "休日名","名称","備考"->"label";default->name;};
            if(columns.put(name,i)!=null)throw new IllegalArgumentException("CSVの見出しが重複しています: "+name);
        }
        for(String required:List.of("date","holiday"))if(!columns.containsKey(required))
            throw new IllegalArgumentException("CSVの見出しに date,holiday が必要です。");
        LinkedHashMap<LocalDate,Input> results=new LinkedHashMap<>();
        for(int index=1;index<all.size();index++){
            List<String> row=all.get(index);
            if(row.stream().allMatch(String::isBlank))continue;
            int line=index+1;
            try {
                int dateColumn=columns.get("date"), statusColumn=columns.get("holiday");
                if(row.size()<=Math.max(dateColumn,statusColumn))throw new IllegalArgumentException("列が不足しています。");
                LocalDate day=parseDate(row.get(dateColumn));boolean holiday=status(row.get(statusColumn));
                int labelColumn=columns.getOrDefault("label",-1);
                String label=labelColumn>=0&&row.size()>labelColumn?row.get(labelColumn).strip():null;
                if(label!=null&&(label.length()>200||label.contains("\u0000")||label.contains("\r")||label.contains("\n")))
                    throw new IllegalArgumentException("休日名は200文字以内の1行で指定してください。");
                // CSV式入力を保存しても画面への出力はtextContent、CSVはInputs.csvで無害化する。
                if(results.putIfAbsent(day,new Input(day,holiday,holiday?label:""))!=null)
                    throw new IllegalArgumentException("同じ日付が2行以上あります: "+day);
            }catch(IllegalArgumentException ex){throw new IllegalArgumentException(line+"行目: "+ex.getMessage());}
            if(results.size()>MAX_ROWS)throw new IllegalArgumentException("一度に取り込めるのは2000日までです。");
        }
        if(results.isEmpty())throw new IllegalArgumentException("取り込む日付がありません。");
        return List.copyOf(results.values());
    }
}
