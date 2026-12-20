package service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import dao.FactoryMasterDAO;
import dao.RecordDAO;
import model.FactoryMaster;
import model.Entity;
import model.PlanningEdit;
import model.User;
import util.Inputs;

/** L/Rの2品番を共通設備1本または設備別2本の計画へ変換する。確定は通常計画と同じDB取引で行う。 */
public final class LrPlanningService {
    private LrPlanningService() { }

    /** 設備別L/R計画の相手IDをDBの側情報から取得する。同一設備の1計画は対象外。 */
    public static String pairedPlanId(Connection c, String planId) throws Exception {
        String sql="SELECT other.plan_id FROM plan_lr_sides own "
                +"JOIN plan_lr_sets pair ON pair.id=own.set_id AND pair.deleted=0 "
                +"JOIN plan_lr_sides other ON other.set_id=own.set_id AND other.plan_id<>own.plan_id "
                +"WHERE own.plan_id=? AND pair.mode='SEPARATE_MACHINE'";
        try(PreparedStatement p=c.prepareStatement(sql)) {
            p.setLong(1,Inputs.id(planId));
            try(ResultSet rs=p.executeQuery()) {
                if(!rs.next())return null;
                String partner=rs.getString(1);
                if(rs.next())throw new IllegalArgumentException("L/Rの相手計画が複数あります。組合せを確認してください。");
                return partner;
            }
        }
    }

