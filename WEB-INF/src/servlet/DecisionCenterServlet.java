package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.*;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import com.google.gson.Gson;
import service.PlanningDecisionService;
import util.Database;
import util.Inputs;
import model.User;

/**
 * 生産判断支援の参照画面と設定・ﾒﾓ保存API。
 * 権限とCSRFは従来のSecurityFilterと併用し、本番計画をこのServletから直接変更しない。
 */
@WebServlet("/DecisionCenter")
public final class DecisionCenterServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final Gson gson = new Gson();
    private final PlanningDecisionService decisions = new PlanningDecisionService();

    private void json(HttpServletResponse res,Object value)throws IOException {
        res.setContentType("application/json;charset=UTF-8");gson.toJson(value,res.getWriter());
    }
    private void fail(HttpServletResponse res,Exception ex)throws IOException {
        boolean bad=ex instanceof IllegalArgumentException;
        res.setStatus(bad?400:503);
        json(res,Map.of("error",bad?Objects.toString(ex.getMessage(),"入力を確認してください。"):
                "意思決定支援ﾃﾞｰﾀを読み取れません。DB更新SQLと接続を確認してください。"));
        if(!bad)getServletContext().log("DecisionCenter failed",ex);
    }
    @Override protected void doGet(HttpServletRequest req,HttpServletResponse res)throws ServletException,IOException {
        String action=Objects.toString(req.getParameter("action"),"page");
        if("page".equals(action)){
            // 独立画面は廃止。APIは画面内通知と詳細設定からそのまま利用する。
            res.sendRedirect(req.getContextPath()+"/Plans");return;
        }
        try(Connection c=Database.open()){
            Object result=switch(action){
                case "issues" -> decisions.issues(c);
                case "alternatives" -> decisions.alternatives(c,Inputs.id(req.getParameter("plan")));
                case "sequence" -> decisions.sequenceCompare(c,PlanningDecisionService.safe(req.getParameter("machine"),255));
                case "scenarios" -> decisions.scenarios(c);
                case "scenario" -> decisions.scenario(c,Inputs.id(req.getParameter("id")));
                case "compare" -> decisions.compareScenarios(c);
                case "notes" -> decisions.todayNotes(c);
                default -> throw new IllegalArgumentException("未対応の操作です。");
            };
            json(res,result);
        }catch(Exception ex){fail(res,ex);}
    }
    @Override protected void doPost(HttpServletRequest req,HttpServletResponse res)throws IOException {
        User user=EntityServlet.user(req);
        if(!user.edit()){res.sendError(403);return;}
        synchronized(req.getSession()){
            try {
                String action=Objects.toString(req.getParameter("action"),"");
                if(Set.of("eligibilitySave","setupAttributeSave","setupStandardSave").contains(action)&&!user.admin()){
                    res.sendError(403);return;
                }
                Object result=Database.transaction(c->{
                    switch(action){
                        case "eligibilitySave" -> decisions.saveEligibility(c,req.getParameter("item"),req.getParameter("machine"),req.getParameter("cycle"),req.getParameter("cavities"),user.id());
                        case "setupAttributeSave" -> decisions.saveSetupAttribute(c,Inputs.id(req.getParameter("plan")),req.getParameter("material"),req.getParameter("color"),user.id());
                        case "setupStandardSave" -> decisions.saveStandard(c,req.getParameter("attribute"),Integer.parseInt(req.getParameter("minutes")),user.id());
                        case "scenarioCreate" -> {long id=decisions.createScenario(c,req.getParameter("name"),user.id());return Map.of("message","計画案を作成しました。","id",id);}
                        case "scenarioEdit" -> decisions.editScenario(c,Inputs.id(req.getParameter("id")),Inputs.id(req.getParameter("version")),Inputs.id(req.getParameter("plan")),
                                req.getParameter("machine"),LocalDateTime.parse(req.getParameter("start")),LocalDateTime.parse(req.getParameter("end")));
                        case "noteAdd" -> decisions.addNote(c,req.getParameter("machine"),req.getParameter("plan"),req.getParameter("shift"),req.getParameter("content"),user.id());
                        case "noteResolve" -> decisions.resolveNote(c,Inputs.id(req.getParameter("id")));
                        default -> throw new IllegalArgumentException("未対応の操作です。");
                    }
                    return Map.of("message","保存しました。");
                });
                json(res,result);
            }catch(Exception ex){fail(res,ex);}
        }
    }
}
