package service;

import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import dao.RecordDAO;
import dao.AuditDAO;
import model.Entity;
import com.google.gson.Gson;
import model.User;
import util.Inputs;

/** 工場別の計画DB内で案件ｸﾞﾙｰﾌﾟを管理する。計画や実績のIDは変更しない。 */
public final class PlanningGroupService {
    private PlanningGroupService() {}

    /** 新規計画・編集ﾌﾟﾚﾋﾞｭｰで使う名称を、保存時と同じ規則で確認する。 */
    public static String name(String raw) {
        String value = Inputs.normalize(raw);
        Inputs.safe(value);
        if (value.isBlank() || value.length() > 120)
            throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟ名は1～120文字で入力してください。");
        return value;
    }
    /** 未設定は標準色、設定時はCSSに安全な6桁HEXだけを保存する。 */
    public static String color(String raw) {
        String value=Inputs.normalize(raw).toUpperCase(Locale.ROOT);
        if (value.isEmpty()) return null;
        if (!value.matches("#[0-9A-F]{6}")) throw new IllegalArgumentException("色は#RRGGBB形式で指定してください。");
        return value;
    }
    private static LocalDate dueDate(String raw) {
        if (raw==null || raw.isBlank()) return null;
        try { return LocalDate.parse(Inputs.normalize(raw)); }
        catch (RuntimeException ex) { throw new IllegalArgumentException("納期はYYYY-MM-DD形式で入力してください。"); }
    }

