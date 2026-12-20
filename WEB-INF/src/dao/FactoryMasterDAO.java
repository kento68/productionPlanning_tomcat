package dao;

import java.sql.*;
import java.util.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.naming.InitialContext;
import javax.sql.DataSource;
import model.FactoryMaster;
import util.*;

/** 工場共通ﾏｽﾀを参照・更新する。計画DB・ﾕｰｻﾞｰDBとは専用JNDIで接続を分離する。 */
public final class FactoryMasterDAO {
    private Connection open() throws Exception {
        return ((DataSource)new InitialContext().lookup("java:comp/env/jdbc/factoryMaster")).getConnection();
    }

    /** 工場と区分を必ず限定する。全件CSVだけは全工場・全区分を取得する。 */
    public List<Map<String,String>> list(FactoryMaster master, String query, int offset, int limit, boolean all) throws Exception {
        String q = Inputs.normalize(query);
        Inputs.safe(q);
        if(q.length()>100) throw new IllegalArgumentException("検索条件は100文字以内です。");
        String where = all ? "1=1" : "factory=? AND category=?";
        String search = String.join(" OR ", master.columns().stream().filter(f->f.scale()<0)
                .map(f->f.name()+" LIKE ? ESCAPE '!'").toList());
        // %と_は文字そのものとして検索し、利用者入力をﾜｲﾙﾄﾞｶｰﾄﾞにしない。
        String like = "%"+q.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        String sql="SELECT * FROM "+master.table()+" WHERE "+where+(q.isEmpty()?"":" AND ("+search+")")+" ORDER BY factory,category,id LIMIT ? OFFSET ?";
        try(Connection c=open(); PreparedStatement ps=c.prepareStatement(sql)) {
            int n=1;
            if(!all){ ps.setString(n++,FactoryConfig.factory());ps.setString(n++,FactoryConfig.category()); }
            if(!q.isEmpty()) for(var f:master.columns()) if(f.scale()<0)ps.setString(n++,like);
            ps.setInt(n++,limit); ps.setInt(n,offset);
            try(ResultSet rs=ps.executeQuery()) { var rows=new ArrayList<Map<String,String>>();while(rs.next())rows.add(row(rs,master));return rows; }
        }
    }

    private Map<String,String> row(ResultSet rs, FactoryMaster master) throws SQLException {
        Map<String,String> row=new LinkedHashMap<>();
        for(String key:List.of("id","factory","category"))row.put(key,rs.getString(key));
        for(var f:master.columns())row.put(f.name(),rs.getString(f.name()));
        return row;
    }

