package util;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.*;
import java.util.*;
import model.Entity;

/** form入力値の正規化・検証を画面とDB保存の間で必ず実施する。原文取込は別経路で保存する。 */
public final class Inputs {
    private Inputs() {
    }
    public static final List<String> STATUSES = List.of("停止中", "未着手", "進行中", "未完了", "完了", "段取");
    public static final List<String> WORK_TYPES = List.of("生産", "型替え", "材料替え", "色替え", "清掃", "点検", "その他");
    /** 日本語を許可し、全角英数字記号・空白だけを半角化。互換文字全体のNFKC変換は行わない。 */
    public static String normalize(String value) {
        if (value == null)
            return "";
        StringBuilder b = new StringBuilder();
        for (char ch : value.toCharArray())
            b.append(ch == '\u3000' ? ' ' : ch >= '\uFF01' && ch <= '\uFF5E' ? (char) (ch - 0xFEE0) : ch);
        return b.toString().trim().replaceAll(" +", " ");
    }

    /** ｶﾀｶﾅ項目だけに使用する半角化。濁点を含む2文字表現も維持する。 */
    public static String kana(String value) {
        String s = normalize(value);
        for (char c = '\uFF61'; c <= '\uFF9D'; c++) {
            String half = String.valueOf(c), full = Normalizer.normalize(half, Normalizer.Form.NFKC);
            s = s.replace(Normalizer.normalize(half + "ﾞ", Normalizer.Form.NFKC), half + "ﾞ")
                    .replace(Normalizer.normalize(half + "ﾟ", Normalizer.Form.NFKC), half + "ﾟ").replace(full, half);
        }
        return s;
    }

    public static void safe(String s) {
        if (s.matches("(?s).*[<>\"'`\\\\;&|\\p{Cntrl}].*"))
            throw new IllegalArgumentException("使用できない記号・制御文字が含まれています。");
    }

    /** null/空欄/0を区別し、数値と日付をｻｰﾊﾞｰ側で再ﾁｪｯｸする。 */
    // ------------------------------------------------------------
    // 処理概要：form入力値をDB登録前に正規化する
    // 目的 ：表記ゆれ、登録ｴﾗｰ、画面表示不具合を防止する
    // 処理内容：前後ｽﾍﾟｰｽ除去、半角変換、不正文字・型・必須項目の確認
    // 注意点 ：空欄はnull、数値0は0として保持し、計算欄は送信値を採用しない
    // ------------------------------------------------------------
    public static Map<String, String> validate(Entity e, Map<String, String> raw) {
        Map<String, String> v = new LinkedHashMap<>();
        for (Entity.Field f : e.fields()) {
            if (f.type().equals("calculated"))
                continue;
            String s = normalize("work_type".equals(f.name()) && raw.get(f.name()) == null ? "生産"
                    : "holiday_operation".equals(f.name()) && (raw.get(f.name()) == null || raw.get(f.name()).isBlank()) ? "STOP" : raw.get(f.name()));
            safe(s);
            if (f.required() && s.isEmpty())
                throw new IllegalArgumentException(f.label() + "は必須です。");
            if (s.length() > f.max())
                throw new IllegalArgumentException(f.label() + "は" + f.max() + "文字以内です。");
            if (!s.isEmpty())
                try {
                    switch (f.type()) {
                        case "decimal", "signed", "integer", "slot" -> {
                            s = decimal(s, numericScale(f), numericMin(f), numericMax(f)).toPlainString();
                        }
                        case "date" -> s = sqlDate(LocalDate.parse(s)).toString();
                        case "time" -> {
                            LocalTime t = LocalTime.parse(s);
                            // 夜勤・設備稼働枠は08:30等もあるため分精度を許可する。秒単位は対象外。
                            if (t.getSecond() != 0 || t.getNano() != 0)
                                throw new IllegalArgumentException();
                            s = t.toString();
                        }
                        case "datetime-local" -> {
                            LocalDateTime dt = LocalDateTime.parse(s.replace(' ', 'T'));
                            sqlDate(dt.toLocalDate());
                            if (dt.getNano()!=0) throw new IllegalArgumentException();
                            s = dt.toString();
                        }
                        case "holidaymode" -> {
                            if (!Set.of("STOP", "CONTINUOUS").contains(s)) throw new IllegalArgumentException();
                        }
                        case "worktype" -> {
                            if (!WORK_TYPES.contains(s))
                                throw new IllegalArgumentException();
                        }
                        case "status" -> {
                            if (!STATUSES.contains(s))
                                throw new IllegalArgumentException();
                        }
                        case "identifier" -> {
                            if (!s.matches("[A-Za-z0-9_.-]+"))
                                throw new IllegalArgumentException();
                        }
                        case "color" -> {
                            if (!s.matches("#[0-9A-Fa-f]{6}"))
                                throw new IllegalArgumentException();
                        }
                        default -> {
                        }
                    }
                } catch (RuntimeException ex) {
                    throw new IllegalArgumentException(f.label() + "の形式・範囲を確認してください。");
                }
            v.put(f.name(), s.isEmpty() ? null : s);
        }
        if (e.route().equals("Settings")) {
            if (!Set.of("long_gap_years", "long_gap_months").contains(Objects.toString(v.get("setting_key"), "")))
                throw new IllegalArgumentException(
                        "設定ｷｰはlong_gap_yearsまたはlong_gap_monthsを指定してください。定期処理はTomcat環境変数で設定します。");
            String setting = v.get("setting_value");
            if (setting != null && !setting.matches("[0-9]{1,3}"))
                throw new IllegalArgumentException("久しぶり生産の閾値は0～999または空欄で指定してください。");
        }
        return v;
    }

