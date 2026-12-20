package dao;

import java.sql.*;
import java.util.*;
import util.*;

/** 既存ﾏｽﾀはSELECTだけで共用する。設備条件のみ新規ｱﾌﾟﾘのitem_mastersへ保存する。 */
public final class SharedMasterDAO {
    private String select() {
        if (!MasterConfig.partsEnabled())
            throw new IllegalArgumentException("既存品番連携は未設定です。管理者が接続設定を有効にしてください。");
        return "SELECT " + MasterConfig.column("ID", "id") + " AS external_id,"
                + MasterConfig.column("NUMBER", "partnumber") + " AS part_number,"
                + MasterConfig.column("NAME", "partname") + " AS part_name,"
                + MasterConfig.column("CAVITIES", "takenumber") + " AS cavities FROM " + MasterConfig.partsTable();
    }

    /** 品番・品名の部分一致。ﾜｲﾙﾄﾞｶｰﾄﾞを文字として扱い、最大100件を返す。 */
    public List<Map<String, String>> search(String query) throws SQLException {
        String q = Inputs.normalize(query);
        Inputs.safe(q);
        if (q.length() > 100)
            throw new IllegalArgumentException("検索は100文字以内です。");
        String like = "%" + q.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        try (Connection c = MasterConnections.open();
                PreparedStatement p = c
                        .prepareStatement(select() + " WHERE " + MasterConfig.column("NUMBER", "partnumber")
                                + " LIKE ? ESCAPE '!' OR " + MasterConfig.column("NAME", "partname")
                                + " LIKE ? ESCAPE '!' ORDER BY " + MasterConfig.column("ID", "id") + " LIMIT 100")) {
            p.setString(1, like);
            p.setString(2, like);
            try (ResultSet rs = p.executeQuery()) {
                List<Map<String, String>> result = new ArrayList<>();
                while (rs.next())
                    result.add(RecordDAO.row(rs));
                return result;
            }
        }
    }

    public Map<String, String> find(String externalId) throws SQLException {
        if (externalId == null || externalId.isBlank() || externalId.length() > 100)
            throw new IllegalArgumentException("既存品番IDが不正です。");
        try (Connection c = MasterConnections.open();
                PreparedStatement p = c
                        .prepareStatement(select() + " WHERE " + MasterConfig.column("ID", "id") + "=?")) {
            p.setString(1, externalId);
            try (ResultSet rs = p.executeQuery()) {
                if (!rs.next())
                    throw new IllegalArgumentException("既存ﾏｽﾀに品番がありません。");
                return RecordDAO.row(rs);
            }
        }
    }
}
