package util;

import java.util.Map;
import java.util.Objects;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** 管理画面の監査ｺｰﾄﾞを業務担当者が読める表示に変換する。保存済み監査ﾃﾞｰﾀは変更しない。 */
public final class AuditDisplay {
    private AuditDisplay() {}

    private static final Map<String, String> TARGETS = Map.ofEntries(
            Map.entry("production_plans", "生産計画"), Map.entry("planning_groups", "計画ｸﾞﾙｰﾌﾟ"),
            Map.entry("daily_board_entries", "作業表"), Map.entry("factory_holidays", "休日"),
            Map.entry("item_masters", "品目"), Map.entry("machines", "設備"),
            Map.entry("materials", "材料"), Map.entry("item_materials", "材料構成"),
            Map.entry("material_stocks", "在庫"), Map.entry("app_settings", "設定"),
            Map.entry("import_jobs", "取込"));
    private static final Map<String, String> ACTIONS = Map.ofEntries(
            Map.entry("SAVE", "登録・更新"), Map.entry("DELETE", "削除"),
            Map.entry("RESTORE", "復元"), Map.entry("ADD", "追加"),
            Map.entry("MOVE", "移動"), Map.entry("AUTO_SPLIT", "自動分割"),
            Map.entry("HOLIDAY_SHIFT", "休日による日程補正"), Map.entry("LOCK", "計画を固定"),
            Map.entry("UNLOCK", "固定を解除"), Map.entry("UNDO", "直前操作を取消"),
            Map.entry("RESET", "日程を再設定"), Map.entry("PREVIEW", "取込内容を確認"),
            Map.entry("COMMIT", "取込を確定"), Map.entry("GROUP", "ｸﾞﾙｰﾌﾟを変更"),
            Map.entry("UPDATE", "更新"), Map.entry("COLORS", "色を変更"));

    public static String target(String value) {
        return TARGETS.getOrDefault(Objects.toString(value, ""), Objects.toString(value, "不明"));
    }

    public static String action(String value) {
        String code = Objects.toString(value, "");
        return ACTIONS.getOrDefault(code.toUpperCase(java.util.Locale.ROOT), code.isBlank() ? "不明" : code);
    }

    /** JSONの既知項目だけを短く示す。旧形式や途中で切れたJSONは一覧を壊さず扱う。 */
    public static String summary(Map<String, String> log) {
        String detail = log.get("detail_json");
        if (detail == null || detail.isBlank() || "{}".equals(detail)) return "—";
        try {
            JsonObject json = JsonParser.parseString(detail).getAsJsonObject();
            StringBuilder result = new StringBuilder();
            append(result, "名称", value(json, "display_name", "group_name", "label"));
            append(result, "品番", value(json, "part_no", "item_code"));
            append(result, "手配No.", value(json, "order_no"));
            append(result, "開始", value(json, "newStart", "start_date"));
            append(result, "完了", value(json, "newEnd", "calculated_end_date"));
            append(result, "件数", value(json, "rows", "count"));
            append(result, "休日", value(json, "holiday_date"));
            return result.length() == 0 ? "詳細記録あり" : result.toString();
        } catch (RuntimeException ex) {
            // 監査本文が旧形式や長文でも、一覧の表示を止めない。
            return "詳細記録あり";
        }
    }

    private static String value(JsonObject json, String... keys) {
        for (String key : keys) {
            if (json.has(key) && !json.get(key).isJsonNull() && json.get(key).isJsonPrimitive()) {
                String value = json.get(key).getAsString().trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }

    private static void append(StringBuilder result, String label, String value) {
        if (value.isBlank()) return;
        if (result.length() > 0) result.append(" ／ ");
        result.append(label).append(' ').append(value.length() > 60 ? value.substring(0, 60) + "…" : value);
    }
}
