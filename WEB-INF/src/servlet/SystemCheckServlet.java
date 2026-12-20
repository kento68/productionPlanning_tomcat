package servlet;

import java.io.IOException;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import javax.naming.InitialContext;
import javax.sql.DataSource;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import model.User;
import util.Database;
import util.Inputs;

/** 管理者だけが実行できる、読み取り専用のDB接続と構造診断。 */
@WebServlet("/SystemCheck")
public final class SystemCheckServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final List<String> REQUIRED_TABLES = List.of(
            "app_settings", "audit_logs", "factory_holidays", "import_jobs", "import_job_rows",
            "item_masters", "item_materials", "machines", "materials", "material_stocks",
            "production_plans", "plan_locks", "production_actual_links", "production_actuals",
            "machine_operating_hours", "equipment_downtimes", "actual_sync_runs",
            "planning_snapshots", "daily_report_machine_map",
            "daily_board_entries", "daily_board_templates", "daily_board_worker_bars",
            // 計画編集・L/R・個別稼働時間で常時参照する追加ﾃｰﾌﾞﾙも起動後に診断する。
            "planning_groups", "item_lr_pairs", "plan_lr_sets", "plan_lr_sides",
            "planning_nonworking_windows", "planning_daily_overrides");

    private static String safe(Object value) {
        return Inputs.html(value == null ? "" : value.toString());
    }

    private static void line(PrintWriter w, String name, String value, boolean ok) {
        w.println("<tr><th>" + safe(name) + "</th><td class='" + (ok ? "ok" : "ng")
                + "'>" + safe(value) + "</td></tr>");
    }

    private static boolean probe(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return true;
        }
    }

    private static void reportFailure(PrintWriter w, String subject, Exception ex) {
        // ==================================================
        // 接続URL・ﾕｰｻﾞｰ名などは画面には表示しない。
        // SQLStateと例外の種類で一次切り分けし、詳細はTomcatﾛｸﾞへ送る。
        // ==================================================
        String sqlState = ex instanceof SQLException s ? s.getSQLState() : "―";
        line(w, subject, "NG（" + ex.getClass().getSimpleName() + " / SQLState: " + sqlState + "）", false);
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        User user = EntityServlet.user(request);
        if (user == null || !user.admin()) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        PrintWriter w = response.getWriter();
        w.println("<!doctype html><html lang='ja'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1'>"
                + "<title>生産計画・DB診断</title><style>"
                + "body{font-family:system-ui,sans-serif;margin:24px;background:#f4f7fa;color:#1c3349}"
                + "main{max-width:880px;margin:auto;background:white;padding:22px;border-radius:12px}"
                + "table{border-collapse:collapse;width:100%;margin:16px 0}th,td{text-align:left;"
                + "border-bottom:1px solid #dae0e7;padding:12px}th{width:45%}.ok{color:#217951}"
                + ".ng{color:#b62c2c;font-weight:700}a{color:#17639b}"
                + "</style></head><body><main><h1>DB接続・構造の診断</h1>"
                + "<p>管理者向けの読み取り専用ﾁｪｯｸです。ﾃﾞｰﾀの登録・削除・更新は行いません。</p>");
        w.println("<table><tbody>");
        try (Connection c = Database.open()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT DATABASE()");
                    ResultSet rs = ps.executeQuery()) {
                String schema = rs.next() ? rs.getString(1) : "未選択";
                String expected = util.FactoryConfig.expectedPlanSchema();
                boolean known = schema != null && (expected == null
                        ? List.of("production_schedule_shiga", "production_schedule_shiga_rubber", "production_schedule_yamaguchi").contains(schema)
                        : expected.equalsIgnoreCase(schema));
                line(w, "計画DB接続先（" + util.FactoryConfig.label() + "）", schema, known);
                if (!known) line(w, "接続先の確認", "この工場のDB名と異なります", false);
            }
            for (String table : REQUIRED_TABLES) {
                // ﾃｰﾌﾞﾙ名は固定ﾘｽﾄのみ。ﾕｰｻﾞｰ入力をSQLに連結しない。
                try {
                    probe(c, "SELECT 1 FROM `" + table + "` LIMIT 0");
                    line(w, "ﾃｰﾌﾞﾙ：" + table, "OK", true);
                } catch (SQLException ex) {
                    reportFailure(w, "ﾃｰﾌﾞﾙ：" + table, ex);
                }
            }
            // 保存確定に必要な追加列を個別に確認する。
            // 旧「完全入替SQL」だけでは一部が存在しないため、画面が表示できても確定時に失敗する。
            for (String column : List.of("work_type", "order_no", "mold_code", "parent_plan_id",
                    "group_id", "lr_set_id", "factory_part_id", "holiday_operation", "left_color", "bar_color")) {
                String label = "計画列：production_plans." + column;
                try {
                    probe(c, "SELECT `" + column + "` FROM production_plans LIMIT 0");
                    line(w, label, "OK", true);
                } catch (SQLException ex) {
                    reportFailure(w, label, ex);
                }
            }
            // ﾃｰﾌﾞﾙだけ存在する不完全な移行も検出する。ここは読むだけで更新しない。
            try {
                probe(c, "SELECT e.id,e.plan_id,e.work_date,e.category,e.label,e.reference_id,e.version,"+
                        "w.start_minute,w.end_minute,w.lane_no FROM daily_board_entries e " +
                        "LEFT JOIN daily_board_worker_bars w ON w.entry_id=e.id LIMIT 0");
                line(w, "作業表：割当/時刻/段番号の連携", "OK", true);
            } catch (SQLException ex) {
                reportFailure(w, "作業表：割当/時刻/段番号の連携", ex);
            }
            try {
                probe(c, "SELECT id,code,label,color FROM machines LIMIT 0");
                line(w, "設備一覧の基本列", "OK", true);
            } catch (SQLException ex) {
                reportFailure(w, "設備一覧の基本列", ex);
            }
        } catch (Exception ex) {
            reportFailure(w, "計画DBへの接続 (jdbc/jsp)", ex);
            getServletContext().log("[ProductionPlanning][SystemCheck] 計画DBへの接続失敗", ex);
        }
        try {
            DataSource master = (DataSource) new InitialContext().lookup("java:comp/env/jdbc/factoryMaster");
            try (Connection c = master.getConnection()) {
                probe(c, "SELECT id,factory,category,machine_code FROM factory_molding_specs.machines LIMIT 0");
                line(w, "共通成形機ﾏｽﾀ接続 (jdbc/factoryMaster)", "OK", true);
            }
        } catch (Exception ex) {
            reportFailure(w, "共通成形機ﾏｽﾀ接続 (jdbc/factoryMaster)", ex);
            getServletContext().log("[ProductionPlanning][SystemCheck] 共通成形機ﾏｽﾀ接続失敗", ex);
        }
        w.println("</tbody></table><p>NGがある場合は工場別DBの接続先と「01_非破壊_計画実績統合.sql」の適用状況を確認してください。"
                + "詳細例外はTomcatのﾛｸﾞに記録されます。</p>"
                + "<p><a href='" + safe(request.getContextPath()) + "/Plans'>工程表へ戻る</a></p>"
                + "</main></body></html>");
    }
}
