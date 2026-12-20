package util;

import javax.naming.InitialContext;
import javax.naming.NamingException;

/** SQL共用先は管理者の起動設定だけから取得する。HTTPﾊﾟﾗﾒｰﾀでSQL識別子を指定させない。 */
public final class MasterConfig {
    private MasterConfig() {
    }

    public static String value(String key, String fallback) {
        // 工場別ContextのEnvironmentを優先する。同じTomcatで起動しても設定を共用しない。
        String local = environment(key);
        if (local != null && !local.isBlank())
            return local.trim();
        // 工場別運用では、別工場の取込ﾌｧｲﾙやﾏｽﾀをJVM共通設定から継承させない。
        if (environment("PRODUCTION_FACTORY") != null)
            return fallback;
        String v = System.getProperty(key);
        if (v == null)
            v = System.getenv(key);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    /** Tomcatのｱﾌﾟﾘ単位の設定を取得する。未登録時だけ従来の設定へ戻す。 */
    private static String environment(String key) {
        try {
            Object value = new InitialContext().lookup("java:comp/env/" + key);
            return value instanceof String ? (String) value : null;
        } catch (NamingException ex) {
            return null;
        }
    }

    public static String identifier(String value) {
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"))
            throw new IllegalArgumentException("ﾏｽﾀ接続設定の識別子が不正です。");
        return "`" + value + "`";
    }

    public static String userTable() {
        return identifier(value("PRODUCTION_USER_SCHEMA", "user_master")) + "."
                + identifier(value("PRODUCTION_USER_TABLE", "users"));
    }

    public static boolean partsEnabled() {
        return Boolean.parseBoolean(value("PRODUCTION_PARTS_ENABLED", "false"));
    }

    public static String partsTable() {
        return identifier(value("PRODUCTION_PARTS_SCHEMA", "dailymoldingworkg")) + "."
                + identifier(value("PRODUCTION_PARTS_TABLE", "partnumbermaster"));
    }

    public static String column(String key, String fallback) {
        return identifier(value("PRODUCTION_PARTS_" + key, fallback));
    }
}
