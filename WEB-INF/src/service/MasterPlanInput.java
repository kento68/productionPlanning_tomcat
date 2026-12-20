package service;

import java.math.*;
import java.util.*;
import util.Inputs;

/** 新規生産計画・品目再選択時のﾏｽﾀ由来項目と実稼働工数。既存計画の保存値は明示操作まで保持。 */
public final class MasterPlanInput {
    private MasterPlanInput() {}
    public static boolean auto(Map<String,String> raw, Map<String,String> old) {
        if (!"生産".equals(Objects.toString(raw.get("work_type"),"生産"))) return false;
        return old == null || !"生産".equals(old.get("work_type")) ||
            !Objects.equals(Inputs.normalize(raw.get("factory_part_id")), Inputs.normalize(old.get("factory_part_id"))) ||
            "true".equals(raw.get("masterAuto"));
    }
    public static void applyMaster(Map<String,String> values, Map<String,String> item) {
        List<String> missing=new ArrayList<>();
        for (String key:List.of("partnumber","productname"))
            if (Inputs.normalize(item.get(key)).isEmpty()) missing.add(key.equals("partnumber")?"品番":"品名");
        try { positive(item.get("cycle")); } catch(RuntimeException ex){missing.add("ｻｲｸﾙ時間（秒）");}
        try { positive(item.get("cavity_count")).intValueExact(); } catch(RuntimeException ex){missing.add("取り数");}
        if(!missing.isEmpty()) throw new IllegalArgumentException("品目ﾏｽﾀの必須項目が未登録または不正です："+String.join("、",missing)+"。品目ﾏｽﾀを修正し、再選択してください。");
        values.put("factory_part_id", item.get("id"));
        values.put("item_id",null);
        values.put("display_name",item.get("partnumber")+" / "+item.get("productname"));
        values.put("cycle_seconds",item.get("cycle"));
        values.put("cavities",item.get("cavity_count"));
        for(String key:List.of("manual_hours","manual_end_date","manual_end_time")) values.put(key,null);
    }
    private static BigDecimal positive(String s) {
        BigDecimal n = new BigDecimal(Objects.toString(s,""));
        if(n.signum()<=0) throw new IllegalArgumentException("正の値が必要です。");
        return n;
    }
    /** 実際のｼｮｯﾄ数（端数切上げ）×ｻｲｸﾙ。既存ｶﾞﾝﾄの時間単位に合わせて時間を切り上げる。 */
    public static long hours(Map<String,String> v) {
        try {
            BigDecimal qty=positive(v.get("required_quantity")); qty.longValueExact();
            BigDecimal shots=qty.divide(positive(v.get("cavities")),0,RoundingMode.CEILING);
            long h=shots.multiply(positive(v.get("cycle_seconds"))).divide(BigDecimal.valueOf(3600),0,RoundingMode.CEILING).longValueExact();
            if(h<1 || h>8760)throw new IllegalArgumentException();
            return h;
        } catch(RuntimeException ex) { throw new IllegalArgumentException("必要個数は正の整数、計算工数は1～8760時間になるように指定してください。成形条件も確認してください。"); }
    }
}
