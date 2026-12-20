package model;

import java.util.List;

/** 提供SQLの列と画面項目の対応。ﾃｰﾌﾞﾙ・列は固定し、ﾘｸｴｽﾄをSQL識別子にしない。 */
public record FactoryMaster(String route, String table, String title, List<Column> columns) {
    /** scale=-1は文字列。空欄の任意数値はNULLとして保存する。 */
    public record Column(String name, String label, int length, boolean required, int scale) { }
    public static FactoryMaster of(String route) {
        if ("Items".equals(route)) return new FactoryMaster(route, "factory_part_master.parts", "品目・成形条件ﾏｽﾀ", List.of(
            new Column("partnumber", "品番", 100, true, -1),
            new Column("productname", "品名", 255, true, -1),
            new Column("cycle", "ｻｲｸﾙ（秒）", 11, true, 2),
            new Column("cavity_count", "取り数", 10, true, 0)));
        if ("Machines".equals(route)) return new FactoryMaster(route, "factory_molding_specs.machines", "設備ﾏｽﾀ", List.of(
            new Column("machine_code", "機械ｺｰﾄﾞ", 80, true, -1),
            new Column("asplas_machine_code", "AsPLAs機械ｺｰﾄﾞ", 80, true, -1),
            new Column("manufacturer", "ﾒｰｶｰ", 255, false, -1),
            new Column("machine_name", "設備名", 255, false, -1),
            new Column("model", "型式", 255, false, -1),
            new Column("clamping_force_ton", "型閉力（TON）", 11, false, 3)));
        throw new IllegalArgumentException("対象ﾏｽﾀが不正です。");
    }
}
