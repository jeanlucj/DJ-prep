import * as spotify from './spotify.js';
import * as db from './db.js';
import * as sync from './sync.js';

const VERSION = '2.0.0';
const POLL_MS = 5000;
const GAP_WARN_S = 90;        // previous track ended this long before the current one started → may not be adjacent
const PREV_RECHECK_MS = 15000;
const SLIDERS = ['speed', 'intensity', 'windup', 'transition'];
const LABELS = { speed: 'speed', intensity: 'intensity', windup: 'wind down/up', transition: 'transition (or NA)' };

const $ = (id) => document.getElementById(id);
const el = (tag, props = {}, ...kids) => {
  const n = Object.assign(document.createElement(tag), props);
  for (const k of kids) if (k != null) n.append(k);
  return n;
};
const block = (key) => document.querySelector(`.slider-block[data-key="${key}"]`);
const sliderOf = (key) => block(key).querySelector('input');

// ---------- settings ----------
const settings = {
  get showPrevious() { return localStorage.getItem('djp.showPrevious') !== '0'; },
  set showPrevious(v) { localStorage.setItem('djp.showPrevious', v ? '1' : '0'); },
};

// ---------- state ----------
let live = null;      // what Spotify says is playing now
let shown = null;     // what the rating card shows (may be a recently played track)
let prev = null;      // the track before `shown`
let prevCheckedAt = 0;
let sel = blankSelection();
let pollTimer = null;
let pausedUntil = 0;
let currentView = 'now';

function blankSelection() {
  return { speed: null, intensity: null, windup: null, transition: null, transitionNA: false, autoNA: false };
}

// ---------- UI helpers ----------
let toastTimer;
function toast(msg, ms = 2200) {
  const t = $('toast');
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, ms);
}
function fmtDate(iso) {
  const d = new Date(iso);
  return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric' }) + ' ' +
    d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
}
function fmtTime(ms) {
  if (ms === '' || ms == null) return '';
  const s = Math.floor(ms / 1000);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}
const fmtVal = (v) => (v === null || v === undefined || v === '' ? 'NA' : String(v));

function showView(name) {
  currentView = name;
  document.querySelectorAll('.view').forEach((v) => v.classList.toggle('active', v.id === `view-${name}`));
  document.querySelectorAll('.tabs button').forEach((b) => b.classList.toggle('active', b.dataset.view === name));
  if (name === 'now') poll();
  if (name === 'recent') renderRecent();
  if (name === 'history') renderHistory();
  if (name === 'settings') renderSettings();
}

// ---------- sliders ----------
function paintSlider(key) {
  const input = sliderOf(key);
  const b = block(key);
  const set = sel[key] !== null;
  input.classList.toggle('unset', !set);
  b.classList.toggle('is-unset', !set);
  input.style.setProperty('--pct', `${input.value}%`);
  b.querySelector('.slider-val').textContent =
    key === 'transition' && sel.transitionNA ? '' : set ? String(sel[key]) : '–';
}

function wireSliders() {
  for (const key of SLIDERS) {
    const input = sliderOf(key);
    const take = () => {
      if (input.disabled) return;
      sel[key] = Number(input.value);
      paintSlider(key);
      renderReady();
    };
    input.addEventListener('input', take);
    // A tap that lands on the current value fires no input event; count it as a rating too.
    input.addEventListener('pointerup', take);
    input.addEventListener('keyup', take);
  }
  $('btn-na').addEventListener('click', () => setNA(!sel.transitionNA));  // a manual press clears autoNA
}

function setNA(on, auto = false) {
  sel.transitionNA = on;
  sel.autoNA = on && auto;
  if (on) sel.transition = null;
  const input = sliderOf('transition');
  input.disabled = on;
  if (on) input.value = 50;
  $('btn-na').setAttribute('aria-pressed', String(on));
  paintSlider('transition');
  renderReady();
}

function missing() {
  return SLIDERS.filter((k) => (k === 'transition' ? sel.transition === null && !sel.transitionNA : sel[k] === null));
}
function renderReady() {
  const m = shown ? missing() : SLIDERS;
  $('btn-save').disabled = m.length > 0;
  $('save-hint').textContent = m.length && m.length < SLIDERS.length ? `Still to rate: ${m.map((k) => LABELS[k]).join(', ')}` : '';
}
const touched = () => SLIDERS.some((k) => sel[k] !== null) || (sel.transitionNA && !sel.autoNA) || $('note').value.trim() !== '';

