/* 生産状況ﾀﾞｯｼｭﾎﾞｰﾄﾞ。確認だけを行い、計画変更の確定は工程表へ委譲する。 */
(() => {
  'use strict';
  const root = document.getElementById('planning-insights');
  if (!root) return;
  const ctx = document.body.dataset.context;
  const $ = id => document.getElementById(id);
  const text = (tag, value, className) => {
    const e = document.createElement(tag);
    if (className) e.className = className;
    e.textContent = String(value ?? '');
    return e;
  };
  const url = id => ctx + '/Plans?detail=' + encodeURIComponent(id);
  const fmt = value => Number(value || 0).toLocaleString('ja-JP', { maximumFractionDigits: 2 });
  let events = [];

  async function read(action) {
    const response = await fetch(ctx + '/Insights?action=' + encodeURIComponent(action), {
      credentials: 'same-origin', headers: { Accept: 'application/json' }
    });
    if (response.redirected) throw Error('ﾛｸﾞｲﾝの有効期限が切れました。');
    const json = await response.json();
    if (!response.ok) throw Error(json.error || 'ﾃﾞｰﾀを取得できません。');
    return json;
  }

  // ｶｰﾄﾞをｸﾘｯｸすると、対応する詳細へ移動できる。
  function renderDashboard(data) {
    $('insights-subtitle').textContent = data.today + ' 現在の計画状況';
    const metrics = [
      ['本日開始', data.todayPlans, '件', ctx + '/Plans'],
      ['稼働中の設備', data.runningMachines, '台', ctx + '/Plans'],
      ['進捗遅れ', data.delayedPlans, '件', ctx + '/Plans#planning-monitor'],
      ['納期超過', data.overduePlans, '件', ctx + '/Plans'],
      ['未照合の実績', data.unmatchedActuals < 0 ? '—' : data.unmatchedActuals, '件', ctx + '/Plans#planning-monitor']
    ];
    const cards = metrics.map(([label, value, suffix, href]) => {
      const card = text('a', '', 'insights-kpi');
      card.href = href;
      if (href.endsWith('#planning-monitor')) card.addEventListener('click', event => {
        const panel = document.getElementById('planning-monitor');
        if (!panel) return;
        event.preventDefault(); panel.open = true; panel.scrollIntoView({behavior:'smooth',block:'start'});
      });
      card.append(text('span', label), text('strong', String(value) + (value === '—' ? '' : suffix)));
      return card;
    });
    $('insights-kpis').replaceChildren(...cards);
    const delayed = $('insights-delayed');
    delayed.replaceChildren();
    for (const row of data.delayed || []) {
      const item = text('div', '', 'insights-entry');
      const a = text('a', row.name || '#' + row.id); a.href = url(row.id);
      item.append(a, text('small', (row.machine || '') + ' / 計画 ' + row.plan_percent + '% ・ 実績 ' + row.actual_percent + '%'));
      delayed.append(item);
    }
    if (!delayed.childElementCount) delayed.append(text('p', '遅れが検出された計画はありません。', 'insights-empty'));
    const completion = $('insights-completion'); completion.replaceChildren();
    const candidates = data.completionCandidates || [];
    $('insights-completion-count').textContent = candidates.length + '件';
    for (const row of candidates) {
      const item = text('div', '', 'insights-entry');
      const link = text('a', row.display_name || '計画 #' + row.plan_id); link.href = url(row.plan_id);
      const info = text('small', '手配No. ' + row.order_no + ' / 良品 ' + fmt(row.good_qty) + ' / 計画 ' + fmt(row.required_quantity));
      const propose = text('a', '完了への変更を確認', 'button insights-propose');
      propose.href = ctx + '/Plans?completeSuggestion=' + encodeURIComponent(row.plan_id);
      item.append(link, info, propose); completion.append(item);
    }
    if (!completion.childElementCount) completion.append(text('p', '完了条件を満たした計画はありません。', 'insights-empty'));
    $('insights-alert').textContent = data.actualError || ''; // 正常時の定型表示は省略。障害のみ知らせる。
  }

  // 変更履歴の本文はtextContentで組み立て、旧履歴のJSONをHTMLとして解釈しない。
  function renderTimeline() {
    const q = $('insights-history-search').value.trim().toLowerCase();
    const host = $('insights-history'); host.replaceChildren();
    const rows = events.filter(row => !q || [row.plan_id, row.actor, row.name, row.action]
      .some(v => String(v || '').toLowerCase().includes(q)));
    for (const row of rows) {
      const entry = text('article', '', 'insights-event');
      const heading = text('div', '', 'insights-event-heading');
      const a = text('a', row.name || '計画 #' + row.plan_id); a.href = url(row.plan_id);
      heading.append(a, text('span', row.at + ' / ' + row.actor + ' / ' + row.action));
      entry.append(heading);
      const changes = row.changes || [];
      entry.append(text('p', changes.length ? changes.slice(0, 5).join(' ・ ') : '変更履歴を記録しました。'));
      host.append(entry);
    }
    if (!rows.length) host.append(text('p', '対象の変更履歴はありません。', 'insights-empty'));
  }

  async function reload() {
    $('insights-alert').textContent = '生産状況を取得しています…';
    $('insights-refresh').disabled = true;
    try {
      const [dashboard, history] = await Promise.all([read('dashboard'), read('timeline')]);
      events = history; renderDashboard(dashboard); renderTimeline();
    } catch (error) { $('insights-alert').textContent = error.message; }
    finally { $('insights-refresh').disabled = false; }
  }
  $('insights-refresh').addEventListener('click', reload);
  $('insights-history-search').addEventListener('input', renderTimeline);
  const panel = document.getElementById('planning-monitor');
  let activated = false;
  const activate = () => { if (!activated && (!panel || panel.open)) { activated = true; reload(); } };
  panel?.addEventListener('toggle', () => { if (panel.open) { if (activated) reload(); else activate(); } });
  if (!panel) activate();
  window.addEventListener('planning-board-reloaded', () => { if (panel?.open && activated) reload(); });
})();
