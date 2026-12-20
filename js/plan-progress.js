/*
 * 工程表の実績達成率。樹脂・ｺﾞﾑ日報との照合済み数量を読取APIから取得する。
 * 手配No.が空白の計画は表示対象外。ｻｰﾊﾞｰ側も手配番号完全一致だけを照合する。
 * 計画の更新・日報の同期・業務ﾃﾞｰﾀの変更はこのｽｸﾘﾌﾟﾄでは実行しない。
 */
(() => {
  'use strict';
  if (!document.getElementById('planning-workbench')) return;
  const ctx = document.body.dataset.context;
  let records = new Map(), phase = 'loading', requestInFlight = null, rerun = false;
  const number = n => Number(n || 0).toLocaleString('ja-JP', {maximumFractionDigits:2});
  window.planningProgressFor = (planId, orderNo) => {
    // 未入力、空白のみ、付帯作業は参照しない。表示上の推測で照合しない。
    const key = String(orderNo || '').trim();
    if (!key || /^0+$/.test(key)) return null;
    if (phase === 'loading') return {state:'loading'};
    if (phase === 'error') return {state:'error'};
    const p = records.get(String(planId));
    if (!p || String(p.order_no || '').trim() !== key || String(p.comparison_enabled) !== '1')
      return {state:'unavailable'};
    const duplicate = Number(p.order_plan_count || 0) > 1;
    const mismatch = Number(p.part_mismatch_count || 0);
    const sync = p.last_sync_at || '';
    const details = {duplicate, mismatch, sync, linked: Number(p.linked_count || 0), matching: Number(p.matching_actual_count || 0)};
    if (!details.linked) return {...details, state: duplicate ? 'duplicate' : details.matching ? 'unmatched' : sync ? 'no-actual' : 'not-synced'};
    const required = Number(p.required_quantity || 0), good = Number(p.good_qty || 0);
    if (!Number.isFinite(required) || required <= 0) return {...details,state:'no-quantity'};
    if (!Number.isFinite(good) || good < 0) return {state:'error'};
    return {...details,state:'ready', required, good, percent:good / required * 100, complete:good >= required && p.status !== '完了'};
  };
  window.planningProgressNode = (id, orderNo, style) => {
    const result = window.planningProgressFor(id, orderNo);
    if (!result) return null;
    const wrapper = document.createElement('span');
    wrapper.className = 'plan-progress ' + (style || '');
    const value = document.createElement('strong');
    if (result.state === 'ready') {
      value.textContent = result.percent.toFixed(1) + '%';
      const bar = document.createElement('span'); bar.className = 'plan-progress-track';
      bar.setAttribute('role', 'progressbar');
      bar.setAttribute('aria-valuemin','0'); bar.setAttribute('aria-valuemax','100');
      bar.setAttribute('aria-valuenow',String(Math.min(100,Math.max(0,result.percent))));
      bar.setAttribute('aria-label','良品実績の達成率');
      const fill = document.createElement('span'); fill.className = 'plan-progress-fill';
      fill.style.width = Math.min(100, Math.max(0, result.percent)) + '%';
      bar.append(fill); wrapper.append(value,bar);
      wrapper.title = '良品 ' + number(result.good) + ' / 必要数 ' + number(result.required) + ' / 達成率 ' + value.textContent;
      if (result.complete) {wrapper.classList.add('plan-progress-complete'); wrapper.title += ' / 完了候補（自動完了なし）'; if (!result.duplicate && !result.mismatch) {const label=document.createElement('small'); label.textContent='✓ 完了候補'; wrapper.append(label);} else {value.textContent += ' ✓';}}
      if (result.duplicate || result.mismatch) { const label=document.createElement('small'); label.className='plan-progress-warning'; label.textContent='⚠ '+[result.duplicate?'番号重複':'',result.mismatch?'品番相違':''].filter(Boolean).join(' / '); wrapper.append(label); }
      if (result.mismatch) wrapper.title += ' / 品番相違 '+result.mismatch+'件（手配No.一致のため集計）';
    } else {
      value.textContent = ({'loading':'取得中…','error':'取得失敗','unavailable':'実績未照合','no-quantity':'数量未設定','duplicate':'⚠ 番号重複','unmatched':'⚠ 未照合','no-actual':'実績なし','not-synced':'同期未確認'})[result.state] || '実績未取得';
      wrapper.classList.add('plan-progress-' + result.state);
      wrapper.append(value); wrapper.title = '手配No.は登録されていますが達成率を算出できません。';
    }
    if (result.sync !== undefined) wrapper.title += ' / 最終成功同期：' + (result.sync || '未確認') + ' / 照合 '+(result.linked||0)+'件（同番号実績 '+(result.matching||0)+'件）';
    return wrapper;
  };
  async function reload() {
    if (requestInFlight) { rerun = true; return requestInFlight; }
    requestInFlight = (async () => {
      try {
        const response = await fetch(ctx + '/Actuals?action=progress', {
          credentials:'same-origin',headers:{Accept:'application/json'}
        });
        if (response.redirected) throw Error('ﾛｸﾞｲﾝ期限切れ');
        const list = await response.json();
        if (!response.ok || !Array.isArray(list)) throw Error(list?.error || '実績を取得できません');
        records = new Map(list.filter(x => x && x.plan_id != null).map(x => [String(x.plan_id), x]));
        phase = 'ready';
      } catch(error) {
        records.clear(); phase = 'error';
        console.warn('生産実績の取得に失敗しました', error);
      }
      window.dispatchEvent(new Event('planning-progress-updated'));
    })();
    try { await requestInFlight; }
    finally {
      requestInFlight = null;
      if (rerun) { rerun = false; reload(); }
    }
  }
  window.addEventListener('planning-board-reloaded', reload);
  window.addEventListener('planning-actuals-changed', reload);
  reload();
})();
