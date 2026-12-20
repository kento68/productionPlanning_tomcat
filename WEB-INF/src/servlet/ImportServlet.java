package servlet;

import java.io.*;
import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import javax.servlet.*;
import javax.servlet.annotation.*;
import javax.servlet.http.*;
import dao.ImportDAO;
import service.ImportService;
import util.*;

/** 管理者の手動ｱｯﾌﾟﾛｰﾄﾞ/設定済み置場読込→ﾌﾟﾚﾋﾞｭｰ→確定を提供する。 */
@WebServlet("/Imports")
@MultipartConfig(maxFileSize = 30000000, maxRequestSize = 31000000, fileSizeThreshold = 1048576)
public class ImportServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    /** 取込履歴と選択されたﾌﾟﾚﾋﾞｭｰをJSPへ渡す。管理者以外の表示は禁止する。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        if (!EntityServlet.user(request).admin()) {
            response.sendError(403);
            return;
        }
        try (Connection c = Database.open()) {
            List<Map<String, String>> jobs = new ImportDAO().recent(c);
            request.setAttribute("jobs", jobs);
            if (request.getParameter("job") != null)
                request.setAttribute("preview", new ImportService().rows(c, Inputs.id(request.getParameter("job"))));
        } catch (Exception ex) {
            request.setAttribute("error", "取込履歴を読み込めません。DB接続を確認してください。");
        }
        request.getRequestDispatcher("/WEB-INF/view/imports.jsp").forward(request, response);
    }

    /** ｱｯﾌﾟﾛｰﾄﾞ・設定済みﾌｧｲﾙの解析または確定を行う。一時ﾌｧｲﾙは最後に削除する。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        var user = EntityServlet.user(request);
        if (!user.admin()) {
            response.sendError(403);
            return;
        }
        Path temp = null;
        try {
            ImportService service = new ImportService();
            long job;
            if ("commit".equals(request.getParameter("action"))) {
                job = Inputs.id(request.getParameter("job"));
                service.commit(job, user);
            } else if ("preview".equals(request.getParameter("action"))) {
                String kind = Objects.toString(request.getParameter("kind"), "");
                String filename;
                temp = Files.createTempFile("production-import-", ".data");
                if ("configured".equals(request.getParameter("source"))) {
                    // ﾊﾟｽは画面入力から組み立てない。工場別Contextで許可した単一ﾌｧｲﾙだけを読む。
                    String env = switch (kind) {
                        case "asplus" -> "PRODUCTION_ASPLUS_FILE";
                        case "material" -> "PRODUCTION_MATERIAL_FILE";
                        case "inventory" -> "PRODUCTION_INVENTORY_FILE";
                        default -> throw new IllegalArgumentException("初回Excelはｱｯﾌﾟﾛｰﾄﾞしてください。");
                    };
                    String setting = MasterConfig.value(env, "");
                    if (setting == null || setting.isBlank())
                        throw new IllegalArgumentException("取込元ﾌｧｲﾙの環境設定がありません。");
                    Path input = Path.of(setting);
                    if (Files.size(input) > 30000000)
                        throw new IllegalArgumentException("ﾌｧｲﾙが大きすぎます。");
                    Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING);
                    filename = input.getFileName().toString();
                } else {
                    Part part = request.getPart("file");
                    if (part == null || part.getSize() == 0)
                        throw new IllegalArgumentException("ﾌｧｲﾙを選択してください。");
                    filename = Objects.toString(part.getSubmittedFileName(), "upload").replace('\\', '/');
                    filename = filename.substring(filename.lastIndexOf('/') + 1);
                    if (filename.length() > 255)
                        throw new IllegalArgumentException("ﾌｧｲﾙ名が長すぎます。");
                    try (InputStream in = part.getInputStream()) {
                        Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                job = service.preview(temp, filename, kind, request.getParameter("charset"), user);
            } else
                throw new IllegalArgumentException("操作が不正です。");
            response.sendRedirect(request.getContextPath() + "/Imports?job=" + job);
        } catch (Exception ex) {
            request.setAttribute("error",
                    ex instanceof IllegalArgumentException
                            ? ex.getMessage()
                            : "取込に失敗しました。文字ｺｰﾄﾞ・ﾌｧｲﾙ形式・列・DB接続を確認してください。業務ﾃﾞｰﾀは確定されていません。");
            doGet(request, response);
        } finally {
            if (temp != null)
                Files.deleteIfExists(temp);
        }
    }
}
