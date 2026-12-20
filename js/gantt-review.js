/*
 * ｶﾞﾝﾄ上の要対応一覧・確定基準比較。
 * GETは表示専用。警告をｸﾘｯｸしてもDBを更新せず、確定は従来の変更確認から実行する。
 */
(() => {
  'use strict';
  const root = document.getElementById('planning-workbench');
  if (!root) return;
  const $ = id => document.getElementById(id);
  const ctx = document.body.dataset.context;
  const create = (tag, text, className) => {
    const node = document.createElement(tag);
    if (text != null) node.textContent = String(text);
    if (className) node.className = className;
    return node;
  };
  const link = (text, route) => {
    const a = create('a', text);
    a.href = ctx + route;
    return a;
  };
  async function read(endpoint, action, extra = {}) {
    const url = new URL(ctx + endpoint, location.origin);
    url.searchParams.set('action', action);
    for (const [key, value] of Object.entries(extra)) url.searchParams.set(key, value);
    const response = await fetch(url, { credentials: 'same-origin', headers: { Accept: 'application/json' } });
    if (response.redirected) throw Error('再ﾛｸﾞｲﾝしてください。');
    let result;
    try { result = await response.json(); } catch { throw Error('応答形式を確認してください。'); }
    if (!response.ok) throw Error(result.error || '表示ﾃﾞｰﾀを読み込めません。');
    return result;
  }

  // 旧「要対応一覧」の重複表示は廃止し、警告は工程表上部のお知らせへ統合した。
  // 基準計画の比較は引き続き任意で展開する。

  // 基準ｽﾅｯﾌﾟｼｮｯﾄはBASELINEだけを提示し、確定版を後から書き換えない。
  const baselinePanel = $('gantt-baseline-panel');
  const baselineSelect = $('gantt-baseline-select');
  const baselineBox = $('gantt-baseline-content');
  const overlay = $('gantt-baseline-overlay');
  let comparison = null;
  function invalidateOverlay() {
    window.planningBaseline = baselinePanel?.open && overlay?.checked && comparison
      ? new Map((comparison.overlays || []).map(r => [String(r.id),r])) : null;
    window.planningGantt?.draw();
  }
  function deltaText(minutes) {
    if (minutes === null || minutes === undefined) return '—';
    if (minutes === 0) return '変更なし';
    const value = (Math.abs(minutes)/60).toFixed(1);
    return minutes > 0 ? '遅延 +'+value+'時間 ▼' : '前倒し −'+value+'時間 ▲';
  }
  function fmt(value) { return value ? String(value).replace('T',' ') : '—'; }
  function renderComparison() {
    if (!comparison) { baselineBox.replaceChildren(create('p','比較対象を選択してください。')); return; }
    const heading = create('div',null,'gantt-review-summary');
    heading.append(create('strong',comparison.title+' ／ 基準日 '+fmt(comparison.createdAt)),
      create('span','差異 '+comparison.changedCount+'件 / 遅延 '+comparison.delayedCount+'件 / 前倒し '+comparison.earlyCount+'件'));
    const scroll = create('div',null,'table-scroll');
    const table = create('table',null,'gantt-review-table');
    const head = create('thead'), tr = create('tr');
    for (const name of ['計画','基準の開始・完了','現在の開始・完了','完了の差','状態']) tr.append(create('th',name));
    head.append(tr);table.append(head);
    const body = create('tbody');
    for (const r of (comparison.rows || []).slice(0,200)) {
      const row = create('tr');
      const first = create('td'); first.append(link('#'+r.id+' '+(r.name || '計画'),'/Plans?focus='+encodeURIComponent(r.id)));
      row.append(first,create('td',fmt(r.baselineStart)+' ～ '+fmt(r.baselineEnd)),
        create('td',fmt(r.currentStart)+' ～ '+fmt(r.currentEnd)),
        create('td',deltaText(r.endDeltaMinutes)),create('td',r.reason || '日時変更'));
      body.append(row);
    }
    if (!(comparison.rows || []).length) {
      const row=create('tr'),td=create('td','基準からの変更はありません。');td.colSpan=5;row.append(td);body.append(row);
    }
    table.append(body);scroll.append(table);
    baselineBox.replaceChildren(heading,scroll);
    if ((comparison.rows || []).length>200)
      baselineBox.append(create('p','差異は先頭200件まで表示。期間や基準を確認してください。','gantt-review-note'));
  }
  async function baselineOptions() {
    const options = await read('/PlanningExtras','baselines');
    const selected = baselineSelect.value;
    baselineSelect.replaceChildren(new Option('基準計画を選択',''));
    for (const row of options) baselineSelect.append(new Option('#'+row.id+' '+row.title+'（'+row.createdAt+'／'+row.createdBy+'）',row.id));
    if ([...baselineSelect.options].some(opt=>opt.value===selected))baselineSelect.value=selected;
    if (!options.length) baselineBox.replaceChildren(create('p','確定基準がありません。管理者が高度な操作で基準計画を保存してください。'));
  }
  async function loadComparison() {
    comparison = null; invalidateOverlay();
    const id = baselineSelect.value;
    if (!id) { renderComparison(); return; }
    baselineBox.replaceChildren(create('p','基準計画を読み込んでいます…'));
    try {
      const value = await read('/PlanningExtras','baselineCompare',{id});
      if (!baselinePanel.open || baselineSelect.value !== id) return;
      comparison=value;renderComparison();invalidateOverlay();
    } catch(error) {baselineBox.replaceChildren(create('p','比較できません：'+error.message));}
  }
  baselinePanel?.addEventListener('toggle', async () => {
    if (!baselinePanel.open) {comparison=null;invalidateOverlay();return;}
    try {await baselineOptions(); if (baselineSelect.value) await loadComparison();}
    catch(error) {baselineBox.replaceChildren(create('p','基準を取得できません：'+error.message));}
  });
  baselineSelect?.addEventListener('change', loadComparison);
  overlay?.addEventListener('change',invalidateOverlay);
  // 工程表の自動更新に合わせて基準比較も再取得し、古い差分を表示し続けない。
  window.addEventListener('planning-board-reloaded',async()=>{
    if (!baselinePanel?.open) return;
    try {await baselineOptions(); await loadComparison();}
    catch(error){baselineBox.replaceChildren(create('p','再取得できません：'+error.message));}
  });
})();
