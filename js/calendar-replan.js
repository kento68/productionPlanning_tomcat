/* 工場ｶﾚﾝﾀﾞｰ変更の影響を明示し、保護対象を除いた計画だけ確認後に適用する。 */
(() => {
  'use strict';
  const root = document.getElementById('calendar-replan-control');
  if (!root) return;
  const $ = id => document.getElementById(id);
  const url = document.body.dataset.context + '/CalendarReplan';
  let preview = null;
  const message = (text, error = false) => {
    $('calendar-replan-message').textContent = text;
    $('calendar-replan-message').classList.toggle('is-error', error);
  };
  function clear() {
    preview = null;
    $('calendar-replan-apply').hidden = true;
    $('calendar-replan-results').replaceChildren();
  }
  $('calendar-replan-date').addEventListener('change', clear);
  async function request(method, data) {
    const target = new URL(url, location.origin);
    const options = { credentials: 'same-origin', headers: { Accept: 'application/json' } };
    if (method === 'GET') target.searchParams.set('date', data.date);
    else {
      options.method = 'POST';
      options.headers['X-CSRF-Token'] = root.dataset.csrf;
      options.headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
      options.body = new URLSearchParams(data);
    }
    const response = await fetch(target, options);
    const result = await response.json();
    if (!response.ok) throw Error(result.error || '計画への適用に失敗しました。');
    return result;
  }
  $('calendar-replan-preview').addEventListener('click', async () => {
    clear();
    const date = $('calendar-replan-date').value;
    message('影響を確認しています…');
    try {
      const data = await request('GET', { date });
      preview = { date, fingerprint: data.fingerprint };
      const container = $('calendar-replan-results');
      const summary = document.createElement('p');
      summary.textContent = `変更案 ${data.changes.length}件 / 保護 ${data.protectedCount}件 / 計算不可 ${data.uncalculableCount}件 / 設備重複 ${data.overlapDetails.length}件`;
      container.append(summary);
      const list = document.createElement('div');
      list.className = 'calendar-replan-list';
      for (const row of data.changes) {
        const item = document.createElement('p');
        item.textContent = `${row.machine} / ${row.name || '計画'} (#${row.id})：${row.beforeStart} ～ ${row.beforeEnd} → ${row.afterStart} ～ ${row.afterEnd}`;
        list.append(item);
      }
      container.append(list);
      if (data.overlapDetails.length) {
        const warning = document.createElement('p');
        warning.className = 'is-error';
        warning.textContent = '設備重複の変更案があります。詳細: ' + data.overlapDetails.join(' / ');
        container.append(warning);
      }
      $('calendar-replan-apply').hidden = !data.changes.length;
      message(data.changes.length ? '変更案を確認し、適用してください。' : '保存日時を変更する計画はありません。');
    } catch (error) { clear(); message(error.message, true); }
  });
  $('calendar-replan-apply').addEventListener('click', async () => {
    if (!preview) return;
    const candidate = preview;
    $('calendar-replan-apply').disabled = true;
    try {
      const result = await request('POST', candidate);
      clear();
      message(`${result.changed}件の開始・完了日時を更新しました。保護対象 ${result.protectedCount}件は維持しました。`);
    } catch (error) { clear(); message(error.message, true); }
    finally { $('calendar-replan-apply').disabled = false; }
  });
})();
