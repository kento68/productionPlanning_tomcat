package service;

import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 設備稼働・休日に関する日時計算の唯一の基準。
 * 休日の0時から24時は実稼働に含めない。夜勤の跨ぎは予定ﾊﾞｰには残すが、
 * 休日の時間だけ停止として扱い、残りの必要工数は休日明けへ繰り延べる。
 * ﾙｰﾙ未登録の設備は24時間ｼﾌﾄを採用するが、登録休日は必ず停止する。
 */
public final class MachineWorkCalendar {
    public record Rule(int weekday, LocalTime from, LocalTime to) { }
    public record Window(LocalDateTime start, LocalDateTime end) { }
    public record Schedule(LocalDateTime desired, LocalDateTime start, LocalDateTime end,
                           List<Window> running, long workingMinutes, long stoppedMinutes, String reason) { }
    private MachineWorkCalendar() { }

    public static List<Rule> rules(Connection c, String machine) throws SQLException {
        List<Rule> result = new ArrayList<>();
        try (PreparedStatement p = c.prepareStatement("SELECT weekday,start_time,end_time FROM machine_operating_hours " +
                "WHERE machine_code=? AND enabled=1 ORDER BY weekday,start_time")) {
            p.setString(1, machine);
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next()) result.add(new Rule(rs.getInt(1), rs.getTime(2).toLocalTime(), rs.getTime(3).toLocalTime()));
            }
        }
        return result;
    }

    /** 重複した休日ﾚｺｰﾄﾞも日付ごとに一度だけ判定する。 */
    public static Set<LocalDate> holidays(Connection c) throws SQLException {
        // 既存呼出元も日曜標準・日別例外を含める。対象年は休日入力可能な範囲と一致する。
        return FactoryCalendarPolicy.load(c).holidays(c,LocalDate.of(2000,1,1),LocalDate.of(2100,12,31));
    }

    /** 設備ﾙｰﾙがない場合も休日停止とする。既存の登録休日ﾏｽﾀは更新しない。 */
    public static List<Rule> effectiveRules(List<Rule> configured) {
        if (configured != null && !configured.isEmpty()) return List.copyOf(configured);
        List<Rule> fallback = new ArrayList<>();
        for (int weekday = 1; weekday <= 7; weekday++)
            fallback.add(new Rule(weekday, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT));
        return fallback;
    }

    /**
     * 重複ｼﾌﾄを結合し、稼働工数が二重計上されることを防ぐ。
     * 開始日前夜の夜勤が対象日に食い込むため、検索開始日の前日から作成する。
     */
    public static List<Window> windows(List<Rule> configured, Set<LocalDate> holidays,
                                       LocalDateTime from, LocalDateTime to, boolean continuous) {
        if (from == null || to == null || !to.isAfter(from)) return List.of();
        if (ChronoUnit.DAYS.between(from, to) > 4200)
            throw new IllegalArgumentException("稼働日程の検索範囲が大きすぎます。");
        if (continuous) return List.of(new Window(from, to));
        List<Window> raw = new ArrayList<>();
        List<Rule> rules = effectiveRules(configured);
        Set<LocalDate> off = holidays == null ? Set.of() : holidays;
        for (LocalDate day = from.toLocalDate().minusDays(1); !day.isAfter(to.toLocalDate()); day = day.plusDays(1)) {
            if (off.contains(day)) continue;
            for (Rule rule : rules) {
                if (rule.weekday() != day.getDayOfWeek().getValue()) continue;
                LocalDateTime begin = day.atTime(rule.from());
                LocalDateTime end = day.atTime(rule.to());
                if (!end.isAfter(begin)) end = end.plusDays(1);
                // 前日の夜勤が登録休日へ食い込む場合も、その休日部分は停止する。
                // 開始日のﾙｰﾙで翌日まで延長しても、登録休日を通過させない。
                if (end.toLocalDate().isAfter(day) && off.contains(day.plusDays(1)))
                    end = day.plusDays(1).atStartOfDay();
                begin = begin.isBefore(from) ? from : begin;
                end = end.isAfter(to) ? to : end;
                if (end.isAfter(begin)) raw.add(new Window(begin, end));
            }
        }
        raw.sort(Comparator.comparing(Window::start).thenComparing(Window::end));
        List<Window> merged = new ArrayList<>();
        for (Window next : raw) {
            if (!merged.isEmpty() && !merged.get(merged.size() - 1).end().isBefore(next.start())) {
                Window old = merged.remove(merged.size() - 1);
                merged.add(new Window(old.start(), old.end().isAfter(next.end()) ? old.end() : next.end()));
            } else merged.add(next);
        }
        return List.copyOf(merged);
    }

    /**
     * 希望開始が非稼働なら次の稼働開始を提案し、指定された実作業分数だけ稼働枠を消費する。
     * 暦日上の停止中は工数を消費しない。日時補正はこの戻り値を保存前画面へ提示してから確定する。
     */
    public static Schedule schedule(List<Rule> rules, Set<LocalDate> holidays,
                                    LocalDateTime desired, long workMinutes, boolean continuous) {
        if (desired == null || workMinutes < 1 || workMinutes > 8760L * 60)
            throw new IllegalArgumentException("開始日時と工数（1分～8760時間）を確認してください。");
        // 登録休日での「新規開始」は、管理者の連続運転指定でも禁止する。
        // 既に始まった計画が休日を跨ぐことは認め、通常運転は該当時間を停止扱いとする。
        Set<LocalDate> off = holidays == null ? Set.of() : holidays;
        LocalDateTime searchFrom = desired;
        int skippedDays=0;
        while (off.contains(searchFrom.toLocalDate())) {
            if (++skippedDays>4000) throw new IllegalArgumentException("休日が長期間続いています。休日ｶﾚﾝﾀﾞｰを確認してください。");
            searchFrom = searchFrom.toLocalDate().plusDays(1).atStartOfDay();
        }
        if (continuous) {
            LocalDateTime end = searchFrom.plusMinutes(workMinutes);
            return new Schedule(desired, searchFrom, end,
                    List.of(new Window(searchFrom, end)), workMinutes, 0,
                    searchFrom.equals(desired) ? "連続運転（管理者許可）" : "登録休日の開始禁止：次の稼働日へ移動");
        }
        // 通常の計画では数日間だけを走査する。遠い将来まで毎回展開すると画面の応答が遅くなる。
        // 工数を確保できない場合のみ探索範囲を広げ、稼働枠不足を推測で補完しない。
        List<Window> running = new ArrayList<>();
        long left = workMinutes;
        LocalDateTime start = null, end = null;
        for (int span : new int[]{28, 120, 500, 2000, 4000}) {
            List<Window> available = windows(rules, holidays, searchFrom, searchFrom.plusDays(span), false);
            running.clear();
            left = workMinutes;
            start = null;
            end = null;
            for (Window w : available) {
                long usable = ChronoUnit.MINUTES.between(w.start(), w.end());
                if (usable <= 0) continue;
                if (start == null) start = w.start();
                long consumed = Math.min(usable, left);
                end = w.start().plusMinutes(consumed);
                running.add(new Window(w.start(), end));
                left -= consumed;
                if (left == 0) break;
            }
            if (left == 0) break;
        }
        if (left > 0 || start == null || end == null)
            throw new IllegalArgumentException("指定工数を確保できません。設備の稼働曜日・休日を確認してください。");
        long elapsed = ChronoUnit.MINUTES.between(start, end);
        String reason = start.equals(desired) ? "補正なし" :
                ((holidays != null && holidays.contains(desired.toLocalDate())) ? "休日・非稼働時間" : "設備の非稼働時間") + "のため次の稼働枠へ移動";
        return new Schedule(desired, start, end, List.copyOf(running), workMinutes, elapsed - workMinutes, reason);
    }

    /** 従来のpublic APIを保持。整数時間の既存呼出元でも同じ計算結果を得る。 */
    public static Window calculate(List<Rule> rules, Set<LocalDate> holidays, LocalDateTime desired, long hours) {
        Schedule s = schedule(rules, holidays, desired, Math.multiplyExact(hours, 60), false);
        return new Window(s.start(), s.end());
    }

    /** 納期逆算も同じ結合済み稼働枠を使う（夜勤開始日基準）。 */
    public static LocalDateTime backwards(List<Rule> rules, Set<LocalDate> holidays,
                                          LocalDateTime deadline, long hours) {
        return backwardsMinutes(rules, holidays, deadline, Math.multiplyExact(hours, 60));
    }

    /** 分精度で逆算する。小数工数を時間単位へ切り上げて早すぎる開始にしない。 */
    public static LocalDateTime backwardsMinutes(List<Rule> rules, Set<LocalDate> holidays,
                                                 LocalDateTime deadline, long workMinutes) {
        if (deadline == null || workMinutes < 1 || workMinutes > 8760L * 60)
            throw new IllegalArgumentException("工数は1分～8760時間で入力してください。");
        for (int span : new int[]{28, 120, 500, 2000, 4000}) {
            List<Window> list = windows(rules, holidays, deadline.minusDays(span), deadline, false);
            long remaining = workMinutes;
            for (int i = list.size() - 1; i >= 0; i--) {
                Window w = list.get(i);
                long minutes = ChronoUnit.MINUTES.between(w.start(), w.end());
                if (minutes >= remaining) return w.end().minusMinutes(remaining);
                remaining -= minutes;
            }
        }
        throw new IllegalArgumentException("納期前に工数を確保できません。稼働日・休日を確認してください。");
    }
}
