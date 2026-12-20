/* 品目ﾏｽﾀのL/R組合せを既存の計画入力へ補助表示する。単品計画の保存経路は変更しない。 */
(() => {
  'use strict';
  const form=document.getElementById('quick-plan');
  const root=document.getElementById('planning-workbench');
  if(!form||!root)return;
  const $=id=>document.getElementById(id);
  const ctx=document.body.dataset.context;
  const mode=$('editor-lr-mode'), fields=$('editor-lr-fields');
  const autoStatus=$('editor-lr-auto-status');
  let requestNo=0,searchNo=0,busy=false;
  const normalize=value=>String(value??'').normalize('NFKC').trim().replace(/\s+/g,' ');
  // 保存前の入力確認とｻｰﾊﾞｰ検証の両方を行い、番号の表記ゆれを防ぐ。
  const safe=(value,label)=>{
    if(/[\u0000-\u001f\u007f]/.test(String(value??'')))throw Error(label+'に制御文字が含まれています。');
    const text=normalize(value);
    if(/[<>"'`\\;&|\u0000-\u001f\u007f]/.test(text))throw Error(label+'に使用できない文字が含まれています。');
    return text;
  };
  // DBの400.000000は400と表示し、端数があるｻｲｸﾙは丸めずに残す。
  const compact=value=>window.PlanningNumbers?.compact(value)??String(value??'');
  function syncSameMachineQuantity() {
    const quantity=$('editor-lr-quantity');
    const automatic=mode.value==='SAME_MACHINE'&&!form.elements.namedItem('id')?.value;
    quantity.readOnly=automatic;
    $('editor-lr-quantity-hint').hidden=!automatic;
    if(automatic)quantity.value=compact(form.elements.namedItem('required_quantity')?.value||'');
    // 同一設備では品目ﾏｽﾀの長いｻｲｸﾙを自動採用し、画面の確認値とｻｰﾊﾞｰ計算を一致させる。
    const commonCycle=$('editor-lr-cycle');
    commonCycle.readOnly=mode.value==='SAME_MACHINE';
    if(commonCycle.readOnly) {
      const primary=Number(form.dataset.lrPrimaryCycle||form.elements.namedItem('cycle_seconds')?.value);
      const other=Number($('editor-lr-selected').dataset.cycle);
      commonCycle.value=primary>0&&other>0?compact(Math.max(primary,other)):'';
    }
  }
  // 同一設備では主側の納期を必ず反映する。異設備でﾁｪｯｸを外した後は現在値を残す。
  function syncDue() {
    const shared=mode.value==='SAME_MACHINE'||(mode.value==='SEPARATE_MACHINE'&&$('editor-lr-same-due').checked);
    const other=$('editor-lr-due');
    $('editor-lr-same-due-label').hidden=mode.value!=='SEPARATE_MACHINE';
    if(shared)other.value=form.elements.namedItem('due_date')?.value||'';
    // 非表示の単品欄や共通納期欄をPOSTせず、ｻｰﾊﾞｰで主側納期を正本として複製する。
    other.disabled=mode.value==='SINGLE'||shared;
    other.readOnly=shared;
  }
  async function get(action,params={}) {
    const url=new URL(ctx+'/Planning',location.origin);url.searchParams.set('action',action);
    for(const [key,value] of Object.entries(params))url.searchParams.set(key,String(value));
    const response=await fetch(url,{credentials:'same-origin',headers:{Accept:'application/json'}});
    if(response.redirected)throw Error('再ﾛｸﾞｲﾝが必要です。');
    const data=await response.json();
    if(!response.ok)throw Error(data.error||'品目を取得できません。');
    return data;
  }
  function display() {
    fields.hidden=mode.value==='SINGLE';
    $('editor-lr-separate').hidden=mode.value!=='SEPARATE_MACHINE';
    $('editor-lr-cycle-label').hidden=mode.value!=='SAME_MACHINE';
    const active=mode.value!=='SINGLE';
    for(const input of fields.querySelectorAll('input,select'))input.disabled=!active;
    $('editor-lr-warning').textContent=mode.value==='SAME_MACHINE'
      ?'同じ設備に1本の計画として登録します。必要ｼｮｯﾄ数は多い側に合わせ、余剰が出る場合は保存前に確認します。'
      :mode.value==='SEPARATE_MACHINE'
        ?'設備別に2本を同時登録します。片側の登録に失敗した場合は両方取り消されます。'
        :'';
    syncSameMachineQuantity();
    syncDue();
  }
  function selected(item,automatic=false) {
    if(!automatic)autoStatus.hidden=true;
    $('editor-lr-other-item').value=item.id;
    $('editor-lr-selected').textContent=(item.partnumber||'')+' / '+(item.productname||'')+
      '　ｻｲｸﾙ '+(item.cycle?compact(item.cycle):'未設定')+'秒・取り数 '+(item.cavity_count||'未設定');
    $('editor-lr-selected').dataset.cycle=item.cycle||'';
    $('editor-lr-selected').dataset.cavities=item.cavity_count||'';
    $('editor-lr-results').hidden=true;
    syncSameMachineQuantity();
  }
  function clearSelection() {
    $('editor-lr-other-item').value='';$('editor-lr-selected').textContent='相手品番を選択してください。';
    delete $('editor-lr-selected').dataset.cycle;
    delete $('editor-lr-selected').dataset.cavities;
    autoStatus.hidden=true;autoStatus.classList.remove('is-error');
  }
  async function selectMain(item) {
    const current=++requestNo;
    const newSelection=String(form.dataset.lrSelectedItem||'')!==String(item.id);
    form.dataset.lrSelectedItem=String(item.id);
    form.dataset.lrPrimaryCycle=item.cycle||'';
    if(newSelection)$('editor-lr-same-due').checked=false;
    clearSelection();
    // 新規計画で品目を切り替えたら、前の相手品目に入力した数量・手配No.を持ち越さない。
    if(newSelection&&!form.elements.namedItem('id')?.value) {
      for(const id of ['editor-lr-quantity','editor-lr-order-quantity','editor-lr-order','editor-lr-due','editor-lr-cycle',
        'editor-lr-other-version','editor-lr-search','editor-lr-start-date','editor-lr-start-time'])$(id).value='';
      $('editor-lr-machine').value='';
      $('editor-lr-results').replaceChildren();$('editor-lr-results').hidden=true;
    }
    mode.value='SINGLE';display();
    autoStatus.textContent='L/R組合せを確認中…';autoStatus.hidden=false;
    try {
      const pair=await get('lrPair',{id:item.id});
      if(current!==requestNo||!$('plan-editor').open||String(form.elements.namedItem('factory_part_id')?.value)!==String(item.id))return;
      if(pair.other) {
        $('editor-lr-side').value=String(pair.left_item_id)===String(item.id)?'L':'R';
        selected(pair.other,true);mode.value=pair.standard_mode;
        $('editor-lr-section').open=true;display();
        const other=(pair.other.partnumber||'')+' / '+(pair.other.productname||'');
        const method=pair.standard_mode==='SEPARATE_MACHINE'?'異なる設備':'同じ設備';
        autoStatus.textContent='L/R登録を自動反映：相手 '+other+'／初期方式 '+method;
        autoStatus.hidden=false;
      } else {autoStatus.hidden=true;$('editor-lr-section').open=false;}
    } catch(ex) {
      if(current!==requestNo||!$('plan-editor').open)return;
      autoStatus.textContent='L/R組合せを確認できません。品目を再選択してください。';
      autoStatus.classList.add('is-error');autoStatus.hidden=false;
      throw ex;
    }
  }
  window.planningLrSelectItem=selectMain;
  window.planningLrFill=async plan=>{
    const fillToken=++requestNo;searchNo++;
    form.dataset.lrSelectedItem=String(plan.factory_part_id||'');
    form.dataset.lrPrimaryCycle='';
    $('editor-lr-same-due').checked=false;
    mode.value='SINGLE';clearSelection();
    $('editor-lr-other-version').value='';
    for(const id of ['editor-lr-search','editor-lr-quantity','editor-lr-order-quantity','editor-lr-order','editor-lr-due',
      'editor-lr-cycle','editor-lr-start-date','editor-lr-start-time'])$(id).value='';
    $('editor-lr-results').hidden=true;
    const machine=$('editor-lr-machine');machine.replaceChildren(new Option('設備を選択',''));
    for(const item of window.planningMachineOptions?.()||[])machine.append(new Option(
      window.PlanningLabels?.machineLabel?.(item)||item.code,item.code));
    display();
    if(plan.lr_set_id) {
      $('editor-save').disabled=true;
      try {
        // 保存済み共通ｻｲｸﾙではなく、左右の品目ﾏｽﾀ値で採用値を再表示する。
        const mainItem=await get('item',{id:plan.factory_part_id});
        if(fillToken!==requestNo)return;
        form.dataset.lrPrimaryCycle=mainItem.cycle||'';
        const set=await get('lrSet',{id:plan.id});
        if(fillToken!==requestNo)return;
        const primary=set.sides?.find(side=>String(side.plan_id)===String(plan.id)&&
          String(side.item_id)===String(plan.factory_part_id));
        const other=set.sides?.find(side=>side.side!==primary?.side);
        mode.value=primary?.mode||'SINGLE';
        if(primary)$('editor-lr-side').value=primary.side;
        if(other) {
          const otherItem=await get('item',{id:other.item_id});
          if(fillToken!==requestNo)return;
          selected(otherItem);
          $('editor-lr-quantity').value=compact(other.required_quantity||'');
          $('editor-lr-order-quantity').value=compact(other.order_quantity||'');
          $('editor-lr-order').value=other.order_no||'';
          $('editor-lr-due').value=other.due_date||'';
          $('editor-lr-due').dispatchEvent(new Event('input',{bubbles:true}));
          $('editor-lr-same-due').checked=mode.value==='SEPARATE_MACHINE'&&
            !!other.due_date&&other.due_date===form.elements.namedItem('due_date')?.value;
        }
        if(set.otherPlan) {
          $('editor-lr-other-version').value=set.otherPlan.version||'';
          $('editor-lr-machine').value=set.otherPlan.machine_code||'';
          $('editor-lr-start-date').value=set.otherPlan.start_date||'';
          $('editor-lr-start-time').value=String(set.otherPlan.start_time||'').slice(0,5);
        }
        $('editor-lr-cycle').value=compact(plan.cycle_seconds||'');
        $('editor-lr-section').open=true;
        display();
        $('editor-lr-warning').textContent='保存済みL/Rｾｯﾄ。左右の変更は保存前にまとめて差分確認します。';
        $('editor-save').disabled=false;
      } catch(ex) {$('editor-lr-warning').textContent=ex.message+'。再読込してから編集してください。';}
    }
  };
  mode.addEventListener('change',display);
  $('editor-lr-same-due').addEventListener('change',syncDue);
  form.addEventListener('input',event=>{if(event.target.name==='due_date')syncDue();});
  form.addEventListener('change',event=>{if(event.target.name==='due_date')syncDue();});
  // 新規の同一設備計画では、03「必要個数」の変更を相手側へ即時反映する。
  form.addEventListener('input',event=>{if(['required_quantity','cycle_seconds'].includes(event.target.name))syncSameMachineQuantity();});
  form.addEventListener('change',event=>{if(['required_quantity','cycle_seconds'].includes(event.target.name))syncSameMachineQuantity();});
  // 相手品番は現在の工場・区分に限定された既存検索APIから選択する。
  $('editor-lr-search').addEventListener('input',async event=>{
    const token=++searchNo;
    clearSelection();
    const list=$('editor-lr-results');list.replaceChildren();list.hidden=true;
    try {
      const q=safe(event.target.value,'検索条件');
      if(q.length<2)return;
      const rows=await get('items',{q});if(token!==searchNo)return;
      const current=String(form.elements.namedItem('factory_part_id')?.value||'');
      for(const item of rows.filter(row=>String(row.id)!==current)) {
        const option=new Option((item.partnumber||'')+' / '+(item.productname||''),item.id);
        list.append(option);
      }
      list.selectedIndex=-1;list.hidden=!list.options.length;
    } catch(ex) {$('editor-lr-selected').textContent=ex.message;}
  });
  $('editor-lr-results').addEventListener('change',async event=>{
    if(!event.target.value)return;
    try {selected(await get('item',{id:event.target.value}));}
    catch(ex) {$('editor-lr-selected').textContent=ex.message;}
  });
  // L/Rは通常の差分確認ﾀﾞｲｱﾛｸﾞと確定ﾎﾞﾀﾝを再利用する。
  form.addEventListener('submit',async event=>{
    if(mode.value==='SINGLE')return;
    event.preventDefault();event.stopImmediatePropagation();
    if(busy)return;
    busy=true;
    const button=$('editor-save'),text=button.textContent;
    button.disabled=true;button.textContent='L/Rの変更内容を確認中…';
    try {
      syncSameMachineQuantity();
      const raw=Object.fromEntries(new FormData(form));
      if(!raw.factory_part_id||!raw.lrOtherItem)throw Error('L側・R側の品番を選択してください。');
      if(!/^\d+$/.test(String(raw.lrOtherQuantity||''))||Number(raw.lrOtherQuantity)<=0)
        throw Error('相手品番の必要個数は正の整数で入力してください。');
      if(raw.lrOtherOrderQuantity&&!/^\d+$/.test(String(raw.lrOtherOrderQuantity)))
        throw Error('相手品番の手配個数は0以上の整数で入力してください。');
      raw.lrOtherOrder=safe(raw.lrOtherOrder,'相手品番の手配No.');
      if(mode.value==='SEPARATE_MACHINE'&&!raw.lrOtherMachine)throw Error('相手品番の設備を選択してください。');
      if(mode.value==='SEPARATE_MACHINE'){
        // 異設備方式の誤選択を保存前に知らせる。最終判定はｻｰﾊﾞｰでも行う。
        const machineCode=value=>String(value||'').replace(/[－\s-]/g,'').toUpperCase();
        if(machineCode(raw.lrOtherMachine)===machineCode(raw.machine_code))
          throw Error('相手品番には異なる設備を選択してください。同じ設備なら「L/Rｾｯﾄ・同一設備」を選択してください。');
      }
      raw.action='lrSave';
      const response=await fetch(ctx+'/Planning',{method:'POST',credentials:'same-origin',
        headers:{Accept:'application/json','X-CSRF-Token':root.dataset.csrf},body:new URLSearchParams(raw)});
      if(response.redirected)throw Error('再ﾛｸﾞｲﾝが必要です。');
      const result=await response.json();
      if(!response.ok)throw Error(result.error||'L/Rの計画を確認できません。');
      window.planningExternalPreview?.(result);
    } catch(ex) {window.PlanningAlert.render($('editor-alert'),ex.message,{dismissible:true});}
    finally {busy=false;button.disabled=false;button.textContent=text;}
  },true);
  display();
})();
