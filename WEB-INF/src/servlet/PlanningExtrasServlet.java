package servlet;

import java.io.IOException;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.Gson;
import dao.RecordDAO;
import model.*;
import service.DailyReportSyncService;
import service.PlanningBaselineService;
import service.NonworkingPlanRecalculationService;
import util.*;

/**
 * ==================================================
 * ① 工程表の管理機能（固定・稼働日・停止・保存時点）
 * UIから直接SQL文字列を受け取らず、固定操作だけを提供する。
 * ==================================================
 */
@WebServlet("/PlanningExtras")
public final class PlanningExtrasServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final Gson gson = new Gson();
    private final RecordDAO dao = new RecordDAO();

    /** JSONの応答を一箇所にまとめ、画面側の文字化けを防ぐ。 */
    private void json(HttpServletResponse response, Object v) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        gson.toJson(v, response.getWriter());
    }

    /** 不正な入力は400、ｻｰﾊﾞｰ側の接続・処理失敗は503で区別する。 */
    private void error(HttpServletResponse response, Exception ex) throws IOException {
        response.setStatus(ex instanceof IllegalArgumentException ? 400 : 503);
        json(response, Map.of("error", ex instanceof IllegalArgumentException
                ? Objects.toString(ex.getMessage(), "入力が不正です。")
                : "設備・計画の追加設定を読み書きできません。DB移行と接続を確認してください。"));
        getServletContext().log("PlanningExtras failure", ex);
    }

    /** 設備停止・稼働ﾙｰﾙ・固定情報などは閲覧時にDBから再取得する。 */
    @Override protected void doGet(HttpServletRequest request,HttpServletResponse response)throws IOException {
        try(Connection c=Database.open()) {
            switch(Objects.toString(request.getParameter("action"),"overview")) {
                case "overview" -> {
                    Map<String,Object> data=new LinkedHashMap<>();
                    data.put("locks",DailyReportSyncService.rows(c,"SELECT l.plan_id,l.reason,l.locked_by,l.locked_at FROM plan_locks l JOIN production_plans p ON p.id=l.plan_id AND p.deleted=0 ORDER BY l.locked_at DESC LIMIT ?",10000));
                    data.put("downtimes",DailyReportSyncService.rows(c,"SELECT id,machine_code,start_at,end_at,reason FROM equipment_downtimes ORDER BY start_at DESC LIMIT ?",300));
                    data.put("hours",DailyReportSyncService.rows(c,"SELECT id,machine_code,weekday,start_time,end_time FROM machine_operating_hours WHERE enabled=1 ORDER BY machine_code,weekday,start_time LIMIT ?",500));
                    data.put("nonworking",DailyReportSyncService.rows(c,"SELECT id,scope_type,machine_code,plan_id,weekday_no,start_time,end_time,version FROM planning_nonworking_windows WHERE deleted=0 ORDER BY scope_type,machine_code,weekday_no,start_time LIMIT ?",2000));
                    data.put("machineMaps",DailyReportSyncService.rows(c,"SELECT source_system,source_machine_code,plan_machine_code FROM daily_report_machine_map WHERE source_system IN ('RESIN_DAILY','RUBBER_DAILY') ORDER BY source_system,source_machine_code LIMIT ?",500));
                    data.put("snapshots",DailyReportSyncService.rows(c,"SELECT id,title,snapshot_type,created_at,created_by FROM planning_snapshots ORDER BY id DESC LIMIT ?",50));
                    json(response,data);
                }
                // 確定基準の参照・比較は本番計画を一切変更しない。表示権限はﾛｸﾞｲﾝ済み利用者。
                case "baselines" -> json(response,new PlanningBaselineService().baselines(c));
                case "baselineCompare" -> json(response,new PlanningBaselineService().compare(c,
                        Inputs.id(request.getParameter("id"))));
                case "materials" -> json(response,materialRisks(c));
                case "downtimes" -> json(response,DailyReportSyncService.rows(c,
                        "SELECT id,machine_code,start_at,end_at,reason FROM equipment_downtimes ORDER BY start_at DESC LIMIT ?",500));
                case "nonworking" -> {
                    String plan=Objects.toString(request.getParameter("plan"),"");
                    Long id=plan.isBlank()?null:Inputs.id(plan);
                    List<Map<String,String>> list=new ArrayList<>();
                    try(var p=c.prepareStatement("SELECT id,scope_type,machine_code,plan_id,weekday_no,start_time,end_time,version " +
                            "FROM planning_nonworking_windows WHERE deleted=0 AND (scope_type='FACTORY' OR " +
                            "(scope_type='MACHINE' AND machine_code=?) OR (scope_type='PLAN' AND plan_id=?)) " +
                            "ORDER BY weekday_no,scope_type,start_time LIMIT 2000")) {
                        p.setString(1,Objects.toString(request.getParameter("machine"),""));
                        if(id==null)p.setNull(2,Types.BIGINT);else p.setLong(2,id);
                        try(var rs=p.executeQuery()){while(rs.next())list.add(RecordDAO.row(rs));}
                    }
                    json(response,list);
                }
                case "nonworkingImpacts" -> {
                    String scope=Objects.toString(request.getParameter("scope"),"");
                    if(!Set.of("FACTORY","MACHINE","PLAN").contains(scope))throw new IllegalArgumentException("設定範囲を選択してください。");
                    String sql="SELECT id,machine_code,display_name,start_date,start_time," +
                            "COALESCE(manual_end_date,calculated_end_date) AS end_date FROM production_plans " +
                            "WHERE deleted=0 AND start_date IS NOT NULL AND start_date<=? " +
                            "AND COALESCE(manual_end_date,calculated_end_date,start_date)>=?" +
                            ("MACHINE".equals(scope)?" AND machine_code=?":"PLAN".equals(scope)?" AND id=?":"") +
                            " ORDER BY start_date LIMIT 101";
                    List<Map<String,String>> affected=new ArrayList<>();
                    try(var p=c.prepareStatement(sql)) {
                        p.setDate(1,java.sql.Date.valueOf(LocalDate.now().plusDays(180)));
                        p.setDate(2,java.sql.Date.valueOf(LocalDate.now().minusDays(1)));
                        if("MACHINE".equals(scope))p.setString(3,machine(request.getParameter("machine")));
                        if("PLAN".equals(scope))p.setLong(3,Inputs.id(request.getParameter("plan")));
                        try(var rs=p.executeQuery()) {while(rs.next())affected.add(RecordDAO.row(rs));}
                    }
                    json(response,Map.of("count",affected.size(),"truncated",affected.size()>100,
                            "plans",affected.subList(0,Math.min(affected.size(),100))));
                }
                default -> throw new IllegalArgumentException("操作が不正です。");
            }
        } catch(Exception ex){error(response,ex);}
    }

    /** 素材消費見込みと最新在庫の比較。NULL単量は不明として可視化する。 */
    public static List<Map<String,Object>> materialRisks(Connection c)throws SQLException {
        String sql="SELECT p.id,p.display_name,p.required_quantity,im.material_code,im.unit_grams, " +
                "GREATEST(COALESCE(p.required_quantity,0)-COALESCE((SELECT SUM(a.good_qty) " +
                "FROM production_actual_links l JOIN production_actuals a ON a.id=l.actual_id AND a.source_system IN ('RESIN_DAILY','RUBBER_DAILY') " +
                "WHERE l.plan_id=p.id),0),0) AS remaining_quantity, " +
                "(SELECT ms.quantity_kg FROM material_stocks ms WHERE ms.material_code=im.material_code " +
                "AND ms.deleted=0 ORDER BY ms.observed_at DESC,ms.id DESC LIMIT 1) AS stock_kg " +
                "FROM production_plans p JOIN item_materials im ON im.item_id=p.item_id AND im.deleted=0 " +
                "WHERE p.deleted=0 AND COALESCE(p.work_type,'生産')='生産' AND COALESCE(p.status,'未着手')<>'完了' LIMIT 20000";
        Map<String,java.math.BigDecimal> demand=new LinkedHashMap<>(),stock=new HashMap<>();
        Set<String> unknown=new HashSet<>();
        try(var p=c.prepareStatement(sql);var rs=p.executeQuery()) {
            while(rs.next()) {
                String material=rs.getString("material_code");
                if(rs.getBigDecimal("unit_grams")==null||rs.getBigDecimal("required_quantity")==null){unknown.add(material);continue;}
                demand.merge(material,rs.getBigDecimal("unit_grams").multiply(rs.getBigDecimal("remaining_quantity"))
                        .divide(new java.math.BigDecimal(1000),6,java.math.RoundingMode.HALF_UP),java.math.BigDecimal::add);
                if(rs.getBigDecimal("stock_kg")!=null)stock.put(material,rs.getBigDecimal("stock_kg"));
            }
        }
        List<Map<String,Object>> results=new ArrayList<>();
        Set<String> keys=new LinkedHashSet<>(demand.keySet());keys.addAll(unknown);
        for(String material:keys) {
            java.math.BigDecimal required=demand.get(material),available=stock.get(material);
            Map<String,Object> item=new LinkedHashMap<>();
            item.put("material",material);item.put("requiredKg",required);item.put("stockKg",available);
            item.put("state",unknown.contains(material)?"要確認":available==null?"在庫未設定":required.compareTo(available)>0?"不足":"足りる");
            results.add(item);
        }
        return results;
    }

    private static String validText(String input,int max) {
        String value=Inputs.normalize(input);Inputs.safe(value);
        if(value.length()>max)throw new IllegalArgumentException("文字が長すぎます。");return value;
    }
    private static String machine(String value) {
        String code=validText(value,255);if(code.isBlank())throw new IllegalArgumentException("設備を指定してください。");return code;
    }
    private static void checkMachine(Connection c,String code)throws SQLException {
        try(var p=c.prepareStatement("SELECT id FROM machines WHERE code=? AND deleted=0")) {
            p.setString(1,code);try(var rs=p.executeQuery()) { if(!rs.next())throw new IllegalArgumentException("設備が登録されていません。"); }
        }
    }

    @Override protected void doPost(HttpServletRequest request,HttpServletResponse response)throws IOException {
        User u=EntityServlet.user(request);
        if(!u.edit()){response.sendError(403);return;}
        synchronized(request.getSession()) {
            try {
                String action=Objects.toString(request.getParameter("action"),"");
                if(Set.of("unlock","hoursAdd","hoursDelete","downtimeAdd","downtimeDelete","snapshotCreate","machineMapSet").contains(action)&&!u.admin()) {
                    response.sendError(403);return;
                }
                Object result=Database.transaction(c-> {
                    switch(action) {
                        case "nonworkingAdd", "nonworkingUpdate" -> {
                            String scope=Objects.toString(request.getParameter("scope"),"");
                            if(!Set.of("FACTORY","MACHINE","PLAN").contains(scope))throw new IllegalArgumentException("設定範囲を選択してください。");
                            if(!"PLAN".equals(scope)&&!u.admin())throw new IllegalArgumentException("工場・設備の標準設定は管理者のみ変更できます。");
                            String machineCode=null;Long planId=null;
                            if("MACHINE".equals(scope)){machineCode=machine(request.getParameter("machine"));checkMachine(c,machineCode);}
                            if("PLAN".equals(scope)){
                                planId=Inputs.id(request.getParameter("plan"));
                                dao.find(c,Entity.byRoute("Plans"),planId);
                            }
                            int weekday;
                            try{weekday=Integer.parseInt(Objects.toString(request.getParameter("weekday"),""));}
                            catch(NumberFormatException ex){throw new IllegalArgumentException("曜日を選択してください。");}
                            if(weekday<1||weekday>7)throw new IllegalArgumentException("曜日を選択してください。");
                            // 画面とAPIの両方から入力されるため、時刻未入力や不正形式を登録前に拒否する。
                            LocalTime start,end;
                            try {
                                start=LocalTime.parse(Objects.toString(request.getParameter("start"),""));
                                end=LocalTime.parse(Objects.toString(request.getParameter("end"),""));
                            } catch(java.time.format.DateTimeParseException ex) {
                                throw new IllegalArgumentException("非稼働の時刻はHH:mm形式で入力してください。");
                            }
                            if(start.equals(end))throw new IllegalArgumentException("非稼働の開始・終了時刻を変えてください。");
                            if("nonworkingUpdate".equals(action)) {
                                long id=Inputs.id(request.getParameter("id")),version=Inputs.id(request.getParameter("version"));
                                // 他の計画や工場・設備設定へ付け替えず、表示中の個別設定だけを更新する。
                                try(var p=c.prepareStatement("UPDATE planning_nonworking_windows SET weekday_no=?,start_time=?,end_time=?," +
                                        "version=version+1,updated_by=? WHERE id=? AND version=? AND deleted=0 AND scope_type='PLAN' AND plan_id=?")) {
                                    if(!"PLAN".equals(scope))throw new IllegalArgumentException("この計画の設定だけ編集できます。");
                                    p.setInt(1,weekday);p.setTime(2,Time.valueOf(start));p.setTime(3,Time.valueOf(end));
                                    p.setString(4,u.id());p.setLong(5,id);p.setLong(6,version);p.setLong(7,planId);
                                    if(p.executeUpdate()!=1)throw new IllegalArgumentException("設定が更新または解除されています。再読込してください。");
                                }
                                int updated=NonworkingPlanRecalculationService.recalculate(c,scope,machineCode,planId,u);
                                return Map.of("message","非稼働時間を変更し、計画 "+updated+"件の日時を再計算しました。","updatedPlans",updated);
                            }
                            try(var p=c.prepareStatement("INSERT INTO planning_nonworking_windows " +
                                    "(scope_type,machine_code,plan_id,weekday_no,start_time,end_time,updated_by) VALUES (?,?,?,?,?,?,?)")) {
                                p.setString(1,scope);p.setString(2,machineCode);
                                if(planId==null)p.setNull(3,Types.BIGINT);else p.setLong(3,planId);
                                p.setInt(4,weekday);p.setTime(5,Time.valueOf(start));p.setTime(6,Time.valueOf(end));p.setString(7,u.id());p.executeUpdate();
                            }
                            int updated=NonworkingPlanRecalculationService.recalculate(c,scope,machineCode,planId,u);
                            return Map.of("message","非稼働時間を登録し、計画 "+updated+"件の日時を再計算しました。","updatedPlans",updated);
                        }
                        case "nonworkingDelete" -> {
                            long id=Inputs.id(request.getParameter("id")),version=Inputs.id(request.getParameter("version"));
                            String scope,machineCode=null;Long planId=null;
                            try(var p=c.prepareStatement("SELECT scope_type,machine_code,plan_id FROM planning_nonworking_windows WHERE id=? AND version=? AND deleted=0 FOR UPDATE")){
                                p.setLong(1,id);p.setLong(2,version);
                                try(var rs=p.executeQuery()){if(!rs.next())throw new IllegalArgumentException("設定が更新されています。再読込してください。");scope=rs.getString(1);machineCode=rs.getString(2);long value=rs.getLong(3);if(!rs.wasNull())planId=value;}
                            }
                            if(!"PLAN".equals(scope)&&!u.admin())throw new IllegalArgumentException("工場・設備の標準設定は管理者のみ変更できます。");
                            try(var p=c.prepareStatement("UPDATE planning_nonworking_windows SET deleted=1,version=version+1,updated_by=? WHERE id=? AND version=?")){
                                p.setString(1,u.id());p.setLong(2,id);p.setLong(3,version);p.executeUpdate();
                            }
                            int updated=NonworkingPlanRecalculationService.recalculate(c,scope,machineCode,planId,u);
                            return Map.of("message","非稼働時間を解除し、計画 "+updated+"件の日時を再計算しました。","updatedPlans",updated);
                        }
                        case "lock", "unlock" -> {
                            long id=Inputs.id(request.getParameter("plan"));
                            long version=Inputs.id(request.getParameter("version"));
                            dao.find(c,Entity.byRoute("Plans"),id);
                            // 対象行をﾛｯｸしてからﾊﾞｰｼﾞｮﾝを再確認。別ｾｯｼｮﾝとの競合も検知する。
                            try(var p=c.prepareStatement("SELECT version FROM production_plans WHERE id=? AND deleted=0 FOR UPDATE")){
                                p.setLong(1,id);
                                try(var rs=p.executeQuery()){
                                    if(!rs.next())throw new IllegalArgumentException("対象計画が見つかりません。");
                                    if(rs.getLong(1)!=version)throw new IllegalArgumentException("計画が更新されました。再読込してください。");
                                }
                            }
                            if(action.equals("lock")) {
                                try(var p=c.prepareStatement("INSERT INTO plan_locks(plan_id,reason,locked_by) VALUES(?,?,?) " +
                                        "ON DUPLICATE KEY UPDATE reason=VALUES(reason),locked_by=VALUES(locked_by),locked_at=NOW()")) {
                                    p.setLong(1,id);p.setString(2,validText(request.getParameter("reason"),255));p.setString(3,u.id());p.executeUpdate();
                                }
                            } else {
                                try(var p=c.prepareStatement("DELETE FROM plan_locks WHERE plan_id=?")){p.setLong(1,id);p.executeUpdate();}
                            }
                            RecordDAO.audit(c,u,"production_plans",id,action.equals("lock")?"LOCK":"UNLOCK","{}");
                            return Map.of("message",action.equals("lock")?"計画を固定しました。":"固定を解除しました。");
                        }
                        case "hoursAdd" -> {
                            String m=machine(request.getParameter("machine"));checkMachine(c,m);
                            int day=Integer.parseInt(Objects.toString(request.getParameter("weekday"),"0"));
                            if(day<1||day>7)throw new IllegalArgumentException("曜日が不正です。");
                            LocalTime a=LocalTime.parse(request.getParameter("start")),b=LocalTime.parse(request.getParameter("end"));
                            if(a.equals(b))throw new IllegalArgumentException("稼働開始・終了時刻を変えてください。");
                            try(var p=c.prepareStatement("INSERT INTO machine_operating_hours(machine_code,weekday,start_time,end_time) VALUES(?,?,?,?)")) {
                                p.setString(1,m);p.setInt(2,day);p.setTime(3,Time.valueOf(a));p.setTime(4,Time.valueOf(b));p.executeUpdate();
                            }
                            // 設備の稼働枠を変更した同じ取引で、保存済み計画の日時も補正する。
                            int updated=NonworkingPlanRecalculationService.recalculate(c,"MACHINE",m,null,u);
                            return Map.of("message","設備稼働時間を登録し、計画 "+updated+"件の日時を再計算しました。","updatedPlans",updated);
                        }
                        case "hoursDelete", "downtimeDelete" -> {
                            long id=Inputs.id(request.getParameter("id"));
                            String table=action.equals("hoursDelete")?"machine_operating_hours":"equipment_downtimes";
                            String machineCode=null;
                            if(action.equals("hoursDelete")) {
                                try(var p=c.prepareStatement("SELECT machine_code FROM machine_operating_hours WHERE id=? FOR UPDATE")) {
                                    p.setLong(1,id);
                                    try(var rs=p.executeQuery()) {if(rs.next())machineCode=rs.getString(1);}
                                }
                                if(machineCode==null)throw new IllegalArgumentException("対象が見つかりません。");
                            }
                            try(var p=c.prepareStatement("DELETE FROM "+table+" WHERE id=?")){p.setLong(1,id);if(p.executeUpdate()!=1)throw new IllegalArgumentException("対象が見つかりません。");}
                            if(action.equals("hoursDelete")) {
                                int updated=NonworkingPlanRecalculationService.recalculate(c,"MACHINE",machineCode,null,u);
                                return Map.of("message","設備稼働時間を削除し、計画 "+updated+"件の日時を再計算しました。","updatedPlans",updated);
                            }
                            return Map.of("message","設定を削除しました。");
                        }
                        case "downtimeAdd" -> {
                            String m=machine(request.getParameter("machine"));checkMachine(c,m);
                            LocalDateTime a=LocalDateTime.parse(request.getParameter("start"));
                            LocalDateTime b=LocalDateTime.parse(request.getParameter("end"));
                            if(!b.isAfter(a)||ChronoUnit.DAYS.between(a,b)>365)throw new IllegalArgumentException("停止日時を確認してください。");
                            String reason=validText(request.getParameter("reason"),255);
                            if(reason.isBlank())throw new IllegalArgumentException("停止理由を入力してください。");
                            try(var p=c.prepareStatement("INSERT INTO equipment_downtimes(machine_code,start_at,end_at,reason,entered_by) VALUES(?,?,?,?,?)")) {
                                p.setString(1,m);p.setTimestamp(2,Timestamp.valueOf(a));p.setTimestamp(3,Timestamp.valueOf(b));
                                p.setString(4,reason);p.setString(5,u.id());p.executeUpdate();
                            }
                            return Map.of("message","設備停止を登録しました。既存計画の影響も確認してください。");
                        }
                        case "machineMapSet" -> {
                            String source=validText(request.getParameter("source"),80),old=validText(request.getParameter("rawMachine"),100);
                            String target=machine(request.getParameter("planMachine"));checkMachine(c,target);
                            if(source.isBlank()||old.isBlank())throw new IllegalArgumentException("日報名・元設備ｺｰﾄﾞを指定してください。");
                            if(!DailyReportSyncService.isSupportedSystem(source))
                                throw new IllegalArgumentException("設備ｺｰﾄﾞ対応は樹脂・ｺﾞﾑ成形日報のみ登録できます。");
                            try(var p=c.prepareStatement("INSERT INTO daily_report_machine_map(source_system,source_machine_code,plan_machine_code) VALUES(?,?,?) " +
                                    "ON DUPLICATE KEY UPDATE plan_machine_code=VALUES(plan_machine_code)")) {
                                p.setString(1,source);p.setString(2,old);p.setString(3,target);p.executeUpdate();
                            }return Map.of("message","日報設備ｺｰﾄﾞの対応表を保存しました。次回同期時に実績へ反映されます。");
                        }
                        case "snapshotCreate" -> {
                            String title=validText(request.getParameter("title"),120);
                            if(title.isBlank())throw new IllegalArgumentException("保存名を入力してください。");
                            String type=Objects.toString(request.getParameter("type"),"BASELINE");
                            if(!Set.of("BASELINE","SCENARIO").contains(type))throw new IllegalArgumentException("保存種別が不正です。");
                            var rows=dao.list(c,Entity.byRoute("Plans"),"",0,10001);
                            if(rows.size()>10000)throw new IllegalArgumentException("計画件数が上限を超えています。");
                            try(var p=c.prepareStatement("INSERT INTO planning_snapshots(title,snapshot_type,contents_json,created_by) VALUES(?,?,?,?)")) {
                                p.setString(1,title);p.setString(2,type);p.setString(3,gson.toJson(rows));p.setString(4,u.id());p.executeUpdate();
                            }return Map.of("message","計画全体の保存時点を作成しました（既存計画は変更されません）。");
                        }
                        default -> throw new IllegalArgumentException("操作が不正です。");
                    }
                });
                json(response,result);
            }catch(Exception ex){error(response,ex);}
        }
    }
}
