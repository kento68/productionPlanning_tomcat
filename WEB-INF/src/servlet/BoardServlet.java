package servlet;

import java.io.IOException;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import javax.servlet.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.Gson;
import util.Database;
import util.FactoryConfig;
import service.PlanningViewSettings;
import dao.FactoryMasterDAO;

/** 3工場共通の閲覧専用設備別予定。公開情報を限定し、DB更新操作は持たない。 */
@WebServlet("/Board")
public final class BoardServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final ZoneId JAPAN = ZoneId.of("Asia/Tokyo");
    private final Gson gson = new Gson();

    /** 現場の稼働日は08:30を境に切り替わる。 */
    private static LocalDate day(String raw) {
        if (raw == null || raw.isBlank()) {
            LocalDateTime now = LocalDateTime.now(JAPAN);
            return now.toLocalTime().isBefore(LocalTime.of(8, 30))
                    ? now.toLocalDate().minusDays(1) : now.toLocalDate();
        }
        try { return LocalDate.parse(raw); }
        catch (DateTimeParseException ex) { throw new IllegalArgumentException("日付が正しくありません。"); }
    }

    @Override protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        if (!"data".equals(req.getParameter("action"))) {
            req.getRequestDispatcher("/WEB-INF/view/board.jsp").forward(req, res);
            return;
        }
        res.setContentType("application/json;charset=UTF-8");
        try {
            LocalDate date = day(req.getParameter("date"));
            List<Map<String, String>> machines = new ArrayList<>();
            List<Map<String, String>> plans = new ArrayList<>();
            List<Map<String, String>> assignments = new ArrayList<>();
            // 手配No.と備考は公開しない。作業表に登録済みの作業者・指示だけ表示する。
            try (Connection c = Database.open()) {
                // 管理画面と同じ工場別設備ﾏｽﾀのIDを使う。計画DBの旧設備表のIDとは混同しない。
                List<Map<String,String>> machineIds=new FactoryMasterDAO().machines();
                for(Map<String,String> machine:machineIds)
                    machines.add(Map.of("code",machine.get("code"),"label",machine.get("label")));
                // 管理設定の工場別設備順を公開掲示画面にも適用する。設備IDは応答へ含めない。
                @SuppressWarnings("unchecked")
                Map<String,Integer> ranks=(Map<String,Integer>)PlanningViewSettings.load(c,machineIds).get("machineRanks");
                machines.sort(Comparator.comparingInt((Map<String,String> m)->ranks.getOrDefault(m.get("code"),Integer.MAX_VALUE))
                        .thenComparing(m->m.get("code"),Comparator.naturalOrder()));
                String sql = "SELECT id,machine_code,display_name,required_quantity,due_date,status,start_date,start_time," +
                        "COALESCE(manual_end_date,calculated_end_date) AS end_date," +
                        "COALESCE(manual_end_time,calculated_end_time) AS end_time " +
                        "FROM production_plans WHERE deleted=0 AND start_date<=? " +
                        "AND COALESCE(manual_end_date,calculated_end_date,start_date)>=? " +
                        "ORDER BY machine_code,start_date,start_time,id LIMIT 20001";
                try (PreparedStatement p = c.prepareStatement(sql)) {
                    p.setDate(1, java.sql.Date.valueOf(date.plusDays(1)));
                    p.setDate(2, java.sql.Date.valueOf(date));
                    try (ResultSet rs = p.executeQuery()) {
                        while (rs.next()) {
                            if (plans.size() >= 20000) throw new IllegalStateException("表示件数が上限を超えています。");
                            String sd = rs.getString("start_date"), st = rs.getString("start_time");
                            String ed = rs.getString("end_date"), et = rs.getString("end_time");
                            if (sd == null || st == null || ed == null || et == null) continue;
                            LocalDateTime start = LocalDate.parse(sd).atTime(LocalTime.parse(st));
                            LocalDateTime end = LocalDate.parse(ed).atTime(LocalTime.parse(et));
                            LocalDateTime base = date.atTime(8, 30);
                            if (!start.isBefore(base.plusDays(1)) || !end.isAfter(base)) continue;
                            plans.add(Map.of("id", rs.getString("id"),
                                    "machine", FactoryMasterDAO.machineCode(rs.getString("machine_code")),
                                    "name", Objects.toString(rs.getString("display_name"), ""),
                                    "quantity", Objects.toString(rs.getString("required_quantity"), ""),
                                    "due", Objects.toString(rs.getString("due_date"), ""),
                                    "status", Objects.toString(rs.getString("status"), ""),
                                    "start", start.toString(), "end", end.toString()));
                        }
                    }
                }
                // 旧計画で設備ﾏｽﾀに未登録の設備も、予定がある日は画面から消さない。
                Set<String> knownMachines=new HashSet<>();
                for(Map<String,String> machine:machines)knownMachines.add(machine.get("code"));
                for(Map<String,String> plan:plans) {
                    String code=plan.get("machine");
                    if(code!=null&&!code.isBlank()&&knownMachines.add(code))
                        machines.add(Map.of("code",code,"label",code));
                }
                machines.sort(Comparator.comparingInt((Map<String,String> m)->ranks.getOrDefault(m.get("code"),Integer.MAX_VALUE))
                        .thenComparing(m->m.get("code"),Comparator.naturalOrder()));
                // 作業表の登録値のみ。日付跨ぎの作業を拾うため翌日分も対象にする。
                try (PreparedStatement p = c.prepareStatement(
                        "SELECT plan_id,category,label FROM daily_board_entries " +
                        "WHERE work_date>=? AND work_date<=? " +
                        "AND category IN ('WORKER','SETUP','QUALITY','MATERIAL','EQUIPMENT','SAFETY','NOTICE','HANDOFF') " +
                        "ORDER BY id LIMIT 5001")) {
                    p.setDate(1, java.sql.Date.valueOf(date));
                    p.setDate(2, java.sql.Date.valueOf(date.plusDays(1)));
                    try (ResultSet rs = p.executeQuery()) {
                        while (rs.next()) {
                            if (assignments.size() >= 5000) throw new IllegalStateException("割当件数が上限を超えています。");
                            assignments.add(Map.of("planId", rs.getString(1), "category", rs.getString(2),
                                    "label", Objects.toString(rs.getString(3), "")));
                        }
                    }
                }
            }
            gson.toJson(Map.of("factory", FactoryConfig.code(), "date", date.toString(),
                    "machines", machines, "plans", plans, "assignments", assignments,
                    "updatedAt", LocalDateTime.now(JAPAN).toString()), res.getWriter());
        } catch (Exception ex) {
            getServletContext().log("Public board read failed", ex);
            res.setStatus(503);
            gson.toJson(Map.of("error", "予定を取得できません。接続を確認してください。"), res.getWriter());
        }
    }
}