function resetSelection() {
  sel = blankSelection();
  for (const key of SLIDERS) sliderOf(key).value = 50;
  $('note').value = '';
  setNA(false);
  for (const key of SLIDERS) paintSlider(key);
  renderReady();
}

// ---------- previous track ----------
// played_at from Spotify is roughly when a track finished. Allow for it being the start instead.
function gapSeconds(startMs, p) {
  const end = Date.parse(p.played_at);
  const g1 = (startMs - end) / 1000;
  const g2 = p.duration_ms ? (startMs - end - p.duration_ms) / 1000 : g1;
  return Math.round(Math.abs(g2) < Math.abs(g1) ? g2 : g1);
}

async function findPrevious(track) {
  if (track.source === 'recent') return track.prev || null;
  try {
    const items = await spotify.recentlyPlayed(10);
    const cand = items.find((it) => Date.parse(it.played_at) <= track.started_at + 30000);
    if (cand) return { ...cand, prev_source: 'spotify', gap_s: gapSeconds(track.started_at, cand) };
  } catch (e) {
    console.warn('recently-played failed', e);
  }
  const last = (await db.all()).find((r) => r.track_id !== track.track_id);
  if (last) return { ...last, played_at: '', prev_source: 'last_rated', gap_s: '' };
  return null;
}

async function loadPrevious() {
  const forTrack = shown;
  prevCheckedAt = Date.now();
  const p = await findPrevious(forTrack);
  if (shown !== forTrack && shown?.track_id !== forTrack.track_id) return; // track changed meanwhile
  prev = p;
  renderPrevTrack();
}

const prevDoubtful = () => !prev || prev.prev_source !== 'spotify' || Math.abs(prev.gap_s) > GAP_WARN_S;

function renderPrevTrack() {
  const box = $('prev-track');
  if (!prev) {
    box.replaceChildren('No previous track found.');
    if (sel.transition === null && !sel.transitionNA) setNA(true, true);
    return;
  }
  const kids = ['from ', el('b', { textContent: prev.title }), ` — ${prev.artists}`];
  if (prev.prev_source === 'last_rated') {
    kids.push(el('div', { className: 'warn', textContent: 'Spotify didn’t list a previous track, so this is the last song you rated.' }));
  } else if (Math.abs(prev.gap_s) > GAP_WARN_S) {
    const mins = Math.round(Math.abs(prev.gap_s) / 60);
    kids.push(el('div', {
      className: 'warn',
      textContent: `It ended about ${mins || 1} min before this song started, so a skipped song may be missing in between.`,
    }));
  }
  box.replaceChildren(...kids);
}

// ---------- Now view ----------
function renderEmpty(msg, actionLabel, action) {
  $('now-card').hidden = true;
  $('now-empty').hidden = false;
  $('now-empty-msg').textContent = msg;
  const b = $('btn-refresh');
  b.textContent = actionLabel;
  b.onclick = action;
}

async function showTrack(track) {
  shown = track;
  prev = null;
  $('now-empty').hidden = true;
  $('now-card').hidden = false;
  $('art').src = track.art_large || track.art_small || 'icons/icon.svg';
  $('title').textContent = track.title;
  $('artist').textContent = track.artists;
  $('album').textContent = track.album;
  $('prev-track').replaceChildren('Looking up the previous song…');
  renderStatus();
  renderNextBanner();
  renderReady();
  await Promise.all([renderEarlier(), loadPrevious()]);
}

function renderStatus() {
  if (!shown) return;
  let s;
  if (shown.source === 'recent') s = `Played ${fmtDate(shown.played_at)}`;
  else if (live && live.track_id === shown.track_id) {
    s = `${live.is_playing ? 'Playing' : 'Paused'} · ${fmtTime(live.progress_ms)} / ${fmtTime(live.duration_ms)}`;
  } else s = 'No longer playing';
  $('status').textContent = s;
}

