package service;

import java.math.*;
import java.time.*;
import java.util.*;

/** Other/holidayの丸め順と補正順を保持する互換計算。通常の営業日計算へ置き換えない。 */
public final class CompatibilityCalculator {
    private CompatibilityCalculator() {
    }

    /** VBA CLngの偶数丸めとLong範囲を再現する。取り数0/丸め後0は明示的に計算不能にする。 */
    public static long hours(BigDecimal cycle, BigDecimal qty, BigDecimal cavities) {
        if (cycle == null || qty == null || cavities == null)
            throw new IllegalArgumentException("ｻｲｸﾙ・必要個数・取り数が未設定です。手動工数を指定してください。");
        long c = clng(cycle), q = clng(qty), n = clng(cavities);
        if (c <= 0 || q < 0 || n <= 0)
            throw new IllegalArgumentException("ｻｲｸﾙ・取り数は整数化後に1以上が必要です。手動値を保持してください。");
        long seconds = clng(BigDecimal.valueOf(c).multiply(BigDecimal.valueOf(q)).divide(BigDecimal.valueOf(n), 20,
                RoundingMode.HALF_EVEN));
        return BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(3600), 0, RoundingMode.UP).longValueExact();
    }

    private static long clng(BigDecimal n) {
        return n.setScale(0, RoundingMode.HALF_EVEN).intValueExact();
    }

    /** 休日の年を比較しない・重複を数える現行VBAの仕様を意図的に保持する。 */
    public static LocalDate holidayEnd(LocalDate start, LocalDate end, List<LocalDate> holidays) {
        long days = java.time.temporal.ChronoUnit.DAYS.between(start, end);
        if (days < 0 || days > 36600)
            throw new IllegalArgumentException("工数の期間を確認してください。");
        long count = 0, extra = 0;
        for (long j = 0; j <= days; j++)
            count += matches(start.plusDays(j), holidays);
        for (long n = 1; n <= count; n++)
            extra += matches(end.plusDays(n), holidays);
        end = end.plusDays(count + extra);
        end = end.plusDays(matches(end, holidays));
        // VBAの最後のﾙｰﾌﾟは、休日行順に変更後の完了日を再比較する。
        for (LocalDate h : holidays)
            if (sameMonthDay(h, end))
                end = end.plusDays(1);
        return end;
    }

    private static boolean sameMonthDay(LocalDate a, LocalDate b) {
        return a.getMonthValue() == b.getMonthValue() && a.getDayOfMonth() == b.getDayOfMonth();
    }

    private static long matches(LocalDate d, List<LocalDate> h) {
        return h.stream().filter(v -> sameMonthDay(d, v)).count();
    }
    public record End(LocalDate date, LocalTime time) {
    }
    public static End end(LocalDate start, LocalTime time, long hours, List<LocalDate> holidays) {
        long h = Math.addExact(time.getHour(), hours);
        LocalDate d = holidayEnd(start, start.plusDays(h / 24), holidays);
        LocalTime t = h < 24 ? time.plusHours(hours) : LocalTime.of((int) (h % 24), 0);
        return new End(d, t);
    }

    public static BigDecimal number(Map<String, String> v, String key) {
        String s = v.get(key);
        return s == null || s.isBlank() ? null : new BigDecimal(s);
    }

    /** 手動工数・手動終了日・手動時刻は消さない。計算はﾕｰｻﾞｰの明示操作時だけ呼ぶ。 */
    public static void calculate(Map<String, String> v, List<LocalDate> holidays) {
        if (!"生産".equals(v.getOrDefault("work_type", "生産")))
            throw new IllegalArgumentException("付帯作業は手動工数と手動完了日時で登録してください。");
        if ("段取".equals(v.get("machine_code")) || "段取".equals(v.get("status"))) {
            if (number(v, "manual_hours") == null)
                throw new IllegalArgumentException("段取は手動工数または手動完了日時を指定し、計算せず保存してください。");
        }
        BigDecimal manual = number(v, "manual_hours");
        long hours = manual != null
                ? manual.longValueExact()
                : hours(number(v, "cycle_seconds"), number(v, "required_quantity"), number(v, "cavities"));
        End end = end(LocalDate.parse(Objects.requireNonNull(v.get("start_date"), "開始日が必要です。")),
                LocalTime.parse(Objects.requireNonNull(v.get("start_time"), "開始時刻が必要です。")), hours, holidays);
        if (manual == null)
            v.put("calculated_hours", Long.toString(hours));
        v.put("calculated_end_date", end.date.toString());
        v.put("calculated_end_time", end.time.toString());
        if (v.get("status") == null || v.get("status").isBlank())
            v.put("status", "進行中");
    }

    public static String effective(Map<String, String> p, String manual, String calculated) {
        String m = p.get(manual);
        return m == null || m.isBlank() ? p.get(calculated) : m;
    }

    public static LocalDate endDate(Map<String, String> p) {
        String s = effective(p, "manual_end_date", "calculated_end_date");
        return s == null ? null : LocalDate.parse(s);
    }

    public static BigDecimal dailyKg(BigDecimal cycle, BigDecimal grams) {
        if (cycle == null || cycle.signum() <= 0 || grams == null)
            throw new IllegalArgumentException("材料計算に必要なｻｲｸﾙ・単量がありません。");
        return BigDecimal.valueOf(86400).multiply(grams).divide(cycle.multiply(BigDecimal.valueOf(1000)), 12,
                RoundingMode.HALF_UP);
    }
}
