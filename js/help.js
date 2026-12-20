/* ﾍﾙﾌﾟ専用。検索・目次・開閉のみ。計画・DB・画面の入力値は変更しない。 */
(() => {
  'use strict';
  const dialog = document.getElementById('help-dialog');
  let opener = null;
  const normalize = value => String(value || '').normalize('NFKC').toLocaleLowerCase('ja').trim();
  const $ = (root, selector) => root.querySelector(selector);
  const topics = guide => [...guide.querySelectorAll('[data-help-topic]')];

  function search(guide) {
    const query = normalize($(guide,'.help-search')?.value);
    let count = 0;
    for (const topic of topics(guide)) {
      const matches = !query || normalize(topic.textContent).includes(query);
      topic.hidden = !matches;
      if (query && matches) topic.open = true;
      if (matches) count++;
      const navButton = $(guide, '.help-toc-button[data-topic="' + topic.dataset.helpTopic + '"]');
      if (navButton) navButton.hidden = !matches;
    }
    // 検索に一致しないｶﾃｺﾞﾘ見出しも畳み、不要な空白を作らない。
    for (const group of guide.querySelectorAll('.help-toc-section')) {
      group.hidden = ![...group.querySelectorAll('.help-toc-button')].some(button => !button.hidden);
    }
    const status = $(guide,'.help-count');
    if (status) status.textContent = count ? count + '項目の説明があります。' : '一致する説明がありません。別の言葉で検索してください。';
  }

  function focusTopic(guide, topic) {
    if (!topic) return;
    // 目次で選んだ項目だけを開き、長いｶﾞｲﾄﾞの縦方向の余白を減らす。
    for (const other of topics(guide)) if (other !== topic) other.open = false;
    topic.hidden = false;
    topic.open = true;
    const focus = topic.querySelector('summary');
    if (focus) {
      focus.focus({ preventScroll: true });
      topic.scrollIntoView({ block: 'start', behavior:'auto' });
    }
  }

  function showTopic(guide, name) {
    const input = $(guide,'.help-search');
    if (input) input.value = '';
    search(guide);
    let selected = null;
    for (const topic of topics(guide)) {
      topic.open = topic.dataset.helpTopic === name;
      if (topic.open) selected = topic;
    }
    if (selected) focusTopic(guide, selected);
  }

  function buildToc(guide) {
    const toc = $(guide, '.help-toc');
    if (!toc || toc.dataset.ready === 'true') return;
    toc.dataset.ready = 'true';
    const groups = new Map();
    for (const topic of topics(guide)) {
      const groupName = topic.dataset.helpGroup || 'その他';
      let section = groups.get(groupName);
      if (!section) {
        section = document.createElement('section');
        section.className = 'help-toc-section';
        const heading = document.createElement('h3');
        heading.textContent = groupName;
        section.append(heading);
        groups.set(groupName, section);
        toc.append(section);
      }
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'help-toc-button';
      button.dataset.topic = topic.dataset.helpTopic;
      button.dataset.appIcon = topic.dataset.helpIcon || 'help';
      button.textContent = topic.querySelector('summary')?.textContent?.trim() || '操作方法';
      button.addEventListener('click', () => {
        const input = $(guide,'.help-search');
        if (input) input.value = '';
        search(guide);
        focusTopic(guide, topic);
      });
      section.append(button);
    }
  }

  document.querySelectorAll('.help-guide').forEach(guide => {
    buildToc(guide);
    $(guide,'.help-search')?.addEventListener('input', () => search(guide));
    $(guide,'[data-help-expand]')?.addEventListener('click', () => {
      topics(guide).forEach(topic => { if (!topic.hidden) topic.open = true; });
    });
    $(guide,'[data-help-collapse]')?.addEventListener('click', () => {
      topics(guide).forEach(topic => { topic.open = false; });
    });
    $(guide,'[data-help-clear]')?.addEventListener('click', () => {
      const input = $(guide,'.help-search');
      if (input) input.value = '';
      search(guide);
      input?.focus();
    });
    search(guide);
  });

  // ﾀﾞｲｱﾛｸﾞを閉じても入力欄はそのまま。元のｶﾞｲﾄﾞ呼出し位置へﾌｫｰｶｽを戻す。
  document.addEventListener('click', event => {
    const button = event.target.closest('[data-help-open]');
    if (!button) return;
    if (!dialog) {
      const guide = document.querySelector('.help-guide');
      if (guide) showTopic(guide, button.dataset.helpOpen);
      return;
    }
    opener = button;
    if (!dialog.open) dialog.showModal();
    showTopic(dialog.querySelector('.help-guide'), button.dataset.helpOpen);
  });
  dialog?.querySelector('[data-help-close]')?.addEventListener('click', () => dialog.close());
  dialog?.addEventListener('close', () => {
    if (opener?.isConnected) opener.focus({ preventScroll: true });
  });
})();
