package io.github.jeanlucj.djprep

import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

class MainActivity : AppCompatActivity() {

    // ---------- look ----------
    private val BG = Color.parseColor("#121212")
    private val SURFACE = Color.parseColor("#1E1E1E")
    private val SURFACE2 = Color.parseColor("#2A2A2A")
    private val TEXT = Color.parseColor("#F2F2F2")
    private val MUTED = Color.parseColor("#A7A7A7")
    private val ACCENT = Color.parseColor("#3DDC84")
    private val ACCENT_INK = Color.parseColor("#06210F")
    private val WARN = Color.parseColor("#F5C26B")
    private val UNSET = Color.parseColor("#5A5A5A")

    private val SLIDERS = listOf("speed", "intensity", "windup", "transition")
    private val NAMES = mapOf("speed" to "Speed", "intensity" to "Intensity", "windup" to "Wind down / up", "transition" to "Transition")
    private val ENDS = mapOf(
        "speed" to ("slow" to "fast"), "intensity" to ("mellow" to "intense"),
        "windup" to ("wind down" to "wind up"), "transition" to ("bad" to "good"),
    )
    private val HINT_NAMES = mapOf("speed" to "speed", "intensity" to "intensity", "windup" to "wind down/up", "transition" to "transition (or NA)")

    private lateinit var db: Db
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("djprep", MODE_PRIVATE) }

    // ---------- views ----------
    private lateinit var content: FrameLayout
    private val tabButtons = mutableMapOf<String, TextView>()
    private val tabViews = mutableMapOf<String, View>()
    private var currentTab = "now"
    private lateinit var syncBadge: TextView

    private lateinit var setupCard: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var rateCard: LinearLayout
    private lateinit var nextBanner: LinearLayout
    private lateinit var nextText: TextView
    private lateinit var titleTv: TextView
    private lateinit var artistTv: TextView
    private lateinit var albumTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var earlierTv: TextView
    private lateinit var prevTv: TextView
    private lateinit var naBtn: TextView
    private lateinit var noteEt: EditText
    private lateinit var saveBtn: Button
    private lateinit var hintTv: TextView
    private val seekBars = mutableMapOf<String, SeekBar>()
    private val valueTvs = mutableMapOf<String, TextView>()

    private lateinit var recentList: LinearLayout
    private lateinit var ratingsStats: TextView
    private lateinit var ratingsList: LinearLayout
    private lateinit var accessStatus: TextView
    private lateinit var sheetUrlEt: EditText
    private lateinit var syncStatus: TextView
    private lateinit var showEarlierCb: CheckBox
    private lateinit var logStats: TextView

    // ---------- rating state ----------
    private var target: Play? = null          // the play being rated
    private var targetSource = "now"          // "now" or "recent"
    private var prev: Play? = null            // the play before it in the log
    private val values = mutableMapOf<String, Int?>()
    private var transitionNA = false
    private var autoNA = false

    private val trackerListener: () -> Unit = { onTrackerChanged() }
    private val ticker = object : Runnable {
        override fun run() {
            renderStatus()
            ui.postDelayed(this, 1000L)
        }
    }

    private val exportRatings = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) writeText(uri, Csv.ratings(db.ratings()))
    }
    private val exportPlays = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) writeText(uri, Csv.plays(db.recentPlays(1_000_000)))
    }

    // =====================================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db.get(this)
        PlayTracker.ensureLoaded(this)
        for (k in SLIDERS) values[k] = null
        window.statusBarColor = BG
        window.navigationBarColor = BG
        setContentView(buildRoot())
        resetSelection()
        showTab("now")
    }

    override fun onResume() {
        super.onResume()
        PlayTracker.addListener(trackerListener)
        if (hasAccess()) {
            // After an app update Android sometimes needs a nudge to restart the logger.
            try {
                NotificationListenerService.requestRebind(ComponentName(this, MediaListenerService::class.java))
            } catch (e: Exception) {}
        }
        renderSetup()
        onTrackerChanged()
        if (currentTab != "now") showTab(currentTab)
        ui.post(ticker)
        runSync()
    }

    override fun onPause() {
        super.onPause()
        PlayTracker.removeListener(trackerListener)
        ui.removeCallbacks(ticker)
    }

    // =====================================================================
    // Small view helpers
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String = "", size: Float = 15f, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun vbox(pad: Int = 0): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
    }

    private fun hbox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun card(): LinearLayout = vbox(14).apply { background = rounded(SURFACE, 14) }

    private fun button(text: String, primary: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) ACCENT_INK else TEXT)
            background = rounded(if (primary) ACCENT else SURFACE2, 24)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            minHeight = dp(44)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) }

    private fun LinearLayout.add(v: View, top: Int = 0): View {
        addView(v, lp(top = top))
        return v
    }

    private fun scroll(child: View): ScrollView = ScrollView(this).apply {
        isFillViewport = true
        addView(child)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun fmtTime(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private val clock = DateTimeFormatter.ofPattern("MMM d, h:mm a")
    private fun fmtDate(epochMs: Long): String = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(clock)
    private fun fmtIso(iso: String?): String = try { fmtDate(Instant.parse(iso).toEpochMilli()) } catch (e: Exception) { iso ?: "" }
    private fun fmtVal(v: String?): String = if (v.isNullOrBlank()) "NA" else v

    // =====================================================================
    // Layout
    private fun buildRoot(): View {
        val root = vbox().apply { setBackgroundColor(BG) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        val header = hbox().apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }
        header.addView(tv("DJ Prep", 19f, TEXT, true), lp(0, weight = 1f))
        syncBadge = tv("", 12f, MUTED).apply {
            background = rounded(SURFACE2, 12)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            visibility = View.GONE
        }
        header.addView(syncBadge, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(header, lp())

        content = FrameLayout(this)
        root.addView(content, lp(h = 0, weight = 1f))

        tabViews["now"] = buildNow()
        tabViews["recent"] = buildRecent()
        tabViews["ratings"] = buildRatings()
        tabViews["settings"] = buildSettings()
        for (v in tabViews.values) content.addView(v, FrameLayout.LayoutParams(-1, -1))

        val bar = hbox().apply { setBackgroundColor(Color.parseColor("#181818")) }
        for ((key, label) in listOf("now" to "Now", "recent" to "Recent", "ratings" to "My ratings", "settings" to "Settings")) {
            val b = tv(label, 14f, MUTED, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(16))
                setOnClickListener { showTab(key) }
            }
            tabButtons[key] = b
            bar.addView(b, lp(0, weight = 1f))
        }
        root.addView(bar, lp())
        return root
    }

    private fun showTab(name: String) {
        currentTab = name
        for ((k, v) in tabViews) v.visibility = if (k == name) View.VISIBLE else View.GONE
        for ((k, b) in tabButtons) b.setTextColor(if (k == name) ACCENT else MUTED)
        when (name) {
            "recent" -> renderRecent()
            "ratings" -> renderRatings()
            "settings" -> renderSettings()
            else -> onTrackerChanged()
        }
    }

    // ---------------------------------------------------------------- Now
    private fun buildNow(): View {
        val col = vbox(16)

        setupCard = card()
        setupCard.add(tv("One-time setup", 16f, TEXT, true))
        setupCard.add(tv(
            "DJ Prep needs notification access to see what Spotify is playing. " +
                "It only reads the song details from the media controls.", 14f, MUTED), 6)
        setupCard.add(button("Allow notification access", true) { openAccessSettings() }, 12)
        col.add(setupCard)

        emptyText = tv("Play something on Spotify. It will show up here.", 15f, MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(48), 0, dp(48))
        }
        col.add(emptyText, 12)

        rateCard = card()
        nextBanner = hbox().apply {
            background = rounded(SURFACE2, 8)
            setPadding(dp(10), dp(6), dp(6), dp(6))
        }
        nextText = tv("", 13f, MUTED)
        nextBanner.addView(nextText, lp(0, weight = 1f))
        nextBanner.addView(tv("Switch", 14f, ACCENT, true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                resetSelection()
                PlayTracker.current?.let { showTarget(it, "now") }
            }
        }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        rateCard.add(nextBanner)

        titleTv = tv("", 18f, TEXT, true)
        artistTv = tv("", 15f, TEXT)
        albumTv = tv("", 13f, MUTED)
        statusTv = tv("", 12f, MUTED)
        rateCard.add(titleTv, 6)
        rateCard.add(artistTv)
        rateCard.add(albumTv)
        rateCard.add(statusTv, 2)
        earlierTv = tv("", 13f, MUTED).apply {
            background = rounded(SURFACE2, 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        rateCard.add(earlierTv, 10)

        for (key in SLIDERS) addSlider(rateCard, key)

        noteEt = EditText(this).apply {
            hint = "Note (optional)"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = rounded(SURFACE2, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        rateCard.add(noteEt, 14)

        saveBtn = button("Save rating", true) { save() }
        rateCard.add(saveBtn, 14)
        hintTv = tv("", 13f, MUTED).apply { gravity = Gravity.CENTER }
        rateCard.add(hintTv, 6)

        col.add(rateCard, 12)
        return scroll(col)
    }

    private fun addSlider(parent: LinearLayout, key: String) {
        val block = vbox()
        if (key == "transition") {
            block.addView(View(this).apply { setBackgroundColor(SURFACE2) }, lp(h = dp(1)))
        }
        val head = hbox()
        head.addView(tv(NAMES[key] ?: key, 16f, TEXT, true), lp(0, weight = 1f))
        val valueTv = tv("–", 16f, MUTED, true)
        valueTvs[key] = valueTv
        head.addView(valueTv, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        if (key == "transition") {
            naBtn = tv("NA", 13f, MUTED, true).apply {
                setPadding(dp(14), dp(5), dp(14), dp(5))
                background = rounded(Color.TRANSPARENT, 16, Color.parseColor("#4A4A4A"))
                setOnClickListener { setNA(!transitionNA, false) }
            }
            head.addView(naBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        }
        block.add(head, if (key == "transition") 12 else 0)
        if (key == "transition") {
            prevTv = tv("", 13f, MUTED)
            block.add(prevTv, 2)
        }

        val sb = SeekBar(this).apply {
            max = 100
            progress = 50
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) take(key, p)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) { take(key, s.progress) }
            })
        }
        seekBars[key] = sb
        block.add(sb, 2)

        val ends = hbox()
        val (l, r) = ENDS[key] ?: ("" to "")
        ends.addView(tv(l, 12f, MUTED), lp(0, weight = 1f))
        ends.addView(tv(r, 12f, MUTED), lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        block.add(ends)
        parent.add(block, 12)
    }

    // ---------------------------------------------------------------- slider logic
    private fun take(key: String, p: Int) {
        if (key == "transition" && transitionNA) return
        values[key] = p
        paint(key)
        renderReady()
    }

    private fun paint(key: String) {
        val sb = seekBars[key] ?: return
        val set = values[key] != null
        val tint = if (set) ACCENT else UNSET
        sb.progressTintList = ColorStateList.valueOf(tint)
        sb.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#3A3A3A"))
        sb.thumbTintList = ColorStateList.valueOf(if (set) TEXT else UNSET)
        sb.thumb?.alpha = if (set) 255 else 120
        val label = valueTvs[key] ?: return
        label.text = when {
            key == "transition" && transitionNA -> ""
            set -> values[key].toString()
            else -> "–"
        }
        label.setTextColor(if (set) ACCENT else MUTED)
    }

    private fun setNA(on: Boolean, auto: Boolean) {
        transitionNA = on
        autoNA = on && auto
        if (on) values["transition"] = null
        seekBars["transition"]?.let {
            it.isEnabled = !on
            it.alpha = if (on) 0.3f else 1f
            if (on) it.progress = 50
        }
        naBtn.setTextColor(if (on) BG else MUTED)
        naBtn.background = if (on) rounded(TEXT, 16) else rounded(Color.TRANSPARENT, 16, Color.parseColor("#4A4A4A"))
        paint("transition")
        renderReady()
    }

    private fun missing(): List<String> = SLIDERS.filter {
        if (it == "transition") values[it] == null && !transitionNA else values[it] == null
    }

    private fun renderReady() {
        val m = if (target == null) SLIDERS else missing()
        saveBtn.isEnabled = m.isEmpty()
        saveBtn.alpha = if (m.isEmpty()) 1f else 0.35f
        hintTv.text = if (m.isNotEmpty() && m.size < SLIDERS.size) "Still to rate: " + m.joinToString(", ") { HINT_NAMES[it] ?: it } else ""
        hintTv.visibility = if (hintTv.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun touched(): Boolean =
        SLIDERS.any { values[it] != null } || (transitionNA && !autoNA) || noteEt.text.toString().isNotBlank()

    private fun resetSelection() {
        for (k in SLIDERS) {
            values[k] = null
            seekBars[k]?.progress = 50
        }
        noteEt.setText("")
        setNA(false, false)
        for (k in SLIDERS) paint(k)
        renderReady()
    }

    // ---------------------------------------------------------------- now playing
    private fun onTrackerChanged() {
        val live = PlayTracker.current
        val t = target
        if (t == null || (!touched() && targetSource == "now")) {
            if (live != null && (t == null || live.id != t.id)) {
                resetSelection()
                showTarget(live, "now")
            } else if (live != null && t != null && live.id == t.id) {
                target = live
                renderTrackText()
            }
        }
        renderNext()
        renderStatus()
        renderVisibility()
    }

    private fun showTarget(p: Play, source: String) {
        target = p
        targetSource = source
        prev = db.playBefore(p)
        renderTrackText()
        renderPrev()
        renderEarlier()
        renderNext()
        renderStatus()
        renderReady()
        renderVisibility()
    }

    private fun renderVisibility() {
        val has = target != null
        rateCard.visibility = if (has) View.VISIBLE else View.GONE
        emptyText.visibility = if (has || !hasAccess()) View.GONE else View.VISIBLE
    }

    private fun renderTrackText() {
        val p = target ?: return
        titleTv.text = p.title
        artistTv.text = p.artist
        albumTv.text = listOf(p.album, if (p.playlist.isNotBlank()) "from ${p.playlist}" else "")
            .filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun renderStatus() {
        val p = target ?: return
        val live = PlayTracker.current
        statusTv.text = when {
            targetSource == "recent" -> "Played ${fmtDate(p.startedAt)}"
            live != null && live.id == p.id -> {
                val pos = PlayTracker.livePositionMs()
                val dur = if (p.durationMs > 0) " / ${fmtTime(p.durationMs)}" else ""
                "${if (PlayTracker.isPlaying) "Playing" else "Paused"} · ${fmtTime(pos)}$dur"
            }
            else -> "No longer playing"
        }
    }

    private fun renderNext() {
        val live = PlayTracker.current
        val t = target
        val differs = live != null && t != null && live.id != t.id
        nextBanner.visibility = if (differs) View.VISIBLE else View.GONE
        if (differs && live != null) nextText.text = "Now playing: ${live.title} — ${live.artist}"
    }

    private fun renderPrev() {
        val p = target ?: return
        val pr = prev
        if (pr == null) {
            prevTv.text = "No previous song in the log."
            prevTv.setTextColor(MUTED)
            if (values["transition"] == null && !transitionNA) setNA(true, true)
            return
        }
        if (autoNA) setNA(false, false)
        val notes = mutableListOf<String>()
        if (pr.listenedMs in 1L..29_999L) notes += "you skipped it after ${fmtTime(pr.listenedMs)}"
        val prevEnd = pr.startedAt + maxOf(pr.listenedMs, 0L)
        val gapMin = (p.startedAt - prevEnd) / 60_000L
        if (pr.listenedMs > 0 && gapMin >= 10) notes += "it played $gapMin min before this one"
        val base = "from ${pr.title} — ${pr.artist}"
        prevTv.text = if (notes.isEmpty()) base else "$base\n(${notes.joinToString("; ")})"
        prevTv.setTextColor(if (notes.isEmpty()) MUTED else WARN)
    }

    private fun renderEarlier() {
        val p = target
        if (p == null || !prefs.getBoolean("show_earlier", true)) { earlierTv.visibility = View.GONE; return }
        val rows = db.ratingsFor(p)
        if (rows.isEmpty()) { earlierTv.visibility = View.GONE; return }
        val r = rows.first()
        earlierTv.visibility = View.VISIBLE
        val times = if (rows.size == 1) "once" else "${rows.size} times"
        earlierTv.text = "You rated this $times. Last (${fmtIso(r["rated_at"])}): speed ${fmtVal(r["speed"])}, " +
            "intensity ${fmtVal(r["intensity"])}, wind ${fmtVal(r["windup"])}, transition ${fmtVal(r["transition"])}"
    }

    private fun spotifyId(uri: String): String =
        if (uri.startsWith("spotify:track:")) uri.removePrefix("spotify:track:") else ""

    private fun save() {
        val p = target ?: return
        if (missing().isNotEmpty()) return
        val pr = prev
        val live = PlayTracker.current
        val gap = if (pr != null && pr.listenedMs > 0) ((p.startedAt - (pr.startedAt + pr.listenedMs)) / 1000L).toString() else ""
        val row = linkedMapOf<String, String?>(
            "id" to UUID.randomUUID().toString(),
            "rated_at" to Instant.now().toString(),
            "speed" to values["speed"]?.toString(),
            "intensity" to values["intensity"]?.toString(),
            "windup" to values["windup"]?.toString(),
            "transition" to if (transitionNA) "" else values["transition"]?.toString(),
            "note" to noteEt.text.toString().trim(),
            "title" to p.title,
            "artists" to p.artist,
            "album" to p.album,
            "release_date" to "",
            "duration_ms" to if (p.durationMs > 0) p.durationMs.toString() else "",
            "isrc" to "",
            "track_id" to spotifyId(p.trackUri),
            "track_uri" to p.trackUri,
            "type" to "track",
            "source" to targetSource,
            "played_at" to Instant.ofEpochMilli(p.startedAt).toString(),
            "progress_ms" to if (targetSource == "now" && live?.id == p.id) PlayTracker.livePositionMs().toString() else "",
            "context_uri" to "",
            "prev_track_id" to (pr?.let { spotifyId(it.trackUri) } ?: ""),
            "prev_title" to (pr?.title ?: ""),
            "prev_artists" to (pr?.artist ?: ""),
            "prev_played_at" to (pr?.let { Instant.ofEpochMilli(it.startedAt).toString() } ?: ""),
            "prev_source" to if (pr != null) "device" else "none",
            "prev_gap_s" to gap,
            "playlist" to p.playlist,
            "prev_listened_s" to (pr?.let { if (it.listenedMs > 0) (it.listenedMs / 1000L).toString() else "" } ?: ""),
            "device" to "android",
        )
        db.putRating(row, dirty = true, synced = false, deleted = false)
        toast("Saved")
        resetSelection()
        if (live != null && live.id != p.id) showTarget(live, "now") else {
            targetSource = if (live?.id == p.id) "now" else targetSource
            renderEarlier()
        }
        runSync()
    }

    // ---------------------------------------------------------------- Recent
    private fun buildRecent(): View {
        val col = vbox(16)
        col.add(tv("Every song played on Spotify while DJ Prep was allowed to listen, newest first. " +
            "Tap one to rate it.", 14f, MUTED))
        recentList = vbox()
        col.add(recentList, 8)
        return scroll(col)
    }

    private fun listRow(title: String, sub: String, right: String?, onClick: (() -> Unit)?, extra: View? = null): View {
        val row = hbox().apply { setPadding(0, dp(10), 0, dp(10)) }
        val main = vbox()
        main.add(tv(title, 15f, TEXT, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        main.add(tv(sub, 13f, MUTED).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        row.addView(main, lp(0, weight = 1f))
        if (right != null) row.addView(tv(right, 14f, ACCENT, true).apply { setPadding(dp(8), 0, 0, 0) }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        if (extra != null) row.addView(extra, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        if (onClick != null) row.setOnClickListener { onClick() }
        val wrap = vbox()
        wrap.add(row)
        wrap.addView(View(this).apply { setBackgroundColor(Color.parseColor("#262626")) }, lp(h = dp(1)))
        return wrap
    }

    private fun renderRecent() {
        recentList.removeAllViews()
        val plays = db.recentPlays(100)
        if (plays.isEmpty()) {
            recentList.add(tv(if (hasAccess()) "Nothing logged yet." else "Allow notification access first (Now tab).", 14f, MUTED), 8)
            return
        }
        val rated = db.ratedKeys()
        for (p in plays) {
            val heard = if (p.listenedMs > 0) " · heard ${fmtTime(p.listenedMs)}" else ""
            val isRated = "${p.title}\u0001${p.artist}".lowercase() in rated
            recentList.add(listRow(p.title, "${p.artist} · ${fmtDate(p.startedAt)}$heard", if (isRated) "✓" else null, {
                resetSelection()
                showTab("now")
                val live = PlayTracker.current
                showTarget(p, if (live != null && live.id == p.id) "now" else "recent")
            }))
        }
    }

    // ---------------------------------------------------------------- My ratings
    private fun buildRatings(): View {
        val col = vbox(16)
        ratingsStats = tv("", 14f, MUTED)
        col.add(ratingsStats)
        val row = hbox()
        row.addView(button("Export ratings CSV") { exportRatings.launch("dj-prep-ratings-${LocalDate.now()}.csv") }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(button("Export play log CSV") { exportPlays.launch("dj-prep-plays-${LocalDate.now()}.csv") },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        col.add(row, 10)
        ratingsList = vbox()
        col.add(ratingsList, 8)
        return scroll(col)
    }

    private fun renderRatings() {
        val rows = db.ratings()
        val tracks = rows.map { "${it["title"]}\u0001${it["artists"]}".lowercase() }.toSet().size
        ratingsStats.text = if (rows.isEmpty()) "No ratings yet." else
            "${rows.size} rating${if (rows.size == 1) "" else "s"} of $tracks track${if (tracks == 1) "" else "s"} · " +
                "S speed, I intensity, W wind up, T transition (0–100)"
        ratingsList.removeAllViews()
        for (r in rows) {
            val after = if (!r["prev_title"].isNullOrBlank()) " · after ${r["prev_title"]}" else ""
            val note = if (!r["note"].isNullOrBlank()) " · ${r["note"]}" else ""
            val scores = "S${fmtVal(r["speed"])} I${fmtVal(r["intensity"])} W${fmtVal(r["windup"])} T${fmtVal(r["transition"])}"
            val del = tv("✕", 18f, MUTED).apply {
                setPadding(dp(12), dp(6), dp(4), dp(6))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setMessage("Delete this rating of \"${r["title"]}\"?")
                        .setPositiveButton("Delete") { _, _ ->
                            db.deleteRating(r)
                            renderRatings()
                            runSync()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            ratingsList.add(listRow(r["title"] ?: "", "${r["artists"]} · ${fmtIso(r["rated_at"])}$after$note\n$scores", null, null, del))
        }
    }

    // ---------------------------------------------------------------- Settings
    private fun buildSettings(): View {
        val col = vbox(16)
        fun section(t: String) = col.add(tv(t.uppercase(), 13f, MUTED, true), 22)

        section("Track logging")
        accessStatus = tv("", 14f, TEXT)
        col.add(accessStatus, 6)
        col.add(button("Open notification access settings") { openAccessSettings() }, 8)
        col.add(tv(
            "Also turn on Spotify → Settings → \"Device Broadcast Status\". That lets DJ Prep record " +
                "Spotify track IDs as well as titles.", 13f, MUTED), 10)
        logStats = tv("", 13f, MUTED)
        col.add(logStats, 6)

        section("Rating")
        showEarlierCb = CheckBox(this).apply {
            text = "Show my earlier ratings of the same track"
            setTextColor(TEXT)
            buttonTintList = ColorStateList.valueOf(ACCENT)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("show_earlier", checked).apply()
                renderEarlier()
            }
        }
        col.add(showEarlierCb, 4)

        section("Google Sheet sync (optional)")
        col.add(tv("Paste the web-app URL of the Apps Script in google-sheet/Code.gs (the same one the web app uses). " +
            "Ratings made offline are sent the next time you open DJ Prep with a connection.", 13f, MUTED), 6)
        sheetUrlEt = EditText(this).apply {
            hint = "https://script.google.com/macros/s/…/exec"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = rounded(SURFACE2, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        col.add(sheetUrlEt, 8)
        col.add(button("Save URL and sync now") {
            Sync.setUrl(this, sheetUrlEt.text.toString())
            if (!Sync.enabled(this)) syncStatus.text = "Enter a script.google.com URL first" else {
                syncStatus.text = "Syncing…"
                runSync()
            }
        }, 8)
        syncStatus = tv("", 13f, MUTED)
        col.add(syncStatus, 6)

        section("About")
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        col.add(tv("Version $version. Ratings and the play log are stored only on this phone unless you set up sheet sync. " +
            "Export regularly as a backup: uninstalling the app deletes them.", 13f, MUTED), 6)
        return scroll(col)
    }

    private fun renderSettings() {
        val ok = hasAccess()
        accessStatus.text = if (ok) "Notification access: allowed. Song changes are being logged." else "Notification access: not allowed yet."
        accessStatus.setTextColor(if (ok) ACCENT else WARN)
        logStats.text = "${db.playCount()} plays logged."
        showEarlierCb.isChecked = prefs.getBoolean("show_earlier", true)
        sheetUrlEt.setText(Sync.url(this))
        renderSyncStatus(null)
    }

    // ---------------------------------------------------------------- setup + sync
    private fun hasAccess(): Boolean = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun renderSetup() {
        setupCard.visibility = if (hasAccess()) View.GONE else View.VISIBLE
        renderVisibility()
    }

    private fun openAccessSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun renderSyncStatus(msg: String?) {
        val n = db.pendingRatings().size
        if (Sync.enabled(this) && n > 0) {
            syncBadge.visibility = View.VISIBLE
            syncBadge.text = "$n to sync"
        } else {
            syncBadge.visibility = View.GONE
        }
        syncStatus.text = msg ?: when {
            !Sync.enabled(this) -> "Not set up"
            n > 0 -> "$n change${if (n == 1) "" else "s"} waiting"
            else -> "Up to date"
        }
    }

    private fun runSync() {
        if (!Sync.enabled(this)) { renderSyncStatus(null); return }
        Sync.run(this) { msg -> ui.post { renderSyncStatus(msg) } }
    }

    private fun writeText(uri: Uri, text: String) {
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            toast("Exported")
        } catch (e: Exception) {
            toast("Export failed: ${e.message}")
        }
    }
}
