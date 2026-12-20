package service;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import com.google.gson.Gson;
import dao.RecordDAO;
import dao.FactoryMasterDAO;
import model.*;
import model.PlanningEdit.*;
import util.*;

/** 工程表の即時計算と一括編集を担当する。ﾌﾟﾚﾋﾞｭｰ中はDBを更新しない。 */
public final class PlanningService {
    private static final Entity PLAN = Entity.byRoute("Plans");
    private final RecordDAO dao = new RecordDAO();

    /**
     * 登録・編集時の入力値を正規化し、必要な場合のみ工数を再計算する。
     * 計算結果はｸﾗｲｱﾝﾄ送信値を信用せず、ｻｰﾊﾞｰの既存ﾙｰﾙを使用する。
     */
    public Map<String, String> prepare(Connection c, Map<String, String> raw, boolean calculate) throws Exception {
        String original = raw.get("id");
        Map<String,String> existing = original == null || original.isBlank() ? null : dao.find(c, PLAN, Inputs.id(original));
        boolean auto = MasterPlanInput.auto(raw, existing);
        Map<String,String> input = new LinkedHashMap<>(raw);
        String partId = Inputs.normalize(raw.get("factory_part_id"));
        if (auto && partId.isEmpty())
            throw new IllegalArgumentException("生産計画は品目ﾏｽﾀから品目を選択してください。");
        if (!partId.isEmpty()) {
            var item = new FactoryMasterDAO().find(FactoryMaster.of("Items"), Inputs.id(partId));
            if (auto) MasterPlanInput.applyMaster(input,item);
        }
        Map<String, String> values = Inputs.validate(PLAN, input);
        // 保存済み計画の個別非稼働時間・日別調整は計画IDで引く。
        // 入力ﾌｨｰﾙﾄﾞの検証後にDBで確認済みのIDを戻し、確認画面と確定時で同じ稼働枠を使う。
        if (existing != null) values.put("id", existing.get("id"));
        if (existing == null && raw.get("copyFrom") != null && !raw.get("copyFrom").isBlank())
            existing = dao.find(c, PLAN, Inputs.id(raw.get("copyFrom")));
        if (existing != null && !auto) {
            for (var f : PLAN.fields())
                if (f.type().equals("calculated")) values.put(f.name(), existing.get(f.name()));
        }
        if (auto) {
            if (start(values)==null) throw new IllegalArgumentException("開始日・開始時刻を入力してください。");
            values.put("calculated_hours",Long.toString(MasterPlanInput.hours(values)));
            if (values.get("status")==null) values.put("status","未着手");
            HolidayPlanService.apply(c,values,true);
        } else if (calculate) {
            if (!"生産".equals(values.get("work_type")))
                throw new IllegalArgumentException("付帯作業は手動工数・完了日時を指定して保存してください。");
            if (values.get("start_date") == null || values.get("start_time") == null)
                throw new IllegalArgumentException("開始日・開始時刻を入力してください。");
            // 新規の自動計算は原則未着手。保存済みの状態とﾕｰｻﾞｰ指定は保持する。
            if ((raw.get("id") == null || raw.get("id").isBlank()) &&
                    (values.get("status") == null || values.get("status").isBlank()))
                values.put("status", "未着手");
            // 旧VBAの日付と年を無視する休日計算を通さず、工数だけを算出して共通ｶﾚﾝﾀﾞｰへ渡す。
            // 手動工数・完了日時は保持し、曜日標準・時間帯停止の結果だけを終了候補へ反映する。
            if(CompatibilityCalculator.number(values,"manual_hours")==null)
                values.put("calculated_hours",Long.toString(CompatibilityCalculator.hours(
                        CompatibilityCalculator.number(values,"cycle_seconds"),
                        CompatibilityCalculator.number(values,"required_quantity"),
                        CompatibilityCalculator.number(values,"cavities"))));
            HolidayPlanService.apply(c, values, true);
        }
        // 計算しない操作でも、担当者が明示して補正を選択した場合だけ日時を変更する。
        if (!auto && !calculate && "true".equals(raw.get("adjustHoliday")))
            HolidayPlanService.apply(c, values, true);
        validateInterval(values);
        return values;
    }

    /** 手動日付・手動時刻をそれぞれ優先した実効日時で逆転を防止する。 */
    public static void validateInterval(Map<String, String> p) {
        LocalDateTime start = start(p), end = end(p);
        if (start != null && end != null && end.isBefore(start))
            throw new IllegalArgumentException("完了日時は開始日時以降を指定してください。");
        // 付帯作業は計画数・ｻｲｸﾙではなく、指定した実作業時間で予約する。
        if (!"生産".equals(p.getOrDefault("work_type", "生産"))) {
            if (start == null || end == null || p.get("manual_end_date") == null || p.get("manual_end_time") == null)
                throw new IllegalArgumentException("付帯作業は開始日時と手動完了日時を指定してください。");
            try {
                var hours = new java.math.BigDecimal(Objects.requireNonNull(p.get("manual_hours"))).longValueExact();
                if (hours < 1 || hours > 168 || start.plusHours(hours).isAfter(end))
                    throw new IllegalArgumentException("付帯作業の工数は1～168時間、完了日時は必要工数以上の時間を確保してください。");
            } catch (NumberFormatException | ArithmeticException | NullPointerException ex) {
                throw new IllegalArgumentException("付帯作業の工数は1～168時間の整数で入力してください。");
            }
        }
    }

    /** 開始日・時刻の両方がある場合だけ日時を返す。未設定は0時へ暗黙補完しない。 */
    public static LocalDateTime start(Map<String, String> p) {
        return timestamp(p.get("start_date"), p.get("start_time"));
    }

    /** 手動完了日・時刻を個別に優先し、画面と同じ実効終了日時を返す。 */
    public static LocalDateTime end(Map<String, String> p) {
        return timestamp(CompatibilityCalculator.effective(p, "manual_end_date", "calculated_end_date"),
                CompatibilityCalculator.effective(p, "manual_end_time", "calculated_end_time"));
    }

    private static LocalDateTime timestamp(String d, String t) {
        return d == null || d.isBlank() || t == null || t.isBlank()
                ? null
                : LocalDateTime.of(LocalDate.parse(d), LocalTime.parse(t));
    }

    /**
     * 日付・時刻のﾍﾟｱを一箇所で設定する。
     * 日程移動と工数変更で同じ日付分解処理を使い、日またぎの書き漏れを防止する。
     */
    private static void putDateTime(Map<String, String> plan, String dateField, String timeField, LocalDateTime value) {
        plan.put(dateField, value.toLocalDate().toString());
        plan.put(timeField, value.toLocalTime().toString());
    }

    /** 一括日程移動は保存済みの期間を維持する。互換再計算とは別操作として明示する。 */
    public static Map<String, String> shifted(Map<String, String> old, long hours) {
        if (hours < -87600 || hours > 87600)
            throw new IllegalArgumentException("移動量は10年以内です。");
        if (start(old) == null)
            throw new IllegalArgumentException("開始日時が未設定の計画は移動できません。");
        var p = new LinkedHashMap<>(old);
        LocalDateTime from = start(old).plusHours(hours), to = end(old);
        putDateTime(p, "start_date", "start_time", from);
        if (to != null) {
            to = to.plusHours(hours);
            // 日付だけ/時刻だけの手動指定でも、移動後の実効日時を一致させる。
            boolean manual = p.get("manual_end_date") != null || p.get("manual_end_time") != null;
            putDateTime(p, manual ? "manual_end_date" : "calculated_end_date",
                    manual ? "manual_end_time" : "calculated_end_time", to);
        }
        validateInterval(p);
        return p;
    }

    /** 工数変更は実効終了日時まで含めて手動値を更新し、計算済みの記録を破壊しない。 */
    public static Map<String,String> resized(Map<String,String> old, long hours) {
        boolean production = old.get("work_type") == null || "生産".equals(old.get("work_type"));
        if (hours < 1 || hours > (production ? 8760 : 168))
            throw new IllegalArgumentException("生産は1～8760時間、付帯作業は1～168時間で指定してください。");
        var begin = start(old);
        if (begin == null) throw new IllegalArgumentException("開始日時を設定してから工数を変更してください。");
        var finish = begin.plusHours(hours);
        var next = new LinkedHashMap<>(old);
        next.put("manual_hours", Long.toString(hours));
        putDateTime(next, "manual_end_date", "manual_end_time", finish);
        validateInterval(next);
        return next;
    }

