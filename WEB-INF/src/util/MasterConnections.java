package util;

import java.sql.*;
import javax.naming.InitialContext;
import javax.sql.DataSource;

/** 既存ﾏｽﾀが別ｻｰﾊﾞｰの場合だけ参照専用JNDIを使う。未設定時は同一ｻｰﾊﾞｰ接続。 */
public final class MasterConnections {
    private MasterConnections() {
    }

    public static Connection open() throws SQLException {
        String name = MasterConfig.value("PRODUCTION_MASTER_JNDI", "");
        if (name.isBlank())
            return Database.open();
        if (!name.matches("jdbc/[A-Za-z0-9_-]+"))
            throw new SQLException("ﾏｽﾀJNDI名の形式が不正です。");
        try {
            return ((DataSource) new InitialContext().lookup("java:comp/env/" + name)).getConnection();
        } catch (javax.naming.NamingException ex) {
            throw new SQLException("参照専用ﾏｽﾀ接続が未設定です。", ex);
        }
    }
}
