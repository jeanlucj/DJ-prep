# DJ Prep

A phone app for rating songs as you listen on Spotify, to prepare DJ sets. You don't type the song name. The app asks Spotify what's playing, and you set four sliders:

| slider | left (0) | right (100) |
|---|---|---|
| Speed | slow | fast |
| Intensity | mellow | intense |
| Wind down / up | wind down | wind up |
| Transition (from the previous song) | bad | good, or **NA** |

A slider counts as rated only once you've touched it (an untouched slider shows a hollow, dashed thumb), so the default middle position is never saved by accident. **Save** unlocks once all four are rated, or the transition is set to NA.

It's a static web app (HTML, CSS and JavaScript, with no server), hosted free on GitHub Pages. You can install it on your Android home screen.

> **Listening offline?** The web app needs an internet connection, because it asks Spotify's servers what's playing. The native Android app in [`android/`](android/README.md) works offline, logs every song change (including skips), and saves ratings in the same format. Install it from the [Releases page](https://github.com/jeanlucj/DJ-prep/releases/latest).

## How the previous song is found

The app reads Spotify's play history (`/me/player/recently-played`) and takes the most recent track that finished before the current one started. The history has some quirks:

- **Spotify only lists tracks that finished.** A song you skipped part-way through usually isn't there, so the "previous" song may really be the one before the skip. The app compares when that track ended with when the current one started. If the gap is more than 90 seconds, it shows a warning so you can press NA.
- **The history can lag a little.** If the previous song isn't there yet, the app checks again every 15 seconds for the first few minutes.
- **Fallback:** if Spotify returns no history, the app uses the last song you rated and says so.
- With no previous song at all, the transition is set to NA automatically.

Each saved row records the previous song (`prev_*` columns), where it came from (`prev_source`: `spotify`, `last_rated` or `none`) and the gap (`prev_gap_s`), so you can filter for confident back-to-back transitions later.

## What it records

Every save is one row. If you rate a track again later, that's a new row, so you can see how consistent your ratings are.

| column | meaning |
|---|---|
| `id`, `rated_at` | unique id, UTC timestamp |
| `speed`, `intensity`, `windup`, `transition` | your ratings, 0–100; `transition` is empty (NA) if you pressed NA |
| `note` | optional free text |
| `title`, `artists`, `album`, `release_date`, `duration_ms`, `isrc` | track metadata from Spotify |
| `track_id`, `track_uri`, `type` | Spotify identifiers |
| `source`, `played_at`, `progress_ms`, `context_uri` | whether you rated it live (`now`) or from history (`recent`), when it played, how far into the track you were, and the playlist or album it was playing from |
| `prev_track_id`, `prev_title`, `prev_artists`, `prev_played_at`, `prev_source`, `prev_gap_s` | the song the transition was from |

Ratings are stored on your phone (IndexedDB). For a backup or analysis, you can:

- **Export CSV** or **Backup JSON** from the *My ratings* tab, or
- turn on **Google Sheet sync** so every rating is also written to a sheet you own (see below).

`R/read_ratings.R` reads either one into R, with examples for per-track means, back-to-back transitions, a repeatability ICC and a speed-by-intensity plot.

## Setup (about 10 minutes, done once)

### 1. Put it on GitHub Pages
1. In the repo, go to **Settings → Pages → Build and deployment**. Set Source to *Deploy from a branch*, Branch to `main` and folder to `/ (root)`, then save.
2. After a minute the app is live at `https://<your-username>.github.io/DJ-prep/`. The path is case-sensitive.

On a free GitHub plan, Pages only works for public repos. The repo contains no secrets: your Spotify Client ID is typed into the app on your phone, not saved in the code.

### 2. Register a Spotify developer app
Spotify requires Premium on the account that owns a Development Mode app.

1. Go to <https://developer.spotify.com/dashboard> and choose **Create app**.
2. Enter any name and description.
3. Under **Redirect URIs**, enter your Pages URL exactly, with the same capitals and the trailing slash: `https://<your-username>.github.io/DJ-prep/`
4. Under **Which API/SDKs are you planning to use?**, tick **Web API**.
5. Save, then copy the app's **Client ID**.

### 3. Connect on your phone
1. Open the Pages URL in Chrome on Android.
2. In **Settings**, paste the Client ID. The page also shows the redirect URI it expects; it must match step 2.3 exactly.
3. Tap **Connect Spotify** and approve. This lets the app read your playback state and recently played tracks.
4. In Chrome's ⋮ menu, choose **Add to Home screen** (or **Install app**).

## Using it
- **Now:** the track that's playing right now, refreshed every 5 seconds while the app is open. If you've started rating and the song changes, the card stays on the song you were rating and shows a *Switch* link.
- **Recent:** your last 30 finished plays. Tap one to rate it afterwards; its previous song is the next one down the list.
- **My ratings:** your history (S speed, I intensity, W wind up, T transition), plus export, backup, restore and delete.
- **Settings:** Spotify connection, whether to show your earlier ratings of the same track, and sheet sync.

## Optional: Google Sheet sync
1. Create a Google Sheet, then open **Extensions → Apps Script**.
2. Replace the code with `google-sheet/Code.gs` and save.
3. Choose **Deploy → New deployment → Web app**. Set *Execute as* to **Me** and *Who has access* to **Anyone**, then authorise.
4. Copy the URL ending in `/exec` into DJ Prep → Settings → **Apps Script URL**, and tap **Sync now**.

Ratings you made before setting this up are sent on the first sync. After that, every save, delete or restore is pushed automatically, and anything made offline is sent the next time the app opens. Rows are matched by `id`, so re-sending is harmless.

*Who has access: Anyone* is needed so a page on another site can post to the script. The URL is long and unguessable, but anyone who has it could add rows, so don't share it.

## Limitations
- Spotify no longer lets new apps read its own tempo or "energy" values (the audio-features endpoint was removed for new apps in November 2024), so your ratings are the only measure here.
- A web app can't run in the background, so the app has to be open (or reopened) to rate. Spotify keeps playing either way.
- Development Mode apps are limited to a handful of users, which is fine for personal use.

## Running locally
```sh
python3 -m http.server 8000
```
Add `http://127.0.0.1:8000/` as a second redirect URI in the Spotify dashboard, then open that address. Spotify allows `http` only for loopback addresses, not for `localhost`.

## Files
```
index.html            app page
css/style.css         styles
js/app.js             UI, sliders, previous-song logic
js/spotify.js         Spotify login (PKCE) and API calls
js/db.js              local IndexedDB store and CSV export
js/sync.js            optional Google Sheet sync
sw.js                 service worker (offline app shell)
manifest.webmanifest  install metadata
icons/                app icons
google-sheet/Code.gs  Apps Script for sheet sync
R/read_ratings.R      read the data into R
```
