package service;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 生産状況ﾀﾞｯｼｭﾎﾞｰﾄﾞと計画変更の一覧を組み立てる読み取り専用ｻｰﾋﾞｽ。
 * 日報の突合は既存のDailyReportSyncServiceに委ね、ここで別の照合ｷｰを導入しない。
 */
public final class PlanningInsightsService {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final List<String> CHANGED_FIELDS = List.of(
            "machine_code", "display_name", "order_no", "required_quantity", "status",
            "start_date", "start_time", "manual_end_date", "manual_end_time", "due_date");

    private PlanningInsightsService() { }

    /** 計画数量以上の良品が記録された、手配番号設定済みの計画だけを完了候補にする。 */
    public static boolean isCompletionCandidate(Map<String, String> p) {
        if (!"1".equals(p.get("comparison_enabled")) || "完了".equals(p.get("status"))) return false;
        if (Objects.toString(p.get("order_no"), "").trim().isEmpty()) return false;
        BigDecimal required = number(p.get("required_quantity"));
        return required.signum() > 0 && number(p.get("good_qty")).compareTo(required) >= 0;
    }

    private static BigDecimal number(String value) {
        try { return new BigDecimal(Objects.toString(value, "0")); }
        catch (NumberFormatException ex) { return BigDecimal.ZERO; }
    }

    private static LocalDate day(String value) {
        try { return value == null || value.isBlank() ? null : LocalDate.parse(value); }
        catch (RuntimeException ex) { return null; }
    }

    private static LocalDateTime instant(Map<String, String> p, String date, String time) {
        LocalDate d = day(p.get(date));
        try { return d == null || p.get(time) == null || p.get(time).isBlank()
                ? null : LocalDateTime.of(d, LocalTime.parse(p.get(time))); }
        catch (RuntimeException ex) { return null; }
    }

