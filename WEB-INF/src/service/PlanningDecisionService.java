package service;

import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dao.RecordDAO;
import model.Entity;
import model.PlanningEdit.*;
import util.Inputs;

/**
 * 要対応・代替設備・段取り順・計画案・引継ぎを統括するｻｰﾋﾞｽ。
 * 提案系のGETは読取専用とし、本番計画の更新はPlanningService.commitを必ず通す。
 * 樹脂／ｺﾞﾑ日報の実績照合は既存の手配番号完全一致を利用する。品番や設備による実績紐付けは行わない。
 */
public final class PlanningDecisionService {
    private static final Entity PLAN = Entity.byRoute("Plans");
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final Gson GSON = new Gson();
    private final RecordDAO dao = new RecordDAO();

    public static String safe(String raw, int max) {
        String value = Inputs.normalize(raw);
        Inputs.safe(value);
        if (value.length() > max) throw new IllegalArgumentException("入力文字数の上限を超えています。");
        return value;
    }

    private static long id(String raw) { return Inputs.id(raw); }
    private static BigDecimal decimal(String value) {
        try { return value == null || value.isBlank() ? BigDecimal.ZERO : new BigDecimal(value); }
        catch (RuntimeException ex) { return BigDecimal.ZERO; }
    }
    private static LocalDate date(String value) {
        try { return value == null || value.isBlank() ? null : LocalDate.parse(value); }
        catch (RuntimeException ex) { return null; }
    }
    private static String string(Object value) { return Objects.toString(value, ""); }
    private static LocalDateTime begin(Map<String,String> p) { return PlanningService.start(p); }
    private static LocalDateTime ending(Map<String,String> p) { return PlanningService.end(p); }
    private List<Map<String,String>> plans(Connection c) throws SQLException {
        List<Map<String,String>> rows=dao.list(c,PLAN,"",0,10001);
        if(rows.size()>10000)throw new IllegalArgumentException("計画が多すぎます。期間で絞ってください。");
        return rows;
    }

    /** 休日・夜勤の停止時間を除いた実稼働分だけで予定進捗を求める。稼働枠なしは判定不能。 */
    static double workingProgress(List<MachineWorkCalendar.Window> windows, LocalDateTime now) {
        long total = 0, completed = 0;
        for (var window : windows) {
            total += ChronoUnit.MINUTES.between(window.start(), window.end());
            if (now.isAfter(window.start())) {
                LocalDateTime through = now.isBefore(window.end()) ? now : window.end();
                completed += ChronoUnit.MINUTES.between(window.start(), through);
            }
        }
        return total == 0 ? -1 : (double) completed / total;
    }

    /** 設備停止が計画の実稼働区間に当たる場合だけ衝突とする。 */
    static boolean overlapsRunning(List<MachineWorkCalendar.Window> windows,
                                   LocalDateTime stopStart, LocalDateTime stopEnd) {
        return windows.stream().anyMatch(window ->
                window.start().isBefore(stopEnd) && stopStart.isBefore(window.end()));
    }

