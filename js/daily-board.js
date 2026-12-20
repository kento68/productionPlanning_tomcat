/* 作業表。計画は参照専用、割当・ﾃﾝﾌﾟﾚｰﾄだけを専用APIへ更新する。 */
(() => {
  'use strict';
  const root = document.getElementById('daily-board');
  if (!root) return;
  const $ = id => document.getElementById(id);
  const base = (document.body.dataset.context || '') + '/DailyBoard';
  const editable = root.dataset.edit === 'true';
  const admin = root.dataset.admin === 'true';
  const kinds = {WORKER:'👤 作業者',SETUP:'🔧 段取り・切替',QUALITY:'✔ 品質・検査',MATERIAL:'▣ 材料・供給',EQUIPMENT:'⚙ 設備・保全',SAFETY:'⚠ 安全確認',NOTICE:'❕ 注意・連絡',HANDOFF:'↗ 引継ぎ'};
  const templateSections = [{key:"SETUP",name:"段取り・切替",icon:"🔧"},{key:"QUALITY",name:"品質・検査",icon:"✔"},{key:"MATERIAL",name:"材料・供給",icon:"▣"},{key:"EQUIPMENT",name:"設備・保全",icon:"⚙"},{key:"SAFETY",name:"安全確認",icon:"⚠"},{key:"NOTICE",name:"注意・連絡",icon:"❕"},{key:"HANDOFF",name:"引継ぎ",icon:"↗"}];
  const templateOpenSections = new Set(['SETUP']);
  let day = root.dataset.date, data = null, selected = null, token = null, saving = false, loading = false, dragging = false;
  // 工程表の「備考を表示」設定と共有する。印刷では常に備考本文を出す。
  const remarksKey='planning-remarks-visible:'+root.dataset.factory+':'+root.dataset.user;
  const showRemarks=()=>{try{return localStorage.getItem(remarksKey)!=='false';}catch(_){return true;}};
  let selectedEntryId = null, tokenDragInProgress = false, cancelActivePointerDrag = null;
  const PLAN_H = 30, BAR_H = 20, BAR_GAP = 2, PLAN_GAP = 2, SLOT_GAP = 4, ROW_TOP = 5, ROW_BOTTOM = 3, MAX_WORKER_LANE = 12, STEP = 30;
  // 設備別24時間ｽｹｼﾞｭｰﾙを優先表示。作業者・指示は必要なときだけ右側に開く。
  const sidebar = $('daily-sidebar');
  const sideToggle = $('daily-side-toggle');
  const sideClose = $('daily-side-close');
  const printButton = document.querySelector('[data-print]');
  // 共通ﾍｯﾀﾞｰの印刷ﾎﾞﾀﾝを作業表でも共用し、二重表示を防ぐ。
  if(printButton)printButton.disabled=true;
  const setSidebarOpen = open => {
    if (!sidebar) return;
    sidebar.hidden = !open;
    root.classList.toggle('daily-sidebar-open', open);
    sideToggle?.setAttribute('aria-expanded', String(open));
    sideToggle?.classList.toggle('is-active',open);
    if (open) sidebar.querySelector('.daily-side-panel')?.setAttribute('open', '');
  };
  sideToggle?.addEventListener('click', () => setSidebarOpen(sidebar.hidden));
  sideClose?.addEventListener('click', () => {setSidebarOpen(false);sideToggle?.focus();});
  // Esc は未確定の作業者選択・移動を取り消す。保存済みの割当は消さない。
  // Delete / Backspace は作業者ﾊﾞｰにﾌｫｰｶｽがあるときだけ確認付きで解除。
  function clearTokenSelection(message='選択を解除しました。') {
    token=null;
    document.querySelectorAll('#daily-board .daily-token.is-chosen').forEach(el=>el.classList.remove('is-chosen'));
    const select=$('daily-worker-select');if(select)select.value='';
    const hint=$('daily-token-status');if(hint){hint.textContent='';hint.hidden=true;}
  }
  function clearWorkerBarSelection() {
    selectedEntryId=null;
    document.querySelectorAll('#daily-board .daily-worker-bar.is-worker-selected').forEach(el=>el.classList.remove('is-worker-selected'));
  }
  document.addEventListener('keydown', e => {
    if(!root.contains(e.target) && e.target!==document.body)return;
    if(e.key==='Escape') {
      if(cancelActivePointerDrag){e.preventDefault();cancelActivePointerDrag();return;}
      if(token){e.preventDefault();clearTokenSelection();return;}
      if(selectedEntryId!=null){e.preventDefault();clearWorkerBarSelection();return;}
      if(sidebar && !sidebar.hidden){e.preventDefault();setSidebarOpen(false);sideToggle?.focus();}
    }
    if((e.key==='Delete'||e.key==='Backspace') && editable &&
      e.target.closest?.('.daily-worker-bar') && !e.target.closest?.('input,textarea,select')) {
      const entryId=e.target.closest('.daily-worker-bar').dataset.entryId;
      const entry=(data?.entries||[]).find(x=>String(x.id)===String(entryId));
      if(entry){e.preventDefault();e.stopPropagation();removeEntry(entry);}
    }
  });
  // 24時間を常に表幅へ収める。作業表の横ｽｸﾛｰﾙは発生させない。
  const matrixScroll = $('daily-matrix-scroll');
  // 日本時間の08:30より前は前日の稼働日に属する。
  const japanClock = () => {
    const values = Object.fromEntries(new Intl.DateTimeFormat('en-US', {
      timeZone:'Asia/Tokyo', year:'numeric', month:'2-digit', day:'2-digit',
      hour:'2-digit', minute:'2-digit', hourCycle:'h23'
    }).formatToParts(new Date()).filter(p => p.type !== 'literal').map(p => [p.type, p.value]));
    const date = `${values.year}-${values.month}-${values.day}`;
    const minutes = Number(values.hour) * 60 + Number(values.minute);
    const operatingDate = minutes < 510
      ? new Date(Date.parse(date + 'T00:00:00Z') - 86400000).toISOString().slice(0,10) : date;
    return {date, minutes, operatingDate};
  };
  const syncDayWidth = () => {
    if (!matrixScroll) return;
    const machineWidth = Number.parseFloat(getComputedStyle(root).getPropertyValue('--machine-width')) || 160;
    const usable = Math.max(24, matrixScroll.clientWidth - machineWidth - 3);
    const hourWidth = usable / 24;
    root.style.setProperty('--hour-width', `${hourWidth}px`);
    root.style.setProperty('--axis-width', `${usable}px`);
    // 狭い画面でも時刻が重ならないよう、目盛り線を残して文字だけ間引く。
    const step = hourWidth >= 46 ? 1 : hourWidth >= 23 ? 2 : 4;
    root.querySelectorAll('.daily-hour-label').forEach((label, index) => {
      label.classList.toggle('is-hour-hidden', index % step !== 0);
    });
  };
  if ('ResizeObserver' in window) new ResizeObserver(syncDayWidth).observe(matrixScroll);
  window.addEventListener('resize',syncDayWidth);
  syncDayWidth();


  const node = (tag, cls, text) => {
    const el = document.createElement(tag);
    if (cls) el.className = cls;
    if (text != null) el.textContent = String(text);
    return el;
  };
  const clean = el => {el.replaceChildren();return el;};
  const parseDay = raw => /^\d{4}-\d{2}-\d{2}$/.test(raw || '') ? raw : day;
  const minute = (value, date) => {
    if (!value) return null;
    // DB日時はそのまま。作業表の横位置だけ当日08:30を0分として計算する。
    const actual=Date.parse(String(value).replace(' ','T')+'Z');
    const base=Date.parse(date+'T08:30:00Z');
    return Number.isFinite(actual)&&Number.isFinite(base)?Math.max(0,Math.min(1440,Math.round((actual-base)/60000))):null;
  };
  const timeLabel = iso => iso ? iso.replace('T',' ').substring(5,16).replace('-', '/') : '未設定';
  const hourText = minutes => {
    const clock=(510+Number(minutes))%1440;
    return `${String(Math.floor(clock/60)).padStart(2,'0')}:${String(clock%60).padStart(2,'0')}`;
  };
  const status = (message, error=false) => {
    const el = $('daily-message');el.textContent = message;
    el.classList.toggle('is-error',error);el.classList.toggle('is-visible',error);
  };
  const alertError = ex => status(ex instanceof Error ? ex.message : String(ex), true);

  async function callAPI(params, post=false) {
    const query = new URLSearchParams(params);
    const response = await fetch(post ? base : base + '?' + query, post ? {
      method:'POST', headers:{'Content-Type':'application/x-www-form-urlencoded;charset=UTF-8',
        'X-CSRF-Token':root.dataset.csrf}, body:query, credentials:'same-origin'
    } : {credentials:'same-origin',cache:'no-store'});
    let body;
    try { body=await response.json(); }
    catch (_) {throw new Error('通信結果が正しくありません。ﾛｸﾞｲﾝ状態とTomcatの接続を確認してください。');}
    if (!response.ok || body.error) throw new Error(body.error || `通信ｴﾗｰ (${response.status})`);
    return body;
  }

  function shiftDate(days) {
    const [y,m,d]=day.split('-').map(Number);
    const utc=new Date(Date.UTC(y,m-1,d+days));
    return utc.toISOString().slice(0,10);
  }
  async function changeDay(next) {
    day=parseDay(next);$('daily-date').value=day;
    // 日付切替中に前日の表を印刷しないよう、取得完了まで印刷を止める。
    if(printButton)printButton.disabled=true;
    try { history.replaceState({},'',base+'?date='+encodeURIComponent(day)); }
    catch (_) { /* URLを書換えできないﾌﾞﾗｳｻﾞでも閲覧は継続する */ }
    selected=null;selectedEntryId=null;clearTokenSelection('割り当てる項目を選択してください。');await load();
  }

  function makeToken(item) {
    const b=node('button','daily-token',(item.category==='WORKER'?'👤 ':kinds[item.category]?.split(' ')[0]+' '||'')+item.label);
    b.type='button';b.draggable=editable;b.dataset.category=item.category;b.dataset.referenceId=item.referenceId||'';
    b.title=editable?'ﾄﾞﾗｯｸﾞして計画へ配置、またはｸﾘｯｸして選択後に計画をﾀｯﾌﾟ':'閲覧専用';
    if (editable) {
      b.addEventListener('click',()=>{
        if(token && token.category===item.category && token.referenceId===(item.referenceId||'') && token.label===item.label) {
          clearTokenSelection();return;
        }
        token={category:item.category,label:item.label,referenceId:item.referenceId||''};
        document.querySelectorAll('.daily-token').forEach(x=>x.classList.toggle('is-chosen',x===b));
        const hint=$('daily-token-status');hint.textContent='「'+item.label+'」を選択中（Escで解除）。割り当てる計画をﾀｯﾌﾟしてください。';hint.hidden=false;
      });
      b.addEventListener('dragstart',e=>{
        token={category:item.category,label:item.label,referenceId:item.referenceId||''};
        e.dataTransfer.effectAllowed='copy';
        e.dataTransfer.setData('application/x-daily-board-token',JSON.stringify(token));
        e.dataTransfer.setData('text/plain',item.label);
        tokenDragInProgress=true;
        // ﾄﾞﾗｯｸﾞ中だけ、次の同時作業用の空き段を一時表示。
        drawMatrix();
      });
      b.addEventListener('dragend',e=>{
        tokenDragInProgress=false;
        if(e.dataTransfer?.dropEffect==='none')clearTokenSelection('ﾄﾞﾗｯｸﾞを取り消しました（Escでも解除できます）。');
        if(!saving)drawMatrix();
      });
    }
    return b;
  }

  function workerDisplayGroup(worker) {
    const declared=String(worker?.group_name||'').trim();
    if(declared && !['\u30b0\u30eb\u30fc\u30d7未設定','ｸﾞﾙｰﾌﾟ未設定','未設定','(未設定)','なし','-'].includes(declared))return declared;
    return String(worker?.department||'').trim() || '所属未設定';
  }

  // 分類を固定順で表示。検索中だけ該当分類を開く。通常の開閉状態は自動更新をまたいで維持する。
  function drawTemplateGroups() {
    const area=clean($('daily-template-palette'));
    const query=($('daily-template-search')?.value || '').trim().toLocaleLowerCase();
    const all=data?.templates||[];
    const grouped=new Map();
    for(const t of all) {
      if(query && !`${t.label} ${kinds[t.category]||t.category}`.toLocaleLowerCase().includes(query)) continue;
      if(!grouped.has(t.category))grouped.set(t.category,[]);
      grouped.get(t.category).push(t);
    }
    const order=templateSections.concat([...grouped.keys()].filter(k=>!templateSections.some(s=>s.key===k))
      .map(k=>({key:k,name:k,icon:'•'})));
    for(const section of order) {
      const items=grouped.get(section.key)||[];
      if(!items.length)continue;
      const group=node('details','daily-template-group');group.dataset.category=section.key;
      group.open=!!query || templateOpenSections.has(section.key);
      const summary=node('summary','daily-template-group-heading');
      summary.append(node('span','daily-template-group-name',`${section.icon} ${section.name}`),
        node('span','daily-template-group-count',`${items.length}件`));
      const buttons=node('div','daily-template-group-grid');
      for(const t of items) {
        const b=makeToken(t);
        b.title=`${section.name} ／ ${t.label}`;
        buttons.append(b);
      }
      group.append(summary,buttons);
      group.addEventListener('toggle',()=>{
        if(query)return;
        if(group.open)templateOpenSections.add(section.key);
        else templateOpenSections.delete(section.key);
      });
      area.append(group);
    }
    if(!area.children.length)area.append(node('small','daily-template-empty',
      query?'該当するﾃﾝﾌﾟﾚｰﾄがありません。':'ﾃﾝﾌﾟﾚｰﾄ未登録です。管理者が登録できます。'));
    if(admin) {
      const manage=clean($('daily-template-manage'));
      for(const section of order){
        const items=all.filter(t=>t.category===section.key);
        if(!items.length)continue;
        const group=node('details','daily-template-manage-group');
        const summary=node('summary',null,`${section.icon} ${section.name}（${items.length}件）`);
        const list=node('div','daily-template-manage-items');
        for(const t of items){
          const row=node('div','daily-manage-row');row.append(node('span',null,t.label));
          const del=node('button',null,'無効化');del.type='button';
          del.addEventListener('click',async()=>{
            if(!confirm(`「${t.label}」をﾃﾝﾌﾟﾚｰﾄ一覧から外しますか？\n過去の割当はそのまま残ります。`))return;
            await write({action:'templateDelete',templateId:t.id});
          });
          row.append(del);list.append(row);
        }
        group.append(summary,list);manage.append(group);
      }
    }
  }

  function drawPalette() {
    const workers=clean($('daily-worker-palette'));
    const groupSelect=$('daily-worker-group-filter');
    const selectedGroup=groupSelect.value;
    const groups=[...new Set((data.workers||[]).map(u=>workerDisplayGroup(u)))].sort((a,b)=>a.localeCompare(b,'ja'));
    groupSelect.replaceChildren(new Option('すべての所属・ｸﾞﾙｰﾌﾟ',''),...groups.map(g=>new Option(g,g)));
    const showGroupFilter=groups.length>1;
    groupSelect.closest('label').hidden=!showGroupFilter;
    groupSelect.value=showGroupFilter && groups.includes(selectedGroup)?selectedGroup:'';
    const term=($('daily-worker-search').value||'').trim().toLocaleLowerCase();
    const matches=(data.workers||[]).filter(u=>(!groupSelect.value || workerDisplayGroup(u)===groupSelect.value)
      && [u.name,u.group_name,u.department].some(v=>String(v||'').toLocaleLowerCase().includes(term)));
    const byId=new Map(matches.map(u=>[String(u.userid),u]));
    const selector=$('daily-worker-select');
    const previous=selector.value;
    selector.replaceChildren(new Option('一覧から作業者を選択',''),...matches.map(u=>new Option(`${u.name}（${workerDisplayGroup(u)}）`,u.userid)));
    selector.value=byId.has(previous)?previous:'';
    const grouped=new Map();
    for (const worker of matches.slice(0,400)) {
      const group=workerDisplayGroup(worker);
      if(!grouped.has(group))grouped.set(group,[]);
      grouped.get(group).push(worker);
    }
    for (const [group,users] of [...grouped].sort((a,b)=>a[0].localeCompare(b[0],'ja'))) {
      const section=node('section','daily-worker-group');
      const heading=node('div','daily-worker-group-heading');
      heading.append(node('strong',null,group),node('span',null,`${users.length}人`));
      const buttons=node('div','daily-worker-group-grid');
      for(const worker of users){
        const token=makeToken({category:'WORKER',label:worker.name,referenceId:worker.userid});
        token.title=`${worker.name} ／ ${group}`;
        buttons.append(token);
      }
      section.append(heading,buttons);workers.append(section);
    }
    if(!matches.length)workers.append(node('small','daily-worker-empty','この工場・検索条件に一致する作業者はいません。ﾏｽﾀの所属設定を確認してください。'));
    drawTemplateGroups();
    if(token){
      document.querySelectorAll('#daily-board .daily-token').forEach(el=>{
        el.classList.toggle('is-chosen',el.dataset.category===token.category &&
          el.dataset.referenceId===token.referenceId && el.textContent.endsWith(token.label));
      });
    }
    if(data.workerWarning)status(data.workerWarning,true);
  }

  // 自動更新時の大量の割当を何度も全件検索しないよう、計画IDで索引化する。
  let entriesByPlan=new Map();
  function assignments(id) {
    return entriesByPlan.get(String(id))||[];
  }
  async function removeEntry(entry) {
    if(!editable || saving || !entry)return false;
    if(!confirm(`「${entry.label}」の割当を削除しますか？\n品番の生産計画は変更しません。`))return false;
    const ok=await write({action:'entryDelete',entryId:entry.id,version:entry.version});
    if(ok){clearWorkerBarSelection();status('割当を削除しました。');}
    return ok;
  }
  function selectWorkerBar(planId,entryId) {
    selected=planId;selectedEntryId=String(entryId);
    document.querySelectorAll('#daily-board .daily-worker-bar').forEach(el=>
      el.classList.toggle('is-worker-selected',el.dataset.entryId===selectedEntryId));
    drawSelection();
  }
  function drawSelection() {
    const p=(data?.plans||[]).find(x=>String(x.id)===String(selected));
    // 同一設備L/Rは2本の表示ﾊﾞｰが同じ計画IDを指すため、選択状態も両側へ揃える。
    document.querySelectorAll('#daily-board .daily-plan').forEach(el=>
      el.classList.toggle('is-selected',!!p&&el.dataset.planId===String(p.id)));
    const details=clean($('daily-selected-plan')), list=clean($('daily-assigned-entries'));
    const autoSplit=$('daily-even-split');
    if(autoSplit){
      const count=p?assignments(p.id).filter(e=>e.category==='WORKER').length:0;
      autoSplit.hidden=!editable||!p||count<2;
      autoSplit.disabled=!p||count<2;
    }
    if(!p){details.textContent='ﾏﾄﾘｯｸｽの計画を選択してください。';return;}
    details.append(node('strong',null,p.display_name||'名称未設定'));
    details.append(node('div',null,'設備：'+(p.machine_code||'未設定')+' ／ '+(p.work_type||'生産')));
    details.append(node('div',null,'予定：'+timeLabel(p.start)+' ～ '+timeLabel(p.end)));
    details.append(node('div',null,'手配No.：'+(p.order_no||'未入力')+' ／ 状態：'+(p.status||'未設定')));
    const lrInfo=data.lrLabels?.[String(p.id)];
    if(lrInfo?.kind==='plan'&&lrInfo.mode==='SAME_MACHINE'&&lrInfo.side==='L/R'){
      details.append(node('div',null,'L側：'+(lrInfo.LName||'名称未取得')+' ／ R側：'+(lrInfo.RName||'名称未取得')));
      details.append(node('div',null,'L/R同一設備：作業者と作業・注意は共通で登録します。'));
    }
    if(editable) details.append(node('div',null,'※作業情報の追加は計画日時を変更しません。'));
    const entries=assignments(p.id);
    const templateTimes=new Map(templateEntries(p,planPeriod(p)).map(e=>[String(e.id),e.placement]));
    if(!entries.length){list.append(node('small',null,'まだ割り当てがありません。'));return;}
    for(const entry of entries) {
      const row=node('div','daily-entry');row.append(node('span',null,`${kinds[entry.category]||'・'}　${entry.label}`));
      if(entry.category!=='WORKER'){const t=templateTimes.get(String(entry.id));row.append(node('small',null,t?`${hourText(t.start)}〜${hourText(t.end)}`:'⚠ 表示範囲に空きなし（登録内容は保持）'));}
      if(editable){
        const del=node('button',null,'削除');del.type='button';del.title='この日の割当だけ削除';
        del.addEventListener('click',async()=>{
          await removeEntry(entry);
        });
        row.append(del);
      }
      list.append(row);
    }
  }

  // 計画の時刻を表示稼働日の08:30〜翌08:30に切り取る（夜勤・日跨ぎも対象）。
  function planPeriod(p) {
    const start=minute(p.start,day),end=minute(p.end,day);
    return {start:start==null?0:start,end:end==null?0:end};
  }
  function workerPlacement(entry, period, fallbackLane) {
    const start=entry.worker_start_minute==null?period.start:Number(entry.worker_start_minute);
    const end=entry.worker_end_minute==null?period.end:Number(entry.worker_end_minute);
    const lane=entry.worker_lane==null?fallbackLane:Number(entry.worker_lane);
    return {start:Math.max(period.start,Math.min(start,period.end)),
      end:Math.max(period.start,Math.min(end,period.end)),
      lane:Math.max(0,Math.min(MAX_WORKER_LANE,Number.isFinite(lane)?lane:0))};
  }
  function workerEntries(p,period) {
    const records=assignments(p.id).filter(e=>e.category==='WORKER');
    // 旧ﾊﾞｰｼﾞｮﾝで登録済みの作業者（専用時間帯がない）も失わず表示する。
    // 明示的な段を先に占有し、空き段へ旧割当を順番に配置する。
    const used=new Set(records.filter(e=>e.worker_lane!=null).map(e=>Number(e.worker_lane)));
    const fallback=new Map();let next=0;
    for(const e of records.filter(e=>e.worker_lane==null)){
      while(used.has(next))next++;
      fallback.set(String(e.id),next);used.add(next);
    }
    return records.map(e=>({...e,placement:workerPlacement(e,period,fallback.get(String(e.id))??0)}))
      .filter(e=>e.placement.end>e.placement.start);
  }
  // 旧ﾃﾝﾌﾟﾚｰﾄの時刻未設定分も、明示的なﾊﾞｰの空きへ順に表示する。
  function freeTemplateRange(items,period,preferred){
    const cursor=Math.max(period.start,Math.min(period.end-1,preferred));
    for(const first of [cursor,period.start]){
      let pos=first;
      while(pos<period.end){
        let next=period.end,blocked=pos;
        for(const e of items){const r=e.placement;
          if(r.start<=pos&&pos<r.end)blocked=Math.max(blocked,r.end);
          else if(r.start>pos)next=Math.min(next,r.start);
        }
        if(blocked>pos){pos=blocked;continue;}
        if(next>pos)return {start:pos,end:Math.min(next,pos+30),lane:0};
        break;
      }
    }
    return null;
  }
  function templateEntries(plan,period){
    const records=assignments(plan.id).filter(e=>e.category!=='WORKER').sort((a,b)=>Number(a.id)-Number(b.id));
    const items=records.filter(e=>e.worker_start_minute!=null).map(e=>({...e,placement:{...workerPlacement(e,period,0),lane:0}})).filter(e=>e.placement.end>e.placement.start);
    for(const entry of records.filter(e=>e.worker_start_minute==null)){
      const placement=freeTemplateRange(items,period,period.start);
      if(placement)items.push({...entry,placement});
    }
    return items;
  }
  function dropMinute(event,target,period){
    const rect=target.getBoundingClientRect();
    return Math.max(period.start,Math.min(period.end-1,period.start+Math.round((event.clientX-rect.left)/Math.max(1,rect.width)*(period.end-period.start)/STEP)*STEP));
  }
  function intersects(a,b){return a.start<b.end && a.end>b.start;}
  // 登録済みの作業者ﾊﾞｰから未割当・同時刻の二重割当を自動検知する（読取のみ）。
  // ﾕｰｻﾞｰﾏｽﾀIDがない同名者は確定衝突とはせず「同名の可能性」として区別する。
  function workerAutomation() {
    const activePlans=(data?.plans||[]).filter(p=>p.work_type==='生産' && planPeriod(p).end>planPeriod(p).start);
    const withWorkers=new Set((data?.entries||[]).filter(e=>e.category==='WORKER').map(e=>String(e.plan_id)));
    const unassigned=activePlans.filter(p=>!withWorkers.has(String(p.id)));
    const grouped=new Map();
    for(const plan of data?.plans||[]) {
      const period=planPeriod(plan);
      if(period.end<=period.start)continue;
      for(const e of workerEntries(plan,period)) {
        const ref=String(e.reference_id||'').trim();
        const label=String(e.label||'').trim().replace(/\s+/g,' ');
        if(!ref && !label)continue;
        const key=ref?'ID:'+ref:'NAME:'+label;
        if(!grouped.has(key))grouped.set(key,[]);
        grouped.get(key).push({id:String(e.id),planId:String(plan.id),name:label,
          confirmed:!!ref,start:e.placement.start,end:e.placement.end});
      }
    }
    const conflicts=[];const conflicted=new Set();
    for(const rows of grouped.values()){
      rows.sort((a,b)=>a.start-b.start||a.end-b.end);
      // 24時間内に既存の別品番が重なれば記録。同時に複数機械を担当することもあり得るため保存は妨げない。
      for(let i=0;i<rows.length;i++) for(let j=i+1;j<rows.length && rows[j].start<rows[i].end;j++) {
        if(rows[i].planId===rows[j].planId)continue;
        conflicts.push({first:rows[i],second:rows[j],confirmed:rows[i].confirmed});
        conflicted.add(rows[i].id);conflicted.add(rows[j].id);
      }
    }
    return {unassigned,conflicts,conflicted};
  }
  function showAutoIssues(issues){
    const pending=$('daily-next-unassigned');
    pending.hidden=!issues.unassigned.length;
    pending.textContent='未割当 '+issues.unassigned.length+'件';
    pending.title='作業者未割当の生産計画を順番に選択';
    const overlap=$('daily-worker-overlaps');
    overlap.hidden=!issues.conflicts.length;
    overlap.textContent='⚠ 作業者重複 '+issues.conflicts.length+'件';
    overlap.title='同じ作業者の時間帯重複（同名のみは要確認）。ｸﾘｯｸで先頭へ';
  }
  function focusPlan(id) {
    selected=id;drawMatrix();
    const bar=[...document.querySelectorAll('#daily-matrix .daily-plan')]
      .find(x=>String(x.dataset.planId)===String(id));
    bar?.scrollIntoView({block:'nearest',inline:'nearest',behavior:'smooth'});
    bar?.focus({preventScroll:true});
    if(editable)setSidebarOpen(true);
  }
  let nextUnassignedIndex=0;
  $('daily-next-unassigned')?.addEventListener('click',()=>{
    const list=workerAutomation().unassigned;
    if(!list.length)return;
    const found=list.findIndex(p=>String(p.id)===String(selected));
    nextUnassignedIndex=found>=0?(found+1)%list.length:nextUnassignedIndex%list.length;
    focusPlan(list[nextUnassignedIndex].id);
    nextUnassignedIndex=(nextUnassignedIndex+1)%list.length;
  });
  $('daily-worker-overlaps')?.addEventListener('click',()=>{
    const issues=workerAutomation().conflicts;
    if(!issues.length)return;
    const first=issues[0];focusPlan(first.first.planId);
    status((first.confirmed?'同一作業者ID':'同名の作業者')+'が別計画で同時刻に割り当てられています。兼務可能か確認してください。',true);
  });
  // 30分単位の境界で人数に応じて均等に区切る。端数は最後のﾊﾞｰに含める。
  function evenWorkerRanges(period,count){
    const duration=period.end-period.start;
    if(count<2 || duration<count*STEP)return null;
    const ranges=[];let previous=period.start;
    for(let i=1;i<=count;i++){
      const remaining=count-i;
      let boundary=i===count?period.end:period.start+Math.round(duration*i/count/STEP)*STEP;
      if(i!==count)boundary=Math.max(previous+STEP,Math.min(period.end-remaining*STEP,boundary));
      if(boundary<=previous)return null;
      ranges.push({start:previous,end:boundary,lane:0});previous=boundary;
    }
    return ranges;
  }
  async function evenlyDivideWorkers(plan){
    if(!editable||!plan||saving)return;
    const workers=assignments(plan.id).filter(e=>e.category==='WORKER')
      .sort((a,b)=>Number(a.id)-Number(b.id));
    const ranges=evenWorkerRanges(planPeriod(plan),workers.length);
    if(!ranges){status('均等分担には作業者2人以上、各人30分以上の計画時間が必要です。',true);return;}
    const preview=workers.map((e,i)=>`${e.label}：${hourText(ranges[i].start)}〜${hourText(ranges[i].end)}`).join('\n');
    if(!confirm('作業者'+workers.length+'人の時間を均等に分担します。\n現在の同時作業ﾊﾞｰも横並びに変更されます。\n\n'
      +preview+'\n\nこの割当で保存しますか？'))return;
    const snapshot=workers.map(e=>String(e.id)+':'+String(e.version)).join(',');
    await write({action:'workerAutoSplit',date:day,planId:plan.id,planVersion:plan.version,workerSnapshot:snapshot});
  }
  $('daily-even-split')?.addEventListener('click',async()=>{
    const p=(data?.plans||[]).find(x=>String(x.id)===String(selected));
    await evenlyDivideWorkers(p);
  });
  function occupied(workerItems, candidate, excludeId) {
    return workerItems.some(e=>String(e.id)!==String(excludeId) &&
      e.placement.lane===candidate.lane && intersects(e.placement,candidate));
  }
  function attachTokenDrop(target, plan, lane, templateOnly=false) {
    if(!editable)return;
    target.addEventListener('dragover',event=>{
      if(!event.dataTransfer.types.includes('application/x-daily-board-token'))return;
      if(templateOnly && token?.category==='WORKER')return;
      if(lane!=null && token?.category!=='WORKER')return;
      event.preventDefault();event.dataTransfer.dropEffect='copy';target.classList.add('is-drop-target');
    });
    target.addEventListener('dragleave',()=>target.classList.remove('is-drop-target'));
    target.addEventListener('drop',async event=>{
      target.classList.remove('is-drop-target');
      if(!event.dataTransfer.types.includes('application/x-daily-board-token'))return;
      event.preventDefault();event.stopPropagation();
      let payload;try{payload=JSON.parse(event.dataTransfer.getData('application/x-daily-board-token'));}
      catch(_){return;}
      selected=plan.id;
      if(templateOnly && payload.category==='WORKER')return;
      if(lane!=null && payload.category!=='WORKER')return;
      await assign(plan,payload,lane,payload.category!=='WORKER'?dropMinute(event,target,planPeriod(plan)):null);
    });
  }
  // ﾊﾞｰの両端をﾄﾞﾗｯｸﾞすると時間を変更。本体ﾄﾞﾗｯｸﾞは時間・段の移動。
  function bindWorkerPointer(bar,plan,entry,period,items,axis) {
    if(!editable)return;
    const template=entry.category!=='WORKER';
    bar.addEventListener('pointerdown',event=>{
      if(event.button!==0 || saving || dragging)return;
      event.preventDefault();event.stopPropagation();
      selected=plan.id;
      const side=event.target.closest('.daily-bar-handle');
      const mode=side?.dataset.edge||'move';
      if(event.target.closest('.daily-bar-delete'))return;
      selectWorkerBar(plan.id,entry.id);
      const initial={...entry.placement};
      const startX=event.clientX,startY=event.clientY;
      const axisWidth=axis.getBoundingClientRect().width||1;
      const initialTitle=bar.title;
      let trial={...initial}, changed=false;
      dragging=true;bar.classList.add('is-dragging');
      bar.setPointerCapture(event.pointerId);
      const update=e=>{
        const delta=Math.round((e.clientX-startX)/axisWidth*1440/STEP)*STEP;
        trial={...initial};
        if(mode==='start'){
          trial.start=Math.max(period.start,Math.min(initial.end-1,initial.start+delta));
        }else if(mode==='end'){
          trial.end=Math.max(initial.start+1,Math.min(period.end,initial.end+delta));
        }else{
          const length=initial.end-initial.start;
          trial.start=Math.max(period.start,Math.min(period.end-length,initial.start+delta));
          trial.end=trial.start+length;
          trial.lane=template?0:Math.max(0,Math.min(MAX_WORKER_LANE,
             initial.lane+Math.round((e.clientY-startY)/(BAR_H+BAR_GAP))));
        }
        changed=trial.start!==initial.start||trial.end!==initial.end||trial.lane!==initial.lane;
        const span=period.end-period.start;
        bar.style.left=`calc(${(trial.start-period.start)/span*100}% + 1px)`;
        bar.style.width=`calc(${(trial.end-trial.start)/span*100}% - 2px)`;
        bar.style.transform=`translateY(${(trial.lane-initial.lane)*(BAR_H+BAR_GAP)}px)`;
        bar.title=`${entry.label} ${hourText(trial.start)}〜${hourText(trial.end)}`;
        bar.classList.toggle('is-conflict',occupied(items,trial,entry.id));
      };
      const finish=async e=>{
        bar.removeEventListener('pointermove',update);
        bar.removeEventListener('pointerup',finish);
        bar.removeEventListener('pointercancel',cancel);
        try{if(bar.hasPointerCapture(e.pointerId))bar.releasePointerCapture(e.pointerId);}catch(_){}
        dragging=false;cancelActivePointerDrag=null;
        bar.classList.remove('is-dragging');
        if(!changed)return;
        if(occupied(items,trial,entry.id)){
          status(template?'作業・注意ﾊﾞｰが重なります。専用行の空き時間へ移動してください。':'同じ段の作業者ﾊﾞｰが重なります。横に調整するか下段に移動してください。',true);
          drawMatrix();return;
        }
        const ok=await write({action:template?'templateMove':'workerMove',date:day,planId:plan.id,planVersion:plan.version,
          entryId:entry.id,entryVersion:entry.version,
          startMinute:trial.start,endMinute:trial.end,workerLane:trial.lane});
        if(!ok){bar.title=initialTitle;drawMatrix();}
      };
      const cancel=e=>{
        bar.removeEventListener('pointermove',update);
        bar.removeEventListener('pointerup',finish);
        bar.removeEventListener('pointercancel',cancel);
        try{if(bar.hasPointerCapture(event.pointerId))bar.releasePointerCapture(event.pointerId);}catch(_){}
        dragging=false;cancelActivePointerDrag=null;
        drawMatrix();
        status('作業者ﾊﾞｰの移動を取り消しました。');
      };
      cancelActivePointerDrag=cancel;
      bar.addEventListener('pointermove',update);
      bar.addEventListener('pointerup',finish);
      bar.addEventListener('pointercancel',cancel);
    });
  }

  // 既存ﾊﾞｰの段数のみ表示。作業者を選び直すだけでは空き段を増やさない。
  function visibleWorkerLaneCount(workers, showDropLane=false) {
    const maxLane=workers.reduce((highest,e)=>Math.max(highest,Math.min(MAX_WORKER_LANE,Number(e.placement.lane))+1),0);
    return Math.min(MAX_WORKER_LANE+1,maxLane+(showDropLane?1:0));
  }
  // 最終ﾊﾞｰの下に段間隔を加算しない。実際のﾊﾞｰの末端に必要な余白だけ残す。
  function planLaneHeight(workerLanes, planBars=1) {
    return PLAN_H+PLAN_GAP+(planBars-1)*(PLAN_H+PLAN_GAP)+workerLanes*(BAR_H+BAR_GAP)+BAR_H;
  }
  // 保存済み同一設備L/Rだけを表示用の2本へ展開する。DB計画IDと作業割当は共有したままにする。
  function planSides(p) {
    const info=data?.lrLabels?.[String(p.id)];
    if(info?.kind==='plan'&&info.mode==='SAME_MACHINE'&&info.side==='L/R')return ['L','R'];
    return [info?.kind==='plan'&&['L','R'].includes(info.side)?info.side:''];
  }
  function stackedLaneLayout(heights) {
    const offsets=[];let height=ROW_TOP;
    for(const h of heights){
      if(offsets.length)height+=SLOT_GAP;
      offsets.push(height);height+=h;
    }
    return {offsets,height:Math.max(51,height+ROW_BOTTOM)};
  }
  function holidayRanges() {
    const dates=new Set((data?.holidays||[]).map(h=>h.holiday_date));
    const next=shiftDate(1),ranges=[];
    if(dates.has(day))ranges.push({start:0,end:930});
    if(dates.has(next))ranges.push({start:930,end:1440});
    return ranges;
  }
  function makeRow(machine,machinePlans,holiday) {
    const row=node('div','daily-matrix-row');row.setAttribute('role','row');
    const heading=node('div','daily-machine'+(!machinePlans.length?' empty':''));
    heading.setAttribute('role','rowheader');
    heading.append(node('strong',null,machine.code));
    // 設備番号と表示名が同じ場合は2行重複させず、表を見やすくする。
    const machineLabel=window.PlanningLabels.machineDescription(machine);
    if(machineLabel && machineLabel!==String(machine.code||'').trim())
      heading.append(node('span',null,machineLabel));
    row.append(heading);
    const axis=node('div','daily-axis');axis.setAttribute('role','cell');
    const hours=node('div','daily-hour-cells');
    for(let h=0;h<24;h++){
      const cell=node('div','daily-hour-cell');cell.setAttribute('aria-label',`${hourText(h*60)}〜${hourText((h+1)*60)}`);
      hours.append(cell);
    }
    axis.append(hours);
    for(const range of holidayRanges()) {
      const shade=node('span','daily-holiday-range');
      shade.style.left=(range.start/1440*100)+'%';shade.style.width=((range.end-range.start)/1440*100)+'%';
      shade.title='登録休日の時間帯';axis.append(shade);
    }
    const midnight=node('span','daily-midnight');midnight.title='深夜0:00（稼働日の切替は8:30）';axis.append(midnight);
    row.append(axis);
    // 時間が重なる品番は別の計画段へ。各段の高さは作業者の同時作業数に応じて可変。
    const sorted=machinePlans.map(p=>({p,period:planPeriod(p)}))
      .filter(q=>q.period.end>q.period.start)
      .sort((a,b)=>a.period.start-b.period.start||Number(a.p.id)-Number(b.p.id));
    const ends=[],heights=[];
    for(const item of sorted){
      item.workers=workerEntries(item.p,item.period);
      item.templates=templateEntries(item.p,item.period);
      // 登録された作業段だけ表示。選び直し時に空行を増やさない。
      item.workerLanes=Math.max(1,visibleWorkerLaneCount(item.workers,
        editable && tokenDragInProgress && token?.category==='WORKER'));
      item.sides=planSides(item.p);
      const laneHeight=planLaneHeight(item.workerLanes,item.sides.length);
      let lane=ends.findIndex(end=>end<=item.period.start);
      if(lane<0){lane=ends.length;ends.push(item.period.end);heights.push(laneHeight);}
      else {ends[lane]=item.period.end;heights[lane]=Math.max(heights[lane],laneHeight);}
      item.planLane=lane;
    }
    const {offsets,height}=stackedLaneLayout(heights);
    for(const {p,period,workers,templates,workerLanes,planLane,sides} of sorted){
      const left=period.start/1440*100,width=(period.end-period.start)/1440*100,top=offsets[planLane];
      const lrInfo=data.lrLabels?.[String(p.id)];
      const calendar=data.schedules?.[String(p.id)];
      const segments=calendar?.segments||[];
      // 同じ設備で同時成形するL/Rは2段のﾊﾞｰにする。作業・注意と作業者の段は1組だけ置く。
      for(const [sideIndex,side] of sides.entries()){
        const item=node('button','daily-plan');item.type='button';item.dataset.planId=p.id;
        if(side)item.dataset.lrSide=side;
        if((data.adjustedDays?.[String(p.id)]||[]).length)item.classList.add('is-daily-adjusted');
        // 作業表の計画ﾊﾞｰは従来の稼働色を維持し、計画行の背景設定を流用しない。
        if (/^#[0-9A-Fa-f]{6}$/.test(p.left_color||'')) item.style.borderLeftColor=p.left_color;
        if(p.work_type && p.work_type!=='生産')item.classList.add('is-auxiliary');
        item.classList.toggle('is-selected',String(p.id)===String(selected));
        item.style.left=`calc(${left}% + 1px)`;
        item.style.width=`calc(${width}% - 2px)`;
        item.style.top=`${top+sideIndex*(PLAN_H+PLAN_GAP)}px`;
        if(segments.length)item.classList.add('is-active');
        for(const seg of segments){
          const a=Math.max(period.start,minute(seg.start,day)),b=Math.min(period.end,minute(seg.end,day));
          if(!Number.isFinite(a)||!Number.isFinite(b)||b<=a)continue;
          const work=node('span','daily-work-span');
          work.style.left=`${(a-period.start)/(period.end-period.start)*100}%`;
          work.style.width=`${(b-a)/(period.end-period.start)*100}%`;
          item.append(work);
        }
        for(const range of holidayRanges()) {
          const a=Math.max(range.start,period.start),b=Math.min(range.end,period.end);
          if(b<=a)continue;
          const mask=node('span','daily-plan-holiday-shade');
          mask.style.left=((a-period.start)/(period.end-period.start)*100)+'%';
          mask.style.width=((b-a)/(period.end-period.start)*100)+'%';
          mask.title='登録休日（該当時間帯のみ）';item.append(mask);
        }
        // 30pxのﾊﾞｰには2行入らない。短いﾊﾞｰは作業区分、それ以外は名称を1行表示。
        // ﾃｽﾄ用の接頭語だけ画面上で省略し、元の名前はtitleと詳細画面に保持する。
        const workName=String(p.work_type||'生産');
        const shortName=({'生産':'生産','型替え':'型替','材料替え':'材料','色替え':'色替',
          '清掃':'清掃','点検':'点検','その他':'作業'})[workName]||'作業';
        const sideName=side&&lrInfo?.mode==='SAME_MACHINE'
          ? lrInfo[side+'Name']||(String(lrInfo[side+'ItemId']||'')===String(p.factory_part_id||'')
            ? p.display_name:'品目ID '+(lrInfo[side+'ItemId']||'未設定')+'（名称未取得）')
          : p.display_name;
        const sidePlan={...p,display_name:String(sideName||'').replace(/^【(?:\u30c6\u30b9\u30c8|\u30b5\u30f3\u30d7\u30eb|ﾃｽﾄ|ｻﾝﾌﾟﾙ)】[\s　]*/,'')};
        const visibleName=window.PlanningLabels.planLabel(sidePlan);
        const badge=p.work_type==='生産'?window.PlanningLabels.lrBadge(side?{...lrInfo,kind:'plan',side}:lrInfo):null;
        if(badge){const marker=node('span','daily-lr-badge '+(side==='L'?'is-left':side==='R'?'is-right':'is-single'),badge.short);marker.title=badge.title;item.append(marker);}
        item.append(node('span','daily-plan-short',shortName));
        // 備考がある計画だけ印を付け、狭い作業表では全文をﾂｰﾙﾁｯﾌﾟへ退避する。
        item.append(node('span','daily-plan-name',visibleName+(p.remarks&&showRemarks()?' 📝':'')));
        const inactive=calendar && Number(calendar.visibleWorkingMinutes)===0;
        const partialStop=calendar && Number(calendar.visibleStoppedMinutes)>0;
        item.classList.toggle('is-stopped',!!inactive);
        // 時刻は見やすさのためﾊﾞｰ内へ重ねず、ﾂｰﾙﾁｯﾌﾟと選択詳細に残す。
        item.title=`${side?side+'側 ／ ':''}${window.PlanningLabels.planLabel(sidePlan)} ／ ${p.machine_code}\n計画：${timeLabel(p.start)} ～ ${timeLabel(p.end)}`+
          (side&&lrInfo?.[side+'OrderNo']?'\n手配No.：'+lrInfo[side+'OrderNo']:'')+
          (p.remarks?'\n備考：'+p.remarks:'')+
          (inactive?'\n休日・非稼働':partialStop?'\n部分的に非稼働':'');
        item.setAttribute('aria-label',item.title.replace(/\n/g,'、'));
        item.addEventListener('click',async()=>{
          selected=p.id;clearWorkerBarSelection();
          if(token&&editable)await assign(p,token);
          else drawSelection();
        });
        attachTokenDrop(item,p);
        axis.append(item);
      }
      // 行順は常に品番 → 作業・注意（1段）→ 作業者（必要段数）。
      for(let l=-1;l<workerLanes;l++){
        const isTemplate=l===-1, entries=isTemplate?templates:workers;
        const track=node('div','daily-worker-lane'+(isTemplate?' daily-template-lane':''));
        track.dataset.planId=p.id;track.dataset.lane=l;
        track.style.left=`${left}%`;track.style.width=`${width}%`;
        track.style.top=`${top+sides.length*(PLAN_H+PLAN_GAP)+(l+1)*(BAR_H+BAR_GAP)}px`;
        track.title=isTemplate?`${p.display_name||'計画'}：作業・注意ﾃﾝﾌﾟﾚｰﾄ`:`${p.display_name||'計画'}：作業者の段 ${l+1}`;
        const rowEntries=isTemplate?entries:entries.filter(e=>e.placement.lane===l);
        if(!rowEntries.length){track.classList.add('is-empty');track.append(node('span','daily-lane-caption',isTemplate?'作業・注意':'作業者'));}
        attachTokenDrop(track,p,isTemplate?null:l,isTemplate);
        track.addEventListener('click',async e=>{
          if(e.target!==track)return;
          selected=p.id;clearWorkerBarSelection();if(token&&editable){
            if(isTemplate===(token.category==='WORKER')){status('選択した項目に対応する専用行へ配置してください。',true);return;}
            await assign(p,token,isTemplate?null:l,isTemplate?dropMinute(e,track,period):null);
          }else drawSelection();
        });
        for(const entry of rowEntries){
          const range=entry.placement;
          const bar=node('div','daily-worker-bar'+(isTemplate?' daily-template-bar':''));
          bar.dataset.entryId=entry.id;
          if(isTemplate)bar.dataset.category=entry.category;
          bar.classList.toggle('is-worker-selected',String(entry.id)===String(selectedEntryId));
          if(autoIssues.conflicted.has(String(entry.id))){
            bar.classList.add('is-worker-overlap');
            bar.title=''; // 説明は完成したﾀｲﾄﾙに付加する
          }
          bar.style.left=`calc(${(range.start-period.start)/(period.end-period.start)*100}% + 1px)`;
          bar.style.width=`calc(${(range.end-range.start)/(period.end-period.start)*100}% - 2px)`;
          bar.title=`${entry.label} ／ ${hourText(range.start)}〜${hourText(range.end)} ／ ${p.display_name}`+
            (autoIssues.conflicted.has(String(entry.id))?' ／ ⚠ 別計画との時間重複（兼務・同名を確認）':'');
          bar.setAttribute('role','button');bar.setAttribute('tabindex','0');
          bar.setAttribute('aria-label',bar.title);
          if(editable){
            const gripL=node('span','daily-bar-handle');gripL.dataset.edge='start';gripL.title='開始時刻を変更';bar.append(gripL);
          }
          bar.append(node('span','daily-worker-name',`${isTemplate?(kinds[entry.category]?.split(' ')[0]||'•'):'👤'} ${entry.label}`));
          if(editable){
            const gripR=node('span','daily-bar-handle');gripR.dataset.edge='end';gripR.title='終了時刻を変更';bar.append(gripR);
            const remove=node('button','daily-bar-delete','×');
            remove.type='button';remove.title='この割当を削除';
            remove.setAttribute('aria-label',`${entry.label}の割当を削除`);
            remove.addEventListener('pointerdown',event=>event.stopPropagation());
            remove.addEventListener('click',async event=>{event.stopPropagation();await removeEntry(entry);});
            bar.append(remove);
            bar.addEventListener('contextmenu',async event=>{
              event.preventDefault();event.stopPropagation();
              selectWorkerBar(p.id,entry.id);
              await removeEntry(entry);
            });
          }
          bar.addEventListener('click',event=>{event.stopPropagation();selectWorkerBar(p.id,entry.id);});
          bar.addEventListener('keydown',event=>{
            if(event.key==='Enter'||event.key===' '){event.preventDefault();selectWorkerBar(p.id,entry.id);}
          });
          bindWorkerPointer(bar,p,entry,period,entries,axis);
          track.append(bar);
        }
        axis.append(track);
      }
    }
    const rowHeight=height;
    row.style.minHeight=rowHeight+'px';axis.style.minHeight=rowHeight+'px';
    if(!sorted.length)axis.append(node('span','daily-empty-message','計画なし'));
    return row;
  }

  let autoIssues={unassigned:[],conflicts:[],conflicted:new Set()};
  // 作業表は当日の全計画を表示し、工程表で選んだ並び順だけを引き継ぐ。
  function filteredPlans(){
    const result=[...(data?.plans||[])];
    // 工程表で保存した個人の優先1・優先2を作業表にも適用する。
    let preferences={};
    try{preferences=JSON.parse(localStorage.getItem('planning-view-v2:'+root.dataset.factory+':'+root.dataset.user)||'{}')||{};}catch{}
    const sortValue=(plan,kind)=>{
      if(kind==='machine'||kind==='custom')return plan.machine_code||'';
      if(kind==='due')return plan.due_date||'';
      if(kind==='start')return (plan.start_date||'')+'T'+(plan.start_time||'');
      if(kind==='registered')return Number(plan.id)||0;
      if(kind==='part')return plan.display_name||'';
      if(kind==='order')return plan.order_no||'';
      return Number(plan.display_order)||0;
    };
    const compare=(a,b,kind,direction)=>{
      if(!kind)return 0;
      const av=sortValue(a,kind),bv=sortValue(b,kind);
      if(kind==='due'&&(!av||!bv))return av? -1:bv?1:0;
      const value=typeof av==='number'?av-bv:String(av).localeCompare(String(bv),'ja',{numeric:true,sensitivity:'base'});
      return direction==='desc'?-value:value;
    };
    result.sort((a,b)=>compare(a,b,preferences['gantt-sort']||'display_order',preferences['gantt-sort-direction'])
      ||compare(a,b,preferences['gantt-sort-second'],preferences['gantt-sort-second-direction'])
      ||compare(a,b,'display_order','asc'));
    return result;
  }
  function drawMatrix(){
    autoIssues=workerAutomation();showAutoIssues(autoIssues);
    const matrix=clean($('daily-matrix'));const head=node('div','daily-matrix-head');head.setAttribute('role','row');
    const machineHead=node('div','daily-head-machine','設備 / 時刻');machineHead.setAttribute('role','columnheader');head.append(machineHead);
    const hours=node('div','daily-hour-head');
    for(let h=0;h<24;h++){
      const hour=node('div','daily-hour-label',hourText(h*60));
      hour.title=`${hourText(h*60)}〜${hourText((h+1)*60)}`;
      hour.setAttribute('role','columnheader');hours.append(hour);
    }
    head.append(hours);
    const midnightHead=node('span','daily-midnight-head');midnightHead.textContent='0:00';
    hours.append(midnightHead);
    matrix.append(head);
    syncDayWidth();
    // この日に計画がある設備だけ描画する。設備ﾏｽﾀや計画ﾃﾞｰﾀ自体は削除しない。
    // 手配・品番が未入力の計画も有効な計画として扱い、作業者未割当でも行を表示する。
    const plansByMachine=new Map();
    const shownPlans=filteredPlans();
    for(const p of shownPlans){
      const code=String(p.machine_code||'設備未設定');
      if(!plansByMachine.has(code))plansByMachine.set(code,[]);
      plansByMachine.get(code).push(p);
    }
    const masterMachines=(data.machines||[]);
    const machines=masterMachines.filter(m=>plansByMachine.has(String(m.code)));
    const seen=new Set(machines.map(m=>String(m.code)));
    for(const code of plansByMachine.keys()){
      if(!seen.has(code)){
        machines.push({code,label:code==='設備未設定'?'設備未設定':'設備ﾏｽﾀ未登録'});
        seen.add(code);
      }
    }
    const holiday=(data.holidays||[]).length>0;
    for(const machine of machines)matrix.append(makeRow(machine,plansByMachine.get(String(machine.code))||[],holiday));
    if(!machines.length)matrix.append(node('div','daily-empty-message','選択日に予定された設備はありません。'));
    // 印刷物では幅の狭いﾊﾞｰへ全文を詰めず、備考を別欄にまとめて欠落を防ぐ。
    const noted=shownPlans.filter(p=>p.remarks);
    if(noted.length){
      const appendix=node('section','daily-print-notes');
      appendix.append(node('h2',null,'計画備考'));
      for(const p of noted)appendix.append(node('p',null,`${p.machine_code||''} ／ ${window.PlanningLabels.planLabel(p)} ／ ${p.remarks}`));
      matrix.append(appendix);
    }
    const badge=$('daily-holiday');badge.hidden=!holiday;
    badge.textContent=holiday?'登録休日：'+(data.holidays||[]).map(h=>h.label||'休日').join('・'):'';
    const validPlanIds=new Set((data.plans||[]).map(p=>String(p.id)));
    const orphan=(data.entries||[]).filter(e=>!validPlanIds.has(String(e.plan_id)));
    const warn=clean($('daily-orphans'));warn.hidden=!orphan.length;
    if(orphan.length){
      warn.append(node('p',null,`⚠ この日の割当 ${orphan.length}件は現在の計画に紐づきません。計画の日時・削除を確認してください。`));
      for(const entry of orphan){
        const row=node('div','daily-entry');row.append(node('span',null,`計画ID ${entry.plan_id} ／ ${kinds[entry.category]||entry.category}　${entry.label}`));
        if(editable){
          const del=node('button',null,'古い割当を解除');del.type='button';
          del.addEventListener('click',async()=>{
            if(!confirm('この日に残った割当を削除しますか？\n計画・日報は変更しません。'))return;
            await write({action:'entryDelete',entryId:entry.id,version:entry.version});
          });row.append(del);
        }
        warn.append(row);
      }
    }
    drawSelection();
  }

  async function load(silent=false) {
    if(loading||saving||dragging)return;
    loading=true;
    if(printButton)printButton.disabled=true;
    if(!silent)status('当日の生産計画を読み込んでいます。');
    try {
      const fresh=await callAPI({action:'data',date:day});
      // 日付切替中に返った古い応答を別日の画面へ混ぜない。
      if(fresh.date!==day){queueMicrotask(()=>load(true));return;}
      data=fresh;lastLoadedAt=Date.now();
      entriesByPlan=new Map();
      for(const entry of data.entries||[]){
        const key=String(entry.plan_id);
        if(!entriesByPlan.has(key))entriesByPlan.set(key,[]);
        entriesByPlan.get(key).push(entry);
      }
      if(selected && !data.plans.some(p=>String(p.id)===String(selected)))selected=null;
      if(selectedEntryId && !(data.entries||[]).some(e=>String(e.id)===String(selectedEntryId)))selectedEntryId=null;
      drawPalette();drawMatrix();
      // 印刷は再取得した表示中の表をそのまま使用する。日付は入力欄ではなく印刷用の文字列で明示する。
      const printDate=$('daily-print-date');
      if(printDate)printDate.textContent=`${day.replaceAll('-','/')}　08:30～翌08:30`;
      if(printButton)printButton.disabled=false;
      if(!data.workerWarning)status(`計画 ${(data.plans||[]).length} 件を表示中。作業者・指示は計画を変更せず登録できます。`);
    } catch (ex) {alertError(ex);}
    finally {loading=false;}
  }

  async function write(params) {
    if(saving)return false;
    saving=true;
    try {
      await callAPI(params,true);
      saving=false;await load(true);
      status('保存しました。生産計画の設備・開始・完了日時は変更していません。');
      return true;
    }catch(ex){saving=false;alertError(ex);return false;}
  }
  async function assign(plan, payload, targetLane=null, startMinute=null) {
    if(!editable)return;
    if(!plan||!payload||!kinds[payload.category]||!payload.label)return;
    if(assignments(plan.id).some(e=>e.category===payload.category&&e.label===payload.label)){
      status('同じ計画に同じ内容が登録されています。',true);return;
    }
    const ok=await write({action:'assign',date:day,planId:plan.id,planVersion:plan.version,
      category:payload.category,label:payload.label,referenceId:payload.referenceId||'',
      ...(payload.category==='WORKER'&&targetLane!=null?{workerLane:targetLane}:{}),
      ...(payload.category!=='WORKER'&&startMinute!=null?{startMinute}:{})});
    if(ok){clearTokenSelection();}
  }

  $('daily-prev').addEventListener('click',()=>changeDay(shiftDate(-1)));
  $('daily-next').addEventListener('click',()=>changeDay(shiftDate(1)));
  $('daily-date').addEventListener('change',e=>changeDay(e.target.value));
  printButton?.addEventListener('click',()=>{
    // 別の印刷画面を再生成せず、現在のL/R行・割当・表示順をﾌﾞﾗｳｻﾞの印刷へ渡す。
    if(!loading&&!saving&&!dragging&&data?.date===day)window.print();
  });
  $('daily-template-search')?.addEventListener('input',()=>{if(data)drawTemplateGroups();});
  $('daily-worker-search').addEventListener('input',()=>{clearTokenSelection('作業者を選択してください。');if(data)drawPalette();});
  $('daily-worker-group-filter').addEventListener('change',()=>{clearTokenSelection('作業者を選択してください。');if(data)drawPalette();});
  $('daily-worker-select').addEventListener('change',()=>{
    const id=$('daily-worker-select').value;
    if(!id)return;
    const button=[...$('daily-worker-palette').querySelectorAll('.daily-token')].find(b=>b.dataset.referenceId===id);
    // ﾎﾞﾀﾝと一覧のどちらを使っても既存の「選択→計画ﾀｯﾌﾟ」で割り当てる。
    if(button) {button.click();button.scrollIntoView({block:'nearest'});}
  });
  if(editable){
    $('daily-manual-form')?.addEventListener('submit',async e=>{
      e.preventDefault();const p=data?.plans?.find(x=>String(x.id)===String(selected));
      if(!p){status('先に計画を選んでください。',true);return;}
      const label=$('daily-manual-label').value.trim();if(!label)return;
      const ok=await write({action:'assign',date:day,planId:p.id,planVersion:p.version,
        category:$('daily-manual-category').value,label});
      if(ok)$('daily-manual-label').value='';
    });
  }
  if(admin){
    $('daily-template-form')?.addEventListener('submit',async e=>{
      e.preventDefault();const label=$('daily-template-label').value.trim();if(!label)return;
      const ok=await write({action:'templateAdd',category:$('daily-template-category').value,label});
      if(ok)$('daily-template-label').value='';
    });
  }
  // 編集画面で保存された予定を作業者側にも反映。閲覧中のﾀﾌﾞにのみ作用する。
  let lastLoadedAt=0;
  const isFormEditing=()=>{
    const el=document.activeElement;
    return !!el && root.contains(el) && (el.matches('input,textarea,select') || el.isContentEditable);
  };
  // 操作中は再描画せず、非操作時だけ60秒単位で計画と作業者割当を自動更新。
  setInterval(()=>{if(!document.hidden && !isFormEditing() && !loading && !saving && !dragging)load(true);},60000);
  // ｽﾘｰﾌﾟ復帰・ﾀﾌﾞ復帰では前回取得から60秒以上経過している場合だけ読み直す。
  const refreshOnReturn=()=>{
    if(!document.hidden && lastLoadedAt && Date.now()-lastLoadedAt>=60000 && !loading && !saving && !dragging && !isFormEditing())
      load(true);
  };
  document.addEventListener('visibilitychange',refreshOnReturn);
  window.addEventListener('focus',refreshOnReturn);
  // URLに日付指定がない再読込では現在の稼働日を選ぶ。
  if (!new URLSearchParams(location.search).has('date')) {
    day = japanClock().operatingDate;
    $('daily-date').value = day;
  }
  load();
})();
