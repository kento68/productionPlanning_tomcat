package util;

import java.sql.*;
import javax.naming.InitialContext;
import javax.sql.DataSource;

/** 既存と同じJNDI名を利用する。接続資格情報はTomcat外部設定にのみ置く。 */
public final class Database {
    private Database() {
    }

    public static Connection open() throws SQLException {
        try {
            Connection c = ((DataSource) new InitialContext().lookup("java:comp/env/jdbc/jsp")).getConnection();
            // 工場別Contextの接続ﾐｽで他工場の計画を更新しない。接続が正しいときは透過的。
            String expected = FactoryConfig.expectedPlanSchema();
            if (expected != null) {
                try {
                    String actual = c.getCatalog();
                    if (actual == null || actual.isBlank()) {
                        try (Statement check = c.createStatement(); ResultSet rs = check.executeQuery("SELECT DATABASE()")) {
                            actual = rs.next() ? rs.getString(1) : null;
                        }
                    }
                    if (!expected.equalsIgnoreCase(actual))
                        throw new SQLException("工場と計画DBの接続先が一致しません。TomcatのContextを確認してください。");
                } catch (SQLException ex) {
                    try { c.close(); } catch (SQLException close) { ex.addSuppressed(close); }
                    throw ex;
                }
            }
            return c;
        } catch (javax.naming.NamingException ex) {
            throw new SQLException("JNDI datasource is not configured", ex);
        }
    }
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection c) throws Exception;
    }
    /** 業務更新・監査・取込状態を同一ﾄﾗﾝｻﾞｸｼｮﾝにし、例外時は必ず巻き戻す。 */
    public static <T> T transaction(Work<T> work) throws Exception {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (Exception ex) {
                c.rollback();
                throw ex;
            }
        }
    }
}
