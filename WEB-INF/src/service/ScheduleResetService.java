package service;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import dao.RecordDAO;
import model.Entity;
import model.User;
import util.Database;
import util.FactoryConfig;
import util.MasterConfig;

/** 管理者専用の全計画初期化。通常の一括削除の件数上限・固定保護とは別の明示操作。 */
public final class ScheduleResetService {
    private ScheduleResetService() { }
    public record Target(long id, long version, boolean fixed, boolean linked) implements Serializable { }
    public record Preview(String token, long expires, String factory, String actor, List<Target> targets) implements Serializable { }

    public static void checkScope(User user) {
        if (user == null || !user.admin()) throw new IllegalArgumentException("初期化は管理者のみ実行できます。");
        if (FactoryConfig.expectedPlanSchema() == null) throw new IllegalArgumentException("工場設定が確認できません。初期化を中止しました。");
    }

    /** 初期値は指定された0000。必要に応じて工場別Tomcat Contextで変更可能。 */
    public static boolean passwordMatches(String supplied) {
        String expected = MasterConfig.value("PP_SCHEDULE_RESET_PASSWORD", "0000");
        return supplied != null && supplied.length() <= 128 && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static List<Target> readTargets(Connection c, boolean lock) throws SQLException {
        List<Target> targets = new ArrayList<>();
        // 全期間・全設備・全状態。画面の選択や検索条件は一切使用しない。
        String sql = "SELECT p.id,p.version,EXISTS(SELECT 1 FROM plan_locks f WHERE f.plan_id=p.id)," +
                "EXISTS(SELECT 1 FROM production_actual_links l WHERE l.plan_id=p.id) " +
                "FROM production_plans p WHERE p.deleted=0 ORDER BY p.id" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement p = c.prepareStatement(sql); ResultSet r = p.executeQuery()) {
            while (r.next()) targets.add(new Target(r.getLong(1), r.getLong(2), r.getBoolean(3), r.getBoolean(4)));
        }
        return List.copyOf(targets);
    }

    public static Preview preview(User user) throws SQLException {
        checkScope(user);
        try (Connection c = Database.open()) {
            return new Preview(UUID.randomUUID().toString(), System.currentTimeMillis() + 300_000,
                    FactoryConfig.code(), user.id(), readTargets(c, false));
        }
    }

    public static void validatePreview(Preview preview, String token, User user, String factory, long now) {
        if (preview == null || !preview.token().equals(token) || preview.expires() <= now ||
                !preview.factory().equals(factory) || !preview.actor().equals(user.id()))
            throw new IllegalArgumentException("確認の有効期限が切れたか、対象が変わりました。初期化画面を開き直してください。");
        if (preview.targets().isEmpty()) throw new IllegalArgumentException("初期化する計画はありません。");
    }

    public static void validateTargets(List<Target> expected, List<Target> current) {
        if (!expected.equals(current)) throw new IllegalArgumentException("確認後に計画または実績の紐づけが更新されました。初期化画面を開き直してください。");
    }

    /** 現在の工場DBのみ。履歴、元日報、ﾏｽﾀ、休日、設備は変更しない。 */
    public static int commit(Preview preview, String token, String password, User user) throws SQLException {
        checkScope(user);
        if (!passwordMatches(password)) throw new IllegalArgumentException("初期化ﾊﾟｽﾜｰﾄﾞが正しくありません。");
        validatePreview(preview, token, user, FactoryConfig.code(), System.currentTimeMillis());
        try (Connection c = Database.open()) {
            return executeReset(c, preview.targets(), user);
        }
    }

    // 呼び出し元で認証と工場照合済み。JDBCの回帰試験で競合と巻き戻しも確認する。
    static int executeReset(Connection c, List<Target> expected, User user) throws SQLException {
        if (expected.isEmpty()) throw new IllegalArgumentException("初期化する計画はありません。");
        // MySQL/MariaDBの範囲ﾛｯｸで新規追加との競合も防止。途中失敗時は全件ﾛｰﾙﾊﾞｯｸ。
        int isolation = c.getTransactionIsolation();
        boolean autoCommit = c.getAutoCommit();
        c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        c.setAutoCommit(false);
        boolean finished = false;
        try {
            List<Target> current = readTargets(c, true);
            validateTargets(expected, current);
            RecordDAO dao = new RecordDAO();
            // 固定や実績付きも全件対象。ただし通常削除の保護は変更しない。
            // 計画と割当・固定の履歴は保持し、元日報ではなく対象計画への実績ﾘﾝｸだけを解除。
            try (PreparedStatement unlink = c.prepareStatement("DELETE FROM production_actual_links WHERE plan_id=?")) {
                for (Target target : current) {
                    dao.delete(c, Entity.byRoute("Plans"), target.id(), target.version(), user);
                    unlink.setLong(1, target.id());
                    unlink.executeUpdate();
                }
            }
            RecordDAO.audit(c, user, "production_plans", current.get(0).id(), "RESET", "{\"count\":" + current.size() + "}");
            c.commit();
            finished = true;
            return current.size();
        } catch (SQLException | RuntimeException ex) {
            try { c.rollback(); finished = true; }
            catch (SQLException rollbackError) { ex.addSuppressed(rollbackError); }
            throw ex;
        } finally {
            // rollback失敗時にautoCommit=trueへ戻して暗黙commitさせない。
            if (finished) {
                c.setAutoCommit(autoCommit);
                c.setTransactionIsolation(isolation);
            }
        }
    }
}
