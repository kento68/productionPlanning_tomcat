/* 工場別ｶﾚﾝﾀﾞｰ設定の入力補助。DB保存前の正規化と週間時間の確認を行う。 */
(() => {
  'use strict';
  const form = document.getElementById('factory-calendar-form');
  if (!form) return;
  const list = document.getElementById('calendar-priority-list');
  const value = document.getElementById('calendar-priority-value');
  const total = document.getElementById('calendar-week-total');
  const syncOrder = () => { value.value = [...list.children].map(row => row.dataset.key).join(','); };
  list.addEventListener('click', event => {
    const button = event.target.closest('button[data-move]');
    if (!button) return;
    const row = button.closest('li');
    if (button.dataset.move === 'up' && row.previousElementSibling) list.insertBefore(row, row.previousElementSibling);
    if (button.dataset.move === 'down' && row.nextElementSibling) list.insertBefore(row.nextElementSibling, row);
    syncOrder();
  });
  let moving = null;
  list.addEventListener('dragstart', event => {
    moving = event.target.closest('li');
    if (!moving) return;
    event.dataTransfer.effectAllowed = 'move';
    event.dataTransfer.setData('text/plain', moving.dataset.key);
  });
  list.addEventListener('dragover', event => { if (moving && event.target.closest('li')) event.preventDefault(); });
  list.addEventListener('drop', event => {
    const target = event.target.closest('li');
    if (!moving || !target || moving === target) return;
    event.preventDefault(); list.insertBefore(moving, target); syncOrder(); moving = null;
  });
  list.addEventListener('dragend', () => { moving = null; });
  const minute = text => text === '24:00' ? 1440 : Number(text.slice(0, 2)) * 60 + Number(text.slice(3, 5));
  const valid = text => /^(?:[01]\d|2[0-3]):[0-5]\d$/.test(text) || text === '24:00';
  function parseRule(text) {
    const clean = text.trim().toUpperCase().replace(/\s+/g, '');
    if (clean === 'OFF' || clean === 'NONE') return [];
    return clean.split(',').map(section => {
      const pair = section.split('-');
      if (pair.length !== 2 || !valid(pair[0]) || !valid(pair[1]) || pair[0] === '24:00' || pair[0] === pair[1])
        throw Error('非稼働時間はHH:mm-HH:mm形式で指定してください。');
      const start = minute(pair[0]);
      let end = minute(pair[1]);
      if (end <= start) end += 1440;
      return [start, end];
    });
  }
  // 週の各分を一度だけ数え、複数枠と終日休日の重複控除を防ぐ。
  function weekly() {
    try {
      const blocked = new Uint8Array(10080);
      for (let day = 1; day <= 7; day++) {
        if (form.elements['holiday' + day].checked)
          blocked.fill(1, (day - 1) * 1440, day * 1440);
        if (!form.elements.nonworkEnabled.checked) continue;
        for (const [start, end] of parseRule(form.elements['nonwork' + day].value))
          for (let pos = (day - 1) * 1440 + start; pos < (day - 1) * 1440 + end; pos++)
            blocked[pos % 10080] = 1;
      }
      const off = blocked.reduce((sum, value) => sum + value, 0);
      total.textContent = `週間稼働 ${((10080 - off) / 60).toFixed(1)}時間 ／ 非稼働 ${(off / 60).toFixed(1)}時間`;
      total.classList.remove('is-error');
    } catch (error) { total.textContent = error.message; total.classList.add('is-error'); }
  }
  form.addEventListener('input', weekly);
  form.addEventListener('change', weekly);
  form.addEventListener('submit', event => {
    try {
      for (let day = 1; day <= 7; day++) {
        const input = form.elements['nonwork' + day];
        input.value = input.value.trim().toUpperCase().replace(/\s+/g, '');
        parseRule(input.value);
      }
      syncOrder();
    } catch (error) { event.preventDefault(); total.textContent = error.message; total.classList.add('is-error'); }
  });
  document.getElementById('calendar-reset')?.addEventListener('click', () => {
    ['00:00-08:30','06:30-08:30','06:30-08:30','06:30-08:30','06:30-08:30','06:30-24:00','NONE']
      .forEach((text, index) => { form.elements['nonwork' + (index + 1)].value = text; });
    for (let day = 1; day <= 7; day++) form.elements['holiday' + day].checked = day === 7;
    form.elements.nonworkEnabled.checked = true;
    [['dayStart','08:30'],['dayEnd','17:30'],['nightStart','19:30'],['nightEnd','04:30']]
      .forEach(([name, text]) => { form.elements[name].value = text; });
    ['DAY','PLAN','MACHINE','FACTORY'].forEach(key => list.append(list.querySelector(`[data-key="${key}"]`)));
    syncOrder(); weekly();
  });
  weekly();
})();
