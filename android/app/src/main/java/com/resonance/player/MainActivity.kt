package com.resonance.player

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var store: LocalStore
    private val uiHandler = Handler(Looper.getMainLooper())
    private var playJob: Job? = null
    private var lyricsJob: Job? = null

    // Playback state
    private val queue = mutableListOf<Track>()
    private var queueIndex = -1
    private var currentTrack: Track? = null
    private var currentStreamInfo: String = ""
    private var shuffleOn = false
    private var repeatMode = 0 // 0=off, 1=queue, 2=one
    private var dsp = AudioDspSettings()
    private var currentLyrics: LyricsResult? = null
    private var activeLyricIdx = -1

    // UI state
    private var activeTab = "explore"
    private var insightsRange = "all"
    private var openPlaylistId: String? = null
    private var searchResults = listOf<Track>()
    private val chatHistory = mutableListOf<AiChatMessage>()

    // Dynamic palette (Studio Hardware Dark / Light Archival)
    private var cCanvas = 0
    private var cPanel = 0
    private var cElevated = 0
    private var cInset = 0
    private var cBorder = 0
    private var cText = 0
    private var cSub = 0
    private var cAccent = 0
    private var cGreen = 0

    // Core UI containers
    private lateinit var rootFrame: FrameLayout
    private lateinit var contentHolder: FrameLayout
    private lateinit var searchInput: EditText
    private lateinit var miniDock: LinearLayout
    private lateinit var miniThumb: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlayBtn: TextView
    private lateinit var miniLikeBtn: TextView
    private val tabButtons = mutableMapOf<String, TextView>()

    // Stage Overlay
    private var stageOverlay: LinearLayout? = null
    private var stageVisualizer: VisualizerView? = null
    private var stageCover: ImageView? = null
    private var stageTitle: TextView? = null
    private var stageArtist: TextView? = null
    private var stageTelemetry: TextView? = null
    private var stageCurTime: TextView? = null
    private var stageTotTime: TextView? = null
    private var stageSeek: SeekBar? = null
    private var stagePlayBtn: TextView? = null
    private var stageLikeBtn: TextView? = null
    private var stageLyricsList: LinearLayout? = null
    private var stageLyricsBadge: TextView? = null
    private var stageBeatLed: TextView? = null
    private var stageSeeking = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            val svc = PlaybackService.instance
            val exo = svc?.getExoPlayer()
            val playing = exo?.isPlaying == true
            val posMs = exo?.currentPosition ?: 0L
            val durMs = max(0L, exo?.duration ?: 0L)

            if (stageOverlay?.visibility == View.VISIBLE) {
                val frame = svc?.audioTap?.latestFrame ?: VizFrame()
                stageVisualizer?.updateFrame(frame, playing)
                stageBeatLed?.setTextColor(if (playing && frame.beat > 0.36f) cAccent else cSub)
                if (!stageSeeking && durMs > 0L) {
                    stageSeek?.max = (durMs / 1000L).toInt().coerceAtLeast(1)
                    stageSeek?.progress = (posMs / 1000L).toInt()
                    stageCurTime?.text = fmtTime((posMs / 1000L).toInt())
                    stageTotTime?.text = fmtTime((durMs / 1000L).toInt())
                }
                stagePlayBtn?.text = if (playing) "❚❚" else "▶"
                syncActiveLyric(posMs)
            }
            miniPlayBtn.text = if (playing) "❚❚" else "▶"
            uiHandler.postDelayed(this, 33L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LocalStore(this)
        startService(Intent(this, PlaybackService::class.java))

        PlaybackService.onTrackCompleted = {
            runOnUiThread { onTrackFinished() }
        }

        buildShell()
        uiHandler.post(tickRunnable)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(tickRunnable)
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (stageOverlay?.visibility == View.VISIBLE) {
            stageOverlay?.visibility = View.GONE
            return
        }
        if (activeTab == "playlists" && openPlaylistId != null) {
            openPlaylistId = null
            renderActiveTab()
            return
        }
        super.onBackPressed()
    }

    private fun applyPalette() {
        val light = store.isLightTheme
        cCanvas = Color.parseColor(if (light) "#F3F1EB" else "#0D0E10")
        cPanel = Color.parseColor(if (light) "#FAF9F5" else "#141518")
        cElevated = Color.parseColor(if (light) "#FFFFFF" else "#1C1E22")
        cInset = Color.parseColor(if (light) "#E8E5DC" else "#08090B")
        cBorder = Color.parseColor(if (light) "#D6D2C7" else "#24262B")
        cText = Color.parseColor(if (light) "#151618" else "#F1F2F4")
        cSub = Color.parseColor(if (light) "#585A60" else "#8E939E")
        cAccent = Color.parseColor(if (light) "#E04312" else "#FF4F17")
        cGreen = Color.parseColor(if (light) "#16A34A" else "#22C55E")
        window.statusBarColor = cCanvas
        window.navigationBarColor = cPanel
    }

    private fun buildShell() {
        applyPalette()
        rootFrame = FrameLayout(this).apply { setBackgroundColor(cCanvas) }

        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ── Top Hardware Header ───────────────────────────────────────────
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cPanel)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandTitle = TextView(this).apply {
            text = "RESONANCE  ·  v1.0"
            setTextColor(cText)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val apiKeyBtn = chipBtn(if (store.geminiApiKey.isNotBlank()) "KEY ●" else "API KEY", store.geminiApiKey.isNotBlank()) {
            showApiKeyDialog()
        }
        val themeBtn = chipBtn(if (store.isLightTheme) "DARK" else "LIGHT", false) {
            store.isLightTheme = !store.isLightTheme
            buildShell()
        }
        brandRow.addView(brandTitle)
        brandRow.addView(apiKeyBtn)
        brandRow.addView(spaceX(6))
        brandRow.addView(themeBtn)

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        searchInput = EditText(this).apply {
            hint = "Search YouTube songs, artists, or URL..."
            setHintTextColor(cSub)
            setTextColor(cText)
            textSize = 13.5f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = boxDrawable(cInset, cBorder, 6)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    runSearch(text.toString())
                    true
                } else false
            }
        }
        val searchBtn = primaryBtn("GO") { runSearch(searchInput.text.toString()) }
        searchRow.addView(searchInput)
        searchRow.addView(spaceX(6))
        searchRow.addView(searchBtn)

        topBar.addView(brandRow)
        topBar.addView(searchRow)

        // ── Scrollable Tab Content ────────────────────────────────────────
        contentHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // ── Persistent Bottom Mini-Player Dock ────────────────────────────
        miniDock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cElevated)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = boxDrawable(cElevated, cBorder, 0)
            setOnClickListener { openStageOverlay() }
        }
        miniThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(cInset)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        }
        val miniMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(8)
            }
        }
        miniTitle = TextView(this).apply {
            text = currentTrack?.title ?: "No Track Loaded"
            setTextColor(cText)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniArtist = TextView(this).apply {
            text = currentTrack?.uploader ?: "Search or pick a song"
            setTextColor(cSub)
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniMeta.addView(miniTitle)
        miniMeta.addView(miniArtist)

        miniLikeBtn = TextView(this).apply {
            text = if (currentTrack != null && store.isFavorite(currentTrack!!.id)) "♥" else "♡"
            setTextColor(if (currentTrack != null && store.isFavorite(currentTrack!!.id)) cAccent else cSub)
            textSize = 20f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                currentTrack?.let { tr ->
                    val liked = store.toggleFavorite(tr)
                    syncTrackMetaUI()
                    toast(if (liked) "Saved to Favorites" else "Removed from Favorites")
                    if (activeTab == "favorites") renderActiveTab()
                }
            }
        }
        miniPlayBtn = TextView(this).apply {
            text = "▶"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = boxDrawable(cAccent, cAccent, 6)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(34))
            setOnClickListener { togglePlayPause() }
        }
        val miniNextBtn = TextView(this).apply {
            text = "⏭"
            setTextColor(cText)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { playNext() }
        }
        miniDock.addView(miniThumb)
        miniDock.addView(miniMeta)
        miniDock.addView(miniLikeBtn)
        miniDock.addView(miniPlayBtn)
        miniDock.addView(miniNextBtn)

        // ── Bottom 5-Tab Hardware Nav ─────────────────────────────────────
        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cPanel)
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        tabButtons.clear()
        val tabs = listOf(
            "explore" to "Explore",
            "favorites" to "Likes",
            "playlists" to "Lists",
            "insights" to "Insights",
            "ai" to "AI"
        )
        for ((key, label) in tabs) {
            val btn = TextView(this).apply {
                text = label.uppercase()
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    activeTab = key
                    renderActiveTab()
                }
            }
            tabButtons[key] = btn
            bottomNav.addView(btn)
        }

        mainCol.addView(topBar)
        mainCol.addView(divider())
        mainCol.addView(contentHolder)
        mainCol.addView(divider())
        mainCol.addView(miniDock)
        mainCol.addView(divider())
        mainCol.addView(bottomNav)

        rootFrame.addView(mainCol)
        buildStageOverlay()
        setContentView(rootFrame)

        syncTrackMetaUI()
        renderActiveTab()
    }

    // ── Tab Renderer ──────────────────────────────────────────────────────
    private fun renderActiveTab() {
        for ((k, btn) in tabButtons) {
            val act = k == activeTab
            btn.setTextColor(if (act) cAccent else cSub)
            btn.setTypeface(Typeface.MONOSPACE, if (act) Typeface.BOLD else Typeface.NORMAL)
        }
        contentHolder.removeAllViews()
        when (activeTab) {
            "explore" -> renderExploreView()
            "favorites" -> renderFavoritesView()
            "playlists" -> renderPlaylistsView()
            "insights" -> renderInsightsView()
            "ai" -> renderAiView()
        }
    }

    private fun renderExploreView() {
        val list = if (searchResults.isNotEmpty()) searchResults else store.getHistory().map {
            Track(it.id, it.title, it.uploader, "", it.durationSeconds, it.thumbnail)
        }.distinctBy { it.id }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hdr = TextView(this).apply {
            text = if (searchResults.isNotEmpty()) "SEARCH RESULTS (${searchResults.size})" else "RECENTLY PLAYED"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setPadding(dp(14), dp(12), dp(14), dp(6))
        }
        wrap.addView(hdr)
        if (list.isEmpty()) {
            wrap.addView(emptyHint("Search YouTube above to stream audio directly on your phone."))
        } else {
            val rv = buildTrackRecycler(list, allowReorder = false)
            wrap.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        contentHolder.addView(wrap)
    }

    private fun renderFavoritesView() {
        val favs = store.getFavorites()
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(6))
        }
        row.addView(TextView(this).apply {
            text = "FAVORITES (${favs.size})"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (favs.isNotEmpty()) {
            row.addView(primaryBtn("PLAY ALL") { playList(favs, 0) })
        }
        wrap.addView(row)
        if (favs.isEmpty()) {
            wrap.addView(emptyHint("Tap ♡ on any track to save it to Favorites."))
        } else {
            wrap.addView(buildTrackRecycler(favs, allowReorder = false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        contentHolder.addView(wrap)
    }

    private fun renderPlaylistsView() {
        val openId = openPlaylistId
        if (openId != null) {
            val pl = store.getPlaylists().find { it.id == openId }
            if (pl == null) {
                openPlaylistId = null
                renderPlaylistsView()
                return
            }
            val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(8))
            }
            top.addView(chipBtn("← BACK", false) { openPlaylistId = null; renderActiveTab() })
            top.addView(TextView(this).apply {
                text = "  ${pl.name} (${pl.tracks.size})"
                setTextColor(cText)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (pl.tracks.isNotEmpty()) {
                top.addView(primaryBtn("PLAY") { playList(pl.tracks, 0) })
            }
            wrap.addView(top)
            wrap.addView(TextView(this).apply {
                text = "DRAG HANDLE ≡ TO REORDER TRACKS"
                setTextColor(cSub)
                textSize = 9.5f
                typeface = Typeface.MONOSPACE
                setPadding(dp(14), 0, dp(14), dp(6))
            })
            if (pl.tracks.isEmpty()) {
                wrap.addView(emptyHint("Playlist is empty. Tap + on any track to add it."))
            } else {
                val rv = buildTrackRecycler(
                    pl.tracks,
                    allowReorder = true,
                    onReorder = { from, to -> store.reorderPlaylistTrack(pl.id, from, to) },
                    onRemove = { tr ->
                        store.removeTrackFromPlaylist(pl.id, tr.id)
                        renderActiveTab()
                    }
                )
                wrap.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            contentHolder.addView(wrap)
            return
        }

        val playlists = store.getPlaylists()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(16))
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hdr.addView(TextView(this).apply {
            text = "PLAYLISTS (${playlists.size})"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(primaryBtn("+ NEW") { showCreatePlaylistDialog() })
        col.addView(hdr)

        if (playlists.isEmpty()) {
            col.addView(emptyHint("Create your first playlist above."))
        } else {
            for (pl in playlists) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = boxDrawable(cPanel, cBorder, 8)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8)
                    }
                    setOnClickListener { openPlaylistId = pl.id; renderActiveTab() }
                }
                val info = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                info.addView(TextView(this).apply {
                    text = pl.name
                    setTextColor(cText)
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                })
                info.addView(TextView(this).apply {
                    text = "${pl.tracks.size} TRACKS"
                    setTextColor(cSub)
                    textSize = 10.5f
                    typeface = Typeface.MONOSPACE
                })
                card.addView(info)
                card.addView(chipBtn("PLAY", true) { if (pl.tracks.isNotEmpty()) playList(pl.tracks, 0) })
                card.addView(spaceX(6))
                card.addView(chipBtn("DEL", false) {
                    store.deletePlaylist(pl.id)
                    renderActiveTab()
                })
                col.addView(card)
            }
        }
        scroll.addView(col)
        contentHolder.addView(scroll)
    }

    private fun renderInsightsView() {
        val ins = store.computeInsights(insightsRange)
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(18))
        }

        // Timeframe + Play Top Mix bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for ((rKey, rLbl) in listOf("7d" to "7D", "30d" to "30D", "all" to "ALL")) {
            topBar.addView(chipBtn(rLbl, insightsRange == rKey) {
                insightsRange = rKey
                renderActiveTab()
            })
            topBar.addView(spaceX(4))
        }
        topBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        if (ins.topTracks.isNotEmpty()) {
            topBar.addView(primaryBtn("PLAY TOP") { playList(ins.topTracks.map { it.track }, 0) })
        }
        col.addView(topBar)

        // Persona Banner
        val personaCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxDrawable(cPanel, cBorder, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        personaCard.addView(TextView(this).apply {
            text = "● LIVE  ·  ${ins.persona}"
            setTextColor(cGreen)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
        })
        personaCard.addView(TextView(this).apply {
            text = "${ins.discoveryRate}% DISCOVERY · ${String.format("%.1f", ins.avgPlaysPerDay)} PLAYS/DAY · BEST STREAK ${ins.longestStreakDays}D"
            setTextColor(cSub)
            textSize = 10f
            typeface = Typeface.MONOSPACE
        })
        col.addView(personaCard)

        // 2x3 KPI Grid
        val hrs = ins.totalMinutes / 60
        val mins = ins.totalMinutes % 60
        val timeText = if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"
        val peakText = ins.peakHour?.let { String.format("%02d:00", it) } ?: "--:--"

        val kpiPairs = listOf(
            listOf("TOTAL PLAYS" to "${ins.totalPlays}", "LISTEN TIME" to timeText),
            listOf("UNIQUE TRACKS" to "${ins.uniqueTracks}", "ARTISTS" to "${ins.uniqueArtists}"),
            listOf("STREAK" to "${ins.currentStreakDays}d", "PEAK (${ins.peakDay})" to peakText)
        )
        for (pair in kpiPairs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
            }
            pair.forEachIndexed { idx, (lbl, v) ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = boxDrawable(cPanel, cBorder, 6)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 1) marginStart = dp(8)
                    }
                }
                cell.addView(TextView(this).apply { text = lbl; setTextColor(cSub); textSize = 9.5f; typeface = Typeface.MONOSPACE })
                cell.addView(TextView(this).apply {
                    text = v
                    setTextColor(if (lbl.startsWith("LISTEN") || lbl.startsWith("PEAK")) cAccent else cText)
                    textSize = 20f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                })
                row.addView(cell)
            }
            col.addView(row)
        }

        // 14-Day Daily Activity Chart
        col.addView(buildBarChartCard(
            "14-DAY DAILY ACTIVITY · TODAY: ${ins.dailyActivity.lastOrNull()?.count ?: 0}",
            ins.dailyActivity.map { it.count },
            highlightIdx = ins.dailyActivity.lastIndex
        ))

        // 24-Hour Clock Histogram
        col.addView(buildBarChartCard(
            "24-HOUR CLOCK · PEAK $peakText",
            ins.hourlyDistribution.toList(),
            highlightIdx = ins.peakHour ?: -1
        ))

        // Top Tracks
        col.addView(TextView(this).apply {
            text = "TOP TRACKS / ON REPEAT"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setPadding(dp(2), dp(14), 0, dp(6))
        })
        if (ins.topTracks.isEmpty()) {
            col.addView(emptyHint("Play tracks to populate your live Insights."))
        } else {
            ins.topTracks.take(8).forEachIndexed { i, stat ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = boxDrawable(cPanel, cBorder, 6)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(6)
                    }
                    setOnClickListener { playTrack(stat.track) }
                }
                row.addView(TextView(this).apply {
                    text = String.format("%02d", i + 1)
                    setTextColor(if (i == 0) cAccent else cSub)
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    layoutParams = LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                val meta = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                meta.addView(TextView(this).apply { text = stat.track.title; setTextColor(cText); textSize = 12.5f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                meta.addView(TextView(this).apply { text = "${stat.track.uploader} · ${stat.sharePct}%"; setTextColor(cSub); textSize = 10.5f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                row.addView(meta)
                row.addView(TextView(this).apply {
                    text = "${stat.count}x"
                    setTextColor(cAccent)
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                })
                col.addView(row)
            }
        }

        scroll.addView(col)
        contentHolder.addView(scroll)
    }

    private fun buildBarChartCard(title: String, values: List<Int>, highlightIdx: Int): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxDrawable(cPanel, cBorder, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        card.addView(TextView(this).apply {
            text = title
            setTextColor(cSub)
            textSize = 10f
            typeface = Typeface.MONOSPACE
        })
        val maxVal = max(1, values.maxOrNull() ?: 1)
        val barsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)).apply {
                topMargin = dp(8)
            }
        }
        values.forEachIndexed { idx, v ->
            val pct = if (v > 0) max(0.10f, v.toFloat() / maxVal) else 0.04f
            val bar = View(this).apply {
                setBackgroundColor(if (idx == highlightIdx && v > 0) cAccent else if (v > 0) cSub else cBorder)
                layoutParams = LinearLayout.LayoutParams(0, max(dp(3), (dp(70) * pct).toInt()), 1f).apply {
                    marginStart = dp(1)
                    marginEnd = dp(1)
                }
            }
            barsRow.addView(bar)
        }
        card.addView(barsRow)
        return card
    }

    private fun renderAiView() {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(6))
        }
        hdr.addView(TextView(this).apply {
            text = "GEMINI AI CURATOR"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(chipBtn(if (store.geminiApiKey.isNotBlank()) "CHANGE KEY" else "SET API KEY", store.geminiApiKey.isBlank()) {
            showApiKeyDialog()
        })
        wrap.addView(hdr)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val msgCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }

        if (chatHistory.isEmpty()) {
            val chips = listOf(
                "Recommend 5 tracks similar to what's playing",
                "Late-night focus electronic mix (6 tracks)",
                "High-energy anime & game OST set (6 tracks)"
            )
            for (prompt in chips) {
                msgCol.addView(chipBtn(prompt, false) { sendAiPrompt(prompt) }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(6)
                    }
                })
            }
        } else {
            for (msg in chatHistory) {
                val bubble = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = boxDrawable(if (msg.role == "user") cElevated else cPanel, if (msg.role == "user") cAccent else cBorder, 8)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                }
                bubble.addView(TextView(this).apply {
                    text = msg.text
                    setTextColor(cText)
                    textSize = 13f
                })
                for (s in msg.suggestions) {
                    val sRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = boxDrawable(cInset, cBorder, 6)
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(6)
                        }
                    }
                    val info = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    info.addView(TextView(this).apply { text = s.query; setTextColor(cText); textSize = 12f; setTypeface(null, Typeface.BOLD) })
                    if (s.reason.isNotBlank()) {
                        info.addView(TextView(this).apply { text = s.reason; setTextColor(cSub); textSize = 10.5f })
                    }
                    sRow.addView(info)
                    sRow.addView(primaryBtn("▶") { resolveAndPlayQuery(s.query) })
                    bubble.addView(sRow)
                }
                msgCol.addView(bubble)
            }
        }
        scroll.addView(msgCol)
        wrap.addView(scroll)

        val inputBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(cPanel)
        }
        val aiInput = EditText(this).apply {
            hint = "Ask Gemini for songs or a mood mix..."
            setHintTextColor(cSub)
            setTextColor(cText)
            textSize = 13f
            isSingleLine = true
            background = boxDrawable(cInset, cBorder, 6)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sendBtn = primaryBtn("SEND") {
            val q = aiInput.text.toString().trim()
            if (q.isNotEmpty()) {
                aiInput.setText("")
                sendAiPrompt(q)
            }
        }
        inputBar.addView(aiInput)
        inputBar.addView(spaceX(6))
        inputBar.addView(sendBtn)
        wrap.addView(inputBar)
        contentHolder.addView(wrap)
    }

    // ── Track RecyclerView with Native Touch Drag-and-Drop (ItemTouchHelper) ─
    private fun buildTrackRecycler(
        tracks: List<Track>,
        allowReorder: Boolean,
        onReorder: ((Int, Int) -> Unit)? = null,
        onRemove: ((Track) -> Unit)? = null
    ): RecyclerView {
        val items = tracks.toMutableList()
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
        }

        var touchHelper: ItemTouchHelper? = null

        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount(): Int = items.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(10), dp(8))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(row) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val row = holder.itemView as LinearLayout
                row.removeAllViews()
                val tr = items[position]
                val isPlaying = currentTrack?.id == tr.id
                row.setBackgroundColor(if (isPlaying) cElevated else cCanvas)

                if (allowReorder) {
                    val grip = TextView(this@MainActivity).apply {
                        text = "≡"
                        setTextColor(cSub)
                        textSize = 20f
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(34), dp(40))
                        setOnTouchListener { _, ev ->
                            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                                touchHelper?.startDrag(holder)
                            }
                            true
                        }
                    }
                    row.addView(grip)
                }

                val thumb = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(cInset)
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                }
                ImageLoader.load(lifecycleScope, tr.thumbnail, thumb)
                row.addView(thumb)

                val meta = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(10)
                        marginEnd = dp(6)
                    }
                }
                meta.addView(TextView(this@MainActivity).apply {
                    text = tr.title
                    setTextColor(if (isPlaying) cAccent else cText)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                meta.addView(TextView(this@MainActivity).apply {
                    text = if (tr.duration.isNotBlank()) "${tr.uploader} · ${tr.duration}" else tr.uploader
                    setTextColor(cSub)
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(meta)

                val likeBtn = TextView(this@MainActivity).apply {
                    val liked = store.isFavorite(tr.id)
                    text = if (liked) "♥" else "♡"
                    setTextColor(if (liked) cAccent else cSub)
                    textSize = 18f
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    setOnClickListener {
                        store.toggleFavorite(tr)
                        notifyItemChanged(holder.bindingAdapterPosition)
                        syncTrackMetaUI()
                    }
                }
                row.addView(likeBtn)

                val menuBtn = TextView(this@MainActivity).apply {
                    text = "+"
                    setTextColor(cText)
                    textSize = 18f
                    gravity = Gravity.CENTER
                    background = boxDrawable(cPanel, cBorder, 5)
                    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                    setOnClickListener { showTrackActionSheet(tr, onRemove) }
                }
                row.addView(menuBtn)

                row.setOnClickListener { playTrack(tr) }
            }
        }

        if (allowReorder && onReorder != null) {
            touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
            ) {
                override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                    val from = vh.bindingAdapterPosition
                    val to = target.bindingAdapterPosition
                    if (from < 0 || to < 0 || from == to) return false
                    val moved = items.removeAt(from)
                    items.add(to, moved)
                    adapter.notifyItemMoved(from, to)
                    onReorder(from, to)
                    return true
                }
                override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
                override fun isLongPressDragEnabled(): Boolean = true
            })
            touchHelper.attachToRecyclerView(rv)
        }

        rv.adapter = adapter
        return rv
    }

    // ── Fullscreen Listening Room Stage (6-Style Visualizer + Lyrics + DSP) ─
    private fun buildStageOverlay() {
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cCanvas)
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            setBackgroundColor(cPanel)
        }
        top.addView(chipBtn("↓ CLOSE", false) { overlay.visibility = View.GONE })
        stageTelemetry = TextView(this).apply {
            text = "LISTENING ROOM"
            setTextColor(cSub)
            textSize = 10f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        top.addView(stageTelemetry)
        top.addView(chipBtn("QUEUE", false) { showQueueDialog() })
        top.addView(spaceX(6))
        top.addView(chipBtn("STUDIO", true) { showAudioStudioDialog() })
        overlay.addView(top)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        stageCover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = boxDrawable(cInset, cBorder, 10)
            layoutParams = LinearLayout.LayoutParams(dp(210), dp(210))
        }
        body.addView(stageCover)

        // 6-Style Signal Analyzer Card
        val vizCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxDrawable(cInset, cBorder, 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        val vizHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        vizHeader.addView(TextView(this).apply {
            text = "SIGNAL ANALYZER"
            setTextColor(cSub)
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        stageBeatLed = TextView(this).apply {
            text = "● BEAT"
            setTextColor(cSub)
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
        }
        vizHeader.addView(stageBeatLed)
        vizCard.addView(vizHeader)

        val styleScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        val styleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val styleDefs = listOf(
            "spectrum" to "SPECTRUM",
            "pulse" to "PULSE",
            "scope" to "SCOPE",
            "mirror" to "MIRROR",
            "ribbon" to "RIBBON",
            "vu" to "VU METER"
        )
        val styleBtns = mutableListOf<Pair<String, TextView>>()
        fun refreshStyleBtns() {
            for ((k, b) in styleBtns) {
                val act = store.vizStyle == k
                b.background = boxDrawable(if (act) cElevated else cPanel, if (act) cAccent else cBorder, 4)
                b.setTextColor(if (act) cAccent else cSub)
            }
        }
        for ((k, lbl) in styleDefs) {
            val b = TextView(this).apply {
                text = lbl
                textSize = 9.5f
                typeface = Typeface.MONOSPACE
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(5)
                }
                setOnClickListener {
                    store.vizStyle = k
                    stageVisualizer?.style = k
                    refreshStyleBtns()
                }
            }
            styleBtns.add(k to b)
            styleRow.addView(b)
        }
        refreshStyleBtns()
        styleScroll.addView(styleRow)
        vizCard.addView(styleScroll)

        stageVisualizer = VisualizerView(this).apply {
            style = store.vizStyle
            isLight = store.isLightTheme
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(138)).apply {
                topMargin = dp(8)
            }
        }
        vizCard.addView(stageVisualizer)
        body.addView(vizCard)

        // Track meta + Heart
        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        val metaCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        stageTitle = TextView(this).apply { text = "No Track Loaded"; setTextColor(cText); textSize = 17f; setTypeface(null, Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        stageArtist = TextView(this).apply { text = "Select a track"; setTextColor(cSub); textSize = 12.5f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        metaCol.addView(stageTitle)
        metaCol.addView(stageArtist)
        stageLikeBtn = TextView(this).apply {
            text = "♡"
            setTextColor(cSub)
            textSize = 24f
            setPadding(dp(10), dp(4), dp(6), dp(4))
            setOnClickListener {
                currentTrack?.let { tr ->
                    store.toggleFavorite(tr)
                    syncTrackMetaUI()
                }
            }
        }
        metaRow.addView(metaCol)
        metaRow.addView(stageLikeBtn)
        body.addView(metaRow)

        // Scrubber
        val scrubRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        stageCurTime = TextView(this).apply { text = "0:00"; setTextColor(cSub); textSize = 11f; typeface = Typeface.MONOSPACE }
        stageSeek = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) stageCurTime?.text = fmtTime(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { stageSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    stageSeeking = false
                    PlaybackService.instance?.getExoPlayer()?.seekTo((sb?.progress ?: 0) * 1000L)
                }
            })
        }
        stageTotTime = TextView(this).apply { text = "0:00"; setTextColor(cSub); textSize = 11f; typeface = Typeface.MONOSPACE }
        scrubRow.addView(stageCurTime)
        scrubRow.addView(stageSeek)
        scrubRow.addView(stageTotTime)
        body.addView(scrubRow)

        // Transport Buttons
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val shufBtn = chipBtn("SHUF", shuffleOn) {
            shuffleOn = !shuffleOn
            toast("Shuffle: ${if (shuffleOn) "ON" else "OFF"}")
        }
        val prevBtn = chipBtn("⏮", false) { playPrev() }
        stagePlayBtn = primaryBtn("▶") { togglePlayPause() }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(42)).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
            }
        }
        val nextBtn = chipBtn("⏭", false) { playNext() }
        val repBtn = chipBtn("REP", repeatMode > 0) {
            repeatMode = (repeatMode + 1) % 3
            val label = when (repeatMode) { 1 -> "Queue"; 2 -> "Repeat One"; else -> "Off" }
            toast("Repeat: $label")
        }
        ctrlRow.addView(shufBtn); ctrlRow.addView(spaceX(6))
        ctrlRow.addView(prevBtn)
        ctrlRow.addView(stagePlayBtn)
        ctrlRow.addView(nextBtn); ctrlRow.addView(spaceX(6))
        ctrlRow.addView(repBtn)
        body.addView(ctrlRow)

        // Synced Lyrics Panel + Manual Search button
        val lyrCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxDrawable(cPanel, cBorder, 8)
            setPadding(dp(12), dp(10), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
        }
        val lyrTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stageLyricsBadge = TextView(this).apply {
            text = "LYRICS · IDLE"
            setTextColor(cSub)
            textSize = 10f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        lyrTop.addView(stageLyricsBadge)
        lyrTop.addView(chipBtn("SEARCH LYRICS", false) { showManualLyricsDialog() })
        lyrCard.addView(lyrTop)

        stageLyricsList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        lyrCard.addView(stageLyricsList)
        body.addView(lyrCard)

        scroll.addView(body)
        overlay.addView(scroll)
        stageOverlay = overlay
        rootFrame.addView(overlay)
    }

    private fun openStageOverlay() {
        stageOverlay?.visibility = View.VISIBLE
        syncTrackMetaUI()
        renderStageLyrics()
    }

    // ── Audio Studio Dialog (Adjustable Slowed+Reverb, Nightcore, Pitch, Reverb, EQ) ─
    private fun showAudioStudioDialog() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(cPanel)
        }

        val speedLbl = TextView(this).apply { setTextColor(cAccent); textSize = 11f; typeface = Typeface.MONOSPACE }
        val pitchLbl = TextView(this).apply { setTextColor(cAccent); textSize = 11f; typeface = Typeface.MONOSPACE }
        val revLbl = TextView(this).apply { setTextColor(cAccent); textSize = 11f; typeface = Typeface.MONOSPACE }

        val speedBar = SeekBar(this).apply { max = 150 } // 0.50 .. 2.00
        val pitchBar = SeekBar(this).apply { max = 48 }  // -12.0 .. +12.0 (0.5 st)
        val revBar = SeekBar(this).apply { max = 100 }
        lateinit var tapeBtn: TextView

        fun syncLabels() {
            speedLbl.text = "PLAYBACK SPEED: ${String.format("%.2fx", dsp.speed)}"
            pitchLbl.text = "VOICE PITCH: ${if (dsp.pitchSemitones > 0) "+" else ""}${String.format("%.1f", dsp.pitchSemitones)} st"
            revLbl.text = "REVERB MIX: ${dsp.reverbMix}%"
            speedBar.progress = ((dsp.speed - 0.5f) * 100f).toInt().coerceIn(0, 150)
            pitchBar.progress = ((dsp.pitchSemitones + 12f) * 2f).toInt().coerceIn(0, 48)
            revBar.progress = dsp.reverbMix.coerceIn(0, 100)
            tapeBtn.text = if (dsp.tapeLink) "TAPE PITCH LINK: ON" else "TAPE PITCH LINK: OFF"
            tapeBtn.setTextColor(if (dsp.tapeLink) cAccent else cSub)
        }

        fun pushDsp() {
            PlaybackService.instance?.applyDspSettings(dsp)
            syncLabels()
        }

        // Vibe Presets
        val vibeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        vibeRow.addView(chipBtn("NORMAL", dsp.vibe == "normal") {
            dsp = dsp.copy(vibe = "normal", speed = 1.0f, pitchSemitones = 0f, tapeLink = false, reverbMix = 0)
            pushDsp()
        })
        vibeRow.addView(spaceX(6))
        vibeRow.addView(chipBtn("SLOWED+REV", dsp.vibe == "slowed") {
            dsp = dsp.copy(vibe = "slowed", speed = 0.85f, pitchSemitones = 0f, tapeLink = true, reverbMix = 50)
            pushDsp()
        })
        vibeRow.addView(spaceX(6))
        vibeRow.addView(chipBtn("NIGHTCORE", dsp.vibe == "nightcore") {
            dsp = dsp.copy(vibe = "nightcore", speed = 1.22f, pitchSemitones = 0f, tapeLink = true, reverbMix = 0)
            pushDsp()
        })
        col.addView(vibeRow)

        tapeBtn = chipBtn("TAPE PITCH LINK", dsp.tapeLink) {
            dsp = dsp.copy(tapeLink = !dsp.tapeLink)
            pushDsp()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        col.addView(tapeBtn)

        speedBar.setOnSeekBarChangeListener(simpleSeek { p ->
            dsp = dsp.copy(speed = 0.5f + p / 100f)
            pushDsp()
        })
        pitchBar.setOnSeekBarChangeListener(simpleSeek { p ->
            dsp = dsp.copy(pitchSemitones = (p / 2f) - 12f)
            pushDsp()
        })
        revBar.setOnSeekBarChangeListener(simpleSeek { p ->
            dsp = dsp.copy(reverbMix = p)
            pushDsp()
        })

        col.addView(speedLbl.apply { setPadding(0, dp(10), 0, dp(2)) })
        col.addView(speedBar)
        col.addView(pitchLbl.apply { setPadding(0, dp(8), 0, dp(2)) })
        col.addView(pitchBar)
        col.addView(revLbl.apply { setPadding(0, dp(8), 0, dp(2)) })
        col.addView(revBar)

        // EQ Presets
        col.addView(TextView(this).apply {
            text = "EQUALIZER PRESETS"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(12), 0, dp(6))
        })
        val eqMap = mapOf(
            "flat" to intArrayOf(0, 0, 0, 0, 0),
            "bass" to intArrayOf(7, 4, 0, -1, 1),
            "vocal" to intArrayOf(-2, 1, 5, 4, 1),
            "warm" to intArrayOf(4, 3, 1, -2, -3),
            "bright" to intArrayOf(-1, 0, 2, 5, 6)
        )
        val eqRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((name, bands) in eqMap) {
            eqRow.addView(chipBtn(name.uppercase(), dsp.eqPreset == name) {
                dsp = dsp.copy(eqPreset = name, eqBands = bands.copyOf())
                pushDsp()
                toast("EQ: ${name.uppercase()}")
            })
            eqRow.addView(spaceX(4))
        }
        col.addView(eqRow)

        syncLabels()
        scroll.addView(col)
        AlertDialog.Builder(this)
            .setTitle("Audio Studio DSP")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .show()
    }

    // ── Queue Modal with Native Touch Drag-and-Drop ───────────────────────
    private fun showQueueDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cCanvas)
            setPadding(0, dp(8), 0, dp(8))
        }
        if (queue.isEmpty()) {
            wrap.addView(emptyHint("Queue is empty."))
        } else {
            val rv = buildTrackRecycler(
                queue,
                allowReorder = true,
                onReorder = { from, to ->
                    if (from in queue.indices && to in queue.indices) {
                        val cur = queue.getOrNull(queueIndex)
                        val moved = queue.removeAt(from)
                        queue.add(to, moved)
                        if (cur != null) queueIndex = queue.indexOf(cur)
                    }
                },
                onRemove = { tr ->
                    val idx = queue.indexOf(tr)
                    if (idx >= 0) {
                        queue.removeAt(idx)
                        if (idx < queueIndex) queueIndex--
                    }
                }
            )
            wrap.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))
        }
        AlertDialog.Builder(this)
            .setTitle("Up Next Queue (${queue.size}) · Drag ≡ to Reorder")
            .setView(wrap)
            .setNegativeButton("Clear") { _, _ -> queue.clear(); queueIndex = -1 }
            .setPositiveButton("Close", null)
            .show()
    }

    // ── Playback & Actions ────────────────────────────────────────────────
    private fun runSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        toast("Searching YouTube...")
        lifecycleScope.launch {
            try {
                searchResults = YouTubeExtractor.search(q, 25)
                activeTab = "explore"
                renderActiveTab()
                if (searchResults.isEmpty()) toast("No results found")
            } catch (e: Exception) {
                toast("Search failed: ${e.message}")
            }
        }
    }

    private fun playList(tracks: List<Track>, startIdx: Int) {
        if (tracks.isEmpty()) return
        queue.clear()
        queue.addAll(tracks)
        queueIndex = startIdx.coerceIn(0, queue.lastIndex)
        playTrack(queue[queueIndex], keepQueue = true)
    }

    private fun playTrack(track: Track, keepQueue: Boolean = false) {
        if (!keepQueue) {
            val existing = queue.indexOfFirst { it.id == track.id }
            if (existing >= 0) {
                queueIndex = existing
            } else {
                queue.add(max(0, queueIndex + 1), track)
                queueIndex = max(0, queueIndex + 1).coerceAtMost(queue.lastIndex)
            }
        }

        currentTrack = track
        currentStreamInfo = "RESOLVING STREAM..."
        syncTrackMetaUI()
        fetchLyrics(track)

        playJob?.cancel()
        playJob = lifecycleScope.launch {
            try {
                val stream = YouTubeExtractor.resolveAudioStream(track.id)
                val updated = if (track.durationSeconds <= 0 && stream.durationSeconds > 0) {
                    track.copy(durationSeconds = stream.durationSeconds)
                } else track
                currentTrack = updated
                currentStreamInfo = "${stream.codec} · ${stream.bitrateKbps}kbps"
                PlaybackService.instance?.playStream(updated, stream)
                if (store.recordPlay(updated) && activeTab == "insights") {
                    renderActiveTab()
                }
                syncTrackMetaUI()
                if (activeTab == "explore") renderActiveTab()
            } catch (e: Exception) {
                currentStreamInfo = "ERROR"
                syncTrackMetaUI()
                toast("Playback error: ${e.message}")
            }
        }
    }

    private fun resolveAndPlayQuery(query: String) {
        toast("Finding $query...")
        lifecycleScope.launch {
            try {
                val hits = YouTubeExtractor.search(query, 3)
                if (hits.isNotEmpty()) playTrack(hits[0])
                else toast("No track found for $query")
            } catch (e: Exception) {
                toast("Error: ${e.message}")
            }
        }
    }

    private fun togglePlayPause() {
        val exo = PlaybackService.instance?.getExoPlayer() ?: return
        if (exo.isPlaying) exo.pause() else exo.play()
    }

    private fun playNext() {
        if (queue.isEmpty()) return
        if (repeatMode == 2 && currentTrack != null) {
            playTrack(currentTrack!!, keepQueue = true)
            return
        }
        val next = if (shuffleOn && queue.size > 1) {
            (queue.indices - queueIndex).random()
        } else {
            val n = queueIndex + 1
            if (n < queue.size) n else if (repeatMode == 1) 0 else -1
        }
        if (next in queue.indices) {
            queueIndex = next
            playTrack(queue[next], keepQueue = true)
        }
    }

    private fun playPrev() {
        if (queue.isEmpty()) return
        val prev = if (queueIndex > 0) queueIndex - 1 else queue.lastIndex
        queueIndex = prev
        playTrack(queue[prev], keepQueue = true)
    }

    private fun onTrackFinished() {
        if (repeatMode == 2 && currentTrack != null) {
            PlaybackService.instance?.getExoPlayer()?.let {
                it.seekTo(0)
                it.play()
            }
            return
        }
        playNext()
    }

    private fun fetchLyrics(track: Track, overrideTitle: String? = null, overrideArtist: String? = null) {
        currentLyrics = null
        activeLyricIdx = -1
        stageLyricsBadge?.text = "LYRICS · SEARCHING..."
        stageLyricsList?.removeAllViews()
        lyricsJob?.cancel()
        lyricsJob = lifecycleScope.launch {
            val res = LyricsRepository.fetchLyrics(
                overrideTitle ?: track.title,
                overrideArtist ?: track.uploader,
                track.durationSeconds
            )
            currentLyrics = res
            renderStageLyrics()
        }
    }

    private fun renderStageLyrics() {
        val list = stageLyricsList ?: return
        list.removeAllViews()
        val res = currentLyrics
        if (res == null || res.lines.isEmpty()) {
            stageLyricsBadge?.text = "LYRICS · NOT FOUND"
            list.addView(emptyHint("No lyrics matched automatically. Tap SEARCH LYRICS to edit title/artist."))
            return
        }
        stageLyricsBadge?.text = "LYRICS · ${res.source}"
        res.lines.forEachIndexed { idx, line ->
            val tv = TextView(this).apply {
                text = line.text
                setTextColor(if (idx == activeLyricIdx) cText else cSub)
                textSize = if (idx == activeLyricIdx) 16f else 14f
                setTypeface(null, if (idx == activeLyricIdx) Typeface.BOLD else Typeface.NORMAL)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                if (line.timeMs != null) {
                    setOnClickListener {
                        PlaybackService.instance?.getExoPlayer()?.seekTo(line.timeMs)
                    }
                }
            }
            list.addView(tv)
        }
    }

    private fun syncActiveLyric(posMs: Long) {
        val res = currentLyrics ?: return
        if (!res.synced) return
        var active = -1
        for (i in res.lines.indices) {
            val t = res.lines[i].timeMs ?: continue
            if (t <= posMs) active = i else break
        }
        if (active == activeLyricIdx) return
        activeLyricIdx = active
        val list = stageLyricsList ?: return
        for (i in 0 until list.childCount) {
            val tv = list.getChildAt(i) as? TextView ?: continue
            val isCur = i == active
            tv.setTextColor(if (isCur) cAccent else cSub)
            tv.setTypeface(null, if (isCur) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun sendAiPrompt(prompt: String) {
        chatHistory.add(AiChatMessage("user", prompt))
        renderActiveTab()
        lifecycleScope.launch {
            try {
                val reply = GeminiClient.chat(
                    store.geminiApiKey,
                    prompt,
                    store.getHistory(),
                    chatHistory,
                    currentTrack
                )
                chatHistory.add(reply)
            } catch (e: Exception) {
                chatHistory.add(AiChatMessage("assistant", e.message ?: "Gemini request failed"))
            }
            if (activeTab == "ai") renderActiveTab()
        }
    }

    // ── Dialogs ───────────────────────────────────────────────────────────
    private fun showApiKeyDialog() {
        val inp = EditText(this).apply {
            hint = "AIzaSy..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(store.geminiApiKey)
        }
        val status = store.getMaskedApiKey()?.let { "Current: $it" } ?: "Not configured"
        AlertDialog.Builder(this)
            .setTitle("Gemini AI API Key")
            .setMessage("$status\nStored locally on your device for Gemini 2.5 Flash.")
            .setView(inp)
            .setPositiveButton("Save") { _, _ ->
                store.geminiApiKey = inp.text.toString().trim()
                toast(if (store.geminiApiKey.isNotBlank()) "Gemini API key saved" else "API key cleared")
                buildShell()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCreatePlaylistDialog() {
        val inp = EditText(this).apply { hint = "Playlist name..." }
        AlertDialog.Builder(this)
            .setTitle("New Playlist")
            .setView(inp)
            .setPositiveButton("Create") { _, _ ->
                val name = inp.text.toString().trim()
                if (name.isNotEmpty()) {
                    store.createPlaylist(name)
                    renderActiveTab()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showManualLyricsDialog() {
        val tr = currentTrack ?: return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val tIn = EditText(this).apply { hint = "Song Title"; setText(tr.title) }
        val aIn = EditText(this).apply { hint = "Artist (optional)"; setText(tr.uploader) }
        box.addView(tIn)
        box.addView(aIn)
        AlertDialog.Builder(this)
            .setTitle("Manual Lyrics Search")
            .setView(box)
            .setPositiveButton("Find") { _, _ ->
                fetchLyrics(tr, tIn.text.toString().trim(), aIn.text.toString().trim())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTrackActionSheet(track: Track, onRemove: ((Track) -> Unit)?) {
        val options = mutableListOf("Play Next", "Add to Queue", "Add to Playlist")
        if (onRemove != null) options.add("Remove from List")
        AlertDialog.Builder(this)
            .setTitle(track.title)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Play Next" -> {
                        val pos = max(0, queueIndex + 1).coerceAtMost(queue.size)
                        queue.add(pos, track)
                        toast("Playing next: ${track.title}")
                    }
                    "Add to Queue" -> {
                        queue.add(track)
                        toast("Added to queue")
                    }
                    "Add to Playlist" -> showPlaylistPickerDialog(track)
                    "Remove from List" -> onRemove?.invoke(track)
                }
            }
            .show()
    }

    private fun showPlaylistPickerDialog(track: Track) {
        val pls = store.getPlaylists()
        if (pls.isEmpty()) {
            toast("Create a playlist first in Lists tab")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Add to Playlist")
            .setItems(pls.map { "${it.name} (${it.tracks.size})" }.toTypedArray()) { _, idx ->
                store.addTrackToPlaylist(pls[idx].id, track)
                toast("Added to ${pls[idx].name}")
            }
            .show()
    }

    private fun syncTrackMetaUI() {
        val tr = currentTrack
        miniTitle.text = tr?.title ?: "No Track Loaded"
        miniArtist.text = if (tr != null) "${tr.uploader} · $currentStreamInfo" else "Search or pick a song"
        val liked = tr != null && store.isFavorite(tr.id)
        miniLikeBtn.text = if (liked) "♥" else "♡"
        miniLikeBtn.setTextColor(if (liked) cAccent else cSub)
        ImageLoader.load(lifecycleScope, tr?.thumbnail, miniThumb)

        stageTitle?.text = tr?.title ?: "No Track Loaded"
        stageArtist?.text = tr?.uploader ?: "Select a track"
        stageTelemetry?.text = currentStreamInfo.ifBlank { "LISTENING ROOM" }
        stageLikeBtn?.text = if (liked) "♥" else "♡"
        stageLikeBtn?.setTextColor(if (liked) cAccent else cSub)
        stageCover?.let { ImageLoader.load(lifecycleScope, tr?.thumbnail, it) }
    }

    // ── UI Helpers ────────────────────────────────────────────────────────
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun spaceX(dpVal: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1)
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(cBorder)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun boxDrawable(fill: Int, stroke: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(1, stroke)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun chipBtn(label: String, active: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 10f
        typeface = Typeface.MONOSPACE
        setTextColor(if (active) cAccent else cText)
        background = boxDrawable(if (active) cElevated else cPanel, if (active) cAccent else cBorder, 5)
        setPadding(dp(9), dp(6), dp(9), dp(6))
        setOnClickListener { onClick() }
    }

    private fun primaryBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 11f
        typeface = Typeface.MONOSPACE
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = boxDrawable(cAccent, cAccent, 5)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { onClick() }
    }

    private fun emptyHint(msg: String) = TextView(this).apply {
        text = msg
        setTextColor(cSub)
        textSize = 12.5f
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(36), dp(24), dp(36))
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
            if (fromUser) onChange(p)
        }
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    private fun fmtTime(sec: Int): String {
        val s = max(0, sec)
        return "${s / 60}:${String.format("%02d", s % 60)}"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
