/* ==================================================
 * ① ｶﾞﾝﾄの高度な操作：固定・分割・逆算・ｽﾅｯﾌﾟｼｮｯﾄ・設備稼働
 * ② 直感的な操作：右ｸﾘｯｸ・進捗帯・設備折りたたみ・Ctrl+S
 * ｻｰﾊﾞｰはPlanning / PlanningExtras / Actuals。保存は従来の差分確認を使用。
 * ================================================== */
(() => {
  'use strict';
  const root = document.getElementById('planning-workbench'); if (!root) return;
  const ctx = document.body.dataset.context, $ = id => document.getElementById(id);
  const csrf = root.dataset.csrf;
  const make = (tag, label, cls) => { const el = document.createElement(tag); if (label !== undefined) el.textContent = String(label); if (cls) el.className = cls; return el; };
  const notify = (text, type) => { const el = $('board-message'); if (type === 'error' && text) window.PlanningAlert.render(el, text, { dismissible: true }); else window.PlanningAlert.clear(el); };
  const permission = $('advanced-actions')?.dataset.permission || 'view';
  const editable = permission !== 'view', admin = permission === 'admin';
  const canDelete = root.dataset.canDelete === 'true';
  // 共有納期の入力表示はY/M/Dに揃え、Servletへは従来のISO日付を渡す。
  const dueText=value=>String(value||'').replace(/^(\d{4})-(\d{2})-(\d{2})$/,(all,y,m,d)=>`${y}/${Number(m)}/${Number(d)}`);
  const dueIso=value=>{
    const raw=String(value||'').normalize('NFKC').trim();if(!raw)return '';
    const match=/^(\d{4})[/-](\d{1,2})[/-](\d{1,2})$/.exec(raw);
    if(!match)throw Error('納期は年/月/日で入力してください。');
    const y=Number(match[1]),m=Number(match[2]),d=Number(match[3]);
    const check=new Date(Date.UTC(y,m-1,d));
    if(check.getUTCFullYear()!==y||check.getUTCMonth()+1!==m||check.getUTCDate()!==d)
      throw Error('存在しない納期です。');
    return `${match[1]}-${String(m).padStart(2,'0')}-${String(d).padStart(2,'0')}`;
  };
  // 設備行の折りたたみ状態は工場・利用者別にﾌﾞﾗｳｻﾞへ保存する。
  const collapseKey = 'planning-collapse:' + document.body.dataset.factory + ':' + root.dataset.user;
  const initiallyCompressed = (() => { try { return localStorage.getItem(collapseKey) === '1'; } catch (e) { return false; } })();
  let state = {}, progress = new Map(), lrProgress = new Map(), compressed = initiallyCompressed, menu;
  // 追加機能も既存のCSRFと権限検査を通す。DB更新は必ずServlet側で行う。
  async function api(route, action, values) {
    const url = new URL(ctx + '/' + route, location.origin); url.searchParams.set('action', action);
    const config = { credentials: 'same-origin', headers: { Accept: 'application/json' } };
    if (values) { config.method = 'POST'; config.headers['X-CSRF-Token'] = csrf; config.body = new URLSearchParams({ action, ...values }); }
    const response = await fetch(url, config);
    if (response.redirected) throw Error('ﾛｸﾞｲﾝの有効期限が切れました。');
    let data; try { data = await response.json(); } catch (ex) { throw Error('応答を読み取れません。'); }
    if (!response.ok) throw Error(data.error || '操作に失敗しました。');
    return data;
  }
  const selected = () => (window.planningAllVisible?.() || []).filter(p => window.planningIsSelected?.(p.id));
  function one() { const plans = selected(); if (plans.length !== 1) throw Error('操作する計画を1件だけ選択してください。'); return plans[0]; }
  async function proposal(action, args) { const data = await api('Planning', action, args); window.planningExternalPreview?.(data); }
  async function readPlanning(action, params = {}) {
    const url = new URL(ctx + '/Planning', location.origin); url.searchParams.set('action', action);
    for (const [key,value] of Object.entries(params)) url.searchParams.set(key,String(value));
    const response = await fetch(url,{credentials:'same-origin',headers:{Accept:'application/json'}});
    const data = await response.json();
    if (!response.ok) throw Error(data.error || 'ｸﾞﾙｰﾌﾟ情報を取得できません。');
    return data;
  }
  // 右ｸﾘｯｸの色指定は保存前に左右を見比べられるよう、同じﾀﾞｲｱﾛｸﾞで確認する。
  function chooseColors(currentLeft, currentBar) {
    return new Promise(resolve => {
      const dialog=make('dialog',undefined,'planning-color-dialog');
      const title=make('h3','計画の色を設定');dialog.append(title);
      const left=make('input');left.type='color';left.value=/^#[0-9A-Fa-f]{6}$/.test(currentLeft||'')?currentLeft:'#e8f2f0';
      const bar=make('input');bar.type='color';bar.value=/^#[0-9A-Fa-f]{6}$/.test(currentBar||'')?currentBar:'#2672c8';
      const leftDefault=make('input');leftDefault.type='checkbox';leftDefault.checked=!currentLeft;
      const barDefault=make('input');barDefault.type='checkbox';barDefault.checked=!currentBar;
      // 1回の選択で左固定欄と時間軸の計画行背景を揃える。計画ﾊﾞｰ自体の状態色は維持する。
      const presets=[
        ['青','#E8F1FB','#72A8E2'],['緑','#E8F4EC','#7FC49A'],
        ['紫','#F2ECF9','#AC96D9'],['橙','#FFF2E2','#E9B479'],
        ['桃','#FCECEF','#E8A0AD'],['灰','#EDF2F5','#A9BCC9']
      ];
      const presetTitle=make('p','配色ﾃﾝﾌﾟﾚｰﾄ','planning-color-preset-title');dialog.append(presetTitle);
      const presetList=make('div',undefined,'planning-color-presets');dialog.append(presetList);
      const presetButtons=[];
      for(const [name,leftColor,barColor] of presets){
        const button=make('button',undefined,'planning-color-preset');button.type='button';
        button.title=name+'：左固定欄と計画行の背景色をまとめて設定';
        const chips=make('span',undefined,'planning-color-preset-chips');
        const leftChip=make('span');leftChip.style.backgroundColor=leftColor;
        const barChip=make('span');barChip.style.backgroundColor=barColor;
        chips.append(leftChip,barChip);button.append(chips,make('span',name));
        button.addEventListener('click',()=>{
          left.value=leftColor.toLowerCase();bar.value=barColor.toLowerCase();
          leftDefault.checked=false;barDefault.checked=false;update();
        });
        presetList.append(button);presetButtons.push([button,leftColor,barColor]);
      }
      for(const [caption,picker,standard] of [['左固定欄',left,leftDefault],['計画行の背景',bar,barDefault]]){
        const row=make('div',undefined,'planning-color-row');
        picker.setAttribute('aria-label',caption+'の色');
        const reset=make('label',undefined,'planning-color-standard');
        reset.append(standard,document.createTextNode('標準色'));
        row.append(make('span',caption,'planning-color-row-title'),picker,reset);
        dialog.append(row);
      }
      const preview=make('div',undefined,'planning-color-preview');
      const leftSample=make('span','設備・品番 / 状態');
      // 行背景だけを選択色の淡色で確認し、ﾊﾞｰは変更されない状態色で示す。
      const barSample=make('span',undefined,'planning-color-track-preview');
      const barPreview=make('span','計画ﾊﾞｰ（状態色）');barSample.append(barPreview);
      preview.append(leftSample,barSample);dialog.append(preview);
      const update=()=>{
        leftSample.style.backgroundColor=leftDefault.checked?'#e8f2f0':left.value;
        barSample.style.setProperty('--plan-track-color',barDefault.checked?'#fff':bar.value);
        barPreview.style.backgroundColor='#8ca3b5';
        for(const [button,leftColor,barColor] of presetButtons){
          const active=!leftDefault.checked&&!barDefault.checked&&
            left.value.toLowerCase()===leftColor.toLowerCase()&&bar.value.toLowerCase()===barColor.toLowerCase();
          button.classList.toggle('is-selected',active);
          button.setAttribute('aria-pressed',String(active));
        }
      };
      for(const input of [left,bar,leftDefault,barDefault])input.addEventListener('input',update);
      update();
      const actions=make('div',undefined,'planning-color-actions');
      const cancel=make('button','ｷｬﾝｾﾙ');cancel.type='button';cancel.addEventListener('click',()=>dialog.close());
      const save=make('button','色を保存');save.type='button';save.addEventListener('click',()=>{
        dialog.result={leftColor:leftDefault.checked?'':left.value,barColor:barDefault.checked?'':bar.value};dialog.close();
      });
      actions.append(cancel,save);dialog.append(actions);
      dialog.addEventListener('close',()=>{const result=dialog.result||null;dialog.remove();resolve(result);},{once:true});
      document.body.append(dialog);dialog.showModal();
    });
  }
  async function write(action, args) { const data = await api('PlanningExtras', action, args); notify(data.message || '変更しました。'); await load(); await window.planningExternalReload?.(); }
  const handler = (id, func) => $(id)?.addEventListener('click', async () => { try { await func(); } catch (ex) { notify(ex.message, 'error'); } });
  handler('advanced-colors-batch',async()=>{
    const plans=selected();if(!plans.length)throw Error('色を変更する計画を選択してください。');
    const colors=await chooseColors(plans[0].left_color,plans[0].bar_color);if(!colors)return;
    await proposal('batch',{selection:JSON.stringify(plans.map(p=>({id:p.id,version:p.version}))),
      operation:'colors',argument:JSON.stringify(colors)});
  });
  handler('advanced-lock', async () => { const p = one(); const reason = prompt('計画の固定理由（省略可能）', '確定'); if (reason === null) return; await write('lock', { plan: p.id, version: p.version, reason }); });
  handler('advanced-unlock', async () => { const p = one(); if (!admin) throw Error('固定解除は管理者のみです。'); if (!confirm('固定を解除しますか？')) return; await write('unlock', { plan: p.id, version: p.version }); });
  // 工程の実績数量を勝手に割らず、状態のみを確認画面経由で変更する。
  for (const [button, status] of [['advanced-pause', '停止中'], ['advanced-resume', '進行中']]) {
    handler(button, async () => {
      const p = one();
      if (!confirm('計画 #' + p.id + ' の状態を「' + status + '」に変更しますか？ 日程と実績数は変更しません。')) return;
      await proposal('batch', { selection: JSON.stringify([{ id: p.id, version: p.version }]), operation: 'status', argument: status });
    });
  }
  handler('advanced-split', async () => {
    const p = one(); const initial = p.start_date + 'T' + String(p.start_time || '08:00').slice(0, 5);
    const at = prompt('分割日時を入力してください（例：2026-11-25T12:00）', initial);
    if (at === null) return; if (!/^\d{4}-\d{2}-\d{2}T\d{2}:00$/.test(at)) throw Error('分割日時は1時間単位で入力してください。');
    await proposal('split', { id: p.id, version: p.version, at });
  });
  handler('advanced-auto-setup', async () => {
    const p = one(); if (!confirm('品目の段取時間を使って型替えを挿入し、後続を繰り下げます。差分を確認しますか？')) return;
    await proposal('autoSetup', { id: p.id, version: p.version });
  });
  handler('advanced-due', async () => {
    const p = one(); if (!confirm('計画の納期と工数から開始日時を逆算します。変更差分を確認しますか？')) return;
    await proposal('dueBackwards', { id: p.id, version: p.version });
  });
  handler('advanced-issues', async () => {
    const control = $('gantt-warnings-only'); if (!control) return; control.checked = !control.checked; control.dispatchEvent(new Event('change', { bubbles: true }));
    notify(control.checked ? '警告のある計画だけ表示しています。' : '全計画を表示します。');
  });
  handler('snapshot-create', async () => {
    if (!admin) throw Error('管理者のみ操作できます。');
    const title = $('snapshot-title').value.trim(); if (!title) throw Error('保存名を入力してください。');
    if (!confirm('現在の全計画を保存時点として記録します。計画自体は変更しません。')) return;
    await write('snapshotCreate', { title, type: $('snapshot-type').value });
  });
  handler('snapshot-restore', async () => {
    if (!admin) throw Error('復元ﾌﾟﾚﾋﾞｭｰは管理者のみです。');
    if (!$('snapshot-select').value) throw Error('比較対象の保存時点を選択してください。');
    if (!confirm('現在との差異を表示します。確定するまではDBを変更しません。')) return;
    await proposal('snapshotRestore', { id: $('snapshot-select').value });
  });
  handler('advanced-map-save', async () => {
    if (!admin) throw Error('管理者のみ登録できます。');
    await write('machineMapSet', {
      source: $('advanced-map-source').value, rawMachine: $('advanced-map-old').value,
      planMachine: $('advanced-map-new').value
    });
  });
  handler('advanced-hours-add', async () => {
    if (!admin) throw Error('管理者のみ操作できます。');
    const machine = $('advanced-machine').value.trim();
    const weekday = $('advanced-weekday').value;
    const start = $('advanced-hours-start').value, end = $('advanced-hours-end').value;
    if (!machine || !start || !end || start === end) throw Error('設備と稼働時間を確認してください。');
    const day=['','月','火','水','木','金','土','日'][Number(weekday)] || '?';
    if (!await confirmNonworkImpact('MACHINE', machine, `設備 ${machine}・${day}曜 ${start}〜${end}の稼働時間を登録`)) return;
    await write('hoursAdd', {
      machine, weekday, start, end
    });
  });
  // 非稼働枠の変更は既存計画の日時に影響し得るため、登録前に対象候補を確認する。
  async function confirmNonworkImpact(scope, machine, verb) {
    // GETの条件は検索ﾊﾟﾗﾒｰﾀで渡す。共通apiはaction専用のため別URLを使う。
    const url = new URL(ctx + '/PlanningExtras', location.origin);
    url.searchParams.set('action', 'nonworkingImpacts'); url.searchParams.set('scope', scope);
    if (scope === 'MACHINE') url.searchParams.set('machine', machine);
    const response = await fetch(url, { credentials: 'same-origin', headers: { Accept: 'application/json' } });
    const data = await response.json();
    if (!response.ok) throw Error(data.error || '影響を確認できません。');
    return confirm(verb + 'します。登録済み計画の開始・完了日時を自動更新します。直近の影響候補は' + data.count + '件' + (data.truncated ? '以上' : '') + 'です。手動日時・固定済み計画や設備重複に影響する場合は保存しません。');
  }
  handler('advanced-nonwork-add', async () => {
    if (!admin) throw Error('管理者のみ操作できます。');
    const scope = $('advanced-nonwork-scope').value, machine = $('advanced-machine').value.trim();
    if (scope === 'MACHINE' && !machine) throw Error('設備を選択してください。');
    const start = $('advanced-nonwork-start').value, end = $('advanced-nonwork-end').value;
    if (!start || !end || start === end) throw Error('非稼働の開始・終了時刻を確認してください。');
    const day=['','月','火','水','木','金','土','日'][Number($('advanced-nonwork-weekday').value)] || '?';
    if (!await confirmNonworkImpact(scope, machine, `${day}曜 ${start}〜${end}の非稼働時間を登録`)) return;
    await write('nonworkingAdd', { scope, machine, weekday: $('advanced-nonwork-weekday').value, start, end });
  });
  handler('advanced-downtime-add', async () => {
    if (!admin) throw Error('管理者のみ操作できます。');
    if (!confirm('設備停止を登録します。停止時間に重なる既存計画は、あとで調整する必要があります。')) return;
    await write('downtimeAdd', {
      machine: $('advanced-machine').value, start: $('advanced-down-start').value,
      end: $('advanced-down-end').value, reason: $('advanced-down-reason').value
    });
  });
  // 管理設定・設備停止・対応表は最新状態で表示する。画面初期値をDBへ書き戻さない。
  async function load() {
    try {
      state = await api('PlanningExtras', 'overview');
      const selector = $('snapshot-select'); const previous = selector.value;
      selector.replaceChildren(new Option('保存時点を選択', ''), ...(state.snapshots || []).map(x => new Option(
        '#' + x.id + ' ' + x.title + ' [' + (x.snapshot_type === 'SCENARIO' ? '案' : '基準') + '] ' + x.created_at, x.id)));
      selector.value = previous;
      const list = $('advanced-hour-list'); list.replaceChildren(make('strong', '登録済み稼働時間'));
      for (const rule of state.hours || []) {
        const box = make('div', undefined, 'advanced-rule'), label = make('span', rule.machine_code + ' / ' + ['', '月', '火', '水', '木', '金', '土', '日'][Number(rule.weekday)] + ' ' + rule.start_time + '–' + rule.end_time);
        box.append(label); if (admin) {
          const btn = make('button', '削除'); btn.type = 'button'; btn.addEventListener('click', async () => {
            try {
              const day=['','月','火','水','木','金','土','日'][Number(rule.weekday)] || '?';
              if (!await confirmNonworkImpact('MACHINE', rule.machine_code, `設備 ${rule.machine_code}・${day}曜 ${String(rule.start_time).slice(0,5)}〜${String(rule.end_time).slice(0,5)}の稼働時間を削除`)) return;
              await write('hoursDelete', { id: rule.id });
            } catch (e) { notify(e.message, 'error'); }
          }); box.append(btn);
        } list.append(box);
      }
      const nonwork = $('advanced-nonwork-list'); nonwork.replaceChildren(make('strong', '登録済み非稼働時間'));
      for (const rule of state.nonworking || []) {
        if (rule.scope_type === 'PLAN') continue;
        const scope = rule.scope_type === 'FACTORY' ? '工場共通' : rule.machine_code;
        const label = scope + ' / ' + ['', '月', '火', '水', '木', '金', '土', '日'][Number(rule.weekday_no)] +
          ' ' + String(rule.start_time).slice(0, 5) + '–' + String(rule.end_time).slice(0, 5);
        const box = make('div', undefined, 'advanced-rule'); box.append(make('span', label));
        if (admin) {
          const button = make('button', '解除'); button.type = 'button';
          button.addEventListener('click', async () => {
            try {
              if (!await confirmNonworkImpact(rule.scope_type, rule.machine_code || '', '非稼働時間を解除')) return;
              await write('nonworkingDelete', { id: rule.id, version: rule.version });
            } catch (ex) { notify(ex.message, 'error'); }
          }); box.append(button);
        }
        nonwork.append(box);
      }
      const dlist = $('advanced-down-list'); dlist.replaceChildren(make('strong', '設備の停止予定'));
      for (const down of state.downtimes || []) {
        const box = make('div', undefined, 'advanced-rule'); box.append(make('span', down.machine_code + ' / ' + down.start_at + '～' + down.end_at + ' / ' + down.reason));
        if (admin) {
          const btn = make('button', '解除'); btn.type = 'button'; btn.addEventListener('click', async () => {
            if (!confirm('停止時間を解除しますか？')) return; try { await write('downtimeDelete', { id: down.id }); } catch (e) { notify(e.message, 'error'); }
          }); box.append(btn);
        } dlist.append(box);
      }
      const choices = $('advanced-machine-options'); choices.replaceChildren();
      const machines = window.planningMachineOptions?.() || []; for (const m of machines) choices.append(new Option(window.PlanningLabels.machineLabel(m), m.code));
      const maps = $('advanced-mapping-list'); maps.replaceChildren(make('strong', '登録済みの設備対応'));
      for (const x of state.machineMaps || []) maps.append(make('p', x.source_system + '：' + x.source_machine_code + ' → ' + x.plan_machine_code));
      await loadMaterial(); applyProgress();
    } catch (ex) { notify('高度な設定を読めません：' + ex.message + '（DB移行を確認してください）', 'error'); }
  }
  async function loadMaterial() {
    const box = $('advanced-material-list'); box.replaceChildren();
    try {
      const rows = await api('PlanningExtras', 'materials');
      if (!rows.length) { box.append(make('p', '対象品目の材料構成が未登録、または対象計画がありません。')); return; }
      const table = make('table'); table.className = 'advanced-material-table';
      const thead = make('thead'), tr = make('tr');['材料', '必要kg', '最新在庫kg', '判定'].forEach(v => tr.append(make('th', v))); thead.append(tr); table.append(thead);
      const body = make('tbody'); for (const r of rows) {
        const row = make('tr');
        for (const value of [r.material, r.requiredKg ?? '—', r.stockKg ?? '未設定', r.state]) row.append(make('td', value));
        if (r.state === '不足') row.classList.add('actual-status-late'); body.append(row);
      }
      table.append(body); box.append(table);
    } catch (ex) { box.append(make('p', ex.message)); }
  }
  // 既存ｶﾞﾝﾄのｽﾃｰﾀｽ色を保ち、ﾊﾞｰ下端に日報進捗を重ねる。
  // 実績は成形日報のみ。計画に手配番号がない場合はﾊﾞｰに進捗を描画しない。
  async function fetchProgress() {
    try {
      const [data,sides]=await Promise.all([api('Actuals','progress'),api('Actuals','lrProgress')]);
      progress=new Map(data.map(p=>[String(p.plan_id),p]));lrProgress=new Map();
      for(const side of sides) {
        const key=String(side.plan_id);
        if(!lrProgress.has(key))lrProgress.set(key,[]);
        lrProgress.get(key).push(side);
      }
      // Excel形式表示も左右それぞれの手配No.完全一致実績を再利用する。
      window.planningLrProgressFor=(planId,side)=>
        (lrProgress.get(String(planId))||[]).find(item=>item.side===side)||null;
      applyProgress();
      window.planningExcelRefresh?.();
    }
    catch (ex) { notify('日報進捗は未連携です：' + ex.message, 'error'); }
  }
  function applyProgress() {
    const locks = new Set((state.locks || []).map(v => String(v.plan_id)));
    document.querySelectorAll('#gantt [data-plan-id]').forEach(bar => {
      const id = String(bar.dataset.planId), p = progress.get(id), locked = locks.has(id);
      const old = bar.querySelector('.advanced-progress'); old?.remove();
      const oldLock = bar.querySelector('.advanced-locked'); oldLock?.remove();
      bar.querySelector('.advanced-lr-progress')?.remove();
      bar.classList.toggle('plan-is-locked', locked);
      if (locked) { const lock = make('span', '🔒', 'advanced-locked'); lock.title = '固定済み'; bar.append(lock); }
      const sides=lrProgress.get(id)||[];
      if(sides.length) {
        // 同一設備L/Rの表示2行は同じ計画ID。各ﾊﾞｰにはその側の進捗だけを置き、
        // 両側の長い文字列を重ねて品名や操作つまみを隠さない。
        const viewSide=bar.dataset.lrSide;
        const selected=viewSide ? sides.find(side=>side.side===viewSide) : null;
        if(selected) {
          if(String(selected.comparison_enabled)==='1') {
            const required=Number(selected.required_quantity||0),good=Number(selected.good_qty||0);
            const percent=required>0?Math.round(good/required*100):0;
            const badge=make('span',percent+'%','advanced-lr-progress is-side');
            badge.title=viewSide+'側：良品 '+good+' / 必要数 '+required+' / 達成率 '+percent+'%';
            if(selected.completion_candidate==='1')badge.classList.add('completion-candidate');
            bar.append(badge);
          }
        } else if(!viewSide) {
          const parts=sides.map(side=>{
            if(String(side.comparison_enabled)!=='1')return side.side+' 手配No.未設定';
            const required=Number(side.required_quantity||0),good=Number(side.good_qty||0);
            return side.side+' '+(required>0?Math.round(good/required*100):0)+'%';
          });
          const overall=sides[0].set_progress_percent;
          const badge=make('span',parts.join(' / ')+(overall?'　ｾｯﾄ '+overall+'%':''),'advanced-lr-progress');
          badge.title=parts.join(' / ')+(overall?'　ｾｯﾄ '+overall+'%':'');
          if(sides[0].completion_candidate==='1')badge.classList.add('completion-candidate');
          bar.append(badge);
        }
      }
      if (!p || String(p.comparison_enabled) !== '1') return;
      const total = Number(p.required_quantity || 0), good = Number(p.good_qty || 0);
      if (total <= 0 || good <= 0) return;
      const strip = make('span', undefined, 'advanced-progress'); strip.style.width = Math.min(100, good / total * 100) + '%';
      strip.title = '日報良品 ' + good + ' / 必要数 ' + total; bar.append(strip);
    });
    for (const row of document.querySelectorAll('#gantt [data-row-id]')) {
      const label = row.querySelector('.gantt-name'); if (!label) return;
      label.classList.toggle('plan-label-locked', locks.has(String(row.dataset.rowId)));
    }
    // 設備ごと折り畳む場合は再描画で状態を維持する。
    if (compressed) compressRows();
  }
  window.addEventListener('planning-gantt-drawn', applyProgress);
  function compressRows() {
    // 先頭行だけにすると別の計画が消えたように見えるため、隠した件数を明示する。
    const counts = new Map(), seen = new Set();
    const rows = [...document.querySelectorAll('#gantt .gantt-row')];
    for (const row of rows) {
      const machine = row.querySelector('[data-drop-machine]')?.dataset.dropMachine;
      if (machine) counts.set(machine, (counts.get(machine) || 0) + 1);
    }
    for (const row of rows) {
      const machine = row.querySelector('[data-drop-machine]')?.dataset.dropMachine;
      if (!machine) continue;
      row.querySelector('.advanced-collapsed-count')?.remove();
      if (!seen.has(machine)) {
        seen.add(machine); row.hidden = false;
        if (compressed && counts.get(machine) > 1) {
          const label = make('span', '（ほか' + (counts.get(machine) - 1) + '件は折りたたみ中）', 'advanced-collapsed-count');
          row.querySelector('[data-drop-machine]')?.append(label);
        }
      } else row.hidden = compressed;
    }
  }
  const compressButton = make('button', compressed ? '全行を表示' : '設備別に折りたたむ', 'advanced-collapse'); compressButton.type = 'button';
  document.querySelector('.timeline-toolbar')?.append(compressButton);
  compressButton.addEventListener('click', () => {
    compressed = !compressed; compressButton.textContent = compressed ? '全行を表示' : '設備別に折りたたむ';
    try { localStorage.setItem(collapseKey, compressed ? '1' : '0'); } catch (e) { /* 保存禁止時も開閉は維持 */ }
    compressRows();
  });
  // 右ｸﾘｯｸでｶﾞﾝﾄ操作のｼｮｰﾄｶｯﾄ表示（保存は既存のﾌﾟﾚﾋﾞｭｰ）。
  menu = make('div', undefined, 'advanced-context-menu'); menu.hidden = true; menu.setAttribute('role', 'menu'); document.body.append(menu);
  const hideMenu = () => { menu.hidden = true; menu.replaceChildren(); };
  document.addEventListener('click', event => { if (!menu.contains(event.target)) hideMenu(); });
  // Ctrl/Cmd+S は workbench.js の保存前確認に一本化する。
  // 二重にrequestSubmitすると変更確認のﾄｰｸﾝが上書きされ、確定できない原因となる。
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape') hideMenu();
  });
  function menuSection(title) {
    const section=make('div',undefined,'advanced-context-section');
    section.setAttribute('role','group');section.setAttribute('aria-label',title);
    section.append(make('span',title,'advanced-context-section-title'));
    menu.append(section);return section;
  }
  function clickAction(text, fn, className = '', icon = '', section = menu) {
    const b = make('button', text, className); b.type = 'button'; b.setAttribute('role', 'menuitem'); b.addEventListener('click', async () => {
      hideMenu(); try { await fn(); } catch (ex) { notify(ex.message, 'error'); }
    });
    if(icon)window.PlanningIcons?.add(b,icon);
    section.append(b);
  }
  function showMenu(event) {
    // 幅と高さを確定してから画面端へ収め、ﾀﾌﾞﾚｯﾄでも項目が見切れないようにする。
    menu.hidden=false;
    menu.style.left=Math.max(6,Math.min(event.clientX,innerWidth-menu.offsetWidth-6))+'px';
    menu.style.top=Math.max(6,Math.min(event.clientY,innerHeight-menu.offsetHeight-8))+'px';
  }
  const handlePlanContextMenu = event => {
    if (event.target.closest('input,textarea,select')) return; // 手配No.などの編集では標準ﾒﾆｭｰを保持
    const groupTarget = event.target.closest('[data-group-id]');
    if (groupTarget) {
      event.preventDefault();hideMenu();
      const groupId = groupTarget.dataset.groupId;
      const groupHeading=make('div',undefined,'advanced-context-heading');
      groupHeading.append(make('strong',groupTarget.querySelector('.gantt-group-label')?.textContent || '案件ｸﾞﾙｰﾌﾟ'));
      menu.append(groupHeading);
      if (editable) {
        const groupActions=menuSection('ｸﾞﾙｰﾌﾟ操作');
        clickAction('ｸﾞﾙｰﾌﾟ全体の色を変更',async()=>{
          const groups=await readPlanning('groups');const group=groups.find(g=>String(g.id)===groupId);
          if(!group)throw Error('ｸﾞﾙｰﾌﾟが更新されています。');
          const colors=await chooseColors(group.left_color,group.bar_color);if(!colors)return;
          await api('Planning','groupUpdate',{id:groupId,version:group.version,name:group.group_name,
            due:group.due_date||'',remarks:group.remarks||'',...colors});
          await window.planningExternalReload?.();
        },'','palette',groupActions);
        clickAction('ｸﾞﾙｰﾌﾟ名・納期・共通備考を変更',async()=>{
          const groups=await readPlanning('groups');const group=groups.find(g=>String(g.id)===groupId);
          if(!group)throw Error('ｸﾞﾙｰﾌﾟが更新されています。');
          const name=prompt('ｸﾞﾙｰﾌﾟ名',group.group_name);if(name===null)return;
          const enteredDue=prompt('共有納期（年/月/日、空欄で解除）',dueText(group.due_date));if(enteredDue===null)return;
          const due=dueIso(enteredDue);
          const remarks=prompt('共通備考（空欄で削除）',group.remarks||'');if(remarks===null)return;
          if(!confirm('ｸﾞﾙｰﾌﾟの変更を所属計画へ反映しますか？'))return;
          await api('Planning','groupUpdate',{id:groupId,version:group.version,name,due,remarks,
            leftColor:group.left_color||'',barColor:group.bar_color||''});
          await window.planningExternalReload?.();
        },'','edit',groupActions);
        clickAction('ｸﾞﾙｰﾌﾟ全体を移動',async()=>{
          const hours=prompt('全工程を移動する時間数（例：8、前倒しは -8）','8');
          if(hours===null)return;if(!/^-?\d+$/.test(hours))throw Error('移動時間は整数で入力してください。');
          await proposal('groupMove',{id:groupId,hours});
        },'','calendar',groupActions);
        clickAction('ｸﾞﾙｰﾌﾟ化を解除',async()=>{
          if(!confirm('所属計画は削除せず、ｸﾞﾙｰﾌﾟだけ解除しますか？'))return;
          const members=await readPlanning('groupMembers',{id:groupId});
          if(!members.length)return;
          await proposal('batch',{selection:JSON.stringify(members),operation:'group',argument:''});
        },'','close',groupActions);
      }
      showMenu(event);
      return;
    }
    const target = event.target.closest('[data-plan-id], [data-row-id], [data-drop-machine], #board-table tr[data-id]');
    if (!target) return;
    const row = target.closest('[data-row-id]');
    const id = target.dataset.planId || target.dataset.id || row?.dataset.rowId;
    const p = (window.planningAllVisible?.() || []).find(x => String(x.id) === String(id));
    const track = target.closest('[data-drop-machine]') || row?.querySelector('[data-drop-machine]');
    if (!p && !track) return;
    event.preventDefault(); hideMenu();
    if (p) {
      const heading=make('div',undefined,'advanced-context-heading');
      const planTitle=make('strong',p.display_name + ' / ' + p.machine_code);planTitle.title=planTitle.textContent;
      heading.append(planTitle,make('p',(p.start_date || '') + ' ' + (p.start_time || '') + ' → ' + (p.manual_end_date || p.calculated_end_date || '') + ' ' + (p.manual_end_time || p.calculated_end_time || '')));
      menu.append(heading);
      const actual = progress.get(String(p.id));
      if (actual && String(actual.comparison_enabled) === '1') heading.append(make('p', '良品 ' + (actual.good_qty || 0) + ' / 不良 ' + (actual.defect_qty || 0)));
      const basics=menuSection('計画の編集');
      const schedule=editable?menuSection('日程の調整'):null;
      const groups=editable?menuSection('ｸﾞﾙｰﾌﾟ'):null;
      const management=editable||canDelete?menuSection('管理'):null;
      clickAction('詳細・編集を開く', () => window.planningExternalOpen?.(p.id),'','edit',basics);
      if (editable) {
        clickAction('左欄・計画行の背景色を変更',async()=>{
          const colors=await chooseColors(p.left_color,p.bar_color);if(!colors)return;
          await api('Planning','colorSave',{id:p.id,version:p.version,...colors});
          await window.planningExternalReload?.();
        },'','palette',basics);
        clickAction('選択計画から新規ｸﾞﾙｰﾌﾟを作成',async()=>{
          const targets=selected().some(x=>String(x.id)===String(p.id))?selected():[p];
          const name=prompt('新しいｸﾞﾙｰﾌﾟ名を入力してください。','');if(name===null)return;
          const enteredDue=prompt('共有納期（年/月/日、省略可能）',dueText(p.due_date));if(enteredDue===null)return;
          const due=dueIso(enteredDue);
          if(!name.trim())throw Error('ｸﾞﾙｰﾌﾟ名を入力してください。');
          if(!confirm(targets.length+'件の計画を新規ｸﾞﾙｰﾌﾟにまとめますか？'))return;
          await api('Planning','groupCreateSelection',{name,due,
            selection:JSON.stringify(targets.map(x=>({id:x.id,version:x.version})))});
          await window.planningExternalReload?.();
        },'','plus',groups);
        clickAction('既存ｸﾞﾙｰﾌﾟへ追加・所属変更',async()=>{
          const groups=await readPlanning('groups');
          if(!groups.length)throw Error('登録済みｸﾞﾙｰﾌﾟがありません。新規作成画面で作成してください。');
          const choices=groups.map(g=>g.id+'：'+g.group_name).join('\n');
          const id=prompt('追加先の番号を入力してください。\n'+choices,p.group_id||'');
          if(id===null)return;if(!groups.some(g=>String(g.id)===id))throw Error('登録済みのｸﾞﾙｰﾌﾟ番号を選択してください。');
          const targets=selected().some(x=>String(x.id)===String(p.id))?selected():[p];
          await proposal('batch',{selection:JSON.stringify(targets.map(x=>({id:x.id,version:x.version}))),operation:'group',argument:id});
        },'','link',groups);
        if (p.group_id) clickAction('この工程のｸﾞﾙｰﾌﾟを解除',async()=>{
          await proposal('batch',{selection:JSON.stringify([{id:p.id,version:p.version}]),operation:'group',argument:''});
        },'','close',groups);
        // 右ｸﾘｯｸからの備考変更もServlet側の入力検査・版管理・監査記録を通す。
        clickAction(p.remarks ? '備考を編集・削除' : '備考を登録', async () => {
          const entered = prompt('備考を入力してください。空欄で保存すると削除します（255文字以内）。', p.remarks || '');
          if (entered === null) return;
          const remarks = entered.replace(/[！-～]/g, c => String.fromCharCode(c.charCodeAt(0) - 0xFEE0))
            .replace(/　/g, ' ').trim().replace(/ +/g, ' ');
          if (remarks.length > 255 || /[<>"'`\\;&|\x00-\x1f\x7f]/.test(remarks))
            throw Error('備考は255文字以内で、使用できない記号・制御文字を含めずに入力してください。');
          if (!remarks && p.remarks && !confirm('備考を削除しますか？')) return;
          await api('Planning', 'remarksSave', { id: p.id, version: p.version, remarks });
          await window.planningExternalReload?.();
        },'','clipboard',basics);
        // 従来のﾊﾞｰ全体伸縮とは分け、1稼働日だけの時間配分を差分確認へ渡す。
        clickAction('日別稼働時間を調整・解除',async()=>{
          const startTime=String(p.start_time||'00:00').slice(0,5);
          const first=String(p.start_date||'');
          const initial=startTime<'08:30'&&first?new Date(Date.parse(first+'T00:00:00Z')-86400000).toISOString().slice(0,10):first;
          const date=prompt('調整する稼働日（当日8:30～翌日8:30）',initial);
          if(date===null)return;
          if(!/^\d{4}-\d{2}-\d{2}$/.test(date))throw Error('稼働日をYYYY-MM-DD形式で入力してください。');
          const settings=await readPlanning('dailyOverrides',{id:p.id});
          const existing=settings.find(x=>x.work_date===date);
          const defaultHours=existing?(Number(existing.work_minutes)/60).toString():'';
          const value=prompt('この日の稼働時間（0～24時間、0.5時間など）。空欄で個別調整を解除します。',defaultHours);
          if(value===null)return;
          const normalized=value.replace(/[０-９．]/g,c=>String.fromCharCode(c.charCodeAt(0)-0xFEE0)).trim();
          if(normalized && (!/^\d+(?:\.\d{1,2})?$/.test(normalized)||Number(normalized)>24||
              Math.round(Number(normalized)*60)!==Number(normalized)*60))
            throw Error('稼働時間は0～24時間で分単位まで指定してください。');
          const minutes=normalized?String(Math.round(Number(normalized)*60)):'';
          if(minutes===''&&!existing)return;
          await proposal('dayOverride',{id:p.id,version:p.version,date,minutes});
        },'','clock',schedule);
        clickAction('複製して新規作成', () => window.planningExternalOpen?.(p.id, true),'','copy',basics);
        // 納期の変更は既存編集ﾌｫｰﾑを使い、L/R両側の検証と保存前確認を通す。
        clickAction('納期を変更',async()=>{
          const opened=await window.planningExternalOpen?.(p.id);
          if(opened!==false)document.querySelector('#plan-editor [name="due_date"]')?.focus({preventScroll:true});
        },'','calendar',schedule);
        clickAction((state.locks || []).some(x => String(x.plan_id) === String(p.id)) ? '固定済み' : '計画を固定', () => write('lock', { plan: p.id, version: p.version, reason: '工程表で確定' }),'','lock',management);
        clickAction('後続を調整', () => proposal('packFollowers', { anchor: p.id, version: p.version }),'','refresh',schedule);
        clickAction('納期から逆算', () => proposal('dueBackwards', { id: p.id, version: p.version }),'','calendar',schedule);
      }
      if (canDelete) clickAction('計画を削除', () => window.planningExternalDelete?.(p.id), 'advanced-context-delete','trash',management);
    } else menu.append(make('strong', '設備 ' + track.dataset.dropMachine));
    if (editable && track && window.planningOpenAuxiliaryAt) {
      menu.append(make('p','付帯作業を追加（ｸﾘｯｸ地点の設備・時刻）'));
      const actions=make('div',undefined,'advanced-context-aux');
      menu.append(actions);
      for (const type of ['型替え','材料替え','色替え','清掃','点検','その他']) {
        const button=make('button',type);
        button.type='button';button.setAttribute('role','menuitem');
        window.PlanningIcons?.add(button,({型替え:'machine',材料替え:'box',色替え:'palette',清掃:'check',点検:'search',その他:'more'})[type]);
        button.addEventListener('click',()=>{hideMenu();window.planningOpenAuxiliaryAt(type,track,event.clientX);});
        actions.append(button);
      }
    }
    showMenu(event);
  };
  $('gantt')?.addEventListener('contextmenu', handlePlanContextMenu);
  $('board-table')?.addEventListener('contextmenu', handlePlanContextMenu);
  // Excel形式の行でも従来と同じ右ｸﾘｯｸ操作を使用する。
  $('planning-excel-table')?.addEventListener('contextmenu', handlePlanContextMenu);
  load(); fetchProgress();
  // 画面を開いたままでも、電子日報の最新値をｶﾞﾝﾄの進捗帯へ反映。
  setInterval(() => { if (!document.hidden) fetchProgress(); }, 60000);
})();
