# DJ Prep for Android

A native Android version of DJ Prep that works **offline**. It reads what Spotify is playing straight from the phone (the same song details the lock screen shows), so it needs no internet connection and no Spotify developer account.

It also keeps a **play log**: every song change is recorded in the background, skips included. The "previous song" for a transition is the song that really played just before, and the app tells you if you skipped it after a few seconds.

## Install

1. On your phone, open **https://github.com/jeanlucj/DJ-prep/releases/latest** and download **DJ-Prep.apk**.
2. Open the downloaded file. Android will ask you to allow installs from your browser (or Files app) once. Allow it, then tap **Install**.
3. Later builds install the same way and update the app in place. Your ratings are kept.

## One-time setup

1. Open DJ Prep and tap **Allow notification access**, then switch on **DJ Prep** in the list.
   - On Android 13 and later, the switch may be greyed out with a "Restricted setting" message, because the app wasn't installed from an app store. Go to **Settings → Apps → DJ Prep**, tap the **⋮** menu (top right), choose **Allow restricted settings**, then try again.
2. In Spotify, open **Settings** and turn on **Device Broadcast Status** (usually under *Social* or *Playback*). This adds Spotify track IDs to the log. The app works without it, but then records only title, artist and album.
3. If your phone has aggressive battery saving, set DJ Prep to *Unrestricted* under **Settings → Apps → DJ Prep → Battery** so the logger isn't stopped.

## Using it

- **Now:** the song that's playing, with the four sliders (speed, intensity, wind down/up, transition) and the NA button, just like the web app. An untouched slider shows a grey thumb and "–", and Save unlocks once all four are set or the transition is NA. If the song changes while you're rating, the card stays on the song you were rating and offers *Switch*.
- **Recent:** the play log, newest first, with how long you listened. Tap any song to rate it afterwards; its transition is from the song logged just before it.
- **My ratings:** your ratings, with delete, **Export ratings CSV** and **Export play log CSV**. You choose where the file goes (Downloads, Google Drive, etc.).
- **Settings:** notification access status, whether to show your earlier ratings of a track, and Google Sheet sync.

## Data

Ratings use the same columns as the web app (so the same R script and Google Sheet work), plus three more:

| column | meaning |
|---|---|
| `playlist` | the playlist name, if Spotify exposes it on the phone (not guaranteed) |
| `prev_listened_s` | how long the previous song played before this one, in seconds |
| `device` | `android` |

`prev_source` is `device` when the previous song came from the play log. `release_date` and `isrc` are blank, since the phone doesn't provide them; `track_id` is filled when Spotify's Device Broadcast Status is on.

Everything is stored only on the phone unless you set up sheet sync, and **uninstalling the app deletes it**, so export or sync regularly. With sync on, ratings made offline are sent the next time you open the app with a connection.

## How it's built

There's no Android toolchain needed on your side. Every push that changes `android/` runs the GitHub workflow in `.github/workflows/android.yml`, which builds a signed APK and publishes it as a new release. The build result and log are also written to the `ci-logs` branch.

The signing key is stored in the repo (`android/keystore/djprep.jks.b64`) so that every build is signed the same way and installs as an update. Because the repo is public, anyone could sign an app with this key, but that only matters if you install an APK from somewhere other than this repo's Releases page, so don't.

Code layout:

```
app/src/main/java/io/github/jeanlucj/djprep/
  MediaListenerService.kt  background logger (media session + Spotify broadcast)
  PlayTracker.kt           turns now-playing events into the play log
  Db.kt                    SQLite storage, column lists, CSV export
  Sync.kt                  optional Google Sheet sync
  MainActivity.kt          the four screens
```
