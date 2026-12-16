package io.github.jeanlucj.djprep

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Turns the stream of "now playing" events from Android's media controls and Spotify's
 * broadcast into a log of plays (one row per song played, skips included).
 */
object PlayTracker {
    var current: Play? = null
        private set
    var isPlaying = false
        private set

    private var positionMs = 0L
    private var positionAt = 0L
    private var accMs = 0L          // playing time accumulated for the play with id accFor
    private var playingSince = 0L
    private var accFor = -1L
    private var loaded = false

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { main.post { for (l in listeners) l() } }

    @Synchronized
    fun ensureLoaded(ctx: Context) {
        if (!loaded) {
            current = Db.get(ctx).latestPlay()
            loaded = true
        }
    }

    fun livePositionMs(): Long =
        if (isPlaying) positionMs + (System.currentTimeMillis() - positionAt) else positionMs

    private fun listenedSoFar(): Long =
        accMs + if (isPlaying && playingSince > 0) System.currentTimeMillis() - playingSince else 0L

    /** A track is (still) playing. Called by both sources; duplicates merge into one play. */
    @Synchronized
    fun onTrack(
        ctx: Context, title: String, artist: String, album: String,
        durationMs: Long, uri: String?, playlist: String?, pkg: String,
    ) {
        if (title.isBlank()) return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val cur = current
        val window = maxOf(cur?.durationMs ?: 0L, 10 * 60_000L) + 5 * 60_000L
        if (cur != null && sameTrack(cur, title, artist, uri) && now - cur.startedAt < window) {
            // Same play: fill in whatever the other source didn't have. The two sources often
            // word the same song differently (Spotify's broadcast gives only the first artist,
            // and the album can differ), so they are matched loosely rather than exactly.
            val upd = cur.copy(
                artist = if (cur.artist.isBlank() && artist.isNotBlank()) artist else cur.artist,
                album = if (cur.album.isBlank() && album.isNotBlank()) album else cur.album,
                durationMs = if (cur.durationMs <= 0L && durationMs > 0L) durationMs else cur.durationMs,
                trackUri = if (cur.trackUri.isBlank() && !uri.isNullOrBlank()) uri else cur.trackUri,
                playlist = if (cur.playlist.isBlank() && !playlist.isNullOrBlank()) playlist else cur.playlist,
            )
            if (upd != cur) {
                Db.get(ctx).updatePlay(upd)
                current = upd
                changed()
            }
            return
        }
        startNewPlay(ctx, Play(0L, now, title, artist, album, durationMs, uri ?: "", playlist ?: "", pkg, 0L))
    }

    private fun norm(s: String) = s.lowercase().trim()

    /** True if the title/artist (or Spotify URI) describe the same song as [cur]. */
    private fun sameTrack(cur: Play, title: String, artist: String, uri: String?): Boolean {
        if (!uri.isNullOrBlank() && uri == cur.trackUri) return true
        val t1 = norm(cur.title)
        val t2 = norm(title)
        val titleOk = t1 == t2 || run {
            // "Song" vs "Song - Remastered 2011" / "Song (feat. X)"
            val (short, long) = if (t1.length <= t2.length) t1 to t2 else t2 to t1
            short.isNotEmpty() && (long.startsWith("$short - ") || long.startsWith("$short ("))
        }
        if (!titleOk) return false
        val a1 = norm(cur.artist)
        val a2 = norm(artist)
        if (a1.isEmpty() || a2.isEmpty() || a1 == a2) return true
        val lead = { a: String -> a.split(",", "&", ";", " feat", " ft.", " x ").first().trim() }
        return a1.startsWith(a2) || a2.startsWith(a1) || lead(a1) == lead(a2)
    }

    /** True if the live position is within the last stretch of [p] (so position 0 means a repeat). */
    private fun nearEnd(p: Play): Boolean =
        p.durationMs > 0L && livePositionMs() >= p.durationMs - 20_000L

    private fun startNewPlay(ctx: Context, p: Play) {
        val db = Db.get(ctx)
        val now = System.currentTimeMillis()
        val cur = current
        if (cur != null && accFor == cur.id) db.updatePlay(cur.copy(listenedMs = listenedSoFar()))
        val id = db.insertPlay(p)
        current = p.copy(id = id)
        accFor = id
        accMs = 0L
        playingSince = if (isPlaying) now else 0L
        positionMs = 0L
        positionAt = now
        changed()
    }

    /** Play/pause/seek from the media controls. [posMs] < 0 means the position is unknown. */
    @Synchronized
    fun onPlayback(ctx: Context, playing: Boolean, posMs: Long) {
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val cur = current
        val live = livePositionMs()
        // The same song starting again from the top (repeat-one, or queued twice). Only counted
        // when it was near its end; going back to the start mid-song (the back button, or
        // scrubbing) stays one play. Confirm after a moment, because a track change can report
        // position 0 just before the new title arrives.
        if (cur != null && playing && posMs in 0L..4_000L && nearEnd(cur)) {
            val id = cur.id
            main.postDelayed({ confirmRepeat(ctx, id) }, 2_000L)
        }
        if (cur != null && accFor == cur.id) {
            if (isPlaying && !playing && playingSince > 0L) {
                accMs += now - playingSince
                playingSince = 0L
            }
            if (!isPlaying && playing) playingSince = now
        } else {
            accFor = cur?.id ?: -1L
            accMs = 0L
            playingSince = if (playing) now else 0L
        }
        isPlaying = playing
        positionMs = if (posMs >= 0L) posMs else live
        positionAt = now
        changed()
    }

    @Synchronized
    private fun confirmRepeat(ctx: Context, id: Long) {
        val cur = current ?: return
        if (cur.id == id && isPlaying && livePositionMs() < 10_000L) {
            startNewPlay(ctx, cur.copy(id = 0L, startedAt = System.currentTimeMillis() - livePositionMs(), listenedMs = 0L))
        }
    }

    /** Saves the playing time so far (called when the logger stops). */
    @Synchronized
    fun flush(ctx: Context) {
        val cur = current ?: return
        if (accFor == cur.id) Db.get(ctx).updatePlay(cur.copy(listenedMs = listenedSoFar()))
    }
}
