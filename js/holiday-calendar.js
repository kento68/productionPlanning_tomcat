/* 休日をﾜﾝﾀｯﾁで登録/解除。失敗時はDBの状態を再取得し、表示を推測で確定しない。 */
(() => {
  'use strict';
  const root = document.getElementById('holiday-calendar');
  if (!root) return;
  const $ = id => document.getElementById(id);
  const ctx = document.body.dataset.context;
  const canEdit = root.dataset.canEdit === 'true';
  const today = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Tokyo' }).format(new Date());
  let month = today().slice(0, 7), days = new Map(), calendarDays = new Map(), selectedDay = null,
    rangeMode = false,
    busy = false, requestSeq = 0,
    csvToken = null, csvChanged = 0;
  const japaneseMonth = value => `${Number(value.slice(0, 4))}年${Number(value.slice(5, 7))}月`;
  const startOfMonth = (value, delta) => {
    const y = Number(value.slice(0, 4)), m = Number(value.slice(5, 7));
    return new Date(Date.UTC(y, m - 1 + delta, 1)).toISOString().slice(0, 7);
  };
  function note(text, failed = false) {
    $('holiday-message').textContent = text;
    $('holiday-message').classList.toggle('is-error', failed);
  }
  // ==================================================
  // CSV操作の結果を開いているﾊﾟﾈﾙ内にも表示する。
  // 画面下部までｽｸﾛｰﾙせずに成功・失敗を確認できるようにする。
  // ==================================================
  function csvNote(text, failed = false) {
    note(text, failed);
    const feedback = $('holiday-csv-feedback');
    if (feedback) {
      feedback.textContent = text;
      feedback.hidden = false;
      feedback.classList.toggle('is-error', failed);
    }
  }
  // 一括処理中はﾎﾞﾀﾝを無効化し、連続ｸﾘｯｸによる二重登録を防ぐ。
  function controls() {
    root.querySelectorAll('button').forEach(button => { button.disabled = busy; });
    if ($('holiday-csv-commit')) $('holiday-csv-commit').disabled = busy || !csvToken || csvChanged === 0;
  }
  // 休日の保存は既存APIを利用する。表示だけを変更して確定した扱いにはしない。
  async function api(params, post = false) {
    const url = new URL(ctx + '/HolidayCalendar', location.origin);
    const options = { credentials: 'same-origin', headers: { Accept: 'application/json' } };
    if (post) {
      options.method = 'POST';
      options.headers['X-CSRF-Token'] = root.dataset.csrf;
      options.headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
      options.body = new URLSearchParams(params);
    } else for (const [k, v] of Object.entries(params)) url.searchParams.set(k, v);
    const response = await fetch(url, options);
    let data;
    try { data = await response.json(); } catch { throw Error('認証状態または通信を確認し、画面を再読込してください。'); }
    if (!response.ok || response.redirected) throw Error(data.error || '休日ﾃﾞｰﾀの取得・保存に失敗しました。');
    return data;
  }
  // 休日登録時、未着手の後続計画はDBﾄﾗﾝｻﾞｸｼｮﾝで繰り下げられる。
  // 影響一覧は固定済み・着手済みなど自動移動できない計画の確認にも利用する。
  async function inspectPlans(date) {
    const results = $('holiday-impact-results');
    if (!results || !date) return;
    results.textContent = '影響する計画を確認しています…';
    try {
      const url = new URL(ctx + '/Planning', location.origin);
      url.searchParams.set('action', 'holidayImpacts'); url.searchParams.set('date', date);
      const reply = await fetch(url, { credentials: 'same-origin', headers: { Accept: 'application/json' } });
      const data = await reply.json();
      if (!reply.ok) throw Error(data.error || '影響計画を取得できませんでした。');
      const rows = data.rows || [];
      const list = document.createDocumentFragment();
      // 表示上限と自動再計算の対象外件数を示し、影響確認の取りこぼしを防ぐ。
      const summary = document.createElement('p');
      summary.textContent = `対象 ${data.total || 0}件（表示 ${rows.length}件）` +
        (data.truncated ? '。300件を超えるため、残りは表示されていません。' : '。') +
        ` 付帯作業 ${data.excludedAuxiliary || 0}件、連続運転 ${data.excludedContinuous || 0}件は再計算対象外です。`;
      list.append(summary);
      if (!rows.length) {
        const item = document.createElement('p'); item.textContent = '該当する計画はありません。'; list.append(item);
      }
      for (const item of rows) {
        const row = document.createElement('div'); row.className = 'holiday-impact-result';
        const title = document.createElement('span');
        title.textContent = `${item.machine || '設備未設定'} / ${item.name || '計画'}：` +
          `現在の終了 ${item.oldEnd || '未設定'} / 変更案 ${item.suggestedEnd || '要確認'} / ${item.reason || ''}`;
        const link = document.createElement('a'); link.className = 'button';
        link.href = ctx + '/Plans?detail=' + encodeURIComponent(item.id);
        link.textContent = item.eligible ? '計画を確認・編集' : '計画を確認';
        row.append(title, link); list.append(row);
      }
      results.replaceChildren(list);
    } catch (error) { results.textContent = error.message; }
  }
  function selectImpactDate(date) {
    const input = $('holiday-impact-date');
    if (input) input.value = date;
    const panel = $('holiday-plan-impact-panel');
    if (panel) panel.open = true;
    inspectPlans(date);
  }
  $('holiday-impact-check')?.addEventListener('click', () => inspectPlans($('holiday-impact-date')?.value));
  // 日付ﾎﾞﾀﾝは当日だけ、期間ﾎﾞﾀﾝは連続した開始日～終了日だけを編集する。
  function showRangeFields(show) {
    rangeMode = show;
    $('holiday-range-fields').hidden = !show;
    $('holiday-day-start').required = show;
    $('holiday-day-end').required = show;
    $('holiday-day-error').hidden = true;
  }
  function updateStopControls() {
    const partial = $('holiday-day-mode').value === 'PARTIAL';
    $('holiday-partial-fields').hidden = !partial;
    for (const [id, active] of [
      ['holiday-preset-day', partial && $('holiday-day-shift').checked],
      ['holiday-preset-night', partial && $('holiday-night-shift').checked],
      ['holiday-preset-custom', partial && Boolean($('holiday-custom-time').value.trim())]
    ]) {
      $(id).setAttribute('aria-pressed', String(active));
    }
  }
  // 日付を選んで停止区分を編集する。保存前はDB上の計画日時に触れない。
  function editDay(date) {
    const dialog = $('holiday-day-editor');
    if (!dialog || busy) return;
    selectedDay = date;
    showRangeFields(false);
    const current = calendarDays.get(date);
    $('holiday-day-title').textContent = `${date} の休日・停止時間`;
    $('holiday-day-mode').value = current?.mode || 'STANDARD';
    $('holiday-day-shift').checked = Boolean(current?.stops?.some(stop => stop.type === 'DAY'));
    $('holiday-night-shift').checked = Boolean(current?.stops?.some(stop => stop.type === 'NIGHT'));
    $('holiday-custom-time').value = (current?.stops || []).filter(stop => stop.type === 'CUSTOM')
      .map(stop => `${stop.start.slice(11, 16)}-${stop.end.slice(11, 16)}`).join(',');
    $('holiday-day-reason').value = current?.reason || current?.stops?.[0]?.reason || '';
    updateStopControls();
    dialog.showModal();
  }
  $('holiday-range-open')?.addEventListener('click', () => {
    if (busy) return;
    selectedDay = null;
    showRangeFields(true);
    $('holiday-day-start').value = '';
    $('holiday-day-end').value = '';
    $('holiday-day-title').textContent = '期間の休日・停止時間';
    $('holiday-day-mode').value = 'HOLIDAY';
    $('holiday-day-shift').checked = false;
    $('holiday-night-shift').checked = false;
    $('holiday-custom-time').value = '';
    $('holiday-day-reason').value = '';
    updateStopControls();
    $('holiday-day-editor').showModal();
  });
  $('holiday-day-mode')?.addEventListener('change', updateStopControls);
  for (const [buttonId, checkId] of [['holiday-preset-day', 'holiday-day-shift'],
    ['holiday-preset-night', 'holiday-night-shift']]) {
    $(buttonId)?.addEventListener('click', () => {
      $('holiday-day-mode').value = 'PARTIAL';
      $(checkId).checked = !$(checkId).checked;
      updateStopControls();
    });
  }
  $('holiday-preset-custom')?.addEventListener('click', () => {
    $('holiday-day-mode').value = 'PARTIAL';
    updateStopControls();
    $('holiday-custom-time').focus();
  });
  for (const id of ['holiday-day-shift', 'holiday-night-shift', 'holiday-custom-time'])
    $(id)?.addEventListener('input', updateStopControls);
  $('holiday-day-cancel')?.addEventListener('click', () => $('holiday-day-editor').close());
  $('holiday-day-form')?.addEventListener('submit', async event => {
    event.preventDefault();
    const targetDay = rangeMode ? $('holiday-day-start').value : selectedDay;
    const endDay = rangeMode ? $('holiday-day-end').value : targetDay;
    if (!targetDay || !endDay || busy) return;
    if (endDay < targetDay) {
      $('holiday-day-error').textContent = '終了日は開始日以降を指定してください。';
      $('holiday-day-error').hidden = false;
      return;
    }
    busy = true; controls();
    try {
      const result = await api({ action: rangeMode ? 'setRange' : 'setDay', date: targetDay,
        ...(rangeMode ? { endDate: endDay } : {}),
        mode: $('holiday-day-mode').value,
        dayStop: $('holiday-day-shift').checked ? '1' : '0', nightStop: $('holiday-night-shift').checked ? '1' : '0',
        custom: $('holiday-custom-time').value.trim(), reason: $('holiday-day-reason').value.trim() }, true);
      $('holiday-day-editor').close();
      note(result.message); window.dispatchEvent(new Event('holiday-calendar-changed'));
      const refreshed = await api({ month });
      days = new Map(refreshed.holidays.map(d => [d.date, d]));
      calendarDays = new Map((refreshed.calendarDays || []).map(d => [d.date, d]));
      render(); selectImpactDate(targetDay);
    } catch (error) {
      $('holiday-day-error').textContent = error.message;
      $('holiday-day-error').hidden = false;
      note(error.message, true);
    }
    finally { busy = false; controls(); }
  });
  // 部分停止は保存された停止区分で左右を塗る。任意時間は当日0～24時の位置に細い帯で示す。
  // 翌日跨ぎの帯は当日の24時で止め、ﾂｰﾙﾁｯﾌﾟに翌日の終了時刻を明記する。
  function stopDescription(stop) {
    const kind = { DAY: '日勤', NIGHT: '夜勤', CUSTOM: '任意' }[stop.type] || '停止';
    const overnight = stop.end.slice(0, 10) !== stop.start.slice(0, 10);
    return `${kind} ${stop.start.slice(11, 16)}～${overnight ? '翌日 ' : ''}${stop.end.slice(11, 16)}`;
  }
  function customTimeBar(stops, date) {
    const track = document.createElement('span');
    track.className = 'holiday-cal-custom-track';
    track.setAttribute('aria-hidden', 'true');
    for (const stop of stops) {
      if (stop.type !== 'CUSTOM' || stop.start.slice(0, 10) !== date) continue;
      const start = Number(stop.start.slice(11, 13)) * 60 + Number(stop.start.slice(14, 16));
      const end = stop.end.slice(0, 10) === date
        ? Number(stop.end.slice(11, 13)) * 60 + Number(stop.end.slice(14, 16)) : 1440;
      if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) continue;
      const segment = document.createElement('span');
      segment.className = 'holiday-cal-custom-segment';
      segment.style.left = `${start / 1440 * 100}%`;
      segment.style.width = `${(end - start) / 1440 * 100}%`;
      track.append(segment);
      if (stop.end.slice(0, 10) !== date) track.classList.add('continues-next-day');
    }
    return track;
  }
  function render() {
    $('holiday-month-title').textContent = japaneseMonth(month);
    const year = Number(month.slice(0, 4)), m = Number(month.slice(5, 7));
    const count = new Date(Date.UTC(year, m, 0)).getUTCDate();
    const offset = (new Date(Date.UTC(year, m - 1, 1)).getUTCDay() + 6) % 7;
    const grid = $('holiday-grid');
    grid.replaceChildren();
    for (const weekday of ['月', '火', '水', '木', '金', '土', '日']) {
      const head = document.createElement('span'); head.className = 'holiday-cal-weekday';
      head.textContent = weekday; grid.append(head);
    }
    for (let i = 0; i < offset; i++) {
      const spacer = document.createElement('span'); spacer.className = 'holiday-cal-pad';
      spacer.setAttribute('aria-hidden', 'true'); grid.append(spacer);
    }
    for (let i = 1; i <= count; i++) {
      const date = month + '-' + String(i).padStart(2, '0');
      const saved = days.get(date), calendarDay = calendarDays.get(date),
        mode = calendarDay?.mode || (saved ? 'HOLIDAY' : 'STANDARD'),
        holiday = mode === 'HOLIDAY' || mode === 'STANDARD' && Boolean(calendarDay?.standardHoliday),
        stops = mode === 'PARTIAL' && Array.isArray(calendarDay?.stops) ? calendarDay.stops : [],
        dayStop = stops.some(stop => stop.type === 'DAY'),
        nightStop = stops.some(stop => stop.type === 'NIGHT'),
        customStop = stops.some(stop => stop.type === 'CUSTOM'),
        weekday = (offset + i - 1) % 7;
      const cell = document.createElement('button'); cell.type = 'button';
      cell.className = 'holiday-cal-day' + (holiday ? ' is-holiday' : '') +
        (mode === 'PARTIAL' ? ' is-partial' : '') + (mode === 'WORKDAY' ? ' is-workday' : '') +
        (dayStop ? ' has-day-stop' : '') + (nightStop ? ' has-night-stop' : '') +
        (customStop ? ' has-custom-stop' : '') +
        (weekday >= 5 ? ' is-weekend' : '') + (date === today() ? ' is-today' : '');
      cell.setAttribute('aria-pressed', String(holiday));
      const stopSummary = stops.map(stopDescription).join('、');
      const status = mode === 'PARTIAL' ? `部分停止（${stopSummary || '時間を確認'}）` :
        holiday ? '終日休日' : mode === 'WORKDAY' ? '休日出勤・稼働日' : '標準稼働日';
      cell.setAttribute('aria-label', `${date} ${status}${saved?.label ? ' ' + saved.label : ''}`);
      cell.title = `${date}：${status}（ｸﾘｯｸで編集）`;
      const number = document.createElement('strong'); number.textContent = String(i);
      const label = document.createElement('small'); label.textContent = mode === 'PARTIAL'
        ? [dayStop ? '日勤' : '', nightStop ? '夜勤' : '', customStop ? '任意' : ''].filter(Boolean).join('・') + '停止' :
        holiday ? '終日休日' : mode === 'WORKDAY' ? '稼働日' : '標準';
      cell.append(number, label);
      if (customStop) cell.append(customTimeBar(stops, date));
      if (!canEdit) { cell.disabled = true; cell.title = '休日の変更は管理者が行えます。'; }
      else cell.addEventListener('click', () => editDay(date));
      grid.append(cell);
    }
    const fullCount=[...calendarDays.values()].filter(day => day.mode === 'HOLIDAY' ||
      day.mode === 'STANDARD' && day.standardHoliday).length;
    const partialCount=[...calendarDays.values()].filter(day => day.mode === 'PARTIAL').length;
    $('holiday-count').textContent = `終日休日：${fullCount}日 ／ 部分停止：${partialCount}日`;
    controls();
  }
  async function load() {
    const sequence = ++requestSeq, expectedMonth = month;
    note('休日を読み込んでいます…');
    try {
      const result = await api({ month: expectedMonth });
      if (sequence !== requestSeq || month !== expectedMonth) return;
      days = new Map(result.holidays.map(d => [d.date, d]));
      calendarDays = new Map((result.calendarDays || []).map(d => [d.date, d]));
      render(); note(`${japaneseMonth(month)}の工場ｶﾚﾝﾀﾞｰを表示しています。`);
    } catch (error) { if (sequence === requestSeq) note(error.message, true); }
  }
  async function toggle(date, old) {
    if (busy || !canEdit) return;
    busy = true; const existing = days.get(date);
    if (old) days.delete(date);
    else days.set(date, { date, label: 'ｶﾚﾝﾀﾞｰ登録' });
    render(); note(`${date} の${old ? '休日解除' : '休日登録'}を保存しています…`);
    try {
      const result = await api({ action: 'set', date, holiday: old ? '0' : '1', expected: old ? '1' : '0' }, true);
      note(result.message);
      window.dispatchEvent(new Event('holiday-calendar-changed'));
      selectImpactDate(date);
    } catch (error) {
      if (old) days.set(date, existing); else days.delete(date);
      note(error.message, true);
    } finally { busy = false; render(); }
  }
  async function bulk(pattern) {
    if (busy || !canEdit) return;
    if (pattern === 'clear' && !confirm(`${japaneseMonth(month)}に登録した休日をすべて解除します。よろしいですか？`)) return;
    busy = true; controls(); note(`${japaneseMonth(month)}の休日を更新しています…`);
    try {
      const result = await api({ action: 'bulk', month, pattern }, true);
      note(result.message);
      window.dispatchEvent(new Event('holiday-calendar-changed'));
      // 一括登録は日付ごとに影響が違うため、対象月の初日を初期値として利用者が日付を選ぶ。
      selectImpactDate(month + '-01');
      const monthOfOperation = month;
      const newData = await api({ month: monthOfOperation });
      if (month === monthOfOperation) {
        days = new Map(newData.holidays.map(d => [d.date, d]));
        calendarDays = new Map((newData.calendarDays || []).map(d => [d.date, d]));
      }
    } catch (error) { note(error.message, true); }
    finally { busy = false; render(); }
  }
  function go(delta) {
    if (busy) return;
    const next = startOfMonth(month, delta);
    if (Number(next.slice(0, 4)) < 2000 || Number(next.slice(0, 4)) > 2100) return;
    month = next; days = new Map(); render(); load();
  }
  // CSVﾌｧｲﾙはｻｰﾊﾞｰ側で解析し、差分を表示してから別ﾘｸｴｽﾄで確定する。
  function clearCsvPreview() {
    csvToken = null; csvChanged = 0;
    if ($('holiday-csv-result')) $('holiday-csv-result').hidden = true;
    controls();
  }
  function fileName(disposition) {
    return disposition.match(/filename="?([^";]+)"?/i)?.[1] || 'holiday_calendar.csv';
  }
  async function exportCsv() {
    if (busy) return;
    busy = true; controls();
    csvNote(month.slice(0, 4) + '年の休日CSVを保存しています…');
    try {
      const url = new URL(ctx + '/HolidayCalendar', location.origin);
      url.searchParams.set('action', 'exportCsv'); url.searchParams.set('year', month.slice(0, 4));
      const result = await fetch(url, { credentials: 'same-origin' });
      if (result.redirected) throw Error('ﾛｸﾞｲﾝの有効期限が切れました。再ﾛｸﾞｲﾝしてください。');
      if (!result.ok) {        
let info = {}; try { info = await result.json(); } catch { }
        throw Error(info.error || '休日CSVを出力できませんでした。');      
}
      const blob = await result.blob(), href = URL.createObjectURL(blob);
      const a = document.createElement('a'); a.href = href; a.download = fileName(result.headers.get('Content-Disposition') || '');
      document.body.append(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(href), 60000);
      csvNote(month.slice(0, 4) + '年のCSVをｻｰﾊﾞｰ保存先に保存し、ﾀﾞｳﾝﾛｰﾄﾞしました。');
    } catch (error) { csvNote(error.message, true); } finally { busy = false; controls(); }
  }
  async function previewCsv() {
    if (busy) return;
    const file = $('holiday-csv-file')?.files?.[0];
    if (!file) { csvNote('取り込むCSVﾌｧｲﾙを選択してください。', true); return; }
    if (file.size > 2_000_000) { csvNote('CSVは2MB以内にしてください。', true); return; }
    busy = true; clearCsvPreview(); controls(); csvNote('CSV内容とDBの差分を照合しています…');
    try {
      const form = new FormData(); form.append('action', 'previewCsv'); form.append('file', file);
      form.append('charset', $('holiday-csv-charset').value);
      const result = await fetch(ctx + '/HolidayCalendar', {
        method: 'POST', credentials: 'same-origin', headers: { 'X-CSRF-Token': root.dataset.csrf, Accept: 'application/json' }, body: form
      });
      if (result.redirected) throw Error('ﾛｸﾞｲﾝの有効期限が切れました。再ﾛｸﾞｲﾝしてください。');
      let data; try { data = await result.json(); } catch { throw Error('応答を読み取れません。ﾛｸﾞｲﾝ状態を確認してください。'); }
      if (!result.ok) throw Error(data.error || 'CSVを確認できませんでした。');
      csvToken = data.token; csvChanged = data.additions + data.removals + data.renames;
      $('holiday-csv-summary').textContent = data.detailed
        ? `${data.days}日を確認：変更 ${csvChanged}日／変更なし ${data.unchanged}日。${data.changes.length < csvChanged ? '先頭80件を表示。' : ''}`
        : `${data.days}日を確認：休日登録 ${data.additions}日／解除 ${data.removals}日／名称変更 ${data.renames}日／変更なし ${data.unchanged}日。${data.changes.length < csvChanged ? '先頭80件を表示。' : ''}`;
      const table = $('holiday-csv-changes'); table.replaceChildren();
      if (!data.changes.length) {        
const row = document.createElement('tr'), cell = document.createElement('td');
        cell.colSpan = 4; cell.textContent = '変更はありません。'; row.append(cell); table.append(row);      
}
      for (const change of data.changes) {        
const row = document.createElement('tr');
        for (const key of ['date', 'operation', 'before', 'after']) { const cell = document.createElement('td'); cell.textContent = change[key]; row.append(cell); }
        table.append(row);
      }
      $('holiday-csv-result').hidden = false;
      csvNote(csvChanged ? `${csvChanged}日分の変更候補があります。内容を確認して確定してください。` : 'CSVと現在の休日設定は一致しています。');
    } catch (error) { clearCsvPreview(); csvNote(error.message, true); } finally { busy = false; controls(); }
  }
  async function commitCsv() {
    if (busy || !csvToken || csvChanged === 0) return;
    if (!confirm(`CSVの変更 ${csvChanged}件を休日ｶﾚﾝﾀﾞｰに反映します。よろしいですか？`)) return;
    busy = true; controls(); csvNote('CSVの休日設定を一括保存しています…');
    try {
      const data = await api({ action: 'commitCsv', token: csvToken }, true);
      clearCsvPreview(); $('holiday-csv-file').value = '';
      await load(); window.dispatchEvent(new Event('holiday-calendar-changed'));
      csvNote(data.message + ' 休日変更の影響を確認してください。');
      selectImpactDate(month + '-01');
    } catch (error) { clearCsvPreview(); csvNote(error.message, true); }
    finally { busy = false; controls(); }
  }
  $('holiday-csv-export')?.addEventListener('click', exportCsv);
  $('holiday-csv-preview')?.addEventListener('click', previewCsv);
  $('holiday-csv-commit')?.addEventListener('click', commitCsv);
  $('holiday-csv-cancel')?.addEventListener('click', () => { clearCsvPreview(); csvNote('CSVの取込を中止しました。'); });
  $('holiday-csv-file')?.addEventListener('change', clearCsvPreview);
  $('holiday-csv-charset')?.addEventListener('change', clearCsvPreview);
  $('holiday-prev').addEventListener('click', () => go(-1));
  $('holiday-next').addEventListener('click', () => go(1));
  $('holiday-all-weekend')?.addEventListener('click', () => bulk('weekend'));
  $('holiday-only-sat')?.addEventListener('click', () => bulk('saturday'));
  $('holiday-only-sun')?.addEventListener('click', () => bulk('sunday'));
  $('holiday-clear')?.addEventListener('click', () => bulk('clear'));
  // 休日一覧は1分ごとに自動取得する。CSV取込確認中・登録中には再描画しない。
  let lastAutoCheck = 0;
  const autoRefreshCalendar = () => {
    if (document.hidden || busy || csvToken || root.querySelector('dialog[open]') ||
        Date.now() - lastAutoCheck < 60000) return;
    lastAutoCheck = Date.now();
    load();
  };
  setInterval(autoRefreshCalendar, 30000);
  document.addEventListener('visibilitychange', autoRefreshCalendar);
  window.addEventListener('focus', autoRefreshCalendar);
  lastAutoCheck = Date.now();
  render(); load();
})();