    /** 選択順で順次配置する。非選択計画との重複はﾌﾟﾚﾋﾞｭｰ警告で確認できる。 */
    public Proposal proposal(List<Map<String, String>> selection, String operation, String argument) throws Exception {
        if (selection == null || selection.isEmpty() || selection.size() > 100)
            throw new IllegalArgumentException("1～100件の計画を選択してください。");
        Set<String> ids = new HashSet<>();
        List<Change> changes = new ArrayList<>();
        LocalDateTime cursor = "sequence".equals(operation) ? LocalDateTime.parse(argument) : null;
        if (cursor != null && (cursor.getMinute() != 0 || cursor.getSecond() != 0))
            throw new IllegalArgumentException("順次配置の開始は1時間単位です。");
        // 設備変更先は画面入力だけを信用しない。共通設備ﾏｽﾀの当該工場・区分のみ許可する。
        final Map<?, ?> relocation = "relocate".equals(operation)
                ? new Gson().fromJson(argument, Map.class) : null;
        if ("relocate".equals(operation) && relocation == null)
            throw new IllegalArgumentException("移動先設備の指定が不正です。");
        final String moveMachine = relocation == null ? null : Objects.toString(relocation.get("machine"), "");
        final long moveHours;
        if (relocation != null) {
            if (selection.size() != 1 || moveMachine.isBlank() || moveMachine.length() > 255)
                throw new IllegalArgumentException("移動先設備の指定が不正です。");
            Inputs.safe(moveMachine);
            try { moveHours = Long.parseLong(Objects.toString(relocation.get("hours"), "")); }
            catch (NumberFormatException ex) { throw new IllegalArgumentException("移動時間が不正です。"); }
            if (moveHours < -87600 || moveHours > 87600)
                throw new IllegalArgumentException("移動量は10年以内です。");
        } else moveHours = 0;
        // ﾄﾞﾗｯｸﾞ先の候補が休日明け08:30等でも、整数時間差に丸めず日時をそのまま保持する。
        final LocalDateTime relocatedStart = relocation != null && relocation.get("startAt") != null
                ? LocalDateTime.parse(relocation.get("startAt").toString()) : null;
        Set<String> permittedMachines = relocation == null ? Set.of() :
                new FactoryMasterDAO().machines().stream().map(m -> m.get("code")).collect(java.util.stream.Collectors.toSet());
        try (Connection c = Database.open()) {
            String sequenceMachine = null;
            for (var chosen : selection) {
                if (!ids.add(chosen.get("id")))
                    throw new IllegalArgumentException("同じ計画を複数選択できません。");
                var old = dao.find(c, PLAN, Inputs.id(chosen.get("id")));
                if (!Objects.equals(old.get("version"), chosen.get("version")))
                    throw new IllegalArgumentException("選択後に更新された計画があります。再読込してください。");
                Map<String, String> next = new LinkedHashMap<>(old);
                switch (operation) {
                    case "colors" -> {
                        Map<?,?> colors = new Gson().fromJson(argument,Map.class);
                        if (colors == null) throw new IllegalArgumentException("色の指定が不正です。");
                        next.put("left_color",PlanningGroupService.color(Objects.toString(colors.get("leftColor"),"")));
                        next.put("bar_color",PlanningGroupService.color(Objects.toString(colors.get("barColor"),"")));
                    }
                    case "group" -> {
                        // 複数選択の所属変更は計画日時・手配番号を変更せず、通常の差分確認へ渡す。
                        if (argument == null || argument.isBlank()) next.put("group_id", null);
                        else {
                            var group = PlanningGroupService.find(c, Inputs.id(argument));
                            next.put("group_id", group.get("id"));
                            if (group.get("due_date") != null) next.put("due_date", group.get("due_date"));
                            if (group.get("left_color") != null) next.put("left_color", group.get("left_color"));
                            if (group.get("bar_color") != null) next.put("bar_color", group.get("bar_color"));
                        }
                    }
                    case "status" -> {
                        if (!Inputs.STATUSES.contains(argument))
                            throw new IllegalArgumentException("状態が不正です。");
                        next.put("status", argument);
                    }
                    case "shift" -> {
                        next = shifted(old, Long.parseLong(argument));
                        if (HolidayPlanService.minutes(next)!=null)
                            HolidayPlanService.apply(c,next,true);
                    }
                    case "relocate" -> {
                        if (!permittedMachines.contains(moveMachine) && !moveMachine.equals(old.get("machine_code")))
                            throw new IllegalArgumentException("移動先設備が当該工場の設備ﾏｽﾀにありません。");
                        next = shifted(old, moveHours);
                        next.put("machine_code", moveMachine);
                        if (relocatedStart != null) {
                            next.put("start_date", relocatedStart.toLocalDate().toString());
                            next.put("start_time", relocatedStart.toLocalTime().toString());
                        }
                        if (HolidayPlanService.minutes(next)==null)
                            throw new IllegalArgumentException("稼働工数を確認してから移動してください。");
                        // 生産・付帯作業とも移動後の実工数から休日を考慮した完了日時へ再計算。
                        HolidayPlanService.apply(c,next,true);
                    }
                    case "duration" -> {
                        try { next = resized(old, Long.parseLong(argument)); }
                        catch (NumberFormatException ex) { throw new IllegalArgumentException("工数は整数時間で指定してください。"); }
                        if (HolidayPlanService.minutes(next)!=null)
                            HolidayPlanService.apply(c,next,true);
                    }
                    case "sequence" -> {
                        if (sequenceMachine == null)
                            sequenceMachine = old.get("machine_code");
                        if (!sequenceMachine.equals(old.get("machine_code")))
                            throw new IllegalArgumentException("順次配置は同じ設備の計画を選択してください。");
                        if (start(old) == null || end(old) == null)
                            throw new IllegalArgumentException("順次配置には開始・完了日時が必要です。");
                        // 選択順の次工程は前工程の終了から開始し、休日・設備非稼働を共通ｶﾚﾝﾀﾞｰで避ける。
                        next.put("start_date", cursor.toLocalDate().toString());
                        next.put("start_time", cursor.toLocalTime().toString());
                        if (HolidayPlanService.minutes(next) != null) HolidayPlanService.apply(c,next,true);
                        else {
                            // 工数未設定の旧計画は従来の実経過時間を維持し、分単位のずれを防ぐ。
                            LocalDateTime finish = cursor.plus(java.time.Duration.between(start(old),end(old)));
                            boolean manual = old.get("manual_end_date") != null || old.get("manual_end_time") != null;
                            putDateTime(next,manual?"manual_end_date":"calculated_end_date",
                                    manual?"manual_end_time":"calculated_end_time",finish);
                        }
                        cursor = end(next);
                    }
                    case "calculate" -> next = prepare(c, old, true);
                    case "delete" -> {
                    }
                    default -> throw new IllegalArgumentException("一括操作が不正です。");
                }
                if (!"delete".equals(operation)) validateInterval(next);
                changes.add(new Change(old, next, "delete".equals(operation)));
                if ("relocate".equals(operation)) {
                    // 設備をまたぐ移動でも、設備別L/Rの相手は元設備を保って同じ時間だけ動かす。
                    String partnerId=LrPlanningService.pairedPlanId(c,old.get("id"));
                    if(partnerId!=null) {
                        Map<String,String> partner=dao.find(c,PLAN,Inputs.id(partnerId));
                        if(moveMachine.equals(partner.get("machine_code")))
                            throw new IllegalArgumentException("L/R別設備の相手と同じ設備には移動できません。設備を選び直してください。");
                        if(AdvancedPlanningService.isProtected(partner) || start(partner)==null || end(partner)==null)
                            throw new IllegalArgumentException("L/Rの相手計画は移動できません。状態と日時を確認してください。");
                        long delta=java.time.temporal.ChronoUnit.MINUTES.between(start(old),start(next));
                        Map<String,String> moved=new LinkedHashMap<>(partner);
                        putDateTime(moved,"start_date","start_time",start(partner).plusMinutes(delta));
                        relocateEnd(c,partner,moved,start(moved));
                        changes.add(new Change(partner,moved,false));
                    }
                }
            }
            // 一括時間移動も設備別L/Rの片側だけを残さない。順次配置は設備単位のため組合せを対象外とする。
            if("shift".equals(operation) || "sequence".equals(operation)) {
                for(Change change:List.copyOf(changes)) {
                    String partnerId=LrPlanningService.pairedPlanId(c,change.before().get("id"));
                    if(partnerId==null)continue;
                    if("sequence".equals(operation))
                        throw new IllegalArgumentException("L/Rｾｯﾄは順次配置できません。ｶﾞﾝﾄのﾄﾞﾗｯｸﾞで組合せごと移動してください。");
                    if(!ids.add(partnerId))continue;
                    Map<String,String> partner=dao.find(c,PLAN,Inputs.id(partnerId));
                    Map<String,String> moved=shifted(partner,Long.parseLong(argument));
                    if(HolidayPlanService.minutes(moved)!=null)HolidayPlanService.apply(c,moved,true);
                    validateInterval(moved);
                    changes.add(new Change(partner,moved,false));
                    if(changes.size()>100)
                        throw new IllegalArgumentException("一括移動はL/Rの相手を含め100件以内です。");
                }
            }
        }
        return new Proposal(UUID.randomUUID().toString(), System.currentTimeMillis() + 600000, changes);
    }

