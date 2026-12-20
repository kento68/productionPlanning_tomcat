/* 共通の線画ｱｲｺﾝ。外部ﾗｲﾌﾞﾗﾘ・通信を使わず、文字ﾗﾍﾞﾙと操作はそのまま保持する。 */
(() => {
  'use strict';
  const paths = {
    gantt: 'M4 3v18h17M8 6h8v3H8zM11 12h10v3H11zM7 18h7',
    clipboard: 'M8 4h8M9 2h6v4H9zM5 4H3v18h18V4h-2M7 11h10M7 15h10M7 19h7',
    item: 'M4 5h16v15H4zM8 5V3h8v2M8 10h8M8 14h8',
    layers: 'M12 3 2 8l10 5 10-5zM2 12l10 5 10-5M2 16l10 5 10-5',
    box: 'm3 7 9-4 9 4v10l-9 4-9-4zM3 7l9 4 9-4M12 11v10',
    stock: 'M3 21V8l9-5 9 5v13M7 21V11h10v10M7 15h10M7 19h10',
    calendar: 'M4 5h16v16H4zM8 3v4M16 3v4M4 10h16M8 14h2M14 14h2M8 18h2',
    holiday: 'M4 5h16v16H4zM8 3v4M16 3v4M4 10h16m4 6 3 3 5-6',
    machine: 'M3 21V10l6 3V7l6 4V3h4l2 18zM7 17h2M13 17h2',
    upload: 'M12 16V3m-5 5 5-5 5 5M4 15v6h16v-6',
    download: 'M12 3v13m-5-5 5 5 5-5M4 16v5h16v-5',
    settings: 'M4 6h16M4 12h16M4 18h16M8 3v6M16 9v6M10 15v6',
    search: 'M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14m5 12 6 6',
    plus: 'M12 4v16M4 12h16',
    edit: 'm4 16 12-12 4 4L8 20H4zM13 7l4 4',
    save: 'M4 3h13l4 4v14H3V3zM7 3v6h10V3M7 21v-8h10v8',
    check: 'm4 12 5 5L20 6',
    close: 'm6 6 12 12M18 6 6 18',
    back: 'm10 5-7 7 7 7M3 12h18',
    undo: 'M8 4 3 9l5 5M3 9h11a6 6 0 0 1 0 12',
    refresh: 'M20 8a8 8 0 0 0-14-3L3 8m0-5v5h5M4 16a8 8 0 0 0 14 3l3-3m0 5v-5h-5',
    help: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20M9 8a3 3 0 0 1 6 0c0 2-3 2-3 5M12 16v1',
    logout: 'M10 4H4v16h6M9 12h12m-5-5 5 5-5 5',
    copy: 'M8 8h13v13H8zM16 8V3H3v13h5',
    palette: 'M12 3a9 9 0 1 0 0 18h2a2 2 0 0 0 0-4h-1a2 2 0 0 1 0-4h2a5 5 0 0 0 0-10zM7 10h.01M10 7h.01M15 7h.01M18 10h.01',
    lock: 'M5 11h14v10H5zM8 11V7a4 4 0 0 1 8 0v4M12 15v3',
    clock: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18M12 7v5l3 2',
    link: 'M10 13a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-2 2M14 11a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l2-2',
    trash: 'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7M14 10v7',
    print: 'M6 8V3h12v5M6 17H3V8h18v9h-3M6 13h12v8H6z',
    history: 'M3 10a9 9 0 1 1 2 8M3 4v6h6M12 7v6l4 2',
    user: 'M12 3a4 4 0 1 0 0 8 4 4 0 0 0 0-8M4 21v-3a6 6 0 0 1 6-6h4a6 6 0 0 1 6 6v3',
    more: 'M5 11v2M12 11v2M19 11v2'
  };
  const routes = { DailyBoard: 'clipboard', Plans: 'gantt', Items: 'item', Components: 'layers', Materials: 'box', Stocks: 'stock', Weekly: 'calendar', Holidays: 'holiday', Machines: 'machine', Imports: 'upload', Admin: 'settings', Settings: 'settings', Help: 'help' };
  // 同じ名称の操作は全画面で同じ絵柄にする。業務ﾃﾞｰﾀの文字列は判定対象に含めない。
  const labels = new Map([
    ['使い方', 'help'], ['この画面の使い方', 'help'], ['入力方法', 'help'], ['連携の使い方', 'help'], ['確定・取消の説明', 'help'], ['ﾛｸﾞｱｳﾄ', 'logout'],
    ['検索', 'search'], ['検索・表示', 'search'], ['表示', 'search'], ['新規登録', 'plus'], ['計画を追加', 'plus'], ['編集', 'edit'], ['詳細', 'search'],
    ['CSV出力', 'download'], ['最新ﾃﾞｰﾀ', 'refresh'], ['ｶﾞﾝﾄ更新', 'refresh'], ['今日', 'calendar'], ['8日間を表示', 'calendar'],
    ['条件を保存', 'save'], ['条件を呼出', 'history'], ['直前操作を取り消す', 'undo'], ['材料必要量・不足確認', 'box'], ['既存ﾏｽﾀ・品目検索', 'search'],
    ['保存内容を確認', 'check'], ['変更案を確認', 'check'], ['この内容で確定', 'check'], ['編集に戻る', 'back'], ['一覧へ戻る', 'back'],
    ['保存（手動値を保持）', 'save'], ['互換計算して保存', 'save'], ['条件反映して保存', 'save'], ['選択した条件を反映', 'check'],
    ['複製して新規作成', 'copy'], ['複製', 'copy'], ['無効化', 'trash'], ['削除・無効化', 'trash'], ['閉じる', 'close'], ['選択解除', 'close'],
    ['作業表', 'clipboard'], ['印刷', 'print'], ['検証・ﾌﾟﾚﾋﾞｭｰ', 'search'], ['取込確定', 'upload'], ['共用ﾕｰｻﾞｰを確認', 'user'], ['詳細列の切替', 'settings']
  ].map(([label, icon]) => [label.normalize('NFKC'), icon]));
  function addIcon(target, name) {
    if (!target || !paths[name] || target.querySelector(':scope > .app-icon')) return;
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'app-icon');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('focusable', 'false');
    const path = document.createElementNS(svg.namespaceURI, 'path');
    path.setAttribute('d', paths[name]);
    svg.append(path);
    target.prepend(svg);
  }
  // 後から生成する工程表の右ｸﾘｯｸﾒﾆｭｰでも、同じ線画ｱｲｺﾝを再利用する。
  window.PlanningIcons = Object.freeze({ add: addIcon });
  function decorate(root) {
    const controls = [...root.querySelectorAll('button,a.button,td.nowrap a,.nav-context-help')];
    if (root.matches?.('button,a.button,td.nowrap a,.nav-context-help')) controls.push(root);
    for (const control of controls) addIcon(control, labels.get(control.textContent.trim().normalize('NFKC')));
  }
  for (const link of document.querySelectorAll('header nav > a')) {
    const route = new URL(link.href).pathname.split('/').pop();
    addIcon(link, routes[route]);
    if (link.getAttribute('aria-current') === 'page') addIcon(document.querySelector('main > h1'), routes[route]);
  }
  decorate(document);
  // ｶﾞｲﾄﾞの目次とﾄﾋﾟｯｸにも既存の線画ｱｲｺﾝを再利用する。
  for (const element of document.querySelectorAll('[data-app-icon]')) addIcon(element, element.dataset.appIcon);
  for (const topic of document.querySelectorAll('.help-guide [data-help-topic]')) {
    addIcon(topic.querySelector(':scope > summary'), topic.dataset.helpIcon);
  }
  addIcon(document.querySelector('#help-dialog .help-heading h2'), 'help');
  // 作業表のﾍﾟｰｼﾞﾀｲﾄﾙも、休日ｶﾚﾝﾀﾞｰ等と同じ共通線画ｱｲｺﾝで表示する。
  addIcon(document.querySelector('#daily-board .daily-page-title'), 'clipboard');
  addIcon(document.querySelector('.session-user'), 'user');
  addIcon(document.querySelector('.board-more > summary'), 'more');
  addIcon(document.querySelector('.filter-more > summary'), 'settings');
  // 計画一覧の見出しは他の折りたたみ行と同じ三角に統一。
  // 非同期更新された計画一覧の「編集」にも適用。SVG自身の追加は再処理しない。
  const table = document.querySelector('#board-table');
  if (table) new MutationObserver(records => {
    for (const record of records) for (const node of record.addedNodes) {
      if (node.nodeType === Node.ELEMENT_NODE && node.namespaceURI !== 'http://www.w3.org/2000/svg') decorate(node);
    }
  }).observe(table, { childList: true, subtree: true });
})();
