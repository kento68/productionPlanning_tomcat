package servlet;

import java.io.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import dao.*;
import model.*;
import service.*;
import util.*;

/**
 * ｶﾞﾝﾄの登録・編集・ﾌﾟﾚﾋﾞｭｰ・確定を仲介するAPI。
 * 画面で入力した計算値や日時をそのまま信用せず、権限・CSRF・版管理をｻｰﾊﾞｰ側で検査する。
 * ﾄﾞﾗｯｸﾞや一括操作など操作の入口が違っても、同じ確定処理に集約する。
 */
@WebServlet("/Planning")
public class PlanningServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final Gson gson = new Gson();
    private final RecordDAO dao = new RecordDAO();
    private final PlanningService service = new PlanningService();
    private void json(HttpServletResponse response, Object v) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        gson.toJson(v, response.getWriter());
    }

    private User user(HttpServletRequest request) {
        return EntityServlet.user(request);
    }

    /** 非同期画面の表示用ﾃﾞｰﾀだけを返す。GETでは業務ﾃﾞｰﾀを更新しない。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            String action = Objects.toString(request.getParameter("action"), "catalog");
            switch (action) {
                case "catalog" -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("fields", Entity.byRoute("Plans").fields());
                    result.put("statuses", Inputs.STATUSES);
                    result.put("workTypes", Inputs.WORK_TYPES);
                    result.put("holidayModeAdmin", user(request).admin());
                    var machines = new FactoryMasterDAO().machines();
                    result.put("machines", machines);
                    try (Connection c = Database.open()) {
                        result.put("groups", PlanningGroupService.list(c));
                        result.put("viewSettings", PlanningViewSettings.load(c,machines));
                    }
                    result.put("edit", user(request).edit());
                    result.put("delete", user(request).delete());
                    result.put("admin", user(request).admin());
                    result.put("partsEnabled", MasterConfig.partsEnabled());
                    json(response, result);
                }
                // UIとServletの版ずれを、DBを更新せずに確認できる管理者専用API。
                case "resetStatus" -> {
                    if (!user(request).admin()) { response.sendError(403); return; }
                    ScheduleResetService.checkScope(user(request));
                    json(response, Map.of("protocol", "schedule-reset-v1", "factory", FactoryConfig.label()));
                }
                case "items" -> {
                    String q = Inputs.normalize(request.getParameter("q"));
                    Inputs.safe(q);
                    if (q.length() > 100)
                        throw new IllegalArgumentException("検索は100文字以内です。");
                    int offset=0;
                    if (request.getParameter("offset") != null) {
                        try { offset=Integer.parseInt(request.getParameter("offset")); }
                        catch (NumberFormatException ex) { throw new IllegalArgumentException("ﾍﾟｰｼﾞ番号が正しくありません。"); }
                        if (offset<0 || offset>10000 || offset%100!=0) throw new IllegalArgumentException("ﾍﾟｰｼﾞ番号が正しくありません。");
                    }
                    json(response, new FactoryMasterDAO().list(FactoryMaster.of("Items"), q, offset, 100, false));
                }
                case "item" -> json(response, new FactoryMasterDAO().find(FactoryMaster.of("Items"), Inputs.id(request.getParameter("id"))));
                case "lrPair" -> {
                    long itemId=Inputs.id(request.getParameter("id"));
                    // 品目の工場・区分を先に照合し、他工場の組合せ情報を参照させない。
                    new FactoryMasterDAO().find(FactoryMaster.of("Items"),itemId);
                    try(Connection c=Database.open()) {
                        Map<String,String> pair=ItemPairService.byItem(c,itemId);
                        if(pair==null){json(response,Map.of());break;}
                        long other=Inputs.id(itemId==Inputs.id(pair.get("left_item_id"))?
                                pair.get("right_item_id"):pair.get("left_item_id"));
                        Map<String,String> item=new FactoryMasterDAO().find(FactoryMaster.of("Items"),other);
                        Map<String,Object> result=new LinkedHashMap<>(pair);
                        result.put("other",item);
                        json(response,result);
                    }
                }
                case "lrSet" -> {
                    long planId=Inputs.id(request.getParameter("id"));
                    try(Connection c=Database.open()) {
                        Map<String,String> plan=dao.find(c,Entity.byRoute("Plans"),planId);
                        String setId=Objects.toString(plan.get("lr_set_id"),"");
                        if(setId.isBlank()){json(response,Map.of());break;}
                        List<Map<String,String>> sides=new ArrayList<>();
                        try(var p=c.prepareStatement("SELECT s.side,s.plan_id,s.item_id,s.order_no,s.required_quantity," +
                                "s.cavities,s.due_date,t.mode,t.group_id FROM plan_lr_sides s " +
                                "JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 WHERE s.set_id=? ORDER BY s.side")) {
                            p.setLong(1,Inputs.id(setId));
                            try(var rs=p.executeQuery()){while(rs.next())sides.add(RecordDAO.row(rs));}
                        }
                        Map<String,Object> result=new LinkedHashMap<>();
                        result.put("setId",setId);result.put("sides",sides);
                        for(Map<String,String> side:sides)if(!Long.toString(planId).equals(side.get("plan_id"))) {
                            result.put("otherPlan",dao.find(c,Entity.byRoute("Plans"),Inputs.id(side.get("plan_id"))));
                            break;
                        }
                        json(response,result);
                    }
                }
                case "detail" ->
                    json(response, dao.find(Entity.byRoute("Plans"), Inputs.id(request.getParameter("id"))));
                case "groupMembers" -> {
                    try (Connection c = Database.open()) {
                        json(response, PlanningGroupService.members(c, Inputs.id(request.getParameter("id"))));
                    }
                }
                case "groups" -> {
                    try (Connection c = Database.open()) { json(response, PlanningGroupService.list(c)); }
                }
                case "dailyOverrides" -> {
                    long id=Inputs.id(request.getParameter("id"));
                    try(Connection c=Database.open()) {
                        dao.find(c,Entity.byRoute("Plans"),id);
                        List<Map<String,String>> values=new ArrayList<>();
                        try(var p=c.prepareStatement("SELECT work_date,work_minutes FROM planning_daily_overrides WHERE plan_id=? ORDER BY work_date")) {
                            p.setLong(1,id);
                            try(var rs=p.executeQuery()) {while(rs.next())values.add(RecordDAO.row(rs));}
                        }
                        json(response,values);
                    }
                }
                case "board" -> {
                    var plans = dao.list(Entity.byRoute("Plans"), "", 0, 10001);
                    if (plans.size() > 10000)
                        throw new IllegalArgumentException("計画が1万件を超えています。一覧の検索をご利用ください。");
                    Set<LocalDate> activeHolidays;
                    Map<String,Map<String,String>> lrLabels;
                    List<Map<String,String>> groups;
                    Map<String,List<String>> planWarnings;
                    Map<String,String> workerNames = new HashMap<>();
                    try (Connection c = Database.open()) {
                        activeHolidays = PlanningService.holidayDates(c,plans);
                        planWarnings = PlanningService.warnings(c,plans,
                                LocalDate.now(ZoneId.of("Asia/Tokyo")),activeHolidays);
                        lrLabels = LrPlanningService.displayLabels(c,plans);
                        groups = PlanningGroupService.list(c);
                        // 現在の工場DBの作業者割当だけを検索用に取得する。表示以外の判定には使わない。
                        try (var ps=c.prepareStatement("SELECT e.plan_id,GROUP_CONCAT(DISTINCT e.label SEPARATOR ' ') AS names " +
                                "FROM daily_board_entries e JOIN production_plans p ON p.id=e.plan_id AND p.deleted=0 " +
                                "WHERE e.category='WORKER' GROUP BY e.plan_id LIMIT 10001"); var rs=ps.executeQuery()) {
                            while (rs.next()) workerNames.put(rs.getString("plan_id"),rs.getString("names"));
                        }
                    }
                    json(response, Map.of("plans", plans, "warnings", planWarnings,
                            "lrLabels",lrLabels,"groups",groups,"workerNames",workerNames));
                }
                case "calendarSnap" -> {
                    String machine = Inputs.normalize(request.getParameter("machine"));
                    Inputs.safe(machine);
                    if (machine.isBlank() || machine.length()>255)
                        throw new IllegalArgumentException("設備ｺｰﾄﾞが不正です。");
                    LocalDateTime desired = LocalDateTime.parse(request.getParameter("desired"));
                    var duration = Inputs.decimal(request.getParameter("hours"),6,"0.000001","87600");
                    long minutes=duration.multiply(new java.math.BigDecimal("60"))
                            .setScale(0,java.math.RoundingMode.CEILING).longValueExact();
                    String exclude=request.getParameter("exclude");
                    Long excluded=exclude==null||exclude.isBlank()?null:Inputs.id(exclude);
                    if (!"STOP".equals(request.getParameter("mode")) && !"CONTINUOUS".equals(request.getParameter("mode")))
                        throw new IllegalArgumentException("休日稼働区分が不正です。");
                    boolean continuous="CONTINUOUS".equals(request.getParameter("mode"));
                    if (continuous && !user(request).admin()) throw new IllegalArgumentException("連続運転は管理者のみ設定できます。");
                    try(Connection c=Database.open()) {
                        json(response,HolidayPlanService.snap(c,machine,desired,minutes,excluded,continuous));
                    }
                }
                case "holidayImpacts" -> {
                    LocalDate changed = LocalDate.parse(Objects.requireNonNull(request.getParameter("date"), "変更日が必要です。"));
                    try (Connection c = Database.open()) { json(response, HolidayPlanService.impacts(c, changed)); }
                }
                case "history" -> {
                    long id = Inputs.id(request.getParameter("id"));
                    try (Connection c = Database.open()) {
                        json(response, new AuditDAO().planHistory(c, id));
                    }
                }
                case "shared" -> json(response, new SharedMasterDAO().search(request.getParameter("q")));
                case "users" -> {
                    if (!user(request).admin()) {
                        response.sendError(403);
                        return;
                    }
                    // 管理者APIでも作業者候補は現在の工場だけに限定し、別工場の割付を防ぐ。
                    json(response, new UserDAO().candidatesForFactory(FactoryConfig.code()));
                }
                default -> throw new IllegalArgumentException("操作が不正です。");
            }
        } catch (Exception ex) {
            failure(response, ex);
        }
    }

    /** 計算・差分ﾌﾟﾚﾋﾞｭｰ・確定・取消を処理する。CSRF確認は共通Filterで行う。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!user(request).edit()) {
            response.sendError(403);
            return;
        }
        // 同一ｾｯｼｮﾝからの二重確定・取消を直列化する。DBの版管理は別ｾｯｼｮﾝにも適用する。
        synchronized (request.getSession()) {
            try {
                String action = Objects.toString(request.getParameter("action"), "");
                if (action.equals("viewSortSave") || action.equals("machineOrderSave") || action.equals("machineOrderReset")) {
                    if (!user(request).admin()) { response.sendError(403); return; }
                    var machines=new FactoryMasterDAO().machines();
                    List<String> ids=List.of();
                    if(action.equals("machineOrderSave")) {
                        String raw=Objects.toString(request.getParameter("machineIds"),"");
                        if(raw.length()>20000)throw new IllegalArgumentException("設備順の指定が長すぎます。");
                        ids=gson.fromJson(raw,new TypeToken<List<String>>(){}.getType());
                    }
                    final List<String> orderedIds=ids;
                    Database.transaction(c -> {
                        if(action.equals("viewSortSave"))PlanningViewSettings.saveSort(c,
                                request.getParameter("primary"),request.getParameter("direction"),
                                request.getParameter("second"),request.getParameter("secondDirection"),user(request));
                        else if(action.equals("machineOrderSave"))PlanningViewSettings.saveMachines(c,orderedIds,machines,user(request));
                        else PlanningViewSettings.resetMachines(c,user(request));
                        return null;
                    });
                    try(Connection c=Database.open()){json(response,PlanningViewSettings.load(c,machines));}
                    return;
                }
                if (action.equals("groupUpdate")) {
                    // 案件の共有納期を所属計画へ反映し、計画の作業日時は変更しない。
                    var result = Database.transaction(c -> PlanningGroupService.update(c,
                            Inputs.id(request.getParameter("id")), Inputs.id(request.getParameter("version")),
                            request.getParameter("name"), request.getParameter("due"),
                            request.getParameter("remarks"), request.getParameter("leftColor"),
                            request.getParameter("barColor"), user(request)));
                    json(response,result);
                    return;
                }
                if (action.equals("groupCreateSelection")) {
                    String data = Objects.toString(request.getParameter("selection"), "");
                    if (data.length()>15000) throw new IllegalArgumentException("選択件数が多すぎます。");
                    List<Map<String,String>> selection = gson.fromJson(data,
                            new TypeToken<List<Map<String,String>>>() {}.getType());
                    long groupId = Database.transaction(c -> PlanningGroupService.createForPlans(c,
                            request.getParameter("name"), request.getParameter("due"), selection, user(request)));
                    json(response, Map.of("id",groupId));
                    return;
                }
                if (action.equals("remarksSave")) {
                    // 備考だけを変更する。日時・手配番号・実績には触れず、版番号で同時編集を検出する。
                    long planId = Inputs.id(request.getParameter("id"));
                    long expectedVersion = Inputs.id(request.getParameter("version"));
                    String remarks = Inputs.normalize(request.getParameter("remarks"));
                    Inputs.safe(remarks);
                    if (remarks.length() > 255)
                        throw new IllegalArgumentException("備考は255文字以内で入力してください。");
                    Database.transaction(c -> {
                        Map<String,String> before = dao.find(c, Entity.byRoute("Plans"), planId);
                        if (!Long.toString(expectedVersion).equals(before.get("version")))
                            throw new IllegalArgumentException("他の担当者が更新しました。画面を再読込してから備考を編集してください。");
                        try (var ps = c.prepareStatement("UPDATE production_plans SET remarks=?,version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")) {
                            ps.setString(1, remarks.isEmpty() ? null : remarks);
                            ps.setString(2, user(request).id());
                            ps.setLong(3, planId);
                            ps.setLong(4, expectedVersion);
                            if (ps.executeUpdate() != 1)
                                throw new IllegalArgumentException("他の担当者が更新しました。画面を再読込してください。");
                        }
                        new AuditDAO().insert(c, user(request), "production_plans", planId,
                                "remarks", gson.toJson(Map.of("before", Objects.toString(before.get("remarks"), ""), "after", remarks)));
                        return null;
                    });
                    json(response, Map.of("id", planId, "remarks", remarks));
                    return;
                }
                if (action.equals("inlineSave")) {
                    // Excel形式表示の1項目だけを即時保存する。日時・工数は再計算せず、版番号で競合を防ぐ。
                    long planId=Inputs.id(request.getParameter("id"));
                    long version=Inputs.id(request.getParameter("version"));
                    String field=Inputs.normalize(request.getParameter("field"));
                    if(!Set.of("remarks","due_date","order_no","status").contains(field))
                        throw new IllegalArgumentException("編集項目が正しくありません。");
                    String value=Inputs.normalize(request.getParameter("value"));
                    Inputs.safe(value);
                    if("remarks".equals(field) && value.length()>255)
                        throw new IllegalArgumentException("備考は255文字以内で入力してください。");
                    if("order_no".equals(field) && !value.isEmpty() &&
                            (value.length()>100 || !value.matches("[A-Za-z0-9_.-]+")))
                        throw new IllegalArgumentException("手配No.は半角英数字と . _ - で入力してください。");
                    if("status".equals(field) && !Inputs.STATUSES.contains(value))
                        throw new IllegalArgumentException("状態を選択してください。");
                    if("due_date".equals(field) && !value.isEmpty()) {
                        try { LocalDate.parse(value); }
                        catch(Exception ex) { throw new IllegalArgumentException("納期を確認してください。"); }
                    }
                    Database.transaction(c -> {
                        Map<String,String> before=dao.find(c,Entity.byRoute("Plans"),planId);
                        if(!Long.toString(version).equals(before.get("version")))
                            throw new IllegalArgumentException("他の担当者が更新しました。再読込してください。");
                        String old=Objects.toString(before.get(field),"");
                        long setId=before.get("lr_set_id")==null||before.get("lr_set_id").isBlank()?0:Inputs.id(before.get("lr_set_id"));
                        String side=Inputs.normalize(request.getParameter("side"));
                        boolean secondaryOrder=false;
                        if(setId>0 && Set.of("due_date","order_no").contains(field)) {
                            if(!Set.of("L","R").contains(side))
                                throw new IllegalArgumentException("L/Rの側を選択してください。");
                            try(var check=c.prepareStatement("SELECT t.mode,s.item_id,s.order_no,s.due_date FROM plan_lr_sides s JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 WHERE s.set_id=? AND s.side=? AND s.plan_id=? FOR UPDATE")) {
                                check.setLong(1,setId);check.setString(2,side);check.setLong(3,planId);
                                try(var rs=check.executeQuery()) {
                                    if(!rs.next())throw new IllegalArgumentException("L/R側情報が更新されています。再読込してください。");
                                    old=Objects.toString(rs.getString(field),"");
                                    secondaryOrder="order_no".equals(field)&&"SAME_MACHINE".equals(rs.getString("mode"))&&
                                            !Objects.equals(rs.getString("item_id"),before.get("factory_part_id"));
                                    if("order_no".equals(field)) {
                                        String opposite="L".equals(side)?"R":"L";
                                        try(var other=c.prepareStatement("SELECT order_no FROM plan_lr_sides WHERE set_id=? AND side=?")) {
                                            other.setLong(1,setId);other.setString(2,opposite);
                                            try(var os=other.executeQuery()) {if(os.next()&&!value.isEmpty()&&value.equals(os.getString(1)))
                                                throw new IllegalArgumentException("L側とR側の手配No.は別々に入力してください。");}
                                        }
                                    }
                                }
                            }
                        }
                        if(old.equals(value))return null;
                        if(setId>0 && Set.of("due_date","order_no").contains(field)) {
                            try(var update=c.prepareStatement("UPDATE plan_lr_sides SET "+field+"=? WHERE set_id=? AND side=? AND plan_id=?")) {
                                if(value.isEmpty())update.setNull(1,"due_date".equals(field)?java.sql.Types.DATE:java.sql.Types.VARCHAR);
                                else if("due_date".equals(field))update.setDate(1,java.sql.Date.valueOf(value));
                                else update.setString(1,value);
                                update.setLong(2,setId);update.setString(3,side);update.setLong(4,planId);
                                if(update.executeUpdate()!=1)throw new IllegalArgumentException("L/R側情報が更新されています。再読込してください。");
                            }
                        }
                        // 同一設備の納期は左右で共有する。案件所属なら案件全体へ同じ納期を適用する。
                        if("due_date".equals(field) && before.get("group_id")!=null) {
                            long groupId=Inputs.id(before.get("group_id"));
                            try(var update=c.prepareStatement("UPDATE planning_groups SET due_date=?,version=version+1,updated_by=? WHERE id=? AND deleted=0")) {
                                if(value.isEmpty())update.setNull(1,java.sql.Types.DATE);else update.setDate(1,java.sql.Date.valueOf(value));
                                update.setString(2,user(request).id());update.setLong(3,groupId);update.executeUpdate();
                            }
                            try(var update=c.prepareStatement("UPDATE production_plans SET due_date=?,version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE group_id=? AND deleted=0")) {
                                if(value.isEmpty())update.setNull(1,java.sql.Types.DATE);else update.setDate(1,java.sql.Date.valueOf(value));
                                update.setString(2,user(request).id());update.setLong(3,groupId);update.executeUpdate();
                            }
                            try(var update=c.prepareStatement("UPDATE plan_lr_sides s JOIN production_plans p ON p.id=s.plan_id SET s.due_date=? WHERE p.group_id=? AND p.deleted=0")) {
                                if(value.isEmpty())update.setNull(1,java.sql.Types.DATE);else update.setDate(1,java.sql.Date.valueOf(value));
                                update.setLong(2,groupId);update.executeUpdate();
                            }
                        } else if(secondaryOrder) {
                            // 同一設備の相手側手配No.は側別表が正本。主側の手配No.を上書きしない。
                            try(var update=c.prepareStatement("UPDATE production_plans SET version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")) {
                                update.setString(1,user(request).id());update.setLong(2,planId);update.setLong(3,version);
                                if(update.executeUpdate()!=1)throw new IllegalArgumentException("他の担当者が更新しました。再読込してください。");
                            }
                        } else {
                            try(var update=c.prepareStatement("UPDATE production_plans SET "+field+"=?,version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")) {
                                if(value.isEmpty())update.setNull(1,"due_date".equals(field)?java.sql.Types.DATE:java.sql.Types.VARCHAR);
                                else if("due_date".equals(field))update.setDate(1,java.sql.Date.valueOf(value));
                                else update.setString(1,value);
                                update.setString(2,user(request).id());update.setLong(3,planId);update.setLong(4,version);
                                if(update.executeUpdate()!=1)throw new IllegalArgumentException("他の担当者が更新しました。再読込してください。");
                            }
                            if(setId>0 && "due_date".equals(field)) {
                                try(var mode=c.prepareStatement("SELECT mode FROM plan_lr_sets WHERE id=? AND deleted=0")) {
                                    mode.setLong(1,setId);try(var rs=mode.executeQuery()) {if(rs.next()&&"SAME_MACHINE".equals(rs.getString(1))) {
                                        try(var update=c.prepareStatement("UPDATE plan_lr_sides SET due_date=? WHERE set_id=?")) {
                                            if(value.isEmpty())update.setNull(1,java.sql.Types.DATE);else update.setDate(1,java.sql.Date.valueOf(value));
                                            update.setLong(2,setId);update.executeUpdate();
                                        }
                                    }}
                                }
                            }
                        }
                        if("order_no".equals(field))
                            DailyReportSyncService.relinkOrders(c,List.of(old,value));
                        new AuditDAO().insert(c,user(request),"production_plans",planId,"inline_"+field,
                                gson.toJson(Map.of("before",old,"after",value)));
                        return null;
                    });
                    json(response,Map.of("id",planId,"field",field,"value",value));
                    return;
                }
                if (action.equals("colorSave")) {
                    long planId=Inputs.id(request.getParameter("id"));
                    long version=Inputs.id(request.getParameter("version"));
                    String left=PlanningGroupService.color(request.getParameter("leftColor"));
                    String bar=PlanningGroupService.color(request.getParameter("barColor"));
                    Database.transaction(c -> {
                        Map<String,String> before=dao.find(c,Entity.byRoute("Plans"),planId);
                        if(!Long.toString(version).equals(before.get("version")))
                            throw new IllegalArgumentException("計画が更新されています。再読込してください。");
                        try (var ps=c.prepareStatement("UPDATE production_plans SET left_color=?,bar_color=?,version=version+1,"+
                                "updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND version=? AND deleted=0")) {
                            ps.setString(1,left);ps.setString(2,bar);ps.setString(3,user(request).id());
                            ps.setLong(4,planId);ps.setLong(5,version);
                            if(ps.executeUpdate()!=1)throw new IllegalArgumentException("計画が更新されています。再読込してください。");
                        }
                        new AuditDAO().insert(c,user(request),"production_plans",planId,"colors",
                                gson.toJson(Map.of("oldLeft",Objects.toString(before.get("left_color"),""),
                                    "oldBar",Objects.toString(before.get("bar_color"),""),
                                    "newLeft",Objects.toString(left,""),"newBar",Objects.toString(bar,""))));
                        return null;
                    });
                    json(response,Map.of("id",planId));return;
                }
                if (action.equals("export")) {
                    if (!user(request).admin()) {
                        response.sendError(403);
                        return;
                    }
                    String selection = Objects.toString(request.getParameter("ids"), "");
                    if (selection.length() > 100000)
                        throw new IllegalArgumentException("出力件数が多すぎます。");
                    Set<String> ids = new LinkedHashSet<>();
                    if (!selection.isBlank())
                        for (String id : selection.split(","))
                            ids.add(Long.toString(Inputs.id(id)));
                    if (ids.size() > 10000)
                        throw new IllegalArgumentException("CSV出力は1万件以内です。");
                    var fields = Entity.byRoute("Plans").fields();
                    Map<String, Map<String, String>> indexed;
                    try (Connection c = Database.open()) {
                        indexed = dao.selected(c, Entity.byRoute("Plans"), ids);
                    }
                    CsvExportStore.deliver(response,"production-plans",out -> {
                        out.write(String.join(",",fields.stream().map(f -> Inputs.csv(f.label())).toList())+"\r\n");
                        for(String id:ids){
                            var row=indexed.get(id);
                            if(row!=null)out.write(String.join(",",fields.stream().map(f -> Inputs.csv(row.get(f.name()))).toList())+"\r\n");
                        }
                    });
                    return;
                }
                if (action.equals("link")) {
                    json(response, Map.of("id", new SharedMasterService().link(request.getParameter("external_id"),
                            request.getParameter("machine"), request.getParameter("cycle"), user(request))));
                    return;
                }
                // 全件初期化は通常の削除・確定APIから分離し、管理者＋専用ﾊﾟｽﾜｰﾄﾞを必須とする。
                if (action.equals("resetPreview") || action.equals("resetCommit")) {
                    if (!user(request).admin()) { response.sendError(403); return; }
                    HttpSession session = request.getSession();
                    if (action.equals("resetPreview")) {
                        session.removeAttribute("scheduleResetPreview");
                        var reset = ScheduleResetService.preview(user(request));
                        session.setAttribute("scheduleResetPreview", reset);
                        json(response, Map.of("token", reset.token(), "factory", FactoryConfig.label(),
                                "count", reset.targets().size(),
                                "fixed", reset.targets().stream().filter(ScheduleResetService.Target::fixed).count(),
                                "linked", reset.targets().stream().filter(ScheduleResetService.Target::linked).count()));
                        return;
                    }
                    long now = System.currentTimeMillis();
                    Object blocked = session.getAttribute("scheduleResetBlockedUntil");
                    if (blocked instanceof Long until && until > now)
                        throw new IllegalArgumentException("ﾊﾟｽﾜｰﾄﾞの入力回数を超えました。1分後に再試行してください。");
                    if (!ScheduleResetService.passwordMatches(request.getParameter("resetPassword"))) {
                        Object count = session.getAttribute("scheduleResetFailures");
                        int failures = (count instanceof Integer n ? n : 0) + 1;
                        if (failures >= 5) {
                            session.setAttribute("scheduleResetBlockedUntil", now + 60000L);
                            session.removeAttribute("scheduleResetFailures");
                        } else session.setAttribute("scheduleResetFailures", failures);
                        throw new IllegalArgumentException("初期化ﾊﾟｽﾜｰﾄﾞが正しくありません。");
                    }
                    var reset = (ScheduleResetService.Preview) session.getAttribute("scheduleResetPreview");
                    int count = ScheduleResetService.commit(reset, request.getParameter("token"), request.getParameter("resetPassword"), user(request));
                    session.removeAttribute("scheduleResetPreview");
                    session.removeAttribute("scheduleResetFailures");
                    session.removeAttribute("scheduleResetBlockedUntil");
                    session.removeAttribute("planningProposal");
                    session.removeAttribute("planningUndo");
                    json(response, Map.of("count", count, "message", count + "件のｽｹｼﾞｭｰﾙを初期化しました。"));
                    return;
                }
                if (action.equals("undo")) {
                    service.undo((PlanningEdit.Undo) request.getSession().getAttribute("planningUndo"), user(request));
                    request.getSession().removeAttribute("planningUndo");
                    json(response, Map.of("message", "直前の変更を取り消しました。"));
                    return;
                }
                if (action.equals("commit")) {
                    var proposal = (PlanningEdit.Proposal) request.getSession().getAttribute("planningProposal");
                    if (proposal == null || !proposal.token().equals(request.getParameter("token")))
                        throw new IllegalArgumentException("ﾌﾟﾚﾋﾞｭｰが更新されています。再確認してください。");
                    String confirmedOverlaps = (String) request.getSession().getAttribute("planningOverlapSignature");
                    if (confirmedOverlaps == null)
                        throw new IllegalArgumentException("設備重複の確認がありません。変更内容を再確認してください。");
                    var saved = service.commit(proposal, user(request), confirmedOverlaps);
                    request.getSession().removeAttribute("planningProposal");
                    request.getSession().removeAttribute("planningOverlapSignature");
                    request.getSession().setAttribute("planningUndo", saved.undo());
                    json(response, Map.of("message", "保存しました。", "rows", saved.rows()));
                    return;
                }
                PlanningEdit.Proposal proposal;
                if (action.equals("holidayRecalculate")) {
                    try (Connection c = Database.open()) {
                        proposal = HolidayPlanService.recalculate(c, Inputs.id(request.getParameter("id")),
                                Inputs.id(request.getParameter("version")));
                    }
                } else if (action.equals("dayOverride")) {
                    proposal = service.dayOverride(request.getParameter("id"),request.getParameter("version"),
                            request.getParameter("date"),request.getParameter("minutes"));
                } else if (action.equals("relocateLinked")) {
                    // 同一設備の密着した後続予定だけを、ｶﾞﾝﾄで移動した分連動させる。
                    proposal = service.relocateLinked(request.getParameter("id"),
                            request.getParameter("version"), request.getParameter("startAt"),
                            !"false".equals(request.getParameter("preserveGap")));
                } else if (action.equals("repairFollowers")) {
                    // 休日変更後も選択計画だけで止めず、同一設備の後続まで差分案に含める。
                    proposal = service.repairFollowers(request.getParameter("anchor"),request.getParameter("version"));
                } else if (action.equals("autoSetup")) {
                    try(Connection c=Database.open()) {
                        proposal=new AdvancedPlanningService().autoSetup(c,Inputs.id(request.getParameter("id")),Inputs.id(request.getParameter("version")));
                    }
                } else if (action.equals("split")) {
                    try (Connection c = Database.open()) {
                        proposal = new AdvancedPlanningService().split(c, Inputs.id(request.getParameter("id")),
                                Inputs.id(request.getParameter("version")), LocalDateTime.parse(request.getParameter("at")));
                    }
                } else if (action.equals("dueBackwards")) {
                    try (Connection c = Database.open()) {
                        proposal = new AdvancedPlanningService().dueBackwards(c, Inputs.id(request.getParameter("id")),
                                Inputs.id(request.getParameter("version")));
                    }
                } else if (action.equals("scenarioPreview")) {
                    // 別案は本番計画を直接上書きしない。従来のﾌﾟﾚﾋﾞｭｰ→ﾄｰｸﾝ付確定を通す。
                    try (Connection c = Database.open()) {
                        proposal = new PlanningDecisionService().scenarioPreview(c, Inputs.id(request.getParameter("id")));
                    }
                } else if (action.equals("sequencePreview")) {
                    // 段取り順の案もﾛｯｸ・重複・設備停止を通常保存と同じ基準で検査する。
                    try (Connection c = Database.open()) {
                        proposal = new PlanningDecisionService().sequencePreview(c,
                                PlanningDecisionService.safe(request.getParameter("machine"), 255));
                    }
                } else if (action.equals("snapshotRestore")) {
                    if (!user(request).admin()) { response.sendError(403); return; }
                    try (Connection c = Database.open()) {
                        proposal = new AdvancedPlanningService().restorePreview(c, Inputs.id(request.getParameter("id")));
                    }
                } else if (action.equals("packFollowers")) {
                    proposal = service.packFollowers(request.getParameter("anchor"), request.getParameter("version"));
                } else if (action.equals("groupMove")) {
                    // 表示範囲外の所属工程も含める。着手済み・固定済みは通常の確定検査より前に止める。
                    List<Map<String,String>> members;
                    try (Connection c = Database.open()) {
                        members = PlanningGroupService.members(c, Inputs.id(request.getParameter("id")));
                    }
                    if (members.isEmpty()) throw new IllegalArgumentException("移動する計画がありません。");
                    for (var member : members)
                        if (AdvancedPlanningService.isProtected(member))
                            throw new IllegalArgumentException("着手済み・停止中・完了済みの工程を含むため、ｸﾞﾙｰﾌﾟ全体を移動できません。");
                    proposal = service.proposal(members,"shift",request.getParameter("hours"));
                } else if (action.equals("reorder")) {
                    proposal = service.reorder(request.getParameter("moving"), request.getParameter("target"),
                            request.getParameter("movingVersion"), request.getParameter("targetVersion"),
                            request.getParameter("position"),"true".equals(request.getParameter("adjustSchedule")),
                            "true".equals(request.getParameter("groupMove")));
                } else if (action.equals("batch")) {
                    String data = Objects.toString(request.getParameter("selection"), "");
                    if (data.length() > 15000)
                        throw new IllegalArgumentException("選択件数が多すぎます。");
                    List<Map<String, String>> selection = gson.fromJson(data,
                            new TypeToken<List<Map<String, String>>>() {
                            }.getType());
                    if ("delete".equals(request.getParameter("operation")) && !user(request).delete()) {
                        response.sendError(403);
                        return;
                    }
                    proposal = service.proposal(selection, request.getParameter("operation"),
                            request.getParameter("argument"));
                } else if (action.equals("lrSave")) {
                    // 通常ﾌｫｰﾑの選択品番を主側とし、相手品番を同一取引の変更案へ変換する。
                    Map<String,String> raw=new LinkedHashMap<>();
                    for(var field:Entity.byRoute("Plans").fields())raw.put(field.name(),request.getParameter(field.name()));
                    raw.put("id",request.getParameter("id"));
                    raw.put("version",request.getParameter("version"));
                    raw.put("groupMode",request.getParameter("groupMode"));
                    raw.put("newGroupName",request.getParameter("newGroupName"));
                    raw.put("lrPrimarySide",request.getParameter("lrPrimarySide"));
                    raw.put("lrSameDue",request.getParameter("lrSameDue"));
                    try(Connection c=Database.open()) {
                        proposal=LrPlanningService.propose(c,raw,request.getParameter("lrOtherItem"),
                                request.getParameter("lrOtherQuantity"),request.getParameter("lrOtherOrderQuantity"),
                                request.getParameter("lrOtherOrder"),
                                request.getParameter("lrOtherDue"),request.getParameter("lrOtherMachine"),
                                request.getParameter("lrOtherStartDate"),request.getParameter("lrOtherStartTime"),
                                request.getParameter("lrOtherVersion"),
                                request.getParameter("lrMode"),request.getParameter("lrCommonCycle"));
                    }
                } else if (action.equals("preview") || action.equals("save")) {
                    Map<String, String> raw = new LinkedHashMap<>();
                    for (var f : Entity.byRoute("Plans").fields())
                        raw.put(f.name(), request.getParameter(f.name()));
                    raw.put("id", request.getParameter("id"));
                    raw.put("copyFrom", request.getParameter("copyFrom"));
                    raw.put("adjustHoliday", request.getParameter("adjustHoliday"));
                    raw.put("masterAuto", request.getParameter("masterAuto"));
                    raw.put("groupMode", request.getParameter("groupMode"));
                    raw.put("newGroupName", request.getParameter("newGroupName"));
                    Map<String, String> values, old = null;
                    try (Connection c = Database.open()) {
                        values = service.prepare(c, raw, "true".equals(request.getParameter("calculate")));
                        // 既存案件は登録済み納期を反映。新規案件は確定時に計画と一緒に作成する。
                        String groupMode = Objects.toString(raw.get("groupMode"), "");
                        if ("none".equals(groupMode)) values.put("group_id", null);
                        else if ("existing".equals(groupMode)) {
                            String groupId = Objects.toString(values.get("group_id"), "");
                            if (groupId.isBlank()) throw new IllegalArgumentException("追加先のｸﾞﾙｰﾌﾟを選択してください。");
                            var group = PlanningGroupService.find(c, Inputs.id(groupId));
                            if (group.get("due_date") != null) values.put("due_date", group.get("due_date"));
                            if (group.get("left_color") != null) values.put("left_color", group.get("left_color"));
                            if (group.get("bar_color") != null) values.put("bar_color", group.get("bar_color"));
                        } else if ("new".equals(groupMode)) {
                            values.put("group_id", null);
                            values.put("_new_group_name", PlanningGroupService.name(raw.get("newGroupName")));
                        } else if (!groupMode.isBlank()) throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟの設定が不正です。");
                        if (raw.get("id") != null && !raw.get("id").isBlank()) {
                            old = dao.find(c, Entity.byRoute("Plans"), Inputs.id(raw.get("id")));
                            if (!Objects.equals(old.get("version"), request.getParameter("version")))
                                throw new IllegalArgumentException("他の担当者が更新しました。入力内容を控え、最新ﾃﾞｰﾀを再読込してください。");
                        }
                    }
                    if (action.equals("preview")) {
                        json(response, values);
                        return;
                    }
                    final Map<String, String> oldSnapshot = old;
                    // 状態や備考だけの編集では後続を動かさず、日時・設備が変わるときだけ連動する。
                    boolean intervalChanged = oldSnapshot == null ||
                            !Objects.equals(PlanningService.start(oldSnapshot), PlanningService.start(values)) ||
                            !Objects.equals(PlanningService.end(oldSnapshot), PlanningService.end(values)) ||
                            !Objects.equals(oldSnapshot.get("machine_code"), values.get("machine_code"));
                    proposal = intervalChanged && "true".equals(request.getParameter("shiftFollowers"))
                            ? Database.transaction(c -> new AdvancedPlanningService().insertAndShift(c, values, oldSnapshot))
                            : new PlanningEdit.Proposal(UUID.randomUUID().toString(),
                                System.currentTimeMillis() + 600000, List.of(new PlanningEdit.Change(old, values, false)));
                } else
                    throw new IllegalArgumentException("操作が不正です。");
                // 休日・非稼働時間による希望日時の補正を、従来の変更前後ﾀﾞｲｱﾛｸﾞに明示する。
                List<Map<String,Object>> calendarNotes = new ArrayList<>();
                try (Connection c = Database.open()) {
                    for (PlanningEdit.Change change : proposal.changes()) {
                        if (change.delete() || !HolidayPlanService.scheduleChanged(change)) continue;
                        if (action.equals("dayOverride")) {
                            Map<String,Object> note=new LinkedHashMap<>();
                            note.put("start",Objects.toString(PlanningService.start(change.after()),""));
                            note.put("end",Objects.toString(PlanningService.end(change.after()),""));
                            note.put("message","日別稼働時間を変更した場合の完了日時です。必要工数は保持し、保存前に差分を確認してください。");
                            calendarNotes.add(note);continue;
                        }
                        LocalDateTime requested = change.before() == null ? null : PlanningService.start(change.before());
                        // ｶﾞﾝﾄのﾄﾞﾗｯｸﾞ時は元計画の日時でなく「ﾄﾞﾛｯﾌﾟ希望日時」を優先する。
                        if (action.equals("batch") && "relocate".equals(request.getParameter("operation"))) {
                            Map<?,?> move = gson.fromJson(request.getParameter("argument"), Map.class);
                            if (move != null && move.get("requestedAt") instanceof String desiredAt)
                                requested = LocalDateTime.parse(desiredAt);
                        }
                        if ((action.equals("save") || action.equals("preview")) && request.getParameter("start_date") != null
                                && request.getParameter("start_time") != null)
                            requested = LocalDateTime.of(LocalDate.parse(Inputs.normalize(request.getParameter("start_date"))),
                                    LocalTime.parse(Inputs.normalize(request.getParameter("start_time"))));
                        Map<String,Object> note = HolidayPlanService.detail(c,change.after(),requested);
                        if (!note.isEmpty()) calendarNotes.add(note);
                    }
                }
                // 変更案を全計画へ重ねて、保存前に非選択行との重複も確認する。
                var plans = dao.list(Entity.byRoute("Plans"), "", 0, 10001);
                if (plans.size() > 10000)
                    throw new IllegalArgumentException("計画件数上限を超えました。");
                // 警告内容を保存時の再検査と照合し、確認後に他者が重複を変えた場合は再確認させる。
                String overlapSignature = service.previewOverlapSignature(plans, proposal.changes(), user(request));
                request.getSession().setAttribute("planningProposal", proposal);
                request.getSession().setAttribute("planningOverlapSignature", overlapSignature);
                plans = new ArrayList<>(plans);
                for (var change : proposal.changes()) {
                    if (change.before() != null) {
                        String id = change.before().get("id");
                        plans.removeIf(p -> id.equals(p.get("id")));
                    }
                    if (!change.delete()) {
                        var p = new LinkedHashMap<>(change.after());
                        p.put("id", change.before() == null ? "new" : change.before().get("id"));
                        plans.add(p);
                    }
                }
                Set<LocalDate> activeHolidays;
                Map<String,List<String>> previewWarnings;
                try (Connection c = Database.open()) {
                    activeHolidays = PlanningService.holidayDates(c,plans);
                    previewWarnings = PlanningService.warnings(c,plans,
                            LocalDate.now(ZoneId.of("Asia/Tokyo")),activeHolidays);
                }
                // 確定後の候補集合で手配No.重複を警告。手配No.は完全一致、保存は妨げない。
                Set<String> affectedOrders = new LinkedHashSet<>();
                for (var change : proposal.changes()) {
                    if (!change.delete() && "生産".equals(Objects.toString(change.after().get("work_type"), "生産"))) {
                        String order = Objects.toString(change.after().get("order_no"), "").trim();
                        if (!order.isEmpty()) affectedOrders.add(order);
                    }
                }
                Map<String, Integer> orderCounts = new HashMap<>();
                for (var p : plans) {
                    String order = Objects.toString(p.get("order_no"), "").trim();
                    if (affectedOrders.contains(order) && "生産".equals(Objects.toString(p.get("work_type"), "生産")))
                        orderCounts.merge(order, 1, Integer::sum);
                }
                List<String> orderWarnings = new ArrayList<>();
                for (String order : affectedOrders) {
                    int count = orderCounts.getOrDefault(order, 0);
                    if (count > 1) orderWarnings.add("手配No. " + order + "：対象計画が" + count + "件あります。自動照合せず、管理者の確認が必要です。");
                }
                json(response, Map.of("proposal", proposal, "calendar", calendarNotes, "warnings", previewWarnings,
                        "orderWarnings", orderWarnings, "overlapDetails", overlapSignature.isEmpty()
                                ? List.of() : Arrays.asList(overlapSignature.split("\n"))));
            } catch (Exception ex) {
                failure(response, ex);
            }
        }
    }

    /**
     * 保存失敗時のﾒｯｾｰｼﾞを安全な分類へ変換する。
     * SQL文やﾊﾟｽﾜｰﾄﾞ等を画面へ漏らさず、利用者が次に確認する箇所を明示する。
     */
    public static String errorMessage(Exception ex) {
        if (ex instanceof IllegalArgumentException)
            return Objects.toString(ex.getMessage(), "入力を確認してください。");
        if (ex instanceof SQLException sql) {
            String state = Objects.toString(sql.getSQLState(), "");
            int code = sql.getErrorCode();
            if (code == 1146 || code == 1054 || "42S02".equals(state) || "42S22".equals(state))
                return "保存に必要なDBﾃｰﾌﾞﾙまたは列が不足しています。管理者が「DB診断」で確認し、"
                        + "既存ﾃﾞｰﾀを消さない計画実績統合SQLを適用してください。変更は保存されていません。";
            if (code == 1142 || code == 1143 || "28000".equals(state))
                return "保存に必要なDB権限がありません。管理者がTomcatの接続ﾕｰｻﾞｰの権限を確認してください。変更は保存されていません。";
            if ("40001".equals(state) || code == 1213 || code == 1205)
                return "ほかの保存処理と競合しました。最新の計画を読み込み直してから、再度確認してください。";
            if (state.startsWith("08"))
                return "DB接続が切断されました。接続状態を確認し、再読込してください。変更は保存されていません。";
        }
        return "保存処理でｴﾗｰが発生しました。管理者はTomcatﾛｸﾞの診断番号を確認してください。変更は保存されていません。";
    }

    private void failure(HttpServletResponse response, Exception ex) throws IOException {
        boolean inputError = ex instanceof IllegalArgumentException;
        response.setStatus(inputError ? 400 : 503);
        String message = errorMessage(ex);
        if (!inputError) {
            // 画面には例外の内部情報を返さず、ｻｰﾊﾞｰﾛｸﾞへ調査用の識別子とｽﾀｯｸﾄﾚｰｽを残す。
            String incident = UUID.randomUUID().toString().substring(0, 8);
            getServletContext().log("[ProductionPlanning][Planning][" + incident + "] 処理失敗", ex);
            message += "（診断番号: " + incident + "）";
        }
        json(response, Map.of("error", message));
    }
}
