/*
 * ｶﾞﾝﾄの表示可能期間：日本時間の今日から前1か月～先6か月。
 * 日付はUTC基準のISO文字列で計算し、夏時間・ﾛｰｶﾙ時差による日付ずれを防ぐ。
 * DB内の計画自体は新規生成しない。画面に必要な表示窓だけを計算する。
 */
(function (root) {
  'use strict';

  const DAY_MS = 86400000;
  const isDate = value => typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value)
    && Number.isFinite(Date.parse(value + 'T00:00:00Z'))
    && new Date(Date.parse(value + 'T00:00:00Z')).toISOString().slice(0, 10) === value;
  const toMs = value => isDate(value) ? Date.parse(value + 'T00:00:00Z') : NaN;
  const toIso = ms => new Date(ms).toISOString().slice(0, 10);
  // 稼働日の境界は08:30。実日時は変更せず、表示する日付窓の起点だけを決める。
  const today = (instant = new Date()) => {
    const date = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Tokyo' }).format(instant);
    const parts = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Tokyo', hour:'2-digit',minute:'2-digit',hourCycle:'h23' }).formatToParts(instant);
    const hour = Number(parts.find(p => p.type === 'hour')?.value || 0);
    const minute = Number(parts.find(p => p.type === 'minute')?.value || 0);
    return hour * 60 + minute < 510 ? toIso(toMs(date) - DAY_MS) : date;
  };

  // 31日から短い月へ移る場合は、月末へ丸める（例：3/31→2/28）。
  function addMonths(value, amount) {
    if (!isDate(value) || !Number.isInteger(amount)) throw Error('日付または月の指定が不正です。');
    const date = new Date(toMs(value));
    const day = date.getUTCDate();
    date.setUTCDate(1);
    date.setUTCMonth(date.getUTCMonth() + amount);
    const end = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate();
    date.setUTCDate(Math.min(day, end));
    return date.toISOString().slice(0, 10);
  }

  function limits(referenceToday, visibleDays = 30) {
    if (!isDate(referenceToday) || !Number.isInteger(visibleDays) || visibleDays < 1 || visibleDays > 50)
      throw Error('表示期間が不正です。');
    const earliest = addMonths(referenceToday, -1);
    const latest = addMonths(referenceToday, 6);
    // 末日の選択でも期間外の日付を表示しないよう、窓の右端を考慮する。
    const lastStart = toIso(toMs(latest) - (visibleDays - 1) * DAY_MS);
    return { earliest, latest, lastStart };
  }

  function position(requestedDate, referenceToday, visibleDays = 30) {
    if (!isDate(requestedDate)) throw Error('移動先の日付を確認してください。');
    const range = limits(referenceToday, visibleDays);
    const targetMs = Math.min(Math.max(toMs(requestedDate), toMs(range.earliest)), toMs(range.lastStart));
    return { ...range, first: toIso(targetMs), adjusted: targetMs !== toMs(requestedDate) };
  }

  function shift(date, amount) {
    if (amount === '-month') return addMonths(date, -1);
    if (amount === 'month') return addMonths(date, 1);
    const delta = Number(amount);
    if (![1, -1].includes(delta) || !isDate(date)) throw Error('移動の指定が不正です。');
    return toIso(toMs(date) + delta * DAY_MS);
  }

  const api = Object.freeze({ today, toMs, toIso, addMonths, limits, position, shift, DAY_MS });
  root.PlanningGanttWindow = api;
  if (typeof module === 'object' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
