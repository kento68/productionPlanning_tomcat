package model;

import java.util.*;

/**
 * DBとﾌｫｰﾑの項目定義。SQL識別子はこの固定定義だけから生成し、入力値を識別子にしない。
 * 
 * @param route
 *            ServletのURL末尾。JSPの送信先と対応する
 * @param table
 *            新規ｽｷｰﾏ内の保存先ﾃｰﾌﾞﾙ
 * @param title
 *            日本語の画面名
 * @param fields
 *            DBｶﾗﾑと入力欄の対応定義
 */
public record Entity(String route, String table, String title, List<Field> fields) {
    /** name=DBｶﾗﾑ/parameter名、label=画面項目、type=検証方式、required=必須、max=文字数上限。 */
    public record Field(String name, String label, String type, boolean required, int max) {
    }
    private static Field f(String n, String l, String t, boolean r) {
        return new Field(n, l, t, r, 255);
    }
    public static final List<Entity> ALL = List.of(new Entity("Plans", "production_plans", "生産計画",
            List.of(f("display_order", "表示順", "integer", true), f("remarks", "備考", "text", false),
                    f("order_quantity", "手配個数", "decimal", false), f("due_date", "納期", "date", false),
                    f("machine_code", "機械No.", "text", true), f("item_id", "移行品目ID", "integer", false),
                    f("factory_part_id", "共通品目ID", "integer", false),
                    f("display_name", "品番/品名（原文）", "text", true), f("work_type", "作業区分", "worktype", true),
                    new Field("order_no", "手配No.", "identifier", false, 100),
                    new Field("mold_code", "金型No.", "text", false, 100),
                    f("parent_plan_id", "分割元計画ID", "integer", false),
                    f("group_id", "生産案件ｸﾞﾙｰﾌﾟ", "integer", false),
                    f("left_color", "左固定欄の色", "color", false),
                    f("bar_color", "計画行の背景色", "color", false),
                    f("holiday_operation", "休日中の稼働", "holidaymode", false), f("cycle_seconds", "ｻｲｸﾙ秒", "decimal", false),
                    f("cavities", "取り数", "decimal", false), f("required_quantity", "必要個数", "decimal", false),
                    f("calculated_hours", "計算工数(H)", "calculated", false),
                    f("manual_hours", "手動工数(H)", "decimal", false), f("status", "ｽﾃｰﾀｽ", "status", false),
                    f("start_date", "開始日", "date", false), f("calculated_end_date", "計算完了日", "calculated", false),
                    f("manual_end_date", "手動完了日", "date", false), f("start_time", "開始時刻", "time", false),
                    f("calculated_end_time", "計算終了時刻", "calculated", false),
                    f("manual_end_time", "手動終了時刻", "time", false))),
            new Entity("Items", "item_masters", "品目・成形条件",
                    List.of(f("machine_code", "機械No.", "text", true), f("display_name", "品番/品名（原文）", "text", true),
                            f("search_key", "検索ｷｰ（設備/品番/品名）", "text", true),
                            f("cycle_seconds", "ｻｲｸﾙ秒", "decimal", false), f("cycle_note", "ｻｲｸﾙ欄の原文補足", "text", false),
                            f("cavities", "取り数", "decimal", false), f("takeout", "取出し機有無", "text", false),
                            f("posting", "転記", "text", false), f("setup_hours", "段取り時間", "decimal", false),
                            f("asplus_code", "Asplus品番", "text", false), f("order_no", "手配番号", "identifier", false),
                            f("last_result_date", "直近実績日", "date", false))),
            new Entity("Components", "item_materials", "材料構成（最大4系統）",
                    List.of(f("item_id", "品目ﾏｽﾀID", "integer", true), f("slot", "材料番号 1～4", "slot", true),
                            f("material_code", "材料名", "text", true),
                            f("unit_grams", "単量(g) 未設定時は計算保留", "decimal", false))),
            new Entity("Materials", "materials", "材料ﾏｽﾀ", List.of(f("code", "材料名", "text", true))),
            new Entity("Stocks", "material_stocks", "材料在庫履歴",
                    List.of(f("material_code", "材料名", "text", true), f("quantity_kg", "在庫(kg)", "signed", true),
                            f("observed_at", "取得日時", "datetime-local", true), f("origin", "取込元", "text", true))),
            new Entity("Machines", "machines", "設備ﾏｽﾀ",
                    List.of(f("code", "機械No.", "text", true), f("label", "設備名", "text", true),
                            f("color", "設備色 #RRGGBB", "color", true))),
            new Entity("Holidays", "factory_holidays", "休日ｶﾚﾝﾀﾞｰ",
                    List.of(f("holiday_date", "休日", "date", true), f("label", "名称", "text", false))),
            new Entity("Settings", "app_settings", "管理者設定",
                    List.of(f("setting_key", "設定ｷｰ", "identifier", true), f("setting_value", "設定値", "text", false))));

    public static Entity byRoute(String route) {
        return ALL.stream().filter(e -> e.route.equals(route)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("画面がありません。"));
    }
    public boolean plans() {
        return route.equals("Plans");
    }

    public List<String> columns() {
        return fields.stream().map(Field::name).toList();
    }
}