    public Map<String,String> find(FactoryMaster master,long id) throws Exception {
        try(Connection c=open()){return find(c,master,id,false);}
    }
    /** 検索結果のL/R相手だけを一括取得する。工場・区分条件を付けて他工場の品目を混ぜない。 */
    public List<Map<String,String>> findItemsByIds(FactoryMaster master,Set<Long> ids) throws Exception {
        if(!"Items".equals(master.route())||ids.isEmpty())return List.of();
        List<Long> values=new ArrayList<>(ids);
        List<Map<String,String>> result=new ArrayList<>();
        try(Connection c=open()) {
            for(int from=0;from<values.size();from+=500) {
                List<Long> batch=values.subList(from,Math.min(from+500,values.size()));
                String markers=String.join(",",Collections.nCopies(batch.size(),"?"));
                String sql="SELECT * FROM "+master.table()+" WHERE factory=? AND category=? AND id IN ("+markers+")";
                try(PreparedStatement ps=c.prepareStatement(sql)) {
                    ps.setString(1,FactoryConfig.factory());ps.setString(2,FactoryConfig.category());
                    int parameter=3;
                    for(long id:batch)ps.setLong(parameter++,id);
                    try(ResultSet rs=ps.executeQuery()) {while(rs.next())result.add(row(rs,master));}
                }
            }
        }
        return result;
    }
    /** IDだけでは検索せず、別工場のIDを指定しても参照・変更できないようにする。 */
    private Map<String,String> find(Connection c,FactoryMaster master,long id,boolean lock) throws Exception {
        try(PreparedStatement ps=c.prepareStatement("SELECT * FROM "+master.table()+" WHERE id=? AND factory=? AND category=?"+(lock?" FOR UPDATE":""))) {
            ps.setLong(1,id);ps.setString(2,FactoryConfig.factory());ps.setString(3,FactoryConfig.category());
            try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new IllegalArgumentException("この工場・区分のﾏｽﾀが見つかりません。");return row(rs,master);}
        }
    }

    /** 元のSQLに版番号がないため、全列の署名と行ﾛｯｸで他担当者の更新を検知する。 */
    public static String fingerprint(Map<String,String> row) throws Exception {
        StringBuilder text=new StringBuilder();
        for(var entry:new TreeMap<>(row).entrySet()) if(!entry.getKey().equals("revision")) {
            String value=entry.getValue();text.append(entry.getKey()).append(':').append(value==null?-1:value.length()).append(':').append(value).append('\n');
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /** form入力値をDB登録前に正規化する。数値の空欄はNULL、0は0として区別する。 */
    public static Map<String,String> validate(FactoryMaster master,Map<String,String> raw) {
        Map<String,String> values=new LinkedHashMap<>();
        for(var f:master.columns()) {
            // 型式の既存改行は、ﾌｫｰﾑで明示保存するときだけ半角ｽﾍﾟｰｽに整理する。
            String s=Inputs.normalize(Objects.toString(raw.get(f.name()),"").replaceAll("[\\r\\n\\t]+"," "));
            Inputs.safe(s);
            if(f.required()&&s.isEmpty())throw new IllegalArgumentException(f.label()+"は必須です。");
            if(f.name().equals("machine_code")&&!s.matches("[A-Za-z0-9][A-Za-z0-9_.-]*"))
                throw new IllegalArgumentException("機械ｺｰﾄﾞは半角英数字・ﾊｲﾌﾝ・ﾋﾟﾘｵﾄﾞ・ｱﾝﾀﾞｰｽｺｱで入力してください。");
            if(s.length()>f.length())throw new IllegalArgumentException(f.label()+"が長すぎます。");
            if(!s.isEmpty()&&f.scale()>=0) {
                try {
                    String min = master.route().equals("Items") ? (f.scale()==0 ? "1" : "0.01") : "0";
                    String max = switch(f.name()) { case "cycle" -> "36000"; case "cavity_count" -> "10000"; default -> "9999999.999"; };
                    s=Inputs.decimal(s,f.scale(),min,max).toPlainString();
                }catch(IllegalArgumentException|ArithmeticException ex){throw new IllegalArgumentException(f.label()+"の桁数・小数桁を確認してください。");}
            }
            values.put(f.name(),s.isEmpty()?null:s);
        }
        return values;
    }

    /** 追加・編集のみ提供する。既存日報が参照するﾏｽﾀを削除せず、工場・区分も固定する。 */
    public void save(FactoryMaster master,Map<String,String> raw,String idText,String revision) throws Exception {
        var values=validate(master,raw);
        Long id=idText==null||idText.isBlank()?null:Inputs.id(idText);
        try(Connection c=open()) {
            c.setAutoCommit(false);
            try {
                // P1とP-1などExcel照合後に同じ設備となる登録を防止する。正本の既存表記は維持する。
                if(master.route().equals("Machines"))try(PreparedStatement ps=c.prepareStatement(
                        "SELECT id,machine_code FROM factory_molding_specs.machines WHERE factory=? AND category=? FOR UPDATE")) {
                    ps.setString(1,FactoryConfig.factory());ps.setString(2,FactoryConfig.category());
                    try(ResultSet rs=ps.executeQuery()){while(rs.next())if((id==null||id.longValue()!=rs.getLong("id"))
                            &&machineCode(values.get("machine_code")).equals(machineCode(rs.getString("machine_code"))))
                        throw new IllegalArgumentException("全角・ﾊｲﾌﾝを整理すると同じ設備になる機械ｺｰﾄﾞが登録されています。");}
                }
                if(id!=null&&!fingerprint(find(c,master,id,true)).equals(revision))
                    throw new IllegalArgumentException("他の担当者が更新しています。入力を控え、一覧から最新の内容を開いてください。");
                String sql=id==null?"INSERT INTO "+master.table()+" (factory,category,"+String.join(",",values.keySet())+") VALUES ("+String.join(",",Collections.nCopies(values.size()+2,"?"))+")"
                    :"UPDATE "+master.table()+" SET "+String.join(",",values.keySet().stream().map(k->k+"=?").toList())+" WHERE id=? AND factory=? AND category=?";
                try(PreparedStatement ps=c.prepareStatement(sql)) {
                    int n=1;
                    if(id==null){ps.setString(n++,FactoryConfig.factory());ps.setString(n++,FactoryConfig.category());}
                    for(String value:values.values())ps.setString(n++,value);
                    if(id!=null){ps.setLong(n++,id);ps.setString(n++,FactoryConfig.factory());ps.setString(n,FactoryConfig.category());}
                    ps.executeUpdate();
                }
                c.commit();
            }catch(Exception ex){c.rollback();if(ex instanceof SQLIntegrityConstraintViolationException)throw new IllegalArgumentException("同じ工場・区分の品番／機械ｺｰﾄﾞ／AsPLAsｺｰﾄﾞが既に登録されています。");throw ex;}
        }
    }

    /** ExcelのP1・L1とSQLのP-1・全角ｺｰﾄﾞを同一設備として扱う。正本の表記は変更しない。 */
    public static String machineCode(String code) {
        return Inputs.normalize(code).replace("-", "").replace("－", "").replace(" ", "").toUpperCase(Locale.ROOT);
    }

    /** 計画画面の設備候補。設備名・機械仕様を表示し、保存ｺｰﾄﾞはExcel互換に揃える。 */
    public List<Map<String,String>> machines() throws Exception {
        var result=new ArrayList<Map<String,String>>();
        Set<String> codes=new HashSet<>();
        for(var row:list(FactoryMaster.of("Machines"),"",0,10001,false)) {
            String code=machineCode(row.get("machine_code"));
            if(!codes.add(code))throw new IllegalArgumentException("設備ｺｰﾄﾞを半角化した結果が重複しています。設備ﾏｽﾀを確認してください。");
            var value=new LinkedHashMap<>(row);value.put("code",code);
            value.put("label",row.get("machine_code")+" / "+Objects.toString(row.get("machine_name"),"名称未設定"));
            value.put("color","#29877f");result.add(value);
        }
        if(result.size()>10000)throw new IllegalArgumentException("設備件数が上限を超えています。");
        return result;
    }
}
