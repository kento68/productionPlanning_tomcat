package servlet;

import java.io.*;
import java.time.*;
import java.util.*;
import java.sql.Connection;
import javax.servlet.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import model.Entity;
import dao.RecordDAO;
import dao.AuditDAO;
import dao.UserDAO;
import service.WeeklyMaterials;
import service.PlanningNoticeSettings;
import service.FactoryCalendarPolicy;
import util.Database;

/** 週間材料と監査は読取専用。計算対象不足を0件の正常結果として隠さない。 */
@WebServlet(urlPatterns = {"/Weekly", "/Admin"})
public class ReportServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    /** 週間材料または監査履歴を表示する。管理画面は管理者だけに許可する。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        boolean admin = request.getServletPath().equals("/Admin");
        if (admin && !EntityServlet.user(request).admin()) {
            response.sendError(403);
            return;
        }
        try (Connection c = Database.open()) {
            if (admin) {
                // お知らせ設定と監査は同じ工場DBを参照し、他工場の設定を混ぜない。
                request.setAttribute("noticeSettings", PlanningNoticeSettings.load(c));
                request.setAttribute("calendarPolicy", FactoryCalendarPolicy.load(c));
                var logs = new AuditDAO().recent(c);
                request.setAttribute("logs", logs);
                Set<String> actors = new LinkedHashSet<>();
                for (var log : logs) {
                    String actor = Objects.toString(log.get("actor"), "").trim();
                    if (!actor.isBlank()) actors.add(actor);
                }
                // 監査記録は工場DB、氏名は共通ﾕｰｻﾞｰﾏｽﾀから読取専用で取得する。
                // ﾏｽﾀ参照に失敗しても監査履歴そのものを隠さず、画面ではIDを表示する。
                try {
                    request.setAttribute("actorNames", new UserDAO().namesByIds(actors));
                } catch (java.sql.SQLException ex) {
                    request.setAttribute("actorNames", Map.<String, String>of());
                }
            } else {
                LocalDate from = LocalDate.parse(Objects.toString(request.getParameter("from"),
                        LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()));
                request.setAttribute("from", from);
                RecordDAO dao = new RecordDAO();
                Map<String, List<Map<String, String>>> all = new HashMap<>();
                for (String route : List.of("Plans", "Items", "Components", "Stocks", "Holidays")) {
                    var list = dao.list(c, Entity.byRoute(route), "", 0, 100001);
                    if (list.size() > 100000)
                        throw new IllegalArgumentException("集計対象が上限を超えています。");
                    all.put(route, list);
                }
                Set<LocalDate> holidays = new HashSet<>();
                for (var h : all.get("Holidays"))
                    holidays.add(LocalDate.parse(h.get("holiday_date")));
                request.setAttribute("report", new WeeklyMaterials().calculate(from, all.get("Plans"), all.get("Items"),
                        all.get("Components"), all.get("Stocks"), holidays));
            }
            request.getRequestDispatcher(admin ? "/WEB-INF/view/admin.jsp" : "/WEB-INF/view/weekly.jsp")
                    .forward(request, response);
        } catch (Exception ex) {
            // JSPの描画失敗もここに届くため、画面用途に合った案内と詳細ﾛｸﾞを分ける。
            getServletContext().log(admin ? "Admin page failed" : "Weekly report failed", ex);
            request.setAttribute("error",
                    ex instanceof IllegalArgumentException ? ex.getMessage() : admin
                            ? "管理設定を表示できません。TomcatのﾛｸﾞとDB接続を確認してください。"
                            : "集計に失敗しました。ﾃﾞｰﾀとDB接続を確認してください。");
            response.setStatus(503);
            request.getRequestDispatcher("/WEB-INF/view/error.jsp").forward(request, response);
        }
    }

    /** 管理画面のお知らせ設定を保存する。CSRFと管理者権限を確認してから更新する。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"/Admin".equals(request.getServletPath())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        var user = EntityServlet.user(request);
        if (!user.admin()) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        String action=Objects.toString(request.getParameter("action"),"");
        if ("saveFactoryCalendar".equals(action)||"resetFactoryCalendar".equals(action)) {
            try {
                // 設定の保存と既存計画の移動を分け、確認前の日時変更を防止する。
                Database.transaction(c -> {
                    boolean reset="resetFactoryCalendar".equals(action);
                    String weekdays=reset?"7":java.util.stream.IntStream.rangeClosed(1,7)
                            .filter(day->"on".equals(request.getParameter("holiday"+day)))
                            .mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining(","));
                    String priority=reset?String.join(",",FactoryCalendarPolicy.DEFAULT_PRIORITY)
                            :Objects.toString(request.getParameter("priority"),"").trim();
                    List<String> order=Arrays.asList(priority.split(",",-1));
                    if(order.size()!=4||!new HashSet<>(order).equals(new HashSet<>(FactoryCalendarPolicy.DEFAULT_PRIORITY)))
                        throw new IllegalArgumentException("優先順位は4種類を重複なく指定してください。");
                    FactoryCalendarPolicy.save(c,"holidays.weekdays",weekdays,user.id());
                    FactoryCalendarPolicy.save(c,"priority",priority,user.id());
                    FactoryCalendarPolicy.save(c,"nonwork.enabled",reset||"on".equals(request.getParameter("nonworkEnabled"))?"1":"0",user.id());
                    String[] defaults={"00:00-08:30","06:30-08:30","06:30-08:30","06:30-08:30","06:30-08:30","06:30-24:00","NONE"};
                    for(int day=1;day<=7;day++){
                        String input=reset?defaults[day-1]:Objects.toString(request.getParameter("nonwork"+day),"").trim().toUpperCase(Locale.ROOT);
                        FactoryCalendarPolicy.validateWeekday(input);
                        FactoryCalendarPolicy.save(c,"nonwork."+day,input,user.id());
                    }
                    String[] names={"dayStart","dayEnd","nightStart","nightEnd"};
                    String[] times={"08:30","17:30","19:30","04:30"};
                    for(int i=0;i<names.length;i++){
                        String input=reset?times[i]:Objects.toString(request.getParameter(names[i]),"").trim();
                        FactoryCalendarPolicy.parseClock(input,false);
                        FactoryCalendarPolicy.save(c,"shift."+names[i],input,user.id());
                    }
                    RecordDAO.audit(c,user,"app_settings",0,"SAVE","{\"display_name\":\"工場ｶﾚﾝﾀﾞｰ設定\"}");
                    return null;
                });
                request.getSession().setAttribute("flash","工場ｶﾚﾝﾀﾞｰ設定を保存しました。既存計画の保存日時は変更していません。");
                response.sendRedirect(response.encodeRedirectURL(request.getContextPath()+"/Admin#calendar-settings"));
            } catch(IllegalArgumentException ex){response.sendError(400,ex.getMessage());}
            catch(Exception ex){getServletContext().log("Calendar settings save failed",ex);response.sendError(503,"工場ｶﾚﾝﾀﾞｰ設定を保存できませんでした。");}
            return;
        }
        if (!"saveNotices".equals(action)) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        Map<String, Boolean> requested = new LinkedHashMap<>();
        for (var option : PlanningNoticeSettings.options())
            requested.put(option.key(), "on".equals(request.getParameter(option.key())));
        try {
            int changed = Database.transaction(c -> {
                int count = PlanningNoticeSettings.save(c, requested, user.id());
                if (count > 0) RecordDAO.audit(c, user, "app_settings", 0, "SAVE",
                        "{\"display_name\":\"お知らせ設定\",\"count\":" + count + "}");
                return count;
            });
            request.getSession().setAttribute("flash", changed == 0
                    ? "お知らせ設定に変更はありません。" : "お知らせ設定を保存しました。");
            response.sendRedirect(response.encodeRedirectURL(request.getContextPath() + "/Admin#notice-settings"));
        } catch (Exception ex) {
            getServletContext().log("Notice settings save failed", ex);
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "お知らせ設定を保存できませんでした。");
        }
    }
}
