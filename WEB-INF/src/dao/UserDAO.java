package dao;

import java.sql.*;
import java.text.Normalizer;
import java.util.*;
import model.User;
import util.MasterConfig;
import util.MasterConnections;

/** user_master.usersはSELECTのみ。既存ﾕｰｻﾞｰ・PIN・権限の更新は一切行わない。 */
public final class UserDAO {
    /** 監査履歴の担当者IDを氏名へ変換する。退職・無効化済みの過去ﾕｰｻﾞｰも参照する。 */
    public Map<String, String> namesByIds(Set<String> ids) throws SQLException {
        if (ids == null || ids.isEmpty()) return Map.of();
        if (ids.size() > 200) throw new IllegalArgumentException("担当者の参照件数が上限を超えています。");
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT userid,name FROM " + MasterConfig.userTable() + " WHERE userid IN (" + marks + ")";
        Map<String, String> names = new HashMap<>();
        try (Connection c = MasterConnections.open(); PreparedStatement p = c.prepareStatement(sql)) {
            int index = 1;
            for (String id : ids) p.setString(index++, id);
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("name");
                    if (name != null && !name.isBlank()) names.put(rs.getString("userid"), name.trim());
                }
            }
        }
        return names;
    }

    /** ﾛｸﾞｲﾝ候補は有効ﾕｰｻﾞｰだけ。PIN・権限は候補一覧へ返さない。 */
    public List<Map<String, String>> candidates() throws SQLException {
        try (Connection c = MasterConnections.open();
                PreparedStatement p = c.prepareStatement("SELECT userid,name,department FROM "
                        + MasterConfig.userTable() + " WHERE `condition`='有効' ORDER BY userid");
                ResultSet rs = p.executeQuery()) {
            List<Map<String, String>> result = new ArrayList<>();
            while (rs.next())
                result.add(RecordDAO.row(rs));
            return result;
        }
    }

    /**
     * 作業表用：工場別に候補を限定し、登録されているｸﾞﾙｰﾌﾟ名で分類する。
     * 認証画面の候補一覧や user_master.users の値は変更しない。
     * 工場が判別できない所属は安全側で非表示にする。
     */
    public List<Map<String, String>> candidatesForFactory(String factoryCode) throws SQLException {
        if (!Set.of("shiga", "shiga_rubber", "yamaguchi").contains(factoryCode)) return List.of();
        final boolean shiga = factoryCode.startsWith("shiga");
        try (Connection c = MasterConnections.open()) {
            Set<String> available = new HashSet<>();
            try (PreparedStatement probe = c.prepareStatement("SELECT * FROM " + MasterConfig.userTable() + " WHERE 1=0");
                 ResultSet rs = probe.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                for (int i=1;i<=meta.getColumnCount();i++) available.add(meta.getColumnName(i).toLowerCase(Locale.ROOT));
            }
            String factoryColumn = null;
            for (String candidate : List.of("factory", "factory_name", "plant", "plant_name", "office", "office_name", "location")) {
                if (available.contains(candidate)) { factoryColumn = candidate; break; }
            }
            String groupColumn = null;
            // ﾕｰｻﾞｰﾏｽﾀの環境差は任意列の存在確認で吸収する。SQL識別子は固定候補から選ぶ。
            for (String candidate : List.of("group_name", "groupname", "work_group", "team_name", "team", "group")) {
                if (available.contains(candidate)) { groupColumn = candidate; break; }
            }
            String sql = "SELECT userid,name,department" + (factoryColumn == null ? "" : ",`" + factoryColumn + "` AS factory_name")
                    + (groupColumn == null ? "" : ",`" + groupColumn + "` AS group_name")
                    + " FROM " + MasterConfig.userTable() + " WHERE `condition`='有効' ORDER BY department,name,userid LIMIT 10000";
            List<Map<String, String>> result = new ArrayList<>();
            // 管理者が工場未記載の所属名を使用している場合の明示的な許可設定（ｶﾝﾏ区切り、完全一致）。
            String departmentSetting = switch (factoryCode) {
                case "shiga" -> "PRODUCTION_WORKER_SHIGA_DEPARTMENTS";
                case "shiga_rubber" -> "PRODUCTION_WORKER_SHIGA_RUBBER_DEPARTMENTS";
                default -> "PRODUCTION_WORKER_YAMAGUCHI_DEPARTMENTS";
            };
            String configured = MasterConfig.value(departmentSetting, "");
            Set<String> allow = new HashSet<>();
            for (String item : configured.split(",")) if (!item.isBlank()) allow.add(item.trim());
            try (PreparedStatement p = c.prepareStatement(sql); ResultSet rs = p.executeQuery()) {
                while (rs.next()) {
                    String department = Objects.toString(rs.getString("department"), "").trim();
                    String factory = factoryColumn == null ? "" : Objects.toString(rs.getString("factory_name"), "").trim();
                    String location = factory.isBlank() ? department : factory;
                    String lower = location.toLowerCase(Locale.ROOT);
                    boolean matches = shiga ? (location.contains("滋賀") || lower.contains("shiga"))
                            : (location.contains("山口") || lower.contains("yamaguchi"));
                    // 工場列がある場合は、その値を最優先とし、別工場の許可ﾘｽﾄでは突破させない。
                    if (!factory.isBlank()) {
                        String site = normalizedUnit(factory);
                        boolean correctSite = shiga ? (site.contains("滋賀") || site.contains("shiga"))
                                : (site.contains("山口") || site.contains("yamaguchi"));
                        if (!correctSite) continue;
                    }
                    if (!matches) matches = allow.contains(department);
                    if (!matches) continue;
                    String group = groupColumn == null ? "" : Objects.toString(rs.getString("group_name"), "").trim();
                    if ("shiga".equals(factoryCode)) {
                        if (!isShigaResinWorker(department, group, factory)) continue;
                        group = "滋賀工場 樹脂製造G";
                    } else if ("shiga_rubber".equals(factoryCode)) {
                        // 明示許可された所属でも、樹脂製造Gの作業者はｺﾞﾑの候補から必ず除外する。
                        if (isShigaResinWorker(department, group, factory)) continue;
                        if (!isShigaRubberWorker(department, group, factory)
                                && !allow.contains(department)) continue;
                    }
                    // ｸﾞﾙｰﾌﾟ未設定ならﾏｽﾀの所属名そのものを分類名に使う。
                    // 値の書換えは行わず表示・API用のﾗﾍﾞﾙだけを補完する。
                    if (group.isBlank() || Set.of("\u30b0\u30eb\u30fc\u30d7未設定", "未設定", "(未設定)", "なし", "-").contains(group)) {
                        group = department;
                    }
                    if (group.isBlank()) group = "所属未設定";
                    Map<String,String> worker = new LinkedHashMap<>();
                    worker.put("userid", rs.getString("userid"));
                    worker.put("name", rs.getString("name"));
                    worker.put("department", department);
                    worker.put("group_name", group);
                    result.add(worker);
                }
            }
            result.sort(Comparator.comparing((Map<String,String> w)->w.getOrDefault("group_name", ""))
                    .thenComparing(w->w.getOrDefault("name", "")));
            return result;
        }
    }

    /**
     * 滋賀（樹脂）の作業者は「滋賀工場 樹脂製造G」にだけ限定する。
     * ｸﾞﾙｰﾌﾟ名・所属名のいずれかが登録されている環境を想定するが、
     * 「樹脂製造G補助」等の部分一致や別工場の同名ｸﾞﾙｰﾌﾟは許可しない。
     * ﾏｽﾀ値自体は変更せず、表示上は統一した分類名を返す。
     */
    static boolean isShigaResinWorker(String department, String group, String factory) {
        String d = normalizedUnit(department);
        String g = normalizedUnit(group);
        String f = normalizedUnit(factory);
        // factoryが明示されているなら、別工場のﾕｰｻﾞｰは確実に除外する。
        if (!f.isEmpty() && !f.contains("滋賀") && !f.contains("shiga")) return false;
        final String target = "滋賀工場樹脂製造g";
        if (target.equals(d) || target.equals(g)) return true;
        // 工場が別列になっているﾏｽﾀは「滋賀工場」「樹脂製造G」の組合せで判定。
        return (f.contains("滋賀") || f.contains("shiga"))
                && ("樹脂製造g".equals(d) || "樹脂製造g".equals(g));
    }

    /** 滋賀・ｺﾞﾑは所属／ｸﾞﾙｰﾌﾟにｺﾞﾑ系と明記された作業者だけを候補とする。
     * 不明な部署名を使う環境ではｺﾝﾃｷｽﾄ固有の許可ﾘｽﾄを管理者が設定できる。
     */
    static boolean isShigaRubberWorker(String department, String group, String factory) {
        String d = normalizedUnit(department);
        String g = normalizedUnit(group);
        String f = normalizedUnit(factory);
        if (!f.isEmpty() && !f.contains("滋賀") && !f.contains("shiga")) return false;
        boolean inShiga = f.contains("滋賀") || f.contains("shiga")
                || d.contains("滋賀") || d.contains("shiga")
                || g.contains("滋賀") || g.contains("shiga");
        boolean rubber = d.contains("\u30b4\u30e0") || d.contains("rubber")
                || g.contains("\u30b4\u30e0") || g.contains("rubber");
        return inShiga && rubber;
    }

    private static String normalizedUnit(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replaceAll("\\s+", "").replace("-", "").replace("_", "")
                .replace("(", "").replace(")", "")
                .toLowerCase(Locale.ROOT);
    }

    /** ﾕｰｻﾞｰIDと前後空白除去後PINの完全一致で認証し、未知権限は拒否する。 */
    public User authenticate(String id, String pin) throws SQLException {
        try (Connection c = MasterConnections.open();
                PreparedStatement p = c.prepareStatement("SELECT userid,name,authority FROM " + MasterConfig.userTable()
                        + " WHERE userid=? AND TRIM(pin)=? AND `condition`='有効' LIMIT 1")) {
            p.setString(1, id);
            p.setString(2, pin);
            try (ResultSet rs = p.executeQuery()) {
                if (!rs.next())
                    return null;
                User u = new User(rs.getString("userid"), rs.getString("name"), rs.getString("authority"), true);
                return u.edit() ? u : null;
            }
        }
    }
}
