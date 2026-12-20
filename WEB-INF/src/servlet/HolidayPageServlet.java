package servlet;

import java.io.IOException;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 休日画面専用の表示処理。
 * 旧一覧用の検索・ﾍﾟｰｼﾞﾝｸﾞ・新規編集ﾌｫｰﾑ・CSV出力は実行しない。
 * 休日の読込・登録・CSV取込出力は既存のHolidayCalendarServletに一元化する。
 */
@WebServlet("/Holidays")
public final class HolidayPageServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        // 以前の編集画面・一覧へのﾌﾞｯｸﾏｰｸからは、現在のｶﾚﾝﾀﾞｰへ戻す。
        // 旧ﾙｰﾄで入力処理を再開させないため、queryを引き継がない。
        if (request.getQueryString() != null && !request.getQueryString().isBlank()) {
            response.sendRedirect(request.getContextPath() + "/Holidays");
            return;
        }
        request.getRequestDispatcher("/WEB-INF/view/holidays.jsp").forward(request, response);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // 旧一覧からのPOST経由の直接編集は禁止。ｶﾚﾝﾀﾞｰのAPIのみを使用する。
        response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }
}