    /** 計画と設備停止・進捗遅れ・未照合実績を独立した原因別に表示する。 */
    public List<Map<String,Object>> issues(Connection c) throws SQLException {
        LocalDate today=LocalDate.now(JST);
        LocalDateTime now=LocalDateTime.now(JST);
        List<Map<String,Object>> result=new ArrayList<>();
        Map<String,Map<String,String>> progress=new HashMap<>();
        String actualWarning="";
        try {
            for(var row:DailyReportSyncService.progress(c))progress.put(row.get("plan_id"),row);
        }catch(SQLException ex){ actualWarning="電子日報連携ﾃｰﾌﾞﾙを読み取れません。"; }
        // 停止予定は範囲が交差した場合のみ衝突とする。過去の停止だけで現行計画を警告しない。
        record Stop(String machine,LocalDateTime from,LocalDateTime to){}
        List<Stop> stops=new ArrayList<>();
        try(var p=c.prepareStatement("SELECT machine_code,start_at,end_at FROM equipment_downtimes WHERE end_at>=? LIMIT 2000")) {
            p.setTimestamp(1,Timestamp.valueOf(now.minusMonths(1)));
            try(var rs=p.executeQuery()) { while(rs.next()) stops.add(new Stop(rs.getString(1),rs.getTimestamp(2).toLocalDateTime(),rs.getTimestamp(3).toLocalDateTime())); }
        }
        // 警告の稼働枠と完了候補は、保存時と同じ計画別ｶﾚﾝﾀﾞｰから取得する。
        for(var row:plans(c)){
            if(!"生産".equals(Objects.toString(row.get("work_type"),"生産")))continue;
            if("完了".equals(row.get("status")))continue;
            String pid=row.get("id"),name=row.getOrDefault("display_name",""),machine=row.get("machine_code");
            LocalDateTime from=null,to=null;
            boolean invalidDate=false;
            try {
                from=begin(row);
                to=ending(row);
            } catch (java.time.DateTimeException ex) {
                // 旧ﾃﾞｰﾀに日時形式の不正が1件あっても、他の計画のお知らせは表示する。
                invalidDate=true;
            }
            // 任意通知は判定だけを追加し、既存の日程・状態・手配番号は変更しない。
            if(invalidDate||from==null||to==null){
                issue(result,"計画日時未設定",pid,name,machine,
                        invalidDate?"日付・時刻の形式を確認":"開始または完了日時を確認",2);
            }else if(!from.isBefore(now.minusDays(1))&&!from.isAfter(now.plusDays(7))
                    &&string(row.get("order_no")).isBlank()){
                issue(result,"手配No.未設定",pid,name,machine,"日報照合に必要な手配No.を確認",2);
            }
            List<MachineWorkCalendar.Window> running=List.of();
            if(from!=null&&to!=null&&to.isAfter(from)){
                try {
                    // 個別の非稼働・日別調整がある計画は、保存時と同じ稼働枠で実績進捗を判定する。
                    // 設備停止も除外済みのため、吸収済みの停止を衝突として再通知しない。
                    running=PlanningAvailabilityService.runningWindows(c,row,from,to);
                } catch (IllegalArgumentException ex) {
                    // 旧ﾃﾞｰﾀの異常な期間が1件あっても、要対応一覧全体を停止させない。
                    issue(result,"休日・非稼働矛盾",pid,name,machine,ex.getMessage(),0);
                }
            }
            LocalDate due=date(row.get("due_date"));
            if(due!=null&&due.isBefore(today))issue(result,"納期遅れ",pid,name,machine,"納期 "+due+" を超過",0);
            else if(due!=null&&!due.isAfter(today.plusDays(2)))
                issue(result,"納期接近",pid,name,machine,"納期 "+due+" までの残日数を確認",1);
            // 実日時で開始・完了を判定する。完了予定超過時は開始側を重複通知しない。
            if(from!=null&&to!=null&&to.isAfter(from)){
                String status=Objects.toString(row.get("status"),"未設定");
                if(now.isAfter(to)){
                    issue(result,"完了予定超過",pid,name,machine,
                            "完了予定 "+to+" を超過 / 現在の状態："+status,1);
                }else if(now.isAfter(from)&&!"進行中".equals(status)){
                    issue(result,"開始予定超過",pid,name,machine,
                            "開始予定 "+from+" を超過 / 現在の状態："+status,1);
                }
            }
            // 手動指定は上書きしない。開始候補や終了計算に矛盾がある場合だけ注意を提示する。
            // 終了済み・過去の予定まで遡って大量に警告しないよう、現在近辺の計画を対象にする。
            if(from!=null&&to!=null&&to.isAfter(from)&&to.isAfter(now.minusDays(30))){
                try {
                    Long work=HolidayPlanService.minutes(row);
                    if(work!=null){
                        // 保存時と同じ計画別ｶﾚﾝﾀﾞｰで比較する。旧計算では登録済み非稼働を無視し、
                        // 自動更新済みの完了日時まで誤って「休日・非稼働矛盾」と判定していた。
                        var expected=HolidayPlanService.calculate(c,row);
                        if(!from.equals(expected.start())||!to.equals(expected.end())){
                            String detail=!from.equals(expected.start())
                                    ?"開始 "+from+" は非稼働。次の候補 "+expected.start()
                                    :"現在の完了 "+to+" / 稼働時間に基づく候補 "+expected.end();
                            issue(result,"休日・非稼働矛盾",pid,name,machine,detail,0);
                        }
                    }
                } catch(IllegalArgumentException ex) {
                    // 1件の不正な旧計画で要対応一覧全体が表示不能になるのを防ぐ。
                    issue(result,"休日・非稼働矛盾",pid,name,machine,
                            "工数・稼働時間設定を確認："+ex.getMessage(),0);
                }
            }
            if(!running.isEmpty())
                for(Stop s:stops)if(Objects.equals(machine,s.machine())&&overlapsRunning(running,s.from(),s.to())){
                    issue(result,"設備停止衝突",pid,name,machine,"設備停止 "+s.from()+" ～ "+s.to(),0);break;
                }
            Map<String,String> actual=progress.get(pid);
            if(actual!=null&&"1".equals(actual.get("comparison_enabled"))&&from!=null&&to!=null&&to.isAfter(from)&&now.isAfter(from)){
                BigDecimal quantity=decimal(row.get("required_quantity"));
                if(quantity.signum()>0){
                    double expected=workingProgress(running,now);
                    double done=Math.min(1,decimal(actual.get("good_qty")).divide(quantity,6,java.math.RoundingMode.HALF_UP).doubleValue());
                    if(expected>=0&&expected-done>0.05) issue(result,"実績遅れ",pid,name,machine,
                            "計画 "+Math.round(expected*100)+"% / 良品実績 "+Math.round(done*100)+"%",1);
                }
            }
        }
        if(actualWarning.isEmpty()){
            // 未照合は計画の品番・設備で再推定しない。日報の元番号をそのまま示す。
            try(var p=c.prepareStatement("SELECT a.source_system,a.order_no,COUNT(*) AS cnt FROM production_actuals a " +
                    "LEFT JOIN production_actual_links l ON l.actual_id=a.id " +
                    "WHERE l.actual_id IS NULL AND a.source_system IN ('RESIN_DAILY','RUBBER_DAILY') " +
                    "GROUP BY a.source_system,a.order_no ORDER BY cnt DESC LIMIT 100")) {
                try(var rs=p.executeQuery()) { while(rs.next()) issue(result,"未照合日報",null,
                        ("RESIN_DAILY".equals(rs.getString(1))?"樹脂":"ｺﾞﾑ")+" / 手配No. "+string(rs.getString(2)),"",
                        rs.getInt(3)+"件の未照合実績",2); }
            }
        }else issue(result,"連携確認",null,"電子日報の接続","",actualWarning,0);
        // 作業表の作業者同時割当も「お知らせ」へ自動反映。作業表が未導入のDBでも既存の通知は表示する。
        try { addWorkerOverlapIssues(c,today,result); }
        catch (SQLException ex) {
            issue(result,"作業表確認注意",null,"作業表との接続","",
                    "作業者割当の自動検査ができません。作業表用SQLの導入状態を確認してください。",1);
        }
        // 工場別の表示設定だけを適用する。計画・日報・警告判定結果は変更しない。
        var noticeSettings = PlanningNoticeSettings.load(c);
        result.removeIf(issue -> !PlanningNoticeSettings.visible(string(issue.get("type")), noticeSettings));
        result.sort(Comparator.comparingInt(x->(Integer)x.get("priority")));
        return result.subList(0,Math.min(300,result.size()));
    }
    /** 当日の作業者IDが別計画でも同時刻に使われていれば警告する（兼務自体は禁止しない）。 */
    private static void addWorkerOverlapIssues(Connection c,LocalDate day,List<Map<String,Object>> result) throws SQLException {
        record WorkerBar(long planId,String label,String machine,String plan,int start,int end) {}
        Map<String,List<WorkerBar>> byWorker=new HashMap<>();
        try(PreparedStatement p=c.prepareStatement(
            "SELECT e.reference_id,e.plan_id,e.label,p.machine_code,p.display_name," +
            "w.start_minute,w.end_minute FROM daily_board_entries e " +
            "JOIN daily_board_worker_bars w ON w.entry_id=e.id " +
            "JOIN production_plans p ON p.id=e.plan_id AND p.deleted=0 " +
            "WHERE e.work_date=? AND e.category='WORKER' AND e.reference_id<>'' " +
            "ORDER BY e.reference_id,w.start_minute LIMIT 5001")) {
            p.setDate(1,java.sql.Date.valueOf(day));
            try(ResultSet rs=p.executeQuery()){
                int count=0;
                while(rs.next()){
                    if(++count>5000){
                        issue(result,"作業表確認注意",null,"作業者割当","",
                            "当日の割当が5000件を超えたため、兼務の自動検査は一部のみです。",1);break;
                    }
                    String id=rs.getString(1);
                    byWorker.computeIfAbsent(id,k->new ArrayList<>())
                        .add(new WorkerBar(rs.getLong(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getInt(6),rs.getInt(7)));
                }
            }
        }
        int displayed=0;
        for(List<WorkerBar> rows:byWorker.values()){
            rows.sort(Comparator.comparingInt(WorkerBar::start));
            for(int i=0;i<rows.size();i++)for(int j=i+1;j<rows.size()&&rows.get(j).start()<rows.get(i).end();j++){
                WorkerBar a=rows.get(i),b=rows.get(j);
                if(a.planId()==b.planId())continue;
                issue(result,"作業者同時割当注意",Long.toString(a.planId()),a.plan(),a.machine(),
                    a.label()+"さんが「"+b.plan()+"」("+b.machine()+") にも同時刻に割当。兼務可否を確認してください。",1);
                if(++displayed>=80)return; // 大量の組合せによる通知の氾濫を防ぐ
            }
        }
    }
    private static void issue(List<Map<String,Object>> result,String type,String planId,String name,String machine,String detail,int priority){
        Map<String,Object> row=new LinkedHashMap<>(); row.put("type",type);row.put("plan_id",planId);
        row.put("name",name);row.put("machine",machine);row.put("detail",detail);
        // 警告は原因だけでなく、担当者が次に取れる操作を明記する。案内からDB更新は行わない。
        String action=switch(type){
            case "休日・非稼働矛盾" -> "工程表で稼働枠の補正案を確認";
            case "設備停止衝突" -> "停止予定・代替設備を確認";
            case "納期遅れ" -> "納期と計画順序を確認";
            case "納期接近" -> "納期と計画順序を確認";
            case "手配No.未設定" -> "工程表で手配No.を入力";
            case "計画日時未設定" -> "工程表で開始・完了日時を確認";
            case "開始予定超過" -> "工程表で開始状況を確認";
            case "完了予定超過" -> "工程表で完了状況を確認";
            case "実績遅れ" -> "日報と残工数を確認";
            case "未照合日報" -> "工程表で手配No.を確認";
            case "作業者同時割当注意" -> "作業表で兼務状況を確認";
            case "作業表確認注意" -> "作業表のDB設定を確認";
            default -> "連携状態を確認";
        };
        row.put("action",action);row.put("priority",priority);result.add(row);
    }

    /** 設備適合は管理者の明示登録に限定。設備空き枠だけでは成形可能と断定しない。 */
    public void saveEligibility(Connection c,String item,String machine,String cycle,String cavities,String actor)throws SQLException {
        long itemId=id(item);String m=safe(machine,255);
        BigDecimal csec, cavitiesCount;
        try { csec=Inputs.decimal(cycle,2,"0.01","36000"); cavitiesCount=Inputs.decimal(cavities,0,"1","10000"); }
        catch(RuntimeException ex){throw new IllegalArgumentException("ｻｲｸﾙ秒は0.01～36000（小数2桁まで）、取り数は1～10000の整数で入力してください。");}
        if(m.isBlank())throw new IllegalArgumentException("設備を選択してください。");
        try(var p=c.prepareStatement("SELECT 1 FROM item_masters WHERE id=? AND deleted=0")){
            p.setLong(1,itemId);try(var rs=p.executeQuery()) { if(!rs.next()) throw new IllegalArgumentException("品目が存在しません。"); }
        }
        try(var p=c.prepareStatement("SELECT 1 FROM machines WHERE code=? AND deleted=0")){
            p.setString(1,m);try(var rs=p.executeQuery()) { if(!rs.next()) throw new IllegalArgumentException("設備が存在しません。"); }
        }
        try(var p=c.prepareStatement("INSERT INTO planning_machine_eligibility(item_id,machine_code,verified_cycle_seconds,verified_cavities,verified_by) " +
                "VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE verified_cycle_seconds=VALUES(verified_cycle_seconds)," +
                "verified_cavities=VALUES(verified_cavities),verified_by=VALUES(verified_by),verified_at=NOW()")){
            p.setLong(1,itemId);p.setString(2,m);p.setBigDecimal(3,csec);p.setBigDecimal(4,cavitiesCount);
            p.setString(5,actor);p.executeUpdate();
        }
    }
    public List<Map<String,Object>> alternatives(Connection c,long planId) throws Exception {
        Map<String,String> selected=dao.find(c,PLAN,planId);
        if(selected.get("item_id")==null||selected.get("item_id").isBlank())return List.of();
        LocalDateTime from=begin(selected),to=ending(selected);
        if(from==null||to==null||!to.isAfter(from))throw new IllegalArgumentException("計画の開始・完了日時を入力してください。");
        BigDecimal required=decimal(selected.get("required_quantity"));
        if(required.signum()<=0)throw new IllegalArgumentException("必要数量を設定してから候補を調べてください。");
        List<Map<String,Object>> results=new ArrayList<>();
        try(var p=c.prepareStatement("SELECT e.machine_code,e.verified_cycle_seconds,e.verified_cavities " +
                "FROM planning_machine_eligibility e JOIN machines m ON m.code=e.machine_code " +
                "WHERE e.item_id=? AND m.deleted=0 AND e.machine_code<>? ORDER BY e.machine_code LIMIT 100")){
            p.setLong(1,id(selected.get("item_id")));p.setString(2,selected.get("machine_code"));
            try(var rs=p.executeQuery()) { while(rs.next()) {
                String machine=rs.getString(1);
                BigDecimal cycle=rs.getBigDecimal(2),cavities=rs.getBigDecimal(3);
                if(cycle==null||cavities==null||cycle.signum()<=0||cavities.signum()<=0)continue;
                // 実機で確認されたｻｲｸﾙ秒と取り数から純成形工数を算出（型替え等は含まない）。
                long minutes=estimateMoldingMinutes(required,cycle,cavities);
                if(minutes<1||minutes>31L*24*60)continue;
                // 設備固有の稼働ｶﾚﾝﾀﾞｰで終了まで積算する。暦上の経過=実工数とは限らない。
                var slot=findFree(c,machine,from,minutes,planId,selected);
                if(slot==null)continue;
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("machine",machine);row.put("start",slot.start().toString());row.put("end",slot.end().toString());
                row.put("cycleSeconds",cycle);row.put("cavities",cavities);row.put("processMinutes",minutes);
                row.put("stoppedMinutes",slot.stoppedMinutes());
                row.put("waitingMinutes",Math.max(0,ChronoUnit.MINUTES.between(from,slot.start())));
                row.put("basis","確認済み設備・ｻｲｸﾙ・取り数から算出した純成形工数。段取り・休憩等は別途確認");results.add(row);
            } }
        }
        results.sort(Comparator.comparing(r->(String)r.get("start")));
        return results;
    }

    /** ｻｲｸﾙ秒×必要数量÷取り数を、端数切り上げで純成形分数に換算する。 */
    public static long estimateMoldingMinutes(BigDecimal quantity,BigDecimal cycle,BigDecimal cavities) {
        if(quantity==null||cycle==null||cavities==null ||
                quantity.signum()<=0||cycle.signum()<=0||cavities.signum()<=0)
            throw new IllegalArgumentException("数量・ｻｲｸﾙ秒・取り数は正数で入力してください。");
        return quantity.multiply(cycle)
                .divide(cavities.multiply(BigDecimal.valueOf(60)),0,java.math.RoundingMode.CEILING)
                .longValueExact();
    }

    /**
     * 代替設備の最短空き枠は保存時と同じ計画別ｶﾚﾝﾀﾞｰを使用する。
     * 他計画と同じ設備の時間占有は全期間で避け、停止予定は実稼働区間との交差だけを避ける。
     * 候補を表示するだけでDBは変更せず、移動先の最終適合・許可は保存前に再検証する。
     */
    private MachineWorkCalendar.Schedule findFree(Connection c,String machine,LocalDateTime preferred,
                                                    long minutes,long currentId,Map<String,String> selected)throws SQLException {
        record Busy(LocalDateTime start,LocalDateTime end,boolean downtime){}
        Map<String,String> candidate=new LinkedHashMap<>(selected);
        candidate.put("machine_code",machine);
        boolean continuous=HolidayPlanService.continuous(candidate);
        boolean downtimeApplied=!continuous;
        String mold=selected.get("mold_code");
        List<Busy> busy=new ArrayList<>();
        try(var p=c.prepareStatement("SELECT start_date,start_time,COALESCE(manual_end_date,calculated_end_date)," +
                "COALESCE(manual_end_time,calculated_end_time) FROM production_plans " +
                "WHERE machine_code=? AND deleted=0 AND id<>?")){
            p.setString(1,machine);p.setLong(2,currentId);
            try(var rs=p.executeQuery()){while(rs.next())if(rs.getDate(1)!=null&&rs.getTime(2)!=null&&rs.getDate(3)!=null&&rs.getTime(4)!=null)
                busy.add(new Busy(rs.getDate(1).toLocalDate().atTime(rs.getTime(2).toLocalTime()),
                        rs.getDate(3).toLocalDate().atTime(rs.getTime(4).toLocalTime()),false));}
        }
        // 連続運転以外では計画別ｶﾚﾝﾀﾞｰが設備停止を差し引くため、候補探索へ重ねない。
        if(!downtimeApplied)try(var p=c.prepareStatement("SELECT start_at,end_at FROM equipment_downtimes WHERE machine_code=?")){
            p.setString(1,machine);
            try(var rs=p.executeQuery()){while(rs.next())busy.add(new Busy(rs.getTimestamp(1).toLocalDateTime(),
                    rs.getTimestamp(2).toLocalDateTime(),true));}
        }
        if(mold!=null&&!mold.isBlank())try(var p=c.prepareStatement(
                "SELECT start_date,start_time,COALESCE(manual_end_date,calculated_end_date)," +
                "COALESCE(manual_end_time,calculated_end_time) FROM production_plans " +
                "WHERE mold_code=? AND deleted=0 AND id<>?")){
            p.setString(1,mold);p.setLong(2,currentId);
            try(var rs=p.executeQuery()){while(rs.next())if(rs.getDate(1)!=null&&rs.getTime(2)!=null&&rs.getDate(3)!=null&&rs.getTime(4)!=null)
                busy.add(new Busy(rs.getDate(1).toLocalDate().atTime(rs.getTime(2).toLocalTime()),
                        rs.getDate(3).toLocalDate().atTime(rs.getTime(4).toLocalTime()),false));}
        }
        busy.sort(Comparator.comparing(Busy::start));
        LocalDateTime cursor=preferred, limit=preferred.plusMonths(6);
        for(int pass=0;pass<1000&&cursor.isBefore(limit);pass++){
            var schedule=PlanningAvailabilityService.schedule(c,candidate,cursor,minutes,continuous);
            if(schedule.end().isAfter(limit))return null;
            LocalDateTime next=null;
            for(var obstacle:busy){
                // 個別ｶﾚﾝﾀﾞｰで停止を控除済みなら、同じ停止を二重に障害扱いしない。
                boolean conflict;
                if(obstacle.downtime()) {
                    conflict=!downtimeApplied&&schedule.running().stream().anyMatch(w->
                            w.start().isBefore(obstacle.end())&&obstacle.start().isBefore(w.end()));
                } else {
                    conflict=schedule.start().isBefore(obstacle.end())&&obstacle.start().isBefore(schedule.end());
                }
                if(conflict && (next==null || obstacle.end().isAfter(next)))next=obstacle.end();
            }
            if(next==null)return schedule;
            if(!next.isAfter(cursor))next=cursor.plusMinutes(1);
            cursor=next;
        }
        return null;
    }

    /** 段取工数を管理者が設定。NULLの条件は短縮見積りに含めない。 */
    public void saveSetupAttribute(Connection c,long planId,String material,String color,String actor)throws Exception{
        dao.find(c,PLAN,planId);
        try(var p=c.prepareStatement("INSERT INTO planning_setup_attributes(plan_id,material_code,color_code,updated_by) VALUES(?,?,?,?) " +
                "ON DUPLICATE KEY UPDATE material_code=VALUES(material_code),color_code=VALUES(color_code),updated_by=VALUES(updated_by)")){
            p.setLong(1,planId);p.setString(2,safe(material,100));p.setString(3,safe(color,100));p.setString(4,actor);p.executeUpdate();
        }
    }
    public void saveStandard(Connection c,String attribute,int minutes,String actor)throws SQLException{
        if(!Set.of("material","color","mold").contains(attribute)||minutes<0||minutes>1440)
            throw new IllegalArgumentException("段取り時間は材料・色・金型の0～1440分で指定してください。");
        try(var p=c.prepareStatement("INSERT INTO planning_setup_standards(attribute_name,change_minutes,updated_by) VALUES(?,?,?) " +
                "ON DUPLICATE KEY UPDATE change_minutes=VALUES(change_minutes),updated_by=VALUES(updated_by)")){
            p.setString(1,attribute);p.setInt(2,minutes);p.setString(3,actor);p.executeUpdate();
        }
    }
    private Map<String,Integer> setupStandards(Connection c)throws SQLException{
        Map<String,Integer> result=new HashMap<>();
        try(var p=c.prepareStatement("SELECT attribute_name,change_minutes FROM planning_setup_standards");var rs=p.executeQuery()) {
            while(rs.next())result.put(rs.getString(1),rs.getInt(2)); }
        return result;
    }
    private Map<String,Map<String,String>> setupAttributes(Connection c)throws SQLException{
        Map<String,Map<String,String>> result=new HashMap<>();
        try(var p=c.prepareStatement("SELECT plan_id,material_code,color_code FROM planning_setup_attributes");var rs=p.executeQuery()) {
            while(rs.next())result.put(rs.getString(1),Map.of("material",string(rs.getString(2)),"color",string(rs.getString(3)))); }
        return result;
    }
    private static String attribute(Map<String,String> p,String key,Map<String,Map<String,String>> attrs){
        if(key.equals("mold"))return string(p.get("mold_code"));
        return attrs.getOrDefault(p.get("id"),Map.of()).getOrDefault(key,"");
    }
    private static int switchMinutes(List<Map<String,String>> plans,Map<String,Integer> standards,Map<String,Map<String,String>> attrs){
        int sum=0;
        for(int i=1;i<plans.size();i++)for(var rule:standards.entrySet()){
            String before=attribute(plans.get(i-1),rule.getKey(),attrs),after=attribute(plans.get(i),rule.getKey(),attrs);
            if(!before.isBlank()&&!after.isBlank()&&!before.equals(after))sum+=rule.getValue();
        }
        return sum;
    }
    /**
     * 比較案と実際の変更案で対象条件が異なると、短縮見込みが誤解を招く。
     * 比較対象を「未来・未着手・実績なし・未固定」の候補に共通化する。
     */
    private List<Map<String,String>> movableSequencePlans(Connection c,String machine)throws SQLException {
        Set<String> blocked=new HashSet<>();
        try(var p=c.prepareStatement("SELECT CAST(plan_id AS CHAR) FROM plan_locks UNION SELECT CAST(plan_id AS CHAR) FROM production_actual_links");
            var rs=p.executeQuery()) {
            while(rs.next())blocked.add(rs.getString(1));
        }
        LocalDateTime now=LocalDateTime.now(JST);
        return plans(c).stream().filter(p->machine.equals(p.get("machine_code")))
                .filter(p->"生産".equals(Objects.toString(p.get("work_type"),"生産")))
                .filter(p->"未着手".equals(p.get("status")))
                .filter(p->begin(p)!=null&&ending(p)!=null&&begin(p).isAfter(now))
                .filter(p->!blocked.contains(p.get("id")))
                .sorted(Comparator.comparing(PlanningService::start)).toList();
    }

    /** 材料・色・金型の基準を持つ場合だけ理論値を比較。実際の短縮を保証しない。 */
    public Map<String,Object> sequenceCompare(Connection c,String machine)throws SQLException{
        String code=safe(machine,255);
        List<Map<String,String>> current=movableSequencePlans(c,code);
        var standards=setupStandards(c);var attrs=setupAttributes(c);
        List<Map<String,String>> grouped=new ArrayList<>(current);
        // 同じ条件を近づける案。製造日や納期への影響があるため、この比較だけでは計画を変更しない。
        grouped.sort(Comparator.comparing((Map<String,String> p)->attribute(p,"material",attrs))
                .thenComparing(p->attribute(p,"color",attrs)).thenComparing(p->attribute(p,"mold",attrs))
                .thenComparing(PlanningService::start));
        Map<String,Object> result=new LinkedHashMap<>();result.put("machine",code);
        result.put("currentMinutes",switchMinutes(current,standards,attrs));
        result.put("proposedMinutes",switchMinutes(grouped,standards,attrs));
        result.put("configured",standards.keySet());result.put("planCount",current.size());
        result.put("proposal",grouped.stream().limit(100).map(p->Map.of("id",p.get("id"),"name",string(p.get("display_name")),"material",attribute(p,"material",attrs),"color",attribute(p,"color",attrs),"mold",attribute(p,"mold",attrs))).toList());
        result.put("notice","材料・色・金型の登録済み条件から計算した理論比較です。納期・設備停止・実際の段取時間の保証ではありません。");
        return result;
    }

    /** 並べ替え案も保存済み工数を優先し、休日・設備ｼﾌﾄで延長する（DB更新なし）。 */
    static MachineWorkCalendar.Schedule sequenceSlot(Connection c,LocalDateTime desired,
            Map<String,String> plan) throws SQLException {
        LocalDateTime previousStart=begin(plan),previousEnd=ending(plan);
        if(previousStart==null||previousEnd==null||!previousEnd.isAfter(previousStart))
            throw new IllegalArgumentException("日時が不正な計画があります。");
        Long work=HolidayPlanService.minutes(plan);
        // 工数がない旧形式だけは、登録済み経過分数を推定工数として使用する。
        long minutes=work!=null?work:ChronoUnit.MINUTES.between(previousStart,previousEnd);
        Map<String,String> candidate=new LinkedHashMap<>(plan);
        candidate.put("start_date",desired.toLocalDate().toString());
        candidate.put("start_time",desired.toLocalTime().toString());
        return PlanningAvailabilityService.schedule(c,candidate,desired,minutes,
                HolidayPlanService.continuous(candidate));
    }

    /** 同一設備の未着手・未固定・実績未紐付けの計画に限定して順序変更案を作る。 */
    public Proposal sequencePreview(Connection c,String machine)throws Exception{
        var current=movableSequencePlans(c,safe(machine,255));
        if(current.size()<2||current.size()>100)throw new IllegalArgumentException("対象は未着手の2～100件にしてください。");
        Set<String> ids=new HashSet<>();for(var p:current)ids.add(p.get("id"));
        // 同じ設備で開始済みや付帯作業が候補の途中に挟まる場合は安全に動かせない。
        LocalDateTime first=begin(current.get(0)),last=ending(current.get(current.size()-1));
        if(last==null)throw new IllegalArgumentException("終了日時を設定してください。");
        for(var p:plans(c))if(machine.equals(p.get("machine_code"))&&!ids.contains(p.get("id"))) {
            var a=begin(p);var b=ending(p);
            if(a!=null&&b!=null&&a.isBefore(last)&&first.isBefore(b))
                throw new IllegalArgumentException("途中に対象外の工程があります。順序は手動で調整してください。");
        }
        try(var p=c.prepareStatement("SELECT 1 FROM plan_locks WHERE plan_id=? UNION SELECT 1 FROM production_actual_links WHERE plan_id=? LIMIT 1")){
            for(var row:current){long pid=id(row.get("id"));p.setLong(1,pid);p.setLong(2,pid);
                try(var rs=p.executeQuery()) { if(rs.next()) throw new IllegalArgumentException("固定済み・日報実績ありの計画は対象外です。"); }
            }
        }
        var attrs=setupAttributes(c);
        List<Map<String,String>> reordered=new ArrayList<>(current);
        reordered.sort(Comparator.comparing((Map<String,String> p)->attribute(p,"material",attrs))
                .thenComparing(p->attribute(p,"color",attrs)).thenComparing(p->attribute(p,"mold",attrs))
                .thenComparing(PlanningService::start));
        // 順序最適化も通常の自動計画と同じ計画別ｶﾚﾝﾀﾞｰを使う。
        // 暦上の経過時間をそのまま加算すると、休日を跨ぐ計画が短縮されてしまう。
        LocalDateTime cursor=first;List<Change> edits=new ArrayList<>();
        for(var row:reordered){
            var scheduled=sequenceSlot(c,cursor,row);
            Map<String,String> after=new LinkedHashMap<>(row);
            after.put("start_date",scheduled.start().toLocalDate().toString());
            after.put("start_time",scheduled.start().toLocalTime().toString());
            after.put("manual_end_date",scheduled.end().toLocalDate().toString());
            after.put("manual_end_time",scheduled.end().toLocalTime().toString());
            if(!Objects.equals(begin(row),scheduled.start()) || !Objects.equals(ending(row),scheduled.end()))
                edits.add(new Change(row,after,false));
            cursor=scheduled.end();
        }
        if(edits.isEmpty())throw new IllegalArgumentException("現在の並びと同じです。変更する必要はありません。");
        // 後続の計画と交差しそうな案も、保存前確認で警告・DB確定時に再検査する。
        return proposal(edits);
    }
    private static Proposal proposal(List<Change> edits){
        return new Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,edits);
    }

