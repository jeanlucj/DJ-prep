package io.github.jeanlucj.djprep

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.core.content.ContextCompat

/**
 * Runs in the background once notification access is granted. It watches Spotify's media
 * session (what the lock screen shows) and Spotify's "Device Broadcast Status" messages,
 * and logs every track change. Neither needs an internet connection.
 */
class MediaListenerService : NotificationListenerService() {

    private var msm: MediaSessionManager? = null
    private val watched = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        attach(list ?: emptyList())
    }

    private val spotifyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_SPOTIFY_METADATA) return
            val title = intent.getStringExtra("track") ?: return
            // Documented as seconds; treat very large values as milliseconds just in case.
            @Suppress("DEPRECATION")
            val length = (intent.extras?.get("length") as? Number)?.toLong() ?: 0L
            val durationMs = if (length in 1L..100_000L) length * 1000L else length
            PlayTracker.onTrack(
                applicationContext, title,
                intent.getStringExtra("artist") ?: "",
                intent.getStringExtra("album") ?: "",
                durationMs, intent.getStringExtra("id"), null, SPOTIFY,
            )
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        PlayTracker.ensureLoaded(applicationContext)
        try {
            val m = getSystemService(MediaSessionManager::class.java)
            msm = m
            val cn = ComponentName(this, MediaListenerService::class.java)
            m.addOnActiveSessionsChangedListener(sessionsChanged, cn)
            attach(m.getActiveSessions(cn))
        } catch (e: SecurityException) {
            // Notification access was revoked while connecting.
        }
        try {
            val filter = IntentFilter(ACTION_SPOTIFY_METADATA)
            ContextCompat.registerReceiver(this, spotifyReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        PlayTracker.flush(applicationContext)
        try { msm?.removeOnActiveSessionsChangedListener(sessionsChanged) } catch (e: Exception) {}
        try { unregisterReceiver(spotifyReceiver) } catch (e: Exception) {}
        for ((c, cb) in watched.values) {
            try { c.unregisterCallback(cb) } catch (e: Exception) {}
        }
        watched.clear()
        super.onListenerDisconnected()
    }

    private fun attach(controllers: List<MediaController>) {
        val wanted = controllers.filter { it.packageName == SPOTIFY }
        val tokens = wanted.map { it.sessionToken }.toSet()
        // Drop sessions that have gone away.
        val gone = watched.keys.filter { it !in tokens }
        for (t in gone) {
            val pair = watched.remove(t) ?: continue
            try { pair.first.unregisterCallback(pair.second) } catch (e: Exception) {}
        }
        // Watch new ones.
        for (c in wanted) {
            if (watched.containsKey(c.sessionToken)) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) { handleMetadata(c, metadata) }
                override fun onPlaybackStateChanged(state: PlaybackState?) { handleState(state) }
                override fun onQueueTitleChanged(title: CharSequence?) { handleMetadata(c, c.metadata) }
            }
            c.registerCallback(cb)
            watched[c.sessionToken] = Pair(c, cb)
            handleMetadata(c, c.metadata)
            handleState(c.playbackState)
        }
    }

    private fun handleMetadata(c: MediaController, m: MediaMetadata?) {
        if (m == null) return
        val title = m.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: return
        val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val album = m.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val mediaId = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val uri = if (mediaId != null && mediaId.startsWith("spotify:")) mediaId else null
        val playlist = c.queueTitle?.toString()
        PlayTracker.onTrack(applicationContext, title, artist, album, duration, uri, playlist, c.packageName)
    }

    private fun handleState(s: PlaybackState?) {
        if (s == null) return
        val playing = s.state == PlaybackState.STATE_PLAYING
        // Spotify passes through buffering/connecting/skipping states whose position is often a
        // placeholder 0 or "unknown" (-1); don't trust it, or a mid-song blip looks like a restart.
        val transient = s.state == PlaybackState.STATE_BUFFERING ||
            s.state == PlaybackState.STATE_CONNECTING ||
            s.state == PlaybackState.STATE_SKIPPING_TO_NEXT ||
            s.state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS ||
            s.state == PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM ||
            s.state == PlaybackState.STATE_NONE
        var pos = if (transient || s.position < 0L) -1L else s.position
        if (pos >= 0L && playing && s.lastPositionUpdateTime > 0L) {
            pos += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        PlayTracker.onPlayback(applicationContext, playing, pos)
    }

    companion object {
        const val SPOTIFY = "com.spotify.music"
        const val ACTION_SPOTIFY_METADATA = "com.spotify.music.metadatachanged"
    }
}
