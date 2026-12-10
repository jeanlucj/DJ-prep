package io.github.jeanlucj.djprep

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant

/** One continuous play of a track, as seen on the phone. */
data class Play(
    val id: Long,
    val startedAt: Long,      // epoch ms
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val trackUri: String,     // spotify:track:… when Spotify reports it
    val playlist: String,     // the player's queue title, if it gives one
    val pkg: String,          // app that played it
    val listenedMs: Long,     // time actually spent playing (0 = not yet known)
) {
    val key: String get() = Companion.key(title, artist, album)

    companion object {
        fun key(title: String, artist: String, album: String): String =
            "$title\u0001$artist\u0001$album".lowercase()
    }
}

/** Column lists shared by the database, CSV export and Google Sheet sync. */
object Cols {
    // Same columns as the web app, plus three Android-only ones at the end.
    val RATING = listOf(
        "id", "rated_at", "speed", "intensity", "windup", "transition", "note",
        "title", "artists", "album", "release_date", "duration_ms", "isrc",
        "track_id", "track_uri", "type", "source", "played_at", "progress_ms", "context_uri",
        "prev_track_id", "prev_title", "prev_artists", "prev_played_at", "prev_source", "prev_gap_s",
        "playlist", "prev_listened_s", "device",
    )
    val PLAY = listOf(
        "id", "started_at", "title", "artist", "album", "duration_ms", "listened_ms",
        "track_uri", "playlist", "app",
    )
}

