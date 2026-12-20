package servlet;

import java.io.*;
import java.time.*;
import java.util.*;
import javax.servlet.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.Gson;
import dao.RecordDAO;
import dao.FactoryMasterDAO;
import model.*;
import service.CompatibilityCalculator;
import service.ProductionDetail;
import service.PlanningService;
import service.PlanningGroupService;
import service.HolidayPlanService;
import service.LrPlanningService;
import service.PlanningViewSettings;
import util.Database;
import util.*;

/** 計画・ﾏｽﾀ画面。GETは表示だけ、更新はCSRF保護されたPOSTだけで行う。 */
@WebServlet(urlPatterns = {"/Plans", "/Components", "/Materials", "/Stocks",
        "/Settings"})
public class EntityServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final RecordDAO dao = new RecordDAO();
    private Entity entity(HttpServletRequest request) {
        return Entity.byRoute(request.getServletPath().substring(1));
    }

    public static User user(HttpServletRequest request) {
        return (User) request.getSession().getAttribute("loginUser");
    }

    private boolean canEdit(Entity e, User u) {
        return e.plans() ? u.edit() : u.admin();
    }

    /** 計画・ﾏｽﾀの検索条件を検証し、request属性を設定してJSPへ渡す。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        Entity e = entity(request);
        User u = user(request);
        if (e.route().equals("Settings") && !u.admin()) {
            response.sendError(403);
            return;
        }
        try {
            String q = Inputs.normalize(request.getParameter("q"));
            Inputs.safe(q);
            if (q.length() > 255)
                throw new IllegalArgumentException("検索条件が長すぎます。");
            int page = 0;
            try {
                page = Math.max(0, Integer.parseInt(Objects.toString(request.getParameter("page"), "0")));
            } catch (NumberFormatException ignored) {
            }
            if (page > 100000)
                throw new IllegalArgumentException("ﾍﾟｰｼﾞ番号が不正です。");
            String state = Objects.toString(request.getParameter("status"), "");
            if (!state.isBlank() && !Inputs.STATUSES.contains(state))
                throw new IllegalArgumentException("ｽﾃｰﾀｽが不正です。");
            String rangeFrom = Inputs.normalize(request.getParameter("dateFrom")),
                    rangeTo = Inputs.normalize(request.getParameter("dateTo"));
            if (!rangeFrom.isBlank())
                rangeFrom = LocalDate.parse(rangeFrom).toString();
            if (!rangeTo.isBlank())
                rangeTo = LocalDate.parse(rangeTo).toString();
            if (!rangeFrom.isBlank() && !rangeTo.isBlank() && rangeFrom.compareTo(rangeTo) > 0)
                throw new IllegalArgumentException("検索期間の開始と終了を確認してください。");
            // 非同期工程表・ｶﾞﾝﾄ・CSVでは直後に専用検索を行うため、従来一覧の先頭100件を二重取得しない。
            boolean workbench = e.plans() && request.getAttribute("form") == null
                    && request.getParameter("edit") == null && request.getParameter("copy") == null
                    && request.getParameter("detail") == null && request.getParameter("new") == null;
            boolean dedicatedOutput = "gantt".equals(request.getParameter("format"))
                    || "csv".equals(request.getParameter("format"));
            List<Map<String, String>> rows = workbench || dedicatedOutput
                    ? List.of()
                    : e.plans()
                            ? dao.plans(q, state, rangeFrom, rangeTo, page * 100, 101)
                            : dao.list(e, q, page * 100, 101);
            if (e.plans()) {
                // ｶﾞﾝﾄは表示期間で絞る。未設定日時の計画は一覧で確認できる。
                // 工程表を開き直した際は常に日本時間の今日から表示する。
                // ｶﾞﾝﾄJSONの内部APIだけは要求された移動先を受け付ける。
                ZonedDateTime japanNow = ZonedDateTime.now(ZoneId.of("Asia/Tokyo"));
                // 08:29までは前日を稼働日とし、保存済みの実日時は変更しない。
                LocalDate today = japanNow.toLocalTime().isBefore(LocalTime.of(8,30))
                        ? japanNow.toLocalDate().minusDays(1) : japanNow.toLocalDate();
                LocalDate from = "gantt".equals(request.getParameter("format"))
                        ? LocalDate.parse(Objects.toString(request.getParameter("from"), today.toString()))
                        : today;
                if ("gantt".equals(request.getParameter("format"))) {
                    int days = 30;
                    try {
                        int requestedDays = Integer.parseInt(Objects.toString(request.getParameter("days"), "30"));
                        if (Set.of(7, 14, 30, 50).contains(requestedDays)) days = requestedDays;
                    } catch (NumberFormatException ignored) {
                        // 不正な期間は標準の30日へ戻す。
                    }
                    // 表示範囲外の計画も固定欄に残す。時間軸だけを画面側で切り取る。
                    rows = dao.plans(q, state, "", "", 0, 10001);
                    if (rows.size() > 10000)
                        throw new IllegalArgumentException("計画件数が表示上限を超えました。検索条件を絞ってください。");
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("plans", rows);
                    data.put("machines", dao.list(Entity.byRoute("Machines"), "", 0, 1000));
                    // 表示期間に関係ない休日はJSONへ載せない。工数計算用の休日DB自体は変更しない。
                    // ｶﾞﾝﾄの稼働区間と停止背景を、保存と同じJava計算から取得する。
                    try (java.sql.Connection calendarConnection = Database.open()) {
                        // 曜日標準と日別休日出勤を含む実効休日を返す。旧登録休日だけの一覧は使わない。
                        var effective=service.FactoryCalendarPolicy.load(calendarConnection).holidays(
                                calendarConnection,from,from.plusDays(days));
                        var holidaysInWindow=new java.util.ArrayList<java.util.Map<String,String>>();
                        for(var day:effective)holidaysInWindow.add(java.util.Map.of(
                                "holiday_date",day.toString(),"label","工場休日"));
                        data.put("holidays",holidaysInWindow);
                        data.putAll(HolidayPlanService.ganttCalendar(calendarConnection, rows, from, days+1));
                        data.put("groups", PlanningGroupService.list(calendarConnection));
                        // 描画APIにも管理画面と同じ設備ﾏｽﾀID基準の順位を渡し、初回描画の読込順に依存させない。
                        data.put("machineRanks",PlanningViewSettings.load(calendarConnection,new FactoryMasterDAO().machines()).get("machineRanks"));
                        // 実計画のL/R側とﾏｽﾀ登録だけの品目を区別する表示情報。計画ﾃﾞｰﾀは変更しない。
                        data.put("lrLabels",LrPlanningService.displayLabels(calendarConnection,rows));
                    }
                    response.setContentType("application/json;charset=UTF-8");
                    new Gson().toJson(data, response.getWriter());
                    return;
                }
                request.setAttribute("from", from.toString());
            }
            if ("csv".equals(request.getParameter("format"))) {
                if (!u.admin()) {
                    response.sendError(403);
                    return;
                }
                rows = e.plans() ? dao.plans(q, state, rangeFrom, rangeTo, 0, 100001) : dao.list(e, q, 0, 100001);
                if (rows.size() > 100000)
                    throw new IllegalArgumentException("CSV件数上限を超えました。");
                final var exportRows = rows;
                CsvExportStore.deliver(response, e.route(), w -> {
                    w.write(String.join(",", e.fields().stream().map(f -> Inputs.csv(f.label())).toList()) + "\r\n");
                    for (var row : exportRows)
                        w.write(String.join(",", e.fields().stream().map(f -> Inputs.csv(row.get(f.name()))).toList()) + "\r\n");
                });
                return;
            }
            request.setAttribute("entity", e);
            request.setAttribute("rows", rows.size() > 100 ? rows.subList(0, 100) : rows);
            request.setAttribute("hasNext", rows.size() > 100);
            request.setAttribute("page", page);
            request.setAttribute("canEdit", canEdit(e, u));
            if (request.getAttribute("form") == null) {
                String id = request.getParameter("edit"), copy = request.getParameter("copy"),
                        detail = request.getParameter("detail");
                if (id != null || copy != null || detail != null) {
                    Map<String, String> form = dao.find(e, Inputs.id(id != null ? id : copy != null ? copy : detail));
                    if (copy != null) {
                        form.put("copyFrom", form.get("id"));
                        form.put("id", "");
                        form.put("version", "0");
                        form.put("source_key", null);
                    }
                    request.setAttribute("form", form);
                    request.setAttribute("detail", detail != null);
                } else if (request.getParameter("new") != null) {
                    Map<String, String> fresh = new LinkedHashMap<>();
                    if (e.plans()) {
                        fresh.put("display_order", "1");
                        fresh.put("status", "未着手");
                        fresh.put("work_type", "生産");
                    }
                    request.setAttribute("form", fresh);
                }
            }
            request.setAttribute("machineOptions", dao.list(Entity.byRoute("Machines"), "", 0, 1000));
            request.setAttribute("materialOptions", dao.list(Entity.byRoute("Materials"), "", 0, 10000));
            if (e.plans() && request.getAttribute("form") != null) {
                request.setAttribute("items", dao.list(Entity.byRoute("Items"), "", 0, 5000));
                @SuppressWarnings("unchecked")
                Map<String, String> form = (Map<String, String>) request.getAttribute("form");
                // 検証ｴﾗｰ時の再表示では、未検証入力を使って詳細計算しない。入力保持を優先する。
                request.setAttribute("materialDetail",
                        request.getAttribute("error") == null
                                ? ProductionDetail.materials(form, dao.list(Entity.byRoute("Components"), "", 0, 20000))
                                : List.of());
                if (request.getAttribute("error") == null && form.get("item_id") != null
                        && !form.get("item_id").isBlank()) {
                    var item = dao.find(Entity.byRoute("Items"), Inputs.id(form.get("item_id")));
                    request.setAttribute("masterDetail", item);
                    Map<String, String> settings = new HashMap<>();
                    for (var setting : dao.list(Entity.byRoute("Settings"), "", 0, 1000))
                        settings.put(setting.get("setting_key"), setting.get("setting_value"));
                    request.setAttribute("gapWarning", ProductionDetail.warning(LocalDate.now(ZoneId.of("Asia/Tokyo")),
                            item.get("last_result_date") == null ? null : LocalDate.parse(item.get("last_result_date")),
                            settings.get("long_gap_years"), settings.get("long_gap_months")));
                }
            }
            request.getRequestDispatcher("/WEB-INF/view/entity.jsp").forward(request, response);
        } catch (IllegalArgumentException ex) {
            request.setAttribute("error", ex.getMessage());
            request.getRequestDispatcher("/WEB-INF/view/error.jsp").forward(request, response);
        } catch (Exception ex) {
            // ==================================================
            // 画面にDB接続情報を表示せず、ｻｰﾊﾞｰﾛｸﾞだけに詳細を記録する。
            // 表示した調査番号からTomcatﾛｸﾞの実際の例外を特定できる。
            // ==================================================
            String incident = java.util.UUID.randomUUID().toString().substring(0, 8);
            getServletContext().log("[ProductionPlanning][" + incident + "] "
                    + request.getServletPath() + " のﾃﾞｰﾀ読込失敗", ex);
            response.setStatus(503);
            request.setAttribute("error", "ﾃﾞｰﾀの取得に失敗しました。（調査番号：" + incident
                    + "）管理者はDB診断画面とTomcatﾛｸﾞを確認してください。");
            request.getRequestDispatcher("/WEB-INF/view/error.jsp").forward(request, response);
        }
    }

    /** 登録・更新・削除を受け付け、権限・入力値・versionを確認して保存する。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        Entity e = entity(request);
        User u = user(request);
        String action = request.getParameter("action");
        if (!canEdit(e, u) || ("delete".equals(action) && !(e.plans() ? u.delete() : u.admin()))) {
            response.sendError(403);
            return;
        }
        Map<String, String> raw = new LinkedHashMap<>();
        for (var f : e.fields())
            raw.put(f.name(), request.getParameter(f.name()));
        raw.put("id", request.getParameter("id"));
        raw.put("version", request.getParameter("version"));
        raw.put("copyFrom", request.getParameter("copyFrom"));
        try {
            if (!Set.of("save", "calculate", "delete", "applyMaster").contains(Objects.toString(action, "")))
                throw new IllegalArgumentException("操作が不正です。");
            Long id = raw.get("id") == null || raw.get("id").isBlank() ? null : Inputs.id(raw.get("id"));
            long version = id == null ? 0 : Inputs.id(raw.get("version"));
            // 条件反映では選択ﾏｽﾀの値を先に補完するため、新規空ﾌｫｰﾑからも反映できる。
            if (action.equals("applyMaster") && e.plans()) {
                var item = dao.find(Entity.byRoute("Items"), Inputs.id(raw.get("item_id")));
                raw.put("display_name", item.get("search_key"));
                raw.put("machine_code", item.get("machine_code"));
                raw.put("cycle_seconds", item.get("cycle_seconds"));
                raw.put("cavities", item.get("cavities"));
            }
            Database.transaction(c -> {
                if (action.equals("delete")) {
                    dao.delete(c, e, Objects.requireNonNull(id), version, u);
                    return null;
                }
                // 旧ﾌｫｰﾑでも新規生産は共通品目・成形条件必須、計算は工程表と同じ処理を通す。
                Map<String,String> values = e.plans()
                        ? new PlanningService().prepare(c,raw,action.equals("calculate"))
                        : Inputs.validate(e,raw);
                // 従来画面も非同期編集と同じ実効日時で検証し、同日内の時刻逆転を拒否する。
                if (e.plans()) {
                    PlanningService.validateInterval(values);
                    PlanningService service = new PlanningService();
                    var change = new model.PlanningEdit.Change(
                            id == null ? null : dao.find(c, e, id), values, false);
                    HolidayPlanService.validate(c, java.util.List.of(change), u);
                    // 旧ﾌｫｰﾑも実稼働区間の重複を確認する。保存直前に再判定して承認済みの内容と照合する。
                    String overlap=service.checkedOverlapSignature(c,java.util.List.of(change),u);
                    if(!overlap.isBlank()&&(!"on".equals(request.getParameter("overlapConfirmed"))
                            ||!overlap.equals(request.getParameter("overlapSignature")))){
                        raw.put("_overlapSignature",overlap);
                        throw new IllegalArgumentException("設備の実稼働時間が重なっています。重複内容を確認してから保存してください。");
                    }
                }
                dao.save(c, e, values, id, version, u, null, null);
                return null;
            });
            request.getSession().setAttribute("flash", "保存しました。");
            response.sendRedirect(request.getContextPath() + "/" + e.route());
        } catch (Exception ex) {
            if (raw.get("id") != null && !raw.get("id").isBlank())
                try {
                    var latest = dao.find(e, Inputs.id(raw.get("id")));
                    request.setAttribute("latest", latest);
                    for (var f : e.fields())
                        if (f.type().equals("calculated"))
                            raw.put(f.name(), latest.get(f.name()));
                } catch (Exception ignored) {
                    /* 削除済みやDB切断時も入力内容を優先して保持する。 */ }
            request.setAttribute("form", raw);
            request.setAttribute("error",
                    ex instanceof IllegalArgumentException
                            ? ex.getMessage()
                            : "保存できませんでした。入力形式、参照ﾏｽﾀ、重複、DB接続を確認してください。変更は確定されていません。");
            doGet(request, response);
        }
    }
}
