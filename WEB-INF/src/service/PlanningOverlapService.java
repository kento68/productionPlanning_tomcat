package service;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import model.PlanningEdit.Change;

/** 設備の実稼働区間だけを比較する共通の重複判定。休日・非稼働区間は設備占有から除く。 */
public final class PlanningOverlapService {
    private PlanningOverlapService() { }

    private record Slot(String key, Map<String,String> plan, String machine,
                        LocalDateTime start, LocalDateTime end) { }

    private static Slot slot(String key, Map<String,String> plan) {
        if (plan == null) return null;
        LocalDateTime start = PlanningService.start(plan), end = PlanningService.end(plan);
        String machine = Objects.toString(plan.get("machine_code"), "").trim();
        return start == null || end == null || !end.isAfter(start) || machine.isEmpty()
                ? null : new Slot(key, plan, machine, start, end);
    }

    /** 変更案だけを候補とし、検索や表示期間に依存せず保存済み計画と照合する。 */
    public static String signature(Connection c, List<Map<String,String>> existing,
                                   List<Change> changes) throws SQLException {
        Set<String> replaced = new HashSet<>(), candidates = new HashSet<>();
        for (Change change : changes)
            if (change.before() != null && change.before().get("id") != null)
                replaced.add(change.before().get("id"));
        List<Slot> all = new ArrayList<>();
        for (Map<String,String> plan : existing) {
            if (replaced.contains(plan.get("id"))) continue;
            Slot value = slot("db:" + plan.get("id"), plan);
            if (value != null) all.add(value);
        }
        for (int i = 0; i < changes.size(); i++) {
            Change change = changes.get(i);
            if (change.delete()) continue;
            Slot value = slot("proposal:" + i, change.after());
            if (value != null) {
                all.add(value);
                candidates.add(value.key());
            }
        }
        return String.join("\n", overlaps(c, all, candidates));
    }

    /** 既存の通知にも同じ稼働区間計算を使い、画面だけの誤警告を防ぐ。 */
    public static Set<String> conflictingPlanIds(Connection c, List<Map<String,String>> plans) throws SQLException {
        List<Slot> all = new ArrayList<>();
        for (Map<String,String> plan : plans) {
            Slot value = slot("db:" + plan.get("id"), plan);
            if (value != null) all.add(value);
        }
        Set<String> keys = new HashSet<>();
        for (Slot value : all) keys.add(value.key());
        Set<String> ids = new HashSet<>();
        for (String detail : overlaps(c, all, keys)) {
            String[] fields = detail.split("\\|", -1);
            if (fields.length >= 3) {
                if (fields[1].startsWith("db:")) ids.add(fields[1].substring(3));
                if (fields[2].startsWith("db:")) ids.add(fields[2].substring(3));
            }
        }
        return ids;
    }

    private static List<MachineWorkCalendar.Window> running(Connection c, Slot slot,
            Map<String,List<MachineWorkCalendar.Window>> cache) throws SQLException {
        List<MachineWorkCalendar.Window> found = cache.get(slot.key());
        if (found != null) return found;
        found = PlanningAvailabilityService.runningWindows(c, slot.plan(), slot.start(), slot.end());
        cache.put(slot.key(), found);
        return found;
    }

    /** 半開区間を使い、停止区間だけで重なる予定や境界で接する予定を除外する。 */
    private static SortedSet<String> overlaps(Connection c, List<Slot> all, Set<String> candidates)
            throws SQLException {
        Map<String,List<Slot>> machines = new HashMap<>();
        for (Slot value : all) machines.computeIfAbsent(value.machine(), ignored -> new ArrayList<>()).add(value);
        Map<String,List<MachineWorkCalendar.Window>> cache = new HashMap<>();
        SortedSet<String> details = new TreeSet<>();
        for (List<Slot> slots : machines.values()) {
            slots.sort(Comparator.comparing(Slot::start).thenComparing(Slot::end));
            List<Slot> active = new ArrayList<>();
            for (Slot next : slots) {
                active.removeIf(previous -> !previous.end().isAfter(next.start()));
                for (Slot previous : active) {
                    if (!candidates.contains(previous.key()) && !candidates.contains(next.key())) continue;
                    if (previous.key().equals(next.key())) continue;
                    // 同一設備で同時成形するL/Rは一組の計画であり、互いを設備重複と数えない。
                    String leftSet = Objects.toString(previous.plan().get("lr_set_id"), "");
                    if (!leftSet.isBlank() && leftSet.equals(next.plan().get("lr_set_id"))) continue;
                    for (MachineWorkCalendar.Window first : running(c, previous, cache))
                        for (MachineWorkCalendar.Window second : running(c, next, cache)) {
                            LocalDateTime from = first.start().isAfter(second.start()) ? first.start() : second.start();
                            LocalDateTime to = first.end().isBefore(second.end()) ? first.end() : second.end();
                            if (!to.isAfter(from)) continue;
                            String left = previous.key().compareTo(next.key()) < 0 ? previous.key() : next.key();
                            String right = previous.key().compareTo(next.key()) < 0 ? next.key() : previous.key();
                            details.add(next.machine() + "|" + left + "|" + right + "|" + from + "|" + to);
                        }
                }
                active.add(next);
            }
        }
        return details;
    }
}
