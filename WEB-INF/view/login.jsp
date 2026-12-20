<%-- 既存日報と同じ担当者選択・PIN方式を維持し、工場の誤選択を防ぐ。 --%>
<%@ page pageEncoding="UTF-8" %>
<% request.setAttribute("loginPage", true); %>
<%@ include file="common.jspf" %>
<div class="login-layout">
<section class="planning-intro" aria-labelledby="intro-title">
<p class="eyebrow">PRODUCTION PLANNING</p>
<h1 id="intro-title">工程の流れを、<br>ひと目で。</h1>
<p class="intro-copy">設備ごとの予定から、完了日時の確認まで。<br>工場の生産計画をひとつの画面で管理します。</p>
<%-- ｶﾞﾝﾄのｲﾒｰｼﾞ。実際の計画・稼働状況と誤認させないよう明記する。 --%>
<div class="schedule-preview" aria-label="設備ごとの予定を示すｶﾞﾝﾄﾁｬｰﾄの表示ｲﾒｰｼﾞ">
<div class="preview-title"><strong>設備別 生産ｽｹｼﾞｭｰﾙ</strong><span>表示ｲﾒｰｼﾞ</span></div>
<div class="preview-dates"><span>設備</span><span>月</span><span>火</span><span>水</span><span>木</span><span>金</span></div>
<div class="preview-row"><span>設備 01</span><div><b class="sample-bar bar-one">生産</b></div></div>
<div class="preview-row"><span>設備 02</span><div><b class="sample-bar bar-two">段取り</b><b class="sample-bar bar-three">生産</b></div></div>
<div class="preview-row"><span>設備 03</span><div><b class="sample-bar bar-four">生産</b></div></div>
<div class="preview-legend"><span>● 生産予定</span><span>● 段取り</span><span>設備・時間軸で確認</span></div>
</div>
<div class="intro-features"><span>01 <b>計画・日程</b></span><span>02 <b>工数・完了日時</b></span><span>03 <b>休日ｶﾚﾝﾀﾞｰ</b></span></div>
</section>
<section class="login-card" aria-labelledby="login-title">
<p class="eyebrow">WORKSPACE LOGIN</p><h2 id="login-title">ﾛｸﾞｲﾝ</h2><p class="login-description">運用する工場を確認してください。</p>
<%-- 工場切替は別ContextのﾛｸﾞｲﾝURLへ遷移する。ﾌｫｰﾑからDB名は渡さない。 --%>
<nav class="factory-switch" aria-label="運用工場">
<a href="/productionPlanning_shiga/Login" class="<%="shiga".equals(factoryCode)?"selected":""%>" <%="shiga".equals(factoryCode)?"aria-current=\"page\"":""%>><small>SHIGA / RESIN</small><strong>滋賀・樹脂</strong></a>
<a href="/productionPlanning_shiga_rubber/Login" class="<%="shiga_rubber".equals(factoryCode)?"selected":""%>" <%="shiga_rubber".equals(factoryCode)?"aria-current=\"page\"":""%>><small>SHIGA / RUBBER</small><strong>滋賀・ｺﾞﾑ</strong></a>
<a href="/productionPlanning_yamaguchi/Login" class="<%="yamaguchi".equals(factoryCode)?"selected":""%>" <%="yamaguchi".equals(factoryCode)?"aria-current=\"page\"":""%>><small>YAMAGUCHI</small><strong>山口工場</strong></a>
</nav>
<p class="factory-current"><span class="status-dot"></span><%=h(factoryLabel)%>の生産計画にﾛｸﾞｲﾝ</p>
<% if(request.getAttribute("error")!=null){ %><p class="error login-error" role="alert"><%=h(request.getAttribute("error"))%></p><% } %>
<% boolean unavailable=Boolean.TRUE.equals(request.getAttribute("dbUnavailable")); %>
<%-- nameの実体は既存userid。PINは認証失敗時にも再表示しない。 --%>
<form method="post" action="<%=ctx%>/Login" id="loginForm">
<input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>">
<label for="login-user">担当者 <span class="required">必須</span></label>
<select id="login-user" name="name" required <%=unavailable?"disabled":""%>><option value="">担当者を選択してください</option>
<% List<Map<String,String>> users=(List<Map<String,String>>)request.getAttribute("users");if(users!=null)for(Map<String,String> u:users){ %><option value="<%=h(u.get("userid"))%>" <%=Objects.equals(request.getParameter("name"),u.get("userid"))?"selected":""%>><%=h(u.get("department"))%> / <%=h(u.get("name"))%></option><% } %>
<% if(Boolean.TRUE.equals(request.getAttribute("shared"))){ %><option value="shared">共通ﾕｰｻﾞｰ（閲覧のみ）</option><% } %></select>
<label for="login-pin">PIN <span class="required">通常ﾕｰｻﾞｰは必須</span></label>
<input id="login-pin" type="password" name="pass" inputmode="numeric" maxlength="4" autocomplete="current-password" placeholder="3～4桁のPIN" aria-describedby="pin-help" <%=unavailable?"disabled":""%>>
<p id="pin-help" class="field-hint">日報ｱﾌﾟﾘで使用しているPINを入力してください。</p>
<button class="primary login-submit" <%=unavailable?"disabled":""%>>ﾛｸﾞｲﾝ <span aria-hidden="true">→</span></button>
</form>
<% if(unavailable){ %><a class="connection-retry" href="<%=ctx%>/Login">接続を再確認する</a><% } %>
<details class="login-assistance"><summary>ﾛｸﾞｲﾝ・工場の選び方</summary><p>工場を選択し、担当者と3～4桁のPINを入力します。工場ごとに計画を分けて管理します。ﾛｸﾞｲﾝできないときは工場名と表示ﾒｯｾｰｼﾞを管理者へ伝えてください。</p><p>ﾛｸﾞｲﾝ後は「使い方」から各機能の操作手順を確認できます。</p></details>
</section></div>
<%@ include file="/footer.jsp" %>
