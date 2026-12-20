/* ==================================================
 * 電子日報の進捗・未照合ﾃﾞｰﾀを画面へ表示する。
 * 実績・計画をHTMLとして連結せず、textContentで表示する。
 * ================================================== */
(() => {
  'use strict';
  const root = document.getElementById('actual-dashboard'); if (!root) return;
  const ctx = document.body.dataset.context;
  const $ = id => document.getElementById(id);
  const make = (tag, text, className) => { const x = document.createElement(tag); x.textContent = String(text ?? ''); if (className) x.className = className; return x; };
  const fmt = n => Number(n || 0).toLocaleString('ja-JP', { maximumFractionDigits: 2 });
  const info = text => { $('actual-alert').textContent = text; };
  let progress = [], unmatched = [];
  // 管理者の同期操作以外は読取のみ。CSRFと認証ｴﾗｰの扱いは既存APIを維持する。
  async function request(action, data) {
    const u = new URL(ctx + '/Actuals', location.origin); u.searchParams.set('action', action);
    const settings = { credentials: 'same-origin', headers: { Accept: 'application/json' } };
    if (data) { settings.method = 'POST'; settings.headers['X-CSRF-Token'] = root.dataset.csrf; settings.body = new URLSearchParams({ action, ...data }); }
    const r = await fetch(u, settings);
    if (r.redirected) throw Error('再ﾛｸﾞｲﾝしてください。');
    let result; try { result = await r.json(); } catch (e) { throw Error('応答を読めません。DB接続を確認してください。'); }
    if (!r.ok) throw Error(result.error || '電子日報ﾃﾞｰﾀを取得できません。');
    return result;
  }
  // 手配番号未入力の生産計画は比較対象外。良品率・残数を誤表示しない。
  function renderProgress() {
    const q = $('actual-search').value.trim().toLowerCase(), openOnly = $('actual-only-open').checked;
    const items = progress.filter(x => String(x.comparison_enabled) === '1' && (!openOnly || x.status !== '完了') && (!q || [x.display_name, x.machine_code, x.order_no].some(v => String(v || '').toLowerCase().includes(q))));
    const body = $('actual-progress-body'); body.replaceChildren();
    for (const p of items) {
      const tr = make('tr'); const enabled = String(p.comparison_enabled) === '1'; let good = Number(p.good_qty || 0), required = Number(p.required_quantity || 0), pct = enabled && required > 0 ? good / required * 100 : 0;
      const linked = enabled && Number(p.linked_count || 0)>0, duplicate=Number(p.order_plan_count||0)>1, mismatch=Number(p.part_mismatch_count||0);
      const state=duplicate?'⚠ 番号重複':Number(p.matching_actual_count||0)>0?'⚠ 未照合':p.last_sync_at?'実績なし':'同期未確認';
      if (!enabled) tr.classList.add('actual-comparison-disabled');
      const link = make('a', p.display_name || '計画 #' + p.plan_id); link.href = ctx + '/Plans?detail=' + encodeURIComponent(p.plan_id);
      const first = make('td'); first.append(link); tr.append(first);
      for (const str of [(p.machine_code || '') + ' / ' + (p.order_no || '手配No.未設定'), required ? fmt(required) : '未設定', linked ? fmt(good) : '—', linked ? fmt(p.defect_qty) : '—']) {
        tr.append(make('td', str, /^[0-9]/.test(str) ? 'actual-numeric' : ''));
      }
      const cell = make('td'); cell.append(make('strong', !enabled ? '対象外' : !linked ? state : required > 0 ? pct.toFixed(1) + '%' : '計画数未設定'));
      if (linked && required>0) { const bar = make('div', undefined, 'actual-percent'); const fill = make('span'); fill.style.width = Math.min(100, Math.max(0, pct)) + '%'; bar.append(fill); cell.append(bar); } if(linked && required>0 && pct>=100 && p.status!=='完了') cell.append(make('div','✓ 完了候補','actual-complete-candidate')); if(linked && (duplicate || mismatch)) cell.append(make('div','⚠ '+[duplicate?'番号重複':'',mismatch?'品番相違 '+mismatch+'件':''].filter(Boolean).join(' / '),'actual-match-warning')); tr.append(cell);
      tr.append(make('td', linked && required > 0 ? fmt(Math.max(0, required - good)) : '—', 'actual-numeric'));
      const last = make('td', !enabled ? '手配No.入力で比較開始' : p.last_actual_date || '—');
      if (enabled && p.due_date && required > good && p.due_date < new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Tokyo' })) {
        const warning = make('span', ' / 納期超過', 'actual-due-late'); last.append(warning); tr.classList.add('actual-status-late');
      }
      tr.append(last); body.append(tr);
    }
    if (!items.length) { const tr = make('tr'), td = make('td', '対象の計画はありません。'); td.colSpan = 8; tr.append(td); body.append(tr); }
    const comparing = progress.filter(p => String(p.comparison_enabled) === '1');
    const planned = comparing.length, linked = comparing.filter(p => Number(p.linked_count) > 0).length;
    const good = comparing.reduce((a, x) => a + Number(x.good_qty || 0), 0), defects = comparing.reduce((a, x) => a + Number(x.defect_qty || 0), 0);
    const metrics = [['比較対象計画', fmt(planned) + '件'], ['実績のある計画', fmt(linked) + '件'], ['良品実績合計', fmt(good)], ['不良実績合計', fmt(defects)]];
    $('actual-kpis').replaceChildren(...metrics.map(([caption, value]) => { const x = make('div', undefined, 'actual-kpi'); x.append(make('strong', value), make('span', caption)); return x; }));
  }
  function renderUnmatched() {
    const body = $('actual-unmatched-body'); body.replaceChildren();
    $('actual-unmatched-count').textContent = unmatched.length + '件（先頭500件まで）';
    for (const row of unmatched) {
      const tr = make('tr');
      for (const value of [row.actual_date, row.source_system + ' #' + row.source_record_id + (row.source_line ? ' (' + row.source_line + ')' : ''), row.machine_code, row.order_no || '未設定', fmt(row.good_qty) + ' / ' + fmt(row.defect_qty)]) tr.append(make('td', value));
      const box = make('td');
      if (root.dataset.admin === 'true') {
        const controls = make('div', undefined, 'actual-link-controls'), sel = make('select'), button = make('button', '紐づけ');
        sel.append(new Option('候補を取得', ''));
        sel.addEventListener('focus', async () => {
          if (sel.dataset.loaded) return;
          try {
            const u = new URL(ctx + '/Actuals', location.origin); u.searchParams.set('action', 'candidates'); u.searchParams.set('actual', row.id);
            const r = await fetch(u, { headers: { Accept: 'application/json' } }), list = await r.json();
            if (!r.ok) throw Error(list.error || '候補を読めません');
            sel.replaceChildren(new Option('計画を選択', ''), ...list.map(p => new Option('#' + p.id + ' ' + p.display_name + ' / ' + (p.order_no || '手配未設定'), p.id)));
            sel.dataset.loaded = '1';
          } catch (e) { info(e.message); }
        });
        button.addEventListener('click', async () => {
          if (!sel.value) { info('紐づけする計画を選択してください。'); return; }
          if (!confirm('選択した計画に日報実績を紐づけます。計画と日報の手配番号が完全一致していることを確認しましたか？')) return;
          button.disabled = true;
          try { await request('link', { actual: row.id, plan: sel.value }); window.dispatchEvent(new Event('planning-actuals-changed')); await reload(); } catch (e) { info(e.message); } finally { button.disabled = false; }
        });
        controls.append(sel, button); box.append(controls);
      } else box.textContent = '管理者が照合します';
      tr.append(box); body.append(tr);
    }
    if (!unmatched.length) { const tr = make('tr'), td = make('td', '未照合の実績はありません。'); td.colSpan = 6; tr.append(td); body.append(tr); }
  }
  async function reload() {
    info('読み込み中…');
    try {
      const values = await Promise.all([request('progress'), request('unmatched'), request('runs')]);
      [progress, unmatched] = values; renderProgress(); renderUnmatched();
      const syncLabel=$('actual-last-sync'); if(syncLabel) { const latest=values[2].find(r=>r.status==='SUCCESS'); syncLabel.textContent='最終成功同期：'+(latest?.finished_at || progress.find(p=>p.last_sync_at)?.last_sync_at || '未確認')+(values[2][0]?.status==='FAILED'?'（直近の同期失敗）':''); }
      const history = $('actual-runs'); history.replaceChildren();
      for (const run of values[2]) history.append(make('p', (run.started_at || '') + ' / ' + run.status + ' / ' + run.imported_count + '件取得 / ' + run.linked_count + '件自動照合'));
      info(''); // 正常時の定型ﾒｯｾｰｼﾞは出さず、ｴﾗｰ・同期操作の結果だけ通知する。
    } catch (e) { info(e.message); }
  }
  $('actual-refresh').addEventListener('click', reload);
  $('actual-search').addEventListener('input', renderProgress);
  $('actual-only-open').addEventListener('change', renderProgress);
  $('actual-sync')?.addEventListener('click', async () => {
    if (!confirm('登録済み日報から最新実績を読み込みます。日報ﾃﾞｰﾀは変更しません。')) return;
    const button = $('actual-sync'); button.disabled = true; info('日報を同期しています…');
    try { const result = await request('sync', {}); window.dispatchEvent(new Event('planning-actuals-changed')); await reload(); info(result.received + '件取り込み、自動照合' + result.linked + '件、未照合' + result.unmatched + '件'); }
    catch (e) { info(e.message); } finally { button.disabled = false; }
  });
  const panel = document.getElementById('planning-monitor');
  let activated = false;
  const activate = () => { if (!activated && (!panel || panel.open)) { activated = true; reload(); } };
  panel?.addEventListener('toggle', () => { if (panel.open) { if (activated) reload(); else activate(); } });
  if (!panel) activate();
  window.addEventListener('planning-board-reloaded', () => { if (panel?.open && activated) reload(); });
  // 閉じた画面に向けての自動取得を避け、通常のｶﾞﾝﾄ描画を優先する。
  setInterval(() => { if (!document.hidden && (!panel || panel.open) && activated) reload(); }, 60000);
})();
