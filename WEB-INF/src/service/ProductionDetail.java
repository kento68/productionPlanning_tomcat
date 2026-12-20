package service;

import java.math.*;
import java.time.*;
import java.util.*;

/** ProductionStatusの材料内訳と「久しぶり生産」の条件を分離して再現する。 */
public final class ProductionDetail {
    public static String warning(LocalDate now, LocalDate previous, String yearSetting, String monthSetting) {
        if (previous == null)
            return "直近実績日未設定";
        Integer y = number(yearSetting), m = number(monthSetting);
        int months = Math.abs(now.getMonthValue() - previous.getMonthValue()),
                years = Math.abs(now.getYear() - previous.getYear());
        if (y == null && m != null) {
            if (previous.getYear() == now.getYear() && months > m
                    || previous.getYear() < now.getYear() && 12 - months > m)
                return "久しぶり生産";
        } else if (y != null && m == null) {
            if (years <= y && previous.getMonthValue() < now.getMonthValue())
                return "久しぶり生産1";
        } else if (y != null && m != null) {
            if (previous.getYear() < now.getYear() && years >= y && 12 - months > m)
                return "久しぶり生産";
        } else
            return "久しぶり生産の閾値未設定";
        return "";
    }

    private static Integer number(String s) {
        return s == null || s.isBlank() ? null : Integer.valueOf(s);
    }

    public static List<Map<String, Object>> materials(Map<String, String> plan, List<Map<String, String>> components) {
        List<Map<String, Object>> out = new ArrayList<>();
        BigDecimal qty = CompatibilityCalculator.number(plan, "required_quantity");
        for (var c : components)
            if (Objects.equals(c.get("item_id"), plan.get("item_id"))) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", c.get("material_code"));
                row.put("grams", c.get("unit_grams"));
                BigDecimal grams = CompatibilityCalculator.number(c, "unit_grams");
                if (qty != null && grams != null)
                    row.put("kg", qty.multiply(grams).divide(BigDecimal.valueOf(1000)));
                out.add(row);
            }
        return out;
    }
}
