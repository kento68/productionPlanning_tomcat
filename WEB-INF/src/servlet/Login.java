package servlet;

import java.io.IOException;
import javax.servlet.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import model.User;
import dao.UserDAO;
import util.Inputs;
import util.MasterConfig;
import util.ConnectionErrors;

/** 既存と同じﾕｰｻﾞｰ選択・PINﾛｸﾞｲﾝ。ｴﾗｰでもPINをHTMLへ戻さない。 */
@WebServlet(urlPatterns = {"/Login", "/Logout"})
public class Login extends HttpServlet {
    private static final long serialVersionUID = 1L;
    /** 既存ﾕｰｻﾞｰﾏｽﾀから有効候補を取得し、ﾛｸﾞｲﾝ画面へ渡す。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        if (request.getServletPath().equals("/Logout")) {
            response.sendError(405);
            return;
        }
        try {
            request.setAttribute("users", new UserDAO().candidates());
        } catch (Exception ex) {
            request.setAttribute("error", ConnectionErrors.message(ex));
            request.setAttribute("dbUnavailable", true);
            response.setStatus(503);
        }
        request.setAttribute("shared", Boolean.parseBoolean(MasterConfig.value("PRODUCTION_ALLOW_SHARED_VIEW", "false")));
        request.getRequestDispatcher("/WEB-INF/view/login.jsp").forward(request, response);
    }

    /** PINを照合してｾｯｼｮﾝを再発行する。ﾛｸﾞｱｳﾄではｾｯｼｮﾝを破棄する。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        if (request.getServletPath().equals("/Logout")) {
            request.getSession().invalidate();
            response.sendRedirect(request.getContextPath() + "/Login");
            return;
        }
        try {
            HttpSession old = request.getSession();
            Long until = (Long) old.getAttribute("loginDelay");
            if (until != null && until > System.currentTimeMillis())
                throw new IllegalArgumentException("しばらく待ってから再試行してください。");
            String id = Inputs.normalize(request.getParameter("name")),
                    pin = Inputs.normalize(request.getParameter("pass"));
            Inputs.safe(id);
            Inputs.safe(pin);
            User user;
            if ("shared".equals(id) && Boolean.parseBoolean(MasterConfig.value("PRODUCTION_ALLOW_SHARED_VIEW", "false")))
                user = new User("shared", "共通ﾕｰｻﾞｰ", "閲覧", false);
            else {
                if (id.isEmpty() || !pin.matches("[0-9]{3,4}"))
                    throw new IllegalArgumentException("ﾕｰｻﾞｰを選択し、3～4桁のPINを入力してください。");
                user = new UserDAO().authenticate(id, pin);
            }
            if (user == null) {
                old.setAttribute("loginDelay", System.currentTimeMillis() + 2000);
                throw new IllegalArgumentException("ﾛｸﾞｲﾝ情報を確認してください。");
            }
            old.invalidate();
            HttpSession session = request.getSession(true);
            session.setAttribute("loginUser", user);
            session.setAttribute("csrf", filter.SecurityFilter.token());
            response.sendRedirect(request.getContextPath() + "/Plans");
        } catch (IllegalArgumentException ex) {
            request.setAttribute("error", ex.getMessage());
            doGet(request, response);
        } catch (Exception ex) {
            request.setAttribute("error", ConnectionErrors.message(ex));
            response.setStatus(503);
            doGet(request, response);
        }
    }
}
