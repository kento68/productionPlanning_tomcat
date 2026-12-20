/* ==================================================
   ① ｶﾞﾝﾄの空き時間検索（純粋関数）
   ・同じ設備の終了時刻より後へ空きを探す
   ・終了と次の開始が等しい場合は重複とみなさない
   ・画面での先行案内専用。保存時はｻｰﾊﾞｰ側で再検証する
   ================================================== */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  root.PlanningSlots = api;
})(typeof window !== 'undefined' ? window : globalThis, function () {
  'use strict';
  const HOUR = 3600000;
  const parse = (date, time) => {
    if (!date || !time) return NaN;
    return Date.parse(String(date) + 'T' + String(time).slice(0, 8) + 'Z');
  };
  const getStart = plan => parse(plan.start_date, plan.start_time);
  const getEnd = plan => parse(plan.manual_end_date || plan.calculated_end_date,
    plan.manual_end_time || plan.calculated_end_time);
  const spans = (plans, machine, excludedId) => (plans || [])
    .filter(plan => String(plan.machine_code || '') === String(machine || '')
      && (excludedId === undefined || String(plan.id) !== String(excludedId)))
    .map(plan => ({ id: String(plan.id || ''), from: getStart(plan), to: getEnd(plan) }))
    .filter(span => Number.isFinite(span.from) && Number.isFinite(span.to) && span.to > span.from)
    .sort((a, b) => a.from - b.from || a.to - b.to);
  const conflict = (plans, machine, startMs, endMs, excludedId) => {
    if (!Number.isFinite(startMs) || !Number.isFinite(endMs) || endMs <= startMs) return null;
    return spans(plans, machine, excludedId).find(span => startMs < span.to && span.from < endMs) || null;
  };
  // 指定位置以降の、必要工数が丸ごと収まる最初の空き枠を返す。
  const nextFree = (plans, machine, requestedMs, durationHours, excludedId) => {
    const hours = Number(durationHours);
    if (!machine || !Number.isFinite(requestedMs) || !Number.isFinite(hours) || hours <= 0)
      return NaN;
    const duration = hours * HOUR;
    let cursor = requestedMs;
    for (const span of spans(plans, machine, excludedId)) {
      if (span.to <= cursor) continue;
      if (cursor + duration <= span.from) break;
      cursor = Math.max(cursor, span.to);
    }
    return cursor;
  };
  const nextEdge = (plans, machine, startMs, excludedId) => {
    const upcoming = spans(plans, machine, excludedId)
      .filter(span => span.from >= startMs);
    return upcoming.length ? upcoming[0].from : Infinity;
  };
  const isoParts = milliseconds => {
    if (!Number.isFinite(milliseconds)) return null;
    const iso = new Date(milliseconds).toISOString();
    return { date: iso.slice(0, 10), time: iso.slice(11, 16) };
  };
  return Object.freeze({ HOUR, parse, getStart, getEnd, spans, conflict, nextFree, nextEdge, isoParts });
});