    /** 工程表の表示専用。保存済みL/R計画とﾏｽﾀ登録だけの単品計画を区別して返す。 */
    public static Map<String,Map<String,String>> displayLabels(Connection c,List<Map<String,String>> plans) throws Exception {
        Map<String,Map<String,String>> labels=new HashMap<>();
        Set<Long> planIds=new LinkedHashSet<>(),itemIds=new LinkedHashSet<>();
        for(var plan:plans) {
            String set=Objects.toString(plan.get("lr_set_id"),"");
            if(!set.isBlank())planIds.add(Inputs.id(plan.get("id")));
            String item=Objects.toString(plan.get("factory_part_id"),"");
            if(!item.isBlank())itemIds.add(Inputs.id(item));
        }
        // 実際にL/Rｾｯﾄとして保存された計画は、側ﾃｰﾌﾞﾙを正本として表示する。
        List<Long> planValues=new ArrayList<>(planIds);
        for(int from=0;from<planValues.size();from+=400) {
            List<Long> batch=planValues.subList(from,Math.min(from+400,planValues.size()));
            String marks=String.join(",",Collections.nCopies(batch.size(),"?"));
            String sql="SELECT s.plan_id,s.side,s.set_id,t.mode,s.item_id,s.order_no,"
                    +"s.required_quantity,s.order_quantity,s.cavities,s.due_date FROM plan_lr_sides s "
                    +"JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 WHERE s.plan_id IN ("+marks+")";
            try(PreparedStatement p=c.prepareStatement(sql)) {
                for(int n=0;n<batch.size();n++)p.setLong(n+1,batch.get(n));
                try(ResultSet rs=p.executeQuery()) {while(rs.next()) {
                    String id=rs.getString("plan_id"),side=rs.getString("side");
                    Map<String,String> label=labels.get(id);
                    if(label==null) {
                        label=new LinkedHashMap<>();label.put("kind","plan");label.put("side",side);
                        label.put("mode",rs.getString("mode"));label.put("setId",rs.getString("set_id"));
                        labels.put(id,label);
                    } else if(!side.equals(label.get("side")))label.put("side","L/R");
                    // 同一設備の1計画をL/Rの2行で描くため、側ごとの品目・手配・数量を保持する。
                    if("SAME_MACHINE".equals(rs.getString("mode"))) {
                        label.put(side+"ItemId",rs.getString("item_id"));
                        label.put(side+"OrderNo",rs.getString("order_no"));
                        label.put(side+"Quantity",rs.getString("required_quantity"));
                        label.put(side+"OrderQuantity",rs.getString("order_quantity"));
                        label.put(side+"Cavities",rs.getString("cavities"));
                        label.put(side+"DueDate",rs.getString("due_date"));
                    }
                }}
            }
        }
        Set<Long> sameItems=new LinkedHashSet<>();
        for(var label:labels.values())if("SAME_MACHINE".equals(label.get("mode")))
            for(String side:List.of("L","R")) {
                String value=label.get(side+"ItemId");
                if(value!=null&&!value.isBlank())sameItems.add(Inputs.id(value));
            }
        if(!sameItems.isEmpty()) {
            // 品目ﾏｽﾀの工場・区分条件を必ず通し、他工場の名称を表示しない。
            Map<String,Map<String,String>> items=new HashMap<>();
            for(var item:new FactoryMasterDAO().findItemsByIds(FactoryMaster.of("Items"),sameItems))
                items.put(item.get("id"),item);
            for(var label:labels.values())if("SAME_MACHINE".equals(label.get("mode")))
                for(String side:List.of("L","R")) {
                    Map<String,String> item=items.get(label.get(side+"ItemId"));
                    if(item!=null)label.put(side+"Name",item.get("partnumber")+" / "+item.get("productname"));
                }
        }
        // 既存の単品計画はL/Rｾｯﾄと誤認させず、品目ﾏｽﾀの登録側だけを表示する。
        Map<String,Map<String,String>> itemSides=new HashMap<>();
        List<Long> itemValues=new ArrayList<>(itemIds);
        for(int from=0;from<itemValues.size();from+=250) {
            List<Long> batch=itemValues.subList(from,Math.min(from+250,itemValues.size()));
            String marks=String.join(",",Collections.nCopies(batch.size(),"?"));
            String sql="SELECT left_item_id,right_item_id,standard_mode FROM item_lr_pairs WHERE deleted=0 "
                    +"AND (left_item_id IN ("+marks+") OR right_item_id IN ("+marks+"))";
            try(PreparedStatement p=c.prepareStatement(sql)) {
                int n=1;for(long id:batch)p.setLong(n++,id);for(long id:batch)p.setLong(n++,id);
                try(ResultSet rs=p.executeQuery()) {while(rs.next()) {
                    String mode=rs.getString("standard_mode");
                    itemSides.put(rs.getString("left_item_id"),Map.of("kind","master","side","L","mode",mode));
                    itemSides.put(rs.getString("right_item_id"),Map.of("kind","master","side","R","mode",mode));
                }}
            }
        }
        for(var plan:plans)if(!labels.containsKey(plan.get("id"))) {
            Map<String,String> side=itemSides.get(plan.get("factory_part_id"));
            if(side!=null)labels.put(plan.get("id"),side);
        }
        return labels;
    }

    /** 通常編集で側別数量・手配番号を片側だけ変更し、L/Rの実績を取り違えないようにする。 */
    public static void validateOrdinaryChange(PlanningEdit.Change change) {
        if(change.before()==null || change.after()==null || change.before().get("lr_set_id")==null ||
                change.before().get("lr_set_id").isBlank() || change.after().get("_lr_tag")!=null)return;
        for(String key:List.of("factory_part_id","order_no","required_quantity","cavities","cycle_seconds","due_date"))
            if(!Objects.equals(Objects.toString(change.before().get(key),""),Objects.toString(change.after().get(key),"")))
                throw new IllegalArgumentException("L/R計画の品目・数量・手配No.・納期は側別情報と一緒に編集してください。");
    }

    /** 取消・削除では左右の手配番号をともに再照合し、削除側の実績ﾘﾝｸを残さない。 */
    public static List<String> ordersForPlan(Connection c,long planId) throws java.sql.SQLException {
        List<String> result=new ArrayList<>();
        try(PreparedStatement p=c.prepareStatement("SELECT s.order_no FROM plan_lr_sides s " +
                "JOIN plan_lr_sets t ON t.id=s.set_id AND t.deleted=0 WHERE s.plan_id=?")) {
            p.setLong(1,planId);
            try(ResultSet rs=p.executeQuery()){while(rs.next())result.add(Objects.toString(rs.getString(1),""));}
        }
        return result;
    }

