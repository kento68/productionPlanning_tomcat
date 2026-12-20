<%@ page pageEncoding="UTF-8" %>
<%-- 認証不要の掲示画面。既存のﾛｸﾞｲﾝ用共通JSPは読み込まない。 --%>
<!doctype html><html lang="ja"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>設備別ｽｹｼﾞｭｰﾙ</title><link rel="stylesheet" href="<%=request.getContextPath()%>/css/board.css?v=20261203-fit02">
<%-- 掲示端末に古いCSSが残っても、重要な3列の幅はこの画面版で固定する。 --%>
<style>
.board-hours-machine,.board-machine{width:58px!important;min-width:58px!important}
.board-hours-quantity,.board-quantities{width:64px!important;min-width:64px!important}
.board-hours-due,.board-due-dates{width:76px!important;min-width:76px!important}
@media(max-width:900px){.board-hours-machine,.board-machine{width:52px!important;min-width:52px!important}.board-hours-quantity,.board-quantities{width:58px!important;min-width:58px!important}.board-hours-due,.board-due-dates{width:74px!important;min-width:74px!important}}
</style></head>
<body data-context="<%=request.getContextPath()%>" data-release="pp-20261201-entry-39">
<header><div><h1>設備別ｽｹｼﾞｭｰﾙ</h1><span id="board-factory"></span></div><div><strong id="board-date"></strong><span id="board-updated"></span></div></header>
<main><nav class="board-controls" aria-label="表示設定"><button type="button" id="board-prev">前日</button><button type="button" id="board-today">当日</button><button type="button" id="board-next">翌日</button><label><input type="checkbox" id="board-show-empty">空き設備も表示</label><span id="board-count"></span><button type="button" id="board-fullscreen">全画面</button></nav><div id="board-message" role="status">予定を取得しています。</div><div class="board-scroll"><div id="board-grid"></div></div></main>
<script src="<%=request.getContextPath()%>/js/board.js?v=20261203-fit02" defer></script></body></html>