    public static List<Map<String,String>> list(Connection c) throws SQLException {
        List<Map<String,String>> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.id,g.group_name,g.due_date,g.remarks,g.left_color,g.bar_color,g.version," +
                "COUNT(p.id) AS member_count,MIN(TIMESTAMP(p.start_date,p.start_time)) AS first_start," +
                "MAX(TIMESTAMP(COALESCE(p.manual_end_date,p.calculated_end_date)," +
                "COALESCE(p.manual_end_time,p.calculated_end_time))) AS last_end " +
                "FROM planning_groups g LEFT JOIN production_plans p ON p.group_id=g.id AND p.deleted=0 " +
                "WHERE g.deleted=0 GROUP BY g.id,g.group_name,g.due_date,g.remarks,g.left_color,g.bar_color,g.version " +
                "ORDER BY g.group_name,g.id LIMIT 2000"); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) rows.add(RecordDAO.row(rs));
        }
        return rows;
    }

    /** 別工場のIDや削除済み案件を選べないよう、現在の計画DBで確認する。 */
    public static Map<String,String> find(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id,group_name,due_date,remarks,left_color,bar_color,version FROM planning_groups WHERE id=? AND deleted=0")) {
            ps.setLong(1,id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return RecordDAO.row(rs);
            }
        }
        throw new IllegalArgumentException("選択したｸﾞﾙｰﾌﾟがありません。再読込してください。");
    }

    /** 画面の表示期間外も含む全所属計画を返し、一括移動で取り残しを防ぐ。 */
    public static List<Map<String,String>> members(Connection c, long id) throws SQLException {
        find(c,id);
        List<Map<String,String>> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id,version,group_id,status FROM production_plans WHERE group_id=? AND deleted=0 ORDER BY id LIMIT 101")) {
            ps.setLong(1,id);
            try (ResultSet rs=ps.executeQuery()) { while (rs.next()) rows.add(RecordDAO.row(rs)); }
        }
        if (rows.size()>100) throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟの計画が100件を超えています。管理者に確認してください。");
        return rows;
    }

    /** 計画保存と同じﾄﾗﾝｻﾞｸｼｮﾝ内で作成し、保存失敗時は案件も取り消す。 */
    public static long create(Connection c, String rawName, String rawDueDate, User user) throws SQLException {
        return create(c,rawName,rawDueDate,null,null,user);
    }
    public static long create(Connection c, String rawName, String rawDueDate,
                              String rawLeftColor, String rawBarColor, User user) throws SQLException {
        String groupName = name(rawName);
        LocalDate due = dueDate(rawDueDate);
        String left=color(rawLeftColor),bar=color(rawBarColor);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO planning_groups(group_name,due_date,left_color,bar_color,updated_by) VALUES(?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1,groupName);
            if (due == null) ps.setNull(2,Types.DATE); else ps.setDate(2,java.sql.Date.valueOf(due));
            ps.setString(3,left);ps.setString(4,bar);ps.setString(5,user.id());
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
            }
        }
        throw new SQLException("ｸﾞﾙｰﾌﾟIDを取得できません。");
    }

    /** 案件の名称・納期・共通備考を更新する。納期は所属計画へ同じ取引で反映する。 */
    public static Map<String,Object> update(Connection c, long id, long version, String rawName,
                                            String rawDue, String rawRemarks, String rawLeftColor,
                                            String rawBarColor, User user) throws SQLException {
        String groupName = name(rawName);
        String remarks = Inputs.normalize(rawRemarks);
        Inputs.safe(remarks);
        if (remarks.length() > 255) throw new IllegalArgumentException("共通備考は255文字以内です。");
        LocalDate due = dueDate(rawDue);
        String leftColor=color(rawLeftColor), barColor=color(rawBarColor);
        Map<String,String> before;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id,group_name,due_date,remarks,left_color,bar_color,version FROM planning_groups WHERE id=? AND deleted=0 FOR UPDATE")) {
            ps.setLong(1,id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟがありません。再読込してください。");
                before = RecordDAO.row(rs);
            }
        }
        if (!Long.toString(version).equals(before.get("version")))
            throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟが更新されています。再読込してください。");
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE planning_groups SET group_name=?,due_date=?,remarks=?,left_color=?,bar_color=?,version=version+1,updated_by=? WHERE id=? AND version=?")) {
            ps.setString(1,groupName);
            if (due == null) ps.setNull(2,Types.DATE); else ps.setDate(2,java.sql.Date.valueOf(due));
            ps.setString(3,remarks.isEmpty()?null:remarks);ps.setString(4,leftColor);ps.setString(5,barColor);
            ps.setString(6,user.id());ps.setLong(7,id);ps.setLong(8,version);
            if (ps.executeUpdate()!=1) throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟが更新されています。再読込してください。");
        }
        int affected = 0;
        if (!Objects.equals(before.get("due_date"), due == null ? null : due.toString())) {
            // 納期だけを連動し、各工程の開始・完了や実績は一切書き換えない。
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE production_plans SET due_date=?,version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP " +
                    "WHERE group_id=? AND deleted=0")) {
                if (due == null) ps.setNull(1,Types.DATE); else ps.setDate(1,java.sql.Date.valueOf(due));
                ps.setString(2,user.id());ps.setLong(3,id);affected=ps.executeUpdate();
            }
            // L/R側別納期も同じ取引で更新し、計画本体だけが新納期になる状態を防ぐ。
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE plan_lr_sides s JOIN production_plans p ON p.id=s.plan_id " +
                    "SET s.due_date=? WHERE p.group_id=? AND p.deleted=0")) {
                if (due == null) ps.setNull(1,Types.DATE); else ps.setDate(1,java.sql.Date.valueOf(due));
                ps.setLong(2,id);ps.executeUpdate();
            }
        }
        if (!Objects.equals(before.get("left_color"),leftColor) || !Objects.equals(before.get("bar_color"),barColor)) {
            // 警告表示の優先順位は描画側で守り、保存値だけを所属計画へ同時反映する。
            try (PreparedStatement ps=c.prepareStatement(
                    "UPDATE production_plans SET left_color=?,bar_color=?,version=version+1,updated_by=?,"+
                    "updated_at=CURRENT_TIMESTAMP WHERE group_id=? AND deleted=0")) {
                ps.setString(1,leftColor);ps.setString(2,barColor);ps.setString(3,user.id());ps.setLong(4,id);
                affected=Math.max(affected,ps.executeUpdate());
            }
        }
        Map<String,Object> detail = new LinkedHashMap<>();
        // GsonはJava17のLocalDate内部ﾌｨｰﾙﾄﾞへ直接アクセスできないため、ISO文字列で監査に残す。
        detail.put("before",before);detail.put("name",groupName);
        detail.put("due",due==null?null:due.toString());detail.put("remarks",remarks);
        detail.put("leftColor",leftColor);detail.put("barColor",barColor);
        new AuditDAO().insert(c,user,"planning_groups",id,"update",new Gson().toJson(detail));
        return Map.of("id",id,"affectedPlans",affected,"version",version+1);
    }

    /** 複数計画から新規案件を作る。版競合があれば案件作成も含め全件を戻す。 */
    public static long createForPlans(Connection c, String name, String due, List<Map<String,String>> selection,
                                      User user) throws SQLException {
        if (selection == null || selection.isEmpty() || selection.size()>100)
            throw new IllegalArgumentException("1～100件の計画を選択してください。");
        long groupId=create(c,name,due,user);
        LocalDate date=dueDate(due);
        Set<Long> seen=new HashSet<>();
        RecordDAO dao=new RecordDAO();
        for (Map<String,String> chosen:selection) {
            long id=Inputs.id(chosen.get("id")), version=Inputs.id(chosen.get("version"));
            if(!seen.add(id))throw new IllegalArgumentException("同じ計画を複数選択できません。");
            Map<String,String> before=dao.find(c,Entity.byRoute("Plans"),id);
            if(!Long.toString(version).equals(before.get("version")))
                throw new IllegalArgumentException("選択後に更新された計画があります。再読込してください。");
            try (PreparedStatement ps=c.prepareStatement(
                    "UPDATE production_plans SET group_id=?,due_date=COALESCE(?,due_date),version=version+1,"+
                    "updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")) {
                ps.setLong(1,groupId);
                if(date==null)ps.setNull(2,Types.DATE);else ps.setDate(2,java.sql.Date.valueOf(date));
                ps.setString(3,user.id());ps.setLong(4,id);ps.setLong(5,version);
                if(ps.executeUpdate()!=1)throw new IllegalArgumentException("計画が更新されています。再読込してください。");
            }
            // 新規ｸﾞﾙｰﾌﾟの共通納期を指定した場合、L/Rの側情報にも反映する。
            if(date!=null)try (PreparedStatement ps=c.prepareStatement(
                    "UPDATE plan_lr_sides SET due_date=? WHERE plan_id=?")) {
                ps.setDate(1,java.sql.Date.valueOf(date));ps.setLong(2,id);ps.executeUpdate();
            }
            new AuditDAO().insert(c,user,"production_plans",id,"group",
                    new Gson().toJson(Map.of("before",Objects.toString(before.get("group_id"),""),"after",groupId)));
        }
        return groupId;
    }
}
