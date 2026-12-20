package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.util.*;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.Gson;
import service.DailyReportSyncService;
import model.User;
import util.Database;
import util.Inputs;

/**
 * ==================================================
 * ① 計画・日報実績の統合画面
 * 参照は全ﾛｸﾞｲﾝﾕｰｻﾞｰ、同期・手動紐づけは管理者のみ。
 * 日報の元ﾃﾞｰﾀは参照のみで変更しない。
 * ==================================================
 */
@WebServlet("/Actuals")
public final class ActualsServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final Gson gson = new Gson();

    /** JSONの文字ｺｰﾄﾞ指定を共通化し、日本語ﾒｯｾｰｼﾞの文字化けを防ぐ。 */
    private void json(HttpServletResponse response, Object obj) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        gson.toJson(obj, response.getWriter());
    }

    /** 詳細な例外はTomcatﾛｸﾞに残し、画面には権限に応じた安全な説明を返す。 */
    private void failure(HttpServletResponse response, Exception ex) throws IOException {
        response.setStatus(ex instanceof IllegalArgumentException ? 400 : 503);
        json(response, Map.of("error", ex instanceof IllegalArgumentException
                ? Objects.toString(ex.getMessage(), "入力を確認してください。")
                : "電子日報の同期・DB接続を確認してください。計画・元日報は変更されていません。"));
        getServletContext().log("ActualsServlet failed", ex);
    }

    /** 閲覧処理：実績の進捗・未照合と同期履歴だけを取得する。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws IOException, ServletException {
        String action = Objects.toString(request.getParameter("action"), "page");
        if (action.equals("page")) {
            // 独立画面は工程表へ統合。旧ﾌﾞｯｸﾏｰｸの利用者も見失わないよう転送する。
            response.sendRedirect(response.encodeRedirectURL(request.getContextPath() + "/Plans#planning-monitor"));
            return;
        }
        try (Connection c = Database.open()) {
            switch(action) {
                case "progress" -> json(response,DailyReportSyncService.progress(c));
                case "lrProgress" -> json(response,DailyReportSyncService.lrProgress(c));
                case "unmatched" -> json(response,DailyReportSyncService.unmatched(c));
                case "runs" -> json(response,DailyReportSyncService.recentRuns(c));
                case "summary" -> {
                    var progresses=DailyReportSyncService.progress(c);
                    int unmatched=DailyReportSyncService.unmatched(c).size();
                    json(response,Map.of("plans",progresses.size(),"unmatchedPreview",unmatched,
                            "sourcesConfigured",!DailyReportSyncService.sources().isEmpty(),
                            "autoSyncEnabled",DailyReportSyncService.enabled()));
                }
                case "candidates" -> {
                    long actual=Inputs.id(request.getParameter("actual"));
                    List<Map<String,String>> candidates=new ArrayList<>();
                    try(var p=c.prepareStatement("SELECT p.id,p.display_name,p.machine_code,a.order_no FROM production_plans p " +
                            "JOIN production_actuals a ON a.id=? AND a.source_system IN ('RESIN_DAILY','RUBBER_DAILY') " +
                            "WHERE p.deleted=0 AND COALESCE(p.work_type,'生産')='生産' " +
                            "AND a.order_no IS NOT NULL AND TRIM(a.order_no)<>'' AND TRIM(a.order_no) NOT REGEXP '^[0]+$' " +
                            "AND (COALESCE(BINARY TRIM(p.order_no)=BINARY TRIM(a.order_no),0) OR EXISTS " +
                            "(SELECT 1 FROM plan_lr_sides s JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 " +
                            "WHERE s.plan_id=p.id AND BINARY TRIM(s.order_no)=BINARY TRIM(a.order_no))) " +
                            "ORDER BY p.start_date DESC,p.id DESC LIMIT 50")) {
                        p.setLong(1,actual);
                        try(var rs=p.executeQuery()) { while(rs.next()) {
                            Map<String,String> row=new LinkedHashMap<>();
                            for(int i=1;i<=rs.getMetaData().getColumnCount();i++)row.put(rs.getMetaData().getColumnLabel(i),rs.getString(i));
                            candidates.add(row);
                        } }
                    }
                    json(response,candidates);
                }
                default -> throw new IllegalArgumentException("未対応の操作です。");
            }
        }catch(Exception ex){failure(response,ex);}
    }
    /** 管理者操作：同期と手動ﾘﾝｸ。樹脂・ｺﾞﾑの元日報DBには書き込まない。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        User user = EntityServlet.user(request);
        if (!user.admin()) {
            response.sendError(403);
            return;
        }
        synchronized (request.getSession()) {
            try {
                String action = Objects.toString(request.getParameter("action"), "");
                switch (action) {
                    case "sync" -> json(response,new DailyReportSyncService().synchronize());
                    case "link" -> {
                        long actual=Inputs.id(request.getParameter("actual"));long plan=Inputs.id(request.getParameter("plan"));
                        Database.transaction(c->{DailyReportSyncService.manualLink(c,actual,plan,user.id());return null;});
                        json(response,Map.of("message","実績を計画に紐づけました。"));
                    }
                    case "unlink" -> {
                        long actual=Inputs.id(request.getParameter("actual"));
                        Database.transaction(c->{try(var p=c.prepareStatement("DELETE l FROM production_actual_links l JOIN production_actuals a ON a.id=l.actual_id WHERE l.actual_id=? AND a.source_system IN ('RESIN_DAILY','RUBBER_DAILY')")) {
                            p.setLong(1,actual);p.executeUpdate();
                        }return null;});
                        json(response,Map.of("message","紐づけを解除しました。"));
                    }
                    default -> throw new IllegalArgumentException("操作が不正です。");
                }
            } catch(Exception ex){failure(response,ex);}
        }
    }
}