    private static List<Map<String, String>> plans(Connection c) throws SQLException {
        List<Map<String, String>> result = new ArrayList<>();
        // 通常画面と同じ上限を設け、閲覧だけでDBに過剰な負荷を掛けない。
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id,display_name,machine_code,status,work_type,order_no,required_quantity," +
                "start_date,start_time,manual_end_date,manual_end_time,calculated_end_date," +
                "calculated_end_time,due_date,holiday_operation FROM production_plans WHERE deleted=0 LIMIT 10001")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (result.size() >= 10000) throw new IllegalArgumentException("計画が1万件を超えています。表示条件を絞ってください。");
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++)
                        row.put(rs.getMetaData().getColumnLabel(i), rs.getString(i));
                    result.add(row);
                }
            }
        }
        return result;
    }

    /**
     * ﾀﾞｯｼｭﾎﾞｰﾄﾞは計画DBだけでも動作する。
     * 日報用ﾃｰﾌﾞﾙが未適用の場合、実績を0件と偽らず接続状態として警告する。
     */
    public static Map<String, Object> dashboard(Connection c) throws SQLException {
        LocalDate today = LocalDate.now(JST);
        LocalDateTime now = LocalDateTime.now(JST);
        List<Map<String, String>> plans = plans(c);
        List<Map<String, String>> actuals = List.of();
        String actualError = "";
        int unmatched = -1;
        try {
            actuals = DailyReportSyncService.progress(c);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM production_actuals a LEFT JOIN production_actual_links l ON l.actual_id=a.id " +
                    "WHERE l.actual_id IS NULL AND a.source_system IN ('RESIN_DAILY','RUBBER_DAILY')")) {
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) unmatched = rs.getInt(1); }
            }
        } catch (SQLException ex) {
            actualError = "電子日報の連携ﾃｰﾌﾞﾙを確認してください。実績による進捗・完了候補は表示できません。";
        }
        Map<String, Map<String, String>> progressById = new HashMap<>();
        for (Map<String, String> row : actuals) progressById.put(row.get("plan_id"), row);
        int todayPlans = 0, late = 0, delayed = 0, running = 0, missingOrder = 0;
        Set<String> machines = new HashSet<>();
        List<Map<String, String>> delayedPlans = new ArrayList<>();
        List<Map<String, String>> completions = new ArrayList<>();
        for (Map<String, String> p : plans) {
            if (!"生産".equals(Objects.toString(p.get("work_type"), "生産"))) continue;
            String id = p.get("id");
            Map<String, String> a = progressById.get(id);
            BigDecimal good = a == null ? BigDecimal.ZERO : number(a.get("good_qty"));
            BigDecimal required = number(p.get("required_quantity"));
            LocalDateTime begin = instant(p, "start_date", "start_time");
            LocalDateTime end = instant(p, "manual_end_date", "manual_end_time");
            if (end == null) end = instant(p, "calculated_end_date", "calculated_end_time");
            if ("進行中".equals(p.get("status")) && begin != null && end != null && !begin.isAfter(now) && end.isAfter(now)) {
                String machine=Objects.toString(p.get("machine_code"), "").trim();
                if(!machine.isEmpty())machines.add(machine);
                running++;
            }
            if (begin != null && begin.toLocalDate().equals(today)) todayPlans++;
            if (Objects.toString(p.get("order_no"), "").isBlank()) missingOrder++;
            boolean incomplete = !"完了".equals(p.get("status")) && (required.signum() <= 0 || good.compareTo(required) < 0);
            LocalDate due = day(p.get("due_date"));
            if (incomplete && due != null && due.isBefore(today)) late++;
            if (incomplete && a != null && "1".equals(a.get("comparison_enabled")) &&
                    required.signum() > 0 && begin != null && end != null && now.isAfter(begin) && end.isAfter(begin)) {
                double planned;
                try {
                    // 休日・設備停止・計画別非稼働を除いた実稼働時間で、お知らせ側と同じ予定進捗を使う。
                    planned=PlanningDecisionService.workingProgress(
                            PlanningAvailabilityService.runningWindows(c,p,begin,end),now);
                } catch (IllegalArgumentException ex) {
                    // 稼働枠を計算できない旧計画は、実績遅れと断定しない。
                    planned=-1d;
                }
                double done = Math.min(1d, good.divide(required, 6, java.math.RoundingMode.HALF_UP).doubleValue());
                if (planned >= 0d && planned - done > 0.05d) {
                    delayed++;
                    if (delayedPlans.size() < 20) delayedPlans.add(Map.of(
                            "id", id, "name", Objects.toString(p.get("display_name"), ""),
                            "machine", Objects.toString(p.get("machine_code"), ""),
                            "plan_percent", Integer.toString((int) Math.round(planned * 100)),
                            "actual_percent", Integer.toString((int) Math.round(done * 100))));
                }
            }
            if (a != null && isCompletionCandidate(a) && completions.size() < 100) {
                Map<String, String> candidate = new LinkedHashMap<>(a);
                // 元の進捗SQLには必ずplan_idがある。画面の提案ﾘﾝｸは変更案の作成のみ。
                completions.add(candidate);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("today", today.toString());
        result.put("todayPlans", todayPlans);
        result.put("runningMachines", machines.size());
        result.put("runningPlans", running);
        result.put("delayedPlans", delayed);
        result.put("overduePlans", late);
        result.put("unmatchedActuals", unmatched);
        result.put("missingOrder", missingOrder);
        result.put("delayed", delayedPlans);
        result.put("completionCandidates", completions);
        result.put("actualError", actualError);
        return result;
    }

    /**
     * 監査ﾛｸﾞは降順に取得し、同じ計画の直前履歴との違いだけを表示する。
     * 部分的な旧形式のﾛｸﾞは差分として断定せず、変更者と日時だけを表示する。
     */
    public static List<Map<String, Object>> timeline(Connection c) throws SQLException {
        List<Map<String, Object>> result = new ArrayList<>();
        List<Map<String, String>> states = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT a.id,a.actor,a.action,a.entity_id,a.detail_json,a.created_at," +
                "p.display_name FROM audit_logs a LEFT JOIN production_plans p ON p.id=a.entity_id " +
                "WHERE a.entity_name='production_plans' ORDER BY a.id DESC LIMIT 200")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString("entity_id");
                    Map<String, String> state = extract(rs.getString("detail_json"));
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", rs.getLong("id"));
                    item.put("plan_id", id);
                    item.put("actor", rs.getString("actor"));
                    item.put("action", rs.getString("action"));
                    item.put("at", rs.getString("created_at"));
                    item.put("name", Objects.toString(rs.getString("display_name"),
                            state.getOrDefault("display_name", "計画 #" + id)));
                    item.put("changes", new ArrayList<String>());
                    result.add(item);
                    states.add(state);
                }
            }
        }
        Map<String, Map<String, String>> older = new HashMap<>();
        for (int i = result.size() - 1; i >= 0; i--) {
            Map<String, Object> item = result.get(i);
            String id = Objects.toString(item.get("plan_id"), "");
            Map<String, String> current = states.get(i), previous = older.get(id);
            List<String> changes = new ArrayList<>();
            if (previous != null) for (String field : CHANGED_FIELDS) {
                String oldValue = previous.get(field), newValue = current.get(field);
                if (oldValue != null && newValue != null && !oldValue.equals(newValue))
                    changes.add(label(field) + "：" + oldValue + " → " + newValue);
            }
            item.put("changes", changes);
            if (!current.isEmpty()) older.put(id, current);
        }
        return result.subList(0, Math.min(result.size(), 100));
    }

    private static String label(String key) {
        return switch (key) {
            case "machine_code" -> "設備";
            case "display_name" -> "品名";
            case "order_no" -> "手配No.";
            case "required_quantity" -> "必要数";
            case "status" -> "状態";
            case "start_date", "start_time" -> "開始";
            case "manual_end_date", "manual_end_time" -> "完了";
            case "due_date" -> "納期";
            default -> key;
        };
    }

    private static Map<String, String> extract(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null || raw.isBlank()) return result;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) return result;
            JsonObject object = parsed.getAsJsonObject();
            for (String field : CHANGED_FIELDS) {
                JsonElement value = object.get(field);
                if (value != null && value.isJsonPrimitive()) result.put(field, value.getAsString());
            }
        } catch (RuntimeException ignored) { /* 古い履歴は形式が異なる場合があるため表示を継続する。 */ }
        return result;
    }
}
