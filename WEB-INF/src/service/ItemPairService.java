package service;

import java.sql.*;
import java.util.*;
import java.math.BigDecimal;
import dao.FactoryMasterDAO;
import model.FactoryMaster;
import model.User;
import util.Database;

/** 外部品目ﾏｽﾀのL・R組合せを工場別計画DBで管理する。品目本体は更新しない。 */
public final class ItemPairService {
    private ItemPairService() { }

    public static List<Map<String,String>> list(Connection c) throws SQLException {
        List<Map<String,String>> result=new ArrayList<>();
        try(PreparedStatement p=c.prepareStatement("SELECT id,left_item_id,right_item_id,standard_mode,version " +
                "FROM item_lr_pairs WHERE deleted=0 ORDER BY id LIMIT 10001"); ResultSet rs=p.executeQuery()) {
            while(rs.next()) {
                if(result.size()>=10000)throw new IllegalArgumentException("L・R組合せが多すぎます。管理者に確認してください。");
                Map<String,String> row=new LinkedHashMap<>();
                for(String key:List.of("id","left_item_id","right_item_id","standard_mode","version"))row.put(key,rs.getString(key));
                result.add(row);
            }
        }
        return result;
    }

    /** 品目一覧では検索に一致した品目の相手も加え、L・Rを隣接した2行として返す。 */
    public static List<List<Map<String,String>>> groupsForList(List<Map<String,String>> allItems,
            List<Map<String,String>> matchedItems, Map<String,Map<String,String>> pairs) {
        Map<String,Map<String,String>> byId=new HashMap<>();
        for(var item:allItems)byId.put(item.get("id"),item);
        Set<String> visibleIds=new HashSet<>();
        for(var item:matchedItems) {
            String id=item.get("id");
            visibleIds.add(id);
            Map<String,String> pair=pairs.get(id);
            if(pair!=null) {
                String partner=id.equals(pair.get("left_item_id"))?pair.get("right_item_id"):pair.get("left_item_id");
                // 相手が別工場・別区分に存在する場合は、一覧へ混入させない。
                if(byId.containsKey(partner))visibleIds.add(partner);
            }
        }
        Map<String,List<Map<String,String>>> grouped=new HashMap<>();
        for(String id:visibleIds) {
            Map<String,String> item=byId.get(id);
            if(item==null)continue;
            Map<String,String> pair=pairs.get(id);
            String key=pair==null?"item:"+id:"pair:"+pair.get("id");
            grouped.computeIfAbsent(key,ignored->new ArrayList<>()).add(item);
        }
        List<List<Map<String,String>>> result=new ArrayList<>(grouped.values());
        for(var group:result)group.sort(Comparator.comparingInt(item -> {
            Map<String,String> pair=pairs.get(item.get("id"));
            return pair!=null&&item.get("id").equals(pair.get("right_item_id"))?1:0;
        }));
        // 組ごとの先頭IDで並べ、組合せの有無にかかわらず順序を安定させる。
        result.sort(Comparator.comparingLong(group -> group.stream()
                .mapToLong(item -> Long.parseLong(item.get("id"))).min().orElse(Long.MAX_VALUE)));
        return result;
    }

