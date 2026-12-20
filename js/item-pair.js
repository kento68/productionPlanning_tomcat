/* 品目編集画面のL/R組合せ。候補は同じ工場・区分だけを表示し、保存時はServletでも再確認する。 */
(() => {
  'use strict';
  const form=document.getElementById('item-pair-form');
  if(!form)return;
  const $=id=>document.getElementById(id);
  const search=$('item-pair-search'),choices=$('item-pair-candidates'),partner=$('item-pair-partner');
  const side=$('item-pair-side'),mode=$('item-pair-mode'),status=$('item-pair-search-status');
  const validation=$('item-pair-validation');
  const own={id:form.dataset.itemId,partnumber:form.dataset.itemNumber||'',productname:form.dataset.itemName||'',
    cycle:form.dataset.itemCycle||'',cavities:form.dataset.itemCavities||''};
  let selected=partner.value ? {id:partner.value,partnumber:form.dataset.partnerNumber||'',
    productname:form.dataset.partnerName||'',cycle:form.dataset.partnerCycle||'',cavities:form.dataset.partnerCavities||''} : null;
  let timer=null,requestNo=0;
  const label=item=>item ? [item.partnumber,item.productname].filter(Boolean).join(' / ') : '品番を選択してください';
  const modeText=()=>mode.value==='SEPARATE_MACHINE'
    ?'別々の設備でL側とR側の計画を2本作成します。工程表で設備・日時を指定できます。'
    :'同じ設備にL側とR側をまとめ、計画を1本作成します。';

  // 左右を入れ替えた結果を常に表示し、IDだけで相手を判断させない。
  function preview() {
    const left=side.value==='L'?own:selected,right=side.value==='L'?selected:own;
    $('item-pair-preview-left').textContent=label(left);
    $('item-pair-preview-right').textContent=label(right);
    $('item-pair-preview-mode').textContent=modeText();
    $('item-pair-mode-help').textContent=modeText();
  }
  function clearValidation() {validation.textContent='';validation.hidden=true;}
  // 組合せ登録後の計画で工数を計算できるよう、左右両方の保存済みﾏｽﾀ必須項目を確認する。
  function missingFields(item) {
    const missing=[];
    if(!normalize(item.partnumber))missing.push('品番');
    if(!normalize(item.productname))missing.push('品名');
    const cycle=Number(item.cycle),cavities=Number(item.cavities);
    if(!Number.isFinite(cycle)||cycle<=0)missing.push('ｻｲｸﾙ（秒）');
    if(!Number.isInteger(cavities)||cavities<=0)missing.push('取り数');
    return missing;
  }
  function clearPartner(message) {
    selected=null;partner.value='';
    choices.replaceChildren(new Option('検索して選択',''));
    status.textContent=message;
    clearValidation();
    preview();
  }
  function normalize(value) {
    // 全角英数字と空白を整理し、品番検索の表記ゆれを減らす。
    return String(value||'').replace(/[！-～]/g,c=>String.fromCharCode(c.charCodeAt(0)-0xFEE0))
      .replace(/　/g,' ').trim().replace(/ +/g,' ');
  }
  side.addEventListener('change',()=>{clearValidation();preview();});
  mode.addEventListener('change',()=>{clearValidation();preview();});
  preview();

  search.addEventListener('input',()=>{
    const current=++requestNo;
    clearTimeout(timer);
    const term=normalize(search.value);
    clearPartner(term.length<2?'品番・品名を2文字以上入力してください。':'検索中…');
    if(term.length<2)return;
    timer=setTimeout(async()=>{
      try {
        const url=document.body.dataset.context+'/Items?format=pairCandidates&q='+encodeURIComponent(term);
        const response=await fetch(url,{credentials:'same-origin',cache:'no-store'});
        if(!response.ok)throw Error('候補を取得できません。');
        const rows=await response.json();
        if(current!==requestNo)return;
        choices.replaceChildren(new Option('相手品番を選択',''));
        for(const row of rows)if(String(row.id)!==own.id) {
          const option=new Option(`${row.partnumber||''} / ${row.productname||''}（ID ${row.id}）`,row.id);
          option.dataset.number=row.partnumber||'';option.dataset.name=row.productname||'';
          option.dataset.cycle=row.cycle||'';option.dataset.cavities=row.cavity_count||'';
          choices.add(option);
        }
        status.textContent=choices.options.length===1?'該当する品番はありません。':`${choices.options.length-1}件の候補から選択してください。`;
      } catch(ex) {
        if(current!==requestNo)return;
        choices.replaceChildren(new Option('候補を取得できません',''));
        status.textContent=ex.message;
      }
    },220);
  });
  choices.addEventListener('change',()=>{
    const option=choices.selectedOptions[0];
    selected=option?.value ? {id:option.value,partnumber:option.dataset.number||'',productname:option.dataset.name||'',
      cycle:option.dataset.cycle||'',cavities:option.dataset.cavities||''} : null;
    partner.value=selected?.id||'';
    status.textContent=selected?'相手品番を選択しました。左右と成形方式を確認してください。':'相手品番を選択してください。';
    clearValidation();
    preview();
  });
  form.addEventListener('submit',event=>{
    const errors=[];
    if(!['L','R'].includes(side.value))errors.push('この品番の側を選択してください。');
    if(!selected)errors.push('相手品番を選択してください。');
    else if(selected.id===own.id)errors.push('現在の品番とは別の相手品番を選択してください。');
    if(!['SAME_MACHINE','SEPARATE_MACHINE'].includes(mode.value))errors.push('計画時の初期方式を選択してください。');
    const ownMissing=missingFields(own);
    if(ownMissing.length)errors.push('この品番の必須項目：'+ownMissing.join('・')+'。');
    let partnerMissing=[];
    if(selected) {
      partnerMissing=missingFields(selected);
      if(partnerMissing.length)errors.push('相手品番の必須項目：'+partnerMissing.join('・')+'。');
    }
    if(errors.length) {
      event.preventDefault();
      validation.textContent=errors.join(' ')+(ownMissing.length||partnerMissing.length?'品目ﾏｽﾀを保存・修正してから登録してください。':'');
      validation.hidden=false;validation.scrollIntoView({block:'nearest'});
      if(!selected)search.focus();
      return;
    }
    const left=side.value==='L'?own:selected,right=side.value==='L'?selected:own;
    // 確定前に品番・品名・設備方式を読み上げ、左右の取り違えを防ぐ。
    if(!confirm(`L側：${label(left)}\nR側：${label(right)}\n${modeText()}\n\nこの組合せを保存しますか？`))event.preventDefault();
  });
})();
