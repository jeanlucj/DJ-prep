package io.github.jeanlucj.djprep

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional sync to a Google Sheet through the Apps Script in google-sheet/Code.gs
 * (the same one the web app uses). Rows are upserted by id, so retries are harmless.
 */
object Sync {
    private const val PREFS = "djprep"
    private const val KEY_URL = "sheet_url"
    private val running = AtomicBoolean(false)

    fun url(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, "") ?: ""

    fun setUrl(ctx: Context, url: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, url.trim()).apply()
    }

    fun enabled(ctx: Context): Boolean = url(ctx).startsWith("https://script.google.com/")

    /** Runs in the background; [done] is called on that background thread. */
    fun run(ctx: Context, done: (String) -> Unit) {
        if (!enabled(ctx)) { done("Not set up"); return }
        if (!running.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        Thread {
            val msg = try {
                syncBlocking(app)
            } catch (e: Exception) {
                "Not synced (${e.javaClass.simpleName}); will retry later"
            } finally {
                running.set(false)
            }
            done(msg)
        }.start()
    }

    private fun syncBlocking(ctx: Context): String {
        val db = Db.get(ctx)
        val rows = db.pendingRatings()
        if (rows.isEmpty()) return "Up to date"
        val upserts = JSONArray()
        val deletes = JSONArray()
        for (r in rows) {
            if (r["deleted"] == "1") {
                deletes.put(r["id"])
            } else {
                val o = JSONObject()
                for (c in Cols.RATING) o.put(c, r[c] ?: "")
                upserts.put(o)
            }
        }
        val body = JSONObject()
            .put("columns", JSONArray(Cols.RATING))
            .put("upserts", upserts)
            .put("deletes", deletes)
            .toString()

        val conn = URL(url(ctx)).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Content-Type", "text/plain;charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) return "Sheet sync failed (HTTP $code)"
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val ok = try { JSONObject(text).optBoolean("ok") } catch (e: Exception) { false }
            if (!ok) return "Sheet sync failed: unexpected reply from the script"
        } finally {
            conn.disconnect()
        }
        for (r in rows) {
            val id = r["id"] ?: continue
            if (r["deleted"] == "1") db.hardDelete(id) else db.markSynced(id)
        }
        return "Sent ${rows.size} change${if (rows.size == 1) "" else "s"}"
    }
}
