/* 管理設定の設備順。既存Planning APIで工場別設定のみを保存する。 */
(() => {
  'use strict';
  const root=document.getElementById('admin-machine-order');if(!root)return;
  const list=document.getElementById('admin-machine-order-list');
  const message=document.getElementById('admin-machine-order-message');
  const base=document.body.dataset.context||'';
  const url=base+'/Planning';
  let machines=[];
  let dragging=null;
  // 画面上で順序を動かした直後も、保存前の順位を左側へ表示する。
  const renumber=()=>{[...list.querySelectorAll('.admin-machine-row')].forEach((row,index)=>{
    row.querySelector('.admin-machine-rank').textContent=String(index+1);
  });};
  async function request(action,payload){
    const options={credentials:'same-origin',headers:{Accept:'application/json'}};
    if(payload){options.method='POST';options.headers['X-CSRF-Token']=root.dataset.csrf;
      options.body=new URLSearchParams({action,...payload});}
    const response=await fetch(url+'?action='+encodeURIComponent(action),options);
    if(response.redirected)throw Error('ﾛｸﾞｲﾝし直してください。');
    if(!response.ok)throw Error('設備順を取得・保存できません。');
    return response.json();
  }
  function draw(ranks){
    list.replaceChildren();
    for(const machine of [...machines].sort((a,b)=>(ranks[a.code]??Number.MAX_SAFE_INTEGER)-(ranks[b.code]??Number.MAX_SAFE_INTEGER)
        ||String(a.code).localeCompare(String(b.code),'ja',{numeric:true}))){
      const row=document.createElement('div');row.className='admin-machine-row';row.dataset.id=machine.id;
      // 設備名や順位を誤って選択しないよう、移動専用つまみを独立した先頭列に置く。
      const move=document.createElement('button');move.type='button';move.className='admin-machine-drag-handle';move.textContent='⠿';
      move.draggable=true;move.setAttribute('aria-label',machine.code+'をﾄﾞﾗｯｸﾞして移動');move.title=move.getAttribute('aria-label');row.append(move);
      const rank=document.createElement('span');rank.className='admin-machine-rank';row.append(rank);
      const label=document.createElement('strong');label.textContent=machine.label||machine.code;row.append(label);
      move.addEventListener('dragstart',event=>{dragging=row;row.classList.add('is-moving');
        event.dataTransfer.effectAllowed='move';event.dataTransfer.setData('text/plain',String(machine.id));});
      move.addEventListener('dragend',()=>{dragging=null;list.querySelectorAll('.admin-machine-row').forEach(item=>item.classList.remove('is-moving','is-move-target'));});
      row.addEventListener('dragover',event=>{if(!dragging||dragging===row)return;event.preventDefault();
        event.dataTransfer.dropEffect='move';row.classList.add('is-move-target');});
      row.addEventListener('dragleave',()=>row.classList.remove('is-move-target'));
      row.addEventListener('drop',event=>{if(!dragging||dragging===row)return;event.preventDefault();
        const before=event.clientY<row.getBoundingClientRect().top+row.offsetHeight/2;
        list.insertBefore(dragging,before?row:row.nextSibling);dragging=null;renumber();
        list.querySelectorAll('.admin-machine-row').forEach(item=>item.classList.remove('is-moving','is-move-target'));
        message.textContent='並び順を変更しました。保存すると反映されます。';});
      list.append(row);
    }
    if(!machines.length)list.textContent='登録済み設備はありません。';
    else renumber();
  }
  async function load(){try{const catalog=await request('catalog');machines=catalog.machines||[];draw(catalog.viewSettings?.machineRanks||{});}
    catch(error){message.textContent=error.message;list.textContent='設備順を表示できません。';}}
  document.getElementById('admin-machine-order-save').addEventListener('click',async()=>{
    try{const ids=[...list.children].filter(row=>row.dataset.id).map(row=>row.dataset.id);
      const settings=await request('machineOrderSave',{machineIds:JSON.stringify(ids)});draw(settings.machineRanks||{});message.textContent='この工場の設備順を保存しました。';}
    catch(error){message.textContent=error.message;}
  });
  document.getElementById('admin-machine-order-reset').addEventListener('click',async()=>{
    if(!confirm('この工場の設備順を標準順へ戻しますか？'))return;
    try{const settings=await request('machineOrderReset',{});draw(settings.machineRanks||{});message.textContent='標準順へ戻しました。';}
    catch(error){message.textContent=error.message;}
  });
  load();
})();
