package service;

import java.nio.file.*;
import java.sql.Connection;
import dao.ImportDAO;
import java.util.concurrent.*;
import javax.servlet.*;
import javax.servlet.annotation.WebListener;
import model.User;
import util.Database;
import util.MasterConfig;

/** 毎時予約の代替。初期無効。外部ﾌｧｲﾙは読取のみ、書込先は新規ｽｷｰﾏに限定する。 */
@WebListener
public final class ImportScheduler implements ServletContextListener {
    private ScheduledExecutorService executor;
    @Override
    public void contextInitialized(ServletContextEvent event) {
        String raw = MasterConfig.value("PRODUCTION_AUTO_IMPORT_MINUTES", "0");
        if (raw == null || raw.isBlank() || raw.equals("0"))
            return;
        int minutes;
        try {
            minutes = Integer.parseInt(raw);
            if (minutes < 1 || minutes > 10080)
                throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            event.getServletContext().log("定期取込間隔が不正のため無効化しました。");
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "productionPlanning-import");
            t.setDaemon(true);
            return t;
        });
        // 起動時は処理しない。前回ﾌﾟﾚﾋﾞｭｰはDBに残るため再起動で消失しない。
        executor.scheduleWithFixedDelay(() -> run(event.getServletContext()), minutes, minutes, TimeUnit.MINUTES);
    }

    private void run(ServletContext context) {
        User system = new User("scheduled-import", "定期取込", "管理者", true);
        String[][] sources = {{"asplus", "PRODUCTION_ASPLUS_FILE"}, {"material", "PRODUCTION_MATERIAL_FILE"},
                {"inventory", "PRODUCTION_INVENTORY_FILE"}};
        for (String[] source : sources) {
            String location = MasterConfig.value(source[1], "");
            if (location == null || location.isBlank())
                continue;
            try {
                Path file = Path.of(location);
                if (Files.size(file) > 30_000_000)
                    throw new IllegalArgumentException("取込ｻｲｽﾞ上限");
                ImportService service = new ImportService();
                String charset = MasterConfig.value("PRODUCTION_ASPLUS_CHARSET", "MS932");
                if (charset == null)
                    charset = "MS932";
                long job = service.preview(file, file.getFileName().toString(), source[0], charset, system);
                if (Boolean.parseBoolean(MasterConfig.value("PRODUCTION_AUTO_IMPORT_COMMIT", "false"))) {
                    boolean preview;
                    try (Connection c = Database.open()) {
                        preview = new ImportDAO().isPreview(c, job);
                    }
                    if (preview)
                        service.commit(job, system);
                }
            } catch (Exception ex) {
                context.log("定期取込を確定できませんでした。取込履歴・入力ﾌｧｲﾙ・接続設定を確認してください。");
            }
        }
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        if (executor != null)
            executor.shutdownNow();
    }
}
