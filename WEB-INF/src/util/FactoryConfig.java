package util;

/** 工場表示はTomcatの設定で固定し、ﾌｫｰﾑの値から接続先を切り替えない。 */
public final class FactoryConfig {
    private FactoryConfig() { }

    public static String code() {
        String code = MasterConfig.value("PRODUCTION_FACTORY", "");
        return code.equals("shiga") || code.equals("shiga_rubber") || code.equals("yamaguchi") ? code : "unconfigured";
    }

    /** 3つのURLに対応する計画DB。JNDIの誤設定で別工場へ更新しないために使用する。 */
    public static String expectedPlanSchema() {
        return switch (code()) {
            case "shiga" -> "production_schedule_shiga";
            case "shiga_rubber" -> "production_schedule_shiga_rubber";
            case "yamaguchi" -> "production_schedule_yamaguchi";
            default -> null; // 既存の単独開発ｺﾝﾃｷｽﾄへの互換性を維持
        };
    }

    /**
     * 工場別URLと設定した工場ｺｰﾄﾞを必ず一致させる。
     * DB名だけ一致していても、別工場のContextに付け間違えた場合は拒否する。
     * 単独開発用 /productionPlanning など、工場別以外のｺﾝﾃｷｽﾄは従来どおり。
     */
    public static boolean matchesContextPath(String contextPath) {
        String expectedCode = switch (contextPath == null ? "" : contextPath) {
            case "/productionPlanning_shiga" -> "shiga";
            case "/productionPlanning_shiga_rubber" -> "shiga_rubber";
            case "/productionPlanning_yamaguchi" -> "yamaguchi";
            default -> null;
        };
        return expectedCode == null || expectedCode.equals(code());
    }

    public static String label() {
        return switch (code()) {
            case "shiga" -> "滋賀工場（樹脂）";
            case "shiga_rubber" -> "滋賀工場（ｺﾞﾑ）";
            case "yamaguchi" -> "山口工場";
            default -> "工場未設定";
        };
    }

    /** SQLの工場・区分は接続Contextから決定し、他区分のID指定を許可しない。 */
    public static String factory() {
        return switch (code()) {
            case "shiga", "shiga_rubber" -> "滋賀工場";
            case "yamaguchi" -> "山口工場";
            default -> throw new IllegalArgumentException("運用工場が設定されていません。");
        };
    }
    // DBの区分値は表示用ﾗﾍﾞﾙと分離し、既存の登録値を維持する。
    public static String category() {
        return switch (code()) {
            case "shiga" -> "樹脂";
            case "shiga_rubber" -> "\u30b4\u30e0";
            case "yamaguchi" -> "共通";
            default -> throw new IllegalArgumentException("運用区分が設定されていません。");
        };
    }
}
