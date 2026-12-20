/* 表示専用。設備ｺｰﾄﾞ・作業名などの登録値は変更しない。 */
(function(root, factory) {
  const labels = factory();
  if (typeof module === 'object' && module.exports) module.exports = labels;
  else root.PlanningLabels = labels;
})(typeof globalThis !== 'undefined' ? globalThis : this, function() {
  'use strict';
  const text = value => String(value ?? '').trim();
  const machineKey = value => text(value).normalize('NFKC').replace(/[\s\-－]/g, '').toUpperCase();
  function machineDescription(machine) {
    const code = machineKey(machine.code);
    // APIのlabelは設備番号を含むことがある。先頭の同じ番号だけを除去する。
    let name = text(machine.machine_name) || text(machine.label);
    if (!code) return name;
    while (name) {
      const parts = name.match(/^([^/／]+)[/／]\s*(.*)$/s);
      if (parts && machineKey(parts[1]) === code) { name = text(parts[2]); continue; }
      if (machineKey(name) === code) return '';
      break;
    }
    return name;
  }
  function machineLabel(machine) {
    return [text(machine.code), machineDescription(machine)].filter(Boolean).join(' / ');
  }
  function planLabel(plan) {
    const type = text(plan.work_type);
    const name = text(plan.display_name);
    if (!type || type === '生産') return name || '名称未設定';
    const prefix = '【' + type + '】';
    let detail = name;
    // 既存ﾃﾞｰﾀに同じ作業区分が含まれていても重ねない。
    for (const marker of [prefix, '[' + type + ']']) {
      if (detail.startsWith(marker)) detail = text(detail.slice(marker.length));
    }
    return prefix + (detail && detail !== type ? ' ' + detail : '');
  }
  // 保存済みのL/Rｾｯﾄと、品目ﾏｽﾀに組合せ登録されただけの単品計画を混同しない。
  function lrBadge(info) {
    if(!info || info.kind!=='plan')return {text:'単',short:'単',
      className:info?.kind==='master'?'is-single is-master':'is-single',
      title:info?.kind==='master'?'単体計画（品目ﾏｽﾀにはL/R組合せ登録あり）':'単体計画'};
    if(!['L','R','L/R'].includes(info.side))return null;
    const side=info.side==='L/R'?'both':info.side==='L'?'left':'right';
    if(info.kind==='plan') {
      const same=info.mode==='SAME_MACHINE';
      return {text:side==='both'?'LR':info.side,short:side==='both'?'LR':info.side,
        className:'is-set is-'+side,
        title:'L/R'+(same?'同一設備':'別設備')+'のｾｯﾄ計画（組 No.'+text(info.setId)+'）'};
    }
    return null;
  }
  return Object.freeze({machineDescription, machineLabel, planLabel, lrBadge});
});
