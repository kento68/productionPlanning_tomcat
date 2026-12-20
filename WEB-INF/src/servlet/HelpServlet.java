package servlet;

import java.io.IOException;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** 操作ｶﾞｲﾄﾞを表示する。業務DBを読み書きせず、認証は共通Filterに委ねる。 */
@WebServlet("/Help")
public class HelpServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;

    /** 日本語の操作手順を独立画面で表示する。画面内のﾍﾙﾌﾟと同じJSP部品を使用する。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        request.getRequestDispatcher("/WEB-INF/view/help.jsp").forward(request, response);
    }
}
