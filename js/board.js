(() => {
  'use strict';
  const context=document.body.dataset.context, grid=document.getElementById('board-grid');
  const message=document.getElementById('board-message'), scroll=document.querySelector('.board-scroll');
  const factories={shiga:'滋賀・樹脂',shiga_rubber:'滋賀・ｺﾞﾑ',yamaguchi:'山口'};
  // すべての設備と計画段をスクロールなしで表示するため、画面高から1段の高さを決める。
  let selectedDate=null, signature='', data=null, resizeFrame=0;
  const tokyo=()=>new Date().toLocaleString('sv-SE',{timeZone:'Asia/Tokyo'});
  function today(){const now=tokyo(),d=new Date(`${now.slice(0,10)}T00:00:00Z`);if(now.slice(11,16)<'08:30')d.setUTCDate(d.getUTCDate()-1);return d.toISOString().slice(0,10)}
  function shift(date,days){const d=new Date(`${date}T00:00:00Z`);d.setUTCDate(d.getUTCDate()+days);return d.toISOString().slice(0,10)}
  function el(tag,klass,value){const node=document.createElement(tag);node.className=klass;node.textContent=value;return node}
  function render(result){
    const base=Date.parse(`${result.date}T08:30:00+09:00`),now=Date.now();
    grid.replaceChildren();const hours=el('div','board-hours','');
    hours.append(el('div','board-hours-machine','設備'),el('div','board-hours-quantity','必要個数'),el('div','board-hours-due','納期'));
    for(let i=0;i<24;i++)hours.append(el('span','',`${String((8+Math.floor((30+i*60)/60))%24).padStart(2,'0')}:30`));
    grid.append(hours);
    const assignments=new Map(),plansByMachine=new Map();
    for(const a of result.assignments||[]){if(!assignments.has(a.planId))assignments.set(a.planId,[]);assignments.get(a.planId).push(a)}
    for(const p of result.plans){if(!plansByMachine.has(p.machine))plansByMachine.set(p.machine,[]);plansByMachine.get(p.machine).push(p)}
    const showEmpty=document.getElementById('board-show-empty').checked;
    const visible=result.machines.map(machine=>({machine,plans:plansByMachine.get(machine.code)||[]})).filter(entry=>entry.plans.length||showEmpty);
    const lanes=visible.reduce((sum,entry)=>sum+Math.max(1,entry.plans.length),0);
    const count=visible.reduce((sum,entry)=>sum+entry.plans.length,0);
    message.textContent=count?'':'表示日の予定はありません。';
    // 初回描画・全画面切替直後にも実際の表示領域から再計算し、末尾設備を隠さない。
    const available=Math.max(1,scroll.getBoundingClientRect().height-hours.getBoundingClientRect().height-2);
    const laneHeight=lanes?available/lanes:available;
    grid.style.setProperty('--board-lane-height',`${laneHeight}px`);
    grid.classList.toggle('board-compact',laneHeight<42);
    grid.classList.toggle('board-tight',laneHeight<28);
    for(const {machine,plans} of visible){
      const row=el('div','board-row',''),track=el('div','board-track','');
      const quantities=el('div','board-quantities',''),dueDates=el('div','board-due-dates','');
      // 同一設備に複数計画があるときは各計画を1段とし、左列と時間軸を同じ高さにする。
      const rowHeight=Math.max(1,plans.length)*laneHeight;
      row.style.height=`${rowHeight}px`;
      track.style.minHeight=`${rowHeight}px`;
      row.append(el('div','board-machine',machine.label||machine.code));
      for(const [lane,p] of plans.entries()){
        quantities.append(el('div','board-detail board-detail-quantity',p.quantity?Number(p.quantity).toLocaleString('ja-JP'):'未設定'));
        dueDates.append(el('div','board-detail board-detail-due',p.due||'未設定'));
        const start=Date.parse(`${p.start}+09:00`),end=Date.parse(`${p.end}+09:00`);
        const left=Math.max(0,(start-base)/60000),right=Math.min(1440,(end-base)/60000);
        if(right<=left)continue;
        const bar=el('div','board-bar',''),inset=Math.min(3,laneHeight/8);
        const barHeight=Math.min(72,Math.max(1,laneHeight-2*inset));
        bar.style.left=`${left/14.4}%`;bar.style.width=`${Math.max(0.2,(right-left)/14.4)}%`;
        bar.style.top=`${lane*laneHeight+(laneHeight-barHeight)/2}px`;bar.style.height=`${barHeight}px`;
        if(p.due&&p.due<tokyo().slice(0,10)&&!/完了/.test(p.status))bar.classList.add('is-late');
        else if(start>now&&start-now<=7200000)bar.classList.add('is-soon');
        const info=[p.quantity&&`必要 ${Number(p.quantity).toLocaleString('ja-JP')}`,p.due&&`納期 ${p.due}`,p.status].filter(Boolean).join(' ／ ');
        bar.append(el('strong','board-plan-name',p.name||'品名未設定'),el('span','board-plan-info',info));
        const assigned=assignments.get(p.id)||[];
        const workers=assigned.filter(a=>a.category==='WORKER').map(a=>a.label);
        const notes=assigned.filter(a=>a.category!=='WORKER').map(a=>a.label);
        // 狭い行でも両方読めるよう、登録済みの作業者と注意事項は同じ行にまとめる。
        const assignmentText=[workers.length&&`作業者 ${workers.join('・')}`,notes.length&&`作業・注意 ${notes.join('・')}`].filter(Boolean).join(' ／ ');
        if(assignmentText)bar.append(el('span','board-assignment',assignmentText));
        bar.title=[p.name,info,...assigned.map(a=>a.label),`${p.start} ～ ${p.end}`].filter(Boolean).join('\n');track.append(bar);
      }
      const position=(now-base)/60000;
      if(position>=0&&position<1440){const line=el('div','board-now','');line.style.left=`${position/14.4}%`;track.append(line)}
      row.append(quantities,dueDates,track);grid.append(row);
    }
    document.getElementById('board-factory').textContent=factories[result.factory]||result.factory;
    document.getElementById('board-date').textContent=result.date;
    document.getElementById('board-count').textContent=`${count}件／${grid.querySelectorAll('.board-row').length}設備`;
    message.textContent=count?'':'表示日の予定はありません。';
  }
  async function refresh(){
    try{
      const response=await fetch(`${context}/Board?action=data&date=${selectedDate||today()}`,{cache:'no-store'});
      if(!response.ok)throw Error('取得失敗');
      const next=await response.json(),key=JSON.stringify([next.date,next.machines,next.plans,next.assignments]);
      data=next;if(key!==signature){render(next);signature=key}
      document.getElementById('board-updated').textContent=`最終取得 ${new Date().toLocaleTimeString('ja-JP',{timeZone:'Asia/Tokyo'})}`;
      if(next.plans.length)message.textContent='';
    }catch(error){message.textContent='更新停止中。接続を確認しています。'}
  }
  document.getElementById('board-show-empty').addEventListener('change',()=>{if(data)render(data)});
  for(const [id,offset] of [['board-prev',-1],['board-next',1]])document.getElementById(id).addEventListener('click',()=>{selectedDate=shift(selectedDate||today(),offset);signature='';refresh()});
  document.getElementById('board-today').addEventListener('click',()=>{selectedDate=null;signature='';refresh()});
  document.getElementById('board-fullscreen').addEventListener('click',()=>{if(document.fullscreenElement)document.exitFullscreen();else document.documentElement.requestFullscreen()});
  // 画面回転・全画面切替時も表示領域を再計測し、余白や見切れを残さない。
  const fit=()=>{if(data){cancelAnimationFrame(resizeFrame);resizeFrame=requestAnimationFrame(()=>render(data))}};
  window.addEventListener('resize',fit);
  new ResizeObserver(fit).observe(scroll);
  refresh();setInterval(refresh,30000);
})();
