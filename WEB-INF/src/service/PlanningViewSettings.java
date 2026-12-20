package service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import model.User;

/** 工場別DBの既存app_settingsで設備順と標準表示順を管理する。計画の日時・保存順は変更しない。 */
public final class PlanningViewSettings {
    private PlanningViewSettings() {}
    private static final Set<String> SORTS=Set.of("display_order","machine","due","start","registered","part","order","custom");
    private static final String PREFIX="planning.view.";
    private static final String MACHINE=PREFIX+"machine.";

    /** 新規設備の順位が無ければ末尾に置くため、登録済み順位だけ返す。 */
    public static Map<String,Object> load(Connection c,List<Map<String,String>> machines) throws SQLException {
        Map<String,String> settings=new HashMap<>();
        try(PreparedStatement ps=c.prepareStatement("SELECT setting_key,setting_value FROM app_settings " +
                "WHERE deleted=0 AND setting_key LIKE 'planning.view.%'");ResultSet rs=ps.executeQuery()) {
            while(rs.next())settings.put(rs.getString(1),rs.getString(2));
        }
        Map<String,Integer> ranks=new LinkedHashMap<>();
        for(Map<String,String> machine:machines) {
            String order=settings.get(MACHINE+machine.get("id"));
            if(order==null)continue;
            try {ranks.put(machine.get("code"),Integer.parseInt(order));}
            catch(NumberFormatException ignored) { /* 旧設定の不正値は標準順へ戻す。 */ }
        }
        Map<String,String> defaults=new LinkedHashMap<>();
        for(String field:List.of("primary","direction","second","secondDirection"))
            defaults.put(field,settings.getOrDefault(PREFIX+field,""));
        return Map.of("machineRanks",ranks,"sortDefaults",defaults);
    }

    private static void write(Connection c,String key,String value,User actor) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("INSERT INTO app_settings(setting_key,setting_value,updated_by) VALUES(?,?,?) " +
                "ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value),deleted=0,updated_by=VALUES(updated_by)," +
                "version=version+1,updated_at=CURRENT_TIMESTAMP")) {
            ps.setString(1,key);ps.setString(2,value);ps.setString(3,actor.id());ps.executeUpdate();
        }
    }
    /** 管理者が設定する工場共通の標準順。重複条件を保存前に拒否する。 */
    public static void saveSort(Connection c,String primary,String direction,String second,String secondDirection,User actor) throws SQLException {
        if(!actor.admin())throw new IllegalArgumentException("管理者のみ変更できます。");
        if(!SORTS.contains(primary)||!(second==null||second.isBlank()||SORTS.contains(second))||
                (second!=null&&!second.isBlank()&&second.equals(primary))||
                !Set.of("asc","desc").contains(direction)||!Set.of("asc","desc").contains(secondDirection))
            throw new IllegalArgumentException("並び順の設定を確認してください。");
        write(c,PREFIX+"primary",primary,actor);write(c,PREFIX+"direction",direction,actor);
        write(c,PREFIX+"second",second==null?"":second,actor);write(c,PREFIX+"secondDirection",secondDirection,actor);
    }
    /** 全設備IDの重複・欠落を検証してから順位を同一ﾄﾗﾝｻﾞｸｼｮﾝで保存する。 */
    public static void saveMachines(Connection c,List<String> ids,List<Map<String,String>> machines,User actor) throws SQLException {
        if(!actor.admin())throw new IllegalArgumentException("管理者のみ変更できます。");
        if(ids==null||ids.size()!=machines.size()||ids.size()>1000)
            throw new IllegalArgumentException("設備の選択件数を確認してください。");
        Set<String> known=new HashSet<>();for(Map<String,String> machine:machines)known.add(machine.get("id"));
        if(!known.equals(new HashSet<>(ids)))throw new IllegalArgumentException("設備候補が更新されました。再読込してください。");
        for(int n=0;n<ids.size();n++)write(c,MACHINE+ids.get(n),Integer.toString(n),actor);
    }
    /** 任意順だけを解除し、新規設備を含む元の自然順へ戻す。 */
    public static void resetMachines(Connection c,User actor) throws SQLException {
        if(!actor.admin())throw new IllegalArgumentException("管理者のみ変更できます。");
        try(PreparedStatement ps=c.prepareStatement("UPDATE app_settings SET deleted=1,version=version+1,updated_by=? " +
                "WHERE deleted=0 AND setting_key LIKE 'planning.view.machine.%'")) {
            ps.setString(1,actor.id());ps.executeUpdate();
        }
    }
}
