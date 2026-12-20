<%-- 共通ﾏｽﾀの一覧と入力ﾌｫｰﾑ。FactoryMasterServletから固定列定義・入力保持値を受け取る。 --%>
<%@ page pageEncoding="UTF-8" %>
<%@ include file="common.jspf" %>
<% FactoryMaster master=(FactoryMaster)request.getAttribute("master");
Map<String,String> form=(Map<String,String>)request.getAttribute("form");
List<Map<String,String>> rows=(List<Map<String,String>>)request.getAttribute("rows"); %>
<% Map<String,String> itemPair=(Map<String,String>)request.getAttribute("itemPair");
Map<String,Map<String,String>> itemPairs=(Map<String,Map<String,String>>)request.getAttribute("itemPairs"); %>
<h1><%=h(master.title())%></h1>
<p><strong><%=h(factoryLabel)%></strong>のﾏｽﾀです。登録・編集した内容は、次回の計画入力で選択できます。</p>
<% if(form!=null){
boolean registeringMaster=form.get("id")==null||form.get("id").isBlank();
boolean masterActionsAfterPair="Items".equals(master.route())&&!registeringMaster;
String masterSubject="Items".equals(master.route())?"品目・成形条件":"設備"; %>
<%-- 対象と操作を見出しに明示し、新規登録と既存ﾃﾞｰﾀ編集の取り違えを防ぐ。 --%>
<section class="panel"><h2><%=h(masterSubject)%>の<%=registeringMaster?"新規登録":"編集"%></h2>
<%-- 工場・区分はContextからｻｰﾊﾞｰが確定する。hiddenの改変でも変更させない。 --%>
<form method="post" action="<%=ctx%>/<%=master.route()%>" id="factory-master-form" data-validate>
<input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>">
<input type="hidden" name="id" value="<%=h(form.get("id"))%>">
<input type="hidden" name="revision" value="<%=h(form.get("revision"))%>">
<p class="ui-form-note">「必須」の項目から入力してください。設備仕様は必要に応じて開いて入力できます。</p>
<h3 class="ui-form-subtitle">① 基本情報</h3>
<div class="fields"><label>工場<output><%=h(util.FactoryConfig.factory())%></output></label><label>区分<output><%=h(util.FactoryConfig.category())%></output></label>
<% boolean equipmentGroup="Machines".equals(master.route());int columnIndex=0;
for(FactoryMaster.Column f:master.columns()){
if(equipmentGroup && columnIndex==2){ %>
</div>
<details class="ui-form-advanced" <%=form.get("id")!=null&&!form.get("id").isBlank()?"open":""%>>
<summary>② 設備仕様・追加情報（必要な場合に開く）</summary><div class="fields">
<% } columnIndex++; %>
<label><span class="ui-field-caption"><%=h(f.label())%><% if(f.required()){ %><span class="required">必須</span><% } %></span>
<input type="text" name="<%=f.name()%>" value="<%=h(f.scale()>=0?Inputs.numeric(form.get(f.name())):Objects.toString(form.get(f.name()),"").replaceAll("[\\r\\n\\t]+"," "))%>" maxlength="<%=f.length()%>" <%=f.required()?"required":""%> <%=f.scale()>=0?"inputmode="+(f.scale()==0?"numeric":"decimal")+" data-number-scale=\""+f.scale()+"\"":""%>>
</label><% } %></div>
<% if(equipmentGroup){ %></details><% } %>
<p class="field-hint">任意項目の空欄は「未設定」として保存します。数値の0とは区別します。ｻｲｸﾙ・取り数が未設定の場合は計画入力時に設定してください。</p>
<% if(!masterActionsAfterPair){ %><div class="actions"><button type="submit" class="primary" data-confirm="共通ﾏｽﾀを保存します。既存計画の条件は変更しません。よろしいですか？">保存</button><a class="button" href="<%=ctx%>/<%=master.route()%>">一覧へ戻る</a></div><% } %>
</form></section>
<% if("Items".equals(master.route()) && form.get("id")!=null && !form.get("id").isBlank()){
    boolean left=itemPair==null || form.get("id").equals(itemPair.get("left_item_id"));
    String partner=itemPair==null?"":(left?itemPair.get("right_item_id"):itemPair.get("left_item_id"));
    Map<String,String> partnerItem=(Map<String,String>)request.getAttribute("itemPairPartner");
    String selfLabel=Objects.toString(form.get("partnumber"),"")+" / "+Objects.toString(form.get("productname"),"");
    String partnerLabel=partnerItem==null?"相手品番を選択してください":Objects.toString(partnerItem.get("partnumber"),"")+" / "+Objects.toString(partnerItem.get("productname"),""); %>
<%-- L・Rの組合せは計画DBに保存し、既存の共用品目ﾏｽﾀ本体や計画を変更しない。 --%>
<%-- 詳細を閉じた状態でも、組合せの有無だけは確認できるようにする。 --%>
<details class="panel item-pair-panel" <%=request.getAttribute("itemPairError")!=null||request.getAttribute("itemPairPartnerWarning")!=null?"open":""%>><summary class="item-pair-heading"><span class="item-pair-title">L/R組合せ</span>
<span class="item-pair-badge <%=itemPair==null?"is-new":"is-saved"%>"><%=itemPair==null?"未登録":"登録済み"%></span></summary>
<div class="item-pair-body"><p>左右で対になる品番を登録します。この設定は次回の計画入力で候補として表示されます。</p>
<% if(itemPair!=null){ %><div class="item-pair-current"><strong>現在の組合せ</strong><span>L：<%=h(left?selfLabel:partnerLabel)%></span><span>R：<%=h(left?partnerLabel:selfLabel)%></span><small><%="SEPARATE_MACHINE".equals(itemPair.get("standard_mode"))?"初期方式：別々の設備":"初期方式：同じ設備"%></small></div><% } %>
<% if(request.getAttribute("itemPairPartnerWarning")!=null){ %><p class="item-pair-error" role="alert"><%=h(request.getAttribute("itemPairPartnerWarning"))%></p><% } %>
<% if(request.getAttribute("itemPairError")!=null){ %><p class="item-pair-error" role="alert"><%=h(request.getAttribute("itemPairError"))%></p><% } %>
<form method="post" action="<%=ctx%>/Items" id="item-pair-form" data-item-id="<%=h(form.get("id"))%>" data-item-number="<%=h(form.get("partnumber"))%>" data-item-name="<%=h(form.get("productname"))%>" data-item-cycle="<%=h(form.get("cycle"))%>" data-item-cavities="<%=h(form.get("cavity_count"))%>" data-partner-number="<%=h(partnerItem==null?"":partnerItem.get("partnumber"))%>" data-partner-name="<%=h(partnerItem==null?"":partnerItem.get("productname"))%>" data-partner-cycle="<%=h(partnerItem==null?"":partnerItem.get("cycle"))%>" data-partner-cavities="<%=h(partnerItem==null?"":partnerItem.get("cavity_count"))%>">
<input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>"><input type="hidden" name="action" value="pairSave">
<input type="hidden" name="itemId" value="<%=h(form.get("id"))%>"><input type="hidden" name="pairId" value="<%=h(itemPair==null?"":itemPair.get("id"))%>"><input type="hidden" name="pairVersion" value="<%=h(itemPair==null?"":itemPair.get("version"))%>">
<div class="item-pair-steps">
  <div class="item-pair-step"><h3><span>1</span> この品番の側</h3><p>編集中の品番をL側・R側のどちらにするか選びます。</p>
    <label>この品番は<select name="side" id="item-pair-side"><option value="L" <%=left?"selected":""%>>L側（相手はR側）</option><option value="R" <%=left?"":"selected"%>>R側（相手はL側）</option></select></label></div>
  <div class="item-pair-step"><h3><span>2</span> 相手品番</h3><p>同じ工場・区分の品番から選択します。</p>
    <label>品番・品名で検索<input id="item-pair-search" type="search" maxlength="100" placeholder="2文字以上入力して検索" autocomplete="off"></label>
    <label>検索結果<select id="item-pair-candidates" aria-label="組み合わせる品番"><option value="<%=h(partnerItem==null?"":partner)%>"><%=h(partnerItem==null?"検索して選択":partnerLabel)%></option></select></label>
    <p id="item-pair-search-status" class="item-pair-hint" role="status"><%=partnerItem==null?"相手品番を検索して選択してください。":"登録済みの相手品番を選択中です。変更するときだけ検索してください。"%></p>
    <input type="hidden" id="item-pair-partner" name="partnerId" value="<%=h(partnerItem==null?"":partner)%>"></div>
  <div class="item-pair-step"><h3><span>3</span> 計画時の初期方式</h3><p>新規計画では方式を変更できます。「異なる設備」を選ぶとL/Rそれぞれの設備を指定できます。</p>
    <label>成形方式<select name="standardMode" id="item-pair-mode"><option value="SAME_MACHINE" <%=itemPair==null||"SAME_MACHINE".equals(itemPair.get("standard_mode"))?"selected":""%>>同じ設備で1本の計画</option><option value="SEPARATE_MACHINE" <%=itemPair!=null&&"SEPARATE_MACHINE".equals(itemPair.get("standard_mode"))?"selected":""%>>別々の設備で2本の計画</option></select></label>
    <p id="item-pair-mode-help" class="item-pair-hint"></p></div>
</div>
<div class="item-pair-preview" aria-live="polite"><strong>登録内容の確認</strong><div class="item-pair-preview-sides"><div><small>L側</small><span id="item-pair-preview-left"></span></div><span class="item-pair-link" aria-hidden="true">＋</span><div><small>R側</small><span id="item-pair-preview-right"></span></div></div><p id="item-pair-preview-mode"></p></div>
<p id="item-pair-validation" class="item-pair-error" role="alert" hidden></p>
</form>
<%-- 保存と解除は異なるPOST処理。form属性で送信先を維持したまま横並びにする。 --%>
<div class="item-pair-actions"><button type="submit" form="item-pair-form" class="primary" id="item-pair-save">この組合せを保存</button>
<% if(itemPair!=null){ %><form method="post" action="<%=ctx%>/Items" class="item-pair-remove-form"><input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>"><input type="hidden" name="action" value="pairRemove"><input type="hidden" name="itemId" value="<%=h(form.get("id"))%>"><input type="hidden" name="pairId" value="<%=h(itemPair.get("id"))%>"><input type="hidden" name="pairVersion" value="<%=h(itemPair.get("version"))%>"><button type="submit" class="item-pair-remove" data-confirm="L・Rの組合せだけ解除します。品目と既存計画は残ります。よろしいですか？">組合せを解除</button></form><% } %>
</div></div></details>
<%-- 品目本体の保存操作はL/R組合せ欄の外に置く。form属性で元の入力フォームへ送信する。 --%>
<div class="actions item-master-actions-after-pair"><button type="submit" form="factory-master-form" class="primary" data-confirm="共通ﾏｽﾀを保存します。既存計画の条件は変更しません。よろしいですか？">保存</button><a class="button" href="<%=ctx%>/<%=master.route()%>">一覧へ戻る</a></div>
<link rel="stylesheet" href="<%=ctx%>/css/item-pair.css?v=20261129-width01"><script defer src="<%=ctx%>/js/item-pair.js?v=20261128-03"></script>
<% } %>
<% }else{ %>
<%-- 日報と同じ検索・新規登録・一覧の配置。CSVは個別行に設けず全件出力だけを表示する。 --%>
<form method="get" class="toolbar" data-validate><label>検索（部分一致）<input type="text" name="q" maxlength="100" value="<%=h(request.getParameter("q"))%>" placeholder="品番・名称・ｺｰﾄﾞなど"></label><button class="primary">検索</button><a class="button" href="<%=ctx%>/<%=master.route()%>">ｸﾘｱ</a>
<% if(login.admin()){ %><a class="button" href="<%=ctx%>/<%=master.route()%>?new=1">新規登録</a><a class="button" href="<%=ctx%>/<%=master.route()%>?format=csv">全件CSV（全工場・全区分）</a><% } %></form>
<% boolean itemMasterList="Items".equals(master.route()); if(itemMasterList){ %><link rel="stylesheet" href="<%=ctx%>/css/item-pair.css?v=20261129-width01"><% } %>
<%-- 品目一覧だけ列幅と数値位置を固定し、広い画面でも視線移動を短くする。設備一覧は既存配置を維持する。 --%>
<div class="table-scroll <%=itemMasterList?"item-master-list":""%>"><table class="<%=itemMasterList?"item-master-table":""%>"><thead><tr><% if(login.admin()){ %><th class="master-col-action">操作</th><% } %><th class="master-col-id">ID</th><% for(FactoryMaster.Column f:master.columns()){ %><th class="master-col-<%=h(f.name())%>"><%=h(f.label())%></th><% } %><% if(itemMasterList){ %><th class="master-col-pair">L・R</th><% } %></tr></thead><tbody>
<% if(rows!=null)for(int rowIndex=0;rowIndex<rows.size();rowIndex++){
Map<String,String> row=rows.get(rowIndex);
Map<String,String> pair=itemMasterList&&itemPairs!=null?itemPairs.get(row.get("id")):null;
boolean isLeft=pair!=null&&row.get("id").equals(pair.get("left_item_id"));
String partnerId=pair==null?"":(isLeft?pair.get("right_item_id"):pair.get("left_item_id"));
// 同じﾍﾟｰｼﾞで隣接する組だけを括弧で結び、相手が見つからない組を誤表示しない。
boolean adjacent=pair!=null&&(isLeft?rowIndex+1<rows.size()&&partnerId.equals(rows.get(rowIndex+1).get("id"))
        :rowIndex>0&&partnerId.equals(rows.get(rowIndex-1).get("id")));
String pairRowClass=adjacent?(isLeft?"item-master-pair-first":"item-master-pair-last"):""; %>
<tr class="<%=pairRowClass%>"><% if(login.admin()){ %><td class="master-col-action"><a class="button" href="<%=ctx%>/<%=master.route()%>?edit=<%=h(row.get("id"))%>">編集</a></td><% } %><td class="master-col-id"><%=h(row.get("id"))%></td><% for(FactoryMaster.Column f:master.columns()){ %><td class="master-col-<%=h(f.name())%>"><%=h(f.scale()>=0?Inputs.numeric(row.get(f.name())):row.get(f.name()))%></td><% } %><% if(itemMasterList){ %><td class="master-col-pair"><% if(pair==null){ %><span class="item-master-pair is-single">単品</span><% }else{ %><span class="item-master-pair"><strong><%=isLeft?"L側":"R側"%></strong><% if(!adjacent){ %><small>相手 ID <%=h(partnerId)%></small><% } %></span><% } %></td><% } %></tr><% } %>
</tbody></table></div>
<% if(rows==null||rows.isEmpty()){ %><p class="notice">この工場・区分に該当するﾃﾞｰﾀはありません。管理者は「新規登録」から追加してください。</p><% } %>
<div class="actions"><% int pg=request.getAttribute("page")==null?0:(Integer)request.getAttribute("page");if(pg>0){ %><a data-page="<%=pg-1%>" href="?page=<%=pg-1%>">前の100件</a><% } %><span><%=pg+1%>ﾍﾟｰｼﾞ</span><% if(Boolean.TRUE.equals(request.getAttribute("hasNext"))){ %><a data-page="<%=pg+1%>" href="?page=<%=pg+1%>">次の100件</a><% } %></div>
<% } %>
<%@ include file="/footer.jsp" %>