class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "djprep.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE plays (id INTEGER PRIMARY KEY AUTOINCREMENT, started_at INTEGER NOT NULL, " +
                "title TEXT, artist TEXT, album TEXT, duration_ms INTEGER, track_uri TEXT, " +
                "playlist TEXT, pkg TEXT, listened_ms INTEGER)"
        )
        val cols = Cols.RATING.drop(1).joinToString(", ") { "$it TEXT" }
        db.execSQL(
            "CREATE TABLE ratings (id TEXT PRIMARY KEY, $cols, " +
                "dirty INTEGER DEFAULT 1, synced INTEGER DEFAULT 0, deleted INTEGER DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX ratings_rated_at ON ratings(rated_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ---------- plays ----------

    private fun playValues(p: Play) = ContentValues().apply {
        put("started_at", p.startedAt)
        put("title", p.title)
        put("artist", p.artist)
        put("album", p.album)
        put("duration_ms", p.durationMs)
        put("track_uri", p.trackUri)
        put("playlist", p.playlist)
        put("pkg", p.pkg)
        put("listened_ms", p.listenedMs)
    }

    @Synchronized
    fun insertPlay(p: Play): Long = writableDatabase.insert("plays", null, playValues(p))

    @Synchronized
    fun updatePlay(p: Play) {
        writableDatabase.update("plays", playValues(p), "id = ?", arrayOf(p.id.toString()))
    }

    private fun Cursor.str(col: String): String = getString(getColumnIndexOrThrow(col)) ?: ""
    private fun Cursor.lng(col: String): Long = getLong(getColumnIndexOrThrow(col))

    private fun readPlays(sql: String, args: Array<String>): List<Play> {
        val out = mutableListOf<Play>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += Play(
                    id = c.lng("id"),
                    startedAt = c.lng("started_at"),
                    title = c.str("title"),
                    artist = c.str("artist"),
                    album = c.str("album"),
                    durationMs = c.lng("duration_ms"),
                    trackUri = c.str("track_uri"),
                    playlist = c.str("playlist"),
                    pkg = c.str("pkg"),
                    listenedMs = c.lng("listened_ms"),
                )
            }
        }
        return out
    }

    fun latestPlay(): Play? = readPlays("SELECT * FROM plays ORDER BY id DESC LIMIT 1", arrayOf()).firstOrNull()

    fun recentPlays(limit: Int): List<Play> =
        readPlays("SELECT * FROM plays ORDER BY id DESC LIMIT $limit", arrayOf())

    fun playBefore(p: Play): Play? =
        readPlays("SELECT * FROM plays WHERE id < ? ORDER BY id DESC LIMIT 1", arrayOf(p.id.toString())).firstOrNull()

    fun playCount(): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM plays", null).use { c ->
        if (c.moveToFirst()) c.getLong(0) else 0L
    }

    // ---------- ratings ----------

    @Synchronized
    fun putRating(row: Map<String, String?>, dirty: Boolean, synced: Boolean, deleted: Boolean) {
        val v = ContentValues()
        for (c in Cols.RATING) v.put(c, row[c])
        v.put("dirty", if (dirty) 1 else 0)
        v.put("synced", if (synced) 1 else 0)
        v.put("deleted", if (deleted) 1 else 0)
        writableDatabase.insertWithOnConflict("ratings", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readRatings(where: String, args: Array<String>): List<Map<String, String?>> {
        val out = mutableListOf<Map<String, String?>>()
        readableDatabase.rawQuery("SELECT * FROM ratings WHERE $where ORDER BY rated_at DESC", args).use { c ->
            while (c.moveToNext()) {
                val m = linkedMapOf<String, String?>()
                for (i in 0 until c.columnCount) m[c.getColumnName(i)] = c.getString(i)
                out += m
            }
        }
        return out
    }

    fun ratings(): List<Map<String, String?>> = readRatings("deleted = 0", arrayOf())

    /** Rows that still have to go to the Google Sheet, including deletions. */
    fun pendingRatings(): List<Map<String, String?>> = readRatings("dirty = 1", arrayOf())

    fun ratingsFor(p: Play): List<Map<String, String?>> =
        if (p.trackUri.isNotBlank()) readRatings("deleted = 0 AND track_uri = ?", arrayOf(p.trackUri))
        else readRatings("deleted = 0 AND title = ? AND artists = ?", arrayOf(p.title, p.artist))

    fun ratedKeys(): Set<String> = ratings().map { "${it["title"]}\u0001${it["artists"]}".lowercase() }.toSet()

    @Synchronized
    fun markSynced(id: String) {
        val v = ContentValues().apply { put("dirty", 0); put("synced", 1) }
        writableDatabase.update("ratings", v, "id = ?", arrayOf(id))
    }

    @Synchronized
    fun hardDelete(id: String) {
        writableDatabase.delete("ratings", "id = ?", arrayOf(id))
    }

    /** Deletes a rating; if the sheet already has it, keeps a marker so the deletion is synced too. */
    @Synchronized
    fun deleteRating(row: Map<String, String?>) {
        val id = row["id"] ?: return
        if (row["synced"] == "1") {
            val v = ContentValues().apply { put("deleted", 1); put("dirty", 1) }
            writableDatabase.update("ratings", v, "id = ?", arrayOf(id))
        } else {
            hardDelete(id)
        }
    }

    companion object {
        @Volatile private var instance: Db? = null
        fun get(ctx: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(ctx.applicationContext).also { instance = it }
        }
    }
}

object Csv {
    private fun esc(v: String?): String {
        val s = v ?: ""
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun ratings(rows: List<Map<String, String?>>): String = buildString {
        append(Cols.RATING.joinToString(",")).append("\r\n")
        for (r in rows) append(Cols.RATING.joinToString(",") { esc(r[it]) }).append("\r\n")
    }

    fun plays(plays: List<Play>): String = buildString {
        append(Cols.PLAY.joinToString(",")).append("\r\n")
        for (p in plays) {
            val cells = listOf(
                p.id.toString(), Instant.ofEpochMilli(p.startedAt).toString(), p.title, p.artist, p.album,
                p.durationMs.toString(), p.listenedMs.toString(), p.trackUri, p.playlist, p.pkg,
            )
            append(cells.joinToString(",") { esc(it) }).append("\r\n")
        }
    }
}