function renderNextBanner() {
  const differs = live && shown && live.track_id !== shown.track_id;
  $('next-banner').hidden = !differs;
  if (differs) $('next-title').textContent = `${live.title} — ${live.artists}`;
}

async function renderEarlier() {
  const box = $('previous');
  if (!settings.showPrevious || !shown) { box.hidden = true; return; }
  const rows = await db.forTrack(shown.track_id);
  if (!rows.length) { box.hidden = true; return; }
  const r = rows[0];
  box.hidden = false;
  box.textContent = `You rated this ${rows.length === 1 ? 'once' : `${rows.length} times`}. Last (${fmtDate(r.rated_at)}): ` +
    `speed ${fmtVal(r.speed)}, intensity ${fmtVal(r.intensity)}, wind ${fmtVal(r.windup)}, transition ${fmtVal(r.transition)}`;
}

async function poll() {
  clearTimeout(pollTimer);
  if (document.hidden || currentView !== 'now') return;
  if (Date.now() < pausedUntil) { pollTimer = setTimeout(poll, pausedUntil - Date.now()); return; }

  if (!spotify.getClientId() || !spotify.isConnected()) {
    if (!shown) renderEmpty('Connect your Spotify account to start rating.', 'Open Settings', () => showView('settings'));
    return;
  }
  try {
    const fresh = await spotify.currentlyPlaying();
    if (fresh) {
      fresh.source = 'now';
      // Keep the first estimate of when this play started; later ones drift if paused.
      if (live && live.track_id === fresh.track_id) fresh.started_at = live.started_at;
    }
    live = fresh;

    if (!shown || (!touched() && shown.source === 'now')) {
      if (live) {
        if (!shown || shown.track_id !== live.track_id) await showTrack(live);
        else { shown = { ...shown, ...live }; renderStatus(); renderNextBanner(); }
      } else if (!shown || shown.source === 'now') {
        shown = null;
        renderEmpty('Nothing is playing on Spotify right now.', 'Refresh', poll);
      }
    } else {
      renderStatus();
      renderNextBanner();
    }

    // Spotify's play history can lag a little behind; look again while the answer is uncertain.
    if (shown?.source === 'now' && prevDoubtful() && sel.transition === null &&
        Date.now() - prevCheckedAt > PREV_RECHECK_MS && Date.now() - shown.started_at < 6 * 60000) {
      await loadPrevious();
      if (prev && sel.autoNA) setNA(false);
    }
  } catch (e) {
    if (e instanceof spotify.RateLimitError) pausedUntil = Date.now() + e.seconds * 1000;
    if (e instanceof spotify.AuthError) {
      renderEmpty(e.message, 'Open Settings', () => showView('settings'));
      return;
    }
    console.warn(e);
  }
  pollTimer = setTimeout(poll, POLL_MS);
}

async function save() {
  if (!shown || missing().length) return;
  const t = shown;
  const p = prev;
  const row = {
    id: crypto.randomUUID(),
    rated_at: new Date().toISOString(),
    speed: sel.speed,
    intensity: sel.intensity,
    windup: sel.windup,
    transition: sel.transitionNA ? null : sel.transition,
    note: $('note').value.trim(),
    title: t.title,
    artists: t.artists,
    album: t.album,
    release_date: t.release_date,
    duration_ms: t.duration_ms,
    isrc: t.isrc,
    track_id: t.track_id,
    track_uri: t.track_uri,
    type: t.type,
    source: t.source,
    played_at: t.played_at || '',
    progress_ms: t.source === 'now' && live?.track_id === t.track_id ? live.progress_ms : '',
    context_uri: t.context_uri || '',
    prev_track_id: p?.track_id || '',
    prev_title: p?.title || '',
    prev_artists: p?.artists || '',
    prev_played_at: p?.played_at || '',
    prev_source: p?.prev_source || 'none',
    prev_gap_s: p?.gap_s ?? '',
    art_small: t.art_small,
    dirty: true,
    synced: false,
  };
  await db.put(row);
  requestPersistence();
  toast('Saved');
  resetSelection();
  if (live && live.track_id !== t.track_id) await showTrack(live);
  else await renderEarlier();
  backgroundSync();
}

