package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.util.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import dao.RecordDAO;
import model.Entity;
import util.*;

/** 現在画面に表示された計画IDをDBで再取得してCSV化し、指定したｻｰﾊﾞｰﾌｫﾙﾀﾞへ保存。 */
@WebServlet("/GanttCsv")
public final class GanttCsvServlet extends HttpServlet {
    private static final long serialVersionUID=1L;
    private static final List<String> FIELDS=List.of("id","machine_code","work_type","display_name", "status",
            "start_date","start_time","manual_end_date","manual_end_time","calculated_end_date",
            "calculated_end_time","manual_hours","due_date","remarks");
    private static final List<String> HEADERS=List.of("ID","設備","作業区分","品番・品名","状態",
            "開始日","開始時刻","手動終了日","手動終了時刻","計算終了日",
            "計算終了時刻","手動工数","納期","備考");
    @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
        if(EntityServlet.user(request)==null){response.sendError(403);return;}
        try {
            String selected=Objects.toString(request.getParameter("ids"),"");
            if(selected.length()>150_000)throw new IllegalArgumentException("表示対象件数が多すぎます。");
            LinkedHashSet<String> ids=new LinkedHashSet<>();
            if(!selected.isBlank())for(String id:selected.split(",")){
                ids.add(Long.toString(Inputs.id(id)));
                if(ids.size()>10_000)throw new IllegalArgumentException("CSV出力は1万件以内です。");
            }
            Map<String,Map<String,String>> source;
            try(Connection c=Database.open()){
                source=new RecordDAO().selected(c,Entity.byRoute("Plans"),ids);
            }
            CsvExportStore.deliver(response,"gantt_visible",out->{
                out.write(String.join(",",HEADERS.stream().map(Inputs::csv).toList())+"\r\n");
                for(String id:ids){
                    var row=source.get(id);
                    if(row!=null)out.write(String.join(",",FIELDS.stream().map(key->Inputs.csv(row.get(key))).toList())+"\r\n");
                }
            });
        }catch(Exception ex){
            getServletContext().log("Gantt CSV export failed",ex);
            response.setStatus(ex instanceof IllegalArgumentException?400:503);
            response.setContentType("application/json;charset=UTF-8");
            String message=ex instanceof IllegalArgumentException?ex.getMessage():
                    "CSV出力先に保存できませんでした。Tomcatのﾌｫﾙﾀﾞ権限とDB接続を確認してください。";
            new com.google.gson.Gson().toJson(Map.of("error",message),response.getWriter());
        }
    }
}