    /** 日別の工数変更を一旦DB取引内で試し、計画終了の差分だけ返して必ずﾛｰﾙﾊﾞｯｸする。 */
    public Proposal dayOverride(String idText,String versionText,String dateText,String minutesText) throws Exception {
        long id=Inputs.id(idText),version=Inputs.id(versionText);
        LocalDate day;
        try {day=LocalDate.parse(Objects.requireNonNull(dateText));}
        catch(Exception ex){throw new IllegalArgumentException("調整する稼働日を確認してください。");}
        String requested=Objects.toString(minutesText,"").trim();
        if(!requested.isEmpty()) {
            try {int amount=Integer.parseInt(requested);if(amount<0||amount>1440)throw new NumberFormatException();}
            catch(NumberFormatException ex){throw new IllegalArgumentException("日別稼働時間は0～24時間の分数で指定してください。");}
        }
        try(Connection c=Database.open()) {
            c.setAutoCommit(false);
            try {
                Map<String,String> old=dao.find(c,PLAN,id);
                if(!Long.toString(version).equals(old.get("version")))throw new IllegalArgumentException("計画が更新されています。再読込してください。");
                if(AdvancedPlanningService.isProtected(old))throw new IllegalArgumentException("着手済み・固定済み計画の日別稼働時間は変更できません。");
                if(start(old)==null||end(old)==null||HolidayPlanService.minutes(old)==null)
                    throw new IllegalArgumentException("日別調整には開始・完了日時と必要工数が必要です。");
                LocalDateTime dayStart=day.atTime(8,30);
                if(!dayStart.isBefore(end(old)) ||
                        !dayStart.plusDays(1).isAfter(start(old)))
                    throw new IllegalArgumentException("計画期間に含まれる稼働日を選択してください。");
                String previous=dailyOverride(c,id,day);
                applyDailyOverride(c,id,day,requested,"PREVIEW");
                Map<String,String> next=new LinkedHashMap<>(old);
                HolidayPlanService.apply(c,next,true);
                next.put("_daily_override_date",day.toString());
                next.put("_daily_override_minutes",requested);
                next.put("_daily_override_previous",Objects.toString(previous,""));
                validateInterval(next);
                return new Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,
                        List.of(new Change(old,next,false)));
            } finally {c.rollback();}
        }
    }

    private static String dailyOverride(Connection c,long planId,LocalDate day) throws SQLException {
        try(var p=c.prepareStatement("SELECT work_minutes FROM planning_daily_overrides WHERE plan_id=? AND work_date=? FOR UPDATE")) {
            p.setLong(1,planId);p.setDate(2,java.sql.Date.valueOf(day));
            try(var rs=p.executeQuery()){return rs.next()?rs.getString(1):null;}
        }
    }

    /** 計画の版ﾛｯｸと日別設定を同じ取引で扱う。取消時もこの処理を通す。 */
    private static void applyDailyOverride(Connection c,long planId,LocalDate day,String minutes,String actor) throws SQLException {
        if(minutes.isEmpty()) {
            try(var p=c.prepareStatement("DELETE FROM planning_daily_overrides WHERE plan_id=? AND work_date=?")) {
                p.setLong(1,planId);p.setDate(2,java.sql.Date.valueOf(day));p.executeUpdate();
            }
        } else try(var p=c.prepareStatement("INSERT INTO planning_daily_overrides(plan_id,work_date,work_minutes,updated_by) " +
                "VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE work_minutes=VALUES(work_minutes)," +
                "version=version+1,updated_by=VALUES(updated_by)")) {
            p.setLong(1,planId);p.setDate(2,java.sql.Date.valueOf(day));p.setInt(3,Integer.parseInt(minutes));p.setString(4,actor);p.executeUpdate();
        }
    }

    private static void applyDailyProposal(Connection c,Change change,User user) throws SQLException {
        String date=change.after().get("_daily_override_date");
        if(date==null)return;
        long id=Long.parseLong(change.before().get("id")),version=Long.parseLong(change.before().get("version"));
        try(var p=c.prepareStatement("SELECT version FROM production_plans WHERE id=? AND deleted=0 FOR UPDATE")) {
            p.setLong(1,id);
            try(var rs=p.executeQuery()) {if(!rs.next()||rs.getLong(1)!=version)
                throw new IllegalArgumentException("計画が更新されています。日別調整を再確認してください。");}
        }
        applyDailyOverride(c,id,LocalDate.parse(date),Objects.toString(change.after().get("_daily_override_minutes"),""),user.id());
    }

    /**
     * ｶﾞﾝﾄの同一設備ﾄﾞﾗｯｸﾞ: 元の計画で密着していた後続を連動させる。
     * 空きがある場合も移動後に衝突する範囲だけを繰り下げ、離れた計画は変更しない。
     * ここでは更新しない。確定は通常の差分ﾌﾟﾚﾋﾞｭｰ・楽観ﾛｯｸ・重複検査を通す。
     */
    public Proposal relocateLinked(String selectedId, String selectedVersion, String desiredText) throws Exception {
        return relocateLinked(selectedId, selectedVersion, desiredText, true);
    }

    /** 計画間の空白を維持するかを明示して、同一設備の後続変更案を作成する。 */
    public Proposal relocateLinked(String selectedId, String selectedVersion, String desiredText,
                                   boolean preserveGap) throws Exception {
        Inputs.id(selectedId);
        LocalDateTime desired;
        try { desired = LocalDateTime.parse(Objects.requireNonNull(desiredText)); }
        catch (Exception ex) { throw new IllegalArgumentException("移動先の日時を確認してください。"); }
        if (desired.getSecond() != 0 || desired.getNano() != 0)
            throw new IllegalArgumentException("ｶﾞﾝﾄの移動は1時間単位で指定してください。");
        try (Connection c = Database.open()) {
            List<Map<String,String>> all = dao.list(c, PLAN, "", 0, 10001);
            if (all.size() > 10000) throw new IllegalArgumentException("計画が1万件を超えています。");
            Map<String,String> anchor = all.stream().filter(p -> selectedId.equals(p.get("id"))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("移動する計画が見つかりません。"));
            if (!Objects.equals(anchor.get("version"), selectedVersion))
                throw new IllegalArgumentException("計画が更新されています。最新の情報を確認してください。");
            var a = start(anchor); var b = end(anchor);
            if (a == null || b == null || !b.isAfter(a))
                throw new IllegalArgumentException("開始・終了日時が未設定の計画は移動できません。");
            if (java.time.temporal.ChronoUnit.MINUTES.between(a, desired) % 60 != 0)
                throw new IllegalArgumentException("移動量は1時間単位で指定してください。");
            if (AdvancedPlanningService.isProtected(anchor))
                throw new IllegalArgumentException("進行中・完了済み・停止中の計画は連動移動できません。");
            if (java.time.Duration.between(a, desired).abs().toDays() > 3650)
                throw new IllegalArgumentException("移動量は10年以内にしてください。");
            if (desired.equals(a)) throw new IllegalArgumentException("移動後の日時が元の日時と同じです。");
            var changes = new ArrayList<>(linkedMovement(c, all, anchor, desired, preserveGap));
            // 後続の自動移動先に別のL/Rｾｯﾄがあっても、相手側だけ取り残さない。
            completePairedMovements(c,all,changes,preserveGap);
            AdvancedPlanningService.checkLocks(c, changes);
            // 重複は確定前に設備・時間帯を警告する。自由配置をここで禁止しない。
            return new Proposal(UUID.randomUUID().toString(), System.currentTimeMillis() + 600000, changes);
        }
    }

    /** 片側の移動とその設備の後続補正を、保存前の差分として組み立てる。 */
    private List<Change> linkedMovement(Connection c, List<Map<String,String>> all,
                                        Map<String,String> anchor, LocalDateTime desired,
                                        boolean preserveGap) throws Exception {
            String selectedId=anchor.get("id");
            LocalDateTime a=start(anchor), b=end(anchor);
            var ordered = all.stream().filter(p -> Objects.equals(anchor.get("machine_code"), p.get("machine_code")))
                    .filter(p -> start(p) != null && end(p) != null && end(p).isAfter(start(p)))
                    .sorted(Comparator.comparing(PlanningService::start)
                            .thenComparingLong(p -> Long.parseLong(p.get("id")))).toList();
            int index = -1;
            for (int i = 0; i < ordered.size(); i++)
                if (selectedId.equals(ordered.get(i).get("id"))) { index = i; break; }
            if (index < 0) throw new IllegalArgumentException("移動する計画が見つかりません。");
            // 先行計画への割込みも許可し、実際の重複時間は共通の保存確認で示す。
            var changes = new ArrayList<Change>();
            Map<String,String> moved = new LinkedHashMap<>(anchor);
            putDateTime(moved, "start_date", "start_time", desired);
            relocateEnd(c, anchor, moved, desired);
            changes.add(new Change(anchor, moved, false));
            LocalDateTime oldEnd = b;
            LocalDateTime newEnd = end(moved);
            long previousDelta = java.time.temporal.ChronoUnit.MINUTES.between(a, start(moved));
            for (int i = index + 1; i < ordered.size(); i++) {
                var previous = ordered.get(i);
                var beforeStart = start(previous);
                // 元の連続工程は同じ移動量。途中に空きがあれば衝突分のみ繰り下げる。
                LocalDateTime candidate = preserveGap
                        ? linkedFollowerStartKeepingGap(beforeStart, oldEnd, newEnd)
                        : linkedFollowerStart(beforeStart, oldEnd, newEnd, previousDelta);
                if (candidate == null) break;
                if (!candidate.equals(beforeStart)) {
                    if (AdvancedPlanningService.isProtected(previous))
                        throw new IllegalArgumentException("後続の計画ID " + previous.get("id") +
                                " は着手済み・完了済みです。自動移動せず手動確認してください。");
                    var shifted = new LinkedHashMap<>(previous);
                    putDateTime(shifted, "start_date", "start_time", candidate);
                    relocateEnd(c, previous, shifted, candidate);
                    validateInterval(shifted);
                    changes.add(new Change(previous, shifted, false));
                    previousDelta = java.time.temporal.ChronoUnit.MINUTES.between(beforeStart, start(shifted));
                    newEnd = end(shifted);
                    if (changes.size() > 100)
                        throw new IllegalArgumentException("連動移動は100件以内です。対象期間を分けてください。");
                } else {
                    // 移動不要な後続の区間はそのまま保持する。
                    newEnd = end(previous).isAfter(newEnd) ? end(previous) : newEnd;
                    previousDelta = 0L;
                }
                oldEnd = end(previous).isAfter(oldEnd) ? end(previous) : oldEnd;
            }
            return changes;
    }

    /** 連動で動いた全計画を調べ、設備別L/Rの相手とその後続まで差分案へ追加する。 */
    private void completePairedMovements(Connection c,List<Map<String,String>> all,List<Change> changes,
                                         boolean preserveGap) throws Exception {
        Set<String> included=new HashSet<>();
        for(Change change:changes)included.add(change.before().get("id"));
        for(int index=0;index<changes.size();index++) {
            Change change=changes.get(index);
            LocalDateTime oldStart=start(change.before()),newStart=start(change.after());
            if(oldStart==null || newStart==null || oldStart.equals(newStart))continue;
            String partnerId=LrPlanningService.pairedPlanId(c,change.before().get("id"));
            if(partnerId==null || included.contains(partnerId))continue;
            Map<String,String> partner=all.stream().filter(p->partnerId.equals(p.get("id"))).findFirst()
                    .orElseThrow(()->new IllegalArgumentException("L/Rの相手計画が見つかりません。"));
            if(Objects.equals(change.before().get("machine_code"),partner.get("machine_code")))
                throw new IllegalArgumentException("設備別L/Rの両側が同じ設備です。組合せを確認してください。");
            if(AdvancedPlanningService.isProtected(partner) || start(partner)==null || end(partner)==null)
                throw new IllegalArgumentException("L/Rの相手計画は移動できません。状態と日時を確認してください。");
            long delta=java.time.temporal.ChronoUnit.MINUTES.between(oldStart,newStart);
            for(Change linked:linkedMovement(c,all,partner,start(partner).plusMinutes(delta),preserveGap)) {
                if(!included.add(linked.before().get("id")))
                    throw new IllegalArgumentException("L/R連動先の移動が重複しました。計画の並びを確認してください。");
                changes.add(linked);
                if(changes.size()>100)
                    throw new IllegalArgumentException("連動移動は100件以内です。対象期間を分けてください。");
            }
        }
    }

    /** 密着/隙間/前倒しを判定する純粋な計算。連動が終わる場合はnull。 */
    static LocalDateTime linkedFollowerStart(LocalDateTime oldStart, LocalDateTime priorOldEnd,
                                            LocalDateTime priorNewEnd, long priorShiftMinutes) {
        boolean adjoining = !oldStart.isAfter(priorOldEnd);
        if (!adjoining && !oldStart.isBefore(priorNewEnd)) return null;
        LocalDateTime wanted = adjoining ? oldStart.plusMinutes(priorShiftMinutes) : oldStart;
        return wanted.isBefore(priorNewEnd) ? priorNewEnd : wanted;
    }

    /** 後続の元の空き時間を保ち、前工程の完了時刻の増減だけ開始候補へ反映する。 */
    static LocalDateTime linkedFollowerStartKeepingGap(LocalDateTime oldStart, LocalDateTime priorOldEnd,
                                                        LocalDateTime priorNewEnd) {
        long delta = java.time.temporal.ChronoUnit.MINUTES.between(priorOldEnd, priorNewEnd);
        return delta == 0 ? null : oldStart.plusMinutes(delta);
    }

    /** 稼働工数が登録済みなら、休日・設備稼働枠を使って移動後の完了日時を算出する。 */
    private static void relocateEnd(Connection c, Map<String,String> before,
                                     Map<String,String> after, LocalDateTime desired) throws Exception {
        if (HolidayPlanService.minutes(before) != null) {
            HolidayPlanService.apply(c, after, true);
        } else {
            var finish = desired.plus(java.time.Duration.between(start(before), end(before)));
            boolean manual = before.get("manual_end_date") != null || before.get("manual_end_time") != null;
            putDateTime(after, manual ? "manual_end_date" : "calculated_end_date",
                    manual ? "manual_end_time" : "calculated_end_time", finish);
        }
        validateInterval(after);
    }

    /** 基準計画の後ろにある未完了計画の重複だけを最小限繰り下げる。
     * 進行済み計画の分割・休日を避けた自動再計算はしない。確定前の差分確認が必須。
     */
    public Proposal packFollowers(String selectedId, String selectedVersion) throws Exception {
        var all = dao.list(PLAN, "", 0, 10001);
        return packFollowersPreview(all, selectedId, selectedVersion);
    }

    /**
     * 選択計画から同一設備の後続計画を、休日・稼働時間・設備停止を避けて再配置する。
     * ここでは保存せず、変更前後を確認するための提案だけを返す。
     */
    public Proposal repairFollowers(String selectedId, String selectedVersion) throws Exception {
        Inputs.id(selectedId);
        try (Connection c = Database.open()) {
            List<Map<String,String>> all = dao.list(c, PLAN, "", 0, 10001);
            if (all.size() > 10000) throw new IllegalArgumentException("自動補正は計画1万件以内で実行してください。");
            Map<String,String> anchor = all.stream().filter(p -> selectedId.equals(p.get("id"))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("基準計画が見つかりません。"));
            if (!Objects.equals(anchor.get("version"), selectedVersion))
                throw new IllegalArgumentException("基準計画が更新されました。再読込してください。");
            LocalDateTime firstStart = start(anchor);
            if (firstStart == null || end(anchor) == null)
                throw new IllegalArgumentException("基準計画の開始・完了日時を設定してください。");
            if (HolidayPlanService.minutes(anchor) == null)
                throw new IllegalArgumentException("基準計画の工数を設定してから休日補正を実行してください。");
            List<Map<String,String>> ordered = all.stream()
                    .filter(p -> Objects.equals(anchor.get("machine_code"), p.get("machine_code")))
                    .filter(p -> start(p) != null && end(p) != null)
                    .sorted(Comparator.comparing(PlanningService::start)
                            .thenComparingLong(p -> Long.parseLong(p.get("id")))).toList();
            int first = -1;
            for (int i = 0; i < ordered.size(); i++)
                if (selectedId.equals(ordered.get(i).get("id"))) { first = i; break; }
            Map<String,Map<String,String>> repaired = repairTimeline(c, ordered, first, firstStart, null);
            List<Change> changes = new ArrayList<>();
            for (Map<String,String> before : ordered) {
                Map<String,String> after = repaired.get(before.get("id"));
                if (after != null) changes.add(new Change(before, after, false));
            }
            if (changes.isEmpty())
                throw new IllegalArgumentException("選択計画以降に休日・重複・設備停止による補正はありません。");
            // 後続だけが動く場合も、基準計画の版を確定時に再確認する。
            if (!repaired.containsKey(selectedId)) changes.add(0,new Change(anchor,anchor,false));
            return new Proposal(UUID.randomUUID().toString(), System.currentTimeMillis()+600000, changes);
        }
    }

    /** 設備停止と実稼働区間が重なる場合は、停止明けから全工数を再配置する。 */
    private static MachineWorkCalendar.Schedule afterDowntime(Connection c,Map<String,String> plan,
            List<MachineWorkCalendar.Window> downtimes,LocalDateTime desired,long minutes) throws SQLException {
        boolean continuous=HolidayPlanService.continuous(plan);
        LocalDateTime cursor = desired;
        for (int attempt = 0; attempt <= downtimes.size(); attempt++) {
            var candidate = PlanningAvailabilityService.schedule(c,plan,cursor,minutes,continuous);
            // 通常運転では設備停止を計画別ｶﾚﾝﾀﾞｰが控除済み。連続運転は個別に確認する。
            if(!continuous)return candidate;
            LocalDateTime blockedUntil = null;
            for (var stop : downtimes) {
                boolean overlaps = candidate.running().stream().anyMatch(run ->
                        run.start().isBefore(stop.end()) && stop.start().isBefore(run.end()));
                if (overlaps && (blockedUntil == null || stop.end().isAfter(blockedUntil))) blockedUntil = stop.end();
            }
            if (blockedUntil == null) return candidate;
            cursor = blockedUntil;
        }
        throw new IllegalArgumentException("設備停止を避けた稼働枠を確保できませんでした。");
    }

    /**
     * 設備内の指定位置以降を順に調整する。着手済み・固定・実績付きは移動しない。
     * 後続の元の空き時間は維持し、上下入れ替えで移した行だけは前行の完了から配置する。
     */
    private static Map<String,Map<String,String>> repairTimeline(Connection c, List<Map<String,String>> ordered,
            int first, LocalDateTime firstDesired, String movedId) throws Exception {
        if (first < 0 || first >= ordered.size()) throw new IllegalArgumentException("基準計画が見つかりません。");
        String machine = ordered.get(first).get("machine_code");
        List<MachineWorkCalendar.Window> downtimes = new ArrayList<>();
        try (var ps = c.prepareStatement("SELECT start_at,end_at FROM equipment_downtimes WHERE machine_code=? AND end_at>? ORDER BY start_at")) {
            ps.setString(1, machine); ps.setTimestamp(2, java.sql.Timestamp.valueOf(firstDesired));
            try (var rs = ps.executeQuery()) {
                while (rs.next()) downtimes.add(new MachineWorkCalendar.Window(
                        rs.getTimestamp(1).toLocalDateTime(), rs.getTimestamp(2).toLocalDateTime()));
            }
        }
        Set<String> guarded = new HashSet<>();
        try (var ps = c.prepareStatement("SELECT plan_id FROM plan_locks UNION SELECT DISTINCT plan_id FROM production_actual_links");
                var rs = ps.executeQuery()) {
            while (rs.next()) guarded.add(rs.getString(1));
        }
        LocalDateTime cursor = firstDesired;
        for (int i = 0; i < first; i++) {
            LocalDateTime previousEnd = end(ordered.get(i));
            if (previousEnd != null && previousEnd.isAfter(cursor)) cursor = previousEnd;
        }
        Map<String,Map<String,String>> result = new LinkedHashMap<>();
        for (int i = first; i < ordered.size(); i++) {
            Map<String,String> old = ordered.get(i);
            LocalDateTime oldStart = start(old), oldEnd = end(old);
            if (oldStart == null || oldEnd == null || !oldEnd.isAfter(oldStart)) continue;
            LocalDateTime desired = i == first || Objects.equals(movedId, old.get("id")) || oldStart.isBefore(cursor)
                    ? cursor : oldStart;
            boolean protectedPlan = AdvancedPlanningService.isProtected(old) || guarded.contains(old.get("id"));
            if (protectedPlan) {
                if (desired.isAfter(oldStart))
                    throw new IllegalArgumentException("着手済み・固定・実績付き計画 " + old.get("id") + " が後続補正を妨げています。手動で調整してください。");
                if (oldEnd.isAfter(cursor)) cursor = oldEnd;
                continue;
            }
            Long minutes = HolidayPlanService.minutes(old);
            if (minutes == null) {
                // 旧計画の工数を推測しない。移動が不要なら表示順だけを維持する。
                if (!desired.equals(oldStart))
                    throw new IllegalArgumentException("計画 " + old.get("id") + " の工数が未設定です。先に工数を設定するか、日時補正を外してください。");
                if (oldEnd.isAfter(cursor)) cursor = oldEnd;
                continue;
            }
            var schedule = afterDowntime(c,old,downtimes,desired,minutes);
            if (!schedule.start().equals(oldStart) || !schedule.end().equals(oldEnd)) {
                Map<String,String> next = new LinkedHashMap<>(old);
                putDateTime(next, "start_date", "start_time", schedule.start());
                boolean manual = old.get("manual_end_date") != null || old.get("manual_end_time") != null;
                putDateTime(next, manual ? "manual_end_date" : "calculated_end_date",
                        manual ? "manual_end_time" : "calculated_end_time", schedule.end());
                validateInterval(next);
                result.put(old.get("id"), next);
                if (result.size() > 100)
                    throw new IllegalArgumentException("補正対象が100件を超えています。設備と期間を分けて実行してください。");
            }
            cursor = schedule.end();
        }
        return result;
    }

    /** DB更新を伴わない純粋な後続再配置計算。画面のﾌﾟﾚﾋﾞｭｰ・自動ﾃｽﾄで共用。 */
    public static Proposal packFollowersPreview(List<Map<String,String>> all, String selectedId, String selectedVersion) {
        Inputs.id(selectedId);
        if (all.size() > 10000) throw new IllegalArgumentException("後続調整は計画1万件以内で実行してください。");
        Map<String,String> anchor = all.stream().filter(p -> selectedId.equals(p.get("id")))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("基準計画が見つかりません。"));
        if (!Objects.equals(anchor.get("version"), selectedVersion))
            throw new IllegalArgumentException("基準計画が更新されました。再読込してください。");
        LocalDateTime a = start(anchor), b = end(anchor);
        if (a == null || b == null || !b.isAfter(a))
            throw new IllegalArgumentException("基準計画の開始・完了日時を正しく設定してください。");
        var same = all.stream().filter(p -> !selectedId.equals(p.get("id"))
                && Objects.equals(anchor.get("machine_code"), p.get("machine_code"))
                && !"完了".equals(p.get("status")))
                .sorted(Comparator.comparing((Map<String,String> p) ->
                        start(p) == null ? LocalDateTime.MAX : start(p))
                        .thenComparingLong(p -> Long.parseLong(p.get("id")))).toList();
        for (var p : same) {
            // すでに開始した計画に付帯作業を割り込ませるには中断・分割判断が必要。
            if (start(p) != null && end(p) != null && start(p).isBefore(a) && end(p).isAfter(a))
                throw new IllegalArgumentException("基準日時より前から稼働する計画があります。工程の中断・分割は自動では行いません。");
        }
        List<Change> changes = new ArrayList<>();
        // 基準計画を不変行としてｺﾐｯﾄ時にﾛｯｸし、更新が入れば全体を取り消す。
        changes.add(new Change(anchor, anchor, false));
        LocalDateTime cursor = b;
        for (var p : same) {
            LocalDateTime pStart = start(p), pEnd = end(p);
            if (pStart == null || pEnd == null || !pEnd.isAfter(pStart) || pStart.isBefore(a)) continue;
            Map<String,String> next = p;
            if (pStart.isBefore(cursor)) {
                if (AdvancedPlanningService.isProtected(p))
                    throw new IllegalArgumentException("進行中・停止中・完了済みの計画は自動繰り下げできません。");
                // 既存の計画は時刻単位で保存される。元の期間を維持して重複を解消する。
                long shift = java.time.temporal.ChronoUnit.HOURS.between(pStart, cursor);
                if (pStart.plusHours(shift).isBefore(cursor)) shift++;
                next = shifted(p, shift);
                changes.add(new Change(p, next, false));
                if (changes.size() > 100)
                    throw new IllegalArgumentException("後続の対象が100件を超えています。設備と期間で分割して調整してください。");
            }
            cursor = end(next).isAfter(cursor) ? end(next) : cursor;
        }
        if (changes.size() == 1)
            throw new IllegalArgumentException("基準計画より後ろに繰り下げが必要な重複はありません。");
        return new Proposal(UUID.randomUUID().toString(), System.currentTimeMillis()+600000, changes);
    }

    // ==================================================
    // ⑮ 同一設備の重複は保存前に警告し、確認後の保存を許可する。
    // ・ﾌﾟﾚﾋﾞｭｰ後に別の担当者が日時を変えた場合は、設備行をFOR UPDATEでﾛｯｸして再確認する。
    // ・既存計画の表示順／状態だけの変更は、過去の重複を理由にﾌﾞﾛｯｸしない
    // ・半開区間 [開始,終了) なので「前工程終了＝次工程開始」は登録可能
    // ・日時未設定の下書きは重複判定対象外。後から日時を入れた際に必ず検証する
    // ==================================================
    private record Reserved(String key, String machine, LocalDateTime from, LocalDateTime to) {
        boolean overlaps(Reserved other) {
            return Objects.equals(machine, other.machine) && from.isBefore(other.to) && other.from.isBefore(to);
        }
    }

    private static Reserved interval(Map<String,String> row, String key) {
        if (row == null) return null;
        LocalDateTime a = start(row), b = end(row);
        String machine = row.get("machine_code");
        return a != null && b != null && b.isAfter(a) && machine != null && !machine.isBlank()
                ? new Reserved(key, machine, a, b) : null;
    }

    private static boolean changedInterval(Change change) {
        if (change.delete() || interval(change.after(), "next") == null) return false;
        if (change.before() == null) return true;
        return !Objects.equals(change.before().get("machine_code"), change.after().get("machine_code"))
                || !Objects.equals(start(change.before()), start(change.after()))
                || !Objects.equals(end(change.before()), end(change.after()));
    }

    /** 変更対象と重なる設備占有区間を、保存前後で比較できる安定した文字列にする。 */
    public static String overlapSignature(List<Map<String,String>> existing, List<Change> changes) {
        Set<String> replaced = new HashSet<>();
        for (Change change : changes)
            if (change.before() != null && change.before().get("id") != null)
                replaced.add(change.before().get("id"));
        List<Reserved> all = new ArrayList<>();
        for (Map<String,String> row : existing) {
            if (replaced.contains(row.get("id"))) continue;
            Reserved slot = interval(row, "db:" + row.get("id"));
            if (slot != null) all.add(slot);
        }
        for (int i = 0; i < changes.size(); i++) {
            Change change = changes.get(i);
            if (change.delete()) continue;
            Reserved slot = interval(change.after(), "proposal:" + i);
            if (slot != null) all.add(slot);
        }
        SortedSet<String> conflicts = new TreeSet<>();
        for (int i = 0; i < changes.size(); i++) {
            Change change = changes.get(i);
            if (!changedInterval(change)) continue;
            Reserved candidate = interval(change.after(), "proposal:" + i);
            if (candidate == null) continue;
            for (Reserved other : all) {
                if (candidate.key().equals(other.key()) || !candidate.overlaps(other)) continue;
                LocalDateTime from = candidate.from().isAfter(other.from()) ? candidate.from() : other.from();
                LocalDateTime to = candidate.to().isBefore(other.to()) ? candidate.to() : other.to();
                // 同じ組の計画案を両側から見ても、警告を二重に数えない。
                String left = candidate.key().compareTo(other.key()) <= 0 ? candidate.key() : other.key();
                String right = candidate.key().compareTo(other.key()) <= 0 ? other.key() : candidate.key();
                conflicts.add(candidate.machine() + "|" + left + "|" + right + "|" + from + "|" + to);
            }
        }
        return String.join("\n", conflicts);
    }

    /** 日別補正の未確定値も同一DB取引内で仮適用し、重複確認後は必ず巻き戻す。 */
    public String previewOverlapSignature(List<Map<String,String>> existing,
            List<Change> changes, User user) throws Exception {
        try (Connection c = Database.open()) {
            c.setAutoCommit(false);
            try {
                for (Change change : changes)
                    if (!change.delete() && change.after().containsKey("_daily_override_date"))
                        applyDailyProposal(c,change,user);
                return PlanningOverlapService.signature(c,existing,changes);
            } finally {
                c.rollback();
            }
        }
    }

    /** 登録・編集・一括操作・従来ﾌｫｰﾑのすべてから利用する。ﾄﾗﾝｻﾞｸｼｮﾝ内で呼ぶ。 */
    public String checkedOverlapSignature(Connection c, List<Change> changes, User user) throws Exception {
        List<Change> changed = changes.stream().filter(PlanningService::changedInterval).toList();
        if (changed.isEmpty()) return "";
        SortedSet<String> machines = new TreeSet<>();
        for (Change change : changed) {
            ensureMachine(c, change.after(), user);
            machines.add(change.after().get("machine_code"));
        }
        // 複数設備を変更する場合は順序を統一してﾃﾞｯﾄﾞﾛｯｸを防ぐ。
        for (String code : machines) {
            try (var ps = c.prepareStatement("SELECT id FROM machines WHERE code=? AND deleted=FALSE FOR UPDATE")) {
                ps.setString(1, code);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) throw new IllegalArgumentException("設備ﾏｽﾀが見つかりません：" + code);
                }
            }
        }
        List<Map<String,String>> existing = new ArrayList<>();
        // FOR UPDATEは通常のSELECTと違い現在の確定行を読み、並行登録と競合しない。
        for (String code : machines) {
            try (var ps = c.prepareStatement("SELECT * FROM production_plans "
                    + "WHERE deleted=FALSE AND machine_code=? FOR UPDATE")) {
                ps.setString(1, code);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) existing.add(RecordDAO.row(rs));
                }
            }
        }
        return PlanningOverlapService.signature(c, existing, changes);
    }

    /** 自動再配置など、重複を解消する処理では従来の厳格検査を維持する。 */
    public void validateNoOverlap(Connection c, List<Change> changes, User user) throws Exception {
        checkedOverlapSignature(c, changes, user);
        // 自動調整の呼出元は重複を残さない仕様のため、既存の検査を維持する。
        List<Map<String,String>> existing = dao.list(c, PLAN, "", 0, 10001);
        assertNoOverlap(existing, changes);
    }

    /** 重複検査の核となる純粋ﾛｼﾞｯｸ。未保存の変更案同士も判定する。 */
    public static void assertNoOverlap(List<Map<String,String>> existing, List<Change> changes) {
        Set<String> replaced = new HashSet<>();
        for (Change change : changes) if (change.before() != null && change.before().get("id") != null)
            replaced.add(change.before().get("id"));
        List<Reserved> all = new ArrayList<>();
        for (Map<String,String> row : existing) {
            if (replaced.contains(row.get("id"))) continue;
            Reserved slot = interval(row, "db:" + row.get("id"));
            if (slot != null) all.add(slot);
        }
        int index = 0;
        for (Change change : changes) {
            if (!change.delete()) {
                Reserved slot = interval(change.after(), "proposal:" + index);
                if (slot != null) all.add(slot);
            }
            index++;
        }
        for (int i = 0; i < changes.size(); i++) {
            Change change = changes.get(i);
            if (!changedInterval(change)) continue;
            Reserved candidate = interval(change.after(), "proposal:" + i);
            if (candidate == null) continue;
            for (Reserved other : all) {
                if (candidate.key().equals(other.key())) continue;
                if (candidate.overlaps(other))
                    throw new IllegalArgumentException("同一設備 " + candidate.machine() + " の予定が重なっています（"
                            + other.from().toString().replace('T',' ') + " ～ "
                            + other.to().toString().replace('T',' ') + "）。前工程の終了以降に配置してください。");
            }
        }
    }

    /**
     * 手配番号を含む変更の前後を記録する。保存と取消で同じ条件を使い、実績ﾘﾝｸの再照合漏れを防ぐ。
     * 論理削除の復元（before.deleted=1）は手配番号が同じでも再照合が必要。
     */
    private static void rememberOrderChange(Set<String> changed, Change change) {
        String previous = change.before() == null ? "" : Objects.toString(change.before().get("order_no"), "").trim();
        String next = change.delete() ? "" : Objects.toString(change.after().get("order_no"), "").trim();
        String oldType = change.before() == null ? "" : Objects.toString(change.before().get("work_type"), "生産");
        String newType = change.delete() ? "" : Objects.toString(change.after().get("work_type"), "生産");
        if (change.before() == null || change.delete()
                || Inputs.truth(change.before().get("deleted"))
                || !previous.equals(next) || !oldType.equals(newType)) {
            changed.add(previous);
            changed.add(next);
        }
    }

    /** 全件の版を比較し、1件でも競合したら監査を含めて全体を巻き戻す。 */
    public Saved commit(Proposal proposal, User user, String confirmedOverlaps) throws Exception {
        if (!user.edit())
            throw new IllegalArgumentException("編集権限がありません。");
        if (proposal == null || proposal.expires() < System.currentTimeMillis())
            throw new IllegalArgumentException("ﾌﾟﾚﾋﾞｭｰの有効期限が切れました。");
        return Database.transaction(c -> {
            for(var change:proposal.changes())if(!change.delete())applyDailyProposal(c,change,user);
            HolidayPlanService.validate(c, proposal.changes(), user);
            AdvancedPlanningService.checkLocks(c, proposal.changes());
            AdvancedPlanningService.checkMoldsAndDowntimes(c, proposal.changes());
            String currentOverlaps = checkedOverlapSignature(c, proposal.changes(), user);
            if (!Objects.equals(currentOverlaps, confirmedOverlaps))
                throw new IllegalArgumentException("設備重複の状況が確認後に変わりました。変更内容を再確認してください。");
            List<Map<String, String>> saved = new ArrayList<>();
            List<Change> undo = new ArrayList<>();
            Set<String> changedOrderNumbers = new LinkedHashSet<>();
            Map<Change,Long> lrIds=new IdentityHashMap<>();
            Map<String,Long> lrGroupIds=new HashMap<>();
            for(Change change:proposal.changes())LrPlanningService.validateOrdinaryChange(change);
            for (var change : proposal.changes()) {
                Long id = change.before() == null ? null : Inputs.id(change.before().get("id"));
                long version = id == null ? 0 : Inputs.id(change.before().get("version"));
                // 並べ替えの検証専用行は版をﾛｯｸして確認し、不要なUPDATE・監査記録を作らない。
                if (!change.delete() && change.before() != null && change.before().equals(change.after())) {
                    try(var ps=c.prepareStatement("SELECT version FROM production_plans WHERE id=? AND deleted=FALSE FOR UPDATE")) {
                        ps.setLong(1,id);try(var rs=ps.executeQuery()) {
                            if(!rs.next()||rs.getLong(1)!=version)throw new IllegalArgumentException("他の担当者が計画を更新しました。再読込してください。");
                        }
                    }
                    continue;
                }
                // 手配番号を追加・削除・変更した計画だけ、同じ番号の日報実績を再照合する。
                // 品番・設備の変更では実績照合結果を変えない。
                rememberOrderChange(changedOrderNumbers, change);
                if(id!=null)changedOrderNumbers.addAll(LrPlanningService.ordersForPlan(c,id));
                // 確定した生産計画は同じ手配No.でも取り込み済み実績を再照合する。
                if (!change.delete() && "生産".equals(Objects.toString(change.after().get("work_type"), "生産")))
                    changedOrderNumbers.add(Objects.toString(change.after().get("order_no"), "").trim());
                if (change.delete()) {
                    if (!user.delete())
                        throw new IllegalArgumentException("削除権限がありません。");
                    dao.delete(c, PLAN, id, version, user);
                    var marker = new LinkedHashMap<>(change.before());
                    marker.put("version", Long.toString(version + 1));
                    marker.put("deleted", "1");
                    undo.add(new Change(marker, change.before(), false));
                } else {
                    // 新規案件は計画と同じDB取引で作成し、失敗時に空の案件を残さない。
                    if (change.after().get("_new_group_name") != null) {
                        long groupId = PlanningGroupService.create(c, change.after().get("_new_group_name"),
                                change.after().get("due_date"),change.after().get("left_color"),
                                change.after().get("bar_color"), user);
                        change.after().put("group_id", Long.toString(groupId));
                        if(change.after().get("_lr_tag")!=null)lrGroupIds.put(change.after().get("_lr_tag"),groupId);
                    } else if(change.after().get("_lr_group_tag")!=null) {
                        Long groupId=lrGroupIds.get(change.after().get("_lr_group_tag"));
                        if(groupId==null)throw new IllegalArgumentException("L/Rの案件を作成できません。");
                        change.after().put("group_id",Long.toString(groupId));
                    } else if (change.after().get("group_id") != null && !change.after().get("group_id").isBlank()) {
                        PlanningGroupService.find(c, Inputs.id(change.after().get("group_id")));
                    }
                    ensureMachine(c, change.after(), user);
                    long savedId = dao.save(c, PLAN, change.after(), id, version, user, null, null);
                    if(change.after().get("_lr_tag")!=null)lrIds.put(change,savedId);
                    var row = dao.find(c, PLAN, savedId);
                    saved.add(row);
                    Map<String,String> restore=change.before()==null?null:new LinkedHashMap<>(change.before());
                    if(restore!=null && change.after().get("_daily_override_date")!=null) {
                        restore.put("_daily_override_date",change.after().get("_daily_override_date"));
                        restore.put("_daily_override_minutes",change.after().get("_daily_override_previous"));
                    }
                    undo.add(new Change(row, restore, change.before() == null));
                }
            }
            // 2側の品番・手配番号は計画本体と同じ取引内で保存し、片側のみの登録を防ぐ。
            if(!lrIds.isEmpty()) {
                LrPlanningService.persist(c,proposal.changes(),lrIds,user);
                for(int i=0;i<saved.size();i++)if(lrIds.containsValue(Inputs.id(saved.get(i).get("id"))))
                    saved.set(i,dao.find(c,PLAN,Inputs.id(saved.get(i).get("id"))));
                for(Change change:lrIds.keySet())changedOrderNumbers.add(Objects.toString(change.after().get("_lr_other_order"),""));
            }
            // 入力後に日報を再同期しなくても、取り込み済みの実績へ進捗が即時反映される。
            if (!changedOrderNumbers.isEmpty())
                DailyReportSyncService.relinkOrders(c, changedOrderNumbers);
            return new Saved(saved, new Undo(undo));
        });
    }

    /** 共通設備を計画DBに初回だけ保存する。既存設備・過去計画の名称や色は上書きしない。 */
    public void ensureMachine(Connection c, Map<String,String> plan, User user) throws Exception {
        if (plan.get("factory_part_id") != null)
            new FactoryMasterDAO().find(FactoryMaster.of("Items"), Inputs.id(plan.get("factory_part_id")));
        String code=plan.get("machine_code");
        try(var ps=c.prepareStatement("SELECT id FROM machines WHERE code=? AND deleted=FALSE")) {
            ps.setString(1,code);try(var rs=ps.executeQuery()){if(rs.next())return;}
        }
        var machine=new FactoryMasterDAO().machines().stream().filter(m->code.equals(m.get("code"))).findFirst()
                .orElseThrow(()->new IllegalArgumentException("選択した設備がこの工場・区分にありません。設備ﾏｽﾀを確認してください。"));
        try(var ps=c.prepareStatement("INSERT INTO machines(code,label,color,updated_by,source_key) VALUES (?,?,?,?,?)")) {
            ps.setString(1,code);ps.setString(2,Objects.toString(machine.get("machine_name"),code));ps.setString(3,machine.get("color"));
            ps.setString(4,user.id());ps.setString(5,"factory_molding_specs:"+machine.get("id"));ps.executeUpdate();
        }
    }

    /** 上下移動は表示順だけを変える。非表示・検索対象外の計画も含めて相対順を維持する。 */
    public Proposal reorder(String moving,String target,String movingVersion,String targetVersion,String position) throws Exception {
        return reorder(moving,target,movingVersion,targetVersion,position,false);
    }

    /** 希望時だけ同一設備の日時も補正する。両方の変更を同じ差分確認・確定で扱う。 */
    public Proposal reorder(String moving,String target,String movingVersion,String targetVersion,String position,
                            boolean adjustSchedule) throws Exception {
        return reorder(moving,target,movingVersion,targetVersion,position,adjustSchedule,false);
    }

    /** ｸﾞﾙｰﾌﾟ別表示では全所属計画を一塊として移動する。日時は変更しない。 */
    public Proposal reorder(String moving,String target,String movingVersion,String targetVersion,String position,
                            boolean adjustSchedule,boolean groupMove) throws Exception {
        Inputs.id(moving);Inputs.id(target);
        if(moving.equals(target)||!Set.of("before","after").contains(position))throw new IllegalArgumentException("移動先を選び直してください。");
        try (Connection c = Database.open()) {
            var rows=new ArrayList<>(dao.list(c,PLAN,"",0,10001));
            if(rows.size()>10000)throw new IllegalArgumentException("並べ替えの上限は1万件です。");
            var from=rows.stream().filter(p->moving.equals(p.get("id"))).findFirst().orElseThrow(()->new IllegalArgumentException("移動元がありません。"));
            var to=rows.stream().filter(p->target.equals(p.get("id"))).findFirst().orElseThrow(()->new IllegalArgumentException("移動先がありません。"));
            if(!Objects.equals(movingVersion,from.get("version"))||!Objects.equals(targetVersion,to.get("version")))
                throw new IllegalArgumentException("計画が更新されています。再読込して並べ替えてください。");
            // 所属計画の個別移動は同じｸﾞﾙｰﾌﾟ内に限定し、他の案件へ紛れ込ませない。
            if(!groupMove) {
                String fromGroup=Objects.toString(from.get("group_id"),"");
                String toGroup=Objects.toString(to.get("group_id"),"");
                if(!fromGroup.equals(toGroup))
                    throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟ所属の計画は同じｸﾞﾙｰﾌﾟ内で並び替えてください。");
                if(!fromGroup.isBlank() && adjustSchedule)
                    throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟ内の個別並び替えは表示順のみ変更できます。");
            }
            if(groupMove) {
                if(adjustSchedule)throw new IllegalArgumentException("ｸﾞﾙｰﾌﾟの並び替えは表示順のみ変更できます。");
                String movingGroup=Objects.toString(from.get("group_id"),"");
                String targetGroup=Objects.toString(to.get("group_id"),"");
                if(movingGroup.isBlank() || movingGroup.equals(targetGroup))
                    throw new IllegalArgumentException("別のｸﾞﾙｰﾌﾟを移動先に選んでください。");
                List<Map<String,String>> block=rows.stream()
                        .filter(p->movingGroup.equals(p.get("group_id"))).toList();
                if(block.isEmpty())throw new IllegalArgumentException("移動するｸﾞﾙｰﾌﾟに計画がありません。");
                rows.removeAll(block);
                List<Map<String,String>> targetBlock=targetGroup.isBlank() ? List.of(to) : rows.stream()
                        .filter(p->targetGroup.equals(p.get("group_id"))).toList();
                if(targetBlock.isEmpty())throw new IllegalArgumentException("移動先のｸﾞﾙｰﾌﾟが見つかりません。");
                int insert=position.equals("before") ? rows.indexOf(targetBlock.get(0))
                        : rows.indexOf(targetBlock.get(targetBlock.size()-1))+1;
                rows.addAll(insert,block);
                List<Change> changes=new ArrayList<>();
                for(int index=0;index<rows.size();index++) {
                    var old=rows.get(index);var next=new LinkedHashMap<>(old);
                    next.put("display_order",Integer.toString(index+1));
                    changes.add(new Change(old,next,false));
                }
                return new Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,changes);
            }
            // 設備別L/Rの上下移動では両側を1組として扱い、表示順の分離を防ぐ。
            String movingPairId=LrPlanningService.pairedPlanId(c,moving);
            String targetPairId=LrPlanningService.pairedPlanId(c,target);
            if(movingPairId!=null && movingPairId.equals(target))
                throw new IllegalArgumentException("同じL/R組合せ内では移動できません。別の計画を移動先にしてください。");
            if(targetPairId!=null && targetPairId.equals(moving))
                throw new IllegalArgumentException("同じL/R組合せ内では移動できません。別の計画を移動先にしてください。");
            List<Map<String,String>> movingRows=new ArrayList<>();
            movingRows.add(from);
            if(movingPairId!=null) {
                Map<String,String> partner=rows.stream().filter(p->movingPairId.equals(p.get("id"))).findFirst()
                        .orElseThrow(()->new IllegalArgumentException("L/Rの相手計画が見つかりません。"));
                if(!Objects.equals(from.get("group_id"),partner.get("group_id")))
                    throw new IllegalArgumentException("L/Rの左右で所属ｸﾞﾙｰﾌﾟが異なります。並び替え前に組合せを確認してください。");
                if(rows.indexOf(partner)<rows.indexOf(from))movingRows.add(0,partner);
                else movingRows.add(partner);
            }
            rows.removeAll(movingRows);
            int insert=rows.indexOf(to)+(position.equals("after")?1:0);
            if(targetPairId!=null) {
                Map<String,String> targetPartner=rows.stream().filter(p->targetPairId.equals(p.get("id"))).findFirst()
                        .orElseThrow(()->new IllegalArgumentException("移動先のL/R相手計画が見つかりません。"));
                insert=position.equals("before") ? Math.min(rows.indexOf(to),rows.indexOf(targetPartner))
                        : Math.max(rows.indexOf(to),rows.indexOf(targetPartner))+1;
            }
            rows.addAll(insert,movingRows);
            List<Change> changes=new ArrayList<>();
            for(int index=0;index<rows.size();index++) {
                var old=rows.get(index);var next=new LinkedHashMap<>(old);next.put("display_order",Integer.toString(index+1));
                // 並べ替えの前提となる全行の版を確定時に検証するため、変更のない行も提案に含める。
                changes.add(new Change(old,next,false));
            }
            if (adjustSchedule && Objects.equals(from.get("machine_code"),to.get("machine_code"))) {
                LocalDateTime a=start(from), b=start(to);
                // 日時未設定の下書きは従来どおり表示順だけを入れ替える。
                if (a!=null && b!=null && end(from)!=null && end(to)!=null) {
                    List<Map<String,String>> machineRows=rows.stream()
                            .filter(p->Objects.equals(from.get("machine_code"),p.get("machine_code")))
                            .filter(p->start(p)!=null && end(p)!=null).toList();
                    int first=Math.min(indexOf(machineRows,moving),indexOf(machineRows,target));
                    LocalDateTime desired=a.isBefore(b)?a:b;
                    Map<String,Map<String,String>> repaired=repairTimeline(c,machineRows,first,desired,moving);
                    for (Change change:changes) {
                        Map<String,String> fixed=repaired.get(change.before().get("id"));
                        if (fixed==null) continue;
                        String order=change.after().get("display_order");
                        change.after().putAll(fixed);
                        change.after().put("display_order",order);
                    }
                    if(movingPairId!=null && repaired.containsKey(moving)) {
                        // 日時補正を選んだ場合、別設備の相手も移動元と同じ時間差で更新する。
                        Change moved=changes.stream().filter(x->moving.equals(x.before().get("id"))).findFirst().orElseThrow();
                        Change partner=changes.stream().filter(x->movingPairId.equals(x.before().get("id"))).findFirst().orElseThrow();
                        long delta=java.time.temporal.ChronoUnit.MINUTES.between(start(from),start(moved.after()));
                        if(delta!=0) {
                            if(AdvancedPlanningService.isProtected(partner.before()) || start(partner.before())==null || end(partner.before())==null)
                                throw new IllegalArgumentException("L/Rの相手計画は日時補正できません。状態と日時を確認してください。");
                            LocalDateTime partnerStart=start(partner.before()).plusMinutes(delta);
                            putDateTime(partner.after(),"start_date","start_time",partnerStart);
                            relocateEnd(c,partner.before(),partner.after(),partnerStart);
                        }
                    }
                }
            }
            return new Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,changes);
        }
    }

    private static int indexOf(List<Map<String,String>> rows,String id) {
        for(int i=0;i<rows.size();i++)if(id.equals(rows.get(i).get("id")))return i;
        throw new IllegalArgumentException("入れ替え対象が設備内に見つかりません。");
    }

    /** 当該ｾｯｼｮﾝの直前操作だけ取消可能。取消後も監査ﾛｸﾞは残す。 */
    public void undo(Undo undo, User user) throws Exception {
        if (!user.edit())
            throw new IllegalArgumentException("編集権限がありません。");
        if (undo == null)
            throw new IllegalArgumentException("取り消せる操作がありません。");
        Database.transaction(c -> {
            for(var change:undo.changes())if(!change.delete())applyDailyProposal(c,change,user);
            HolidayPlanService.validate(c, undo.changes(), user);
            AdvancedPlanningService.checkLocks(c, undo.changes());
            AdvancedPlanningService.checkMoldsAndDowntimes(c, undo.changes());
            // 取消は確認済み変更の逆操作。既存の重複を理由に復元を妨げない。
            checkedOverlapSignature(c, undo.changes(), user);
            // 取消でも計画の手配番号が元に戻るため、日報実績との紐づけを同じﾄﾗﾝｻﾞｸｼｮﾝで再照合する。
            // 新規登録の取消・削除の取消を含め、以前と現在の手配番号を両方対象にする。
            Set<String> changedOrderNumbers = new LinkedHashSet<>();
            for (var change : undo.changes()) {
                rememberOrderChange(changedOrderNumbers, change);
                long id = Inputs.id(change.before().get("id")), version = Inputs.id(change.before().get("version"));
                changedOrderNumbers.addAll(LrPlanningService.ordersForPlan(c,id));
                if (change.delete()) {
                    dao.delete(c, PLAN, id, version, user);
                    continue;
                }
                if (Inputs.truth(change.before().get("deleted"))) {
                    if (!user.delete())
                        throw new IllegalArgumentException("復元権限がありません。");
                    if (dao.restore(c, PLAN, id, version) != 1)
                        throw new IllegalArgumentException("取消対象は更新されています。");
                }
                dao.save(c, PLAN, change.after(), id, version, user, null, null);
                changedOrderNumbers.addAll(LrPlanningService.restoreSides(c,change.after()));
                RecordDAO.audit(c, user, PLAN.table(), id, "UNDO", "{}");
            }
            // 計画の復元と実績ﾘﾝｸの更新を同じﾄﾗﾝｻﾞｸｼｮﾝで確定し、途中失敗時は全件戻す。
            if (!changedOrderNumbers.isEmpty())
                DailyReportSyncService.relinkOrders(c, changedOrderNumbers);
            return null;
        });
    }

    /** 未設定・納期超過・時間重複を同じ計画IDに関連づける。 */
    public static Map<String, List<String>> warnings(List<Map<String, String>> plans, LocalDate today) {
        return warnings(plans, today, Set.of());
    }

    /** 通知の設備重複だけは保存時と同じ実稼働区間で再判定する。 */
    public static Map<String,List<String>> warnings(Connection c, List<Map<String,String>> plans,
            LocalDate today, Set<LocalDate> holidays) throws SQLException {
        Map<String,List<String>> result = warnings(plans,today,holidays);
        for (List<String> messages : result.values()) messages.removeIf("設備重複"::equals);
        result.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        for (String id : PlanningOverlapService.conflictingPlanIds(c,plans))
            result.computeIfAbsent(id, ignored -> new ArrayList<>()).add("設備重複");
        return result;
    }

    /** 通知に必要な日付だけ工場ｶﾚﾝﾀﾞｰから読む。曜日標準も日別例外も同一条件で判定する。 */
    public static Set<LocalDate> holidayDates(Connection c,List<Map<String,String>> plans) throws SQLException {
        LocalDate earliest=null,latest=null;
        for(Map<String,String> plan:plans){
            try{
                LocalDateTime first=start(plan),last=end(plan);
                if(first!=null&&(earliest==null||first.toLocalDate().isBefore(earliest)))earliest=first.toLocalDate();
                if(last!=null&&(latest==null||last.toLocalDate().isAfter(latest)))latest=last.toLocalDate();
            }catch(java.time.DateTimeException ignored){/* 不正日時は別の入力検証で通知する。 */}
        }
        if(earliest==null)return Set.of();
        if(latest==null)latest=earliest;
        if(earliest.isBefore(LocalDate.of(2000,1,1)))earliest=LocalDate.of(2000,1,1);
        if(latest.isAfter(LocalDate.of(2100,12,31)))latest=LocalDate.of(2100,12,31);
        if(latest.isBefore(earliest))return Set.of();
        return FactoryCalendarPolicy.load(c).holidays(c,earliest,latest);
    }

    /** SQL投入等で残った過去の休日開始ﾃﾞｰﾀも警告対象にする。閲覧だけでは書き換えない。 */
    public static Map<String, List<String>> warnings(List<Map<String, String>> plans, LocalDate today,
                                                       Set<LocalDate> registeredHolidays) {
        Set<LocalDate> holidays = registeredHolidays == null ? Set.of() : registeredHolidays;
        Map<String, List<String>> result = new LinkedHashMap<>();
        record Interval(String id, LocalDateTime start, LocalDateTime end) {
        }
        Map<String, List<Interval>> machines = new HashMap<>();
        for (var p : plans) {
            List<String> messages = new ArrayList<>();
            LocalDateTime a,b;
            try {
                a=start(p);
                b=end(p);
            } catch (java.time.DateTimeException ex) {
                // 旧ﾃﾞｰﾀ1件の日時不正で工程表全体を表示不能にしない。
                messages.add("日時形式不正");
                result.put(p.get("id"),messages);
                continue;
            }
            // 連続運転でも「休日を跨ぐ」は許可、「休日に開始」は禁止。
            // 通常保存を通らずSQL投入されたﾃﾞｰﾀも見落とさない。
            if (a != null && holidays.contains(a.toLocalDate()))
                messages.add("休日開始違反");
            if (a == null || b == null)
                messages.add("日時未設定");
            if ((p.get("work_type") == null || "生産".equals(p.get("work_type")))
                    && p.get("item_id") == null && p.get("factory_part_id") == null)
                messages.add("品目未連携");
            String machine=Objects.toString(p.get("machine_code"),"").trim();
            if (!"完了".equals(p.get("status"))) {
                if(machine.isEmpty())messages.add("設備未設定");
                if (b != null && b.toLocalDate().isBefore(today))
                    messages.add("完了予定超過");
                if (p.get("due_date") != null && b != null) {
                    try {
                        if(b.toLocalDate().isAfter(LocalDate.parse(p.get("due_date"))))
                            messages.add("納期超過予定");
                    } catch (java.time.DateTimeException ex) {
                        messages.add("納期形式不正");
                    }
                }
                // 設備空欄の計画を同じ設備として比較すると、無関係な計画に重複警告が出る。
                if (!machine.isEmpty() && a != null && b != null && b.isAfter(a))
                    machines.computeIfAbsent(machine, k -> new ArrayList<>())
                            .add(new Interval(p.get("id"), a, b));
            }
            if (!messages.isEmpty())
                result.put(p.get("id"), messages);
        }
        // 設備別に開始順で走査し、全組合せ比較による大量件数時の遅延を避ける。
        Set<String> conflicts = new HashSet<>();
        for (var intervals : machines.values()) {
            intervals.sort(Comparator.comparing(Interval::start));
            Interval furthest = null;
            for (var interval : intervals) {
                if (furthest != null && interval.start().isBefore(furthest.end())) {
                    conflicts.add(interval.id());
                    conflicts.add(furthest.id());
                }
                if (furthest == null || interval.end().isAfter(furthest.end()))
                    furthest = interval;
            }
        }
        for (String id : conflicts)
            result.computeIfAbsent(id, k -> new ArrayList<>()).add("設備重複");
        return result;
    }
}
