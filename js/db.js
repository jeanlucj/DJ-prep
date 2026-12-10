// Local rating database in IndexedDB. Each save is one rating event, so
// re-rating a track later adds a new row rather than overwriting the old one.

const DB_NAME = 'dj-prep';
const STORE = 'ratings';
let dbPromise;

function open() {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => {
      const store = req.result.createObjectStore(STORE, { keyPath: 'id' });
      store.createIndex('track_id', 'track_id');
      store.createIndex('rated_at', 'rated_at');
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  return dbPromise;
}

function tx(mode, fn) {
  return open().then((db) => new Promise((resolve, reject) => {
    const t = db.transaction(STORE, mode);
    const store = t.objectStore(STORE);
    let result;
    Promise.resolve(fn(store)).then((r) => { result = r; });
    t.oncomplete = () => resolve(result);
    t.onerror = () => reject(t.error);
    t.onabort = () => reject(t.error);
  }));
}

const req2p = (req) => new Promise((resolve, reject) => {
  req.onsuccess = () => resolve(req.result);
  req.onerror = () => reject(req.error);
});

export const put = (row) => tx('readwrite', (s) => req2p(s.put(row)));
export const putMany = (rows) => tx('readwrite', (s) => Promise.all(rows.map((r) => req2p(s.put(r)))));
export const remove = (id) => tx('readwrite', (s) => req2p(s.delete(id)));
export const get = (id) => tx('readonly', (s) => req2p(s.get(id)));

export async function all() {
  const rows = await tx('readonly', (s) => req2p(s.getAll()));
  return rows.filter((r) => !r.deleted).sort((a, b) => b.rated_at.localeCompare(a.rated_at));
}

// Rows (including tombstones) that still need to go to the Google Sheet.
export async function pending() {
  const rows = await tx('readonly', (s) => req2p(s.getAll()));
  return rows.filter((r) => r.dirty);
}

export async function forTrack(trackId) {
  const rows = await tx('readonly', (s) => req2p(s.index('track_id').getAll(trackId)));
  return rows.filter((r) => !r.deleted).sort((a, b) => b.rated_at.localeCompare(a.rated_at));
}

// Columns written to CSV and to the Google Sheet, in order.
// Ratings are 0–100; transition is empty (NA) when you pressed NA.
export const COLUMNS = [
  'id', 'rated_at', 'speed', 'intensity', 'windup', 'transition', 'note',
  'title', 'artists', 'album', 'release_date', 'duration_ms', 'isrc',
  'track_id', 'track_uri', 'type', 'source', 'played_at', 'progress_ms', 'context_uri',
  'prev_track_id', 'prev_title', 'prev_artists', 'prev_played_at', 'prev_source', 'prev_gap_s',
];

export function toCSV(rows) {
  const esc = (v) => {
    const s = v === undefined || v === null ? '' : String(v);
    return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
  };
  return [COLUMNS.join(','), ...rows.map((r) => COLUMNS.map((c) => esc(r[c])).join(','))].join('\r\n') + '\r\n';
}