    /** 複数案の内容は本番に触れず別ﾃｰﾌﾞﾙへ保持。基準版も一緒に保存する。 */
    public long createScenario(Connection c,String name,String actor)throws Exception{
        String title=safe(name,120);if(title.isBlank())throw new IllegalArgumentException("案の名前を入力してください。");
        // 別案はDBを圧迫しないよう件数と保存ｻｲｽﾞに上限を設ける。
        try(var p=c.prepareStatement("SELECT COUNT(*) FROM planning_scenarios");var rs=p.executeQuery()) {
            if(rs.next()&&rs.getInt(1)>=50)throw new IllegalArgumentException("保存済み計画案が50件に達しました。管理者が整理してください。");
        }
        var all=plans(c);if(all.size()>1000)throw new IllegalArgumentException("計画が1000件を超えるため、別案作成の対象を絞ってください。");
        String data=GSON.toJson(all);
        if(data.length()>5000000)throw new IllegalArgumentException("保存できる計画ﾃﾞｰﾀ量の上限を超えました。");
        try(var p=c.prepareStatement("INSERT INTO planning_scenarios(name,baseline_json,draft_json,created_by) VALUES(?,?,?,?)",Statement.RETURN_GENERATED_KEYS)){
            p.setString(1,title);p.setString(2,data);p.setString(3,data);p.setString(4,actor);p.executeUpdate();
            try(var rs=p.getGeneratedKeys()) { if(rs.next()) return rs.getLong(1); }
        }
        throw new SQLException("計画案の登録IDを取得できません。");
    }
    public List<Map<String,Object>> scenarios(Connection c)throws SQLException{
        List<Map<String,Object>> out=new ArrayList<>();
        try(var p=c.prepareStatement("SELECT id,name,version,created_by,updated_at FROM planning_scenarios ORDER BY updated_at DESC LIMIT 100");var rs=p.executeQuery()) {
            while(rs.next())out.add(Map.of("id",rs.getLong(1),"name",rs.getString(2),"version",rs.getLong(3),"actor",rs.getString(4),"updated",rs.getString(5))); }
        return out;
    }
    public record Scenario(long id,String name,long version,List<Map<String,String>> baseline,List<Map<String,String>> draft){}
    private static final java.lang.reflect.Type PLAN_LIST=new TypeToken<List<Map<String,String>>>(){}.getType();
    public Scenario scenario(Connection c,long scenarioId)throws SQLException{
        try(var p=c.prepareStatement("SELECT name,version,baseline_json,draft_json FROM planning_scenarios WHERE id=?")){
            p.setLong(1,scenarioId);try(var rs=p.executeQuery()) { if(rs.next()){
                List<Map<String,String>> base=GSON.fromJson(rs.getString(3),PLAN_LIST),draft=GSON.fromJson(rs.getString(4),PLAN_LIST);
                if(base==null||draft==null)throw new IllegalArgumentException("計画案ﾃﾞｰﾀが壊れています。");
                return new Scenario(scenarioId,rs.getString(1),rs.getLong(2),base,draft);
            } }
        }
        throw new IllegalArgumentException("計画案が見つかりません。");
    }
    public void editScenario(Connection c,long sid,long version,long planId,String machine,LocalDateTime start,LocalDateTime end)throws Exception{
        if(!end.isAfter(start)||ChronoUnit.DAYS.between(start,end)>365)throw new IllegalArgumentException("日時の前後関係を確認してください。");
        Scenario sc=scenario(c,sid);
        if(sc.version()!=version)throw new IllegalArgumentException("別の担当者が案を更新しました。読込し直してください。");
        String machineCode=safe(machine,255);if(machineCode.isBlank())throw new IllegalArgumentException("設備を指定してください。");
        try(var p=c.prepareStatement("SELECT 1 FROM machines WHERE code=? AND deleted=0")){
            p.setString(1,machineCode);try(var rs=p.executeQuery()) { if(!rs.next()) throw new IllegalArgumentException("設備がありません。"); }
        }
        // 別案では日時と設備だけを変える。実績の紐付け、完了、数量は編集不可。
        boolean found=false;
        for(var row:sc.draft())if(string(planId).equals(row.get("id"))){
            if(!"未着手".equals(row.get("status")))throw new IllegalArgumentException("別案の編集対象は未着手計画のみです。");
            row.put("machine_code",machineCode);row.put("start_date",start.toLocalDate().toString());row.put("start_time",start.toLocalTime().toString());
            row.put("manual_end_date",end.toLocalDate().toString());row.put("manual_end_time",end.toLocalTime().toString());
            row.put("manual_hours",BigDecimal.valueOf(ChronoUnit.MINUTES.between(start,end)).divide(BigDecimal.valueOf(60),6,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
            found=true;break;
        }
        if(!found)throw new IllegalArgumentException("対象計画が案に含まれません。");
        try(var p=c.prepareStatement("UPDATE planning_scenarios SET draft_json=?,version=version+1 WHERE id=? AND version=?")){
            p.setString(1,GSON.toJson(sc.draft()));p.setLong(2,sid);p.setLong(3,version);
            if(p.executeUpdate()!=1)throw new IllegalArgumentException("別案が更新されています。再読込してください。");
        }
    }
    public static Map<String,Object> metrics(List<Map<String,String>> values){
        LocalDate today=LocalDate.now(JST);LocalDateTime from=today.atStartOfDay(),to=from.plusDays(30);
        int overdue=0,overlap=0;long activeMinutes=0;
        for(int i=0;i<values.size();i++){
            var p=values.get(i);if("完了".equals(p.get("status")))continue;
            LocalDate due=date(p.get("due_date"));LocalDateTime end=ending(p),start=begin(p);
            if(due!=null&&end!=null&&end.toLocalDate().isAfter(due))overdue++;
            if(start!=null&&end!=null){LocalDateTime a=start.isAfter(from)?start:from,b=end.isBefore(to)?end:to;
                if(a.isBefore(b))activeMinutes+=ChronoUnit.MINUTES.between(a,b);
                for(int j=0;j<i;j++){
                    var other=values.get(j);LocalDateTime oa=begin(other),ob=ending(other);
                    if(Objects.equals(p.get("machine_code"),other.get("machine_code"))&&oa!=null&&ob!=null&&start.isBefore(ob)&&oa.isBefore(end))overlap++;
                }
            }
        }
        return Map.of("overdue",overdue,"loadHours",Math.round(activeMinutes/60d*10d)/10d,"overlap",overlap);
    }
    public Map<String,Object> compareScenarios(Connection c)throws Exception{
        List<Map<String,Object>> rows=new ArrayList<>();
        for(var s:scenarios(c)){
            Scenario sc=scenario(c,((Number)s.get("id")).longValue());
            Map<String,Object> r=new LinkedHashMap<>(s);r.putAll(metrics(sc.draft()));rows.add(r);
        }
        return Map.of("actual",metrics(plans(c)),"scenarios",rows);
    }
    public Proposal scenarioPreview(Connection c,long scenarioId)throws Exception{
        Scenario sc=scenario(c,scenarioId);List<Change> changes=new ArrayList<>();
        Map<String,Map<String,String>> bases=new HashMap<>();for(var row:sc.baseline())bases.put(row.get("id"),row);
        for(var draft:sc.draft()){
            var base=bases.get(draft.get("id"));if(base==null||base.equals(draft))continue;
            long planId=id(draft.get("id"));Map<String,String> current=dao.find(c,PLAN,planId);
            if(!Objects.equals(base.get("version"),current.get("version")))
                throw new IllegalArgumentException("本番計画 #"+planId+" が更新されています。新しい案を作成してください。");
            Map<String,String> after=new LinkedHashMap<>(current);
            for(String field:List.of("machine_code","start_date","start_time","manual_end_date","manual_end_time","manual_hours"))
                after.put(field,draft.get(field));
            PlanningService.validateInterval(after);
            changes.add(new Change(current,after,false));
            if(changes.size()>100)throw new IllegalArgumentException("一度に確定できる変更は100件までです。");
        }
        if(changes.isEmpty())throw new IllegalArgumentException("本番計画との変更差分がありません。");
        return proposal(changes);
    }

    /** ﾒﾓは設備ｺｰﾄﾞと当日で検索できるよう管理。閲覧対象は当日のみ。 */
    public List<Map<String,Object>> todayNotes(Connection c)throws SQLException{
        List<Map<String,Object>> out=new ArrayList<>();
        try(var p=c.prepareStatement("SELECT id,machine_code,plan_id,shift_name,content,resolved,entered_by,created_at " +
                "FROM planning_handoff_notes WHERE target_date=? ORDER BY resolved,created_at DESC LIMIT 300")){
            p.setDate(1,java.sql.Date.valueOf(LocalDate.now(JST)));
            try(var rs=p.executeQuery()) { while(rs.next()){
                Map<String,Object> row=new LinkedHashMap<>();row.put("id",rs.getLong(1));row.put("machine",rs.getString(2));
                row.put("plan_id",rs.getObject(3));row.put("shift",rs.getString(4));row.put("content",rs.getString(5));
                row.put("resolved",rs.getBoolean(6));row.put("author",rs.getString(7));row.put("created",rs.getString(8));out.add(row);
            } }
        }
        return out;
    }
    public void addNote(Connection c,String machine,String planId,String shift,String text,String actor)throws Exception{
        String m=safe(machine,255),s=safe(shift,30),memo=safe(text,800);
        if(m.isBlank()||memo.isBlank())throw new IllegalArgumentException("設備とﾒﾓを入力してください。");
        if(!Set.of("日勤","夜勤","その他").contains(s))throw new IllegalArgumentException("引継ぎｼﾌﾄが不正です。");
        Long pid=planId==null||planId.isBlank()?null:id(planId);
        if(pid!=null){Map<String,String> p=dao.find(c,PLAN,pid);if(!m.equals(p.get("machine_code")))throw new IllegalArgumentException("計画と設備が一致しません。");}
        try(var p=c.prepareStatement("INSERT INTO planning_handoff_notes(target_date,machine_code,plan_id,shift_name,content,entered_by) VALUES(?,?,?,?,?,?)")){
            p.setDate(1,java.sql.Date.valueOf(LocalDate.now(JST)));p.setString(2,m);
            if(pid==null)p.setNull(3,Types.BIGINT);else p.setLong(3,pid);
            p.setString(4,s);p.setString(5,memo);p.setString(6,actor);p.executeUpdate();
        }
    }
    public void resolveNote(Connection c,long noteId)throws SQLException{
        try(var p=c.prepareStatement("UPDATE planning_handoff_notes SET resolved=1 WHERE id=? AND target_date=?")){
            p.setLong(1,noteId);p.setDate(2,java.sql.Date.valueOf(LocalDate.now(JST)));
            if(p.executeUpdate()!=1)throw new IllegalArgumentException("本日の引継ぎﾒﾓがありません。");
        }
    }
}