// ---------- Recent view ----------
async function renderRecent() {
  const list = $('recent-list');
  if (!spotify.isConnected()) {
    list.replaceChildren(el('li', { textContent: 'Connect Spotify in Settings first.' }));
    return;
  }
  list.replaceChildren(el('li', { className: 'sub', textContent: 'Loading…' }));
  try {
    const [items, rated] = await Promise.all([spotify.recentlyPlayed(30), db.all()]);
    const byTrack = new Map();
    for (const r of rated) if (!byTrack.has(r.track_id)) byTrack.set(r.track_id, r);
    list.replaceChildren(...items.map((it, i) => {
      const r = byTrack.get(it.track_id);
      const li = el('li', { className: 'tappable' },
        el('img', { src: it.art_small || 'icons/icon.svg', alt: '', loading: 'lazy' }),
        el('div', { className: 'li-main' },
          el('div', { className: 'li-title', textContent: it.title }),
          el('div', { className: 'li-sub', textContent: `${it.artists} · ${fmtDate(it.played_at)}` })),
        r ? el('span', { className: 'li-score', textContent: '✓' }) : null);
      li.addEventListener('click', async () => {
        const startedAt = Date.parse(it.played_at) - (it.duration_ms || 0);
        const before = items[i + 1];
        const p = before ? { ...before, prev_source: 'spotify', gap_s: gapSeconds(startedAt, before) } : null;
        resetSelection();
        showView('now');
        await showTrack({ ...it, source: 'recent', started_at: startedAt, prev: p });
      });
      return li;
    }));
    if (!items.length) list.replaceChildren(el('li', { className: 'sub', textContent: 'No recent plays found.' }));
  } catch (e) {
    list.replaceChildren(el('li', { className: 'sub', textContent: e.message }));
  }
}

// ---------- History view ----------
async function renderHistory() {
  const rows = await db.all();
  const tracks = new Set(rows.map((r) => r.track_id)).size;
  $('history-stats').textContent = rows.length
    ? `${rows.length} rating${rows.length === 1 ? '' : 's'} of ${tracks} track${tracks === 1 ? '' : 's'} · S speed, I intensity, W wind up, T transition (0–100)`
    : 'No ratings yet.';
  $('history-list').replaceChildren(...rows.map((r) => {
    const del = el('button', { className: 'del', textContent: '✕', title: 'Delete' });
    del.setAttribute('aria-label', `Delete rating of ${r.title}`);
    del.addEventListener('click', async () => {
      if (!confirm(`Delete this rating of "${r.title}"?`)) return;
      if (r.synced) await db.put({ ...r, deleted: true, dirty: true });
      else await db.remove(r.id);
      renderHistory();
      backgroundSync();
    });
    const sub = `${r.artists} · ${fmtDate(r.rated_at)}` + (r.prev_title ? ` · after ${r.prev_title}` : '') + (r.note ? ` · ${r.note}` : '');
    return el('li', {},
      el('img', { src: r.art_small || 'icons/icon.svg', alt: '', loading: 'lazy' }),
      el('div', { className: 'li-main' },
        el('div', { className: 'li-title', textContent: r.title }),
        el('div', { className: 'li-sub', textContent: sub }),
        el('div', { className: 'li-score', textContent: `S${fmtVal(r.speed)} I${fmtVal(r.intensity)} W${fmtVal(r.windup)} T${fmtVal(r.transition)}` })),
      del);
  }));
}