    /** 直前取消で計画本体と側別手配番号・必要数を同じ取引内に戻す。 */
    public static List<String> restoreSides(Connection c,Map<String,String> original) throws Exception {
        String setText=original.get("lr_set_id");
        if(setText==null||setText.isBlank())return List.of();
        long setId=Inputs.id(setText),planId=Inputs.id(original.get("id"));
        List<String> restoredOrders=new ArrayList<>();
        for(String side:List.of("L","R")) {
            String prefix="_lr_restore_"+side+"_";
            if(!original.containsKey(prefix+"item_id"))continue;
            String order=original.get(prefix+"order_no");
            try(PreparedStatement p=c.prepareStatement("UPDATE plan_lr_sides SET item_id=?,order_no=?," +
                    "required_quantity=?,order_quantity=?,cavities=?,due_date=? WHERE set_id=? AND side=? AND plan_id=?")) {
                p.setLong(1,Inputs.id(original.get(prefix+"item_id")));
                p.setString(2,order==null||order.isBlank()?null:order);
                p.setBigDecimal(3,new BigDecimal(original.get(prefix+"required_quantity")));
                String orderQuantity=original.get(prefix+"order_quantity");
                if(orderQuantity==null||orderQuantity.isBlank())p.setNull(4,java.sql.Types.DECIMAL);
                else p.setBigDecimal(4,new BigDecimal(orderQuantity));
                p.setBigDecimal(5,new BigDecimal(original.get(prefix+"cavities")));
                String due=original.get(prefix+"due_date");
                if(due==null||due.isBlank())p.setNull(6,java.sql.Types.DATE);else p.setDate(6,java.sql.Date.valueOf(due));
                p.setLong(7,setId);p.setString(8,side);p.setLong(9,planId);
                if(p.executeUpdate()!=1)throw new IllegalArgumentException("L/Rの取消対象が更新されています。再読込してください。");
            }
            restoredOrders.add(Objects.toString(order,""));
        }
        try(PreparedStatement p=c.prepareStatement("UPDATE plan_lr_sets SET group_id=?,version=version+1 WHERE id=? AND deleted=0")) {
            String group=original.get("group_id");
            if(group==null||group.isBlank())p.setNull(1,java.sql.Types.BIGINT);else p.setLong(1,Inputs.id(group));
            p.setLong(2,setId);
            if(p.executeUpdate()!=1)throw new IllegalArgumentException("L/Rｾｯﾄの取消対象がありません。");
        }
        return restoredOrders;
    }

    private static BigDecimal positiveInteger(String value,String label) {
        try {
            BigDecimal result=new BigDecimal(Inputs.normalize(value));
            result.toBigIntegerExact();
            if(result.signum()>0 && result.compareTo(new BigDecimal("999999999"))<=0)
                return new BigDecimal(result.toBigIntegerExact());
        } catch(Exception ignored) { /* 入力誤りは項目名付きの業務ﾒｯｾｰｼﾞへまとめる。 */ }
        throw new IllegalArgumentException(label+"は正の整数で入力してください。");
    }

    private static String order(String raw,String label) {
        String value=Inputs.normalize(raw);
        Inputs.safe(value);
        if(value.length()>100)throw new IllegalArgumentException(label+"は100文字以内で入力してください。");
        if(!value.isBlank()&&!value.matches("[A-Za-z0-9_.-]+"))
            throw new IllegalArgumentException(label+"は半角英数字と . _ - で入力してください。");
        return value;
    }

