/* 工程表の非同期編集。入力値はｻｰﾊﾞｰでも検証し、保存失敗時は入力内容を残す。 */
(() => {
  'use strict';

  // ｶﾞﾝﾄ画面の共通ｽｸﾘﾌﾟﾄが未読込・module化されても入力処理を継続できるよう独立定義。
  const normalize = value => String(value ?? '').replace(/[！-～]/g, c => String.fromCharCode(c.charCodeAt(0) - 0xFEE0)).replace(/　/g, ' ').trim().replace(/ +/g, ' ');
  // DBはDATEのまま保存し、画面の納期表記だけYYYY/M/Dに統一する。
  const dueDisplay = value => {const m=/^(\d{4})-(\d{2})-(\d{2})/.exec(String(value||''));return m?`${m[1]}/${Number(m[2])}/${Number(m[3])}`:'';};
  // 保存用のDATE/TIME/DECIMALは維持し、編集画面の計算結果だけ入力欄と同じ表示精度にする。
  const editorResult = (name,value) => {
    if(value==null||value==='')return '';
    if(name==='calculated_hours')return window.PlanningNumbers?.compact(value) ?? String(value);
    if(name==='calculated_end_date')return dueDisplay(value);
    if(name==='calculated_end_time')return String(value).slice(0,5);
    return String(value);
  };

  const root = document.getElementById('planning-workbench');
  if (!root) return;
  const $ = id => document.getElementById(id),
    ctx = document.body.dataset.context,
    form = $('quick-plan');
  const editor = $('plan-editor'),
    preview = $('change-preview');
  let catalog,
    board = {
      plans: [],
      warnings: {}
    },
    dirty = false,
    busy = false,
    proposalToken = null,
    previewSequence = 0,
    searchSequence = 0,
    autoAccessoryTitle = '';
  let current = {},
    drag = null,
    suppressClick = false,
    selectedIds = new Set();
  const element = (tag, text, cls) => {
    const e = document.createElement(tag);
    if (text !== undefined) e.textContent = text;
    if (cls) e.className = cls;
    return e;
  };
  const message = (text, type) => {
    // 通常の完了・案内通知は非表示。重要な操作失敗だけを独立した行に表示する。
    const area = $('board-message');
    if (type === 'error' && text) window.PlanningAlert.render(area, text, { dismissible: true });
    else window.PlanningAlert.clear(area);
  };
  const slots = window.PlanningSlots;
  // 画面表示条件とﾃﾝﾌﾟﾚｰﾄは、ﾛｸﾞｲﾝ利用者・工場ごとにﾌﾞﾗｳｻﾞ内で保持する。
  // 業務ﾃﾞｰﾀや共有ﾏｽﾀを自動変更しないため、ここではlocalStorageだけを使う。
  const prefKey = 'planning-view-v2:' + document.body.dataset.factory + ':' + root.dataset.user;
  const templateKey = 'planning-templates-v1:' + document.body.dataset.factory + ':' + root.dataset.user;
  const readLocal = (key, fallback) => {
    try { const json = JSON.parse(localStorage.getItem(key) || 'null'); return json && typeof json === 'object' ? json : fallback; }
    catch (e) { return fallback; }
  };
  const writeLocal = (key, value) => { try { localStorage.setItem(key, JSON.stringify(value)); } catch (e) { message('ﾌﾞﾗｳｻﾞの保存設定を利用できません。', 'error'); } };
  // ==================================================
  // ① ｶﾞﾝﾄを先に見せる：検索・付帯作業・一括操作を右ｻｲﾄﾞへ集約
  // ・操作ﾊﾟﾈﾙは毎回閉じた状態で開く
  // ・既存のID・FormData・ﾘｸｴｽﾄ経路は変えない
  // ==================================================
  const toolbar = root.querySelector('.timeline-toolbar');
  const settingsPanel = document.createElement('aside');
  settingsPanel.id = 'board-settings-panel';
  settingsPanel.className = 'board-settings-panel';
  settingsPanel.hidden = true;
  settingsPanel.setAttribute('aria-label', '検索・付帯作業・詳細設定');
  const settingsHeading = document.createElement('div');
  settingsHeading.className = 'board-settings-heading';
  const settingsTitle = document.createElement('strong');
  settingsTitle.textContent = '検索・作業・詳細設定';
  const settingsClose = document.createElement('button');
  settingsClose.type = 'button';
  settingsClose.textContent = '閉じる ×';
  settingsClose.setAttribute('aria-label', '詳細設定を閉じる');
  settingsHeading.append(settingsTitle, settingsClose);
  settingsPanel.append(settingsHeading);
  // ｶﾞﾝﾄ基準日は非表示のfromとして検索ﾌｫｰﾑに保持する。
  // 画面を開いた時点では当日を使用し、日付ﾎﾞﾀﾝがこの値を更新する。
  const daysLabel = $('gantt-days')?.closest('label');
  if (daysLabel && toolbar) {
    daysLabel.classList.add('gantt-quick-days');
    // 表示期間→表示単位→自動倍率の順序を固定し、画面幅に応じた折り返しを揃える。
    toolbar.insertBefore(daysLabel, toolbar.querySelector('.scale-control'));
  }
  // ｸﾞﾙｰﾌﾟ名と折りたたみは表示方式に連動するため、切替を常に見える位置に置く。
  const groupModeLabel = $('gantt-group-mode')?.closest('label');
  if (groupModeLabel && toolbar) {
    groupModeLabel.classList.add('gantt-quick-group');
    toolbar.insertBefore(groupModeLabel, toolbar.querySelector('.gantt-auto-zoom'));
  }
  // よく使う設定に短い導線を設ける。既存の操作ﾌｫｰﾑは移動するだけで仕様変更しない。
  const settingsNav = document.createElement('nav');
  settingsNav.className = 'board-settings-nav';
  settingsNav.setAttribute('aria-label', '設定ｶﾃｺﾞﾘ');
  settingsPanel.append(settingsNav);
  const addSettingsSection = (title, icon, hint, node, section) => {
    if (!node) return;
    const details = document.createElement('details');
    details.className = 'board-settings-section board-settings-card';
    details.dataset.section = section;
    const summary = document.createElement('summary');
    const heading = document.createElement('span');
    heading.className = 'board-settings-card-title';
    const pict = document.createElement('span');
    pict.className = 'board-settings-card-icon';
    pict.textContent = icon;
    pict.setAttribute('aria-hidden', 'true');
    const label = document.createElement('strong');
    label.textContent = title;
    heading.append(pict, label);
    summary.append(heading);
    details.append(summary);
    let jumpTone = '';
    const explanation = document.createElement('p');
    explanation.className = 'board-settings-card-hint';
    explanation.textContent = hint;
    // 一括操作・計画管理は外側の見出しだけで展開する。
    if (node.id === 'board-batch' || node.id === 'planning-extras-panel') {
      details.classList.add('operation-card');
      jumpTone = node.id === 'board-batch' ? 'batch' : 'manage';
      details.dataset.operation = jumpTone;
      details.append(node);
    } else details.append(explanation, node);
    settingsPanel.append(details);
    const jump = document.createElement('button');
    jump.type = 'button';
    jump.className = 'board-settings-jump';
    jump.dataset.section = section;
    if (jumpTone) jump.dataset.operation = jumpTone;
    jump.textContent = icon + ' ' + title;
    jump.addEventListener('click', () => {
      details.open = true;
      details.scrollIntoView({behavior: 'smooth', block: 'start'});
    });
    settingsNav.append(jump);
  };
  // 検索ﾌｫｰﾑはお知らせ直下の開閉欄に残す。移動すると閉じた欄の内容を選択できなくなる。
  addSettingsSection('表示・出力', '▤', '表示期間・表示形式・CSV', root.querySelector('.gantt-view-controls'), 'display');
  addSettingsSection('付帯作業', '⚙', '型替え・材料替え・清掃などの計画を追加', $('auxiliary-palette'), 'auxiliary');
  addSettingsSection('一括操作', '☷', '複数計画を選択してまとめて変更', $('board-batch'), 'batch');
  addSettingsSection('計画管理', '▣', '固定・稼働時間・停止・ｽﾅｯﾌﾟｼｮｯﾄ', $('planning-extras-panel'), 'manage');
  addSettingsSection('改善・調整', '↔', '設備・段取り・引継ぎに関する改善操作', $('decision-tools-panel'), 'improve');
  // 管理者限定の危険操作は、他の設定ｶｰﾄﾞの最後に独立して配置する。
  const resetSection = $('schedule-reset-section');
  if (resetSection) { settingsPanel.append(resetSection); resetSection.hidden = false; }
  const settingsShade = document.createElement('div');
  settingsShade.className = 'board-settings-shade';
  settingsShade.hidden = true;
  root.append(settingsShade, settingsPanel);
  const toggleSettings = open => {
    settingsPanel.hidden = !open;
    settingsShade.hidden = !open;
    $('board-settings-toggle')?.setAttribute('aria-expanded', String(open));
    document.body.classList.toggle('board-settings-open', open);
    if (open) settingsClose.focus({ preventScroll: true });
    else $('board-settings-toggle')?.focus({ preventScroll: true });
  };
  $('board-settings-toggle')?.addEventListener('click', () => toggleSettings(settingsPanel.hidden));
  // 「生産状況・実績」の常時表示ﾎﾞﾀﾝは廃止。詳細ﾊﾟﾈﾙは下段に保持する。
  const monitor = $('planning-monitor');
  // 旧URLや通知からのﾘﾝｸでは従来どおり詳細ﾊﾟﾈﾙを表示できる。
  if (monitor && location.hash === '#planning-monitor') monitor.open = true;

  settingsClose.addEventListener('click', () => toggleSettings(false));
  settingsShade.addEventListener('click', () => toggleSettings(false));
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && !settingsPanel.hidden && !document.querySelector('dialog[open]'))
      toggleSettings(false);
  });
  // 最初のｶﾞﾝﾄをすぐ表示し、凡例・集計は閉じて確認可能にする。
  const timeline = root.querySelector('.timeline-panel');
  if (timeline) {
    const details = document.createElement('details');
    details.className = 'gantt-secondary planning-fold-row';
    const summary = document.createElement('summary');
    summary.textContent = '凡例・設備負荷';
    details.append(summary);
    const legend = timeline.querySelector('.timeline-legend');
    const capacity = timeline.querySelector('#gantt-capacity');
    if (legend) details.append(legend);
    if (capacity) details.append(capacity);
    // ｶﾞﾝﾄ下の休日影響と同じ階層に並べ、4ﾊﾟﾈﾙの幅・余白を統一する。
    const footerSlot = $('gantt-holiday-impact-slot');
    if (footerSlot) footerSlot.append(details);
    else timeline.append(details);
  }

  const error = ex => {
    if (editor.open && !preview.open) {
      window.PlanningAlert.clear($('board-message'));
      window.PlanningAlert.render($('editor-alert'), ex.message, { dismissible: true });
    } else if (!preview.open) message(ex.message, 'error');
  };
  // POSTにはCSRFを付ける。認証切れ・ｴﾗｰは入力を失わないよう画面へ返す。
  // APIのURL組立だけを共通化する。GETとPOSTの権限・ｴﾗｰ処理は従来のまま保持する。
  const planningUrl = action => {
    const url = new URL(ctx + '/Planning', location.origin);
    url.searchParams.set('action', action);
    return url;
  };

  const call = async (action, data) => {
    const url = planningUrl(action);
    const options = {
      headers: {
        Accept: 'application/json'
      }
    };
    if (data) {
      options.method = 'POST';
      options.headers['X-CSRF-Token'] = root.dataset.csrf;
      options.body = new URLSearchParams({
        ...data,
        action
      });
    }
    const response = await fetch(url, options);
    if (response.redirected) throw Error('ﾛｸﾞｲﾝの有効期限が切れました。入力を控えて再ﾛｸﾞｲﾝしてください。');
    let result;
    try {
      result = await response.json();
    } catch (e) {
      throw Error('応答を確認できません。ﾛｸﾞｲﾝ状態・接続を確認してください。');
    }
    if (!response.ok) throw Error(result.error || '操作権限または接続を確認してください。');
    return result;
  };
  // 工場・設備・個別計画の非稼働設定は既存のPlanningExtrasへ集約する。
  const worktimeApi = async (action, values, post = false) => {
    const params=new URLSearchParams({action,...values});
    const response=await fetch(ctx+'/PlanningExtras'+(post?'':'?'+params),post?{
      method:'POST',credentials:'same-origin',headers:{'X-CSRF-Token':root.dataset.csrf},body:params
    }:{credentials:'same-origin',cache:'no-store'});
    const result=await response.json();
    if(!response.ok)throw Error(result.error||'稼働設定を確認できません。');
    return result;
  };
  let editingOffRule = null;
  // 個別の非稼働設定は計画日時も保存するため、開いたままの編集画面の版数を同期する。
  // 入力中の備考・数量などは残し、他の担当者による更新なら自動で版数を進めない。
  async function syncEditorAfterWorktime(planId, previousVersion, updatedPlans) {
    const latest = await query('detail', { id: planId });
    if (String(current.id) !== String(planId)) return;
    const expected = Number(previousVersion) + Number(updatedPlans || 0);
    if (!Number.isSafeInteger(expected) || Number(latest.version) !== expected)
      throw Error('稼働時間は保存されましたが、計画が別の操作でも更新されています。入力内容を控えて計画を開き直してください。');
    const oldStart = { date: current.start_date, time: current.start_time };
    const startDate = field('start_date'), startTime = field('start_time');
    const dateUnchanged = startDate?.value === (oldStart.date || '');
    const timeUnchanged = startTime?.value.slice(0,5) === String(oldStart.time || '').slice(0,5);
    current = latest;
    field('version').value = String(latest.version);
    if (dateUnchanged && startDate) startDate.value = latest.start_date || '';
    if (timeUnchanged && startTime) startTime.value = String(latest.start_time || '').slice(0,5);
    if (!autoMode()) showSavedCalculation(latest);
    $('calculation-preview').textContent = '稼働設定を保存済み：開始 '+(latest.start_date || '未設定')+' '+String(latest.start_time || '').slice(0,5)
      +' / 完了 '+(effective(latest,'manual_end_date','calculated_end_date') || '未設定')+' '
      +String(effective(latest,'manual_end_time','calculated_end_time')).slice(0,5)+'。他の入力は「保存内容を確認」で確定してください。';
    $('editor-state').textContent = '稼働設定を保存済み・その他の入力は未保存';
  }
  async function loadEditorWorktime(plan) {
    const list=$('editor-worktime-list'),add=$('editor-off-add');
    if(!list)return;
    editingOffRule=null;
    if(add)add.textContent='この計画に追加';
    list.replaceChildren();
    if(add)add.disabled=!plan.id;
    if(!plan.id){list.textContent='計画を保存すると個別の非稼働時間を設定できます。';return;}
    try {
      const rows=await worktimeApi('nonworking',{plan:plan.id,machine:plan.machine_code||''});
      if(String(current.id)!==String(plan.id))return;
      if(!rows.length){list.textContent='個別設定なし。設備・工場の標準稼働時間を使用します。';return;}
      const weekday=['','月','火','水','木','金','土','日'];
      for(const row of rows){
        const line=element('div',undefined,'editor-worktime-row');
        const scope={FACTORY:'工場共通',MACHINE:'設備別',PLAN:'この計画'}[row.scope_type]||row.scope_type;
        line.append(element('span',`${scope} ／ ${weekday[Number(row.weekday_no)]||'?'}曜 ／ ${String(row.start_time).slice(0,5)}〜${String(row.end_time).slice(0,5)} 非稼働`));
        if(row.scope_type==='PLAN'&&catalog.edit){
          const actions=element('span',undefined,'editor-worktime-actions');
          const edit=element('button','編集');edit.type='button';
          edit.addEventListener('click',()=>{
            if(String(current.id)!==String(plan.id))return;
            if(editingOffRule?.id===row.id){editingOffRule=null;add.textContent='この計画に追加';edit.textContent='編集';return;}
            editingOffRule={id:row.id,version:row.version};
            $('editor-off-weekday').value=String(row.weekday_no);
            $('editor-off-start').value=String(row.start_time).slice(0,5);
            $('editor-off-end').value=String(row.end_time).slice(0,5);
            add.textContent='変更を保存';
            $('editor-off-start').focus();
          });
          const remove=element('button','解除');remove.type='button';
          remove.addEventListener('click',async()=>{
            if(!confirm('この計画の非稼働時間を今解除し、登録済み計画の開始・完了日時を自動更新しますか？手動日時・固定済み計画に影響する場合は保存せず理由を表示します。'))return;
            try{
              const planId=current.id,previousVersion=current.version;
              const result=await worktimeApi('nonworkingDelete',{id:row.id,version:row.version},true);
              await syncEditorAfterWorktime(planId,previousVersion,result.updatedPlans);
              await loadEditorWorktime(current);await reload();
            }
            catch(ex){error(ex);}
          });actions.append(edit,remove);line.append(actions);
        }
        list.append(line);
      }
    }catch(ex){list.textContent=ex.message;}
  }
  $('editor-off-add')?.addEventListener('click',async()=>{
    if(!current.id)return;
    const values={scope:'PLAN',plan:current.id,weekday:$('editor-off-weekday').value,
      start:$('editor-off-start').value,end:$('editor-off-end').value};
    if(!values.start||!values.end||values.start===values.end){error(Error('非稼働の開始・終了時刻を確認してください。'));return;}
    try{
      const impact=await worktimeApi('nonworkingImpacts',values);
      const updating=Boolean(editingOffRule);
      const weekday=['','月','火','水','木','金','土','日'][Number(values.weekday)] || '?';
      if(!confirm(`${weekday}曜 ${values.start}〜${values.end}の非稼働時間を今${updating?'変更':'登録'}します。登録済み計画の開始・完了日時を自動更新します。直近の影響候補 ${impact.count}${impact.truncated?'件以上':'件'}。手動日時・固定済み計画や設備重複に影響する場合は保存せず理由を表示します。`))return;
      const planId=current.id,previousVersion=current.version;
      const result=await worktimeApi(updating?'nonworkingUpdate':'nonworkingAdd',updating?{...values,...editingOffRule}:values,true);
      await syncEditorAfterWorktime(planId,previousVersion,result.updatedPlans);
      await loadEditorWorktime(current);await reload();
      message('');
    }catch(ex){error(ex);}
  });
  const query = async (action, args) => {
    const url = planningUrl(action);
    Object.entries(args).forEach(([key, value]) => url.searchParams.set(key, value));
    const response = await fetch(url, {
      // 設定保存直後の計画版数を必ずDBから取り直し、古い確認画面での保存を防ぐ。
      cache: 'no-store', credentials: 'same-origin',
      headers: {
        Accept: 'application/json'
      }
    });
    if (response.redirected) throw Error('再ﾛｸﾞｲﾝが必要です。');
    const data = await response.json();
    if (!response.ok) throw Error(data.error || '取得できません。');
    return data;
  };
  const effective = (p, m, c) => p[m] || p[c] || '';
  const dates = p => [p.start_date, p.start_time].filter(Boolean).join(' ') + ' → ' + [effective(p, 'manual_end_date', 'calculated_end_date'), effective(p, 'manual_end_time', 'calculated_end_time')].filter(Boolean).join(' ');
  const fields = () => Object.fromEntries(new FormData(form));
  const clean = () => {
    for (const input of form.querySelectorAll('input[type=text]')) {
      if (!input.name) continue;
      input.value = normalize(input.value);
      const numericError=window.PlanningNumbers?.check(input);
      if(numericError) { input.focus(); throw Error((labelText[input.name] || input.name)+'：'+numericError); }
      if (/[<>"'`\\;&|\x00-\x1f\x7f]/.test(input.value)) throw Error('使用できない記号・制御文字が含まれています。');
    }
  };
  // ==================================================
  // ④ ﾌｫｰﾑの入力状況：ｻｰﾊﾞｰ必須の基本情報だけを案内
  // 日時・数量の入力を必須と誤認させない。実際の保存検証は従来通り。
  // ==================================================
  const updateInputGuide = () => {
    const guide = $('editor-input-guide');
    if (!guide || !form) return;
    const required = [
      ['work_type', '作業区分'],
      ['machine_code', '設備'],
      ['display_name', '品番・作業名'],
      ['display_order', '表示順']
    ];
    if(autoMode()) required.push(['factory_part_id','品目ﾏｽﾀ'],['required_quantity','必要個数'],['start_date','開始日'],['start_time','開始時刻']);
    const missing = required.filter(([name]) => !String(form.elements.namedItem(name)?.value || '').trim())
      .map(([, label]) => label);
    guide.classList.toggle('is-ready', missing.length === 0);
    guide.textContent = missing.length
      ? '基本情報：' + missing.join('・') + ' を入力してください'
      : '基本情報：入力済み（日程・工数なども確認してください）';
  };
  const setDirty = () => {
    window.PlanningAlert.clear($('editor-alert'));
    dirty = true;
    $('editor-state').textContent = '未保存の変更があります';
    updateInputGuide();
  };
  // 検索時だけNFKCで全角・半角を揃える。DB保存値と日報の手配No.完全一致判定は変更しない。
  const searchText = value => String(value ?? '').normalize('NFKC').toLocaleLowerCase('ja').trim();
  const dateInRange = (plan, first, last) => {
    const start = String(plan.start_date || ''), end = String(plan.manual_end_date || plan.calculated_end_date || start);
    return start && end && (!first || end >= first) && (!last || start <= last);
  };
  // 納期未設定は降順でも末尾。最後は保存済み標準順で安定させる。
  const sortValue = (plan, key) => {
    // 管理者が保存した設備順は、標準表示・号機順・任意順で同じ順位を使う。
    if (key === 'custom' || key === 'machine') {
      const code=normalize(plan.machine_code).replace(/[- ]/g,'').toUpperCase();
      return Number(window.planningMachineRanks?.[code] ?? Number.MAX_SAFE_INTEGER);
    }
    if (key === 'due') return String(plan.due_date || '');
    if (key === 'start') return String(plan.start_date || '') + 'T' + String(plan.start_time || '');
    if (key === 'registered') return Number(plan.id) || 0;
    if (key === 'part') return String(plan.display_name || '');
    if (key === 'order') return String(plan.order_no || '');
    return Number(plan.display_order) || 0;
  };
  const compareKey = (a, b, key, direction) => {
    const av = sortValue(a, key), bv = sortValue(b, key);
    if (key === 'due' || key === 'order') {
      if (!av) return bv ? 1 : 0;
      if (!bv) return -1;
    }
    const result = typeof av === 'number' && typeof bv === 'number' ? av - bv
      : String(av).localeCompare(String(bv), 'ja', { numeric: true, sensitivity: 'base' });
    return direction === 'desc' ? -result : result;
  };
  // 並び順・検索条件は表示専用。非表示の計画も保存・重複判定・後続補正の対象に残す。
  function visiblePlans() {
    const q = searchText(document.querySelector('#board-filter [name=q]').value),
      terms = q.split(/\s+/).filter(Boolean),
      exact = $('board-match')?.value === 'exact',
      status = document.querySelector('#board-filter [name=status]').value,
      machine = $('board-machine').value,
      type = $('gantt-worktype')?.value || '',
      warningOnly = Boolean($('gantt-warnings-only')?.checked),
      sort = $('gantt-sort')?.value || 'display_order',
      second = $('gantt-sort-second')?.value || '',
      scope = $('board-search-scope')?.value || 'all',
      visibleStart = $('gantt-current-date')?.value || '',
      visibleDays = Number($('gantt-days')?.value || 30),
      visibleEnd = visibleStart ? new Date(visibleStart + 'T12:00:00') : null;
    if (visibleEnd) visibleEnd.setDate(visibleEnd.getDate() + visibleDays - 1);
    const dateFrom = scope === 'custom' ? $('board-search-from')?.value || '' : scope === 'visible' ? visibleStart : '';
    const dateTo = scope === 'custom' ? $('board-search-to')?.value || '' : scope === 'visible' && visibleEnd ? [visibleEnd.getFullYear(), String(visibleEnd.getMonth()+1).padStart(2,'0'), String(visibleEnd.getDate()).padStart(2,'0')].join('-') : '';
    const groupNames = new Map((board.groups || []).map(g => [String(g.id), g.group_name || '']));
    const matched = new Set(board.plans.filter(p => {
      const side = board.lrLabels?.[p.id];
      const fields = [p.display_name, p.machine_code, p.order_no, p.remarks, p.work_type,
        p.due_date, p.status, groupNames.get(String(p.group_id || '')), board.workerNames?.[p.id],
        side?.LOrderNo, side?.ROrderNo, side?.LName, side?.RName].map(searchText);
      return terms.every(term => fields.some(value => exact ? value === term : value.includes(term)))
      && (!status || p.status === status) && (!machine || p.machine_code === machine)
      && (!type || (p.work_type || '生産') === type)
      && (!warningOnly || (board.warnings[p.id] || []).length || window.planningIssueSeverity?.(p.id))
      && (scope === 'all' || dateInRange(p, dateFrom, dateTo));
    }).map(p => String(p.id)));
    // L/Rは片側だけが一致しても両側を一組として表示する。
    const setIds = new Set([...matched].map(id => board.lrLabels?.[id]?.setId).filter(Boolean));
    const rows = board.plans.filter(p => matched.has(String(p.id)) || setIds.has(board.lrLabels?.[p.id]?.setId));
    // 設備順はどの表示方式でも最優先し、同一設備内だけ利用者の並び条件を適用する。
    return rows.sort((a, b) => sortValue(a,'machine')-sortValue(b,'machine')
      || compareKey(a,b,sort,$('gantt-sort-direction')?.value)
      || (second && second !== sort ? compareKey(a,b,second,$('gantt-sort-second-direction')?.value) : 0)
      || compareKey(a,b,'display_order','asc') || Number(a.id) - Number(b.id));
  }
  function updateSelection() {
    const count = $('board-selected-count');
    if (count) count.textContent = selectedIds.size + '件選択';
    const quickBulk = $('board-selection-toolbar');
    if (quickBulk) quickBulk.hidden = !catalog?.delete || selectedIds.size === 0;
    const quickCount = $('board-selection-count');
    if (quickCount) quickCount.textContent = selectedIds.size + '件選択';
    const listCount = $('board-list-selected-count');
    if (listCount) listCount.textContent = selectedIds.size + '件選択';
    const listDelete = $('board-list-delete');
    if (listDelete) listDelete.disabled = !catalog?.delete || busy || selectedIds.size === 0;
    const listClear = $('board-list-clear');
    if (listClear) listClear.disabled = selectedIds.size === 0;
    const listRows = visiblePlans().slice(0, 500);
    const selectedVisible = listRows.filter(p => selectedIds.has(String(p.id))).length;
    const checkAll = $('board-check-all');
    if (checkAll) {
      checkAll.checked = listRows.length > 0 && selectedVisible === listRows.length;
      checkAll.indeterminate = selectedVisible > 0 && selectedVisible < listRows.length;
      checkAll.disabled = !catalog?.delete || !listRows.length || listRows.length > 100;
      checkAll.title = listRows.length > 100 ? '100件以下に絞り込んでください' : '表示中の計画を一括選択（最大100件）';
    }
    document.querySelectorAll('#board-table [data-id], #gantt [data-row-id]').forEach(row => {
      const id = String(row.dataset.id || row.dataset.rowId);
      row.classList.toggle('gantt-selected', selectedIds.has(id));
      row.querySelectorAll('[data-select-plan]').forEach(control => {
        const checked = selectedIds.has(id);
        if (control.tagName === 'INPUT') control.checked = checked;
        else { control.setAttribute('aria-checked', String(checked)); control.textContent = checked ? '☑' : '☐'; }
      });
    });
  }
  function toggleSelection(id, state) {
    if (!catalog?.edit || busy) return;
    if (state) {
      if (!selectedIds.has(String(id)) && selectedIds.size >= 100) { message('一括操作は最大100件です。', 'error'); return; }
      selectedIds.add(String(id));
    } else selectedIds.delete(String(id));
    updateSelection();
  }
  const chosenRows = () => visiblePlans().filter(p => selectedIds.has(String(p.id)));
  const chosenPayload = () => {
    const rows = chosenRows();
    if (!rows.length) throw Error('表示中の計画を選択してください。');
    if (rows.length > 100) throw Error('一括操作は100件以内です。');
    if (rows.length !== selectedIds.size) throw Error('選択計画の一部が現在の絞込対象外です。選択を解除して選び直してください。');
    return rows.map(p => ({ id: String(p.id), version: String(p.version) }));
  };
  async function bulk(operation, argument) {
    if (busy) return;
    try {
      const selection = chosenPayload();
      busy = true;
      showChanges(await call('batch', { selection: JSON.stringify(selection), operation, argument: String(argument ?? '') }));
    } catch (ex) { error(ex); } finally { busy = false; }
  }
  // workbench.jsより先に描画ｽｸﾘﾌﾟﾄがﾛｰﾄﾞされても更新時に同期できるよう公開。
  window.planningMachineOptions = () => catalog?.machines || [];
  window.planningCanEdit = () => Boolean(catalog?.edit);
  window.planningIsSelected = id => selectedIds.has(String(id));
  window.planningToggleSelected = (id, state) => toggleSelection(id, state);
  window.planningActiveFilters = () => Boolean(normalize(document.querySelector('#board-filter [name=q]').value)
    || document.querySelector('#board-filter [name=status]').value || $('gantt-worktype')?.value || $('gantt-warnings-only')?.checked
    || $('board-machine')?.value || $('board-search-scope')?.value !== 'all');
  window.planningDrawn = () => { updateSelection(); window.dispatchEvent(new Event('planning-gantt-drawn')); };
  // 計画一覧を更新する。期間外・日時未設定の計画もここから編集できる。
  // 一覧とｶﾞﾝﾄの表示内容を更新する。実績照合・計画保存はこの処理では行わない。
  function renderBoard() {
    const rows = visiblePlans(),
      body = $('board-table').tBodies[0];
    body.replaceChildren();
    $('board-count').textContent = rows.length + '件' + (rows.length > 500 ? '（一覧は先頭500件を表示。検索で絞り込んでください）' : '');
    const active = window.planningActiveFilters();
    $('board-filter-result').textContent = (active ? '絞り込み中・' : '') + rows.length + '件';
    $('board-search-summary').textContent=(active?'絞り込み中・':'')+rows.length+'件';
    $('board-settings-toggle')?.classList.toggle('has-active-filter', active);
    if (!rows.length) {
      const empty = element('tr');
      const cell = element('td', '該当する計画はありません。検索条件を確認するか、絞り込みを解除してください。');
      cell.colSpan = 11; empty.append(cell); body.append(empty);
    }
    for (const p of rows.slice(0, 500)) {
      const tr = element('tr');
      tr.dataset.id = p.id;
      tr.classList.toggle('gantt-selected', selectedIds.has(String(p.id)));
      const actions = element('td');
      if (catalog.edit) {
        const checkbox = element('input'); checkbox.type = 'checkbox'; checkbox.dataset.selectPlan = p.id;
        checkbox.checked = selectedIds.has(String(p.id)); checkbox.setAttribute('aria-label', '計画 ' + p.id + ' を一括操作対象に選択');
        checkbox.addEventListener('change', () => toggleSelection(p.id, checkbox.checked));
        actions.append(checkbox);
      }
      const edit = element('button', catalog.edit ? '編集' : '詳細');
      edit.type = 'button';
      edit.addEventListener('click', () => openPlan(p.id));
      actions.append(edit);
      tr.append(actions);
      for (const v of [p.machine_code, window.PlanningLabels.planLabel(p), p.order_no || (p.work_type === '生産' ? '未設定（比較対象外）' : '—'), p.status, p.required_quantity, [p.start_date, p.start_time].filter(Boolean).join(' '), [effective(p, 'manual_end_date', 'calculated_end_date'), effective(p, 'manual_end_time', 'calculated_end_time')].filter(Boolean).join(' '), dueDisplay(p.due_date), (board.warnings[p.id] || []).join(' / ')]) tr.append(element('td', v || ''));
      const lr=p.work_type && p.work_type !== '生産' ? null : window.PlanningLabels.lrBadge(board.lrLabels?.[p.id]);
      if(lr) {
        const chip=element('span',lr.text,'gantt-lr-badge '+lr.className);
        chip.title=lr.title;
        tr.children[2].prepend(chip);
        tr.children[2].title=lr.title;
      }
      // 手配No.入力済みの生産計画に限り、良品実績 ÷ 必要数を数字と進捗図で表示。
      // 未入力・付帯作業は何も表示しない。DBの実績値は読取専用。
      const progressCell = element('td');
      if (String(p.order_no || '').trim() && (!p.work_type || p.work_type === '生産')) {
        const view = window.planningProgressNode?.(p.id, p.order_no, 'plan-progress-table');
        if (view) progressCell.append(view);
      }
      tr.insertBefore(progressCell, tr.children[6]);
      // お知らせと同じ重要度で左側の設備・品名・状態を強調する。色だけでなくｱｲｺﾝと理由も併記。
      const warnings = board.warnings[p.id] || [];
      const severity = window.planningIssueSeverity?.(p.id) ||
        (warnings.length ? (/設備重複|休日|停止|納期/.test(warnings.join(' / ')) ? 'critical' : 'warning') : '');
      if (severity) {
        tr.classList.add('plan-row-' + severity);
        for (const cell of [tr.children[1], tr.children[2], tr.children[4]]) {
          cell.classList.add('plan-issue-cell');
          cell.title = window.planningIssueReason?.(p.id) || warnings.join(' / ') || '計画を確認してください。';
        }
        tr.children[4].prepend(document.createTextNode((severity === 'critical' ? '⛔ ' : severity === 'warning' ? '⚠ ' : 'ℹ ')));
      }
      tr.children[10].className = warnings.length ? 'warning-text' : '';
      body.append(tr);
    }
  }
  // ｶﾞﾝﾄのﾃﾞｰﾀに一覧と同じ設備・状態ﾌｨﾙﾀｰを適用する。
  window.planningFilter = plans => {
    const ids = new Map(visiblePlans().map((p, i) => [p.id, i]));
    return plans.filter(p => ids.has(p.id)).sort((a, b) => ids.get(a.id) - ids.get(b.id));
  };
  window.planningWarnings = id => (board.warnings[id] || []).includes('設備重複');
  window.planningWarningTexts = id => board.warnings[id] || [];
  // 警告の重要度が非同期に更新されたら、保存ﾃﾞｰﾀを再取得せず表示だけ更新する。
  window.addEventListener('planning-progress-updated', () => { if (!catalog) return; renderBoard(); window.planningGantt?.draw(); });
  window.addEventListener('planning-issue-levels-updated', () => {
    renderBoard();
    window.planningGantt?.draw();
  });
  window.planningAllVisible = () => visiblePlans();
  // Excel形式表示へ側別名称と案件名だけ公開し、計画の変更権限・保存は従来の経路を使う。
  window.planningDisplayMeta = () => ({lrLabels:board.lrLabels||{},groups:board.groups||[],workerNames:board.workerNames||{}});
  const refreshGantt = () => window.dispatchEvent(new Event('planning-refresh'));
  // 設備・種類・並び順は取得済みの計画だけを再描画する。
  // ｷｰﾜｰﾄﾞ・状態はｶﾞﾝﾄAPIの検索条件なので、入力が落ち着いてから再取得する。
  const redrawGantt = () => window.dispatchEvent(new Event('planning-filter-change'));
  let reloadInFlight = null;
  let lastRefreshAt = 0;
  async function reload(quiet = false) {
    if (reloadInFlight) return reloadInFlight;
    reloadInFlight = (async () => {
      const latest = await call('board');
      board = latest;
      selectedIds = new Set([...selectedIds].filter(id => board.plans.some(p => String(p.id) === id)));
      // 保存直後に追加設備も絞込へ反映する。移行設備は現在の計画にあるものを補完する。
      const selectedMachine = $('board-machine').value;
      const machineChoices = new Map(catalog.machines.map(m => [m.code, window.PlanningLabels.machineLabel(m)]));
      for (const plan of board.plans) if (!machineChoices.has(plan.machine_code)) machineChoices.set(plan.machine_code, plan.machine_code);
      $('board-machine').replaceChildren(new Option('すべて', ''), ...[...machineChoices].map(([code, label]) => new Option(label, code)));
      $('board-machine').value = machineChoices.has(selectedMachine) ? selectedMachine : '';
      renderBoard();
      refreshGantt();
      window.dispatchEvent(new Event('planning-board-reloaded'));
      lastRefreshAt = Date.now();
      // 更新成功の定型文は表示せず、警告と操作結果だけを画面に残す。
    })();
    try { return await reloadInFlight; } finally { reloadInFlight = null; }
  }
  // ==================================================
  // ① 入力ﾌｫｰﾑのｸﾞﾙｰﾌﾟ化（保存項目・項目名・入力検証は従来どおり）
  // ==================================================
  // 入力する頻度と作業順を優先。将来項目が増えた場合は詳細設定へ安全に退避する。
  let masterAuto = false, masterIssue = '', masterSelection = 0, itemPending = false;
  const masterFields = new Set(['display_name','cycle_seconds','cavities']);
  const autoFields = new Set(['manual_hours','manual_end_date','manual_end_time']);
  const field = name => form.elements.namedItem(name);
  // 表示形式（生産は常に読み取り専用）と再計算の要否を分離する。
  const productionLayout = () => !isAccessory();
  const autoMode = () => productionLayout() && masterAuto;
  const computedFields = ['calculated_hours','calculated_end_date','calculated_end_time'];
  const effectiveFields = ['manual_hours','manual_end_date','manual_end_time'];
  function showSavedCalculation(p) {
    computedFields.forEach((name,i) => {
      const output=field(name); if(!output) return;
      output.value=editorResult(name,effective(p,effectiveFields[i],name));
      const badge=output.closest('label')?.querySelector('.editor-origin');
      if(badge) {
        const saved=Boolean(p[effectiveFields[i]]);
        badge.className='editor-origin '+(saved?'saved':'calc');
        badge.textContent=saved?'保存値':'自動計算';
      }
    });
  }
  function startProductionRecalculation() {
    if(!productionLayout()) return;
    masterAuto=true;
    invalidateAutoPreview();
    syncInputOrigins();
  }
  function updateEditorTitle(p,copy) {
    $('editor-title').textContent=p.id ? (p.work_type==='生産'?'生産計画の編集':'付帯作業の編集') : copy?'複製して新規作成':'新規作成';
    const context=$('editor-plan-context');
    context.hidden=!p.id;
    context.replaceChildren();
    if(p.id) {
      context.append(element('span',window.PlanningLabels.planLabel(p),'editor-plan-name'));
      context.append(element('span','設備：'+(p.machine_code||'未設定'),'editor-plan-meta'));
      context.append(element('span','計画No. '+p.id,'editor-plan-meta'));
    }
  }
  function syncInputOrigins() {
    const automatic = autoMode(), production=productionLayout();
    editor.classList.toggle('editor-production',production);
    $('editor-group-schedule').classList.toggle('editor-auto-schedule',production);
    // 新規・編集とも同じ項目順。既存計画の保存値は再計算するまで保持する。
    for(const name of computedFields) { const label=form.querySelector('.editor-field-'+name.replace(/_/g,'-')); if(label) $(production?'editor-group-schedule':'editor-group-calculated').append(label); }
    $('editor-calculated-heading').hidden=production;
    $('editor-group-calculated').hidden=production;
    for (const name of [...masterFields,...autoFields,'required_quantity','start_date','start_time']) {
      const input=field(name); if(!input) continue;
      const locked=production && (masterFields.has(name)||autoFields.has(name));
      input.readOnly=locked;
      input.setCustomValidity?.('');
      if(name==='manual_hours') input.inputMode=production?'decimal':'numeric';
      if(name==='display_name') input.required=true;
      else input.required=automatic && ['required_quantity','start_date','start_time'].includes(name);
      const requiredMark=input.closest('label')?.querySelector('.editor-required');
      if(requiredMark) requiredMark.hidden=!(input.required || (production&&(masterFields.has(name)||['required_quantity','start_date','start_time'].includes(name))));
      if(autoFields.has(name) && !automatic) input.placeholder='';
      const badge=input.closest('label')?.querySelector('.editor-origin');
      if(badge) {
        const kind=locked?(masterFields.has(name)?(!automatic&&!field('factory_part_id')?.value?'saved':'master'):'calc'):'manual';
        badge.className='editor-origin '+kind;
        badge.textContent=kind==='master'?'ﾏｽﾀ自動':kind==='calc'?'自動計算':kind==='saved'?'保存値':'手入力';
      }
    }
    $('calculate-on-save').disabled=production || isAccessory();
    $('holiday-adjust').disabled=production;
    $('editor-hour-shortcuts').hidden=production || !catalog?.edit;
    $('editor-auto-policy').hidden=!production;
    $('editor-auto-policy').textContent=automatic?'工数・完了日時：自動計算（休日・非稼働考慮）':'工数・完了日時：保存値を保持（数量・日程変更時に自動計算）';
    if(automatic) { $('calculate-on-save').checked=true; $('holiday-adjust').checked=true; }
    else if(production) { $('calculate-on-save').checked=false; $('holiday-adjust').checked=false; }
    const status=$('editor-master-status');
    status.textContent=masterIssue || (field('factory_part_id')?.value ? (automatic?'品目反映済み：ﾏｽﾀ項目は編集不可。':'保存済みの成形条件を表示しています。変更する場合は品目を再選択してください。'):(automatic?'生産計画は品目ﾏｽﾀから選択してください。':'旧計画の保存値を表示中。日程・数量を変更する場合は品目を選択してください。'));
    status.classList.toggle('is-error',!!masterIssue);
    $('editor-master-link').hidden=!masterIssue;
    $('editor-save').disabled=itemPending || (automatic && (!!masterIssue || !field('factory_part_id')?.value));
  }
  function invalidateAutoPreview() {
    for(const name of autoFields) {field(name).value='';field(name).placeholder='計算待ち';}
    for(const output of form.querySelectorAll('output[data-field]')) {
      output.value='';
      const badge=output.closest('label')?.querySelector('.editor-origin');
      if(badge){badge.className='editor-origin calc';badge.textContent='自動計算';}
    }
  }
  const editorLayout = {
    basic: ['work_type', 'machine_code', 'status', 'display_name', 'order_no', 'mold_code'],
    schedule: ['holiday_operation', 'start_date', 'start_time', 'manual_hours', 'manual_end_date', 'manual_end_time', 'due_date'],
    quantity: ['required_quantity', 'order_quantity', 'cycle_seconds', 'cavities'],
    group: ['group_id'],
    details: ['display_order', 'remarks', 'left_color', 'bar_color', 'parent_plan_id'],
    calculated: ['calculated_hours', 'calculated_end_date', 'calculated_end_time']
  };
  const labelText = {
    display_name: '品番・品名 / 作業内容',
    machine_code: '設備',
    required_quantity: '必要個数',
    manual_hours: '工数（時間）',
    holiday_operation: '休日中の稼働',
    manual_end_date: '終了日',
    manual_end_time: '終了時刻',
    calculated_hours: '実稼働工数（時間）',
    calculated_end_date: '完了予定日',
    calculated_end_time: '完了予定時刻',
    order_quantity: '手配個数',
    cycle_seconds: 'ｻｲｸﾙ（秒）',
    cavities: '取り数',
    order_no: '手配No.',
    mold_code: '金型No.'
  };
  // 計画ﾌｫｰﾑを項目ｸﾞﾙｰﾌﾟ単位で組み立てる。入力名はｻｰﾊﾞｰAPIと一致させる。
  function buildFields() {
    const definitions = new Map(catalog.fields.map(f => [f.name, f]));
    const placed = new Set();
    for (const key of Object.keys(editorLayout)) $('editor-group-' + key).replaceChildren();
    $('editor-hidden-fields').replaceChildren();

    // ｸﾞﾙｰﾌﾟ順とｸﾞﾙｰﾌﾟ内の項目順を固定。旧ﾃﾞｰﾀのnameは一切変更しない。
    const addField = (f, group) => {
      if (!f || placed.has(f.name)) return;
      placed.add(f.name);
      if (['item_id', 'factory_part_id'].includes(f.name)) {
        const hidden = element('input'); hidden.type = 'hidden'; hidden.name = f.name;
        $('editor-hidden-fields').append(hidden); return;
      }
      const label = element('label');
      label.className = 'editor-field editor-field-' + f.name.replace(/_/g, '-');
      const caption = element('span',undefined,'editor-caption');
      const captionName=element('span',labelText[f.name] || f.label,'editor-caption-name');
      const required=element('span',' *','editor-required');
      required.setAttribute('aria-hidden','true'); required.hidden=!f.required;
      captionName.append(required); caption.append(captionName);
      if(f.type!=='calculated') caption.append(element('span','手入力','editor-origin manual'));
      else caption.append(element('span','自動計算','editor-origin calc'));
      label.append(caption);
      let input;
      if (f.type === 'calculated') {
        input = element('output'); input.dataset.field = f.name;
      } else if (['status', 'worktype', 'holidaymode'].includes(f.type) || ['machine_code','group_id'].includes(f.name)) {
        input = element('select'); input.append(new Option('選択してください', ''));
        if (f.type === 'status') for (const v of catalog.statuses) input.append(new Option(v, v));
        else if (f.type === 'holidaymode') {
          input.replaceChildren(new Option('休日中は停止（標準）','STOP'), new Option('休日も連続運転（管理者のみ）','CONTINUOUS'));
          input.options[1].disabled = !catalog.holidayModeAdmin;
        }
        else if (f.type === 'worktype') for (const v of catalog.workTypes) input.append(new Option(v, v));
        else if (f.name === 'group_id') for (const g of catalog.groups || []) input.append(new Option(g.group_name, g.id));
        else for (const m of catalog.machines) input.append(new Option(window.PlanningLabels.machineLabel(m), m.code));
      } else {
        input = element('input');
        input.type = ['date', 'time'].includes(f.type) ? f.type : 'text';
        const maxLength = Number(f.max);
        if (input.type === 'text' && f.max != null && f.max !== '' && Number.isInteger(maxLength) && maxLength >= 0) input.maxLength = maxLength;
        if (f.type === 'time') input.step = '60'; // 設備の開始08:30なども選べる分精度
        if (['decimal', 'integer'].includes(f.type)) input.inputMode = 'decimal';
      }
      input.name = f.name;
      window.PlanningNumbers?.configure(input);
      input.required = f.required;
      input.disabled = !catalog.edit;
      label.append(input);
      if (f.type === 'color') {
        // 色選択と標準色への復帰を両立するため、DB送信値は空欄も扱える文字欄に置く。
        input.placeholder = '#RRGGBB（空欄は標準色）'; input.pattern = '#[0-9A-Fa-f]{6}';
        const picker = element('input'); picker.type = 'color'; picker.dataset.colorPicker = f.name;
        picker.value = '#8ca3b5'; picker.disabled = !catalog.edit;
        picker.addEventListener('input', () => { input.value = picker.value.toUpperCase();setDirty(); });
        const reset = element('button','標準色に戻す');reset.type='button';reset.disabled=!catalog.edit;
        reset.addEventListener('click',()=>{input.value='';setDirty();});
        label.append(picker,reset);
        input.addEventListener('change',()=>{if(/^#[0-9A-Fa-f]{6}$/.test(input.value))picker.value=input.value;});
      }
      group.append(label);
    };
    for (const [name, names] of Object.entries(editorLayout)) {
      const container = $('editor-group-' + name);
      for (const field of names) addField(definitions.get(field), container);
    }
    // 既存ｻｰﾊﾞｰでﾌｨｰﾙﾄﾞが追加されていても、入力欄を失わせない。
    for (const f of catalog.fields) addField(f, $('editor-group-details'));
  }
  // ｸﾞﾙｰﾌﾟの開閉は見た目だけに作用し、hidden項目や登録値は保存時に維持する。
  function setItemResultsOpen(open) {
    const visible = Boolean(open && !isAccessory() && catalog?.edit);
    $('item-picker-options').hidden = !visible;
    $('item-search').setAttribute('aria-expanded', String(visible));
    $('item-browse')?.setAttribute('aria-expanded', String(visible));
  }
  function updateEditorSummary() {
    const isAux = isAccessory();
    $('editor-quantity-section').hidden = isAux;
    $('editor-quantity-section').parentElement.classList.toggle('editor-single', isAux);
    $('editor-master-picker').hidden = isAux || !catalog?.edit;
    $('editor-time-shortcuts').hidden = !catalog?.edit;
    $('editor-hour-shortcuts').hidden = !catalog?.edit;
    $('editor-extra').hidden = !catalog?.edit || !current.id;
    if (isAux) setItemResultsOpen(false);
    $('editor-group-basic').classList.toggle('editor-auxiliary', isAux);
  }
  // 既存案件の納期は選択時に反映する。未所属の計画では入力済みの納期を保持する。
  function syncGroupMode() {
    const mode = $('editor-group-mode').value;
    const group = field('group_id');
    const groupLabel = group?.closest('label');
    if (groupLabel) groupLabel.hidden = mode !== 'existing';
    if (group) group.disabled = !catalog.edit || mode !== 'existing';
    $('editor-new-group-label').hidden = mode !== 'new';
    $('editor-new-group-name').disabled = !catalog.edit || mode !== 'new';
    if (mode === 'existing' && group?.value) {
      const selected = (catalog.groups || []).find(g => String(g.id) === group.value);
      if (selected?.due_date) field('due_date').value = selected.due_date;
    }
  }
  $('editor-group-mode').addEventListener('change', () => { syncGroupMode(); setDirty(); });
  // ｸﾞﾙｰﾌﾟ変更で共有納期を自動反映し、保存前の差分確認にも表示する。
  form.addEventListener('change', event => {
    if (event.target.name === 'group_id') { syncGroupMode(); setDirty(); }
  });
  // 編集開始時に保存値を設定し、前の品目候補・計算要求を破棄する。
  function fill(p) {
    current = {
      ...p
    };
    $('editor-worktime-section').open=false;
    loadEditorWorktime(current);
    masterAuto = !p.id && p.work_type === '生産';
    masterIssue = ''; itemPending=false; masterSelection++; 
    autoAccessoryTitle = !p.id && p.work_type !== '生産' && p.display_name === p.work_type ? p.work_type : '';
    for (const input of form.elements) {
      if (!input.name) continue;
      // 移行済みの旧設備も編集時には保持し、ﾏｽﾀ変更で空欄にしない。
      if (input.name === 'machine_code' && p.machine_code && ![...input.options].some(o => o.value === p.machine_code))
        input.append(new Option(p.machine_code + '（保存済み設備）', p.machine_code));
      const value=p[input.name] ?? (input.name === 'work_type' ? '生産' : input.name === 'holiday_operation' ? 'STOP' : '');
      input.value = window.PlanningNumbers?.spec(input) ? window.PlanningNumbers.compact(value) : value;
      input.setCustomValidity?.('');
    }
    $('editor-group-mode').value = p.group_id ? 'existing' : 'none';
    syncGroupMode();
    for (const picker of form.querySelectorAll('[data-color-picker]')) {
      const color = p[picker.dataset.colorPicker];
      picker.value = /^#[0-9A-Fa-f]{6}$/.test(color||'') ? color : '#8ca3b5';
    }
    $('item-search').value = '';
    $('item-results').replaceChildren();
    $('item-browse-pages').hidden=true;
    browseMode=false;
    setItemResultsOpen(false);
    $('editor-advanced').open = false;
    searchSequence++;
    for (const o of form.querySelectorAll('output[data-field]')) o.value=editorResult(o.dataset.field,p[o.dataset.field]);
    $('editor-copy').hidden = !p.id || !catalog.edit;
    if ($('editor-delete')) $('editor-delete').hidden = !p.id || !catalog.delete;
    $('editor-save').hidden = !catalog.edit;
    $('item-search').disabled = !catalog.edit;
    $('item-browse').disabled = !catalog.edit;
    // 新規生産計画は数量・成形条件から工数を計算し、既存計画の手動値は維持する。
    $('calculate-on-save').checked = !p.id && p.work_type === '生産';
    // 新規生産計画は休日を避ける候補を初期選択し、既存の手動日時は勝手に変更しない。
    $('holiday-adjust').checked = !p.id && p.work_type === '生産';
    updateWorkType();
    updateEditorSummary();
    if(autoMode()) invalidateAutoPreview();
    else if(productionLayout()) showSavedCalculation(p);
    syncInputOrigins();
    $('calculation-preview').textContent = isAccessory()
      ? '付帯作業：手動工数・手動完了日時で保存します。'
      : autoMode() ? '品目・必要個数・設備・開始日時から休日を考慮して自動計算します。' : '保存済みの条件を保持します。品目を再選択すると再計算します。';
    window.PlanningAlert.clear($('editor-alert'));
    window.PlanningAlert.clear($('board-message'));
    $('editor-state').textContent = p.id ? '保存済みの内容' : '新規計画（未保存）';
    dirty = false;
    updateInputGuide();
    previewSequence++;
    // L/R側情報の読込完了を行内の手配No.編集でも待てるようにする。
    window.planningLrReady = window.planningLrFill?.(p) || Promise.resolve();
  }
  // 新規・複製・編集は同じﾊﾟﾈﾙを使用。未保存入力の破棄は確認する。
  async function openPlan(id, copy = false, defaults = {}) {
    if (dirty && !confirm('入力中の変更を破棄しますか？')) return false;
    try {
      const p = id ? await query('detail', {
        id
      }) : {
        display_order: String(Math.max(0, ...board.plans.map(p => Number(p.display_order) || 0)) + 1),
        status: '未着手',
        work_type: '生産',
        start_date: document.querySelector('[name=from]').value,
        start_time: '08:00',
        machine_code: $('board-machine')?.value || ''
      };
      if (copy) {
        p.copyFrom = p.id;
        p.id = '';
        p.version = '';
      }
      fill({ ...p, ...defaults });
      for(const dateInput of [field('due_date'),$('editor-lr-due')]) {
        const output=dateInput?.parentElement?.querySelector('.due-formatted');
        if(output)output.textContent=dueDisplay(dateInput.value);
      }
      // 新規作成時にも希望日時は保持。休日補正は保存前の確認で説明する。
      updateEditorTitle(current,copy);
      $('history-panel').hidden = !p.id;
      $('plan-history').replaceChildren();
      if (!editor.open) editor.showModal();
      // 新規登録では最初の入力対象へ直接ﾌｫｰｶｽ。既存編集では不要な自動移動をしない。
      if ((!id || copy) && catalog.edit) requestAnimationFrame(() => {
        const target = isAccessory() ? form.elements.namedItem('display_name') : $('item-search');
        if (target && editor.open) target.focus({ preventScroll: true });
      });
      if (!id || copy) {
        setDirty();
        if(autoMode()) { syncInputOrigins(); calculate(); } else $('calculate-on-save').checked = false;
      }
      return true;
    } catch (ex) {
      error(ex);
      return false;
    }
  }
  function closeEditor() {
    if (busy) return;
    if (dirty && !confirm('未保存の変更を破棄して閉じますか？')) return;
    dirty = false;
    previewSequence++;
    editor.close();
  }
  const isAccessory = () => form.elements.namedItem('work_type')?.value !== '生産';
  function updateWorkType() {
    const auxiliary = isAccessory();
    $('calculate-on-save').checked = auxiliary ? false : $('calculate-on-save').checked;
    $('calculate-on-save').disabled = auxiliary;
    $('aux-editor-hint').hidden = !auxiliary;
    // 付帯作業には品目ﾏｽﾀ・数量の互換計算を適用しない。
    $('calculation-preview').textContent = auxiliary ? '付帯作業：工数を指定すると終了日時を自動入力します。' : '数量と開始日時を入力すると計算値を確認できます。';
    updateEditorSummary();
    syncInputOrigins();
  }
  const padTime = date => date.toISOString().slice(11, 16);
  // ==================================================
  // ② ﾌｫｰﾑの自動配置：基準日時以降の空き枠へｽﾅｯﾌﾟ
  // ・ﾕｰｻﾞｰが入力した日時は編集できるままにし、重複は保存前に案内
  // ・別設備に変えた新規計画はその設備の空き枠を使う
  // ==================================================
  const editorDuration = () => {
    const raw = Number(form.elements.namedItem('manual_hours')?.value
      || form.elements.namedItem('calculated_hours')?.value || 0);
    if (Number.isFinite(raw) && raw > 0) return Math.max(1, Math.ceil(raw));
    if(autoMode()) throw Error('品目・必要個数・開始日時を入力し、工数の自動計算が完了してから操作してください。');
    const start = slots.parse(form.elements.namedItem('start_date')?.value, form.elements.namedItem('start_time')?.value);
    const end = slots.parse(form.elements.namedItem('manual_end_date')?.value || form.elements.namedItem('calculated_end_date')?.value,
      form.elements.namedItem('manual_end_time')?.value || form.elements.namedItem('calculated_end_time')?.value);
    return Number.isFinite(start) && Number.isFinite(end) && end > start
      ? Math.max(1, Math.ceil((end - start) / slots.HOUR)) : 2;
  };
  // 「前工程の終了へ」はﾕｰｻﾞｰの操作時だけ計算。勝手な日時の上書きを防ぐ。
  const snapEditorToFree = async (announce = false) => {
    if (!catalog?.edit) return false;
    const machine = form.elements.namedItem('machine_code')?.value;
    const from = slots.parse(form.elements.namedItem('start_date')?.value,
      form.elements.namedItem('start_time')?.value);
    if (!machine || !Number.isFinite(from)) return false;
    if(productionLayout() && !field('factory_part_id').value) throw Error('品目ﾏｽﾀから品目を選択してください。');
    const before = slots.isoParts(from);
    const result = await query('calendarSnap', {
      machine, desired: before.date+'T'+before.time, hours: String(editorDuration()),
      exclude:current.id||'', mode:form.elements.namedItem('holiday_operation')?.value||'STOP'
    });
    const start = slots.isoParts(Date.parse(result.start+'Z'));
    const end = slots.isoParts(Date.parse(result.end+'Z'));
    if (result.start.slice(0,16) === before.date+'T'+before.time) {
      if (announce) message('現在の開始日時は設備の稼働枠にあります。');
      return false;
    }
    form.elements.namedItem('start_date').value = start.date;
    form.elements.namedItem('start_time').value = start.time;
    // 手動終了は無断で変更しない。補正する場合は下の明示選択と保存前ﾌﾟﾚﾋﾞｭｰを使う。
    if ($('holiday-adjust').checked && Number.isFinite(Date.parse(result.end+'Z'))) {
      if(!productionLayout()) { form.elements.namedItem('manual_end_date').value = end.date;
      form.elements.namedItem('manual_end_time').value = end.time; }
    }
    if(productionLayout()) startProductionRecalculation();
    setDirty();
    if(autoMode()) calculate();
    if (announce) message(machine+'：希望 '+before.date+' '+before.time+' → 候補 '+start.date+' '+start.time+
      '（'+result.reason+'）。保存前に変更内容を確認してください。');
    return true;
  };
  const confirmNoOverlapInEditor = () => {
    if ($('editor-shift-followers')?.checked) return; // 差分ﾌﾟﾚﾋﾞｭｰで後続を再配置する
    const data = fields(), old = current.id ? board.plans.find(p => String(p.id) === String(current.id)) : null;
    const edited = !old || old.machine_code !== data.machine_code ||
      old.start_date !== data.start_date || String(old.start_time || '').slice(0, 5) !== String(data.start_time || '').slice(0, 5) ||
      old.manual_end_date !== data.manual_end_date || String(old.manual_end_time || '').slice(0, 5) !== String(data.manual_end_time || '').slice(0, 5);
    if (!edited || !data.machine_code) return;
    const a = slots.parse(data.start_date, data.start_time),
      b = slots.parse(data.manual_end_date || data.calculated_end_date,
        data.manual_end_time || data.calculated_end_time);
    if (!Number.isFinite(a) || !Number.isFinite(b) || b <= a) return;
    const collision = slots.conflict(board.plans, data.machine_code, a, b, current.id || undefined);
    if (collision) throw Error('同じ設備の予定と重なります（計画 #' + collision.id + '）。「前工程の終了へ」で空き枠へ合わせてください。');
  };
  $('editor-snap-after')?.addEventListener('click', () => {
    snapEditorToFree(true).then(() => window.PlanningAlert.clear($('editor-alert'))).catch(error);
  });
  // 設備選択中に自動ｽﾅｯﾌﾟすると、入力した希望日時が分からなくなるため実行しない。

  function synchronizeAuxiliaryEnd() {
    if (!isAccessory()) return;
    const startDate = form.elements.namedItem('start_date').value;
    const startTime = form.elements.namedItem('start_time').value;
    const rawHours = form.elements.namedItem('manual_hours').value;
    const hours = Number(rawHours);
    if (!startDate || !startTime || !Number.isInteger(hours) || hours < 1 || hours > 168) return;
    const base = new Date(startDate + 'T' + startTime + ':00Z');
    if (!Number.isFinite(base.getTime())) return;
    const end = new Date(base.getTime() + hours * 3600000);
    form.elements.namedItem('manual_end_date').value = end.toISOString().slice(0, 10);
    form.elements.namedItem('manual_end_time').value = padTime(end);
  }
  // 応答順が入れ替わっても古い計算結果で新しい入力を上書きしない。
  async function calculate() {
    const n = ++previewSequence;
    if (!editor.open || !catalog.edit || isAccessory() || itemPending || (!$('calculate-on-save').checked && !autoMode())) return;
    try {
      if(autoMode()) { invalidateAutoPreview(); if(masterIssue || !field('factory_part_id').value) throw Error(masterIssue || '品目を選択してください。'); }
      clean();
      const result = await call('preview', {
        ...fields(),
        calculate: 'true', masterAuto: String(autoMode())
      });
      if (n !== previewSequence) return;
      $('calculation-preview').textContent = '計算ﾌﾟﾚﾋﾞｭｰ：工数 ' + editorResult('calculated_hours',effective(result, 'manual_hours', 'calculated_hours')) + '時間 / 完了 ' + editorResult('calculated_end_date',effective(result, 'manual_end_date', 'calculated_end_date')) + ' ' + editorResult('calculated_end_time',effective(result, 'manual_end_time', 'calculated_end_time')) + '（未保存）';
      for (const o of form.querySelectorAll('output[data-field]')) o.value=editorResult(o.dataset.field,result[o.dataset.field]);
      if(autoMode()) {
        field('manual_hours').placeholder=window.PlanningNumbers?.compact(result.calculated_hours) || result.calculated_hours || '計算待ち';
        // date/time型はplaceholderを表示しないので結果欄を常に表示する。
        for(const name of masterFields) if(result[name]!=null) field(name).value=window.PlanningNumbers?.spec(field(name)) ? window.PlanningNumbers.compact(result[name]) : result[name];
        $('calculation-preview').textContent='自動計算（休日・非稼働考慮）：実稼働 '+editorResult('calculated_hours',result.calculated_hours)+'時間 / 開始 '+dueDisplay(result.start_date)+' '+String(result.start_time||'').slice(0,5)+' / 完了 '+editorResult('calculated_end_date',result.calculated_end_date)+' '+editorResult('calculated_end_time',result.calculated_end_time)+'（未保存）';
      }
    } catch (ex) {
      if (n === previewSequence) {
        $('calculation-preview').textContent = '計算保留：' + ex.message;
        if(autoMode() && String(ex.message).normalize('NFKC').includes('品目ﾏｽﾀの必須項目'.normalize('NFKC'))) { masterIssue=ex.message; syncInputOrigins(); }
      }
    }
  }
  let calculationTimer, itemTimer;
  form.addEventListener('input', event => {
    if (event.target.id === 'item-search' || event.target.readOnly || event.target.tagName==='OUTPUT') return;
    if (event.target.name === 'work_type') {
      // 新規付帯作業では作業名を補完。種別を変えた際は自動入力した名称だけを更新する。
      // 作業者が入力した名称と既存計画の名称は勝手に変更しない。
      const title = form.elements.namedItem('display_name');
      const nextType = form.elements.namedItem('work_type').value;
      if (!current.id && title) {
        if (nextType === '生産') {
          if (autoAccessoryTitle && title.value === autoAccessoryTitle) title.value = '';
          autoAccessoryTitle = '';
        } else if (!title.value.trim() || (autoAccessoryTitle && title.value === autoAccessoryTitle)) {
          title.value = nextType;
          autoAccessoryTitle = nextType;
        } else autoAccessoryTitle = '';
      }
      if(nextType==='生産') {
        masterAuto=true; masterIssue=''; field('factory_part_id').value='';field('item_id').value='';
        field('display_name').value='';field('cycle_seconds').value='';field('cavities').value='';
        invalidateAutoPreview();
      } else { masterSelection++;itemPending=false;masterAuto=false;masterIssue='';field('factory_part_id').value='';field('item_id').value=''; }
      updateWorkType();
    }
    // 数量・設備・希望日時の明示変更時だけ再計算。備考・状態の編集は保存済み日時を保持。
    if(productionLayout() && ['required_quantity','start_date','start_time','machine_code','holiday_operation'].includes(event.target.name)) startProductionRecalculation();
    if (['start_date', 'start_time', 'manual_hours', 'work_type'].includes(event.target.name)) synchronizeAuxiliaryEnd();
    setDirty();
    previewSequence++;
    clearTimeout(calculationTimer);
    const calculationFields = ['required_quantity', 'order_quantity', 'cycle_seconds', 'cavities', 'start_date', 'start_time', 'manual_hours', 'manual_end_date', 'manual_end_time', 'work_type','machine_code','holiday_operation'];
    if (calculationFields.includes(event.target.name)) { if(autoMode()) { invalidateAutoPreview(); $('calculation-preview').textContent='自動計算中…'; } calculationTimer = setTimeout(calculate, 420); }
  });
  // ==================================================
  // ② 日時・工数のﾜﾝﾀｯﾁ入力（手入力と同じ変更検知を通す）
  // ==================================================
  const setEditorField = (name, value) => {
    const input = form.elements.namedItem(name);
    if (!input || input.disabled || input.readOnly || !catalog.edit) return;
    input.value = value;
    input.dispatchEvent(new Event('input', { bubbles: true }));
  };
  form.querySelectorAll('[data-editor-time]').forEach(button => button.addEventListener('click', () => {
    setEditorField('start_time', button.dataset.editorTime);
  }));
  form.querySelectorAll('[data-editor-hours]').forEach(button => button.addEventListener('click', () => {
    setEditorField('manual_hours', button.dataset.editorHours);
  }));
  form.querySelector('[data-editor-date="today"]').addEventListener('click', () => {
    const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Tokyo' }).format(new Date());
    setEditorField('start_date', today);
  });

  // ==================================================
  // ③ 品目検索の操作短縮（2文字から候補表示、Enter/ﾀﾞﾌﾞﾙｸﾘｯｸ）
  // ==================================================
  let browseMode=false, browseOffset=0;
  const pageSize=100;
  async function browseItems(offset) {
    const seq=++searchSequence;
    browseMode=true;
    browseOffset=Math.max(0,Math.min(10000,offset));
    clearTimeout(itemTimer);
    $('item-browse').disabled=true;
    $('item-results-note').textContent='品目一覧を読み込んでいます…';
    setItemResultsOpen(true);
    try {
      const rows=await query('items',{q:'',offset:String(browseOffset)});
      if(seq!==searchSequence || !editor.open || !browseMode || isAccessory())return;
      $('item-results').replaceChildren(...rows.map(p=>new Option(`${p.partnumber} / ${p.productname}`,p.id)));
      $('item-results').selectedIndex=-1;
      $('item-results-note').textContent=rows.length?`${browseOffset+1}～${browseOffset+rows.length}件目を表示。ｸﾘｯｸで反映`:'該当する品目がありません';
      $('item-browse-pages').hidden=false;
      $('item-browse-page-label').textContent=`${Math.floor(browseOffset/pageSize)+1}ﾍﾟｰｼﾞ`;
      $('item-browse-prev').disabled=browseOffset===0;
      $('item-browse-next').disabled=rows.length<pageSize || browseOffset>=10000;
    } catch(ex) { if(seq===searchSequence)error(ex); }
    finally { $('item-browse').disabled=!catalog?.edit; }
  }
  $('item-browse').addEventListener('click',()=>browseItems(0));
  $('item-browse-prev').addEventListener('click',()=>browseItems(browseOffset-pageSize));
  $('item-browse-next').addEventListener('click',()=>browseItems(browseOffset+pageSize));
  $('item-search').addEventListener('input', () => {
    browseMode=false;
    $('item-browse-pages').hidden=true;
    clearTimeout(itemTimer);
    const n = ++searchSequence;
    const q = normalize($('item-search').value);
    if (q.length < 2 || isAccessory() || !catalog?.edit) {
      $('item-results').replaceChildren();
      setItemResultsOpen(false);
      return;
    }
    itemTimer = setTimeout(async () => {
      try {
        const rows = await query('items', { q });
        if (n !== searchSequence || !editor.open || isAccessory()) return;
        $('item-results').replaceChildren(...rows.map(p => new Option(p.partnumber + ' / ' + p.productname, p.id)));
        // 初期選択を付けると先頭候補を1回ｸﾘｯｸしてもchangeが発火しない。
        $('item-results').selectedIndex = -1;
        $('item-results-note').textContent = rows.length ? rows.length + '件の候補（選択すると反映）' : '一致する品目がありません';
        setItemResultsOpen(true);
      } catch (ex) { if (n === searchSequence) error(ex); }
    }, 220);
  });
  $('item-search').addEventListener('keydown', event => {
    if (event.key === 'Escape' && !$('item-picker-options').hidden) {
      event.preventDefault(); event.stopPropagation(); setItemResultsOpen(false); return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      if (!$('item-picker-options').hidden && $('item-results').options.length) {
        if (!$('item-results').value) $('item-results').selectedIndex = 0;
        applySelectedItem();
      }
    } else if (event.key === 'ArrowDown' && !$('item-picker-options').hidden && $('item-results').options.length) {
      event.preventDefault(); $('item-results').focus();
    }
  });
  $('item-results').addEventListener('change', () => applySelectedItem());
  $('item-results').addEventListener('dblclick', () => applySelectedItem());
  $('item-results').addEventListener('keydown', event => {
    if (event.key === 'Enter') { event.preventDefault(); applySelectedItem(); }
  });
  // 候補を選んだ時点でﾌｫｰﾑへ反映する。DB保存は保存前ﾌﾟﾚﾋﾞｭｰで別途確認する。
  async function applySelectedItem() {
    if (!catalog?.edit || isAccessory()) return;
    const selectedId=$('item-results').value;
    if(!selectedId) return;
    const token=++masterSelection, requestSequence=searchSequence;
    itemPending=true; masterIssue=''; previewSequence++; syncInputOrigins();
    try {
      const item=await query('item',{id:selectedId});
      if(!editor.open || token!==masterSelection || isAccessory()) return;
      if(requestSequence!==searchSequence){masterIssue='品目の選択を確認してください。';return;}
      const previousId=String(field('factory_part_id').value||'');
      const changed=!!previousId && previousId!==String(item.id);
      masterAuto=true;
      for(const [key,val] of Object.entries({item_id:'',factory_part_id:item.id,display_name:(item.partnumber||'')+' / '+(item.productname||''),cycle_seconds:item.cycle,cavities:item.cavity_count})) field(key).value=window.PlanningNumbers?.spec(field(key)) ? window.PlanningNumbers.compact(val) : (val??'');
      // 品目に紐付く手配・金型は旧品目のものを引き継がない。数量・設備・希望日時は手入力のまま保持。
      if(changed){field('order_no').value='';field('mold_code').value='';}
      const missing=[];
      if(!String(item.partnumber||'').trim()) missing.push('品番');
      if(!String(item.productname||'').trim()) missing.push('品名');
      if(!(Number(item.cycle)>0)) missing.push('ｻｲｸﾙ時間');
      if(!(Number.isInteger(Number(item.cavity_count))&&Number(item.cavity_count)>0)) missing.push('取り数');
      masterIssue=missing.length?'品目ﾏｽﾀの必須項目：'+missing.join('・')+'を登録し、再選択してください。':'';
      invalidateAutoPreview(); previewSequence++;
      searchSequence++; $('item-search').value='';$('item-results').replaceChildren();setItemResultsOpen(false);
      setDirty();
      // L/R登録の照合が終わるまで保存を有効にせず、単品としての誤登録を防ぐ。
      try {
        if(typeof window.planningLrSelectItem!=='function')throw Error('L/R読込処理が利用できません。画面を再読込してください。');
        await window.planningLrSelectItem(item);
      } catch(ex) {
        masterIssue='L/R組合せを確認できません：'+ex.message;
      }
    } catch(ex) { if(token===masterSelection){masterIssue='品目を取得できません：'+ex.message; error(ex);} }
    finally { if(token===masterSelection){itemPending=false;syncInputOrigins();calculate();} }
  }
  // ｻｰﾊﾞｰが検証した候補値と保存値を比較表示。確定まではDBを更新しない。
  // 確定操作より先に、ｻｰﾊﾞｰが返した変更前後と競合警告を利用者へ表示する。
  // 空欄と0を区別し、日時は日付・時刻を一行にまとめる。
  const reviewValue = value => value == null || value === '' ? '—' : String(value);
  // 秒が00のDB値と分精度の入力値を同じ表記にし、見かけだけの日時差分を表示しない。
  const reviewDateTime = (row, date, time) => {
    const raw = String(row?.[time] ?? '');
    const clock = /^\d{2}:\d{2}:00$/.test(raw) ? raw.slice(0,5) : raw;
    return [row?.[date],clock].filter(v => v != null && v !== '').join(' ');
  };
  function showChanges(result) {
    proposalToken = result.proposal.token;
    const container = $('change-content');
    container.replaceChildren();
    const changes = result.proposal.changes;
    const deletionCount = changes.filter(change => change.delete).length;
    const newCount = changes.filter(change => !change.delete && !change.before?.id).length;
    const updateCount = changes.length - deletionCount - newCount;
    const deletionOnly = deletionCount > 0 && deletionCount === changes.length;
    $('preview-title').textContent = deletionOnly ? '生産計画の削除確認' : '変更内容の確認';
    $('change-commit').textContent = deletionOnly ? '削除を確定' : 'この内容で確定';
    $('change-cancel').textContent = editor.open ? '編集に戻る' : 'ｷｬﾝｾﾙ';
    preview.classList.toggle('is-delete-preview', deletionOnly);
    const overview = $('change-summary');
    overview.replaceChildren();
    overview.append(element('strong', '対象 ' + changes.length + '件'));
    for (const [count, label, cls] of [[newCount,'新規','review-new'],[updateCount,'変更','review-update'],[deletionCount,'削除','review-delete']]) {
      if (count) overview.append(element('span', label + ' ' + count + '件', 'review-count ' + cls));
    }
    // 計画単位でまとめ、同じ品名を繰り返さない。実際に異なる項目だけ表示。
    const datePairs = [ ['開始日時','start_date','start_time'], ['計算完了日時','calculated_end_date','calculated_end_time'], ['手動完了日時','manual_end_date','manual_end_time'] ];
    const pairedFields = new Set(datePairs.flatMap(pair => pair.slice(1)));
    for (const change of changes) {
      const before = change.before || {}, after = change.after || {};
      const record = change.delete ? before : after;
      const section = element('section', undefined, 'review-plan');
      const heading = element('div', undefined, 'review-plan-heading');
      const type = change.delete ? '削除' : before.id ? '変更' : '新規';
      heading.append(element('span', type, 'review-count ' + (change.delete ? 'review-delete' : before.id ? 'review-update' : 'review-new')),
        element('strong', record.display_name || before.display_name || record.work_type || '名称未設定'));
      section.append(heading);
      section.append(element('div', [before.id ? '計画 #' + before.id : '新規計画', '設備：' + (record.machine_code || before.machine_code || '未設定'), record.order_no ? '手配No.：' + record.order_no : ''].filter(Boolean).join('　｜　'), 'review-plan-meta'));
      if (change.delete) {
        const start = reviewDateTime(before,'start_date','start_time');
        const end = reviewDateTime(before,'manual_end_date','manual_end_time') || reviewDateTime(before,'calculated_end_date','calculated_end_time');
        section.append(element('div', '期間：' + reviewValue(start) + ' ～ ' + reviewValue(end), 'review-plan-meta'));
        section.append(element('p', '工程表・作業表から除外（履歴は保持）', 'review-delete-text'));
      } else {
        const table = element('table', undefined, 'review-diff-table');
        const head = element('tr');
        ['項目','変更前','変更後'].forEach(v => head.append(element('th', v)));
        const thead = element('thead'); thead.append(head); table.append(thead);
        const tbody = element('tbody');
        function addRow(label, oldValue, newValue) {
          if (String(oldValue ?? '') === String(newValue ?? '')) return;
          const row = element('tr');
          row.append(element('th',label),element('td',reviewValue(oldValue),'review-before'),element('td',reviewValue(newValue),'review-after'));
          tbody.append(row);
        }
        for (const [label,date,time] of datePairs) addRow(label,reviewDateTime(before,date,time),reviewDateTime(after,date,time));
        // ｸﾞﾙｰﾌﾟIDだけでは所属先を確認できないため、確定前に名称で表示する。
        // 新規ｸﾞﾙｰﾌﾟは確定時にIDが作られるので、入力した名称を候補として示す。
        const groupName = id => (catalog.groups || []).find(group => String(group.id) === String(id))?.group_name ||
          (id ? 'ｸﾞﾙｰﾌﾟ #' + id : '');
        addRow('ｸﾞﾙｰﾌﾟ', groupName(before.group_id),
          after._new_group_name ? after._new_group_name + '（新規）' : groupName(after.group_id));
        for (const field of catalog.fields) if (!pairedFields.has(field.name) && field.name !== 'group_id') {
          const numeric=['integer','decimal','slot','signed'].includes(field.type)||field.name==='calculated_hours';
          const format=value=>numeric?(window.PlanningNumbers?.compact(value)??value):value;
          addRow(field.label,format(before[field.name]),format(after[field.name]));
        }
        if (tbody.children.length) { table.append(tbody); section.append(table); }
        else section.append(element('p','表示項目の変更はありません。','review-plan-meta'));
        // 同一設備ではﾊﾞｰは1本だが、相手側の数量・手配No.も確定前に必ず確認する。
        if (after._lr_tag && after._lr_other_item) {
          const primary=after._lr_side||'',other=after._lr_other_side||'';
          const details=element('p',
            'L/R '+(after._lr_mode==='SAME_MACHINE'?'同一設備・1本':'異設備・2本')+
            ' ／ '+primary+'側：'+(after.order_no||'手配No.未設定')+'・'+(after.required_quantity||'')+'個'+
            ' ／ '+other+'側：'+(after._lr_other_order||'手配No.未設定')+'・'+(after._lr_other_quantity||'')+'個'+
            (after._lr_shots?' ／ 共通'+after._lr_shots+'ｼｮｯﾄ':'')+
            (Number(after._lr_primary_surplus)>0||Number(after._lr_other_surplus)>0
              ?' ／ 余剰：'+primary+'側'+(after._lr_primary_surplus||'0')+'個、'+other+'側'+(after._lr_other_surplus||'0')+'個':''),
            'review-plan-meta');
          section.append(details);
        }
      }
      container.append(section);
    }
    const involved = new Set(changes.map(c => String(c.before?.id || 'new')));
    const warnings = Object.entries(result.warnings || {}).filter(([id]) => involved.has(id));
    const calendarNotes = $('change-calendar-notes');
    calendarNotes.replaceChildren();
    const calendar = result.calendar || [];
    if (calendar.length) calendarNotes.append(element('strong', '休日・稼働時間の確認'));
    for (const info of calendar) {
      const block = element('div',undefined,'review-calendar-item');
      if (info.message) block.append(element('p',info.message));
      const rows = [['希望日時',info.requested],['現在の開始',info.start],['完了予定',info.end],['推奨開始',info.suggestedStart],['推奨完了',info.suggestedEnd],['稼働時間',(Number(info.workMinutes||0)/60).toFixed(2)+'時間'],['停止時間',(Number(info.stoppedMinutes||0)/60).toFixed(2)+'時間']];
      const dl = element('dl');
      for (const [label,value] of rows) if (value != null && value !== '') dl.append(element('dt',label),element('dd',String(value)));
      block.append(dl); calendarNotes.append(block);
    }
    const needsCorrection = calendar.some(info => Boolean(info.suggestedStart));
    $('change-commit').disabled = needsCorrection;
    const warningBox = $('change-warnings');
    warningBox.replaceChildren();
    warningBox.hidden = false;
    for (const cls of ['operation-alert','operation-alert-warning','operation-alert-error']) warningBox.classList.toggle(cls, false);
    warningBox.classList.toggle('error', needsCorrection);
    if (needsCorrection) warningBox.append(element('strong','日時の補正が必要です。'),element('p','休日・非稼働時間と一致しません。編集に戻り、補正を選ぶか日時を修正してください。'));
    if (warnings.length) {
      warningBox.append(element('strong','注意事項'));
      const list = element('ul');
      for (const [id, items] of warnings) for (const item of items) list.append(element('li','計画 #' + id + '：' + item));
      warningBox.append(list);
    }
    // 重複は保存可能だが、設備・相手計画・実際に重なる時間を確定前に提示する。
    if (result.overlapDetails?.length) {
      const list = element('ul');
      for (const detail of result.overlapDetails) {
        const [machine, first, second, from, to] = String(detail).split('|');
        list.append(element('li', '設備 ' + machine + '：' + first + ' と ' + second +
          ' が ' + String(from).replace('T', ' ') + '～' + String(to).replace('T', ' ') + ' に重複'));
      }
      warningBox.append(element('strong', '設備重複を確認して保存できます'), list);
    }
    if (result.orderWarnings?.length) {
      const group = element('div', undefined, 'order-review-warning');
      group.append(element('strong', '⚠ 手配No.の重複'));
      for (const text of result.orderWarnings) group.append(element('p', text));
      warningBox.append(group);
    }
    if (deletionOnly) {
      warningBox.append(element('p','削除は確定ﾎﾞﾀﾝを押した時点で実行します。電子日報実績は削除しません。履歴を保持し、直前操作の取消が可能です。'));
      if (dirty && editor.open) warningBox.append(element('p','未保存の編集内容は保存されません。'));
    }
    preview.showModal();
    $('change-cancel').focus();
  }
  window.planningExternalPreview = showChanges;
  window.planningExternalReload = reload;
  window.planningExternalOpen = openPlan;
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (busy) return;
    busy = true;
    // 確認処理が終わるまでﾎﾞﾀﾝの表示を変え、連打と操作不安を防止。
    const save = $('editor-save');
    const saveText = save.textContent;
    save.disabled = true;
    save.textContent = '変更内容を確認中…';
    try {
      window.PlanningAlert.clear($('editor-alert'));
      clean();
      if(itemPending) throw Error('品目の取得が完了するまでお待ちください。');
      if(autoMode()) {
        if(masterIssue || !field('factory_part_id').value) throw Error(masterIssue || '品目ﾏｽﾀから選択してください。');
        if(!(Number.isSafeInteger(Number(field('required_quantity').value))&&Number(field('required_quantity').value)>0)) throw Error('必要個数は正の整数で入力してください。');
        invalidateAutoPreview();
      } else confirmNoOverlapInEditor();
      showChanges(await call('save', {
        ...fields(),
        shiftFollowers: String($('editor-shift-followers')?.checked),
        calculate: String($('calculate-on-save').checked),
        masterAuto: String(autoMode()),
        adjustHoliday: String($('holiday-adjust').checked)
      }));
    } catch (ex) {
      error(ex);
    } finally {
      busy = false;
      save.disabled = itemPending || (autoMode() && (!!masterIssue || !field('factory_part_id')?.value));
      save.textContent = saveText;
    }
  });
  $('change-cancel').addEventListener('click', () => preview.close());
  // 連打を抑止し、確定後にのみ入力状態を解除して一覧を再取得する。
  $('change-commit').addEventListener('click', async () => {
    if (busy) return;
    busy = true;
    $('change-commit').disabled = true;
    const commitText = $('change-commit').textContent;
    const deleting = commitText === '削除を確定';
    // 編集画面から所属を指定した場合、保存後にｸﾞﾙｰﾌﾟの見出しが見える表示へ切り替える。
    // 外部の一括操作や削除では表示条件を勝手に変えない。
    const groupedFromEditor = !deleting && editor.open &&
      ['existing', 'new'].includes($('editor-group-mode').value);
    const newGroupFromEditor = groupedFromEditor && $('editor-group-mode').value === 'new';
    $('change-commit').textContent = deleting ? '削除しています…' : '保存しています…';
    try {
      await call('commit', {
        token: proposalToken
      });
      preview.close();
      dirty = false;
      editor.close();
      // 通常保存の成功通知は出さず、一覧を更新する。削除結果・ｴﾗｰ通知は維持する。
      if (!deleting) message('');
      if (groupedFromEditor) {
        $('gantt-group-mode').value = 'group';
        savePreferences();
        // 前回の折りたたみ設定が残っていても、今回追加した計画をすぐ確認できるようにする。
        $('gantt-groups-expand')?.click();
      }
      await reload();
      let groupRefreshFailed = false;
      if (newGroupFromEditor) {
        // 同じ画面で次の計画を編集するとき、新規作成したｸﾞﾙｰﾌﾟも選択肢に含める。
        // 候補の再取得失敗は、確定済みの保存失敗として扱わない。
        try {
          catalog.groups = await call('groups');
          const groupField = field('group_id');
          groupField.replaceChildren(new Option('選択してください', ''),
            ...catalog.groups.map(group => new Option(group.group_name, group.id)));
        } catch (refreshError) {
          groupRefreshFailed = true;
        }
      }
      if (groupedFromEditor) message(groupRefreshFailed
        ? 'ｸﾞﾙｰﾌﾟは保存しました。候補一覧を更新するには画面を再読込してください。'
        : 'ｸﾞﾙｰﾌﾟ別表示に切り替えました。');
      if (deleting) message('計画を削除しました。直前操作を取消から復元できます。');
    } catch (ex) {
      // 確定が失敗した場合は、成功通知と紛らわしくならないよう赤色で表示する。
      $('change-warnings').classList.add('error');
      window.PlanningAlert.render($('change-warnings'), ex.message);
    } finally {
      busy = false;
      $('change-commit').disabled = false;
      $('change-commit').textContent = commitText;
    }
  });
  $('editor-close').addEventListener('click', closeEditor);
  editor.addEventListener('cancel', event => {
    event.preventDefault();
    closeEditor();
  });
  $('editor-copy').addEventListener('click', () => openPlan(current.id, true));
  // 画面下部の削除ﾎﾞﾀﾝと右ｸﾘｯｸﾒﾆｭｰから同じ確認ﾌﾛｰを呼び出す。
  async function requestPlanDelete(id) {
    if (busy || !catalog?.delete) return;
    const target = board.plans.find(p => String(p.id) === String(id));
    if (!target) { message('対象計画が見つかりません。画面を更新してから選択してください。', 'error'); return; }
    // 事前のﾌﾞﾗｳｻﾞ確認は廃止し、ｻｰﾊﾞｰの差分ﾌﾟﾚﾋﾞｭｰのみで確認する。
    busy = true;
    const button = $('editor-delete');
    if (button) button.disabled = true;
    try {
      showChanges(await call('batch', {
        selection: JSON.stringify([{ id: target.id, version: target.version }]),
        operation: 'delete', argument: ''
      }));
    } catch (ex) { error(ex); }
    finally { busy = false; if (button) button.disabled = false; }
  }
  window.planningExternalDelete = id => requestPlanDelete(id);
  $('editor-delete')?.addEventListener('click', () => requestPlanDelete(current.id));
  $('plan-new')?.addEventListener('click', () => openPlan());
  $('history-panel').addEventListener('toggle', async () => {
    if (!$('history-panel').open || !current.id) return;
    try {
      const rows = await query('history', {
        id: current.id
      });
      $('plan-history').replaceChildren(...rows.map(r => {
        const d = element('details'),
          s = element('summary', r.created_at + ' ' + r.actor + ' ' + r.action);
        d.append(s, element('pre', r.detail_json));
        return d;
      }));
    } catch (ex) {
      error(ex);
    }
  });
  // 検索欄は入力後に自動適用し、状態・設備は選択と同時に反映する。
  // URLにも検索条件を残すため、再読込や共有時に同じ条件を復元できる。
  const applyBoardFilters = () => {
    const params = new URLSearchParams(new FormData($('board-filter')));
    params.delete('from'); // 内部表示日をURLに固定せず、再訪問時に今日から表示する。
    history.replaceState(null, '', location.pathname + '?' + params);
    renderBoard();
    // 共通の画面側ﾌｨﾙﾀｰで絞る。ｻｰﾊﾞｰの元計画・重複判定は変更しない。
    refreshGantt();
  };
  let filterTimer;
  $('board-filter').querySelector('[name=q]').addEventListener('input', () => {
    clearTimeout(filterTimer);
    filterTimer = setTimeout(applyBoardFilters, 250);
  });
  $('board-filter').addEventListener('change', applyBoardFilters);
  $('board-filter').addEventListener('submit', event => {
    event.preventDefault();
    clearTimeout(filterTimer);
    applyBoardFilters();
  });
  $('board-machine').addEventListener('change', () => {
    renderBoard(); redrawGantt();
  });
  const updateSearchScope = () => {
    const custom = $('board-search-scope').value === 'custom';
    $('board-search-from').disabled = !custom;
    $('board-search-to').disabled = !custom;
    renderBoard(); redrawGantt();
  };
  $('board-search-scope').addEventListener('change', updateSearchScope);
  for (const name of ['board-search-from','board-search-to','board-match']) $(name).addEventListener('change', () => {
    if ($('board-search-from').value && $('board-search-to').value && $('board-search-from').value > $('board-search-to').value) {
      message('検索期間の終了日は開始日以降にしてください。','error'); return;
    }
    renderBoard(); redrawGantt();
  });
  $('board-filter-clear').addEventListener('click', () => {
    clearTimeout(filterTimer);
    $('board-filter').querySelector('[name=q]').value = '';
    $('board-filter').querySelector('[name=status]').value = '';
    $('board-machine').value = '';
    $('gantt-worktype').value = '';
    $('gantt-warnings-only').checked = false;
    $('board-search-scope').value = 'all';
    $('board-match').value = 'partial';
    $('board-search-from').value = ''; $('board-search-to').value = '';
    // 変更イベントを通さずに値を消すため、利用者別の保存条件もここで更新する。
    // これを省くと再読込時に設備・期間・作業区分の古い条件が復元される。
    savePreferences();
    updateSearchScope(); applyBoardFilters();
  });
  for (const name of ['gantt-worktype', 'gantt-warnings-only', 'gantt-sort',
    'gantt-sort-direction','gantt-sort-second','gantt-sort-second-direction']) $(name)?.addEventListener('change', () => {
    if ($('gantt-sort-second').value === $('gantt-sort').value) {
      $('gantt-sort-second').value = '';
      message('優先1と優先2は別の条件を選択してください。','error');
    }
    renderBoard(); redrawGantt();
  });
  $('gantt-sort-reset').addEventListener('click', () => {
    $('gantt-sort').value='display_order'; $('gantt-sort-direction').value='asc';
    $('gantt-sort-second').value=''; $('gantt-sort-second-direction').value='asc';
    savePreferences(); renderBoard(); redrawGantt();
  });
  $('gantt-sort-save-default')?.addEventListener('click',async()=>{
    try {
      if(!confirm('現在の優先1・優先2を、この工場の標準設定に保存しますか？'))return;
      catalog.viewSettings=await call('viewSortSave',{primary:$('gantt-sort').value,
        direction:$('gantt-sort-direction').value,second:$('gantt-sort-second').value,
        secondDirection:$('gantt-sort-second-direction').value});
    } catch(ex){error(ex);}
  });
  // 管理者の設備順は工場別app_settingsへ保存。新規設備は順位未設定として末尾へ置く。
  const machineList=$('machine-order-list');
  function renderMachineOrder(){
    if(!machineList||!catalog)return;
    const ranks=window.planningMachineRanks||{};
    const machines=[...catalog.machines].sort((a,b)=>(ranks[a.code]??Number.MAX_SAFE_INTEGER)-(ranks[b.code]??Number.MAX_SAFE_INTEGER)
      || String(a.code).localeCompare(String(b.code),'ja',{numeric:true}));
    machineList.replaceChildren();
    for(const machine of machines){
      const row=element('div',undefined,'machine-order-row');row.draggable=true;row.dataset.id=machine.id;
      const label=element('span',machine.label||machine.code);row.append(label);
      for(const [caption,step] of [['↑',-1],['↓',1]]){
        const button=element('button',caption);button.type='button';button.setAttribute('aria-label',machine.code+'を'+(step<0?'上':'下')+'へ移動');
        button.addEventListener('click',()=>{const sibling=step<0?row.previousElementSibling:row.nextElementSibling;if(sibling)machineList.insertBefore(row,step<0?sibling:sibling.nextElementSibling);});row.append(button);
      }
      row.addEventListener('dragstart',event=>event.dataTransfer.setData('text/plain',String(machine.id)));
      row.addEventListener('dragover',event=>event.preventDefault());
      row.addEventListener('drop',event=>{event.preventDefault();const moving=[...machineList.children].find(item=>item.dataset.id===event.dataTransfer.getData('text/plain'));if(moving&&moving!==row)machineList.insertBefore(moving,row);});
      machineList.append(row);
    }
  }
  $('machine-order-save')?.addEventListener('click',async()=>{
    try {const settings=await call('machineOrderSave',{machineIds:JSON.stringify([...machineList.children].map(row=>row.dataset.id))});
      window.planningMachineRanks=settings.machineRanks||{};catalog.viewSettings=settings;renderBoard();redrawGantt();}
    catch(ex){error(ex);}
  });
  $('machine-order-reset')?.addEventListener('click',async()=>{
    try {if(!confirm('この工場の設備順を標準順に戻しますか？'))return;
      const settings=await call('machineOrderReset',{});window.planningMachineRanks=settings.machineRanks||{};
      catalog.viewSettings=settings;renderMachineOrder();renderBoard();redrawGantt();}
    catch(ex){error(ex);}
  });
  for (const name of ['gantt-days', 'gantt-precise']) $(name)?.addEventListener('change', () => {
    try { sessionStorage.setItem('planning-' + name + '-' + ctx, String($(name).type === 'checkbox' ? $(name).checked : $(name).value)); } catch (e) { }
    window.dispatchEvent(new Event('planning-view'));
  });
  // 他の担当者の確定内容は、操作していない間に表示ﾃﾞｰﾀだけ更新する。
  // 編集中・選択中・差分確認中は画面を変えず、保存は必ず従来の確認操作を通す。
  let lastRefreshAttemptAt = 0;
  const maybeAutoRefresh = () => {
    const now = Date.now();
    if (!catalog || document.hidden || busy || dirty || drag || selectedIds.size ||
      document.querySelector('dialog[open]') || reloadInFlight ||
      now - lastRefreshAt < 60000 || now - lastRefreshAttemptAt < 60000) return;
    lastRefreshAttemptAt = now;
    reload(true).catch(ex => message('自動更新できません：' + ex.message, 'error'));
  };
  setInterval(maybeAutoRefresh, 30000);
  document.addEventListener('visibilitychange', maybeAutoRefresh);
  window.addEventListener('focus', maybeAutoRefresh);
  $('gantt-export')?.addEventListener('click', async () => {
    if (busy) return;
    const rows = visiblePlans();
    if (rows.length > 10000) { message('CSV出力は1万件以内に絞り込んでください。', 'error'); return; }
    busy = true;
    try {
      const result = await fetch(ctx + '/GanttCsv', {
        method: 'POST', credentials: 'same-origin',
        headers: { 'X-CSRF-Token': root.dataset.csrf, 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8' },
        body: new URLSearchParams({ ids: rows.map(p => p.id).join(',') })
      });
      if (result.redirected) throw Error('認証の有効期限が切れました。再ﾛｸﾞｲﾝしてください。');
      if (!result.ok) { let info = {}; try { info = await result.json(); } catch { } throw Error(info.error || 'CSVを保存できませんでした。'); }
      const blob = await result.blob();
      const disposition = result.headers.get('Content-Disposition') || '';
      const name = disposition.match(/filename="?([^";]+)"?/i)?.[1] || 'gantt_visible.csv';
      const href = URL.createObjectURL(blob), link = document.createElement('a');
      link.href = href; link.download = name; document.body.append(link); link.click(); link.remove();
      setTimeout(() => URL.revokeObjectURL(href), 60000);
      message('表示対象 ' + rows.length + ' 件のCSVをｻｰﾊﾞｰ指定ﾌｫﾙﾀﾞに保存し、ﾀﾞｳﾝﾛｰﾄﾞしました。');
    } catch (ex) { error(ex); } finally { busy = false; }
  });
  $('board-select-visible')?.addEventListener('click', () => {
    const rows = visiblePlans();
    if (rows.length > 100) { message('表示対象が' + rows.length + '件あります。100件以下に絞り込んでください。', 'error'); return; }
    selectedIds = new Set(rows.map(p => String(p.id)));
    updateSelection();
  });
  $('board-clear-selection')?.addEventListener('click', () => { selectedIds.clear(); updateSelection(); });
  $('board-list-clear')?.addEventListener('click', () => { selectedIds.clear(); updateSelection(); });
  $('board-selection-clear')?.addEventListener('click', () => { selectedIds.clear(); updateSelection(); });
  $('board-check-all')?.addEventListener('change', event => {
    if (!catalog?.delete || busy) { updateSelection(); return; }
    const rows = visiblePlans().slice(0, 500);
    if (rows.length > 100) { message('一括選択は100件以下に絞り込んでください。', 'error'); updateSelection(); return; }
    // 一括選択は表示中の計画に限定し、ﾌｨﾙﾀ変更前の選択を誤って巻き込まない。
    selectedIds.clear();
    if (event.target.checked) for (const plan of rows) selectedIds.add(String(plan.id));
    updateSelection();
  });
  $('batch-apply-status')?.addEventListener('click', () => bulk('status', $('batch-status').value));
  $('batch-shift')?.addEventListener('click', () => {
    const hours = Number($('batch-shift-hours').value);
    if (!/^-?[0-9]+$/.test($('batch-shift-hours').value) || !Number.isInteger(hours) || Math.abs(hours) > 87600 || hours === 0) { message('移動時間は0以外の整数（±87600時間以内）で指定してください。', 'error'); return; }
    bulk('shift', hours);
  });
  $('batch-sequence')?.addEventListener('click', () => {
    const start = $('batch-sequence-start').value;
    if (!start || !/^\d{4}-\d{2}-\d{2}T\d{2}:00$/.test(start)) { message('順次配置の開始日時を1時間単位で指定してください。', 'error'); return; }
    bulk('sequence', start);
  });
  $('batch-pack-followers')?.addEventListener('click', async () => {
    if (busy) return;
    try {
      const rows = chosenPayload();
      if (rows.length !== 1) throw Error('後続自動調整の基準計画は1件だけ選択してください。');
      busy = true;
      showChanges(await call('repairFollowers', { anchor: rows[0].id, version: rows[0].version }));
    } catch (ex) { error(ex); } finally { busy = false; }
  });
  function deleteSelectedPlans() {
    if (!catalog?.delete || busy) return;
    try {
      const selection = chosenPayload();
      bulk('delete', '');
    } catch (ex) { error(ex); }
  }
  $('batch-delete')?.addEventListener('click', deleteSelectedPlans);
  $('board-list-delete')?.addEventListener('click', deleteSelectedPlans);
  $('board-selection-delete')?.addEventListener('click', deleteSelectedPlans);
  // 全件初期化は画面の選択件数ではなく、ｻｰﾊﾞｰで確認した工場全件を対象にする。
  const resetDialog = $('schedule-reset-dialog');
  if (resetDialog) {
    let resetToken = null;
    const password = $('schedule-reset-password'), confirmButton = $('schedule-reset-confirm');
    const cancelButton = $('schedule-reset-cancel'), openButton = $('schedule-reset-open');
    const resetError = $('schedule-reset-error');
    const syncResetButton = () => {
      password.disabled = !resetToken || busy;
      confirmButton.disabled = busy || !resetToken || !password.value;
    };
    const resetVersionError = '初期化機能の画面とｻｰﾊﾞｰの版が一致していません。最新版WARを現在の工場に再配置し、Tomcatを再起動してから画面を再読み込みしてください。';
    const resetFailure = ex => ex.message === '操作が不正です。' ? resetVersionError : ex.message;
    password.addEventListener('input', syncResetButton);
    resetDialog.addEventListener('close', () => { password.value = ''; resetToken = null; syncResetButton(); });
    resetDialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); });
    cancelButton.addEventListener('click', () => { if (!busy) resetDialog.close(); });
    openButton.addEventListener('click', async () => {
      if (busy || !catalog?.admin) return;
      if (dirty && editor.open) { message('編集中の計画を保存または閉じてから初期化してください。', 'error'); return; }
      busy = true;
      openButton.disabled = true;
      resetToken = null; password.value = ''; resetError.textContent = '';
      $('schedule-reset-factory').textContent = '';
      $('schedule-reset-count').textContent = '対象を確認中…';
      $('schedule-reset-details').textContent = '';
      syncResetButton();
      toggleSettings(false);
      resetDialog.showModal();
      cancelButton.disabled = true;
      try {
        // 最新のJSだけ公開され旧Servletが動く場合、一般的な操作ｴﾗｰではなく版ずれを案内。
        const status = await call('resetStatus');
        if (status.protocol !== 'schedule-reset-v1') throw Error(resetVersionError);
        $('schedule-reset-factory').textContent = status.factory;
        const result = await call('resetPreview', {});
        $('schedule-reset-factory').textContent = result.factory;
        $('schedule-reset-count').textContent = Number(result.count).toLocaleString('ja-JP') + '件';
        $('schedule-reset-details').textContent = '固定計画：' + result.fixed + '件 ／ 実績紐づけあり：' + result.linked + '件';
        if (result.count > 0) resetToken = result.token;
        else resetError.textContent = '初期化する計画はありません。';
      } catch (ex) {
        $('schedule-reset-count').textContent = '確認できません';
        resetError.textContent = resetFailure(ex);
      } finally {
        busy = false; openButton.disabled = false; cancelButton.disabled = false; syncResetButton();
        if (resetToken && resetDialog.open) password.focus();
      }
    });
    $('schedule-reset-form').addEventListener('submit', async event => {
      event.preventDefault();
      if (busy || !resetToken || !password.value || !catalog?.admin) return;
      busy = true; cancelButton.disabled = true; syncResetButton();
      resetError.textContent = ''; confirmButton.textContent = '初期化しています…';
      let completed = false;
      try {
        const result = await call('resetCommit', {token:resetToken, resetPassword:password.value});
        completed = true;
        resetToken = null; selectedIds.clear(); resetDialog.close();
        // 既存の取得要求が先に完了してから、初期化後の情報を再取得する。
        if (reloadInFlight) await reloadInFlight.catch(() => {});
        try { await reload(); message(result.message); }
        catch (ex) { message(result.message + ' 画面を再読み込みしてください。', 'error'); }
      } catch (ex) {
        resetError.textContent = resetFailure(ex);
        if (ex.message === '操作が不正です。') resetToken = null;
      }
      finally {
        password.value = ''; busy = false; cancelButton.disabled = false;
        confirmButton.textContent = 'すべて初期化する'; syncResetButton();
        if (!completed && resetDialog.open) password.focus();
      }
    });
  }
  $('board-undo')?.addEventListener('click', async () => {
    if (busy || !confirm('このﾛｸﾞｲﾝｾｯｼｮﾝで最後に確定した操作を取り消しますか？ 他の担当者の更新があれば取消は失敗します。')) return;
    busy = true;
    try { await call('undo', {}); selectedIds.clear(); await reload(); message('直前の確定操作を取り消しました。'); }
    catch (ex) { error(ex); } finally { busy = false; }
  });
  $('scale').addEventListener('change', () => {
    try {
      sessionStorage.setItem('planning-scale-' + ctx, $('scale').value);
    } catch (e) { }
  });
  // 付帯作業ﾊﾟﾚｯﾄ：設備行の時間帯に置き、既存計画の移動とは独立した新規計画にする。
  function auxiliaryDuration() {
    if(!/^[0-9]+$/.test($('aux-hours').value) || !$('aux-hours').checkValidity()) throw Error('付帯作業の工数を確認してください。');
    const hours = Number($('aux-hours').value);
    if (!Number.isInteger(hours) || hours < 1 || hours > 168)
      throw Error('付帯作業の工数は1～168時間の整数で指定してください。');
    return hours;
  }
  function auxiliaryDefaults(type, date, time, machine, order) {
    const hours = auxiliaryDuration();
    const start = new Date(date + 'T' + time + ':00Z');
    if (!Number.isFinite(start.getTime())) throw Error('配置する日時を確認してください。');
    const machineCode = machine || $('board-machine').value || '';
    const desired = machineCode ? slots.nextFree(board.plans, machineCode, start.getTime(), hours) : start.getTime();
    const begin = new Date(desired);
    const end = new Date(desired + hours * 3600000);
    return {
      work_type: type, display_name: type, machine_code: machineCode,
      display_order: order || String(Math.max(0, ...board.plans.map(p => Number(p.display_order) || 0)) + 1),
      start_date: begin.toISOString().slice(0, 10), start_time: begin.toISOString().slice(11, 16), manual_hours: String(hours),
      manual_end_date: end.toISOString().slice(0, 10), manual_end_time: end.toISOString().slice(11, 16),
      status: '未着手', cycle_seconds: '', cavities: '', calculated_hours: '',
      calculated_end_date: '', calculated_end_time: '', item_id: '', factory_part_id: ''
    };
  }
  // 高度な右ｸﾘｯｸﾒﾆｭｰも従来の新規計画ﾌｫｰﾑを使う（直接保存しない）。
  window.planningOpenAuxiliaryAt = (type, track, clientX) => {
    if (!catalog?.edit || busy || !['型替え','材料替え','色替え','清掃','点検','その他'].includes(type)) return;
    if (!track?.dataset?.dropMachine || !track.dataset.dropFirst) return;
    try {
      const bounds=track.getBoundingClientRect();
      const x=Math.max(0,Math.min(track.clientWidth-1,clientX-bounds.left));
      const step=Number($('scale').value);
      const hour=Math.floor(x*Number(track.dataset.dropHoursPerPixel)/step)*step;
      const at=new Date(Date.parse(track.dataset.dropFirst+'T08:30:00Z')+hour*3600000);
      if(!Number.isFinite(at.getTime())) throw Error('指定時刻を取得できません。');
      const time=step===24?'08:00':at.toISOString().slice(11,16);
      openPlan(null,false,auxiliaryDefaults(type,at.toISOString().slice(0,10),time,track.dataset.dropMachine,track.dataset.dropOrder));
    }catch(ex){error(ex);}
  };
  // 型替え・清掃等の工数ﾃﾝﾌﾟﾚｰﾄ。作業名は既存6種類に限定する。
  // 標準工数は共有DBではなく利用者のﾌﾞﾗｳｻﾞに保存し、使用時のみ新規計画に反映する。
  const templateDefaults = { '型替え': 2, '材料替え': 1, '色替え': 1, '清掃': 1, '点検': 1, 'その他': 1 };
  let templates = { ...templateDefaults, ...readLocal(templateKey, {}) };
  function updateTemplateForm() {
    const type = $('template-type')?.value;
    if (type && $('template-hours')) $('template-hours').value = String(templates[type] || 2);
  }
  $('template-type')?.addEventListener('change', updateTemplateForm);
  $('template-save')?.addEventListener('click', () => {
    const type = $('template-type').value, hours = Number($('template-hours').value);
    if (!catalog?.edit || !(type in templateDefaults) || !/^[0-9]+$/.test($('template-hours').value) || !Number.isInteger(hours) || hours < 1 || hours > 168) {
      message('付帯作業の標準工数は1～168時間で指定してください。', 'error'); return;
    }
    templates[type] = hours; writeLocal(templateKey, templates);
    message(type + ' の標準工数 ' + hours + '時間をこのﾌﾞﾗｳｻﾞに保存しました。');
  });
  $('template-apply')?.addEventListener('click', () => {
    if (!catalog?.edit) return;
    const type = $('template-type').value, hours = Number($('template-hours').value);
    if (!(type in templateDefaults) || !/^[0-9]+$/.test($('template-hours').value) || !Number.isInteger(hours) || hours < 1 || hours > 168) {
      message('工数は1～168時間の整数で入力してください。', 'error'); return;
    }
    $('aux-hours').value = String(hours);
    openPlan(null, false, auxiliaryDefaults(type, document.querySelector('[name=from]').value, '08:00'));
  });
  updateTemplateForm();
  const palette = $('auxiliary-palette');
  if (palette) {
    palette.addEventListener('click', event => {
      const chip = event.target.closest('[data-aux-type]');
      if (!chip || busy) return;
      try {
        const date = document.querySelector('[name=from]').value;
        openPlan(null, false, auxiliaryDefaults(chip.dataset.auxType, date, '08:00'));
      } catch (ex) { error(ex); }
    });
    palette.addEventListener('dragstart', event => {
      const chip = event.target.closest('[data-aux-type]');
      if (!chip || busy) return event.preventDefault();
      try { auxiliaryDuration(); } catch (ex) { error(ex); event.preventDefault(); return; }
      event.dataTransfer.effectAllowed = 'copy';
      event.dataTransfer.setData('application/x-production-aux', chip.dataset.auxType);
      event.dataTransfer.setData('text/plain', chip.dataset.auxType);
    });
    const clearAuxHover = () => document.querySelectorAll('.aux-drop-target').forEach(t => t.classList.remove('aux-drop-target'));
    $('gantt').addEventListener('dragover', event => {
      const track = event.target.closest('[data-drop-machine]');
      if (!track || !Array.from(event.dataTransfer.types).includes('application/x-production-aux')) return;
      event.preventDefault(); event.dataTransfer.dropEffect = 'copy';
      clearAuxHover(); track.classList.add('aux-drop-target');
    });
    $('gantt').addEventListener('dragleave', event => {
      if (!event.relatedTarget || !$('gantt').contains(event.relatedTarget)) clearAuxHover();
    });
    document.addEventListener('dragend', clearAuxHover);
    $('gantt').addEventListener('drop', event => {
      const track = event.target.closest('[data-drop-machine]');
      const type = event.dataTransfer.getData('application/x-production-aux');
      clearAuxHover();
      if (!track || !catalog.workTypes.includes(type) || type === '生産' || !catalog.edit || busy) return;
      event.preventDefault();
      try {
        const x = Math.max(0, Math.min(track.clientWidth - 1, event.clientX - track.getBoundingClientRect().left));
        const step = Number($('scale').value);
        const hour = Math.floor(x * Number(track.dataset.dropHoursPerPixel) / step) * step;
        const date = new Date(Date.parse(track.dataset.dropFirst + 'T08:30:00Z') + hour * 3600000);
        const startTime = step === 24 ? '08:00' : date.toISOString().slice(11, 16);
        openPlan(null, false, auxiliaryDefaults(type, date.toISOString().slice(0, 10), startTime,
          track.dataset.dropMachine, track.dataset.dropOrder));
      } catch (ex) { error(ex); }
    });
  }
  // 上下移動は専用つまみで開始し、ﾀﾌﾞﾚｯﾄでもﾍﾟｰｼﾞｽｸﾛｰﾙと混同させない。
  window.planningCanReorder = () => Boolean(catalog?.edit) && ($('gantt-sort')?.value || 'display_order') === 'display_order'
    && !$('gantt-sort-second')?.value && $('gantt-sort-direction')?.value !== 'desc';
  let reorderDrag = null;
  const clearDrop = () => document.querySelectorAll('.drop-before,.drop-after').forEach(e => e.classList.remove('drop-before', 'drop-after'));
  async function reorder(moving, target, position, groupMove = false) {
    const from = board.plans.find(p => String(p.id) === String(moving)), to = board.plans.find(p => String(p.id) === String(target));
    if (!from || !to || from.id === to.id || busy) return;
    busy = true;
    try {
      // 同一設備の上下移動では、表示順と休日を考慮した日時を一つの差分案にまとめる。
      // ｸﾞﾙｰﾌﾟ所属の個別移動は表示順だけに限定し、他ｸﾞﾙｰﾌﾟの日時を変えない。
      showChanges(await call('reorder', { moving, target, movingVersion: from.version, targetVersion: to.version,
        position, groupMove: String(groupMove),
        adjustSchedule: String(!groupMove && !from.group_id && $('reorder-adjust-schedule')?.checked) }));
    } catch (ex) { error(ex); } finally { busy = false; }
  }
  // Excel形式の上下ﾎﾞﾀﾝもｶﾞﾝﾄと同じ差分確認・保存処理を使用する。
  window.planningExternalReorder = reorder;
  // Excel一覧のセル編集は専用APIで1項目だけ保存し、右側の計画編集ﾊﾟﾈﾙを開かない。
  window.planningExternalInlineSave = async (planId, field, value, side = '') => {
    const plan=board.plans.find(item=>String(item.id)===String(planId));
    if(!plan)throw Error('計画が更新されています。再読込してください。');
    await call('inlineSave',{id:plan.id,version:plan.version,field,value,side});
    await reload(true);
  };
  $('gantt').addEventListener('pointerdown', event => {
    const handle = event.target.closest('[data-reorder-id]');
    if (!handle || !catalog?.edit || event.button !== 0 || busy) return;
    event.preventDefault(); handle.setPointerCapture(event.pointerId);
    reorderDrag = { id: handle.dataset.reorderId, group: handle.dataset.reorderGroup || '',
      memberGroup: handle.closest('.gantt-row')?.dataset.groupId || '',
      pointer: event.pointerId, handle };
  });
  window.addEventListener('pointermove', event => {
    if (!reorderDrag || event.pointerId !== reorderDrag.pointer) return;
    clearDrop();
    const row = document.elementFromPoint(event.clientX, event.clientY)?.closest(
      reorderDrag.group ? '.gantt-group-row[data-row-id]' : '.gantt-row[data-row-id]');
    reorderDrag.target = null;
    if (!row || row.dataset.rowId === reorderDrag.id ||
        (reorderDrag.group && row.dataset.groupId === reorderDrag.group) ||
        (!reorderDrag.group && (row.dataset.groupId || '') !== reorderDrag.memberGroup)) return;
    reorderDrag.target = row.dataset.rowId;
    reorderDrag.position = event.clientY < row.getBoundingClientRect().top + row.offsetHeight / 2 ? 'before' : 'after';
    row.classList.add('drop-' + reorderDrag.position);
  });
  window.addEventListener('pointerup', event => {
    if (!reorderDrag || event.pointerId !== reorderDrag.pointer) return;
    const d = reorderDrag; reorderDrag = null; clearDrop();
    suppressClick = true; setTimeout(() => suppressClick = false, 300);
    if (d.target) reorder(d.id, d.target, d.position, Boolean(d.group));
  });
  window.addEventListener('pointercancel', () => { reorderDrag = null; clearDrop(); });
  $('gantt').addEventListener('keydown', event => {
    const handle = event.target.closest('[data-reorder-id]');
    if (!handle || !event.altKey || !['ArrowUp', 'ArrowDown'].includes(event.key)) return;
    event.preventDefault();
    const groupMove = Boolean(handle.dataset.reorderGroup);
    const memberGroup = handle.closest('.gantt-row')?.dataset.groupId || '';
    const rows = [...$('gantt').querySelectorAll(groupMove
      ? '.gantt-group-row[data-row-id]' : '.gantt-row[data-row-id]')]
      .filter(row => groupMove || (row.dataset.groupId || '') === memberGroup);
    const index = rows.findIndex(r => r.dataset.rowId === handle.dataset.reorderId);
    // 同一設備L/Rの表示2行は同じ計画ID。内部の相手行を飛ばして次の計画を探す。
    const step = event.key === 'ArrowUp' ? -1 : 1;
    let targetIndex = index + step;
    while (rows[targetIndex]?.dataset.rowId === handle.dataset.reorderId) targetIndex += step;
    const target = rows[targetIndex];
    if (target) reorder(handle.dataset.reorderId, target.dataset.rowId,
      event.key === 'ArrowUp' ? 'before' : 'after', groupMove);
  });
  // ==================================================
  // ③ ﾊﾞｰのﾄﾞﾗｯｸﾞ：空き枠へ移動・右端を長押しで伸縮
  // ・幅のﾌﾟﾚﾋﾞｭｰは保存前に元へ戻す
  // ・ﾀｯﾁは右端つまみのみ対応し、縦ｽｸﾛｰﾙとの誤操作を防ぐ
  // ・同じ設備の空き枠と隣接終了時刻にｽﾅｯﾌﾟする
  // ==================================================
  $('gantt').addEventListener('pointerdown', event => {
    const bar = event.target.closest('[data-plan-id]');
    if (!bar || !catalog?.edit || event.button !== 0 || busy) return;
    const resize = Boolean(event.target.closest('[data-resize-handle]'));
    if (event.pointerType === 'touch' && !resize) return;
    const p = board.plans.find(p => String(p.id) === String(bar.dataset.planId));
    if (!p) return;
    const begin = slots.getStart(p), finish = slots.getEnd(p);
    // 設備別L/Rは相手側のﾊﾞｰも同時に動かし、保存前から組合せ移動を見えるようにする。
    const side = board.lrLabels?.[p.id];
    const sameMachinePair = side?.kind === 'plan' && side.mode === 'SAME_MACHINE';
    const separatePair = side?.kind === 'plan' && side.mode === 'SEPARATE_MACHINE';
    const paired = sameMachinePair || separatePair;
    const partner = separatePair
      ? board.plans.find(other => String(other.id) !== String(p.id) && board.lrLabels?.[other.id]?.setId === side.setId)
      : null;
    const partnerBar = sameMachinePair
      ? [...$('gantt').querySelectorAll('[data-plan-id]')]
        .find(node => node !== bar && String(node.dataset.planId) === String(p.id) && node.dataset.lrSide !== bar.dataset.lrSide)
      : partner ? [...$('gantt').querySelectorAll('[data-plan-id]')]
        .find(node => String(node.dataset.planId) === String(partner.id)) : null;
    drag = {      
id: String(p.id), pointer: event.pointerId, x: event.clientX, y: event.clientY,
      unit: Number(bar.dataset.hoursPerPixel), bar, resize, start: begin, finish,
      oldWidth: bar.style.width, oldTitle: bar.title, targetHours: null,
      partnerBar, paired, clone: !paired && (event.ctrlKey || event.metaKey)
};
    if (resize) {
      event.preventDefault();
      const handle = event.target.closest('[data-resize-handle]');
      if (handle?.setPointerCapture) handle.setPointerCapture(event.pointerId);
    }
  });
  window.addEventListener('pointermove', event => {
    if (!drag || (event.pointerId !== undefined && event.pointerId !== drag.pointer)) return;
    const dx = event.clientX - drag.x;
    if (drag.resize) {
      if (!Number.isFinite(drag.start) || !Number.isFinite(drag.finish) || !Number.isFinite(drag.unit)) return;
      const plan = board.plans.find(p => String(p.id) === drag.id);
      const oldHours = Math.max(1, Number(plan.manual_hours || plan.calculated_hours ||
        Math.round((drag.finish - drag.start) / slots.HOUR)));
      const candidate = Math.max(1, oldHours + Math.round(dx * drag.unit));
      const limit = slots.nextEdge(board.plans, plan.machine_code, drag.start, plan.id);
      const maxByNext = Number.isFinite(limit) ? Math.floor((limit - drag.start) / slots.HOUR) : Infinity;
      const maxByType = (plan.work_type && plan.work_type !== '生産') ? 168 : 8760;
      drag.targetHours = Math.max(0, Math.min(maxByType, maxByNext, candidate));
      const good = drag.targetHours >= 1;
      drag.bar.classList.toggle('gantt-blocked', !good);
      if (good) {
        const px = Math.max(16, parseFloat(drag.oldWidth) + (drag.targetHours - oldHours) / drag.unit);
        drag.bar.style.width = px + 'px';
        drag.bar.title = drag.targetHours + '時間 / ' + new Date(drag.start + drag.targetHours * slots.HOUR).toISOString().slice(0, 16).replace('T', ' ');
      }
      drag.bar.classList.add('gantt-dragging');
    } else if (Math.abs(dx) >= 8) {
      drag.bar.style.transform = 'translateX(' + dx + 'px)';
      drag.bar.classList.add('gantt-dragging');
      if (drag.partnerBar) {
        drag.partnerBar.style.transform = 'translateX(' + dx + 'px)';
        drag.partnerBar.classList.add('gantt-dragging');
      }
    }
  });
  window.addEventListener('pointerup', async event => {
    if (!drag || (event.pointerId !== undefined && event.pointerId !== drag.pointer)) return;
    const d = drag; drag = null;
    d.bar.style.transform = '';
    d.bar.style.width = d.oldWidth;
    d.bar.title = d.oldTitle;
    d.bar.classList.remove('gantt-dragging', 'gantt-blocked');
    if (d.partnerBar) {
      d.partnerBar.style.transform = '';
      d.partnerBar.classList.remove('gantt-dragging');
    }
    const dx = event.clientX - d.x, dy = event.clientY - d.y;
    if (Math.abs(dx) < (d.resize ? 2 : 8) && Math.abs(dy) < 18) return;
    suppressClick = true;
    setTimeout(() => suppressClick = false, 300);
    const p = board.plans.find(p => String(p.id) === d.id);
    if (!p) return;
    try {
      let operation, argument;
      if (d.resize) {
        if (!Number.isFinite(d.start) || !Number.isFinite(d.finish))
          throw Error('時間変更には開始・終了日時が必要です。');
        if (!d.targetHours || d.targetHours < 1)
          throw Error('次の計画まで1時間以上の空きがありません。終了時刻は変更できません。');
        const before = Number(p.manual_hours || p.calculated_hours || Math.round((d.finish - d.start) / slots.HOUR));
        if (d.targetHours === before) return;
        operation = 'duration'; argument = String(d.targetHours);
      } else {
        const hit = document.elementFromPoint(event.clientX, event.clientY)?.closest('[data-drop-machine]');
        const machine = hit?.dataset.dropMachine || p.machine_code;
        if (!Number.isFinite(d.start) || !Number.isFinite(d.finish))
          throw Error('日程移動には開始・終了日時が必要です。');
        const requested = d.start + Math.round(dx * d.unit) * slots.HOUR;
        const duration = Number(p.manual_hours || p.calculated_hours || ((d.finish - d.start) / slots.HOUR));
        // ｸﾗｲｱﾝﾄは希望日時を送るだけ。休日・夜勤・設備の空きはJava側が統一判定する。
        const wish = slots.isoParts(requested);
        // 同一設備の通常移動は空き枠へｽﾅｯﾌﾟせず、連続した後続計画も動かす。
        // Ctrl/Command複製と別設備への移動は従来の空き枠優先を維持する。
        if ($('gantt-auto-follow')?.checked && machine === p.machine_code &&
            ((!d.clone && !(event.ctrlKey || event.metaKey)) || d.paired)) {
          if (requested === d.start) return;
          showChanges(await call('relocateLinked', {
            id: String(p.id), version: String(p.version), startAt: wish.date + 'T' + wish.time,
            preserveGap: String($('gantt-preserve-gap')?.checked !== false)
          }));
          return;
        }
        // 吸着OFF時は希望日時をそのまま差分案へ渡す。重複は保存前確認で警告する。
        const suggested = $('gantt-auto-snap')?.checked
          ? await query('calendarSnap', {
              machine, desired:wish.date+'T'+wish.time, hours:String(duration),exclude:p.id,
              mode:p.holiday_operation||'STOP'
            })
          : {start:wish.date+'T'+wish.time, end:slots.isoParts(requested + duration*slots.HOUR).date+'T'+
              slots.isoParts(requested + duration*slots.HOUR).time};
        const next = Date.parse(suggested.start+'Z');
        const shift = Math.round((next - d.start) / slots.HOUR);
        if (!Number.isFinite(next)) throw Error('空き枠を見つけられませんでした。');
        if (machine === p.machine_code && next === d.start && !(d.clone || (event.ctrlKey || event.metaKey) && !d.paired)) return;
        // Ctrl（MacはCommand）+ﾄﾞﾗｯｸﾞは元計画を動かさず、新規複製の入力画面を開く。
        // 空き枠の計算は従来のnextFreeを使用し、保存は既存の差分確認を通す。
        if (d.clone || (event.ctrlKey || event.metaKey) && !d.paired) {
          const startParts = slots.isoParts(next);
          const endParts = slots.isoParts(Date.parse(suggested.end+'Z'));
          await openPlan(p.id, true, {
            machine_code: machine, start_date: startParts.date, start_time: startParts.time,
            manual_end_date: endParts.date, manual_end_time: endParts.time
          });
          return;
        }
        operation = 'relocate'; argument = JSON.stringify({ machine, hours: String(shift), startAt:suggested.start,
          requestedAt:wish.date+'T'+wish.time });
        if ($('gantt-auto-snap')?.checked && next !== requested) {
          const when = slots.isoParts(next);
          message(machine + '：重複を避けて ' + when.date + ' ' + when.time + ' に配置します。');
        }
      }
      showChanges(await call('batch', {
        selection: JSON.stringify([{ id: String(p.id), version: String(p.version) }]), operation, argument
      }));
    } catch (ex) { error(ex); }
  });
  $('gantt').addEventListener('keydown', event => {
    const handle = event.target.closest('[data-resize-handle]');
    if (!handle || !['ArrowLeft', 'ArrowRight'].includes(event.key) || !catalog?.edit || busy) return;
    event.preventDefault();
    const bar = handle.closest('[data-plan-id]');
    const plan = board.plans.find(p => String(p.id) === String(bar?.dataset.planId));
    if (!plan) return;
    const from = slots.getStart(plan), to = slots.getEnd(plan);
    if (!Number.isFinite(from) || !Number.isFinite(to)) return;
    const currentHours = Number(plan.manual_hours || plan.calculated_hours || Math.round((to - from) / slots.HOUR));
    const target = currentHours + (event.key === 'ArrowLeft' ? -1 : 1) * (event.shiftKey ? 8 : 1);
    const limit = slots.nextEdge(board.plans, plan.machine_code, from, plan.id);
    if (target < 1 || (Number.isFinite(limit) && from + target * slots.HOUR > limit)) {
      message('空き時間を超えて延長することはできません。', 'error'); return;
    }
    call('batch', {      
selection: JSON.stringify([{ id: String(plan.id), version: String(plan.version) }]),
      operation: 'duration', argument: String(target)    
}).then(showChanges).catch(error);
  });
  $('gantt').addEventListener('dragstart', event => {
    if (event.target.closest('[data-plan-id]')) event.preventDefault();
  });
  window.addEventListener('pointercancel', () => {
    if (drag) { drag.bar.style.transform = ''; drag.bar.style.width = drag.oldWidth; drag.bar.title = drag.oldTitle; drag.bar.classList.remove('gantt-dragging', 'gantt-blocked'); }
    drag = null;
  });
  // ==================================================
  // ⑤ ｶﾞﾝﾄ行の手配番号ｸｲｯｸ入力
  // ・入力欄の変更だけでは保存しない。Enter/✓で従来の差分確認を開く
  // ・保存は既存のﾌﾟﾚﾋﾞｭｰ→確定処理に統一する
  // ==================================================
  // 手配番号のみで日報照合する。入力途中では保存せず、従来の差分確認を経由する。
  async function confirmInlineOrder(input) {
    if (!catalog?.edit || busy || !input) return;
    const id = String(input.dataset.orderInput || '');
    const plan = board.plans.find(p => String(p.id) === id);
    if (!plan || plan.work_type !== '生産') return;
    const order = String(input.value || '').trim();
    const side = input.dataset.orderSide || '';
    const lrLabel = side ? board.lrLabels?.[id] : null;
    const savedOrder = side ? String(lrLabel?.[side + 'OrderNo'] || '') : String(plan.order_no || '');
    if (order === savedOrder) return;
    if (order.length > 100) { error(Error('手配No.は100文字以内で入力してください。')); return; }
    const opened = await openPlan(id, false, !side ? { order_no: order } : {});
    if (!opened) { input.value = savedOrder; return; }
    // L/R編集は側別情報を読み込んでから入力し、既存の差分確認と一括確定を使う。
    if (plan.lr_set_id) {
      await window.planningLrReady;
      const primarySide = $('editor-lr-side').value;
      const target = side && side !== primarySide ? $('editor-lr-order') : form.elements.namedItem('order_no');
      if (!target || $('editor-lr-mode').value === 'SINGLE') {
        error(Error('L/R側情報を読み込めません。画面を再読込してください。'));
        input.value = savedOrder;
        return;
      }
      target.value = order;
    }
    setDirty();
    $('calculate-on-save').checked = false;
    form.requestSubmit();
  }
  $('gantt').addEventListener('keydown', event => {
    const input = event.target.closest('[data-order-input]');
    if (input && event.key === 'Enter') {
      event.preventDefault(); event.stopPropagation(); confirmInlineOrder(input);
    } else if (input && event.key === 'Escape') {
      event.preventDefault();
      const id = String(input.dataset.orderInput);
      const side = input.dataset.orderSide;
      input.value = side ? board.lrLabels?.[id]?.[side + 'OrderNo'] || '' : board.plans.find(p => String(p.id) === id)?.order_no || '';
      input.blur();
    }
  });
  $('gantt').addEventListener('click', event => {
    const save = event.target.closest('[data-order-save]');
    if (save) {
      event.preventDefault(); event.stopPropagation();
      confirmInlineOrder(save.parentElement?.querySelector('[data-order-input]'));
      return;
    }
    if (event.target.closest('[data-order-input]')) return;
    if (event.target.closest('[data-resize-handle]')) { event.preventDefault(); event.stopPropagation(); return; }
    const a = event.target.closest('a');
    if (!a) return;
    const url = new URL(a.href),
      id = url.searchParams.get('edit') || url.searchParams.get('detail');
    if (id) {
      event.preventDefault();
      if (!suppressClick) openPlan(id);
    }
  }, true);
  // 設備の空き領域をﾀﾞﾌﾞﾙｸﾘｯｸすると、その設備と開始日時で新規登録する。
  $('gantt').addEventListener('dblclick', event => {
    if (!catalog?.edit || busy || event.target.closest('[data-plan-id], [data-order-input], button, a')) return;
    const track = event.target.closest('[data-drop-machine]');
    if (!track) return;
    const scale = Number($('scale').value), pixelsPerHour = Number(track.dataset.dropHoursPerPixel);
    const x = Math.max(0, Math.min(track.clientWidth - 1, event.clientX - track.getBoundingClientRect().left));
    const step = scale === 24 ? 24 : scale;
    const hour = Math.floor(x * pixelsPerHour / step) * step;
    const base = Date.parse(track.dataset.dropFirst + 'T08:30:00Z') + hour * slots.HOUR;
    if (!Number.isFinite(base)) return;
    const desired = scale === 24 ? base + 8 * slots.HOUR : base;
    const start = slots.nextFree(board.plans, track.dataset.dropMachine, desired, 1);
    if (!Number.isFinite(start)) { message('この設備の空き時間を見つけられません。', 'error'); return; }
    const parts = slots.isoParts(start);
    openPlan(null, false, {
      machine_code: track.dataset.dropMachine, start_date: parts.date, start_time: parts.time,
      display_order: track.dataset.dropOrder || '', status: '未着手'
    });
  });

  // 手配番号・品名・計画IDの検索結果を、表示中のｶﾞﾝﾄ位置へ移動する。
  // 他の絞り込みで隠れないよう、ｼﾞｬﾝﾌﾟする際は表示ﾌｨﾙﾀｰを解除する。
  function searchAndJump() {
    const raw = $('gantt-search-jump').value.trim();
    if (!raw) { message('手配No.・品番・計画IDを入力してください。', 'error'); return; }
    const plans = board.plans;
    const exact = plans.filter(p => p.order_no === raw || String(p.id) === raw);
    const partial = plans.filter(p => [p.display_name, p.order_no].some(value => String(value || '').toLowerCase().includes(raw.toLowerCase())));
    const hit = (exact.length ? exact : partial)[0];
    if (!hit) { message('一致する計画がありません。', 'error'); return; }
    $('board-filter').querySelector('[name=q]').value = '';
    $('board-filter').querySelector('[name=status]').value = '';
    $('board-machine').value = '';
    $('gantt-worktype').value = '';
    $('gantt-warnings-only').checked = false;
    renderBoard();
    window.planningPendingFocus = String(hit.id);
    const date = hit.start_date || document.querySelector('[name=from]').value;
    window.planningGantt?.jump(date);
    refreshGantt();
    message((exact.length || partial.length) + '件見つかりました。計画 #' + hit.id + ' へ移動します。');
  }
  $('gantt-search-go')?.addEventListener('click', searchAndJump);
  $('gantt-search-jump')?.addEventListener('keydown', event => {
    if (event.key === 'Enter') { event.preventDefault(); searchAndJump(); }
  });
  window.addEventListener('planning-gantt-drawn', () => {
    if (!window.planningPendingFocus) return;
    const row = [...$('gantt').querySelectorAll('[data-row-id]')]
      .find(node => node.dataset.rowId === window.planningPendingFocus);
    if (!row) return;
    window.planningPendingFocus = null;
    row.classList.add('gantt-jump-focus');
    row.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'smooth' });
    setTimeout(() => row.classList.remove('gantt-jump-focus'), 4000);
  });

  // 表示条件は利用者別に自動保存。登録・変更ﾃﾞｰﾀそのものには影響しない。
  const prefFields = ['gantt-days', 'scale', 'gantt-precise', 'gantt-auto-zoom',
    'gantt-auto-follow', 'gantt-preserve-gap', 'gantt-auto-snap',
    'gantt-sort', 'gantt-sort-direction', 'gantt-sort-second', 'gantt-sort-second-direction',
    'gantt-group-mode', 'gantt-worktype', 'gantt-warnings-only', 'board-machine',
    'board-match','board-search-scope','board-search-from','board-search-to'];
  function savePreferences() {
    const state = {};
    for (const name of prefFields) {
      const el = $(name);
      if (el) state[name] = el.type === 'checkbox' ? el.checked : el.value;
    }
    writeLocal(prefKey, state);
  }
  for (const id of prefFields) $(id)?.addEventListener('change', savePreferences);
  $('gantt-pref-reset')?.addEventListener('click', () => {
    if (!confirm('表示条件・倍率を標準設定に戻しますか？')) return;
    try {
      localStorage.removeItem(prefKey);
      localStorage.removeItem('planning-collapse:' + document.body.dataset.factory + ':' + root.dataset.user);
      sessionStorage.removeItem('planning-gantt-precise-' + ctx);
      sessionStorage.removeItem('planning-scale-' + ctx);
    } catch (e) { /* 保存が禁止されているﾌﾞﾗｳｻﾞでも再読込は続ける。 */ }
    location.reload();
  });
  $('gantt-auto-zoom')?.addEventListener('change', () => window.dispatchEvent(new Event('planning-view')));
  $('scale')?.addEventListener('change', () => {
    if ($('gantt-auto-zoom')?.checked) {
      $('gantt-auto-zoom').checked = false;
      savePreferences();
      window.dispatchEvent(new Event('planning-view'));
    }
  });
  window.addEventListener('beforeunload', event => {
    if (dirty) {
      event.preventDefault();
      event.returnValue = '';
    }
  });
  // Ctrl/Cmd+Sはﾌﾞﾗｳｻﾞ保存の代わりに内容確認へ進む。入力中以外のNｷｰで新規登録。
  document.addEventListener('keydown', event => {
    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's' && editor.open && !preview.open && !document.getElementById('help-dialog')?.open) {
      event.preventDefault();
      if (catalog.edit) form.requestSubmit();
    }
    if (event.key.toLowerCase() === 'n' && !event.ctrlKey && !event.metaKey && !event.altKey && !document.querySelector('dialog[open]') && !/INPUT|SELECT|TEXTAREA/.test(event.target.tagName) && catalog?.edit) {
      event.preventDefault();
      openPlan();
    }
  });
  (async () => {
    try {
      catalog = await call('catalog');
      buildFields();
      window.planningMachineRanks=catalog.viewSettings?.machineRanks||{};
      renderMachineOrder();
      // 既存date入力を維持しつつ、納期の定型入力と年月日の確認を隣に設ける。
      for (const input of [field('due_date'), $('editor-lr-due')]) if (input) {
        const tools=element('span',undefined,'due-shortcuts');
        for(const [caption,kind] of [['本日','today'],['今月末','month-end'],['解除','clear']]) {
          const button=element('button',caption);button.type='button';
          button.addEventListener('click',()=>{
            if(input.disabled||input.readOnly)return;
            const today=new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Tokyo'}).format(new Date());
            if(kind==='clear')input.value='';
            else if(kind==='today')input.value=today;
            else {const [year,month]=today.split('-').map(Number);input.value=[year,String(month).padStart(2,'0'),String(new Date(year,month,0).getDate()).padStart(2,'0')].join('-');}
            input.dispatchEvent(new Event('input',{bubbles:true}));input.dispatchEvent(new Event('change',{bubbles:true}));
          });tools.append(button);
        }
        // date入力自身に年月日が表示されるため、同じ納期を直下に重複表示しない。
        input.parentElement.append(tools);
      }
      const stored = readLocal(prefKey, {});
      const defaults=catalog.viewSettings?.sortDefaults||{};
      for(const [name,value] of [['gantt-sort',defaults.primary],['gantt-sort-direction',defaults.direction],
        ['gantt-sort-second',defaults.second],['gantt-sort-second-direction',defaults.secondDirection]])
        if(value&&!Object.prototype.hasOwnProperty.call(stored,name))stored[name]=value;
      // 旧画面で設備別表示が自動保存されていても、初回だけｸﾞﾙｰﾌﾟ見出しを表示する。
      // 以後は利用者が選び直した表示方式をそのまま保持する。
      try {
        const migrationKey = 'planning-group-view-v1:' + document.body.dataset.factory + ':' + root.dataset.user;
        if (!localStorage.getItem(migrationKey)) {
          localStorage.setItem(migrationKey, 'done');
          if (stored['gantt-group-mode'] === 'machine') {
            stored['gantt-group-mode'] = 'group';
            writeLocal(prefKey, stored);
          }
        }
      } catch (e) { /* ﾌﾞﾗｳｻﾞ保存不可でもJSPの初期表示でｸﾞﾙｰﾌﾟを見せる。 */ }
      for (const name of prefFields) {
        const element = $(name);
        if (!element || !Object.prototype.hasOwnProperty.call(stored, name)) continue;
        if (element.type === 'checkbox') element.checked = stored[name] === true;
        else if (element.tagName === 'SELECT' && [...element.options].some(opt => opt.value === String(stored[name]))) element.value = String(stored[name]);
        else if (element.type === 'date') element.value = String(stored[name]);
      }
      $('board-search-from').disabled = $('board-search-scope').value !== 'custom';
      $('board-search-to').disabled = $('board-search-scope').value !== 'custom';
      await reload();
      // 要対応一覧のｼﾞｬﾝﾌﾟ。計画をｶﾞﾝﾄ上に表示してからﾊｲﾗｲﾄする。
      const focusId = new URLSearchParams(location.search).get('focus');
      if (focusId && /^\d{1,16}$/.test(focusId)) {
        const plan = board.plans.find(p => String(p.id) === focusId);
        if (plan) {
          $('board-filter').querySelector('[name=q]').value = '';
          $('board-filter').querySelector('[name=status]').value = '';
          $('board-machine').value = '';
          $('gantt-worktype').value = '';
          $('gantt-warnings-only').checked = false;
          renderBoard();
          const date = plan.start_date;
          const range = window.PlanningGanttWindow?.limits(
            window.PlanningGanttWindow.today(), Number($('gantt-days').value || 30));
          if (!date || (range && (date < range.earliest || date > range.latest))) {
            // ｶﾞﾝﾄの閲覧範囲外にある古い計画も、詳細画面で必ず確認できるようにする。
            message('対象の計画は表示期間外です。詳細を開きます。');
            openPlan(plan.id);
          } else {
            window.planningPendingFocus = focusId;
            window.planningGantt?.jump(date);
            refreshGantt();
          }
        } else message('対象の計画は見つかりません。', 'error');
      }
      // 段取り改善・別案の反映は通常の差分ﾌﾟﾚﾋﾞｭｰと同じ保存経路へ渡す。
      const query = new URLSearchParams(location.search);
      if (query.has('scenarioPreview') || query.has('sequencePreview')) {
        const kind = query.has('scenarioPreview') ? 'scenarioPreview' : 'sequencePreview';
        const arg = query.get(kind);
        history.replaceState({}, '', ctx + '/Plans');
        if (!catalog.edit) message('計画の編集権限がありません。', 'error');
        else try {
          showChanges(await call(kind, kind === 'scenarioPreview' ? { id:arg } : { machine:arg }));
          message('変更前後と警告を確認し、必要な場合だけ確定してください。');
        } catch(ex) { error(ex); }
      }
      // 代替設備は確認済み設備の候補から選ぶが、URLを開いただけではDBへ保存しない。
      // 未確認の候補は従来の保存前検証で拒否し、必要に応じて編集画面に戻せる。
      const alternative = new URLSearchParams(location.search);
      const alternativePlan = alternative.get('alternativePlan');
      if (alternativePlan && /^\d{1,16}$/.test(alternativePlan)) {
        history.replaceState({}, '', ctx + '/Plans');
        if (!catalog.edit) message('計画の編集権限がありません。', 'error');
        else try {
          const source = board.plans.find(plan => String(plan.id) === alternativePlan);
          const machine = alternative.get('altMachine') || '';
          const start = alternative.get('altStart') || '';
          const end = alternative.get('altEnd') || '';
          const cycle = alternative.get('altCycle') || '';
          const cavities = alternative.get('altCavities') || '';
          const minutes = Number(alternative.get('altMinutes'));
          if (!source || !catalog.machines.some(v => v.code === machine) ||
              !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?$/.test(start) ||
              !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?$/.test(end) ||
              !Number.isFinite(minutes) || minutes <= 0 || minutes > 44640)
            throw Error('設備の変更候補が無効です。詳細設定の「代替設備の提案」から候補を選び直してください。');
          // URLの値をそのまま適合済みの候補として信用しない。最新の読取APIで候補を再照合する。
          const verify = await fetch(ctx + '/DecisionCenter?action=alternatives&plan=' + encodeURIComponent(alternativePlan),
            { credentials:'same-origin', headers:{Accept:'application/json'} });
          const options = await verify.json();
          if (!verify.ok || verify.redirected) throw Error(options.error || '代替設備候補を確認できません。');
          if (!options.some(v => v.machine === machine && v.start === start && v.end === end &&
              Number(v.processMinutes) === minutes && String(v.cycleSeconds) === cycle && String(v.cavities) === cavities))
            throw Error('この代替設備候補は更新されました。詳細設定の「代替設備の提案」で候補を再検索してください。');
          const opened = await openPlan(alternativePlan, false, {
            machine_code:machine, start_date:start.slice(0,10), start_time:start.slice(11,16),
            manual_end_date:end.slice(0,10),manual_end_time:end.slice(11,16),
            manual_hours:(minutes / 60).toFixed(4),cycle_seconds:cycle,cavities
          });
          if (opened) {
            setDirty();
            message('代替設備 '+machine+' の候補を読み込みました。変更前後を確認し、必要な場合だけ確定してください。');
            // 入力値を見てから判断できるよう編集画面を開き、保存確定は行わない。
          }
        } catch (ex) {error(ex);}
      }
      // ﾀﾞｯｼｭﾎﾞｰﾄﾞからの完了候補は、最新実績を再取得してから差分確認を開く。
      // このURLを開いただけでは計画のｽﾃｰﾀｽを更新しない。
      const completeId = new URLSearchParams(location.search).get('completeSuggestion');
      if (completeId && /^\d{1,16}$/.test(completeId)) {
        history.replaceState({}, '', ctx + '/Plans');
        try {
          const response = await fetch(ctx + '/Insights?action=dashboard', { headers: { Accept: 'application/json' } });
          const summary = await response.json();
          if (!response.ok) throw Error(summary.error || '実績を再確認できませんでした。');
          const found = (summary.completionCandidates || []).some(x => String(x.plan_id) === completeId);
          const plan = board.plans.find(p => String(p.id) === completeId);
          if (!found || !plan) throw Error('この計画は現在の完了候補に含まれていません。');
          if (!catalog.edit) throw Error('計画の変更権限がありません。');
          showChanges(await call('batch', {
            selection: JSON.stringify([{ id: String(plan.id), version: String(plan.version) }]),
            operation: 'status', argument: '完了'
          }));
          message('日報の良品数が計画数量に達しています。変更前後を確認してから確定してください。');
        } catch (ex) { error(ex); }
      }
    } catch (ex) {
      error(ex);
    }
  })();
})();
