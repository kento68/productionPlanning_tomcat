// 重要な操作ｴﾗｰはｱｲｺﾝ・見出し・対処方法を分けて表示。通常通知は呼出元で非表示。
window.PlanningAlert = (() => {
  const classify = text => {
    const value = String(text || '');
    const overlap = value.match(/同じ設備の予定と重なります（計画 #(\d+)）。(.*)/);
    return overlap
      ? { kind: 'warning', title: '設備の予定が重複しています', detail: '重複対象：計画 #' + overlap[1], action: overlap[2] }
      : { kind: 'error', title: '操作を完了できません', detail: value, action: '' };
  };
  function clear(area) {
    if (!area) return;
    area.replaceChildren();
    area.classList.remove('operation-alert', 'operation-alert-warning', 'operation-alert-error');
    area.hidden = true;
  }
  function render(area, text, options = {}) {
    if (!area) return;
    if (!text) { clear(area); return; }
    const data = classify(text);
    area.replaceChildren();
    area.classList.remove('operation-alert-warning', 'operation-alert-error');
    area.classList.add('operation-alert', 'operation-alert-' + data.kind);
    const icon = document.createElement('span');
    icon.className = 'operation-alert-icon'; icon.setAttribute('aria-hidden', 'true');
    icon.textContent = data.kind === 'warning' ? '⚠' : '!';
    const body = document.createElement('div'); body.className = 'operation-alert-body';
    const title = document.createElement('strong'); title.textContent = data.title;
    const detail = document.createElement('div'); detail.className = 'operation-alert-detail'; detail.textContent = data.detail;
    body.append(title, detail);
    if (data.action) { const action = document.createElement('div'); action.className = 'operation-alert-action'; action.textContent = '対応：' + data.action; body.append(action); }
    area.append(icon, body);
    if (options.dismissible) {
      const close = document.createElement('button'); close.type = 'button'; close.className = 'operation-alert-close'; close.textContent = '×'; close.setAttribute('aria-label', '警告を閉じる');
      close.addEventListener('click', () => clear(area)); area.append(close);
    }
    area.setAttribute('role', 'alert'); area.hidden = false;
  }
  return { classify, render, clear };
})();

/* form入力値は保存前に半角化する。最終的なﾁｪｯｸはServletでも同じ方針で実施する。 */
const normalize = value => value.replace(/[！-～]/g, c => String.fromCharCode(c.charCodeAt(0) - 0xFEE0)).replace(/　/g, ' ').trim().replace(/ +/g, ' ');
// 数値専用欄のみ対象。品番・手配No.・PIN等の識別子は変換しない。
window.PlanningNumbers = (() => {
  const specs = {
    required_quantity:[0,'0','999999999999'], order_quantity:[0,'0','999999999999'],
    cavities:[0,'1','10000'], cycle_seconds:[6,'0.000001','36000'],
    manual_hours:[6,'0','87600'], setup_hours:[6,'0','87600'],
    slot:[0,'1','4'], item_id:[0,'1','9223372036854775807'],
    factory_part_id:[0,'1','9223372036854775807'], parent_plan_id:[0,'1','9223372036854775807'],
    display_order:[0,'0','9223372036854775807'], unit_grams:[6,'0','999999999999.999999'],
    quantity_kg:[6,'-999999999999.999999','999999999999.999999'],
    cycle:[2,'0.01','36000'], cavity_count:[0,'1','10000'], clamping_force_ton:[3,'0','9999999.999']
  };
  function compact(raw) {
    const s=String(raw??'');
    if(!/^-?\d+(?:\.\d+)?$/.test(s)) return s;
    return s.includes('.')?s.replace(/0+$/,'').replace(/\.$/,''):s;
  }
  function scaled(s) {
    const negative=s.startsWith('-'); const [i,f='']=s.replace(/^-/, '').split('.');
    const n=BigInt(i)*1000000n+BigInt((f+'000000').slice(0,6)); return negative?-n:n;
  }
  function spec(input) {
    if(input.name==='manual_hours' && input.form?.elements.namedItem('work_type')?.value && input.form.elements.namedItem('work_type').value!=='生産') return [0,'1','168'];
    return specs[input.name];
  }
  function check(input) {
    const rule=spec(input);
    if(!rule || input.readOnly || input.disabled) return '';
    const [scale,min,max]=rule, s=compact(normalize(input.value));
    if(!s) return '';
    const fraction=s.split('.')[1]||'';
    if(!/^-?\d+(?:\.\d+)?$/.test(s)||s.length>64||fraction.length>scale||scaled(s)<scaled(min)||scaled(s)>scaled(max))
      return min+'～'+max+'の'+(scale===0?'整数':'数値（小数'+scale+'桁まで）')+'を入力してください。';
    input.value=s; return '';
  }
  function configure(input) {
    const rule=spec(input); if(!rule) return;
    input.inputMode=rule[0]===0?'numeric':'decimal';
    input.addEventListener('input',()=>input.setCustomValidity(''));
    input.addEventListener('change',()=>{const err=check(input);input.setCustomValidity(err);if(err)input.reportValidity();});
  }
  return {compact,check,configure,spec};
})();
document.querySelectorAll('form[data-validate] input[type=text]').forEach(input=>window.PlanningNumbers.configure(input));
document.querySelectorAll('form[data-validate]').forEach(form => {
  form.addEventListener('submit', event => {
    if (event.submitter?.value === 'delete') return;
    for (const input of form.querySelectorAll('input[type=text]')) {
      input.value = normalize(input.value);
      // 全角数値を半角化してから桁を検証する。HTMLのpatternを先に評価させない。
      const numericError=window.PlanningNumbers.check(input);
      if(numericError){ event.preventDefault();input.setCustomValidity(numericError);input.reportValidity();return; }
      if (/[<>"'`\\;&|\x00-\x1f\x7f]/.test(input.value)) {
        event.preventDefault();
        input.focus();
        alert('使用できない記号・制御文字が含まれています。');
        return;
      }
    }
  });
});
// 更新・削除・取込確定の意思を確認し、二重操作を抑止する。
document.querySelectorAll('[data-confirm]').forEach(button => button.addEventListener('click', event => {
  if (!confirm(button.dataset.confirm)) event.preventDefault();
}));
// 工程表と作業表は専用の印刷処理があるため、共通処理から二重起動しない。
document.querySelectorAll('[data-print]').forEach(button => button.addEventListener('click', () => {
  if (document.getElementById('planning-workbench') || document.getElementById('daily-board')) return;
  window.print();
}));
document.querySelectorAll('[data-page]').forEach(link => {
  const url = new URL(location.href);
  url.searchParams.set('page', link.dataset.page);
  link.href = url;
});
document.getElementById('master-choice')?.addEventListener('change', event => {
  document.querySelector('[name=item_id]').value = event.target.value;
});
document.getElementById('settings-toggle')?.addEventListener('click', () => document.body.classList.toggle('hide-settings'));
document.getElementById('schedule-new')?.addEventListener('click', () => document.querySelector('[name=from]').form.requestSubmit());
// 日付移動は表示だけを変更する。Excelの過去行消去処理は行わない。
document.querySelectorAll('[data-shift]').forEach(button => button.addEventListener('click', () => {
  // 工程表は日付窓だけを更新する。再読込と不要な計画取得を避ける。
  if (document.getElementById('planning-workbench') && window.planningGantt?.shift) {
    window.planningGantt.shift(button.dataset.shift);
    return;
  }
  // 従来の別画面用ﾅﾋﾞｹﾞｰｼｮﾝは挙動を変えない。
  const input = document.querySelector('[name=from]');
  if (!input) return;
  const date = new Date(input.value + 'T00:00:00Z'), step = button.dataset.shift;
  if (step.includes('month')) {
    const day = date.getUTCDate();
    date.setUTCDate(1);
    date.setUTCMonth(date.getUTCMonth() + (step[0] === '-' ? -1 : 1));
    const last = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate();
    date.setUTCDate(Math.min(day, last));
  } else date.setUTCDate(date.getUTCDate() + Number(step));
  input.value = date.toISOString().slice(0, 10);
  input.form.requestSubmit();
}));
const gantt = document.getElementById('gantt');
if (gantt) {
  const dayMs = 86400000;
  const STATUS_COLORS = Object.freeze({
    '停止中': '#C34D4D', '未着手': '#8CA3B5', '進行中': '#2672C8',
    '未完了': '#E6A23C', '完了': '#2F9465', '段取': '#9463BD'
  });
  const AUXILIARY_COLOR = '#808B96';
  const auxiliaryTypes = new Set(['型替え', '材料替え', '色替え', '清掃', '点検', 'その他']);
  const isAuxiliary = p => auxiliaryTypes.has(p.work_type);
  const validColor = value => /^#[0-9A-Fa-f]{6}$/.test(value || '');
  // 計画ﾊﾞｰは状態・作業種別の従来色を維持する。保存済みbar_colorは行背景だけに使う。
  const barColor = p => isAuxiliary(p) ? AUXILIARY_COLOR : (STATUS_COLORS[p.status] || '#8CA3B5');
  const make = (tag, cls, content) => {
    const node = document.createElement(tag); node.className = cls || '';
    if (content !== undefined) node.textContent = content;
    return node;
  };
  const datetime = (date, time = '00:00:00') => date ? Date.parse(date + 'T' + (time || '00:00:00') + 'Z') : NaN;
  const japaneseToday = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Tokyo' }).format(new Date());
  const dueDisplay = value => {const m=/^(\d{4})-(\d{2})-(\d{2})/.exec(String(value||''));return m?`${m[1]}/${Number(m[2])}/${Number(m[3])}`:'';};
  const formattedHour = date => new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Tokyo', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(date);
  const periodInput = document.querySelector('[name=from]');
  const ganttWindow = window.PlanningGanttWindow;
  const operatingToday = () => ganttWindow?.today() || japaneseToday();
  const statusLegend = document.getElementById('status-color-legend');
  if (statusLegend) {
    statusLegend.replaceChildren();
    for (const [key, color] of [...Object.entries(STATUS_COLORS), ['付帯作業（全6種類）', AUXILIARY_COLOR]]) {
      const label = make('span', 'status-color-key');
      const swatch = make('span', 'status-color-swatch');
      swatch.style.backgroundColor = color;
      swatch.setAttribute('aria-hidden', 'true');
      label.append(swatch, document.createTextNode(key)); statusLegend.append(label);
    }
  }
  let cached = null, cachedKey = null, drawing = 0, previousWidth = 0, pendingRequest = null;
  // 折りたたみ状態は工場ごとに分けて保存し、別工場の表示設定を混ぜない。
  const groupFoldKey = 'planning-group-fold:' + document.body.dataset.factory;
  // 備考の表示は利用者・工場単位で保存する。印刷時はCSSで全文を表示する。
  const remarksKey = 'planning-remarks-visible:' + document.body.dataset.factory + ':' +
    document.getElementById('planning-workbench')?.dataset.user;
  const remarksToggle = document.getElementById('gantt-show-remarks');
  const showRemarks = () => remarksToggle?.checked !== false;
  if (remarksToggle) {
    try { remarksToggle.checked = localStorage.getItem(remarksKey) !== 'false'; } catch (_) { /* 保存不可でも表示は継続 */ }
    remarksToggle.addEventListener('change', () => {
      try { localStorage.setItem(remarksKey, String(remarksToggle.checked)); } catch (_) { /* 現画面の設定だけ適用 */ }
      draw();
    });
  }
  const collapsedGroups = new Set((() => {
    try { return JSON.parse(sessionStorage.getItem(groupFoldKey) || '[]'); }
    catch (_) { return []; }
  })());
  const saveGroupFold = () => { try { sessionStorage.setItem(groupFoldKey, JSON.stringify([...collapsedGroups])); } catch (_) {} };
  let followNow = true, autoScrollLeft = null, lastClockDay = operatingToday(), lastClockSlot = null;
  const followNote = document.getElementById('gantt-auto-follow-note');
  const currentDateInput = document.getElementById('gantt-current-date');
  function setFollowNow(enabled) {
    followNow = enabled;
    if (!enabled) autoScrollLeft = null;
    if (followNote) {
      followNote.textContent = enabled ? '現在時刻に自動追従' : '手動表示中';
      followNote.classList.toggle('is-paused', !enabled);
    }
  }
  const holidayAdmin = document.getElementById('planning-workbench')?.dataset.holidayAdmin === 'true';
  const holidayModeButton = document.getElementById('gantt-holiday-toggle');
  const holidayNote = document.getElementById('holiday-gantt-note');
  let holidayEditMode = false, holidayBusy = false;
  // 休日追加時は変更可能な後続計画を自動修正済み。ここで残った影響も確認できる。
  const impactPanel = document.createElement('details');
  impactPanel.id = 'gantt-holiday-impact-panel';
  impactPanel.className = 'holiday-impact-panel planning-fold-row';
  impactPanel.innerHTML = '<summary>休日変更の影響と後続の補正案を確認</summary>';
  const impactList = document.createElement('div');
  impactList.className = 'holiday-impact-list';
  impactPanel.append(impactList);
  // 休日影響はｶﾞﾝﾄﾁｬｰﾄの下に固定し、通常時は折りたたむ。
  const impactSlot = document.getElementById('gantt-holiday-impact-slot');
  if (impactSlot) impactSlot.appendChild(impactPanel);
  else (document.querySelector('#planning-workbench .timeline-panel') || holidayNote)?.after(impactPanel);
  async function holidayImpacts(date) {
    const url = new URL(document.body.dataset.context + '/Planning', location.origin);
    url.searchParams.set('action','holidayImpacts'); url.searchParams.set('date',date);
    const response = await fetch(url, {headers:{Accept:'application/json'}});
    const data = await response.json();
    if (!response.ok) throw Error(data.error || '休日影響の取得に失敗しました。');
    const rows = data.rows || [];
    impactList.replaceChildren();
    // 初期・更新時とも自動展開しない。必要時は利用者がｸﾘｯｸして確認。
    // 300件を超えた場合も全件表示と誤認しないよう、対象外を含む件数を先に表示する。
    impactList.append(make('p','',`対象 ${data.total || 0}件（表示 ${rows.length}件）` +
      (data.truncated ? '。300件を超えるため、残りは表示されていません。' : '。') +
      ` 付帯作業 ${data.excludedAuxiliary || 0}件、連続運転 ${data.excludedContinuous || 0}件は再計算対象外です。`));
    if (!rows.length) {
      impactList.append(make('p','',date + ' に関係する計画はありません。')); return;
    }
    for (const item of rows) {
      const line = make('div','holiday-impact-item');
      line.append(make('span','',item.machine+' / '+item.name+' / 以前の完了 '+item.oldEnd+
        ' / '+(item.suggestedEnd ? '変更案 '+item.suggestedEnd : '')+' / '+item.reason));
      if (item.eligible && item.suggestedEnd &&
          (item.oldStart !== item.suggestedStart || item.oldEnd !== item.suggestedEnd)) {
        const button = make('button','','後続も含めて補正案を確認'); button.type='button';
        button.addEventListener('click',async () => {
          button.disabled=true;
          try {
            const answer=await fetch(document.body.dataset.context+'/Planning',{
              method:'POST',headers:{'X-CSRF-Token':document.getElementById('planning-workbench').dataset.csrf,
                'Content-Type':'application/x-www-form-urlencoded;charset=UTF-8',Accept:'application/json'},
              body:new URLSearchParams({action:'repairFollowers',anchor:item.id,version:item.version})});
            const proposal=await answer.json();
            if (!answer.ok) throw Error(proposal.error||'再計算案を作成できません。');
            if (window.planningExternalPreview) window.planningExternalPreview(proposal);
          } catch(ex) {holidayMessage(ex.message,true);} finally {button.disabled=false;}
        });
        line.append(button);
      }
      impactList.append(line);
    }
  }
  function holidayMessage(text, failed = false) {
    if (!holidayNote) return;
    if (failed) { window.PlanningAlert.render(holidayNote, text); return; }
    window.PlanningAlert.clear(holidayNote);
    holidayNote.hidden = false;
    holidayNote.textContent = text;
    holidayNote.classList.remove('is-error');
  }
  async function ganttHolidaySet(date, old) {
    if (!holidayAdmin || !holidayEditMode || holidayBusy || !cached) return;
    holidayBusy = true;
    holidayMessage(`${date} の休日を${old ? '解除' : '登録'}しています…`);
    try {
      const body = new URLSearchParams({ action: 'set', date, holiday: old ? '0' : '1', expected: old ? '1' : '0' });
      const response = await fetch(document.body.dataset.context + '/HolidayCalendar', {
        method: 'POST', credentials: 'same-origin',
        headers: {          
'X-CSRF-Token': document.getElementById('planning-workbench').dataset.csrf,
          'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8', Accept: 'application/json'        
}, body      
});
      let result;
      try { result = await response.json(); } catch { throw Error('認証・通信状態を確認し、画面を再読込してください。'); }
      if (!response.ok || response.redirected) throw Error(result.error || '休日を保存できませんでした。');
      // 休日変更で各設備の稼働区間が変わるため、古い区間ｷｬｯｼｭは必ず破棄する。
      cached = null; cachedKey = null;
      await draw();
      holidayMessage(`${date} を${old ? '休日から解除' : '休日に登録'}しました。${result.message || '後続予定は稼働日に合わせて確認してください。'}`);
      await holidayImpacts(date);
    } catch (ex) {
      cached = null; cachedKey = null;
      await draw();
      holidayMessage(ex.message, true);
    } finally { holidayBusy = false; }
  }
  holidayModeButton?.addEventListener('click', () => {
    if (holidayBusy) return;
    holidayEditMode = !holidayEditMode;
    holidayModeButton.setAttribute('aria-pressed', String(holidayEditMode));
    gantt.classList.toggle('holiday-edit-mode', holidayEditMode);
    holidayMessage(holidayEditMode ? '編集ﾓｰﾄﾞ：日付の見出しをｸﾘｯｸすると休日を登録・解除できます。' : '休日編集ﾓｰﾄﾞを終了しました。');
    draw();
  });
  function visualSettings() {
    const days = Number(document.getElementById('gantt-days')?.value || 30);
    // 表示期間から扱いやすい時間軸を自動選択。7日以外は日単位とし描画負荷を抑える。
    const auto = Boolean(document.getElementById('gantt-auto-zoom')?.checked);
    const scale = auto ? (days <= 7 ? 3 : 24) : Number(document.getElementById('scale').value);
    if (auto && document.getElementById('scale')) document.getElementById('scale').value = String(scale);
    const precise = document.getElementById('gantt-precise')?.checked ?? false;
    // 既存3種類の時間軸と上限50日を維持。1h表示は読み込み負荷対策で描画上限14日。
    let safeDays = [7, 14, 30, 50].includes(days) ? days : 30;
    if (scale === 1 && safeDays > 14) {
      safeDays = 14;
      const picker = document.getElementById('gantt-days');
      if (picker) picker.value = '14';
    }
    const unit = scale === 24 ? 88 : scale === 3 ? 60 : 44;
    return { scale, days: safeDays, precise, unit, dayWidth: 24 / scale * unit };
  }
  /** 日本時間の現在時刻を、選択中の表示単位の先頭位置に変換する。 */
  function nowPlacement() {
    const { scale, days, unit, dayWidth } = visualSettings();
    const first = datetime(periodInput.value,'08:30');
    const now = datetime(japaneseToday(), formattedHour(new Date()));
    if (!Number.isFinite(first) || !Number.isFinite(now) || now < first || now >= first + days * dayMs) return null;
    const markerLeft = (now - first) / dayMs * dayWidth;
    // 現在線の2時間前を左端に置き、直近の作業と今後の予定を同時に見せる。
    return { scale, slotLeft: Math.max(0, markerLeft - dayWidth * 2 / 24), markerLeft };
  }
  function addMarkers(track, p, first, width, dayWidth, holidays, days, isToday, nowX) {
    track.style.setProperty('--day-width', dayWidth + 'px');
    track.style.setProperty('--time-width', (dayWidth / 24) + 'px');
    // 休日DBは暦日のまま扱う。08:30境界の列に合わせて暦日をずらしてはいけない。
    for (let d = 0; d <= days; d++) {
      const date = new Date(first - 510*60000 + d*dayMs), iso = date.toISOString().slice(0,10);
      if (holidays.has(iso) || date.getUTCDay() === 0 || date.getUTCDay() === 6) {
        const a=datetime(iso), b=a+dayMs;
        const x0=Math.max(0,(a-first)/dayMs*dayWidth), x1=Math.min(width,(b-first)/dayMs*dayWidth);
        if(x1>x0){
          const shade=make('span',holidays.has(iso)?'holiday':'gantt-weekend');
          shade.style.left=x0+'px';shade.style.width=(x1-x0)+'px';
          shade.title=holidays.has(iso)?'工場休日 '+iso:'週末 '+iso+'（休日登録とは限りません）';
          track.append(shade);
        }
      }
      if (d<days) {
        const midnight=datetime(iso)+dayMs;
        const mark=make('span','gantt-midnight');mark.style.left=((midnight-first)/dayMs*dayWidth)+'px';
        mark.title='暦日の切替 00:00';track.append(mark);
      }
    }
    track.style.setProperty('--half-hour-width',(dayWidth/48)+'px');
    track.classList.toggle('gantt-half-hour',dayWidth/48>=8);
    // 設備の非稼働時間は休日背景とは別の細い網掛けで表現する。
    // 稼働枠の算出元はJava側と共通。画面だけで休止を判断し直さない。
    const machineWindows = cached?.machineWindows?.[track.dataset.dropMachine];
    if (Array.isArray(machineWindows)) {
      const axisEnd = first + days * dayMs;
      let cursor = first;
      const off = (a,b) => {
        if (b <= a) return;
        const shade = make('span','gantt-nonworking');
        shade.style.left = Math.max(0,(a-first)/dayMs*dayWidth)+'px';
        shade.style.width = Math.max(0,(b-a)/dayMs*dayWidth)+'px';
        shade.title = '設備の非稼働時間（工数には含みません）'; track.append(shade);
      };
      for (const win of machineWindows) {
        const a = Date.parse(win.start + 'Z'), b = Date.parse(win.end + 'Z');
        if (!Number.isFinite(a) || !Number.isFinite(b)) continue;
        off(cursor,Math.min(axisEnd,a));cursor=Math.max(cursor,b);
      }
      off(cursor,axisEnd);
    }
    // 設備停止の登録区間を網掛けする。登録理由もﾂｰﾙﾁｯﾌﾟへ表示する。
    const shutdowns = cached?.machineDowntimes?.[track.dataset.dropMachine] || [];
    for (const stop of shutdowns) {
      const a = Date.parse(stop.start + 'Z'), b = Date.parse(stop.end + 'Z');
      if (!Number.isFinite(a) || !Number.isFinite(b)) continue;
      const x0 = Math.max(0,(a-first)/dayMs*dayWidth);
      const x1 = Math.min(width,(b-first)/dayMs*dayWidth);
      if (x1 <= x0) continue;
      const shade = make('span','gantt-nonworking gantt-downtime');
      shade.style.left = x0+'px'; shade.style.width = (x1-x0)+'px';
      shade.title = '設備停止：' + (stop.reason || '停止登録') + '（工数には含みません）';
      track.append(shade);
    }
    if (isToday && Number.isFinite(nowX) && nowX >= 0 && nowX < width) {
      const mark = make('span', 'today-marker'); mark.style.left = nowX + 'px';
      mark.title = '現在日時（日本時間）'; track.append(mark);
    }
    if (p && p.due_date) {
      const dueX = (datetime(p.due_date) + dayMs - first) / dayMs * dayWidth;
      if (Number.isFinite(dueX) && dueX >= 0 && dueX < width) {
        const due = make('span', 'due-marker'); due.style.left = dueX + 'px';
        due.title = '納期 ' + dueDisplay(p.due_date); track.append(due);
      }
    }
  }
  function appendEmptyMachine(machine, index, ctx, container = gantt) {
    const row = make('div', 'gantt-row gantt-idle-row');
    row.dataset.rowId = 'empty-' + machine.code;
    row.dataset.machineCode=machine.code;
    const label = make('div', 'gantt-label');
    label.replaceChildren(make('span', 'gantt-machine', machine.code),
      make('span', 'gantt-name', '空き枠（作業のﾄﾞﾗｯｸﾞ先）'), make('span', 'gantt-status', '予定なし'));
    label.title = machine.code + '：空き設備';
    const track = make('div', 'gantt-track gantt-idle-track');
    track.style.width = ctx.width + 'px';
    track.dataset.dropMachine = machine.code;
    track.dataset.dropOrder = String(index);
    track.dataset.dropFirst = periodInput.value;
    track.dataset.dropHoursPerPixel = String(24 / ctx.dayWidth);
    addMarkers(track, null, ctx.first, ctx.width, ctx.dayWidth, ctx.holidays, ctx.days, true, ctx.nowX);
    row.append(label, track); container.append(row);
  }
  // ﾐﾆﾏｯﾌﾟは表示中の30日程度を低解像度で示し、ｸﾘｯｸ位置へｽｸﾛｰﾙする。
  // 元計画を変更せず、DOM生成は最大300本で制限する。
  const minimap = document.getElementById('gantt-minimap');
  const miniBars = document.getElementById('gantt-minimap-bars');
  const miniViewport = document.getElementById('gantt-minimap-viewport');
  function updateMiniViewport() {
    if (!minimap || !miniViewport) return;
    const all = Math.max(1, gantt.scrollWidth);
    miniViewport.style.width = Math.min(100, gantt.clientWidth / all * 100) + '%';
    miniViewport.style.left = Math.min(100, gantt.scrollLeft / all * 100) + '%';
  }
  // 横ｽｸﾛｰﾙ時も、表示中の暦日の文字が見える位置へ移す。日付帯の0:00境界は動かさない。
  let calendarCaptionFrame = 0;
  function updateCalendarCaptions() {
    if (calendarCaptionFrame) return;
    calendarCaptionFrame = requestAnimationFrame(() => {
      calendarCaptionFrame = 0;
      const fixedWidth = gantt.querySelector('.gantt-head .gantt-label')?.getBoundingClientRect().width || 0;
      const visibleLeft = Math.max(0, gantt.scrollLeft);
      const visibleRight = visibleLeft + Math.max(0, gantt.clientWidth - fixedWidth);
      for (const segment of gantt.querySelectorAll('.gantt-calendar-segment')) {
        const caption = segment.firstElementChild;
        if (!caption) continue;
        const left = segment.offsetLeft, width = segment.offsetWidth;
        const shownLeft = Math.max(left, visibleLeft), shownRight = Math.min(left + width, visibleRight);
        if (shownRight <= shownLeft) continue;
        const captionWidth = Math.min(120, width, shownRight - shownLeft);
        caption.style.width = captionWidth + 'px';
        const center = (shownLeft + shownRight) / 2 - left;
        caption.style.left = Math.max(0, Math.min(width - captionWidth, center - captionWidth / 2)) + 'px';
      }
    });
  }
  function updateMinimap(plans, first, last) {
    if (!miniBars) return;
    const interval = last - first;
    const fragment = document.createDocumentFragment();
    for (const [index, plan] of plans.slice(0, 300).entries()) {
      const begin = datetime(plan.start_date, plan.start_time);
      const end = datetime(plan.manual_end_date || plan.calculated_end_date,
        plan.manual_end_time || plan.calculated_end_time);
      if (!Number.isFinite(begin) || !Number.isFinite(end) || end <= first || begin >= last) continue;
      const left = Math.max(0, (begin - first) / interval * 100);
      const right = Math.min(100, (end - first) / interval * 100);
      const mark = make('span', 'gantt-mini-bar');
      mark.style.left = left + '%'; mark.style.width = Math.min(100 - left, Math.max(0.35, right - left)) + '%';
      mark.style.top = (6 + (index % 7) * 5) + 'px';
      mark.style.backgroundColor = barColor(plan);
      fragment.append(mark);
    }
    miniBars.replaceChildren(fragment);
    requestAnimationFrame(updateMiniViewport);
  }
  const navigateMini = event => {
    if (!minimap) return;
    const rect = minimap.getBoundingClientRect();
    const ratio = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
    gantt.scrollLeft = ratio * gantt.scrollWidth - gantt.clientWidth / 2;
    updateMiniViewport();
  };
  minimap?.addEventListener('pointerdown', event => {
    if (event.button !== 0) return;
    event.preventDefault(); minimap.setPointerCapture?.(event.pointerId); navigateMini(event);
  });
  minimap?.addEventListener('pointermove', event => {
    if (minimap.hasPointerCapture?.(event.pointerId)) navigateMini(event);
  });
  gantt.addEventListener('scroll', updateMiniViewport, { passive: true });
  gantt.addEventListener('scroll', updateCalendarCaptions, { passive: true });
  // 利用者が横へ動かした場合は自動追従を一時停止する。現在の枠へ戻せば自動復帰する。
  gantt.addEventListener('scroll', () => {
    if (autoScrollLeft !== null && Math.abs(gantt.scrollLeft - autoScrollLeft) <= 2) return;
    const current = nowPlacement();
    const max = Math.max(0, gantt.scrollWidth - gantt.clientWidth);
    const target = current ? Math.min(current.slotLeft, max) : null;
    setFollowNow(target !== null && Math.abs(gantt.scrollLeft - target) <= 2);
  }, { passive: true });
  window.addEventListener('resize', () => { updateMiniViewport(); updateCalendarCaptions(); });

  // 左固定欄の幅を工場・担当者ごとに保存し、再読込・再ﾛｸﾞｲﾝ後も復元する。
  const splitterEnabled = Boolean(document.getElementById('planning-workbench'));
  const splitStorageKey = 'planning-label-width:' + document.body.dataset.factory + ':' +
    (document.getElementById('planning-workbench')?.dataset.user || 'default');
  let splitDrag = null;
  function splitBounds() {
    const max = Math.max(120, gantt.clientWidth - 120);
    return { min: Math.min(240, max), max };
  }
  function syncSplitHandle() {
    const handle = gantt.querySelector('.gantt-column-splitter');
    const label = handle?.parentElement;
    if (!label) return;
    const {min, max} = splitBounds();
    const width = Math.round(label.getBoundingClientRect().width);
    handle.setAttribute('aria-valuemin', String(Math.min(min, width)));
    handle.setAttribute('aria-valuemax', String(Math.max(max, width)));
    handle.setAttribute('aria-valuenow', String(width));
  }
  function applySplitWidth(width) {
    const {min, max} = splitBounds();
    const next = Math.round(Math.max(min, Math.min(max, width)));
    gantt.style.setProperty('--gantt-label-width', next + 'px');
    try { localStorage.setItem(splitStorageKey, String(next)); } catch (_) { /* 現画面の幅は維持する */ }
    gantt.classList.toggle('gantt-narrow-labels', next < 320);
    syncSplitHandle();
    updateMiniViewport();
  }
  function resetSplitWidth() {
    gantt.style.removeProperty('--gantt-label-width');
    gantt.classList.remove('gantt-narrow-labels');
    try { localStorage.removeItem(splitStorageKey); } catch (_) { /* 初期幅で表示する */ }
    syncSplitHandle();
    updateMiniViewport();
  }
  function createSplitHandle() {
    const handle = make('span', 'gantt-column-splitter');
    handle.tabIndex = 0;
    handle.setAttribute('role', 'separator');
    handle.setAttribute('aria-orientation', 'vertical');
    handle.setAttribute('aria-label', '設備・品番・状態欄の幅を調整');
    handle.title = '左右にﾄﾞﾗｯｸﾞで幅調整 / ﾀﾞﾌﾞﾙｸﾘｯｸで初期幅に戻す';
    handle.addEventListener('pointerdown', event => {
      if (event.button !== 0 || splitDrag) return;
      event.preventDefault(); event.stopPropagation();
      handle.focus({preventScroll:true});
      splitDrag = { id: event.pointerId, x: event.clientX, width: handle.parentElement.getBoundingClientRect().width, handle };
      handle.setPointerCapture(event.pointerId);
      gantt.classList.add('gantt-column-resizing');
    });
    handle.addEventListener('click', event => event.stopPropagation());
    handle.addEventListener('dblclick', event => { event.preventDefault(); event.stopPropagation(); resetSplitWidth(); });
    handle.addEventListener('keydown', event => {
      const width = handle.parentElement.getBoundingClientRect().width;
      if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
        event.preventDefault(); event.stopPropagation();
        applySplitWidth(width + (event.key === 'ArrowLeft' ? -1 : 1) * (event.shiftKey ? 40 : 10));
      } else if (event.key === 'Home' || event.key === 'Enter') {
        event.preventDefault(); event.stopPropagation(); resetSplitWidth();
      }
    });
    return handle;
  }
  if (splitterEnabled) {
    try {
      const saved = Number(localStorage.getItem(splitStorageKey));
      if (Number.isFinite(saved) && saved > 0) applySplitWidth(saved);
    } catch (_) { /* 保存設定を使えなくても初期幅で表示する */ }
    gantt.addEventListener('pointermove', event => {
      if (splitDrag?.id !== event.pointerId) return;
      event.preventDefault(); event.stopImmediatePropagation();
      if (event.clientX !== splitDrag.x || gantt.style.getPropertyValue('--gantt-label-width'))
        applySplitWidth(splitDrag.width + event.clientX - splitDrag.x);
    });
    const finishSplit = event => {
      if (splitDrag?.id !== event.pointerId) return;
      const handle = splitDrag.handle;
      splitDrag = null;
      gantt.classList.remove('gantt-column-resizing');
      if (handle.hasPointerCapture(event.pointerId)) handle.releasePointerCapture(event.pointerId);
    };
    for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) gantt.addEventListener(type, finishSplit);
    window.addEventListener('resize', () => {
      const custom = parseFloat(gantt.style.getPropertyValue('--gantt-label-width'));
      if (Number.isFinite(custom) && custom > splitBounds().max) applySplitWidth(custom);
      else syncSplitHandle();
    });
  }

  async function draw(options = {}) {
    const generation = ++drawing;
    const message = document.getElementById('gantt-message');
    const oldScrollX = gantt.scrollLeft, oldScrollY = gantt.scrollTop;
    // 通常の読込中通知は表示しない。前回の件数情報は描画完了まで維持する。
    let failureStage = 'ﾃﾞｰﾀ取得';
    try {
      const { scale, days, precise, unit, dayWidth } = visualSettings();
      const url = new URL(document.body.dataset.context + '/Plans', location.origin);
      for (const [key, value] of new FormData(periodInput.form)) url.searchParams.set(key, value);
      // 追加検索対象（ｸﾞﾙｰﾌﾟ・作業者・L/R相手側）は画面側の共通絞り込みで扱う。
      // APIの旧ｷｰﾜｰﾄﾞ条件を重ねると一致した計画まで取得前に消えるため送らない。
      url.searchParams.delete('q');
      url.searchParams.delete('status');
      url.searchParams.set('format', 'gantt');
      url.searchParams.set('days', String(days));
      // 時間軸・表示色だけの変更ではDB再取得しない。同じ期間の描画ﾃﾞｰﾀを再利用する。
      const requestKey = url.searchParams.toString();
      if (!cached || cachedKey !== requestKey) {
        // 表示日を連続操作した場合、古い日付範囲の通信を中止する。
        if (pendingRequest) pendingRequest.abort();
        const controller = new AbortController();
        pendingRequest = controller;
        const response = await fetch(url, {
          headers: { Accept: 'application/json' }, signal: controller.signal
        });
        if (!response.ok || response.redirected) throw Error('ﾃﾞｰﾀ取得に失敗しました。');
        const data = await response.json();
        if (pendingRequest === controller) pendingRequest = null;
        if (generation !== drawing) return;
        cached = data;
        cachedKey = requestKey;
      }
      if (generation !== drawing) return;
      failureStage = '描画';
      const width = days * dayWidth;
      const first = datetime(periodInput.value,'08:30'), last = first + days * dayMs;
      const today = operatingToday();
      const now = datetime(japaneseToday(), formattedHour(new Date()));
      const nowX = (now - first) / dayMs * dayWidth;
      const holidaySet = new Set((cached.holidays || []).map(p => p.holiday_date));
      // 登録名称を見出しと非稼働網掛けのﾀｲﾄﾙに残す。休日の真偽はDBの登録値だけで決める。
      const holidayLabels = new Map((cached.holidays || []).map(p =>
        [p.holiday_date, p.holiday_name || p.label || '登録休日']));
      const allFiltered = window.planningFilter ? window.planningFilter(cached.plans || []) : (cached.plans || []);
      // 範囲外・日時未設定の計画も行に残す。ﾊﾞｰの描画だけを表示期間内に切り取る。
      // 工程表の初回描画でもAPI内の工場別設備順を正本とする。別APIの読込完了順で順序を変えない。
      const machineRanks=cached.machineRanks||window.planningMachineRanks||{};
      const machineRank=plan=>Number(machineRanks[String(plan.machine_code||'').normalize('NFKC').replace(/[- ]/g,'').toUpperCase()]??Number.MAX_SAFE_INTEGER);
      const matches=allFiltered.slice().sort((a,b)=>machineRank(a)-machineRank(b));
      // DOMﾉｰﾄﾞの過剰生成から画面を守る。省略があれば明示し、検索を促す。
      // 手配No.別表示は画面内の並べ替えだけ。DBのdisplay_orderや設備は変更しない。
      // 未設定の番号も最後の独立ｸﾞﾙｰﾌﾟにまとめ、計画を表示から消さない。
      const byOrder = document.getElementById('gantt-group-mode')?.value === 'order';
      const byGroup = document.getElementById('gantt-group-mode')?.value === 'group';
      document.getElementById('gantt-groups-expand').hidden = !byGroup;
      document.getElementById('gantt-groups-collapse').hidden = !byGroup;
      const groupDetails = new Map((cached.groups || []).map(g => [String(g.id), g]));
      // ｸﾞﾙｰﾌﾟ別表示でも優先1・優先2の順を維持し、同じｸﾞﾙｰﾌﾟの行を連続表示する。
      const groupOrder = new Map();
      const matchOrder = new Map(matches.map((plan, index) => [String(plan.id), index]));
      for (const plan of matches) if (plan.group_id) {
        const key = String(plan.group_id);
        groupOrder.set(key, Math.min(groupOrder.get(key) ?? Infinity, matchOrder.get(String(plan.id))));
      }
      const groupKey = plan => String((plan._lrSameSide ? plan._lrGroupOrder : plan.order_no) || '').trim();
      const sorted = byOrder ? matches.slice().sort((a,b) => {
        const ka=groupKey(a), kb=groupKey(b);
        if (!ka) return kb ? 1 : String(a.id).localeCompare(String(b.id),'ja',{numeric:true});
        if (!kb) return -1;
        const comparison=ka.localeCompare(kb,'ja',{numeric:true});
        return comparison || String(a.start_date+'T'+a.start_time).localeCompare(String(b.start_date+'T'+b.start_time)) ||
          String(a.id).localeCompare(String(b.id),'ja',{numeric:true});
      }) : byGroup ? matches.slice().sort((a,b) => {
        const ga=String(a.group_id||''), gb=String(b.group_id||'');
        // 未所属の計画も設備順位に応じてｸﾞﾙｰﾌﾟの間へ置く。ｸﾞﾙｰﾌﾟは先頭設備の位置にまとめる。
        const oa=ga ? groupOrder.get(ga) : matchOrder.get(String(a.id));
        const ob=gb ? groupOrder.get(gb) : matchOrder.get(String(b.id));
        return (oa ?? Infinity) - (ob ?? Infinity) ||
          ga.localeCompare(gb,'ja',{numeric:true}) ||
          (matchOrder.get(String(a.id)) ?? Infinity) - (matchOrder.get(String(b.id)) ?? Infinity) ||
          String(a.id).localeCompare(String(b.id),'ja',{numeric:true});
      }) : matches;
      // 表示順ﾓｰﾄﾞでは設備別L/Rの両側を隣接させ、括弧で1組と分かるようにする。
      // 検索で片側だけ残った場合は通常の側ﾊﾞｯｼﾞだけを表示する。
      const ordered = [];
      const seen = new Set();
      const pairRows = !byOrder && !byGroup && (document.getElementById('gantt-sort')?.value || 'display_order') === 'display_order'
        && !document.getElementById('gantt-sort-second')?.value;
      const sidesBySet = new Map();
      if (pairRows) for (const plan of sorted) {
        const side = cached?.lrLabels?.[plan.id];
        if (side?.kind !== 'plan' || side.mode !== 'SEPARATE_MACHINE' || !side.setId) continue;
        if (!sidesBySet.has(side.setId)) sidesBySet.set(side.setId, {});
        sidesBySet.get(side.setId)[side.side] = plan;
      }
      for (const plan of sorted) {
        if (seen.has(String(plan.id))) continue;
        const label = cached?.lrLabels?.[plan.id];
        if (pairRows && label?.kind === 'plan' && label?.mode === 'SEPARATE_MACHINE' && label.setId) {
          const pair = sidesBySet.get(label.setId);
          // 設備順を保存した工場では、異設備L/Rの隣接表示より設備順を優先する。
          const sameRank = pair?.L && pair?.R && machineRank(pair.L)===machineRank(pair.R);
          if (pair?.L && pair?.R && pair.L.id !== pair.R.id && sameRank) {
            const left = pair.L;
            const right = pair.R;
            ordered.push(left, right);
            seen.add(String(left.id)); seen.add(String(right.id));
            continue;
          }
        }
        ordered.push(plan); seen.add(String(plan.id));
      }
      const visible = ordered.slice(0, 1200);
      // 同一設備のL/RはDB上1計画のまま、ｶﾞﾝﾄ表示だけ2行に展開する。
      // 側ごとの品番・手配No.は保存済み側情報を使用し、元計画の値を相手側へ複写しない。
      const renderRows = visible.flatMap(plan => {
        const info = cached?.lrLabels?.[plan.id];
        if (info?.kind !== 'plan' || info.mode !== 'SAME_MACHINE' || info.side !== 'L/R') return [plan];
        return ['L', 'R'].map((side, index) => {
          const itemId = info[side + 'ItemId'];
          const ownItem = String(itemId || '') === String(plan.factory_part_id || '');
          return {...plan, _lrViewSide:side, _lrSameSide:true, _lrPairPosition:index ? 'last' : 'first',
            _lrProgressOrder:plan.order_no, _lrGroupOrder:plan.order_no,
            display_name:info[side + 'Name'] || (ownItem ? plan.display_name : '品目ID ' + (itemId || '未設定') + '（名称未取得）'),
            order_no:info[side + 'OrderNo'] || '',
            required_quantity:info[side + 'Quantity'] || '',
            due_date:info[side + 'DueDate'] || ''};
        });
      });
      const pairedPositions = new Map();
      if (!byOrder && !byGroup) for (let i = 0; i + 1 < visible.length; i++) {
        const firstSide = cached?.lrLabels?.[visible[i].id];
        const nextSide = cached?.lrLabels?.[visible[i + 1].id];
        if (firstSide?.kind === 'plan' && firstSide.mode === 'SEPARATE_MACHINE' &&
            firstSide.side === 'L' && nextSide?.side === 'R' && firstSide.setId && firstSide.setId === nextSide.setId) {
          pairedPositions.set(String(visible[i].id), 'first');
          pairedPositions.set(String(visible[i + 1].id), 'last');
        }
      }
      // ﾌｨﾙﾀｰで非表示の相手計画も比較し、重なる実稼働区間だけを赤い点線で示す。
      // 同一設備L/RはDB上1件なので、画面用の2行を互いの重複として扱わない。
      const byMachine = new Map(), conflicts = new Set(), overlapRanges = new Map();
      for (const plan of cached.plans || []) {
        const machine = String(plan.machine_code || '');
        const start = datetime(plan.start_date, plan.start_time);
        const end = datetime(plan.manual_end_date || plan.calculated_end_date,
          plan.manual_end_time || plan.calculated_end_time);
        if (!machine || !Number.isFinite(start) || !Number.isFinite(end) || end <= start) continue;
        if (!byMachine.has(machine)) byMachine.set(machine, []);
        byMachine.get(machine).push({id:String(plan.id), start, end,
          setId:String(plan.lr_set_id||'')});
      }
      const runningParts = entry => {
        const segments = cached?.schedules?.[entry.id]?.segments;
        // 稼働区間が未取得なら、暦上の連続時間を代用して誤警告を出さない。
        if (!Array.isArray(segments)) return [];
        return segments.map(segment => [Date.parse(segment.start + 'Z'), Date.parse(segment.end + 'Z')])
          .filter(([a,b]) => Number.isFinite(a) && Number.isFinite(b) && b > a);
      };
      const addOverlap = (id, from, to) => {
        conflicts.add(id);
        if (!overlapRanges.has(id)) overlapRanges.set(id, []);
        overlapRanges.get(id).push([from,to]);
      };
      for (const list of byMachine.values()) {
        list.sort((a,b) => a.start - b.start || a.end - b.end);
        const active = [];
        for (const next of list) {
          for (let i = active.length - 1; i >= 0; i--) if (active[i].end <= next.start) active.splice(i,1);
          for (const prior of active) {
            if (prior.id === next.id || prior.setId && prior.setId === next.setId) continue;
            for (const [a,b] of runningParts(prior)) for (const [c,d] of runningParts(next)) {
              const from = Math.max(a,c), to = Math.min(b,d);
              if (to > from) { addOverlap(prior.id,from,to); addOverlap(next.id,from,to); }
            }
          }
          active.push(next);
        }
      }
      // DB側のお知らせは画面範囲外の重複も保持する。
      for (const plan of visible) if (window.planningWarnings?.(plan.id)) conflicts.add(String(plan.id));
      // 行をDocumentFragmentへまとめ、1回のDOM更新で描画する。
      // 計画数が多い場合のﾚｲｱｳﾄ再計算を減らすため。
      const content = document.createDocumentFragment();
      const head = make('div', 'gantt-head');
      const fixed = make('div', 'gantt-label');
      fixed.replaceChildren(make('span', 'gantt-machine', '設備'), make('span', 'gantt-name', '品番・品名 / 作業'), make('span', 'gantt-status', '状態 / 納期'));
      if (splitterEnabled) fixed.append(createSplitHandle());
      const axis = make('div', 'gantt-track'); axis.style.width = width + 'px'; axis.style.setProperty('--day-width', dayWidth + 'px');
      for (let d = 0; d < days; d++) {
        const day = new Date(first + d * dayMs), iso = day.toISOString().slice(0, 10);
        const weekday = ['日', '月', '火', '水', '木', '金', '土'][day.getUTCDay()];
        const label = make('div', 'gantt-day');
        label.title = iso + '（' + weekday + '）' + (holidaySet.has(iso) ? ' 休日：' + holidayLabels.get(iso) : '');
        label.classList.toggle('is-today', iso === today);
        label.classList.toggle('is-holiday', holidaySet.has(iso));
        label.classList.toggle('is-weekend', day.getUTCDay() === 0 || day.getUTCDay() === 6);
        label.style.left = d * dayWidth + 'px'; label.style.width = dayWidth + 'px';
        // 時刻欄は従来どおり08:30基準。上段の日付だけを別の暦日帯で描画する。
        const hours = make('small', 'gantt-hours');
        if (scale === 24) hours.textContent = (iso === today ? '現在の稼働日 ' : '') + '08:30→翌08:30';
        else {
          const currentSlot = iso === today ? Math.floor((now-datetime(iso,'08:30'))/(scale*3600000)) : -1;
          hours.replaceChildren(...Array.from({ length: 24 / scale }, (_, i) => {
            const slotTime = new Date(datetime(iso,'08:30')+i*scale*3600000).toISOString().slice(11,16);
            const slot = make('span', i === currentSlot ? 'is-current-hour' : '', slotTime);
            if (slot.classList.contains('is-current-hour')) slot.title = '現在時刻を含む時間枠（日本時間）';
            return slot;
          }));
          hours.style.gridTemplateColumns = 'repeat(' + (24 / scale) + ',1fr)';
        }
        if (holidayAdmin && holidayEditMode) {
          label.classList.add('gantt-holiday-switch');
          label.setAttribute('role', 'button'); label.tabIndex = 0;
          label.setAttribute('aria-pressed', String(holidaySet.has(iso)));
          label.setAttribute('aria-label', iso + ' ' + (holidaySet.has(iso) ? '登録休日を解除' : '休日に登録'));
          label.title = iso + (holidaySet.has(iso) ? '：ｸﾘｯｸで休日を解除' : '：ｸﾘｯｸで休日を登録');
          label.addEventListener('click', () => ganttHolidaySet(iso, holidaySet.has(iso)));
          label.addEventListener('keydown', event => {
            if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); ganttHolidaySet(iso, holidaySet.has(iso)); }
          });
        }
        label.append(hours); axis.append(label);
      }
      // 0:00～翌0:00を1つの見出しにする。08:30で同じ日付を再表示しない。
      const calendarBand = make('div', 'gantt-calendar-band');
      const firstMidnight = datetime(periodInput.value, '00:00');
      for (let d = 0; d <= days; d++) {
        const midnight = firstMidnight + d * dayMs;
        const nextMidnight = midnight + dayMs;
        const segmentStart = Math.max(first, midnight);
        const segmentEnd = Math.min(last, nextMidnight);
        if (segmentEnd <= segmentStart) continue;
        const date = new Date(midnight), iso = date.toISOString().slice(0, 10);
        const weekday = ['日', '月', '火', '水', '木', '金', '土'][date.getUTCDay()];
        const title = make('span', 'gantt-calendar-segment');
        title.append(make('span', 'gantt-calendar-caption', (date.getUTCMonth() + 1) + '/' + date.getUTCDate() + '（' + weekday + '）'));
        title.style.left = ((segmentStart - first) / dayMs * dayWidth) + 'px';
        title.style.width = ((segmentEnd - segmentStart) / dayMs * dayWidth) + 'px';
        title.classList.toggle('is-today', iso === japaneseToday());
        title.classList.toggle('is-sunday', date.getUTCDay() === 0);
        title.classList.toggle('is-saturday', date.getUTCDay() === 6);
        title.classList.toggle('is-holiday', holidaySet.has(iso));
        title.title = iso + '（' + weekday + '）';
        calendarBand.append(title);
      }
      axis.append(calendarBand);
      head.append(fixed, axis); content.append(head);
      let previousOrder = null;
      let previousGroup = null;
      let previousMachine = null;
      for (const p of renderRows) {
        if (byGroup && p.group_id) {
          const key = String(p.group_id);
          if (key !== previousGroup) {
            previousGroup = key;
            const info = groupDetails.get(key);
            const group = make('div','gantt-group-row gantt-case-row'); group.dataset.groupId = key;
            const label = make('div','gantt-group-label');
            // 見出しのつまみで所属計画をまとめて上下移動する。
            if (window.planningCanReorder?.()) {
              group.dataset.rowId = String(p.id);
              group.classList.add('gantt-group-reorder');
              const handle = make('span','reorder-handle','⠿');
              handle.dataset.reorderId = String(p.id);
              handle.dataset.reorderGroup = key;
              handle.tabIndex = 0; handle.setAttribute('role','button');
              handle.setAttribute('aria-label','ｸﾞﾙｰﾌﾟ全体を上下に移動');
              handle.title = 'ﾄﾞﾗｯｸﾞまたはAlt＋上下ｷｰでｸﾞﾙｰﾌﾟ全体を移動';
              label.append(handle);
            }
            const toggle = make('button','gantt-group-toggle',collapsedGroups.has(key)?'▶':'▼');
            toggle.type='button';toggle.setAttribute('aria-expanded',String(!collapsedGroups.has(key)));
            toggle.setAttribute('aria-label',(info?.group_name||'ｸﾞﾙｰﾌﾟ '+key)+'を展開・折りたたむ');
            toggle.addEventListener('click',()=>{collapsedGroups.has(key)?collapsedGroups.delete(key):collapsedGroups.add(key);saveGroupFold();draw();});
            const due = info?.due_date ? ' ／ 納期 '+dueDisplay(info.due_date) : '';
            const endDay = info?.last_end?.slice(0,10);
            const late = endDay && info?.due_date && endDay>info.due_date;
            // 見出しと所属計画に同じ印を使い、設備別表示でもｸﾞﾙｰﾌﾟ所属を判別できるようにする。
            const groupIcon = make('span', 'gantt-group-icon');
            groupIcon.setAttribute('aria-hidden', 'true');
            window.PlanningIcons?.add(groupIcon, 'layers');
            if (!groupIcon.firstChild) groupIcon.textContent = '▦';
            label.append(toggle,groupIcon,document.createTextNode((info?.group_name||'ｸﾞﾙｰﾌﾟ '+key)+due+(late?' ⚠ 納期超過':'')+(info?.remarks&&showRemarks()?' 📝':'')));
            label.title=(info?.group_name||'')+' ／ '+(info?.first_start||'未設定')+' ～ '+(info?.last_end||'未設定')+due+(info?.remarks?' ／ 備考 '+info.remarks:'');
            const timeline = make('div','gantt-group-track');timeline.style.width=width+'px';timeline.style.setProperty('--day-width',dayWidth+'px');timeline.style.setProperty('--midnight-offset',(dayWidth*15.5/24)+'px');
            const a=Date.parse(String(info?.first_start||'').replace(' ','T')+'Z');
            const b=Date.parse(String(info?.last_end||'').replace(' ','T')+'Z');
            if (Number.isFinite(a)&&Number.isFinite(b)&&b>a&&b>first&&a<last) {
              const bar=make('span','gantt-group-summary-bar',info?.group_name||'案件');
              const x0=Math.max(0,(a-first)/dayMs*dayWidth),x1=Math.min(width,(b-first)/dayMs*dayWidth);
              bar.style.left=x0+'px';bar.style.width=Math.max(3,x1-x0)+'px';
              bar.title=label.title;timeline.append(bar);
            }
            group.append(label,timeline);content.append(group);
          }
          if (collapsedGroups.has(key)) continue;
        }
        if (byOrder && groupKey(p) !== previousOrder) {
          previousOrder = groupKey(p);
          const group = make('div','gantt-group-row');
          const name = make('div','gantt-group-label',previousOrder ? '手配No. '+previousOrder : '手配No.未設定（実績比較対象外）');
          const timeline = make('div','gantt-group-track');timeline.style.width=width+'px';
          group.append(name,timeline);content.append(group);
        }
        const overlap = conflicts.has(String(p.id));
        const warn = window.planningWarningTexts?.(p.id) || [];
        const lrInfo=cached?.lrLabels?.[p.id];
        const lr=isAuxiliary(p) ? null : window.PlanningLabels.lrBadge(p._lrViewSide ? {...lrInfo,side:p._lrViewSide} : lrInfo);
        const row = make('div', 'gantt-row'); row.dataset.rowId = p.id;row.dataset.machineCode=p.machine_code||'';
        // 設備別表示では設備が切り替わる先頭行だけに小さな区切りを付ける。
        if (previousMachine !== null && previousMachine !== p.machine_code)
          row.classList.add('gantt-machine-boundary');
        previousMachine = p.machine_code;
        if (p.group_id) row.dataset.groupId = String(p.group_id);
        // ｶﾞﾝﾄ上の選択欄を使わず、上下移動できる表示だけつまみ分の余白を確保する。
        const canReorderRows = !byOrder && Boolean(window.planningCanReorder?.());
        row.classList.toggle('gantt-reorder-mode', canReorderRows);
        if (p._lrViewSide) row.dataset.lrSide = p._lrViewSide;
        const pairPosition = p._lrPairPosition || pairedPositions.get(String(p.id));
        if (pairPosition) {
          row.classList.add('gantt-lr-pair-' + pairPosition);
          row.title = 'L/Rｾｯﾄ：片側を移動すると相手側も一緒に移動します';
        }
        if(lr)row.classList.add(lr.className.includes('is-set')?'gantt-lr-set':lr.className.includes('is-master')?'gantt-lr-master':'gantt-single');
        row.classList.toggle('has-remarks', Boolean(p.remarks && showRemarks()));
        row.classList.toggle('long-remarks', Boolean(p.remarks && showRemarks() && [...p.remarks].length > 32));
        row.classList.toggle('auxiliary-row', isAuxiliary(p));
        row.classList.toggle('gantt-warning-row', warn.length > 0);
        // APIの優先度と既存の重複警告を合わせ、最も重い理由を左3列に表示する。
        const severity = window.planningIssueSeverity?.(p.id) ||
          (warn.length ? (/設備重複|休日|停止|納期/.test(warn.join(' / ')) ? 'critical' : 'warning') : '');
        if (severity) row.classList.add('gantt-issue-' + severity);
        row.classList.toggle('gantt-selected', Boolean(window.planningIsSelected?.(p.id)));
        // 左固定列に手配番号の入力を配置する。ﾘﾝｸにinputを入れないよう別要素にする。
        const label = make('div', 'gantt-label');
        label.title = p.machine_code + ' / ' + window.PlanningLabels.planLabel(p);
        // 納期・異常の警告色を優先し、通常行だけ利用者指定の左欄色を適用する。
        if (!severity && validColor(p.left_color)) label.style.backgroundColor = p.left_color;
        // 色分けだけに頼らず、休日の停止と重要度を記号でも表示する。
        const stopped = Number(cached?.schedules?.[p.id]?.visibleStoppedMinutes || 0) > 0;
        const severityIcon = severity === 'critical' ? ' ⛔' : severity === 'warning' ? ' ⚠' : severity === 'info' ? ' ℹ' : '';
        const statusText = (p.status || '未設定') + (stopped ? ' ⏸' : '') + severityIcon + (!severity && warn.length ? ' ⚠' : '');
        const name = make('span', 'gantt-name');
        const nameLink = make('a', 'gantt-name-link', window.PlanningLabels.planLabel(p));
        nameLink.href = document.body.dataset.context + '/Plans?detail=' + encodeURIComponent(p.id);
        nameLink.title = '計画の詳細・編集を開く';
        if(lr) {
          const badge=make('span','gantt-lr-badge '+lr.className,lr.text);
          badge.title=lr.title;nameLink.prepend(badge);
          label.title+=' / '+lr.title;
          nameLink.title+=' / '+lr.title;
        }
        if (p.group_id) {
          const groupName = groupDetails.get(String(p.group_id))?.group_name || 'ｸﾞﾙｰﾌﾟ #' + p.group_id;
          const groupTitle = 'ｸﾞﾙｰﾌﾟ所属：' + groupName;
          const groupIcon = make('span', 'gantt-group-member-icon');
          groupIcon.setAttribute('role', 'img');
          groupIcon.setAttribute('aria-label', groupTitle);
          groupIcon.title = groupTitle;
          window.PlanningIcons?.add(groupIcon, 'layers');
          if (!groupIcon.firstChild) groupIcon.textContent = '▦';
          nameLink.prepend(groupIcon);
          label.title += ' / ' + groupTitle;
          nameLink.title += ' / ' + groupTitle;
        }
        name.append(nameLink);
        if (!isAuxiliary(p)) {
          if (window.planningCanEdit?.()) {
            const orderGroup = make('span', 'gantt-order-control');
            const orderInput = make('input', 'gantt-order-input');
            orderInput.type = 'text'; orderInput.dataset.orderInput = String(p.id);
            // 同一設備L/Rは1計画を2行表示するため、保存時に対象側を識別する。
            if (p._lrSameSide) orderInput.dataset.orderSide = p._lrViewSide;
            orderInput.maxLength = 100; orderInput.value = p.order_no || '';
            orderInput.placeholder = '手配No.（任意）'; orderInput.setAttribute('aria-label', p.display_name + ' の手配番号');
            orderInput.title = '入力後、Enterまたは✓で変更確認';
            const save = make('button', 'gantt-order-save', '✓'); save.type = 'button';
            save.dataset.orderSave = String(p.id); save.title = '手配番号の変更内容を確認';
            save.setAttribute('aria-label', p.display_name + ' の手配番号を保存確認');
            orderGroup.append(orderInput, save); name.append(orderGroup);
          } else {
            name.append(make('span', 'gantt-order-readonly', p.order_no ? '手配No. ' + p.order_no : '手配No. 未設定'));
          }
        }
        const statusCell = make('span', 'gantt-status', statusText);
        // 納期未設定は空欄とする。終了日が納期を越える場合は色だけでなく文字でも知らせる。
        if (p.due_date) {
          const finishDay = p.manual_end_date || p.calculated_end_date;
          const marginDays = finishDay ? Math.round((datetime(p.due_date) - datetime(finishDay)) / dayMs) : null;
          const dueText = marginDays === null ? `納期 ${dueDisplay(p.due_date)}`
            : marginDays < 0 ? `納期 ${dueDisplay(p.due_date)}（${-marginDays}日超過）`
            : `納期 ${dueDisplay(p.due_date)}（残${marginDays}日）`;
          const due = make('small', 'gantt-due-date', `${marginDays !== null && marginDays < 0 ? '⚠ ' : ''}${dueDisplay(p.due_date)}`);
          if (marginDays !== null && marginDays < 0) due.classList.add('is-overdue');
          due.title = dueText;
          statusCell.append(due);
        }
        // 手配番号入力済みの生産計画だけ、実績達成率を数値＋小さな帯ｸﾞﾗﾌで表示する。
        // 日報から取得した進捗を参照するだけで計画日時や数量は書き換えない。
        if (!isAuxiliary(p) && String(p.order_no || '').trim() &&
            (!p._lrSameSide || p.order_no === p._lrProgressOrder)) {
          const progressBadge = window.planningProgressNode?.(p.id, p.order_no, 'plan-progress-gantt');
          if (progressBadge) statusCell.append(progressBadge);
        }
        label.replaceChildren(make('span', 'gantt-machine', p.machine_code), name, statusCell);
        // 備考は状態欄の狭い幅へ入れず、固定欄の下段を横幅いっぱいに使う。
        // 長文は2行まで表示し、選択時には全文を確認できるようにする。
        if (p.remarks && showRemarks()) {
          const note = make('span', 'gantt-remarks');
          note.append(make('span', 'gantt-remarks-icon', '📝'), make('span', 'gantt-remarks-text', p.remarks));
          note.title = p.remarks; note.tabIndex = 0; note.setAttribute('role', 'button');
          note.setAttribute('aria-label', '備考を全文表示');
          note.addEventListener('click', event => { event.stopPropagation(); alert(p.remarks); });
          note.addEventListener('keydown', event => {
            if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); alert(p.remarks); }
          });
          label.append(note);
        }
        if (severity) {
          label.dataset.issueLevel = severity;
          const reason = window.planningIssueReason?.(p.id) || warn.join(' / ') || '計画を確認してください。';
          label.title += ' ／ ' + reason;
          nameLink.title = '計画の詳細・編集を開く ／ ' + reason;
          label.querySelector('.gantt-machine').prepend(document.createTextNode(severity === 'critical' ? '⛔ ' : severity === 'warning' ? '⚠ ' : 'ℹ '));
        }
        if (isAuxiliary(p)) label.classList.add('auxiliary-label');
        // 手配番号ｸﾞﾙｰﾌﾟ閲覧中は表示順のﾄﾞﾗｯｸﾞを隠し、誤ったDB更新を防ぐ。
        if (canReorderRows && p._lrViewSide !== 'R') {
          const handle = make('span', 'reorder-handle', '⠿'); handle.dataset.reorderId = p.id;
          handle.tabIndex = 0; handle.setAttribute('role', 'button');
          handle.setAttribute('aria-label', '計画を上下に移動（ﾄﾞﾗｯｸﾞまたはAlt＋上下ｷｰ）');
          handle.title = '上下にﾄﾞﾗｯｸﾞして表示順を変更'; label.prepend(handle);
        }
        row.append(label);
        const track = make('div', 'gantt-track'); track.style.width = width + 'px';
        track.style.setProperty('--time-width', unit + 'px');
        // 保存済みの色は時間軸の行背景だけに反映する。休日・非稼働の網掛けと時刻線は前面に残す。
        if (validColor(p.bar_color)) track.style.setProperty('--plan-track-color', p.bar_color);
        track.dataset.dropMachine = p.machine_code;
        track.dataset.dropOrder = p.display_order;
        track.dataset.dropFirst = periodInput.value;
        track.dataset.dropHoursPerPixel = String(24 / dayWidth);
        addMarkers(track, p, first, width, dayWidth, holidaySet, days, true, nowX);
        const start = datetime(p.start_date, p.start_time),
          end = datetime(p.manual_end_date || p.calculated_end_date, p.manual_end_time || p.calculated_end_time);
        if (Number.isFinite(start) && Number.isFinite(end) && end >= start) {
          let left, right;
          if (precise) {
            left = (start - first) / dayMs * dayWidth;
            right = (end - first) / dayMs * dayWidth;
            if (right <= left) right = left + Math.max(3, dayWidth / 24);
          } else {
            left = scale === 24 ? Math.floor((start - first) / dayMs) * dayWidth : Math.ceil((start - first) / (scale * 3600000)) * unit;
            right = scale === 24 ? (Math.floor((end - first) / dayMs) + 1) * dayWidth : (Math.floor((end - first) / (scale * 3600000)) + 1) * unit;
          }
          left = Math.max(0, left); right = Math.min(width, right);
          if (right > left) {
            const bar = make('a', 'gantt-bar' + (isAuxiliary(p) ? ' auxiliary-bar' : p.status === '段取' ? ' setup' : '') + (overlap ? ' overlap' : ''));
            bar.href = document.body.dataset.context + '/Plans?edit=' + encodeURIComponent(p.id);
            bar.dataset.planId = p.id; bar.dataset.hoursPerPixel = String(24 / dayWidth);
            if (p._lrViewSide) bar.dataset.lrSide = p._lrViewSide;
            else if (lrInfo?.kind === 'plan' && ['L', 'R'].includes(lrInfo.side)) bar.dataset.lrSide = lrInfo.side;
            const adjusted=cached?.adjustedDays?.[String(p.id)]||[];
            if(adjusted.length){bar.classList.add('gantt-day-adjusted');bar.title='日別稼働時間の個別調整あり';}
            bar.style.left = left + 'px'; bar.style.width = Math.max(3, right - left) + 'px';
            // 文字つぶれを防ぐ。短いﾊﾞｰは名称を隠し、詳細はtitleと左固定列で確認する。
            const displayedPixels = right - left;
            bar.classList.toggle('gantt-compact-bar', displayedPixels < 135);
            bar.classList.toggle('gantt-tiny-bar', displayedPixels < 86);
            const calendar = cached?.schedules?.[p.id];
            const segments = calendar?.segments || [];
            const barFill = barColor(p);
            if (calendar) {
              // 非稼働区間は従来の斜線で残し、稼働区間には状態・作業種別の色を使う。
              bar.classList.add('gantt-segmented');
              bar.style.backgroundColor = '#e9eef2';
              for (const segment of segments) {
                const a = Date.parse(segment.start+'Z'), b=Date.parse(segment.end+'Z');
                if (!Number.isFinite(a) || !Number.isFinite(b) || b<=a) continue;
                const x0 = Math.max(0,(a-first)/dayMs*dayWidth-left);
                const x1 = Math.min(right-left,(b-first)/dayMs*dayWidth-left);
                if (x1<=x0) continue;
                const span=make('span','gantt-running-segment');
                span.style.left=x0+'px';span.style.width=Math.max(1,x1-x0)+'px';
                span.style.backgroundColor=barFill;span.title='稼働区間';bar.append(span);
              }
            } else bar.style.backgroundColor = barFill;
            // 連続運転も登録休日自体は見失わないよう、該当日だけに薄い斜線を重ねる。
            for (const holidayDate of holidaySet) {
              const ha=Date.parse(holidayDate+'T00:00:00Z');
              const hb=ha+86400000;
              const x0=Math.max(0,(ha-first)/dayMs*dayWidth-left);
              const x1=Math.min(right-left,(hb-first)/dayMs*dayWidth-left);
              if(x1<=x0)continue;
              const mask=make('span','gantt-registered-holiday');
              mask.style.left=x0+'px';mask.style.width=(x1-x0)+'px';
              mask.title=holidayDate+'：登録休日';bar.append(mask);
            }
            for (const [from,to] of overlapRanges.get(String(p.id)) || []) {
              const x0 = Math.max(0, (from-first)/dayMs*dayWidth-left);
              const x1 = Math.min(right-left, (to-first)/dayMs*dayWidth-left);
              if (x1 <= x0) continue;
              const range = make('span', 'gantt-overlap-range');
              range.style.left = x0 + 'px'; range.style.width = Math.max(2,x1-x0) + 'px';
              range.title = '設備重複：' + new Date(from).toISOString().slice(0,16).replace('T',' ') +
                '～' + new Date(to).toISOString().slice(0,16).replace('T',' ');
              bar.append(range);
            }
            bar.classList.toggle('complete', p.status === '完了');
            bar.classList.toggle('gantt-overdue', warn.includes('納期超過予定'));
            const duration = ((end - start) / 3600000);
            const note = warn.length ? ' / 注意：' + warn.join('・') : '';
            const detail = window.PlanningLabels.planLabel(p) + ' / ' + (p.status || '未設定') + (p.order_no ? ' / 手配No. ' + p.order_no : ' / 手配No.未設定（比較対象外）') +
              '\n' + p.machine_code + ' / ' + p.start_date + ' ' + (p.start_time || '') + ' → ' +
              (p.manual_end_date || p.calculated_end_date) + ' ' + (p.manual_end_time || p.calculated_end_time) +
              '\n' + (calendar ? ('表示期間内の稼働枠 '+(calendar.visibleWorkingMinutes/60).toFixed(2)+'時間 / 停止 '+
                (calendar.visibleStoppedMinutes/60).toFixed(2)+'時間 / 暦上の経過 '+duration.toFixed(1)+'時間')
                : '経過 '+duration.toFixed(1)+'時間') +
              ' / 完了予定 '+(p.manual_end_date || p.calculated_end_date)+' '+(p.manual_end_time || p.calculated_end_time)+
              (p.due_date ? ' / 納期 ' + dueDisplay(p.due_date) : '') +
              note;
            const progress = !isAuxiliary(p) && (!p._lrSameSide || p.order_no === p._lrProgressOrder)
              ? window.planningProgressFor?.(p.id, p.order_no) : null;
            const progressNote = progress?.state === 'ready'
              ? `\n良品 ${progress.good} / 必要数 ${progress.required} / 達成率 ${progress.percent.toFixed(1)}%`
              : '';
            bar.title = detail + (lr?' / '+lr.title:'') + progressNote;
            bar.setAttribute('aria-label',bar.title);
            if(lr) {
              const marker=make('span','gantt-lr-bar-marker '+lr.className,lr.short);
              marker.title=lr.title;bar.append(marker);
            }
            bar.append(make('span', 'bar-caption', window.PlanningLabels.planLabel(p)));
            if(adjusted.length){const marker=make('span','gantt-day-adjusted-mark','◷');marker.title='日別稼働時間の個別調整あり';bar.append(marker);}
            if (window.planningCanEdit?.()) {
              const grip = make('span', 'gantt-resize-handle', '⋮');
              grip.dataset.resizeHandle = '1'; grip.title = '端をつかんで長さを変更'; grip.setAttribute('role', 'button'); grip.tabIndex = 0; grip.setAttribute('aria-label', '長押しまたはﾄﾞﾗｯｸﾞで作業時間を変更');
              bar.append(grip);
            }
            track.append(bar);
          }
        }
        row.append(track); content.append(row);
      }
      // 未使用設備もﾄﾞﾛｯﾌﾟ先として表示する。設備がすべて空のときも新規計画を置ける。
      const known = (window.planningMachineOptions?.() || cached.machines || [])
        .filter(m => m && m.code).map(m => ({ code: String(m.code), label: m.label || m.code }));
      const machinesAlready = new Set(matches.map(p => p.machine_code));
      const machineFilter = document.getElementById('board-machine')?.value || '';
      const showEmpty = Boolean(window.planningMachineOptions) && !window.planningActiveFilters?.();
      let emptyCount = 0;
      if (showEmpty) for (const machine of known) {
        if ((!machineFilter || machineFilter === machine.code) && !machinesAlready.has(machine.code)) {
          appendEmptyMachine(machine, visible.length + emptyCount + 1, { width, first, dayWidth, holidays: holidaySet, days, nowX }, content);
          emptyCount++;
        }
      }
      if(!byGroup&&!byOrder) {
        // 空き設備も計画設備の間へ入れ、工場で保存した順位を固定欄全体に適用する。
        const rows=[...content.children].filter(node=>node.classList.contains('gantt-row'));
        rows.sort((a,b)=>machineRank({machine_code:a.dataset.machineCode})-machineRank({machine_code:b.dataset.machineCode}));
        let previous=null;
        for(const row of rows){row.classList.toggle('gantt-machine-boundary',previous!==null&&previous!==row.dataset.machineCode);
          previous=row.dataset.machineCode;content.append(row);}
      }
      if (!visible.length && !emptyCount) content.append(make('div', 'gantt-empty', 'この期間に計画はありません。必要に応じて表示期間や検索条件を変更してください。'));
      // 印刷時は画面の省略表示・非表示設定に関係なく、対象計画の備考を全文で添える。
      const notes = visible.filter(p => p.remarks);
      if (notes.length) {
        const appendix = make('section', 'gantt-print-notes');
        appendix.append(make('h2', '', '計画備考'));
        for (const p of notes) {
          const line = make('p', '', `${p.machine_code || ''} ／ ${window.PlanningLabels.planLabel(p)} ／ ${p.remarks}`);
          appendix.append(line);
        }
        content.append(appendix);
      }
      // 自動更新で見出しを置き換える場合、幅は維持して進行中のﾄﾞﾗｯｸﾞだけ解除。
      if (splitDrag) {
        const {handle, id} = splitDrag;
        splitDrag = null;
        gantt.classList.remove('gantt-column-resizing');
        if (handle.hasPointerCapture(id)) handle.releasePointerCapture(id);
      }
      gantt.replaceChildren(content);
      syncSplitHandle();
      // 時間軸の倍率変更時にも「見ていた日付」が大きく飛ばないようｽｸﾛｰﾙ位置を補正する。
      // 自動追従中だけ現在を含む時間枠を左端へ合わせる。手動閲覧中は位置を保持する。
      const currentSlot = options.focusNow && followNow && now >= first && now < last
        ? Math.max(0, nowX - dayWidth * 2 / 24) : null;
      // scrollｲﾍﾞﾝﾄより先に目標を記録し、自動移動を手動操作と誤判定しない。
      if (currentSlot !== null) autoScrollLeft = Math.min(currentSlot, Math.max(0, gantt.scrollWidth - gantt.clientWidth));
      gantt.scrollLeft = currentSlot !== null ? autoScrollLeft
        : options.resetScroll ? 0 : Math.round(oldScrollX * (previousWidth ? dayWidth / previousWidth : 1));
      autoScrollLeft = currentSlot !== null ? gantt.scrollLeft : null;
      gantt.scrollTop = oldScrollY;
      previousWidth = dayWidth;
      updateCalendarCaptions();
      updateMinimap(visible, first, last);
      const kpis = document.getElementById('gantt-kpis');
      if (kpis) {
        const countStatus = state => visible.filter(p => p.status === state).length;
        const countWarnings = visible.filter(p => (window.planningWarningTexts?.(p.id) || []).length).length;
        const chunks = [['表示計画', visible.length], ['進行中', countStatus('進行中')], ['未着手', countStatus('未着手')], ['完了', countStatus('完了')], ['付帯作業', visible.filter(isAuxiliary).length], ['注意あり', countWarnings], ['設備重複', conflicts.size]];
        kpis.replaceChildren(...chunks.map(([name, value]) => {
          const key = make('span', 'gantt-kpi'); key.append(make('strong', '', String(value)), document.createTextNode(' ' + name)); return key;
        }));
      }
      const capacity = document.getElementById('gantt-capacity-table');
      // 設備負荷は普段閉じているため、開いたときだけ集計・描画する。
      if (document.getElementById('gantt-capacity')?.open && capacity?.closest('.gantt-secondary')?.open) {
        const table = make('table', 'capacity-table');
        const hdr = make('thead', '');
        const tr = make('tr', '');
        ['設備', '計画件数', '占有時間', '付帯作業時間', '空き時間', '占有率', '警告件数'].forEach(v => tr.append(make('th', '', v)));
        hdr.append(tr); table.append(hdr);
        const body = make('tbody', '');
      const ranks=window.planningMachineRanks||{};
      const customOrder=document.getElementById('gantt-sort')?.value==='custom';
      const codes = [...new Set([...known.map(m => m.code), ...matches.map(p => p.machine_code)])].sort((a, b) =>
        (customOrder?(ranks[a]??Number.MAX_SAFE_INTEGER)-(ranks[b]??Number.MAX_SAFE_INTEGER):0)
        || a.localeCompare(b, 'ja', { numeric: true }));
        for (const code of codes) {
          const items = matches.filter(p => p.machine_code === code);
          const spans = items.map(p => ({            
a: Math.max(first, datetime(p.start_date, p.start_time)),
            b: Math.min(last, datetime(p.manual_end_date || p.calculated_end_date, p.manual_end_time || p.calculated_end_time))          
}))
            .filter(s => Number.isFinite(s.a) && Number.isFinite(s.b) && s.b > s.a).sort((a, b) => a.a - b.a);
          let occupied = 0, edge = -Infinity;
          for (const span of spans) { occupied += Math.max(0, span.b - Math.max(span.a, edge)); edge = Math.max(edge, span.b); }
          const busy = occupied / 3600000, total = days * 24;
          const accessory = items.filter(isAuxiliary).reduce((hours, p) => {
            const begin = Math.max(first, datetime(p.start_date, p.start_time));
            const finish = Math.min(last, datetime(p.manual_end_date || p.calculated_end_date, p.manual_end_time || p.calculated_end_time));
            return hours + Math.max(0, (finish - begin) / 3600000);
          }, 0);
          const warned = items.filter(p => (window.planningWarningTexts?.(p.id) || []).length).length;
          const line = make('tr', '');
          [code, String(items.length), busy.toFixed(1) + 'h', accessory.toFixed(1) + 'h', Math.max(0, total - busy).toFixed(1) + 'h', (busy / total * 100).toFixed(1) + '%', String(warned)]
            .forEach(v => line.append(make('td', '', v)));
          body.append(line);
        }
        table.append(body); capacity.replaceChildren(table);
      }
      window.PlanningAlert.clear(message);
      message.hidden = false;
      message.classList.remove('gantt-message-error');
      message.textContent = new Date(first).toISOString().slice(0, 10) + ' ～ ' + new Date(first + (days - 1) * dayMs).toISOString().slice(0, 10) +
        ' ｜ ' + visible.length + '件' + (matches.length > visible.length ? '（対象' + matches.length + '件、描画上限1200件：絞り込んでください）' : '') +
        (emptyCount ? ' / 空き設備 ' + emptyCount + '件' : '') + (conflicts.size ? ' ｜ 設備重複 ' + conflicts.size + '件（赤枠）' : '');
      window.planningDrawn?.();
    } catch (e) {
      if (e?.name === 'AbortError') return;
      window.PlanningAlert.render(message, failureStage === '描画'
        ? 'ｶﾞﾝﾄの描画に失敗しました。画面を再読み込みしてください。改善しない場合はﾌﾞﾗｳｻﾞのｺﾝｿｰﾙを確認してください。'
        : 'ｶﾞﾝﾄのﾃﾞｰﾀ取得に失敗しました。ﾛｸﾞｲﾝ状態・通信・DB接続を確認してください。');
      console.error('gantt/' + failureStage, e);
    }
  }
  // ｶﾞﾝﾄは「今日を左端」として初期化。表示可能な過去1か月～未来6か月は
  // 日付移動時に必要な範囲だけ取得し、半年分を一度にDOMへ生成しない。
  function updateNavigation() {
    if (!ganttWindow) return;
    const { days } = visualSettings();
    const current = ganttWindow.position(periodInput.value, ganttWindow.today(), days);
    if (current.adjusted) {
      // 表示幅を増やしたときも6か月先までの境界を超えない。
      periodInput.value = current.first;
      cached = null;
      cachedKey = null;
    }
    const range = ganttWindow.limits(ganttWindow.today(), days);
    const rangeLabel = document.getElementById('gantt-navigation-range');
    if (rangeLabel) rangeLabel.textContent = '閲覧範囲：' + range.earliest + ' ～ ' + range.latest;
    if (currentDateInput) {
      currentDateInput.min = range.earliest;
      currentDateInput.max = range.lastStart;
      currentDateInput.value = periodInput.value;
    }
    document.querySelectorAll('#planning-workbench .timeline-toolbar [data-shift]').forEach(button => {
      const requested = ganttWindow.shift(periodInput.value, button.dataset.shift);
      button.disabled = requested < range.earliest || requested > range.lastStart;
    });
  }

  function jump(date) {
    if (!ganttWindow || !ganttWindow.toMs(date)) return;
    setFollowNow(false);
    const { days } = visualSettings();
    const result = ganttWindow.position(date, ganttWindow.today(), days);
    if (result.first === periodInput.value) {
      gantt.scrollLeft = 0;
      updateNavigation();
      return;
    }
    periodInput.value = result.first;
    cached = null;
    cachedKey = null;
    previousWidth = 0;
    updateNavigation();
    draw({ resetScroll: true });
    // 閲覧範囲の端では日付欄を補正する。通常の案内通知は表示しない。
  }

  function shift(step) {
    if (!ganttWindow) return;
    jump(ganttWindow.shift(periodInput.value, step));
  }

  currentDateInput?.addEventListener('change', event => {
    if (event.target.value) jump(event.target.value);
  });

  window.planningGantt = { jump, shift, draw };
  document.getElementById('gantt-group-mode')?.addEventListener('change', () => draw({resetScroll:true,focusNow:followNow}));
  document.getElementById('gantt-groups-expand')?.addEventListener('click', () => { collapsedGroups.clear();saveGroupFold();draw(); });
  document.getElementById('gantt-groups-collapse')?.addEventListener('click', () => {
    for (const group of cached?.groups || []) collapsedGroups.add(String(group.id));
    saveGroupFold();draw();
  });
  window.addEventListener('planning-refresh', () => { cached = null; cachedKey = null; previousWidth = 0; updateNavigation(); draw({focusNow:followNow}); });
  // ｷｰﾜｰﾄﾞや状態の変更は取得済み計画を再利用し、検索中の通信量を抑える。
  window.addEventListener('planning-filter-change', () => draw({focusNow:followNow}));
  window.addEventListener('planning-view', () => { updateNavigation(); draw({ resetScroll: true, focusNow: followNow }); });
  document.getElementById('scale')?.addEventListener('change', () => {
    // 自動倍率が有効な工程表ではworkbench.jsが切替後に再描画するため、二重描画を避ける。
    if (document.getElementById('planning-workbench') && document.getElementById('gantt-auto-zoom')?.checked) return;
    updateNavigation();
    draw({ resetScroll: true, focusNow: followNow });
  });
  document.getElementById('gantt-create')?.addEventListener('click', () => { cached = null; cachedKey = null; draw(); });
  document.getElementById('gantt-capacity')?.addEventListener('toggle', event => {
    if (event.target.open) draw();
  });
  updateNavigation();
  // 前回の表示基準日が現在の稼働日を含まない場合だけ当日に戻す。
  if (!nowPlacement() && !new URLSearchParams(location.search).has('from')) {
    periodInput.value = operatingToday();
    updateNavigation();
  }
  if (!nowPlacement()) setFollowNow(false);
  draw({ focusNow: true });
  lastClockSlot = nowPlacement()?.slotLeft ?? null;
  // 時間枠が進んだときだけ再描画する。分単位の現在線は軽いDOM更新で追従させる。
  setInterval(() => {
    const today = operatingToday();
    const changedDay = today !== lastClockDay;
    lastClockDay = today;
    if (changedDay && followNow) {
      periodInput.value = today;
      cached = null; cachedKey = null; previousWidth = 0;
      updateNavigation();
    }
    const placement = nowPlacement();
    if (placement) for (const marker of gantt.querySelectorAll('.today-marker'))
      marker.style.left = placement.markerLeft + 'px';
    const slot = placement?.slotLeft ?? null;
    if (changedDay || (followNow && slot !== lastClockSlot)) draw({ focusNow: followNow });
    lastClockSlot = slot;
  }, 60000);
}
