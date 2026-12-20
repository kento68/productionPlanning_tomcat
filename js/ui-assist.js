/* ==================================================
   ① 全画面共通の表示補助
   ・文字ｻｲｽﾞは端末内に保存。DBやﾕｰｻﾞｰ権限は変更しない。
   ・大きな文字でもﾌｫｰﾑの入力値を変換しない。
   ================================================== */
(() => {
  'use strict';

  const root = document.body;
  if (!root.classList.contains('app-page')) return;
  const textButton = document.getElementById('ui-text-scale');
  const preferenceKey = 'productionPlanning.ui.largeText.v1';

  const setLarge = large => {
    root.classList.toggle('ui-large-text', large);
    if (textButton) {
      textButton.setAttribute('aria-pressed', String(large));
      textButton.textContent = large ? '文字：標準に戻す' : '文字：大きく';
      textButton.title = large ? '標準の文字ｻｲｽﾞに戻します' : '画面の文字ｻｲｽﾞを大きくします';
    }
  };

  let large = false;
  try { large = window.localStorage.getItem(preferenceKey) === 'large'; }
  catch (_) { /* 保存できない環境では一時的な切替のみを使用 */ }
  setLarge(large);
  textButton?.addEventListener('click', () => {
    large = !root.classList.contains('ui-large-text');
    setLarge(large);
    try { window.localStorage.setItem(preferenceKey, large ? 'large' : 'standard'); }
    catch (_) { /* 権限がなくても現在の画面への反映を優先 */ }
  });

  /* ==================================================
     ② 必須項目の入力案内
     ・既存のHTML標準のrequired検証を尊重する。
     ・ｴﾗｰﾒｯｾｰｼﾞのみ補助表示し、保存処理は変えない。
     ================================================== */
  for (const form of document.querySelectorAll('form[data-validate], #quick-plan')) {
    form.addEventListener('invalid', event => {
      const target = event.target;
      if (!target || !target.matches('input,select,textarea')) return;
      // 最初の不正入力だけを案内し、入力欄のﾌｫｰｶｽと説明を一致させる。
      if (form.querySelector(':invalid') !== target) return;
      form.classList.add('ui-attempted');
      let guide = form.querySelector(':scope > .ui-validation-guide');
      if (!guide) {
        guide = document.createElement('p');
        guide.className = 'ui-validation-guide';
        guide.setAttribute('role', 'alert');
        form.prepend(guide);
      }
      const fieldLabel = target.closest('label');
      const label = fieldLabel?.querySelector('.editor-caption')?.textContent.trim()
        || fieldLabel?.textContent.trim().replace(/\s*必須\s*/g, '')
        || target.getAttribute('aria-label') || target.name || '入力項目';
      guide.textContent = `「${label}」を確認してください。未入力の必須項目や入力形式に誤りがあります。`;
    }, true);
    form.addEventListener('input', () => {
      if (form.classList.contains('ui-attempted') && !form.querySelector(':invalid')) {
        form.classList.remove('ui-attempted');
        form.querySelector(':scope > .ui-validation-guide')?.remove();
      }
    });
  }
})();
