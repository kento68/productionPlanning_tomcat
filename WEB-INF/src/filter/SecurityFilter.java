package filter;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.*;
import javax.servlet.*;
import javax.servlet.http.*;
import model.User;

/** 全画面の文字ｺｰﾄﾞ・認証・CSRFをServletより前に確認する。web.xmlで順序を固定する。 */
public final class SecurityFilter implements Filter {
    /** 展開型Tomcatﾌﾟﾛｼﾞｪｸﾄの開発設定・導入資材・生成ｿｰｽをHTTPで配信しない。 */
    private boolean internalResource(String path) {
        if (path.startsWith("/.") || path.equals("/README.md")) {
            return true;
        }
        for (String directory : List.of("config", "sql", "server-lib", "docs", "work", "bin", "build")) {
            if (path.equals("/" + directory) || path.startsWith("/" + directory + "/")) {
                return true;
            }
        }
        return false;
    }
    public static String token() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest r = (HttpServletRequest) request;
        HttpServletResponse s = (HttpServletResponse) response;
        r.setCharacterEncoding("UTF-8");
        s.setCharacterEncoding("UTF-8");
        s.setHeader("X-Content-Type-Options", "nosniff");
        s.setHeader("X-Frame-Options", "DENY");
        s.setHeader("Referrer-Policy", "same-origin");
        s.setHeader("Cache-Control", "no-store");
        // 3工場のWARを同一にしても、URLとTomcat側PRODUCTION_FACTORYの不一致は許可しない。
        // static資産・ﾛｸﾞｲﾝ画面も含め、誤設定時には全要求を停止する。
        if (!util.FactoryConfig.matchesContextPath(r.getContextPath())) {
            r.getServletContext().log("[ProductionPlanning] Factory URL and Context setting mismatch: "
                    + r.getContextPath() + " / " + util.FactoryConfig.code());
            s.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "工場URLとTomcatの工場設定が一致しません。管理者に連絡してください。");
            return;
        }
        String path = r.getServletPath();
        // 認証済み利用者も対象とする。通常の画面・css・jsの配信には影響させない。
        if (internalResource(path)) {
            s.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (path.startsWith("/css/") || path.startsWith("/js/")) {
            chain.doFilter(r, s);
            return;
        }
        // 現場掲示用の設備別予定はGETだけ認証なしで公開する。更新操作と他画面は従来どおり保護する。
        if (path.equals("/Board") && "GET".equals(r.getMethod())) {
            chain.doFilter(r, s);
            return;
        }
        HttpSession session = r.getSession();
        if (session.getAttribute("csrf") == null)
            session.setAttribute("csrf", token());
        if (!path.equals("/Login") && !path.equals("/") && !path.equals("/index.jsp")
                && !(session.getAttribute("loginUser") instanceof User)) {
            s.sendRedirect(r.getContextPath() + "/Login");
            return;
        }
        if ("POST".equals(r.getMethod())) {
            String supplied = r.getHeader("X-CSRF-Token");
            if (supplied == null)
                supplied = r.getParameter("csrf");
            if (supplied == null || !java.security.MessageDigest.isEqual(
                    supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    session.getAttribute("csrf").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                s.sendError(403, "画面の有効期限が切れました。再読込してください。");
                return;
            }
        }
        chain.doFilter(r, s);
    }
}
