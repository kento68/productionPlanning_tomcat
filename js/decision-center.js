/* 生産判断支援：閲覧・比較だけでは計画を変更しない。全ての文字列をtextContentで扱う。 */
(() => {
  'use strict';
  const root = document.getElementById('decision-center'); if (!root) return;
  const ctx = document.body.dataset.context;
  const csrf = root.dataset.csrf;
  const editable = root.dataset.edit === 'true';
  const $ = id => document.getElementById(id);
  const el = (tag, value, klass) => {
    const node = document.createElement(tag);
    if (value != null) node.textContent = String(value);
    if (klass) node.className = klass;
    return node;
  };
  const link = (label, path) => { const node = el('a', label); node.href = ctx + path; return node; };
  const info = value => { $('decision-message').textContent = value; };
  const fmt = value => Number(value || 0).toLocaleString('ja-JP');
  const params = values => new URLSearchParams(values);
  async function api(action, body) {
    const url = ctx + '/DecisionCenter';
    const cfg = { credentials: 'same-origin', headers: { Accept: 'application/json' } };
    if (body) { cfg.method = 'POST'; cfg.headers['X-CSRF-Token'] = csrf; cfg.body = params({ action, ...body }); }
    else cfg.method = 'GET';
    const response = await fetch(body ? url : url + '?action=' + encodeURIComponent(action), cfg);
    if (response.redirected) throw Error('ﾛｸﾞｲﾝの有効期限が切れています。');
    const result = await response.json();
    if (!response.ok) throw Error(result.error || '取得に失敗しました。');
    return result;
  }
  const bind = (id, fn) => $(id)?.addEventListener('click', async () => {
    try {
      for(const input of $(id).closest('.decision-controls')?.querySelectorAll('input[type=number]') || []) {
        if(!input.checkValidity() || (input.value && !/^[0-9]+(?:\.[0-9]+)?$/.test(input.value))) { input.reportValidity(); throw Error('数値の形式・範囲を確認してください。'); }
      }
      await fn();
    } catch (error) { info(error.message); }
  });
  const clear = id => { $(id).replaceChildren(); return $(id); };
  let activeScenario = null;
  // 重大度付きのお知らせは専用JSへ統合。改善操作のﾊﾟﾈﾙでは二重取得しない。

  // 代替設備は適合登録済みだけ。候補の選択後も工程表で手動編集・保存確認が必要。
  bind('decision-alternatives-go', async () => {
    const plan = $('decision-alternative-plan').value;
    if (!plan) throw Error('計画IDを入力してください。');
    const rows = await fetch(ctx + '/DecisionCenter?action=alternatives&plan=' + encodeURIComponent(plan), { credentials: 'same-origin' }).then(async response => {
      const data = await response.json(); if (!response.ok) throw Error(data.error); return data;
    });
    const host = clear('decision-alternatives');
    if (!rows.length) host.append(el('p', '登録済みの適合設備に、提示可能な空き枠がありません。'));
    for (const row of rows) {
      const entry = el('div', null, 'decision-entry');
      entry.append(el('strong', row.machine), el('span', row.start.replace('T', ' ') + ' ～ ' + row.end.replace('T', ' ')),
        el('small', '実成形 '+fmt(row.processMinutes)+'分 / 非稼働中断 '+fmt(row.stoppedMinutes)+'分 / 待機 '+fmt(row.waitingMinutes)+'分'),
        link('この設備で変更内容を確認', '/Plans?alternativePlan='+encodeURIComponent(plan)+
          '&altMachine='+encodeURIComponent(row.machine)+'&altStart='+encodeURIComponent(row.start)+
          '&altEnd='+encodeURIComponent(row.end)+'&altCycle='+encodeURIComponent(row.cycleSeconds)+
          '&altCavities='+encodeURIComponent(row.cavities)+'&altMinutes='+encodeURIComponent(row.processMinutes)));
      host.append(entry);
    }
    host.append(el('p', '設備適合は登録済みの確認結果だけを使用します。稼働時間・休日・停止を考慮した候補ですが、段取りや現場条件は保存前に確認してください。', 'decision-hint'));
  });
  bind('decision-eligible-save', async () => {
    if (!confirm('設備の適合とｻｲｸﾙ・取り数を確認したうえで登録しますか？')) return;
    info((await api('eligibilitySave', { item: $('decision-eligible-item').value, machine: $('decision-eligible-machine').value, cycle: $('decision-eligible-cycle').value, cavities: $('decision-eligible-cavities').value })).message);
  });

  // 段取り時間の比較は読取のみ。実際の順序変更は工程表の変更前後確認から行う。
  bind('decision-sequence-go', async () => {
    const machine = $('decision-sequence-machine').value.trim(); if (!machine) throw Error('設備を入力してください。');
    const response = await fetch(ctx + '/DecisionCenter?action=sequence&machine=' + encodeURIComponent(machine), { credentials: 'same-origin' });
    const data = await response.json(); if (!response.ok) throw Error(data.error);
    const host = clear('decision-sequence');
    const current = data.currentMinutes, proposed = data.proposedMinutes;
    host.append(el('p', '現状：' + current + '分 ／ 同条件をまとめた案：' + proposed + '分 ／ 理論差：' + (current - proposed) + '分'));
    host.append(el('p', data.notice, 'decision-hint'));
    if (!(data.configured || []).length) host.append(el('p', '段取り基準時間が未設定です。数値評価はできません。'));
    else if (editable) host.append(link('工程表で順序変更案を確認', '/Plans?sequencePreview=' + encodeURIComponent(machine)));
    const list = el('details');const title = el('summary', '提案の並び順（最大100件）');list.append(title);
    for (const row of data.proposal || []) list.append(el('p', '#' + row.id + ' ' + row.name + ' ／ ' + [row.material, row.color, row.mold].filter(Boolean).join('・')));
    host.append(list);
  });
  bind('decision-setup-save', async () => info((await api('setupAttributeSave', {
    plan: $('decision-setup-plan').value, material: $('decision-setup-material').value, color: $('decision-setup-color').value
  })).message));
  bind('decision-rule-save', async () => info((await api('setupStandardSave', {
    attribute: $('decision-rule-kind').value, minutes: $('decision-rule-minutes').value
  })).message));

  // 複数案は独立したJSONとして保持。編集時は画面に表示した版番号で楽観ﾛｯｸする。
  async function loadScenarios() {
    const result = await api('compare');
    const host = clear('decision-scenario-compare');const table = el('table');
    const head = el('tr'); ['案', '納期遅れ件数', '設備稼働時間（30日）', '設備重複件数', '比較'].forEach(v => head.append(el('th', v)));
    const thead = el('thead');thead.append(head);table.append(thead);const tbody = el('tbody');
    function row(name, value, id) {
      const tr = el('tr');tr.append(el('td', name), el('td', fmt(value.overdue)), el('td', fmt(value.loadHours) + '時間'), el('td', fmt(value.overlap)));
      const cell = el('td');
      if (id && editable) cell.append(link('保存前確認へ', '/Plans?scenarioPreview=' + encodeURIComponent(id)));
      else cell.append(el('span', id ? '閲覧のみ' : '現在の計画'));
      tr.append(cell);tbody.append(tr);
    }
    row('本番計画', result.actual);
    const select = $('decision-scenario-select'), previous = select.value;
    select.replaceChildren(new Option('案を選択', ''));
    for (const s of result.scenarios || []) { row(s.name, s, s.id); select.append(new Option(s.name + '（#' + s.id + '）', s.id)); }
    if ([...select.options].some(opt => opt.value === previous)) select.value = previous;
    table.append(tbody);host.append(table);
  }
  bind('decision-scenario-create', async () => {
    const name = $('decision-scenario-name').value.trim();if (!name) throw Error('案の名前を入力してください。');
    const response = await api('scenarioCreate', { name });info(response.message);await loadScenarios();$('decision-scenario-select').value = String(response.id);
    await openScenario();
  });
  async function openScenario() {
    const id = $('decision-scenario-select').value;
    if (!id) throw Error('案を選択してください。');
    const response = await fetch(ctx + '/DecisionCenter?action=scenario&id=' + encodeURIComponent(id), { credentials: 'same-origin' });
    const data = await response.json();if (!response.ok) throw Error(data.error);
    activeScenario = data;
    const host = clear('decision-scenario-edit');
    host.append(el('p', data.name + ' ／ ' + data.draft.length + '件。変更する計画の開始・終了日時・設備のみ編集できます。', 'decision-hint'));
    const filter = ($('decision-scenario-filter')?.value || '').trim().toLowerCase();
    const visible = data.draft.filter(p => !filter || [p.id,p.display_name,p.order_no]
      .some(v => String(v || '').toLowerCase().includes(filter)));
    if (visible.length > 50) host.append(el('p', '最大50件を表示しています。検索すると別の計画も編集できます。', 'decision-hint'));
    for (const plan of visible.slice(0,50)) {
      const line = el('div',null,'decision-scenario-edit-row');
      line.append(el('span', '#' + plan.id + ' ' + plan.display_name));
      const machine = document.createElement('label');machine.append(el('span','設備'));
      const machineInput = el('input');machineInput.value = plan.machine_code || '';machineInput.maxLength=255;machine.append(machineInput);
      const from = document.createElement('label');from.append(el('span','開始'));
      const start = el('input');start.type = 'datetime-local'; start.value = (plan.start_date && plan.start_time) ? plan.start_date + 'T' + plan.start_time.slice(0,5) : '';from.append(start);
      const until = document.createElement('label');until.append(el('span','終了'));
      const endDay = plan.manual_end_date || plan.calculated_end_date, endTime = plan.manual_end_time || plan.calculated_end_time;
      const end = el('input');end.type = 'datetime-local';end.value = endDay && endTime ? endDay + 'T' + endTime.slice(0,5) : '';until.append(end);
      line.append(machine,from,until);
      if (editable) {
        const save = el('button','案に保存');save.type='button';
        save.addEventListener('click',async()=>{
          try {
            const result = await api('scenarioEdit', { id:data.id, version:activeScenario.version,
              plan:plan.id,machine:machineInput.value,start:start.value,end:end.value });
            info(result.message);await openScenario();await loadScenarios();
          } catch(error){info(error.message);}
        });
        line.append(save);
      }
      host.append(line);
    }
  }
  bind('decision-scenario-open',openScenario);
  $('decision-scenario-filter')?.addEventListener('input', () => { if(activeScenario) openScenario().catch(error=>info(error.message)); });

  async function refreshNotes() {
    const notes = await api('notes'), host = clear('decision-notes');
    for (const row of notes) {
      const line = el('div',null,'decision-entry');
      line.append(el('strong', row.machine), el('span', row.shift), el('span', row.content),
        el('small', row.author + ' / ' + row.created));
      if (row.plan_id) line.append(link('計画へ移動','/Plans?focus=' + encodeURIComponent(row.plan_id)));
      if (row.resolved) line.append(el('span','対応済み'));
      else if (editable) {
        const done = el('button','対応済みにする');done.type='button';
        done.addEventListener('click',async()=>{
          try { await api('noteResolve',{id:row.id});await refreshNotes(); } catch(error){info(error.message);}
        });line.append(done);
      }
      host.append(line);
    }
    if(!notes.length)host.append(el('p','本日の引継ぎﾒﾓはありません。'));
  }
  bind('decision-note-save',async()=>{
    const result=await api('noteAdd',{machine:$('decision-note-machine').value,plan:$('decision-note-plan').value,
      shift:$('decision-note-shift').value,content:$('decision-note-content').value});
    $('decision-note-content').value='';info(result.message);await refreshNotes();
  });
  async function refresh() {
    await Promise.all([loadScenarios(),refreshNotes()]);
    info('最新の計画・実績に基づく情報を表示しています。');
  }
  bind('decision-refresh',refresh);
  // ｻｲﾄﾞﾊﾟﾈﾙを開くまで重い比較一覧の取得を行わない。
  const disclosure = $('decision-tools-panel');
  let loaded = false;
  disclosure?.addEventListener('toggle', () => {
    if (disclosure.open && !loaded) {
      loaded = true;
      refresh().catch(error => { loaded = false; info(error.message); });
    }
  });
})();
