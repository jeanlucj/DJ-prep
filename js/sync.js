// Optional sync to a Google Sheet through a Google Apps Script web app
// (see google-sheet/Code.gs). Rows are upserted by id, so retries are safe.

import * as db from './db.js';

const KEY = 'djp.sheetUrl';
export const getUrl = () => localStorage.getItem(KEY) || '';
export const setUrl = (u) => localStorage.setItem(KEY, u.trim());
export const enabled = () => /^https:\/\/script\.google(usercontent)?\.com\//.test(getUrl());

let running = null;

export function syncNow() {
  if (!enabled()) return Promise.resolve({ sent: 0, skipped: true });
  if (running) return running;
  running = (async () => {
    const rows = await db.pending();
    if (!rows.length) return { sent: 0 };
    const upserts = rows.filter((r) => !r.deleted).map((r) => pick(r));
    const deletes = rows.filter((r) => r.deleted).map((r) => r.id);
    // text/plain keeps this a "simple" request, so no CORS preflight is needed.
    const res = await fetch(getUrl(), {
      method: 'POST',
      headers: { 'Content-Type': 'text/plain;charset=utf-8' },
      body: JSON.stringify({ columns: db.COLUMNS, upserts, deletes }),
      redirect: 'follow',
    });
    if (!res.ok) throw new Error(`Sheet sync failed (${res.status})`);
    const out = await res.json().catch(() => ({}));
    if (!out.ok) throw new Error(out.error || 'Sheet sync failed');
    for (const r of rows) {
      if (r.deleted) await db.remove(r.id);
      else await db.put({ ...r, dirty: false, synced: true });
    }
    return { sent: rows.length };
  })();
  return running.finally(() => { running = null; });
}

function pick(r) {
  const o = {};
  for (const c of db.COLUMNS) o[c] = r[c] ?? '';
  return o;
}
