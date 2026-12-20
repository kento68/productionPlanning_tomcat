<%@ page pageEncoding="UTF-8" %>
<%@ include file="common.jspf" %><h1>処理を完了できませんでした</h1><p>入力内容、DB接続、画面の有効期限を確認してください。</p><a class="button" href="<%=ctx%>/Plans">工程表へ戻る</a>
<% if(login != null && login.admin()){ %><a class="button" href="<%=ctx%>/SystemCheck">管理者：DB接続・構造を診断</a><% } %><%@ include file="/footer.jsp" %>
