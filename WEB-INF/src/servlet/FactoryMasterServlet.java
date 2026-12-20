package servlet;

import java.io.IOException;
import java.util.*;
import javax.servlet.*;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import dao.FactoryMasterDAO;
import service.ItemPairService;
import model.FactoryMaster;
import util.Inputs;
import util.CsvExportStore;

/** 日報と同じ一覧・ﾌｫｰﾑ構成で提供SQLのﾏｽﾀを管理する。保存は管理者だけに許可する。 */
@WebServlet(urlPatterns={"/Items","/Machines"})
public class FactoryMasterServlet extends HttpServlet {
    private static final long serialVersionUID=1L;
    private final FactoryMasterDAO dao=new FactoryMasterDAO();
    private FactoryMaster master(HttpServletRequest r){return FactoryMaster.of(r.getServletPath().substring(1));}

    /** GETは一覧、入力ﾌｫｰﾑ、全件CSVだけを扱い、DBを更新しない。 */
    @Override protected void doGet(HttpServletRequest r,HttpServletResponse s) throws ServletException,IOException {
        var m=master(r);r.setAttribute("master",m);
        try {
            if("Items".equals(m.route()) && "pairCandidates".equals(r.getParameter("format"))) {
                if(!EntityServlet.user(r).admin()){s.sendError(403);return;}
                var items=dao.list(m,r.getParameter("q"),0,101,false);
                s.setContentType("application/json;charset=UTF-8");
                new com.google.gson.Gson().toJson(items.subList(0,Math.min(100,items.size())),s.getWriter());
                return;
            }
            if("csv".equals(r.getParameter("format"))) {
                if(!EntityServlet.user(r).admin()){s.sendError(403);return;}
                // 全工場・全区分を出力する。検索条件やﾍﾟｰｼﾞ番号は引き継がない。
                var rows=dao.list(m,"",0,Integer.MAX_VALUE,true);
                CsvExportStore.deliver(s,m.route().equals("Items")?"factory_part_master":"factory_molding_specs", out -> {
                    var headers=new ArrayList<>(List.of("ID","工場","区分"));
                    for(var f:m.columns())headers.add(f.label());
                    out.write(String.join(",",headers.stream().map(Inputs::csv).toList())+"\r\n");
                    for(var row:rows){var fields=new ArrayList<String>();for(String k:List.of("id","factory","category"))fields.add(Inputs.csv(row.get(k)));for(var f:m.columns())fields.add(Inputs.csv(row.get(f.name())));out.write(String.join(",",fields)+"\r\n");}
                });
                return;
            }
            if(r.getParameter("new")!=null||r.getParameter("edit")!=null) {
                if(!EntityServlet.user(r).admin()){s.sendError(403);return;}
                Map<String,String> form=r.getParameter("edit")==null?new LinkedHashMap<>():dao.find(m,Inputs.id(r.getParameter("edit")));
                if(!form.isEmpty())form.put("revision",FactoryMasterDAO.fingerprint(form));
                r.setAttribute("form",form);
                if("Items".equals(m.route())) {
                    Object pairError=r.getSession().getAttribute("itemPairError");
                    if(pairError!=null) {
                        r.setAttribute("itemPairError",pairError);
                        r.getSession().removeAttribute("itemPairError");
                    }
                }
                if("Items".equals(m.route()) && form.get("id")!=null)
                    try(var c=util.Database.open()) {
                        Map<String,String> pair=ItemPairService.byItem(c,Inputs.id(form.get("id")));
                        r.setAttribute("itemPair",pair);
                        if(pair!=null) {
                            // 組合せ先はIDだけでは現場で識別しづらいため、同じ工場・区分の品番と品名を表示する。
                            String partner=form.get("id").equals(pair.get("left_item_id"))
                                    ?pair.get("right_item_id"):pair.get("left_item_id");
                            try {r.setAttribute("itemPairPartner",dao.find(m,Inputs.id(partner)));}
                            catch(IllegalArgumentException ex) {r.setAttribute("itemPairPartnerWarning","登録済みの相手品番を参照できません。検索して選び直してください。");}
                        }
                    }
            }else{
                int page=r.getParameter("page")==null?0:Integer.parseInt(Inputs.normalize(r.getParameter("page")));
                if(page<0||page>100000)throw new IllegalArgumentException("ﾍﾟｰｼﾞ番号が不正です。");
                r.setAttribute("page",page);
                if("Items".equals(m.route())) {
                    Map<String,Map<String,String>> pairs=new HashMap<>();
                    try(var c=util.Database.open()) {
                        for(var pair:ItemPairService.list(c)) {
                            pairs.put(pair.get("left_item_id"),pair);
                            pairs.put(pair.get("right_item_id"),pair);
                        }
                    }
                    r.setAttribute("itemPairs",pairs);
                    // 計画DBのL/R組合せと共通品目DBを突き合わせ、検索中も相手を同じﾍﾟｰｼﾞへ表示する。
                    // 100件単位の境界で2品目が分断されないよう、組にしてからﾍﾟｰｼﾞを作る。
                    String q=Inputs.normalize(r.getParameter("q"));
                    var matched=dao.list(m,q,0,Integer.MAX_VALUE,false);
                    List<Map<String,String>> allItems=matched;
                    if(!q.isEmpty()) {
                        Set<Long> partners=new HashSet<>();
                        for(var item:matched) {
                            var pair=pairs.get(item.get("id"));
                            if(pair!=null)partners.add(Inputs.id(item.get("id").equals(pair.get("left_item_id"))
                                    ?pair.get("right_item_id"):pair.get("left_item_id")));
                        }
                        allItems=new ArrayList<>(matched);
                        allItems.addAll(dao.findItemsByIds(m,partners));
                    }
                    var pages=itemPages(ItemPairService.groupsForList(allItems,matched,pairs));
                    r.setAttribute("rows",page<pages.size()?pages.get(page):List.of());
                    r.setAttribute("hasNext",page+1<pages.size());
                }else{
                    var rows=dao.list(m,r.getParameter("q"),page*100,101,false);
                    r.setAttribute("hasNext",rows.size()>100);
                    r.setAttribute("rows",rows.subList(0,Math.min(rows.size(),100)));
                }
            }
        }catch(Exception ex){r.setAttribute("error",message(ex));r.setAttribute("rows",List.of());}
        r.getRequestDispatcher("/WEB-INF/view/factory-master.jsp").forward(r,s);
    }

