package service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工場別DBのapp_settingsで、お知らせの表示対象を管理する。従来通知は有効、追加通知は無効を初期値とする。 */
public final class PlanningNoticeSettings {
    private PlanningNoticeSettings() {}
    private static final java.util.Set<String> DEFAULT_OFF = java.util.Set.of(
            "notice.dueSoon", "notice.missingOrder", "notice.missingDates");

    public record Option(String key, String label, String description, String level, List<String> types) {}

    private static final List<Option> OPTIONS = List.of(
            new Option("notice.enabled", "お知らせ全体", "全種類をまとめて表示・非表示にします。", "all", List.of()),
            new Option("notice.start", "開始予定超過", "開始予定を過ぎても進行中でない計画。", "warning", List.of("開始予定超過")),
            new Option("notice.end", "完了予定超過", "完了予定を過ぎても完了でない計画。", "warning", List.of("完了予定超過")),
            new Option("notice.due", "納期遅れ", "納期を過ぎた未完了計画。", "critical", List.of("納期遅れ")),
            new Option("notice.availability", "休日・非稼働矛盾", "保存日時と稼働枠が合わない計画。", "critical", List.of("休日・非稼働矛盾")),
            new Option("notice.downtime", "設備停止衝突", "設備停止と実稼働が重なる計画。", "critical", List.of("設備停止衝突")),
            new Option("notice.actual", "実績遅れ", "手配No.で照合した良品実績の遅れ。", "warning", List.of("実績遅れ")),
            new Option("notice.unmatched", "未照合日報", "手配No.が一致しない日報。", "info", List.of("未照合日報")),
            new Option("notice.worker", "作業者の同時割当", "作業表で同時刻に重なる割当。", "warning", List.of("作業者同時割当注意")),
            new Option("notice.connection", "日報連携の確認", "日報連携の読取失敗。", "critical", List.of("連携確認")),
            new Option("notice.boardcheck", "作業表の確認", "作業表の読取失敗。", "warning", List.of("作業表確認注意")),
            new Option("notice.dueSoon", "納期接近", "未完了計画の納期が今日から2日以内。", "warning", List.of("納期接近")),
            new Option("notice.missingOrder", "手配No.未設定", "開始が近い生産計画の手配No.が空欄。", "info", List.of("手配No.未設定")),
            new Option("notice.missingDates", "計画日時未設定", "生産計画の開始または完了日時が空欄。", "info", List.of("計画日時未設定")));

    public static List<Option> options() { return OPTIONS; }
    /** 新しい任意通知だけは工場別設定が未登録の間、初期状態を無効にする。 */
    public static boolean defaultEnabled(String key) { return !DEFAULT_OFF.contains(key); }

    /** 設定を工場DBから読む。保存値がない項目は通知ごとの初期値を使う。 */
    public static Map<String, Boolean> load(Connection connection) throws SQLException {
        Map<String, Boolean> values = new LinkedHashMap<>();
        for (Option option : OPTIONS) values.put(option.key(), defaultEnabled(option.key()));
        boolean boardCheckStored = false;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT setting_key,setting_value FROM app_settings WHERE deleted=0 AND setting_key LIKE 'notice.%'")) {
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String key = rows.getString(1);
                    if ("notice.boardcheck".equals(key)) boardCheckStored = true;
                    if (values.containsKey(key)) values.put(key, !"0".equals(rows.getString(2)));
                }
            }
        }
        // 旧設定で連携・作業表を一括無効にした工場は、分離後も作業表を無効のままにする。
        if (!boardCheckStored && !Boolean.TRUE.equals(values.get("notice.connection"))) {
            values.put("notice.boardcheck", false);
        }
        return values;
    }

    /** 既知の設定ｷｰだけをPreparedStatementで保存する。呼出側のﾄﾗﾝｻﾞｸｼｮﾝに参加する。 */
    public static int save(Connection connection, Map<String, Boolean> requested, String actor) throws SQLException {
        Map<String, Boolean> before = load(connection);
        int changed = 0;
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO app_settings(setting_key,setting_value,updated_by) VALUES(?,?,?) " +
                "ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value),updated_by=VALUES(updated_by)," +
                "updated_at=CURRENT_TIMESTAMP,version=version+1,deleted=0")) {
            for (Option option : OPTIONS) {
                boolean enabled = Boolean.TRUE.equals(requested.get(option.key()));
                // 旧一括設定を解除するとき、作業表側の無効状態を独立した設定として固定する。
                boolean separateLegacySetting = "notice.boardcheck".equals(option.key())
                        && !enabled && !Boolean.TRUE.equals(before.get("notice.connection"))
                        && Boolean.TRUE.equals(requested.get("notice.connection"));
                if (before.get(option.key()) == enabled && !separateLegacySetting) continue;
                statement.setString(1, option.key());
                statement.setString(2, enabled ? "1" : "0");
                statement.setString(3, actor);
                statement.addBatch();
                changed++;
            }
            if (changed > 0) statement.executeBatch();
        }
        return changed;
    }

    /** お知らせの取得結果を設定で絞る。業務上の警告判定とDBﾃﾞｰﾀは変更しない。 */
    public static boolean visible(String type, Map<String, Boolean> values) {
        if (!Boolean.TRUE.equals(values.get("notice.enabled"))) return false;
        for (Option option : OPTIONS) {
            if (option.types().contains(type)) return Boolean.TRUE.equals(values.get(option.key()));
        }
        return true;
    }
}