    private static BigDecimal decimal(String raw,String label) {
        try {
            // 保存済みの38.000000は38として扱い、有効な端数38.5は丸めず保持する。
            BigDecimal value=new BigDecimal(Inputs.normalize(raw)).stripTrailingZeros();
            if(value.signum()>0 && value.compareTo(new BigDecimal("36000"))<=0 && value.scale()<=2)return value;
        } catch(Exception ignored) { /* 不正なｻｲｸﾙ値を明確な入力ｴﾗｰにする。 */ }
        throw new IllegalArgumentException(label+"は0より大きい秒数を入力してください。");
    }

    private static Map<String,String> storedSide(Connection c,long setId,String side) throws java.sql.SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT * FROM plan_lr_sides WHERE set_id=? AND side=?")) {
            p.setLong(1,setId);p.setString(2,side);
            try(ResultSet rs=p.executeQuery()) {
                if(!rs.next())throw new IllegalArgumentException("L/R側情報がありません。管理者に確認してください。");
                return RecordDAO.row(rs);
            }
        }
    }

    private static void rememberSide(Map<String,String> plan,Map<String,String> side) {
        String prefix="_lr_restore_"+side.get("side")+"_";
        for(String key:List.of("item_id","order_no","required_quantity","order_quantity","cavities","due_date"))
            plan.put(prefix+key,Objects.toString(side.get(key),""));
    }

    /** 画面の2品番を工場別ﾏｽﾀで照合し、保存前に工数と2本の衝突を通常の差分確認へ渡す。 */
    public static PlanningEdit.Proposal propose(Connection c,Map<String,String> primaryRaw,
            String otherIdText,String otherQuantityText,String otherOrderQuantityText,String otherOrderText,String otherDueText,
            String otherMachine,String otherStartDate,String otherStartTime,String otherVersion,
            String mode,String commonCycleText)
            throws Exception {
        if(!List.of("SAME_MACHINE","SEPARATE_MACHINE").contains(mode))
            throw new IllegalArgumentException("L/Rの生産方式を選択してください。");
        if(!"生産".equals(Objects.toString(primaryRaw.get("work_type"),"生産")))
            throw new IllegalArgumentException("L/Rｾｯﾄは生産計画で設定してください。");
        String planText=Objects.toString(primaryRaw.get("id"),"");
        Map<String,String> oldPrimary=null,oldSecondary=null,oldPrimarySide=null,oldOtherSide=null;
        Long setId=null,setVersion=null;
        String side=Objects.toString(primaryRaw.get("lrPrimarySide"),"L");
        if(!List.of("L","R").contains(side))throw new IllegalArgumentException("L側・R側を選択してください。");
        String opposite="L".equals(side)?"R":"L";
        if(!planText.isBlank()) {
            oldPrimary=new RecordDAO().find(c,Entity.byRoute("Plans"),Inputs.id(planText));
            if(!Objects.equals(oldPrimary.get("version"),primaryRaw.get("version")))
                throw new IllegalArgumentException("他の担当者が計画を更新しています。再読込してください。");
            String storedSet=Objects.toString(oldPrimary.get("lr_set_id"),"");
            if(storedSet.isBlank())throw new IllegalArgumentException("単品計画をL/Rへ変更する場合は新規計画として作成してください。");
            setId=Inputs.id(storedSet);
            String storedMode;
            try(PreparedStatement p=c.prepareStatement("SELECT mode,version FROM plan_lr_sets WHERE id=? AND deleted=0")) {
                p.setLong(1,setId);try(ResultSet rs=p.executeQuery()) {
                    if(!rs.next())throw new IllegalArgumentException("L/Rｾｯﾄが見つかりません。");
                    storedMode=rs.getString(1);setVersion=rs.getLong(2);
                }
            }
            if(!mode.equals(storedMode))throw new IllegalArgumentException("保存済みL/R計画の生産方式は変更できません。設備別の計画を新規作成してください。");
            oldPrimarySide=storedSide(c,setId,side);oldOtherSide=storedSide(c,setId,opposite);
            if(!planText.equals(oldPrimarySide.get("plan_id")))
                throw new IllegalArgumentException("選択したL/Rの側と計画が一致しません。再読込してください。");
            if("SEPARATE_MACHINE".equals(mode)) {
                oldSecondary=new RecordDAO().find(c,Entity.byRoute("Plans"),Inputs.id(oldOtherSide.get("plan_id")));
                if(!Objects.equals(oldSecondary.get("version"),otherVersion))
                    throw new IllegalArgumentException("相手品番の計画が更新されています。再読込してください。");
            }
            rememberSide(oldPrimary,oldPrimarySide);
            if("SAME_MACHINE".equals(mode))rememberSide(oldPrimary,oldOtherSide);
            if(oldSecondary!=null)rememberSide(oldSecondary,oldOtherSide);
        }
        long primaryId=Inputs.id(primaryRaw.get("factory_part_id"));
        long otherId=Inputs.id(otherIdText);
        if(primaryId==otherId)throw new IllegalArgumentException("L側とR側に別の品番を指定してください。");
        FactoryMasterDAO dao=new FactoryMasterDAO();
        Map<String,String> primaryItem=dao.find(FactoryMaster.of("Items"),primaryId);
        Map<String,String> otherItem=dao.find(FactoryMaster.of("Items"),otherId);
        BigDecimal primaryQty=positiveInteger(primaryRaw.get("required_quantity"),"選択品番の必要個数");
        BigDecimal otherQty=positiveInteger(otherQuantityText,"相手品番の必要個数");
        String otherOrderQty=Inputs.normalize(otherOrderQuantityText);
        if(!otherOrderQty.isBlank() && (!otherOrderQty.matches("[0-9]{1,18}") ||
                new BigDecimal(otherOrderQty).compareTo(new BigDecimal("999999999999.999999"))>0))
            throw new IllegalArgumentException("相手品番の手配個数は0以上の整数で入力してください。");
        // 新規・同一設備では画面が必要個数を自動同期する。直接POSTでも同じ業務条件を守る。
        if(oldPrimary==null && "SAME_MACHINE".equals(mode) && primaryQty.compareTo(otherQty)!=0)
            throw new IllegalArgumentException("同一設備のL/R新規計画は左右の必要個数を同じにしてください。");
        BigDecimal primaryCavities=positiveInteger(primaryItem.get("cavity_count"),"選択品番の取り数");
        BigDecimal otherCavities=positiveInteger(otherItem.get("cavity_count"),"相手品番の取り数");
        String primaryOrder=order(primaryRaw.get("order_no"),"選択品番の手配No.");
        String otherOrder=order(otherOrderText,"相手品番の手配No.");
        if(!primaryOrder.isEmpty() && primaryOrder.equals(otherOrder))
            throw new IllegalArgumentException("L側とR側の手配No.は別々に入力してください。実績の二重計上を防ぎます。");
        String otherDue=Inputs.normalize(otherDueText);
        if(!otherDue.isBlank())try {LocalDate.parse(otherDue);}catch(Exception ex){throw new IllegalArgumentException("相手品番の納期を確認してください。");}
        // 同一設備と異設備の共通指定は、主側納期を正本として左右を同じ変更案に入れる。
        boolean sharedDue="SAME_MACHINE".equals(mode)||"on".equals(primaryRaw.get("lrSameDue"));
        if(sharedDue) {
            String primaryDue=Inputs.normalize(primaryRaw.get("due_date"));
            if(!otherDue.isBlank()&&!otherDue.equals(primaryDue))
                throw new IllegalArgumentException("L/Rの共通納期が一致しません。再読込してください。");
            otherDue=primaryDue;
        }
        PlanningService service=new PlanningService();
        Map<String,String> primary=service.prepare(c,primaryRaw,true);
        String groupMode=Objects.toString(primaryRaw.get("groupMode"),"none");
        if("none".equals(groupMode) || "new".equals(groupMode))primary.put("group_id",null);
        else if("existing".equals(groupMode)) {
            String groupId=Objects.toString(primary.get("group_id"),"");
            if(groupId.isBlank())throw new IllegalArgumentException("L/Rの追加先案件を選択してください。");
            Map<String,String> group=PlanningGroupService.find(c,Inputs.id(groupId));
            if(group.get("left_color")!=null)primary.put("left_color",group.get("left_color"));
            if(group.get("bar_color")!=null)primary.put("bar_color",group.get("bar_color"));
        } else throw new IllegalArgumentException("案件の設定が不正です。");
        String tag=UUID.randomUUID().toString();
        primary.put("_lr_tag",tag);primary.put("_lr_mode",mode);primary.put("_lr_side",side);
        if(setId!=null){primary.put("_lr_set_id",Long.toString(setId));primary.put("_lr_set_version",Long.toString(setVersion));}
        primary.put("_lr_other_side",opposite);
        primary.put("_lr_other_item",Long.toString(otherId));
        primary.put("_lr_other_order",otherOrder);
        primary.put("_lr_other_quantity",otherQty.toPlainString());
        primary.put("_lr_other_order_quantity",otherOrderQty);
        primary.put("_lr_other_cavities",otherCavities.toPlainString());
        primary.put("_lr_other_due",otherDue);
        if("new".equals(groupMode))
            primary.put("_new_group_name",PlanningGroupService.name(primaryRaw.get("newGroupName")));
        List<PlanningEdit.Change> changes=new ArrayList<>();
        if("SAME_MACHINE".equals(mode)) {
            BigDecimal leftCycle=decimal(primaryItem.get("cycle"),"選択品番のｻｲｸﾙ");
            BigDecimal rightCycle=decimal(otherItem.get("cycle"),"相手品番のｻｲｸﾙ");
            // 同一設備のｻｲｸﾙは左右の長い方を採用する。画面値に依存せず直接POSTも同じ結果にする。
            BigDecimal common=leftCycle.max(rightCycle);
            BigDecimal primaryShots=primaryQty.divide(primaryCavities,0,RoundingMode.CEILING);
            BigDecimal otherShots=otherQty.divide(otherCavities,0,RoundingMode.CEILING);
            BigDecimal shots=primaryShots.max(otherShots);
            long hours=shots.multiply(common).divide(new BigDecimal("3600"),0,RoundingMode.CEILING).longValueExact();
            if(hours<1||hours>8760)throw new IllegalArgumentException("L/R共通工数は1～8760時間にしてください。");
            primary.put("cycle_seconds",common.toPlainString());
            primary.put("calculated_hours",Long.toString(hours));
            primary.put("_lr_shots",shots.toPlainString());
            primary.put("_lr_other_surplus",shots.multiply(otherCavities).subtract(otherQty).toPlainString());
            primary.put("_lr_primary_surplus",shots.multiply(primaryCavities).subtract(primaryQty).toPlainString());
            HolidayPlanService.apply(c,primary,true);
            changes.add(new PlanningEdit.Change(oldPrimary,primary,false));
        } else {
            Map<String,String> secondaryRaw=oldSecondary==null?new LinkedHashMap<>(primaryRaw):new LinkedHashMap<>(oldSecondary);
            if(oldSecondary==null){secondaryRaw.put("id","");secondaryRaw.put("copyFrom","");}
            secondaryRaw.put("factory_part_id",Long.toString(otherId));
            secondaryRaw.put("required_quantity",otherQty.toPlainString());
            secondaryRaw.put("order_quantity",otherOrderQty);
            secondaryRaw.put("order_no",otherOrder);
            secondaryRaw.put("due_date",otherDue);
            String selectedMachine=Inputs.normalize(otherMachine);
            // 異設備方式で主側の設備を暗黙に引き継ぐと、同一設備の2計画として確定できてしまう。
            if(selectedMachine.isBlank())throw new IllegalArgumentException("相手品番の設備を選択してください。");
            if(FactoryMasterDAO.machineCode(selectedMachine).equals(
                    FactoryMasterDAO.machineCode(primary.get("machine_code"))))
                throw new IllegalArgumentException("異なる設備を選択してください。同じ設備なら『L/Rｾｯﾄ・同一設備』を選択してください。");
            secondaryRaw.put("machine_code",selectedMachine);
            if(!Inputs.normalize(otherStartDate).isBlank())secondaryRaw.put("start_date",otherStartDate);
            if(!Inputs.normalize(otherStartTime).isBlank())secondaryRaw.put("start_time",otherStartTime);
            Map<String,String> secondary=service.prepare(c,secondaryRaw,true);
            secondary.put("_lr_tag",tag);secondary.put("_lr_mode",mode);secondary.put("_lr_side",opposite);
            if(setId!=null){secondary.put("_lr_set_id",Long.toString(setId));secondary.put("_lr_set_version",Long.toString(setVersion));}
            primary.put("_lr_other_item",Long.toString(otherId));
            primary.put("_lr_other_order",otherOrder);
            primary.put("_lr_other_quantity",otherQty.toPlainString());
            primary.put("_lr_other_order_quantity",otherOrderQty);
            primary.put("_lr_other_cavities",otherCavities.toPlainString());
            primary.put("_lr_other_due",otherDue);
            // 異設備の2本は同じ案件へ入れる。既存案件がなければ確定時に1件だけ作成する。
            String existing=Objects.toString(primary.get("group_id"),"");
            if(existing.isBlank()) {
                String groupName=Inputs.normalize(primaryRaw.get("newGroupName"));
                if(groupName.isBlank())groupName="L/R " + primaryItem.get("partnumber")+" / "+otherItem.get("partnumber");
                primary.put("_new_group_name",PlanningGroupService.name(groupName));
                secondary.put("_lr_group_tag",tag);
            } else secondary.put("group_id",existing);
            changes.add(new PlanningEdit.Change(oldPrimary,primary,false));
            changes.add(new PlanningEdit.Change(oldSecondary,secondary,false));
        }
        return new PlanningEdit.Proposal(UUID.randomUUID().toString(),System.currentTimeMillis()+600000,List.copyOf(changes));
    }

    /** 通常計画の確定取引内で2側を保存し、片側失敗時には計画・案件・側情報を一括ﾛｰﾙﾊﾞｯｸする。 */
    public static void persist(Connection c,List<PlanningEdit.Change> changes,Map<PlanningEdit.Change,Long> ids,User user)
            throws Exception {
        Map<String,List<PlanningEdit.Change>> batches=new LinkedHashMap<>();
        for(PlanningEdit.Change change:changes)if(change.after()!=null && change.after().get("_lr_tag")!=null)
            batches.computeIfAbsent(change.after().get("_lr_tag"),unused->new ArrayList<>()).add(change);
        for(List<PlanningEdit.Change> batch:batches.values()) {
            String mode=batch.get(0).after().get("_lr_mode");
            if(batch.size()!=("SAME_MACHINE".equals(mode)?1:2))throw new IllegalArgumentException("L/Rの計画数が一致しません。");
            Long group=null;
            String value=batch.get(0).after().get("group_id");
            if(value!=null&&!value.isBlank())group=Inputs.id(value);
            long setId;
            String currentSet=batch.get(0).after().get("_lr_set_id");
            if(currentSet!=null&&!currentSet.isBlank()) {
                setId=Inputs.id(currentSet);
                try(PreparedStatement p=c.prepareStatement("UPDATE plan_lr_sets SET group_id=?,version=version+1,updated_by=? " +
                        "WHERE id=? AND version=? AND mode=? AND deleted=0")) {
                    if(group==null)p.setNull(1,java.sql.Types.BIGINT);else p.setLong(1,group);
                    p.setString(2,user.id());p.setLong(3,setId);
                    p.setLong(4,Inputs.id(batch.get(0).after().get("_lr_set_version")));
                    p.setString(5,mode);
                    if(p.executeUpdate()!=1)throw new IllegalArgumentException("L/Rｾｯﾄが更新されています。再読込してください。");
                }
            } else try(PreparedStatement p=c.prepareStatement("INSERT INTO plan_lr_sets(mode,group_id,updated_by) VALUES(?,?,?)",Statement.RETURN_GENERATED_KEYS)) {
                p.setString(1,mode);if(group==null)p.setNull(2,java.sql.Types.BIGINT);else p.setLong(2,group);
                p.setString(3,user.id());p.executeUpdate();
                try(ResultSet rs=p.getGeneratedKeys()){if(!rs.next())throw new IllegalArgumentException("L/R組合せの保存に失敗しました。");setId=rs.getLong(1);}
            }
            for(PlanningEdit.Change change:batch) {
                Map<String,String> plan=change.after();
                Long id=ids.get(change);
                if(id==null)throw new IllegalArgumentException("L/Rの計画IDが取得できません。");
                attach(c,setId,id,plan.get("_lr_side"),plan.get("factory_part_id"),plan.get("order_no"),
                        plan.get("required_quantity"),plan.get("order_quantity"),plan.get("cavities"),plan.get("due_date"));
                if("SAME_MACHINE".equals(mode))
                    attach(c,setId,id,plan.get("_lr_other_side"),plan.get("_lr_other_item"),plan.get("_lr_other_order"),
                            plan.get("_lr_other_quantity"),plan.get("_lr_other_order_quantity"),
                            plan.get("_lr_other_cavities"),plan.get("_lr_other_due"));
                try(PreparedStatement p=c.prepareStatement("UPDATE production_plans SET lr_set_id=? WHERE id=? AND deleted=0")) {
                    p.setLong(1,setId);p.setLong(2,id);if(p.executeUpdate()!=1)throw new IllegalArgumentException("L/Rの計画が更新されています。");
                }
            }
        }
    }

    private static void attach(Connection c,long setId,long planId,String side,String item,String order,
            String quantity,String orderQuantity,String cavities,String due) throws Exception {
        try(PreparedStatement check=c.prepareStatement("SELECT plan_id FROM plan_lr_sides WHERE set_id=? AND side=? FOR UPDATE")) {
            check.setLong(1,setId);check.setString(2,side);
            try(ResultSet rs=check.executeQuery()) {
                if(rs.next()&&rs.getLong(1)!=planId)
                    throw new IllegalArgumentException("L/R側と計画の対応が変更されています。再読込してください。");
            }
        }
        try(PreparedStatement p=c.prepareStatement("INSERT INTO plan_lr_sides " +
                "(set_id,plan_id,side,item_id,order_no,required_quantity,order_quantity,cavities,due_date) VALUES (?,?,?,?,?,?,?,?,?) " +
                "ON DUPLICATE KEY UPDATE item_id=VALUES(item_id),order_no=VALUES(order_no)," +
                "required_quantity=VALUES(required_quantity),order_quantity=VALUES(order_quantity)," +
                "cavities=VALUES(cavities),due_date=VALUES(due_date)")) {
            p.setLong(1,setId);p.setLong(2,planId);p.setString(3,side);p.setLong(4,Inputs.id(item));
            p.setString(5,order==null||order.isBlank()?null:order);
            p.setBigDecimal(6,new BigDecimal(quantity));
            if(orderQuantity==null||orderQuantity.isBlank())p.setNull(7,java.sql.Types.DECIMAL);
            else p.setBigDecimal(7,new BigDecimal(orderQuantity));
            p.setBigDecimal(8,new BigDecimal(cavities));
            if(due==null||due.isBlank())p.setNull(9,java.sql.Types.DATE);else p.setDate(9,java.sql.Date.valueOf(due));
            p.executeUpdate();
        }
    }
}
