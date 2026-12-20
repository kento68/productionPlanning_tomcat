package dao;

import java.sql.*;
import java.util.*;
import model.User;

/** audit_logsの検索・記録を担当する。業務更新と同じConnectionで監査も確定する。 */
public final class AuditDAO {
    /** 管理画面向けに最新200件を返す。詳細は要約に使う先頭2,000文字だけ取得する。 */
    public List<Map<String, String>> recent(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id,actor,entity_name,entity_id,action,created_at,LEFT(detail_json,2000) AS detail_json "
                        + "FROM audit_logs ORDER BY id DESC LIMIT 200")) {
            return read(statement);
        }
    }

    /** 指定した計画だけの最新30件。計画IDはﾊﾞｲﾝﾄﾞし、他ﾃｰﾌﾞﾙの履歴は含めない。 */
    public List<Map<String, String>> planHistory(Connection connection, long planId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT actor,action,created_at,detail_json FROM audit_logs WHERE entity_name='production_plans' AND entity_id=? ORDER BY id DESC LIMIT 30")) {
            statement.setLong(1, planId);
            return read(statement);
        }
    }

    /** 呼出側のﾄﾗﾝｻﾞｸｼｮﾝで保存する。ここではcommit・接続終了を行わない。 */
    public void insert(Connection connection, User user, String table, long id, String action, String detail)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO audit_logs(actor,entity_name,entity_id,action,detail_json) VALUES(?,?,?,?,?)")) {
            statement.setString(1, user.id());
            statement.setString(2, table);
            statement.setLong(3, id);
            statement.setString(4, action);
            statement.setString(5, detail);
            statement.executeUpdate();
        }
    }

    private List<Map<String, String>> read(PreparedStatement statement) throws SQLException {
        List<Map<String, String>> rows = new ArrayList<>();
        try (ResultSet result = statement.executeQuery()) {
            while (result.next())
                rows.add(RecordDAO.row(result));
        }
        return rows;
    }
}
