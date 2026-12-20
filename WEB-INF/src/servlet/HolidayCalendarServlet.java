package servlet;

import java.io.IOException;
import java.time.*;
import java.util.*;
import javax.servlet.ServletException;
import javax.servlet.annotation.*;
import javax.servlet.http.*;
import com.google.gson.Gson;
import model.User;
import service.HolidayCalendarService;
import service.HolidayCsvBatch;
import service.FactoryCalendarService;
import service.FactoryCalendarCsvService;
import util.Database;
import util.CsvExportStore;
import util.Inputs;

/** 日付ﾜﾝﾀｯﾁ・休日CSVの安全な一括取込/出力。認証とCSRFは共通Filterが検証。 */
@WebServlet("/HolidayCalendar")
@MultipartConfig(maxFileSize=2_000_000,maxRequestSize=2_200_000,fileSizeThreshold=50_000)
public final class HolidayCalendarServlet extends HttpServlet {
    private static final long serialVersionUID=1L;
    private final HolidayCalendarService service=new HolidayCalendarService();
    private final Gson gson=new Gson();
    private static final long CSV_PREVIEW_LIFE=15*60_000L;
    private static final String CSV_PREVIEW_KEY="holidayCsvPreview";

    private void json(HttpServletResponse response,Object body) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        gson.toJson(body,response.getWriter());
    }
    private void failed(HttpServletResponse response,Exception ex) throws IOException {
        int code=ex instanceof HolidayCalendarService.StaleCalendarException?409
                 :ex instanceof IllegalArgumentException?400:503;
        getServletContext().log("Holiday calendar CSV/operation failed",ex);
        response.setStatus(code);
        json(response,Map.of("error",code==503
                ?"休日ﾃﾞｰﾀまたはCSV保存先へのｱｸｾｽに失敗しました。DB接続・Tomcatのﾌｫﾙﾀﾞ書込権限を確認してください。"
                :Objects.toString(ex.getMessage(),"入力値を確認してください。")));
    }
    @Override protected void doGet(HttpServletRequest request,HttpServletResponse response) throws IOException {
        try {
            if("exportCsv".equals(request.getParameter("action"))){
                if(EntityServlet.user(request)==null||!EntityServlet.user(request).admin()){
                    response.sendError(403);return;
                }
                String yearText=Objects.toString(request.getParameter("year"),"");
                if(!yearText.matches("[0-9]{4}"))throw new IllegalArgumentException("年は西暦4桁で指定してください。");
                int year=Integer.parseInt(yearText);
                HolidayCalendarService.month(String.format(Locale.ROOT,"%04d-01",year));
                List<FactoryCalendarService.Day> calendar=new ArrayList<>();
                try(var c=Database.open()){
                    for(int m=1;m<=12;m++)calendar.addAll(FactoryCalendarService.month(c,YearMonth.of(year,m)));
                }
                CsvExportStore.deliver(response,"holiday_calendar_"+year,out->{
                    out.write("date,mode,reason,stop_type,start_at,end_at,stop_reason\r\n");
                    for(var day:calendar){
                        if(day.stops().isEmpty())out.write(day.date()+","+day.mode()+","+Inputs.csv(day.reason())+",,,,\r\n");
                        else for(var stop:day.stops())out.write(day.date()+","+day.mode()+","+Inputs.csv(day.reason())+
                                ","+stop.type()+","+stop.start()+","+stop.end()+","+Inputs.csv(stop.reason())+"\r\n");
                    }
                });
                return;
            }
            YearMonth month=HolidayCalendarService.month(Objects.toString(request.getParameter("month"),""));
            var registered=service.load(month);
            try(var c=Database.open()){
                json(response,Map.of("month",registered.month(),"holidays",registered.holidays(),
                        "calendarDays",FactoryCalendarService.month(c,month)));
            }
        }catch(Exception ex){failed(response,ex);}
    }

    private HolidayCsvBatch.Preview preview(byte[] bytes,String charset) throws Exception {
        List<HolidayCsvBatch.Input> parsed=HolidayCsvBatch.parse(bytes,charset);
        Map<LocalDate,String> before=service.snapshot(parsed.stream().map(HolidayCsvBatch.Input::date).toList());
        List<HolidayCsvBatch.Entry> entries=new ArrayList<>();
        List<HolidayCsvBatch.Change> changes=new ArrayList<>();
        int additions=0,removals=0,renames=0,unchanged=0;
        for(var row:parsed){
            boolean old=before.containsKey(row.date());
            String oldLabel=before.getOrDefault(row.date(),"");
            String desiredLabel=row.holiday()? (row.label()==null?oldLabel:row.label()) : "";
            entries.add(new HolidayCsvBatch.Entry(row.date(),row.holiday(),desiredLabel,old,oldLabel));
            String type;
            if(row.holiday()&&!old){additions++;type="登録";}
            else if(!row.holiday()&&old){removals++;type="解除";}
            else if(old&&row.holiday()&&!oldLabel.equals(desiredLabel)){renames++;type="名称変更";}
            else {unchanged++;continue;}
            if(changes.size()<80)changes.add(new HolidayCsvBatch.Change(
                    row.date().toString(),type,old?("休日 "+oldLabel):"稼働日",
                    row.holiday()?("休日 "+desiredLabel):"稼働日"));
        }
        return new HolidayCsvBatch.Preview(UUID.randomUUID().toString(),
                System.currentTimeMillis()+CSV_PREVIEW_LIFE,List.copyOf(entries),
                additions,removals,renames,unchanged,List.copyOf(changes));
    }

    @Override protected void doPost(HttpServletRequest request,HttpServletResponse response)
            throws IOException,ServletException {
        User user=EntityServlet.user(request);
        if(user==null||!user.admin()){response.sendError(403);return;}
        synchronized(request.getSession()){
            try {
                String action=Objects.toString(request.getParameter("action"),"");
                switch(action){
                    case "setDay" -> {
                        // 日付ﾏｽからの保存は指定した1日だけに限定し、期間設定との操作を分離する。
                        LocalDate day=HolidayCalendarService.date(request.getParameter("date"));
                        json(response,FactoryCalendarService.save(day,
                                Objects.toString(request.getParameter("mode"),""),
                                "1".equals(request.getParameter("dayStop")),
                                "1".equals(request.getParameter("nightStop")),
                                request.getParameter("custom"),request.getParameter("reason"),user));
                    }
                    case "setRange" -> {
                        // 期間専用ﾎﾞﾀﾝでは開始日から終了日まで連続して適用する。飛び飛びの日付は受け付けない。
                        LocalDate first=HolidayCalendarService.date(request.getParameter("date"));
                        LocalDate last=HolidayCalendarService.date(request.getParameter("endDate"));
                        json(response,FactoryCalendarService.saveRange(first,last,
                                Objects.toString(request.getParameter("mode"),""),
                                "1".equals(request.getParameter("dayStop")),
                                "1".equals(request.getParameter("nightStop")),
                                request.getParameter("custom"),request.getParameter("reason"),user));
                    }
                    case "set" -> {
                        LocalDate date=HolidayCalendarService.date(request.getParameter("date"));
                        String target=Objects.toString(request.getParameter("holiday"),"");
                        if(!Set.of("0","1").contains(target))throw new IllegalArgumentException("休日区分が不正です。");
                        json(response,service.set(date,target.equals("1"),request.getParameter("expected"),user));
                    }
                    case "bulk" -> {
                        YearMonth month=HolidayCalendarService.month(request.getParameter("month"));
                        json(response,service.bulk(month,request.getParameter("pattern"),user));
                    }
                    case "previewCsv" -> {
                        Part part=request.getPart("file");
                        if(part==null||part.getSize()==0)throw new IllegalArgumentException("CSVﾌｧｲﾙを選択してください。");
                        if(part.getSize()>HolidayCsvBatch.MAX_CSV_BYTES)
                            throw new IllegalArgumentException("CSVﾌｧｲﾙは2MB以内で指定してください。");
                        String filename=Objects.toString(part.getSubmittedFileName(),"");
                        if(!filename.toLowerCase(Locale.ROOT).endsWith(".csv"))
                            throw new IllegalArgumentException("CSV形式のﾌｧｲﾙを選択してください。");
                        byte[] csv;
                        try(var input=part.getInputStream()){
                            csv=input.readNBytes(HolidayCsvBatch.MAX_CSV_BYTES+1);
                        }
                        String charset=Objects.toString(request.getParameter("charset"),"UTF-8");
                        if(FactoryCalendarCsvService.detailed(csv,charset)){
                            var p=FactoryCalendarCsvService.preview(FactoryCalendarCsvService.parse(csv,charset));
                            request.getSession().setAttribute(CSV_PREVIEW_KEY,p);
                            json(response,Map.of("token",p.token(),"days",p.before().size(),"additions",p.changes().size(),
                                    "removals",0,"renames",0,"unchanged",p.unchanged(),"changes",p.display(),
                                    "message","時間帯を含む休日設定の差分を確認してください。","detailed",true));
                        }else{
                            HolidayCsvBatch.Preview p=preview(csv,charset);
                            request.getSession().setAttribute(CSV_PREVIEW_KEY,p);
                            json(response,Map.of("token",p.token(),"days",p.entries().size(),"additions",p.additions(),
                                    "removals",p.removals(),"renames",p.renames(),"unchanged",p.unchanged(),
                                    "changes",p.changes(),"message","旧形式の終日休日の差分を確認してください。"));
                        }
                    }
                    case "commitCsv" -> {
                        Object candidate=request.getSession().getAttribute(CSV_PREVIEW_KEY);
                        String token=Objects.toString(request.getParameter("token"),"");
                        if(candidate instanceof FactoryCalendarCsvService.Preview detailed){
                            if(!detailed.token().equals(token)||System.currentTimeMillis()>detailed.expiresAt())
                                throw new IllegalArgumentException("CSVﾌﾟﾚﾋﾞｭｰの有効期限が切れました。再確認してください。");
                            int changed=FactoryCalendarCsvService.commit(detailed,user);
                            request.getSession().removeAttribute(CSV_PREVIEW_KEY);
                            json(response,Map.of("message","時間帯CSVを取り込みました。変更"+changed+
                                    "日です。既存計画への適用は影響確認後に行ってください。","changed",changed));
                            break;
                        }
                        if(!(candidate instanceof HolidayCsvBatch.Preview p)
                                ||!p.token().equals(token)||System.currentTimeMillis()>p.expiresAt()){
                            request.getSession().removeAttribute(CSV_PREVIEW_KEY);
                            throw new IllegalArgumentException("CSVﾌﾟﾚﾋﾞｭｰの有効期限が切れました。もう一度選択してください。");
                        }
                        var result=service.importCsv(p.entries(),user);
                        request.getSession().removeAttribute(CSV_PREVIEW_KEY);
                        json(response,result);
                    }
                    default -> throw new IllegalArgumentException("休日操作が不正です。");
                }
            }catch(Exception ex){failed(response,ex);}
        }
    }
}