    /** 入力値の桁数・範囲。既存DBの末尾ｾﾞﾛは許容するが指数表記や小数の整数項目は不可。 */
    public static BigDecimal decimal(String raw, int scale, String min, String max) {
        String s = normalize(raw);
        if (s.length()>64 || !s.matches("-?[0-9]+(?:\\.[0-9]+)?")) throw new IllegalArgumentException("数値の形式が不正です。");
        BigDecimal n = new BigDecimal(s).stripTrailingZeros();
        if (n.scale()>scale || n.compareTo(new BigDecimal(min))<0 || n.compareTo(new BigDecimal(max))>0)
            throw new IllegalArgumentException("数値の範囲・小数桁が不正です。");
        return n.scale()<0 ? n.setScale(0) : n;
    }
    public static int numericScale(Entity.Field f) {
        return switch(f.name()) {
            case "required_quantity", "order_quantity", "cavities" -> 0;
            default -> Set.of("integer","slot").contains(f.type()) ? 0 : 6;
        };
    }
    public static String numericMin(Entity.Field f) {
        if (f.type().equals("signed")) return "-999999999999.999999";
        return switch(f.name()) {
            case "slot", "item_id", "factory_part_id", "parent_plan_id", "cavities" -> "1";
            case "cycle_seconds" -> "0.000001";
            default -> "0";
        };
    }
    public static String numericMax(Entity.Field f) {
        return switch(f.name()) {
            case "required_quantity", "order_quantity" -> "999999999999";
            case "cavities" -> "10000";
            case "cycle_seconds" -> "36000";
            case "manual_hours", "setup_hours" -> "87600";
            case "slot" -> "4";
            default -> f.type().equals("integer") ? "9223372036854775807" : "999999999999.999999";
        };
    }
    private static LocalDate sqlDate(LocalDate d) {
        if (d.getYear()<1000 || d.getYear()>9999) throw new IllegalArgumentException();
        return d;
    }

    public static long id(String s) {
        try {
            String normalized=normalize(s);
            if (!normalized.matches("[0-9]{1,19}")) throw new NumberFormatException();
            long v = Long.parseLong(normalized);
            if (v < 1)
                throw new NumberFormatException();
            return v;
        } catch (Exception ex) {
            throw new IllegalArgumentException("IDが不正です。");
        }
    }

    public static boolean truth(String value) {
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    /** DBの小数末尾ｾﾞﾛだけを除き、数量・時間を読みやすく表示する。識別子には使用しない。 */
    public static String numeric(Object value) {
        if (value == null)
            return "";
        try {
            return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException ex) {
            return value.toString();
        }
    }

    /** 材料表の表示のみ小数3桁へ丸める。保存値・計算値の精度は変えない。 */
    public static String kilograms(Object value) {
        if (value == null)
            return "";
        return new BigDecimal(value.toString()).setScale(3, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    public static String html(Object v) {
        return v == null
                ? ""
                : v.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                        .replace("'", "&#39;");
    }

    public static String csv(Object v) {
        String s = v == null ? "" : v.toString(), check = s.stripLeading();
        if (!check.isEmpty() && "=+-@".indexOf(check.charAt(0)) >= 0
                || !s.isEmpty() && "\t\r\n".indexOf(s.charAt(0)) >= 0)
            s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