    /** L/Rの2行を分割せずに、一覧の表示上限100行ごとへまとめる。 */
    private static List<List<Map<String,String>>> itemPages(List<List<Map<String,String>>> groups) {
        List<List<Map<String,String>>> pages=new ArrayList<>();
        List<Map<String,String>> current=new ArrayList<>();
        for(var group:groups) {
            if(!current.isEmpty()&&current.size()+group.size()>100) {
                pages.add(current);
                current=new ArrayList<>();
            }
            current.addAll(group);
        }
        pages.add(current);
        return pages;
    }

    /** CSRFは共通Filterで検証済み。失敗時は入力値・更新前署名を保持してﾌｫｰﾑに戻す。 */
    @Override protected void doPost(HttpServletRequest r,HttpServletResponse s) throws ServletException,IOException {
        if(!EntityServlet.user(r).admin()){s.sendError(403);return;}
        var m=master(r);Map<String,String> form=new LinkedHashMap<>();
        if("Items".equals(m.route()) && Set.of("pairSave","pairRemove").contains(Objects.toString(r.getParameter("action"),""))) {
            try {
                long itemId=Inputs.id(r.getParameter("itemId"));
                boolean removing="pairRemove".equals(r.getParameter("action"));
                if(removing)
                    ItemPairService.remove(Inputs.id(r.getParameter("pairId")),Inputs.id(r.getParameter("pairVersion")),itemId,EntityServlet.user(r));
                else {
                    String partnerText=Objects.toString(r.getParameter("partnerId"),"").trim();
                    if(partnerText.isEmpty())throw new IllegalArgumentException("相手品番を選択してください。");
                    long partner=Inputs.id(partnerText);
                    String side=Objects.toString(r.getParameter("side"),"");
                    if(!Set.of("L","R").contains(side))throw new IllegalArgumentException("L側・R側を選択してください。");
                    if(!Set.of("SAME_MACHINE","SEPARATE_MACHINE").contains(r.getParameter("standardMode")))
                        throw new IllegalArgumentException("計画時の初期方式を選択してください。");
                    String idText=Objects.toString(r.getParameter("pairId"),"");
                    Long pairId=idText.isBlank()?null:Inputs.id(idText);
                    String versionText=Objects.toString(r.getParameter("pairVersion"),"");
                    Long version=versionText.isBlank()?null:Inputs.id(versionText);
                    ItemPairService.save("L".equals(side)?itemId:partner,"L".equals(side)?partner:itemId,
                            r.getParameter("standardMode"),pairId,version,EntityServlet.user(r));
                }
                r.getSession().removeAttribute("itemPairError");
                r.getSession().setAttribute("flash",removing?"L/R組合せを解除しました。既存計画は変更していません。"
                        :"L/R組合せを登録しました。既存計画は変更していません。");
                // 登録後は品目ﾏｽﾀ一覧へ戻す。解除後は同じ品目の編集画面で状態を確認できるようにする。
                s.sendRedirect(r.getContextPath()+(removing?"/Items?edit="+itemId:"/Items"));return;
            } catch(Exception ex) {
                // 入力ｴﾗｰはL/R欄を開いて表示し、対象項目を利用者がその場で確認できるようにする。
                r.getSession().setAttribute("itemPairError",message(ex));
                s.sendRedirect(r.getContextPath()+"/Items?edit="+Objects.toString(r.getParameter("itemId"),""));return;
            }
        }
        for(var f:m.columns())form.put(f.name(),r.getParameter(f.name()));
        form.put("id",r.getParameter("id"));form.put("revision",r.getParameter("revision"));
        try{
            dao.save(m,form,r.getParameter("id"),r.getParameter("revision"));
            r.getSession().setAttribute("flash","ﾏｽﾀを保存しました。既存計画の条件は変更していません。");
            s.sendRedirect(r.getContextPath()+"/"+m.route());
        }catch(Exception ex){r.setAttribute("master",m);r.setAttribute("form",form);r.setAttribute("error",message(ex));r.getRequestDispatcher("/WEB-INF/view/factory-master.jsp").forward(r,s);}
    }
    private String message(Exception ex){
        if(ex instanceof IllegalArgumentException)return Objects.toString(ex.getMessage(),"入力を確認してください。");
        getServletContext().log("Factory master operation failed",ex);
        return "ﾏｽﾀを読み書きできませんでした。DB接続・権限・ﾏｽﾀ設定を管理者に確認してください。";
    }
}
