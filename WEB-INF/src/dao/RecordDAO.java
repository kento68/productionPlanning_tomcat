package dao;

import java.sql.*;
import java.util.*;
import model.Entity;
import model.User;
import util.Database;
import com.google.gson.Gson;

/**
 * 計画・各種ﾏｽﾀの共通CRUDと監査ﾛｸﾞを扱う。
 * SQLの列・ﾃｰﾌﾞﾙは登録済みEntity定義から選択し、入力値だけをPreparedStatementで渡す。
 * 既存の論理削除・版番号・監査履歴を維持するため、画面層へ直接SQLを書き散らさない。
 */
public final class RecordDAO {
    /** source_keyは完全一致で検索。無効行も返し、復元の可否は呼出側で判断する。 */
    public Map<String, String> findBySourceKey(Connection c, Entity e, String sourceKey) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM " + e.table() + " WHERE source_key=?")) {
            p.setString(1, sourceKey);
            try (ResultSet rs = p.executeQuery()) {
                return rs.next() ? row(rs) : null;
            }
        }
    }

    /** 取込時の同一性判定。識別子・条件は固定の分岐だけで選び、外部入力をSQLに連結しない。 */
    public Map<String, String> importTarget(Connection c, Entity e, String sourceKey, Map<String, String> data)
            throws SQLException {
        String selector = "source_key=?", key = sourceKey;
        if (sourceKey.startsWith("id:")) {
            selector = "id=?";
            key = sourceKey.substring(3);
        } else if (e.route().equals("Machines") || e.route().equals("Materials")) {
            selector = "code=?";
            key = data.get("code");
        } else if (e.route().equals("Components") && sourceKey.startsWith("component:")) {
            selector = "item_id=? AND slot=?";
            key = data.get("item_id");
        }
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM " + e.table() + " WHERE " + selector)) {
            p.setString(1, key);
            if (selector.contains("slot"))
                p.setString(2, data.get("slot"));
            try (ResultSet rs = p.executeQuery()) {
                return rs.next() ? row(rs) : null;
            }
        }
    }

    /** 論理削除だけを解除する。直後のsaveで版を進めて監査を記録するため、ここでは版を進めない。 */
    public int restore(Connection c, Entity e, long id, long version) throws SQLException {
        try (PreparedStatement p = c
                .prepareStatement("UPDATE " + e.table() + " SET deleted=0 WHERE id=? AND version=? AND deleted=1")) {
            p.setLong(1, id);
            p.setLong(2, version);
            return p.executeUpdate();
        }
    }

    /** CSV対象IDだけを取得する。IN句は500件ごとに分割し、全計画の読込を避ける。 */
    public Map<String, Map<String, String>> selected(Connection c, Entity e, Collection<String> ids)
            throws SQLException {
        List<String> values = new ArrayList<>(ids);
        Map<String, Map<String, String>> result = new HashMap<>();
        for (int offset = 0; offset < values.size(); offset += 500) {
            List<String> chunk = values.subList(offset, Math.min(values.size(), offset + 500));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT * FROM " + e.table() + " WHERE deleted=0 AND id IN (" + placeholders + ")")) {
                for (int i = 0; i < chunk.size(); i++)
                    p.setLong(i + 1, util.Inputs.id(chunk.get(i)));
                try (ResultSet rs = p.executeQuery()) {
                    while (rs.next()) {
                        var value = row(rs);
                        result.put(value.get("id"), value);
                    }
                }
            }
        }
        return result;
    }

    public static Map<String, String> row(ResultSet rs) throws SQLException {
        Map<String, String> r = new LinkedHashMap<>();
        for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++)
            r.put(rs.getMetaData().getColumnLabel(i), rs.getString(i));
        return r;
    }

    /** 空欄検索は条件なし、非空欄は複数文字列列の部分一致。LIKEの%/_は文字として検索する。 */
    public List<Map<String, String>> list(Entity e, String search, int offset, int limit) throws SQLException {
        try (Connection c = Database.open()) {
            return list(c, e, search, offset, limit);
        }
    }

    public List<Map<String, String>> list(Connection c, Entity e, String search, int offset, int limit)
            throws SQLException {
        List<String> cols = e.fields().stream().filter(f -> Set.of("text", "identifier", "status").contains(f.type()))
                .map(Entity.Field::name).toList();
        boolean filter = search != null && !search.isBlank() && !cols.isEmpty();
        String where = filter
                ? " AND (" + String.join(" OR ", cols.stream().map(n -> n + " LIKE ? ESCAPE '!'").toList()) + ")"
                : "";
        // お知らせ設定は管理画面の専用欄で編集する。従来の数値設定一覧には混ぜない。
        if ("Settings".equals(e.route())) where += " AND setting_key NOT LIKE 'notice.%'";
        String order = e.plans() ? "display_order,id" : "id";
        List<Map<String, String>> result = new ArrayList<>();
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM " + e.table() + " WHERE deleted=0" + where
                + " ORDER BY " + order + " LIMIT ? OFFSET ?")) {
            int i = 1;
            if (filter)
                for (String col : cols)
                    p.setString(i++, "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
            p.setInt(i++, limit);
            p.setInt(i, offset);
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next())
                    result.add(row(rs));
            }
        }
        return result;
    }

    public Map<String, String> find(Entity e, long id) throws SQLException {
        try (Connection c = Database.open()) {
            return find(c, e, id);
        }
    }

    /** 状態完全一致・文字列部分一致・日時区間の重なりで取得し、DB側でﾍﾟｰｼﾞﾝｸﾞする。 */
    public List<Map<String, String>> plans(String q, String status, String from, String to, int offset, int limit)
            throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM production_plans WHERE deleted=0");
        List<String> args = new ArrayList<>();
        if (q != null && !q.isBlank()) {
            sql.append(
                    " AND (display_name LIKE ? ESCAPE '!' OR machine_code LIKE ? ESCAPE '!' OR remarks LIKE ? ESCAPE '!' OR work_type LIKE ? ESCAPE '!')");
            String like = "%" + q.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status=?");
            args.add(status);
        }
        if (from != null && !from.isBlank()) {
            sql.append(" AND COALESCE(manual_end_date,calculated_end_date)>=?");
            args.add(from);
        }
        if (to != null && !to.isBlank()) {
            sql.append(" AND start_date<=?");
            args.add(to);
        }
        sql.append(" ORDER BY display_order,id LIMIT ? OFFSET ?");
        List<Map<String, String>> result = new ArrayList<>();
        try (Connection c = Database.open(); PreparedStatement p = c.prepareStatement(sql.toString())) {
            int i = 1;
            for (String arg : args)
                p.setString(i++, arg);
            p.setInt(i++, limit);
            p.setInt(i, offset);
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next())
                    result.add(row(rs));
            }
        }
        return result;
    }

    public Map<String, String> find(Connection c, Entity e, long id) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM " + e.table() + " WHERE id=? AND deleted=0")) {
            p.setLong(1, id);
            try (ResultSet rs = p.executeQuery()) {
                if (!rs.next())
                    throw new IllegalArgumentException("対象は削除済み、または存在しません。");
                return row(rs);
            }
        }
    }

    /** 保存時にversionを比較する。競合した場合は他ﾕｰｻﾞｰの入力を上書きしない。 */
    public long save(Connection c, Entity e, Map<String, String> v, Long id, long version, User user, String sourceKey,
            String sourceJson) throws SQLException {
        List<String> cols = new ArrayList<>(e.columns());
        String sql;
        if (id == null)
            sql = "INSERT INTO " + e.table() + " (" + String.join(",", cols)
                    + ",updated_by,source_key,source_json) VALUES ("
                    + String.join(",", Collections.nCopies(cols.size() + 3, "?")) + ")";
        else
            sql = "UPDATE " + e.table() + " SET " + String.join(",", cols.stream().map(n -> n + "=?").toList())
                    + ",updated_by=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0";
        try (PreparedStatement p = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            int i = 1;
            for (String col : cols)
                p.setString(i++, "work_type".equals(col) && v.get(col) == null ? "生産" : v.get(col));
            p.setString(i++, user.id());
            if (id == null) {
                p.setString(i++, sourceKey);
                p.setString(i, sourceJson);
            } else {
                p.setLong(i++, id);
                p.setLong(i, version);
            }
            if (p.executeUpdate() != 1)
                throw new IllegalArgumentException("他の担当者が更新しました。入力を控えて、最新ﾃﾞｰﾀを再読込してください。");
            if (id == null)
                try (ResultSet rs = p.getGeneratedKeys()) {
                    rs.next();
                    id = rs.getLong(1);
                }
        }
        audit(c, user, e.table(), id, "SAVE", new Gson().toJson(v));
        return id;
    }

    public void delete(Connection c, Entity e, long id, long version, User user) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("UPDATE " + e.table()
                + " SET deleted=1,version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")) {
            p.setString(1, user.id());
            p.setLong(2, id);
            p.setLong(3, version);
            if (p.executeUpdate() != 1)
                throw new IllegalArgumentException("対象が更新されています。再読込してください。");
        }
        audit(c, user, e.table(), id, "DELETE", "{}");
    }

    public static void audit(Connection c, User user, String table, long id, String action, String detail)
            throws SQLException {
        new AuditDAO().insert(c, user, table, id, action, detail);
    }
}
