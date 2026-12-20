<%-- 画面のentity/rows/formはEntityServletのrequest属性。formがある場合は入力保持または詳細表示を行う。 --%>
<%@ page pageEncoding="UTF-8" %>
<%@ include file="common.jspf" %>
<% Entity e=(Entity)request.getAttribute("entity");List<Map<String,String>> rows=(List<Map<String,String>>)request.getAttribute("rows");Map<String,String> form=(Map<String,String>)request.getAttribute("form");boolean canEdit=Boolean.TRUE.equals(request.getAttribute("canEdit")),detail=Boolean.TRUE.equals(request.getAttribute("detail")); %>
<h1><%=h(e.title())%></h1>
<% if(e.plans()&&form==null){ %>
<%@ include file="workbench.jspf" %>
<% }else{ %>
<% if(form!=null){ %>
<% Map<String,String> latest=(Map<String,String>)request.getAttribute("latest");if(latest!=null&&!Objects.equals(latest.get("version"),form.get("version"))){ %><details open class="error"><summary>他の担当者の更新との差異</summary><table><thead><tr><th>項目</th><th>入力中の値</th><th>現在の保存値</th></tr></thead><tbody><% for(Entity.Field f:e.fields())if(!Objects.equals(form.get(f.name()),latest.get(f.name()))){ %><tr><td><%=h(f.label())%></td><td><%=h(form.get(f.name()))%></td><td><%=h(latest.get(f.name()))%></td></tr><% } %></tbody></table><a href="<%=ctx%>/<%=e.route()%>?edit=<%=h(latest.get("id"))%>">最新ﾃﾞｰﾀを再読込（入力中の内容を控えてください）</a></details><% } %>
<section class="panel"><h2><%=detail?"詳細":form.get("id")==null||form.get("id").isBlank()?"新規登録":"編集"%></h2>
<form method="post" action="<%=ctx%>/<%=e.route()%>" data-validate>
<input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>"><input type="hidden" name="id" value="<%=h(form.get("id"))%>"><input type="hidden" name="version" value="<%=h(form.get("version"))%>">
<input type="hidden" name="copyFrom" value="<%=h(form.get("copyFrom"))%>">
<% if(e.plans()&&form.get("_overlapSignature")!=null){ %>
<div class="error"><strong>設備重複を確認してください</strong><pre><%=h(form.get("_overlapSignature"))%></pre>
<label><input type="checkbox" name="overlapConfirmed" required> 重複を確認して保存する</label>
<input type="hidden" name="overlapSignature" value="<%=h(form.get("_overlapSignature"))%>"></div>
<% } %>
<p class="ui-form-note">入力値は保存前に確認できます。「必須」のある項目を先に入力してください。</p>
<div class="fields"><% for(Entity.Field f:e.fields()){String value=form.get(f.name()); %><label><span class="ui-field-caption"><%=h(f.label())%> <% if(f.required()){ %><span class="required">必須</span><% } %></span>
<% if(f.type().equals("calculated")||detail||!canEdit){ %><output><%=h(Set.of("decimal","integer","slot","signed").contains(f.type())||f.name().equals("calculated_hours")?Inputs.numeric(value):value)%></output>
<% }else if(f.type().equals("worktype")){ %><select name="<%=f.name()%>"><% for(String w:Inputs.WORK_TYPES){ %><option value="<%=h(w)%>" <%=w.equals(value==null?"生産":value)?"selected":""%>><%=h(w)%></option><% } %></select>
<% }else if(f.type().equals("status")){ %><select name="<%=f.name()%>"><option value="">未設定</option><% for(String state:Inputs.STATUSES){ %><option <%=state.equals(value)?"selected":""%>><%=state%></option><% } %></select>
<% }else{ String type=Set.of("date","time","datetime-local","color").contains(f.type())?f.type():"text";String shown=value==null?"":f.type().equals("datetime-local")?value.replace(' ','T'):Set.of("decimal","integer","slot","signed").contains(f.type())?Inputs.numeric(value):value; %>
<input name="<%=f.name()%>" type="<%=type%>" value="<%=h(shown)%>" maxlength="<%=f.max()%>" <%=f.name().equals("machine_code")?"list=machine-options":f.name().equals("material_code")?"list=material-options":""%> <%=f.required()?"required":""%> <%=Set.of("integer","slot","decimal","signed").contains(f.type())?"inputmode="+(Inputs.numericScale(f)==0?"numeric":"decimal"):""%> <%=f.type().equals("time")?"step=60":""%>><% } %></label><% } %></div>
<datalist id="machine-options"><% for(Map<String,String> option:(List<Map<String,String>>)request.getAttribute("machineOptions")){ %><option value="<%=h(option.get("code"))%>"><%=h(option.get("label"))%></option><% } %></datalist>
<datalist id="material-options"><% for(Map<String,String> option:(List<Map<String,String>>)request.getAttribute("materialOptions")){ %><option value="<%=h(option.get("code"))%>"></option><% } %></datalist>
<% if(e.plans()){ %><p>計算値と手動値は別に保存します。手動完了日・終了時刻がある場合、それぞれを表示に優先します。</p>
<% if(!detail&&canEdit){ %><details><summary>品目ﾏｽﾀから条件を反映</summary><p>品目ﾏｽﾀIDを選択し「条件反映して保存」を押すと、設備・品名・ｻｲｸﾙ・取り数を更新します。</p>
<select id="master-choice"><option value="">品目を選択</option><% List<Map<String,String>> items=(List<Map<String,String>>)request.getAttribute("items");if(items!=null)for(Map<String,String> item:items){ %><option value="<%=h(item.get("id"))%>"><%=h(item.get("search_key"))%></option><% } %></select><button name="action" value="applyMaster" formnovalidate data-confirm="選択したﾏｽﾀの条件を反映して保存しますか？">条件反映して保存</button></details><% } %><% } %>
<div class="actions"><% if(!detail&&canEdit){ %><button class="primary" name="action" value="save" data-confirm="この内容で保存しますか？">保存（手動値を保持）</button><% if(e.plans()){ %><button name="action" value="calculate" data-confirm="現行Excel互換の工数・完了日時を計算して保存しますか？">互換計算して保存</button><% } %>
<% if(form.get("id")!=null&&!form.get("id").isBlank()&&(e.plans()?login.delete():login.admin())){ %><button class="danger" name="action" value="delete" formnovalidate data-confirm="この行を無効化しますか？履歴は保持されます。">削除・無効化</button><% } %><% } %><a class="button" href="<%=ctx%>/<%=e.route()%>">一覧へ戻る</a></div></form>
<% if(e.plans()){Map<String,String> master=(Map<String,String>)request.getAttribute("masterDetail"); %><h2>製造・材料情報</h2>
<% if(master!=null){ %><p>手配番号: <%=h(master.get("order_no"))%> / 直近実績日: <%=h(master.get("last_result_date"))%> / <strong><%=h(request.getAttribute("gapWarning"))%></strong></p><% }else{ %><p>品目ﾏｽﾀ未一致。原文・手動条件を保持しています。</p><% } %>
<table><thead><tr><th>材料名</th><th>単量(g)</th><th>必要個数に対する材料量(kg)</th></tr></thead><tbody><% List<Map<String,Object>> materialDetail=(List<Map<String,Object>>)request.getAttribute("materialDetail");if(materialDetail!=null)for(Map<String,Object> material:materialDetail){ %><tr><td><%=h(material.get("name"))%></td><td><%=h(material.get("grams"))%></td><td><%=material.get("kg")==null?"未計算":h(material.get("kg"))%></td></tr><% } %></tbody></table><% } %>
<% if(form.get("source_key")!=null){ %><p>移行元: <%=h(form.get("source_key"))%></p><details><summary>移行元の原文・保存値</summary><pre><%=h(form.get("source_json"))%></pre></details><% } %></section>
<% }else{ %>
<form class="toolbar" method="get"><label>検索（部分一致）<input name="q" value="<%=h(request.getParameter("q"))%>" maxlength="255"></label>
<% if(e.plans()){ %><label>状態<select name="status"><option value="">全体</option><% for(String state:Inputs.STATUSES){ %><option <%=state.equals(request.getParameter("status"))?"selected":""%>><%=state%></option><% } %></select></label><label>表示開始日<input name="from" type="date" value="<%=h(request.getAttribute("from"))%>"></label><label>一覧の期間開始<input type="date" name="dateFrom" value="<%=h(request.getParameter("dateFrom"))%>"></label><label>一覧の期間終了<input type="date" name="dateTo" value="<%=h(request.getParameter("dateTo"))%>"></label><% } %>
<button class="primary">検索・表示</button><% if(canEdit){ %><a class="button" href="<%=ctx%>/<%=e.route()%>?new=1">新規登録</a><% } %><% if(login.admin()){ %><button name="format" value="csv">CSV出力</button><% } %></form>
<% if(e.plans()){ %><section class="panel"><div class="toolbar"><button type="button" data-shift="-month">−1月</button><button type="button" data-shift="-1">−1日</button><button type="button" data-shift="1">＋1日</button><button type="button" data-shift="month">＋1月</button>
<label>時間軸<select id="scale"><option value="1">24時間表示</option><option value="3" selected>3時間表示</option><option value="24">週間表示（日単位）</option></select></label><button type="button" id="schedule-new">ｽｹｼﾞｭｰﾙ新規作成</button><button type="button" id="gantt-create">ｶﾞﾝﾄﾁｬｰﾄ作成</button><button type="button" id="settings-toggle">設定表示/非表示</button></div>
<p>50日間。設備色＝生産予定、灰色＝休日、斜線＝段取。終了ｾﾙを含むExcel互換表示です。</p><p id="gantt-message" role="status"></p><div id="gantt" class="gantt-scroll"></div></section><% } %>
<div class="table-scroll"><table><thead><tr><th>操作</th><th>ID</th><% for(Entity.Field f:e.fields()){ %><th class="<%=e.plans()&&e.fields().indexOf(f)>=6?"setting-col":""%>"><%=h(f.label())%></th><% } %></tr></thead><tbody>
<% for(Map<String,String> row:rows){ %><tr><td class="nowrap"><a href="<%=ctx%>/<%=e.route()%>?detail=<%=h(row.get("id"))%>">詳細</a> <% if(canEdit){ %><a href="<%=ctx%>/<%=e.route()%>?edit=<%=h(row.get("id"))%>">編集</a> <% if(e.plans()){ %><a href="<%=ctx%>/<%=e.route()%>?copy=<%=h(row.get("id"))%>">複製</a><% } %><% } %></td><td><%=h(row.get("id"))%></td><% for(Entity.Field f:e.fields()){ %><td class="<%=e.plans()&&e.fields().indexOf(f)>=6?"setting-col":""%>"><%=h(Set.of("decimal","integer","slot","signed").contains(f.type())||f.name().equals("calculated_hours")?Inputs.numeric(row.get(f.name())):row.get(f.name()))%></td><% } %></tr><% } %>
</tbody></table></div><% if(rows.isEmpty()){ %><p>対象ﾃﾞｰﾀがありません。</p><% } %>
<div class="actions"><% int pg=(Integer)request.getAttribute("page");if(pg>0){ %><a href="?page=<%=pg-1%>" data-page="<%=pg-1%>">前の100件</a><% } %><span><%=pg+1%>ﾍﾟｰｼﾞ</span><% if(Boolean.TRUE.equals(request.getAttribute("hasNext"))){ %><a href="?page=<%=pg+1%>" data-page="<%=pg+1%>">次の100件</a><% } %></div>
<% } %>
<% } %>
<%@ include file="/footer.jsp" %>
