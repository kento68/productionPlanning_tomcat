package service;

import java.sql.*;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dao.RecordDAO;
import model.Entity;

/**
 * 確定済みの基準計画と現在の計画を照合する読取専用ｻｰﾋﾞｽ。
 * 基準は既存planning_snapshotsのBASELINEだけを使用し、比較処理で計画や履歴を変更しない。
 * 基準の更新が必要な場合は管理者が別名で新しい基準を保存し、旧基準は残す。
 */
public final class PlanningBaselineService {
    private static final Gson GSON = new Gson();
    private final RecordDAO dao = new RecordDAO();

    /** 閲覧権限のある利用者には基準名・作成者・作成日時だけを返す。 */
    public List<Map<String,Object>> baselines(Connection c) throws SQLException {
        List<Map<String,Object>> result = new ArrayList<>();
        try (var ps = c.prepareStatement("SELECT id,title,created_by,created_at FROM planning_snapshots " +
                "WHERE snapshot_type='BASELINE' ORDER BY id DESC LIMIT 100"); var rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String,Object> row = new LinkedHashMap<>();
                row.put("id", rs.getLong("id"));
                row.put("title", rs.getString("title"));
                row.put("createdBy", rs.getString("created_by"));
                row.put("createdAt", rs.getString("created_at"));
                result.add(row);
            }
        }
        return result;
    }

    /** 差を分単位で返す。正数は遅延、負数は前倒し、0は変更なしを表す。 */
    public static Long difference(LocalDateTime before, LocalDateTime after) {
        return before == null || after == null ? null : ChronoUnit.MINUTES.between(before, after);
    }

    public Map<String,Object> compare(Connection c, long snapshotId) throws Exception {
        String title, actor, created, raw;
        try (var ps = c.prepareStatement("SELECT title,created_by,created_at,contents_json FROM planning_snapshots " +
                "WHERE id=? AND snapshot_type='BASELINE'")) {
            ps.setLong(1,snapshotId);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("指定された確定基準は存在しません。");
                title=rs.getString(1); actor=rs.getString(2); created=rs.getString(3); raw=rs.getString(4);
            }
        }
        List<Map<String,String>> frozen = GSON.fromJson(raw,
                new TypeToken<List<Map<String,String>>>(){}.getType());
        if (frozen==null || frozen.size()>10000) throw new IllegalArgumentException("基準計画ﾃﾞｰﾀを確認してください。");
        List<Map<String,String>> current = dao.list(c,Entity.byRoute("Plans"),"",0,10001);
        if (current.size()>10000) throw new IllegalArgumentException("現在の計画件数が多すぎます。");
        Map<String,Map<String,String>> nowById = new LinkedHashMap<>();
        for (var row : current) nowById.put(row.get("id"),row);
        Set<String> seen = new HashSet<>();
        List<Map<String,Object>> changes = new ArrayList<>();
        List<Map<String,Object>> overlays = new ArrayList<>();
        int delayed=0,early=0;
        for (var base : frozen) {
            if (base==null || base.get("id")==null) continue;
            String id = base.get("id");
            if(!seen.add(id))continue;
            Map<String,String> now=nowById.get(id);
            LocalDateTime start=PlanningService.start(base),end=PlanningService.end(base);
            LocalDateTime newStart=now==null?null:PlanningService.start(now);
            LocalDateTime newEnd=now==null?null:PlanningService.end(now);
            Long startDelta=difference(start,newStart),endDelta=difference(end,newEnd);
            boolean machineChanged=now!=null&&!Objects.equals(base.get("machine_code"),now.get("machine_code"));
            boolean changed=now==null || machineChanged || !Objects.equals(start,newStart) || !Objects.equals(end,newEnd);
            if(now!=null){
                Map<String,Object> overlay=new LinkedHashMap<>();
                overlay.put("id",id);
                overlay.put("baselineStart",start==null?null:start.toString());
                overlay.put("baselineEnd",end==null?null:end.toString());
                overlay.put("endDeltaMinutes",endDelta);
                overlays.add(overlay);
            }
            if(!changed)continue;
            if(endDelta!=null && endDelta>0)delayed++;
            if(endDelta!=null && endDelta<0)early++;
            changes.add(row(id,now==null?base:now,start,end,newStart,newEnd,startDelta,endDelta,
                    now==null?"基準後削除":machineChanged?"設備変更":"日時変更"));
        }
        for (var now : current) {
            if(seen.contains(now.get("id")))continue;
            changes.add(row(now.get("id"),now,null,null,PlanningService.start(now),PlanningService.end(now),null,null,"基準後追加"));
        }
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",snapshotId);result.put("title",title);
        result.put("createdBy",actor);result.put("createdAt",created);
        result.put("rows",changes);result.put("overlays",overlays);
        result.put("changedCount",changes.size());
        result.put("delayedCount",delayed);result.put("earlyCount",early);
        return result;
    }

    private static Map<String,Object> row(String id,Map<String,String> plan, LocalDateTime start,
                                          LocalDateTime end,LocalDateTime newStart,LocalDateTime newEnd,
                                          Long startDelta,Long endDelta,String reason) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",id);result.put("name",plan.getOrDefault("display_name",""));
        result.put("machine",plan.getOrDefault("machine_code",""));
        result.put("orderNo",plan.getOrDefault("order_no",""));
        result.put("baselineStart",start==null?null:start.toString());
        result.put("baselineEnd",end==null?null:end.toString());
        result.put("currentStart",newStart==null?null:newStart.toString());
        result.put("currentEnd",newEnd==null?null:newEnd.toString());
        result.put("startDeltaMinutes",startDelta); result.put("endDeltaMinutes",endDelta);
        result.put("reason",reason);
        return result;
    }
}
