package service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import dao.RecordDAO;
import model.PlanningEdit;
import model.User;

/** 稼働・非稼働設定の変更と既存計画の日時補正を同じDB取引で確定する。 */
public final class NonworkingPlanRecalculationService {
    private NonworkingPlanRecalculationService() { }

    /** 手動日時・固定計画を保持し、補正不能な場合は設定変更ごと取り消す。 */
    public static int recalculate(Connection c,String scope,String machineCode,Long planId,User actor) throws Exception {
        String filter="FACTORY".equals(scope)?"":"MACHINE".equals(scope)?" AND machine_code=?":" AND id=?";
        List<Map<String,String>> plans=new ArrayList<>();
        // 設備→計画の順でﾛｯｸする通常保存処理と順序を揃えるため、候補収集では行ﾛｯｸしない。
        // 確定前の重複検査とversion付きUPDATEで並行変更を検知する。
        try(PreparedStatement p=c.prepareStatement("SELECT * FROM production_plans WHERE deleted=0"+filter+" ORDER BY machine_code,start_date,start_time,id LIMIT 5001")) {
            if("MACHINE".equals(scope))p.setString(1,machineCode);
            else if("PLAN".equals(scope))p.setLong(1,planId);
            try(ResultSet rs=p.executeQuery()) {while(rs.next())plans.add(RecordDAO.row(rs));}
        }
        if(plans.size()>5000)throw new IllegalArgumentException("対象計画が多すぎます。期間を分けて設定してください。");
        List<PlanningEdit.Change> changes=new ArrayList<>();
        for(Map<String,String> before:plans) {
            LocalDateTime start=PlanningService.start(before);
            if(start==null || HolidayPlanService.minutes(before)==null)continue;
            long id=Long.parseLong(before.get("id"));
            // 生産中・完了・手動固定・実績付き・作業表割当済みは設定変更で自動移動しない。
            if(!"未着手".equals(before.get("status")) || before.get("manual_end_date")!=null ||
                    before.get("manual_end_time")!=null || protectedPlan(c,id))continue;
            var schedule=HolidayPlanService.calculate(c,before);
            if(schedule==null)continue;
            LocalDateTime oldEnd=PlanningService.end(before);
            if(Objects.equals(start,schedule.start()) && Objects.equals(oldEnd,schedule.end()))continue;
            Map<String,String> after=new LinkedHashMap<>(before);
            after.put("start_date",schedule.start().toLocalDate().toString());
            after.put("start_time",schedule.start().toLocalTime().toString());
            after.put("calculated_end_date",schedule.end().toLocalDate().toString());
            after.put("calculated_end_time",schedule.end().toLocalTime().toString());
            changes.add(new PlanningEdit.Change(before,after,false));
        }
        // ⑮の警告付き重複仕様を維持する。日時補正を一律の重複禁止で取り消さない。
        new PlanningService().checkedOverlapSignature(c,changes,actor);
        for(PlanningEdit.Change change:changes) {
            Map<String,String> after=change.after(),before=change.before();
            try(PreparedStatement p=c.prepareStatement("UPDATE production_plans SET start_date=?,start_time=?,"+
                    "calculated_end_date=?,calculated_end_time=?,version=version+1,updated_by=? " +
                    "WHERE id=? AND version=? AND deleted=0")) {
                p.setString(1,after.get("start_date"));p.setString(2,after.get("start_time"));
                p.setString(3,after.get("calculated_end_date"));p.setString(4,after.get("calculated_end_time"));
                p.setString(5,actor.id());p.setLong(6,Long.parseLong(before.get("id")));
                p.setLong(7,Long.parseLong(before.get("version")));
                if(p.executeUpdate()!=1)throw new IllegalArgumentException("計画が更新されています。再読込してください。");
            }
        }
        return changes.size();
    }

    private static boolean protectedPlan(Connection c,long id) throws java.sql.SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM plan_locks WHERE plan_id=? " +
                "UNION SELECT 1 FROM production_actual_links WHERE plan_id=? " +
                "UNION SELECT 1 FROM daily_board_entries WHERE plan_id=? LIMIT 1")){
            p.setLong(1,id);p.setLong(2,id);p.setLong(3,id);
            try(ResultSet rs=p.executeQuery()){return rs.next();}
        }
    }
}
