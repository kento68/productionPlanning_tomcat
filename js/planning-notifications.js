/*
 * 生産計画のお知らせ（閲覧専用）
 * 重大・注意・確認を一つのﾙｰﾙで分け、通知とｶﾞﾝﾄ行の見た目を統一する。
 * 通知取得の失敗を「正常」と誤認させず、取得ｴﾗｰとして明示する。
 * ここから計画DBの更新操作は実行しない。
 */
(() => {
  'use strict';
  const host = document.getElementById('planning-notifications');
  if (!host) return;
  const ctx = document.body.dataset.context;
  const summary = document.getElementById('planning-notices-summary');
  const output = document.getElementById('planning-notices-content');

  // 元の警告名称を利用し、設備停止・休日・納期違反を優先して知らせる。
  // 優先度は画面表示にのみ使用し、ｻｰﾊﾞｰ側の保存可否は変更しない。
  const levels = {
    'critical': { icon: '⛔', label: '重大', rank: 3 },
    'warning': { icon: '⚠', label: '注意', rank: 2 },
    'info': { icon: 'ℹ', label: '確認', rank: 1 }
  };
  function severity(issue) {
    const kind = String(issue.type || issue.detail || '');
    if (/設備停止衝突|設備重複|納期遅れ|休日・非稼働矛盾|連携確認|異常|衝突|重複/.test(kind)) return 'critical';
    if (/開始予定超過|完了予定超過|納期接近|実績遅れ|遅延|不足|警告|注意|設定不備/.test(kind)) return 'warning';
    return 'info';
  }
  // 線画SVGで重要度を区別する。絵文字ﾌｫﾝﾄがない端末でもｱｲｺﾝを表示。
  function severityIcon(level) {
    const xmlns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(xmlns, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('class', 'severity-svg severity-svg-' + level);
    svg.setAttribute('aria-hidden', 'true');
    const lines = level === 'warning'
      ? [['path', {d: 'M12 2 22 20H2z'}], ['path', {d: 'M12 8v5m0 3v1'}]]
      : [['circle', {cx:'12',cy:'12',r:'10'}], ['path', {d: level === 'critical' ? 'M7 12h10' : 'M12 10v7m0-11v1'}]];
    lines.forEach(([tag, attrs]) => {
      const p = document.createElementNS(xmlns, tag);
      Object.entries(attrs).forEach(([k,v]) => p.setAttribute(k,v));
      svg.append(p);
    });
    return svg;
  }
  function severityCount(level, count) {
    const n = element('span', null, 'severity-count severity-count-' + level);
    n.append(severityIcon(level), document.createTextNode(levels[level].label + ' '));
    const strong = element('b', String(count));
    n.append(strong, document.createTextNode('件'));
    return n;
  }
  function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text != null) node.textContent = String(text);
    if (className) node.className = className;
    return node;
  }
  let byPlan = new Map();
  let requestNo = 0;
  let pending = null;
  let lastRefreshAt = 0;
  window.planningIssueSeverity = planId => byPlan.get(String(planId))?.level || null;
  window.planningIssueReason = planId => byPlan.get(String(planId))?.reasons.join(' / ') || '';

  // 読取APIの結果に合わせて色を変更し、編集中のﾌｫｰﾑは触らない。
  function updateGantt() {
    window.dispatchEvent(new Event('planning-issue-levels-updated'));
  }
  function item(issue) {
    const level = severity(issue), data = levels[level];
    const row = element('div', null, 'planning-notice planning-notice-' + level);
    const icon = element('span', null, 'planning-notice-icon');
    icon.append(severityIcon(level));
    icon.setAttribute('aria-label', data.label); icon.title = data.label;
    const text = element('div', null, 'planning-notice-text');
    const headline = element('strong', data.label + '：' + (issue.type || '計画を確認'));
    const detail = element('span', [issue.machine, issue.name, issue.detail].filter(Boolean).join(' ／ '));
    text.append(headline, detail);
    const link = element('a', issue.plan_id ? '該当計画へ' : '実績を確認');
    link.href = ctx + (issue.plan_id ? '/Plans?focus=' + encodeURIComponent(issue.plan_id) : '/Plans#planning-monitor');
    link.className = 'planning-notice-link';
    if (!issue.plan_id) link.addEventListener('click', event => {
      const panel = document.getElementById('planning-monitor');
      if (panel) { event.preventDefault(); panel.open = true; panel.scrollIntoView({behavior:'smooth',block:'start'}); }
    });
    // 同一画面では直接ｼﾞｬﾝﾌﾟする。対象期間外の計画は従来のfocus経由で探す。
    if (issue.plan_id) link.addEventListener('click', event => {
      const row = document.querySelector('#gantt [data-row-id="' + CSS.escape(String(issue.plan_id)) + '"]');
      if (row) {
        event.preventDefault(); row.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'smooth' });
        row.classList.add('gantt-jump-focus');
        window.setTimeout(() => row.classList.remove('gantt-jump-focus'), 1700);
      }
    });
    row.append(icon, text, link);
    return row;
  }
  function render(issues) {
    const sorted = issues.slice().sort((a, b) => levels[severity(b)].rank - levels[severity(a)].rank);
    const counts = {critical: 0, warning: 0, info: 0};
    const marked = new Map();
    for (const issue of sorted) {
      const level = severity(issue); counts[level]++;
      if (!issue.plan_id) continue;
      const key = String(issue.plan_id), previous = marked.get(key);
      if (!previous || levels[level].rank > levels[previous.level].rank)
        marked.set(key, { level, reasons: [] });
      marked.get(key).reasons.push((issue.type || '確認') + '：' + (issue.detail || '内容を確認'));
    }
    // API由来の警告に加え、ｶﾞﾝﾄ内の既存の設備重複警告も強調できるよう公開する。
    byPlan = marked;
    // 重大だけで表示枠を使い切らないよう、三種類を独立表示する。
    // 開閉状態はﾃﾞｰﾀ更新でも保持し、閉じた区分を勝手に再展開しない。
    summary.replaceChildren(severityCount('critical', counts.critical), severityCount('warning', counts.warning), severityCount('info', counts.info));
    const groups = [];
    for (const level of ['critical', 'warning', 'info']) {
      const meta = levels[level];
      const rows = sorted.filter(x => severity(x) === level);
      const section = element('details', null, 'planning-notice-group planning-notice-group-' + level);
      const previous = output.querySelector('.planning-notice-group-' + level);
      section.open = previous ? previous.open : false;
      const heading = element('summary', null, 'planning-notice-group-title');
      heading.append(severityIcon(level), document.createTextNode(`${meta.label} ${rows.length}件`));
      const list = element('div', null, 'planning-notice-group-list');
      if (!rows.length) list.append(element('p', meta.label + 'のお知らせはありません。', 'planning-notices-empty'));
      else {
        for (const issue of rows.slice(0, 250)) list.append(item(issue));
        if (rows.length > 250) list.append(element('p', '件数が多いため先頭250件を表示しています。対象を絞ってください。'));
      }
      section.append(heading, list); groups.push(section);
    }
    output.replaceChildren(...groups);
    host.dataset.severity = counts.critical ? 'critical' : counts.warning ? 'warning' : counts.info ? 'info' : 'normal';
    updateGantt();
  }
  async function refresh() {
    const current = ++requestNo;
    pending?.abort();
    const controller = new AbortController(); pending = controller;
    try {
      const response = await fetch(ctx + '/DecisionCenter?action=issues', {
        credentials: 'same-origin', headers: { Accept: 'application/json' }, signal: controller.signal
      });
      if (response.redirected) throw Error('ﾛｸﾞｲﾝ期限切れ');
      const values = await response.json();
      if (!response.ok || !Array.isArray(values)) throw Error(values?.error || '警告ﾃﾞｰﾀの形式を確認してください。');
      if (current !== requestNo) return;
      render(values);
    } catch (error) {
      if (current !== requestNo || error.name === 'AbortError') return;
      // 取得失敗時は過去の結果を正常として残さない。色づけはｶﾞﾝﾄの既存警告のみを利用する。
      byPlan = new Map(); updateGantt();
      host.dataset.severity = 'warning';
      const errorNotice = element('span', null, 'severity-count severity-count-critical');
      errorNotice.append(severityIcon('critical'), document.createTextNode('お知らせの取得に失敗'));
      summary.replaceChildren(errorNotice);
      output.replaceChildren(element('div', '⚠ お知らせを取得できません：' + error.message + '。DB接続と追加ﾃｰﾌﾞﾙを確認してください。', 'planning-notices-error'));
    } finally {
      if (current === requestNo) { pending = null; lastRefreshAt = Date.now(); }
    }
  }
  window.addEventListener('planning-board-reloaded', refresh);
  // ﾎﾞﾀﾝ不要の自動更新。非表示ﾀﾌﾞでは通信を抑制し、復帰時に必要なら再取得する。
  // 編集途中の計画ﾃﾞｰﾀには触れず、重大・注意・確認のお知らせだけ更新する。
  const refreshIfStale = () => {
    if (!document.hidden && Date.now() - lastRefreshAt >= 60000 && !pending) refresh();
  };
  setInterval(refreshIfStale, 30000);
  document.addEventListener('visibilitychange', refreshIfStale);
  window.addEventListener('focus', refreshIfStale);
  refresh();
})();
