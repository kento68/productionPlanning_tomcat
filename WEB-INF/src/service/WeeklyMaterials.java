package service;

import java.math.*;
import java.time.*;
import java.util.*;

/** Time2の抽出→同品名の区間和→休日除外→24時間量の順序を再現する。 */
public final class WeeklyMaterials {
    /**
     * 対象開始日から8日間の材料必要量を返す。
     * 
     * @param first
     *            対象開始日（両端を含む8日間）
     * @param plans
     *            削除されていない計画。入力順を帳票の行順に使用
     * @param items
     *            品目条件。同一検索ｷｰは最後の行が有効
     * @param components
     *            品目ごとの材料構成。単量未設定は計算保留
     * @param stocks
     *            在庫履歴。同時刻の場合は後の行を優先
     * @param holidays
     *            年を含む休日。この集計では工数計算の年無視規則を使用しない
     * @return 計算値または保留理由を含む帳票行（重複行も維持）
     */
    public List<Map<String, Object>> calculate(LocalDate first, List<Map<String, String>> plans,
            List<Map<String, String>> items, List<Map<String, String>> components, List<Map<String, String>> stocks,
            Set<LocalDate> holidays) {
        // 品名・品目ID・材料名で索引化する。重複ﾏｽﾀは元処理と同じ「最後の一致」を採用する。
        Map<String, Map<String, String>> lastItemByName = new HashMap<>();
        for (var item : items)
            lastItemByName.put(item.get("search_key"), item);
        Map<String, List<Map<String, String>>> componentsByItem = new HashMap<>();
        for (var component : components)
            componentsByItem.computeIfAbsent(component.get("item_id"), key -> new ArrayList<>()).add(component);
        Map<String, Map<String, String>> latestStockByMaterial = new HashMap<>();
        for (var stock : stocks) {
            var latest = latestStockByMaterial.get(stock.get("material_code"));
            // 同時刻の在庫は入力順の後ろを優先し、従来の>=判定を維持する。
            if (latest == null || stock.get("observed_at").compareTo(latest.get("observed_at")) >= 0)
                latestStockByMaterial.put(stock.get("material_code"), stock);
        }
        // 同一品名の稼働日の和集合は8日分だけ一度計算し、各材料行で共有する。
        Map<String, boolean[]> activeByName = new HashMap<>();
        List<Window> windows = new ArrayList<>();
        for (var plan : plans) {
            // 型替え・清掃などは材料を消費する「生産」計画として計上しない。
            if (plan.get("work_type") != null && !"生産".equals(plan.get("work_type")))
                continue;
            LocalDate end = CompatibilityCalculator.endDate(plan);
            if (plan.get("start_date") == null || end == null)
                continue;
            LocalDate start = LocalDate.parse(plan.get("start_date"));
            windows.add(new Window(plan, start, end));
            boolean[] active = activeByName.computeIfAbsent(plan.get("display_name"), key -> new boolean[8]);
            for (int dayIndex = 0; dayIndex < 8; dayIndex++) {
                LocalDate day = first.plusDays(dayIndex);
                if (!day.isBefore(start) && !day.isAfter(end))
                    active[dayIndex] = true;
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        // 計画と材料行の出力順・重複行は維持する。数量集約へ勝手に置き換えない。
        for (Window window : windows) {
            Map<String, String> p = window.plan();
            LocalDate start = window.start(), end = window.end();
            boolean include = false;
            // 最初の抽出は厳密不等号。開始日・終了日しか含まない計画は現行仕様で抽出されない。
            for (int d = 0; d < 8; d++) {
                LocalDate day = first.plusDays(d);
                if (day.isAfter(start) && day.isBefore(end))
                    include = true;
            }
            if (!include)
                continue;
            Map<String, String> item = lastItemByName.get(p.get("display_name"));
            if (item == null) {
                out.add(Map.of("plan", p, "error", "品目ﾏｽﾀ未一致"));
                continue;
            }
            boolean found = false;
            for (Map<String, String> component : componentsByItem.getOrDefault(item.get("id"), List.of())) {
                found = true;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("plan", p);
                r.put("material", component.get("material_code"));
                r.put("slot", component.get("slot"));
                try {
                    BigDecimal daily = CompatibilityCalculator.dailyKg(
                            CompatibilityCalculator.number(p, "cycle_seconds"),
                            CompatibilityCalculator.number(component, "unit_grams"));
                    List<BigDecimal> days = new ArrayList<>();
                    BigDecimal total = BigDecimal.ZERO;
                    for (int d = 0; d < 8; d++) {
                        LocalDate day = first.plusDays(d);
                        boolean active = activeByName.get(p.get("display_name"))[d];
                        BigDecimal amount = active && !holidays.contains(day) ? daily : BigDecimal.ZERO;
                        days.add(amount);
                        total = total.add(amount);
                    }
                    Map<String, String> latest = latestStockByMaterial.get(component.get("material_code"));
                    r.put("daily", daily);
                    r.put("days", days);
                    r.put("total", total);
                    if (latest != null) {
                        BigDecimal stock = new BigDecimal(latest.get("quantity_kg"));
                        r.put("stock", stock);
                        r.put("remaining", stock.subtract(total));
                    } else {
                        // VBAの空欄在庫は減算時に0として評価される。元の欠落状態は警告として残す。
                        r.put("remaining", total.negate());
                        r.put("warning", "在庫未取得（Excel互換の残量は0kgから減算）");
                    }
                } catch (IllegalArgumentException ex) {
                    r.put("error", ex.getMessage());
                }
                out.add(r);
            }
            if (!found)
                out.add(Map.of("plan", p, "error", "材料構成未登録"));
        }
        return out;
    }
    /** 同じ計画の日付文字列を内側ﾙｰﾌﾟで何度も解析しないための一時ﾃﾞｰﾀ。 */
    private record Window(Map<String, String> plan, LocalDate start, LocalDate end) {
    }
}