function download(name, text, type) {
  const url = URL.createObjectURL(new Blob([text], { type }));
  const a = el('a', { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 5000);
}
const today = () => new Date().toISOString().slice(0, 10);

// ---------- Settings view ----------
function renderSettings() {
  $('client-id').value = spotify.getClientId();
  $('redirect-uri').textContent = spotify.redirectUri();
  const connected = spotify.isConnected();
  $('btn-connect').textContent = connected ? 'Reconnect Spotify' : 'Connect Spotify';
  $('btn-disconnect').hidden = !connected;
  $('auth-status').textContent = connected ? 'Connected to Spotify.' : 'Not connected.';
  $('show-previous').checked = settings.showPrevious;
  $('sheet-url').value = sync.getUrl();
  $('app-version').textContent = VERSION;
  renderSyncStatus();
  renderStorageStatus();
}

async function renderSyncStatus(msg) {
  const n = (await db.pending()).length;
  const badge = $('sync-badge');
  if (sync.enabled() && n) { badge.hidden = false; badge.textContent = `${n} to sync`; }
  else badge.hidden = true;
  $('sync-status').textContent = msg || (sync.enabled() ? (n ? `${n} change${n === 1 ? '' : 's'} waiting` : 'Up to date') : 'Not set up');
}

async function renderStorageStatus() {
  const persisted = navigator.storage?.persisted ? await navigator.storage.persisted() : false;
  $('storage-status').textContent = persisted
    ? 'Ratings are stored on this device in persistent storage. Export or sync regularly as a backup.'
    : 'Ratings are stored on this device. The browser may clear them if storage runs low, so export or set up sheet sync as a backup.';
}

async function requestPersistence() {
  try { if (navigator.storage?.persist && !(await navigator.storage.persisted())) await navigator.storage.persist(); } catch {}
}

function backgroundSync() {
  if (!sync.enabled()) return;
  sync.syncNow().then(() => renderSyncStatus()).catch((e) => renderSyncStatus(e.message));
}

// ---------- wiring ----------
function wire() {
  document.querySelectorAll('.tabs button').forEach((b) => b.addEventListener('click', () => showView(b.dataset.view)));
  wireSliders();
  $('btn-save').addEventListener('click', save);
  $('btn-switch').addEventListener('click', async () => { resetSelection(); if (live) await showTrack(live); });

  $('btn-export-csv').addEventListener('click', async () => download(`dj-prep-ratings-${today()}.csv`, db.toCSV(await db.all()), 'text/csv'));
  $('btn-export-json').addEventListener('click', async () => download(`dj-prep-backup-${today()}.json`, JSON.stringify(await db.all(), null, 1), 'application/json'));
  $('file-import').addEventListener('change', async (ev) => {
    const f = ev.target.files[0];
    ev.target.value = '';
    if (!f) return;
    try {
      const rows = JSON.parse(await f.text());
      if (!Array.isArray(rows) || rows.some((r) => !r.id || !r.rated_at)) throw new Error('Not a DJ Prep backup file.');
      await db.putMany(rows.map((r) => ({ ...r, dirty: true })));
      toast(`Restored ${rows.length} ratings`);
      renderHistory();
      backgroundSync();
    } catch (e) { toast(e.message, 4000); }
  });

  $('client-id').addEventListener('change', (e) => spotify.setClientId(e.target.value));
  $('btn-copy-redirect').addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(spotify.redirectUri()); toast('Copied'); } catch { toast('Copy failed: select the text instead'); }
  });
  $('btn-connect').addEventListener('click', async () => {
    spotify.setClientId($('client-id').value);
    try { await spotify.login(); } catch (e) { toast(e.message, 4000); }
  });
  $('btn-disconnect').addEventListener('click', () => { spotify.disconnect(); live = null; shown = null; renderSettings(); });
  $('show-previous').addEventListener('change', (e) => { settings.showPrevious = e.target.checked; renderEarlier(); });
  $('sheet-url').addEventListener('change', (e) => { sync.setUrl(e.target.value); renderSyncStatus(); });
  $('btn-sync').addEventListener('click', async () => {
    sync.setUrl($('sheet-url').value);
    if (!sync.enabled()) { renderSyncStatus('Enter a script.google.com URL first'); return; }
    renderSyncStatus('Syncing…');
    try { const r = await sync.syncNow(); renderSyncStatus(r.sent ? `Sent ${r.sent} change${r.sent === 1 ? '' : 's'}` : 'Up to date'); }
    catch (e) { renderSyncStatus(e.message); }
  });

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) { poll(); backgroundSync(); }
  });
}

async function init() {
  wire();
  resetSelection();
  try {
    if (await spotify.handleRedirect()) toast('Connected to Spotify');
  } catch (e) { toast(e.message, 5000); }
  renderSyncStatus();
  showView(spotify.isConnected() ? 'now' : 'settings');
  backgroundSync();
  if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
}

init();
