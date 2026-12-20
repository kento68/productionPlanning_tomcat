package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.util.Map;
import java.util.Objects;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import com.google.gson.Gson;
import service.PlanningInsightsService;
import util.Database;

/** 生産状況と監査ﾀｲﾑﾗｲﾝの参照専用画面。更新系APIを持たせない。 */
@WebServlet("/Insights")
public final class InsightsServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final Gson gson = new Gson();

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String action = Objects.toString(request.getParameter("action"), "page");
        if ("page".equals(action)) {
            // 独立画面は工程表へ統合。旧ﾌﾞｯｸﾏｰｸの利用者も見失わないよう転送する。
            response.sendRedirect(response.encodeRedirectURL(request.getContextPath() + "/Plans#planning-monitor"));
            return;
        }
        try (Connection c = Database.open()) {
            Object data = switch (action) {
                case "dashboard" -> PlanningInsightsService.dashboard(c);
                case "timeline" -> PlanningInsightsService.timeline(c);
                default -> throw new IllegalArgumentException("未対応の操作です。");
            };
            response.setContentType("application/json;charset=UTF-8");
            gson.toJson(data, response.getWriter());
        } catch (Exception ex) {
            getServletContext().log("InsightsServlet failed", ex);
            response.setStatus(ex instanceof IllegalArgumentException ? 400 : 503);
            response.setContentType("application/json;charset=UTF-8");
            gson.toJson(Map.of("error", ex instanceof IllegalArgumentException ? ex.getMessage()
                    : "生産状況を取得できません。DB接続・ﾃｰﾌﾞﾙ構造を確認してください。"), response.getWriter());
        }
    }
}
