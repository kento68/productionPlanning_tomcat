<%@ page pageEncoding="UTF-8" %>
<%@ include file="common.jspf" %>
<%-- 工程表と同じ工場DBの計画を参照する。ここで計画日時を書き換える処理は置かない。 --%>
<section id="daily-board" class="daily-board" data-date="<%=h(request.getAttribute("dailyBoardDate"))%>" data-user="<%=h(login.id())%>"
         data-csrf="<%=h(session.getAttribute("csrf"))%>" data-edit="<%=login.edit()%>" data-admin="<%=login.admin()%>" data-factory="<%=h(util.FactoryConfig.code())%>">
  <%-- 他画面と統一：白背景のｱｲｺﾝ付きﾀｲﾄﾙ。大きな帯は廃止。 --%>
  <div class="daily-page-heading">
    <h1 class="daily-page-title">作業表</h1>
    <div class="daily-page-actions">
      <a class="button" href="<%=ctx%>/Plans">工程表に戻る</a>
    </div>
  </div>
  <p id="daily-message" class="daily-message" role="status" aria-live="polite">計画を取得しています。</p>
  <div class="daily-content">
    <section class="daily-board-panel" aria-labelledby="daily-table-title">
      <div class="daily-table-caption"><h2 id="daily-table-title">設備別ｽｹｼﾞｭｰﾙ</h2>
        <%-- 日付操作は設備別ｽｹｼﾞｭｰﾙの見出し行の中央へ移動する。 --%>
        <div class="daily-daynav" aria-label="作業表の表示日付">
          <button id="daily-prev" type="button" aria-label="前日へ移動">‹ 前日</button>
          <input id="daily-date" type="date" aria-label="作業表の表示日付を選択" value="<%=h(request.getAttribute("dailyBoardDate"))%>">
          <button id="daily-next" type="button" aria-label="翌日へ移動">翌日 ›</button>
        </div>
        <div class="daily-table-actions">
        <button type="button" id="daily-next-unassigned" class="daily-auto-hint" hidden title="未割当の生産計画を選択">未割当 0件</button>
        <button type="button" id="daily-worker-overlaps" class="daily-auto-hint is-warning" hidden title="重複している割当を確認">重複 0件</button>
        <span id="daily-holiday" class="daily-holiday" hidden></span>
        <button type="button" id="daily-side-toggle" class="daily-side-toggle" aria-controls="daily-sidebar" aria-expanded="false" title="作業者の割当・計画詳細を開く">作業者・詳細を開く</button></div></div>
      <p id="daily-print-date" class="daily-print-date" aria-hidden="true"></p>
      <div id="daily-matrix-scroll" class="daily-matrix-scroll" tabindex="0" aria-label="設備と当日8時30分から翌日8時30分までの生産ｽｹｼﾞｭｰﾙ">
        <div id="daily-matrix" role="table" aria-label="設備ごとの24時間生産計画"></div>
      </div>
      <div class="daily-legend"><span class="daily-legend-production">■ 品番（生産）</span><span>▨ 停止・非稼働</span><span class="daily-legend-template">▣ 作業・注意</span><span class="daily-legend-worker">▣ 作業者</span><span>◫ 同時作業は下段</span></div>
      <div id="daily-orphans" class="daily-orphans" hidden></div>
    </section>
    <aside class="daily-sidebar" id="daily-sidebar" aria-labelledby="daily-side-title" hidden>
      <div class="daily-side-heading"><h2 id="daily-side-title">作業者・指示と詳細</h2><button type="button" id="daily-side-close" aria-label="作業者・詳細を閉じる">閉じる ×</button></div>
      <details class="daily-side-panel"><summary><strong>作業者・指示を割り当てる</strong></summary>
        <div class="daily-side-body">
          <p class="daily-side-help">品番の下は作業・注意、その下は作業者の専用行です。端で時間変更、作業者は上下移動で同時作業。</p>
          <div class="daily-worker-pickers">
            <label class="daily-worker-search">名前・所属・ｸﾞﾙｰﾌﾟから検索<input id="daily-worker-search" type="search" placeholder="名前・所属・ｸﾞﾙｰﾌﾟで絞り込み" maxlength="60"></label>
            <label class="daily-worker-group-picker" hidden>所属・ｸﾞﾙｰﾌﾟ一覧<select id="daily-worker-group-filter" aria-label="作業者ｸﾞﾙｰﾌﾟを選択"><option value="">すべてのｸﾞﾙｰﾌﾟ</option></select></label>
            <label>作業者一覧から選択<select id="daily-worker-select" aria-label="作業者一覧から選択"><option value="">作業者を選択</option></select></label>
          </div>
          <h3>作業者</h3><div id="daily-worker-palette" class="daily-palette"></div>
          <h3>作業・注意ﾃﾝﾌﾟﾚｰﾄ</h3>
          <label class="daily-template-search-label" for="daily-template-search">ﾃﾝﾌﾟﾚｰﾄを検索
            <input id="daily-template-search" type="search" maxlength="60" placeholder="作業名・注意事項で検索" autocomplete="off">
          </label>
          <div id="daily-template-palette" class="daily-palette" aria-label="分類別の作業・注意ﾃﾝﾌﾟﾚｰﾄ"></div>
          <p id="daily-token-status" class="daily-token-status" hidden aria-live="polite"></p>
        </div>
      </details>
      <details class="daily-side-panel"><summary><strong>選択した計画の情報</strong></summary>
        <div class="daily-side-body">
          <div id="daily-selected-plan" class="daily-selected-plan">ﾏﾄﾘｯｸｽの計画を選択してください。</div>
          <div id="daily-assigned-entries" class="daily-assigned-entries"></div>
          <% if(login.edit()){ %><button type="button" id="daily-even-split" class="daily-auto-split" hidden title="割当済み作業者の時間を均等に分ける（保存前に確認）">作業者の時間を均等分担（確認して保存）</button><% } %>
          <% if(login.edit()){ %>
          <form id="daily-manual-form" class="daily-manual-form">
            <label>項目 <select id="daily-manual-category"><option value="WORKER">作業者</option><option value="SETUP">段取り・切替</option><option value="QUALITY">品質・検査</option><option value="MATERIAL">材料・供給</option><option value="EQUIPMENT">設備・保全</option><option value="SAFETY">安全確認</option><option value="NOTICE">注意・連絡</option><option value="HANDOFF">引継ぎ</option></select></label>
            <label>内容 <input id="daily-manual-label" type="text" maxlength="120" placeholder="自由入力できます" required></label>
            <button type="submit" class="primary">選択計画に追加</button>
          </form>
          <% } %>
        </div>
      </details>
      <% if(login.admin()){ %>
      <details class="daily-side-panel"><summary><strong>ﾃﾝﾌﾟﾚｰﾄ管理（管理者）</strong></summary>
        <div class="daily-side-body">
          <form id="daily-template-form" class="daily-manual-form">
            <label>分類 <select id="daily-template-category"><option value="SETUP">段取り・切替</option><option value="QUALITY">品質・検査</option><option value="MATERIAL">材料・供給</option><option value="EQUIPMENT">設備・保全</option><option value="SAFETY">安全確認</option><option value="NOTICE">注意・連絡</option><option value="HANDOFF">引継ぎ</option></select></label>
            <label>表示名 <input id="daily-template-label" required maxlength="120" placeholder="例：測定記録を確認"></label>
            <button type="submit">ﾃﾝﾌﾟﾚｰﾄを登録</button>
          </form>
          <div id="daily-template-manage"></div>
        </div>
      </details>
      <% } %>
    </aside>
  </div>
</section>
<link rel="stylesheet" href="<%=ctx%>/css/daily-board.css?v=20261130-fit24h01">
<link rel="stylesheet" href="<%=ctx%>/css/planning-excel.css?v=20261202-reorder02">
<script defer src="<%=ctx%>/js/daily-board.js?v=20261202-noexcel02"></script>
<%@ include file="/footer.jsp" %>
