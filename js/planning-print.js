/* 印刷期間・用紙・形式を選ぶ。通常画面の折りたたみや検索入力は変更しない。 */
(() => {
  'use strict';
  const route = document.body.dataset.context + '/PlanningPrint';
  const board = document.getElementById('planning-workbench');
  const daily = document.getElementById('daily-board');
  if (!board && !daily) return;
  // 作業表の上部「印刷」は現在の表示DOMを使う。日付取得中の制御は作業表側へ任せる。
  if (daily) return;
  const trigger = document.querySelector('[data-print]');
  if (!trigger) return;
  const settingsKey='planning-print-v1:'+document.body.dataset.factory+':'+board.dataset.user;
  const dialog = document.createElement('dialog');
  dialog.className = 'planning-print-dialog';
  dialog.setAttribute('aria-labelledby','planning-print-title');
  dialog.innerHTML = `<form method="dialog"><h2 id="planning-print-title">印刷設定</h2>
    <label>開始日<input name="from" type="date" required></label>
    <label>期間<select name="days"><option value="1">1日</option><option value="7" selected>7日</option><option value="14">14日</option><option value="custom">任意期間</option><option value="all">全期間（Excel形式）</option></select></label>
    <label class="print-custom-end" hidden>終了日<input name="to" type="date"></label>
    <label>絞り込み<select name="filter"><option value="apply">現在の検索条件を適用</option><option value="none">検索条件を解除</option></select></label>
    <label>形式<select name="layout"><option value="daily">1日1ﾍﾟｰｼﾞ</option><option value="week">1週間を1枚</option></select></label>
    <label>用紙<select name="paper"><option value="A3">A3横</option><option value="A4">A4横</option></select></label>
    <label>展開範囲<select name="expand"><option value="all">全工程を展開</option><option value="group">ｸﾞﾙｰﾌﾟ概要＋全工程</option><option value="current">現在の表示のまま</option></select></label>
    <label>色<select name="color"><option value="color">ｶﾗｰ</option><option value="mono">白黒</option></select></label>
    <details><summary>印刷項目を選択</summary><div class="print-field-grid">
      <label><input type="checkbox" data-print-field="order" checked>手配番号</label>
      <label><input type="checkbox" data-print-field="due" checked>納期</label>
      <label><input type="checkbox" data-print-field="quantity" checked>必要数量</label>
      <label><input type="checkbox" data-print-field="molding" checked>成形条件</label>
      <label><input type="checkbox" data-print-field="hours" checked>生産時間</label>
      <label><input type="checkbox" data-print-field="progress" checked>達成率</label>
      <label><input type="checkbox" data-print-field="status" checked>作業状態</label>
      <label><input type="checkbox" data-print-field="remarks" checked>備考</label>
      <label><input type="checkbox" data-print-field="worker" checked>作業者</label>
      <label><input type="checkbox" data-print-field="notes" checked>作業・注意事項</label>
      <label><input type="checkbox" data-print-field="now" checked>現在時刻線</label>
    </div></details>
    <p>印刷だけの設定です。画面の折りたたみ状態は保持します。</p>
    <div class="print-dialog-actions"><button value="cancel" type="submit">戻る</button><button id="planning-print-preview" type="button">ﾌﾟﾚﾋﾞｭｰ</button></div></form>`;
  document.body.append(dialog);
  const get = name => dialog.querySelector(`[name=${name}]`);
  const syncRange=()=>{
    dialog.querySelector('.print-custom-end').hidden=get('days').value!=='custom';
    get('to').required=get('days').value==='custom';
  };
  get('days').addEventListener('change',syncRange);
  trigger.addEventListener('click', event => {
    event.stopImmediatePropagation();
    const current = (board ? document.getElementById('gantt-current-date') : document.getElementById('daily-date'))?.value;
    get('from').value = current || new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Tokyo'}).format(new Date());
    get('days').value = daily ? '1' : '7';
    get('to').value=get('from').value;
    get('layout').value = daily ? 'daily' : 'week';
    get('paper').value = 'A3';
    get('expand').value='all';
    try {
      const saved=JSON.parse(localStorage.getItem(settingsKey)||'null');
      if(saved){for(const [name,value] of Object.entries(saved)){
        if(name==='fields')for(const input of dialog.querySelectorAll('[data-print-field]'))input.checked=value.includes(input.dataset.printField);
        else if(get(name))get(name).value=value;
      }}else dialog.querySelector('[data-print-field="remarks"]').checked=document.getElementById('gantt-show-remarks')?.checked!==false;
    }catch{}
    syncRange();dialog.showModal();
  }, true);
  dialog.querySelector('#planning-print-preview').addEventListener('click', () => {
    if (!get('from').reportValidity()) return;
    if(get('days').value==='custom'&&!get('to').reportValidity())return;
    const query = new URLSearchParams({from:get('from').value,days:get('days').value,
      layout:get('layout').value,paper:get('paper').value,view:window.planningExcelVisible?.()?'excel':board?'plans':'daily',
      expand:get('expand').value,color:get('color').value});
    if(get('days').value==='custom')query.set('to',get('to').value);
    const fields=[...dialog.querySelectorAll('[data-print-field]:checked')].map(input=>input.dataset.printField);
    query.set('fields',fields.join(','));
    try{localStorage.setItem(settingsKey,JSON.stringify({days:get('days').value,layout:get('layout').value,
      paper:get('paper').value,expand:get('expand').value,color:get('color').value,fields}));}catch{}
    if (board) {
      if(window.planningExcelVisible?.()){
        // Excel形式の列表示と列幅を印刷へ渡す。印刷画面だけで列が復活しないようにする。
        const factory=document.body.dataset.factory||'', user=board.dataset.user||'';
        try{
          const selected=JSON.parse(localStorage.getItem('planning-excel-columns-v1:'+factory+':'+user)||'null');
          if(Array.isArray(selected))query.set('excelColumns',selected.join(','));
          const widths=JSON.parse(localStorage.getItem('planning-excel-widths-v1:'+factory+':'+user)||'null');
          if(widths&&typeof widths==='object')query.set('excelWidths',Object.entries(widths)
            .filter(([key,value])=>/^[a-z_]+$/.test(key)&&Number.isFinite(Number(value)))
            .map(([key,value])=>key+':'+Math.round(Number(value))).join(','));
        }catch{}
      }
      const machine=get('filter').value==='apply'?document.getElementById('board-machine')?.value || '':'';
      const search=get('filter').value==='apply'?board.querySelector('[name=q]')?.value || '':'';
      const status=get('filter').value==='apply'?board.querySelector('[name=status]')?.value || '':'';
      if (machine) query.set('machine',machine);
      if (search.trim()) query.set('q',search.trim());
      if (status) query.set('status',status);
      const current=get('expand').value==='current';
      const visible=window.planningAllVisible?.()||[];
      const ids=current
        ? new Set([...board.querySelectorAll(window.planningExcelVisible?.()?'#planning-excel-table tr[data-plan-id]':'#gantt [data-plan-id]')]
          .filter(node=>node.getClientRects().length>0&&!node.closest('[hidden]'))
          .map(node=>node.dataset.planId).filter(Boolean))
        : new Set(visible.map(plan=>String(plan.id)));
      // 任意期間・全期間では画面に描画されたIDを送らず、DB全件から取得する。
      if(get('filter').value==='apply'&&!['custom','all'].includes(get('days').value))
        query.set('ids',[...ids].join(','));
    }
    // POSTで長い対象ID一覧を送り、URL長制限による計画の欠落を防ぐ。
    const form=document.createElement('form');form.method='post';form.action=route;form.target='_blank';form.hidden=true;
    const csrf=document.createElement('input');csrf.name='csrf';csrf.value=board?.dataset.csrf||daily?.dataset.csrf||'';form.append(csrf);
    for(const [name,value] of query){const input=document.createElement('input');input.name=name;input.value=value;form.append(input);}
    document.body.append(form);form.submit();setTimeout(()=>form.remove(),1000);
    dialog.close();
  });
})();
