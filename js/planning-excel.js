/* Excel形式表示。保存済み計画を一覧化し、編集・右ｸﾘｯｸは既存の処理へ渡す。 */
(() => {
  'use strict';
  const view=document.getElementById('planning-excel-view');
  if(!view)return;
  const table=document.getElementById('planning-excel-table');
  const toggle=document.getElementById('planning-excel-toggle');
  const gantt=document.querySelector('.timeline-panel');
  const factory=document.body.dataset.factory||'';
  const user=document.getElementById('planning-workbench')?.dataset.user||'';
  const key='planning-excel-columns-v1:'+factory+':'+user;
  const widthKey='planning-excel-widths-v1:'+factory+':'+user;
  const columns=[
    ['no','No.'],['remarks','備考'],['order_quantity','手配個数'],['due_date','納期'],
    ['machine_code','機械No.'],['display_name','品番・品名'],['cycle_seconds','ｻｲｸﾙ時間'],
    ['cavities','取り数'],['remaining','必要残数'],['hours','作業工数（H）'],
    ['status','ｽﾃｰﾀｽ'],['start_date','開始日'],['end_date','完了日'],
    ['start_time','開始時間'],['end_time','終了時間'],['order_no','手配番号'],
    ['progress','達成率'],['actual','生産実績数'],['worker','作業者'],['group_id','ｸﾞﾙｰﾌﾟ名'],['lr','L/R区分'],
    ['shots','必要ｼｮｯﾄ数'],['remaining_shots','残り必要ｼｮｯﾄ数'],['remaining_hours','残り成形工数（H）']
  ];
  const defaultVisible=new Set(columns.slice(0,15).map(([id])=>id));
  let visible;
  let page=0;
  const collapsedGroups=new Set();
  let dragging=null;
  // 一覧をﾍﾟｰｼﾞで分割せず、同じ表で全件確認できるようにする。
  const pageSize=Number.MAX_SAFE_INTEGER;
  try {const stored=JSON.parse(localStorage.getItem(key)||'null');visible=Array.isArray(stored)?new Set(stored):defaultVisible;}
  catch {visible=defaultVisible;}
  // 列幅は利用者と工場ごとに保持する。古い値や不正な値は描画に使わない。
  let widths={};
  try {const stored=JSON.parse(localStorage.getItem(widthKey)||'null');if(stored&&typeof stored==='object'&&!Array.isArray(stored))widths=stored;}
  catch {widths={};}
  const saveWidth=header=>{
    const width=Math.round(header.getBoundingClientRect().width);
    if(width<52||width>600)return;
    widths[header.dataset.column]=width;
    try{localStorage.setItem(widthKey,JSON.stringify(widths));}catch{};
  };
  const date=value=>{const match=/^(\d{4})-(\d{2})-(\d{2})/.exec(String(value||''));return match?`${match[1]}/${Number(match[2])}/${Number(match[3])}`:'';};
  const number=value=>value==null||value===''?'':Number(value).toLocaleString('ja-JP',{maximumFractionDigits:2});
  const value=(plan,id,index)=>{
    const sideProgress=plan.lr_side?window.planningLrProgressFor?.(plan.id,plan.lr_side):null;
    const progress=sideProgress
      ?String(sideProgress.comparison_enabled)==='1'&&Number(sideProgress.linked_count)>0&&
        Number(sideProgress.required_quantity)>0
        ?{state:'ready',good:Number(sideProgress.good_qty||0),percent:Number(sideProgress.good_qty||0)/Number(sideProgress.required_quantity)*100}
        :{state:'unavailable'}
      :window.planningProgressFor?.(plan.id,plan.order_no);
    if(id==='no')return String(index+1);
    if(id==='due_date'||id==='start_date')return date(plan[id]);
    if(id==='end_date')return date(plan.manual_end_date||plan.calculated_end_date);
    if(id==='end_time')return String(plan.manual_end_time||plan.calculated_end_time||'').slice(0,5);
    if(id==='start_time')return String(plan.start_time||'').slice(0,5);
    if(id==='hours')return number(plan.manual_hours||plan.calculated_hours);
    if(id==='remaining')return progress?.state==='ready'?number(Math.max(0,Number(plan.required_quantity||0)-progress.good)):'';
    // 必要数・取り数・ｻｲｸﾙは別単位。実績未取得時の残り工数は推測せず空欄にする。
    if(['shots','remaining_shots','remaining_hours'].includes(id)){
      const cavities=Number(plan.cavities),required=Number(plan.required_quantity),cycle=Number(plan.cycle_seconds);
      if(!Number.isFinite(cavities)||cavities<=0||!Number.isFinite(required)||required<0)return '';
      if(id==='shots')return number(Math.ceil(required/cavities));
      if(progress?.state!=='ready'||!Number.isFinite(progress.good))return '';
      const remaining=Math.ceil(Math.max(0,required-progress.good)/cavities);
      if(id==='remaining_shots')return number(remaining);
      return Number.isFinite(cycle)&&cycle>0?number(remaining*cycle/3600):'';
    }
    if(id==='progress')return progress?.state==='ready'?progress.percent.toFixed(1)+'%':'';
    if(id==='actual')return progress?.state==='ready'?number(progress.good):'';
    if(id==='group_id')return String(plan._groupName||'');
    if(id==='worker')return String(plan._workerNames||'');
    if(id==='lr')return String(plan.lr_side||'');
    if(['order_quantity','cycle_seconds','cavities'].includes(id))return number(plan[id]);
    return String(plan[id]??'');
  };
  const activeColumns=()=>columns.filter(([id])=>visible.has(id));
  // 専用列のつまみだけでﾄﾞﾗｯｸﾞを開始し、同じ案件内または案件見出し同士だけ移動する。
  const attachDrag=(row,handle,id,groupId,groupMove)=>{
    handle.draggable=true;handle.title=groupMove?'ｸﾞﾙｰﾌﾟをﾄﾞﾗｯｸﾞして移動':'計画をﾄﾞﾗｯｸﾞして移動';
    handle.setAttribute('aria-label',handle.title);
    handle.addEventListener('dragstart',event=>{dragging={id:String(id),groupId:String(groupId||''),groupMove};
      event.dataTransfer.effectAllowed='move';event.dataTransfer.setData('text/plain',String(id));row.classList.add('planning-excel-move-source');});
    handle.addEventListener('dragend',()=>{dragging=null;table.querySelectorAll('.planning-excel-move-target,.planning-excel-move-source').forEach(node=>node.classList.remove('planning-excel-move-target','planning-excel-move-source'));});
    row.addEventListener('dragover',event=>{if(!dragging||dragging.id===String(id)||dragging.groupMove!==groupMove||
        (!groupMove&&dragging.groupId!==String(groupId||'')))return;
      event.preventDefault();event.dataTransfer.dropEffect='move';row.classList.add('planning-excel-move-target');});
    row.addEventListener('dragleave',()=>row.classList.remove('planning-excel-move-target'));
    row.addEventListener('drop',event=>{if(!dragging||dragging.id===String(id)||dragging.groupMove!==groupMove||
        (!groupMove&&dragging.groupId!==String(groupId||'')))return;
      event.preventDefault();const position=event.clientY<row.getBoundingClientRect().top+row.offsetHeight/2?'before':'after';
      const source=dragging;dragging=null;row.classList.remove('planning-excel-move-target');
      window.planningExternalReorder?.(source.id,String(id),position,groupMove);});
  };
  // 列幅は表だけの設定。計画・工場ﾏｽﾀの値には書き込まない。
  const resizeHeader=header=>{
    const grip=document.createElement('span');grip.className='planning-excel-grip';
    grip.setAttribute('aria-hidden','true');header.append(grip);
    grip.addEventListener('pointerdown',event=>{
      event.preventDefault();grip.setPointerCapture(event.pointerId);
      const start=event.clientX,width=header.getBoundingClientRect().width;
      const move=e=>{header.style.width=Math.max(52,width+e.clientX-start)+'px';};
      const end=e=>{grip.removeEventListener('pointermove',move);grip.removeEventListener('pointerup',end);grip.removeEventListener('pointercancel',end);
        if(e.type==='pointerup')saveWidth(header);
      };
      grip.addEventListener('pointermove',move);grip.addEventListener('pointerup',end,{once:true});grip.addEventListener('pointercancel',end,{once:true});
    });
    grip.addEventListener('dblclick',()=>{
      // 見えている行の文字幅を測り、列境界のﾀﾞﾌﾞﾙｸﾘｯｸで収まる幅へ調整する。
      const index=[...header.parentElement.children].indexOf(header);
      let width=header.scrollWidth+16;
      for(const row of table.tBodies[0].rows){
        const cell=row.cells[index];if(cell&&row.className!=='planning-excel-group')width=Math.max(width,cell.scrollWidth+16);
      }
      header.style.width=Math.min(400,Math.max(58,width))+'px';
      saveWidth(header);
    });
  };
  function render(){
    if(view.hidden)return;
    const ranks=window.planningMachineRanks||{};
    const rank=plan=>Number(ranks[String(plan.machine_code||'').normalize('NFKC').replace(/[- ]/g,'').toUpperCase()]??Number.MAX_SAFE_INTEGER);
    // Excel一覧は計画APIと別描画なので、表示の直前にも設備順位を適用する。
    const plans=(window.planningAllVisible?.()||[]).slice().sort((a,b)=>rank(a)-rank(b));
    const meta=window.planningDisplayMeta?.()||{};
    const lr=meta.lrLabels||{};
    const groups=new Map((meta.groups||[]).map(group=>[String(group.id),group.group_name]));
    // 同一設備の1計画は左右の側別品番・数量・納期を2行として表示する。
    const display=[];
    // 別設備のL/Rも一覧では隣接させる。元の並び順は最初に現れた側の位置で維持する。
    const pairBySet=new Map();
    for(const plan of plans){const label=lr[plan.id];if(label?.mode==='SEPARATE_MACHINE'&&label.setId){
      if(!pairBySet.has(label.setId))pairBySet.set(label.setId,[]);
      pairBySet.get(label.setId).push(plan);
    }}
    const ordered=[];const emitted=new Set();
    for(const plan of plans){
      if(emitted.has(String(plan.id)))continue;
      const label=lr[plan.id];
      const pair=label?.mode==='SEPARATE_MACHINE'?pairBySet.get(label.setId):null;
      const sameRank=pair?.length===2 && rank(pair[0])===rank(pair[1]);
      for(const member of sameRank?[...pair].sort((a,b)=>String(lr[a.id]?.side||'').localeCompare(String(lr[b.id]?.side||''))):[plan]){
        if(!emitted.has(String(member.id))){ordered.push(member);emitted.add(String(member.id));}
      }
    }
    for(const plan of ordered){
      const label=lr[plan.id];
      const base={...plan,_groupName:groups.get(String(plan.group_id||''))||'',
        _workerNames:meta.workerNames?.[plan.id]||''};
      if(label?.mode==='SAME_MACHINE'&&label.LName&&label.RName){
        for(const side of ['L','R'])display.push({...base,display_name:label[side+'Name'],
          order_no:label[side+'OrderNo']||'',required_quantity:label[side+'Quantity']||'',
          cavities:label[side+'Cavities']||'',
          order_quantity:label[side+'OrderQuantity']||'',
          due_date:label[side+'DueDate']||'',lr_side:side});
      }else display.push({...base,lr_side:label?.side||''});
    }
    page=Math.min(page,Math.max(0,Math.ceil(display.length/pageSize)-1));
    const cols=activeColumns();
    const head=document.createElement('tr');
    const moveHead=document.createElement('th');moveHead.className='planning-excel-drag-cell';moveHead.textContent='移動';head.append(moveHead);
    for(const [id,label] of cols){const th=document.createElement('th');th.textContent=label;th.dataset.column=id;
      if(Number.isFinite(Number(widths[id]))&&Number(widths[id])>=52&&Number(widths[id])<=600)th.style.width=Number(widths[id])+'px';
      resizeHeader(th);head.append(th);}
    table.tHead.replaceChildren(head);
    const body=document.createDocumentFragment();
    let previousGroup='',previousMachine='';
    const canReorder=Boolean(window.planningCanReorder?.());
    for(const [offset,plan] of display.slice(page*pageSize,(page+1)*pageSize).entries()){
      const index=page*pageSize+offset;
      const groupId=String(plan.group_id||'');
      if(groupId&&groupId!==previousGroup){
        const groupRow=document.createElement('tr');groupRow.className='planning-excel-group';
        const groupCell=document.createElement('td');groupCell.colSpan=cols.length;
        const handleCell=document.createElement('td');handleCell.className='planning-excel-drag-cell';
        const button=document.createElement('button');button.type='button';
        button.textContent=(collapsedGroups.has(groupId)?'▶ ':'▼ ')+(plan._groupName||'ｸﾞﾙｰﾌﾟ #'+groupId);
        button.addEventListener('click',()=>{
          if(collapsedGroups.has(groupId))collapsedGroups.delete(groupId);else collapsedGroups.add(groupId);render();
        });
        groupCell.append(button);groupRow.dataset.groupId=groupId;groupRow.append(handleCell,groupCell);body.append(groupRow);
        if(canReorder){
          const move=document.createElement('button');move.type='button';move.className='planning-excel-move';move.textContent='⠿';
          handleCell.append(move);attachDrag(groupRow,move,plan.id,groupId,true);
        }
      }
      previousGroup=groupId;
      if(groupId&&collapsedGroups.has(groupId))continue;
      const tr=document.createElement('tr');tr.dataset.rowId=String(plan.id);tr.dataset.planId=String(plan.id);
      if(previousMachine&&previousMachine!==String(plan.machine_code||''))tr.classList.add('planning-excel-machine-start');
      previousMachine=String(plan.machine_code||'');
      if(plan.due_date&&String(plan.manual_end_date||plan.calculated_end_date||'')>plan.due_date)tr.classList.add('planning-excel-late');
      if(plan.left_color)tr.style.setProperty('--excel-row-color',plan.left_color);
      const handleCell=document.createElement('td');handleCell.className='planning-excel-drag-cell';tr.append(handleCell);
      if(canReorder&&plan.lr_side!=='R'){
        const move=document.createElement('button');move.type='button';move.className='planning-excel-move';move.textContent='⠿';
        handleCell.append(move);attachDrag(tr,move,plan.id,groupId,false);
      }
      for(const [id] of cols){const td=document.createElement('td');td.textContent=value(plan,id,index);td.className=['order_quantity','cycle_seconds','cavities','remaining','hours','actual','shots','remaining_shots','remaining_hours'].includes(id)?'excel-number':id.includes('date')||id.includes('time')||id==='status'?'excel-center':'';
        // 編集可能な1項目を表内で入力し、版管理付きAPIへ直接保存する。
        if(document.getElementById('plan-new')&&['remarks','due_date','order_no','status'].includes(id)){
          td.classList.add('planning-excel-editable');td.title='ﾀﾞﾌﾞﾙｸﾘｯｸで値を変更';
          td.addEventListener('dblclick',async event=>{
            event.stopPropagation();
            const input=document.createElement(id==='status'?'select':'input');
            if(id==='status')for(const option of document.querySelectorAll('#board-filter [name=status] option'))input.add(new Option(option.textContent,option.value));
            else input.type=id==='due_date'?'date':'text';
            input.value=String(plan[id]||'');input.style.width='100%';td.replaceChildren(input);input.focus();
            let finished=false;
            const finish=async save=>{if(finished)return;finished=true;if(!save){render();return;}
              const newValue=input.value.trim();if(newValue===String(plan[id]||'')){render();return;}
              try{await window.planningExternalInlineSave?.(plan.id,id,newValue,plan.lr_side||'');}
              catch(error){window.alert(error.message||'保存できませんでした。');render();}};
            input.addEventListener('keydown',e=>{if(e.key==='Enter'){e.preventDefault();finish(true);}else if(e.key==='Escape'){e.preventDefault();finish(false);}});
            input.addEventListener('blur',()=>{if(input.isConnected)finish(true);},{once:true});
          });
        }
        tr.append(td);}
      tr.addEventListener('click',event=>{
        table.querySelector('.is-selected')?.classList.remove('is-selected');tr.classList.add('is-selected');
      });
      tr.addEventListener('dblclick',()=>window.planningExternalOpen?.(plan.id));
      body.append(tr);
    }
    table.tBodies[0].replaceChildren(body);
    document.getElementById('planning-excel-count').textContent=plans.length+'計画・'+display.length+'行';
    document.getElementById('planning-excel-page').textContent=(page+1)+' / '+Math.max(1,Math.ceil(display.length/pageSize));
    document.getElementById('planning-excel-prev').disabled=page===0;
    document.getElementById('planning-excel-next').disabled=(page+1)*pageSize>=display.length;
  }
  function showExcel(enabled){
    view.hidden=!enabled;gantt.hidden=enabled;
    toggle.textContent=enabled?'▥ ｶﾞﾝﾄﾁｬｰﾄ表示':'▤ Excel形式表示';
    toggle.setAttribute('aria-pressed',String(enabled));
    if(enabled)render();else window.dispatchEvent(new Event('planning-view'));
  }
  toggle.addEventListener('click',()=>showExcel(view.hidden));
  document.getElementById('planning-excel-prev').addEventListener('click',()=>{page--;render();});
  document.getElementById('planning-excel-next').addEventListener('click',()=>{page++;render();});
  document.getElementById('planning-excel-columns').addEventListener('click',()=>{
    const dialog=document.createElement('dialog');dialog.className='planning-excel-columns';
    const title=document.createElement('h2');title.textContent='表示列を選択';dialog.append(title);
    const grid=document.createElement('div');grid.className='planning-excel-columns-grid';
    for(const [id,label] of columns){const row=document.createElement('label');const box=document.createElement('input');box.type='checkbox';box.checked=visible.has(id);box.dataset.column=id;row.append(box,document.createTextNode(label));grid.append(row);}
    dialog.append(grid);
    const actions=document.createElement('div');actions.className='planning-excel-columns-actions';
    const cancel=document.createElement('button');cancel.type='button';cancel.textContent='戻る';cancel.addEventListener('click',()=>dialog.close());actions.append(cancel);
    const save=document.createElement('button');save.type='button';save.textContent='適用';save.addEventListener('click',()=>{
      const selected=new Set([...dialog.querySelectorAll('input:checked')].map(node=>node.dataset.column));
      if(!selected.size){window.alert('1列以上を選択してください。');return;}
      visible=selected;
      try{localStorage.setItem(key,JSON.stringify([...visible]));}catch{}
      dialog.close();dialog.remove();render();
    });save.className='primary';actions.append(save);dialog.append(actions);document.body.append(dialog);dialog.showModal();
    dialog.addEventListener('close',()=>dialog.remove(),{once:true});
  });
  window.addEventListener('planning-board-reloaded',render);
  window.addEventListener('planning-filter-change',render);
  window.addEventListener('planning-progress-updated',render);
  window.planningExcelVisible=()=>!view.hidden;
  window.planningExcelRefresh=render;
})();
