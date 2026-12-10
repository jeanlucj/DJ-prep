// Spotify Web API access using the Authorization Code flow with PKCE.
// No client secret is needed, so the whole app can be a static site.

const AUTH_URL = 'https://accounts.spotify.com/authorize';
const TOKEN_URL = 'https://accounts.spotify.com/api/token';
const API = 'https://api.spotify.com/v1';
const SCOPES = [
  'user-read-currently-playing',
  'user-read-playback-state',
  'user-read-recently-played',
].join(' ');

const K = {
  clientId: 'djp.clientId',
  token: 'djp.token',
  verifier: 'djp.pkceVerifier',
  state: 'djp.pkceState',
};

export function redirectUri() {
  // e.g. https://you.github.io/DJ-prep/  (index.html stripped so it matches the dashboard entry)
  const path = location.pathname.replace(/index\.html$/, '');
  return location.origin + path;
}

export const getClientId = () => localStorage.getItem(K.clientId) || '';
export const setClientId = (id) => localStorage.setItem(K.clientId, id.trim());

function loadToken() {
  try { return JSON.parse(localStorage.getItem(K.token)); } catch { return null; }
}
function saveToken(t) {
  const prev = loadToken() || {};
  const tok = {
    access_token: t.access_token,
    // Spotify may or may not rotate the refresh token; keep the old one if none is returned.
    refresh_token: t.refresh_token || prev.refresh_token,
    expires_at: Date.now() + (t.expires_in - 60) * 1000,
  };
  localStorage.setItem(K.token, JSON.stringify(tok));
  return tok;
}

export const isConnected = () => !!(loadToken()?.refresh_token);
export function disconnect() { localStorage.removeItem(K.token); }

function randomString(len = 64) {
  const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~';
  const bytes = crypto.getRandomValues(new Uint8Array(len));
  return Array.from(bytes, (b) => chars[b % chars.length]).join('');
}
async function sha256base64url(text) {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
  return btoa(String.fromCharCode(...new Uint8Array(hash)))
    .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export async function login() {
  const clientId = getClientId();
  if (!clientId) throw new Error('Enter your Spotify Client ID first.');
  const verifier = randomString(64);
  const state = randomString(16);
  localStorage.setItem(K.verifier, verifier);
  localStorage.setItem(K.state, state);
  const params = new URLSearchParams({
    response_type: 'code',
    client_id: clientId,
    scope: SCOPES,
    redirect_uri: redirectUri(),
    code_challenge_method: 'S256',
    code_challenge: await sha256base64url(verifier),
    state,
  });
  location.assign(`${AUTH_URL}?${params}`);
}

// Call once on page load. Returns true if it just completed a login.
export async function handleRedirect() {
  const q = new URLSearchParams(location.search);
  if (!q.has('code') && !q.has('error')) return false;
  const clean = () => history.replaceState(null, '', redirectUri());
  if (q.get('error')) { clean(); throw new Error(`Spotify login was cancelled (${q.get('error')}).`); }
  if (q.get('state') !== localStorage.getItem(K.state)) { clean(); throw new Error('Login state did not match. Please try again.'); }

  const body = new URLSearchParams({
    grant_type: 'authorization_code',
    code: q.get('code'),
    redirect_uri: redirectUri(),
    client_id: getClientId(),
    code_verifier: localStorage.getItem(K.verifier) || '',
  });
  const res = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body,
  });
  localStorage.removeItem(K.verifier);
  localStorage.removeItem(K.state);
  clean();
  if (!res.ok) throw new Error(`Token exchange failed (${res.status}). Check the Client ID and redirect URI.`);
  saveToken(await res.json());
  return true;
}

let refreshing = null;
async function refresh() {
  // Collapse concurrent refreshes into one request.
  if (refreshing) return refreshing;
  refreshing = (async () => {
    const tok = loadToken();
    if (!tok?.refresh_token) throw new AuthError('Not connected to Spotify.');
    const res = await fetch(TOKEN_URL, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'refresh_token',
        refresh_token: tok.refresh_token,
        client_id: getClientId(),
      }),
    });
    if (!res.ok) {
      if (res.status === 400 || res.status === 401) disconnect();
      throw new AuthError('Spotify session expired. Please reconnect in Settings.');
    }
    return saveToken(await res.json());
  })();
  try { return await refreshing; } finally { refreshing = null; }
}

export class AuthError extends Error {}
export class RateLimitError extends Error {
  constructor(seconds) { super(`Rate limited by Spotify; retrying in ${seconds}s.`); this.seconds = seconds; }
}

async function accessToken() {
  let tok = loadToken();
  if (!tok) throw new AuthError('Not connected to Spotify.');
  if (!tok.access_token || Date.now() >= tok.expires_at) tok = await refresh();
  return tok.access_token;
}

async function api(path, retried = false) {
  const res = await fetch(API + path, { headers: { Authorization: `Bearer ${await accessToken()}` } });
  if (res.status === 401 && !retried) { await refresh(); return api(path, true); }
  if (res.status === 429) throw new RateLimitError(Number(res.headers.get('Retry-After')) || 30);
  if (res.status === 204) return null;
  if (!res.ok) throw new Error(`Spotify API error ${res.status}`);
  return res.json();
}

// Normalise a track or podcast episode into the fields we store.
export function toTrack(item) {
  if (!item) return null;
  const isEpisode = item.type === 'episode';
  const images = isEpisode ? (item.images || item.show?.images || []) : (item.album?.images || []);
  return {
    track_id: item.id || item.uri || '',
    track_uri: item.uri || '',
    type: item.type || 'track',
    title: item.name || '(unknown)',
    artists: isEpisode ? (item.show?.name || '') : (item.artists || []).map((a) => a.name).join(', '),
    album: isEpisode ? (item.show?.publisher || '') : (item.album?.name || ''),
    release_date: isEpisode ? (item.release_date || '') : (item.album?.release_date || ''),
    duration_ms: item.duration_ms ?? '',
    isrc: item.external_ids?.isrc || '',
    // Smallest image that is still at least ~150px, for thumbnails; largest for the card.
    art_small: pickImage(images, 150),
    art_large: pickImage(images, 300),
  };
}
function pickImage(images, min) {
  if (!images.length) return '';
  const sorted = [...images].sort((a, b) => (a.width || 0) - (b.width || 0));
  return (sorted.find((i) => (i.width || 0) >= min) || sorted[sorted.length - 1]).url;
}

export async function currentlyPlaying() {
  const data = await api('/me/player/currently-playing?additional_types=track,episode');
  if (!data || !data.item) return null;
  const progress = data.progress_ms ?? 0;
  return {
    ...toTrack(data.item),
    is_playing: !!data.is_playing,
    progress_ms: data.progress_ms ?? '',
    // Approximate wall-clock start of this play (only exact if it hasn't been paused).
    started_at: Date.now() - progress,
    context_uri: data.context?.uri || '',
  };
}

// Spotify lists a track here once it has finished playing (tracks skipped part-way
// are usually missing), newest first. played_at is roughly when it finished.
export async function recentlyPlayed(limit = 20) {
  const data = await api(`/me/player/recently-played?limit=${limit}`);
  return (data?.items || []).map((it) => ({
    ...toTrack(it.track),
    played_at: it.played_at,
    context_uri: it.context?.uri || '',
  }));
}
