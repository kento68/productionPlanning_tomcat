package servlet;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import com.google.gson.Gson;
import model.User;
import service.CalendarReplanService;

/** 工場ｶﾚﾝﾀﾞｰ変更の影響を確認し、同じ状態の未着手計画だけを一括適用する。 */
@WebServlet("/CalendarReplan")
public final class CalendarReplanServlet extends HttpServlet {
    private static final long serialVersionUID=1L;
    private static final Gson JSON=new Gson();
    private static final String PREVIEW_KEY="calendarReplanPreview";
    private record Pending(String date,String fingerprint,long expiresAt) { }

    private void send(HttpServletResponse response,Object result) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        JSON.toJson(result,response.getWriter());
    }
    private User admin(HttpServletRequest request,HttpServletResponse response) throws IOException {
        User user=EntityServlet.user(request);
        if(user==null||!user.admin())response.sendError(HttpServletResponse.SC_FORBIDDEN);
        return user;
    }
    private LocalDate date(String text){
        if(text==null||text.isBlank())return null;
        if(!text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
            throw new IllegalArgumentException("対象日が不正です。");
        return LocalDate.parse(text);
    }
    private void fail(HttpServletResponse response,Exception ex) throws IOException {
        int status=ex instanceof IllegalArgumentException?409:503;
        getServletContext().log("Calendar replan failed",ex);
        response.setStatus(status);
        send(response,Map.of("error",status==503?"計画の影響確認に失敗しました。DB接続を確認してください。":
                Objects.toString(ex.getMessage(),"影響確認をやり直してください。")));
    }
    /** GETは日時の変更案だけを返し、保存済みの計画は更新しない。 */
    @Override protected void doGet(HttpServletRequest request,HttpServletResponse response) throws IOException {
        User user=admin(request,response);if(user==null)return;
        try {
            LocalDate date=date(request.getParameter("date"));
            var preview=CalendarReplanService.preview(date,user);
            request.getSession().setAttribute(PREVIEW_KEY,
                    new Pending(date==null?"":date.toString(),preview.fingerprint(),System.currentTimeMillis()+900000));
            send(response,preview);
        }catch(Exception ex){fail(response,ex);}
    }
    /** POSTはﾌﾟﾚﾋﾞｭｰの版を再検証し、保護対象を除いた変更を一つのDBﾄﾗﾝｻﾞｸｼｮﾝで確定する。 */
    @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
        User user=admin(request,response);if(user==null)return;
        synchronized(request.getSession()) {
            try {
                Object stored=request.getSession().getAttribute(PREVIEW_KEY);
                if(!(stored instanceof Pending pending)||System.currentTimeMillis()>pending.expiresAt())
                    throw new IllegalArgumentException("影響確認の有効期限が切れました。再確認してください。");
                LocalDate date=date(request.getParameter("date"));
                String dateText=date==null?"":date.toString();
                if(!pending.date().equals(dateText)||!pending.fingerprint().equals(request.getParameter("fingerprint")))
                    throw new IllegalArgumentException("影響確認と対象が一致しません。再確認してください。");
                var result=CalendarReplanService.apply(date,pending.fingerprint(),user);
                request.getSession().removeAttribute(PREVIEW_KEY);
                send(response,Map.of("changed",result.changes().size(),"protectedCount",result.protectedCount(),
                        "uncalculableCount",result.uncalculableCount()));
            }catch(Exception ex){fail(response,ex);}
        }
    }
}
