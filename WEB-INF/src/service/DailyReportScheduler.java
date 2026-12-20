package service;

import java.util.concurrent.*;
import javax.servlet.*;
import javax.servlet.annotation.WebListener;
import util.MasterConfig;
import util.FactoryConfig;

/** 電子日報の定期同期。滋賀のContext設定例は標準ON、山口は未実装。接続・productsの承認条件は運用前に確認。 */
@WebListener
public final class DailyReportScheduler implements ServletContextListener {
    private ScheduledExecutorService executor;
    @Override public void contextInitialized(ServletContextEvent event) {
        // 工場設定がURLと一致しない場合は、定期同期を開始しない。
        if (!FactoryConfig.matchesContextPath(event.getServletContext().getContextPath())) {
            event.getServletContext().log("Daily-report sync disabled: factory context mismatch");
            return;
        }
        if (!DailyReportSyncService.enabled())return;
        int minutes=15;
        try{minutes=Integer.parseInt(MasterConfig.value("PP_ACTUAL_SYNC_INTERVAL_MINUTES","15"));}
        catch(NumberFormatException ignored) { }
        minutes=Math.min(1440,Math.max(5,minutes));
        final ClassLoader webappLoader = event.getServletContext().getClassLoader();
        executor=Executors.newSingleThreadScheduledExecutor(r->{
            Thread t=new Thread(r,"production-actual-sync");t.setDaemon(true);t.setContextClassLoader(webappLoader);return t;
        });
        executor.scheduleWithFixedDelay(()->{
            try {
                DailyReportSyncService.Result result=new DailyReportSyncService().synchronize();
                event.getServletContext().log("Electronic daily-report sync: records="+result.received()+
                        " linked="+result.linked()+" unmatched="+result.unmatched());
            } catch(Exception ex) {
                event.getServletContext().log("Electronic daily-report sync failed (no source updates)",ex);
            }
        },1,minutes,TimeUnit.MINUTES);
    }
    @Override public void contextDestroyed(ServletContextEvent event){
        if(executor!=null)executor.shutdownNow();
    }
}