    public static Map<String,String> byItem(Connection c,long itemId) throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT id,left_item_id,right_item_id,standard_mode,version " +
                "FROM item_lr_pairs WHERE deleted=0 AND (left_item_id=? OR right_item_id=?) LIMIT 2")) {
            p.setLong(1,itemId);p.setLong(2,itemId);
            try(ResultSet rs=p.executeQuery()) {
                if(!rs.next())return null;
                Map<String,String> row=new LinkedHashMap<>();
                for(String key:List.of("id","left_item_id","right_item_id","standard_mode","version"))row.put(key,rs.getString(key));
                if(rs.next())throw new IllegalArgumentException("同じ品目に複数のL・R組合せがあります。管理者に確認してください。");
                return row;
            }
        }
    }

    /** 対になる品目が当該工場・区分にあることを外部ﾏｽﾀのDAOで再確認する。 */
    public static Map<String,String> save(long left,long right,String mode,Long pairId,Long version,User user) throws Exception {
        if(left==right)throw new IllegalArgumentException("L側とR側には別の品番を指定してください。");
        if(!Set.of("SAME_MACHINE","SEPARATE_MACHINE").contains(mode))
            throw new IllegalArgumentException("標準成形方式を選択してください。");
        FactoryMasterDAO master=new FactoryMasterDAO();
        // 組合せだけ先に登録すると計画作成時に工数を計算できないため、左右の保存済みﾏｽﾀを検査する。
        validateItemForPair(master.find(FactoryMaster.of("Items"),left),"L側");
        validateItemForPair(master.find(FactoryMaster.of("Items"),right),"R側");
        return Database.transaction(c -> {
            // 左右を入れ替えた同時登録も防ぐため、工場別DB上で短時間だけ直列化する。
            try(PreparedStatement lock=c.prepareStatement("SELECT GET_LOCK(?,5)")) {
                lock.setString(1,"pp_item_pair_"+util.FactoryConfig.code());
                try(ResultSet rs=lock.executeQuery()) { if(!rs.next()||rs.getInt(1)!=1)
                    throw new IllegalArgumentException("組合せを更新中です。少し待って再試行してください。"); }
            }
            // 接続を閉じるまでｱﾄﾞﾊﾞｲｻﾞﾘﾛｯｸを保持し、Database.transactionのCOMMIT後に解放する。
            {
                for(long item:List.of(left,right)) {
                    Map<String,String> prior=byItem(c,item);
                    if(prior!=null && (pairId==null || !Long.toString(pairId).equals(prior.get("id"))))
                        throw new IllegalArgumentException("選択した品番は別のL・R組合せに登録済みです。");
                }
                long id;
                if(pairId==null) {
                    try(PreparedStatement p=c.prepareStatement("INSERT INTO item_lr_pairs " +
                            "(left_item_id,right_item_id,standard_mode,updated_by) VALUES (?,?,?,?)",Statement.RETURN_GENERATED_KEYS)) {
                        p.setLong(1,left);p.setLong(2,right);p.setString(3,mode);p.setString(4,user.id());p.executeUpdate();
                        try(ResultSet rs=p.getGeneratedKeys()) {if(!rs.next())throw new SQLException("組合せIDを取得できません。");id=rs.getLong(1);}
                    }
                } else {
                    if(version==null)throw new IllegalArgumentException("組合せの版番号がありません。再読込してください。");
                    try(PreparedStatement verify=c.prepareStatement("SELECT left_item_id,right_item_id FROM item_lr_pairs WHERE id=? AND deleted=0 FOR UPDATE")) {
                        verify.setLong(1,pairId);
                        try(ResultSet rs=verify.executeQuery()) {
                            if(!rs.next() || (rs.getLong(1)!=left && rs.getLong(1)!=right && rs.getLong(2)!=left && rs.getLong(2)!=right))
                                throw new IllegalArgumentException("現在の品目と組合せが一致しません。再読込してください。");
                        }
                    }
                    try(PreparedStatement p=c.prepareStatement("UPDATE item_lr_pairs SET left_item_id=?,right_item_id=?,standard_mode=?," +
                            "version=version+1,updated_by=? WHERE id=? AND version=? AND deleted=0")) {
                        p.setLong(1,left);p.setLong(2,right);p.setString(3,mode);p.setString(4,user.id());p.setLong(5,pairId);p.setLong(6,version);
                        if(p.executeUpdate()!=1)throw new IllegalArgumentException("組合せが更新されています。再読込してください。");
                    }
                    id=pairId;
                }
                return Map.of("id",Long.toString(id),"left_item_id",Long.toString(left),"right_item_id",Long.toString(right),"standard_mode",mode);
            }
        });
    }

    /** L/R計画に必要な品目ﾏｽﾀ項目を確認し、不足した側と項目名を利用者へ返す。 */
    private static void validateItemForPair(Map<String,String> item,String side) {
        List<String> missing=new ArrayList<>();
        if(Objects.toString(item.get("partnumber"),"").isBlank())missing.add("品番");
        if(Objects.toString(item.get("productname"),"").isBlank())missing.add("品名");
        for(String key:List.of("cycle","cavity_count")) {
            String value=Objects.toString(item.get(key),"").trim();
            try {
                if(value.isEmpty()||new BigDecimal(value).compareTo(BigDecimal.ZERO)<=0
                        ||("cavity_count".equals(key)&&new BigDecimal(value).stripTrailingZeros().scale()>0))
                    missing.add("cycle".equals(key)?"ｻｲｸﾙ（秒）":"取り数");
            }catch(NumberFormatException ex){missing.add("cycle".equals(key)?"ｻｲｸﾙ（秒）":"取り数");}
        }
        if(!missing.isEmpty())throw new IllegalArgumentException(side+"の品目ﾏｽﾀに未設定・不正な必須項目があります："
                +String.join("・",missing)+"。品目本体を先に保存してください。");
    }

    /** 組合せだけ論理解除する。品目と既存の生産計画は保持する。 */
    public static void remove(long pairId,long version,long itemId,User user) throws Exception {
        Database.transaction(c -> {
            try(PreparedStatement p=c.prepareStatement("UPDATE item_lr_pairs SET deleted=1,version=version+1,updated_by=? " +
                    "WHERE id=? AND version=? AND deleted=0 AND (left_item_id=? OR right_item_id=?)")) {
                p.setString(1,user.id());p.setLong(2,pairId);p.setLong(3,version);p.setLong(4,itemId);p.setLong(5,itemId);
                if(p.executeUpdate()!=1)throw new IllegalArgumentException("組合せが更新されています。再読込してください。");
            }
            return null;
        });
    }
}
