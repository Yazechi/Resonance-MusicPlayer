package com.resonance.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var store: LocalStore
    private lateinit var featureStore: FeatureStore
    private var lastFrameNanos = 0L
    private var choreographerRunning = false
    private val emptyVizFrame = VizFrame()
    private var playJob: Job? = null
    private var lyricsJob: Job? = null
    private var similarJob: Job? = null
    private var homeMixJob: Job? = null
    private var sponsorJob: Job? = null

    // Zero-Gemini Studio runtime state
    private var currentSponsorSegments: List<SponsorSegment> = emptyList()
    private val skippedSegmentUuids = mutableSetOf<String>()
    private var highlightsReelActive = false
    private var reelTrackStartedPosMs = 0L
    private var reelSoughtForTrackId: String? = null
    private var crossfadeTriggeredForTrackId: String? = null
    private var pendingCrossfadeFadeIn = false
    private var crossfadeFadeInStartedAt = 0L
    private var scrobbledTrackId: String? = null
    private var sonicSavedTrackId: String? = null
    private var pendingSeekAfterLoadMs = 0L
    private var pendingHandoffDsp: AudioDspSettings? = null
    private val recentShuffleIds = mutableListOf<String>()
    private var lastPeriodicCheckMs = 0L

    // Playback state
    private val queue = mutableListOf<Track>()
    private var queueIndex = -1
    private var currentTrack: Track? = null
    private var currentStreamInfo: String = ""
    private var retriedTrackId: String? = null
    private var shuffleOn = false
    private var repeatMode = 0 // 0=off, 1=queue, 2=one
    private var dsp = AudioDspSettings()
    private var currentLyrics: LyricsResult? = null
    private var similarTracks = listOf<Track>()
    private var loadingSimilar = false

    // Home discovery state
    private var selectedMood: String? = null
    private var homeMixTracks = listOf<Track>()
    private var starterCarouselTracks = listOf<Track>()
    private var loadingHomeMix = false

    // Navigation & UI state
    private var activeTab = "home" // home | library | insights | ai
    private var librarySubTab = "favorites" // favorites | playlists
    private var insightsRange = "all"
    private var openPlaylistId: String? = null
    private var searchOpen = false
    private var searchResults = listOf<Track>()
    private var searchingNow = false
    private val chatHistory = mutableListOf<AiChatMessage>()

    // Palette
    private var isLight = false
    private var cCanvas = 0
    private var cPanel = 0
    private var cElevated = 0
    private var cInset = 0
    private var cBorder = 0
    private var cText = 0
    private var cSub = 0
    private var cAccent = 0
    private var cGreen = 0

    // Core Shell Views
    private lateinit var rootFrame: FrameLayout
    private lateinit var homeAuroraView: AmbientAuroraView
    private lateinit var topBarView: LinearLayout
    private lateinit var contentHolder: FrameLayout
    private lateinit var miniDockWrap: LinearLayout
    private lateinit var miniProgressBar: GlowingProgressBarView
    private lateinit var miniThumb: ImageView
    private lateinit var miniEqBars: EqualizerBarsView
    private lateinit var miniEqScrim: View
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlayIcon: ImageView
    private lateinit var miniLikeIcon: ImageView
    private lateinit var miniPlayDrawable: Drawable
    private lateinit var miniPauseDrawable: Drawable
    private var lastMiniPlayingState: Boolean? = null
    private var currentAlbumPalette: AlbumPalette = ImageLoader.defaultPalette(false)
    private val activeEqViews = mutableListOf<EqualizerBarsView>()
    private val navTabViews = mutableMapOf<String, Triple<FrameLayout, ImageView, TextView>>()

    // Search Overlay Views
    private lateinit var searchOverlay: LinearLayout
    private lateinit var searchEdit: EditText
    private lateinit var searchBodyHolder: FrameLayout

    // Fullscreen Now-Playing Controller
    private lateinit var nowPlaying: NowPlayingController

    // File Import / Export launchers (Scoped Storage — zero runtime permissions required)
    private var pendingImportMode: String = "json" // "json" | "m3u"
    private var pendingExportContent: String = ""

    private val importFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) handleImportedFileUri(uri, pendingImportMode)
    }

    private val importLocalAudioLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            toast("Importing ${uris.size} audio file(s)...")
            lifecycleScope.launch {
                val added = LocalLibraryManager.importLocalUris(this@MainActivity, uris, featureStore)
                toast("Imported ${added.size} local track(s)")
                activeTab = "library"
                librarySubTab = "local"
                renderActiveTab()
            }
        }
    }

    private val exportFileLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        if (uri != null && pendingExportContent.isNotEmpty()) {
            try {
                contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(pendingExportContent.toByteArray(Charsets.UTF_8))
                }
                toast("Playlist exported successfully")
            } catch (e: Exception) {
                toast("Export failed: ${e.message}")
            }
        }
    }

    /**
     * Axis-locked wrapper around ViewPager2 inside vertical ScrollView so horizontal left/right
     * swipes across the 3x3 Listen Again pages are smooth and never stolen by vertical scrolling.
     */
    private class HorizontalSwipeGuardLayout(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.x
                    startY = ev.y
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(ev.x - startX)
                    val dy = abs(ev.y - startY)
                    if (dx > touchSlop && dx > dy * 1.15f) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (dy > touchSlop && dy > dx * 1.3f) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return super.onInterceptTouchEvent(ev)
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreographerRunning) return
            val dtSec = if (lastFrameNanos > 0L) {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.06f)
            } else {
                1f / 60f
            }
            lastFrameNanos = frameTimeNanos

            val svc = PlaybackService.instance
            val exo = svc?.getExoPlayer()
            val playing = exo?.isPlaying == true
            val posMs = max(0L, exo?.currentPosition ?: 0L)
            val durMs = max(0L, exo?.duration ?: 0L)
            val curId = currentTrack?.id
            val exoId = exo?.currentMediaItem?.mediaId
            val trackMatchesExo = curId != null && curId == exoId
            val frame = if (svc != null && playing && trackMatchesExo) {
                svc.audioTap.analyzeAt(posMs, dtSec)
            } else {
                emptyVizFrame
            }

            // Cached mini-player play/pause drawable (zero per-frame allocations!)
            if (lastMiniPlayingState != playing) {
                lastMiniPlayingState = playing
                if (::miniPlayIcon.isInitialized) {
                    miniPlayIcon.setImageDrawable(if (playing) miniPauseDrawable else miniPlayDrawable)
                }
                if (::miniEqBars.isInitialized) {
                    miniEqBars.isPlaying = playing
                    miniEqBars.visibility = if (playing) View.VISIBLE else View.GONE
                    miniEqScrim.visibility = if (playing) View.VISIBLE else View.GONE
                }
                for (eq in activeEqViews) {
                    eq.isPlaying = playing
                }
            }

            // Zero-relayout glowing mini-player progress strip
            if (::miniProgressBar.isInitialized) {
                val frac = if (trackMatchesExo && durMs > 0L) {
                    (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
                } else 0f
                miniProgressBar.setProgress(frac)
            }

            // Home header aurora subtle motion when home tab is visible
            val npOpen = ::nowPlaying.isInitialized && nowPlaying.isOpen
            if (!npOpen && activeTab == "home" && ::homeAuroraView.isInitialized && homeAuroraView.visibility == View.VISIBLE) {
                homeAuroraView.step(frame.bass, frame.kick, dtSec, playing)
            }

            if (npOpen) {
                nowPlaying.onTick(frame, playing, posMs, durMs, dtSec, trackMatchesExo)
            }

            // Periodic 250ms automation tick (SponsorBlock, Highlights Reel, Crossfade, Scrobble, Sonic Capture)
            val nowMs = System.currentTimeMillis()
            if (svc != null && trackMatchesExo && nowMs - lastPeriodicCheckMs >= 250L) {
                lastPeriodicCheckMs = nowMs
                runPlaybackAutomationTick(svc, frame, playing, posMs, durMs, nowMs)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startChoreographer() {
        if (choreographerRunning) return
        choreographerRunning = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopChoreographer() {
        choreographerRunning = false
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LocalStore(this)
        featureStore = FeatureStore(this)
        dsp = dsp.copy(perTrackMemory = featureStore.perTrackAudioMemory)
        startService(Intent(this, PlaybackService::class.java))

        PlaybackService.onTrackCompleted = {
            runOnUiThread { onTrackFinished() }
        }
        PlaybackService.onPlaybackError = { errMsg ->
            runOnUiThread { handleExoPlaybackError(errMsg) }
        }

        buildShell()
        loadInitialHomeMix()
    }

    override fun onResume() {
        super.onResume()
        startChoreographer()
    }

    override fun onPause() {
        stopChoreographer()
        super.onPause()
    }

    override fun onDestroy() {
        stopChoreographer()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::nowPlaying.isInitialized && nowPlaying.handleBackPressed()) {
            return
        }
        if (searchOpen) {
            closeSearchOverlay()
            return
        }
        if (activeTab == "library" && openPlaylistId != null) {
            openPlaylistId = null
            renderActiveTab()
            return
        }
        if (activeTab != "home") {
            activeTab = "home"
            renderActiveTab()
            return
        }
        super.onBackPressed()
    }

    private fun applyPalette() {
        isLight = store.isLightTheme
        cCanvas = Color.parseColor(if (isLight) "#F4F2EC" else "#0A0B0D")
        cPanel = Color.parseColor(if (isLight) "#FAF9F5" else "#121316")
        cElevated = Color.parseColor(if (isLight) "#FFFFFF" else "#1A1C20")
        cInset = Color.parseColor(if (isLight) "#EAE7DF" else "#16181C")
        cBorder = Color.parseColor(if (isLight) "#DEDAD0" else "#23262C")
        cText = Color.parseColor(if (isLight) "#141517" else "#F4F5F7")
        cSub = Color.parseColor(if (isLight) "#5D6069" else "#9297A3")
        cAccent = Color.parseColor(if (isLight) "#E04312" else "#FF4F17")
        cGreen = Color.parseColor(if (isLight) "#16A34A" else "#22C55E")
        window.statusBarColor = cCanvas
        window.navigationBarColor = cPanel
    }

    private fun buildShell() {
        applyPalette()
        miniPlayDrawable = MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.PLAY, cText, dp(22))
        miniPauseDrawable = MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.PAUSE, cText, dp(22))
        lastMiniPlayingState = null
        currentAlbumPalette = ImageLoader.getCachedPalette(currentTrack?.thumbnail)
            ?: ImageLoader.defaultPalette(isLight)

        rootFrame = FrameLayout(this).apply { setBackgroundColor(cCanvas) }

        // Ambient Aurora Header backdrop (sits behind transparent Home app bar & top mood strip)
        homeAuroraView = AmbientAuroraView(this).apply {
            isLight = this@MainActivity.isLight
            fadeToBottomColor = cCanvas
            setPalette(currentAlbumPalette, animate = false)
            visibility = if (activeTab == "home") View.VISIBLE else View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(250),
                Gravity.TOP
            )
        }
        rootFrame.addView(homeAuroraView)

        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ── Sleek Mobile App Bar (Transparent over Home Aurora) ───────────
        topBarView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(if (activeTab == "home") Color.TRANSPARENT else cCanvas)
            setPadding(dp(16), dp(12), dp(12), dp(10))
        }
        val logoBadge = FrameLayout(this).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, cAccent, Color.TRANSPARENT, 999)
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            addView(
                MobileUiKit.iconView(this@MainActivity, MobileUiKit.Icon.WAVEFORM, 18, Color.WHITE, 0).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
                }
            )
        }
        val brandWordmark = TextView(this).apply {
            text = "Resonance"
            setTextColor(cText)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = -0.02f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        val searchIconBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.SEARCH, 22, cText, 9).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener { openSearchOverlay() }
        }
        val linkTint = if (featureStore.linkHost.isNotBlank()) cAccent else cText
        val linkIconBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.LINK, 21, linkTint, 9).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener { openResonanceLinkSheet() }
        }
        val hubIconBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.SETTINGS, 20, cSub, 9).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener { openIntegrationsSheet() }
        }
        val themeIconBtn = MobileUiKit.iconView(
            this,
            if (isLight) MobileUiKit.Icon.THEME_MOON else MobileUiKit.Icon.THEME_SUN,
            20,
            cText,
            9
        ).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener {
                store.isLightTheme = !store.isLightTheme
                buildShell()
            }
        }

        topBarView.addView(logoBadge)
        topBarView.addView(brandWordmark)
        topBarView.addView(searchIconBtn)
        topBarView.addView(linkIconBtn)
        topBarView.addView(hubIconBtn)
        topBarView.addView(themeIconBtn)

        // ── Main Content Holder ───────────────────────────────────────────
        contentHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // ── Floating Glassmorphic Mini-Player Pill (with Glowing Bottom Progress) ─
        val pillStroke = if (isLight) Color.argb(38, 20, 22, 26) else Color.parseColor("#26FFFFFF")
        miniDockWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = MobileUiKit.glassSurfaceDrawable(
                this@MainActivity,
                MobileUiKit.withAlpha(cElevated, if (isLight) 242 else 226),
                radiusDp = 16,
                strokeColor = pillStroke,
                sheenAlpha = if (isLight) 38 else 24,
                withRipple = false
            )
            elevation = dp(8).toFloat()
            MobileUiKit.applyRoundedOutline(this, 16)
            visibility = if (currentTrack != null) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                bottomMargin = dp(6)
            }
        }

        val miniRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(8), dp(6))
            background = MobileUiKit.cardDrawable(this@MainActivity, Color.TRANSPARENT, Color.TRANSPARENT, 16)
            setOnClickListener { nowPlaying.open() }
        }
        var miniDownX = 0f
        var miniDownY = 0f
        val miniSlop = ViewConfiguration.get(this).scaledTouchSlop
        miniRow.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    miniDownX = ev.rawX
                    miniDownY = ev.rawY
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - miniDownX
                    val dy = ev.rawY - miniDownY
                    if (abs(dy) > miniSlop && dy < -dp(24) && abs(dy) > abs(dx) * 1.3f) {
                        nowPlaying.open()
                        true
                    } else if (abs(dx) > miniSlop && abs(dx) > dp(48) && abs(dx) > abs(dy) * 1.5f) {
                        if (dx < 0) playNext() else playPrev()
                        true
                    } else false
                }
                else -> false
            }
        }

        val miniThumbWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            MobileUiKit.applyRoundedOutline(this, 10)
        }
        miniThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(cInset)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        miniEqScrim = View(this).apply {
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        miniEqBars = EqualizerBarsView(this).apply {
            barColor = cAccent
            isPlaying = false
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(16), dp(14), Gravity.CENTER)
        }
        miniThumbWrap.addView(miniThumb)
        miniThumbWrap.addView(miniEqScrim)
        miniThumbWrap.addView(miniEqBars)

        val miniMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        miniTitle = TextView(this).apply {
            text = currentTrack?.title ?: "No Track Loaded"
            setTextColor(cText)
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniArtist = TextView(this).apply {
            text = currentTrack?.uploader ?: ""
            setTextColor(cSub)
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniMeta.addView(miniTitle)
        miniMeta.addView(miniArtist)

        miniLikeIcon = MobileUiKit.iconView(this, MobileUiKit.Icon.HEART_OUTLINE, 20, cSub, 8).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener {
                currentTrack?.let { toggleFavoriteWithFeedback(it) }
            }
        }
        miniPlayIcon = ImageView(this).apply {
            setImageDrawable(miniPlayDrawable)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(8)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener { togglePlayPause() }
        }
        val miniNextIcon = MobileUiKit.iconView(this, MobileUiKit.Icon.NEXT, 20, cText, 8).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener { playNext() }
        }
        miniRow.addView(miniThumbWrap)
        miniRow.addView(miniMeta)
        miniRow.addView(miniLikeIcon)
        miniRow.addView(miniPlayIcon)
        miniRow.addView(miniNextIcon)
        miniDockWrap.addView(miniRow)

        miniProgressBar = GlowingProgressBarView(this).apply {
            accentColor = cAccent
            trackColor = MobileUiKit.withAlpha(cText, if (isLight) 26 else 32)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7)).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                bottomMargin = dp(3)
            }
        }
        miniDockWrap.addView(miniProgressBar)

        // ── 4-Tab Mobile Bottom Navigation (56×30dp Active Pill + Overshoot Bounce) ─
        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cPanel)
            setPadding(dp(6), dp(6), dp(6), dp(10))
        }
        navTabViews.clear()
        val navDefs = listOf(
            Triple("home", "Home", MobileUiKit.Icon.HOME),
            Triple("library", "Library", MobileUiKit.Icon.LIBRARY),
            Triple("insights", "Insights", MobileUiKit.Icon.INSIGHTS),
            Triple("ai", "AI", MobileUiKit.Icon.AI)
        )
        for ((key, label, icon) in navDefs) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(2), dp(2), dp(2))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val pillWrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(30))
            }
            val iv = MobileUiKit.iconView(this, icon, 21, cSub, 0).apply {
                layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER)
            }
            pillWrap.addView(iv)

            val tv = TextView(this).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            item.addView(pillWrap)
            item.addView(tv)
            item.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                iv.animate().cancel()
                iv.scaleX = 0.78f
                iv.scaleY = 0.78f
                iv.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(300L)
                    .setInterpolator(OvershootInterpolator(2.4f))
                    .start()
                if (activeTab != key) {
                    activeTab = key
                    renderActiveTab(animate = true)
                }
            }
            navTabViews[key] = Triple(pillWrap, iv, tv)
            bottomNav.addView(item)
        }

        mainCol.addView(topBarView)
        mainCol.addView(contentHolder)
        mainCol.addView(miniDockWrap)
        mainCol.addView(divider())
        mainCol.addView(bottomNav)

        rootFrame.addView(mainCol)
        buildSearchOverlay()
        rootFrame.addView(searchOverlay)

        // Build Fullscreen Now-Playing Controller
        nowPlaying = NowPlayingController(this, lifecycleScope, store, createNowPlayingCallbacks())
        rootFrame.addView(nowPlaying.build())

        setContentView(rootFrame)
        syncTrackMetaUI()
        renderActiveTab(animate = false)
    }

    private fun createNowPlayingCallbacks() = object : NowPlayingController.Callbacks {
        override fun getQueue(): MutableList<Track> = queue
        override fun getQueueIndex(): Int = queueIndex
        override fun getCurrentTrack(): Track? = currentTrack
        override fun getStreamInfo(): String = currentStreamInfo
        override fun isShuffleOn(): Boolean = shuffleOn
        override fun getRepeatMode(): Int = repeatMode
        override fun getDspSettings(): AudioDspSettings = dsp
        override fun getLyrics(): LyricsResult? = currentLyrics
        override fun getSimilarTracks(): List<Track> = similarTracks
        override fun isLoadingSimilar(): Boolean = loadingSimilar
        override fun onTogglePlayPause() = togglePlayPause()
        override fun onPlayNext() = playNext()
        override fun onPlayPrev() = playPrev()
        override fun onToggleShuffle() {
            shuffleOn = !shuffleOn
            nowPlaying.syncMeta()
            toast("Shuffle ${if (shuffleOn) "ON" else "OFF"}")
        }
        override fun onCycleRepeat() {
            repeatMode = (repeatMode + 1) % 3
            nowPlaying.syncMeta()
            val lbl = when (repeatMode) { 1 -> "Repeat Queue"; 2 -> "Repeat One"; else -> "Repeat Off" }
            toast(lbl)
        }
        override fun onToggleFavorite(track: Track) = toggleFavoriteWithFeedback(track)
        override fun onSeekTo(posMs: Long) {
            PlaybackService.instance?.seekTo(posMs)
        }
        override fun onOpenAudioStudio() = showAudioStudioSheet()
        override fun onOpenTrackMenu(track: Track, onRemove: (() -> Unit)?) {
            showTrackActionSheet(track, onRemove)
        }
        override fun onOpenPlaylistPicker(track: Track) = showPlaylistPickerSheet(track)
        override fun onOpenManualLyrics() = showManualLyricsSheet()
        override fun onPlayTrackFromQueue(index: Int) {
            if (index in queue.indices) {
                queueIndex = index
                playTrack(queue[index], keepQueue = true)
            }
        }
        override fun onReorderQueue(from: Int, to: Int) {
            if (from in queue.indices && to in queue.indices && from != to) {
                val cur = queue.getOrNull(queueIndex)
                val moved = queue.removeAt(from)
                queue.add(to, moved)
                if (cur != null) queueIndex = queue.indexOf(cur)
            }
        }
        override fun onRemoveFromQueue(index: Int) {
            if (index in queue.indices) {
                queue.removeAt(index)
                if (index < queueIndex) queueIndex--
                else if (queueIndex >= queue.size) queueIndex = queue.lastIndex
            }
        }
        override fun onClearQueue() {
            queue.clear()
            queueIndex = -1
            toast("Queue cleared")
        }
        override fun onPlaySimilarTrack(track: Track) {
            playTrack(track)
        }
        override fun onPlaySimilarRadio() {
            if (similarTracks.isNotEmpty()) {
                playList(similarTracks, 0)
                toast("Playing similar mix")
            }
        }
        override fun onDismissed() {
            syncTrackMetaUI()
        }
        override fun onOpenAtmosphere() {
            val engine = PlaybackService.instance?.atmosphereEngine ?: return
            StudioSheets.showAtmosphereDeckSheet(this@MainActivity, currentSheetTheme(), engine) {
                nowPlaying.refreshMarkers()
            }
        }
        override fun onOpenHotCues() {
            val tr = currentTrack ?: return
            StudioSheets.showHotCuesSheet(
                ctx = this@MainActivity,
                theme = currentSheetTheme(),
                track = tr,
                currentPosSec = { (PlaybackService.instance?.getExoPlayer()?.currentPosition ?: 0L) / 1000.0 },
                featureStore = featureStore,
                isReelActive = highlightsReelActive,
                onJumpTo = { sec -> PlaybackService.instance?.seekTo((sec * 1000.0).toLong()) },
                onToggleReel = { toggleHighlightsReel() },
                onCuesUpdated = { nowPlaying.refreshMarkers() }
            )
        }
        override fun onOpenLinerNotes() {
            val tr = currentTrack ?: return
            StudioSheets.showLinerNotesSheet(this@MainActivity, lifecycleScope, currentSheetTheme(), tr, featureStore)
        }
        override fun onOpenLyricCard() {
            val tr = currentTrack ?: return
            StudioSheets.showLyricCardSheet(
                ctx = this@MainActivity,
                scope = lifecycleScope,
                theme = currentSheetTheme(),
                track = tr,
                lyrics = currentLyrics,
                palette = nowPlaying.getCurrentPalette(),
                includeRomanization = featureStore.romanizationEnabled,
                bpm = nowPlaying.getCurrentBpm()
            )
        }
        override fun getActiveSonicFlow(): String = featureStore.queueFlowMode

        override fun onApplySonicFlow(mode: String) {
            featureStore.queueFlowMode = mode
            if (mode == "default") {
                toast("Queue flow set to Default")
                return
            }
            if (queue.size < 2) {
                toast("Flow saved — add 2+ tracks to sequence")
                return
            }
            val ordered = SmartMixEngine.sequenceByFlow(
                tracks = queue.toList(),
                currentTrack = currentTrack,
                mode = mode,
                featuresMap = featureStore.getAllSonicFeatures()
            )
            val curId = currentTrack?.id
            queue.clear()
            queue.addAll(ordered)
            if (curId != null) {
                val idx = queue.indexOfFirst { it.id == curId }
                if (idx >= 0) queueIndex = idx
            }
            val label = when (mode) {
                "arc" -> "Energy Arc"
                "warmup" -> "Warm-Up"
                "winddown" -> "Wind-Down"
                else -> "Similar Vibe"
            }
            toast("Queue sequenced: $label")
        }
        override fun onToggleHighlightsReel() = toggleHighlightsReel()
        override fun isHighlightsReelActive(): Boolean = highlightsReelActive
        override fun isAtmosphereActive(): Boolean = PlaybackService.instance?.atmosphereEngine?.state?.hasAnyActiveLayer() == true
        override fun isRomanizationEnabled(): Boolean = featureStore.romanizationEnabled
        override fun onToggleRomanization(): Boolean {
            val next = !featureStore.romanizationEnabled
            featureStore.romanizationEnabled = next
            return next
        }
        override fun getSponsorSegments(): List<SponsorSegment> = currentSponsorSegments
        override fun getHotCues(): List<CuePoint> = currentTrack?.let { featureStore.getHotCues(it.id) } ?: emptyList()
    }

    // ── Tab Router ────────────────────────────────────────────────────────
    private fun renderActiveTab(animate: Boolean = false) {
        activeEqViews.clear()
        val isHome = activeTab == "home"
        if (::homeAuroraView.isInitialized) {
            homeAuroraView.visibility = if (isHome) View.VISIBLE else View.GONE
        }
        if (::topBarView.isInitialized) {
            topBarView.setBackgroundColor(if (isHome) Color.TRANSPARENT else cCanvas)
        }

        val navIcons = mapOf(
            "home" to MobileUiKit.Icon.HOME,
            "library" to MobileUiKit.Icon.LIBRARY,
            "insights" to MobileUiKit.Icon.INSIGHTS,
            "ai" to MobileUiKit.Icon.AI
        )
        for ((k, triple) in navTabViews) {
            val (pillWrap, iv, tv) = triple
            val act = k == activeTab
            pillWrap.background = if (act) {
                GradientDrawable().apply {
                    setColor(MobileUiKit.withAlpha(cAccent, if (isLight) 34 else 46))
                    cornerRadius = dp(999).toFloat()
                }
            } else null
            iv.setImageDrawable(MobileUiKit.VectorIconDrawable(navIcons[k]!!, if (act) cAccent else cSub, dp(21)))
            tv.setTextColor(if (act) cText else cSub)
            tv.setTypeface(null, if (act) Typeface.BOLD else Typeface.NORMAL)
        }

        val view = when (activeTab) {
            "home" -> buildHomeView()
            "library" -> buildLibraryView()
            "insights" -> buildInsightsView()
            else -> buildAiView()
        }
        contentHolder.removeAllViews()
        contentHolder.addView(view)
        if (animate) {
            view.alpha = 0f
            view.translationY = dp(8).toFloat()
            view.animate().alpha(1f).translationY(0f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    // ── HOME SCREEN (Mood Pills + 3x3 3-Page Carousel + Quick Mixes) ──────
    private fun buildHomeView(): View {
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(24))
        }

        // 1. Horizontal Mood Filter Chips (just like YT Music reference!)
        val moodScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(4), dp(16), dp(14))
        }
        val moodRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val moods = listOf(
            "Relax" to "chill lo-fi relaxing music",
            "Focus" to "instrumental focus study music",
            "Energize" to "upbeat electronic edm hits",
            "Late Night" to "late night aesthetic synthwave r&b",
            "Anime & OST" to "japanese anime ost jpop yorushika",
            "Workout" to "high energy workout phonk electronic"
        )
        for ((label, query) in moods) {
            val act = selectedMood == label
            val chip = TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(null, if (act) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (act) (if (isLight) Color.WHITE else Color.parseColor("#0D0E10")) else cText)
                background = MobileUiKit.pillDrawable(
                    this@MainActivity,
                    if (act) cText else MobileUiKit.withAlpha(cText, if (isLight) 14 else 22),
                    MobileUiKit.withAlpha(cText, if (act) 0 else 28),
                    10
                )
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                MobileUiKit.attachPressScale(this, 0.94f)
                setOnClickListener {
                    if (selectedMood == label) {
                        selectedMood = null
                        loadInitialHomeMix()
                    } else {
                        selectedMood = label
                        loadMoodMix(label, query)
                    }
                    renderActiveTab(animate = false)
                }
            }
            moodRow.addView(chip)
        }
        moodScroll.addView(moodRow)
        col.addView(moodScroll)

        // 2. 3x3 Swipeable Recently Played Carousel (Up to 3 Pages = 27 Strictly Unique Songs!)
        val recentUnique = store.getUniqueRecentTracks(27)
        val hasRecent = recentUnique.isNotEmpty()
        val carouselSource = if (hasRecent) recentUnique else starterCarouselTracks

        val sectionHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(10))
        }
        sectionHdr.addView(TextView(this).apply {
            text = if (hasRecent) "Listen again" else "Quick picks"
            setTextColor(cText)
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (hasRecent) {
            sectionHdr.addView(TextView(this).apply {
                text = "${recentUnique.size} played"
                setTextColor(cSub)
                textSize = 12f
                typeface = Typeface.MONOSPACE
            })
        }
        col.addView(sectionHdr)

        if (carouselSource.isEmpty()) {
            if (loadingHomeMix) {
                val screenW = resources.displayMetrics.widthPixels
                val gapPx = dp(8)
                val sidePad = dp(16)
                val cellSize = ((screenW - sidePad * 2 - gapPx * 2) / 3).coerceAtLeast(dp(92))
                val skelGrid = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(sidePad, 0, sidePad, dp(14))
                }
                for (r in 0 until 3) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellSize).apply {
                            if (r > 0) topMargin = gapPx
                        }
                    }
                    for (c in 0 until 3) {
                        row.addView(ShimmerSkeletonView(this).apply {
                            isLight = this@MainActivity.isLight
                            cornerRadiusDp = 10f
                            layoutParams = LinearLayout.LayoutParams(0, cellSize, 1f).apply {
                                if (c > 0) marginStart = gapPx
                            }
                        })
                    }
                    skelGrid.addView(row)
                }
                col.addView(skelGrid)
            } else {
                val loadingCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 14)
                    setPadding(dp(20), dp(36), dp(20), dp(36))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(16)
                        rightMargin = dp(16)
                        bottomMargin = dp(16)
                    }
                }
                loadingCard.addView(TextView(this).apply {
                    text = "Search or play songs to build your 3×3 Listen Again wall"
                    setTextColor(cSub)
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                })
                loadingCard.addView(TextView(this).apply {
                    text = "Search YouTube"
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    background = MobileUiKit.pillDrawable(this@MainActivity, cAccent, Color.TRANSPARENT, 999)
                    setPadding(dp(18), dp(9), dp(18), dp(9))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(12)
                    }
                    MobileUiKit.attachSpringPress(this, 0.94f)
                    setOnClickListener { openSearchOverlay() }
                })
                col.addView(loadingCard)
            }
        } else {
            // Chunk strictly unique tracks into up to 3 pages of 9 (3x3 grid per page — zero duplicates!)
            val pages = carouselSource.chunked(9).take(3)
            val screenW = resources.displayMetrics.widthPixels
            val gapPx = dp(8)
            val sidePad = dp(16)
            val cellSize = ((screenW - sidePad * 2 - gapPx * 2) / 3).coerceAtLeast(dp(92))
            val rowsNeeded = min(3, ((pages.first().size + 2) / 3).coerceAtLeast(1))
            val pagerHeight = rowsNeeded * cellSize + max(0, rowsNeeded - 1) * gapPx + dp(6)

            val dotsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(14))
            }
            val dotViews = mutableListOf<View>()
            fun updateDots(activeIdx: Int) {
                dotViews.forEachIndexed { idx, v ->
                    val act = idx == activeIdx
                    v.layoutParams = LinearLayout.LayoutParams(if (act) dp(18) else dp(7), dp(7)).apply {
                        marginStart = dp(3)
                        marginEnd = dp(3)
                    }
                    v.background = GradientDrawable().apply {
                        setColor(if (act) cText else MobileUiKit.withAlpha(cText, 65))
                        cornerRadius = dp(4).toFloat()
                    }
                }
            }
            if (pages.size > 1) {
                for (i in pages.indices) {
                    val dot = View(this)
                    dotViews.add(dot)
                    dotsRow.addView(dot)
                }
                updateDots(0)
            }

            val pager = ViewPager2(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pagerHeight)
                offscreenPageLimit = 2
                adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount(): Int = pages.size
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                        val pageWrap = LinearLayout(parent.context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(sidePad, 0, sidePad, 0)
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                        return object : RecyclerView.ViewHolder(pageWrap) {}
                    }

                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, pageIdx: Int) {
                        val pageWrap = holder.itemView as LinearLayout
                        pageWrap.removeAllViews()
                        val pageTracks = pages[pageIdx]
                        for (r in 0 until 3) {
                            val rowStart = r * 3
                            if (rowStart >= pageTracks.size) break
                            val rowLayout = LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    cellSize
                                ).apply {
                                    if (r > 0) topMargin = gapPx
                                }
                            }
                            for (c in 0 until 3) {
                                val idx = rowStart + c
                                val cell = if (idx < pageTracks.size) {
                                    buildSquareGridCard(pageTracks[idx], cellSize)
                                } else {
                                    View(this@MainActivity).apply {
                                        layoutParams = LinearLayout.LayoutParams(0, cellSize, 1f)
                                    }
                                }
                                val lp = LinearLayout.LayoutParams(0, cellSize, 1f).apply {
                                    if (c > 0) marginStart = gapPx
                                }
                                cell.layoutParams = lp
                                rowLayout.addView(cell)
                            }
                            pageWrap.addView(rowLayout)
                        }
                    }
                }
                registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageSelected(position: Int) {
                        if (pages.size > 1) updateDots(position)
                    }
                })
            }

            val pagerGuard = HorizontalSwipeGuardLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pagerHeight)
                addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            col.addView(pagerGuard)
            if (pages.size > 1) col.addView(dotsRow) else col.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) })
        }

        // 2.5 Smart Auto-Mixes Horizontal Row (Forgotten Gems, Late-Night, Heavy Rotation, Fresh Discoveries)
        val smartMixes = SmartMixEngine.computeAutoMixes(store, featureStore)
        if (smartMixes.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = "Smart Auto-Mixes"
                setTextColor(cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(16), dp(2), dp(16), dp(8))
            })
            val smartScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(16), 0, dp(16), dp(12))
            }
            val smartRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (mix in smartMixes) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 14)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    layoutParams = LinearLayout.LayoutParams(dp(174), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(10)
                    }
                    MobileUiKit.attachSpringPress(this, 0.95f)
                    setOnClickListener {
                        playList(mix.tracks, 0)
                        toast("Playing ${mix.title} (${mix.tracks.size} songs)")
                    }
                }
                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val thumb = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(cInset)
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                    MobileUiKit.applyRoundedOutline(this, 8)
                }
                ImageLoader.load(lifecycleScope, mix.tracks.firstOrNull()?.thumbnail, thumb)
                topRow.addView(thumb)
                topRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
                topRow.addView(TextView(this).apply {
                    text = mix.badge
                    setTextColor(cAccent)
                    textSize = 9.5f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                    background = MobileUiKit.pillDrawable(this@MainActivity, MobileUiKit.withAlpha(cAccent, 26), Color.TRANSPARENT, 999)
                    setPadding(dp(7), dp(3), dp(7), dp(3))
                })
                card.addView(topRow)
                card.addView(TextView(this).apply {
                    text = mix.title
                    setTextColor(cText)
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(10), 0, dp(2))
                })
                card.addView(TextView(this).apply {
                    text = "${mix.tracks.size} tracks · ${mix.subtitle}"
                    setTextColor(cSub)
                    textSize = 11f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                smartRow.addView(card)
            }
            smartScroll.addView(smartRow)
            col.addView(smartScroll)
        }

        // 3. "Quick mixes" Section (matching YT Music "Mix lagu" + "Play all"!)
        val mixHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(10))
        }
        mixHdr.addView(TextView(this).apply {
            text = selectedMood?.let { "$it mix" } ?: "Song mixes"
            setTextColor(cText)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (homeMixTracks.isNotEmpty()) {
            mixHdr.addView(TextView(this).apply {
                text = "Play all"
                setTextColor(cText)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT, cBorder, 999)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                MobileUiKit.attachPressScale(this, 0.94f)
                setOnClickListener { playList(homeMixTracks, 0) }
            })
        }
        col.addView(mixHdr)

        if (loadingHomeMix && homeMixTracks.isEmpty()) {
            for (i in 0 until 5) {
                col.addView(buildShimmerTrackRow(titleFrac = if (i % 2 == 0) 0.72f else 0.58f))
            }
        } else if (homeMixTracks.isEmpty()) {
            col.addView(emptyHint("Tap a mood pill above or search a song to generate mixes."))
        } else {
            for (tr in homeMixTracks.take(12)) {
                col.addView(buildStandardTrackRow(tr, isActive = currentTrack?.id == tr.id, onRemove = null))
            }
        }

        scroll.addView(col)
        return scroll
    }

    private fun buildSquareGridCard(track: Track, cellSize: Int): FrameLayout {
        return FrameLayout(this).apply {
            setBackgroundColor(cInset)
            MobileUiKit.applyRoundedOutline(this, 10)
            MobileUiKit.attachPressScale(this, 0.94f)

            val img = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            ImageLoader.load(lifecycleScope, track.thumbnail, img)
            addView(img)

            // Bottom readability gradient scrim
            val scrim = View(this@MainActivity).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.TRANSPARENT, Color.argb(65, 0, 0, 0), Color.argb(215, 0, 0, 0))
                )
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (cellSize * 0.56f).toInt(),
                    Gravity.BOTTOM
                )
            }
            addView(scrim)

            // Live EqualizerBarsView badge if active
            if (currentTrack?.id == track.id) {
                val badgeWrap = FrameLayout(this@MainActivity).apply {
                    background = GradientDrawable().apply {
                        setColor(Color.argb(185, 10, 11, 14))
                        cornerRadius = dp(6).toFloat()
                    }
                    setPadding(dp(5), dp(4), dp(5), dp(4))
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.END
                    ).apply {
                        topMargin = dp(6)
                        marginEnd = dp(6)
                    }
                }
                val eq = EqualizerBarsView(this@MainActivity).apply {
                    barColor = cAccent
                    isPlaying = isExoPlaying()
                    layoutParams = FrameLayout.LayoutParams(dp(13), dp(11), Gravity.CENTER)
                }
                activeEqViews.add(eq)
                badgeWrap.addView(eq)
                addView(badgeWrap)
            }

            // Crisp title at bottom of card
            val lbl = TextView(this@MainActivity).apply {
                text = track.title
                setTextColor(Color.WHITE)
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(7), dp(4), dp(7), dp(7))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            }
            addView(lbl)

            setOnClickListener { playTrack(track) }
            setOnLongClickListener {
                showTrackActionSheet(track, null)
                true
            }
        }
    }

    // ── LIBRARY TAB (Segmented Favorites + Playlists with Drag Reorder) ───
    private fun buildLibraryView(): View {
        val openId = openPlaylistId
        if (openId != null) {
            val pl = store.getPlaylists().find { it.id == openId }
            if (pl != null) return buildPlaylistDetailView(pl)
            openPlaylistId = null
        }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Segmented switch: Favorites | Playlists | Local & Offline
        val segScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(8), dp(16), dp(10))
        }
        val segRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val favs = store.getFavorites()
        val playlists = store.getPlaylists()
        val localTracks = featureStore.getLocalTracks()
        val offlineIds = LocalLibraryManager.listOfflineIds(this)

        segRow.addView(pillTabButton("Favorites (${favs.size})", librarySubTab == "favorites") {
            librarySubTab = "favorites"
            renderActiveTab()
        })
        segRow.addView(spaceX(8))
        segRow.addView(pillTabButton("Playlists (${playlists.size})", librarySubTab == "playlists") {
            librarySubTab = "playlists"
            renderActiveTab()
        })
        segRow.addView(spaceX(8))
        segRow.addView(pillTabButton("Local & Offline (${localTracks.size + offlineIds.size})", librarySubTab == "local") {
            librarySubTab = "local"
            renderActiveTab()
        })
        segRow.addView(spaceX(8))
        if (librarySubTab == "favorites" && favs.isNotEmpty()) {
            segRow.addView(accentPill("Play all") { playList(favs, 0) })
        } else if (librarySubTab == "playlists") {
            segRow.addView(pillTabButton("Import", false) { showImportPlaylistSheet() })
            segRow.addView(spaceX(6))
            segRow.addView(accentPill("+ New") { showCreatePlaylistSheet() })
        } else if (librarySubTab == "local") {
            segRow.addView(accentPill("+ Import Audio") { importLocalAudioLauncher.launch(arrayOf("audio/*")) })
        }
        segScroll.addView(segRow)
        wrap.addView(segScroll)

        if (librarySubTab == "local") {
            wrap.addView(buildLocalAndOfflineView(localTracks, offlineIds), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            return wrap
        }

        if (librarySubTab == "favorites") {
            if (favs.isEmpty()) {
                wrap.addView(emptyHint("Tap the heart on any song to save it to Favorites."))
            } else {
                val rv = buildTrackRecycler(favs, allowReorder = false)
                wrap.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
        } else {
            val scroll = ScrollView(this)
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(4), dp(16), dp(20))
            }
            if (playlists.isEmpty()) {
                col.addView(emptyHint("No playlists yet. Create one or import from YouTube / JSON / M3U."))
                val importCta = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                importCta.addView(pillTabButton("Import Playlist", false) { showImportPlaylistSheet() })
                importCta.addView(spaceX(8))
                importCta.addView(accentPill("+ New Playlist") { showCreatePlaylistSheet() })
                col.addView(importCta)
            } else {
                for (pl in playlists) {
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 14)
                        setPadding(dp(12), dp(12), dp(12), dp(12))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(10)
                        }
                        MobileUiKit.attachPressScale(this, 0.98f)
                        setOnClickListener { openPlaylistId = pl.id; renderActiveTab(animate = true) }
                    }
                    val cover = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(cInset)
                        layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
                        MobileUiKit.applyRoundedOutline(this, 10)
                    }
                    ImageLoader.load(lifecycleScope, pl.tracks.firstOrNull()?.thumbnail, cover)
                    card.addView(cover)

                    val info = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(12)
                            marginEnd = dp(8)
                        }
                    }
                    info.addView(TextView(this).apply {
                        text = pl.name
                        setTextColor(cText)
                        textSize = 15.5f
                        setTypeface(null, Typeface.BOLD)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    info.addView(TextView(this).apply {
                        text = "${pl.tracks.size} ${if (pl.tracks.size == 1) "song" else "songs"}"
                        setTextColor(cSub)
                        textSize = 12.5f
                    })
                    card.addView(info)

                    if (pl.tracks.isNotEmpty()) {
                        val playBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.PLAY, 20, Color.WHITE, 9).apply {
                            background = MobileUiKit.pillDrawable(this@MainActivity, cAccent, Color.TRANSPARENT, 999)
                            setOnClickListener { playList(pl.tracks, 0) }
                        }
                        card.addView(playBtn)
                        card.addView(spaceX(6))
                    }
                    val delBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.REMOVE, 19, cSub, 8).apply {
                        background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
                        setOnClickListener {
                            store.deletePlaylist(pl.id)
                            renderActiveTab()
                        }
                    }
                    card.addView(delBtn)
                    col.addView(card)
                }
            }
            scroll.addView(col)
            wrap.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        return wrap
    }

    private fun buildPlaylistDetailView(pl: Playlist): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(16), dp(8))
        }
        hdr.addView(MobileUiKit.iconView(this, MobileUiKit.Icon.BACK, 22, cText, 8).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            setOnClickListener { openPlaylistId = null; renderActiveTab(animate = true) }
        })
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        titleCol.addView(TextView(this).apply {
            text = pl.name
            setTextColor(cText)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(this).apply {
            text = "${pl.tracks.size} songs · Drag handle to reorder"
            setTextColor(cSub)
            textSize = 12f
        })
        hdr.addView(titleCol)
        if (pl.tracks.isNotEmpty()) {
            hdr.addView(pillTabButton("Export", false) { showExportPlaylistSheet(pl) })
            hdr.addView(spaceX(6))
            hdr.addView(accentPill("Play") { playList(pl.tracks, 0) })
        }
        wrap.addView(hdr)

        if (pl.tracks.isEmpty()) {
            wrap.addView(emptyHint("Playlist is empty. Tap ⋮ on any track to add it here."))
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
        return wrap
    }

    // ── INSIGHTS TAB (Live 7D / 30D / All Analytics) ──────────────────────
    private fun buildInsightsView(): View {
        val ins = store.computeInsights(insightsRange)
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for ((rKey, rLbl) in listOf("7d" to "7 Days", "30d" to "30 Days", "all" to "All Time")) {
            topRow.addView(pillTabButton(rLbl, insightsRange == rKey) {
                insightsRange = rKey
                renderActiveTab()
            })
            topRow.addView(spaceX(6))
        }
        topRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        if (ins.topTracks.isNotEmpty()) {
            topRow.addView(accentPill("Top Mix") { playList(ins.topTracks.map { it.track }, 0) })
        }
        col.addView(topRow)

        val personaCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        personaCard.addView(TextView(this).apply {
            text = "● LIVE  ·  ${ins.persona}"
            setTextColor(cGreen)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
        })
        personaCard.addView(TextView(this).apply {
            text = "${ins.discoveryRate}% discovery · ${String.format("%.1f", ins.avgPlaysPerDay)} plays/day · best streak ${ins.longestStreakDays}d"
            setTextColor(cSub)
            textSize = 12f
            setPadding(0, dp(3), 0, 0)
        })
        col.addView(personaCard)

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
                    background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 12)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 1) marginStart = dp(8)
                    }
                }
                cell.addView(TextView(this).apply { text = lbl; setTextColor(cSub); textSize = 10f; typeface = Typeface.MONOSPACE })
                cell.addView(TextView(this).apply {
                    text = v
                    setTextColor(if (lbl.startsWith("LISTEN") || lbl.startsWith("PEAK")) cAccent else cText)
                    textSize = 21f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                })
                row.addView(cell)
            }
            col.addView(row)
        }

        col.addView(buildBarChartCard(
            "14-DAY ACTIVITY · TODAY: ${ins.dailyActivity.lastOrNull()?.count ?: 0}",
            ins.dailyActivity.map { it.count },
            highlightIdx = ins.dailyActivity.lastIndex
        ))
        col.addView(buildBarChartCard(
            "24-HOUR CLOCK · PEAK $peakText",
            ins.hourlyDistribution.toList(),
            highlightIdx = ins.peakHour ?: -1
        ))

        col.addView(TextView(this).apply {
            text = "On Repeat"
            setTextColor(cText)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(2), dp(16), 0, dp(8))
        })
        if (ins.topTracks.isEmpty()) {
            col.addView(emptyHint("Play songs to see your live listening insights."))
        } else {
            ins.topTracks.take(8).forEachIndexed { i, stat ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                    setOnClickListener { playTrack(stat.track) }
                }
                row.addView(TextView(this).apply {
                    text = String.format("%02d", i + 1)
                    setTextColor(if (i == 0) cAccent else cSub)
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                val thumb = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(cInset)
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                    MobileUiKit.applyRoundedOutline(this, 8)
                }
                ImageLoader.load(lifecycleScope, stat.track.thumbnail, thumb)
                row.addView(thumb)

                val meta = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(10)
                        marginEnd = dp(8)
                    }
                }
                meta.addView(TextView(this).apply {
                    text = stat.track.title
                    setTextColor(cText)
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                meta.addView(TextView(this).apply {
                    text = "${stat.track.uploader} · ${stat.sharePct}%"
                    setTextColor(cSub)
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(meta)
                row.addView(TextView(this).apply {
                    text = "${stat.count}×"
                    setTextColor(cAccent)
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                })
                col.addView(row)
            }
        }
        scroll.addView(col)
        return scroll
    }

    private fun buildBarChartCard(title: String, values: List<Int>, highlightIdx: Int): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        card.addView(TextView(this).apply {
            text = title
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
        })
        val maxVal = max(1, values.maxOrNull() ?: 1)
        val barsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)).apply {
                topMargin = dp(10)
            }
        }
        values.forEachIndexed { idx, v ->
            val pct = if (v > 0) max(0.12f, v.toFloat() / maxVal) else 0.05f
            val bar = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(if (idx == highlightIdx && v > 0) cAccent else if (v > 0) cSub else cBorder)
                    cornerRadius = dp(2).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(0, max(dp(4), (dp(68) * pct).toInt()), 1f).apply {
                    marginStart = dp(1)
                    marginEnd = dp(1)
                }
            }
            barsRow.addView(bar)
        }
        card.addView(barsRow)
        return card
    }

    // ── AI CURATOR TAB ────────────────────────────────────────────────────
    private fun buildAiView(): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        hdr.addView(TextView(this).apply {
            text = "AI Curator"
            setTextColor(cText)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(pillTabButton(if (store.geminiApiKey.isNotBlank()) "API Key ●" else "Set API Key", store.geminiApiKey.isBlank()) {
            showApiKeySheet()
        })
        wrap.addView(hdr)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val msgCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }

        if (chatHistory.isEmpty()) {
            msgCol.addView(TextView(this).apply {
                text = "Ask for a mood mix, genre deep-dive, or songs similar to what's playing."
                setTextColor(cSub)
                textSize = 13.5f
                setPadding(0, dp(4), 0, dp(14))
            })
            val prompts = listOf(
                "Recommend 5 tracks similar to what's playing",
                "Late-night electronic & synthwave mix (6 tracks)",
                "Emotional Japanese indie & anime OST set (6 tracks)"
            )
            for (p in prompts) {
                msgCol.addView(TextView(this).apply {
                    text = p
                    setTextColor(cText)
                    textSize = 13.5f
                    background = MobileUiKit.cardDrawable(this@MainActivity, cPanel, cBorder, 14)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                    MobileUiKit.attachPressScale(this, 0.97f)
                    setOnClickListener { sendAiPrompt(p) }
                })
            }
        } else {
            for (msg in chatHistory) {
                val isUser = msg.role == "user"
                val bubble = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = MobileUiKit.cardDrawable(
                        this@MainActivity,
                        if (isUser) cElevated else cPanel,
                        if (isUser) cAccent else cBorder,
                        14
                    )
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(10)
                    }
                }
                bubble.addView(TextView(this).apply {
                    text = msg.text
                    setTextColor(cText)
                    textSize = 14f
                    setLineSpacing(dp(2).toFloat(), 1f)
                })
                for (s in msg.suggestions) {
                    val sRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = MobileUiKit.cardDrawable(this@MainActivity, cInset, cBorder, 10)
                        setPadding(dp(12), dp(9), dp(10), dp(9))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(8)
                        }
                    }
                    val info = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    info.addView(TextView(this).apply { text = s.query; setTextColor(cText); textSize = 13f; setTypeface(null, Typeface.BOLD) })
                    if (s.reason.isNotBlank()) {
                        info.addView(TextView(this).apply { text = s.reason; setTextColor(cSub); textSize = 11.5f })
                    }
                    sRow.addView(info)
                    val pBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.PLAY, 18, Color.WHITE, 8).apply {
                        background = MobileUiKit.pillDrawable(this@MainActivity, cAccent, Color.TRANSPARENT, 999)
                        setOnClickListener { resolveAndPlayQuery(s.query) }
                    }
                    sRow.addView(pBtn)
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
            setPadding(dp(12), dp(8), dp(12), dp(10))
            setBackgroundColor(cPanel)
        }
        val aiInput = EditText(this).apply {
            hint = "Ask Gemini for songs or a mood mix..."
            setHintTextColor(cSub)
            setTextColor(cText)
            textSize = 14f
            isSingleLine = true
            background = MobileUiKit.pillDrawable(this@MainActivity, cInset, cBorder, 999)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sendBtn = accentPill("Send") {
            val q = aiInput.text.toString().trim()
            if (q.isNotEmpty()) {
                aiInput.setText("")
                sendAiPrompt(q)
            }
        }
        inputBar.addView(aiInput)
        inputBar.addView(spaceX(8))
        inputBar.addView(sendBtn)
        wrap.addView(inputBar)
        return wrap
    }

    // ── DEDICATED SEARCH OVERLAY ──────────────────────────────────────────
    private fun buildSearchOverlay() {
        searchOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cCanvas)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cPanel)
            setPadding(dp(8), dp(10), dp(12), dp(10))
        }
        val backBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.BACK, 22, cText, 8).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            setOnClickListener { closeSearchOverlay() }
        }
        searchEdit = EditText(this).apply {
            hint = "Search songs, artists, or YouTube URL..."
            setHintTextColor(cSub)
            setTextColor(cText)
            textSize = 15f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = MobileUiKit.pillDrawable(this@MainActivity, cInset, cBorder, 999)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(6)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    runSearch(text.toString())
                    true
                } else false
            }
        }
        val clearBtn = MobileUiKit.iconView(this, MobileUiKit.Icon.CLOSE, 18, cSub, 8).apply {
            background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
            setOnClickListener {
                searchEdit.setText("")
                searchResults = emptyList()
                renderSearchBody()
            }
        }
        bar.addView(backBtn)
        bar.addView(searchEdit)
        bar.addView(clearBtn)

        searchBodyHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        searchOverlay.addView(bar)
        searchOverlay.addView(divider())
        searchOverlay.addView(searchBodyHolder)
    }

    private fun openSearchOverlay() {
        searchOpen = true
        searchOverlay.visibility = View.VISIBLE
        searchOverlay.alpha = 0f
        searchOverlay.animate().alpha(1f).setDuration(180L).start()
        renderSearchBody()
        searchEdit.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearchOverlay() {
        searchOpen = false
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchEdit.windowToken, 0)
        searchOverlay.animate().alpha(0f).setDuration(160L).withEndAction {
            searchOverlay.visibility = View.GONE
        }.start()
    }

    private fun renderSearchBody() {
        searchBodyHolder.removeAllViews()
        if (searchingNow) {
            val skelCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(16))
            }
            val fracs = floatArrayOf(0.74f, 0.58f, 0.82f, 0.64f, 0.70f, 0.52f, 0.76f)
            for (f in fracs) skelCol.addView(buildShimmerTrackRow(titleFrac = f))
            searchBodyHolder.addView(skelCol)
            return
        }
        if (searchResults.isNotEmpty()) {
            searchBodyHolder.addView(buildTrackRecycler(searchResults, allowReorder = false))
            return
        }
        val recent = store.getRecentSearches()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        if (recent.isNotEmpty()) {
            val hdr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            hdr.addView(TextView(this).apply {
                text = "Recent searches"
                setTextColor(cSub)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            hdr.addView(TextView(this).apply {
                text = "Clear"
                setTextColor(cAccent)
                textSize = 12.5f
                setPadding(dp(8), dp(4), dp(4), dp(4))
                setOnClickListener { store.clearRecentSearches(); renderSearchBody() }
            })
            col.addView(hdr)

            for (q in recent) {
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = MobileUiKit.cardDrawable(this@MainActivity, Color.TRANSPARENT, Color.TRANSPARENT, 10)
                    setPadding(dp(4), dp(11), dp(4), dp(11))
                    setOnClickListener {
                        searchEdit.setText(q)
                        searchEdit.setSelection(q.length)
                        runSearch(q)
                    }
                }
                r.addView(MobileUiKit.iconView(this, MobileUiKit.Icon.SEARCH, 18, cSub, 2))
                r.addView(TextView(this).apply {
                    text = q
                    setTextColor(cText)
                    textSize = 14.5f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(12)
                    }
                })
                col.addView(r)
            }
        } else {
            col.addView(emptyHint("Type a song name, artist, or paste any YouTube link."))
        }
        scroll.addView(col)
        searchBodyHolder.addView(scroll)
    }

    // ── Track Rows & Drag-and-Drop RecyclerView ───────────────────────────
    private fun buildStandardTrackRow(
        tr: Track,
        isActive: Boolean,
        onRemove: ((Track) -> Unit)?
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = MobileUiKit.cardDrawable(
                this@MainActivity,
                if (isActive) MobileUiKit.withAlpha(cAccent, 20) else Color.TRANSPARENT,
                Color.TRANSPARENT,
                10
            )
            setPadding(dp(16), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

            val thumbWrap = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
                MobileUiKit.applyRoundedOutline(this, 8)
            }
            val thumb = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(cInset)
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            ImageLoader.load(lifecycleScope, tr.thumbnail, thumb)
            thumbWrap.addView(thumb)
            if (isActive) {
                thumbWrap.addView(View(this@MainActivity).apply {
                    setBackgroundColor(Color.argb(128, 0, 0, 0))
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                })
                val eq = EqualizerBarsView(this@MainActivity).apply {
                    barColor = cAccent
                    isPlaying = isExoPlaying()
                    layoutParams = FrameLayout.LayoutParams(dp(18), dp(15), Gravity.CENTER)
                }
                activeEqViews.add(eq)
                thumbWrap.addView(eq)
            }
            addView(thumbWrap)

            val meta = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(6)
                }
            }
            meta.addView(TextView(this@MainActivity).apply {
                text = tr.title
                setTextColor(if (isActive) cAccent else cText)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            meta.addView(TextView(this@MainActivity).apply {
                text = if (tr.duration.isNotBlank()) "${tr.uploader} · ${tr.duration}" else tr.uploader
                setTextColor(cSub)
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
            addView(meta)

            val moreBtn = MobileUiKit.iconView(this@MainActivity, MobileUiKit.Icon.MORE_VERT, 18, cSub, 10).apply {
                background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
                setOnClickListener {
                    showTrackActionSheet(tr, onRemove?.let { fn -> { fn(tr) } })
                }
            }
            addView(moreBtn)

            setOnClickListener {
                playTrack(tr)
                if (searchOpen) closeSearchOverlay()
            }
        }
    }

    private fun buildTrackRecycler(
        tracks: List<Track>,
        allowReorder: Boolean,
        onReorder: ((Int, Int) -> Unit)? = null,
        onRemove: ((Track) -> Unit)? = null
    ): RecyclerView {
        val items = tracks.toMutableList()
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(24))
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
                row.background = MobileUiKit.cardDrawable(
                    this@MainActivity,
                    if (isPlaying) MobileUiKit.withAlpha(cAccent, 20) else Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    0
                )

                if (allowReorder) {
                    val grip = MobileUiKit.iconView(this@MainActivity, MobileUiKit.Icon.DRAG_HANDLE, 20, cSub, 8).apply {
                        setOnTouchListener { _, ev ->
                            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                                touchHelper?.startDrag(holder)
                            }
                            true
                        }
                    }
                    row.addView(grip)
                }

                val thumbWrap = FrameLayout(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                        if (!allowReorder) marginStart = dp(4)
                    }
                    MobileUiKit.applyRoundedOutline(this, 8)
                }
                val thumb = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(cInset)
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                ImageLoader.load(lifecycleScope, tr.thumbnail, thumb)
                thumbWrap.addView(thumb)
                if (isPlaying) {
                    thumbWrap.addView(View(this@MainActivity).apply {
                        setBackgroundColor(Color.argb(128, 0, 0, 0))
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    })
                    val eq = EqualizerBarsView(this@MainActivity).apply {
                        barColor = cAccent
                        this.isPlaying = isExoPlaying()
                        layoutParams = FrameLayout.LayoutParams(dp(18), dp(15), Gravity.CENTER)
                    }
                    activeEqViews.add(eq)
                    thumbWrap.addView(eq)
                }
                row.addView(thumbWrap)

                val meta = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(12)
                        marginEnd = dp(6)
                    }
                }
                meta.addView(TextView(this@MainActivity).apply {
                    text = tr.title
                    setTextColor(if (isPlaying) cAccent else cText)
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                meta.addView(TextView(this@MainActivity).apply {
                    text = if (tr.duration.isNotBlank()) "${tr.uploader} · ${tr.duration}" else tr.uploader
                    setTextColor(cSub)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                })
                row.addView(meta)

                val moreBtn = MobileUiKit.iconView(this@MainActivity, MobileUiKit.Icon.MORE_VERT, 18, cSub, 10).apply {
                    background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
                    setOnClickListener {
                        showTrackActionSheet(tr, onRemove?.let { fn -> { fn(tr) } })
                    }
                }
                row.addView(moreBtn)

                row.setOnClickListener {
                    playTrack(tr)
                    if (searchOpen) closeSearchOverlay()
                }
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
                override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                    super.onSelectedChanged(viewHolder, actionState)
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                        viewHolder?.itemView?.animate()?.scaleX(1.02f)?.scaleY(1.02f)?.alpha(0.92f)?.setDuration(120L)?.start()
                    }
                }
                override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                    super.clearView(recyclerView, viewHolder)
                    viewHolder.itemView.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(120L).start()
                }
                override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
                override fun isLongPressDragEnabled(): Boolean = true
            })
            touchHelper.attachToRecyclerView(rv)
        }

        rv.adapter = adapter
        return rv
    }

    // ── REVAMPED MATERIAL BOTTOM SHEETS (Zero Stock AlertDialogs!) ────────
    private fun showTrackActionSheet(track: Track, onRemove: (() -> Unit)?) {
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            // Header with cover art, title, artist, and instant Favorite heart
            val hdr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(2), dp(4), dp(14))
            }
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(cInset)
                layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
                MobileUiKit.applyRoundedOutline(this, 10)
            }
            ImageLoader.load(lifecycleScope, track.thumbnail, thumb)
            hdr.addView(thumb)

            val meta = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(8)
                }
            }
            meta.addView(TextView(this).apply {
                text = track.title
                setTextColor(cText)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            meta.addView(TextView(this).apply {
                text = if (track.duration.isNotBlank()) "${track.uploader} · ${track.duration}" else track.uploader
                setTextColor(cSub)
                textSize = 12.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            hdr.addView(meta)

            val liked = store.isFavorite(track.id)
            val heartBtn = MobileUiKit.iconView(
                this,
                if (liked) MobileUiKit.Icon.HEART_FILLED else MobileUiKit.Icon.HEART_OUTLINE,
                22,
                if (liked) cAccent else cSub,
                8
            ).apply {
                background = MobileUiKit.pillDrawable(this@MainActivity, Color.TRANSPARENT)
                setOnClickListener {
                    toggleFavoriteWithFeedback(track)
                    dialog.dismiss()
                }
            }
            hdr.addView(heartBtn)
            col.addView(hdr)
            col.addView(divider())
            col.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(6)) })

            col.addView(MobileUiKit.sheetActionRow(
                this, MobileUiKit.Icon.PLAY_NEXT, "Play next", "Insert right after current track",
                cText, cSub, cText
            ) {
                val pos = max(0, queueIndex + 1).coerceAtMost(queue.size)
                queue.add(pos, track)
                nowPlaying.refreshQueueList()
                toast("Playing next: ${track.title}")
                dialog.dismiss()
            })

            col.addView(MobileUiKit.sheetActionRow(
                this, MobileUiKit.Icon.ADD_QUEUE, "Add to queue", "Append to the end of Up Next",
                cText, cSub, cText
            ) {
                queue.add(track)
                nowPlaying.refreshQueueList()
                toast("Added to queue")
                dialog.dismiss()
            })

            col.addView(MobileUiKit.sheetActionRow(
                this, MobileUiKit.Icon.ADD_PLAYLIST, "Add to playlist", "Save into an existing or new playlist",
                cText, cSub, cText
            ) {
                dialog.dismiss()
                showPlaylistPickerSheet(track)
            })

            if (track.source != "local") {
                val cachedFile = LocalLibraryManager.getOfflineFile(this, track.id)
                if (cachedFile != null) {
                    col.addView(MobileUiKit.sheetActionRow(
                        this, MobileUiKit.Icon.DOWNLOAD, "Remove offline copy", "Saved locally for zero-data playback",
                        cText, cSub, cGreen
                    ) {
                        LocalLibraryManager.deleteOfflineFile(this, track.id)
                        toast("Removed offline copy")
                        if (activeTab == "library") renderActiveTab()
                        dialog.dismiss()
                    })
                } else {
                    col.addView(MobileUiKit.sheetActionRow(
                        this, MobileUiKit.Icon.DOWNLOAD, "Save offline", "Download audio to phone cache for offline listening",
                        cText, cSub, cAccent
                    ) {
                        dialog.dismiss()
                        downloadTrackOffline(track)
                    })
                }
            }

            col.addView(MobileUiKit.sheetActionRow(
                this, MobileUiKit.Icon.BOOK, "Liner notes & song lore", "Album, year, genre tags & Wikipedia story",
                cText, cSub, cText
            ) {
                dialog.dismiss()
                StudioSheets.showLinerNotesSheet(this, lifecycleScope, currentSheetTheme(), track, featureStore)
            })

            col.addView(MobileUiKit.sheetActionRow(
                this, MobileUiKit.Icon.RADIO, "Start similar radio", "Queue songs with a matching vibe",
                cText, cSub, cAccent
            ) {
                dialog.dismiss()
                startRadioFromTrack(track)
            })

            if (onRemove != null) {
                col.addView(MobileUiKit.sheetActionRow(
                    this, MobileUiKit.Icon.REMOVE, "Remove from list", null,
                    cAccent, cSub, cAccent
                ) {
                    onRemove()
                    dialog.dismiss()
                })
            }
        }.show()
    }

    private fun showPlaylistPickerSheet(track: Track) {
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            col.addView(TextView(this).apply {
                text = "Save to playlist"
                setTextColor(cText)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(4), 0, dp(4), dp(12))
            })

            col.addView(MobileUiKit.sheetActionRow(
                this, MobileUiKit.Icon.ADD_PLAYLIST, "Create new playlist", "Start a new playlist with this track",
                cAccent, cSub, cAccent
            ) {
                dialog.dismiss()
                showCreatePlaylistSheet(initialTrack = track)
            })

            val pls = store.getPlaylists()
            if (pls.isNotEmpty()) {
                col.addView(divider())
                for (pl in pls) {
                    col.addView(MobileUiKit.sheetActionRow(
                        this, MobileUiKit.Icon.LIBRARY, pl.name,
                        "${pl.tracks.size} ${if (pl.tracks.size == 1) "song" else "songs"}",
                        cText, cSub, cText
                    ) {
                        store.addTrackToPlaylist(pl.id, track)
                        toast("Added to ${pl.name}")
                        if (activeTab == "library") renderActiveTab()
                        dialog.dismiss()
                    })
                }
            }
        }.show()
    }

    private fun showAudioStudioSheet() {
        StudioSheets.showProAudioStudioSheet(
            ctx = this,
            theme = currentSheetTheme(),
            initialDsp = dsp,
            featureStore = featureStore
        ) { nextDsp ->
            dsp = nextDsp
            PlaybackService.instance?.applyDspSettings(dsp)
            val tid = currentTrack?.id
            if (tid != null && featureStore.perTrackAudioMemory) {
                featureStore.saveTrackDsp(tid, dsp)
            }
            nowPlaying.syncMeta()
        }
    }

    private fun showApiKeySheet() {
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            col.addView(TextView(this).apply {
                text = "Gemini AI API Key"
                setTextColor(cText)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
            })
            val status = store.getMaskedApiKey()?.let { "Active key: $it" } ?: "Not configured yet"
            col.addView(TextView(this).apply {
                text = "$status · Stored locally on your phone."
                setTextColor(cSub)
                textSize = 12.5f
                setPadding(0, dp(4), 0, dp(12))
            })
            val inp = EditText(this).apply {
                hint = "Paste AIzaSy... key"
                setHintTextColor(cSub)
                setTextColor(cText)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(store.geminiApiKey)
                background = MobileUiKit.cardDrawable(this@MainActivity, cInset, cBorder, 12)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            col.addView(inp)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(14)
                }
            }
            btnRow.addView(pillTabButton("Cancel", false) { dialog.dismiss() })
            btnRow.addView(spaceX(8))
            btnRow.addView(accentPill("Save Key") {
                store.geminiApiKey = inp.text.toString().trim()
                toast(if (store.geminiApiKey.isNotBlank()) "Gemini API key saved" else "API key cleared")
                dialog.dismiss()
                buildShell()
            })
            col.addView(btnRow)
        }.show()
    }

    private fun showCreatePlaylistSheet(initialTrack: Track? = null) {
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            col.addView(TextView(this).apply {
                text = "New Playlist"
                setTextColor(cText)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(12))
            })
            val inp = EditText(this).apply {
                hint = "Playlist name..."
                setHintTextColor(cSub)
                setTextColor(cText)
                isSingleLine = true
                background = MobileUiKit.cardDrawable(this@MainActivity, cInset, cBorder, 12)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            col.addView(inp)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(14)
                }
            }
            btnRow.addView(pillTabButton("Cancel", false) { dialog.dismiss() })
            btnRow.addView(spaceX(8))
            btnRow.addView(accentPill("Create") {
                val name = inp.text.toString().trim()
                if (name.isNotEmpty()) {
                    val pl = store.createPlaylist(name)
                    if (initialTrack != null) {
                        store.addTrackToPlaylist(pl.id, initialTrack)
                        toast("Created ${pl.name} & added track")
                    } else {
                        toast("Created ${pl.name}")
                    }
                    if (activeTab == "library") renderActiveTab()
                    dialog.dismiss()
                }
            })
            col.addView(btnRow)
        }.show()
    }

    private fun showImportPlaylistSheet() {
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            col.addView(TextView(this).apply {
                text = "Import Playlist"
                setTextColor(cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
            })
            col.addView(TextView(this).apply {
                text = "Import directly from a YouTube playlist URL, or load a JSON / M3U backup from Resonance PC."
                setTextColor(cSub)
                textSize = 12.5f
                setPadding(0, dp(4), 0, dp(12))
            })

            // 1. YouTube Playlist URL Import
            val urlInput = EditText(this).apply {
                hint = "https://youtube.com/playlist?list=..."
                setHintTextColor(cSub)
                setTextColor(cText)
                textSize = 13.5f
                isSingleLine = true
                background = MobileUiKit.cardDrawable(this@MainActivity, cInset, cBorder, 12)
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            col.addView(urlInput)

            val statusText = TextView(this).apply {
                text = ""
                setTextColor(cAccent)
                textSize = 12f
                visibility = View.GONE
                setPadding(dp(4), dp(6), dp(4), 0)
            }
            col.addView(statusText)

            val urlBtnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(14)
                }
            }
            lateinit var importUrlBtn: TextView
            importUrlBtn = accentPill("Import YouTube URL") {
                val url = urlInput.text.toString().trim()
                if (url.isEmpty()) {
                    toast("Paste a YouTube playlist URL first")
                    return@accentPill
                }
                importUrlBtn.isEnabled = false
                importUrlBtn.alpha = 0.6f
                statusText.visibility = View.VISIBLE
                statusText.text = "Fetching tracks from YouTube playlist..."
                lifecycleScope.launch {
                    try {
                        val imported = YouTubeExtractor.fetchYouTubePlaylist(url)
                        val pl = store.createPlaylistWithTracks(imported.title, imported.tracks, "Imported from YouTube")
                        toast("Imported \"${pl.name}\" (${pl.tracks.size} songs)")
                        dialog.dismiss()
                        activeTab = "library"
                        librarySubTab = "playlists"
                        openPlaylistId = pl.id
                        renderActiveTab(animate = true)
                    } catch (e: Exception) {
                        statusText.text = e.message ?: "Could not import playlist"
                        importUrlBtn.isEnabled = true
                        importUrlBtn.alpha = 1f
                    }
                }
            }
            urlBtnRow.addView(importUrlBtn)
            col.addView(urlBtnRow)

            col.addView(divider())
            col.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(6)) })

            // 2. Import JSON file (Resonance PC backup compatible)
            col.addView(MobileUiKit.sheetActionRow(
                this,
                MobileUiKit.Icon.ADD_PLAYLIST,
                "Import JSON backup (.json)",
                "Compatible with Resonance PC exported playlists",
                cText, cSub, cAccent
            ) {
                pendingImportMode = "json"
                dialog.dismiss()
                importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            })

            // 3. Import M3U / M3U8 file
            col.addView(MobileUiKit.sheetActionRow(
                this,
                MobileUiKit.Icon.LIBRARY,
                "Import M3U playlist (.m3u / .m3u8)",
                "Load standard M3U files with YouTube links",
                cText, cSub, cText
            ) {
                pendingImportMode = "m3u"
                dialog.dismiss()
                importFileLauncher.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/plain", "*/*"))
            })
        }.show()
    }

    private fun handleImportedFileUri(uri: Uri, mode: String) {
        try {
            val fileName = getDisplayFileName(uri).substringBeforeLast(".").ifBlank { "Imported Playlist" }
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("Unable to read selected file")

            val effectiveMode = if (text.trimStart().startsWith("#EXTM3U") || mode == "m3u") "m3u" else "json"
            if (effectiveMode == "m3u") {
                val pl = store.importFromM3u(text, fileName)
                toast("Imported \"${pl.name}\" (${pl.tracks.size} songs)")
                activeTab = "library"
                librarySubTab = "playlists"
                openPlaylistId = pl.id
                renderActiveTab(animate = true)
            } else {
                val imported = store.importFromJson(text, fileName)
                val totalTracks = imported.sumOf { it.tracks.size }
                toast("Imported ${imported.size} playlist(s) · $totalTracks songs")
                activeTab = "library"
                librarySubTab = "playlists"
                openPlaylistId = imported.firstOrNull()?.id
                renderActiveTab(animate = true)
            }
        } catch (e: Exception) {
            toast("Import failed: ${e.message}")
        }
    }

    private fun getDisplayFileName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: "playlist"
        } catch (_: Exception) {
            "playlist"
        }
    }

    private fun showExportPlaylistSheet(pl: Playlist) {
        val safeName = pl.name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifBlank { "playlist" }
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            col.addView(TextView(this).apply {
                text = "Export \"${pl.name}\""
                setTextColor(cText)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(4), 0, dp(4), dp(10))
            })
            col.addView(MobileUiKit.sheetActionRow(
                this,
                MobileUiKit.Icon.ADD_PLAYLIST,
                "Save as JSON (.json)",
                "Can be imported directly into Resonance PC or Android",
                cText, cSub, cAccent
            ) {
                pendingExportContent = store.exportPlaylistJson(pl)
                dialog.dismiss()
                exportFileLauncher.launch("$safeName.json")
            })
            col.addView(MobileUiKit.sheetActionRow(
                this,
                MobileUiKit.Icon.LIBRARY,
                "Save as M3U (.m3u)",
                "Universal playlist format with YouTube URLs",
                cText, cSub, cText
            ) {
                pendingExportContent = store.exportPlaylistM3u(pl)
                dialog.dismiss()
                exportFileLauncher.launch("$safeName.m3u")
            })
        }.show()
    }

    private fun showManualLyricsSheet() {
        val tr = currentTrack ?: return
        MobileUiKit.createStyledBottomSheet(this, cPanel, MobileUiKit.withAlpha(cText, 60)) { col, dialog ->
            col.addView(TextView(this).apply {
                text = "Search Lyrics"
                setTextColor(cText)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(10))
            })
            val tIn = EditText(this).apply {
                hint = "Song Title"
                setHintTextColor(cSub)
                setTextColor(cText)
                isSingleLine = true
                setText(tr.title)
                background = MobileUiKit.cardDrawable(this@MainActivity, cInset, cBorder, 12)
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            val aIn = EditText(this).apply {
                hint = "Artist (optional)"
                setHintTextColor(cSub)
                setTextColor(cText)
                isSingleLine = true
                setText(tr.uploader)
                background = MobileUiKit.cardDrawable(this@MainActivity, cInset, cBorder, 12)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
            }
            col.addView(tIn)
            col.addView(aIn)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(14)
                }
            }
            btnRow.addView(pillTabButton("Cancel", false) { dialog.dismiss() })
            btnRow.addView(spaceX(8))
            btnRow.addView(accentPill("Find Lyrics") {
                fetchLyrics(tr, tIn.text.toString().trim(), aIn.text.toString().trim(), forceRefresh = true)
                dialog.dismiss()
            })
            col.addView(btnRow)
        }.show()
    }

    // ── Playback, Home Mix & Stream Recovery Engine ───────────────────────
    private fun loadInitialHomeMix() {
        homeMixJob?.cancel()
        loadingHomeMix = true
        homeMixJob = lifecycleScope.launch {
            try {
                val recent = store.getUniqueRecentTracks(27)
                val favs = store.getFavorites()
                val seed = recent.firstOrNull() ?: favs.firstOrNull()
                if (seed != null) {
                    homeMixTracks = YouTubeExtractor.getSimilarTracks(seed.id, 15)
                } else {
                    val picks = YouTubeExtractor.search("popular indie electronic anime music official audio", 27)
                    starterCarouselTracks = picks.distinctBy { it.id }.take(27)
                    homeMixTracks = picks.drop(9).take(12).ifEmpty { picks.take(12) }
                }
            } catch (_: Exception) {
            } finally {
                loadingHomeMix = false
                if (activeTab == "home") renderActiveTab()
            }
        }
    }

    private fun loadMoodMix(label: String, query: String) {
        homeMixJob?.cancel()
        loadingHomeMix = true
        homeMixJob = lifecycleScope.launch {
            try {
                homeMixTracks = YouTubeExtractor.search(query, 16)
            } catch (e: Exception) {
                toast("Could not load $label mix")
            } finally {
                loadingHomeMix = false
                if (activeTab == "home") renderActiveTab()
            }
        }
    }

    private fun runSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        store.addRecentSearch(q)
        searchingNow = true
        renderSearchBody()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchEdit.windowToken, 0)
        lifecycleScope.launch {
            try {
                searchResults = YouTubeExtractor.search(q, 25)
                if (searchResults.isEmpty()) toast("No songs found")
            } catch (e: Exception) {
                toast("Search failed: ${e.message}")
            } finally {
                searchingNow = false
                renderSearchBody()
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

    private fun startRadioFromTrack(track: Track) {
        toast("Building similar radio...")
        lifecycleScope.launch {
            try {
                val sim = YouTubeExtractor.getSimilarTracks(track.id, 18)
                val radioList = mutableListOf(track)
                radioList.addAll(sim.filter { it.id != track.id })
                playList(radioList, 0)
            } catch (e: Exception) {
                playTrack(track)
            }
        }
    }

    private fun playTrack(track: Track, keepQueue: Boolean = false, preferAlternative: Boolean = false) {
        if (!keepQueue) {
            val existing = queue.indexOfFirst { it.id == track.id }
            if (existing >= 0) {
                queueIndex = existing
            } else {
                queue.add(max(0, queueIndex + 1), track)
                queueIndex = max(0, queueIndex + 1).coerceAtMost(queue.lastIndex)
            }
        }

        if (!preferAlternative) retriedTrackId = null
        currentTrack = track
        recentShuffleIds.remove(track.id)
        recentShuffleIds.add(track.id)
        if (recentShuffleIds.size > 30) recentShuffleIds.removeAt(0)

        // Reset per-track automation trackers
        currentSponsorSegments = emptyList()
        skippedSegmentUuids.clear()
        scrobbledTrackId = null
        sonicSavedTrackId = null
        crossfadeTriggeredForTrackId = null
        reelSoughtForTrackId = null

        // Restore Per-Track DSP Memory if enabled (unless PC handoff provided explicit audioSettings)
        val handoffDsp = pendingHandoffDsp
        pendingHandoffDsp = null
        if (handoffDsp != null) {
            dsp = handoffDsp.copy(perTrackMemory = featureStore.perTrackAudioMemory)
            PlaybackService.instance?.applyDspSettings(dsp)
            if (featureStore.perTrackAudioMemory) {
                featureStore.saveTrackDsp(track.id, dsp)
            }
        } else if (featureStore.perTrackAudioMemory) {
            val remembered = featureStore.getTrackDsp(track.id)
            dsp = remembered ?: AudioDspSettings(perTrackMemory = true)
            PlaybackService.instance?.applyDspSettings(dsp)
        }

        currentStreamInfo = "LOADING..."
        miniDockWrap.visibility = View.VISIBLE
        syncTrackMetaUI()
        fetchLyrics(track)
        if (track.source != "local") {
            fetchSimilarForTrack(track)
            fetchSponsorSegmentsForTrack(track)
        }

        // Submit ListenBrainz playing_now if configured
        val lbToken = featureStore.listenBrainzToken
        if (lbToken.isNotBlank()) {
            lifecycleScope.launch { ListenBrainzClient.submitPlayingNow(lbToken, track) }
        }

        playJob?.cancel()
        playJob = lifecycleScope.launch {
            try {
                val offlineFile = if (track.source != "local") LocalLibraryManager.getOfflineFile(this@MainActivity, track.id) else null
                val stream = when {
                    track.source == "local" && track.localUri.isNotBlank() -> {
                        ResolvedStream(
                            url = track.localUri,
                            userAgent = "Resonance-Android/1.1.0",
                            durationSeconds = track.durationSeconds,
                            bitrateKbps = 0,
                            codec = "LOCAL",
                            clientLabel = "LOCAL"
                        )
                    }
                    offlineFile != null -> {
                        ResolvedStream(
                            url = Uri.fromFile(offlineFile).toString(),
                            userAgent = "Resonance-Android/1.1.0",
                            durationSeconds = track.durationSeconds,
                            bitrateKbps = 0,
                            codec = "OFFLINE",
                            clientLabel = "OFFLINE"
                        )
                    }
                    else -> YouTubeExtractor.resolveAudioStream(track.id, preferAlternative = preferAlternative)
                }

                val updated = if (track.durationSeconds <= 0 && stream.durationSeconds > 0) {
                    track.copy(durationSeconds = stream.durationSeconds)
                } else track
                currentTrack = updated
                currentStreamInfo = when (stream.codec) {
                    "LOCAL" -> "LOCAL AUDIO"
                    "OFFLINE" -> "OFFLINE CACHE"
                    else -> "${stream.codec} · ${stream.bitrateKbps}kbps"
                }
                PlaybackService.instance?.playStream(updated, stream)
                val seekTarget = pendingSeekAfterLoadMs
                pendingSeekAfterLoadMs = 0L
                if (seekTarget > 1000L) {
                    PlaybackService.instance?.seekTo(seekTarget)
                }
                if (pendingCrossfadeFadeIn && featureStore.crossfadeSec > 0) {
                    pendingCrossfadeFadeIn = false
                    crossfadeFadeInStartedAt = System.currentTimeMillis()
                    PlaybackService.instance?.setCrossfadeVolume(0.08f)
                } else {
                    pendingCrossfadeFadeIn = false
                    crossfadeFadeInStartedAt = 0L
                    PlaybackService.instance?.setCrossfadeVolume(1f)
                }
                if (track.durationSeconds <= 0 && stream.durationSeconds > 0) {
                    val curLyr = currentLyrics
                    if (curLyr == null || !curLyr.synced || curLyr.lines.isEmpty()) {
                        fetchLyrics(updated, forceRefresh = true)
                    }
                }
                if (store.recordPlay(updated)) {
                    if (activeTab == "home" || activeTab == "insights") renderActiveTab()
                }
                syncTrackMetaUI()
            } catch (e: Exception) {
                currentStreamInfo = "ERROR"
                syncTrackMetaUI()
                toast("Playback error: ${e.message}")
            }
        }
    }

    private fun handleExoPlaybackError(errMsg: String) {
        val tr = currentTrack ?: return
        if (tr.source != "local" && retriedTrackId != tr.id) {
            retriedTrackId = tr.id
            YouTubeExtractor.invalidateStreamCache(tr.id)
            currentStreamInfo = "RETRYING..."
            syncTrackMetaUI()
            playTrack(tr, keepQueue = true, preferAlternative = true)
        } else {
            currentStreamInfo = "ERROR"
            syncTrackMetaUI()
            toast("Stream error: $errMsg")
        }
    }

    private fun fetchSimilarForTrack(track: Track) {
        similarJob?.cancel()
        loadingSimilar = true
        similarTracks = emptyList()
        if (::nowPlaying.isInitialized) nowPlaying.refreshRelatedView()
        similarJob = lifecycleScope.launch {
            try {
                similarTracks = YouTubeExtractor.getSimilarTracks(track.id, 18)
                if (selectedMood == null && similarTracks.isNotEmpty()) {
                    homeMixTracks = similarTracks
                }
            } catch (_: Exception) {
                similarTracks = emptyList()
            } finally {
                loadingSimilar = false
                if (::nowPlaying.isInitialized) nowPlaying.refreshRelatedView()
            }
        }
    }

    private fun fetchLyrics(
        track: Track,
        overrideTitle: String? = null,
        overrideArtist: String? = null,
        forceRefresh: Boolean = false
    ) {
        currentLyrics = null
        if (::nowPlaying.isInitialized) nowPlaying.refreshLyricsView(force = true)
        lyricsJob?.cancel()
        lyricsJob = lifecycleScope.launch {
            val result = LyricsRepository.fetchLyrics(
                trackId = track.id,
                rawTitle = overrideTitle ?: track.title,
                rawArtist = overrideArtist ?: track.uploader,
                durationSec = track.durationSeconds,
                forceRefresh = forceRefresh
            )
            if (currentTrack?.id != track.id) return@launch
            currentLyrics = result
            if (::nowPlaying.isInitialized) nowPlaying.refreshLyricsView(force = true)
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
            SmartMixEngine.pickNextTrackIndex(
                queue = queue,
                currentIndex = queueIndex,
                recentTrackIds = recentShuffleIds,
                history = store.getHistory(),
                vaultDiggerEnabled = featureStore.vaultDiggerShuffle
            )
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
        if (pendingCrossfadeFadeIn || (crossfadeFadeInStartedAt > 0L && System.currentTimeMillis() - crossfadeFadeInStartedAt < 4000L)) {
            return
        }
        if (repeatMode == 2 && currentTrack != null) {
            PlaybackService.instance?.seekTo(0L)
            PlaybackService.instance?.getExoPlayer()?.play()
            return
        }
        playNext()
    }

    private fun toggleFavoriteWithFeedback(track: Track) {
        val liked = store.toggleFavorite(track)
        syncTrackMetaUI()
        toast(if (liked) "Saved to Favorites" else "Removed from Favorites")
        if (activeTab == "library") renderActiveTab()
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

    private fun syncTrackMetaUI() {
        val tr = currentTrack
        miniDockWrap.visibility = if (tr != null) View.VISIBLE else View.GONE
        miniTitle.text = tr?.title ?: "No Track Loaded"
        miniArtist.text = if (tr != null) {
            if (currentStreamInfo.isNotBlank()) "${tr.uploader} · $currentStreamInfo" else tr.uploader
        } else ""
        val liked = tr != null && store.isFavorite(tr.id)
        miniLikeIcon.setImageDrawable(
            MobileUiKit.VectorIconDrawable(
                if (liked) MobileUiKit.Icon.HEART_FILLED else MobileUiKit.Icon.HEART_OUTLINE,
                if (liked) cAccent else cSub,
                dp(20)
            )
        )
        ImageLoader.loadWithPalette(lifecycleScope, tr?.thumbnail, miniThumb) { pal ->
            currentAlbumPalette = pal
            if (::homeAuroraView.isInitialized) {
                homeAuroraView.setPalette(pal, animate = true)
            }
        }
        if (::nowPlaying.isInitialized) {
            nowPlaying.syncMeta()
            nowPlaying.refreshQueueList()
        }
    }

    private fun isExoPlaying(): Boolean = PlaybackService.instance?.getExoPlayer()?.isPlaying == true

    private fun buildShimmerTrackRow(titleFrac: Float = 0.68f): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(ShimmerSkeletonView(this).apply {
            isLight = this@MainActivity.isLight
            cornerRadiusDp = 8f
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
        })
        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        }
        val availW = (resources.displayMetrics.widthPixels - dp(104)).coerceAtLeast(dp(140))
        meta.addView(ShimmerSkeletonView(this).apply {
            isLight = this@MainActivity.isLight
            cornerRadiusDp = 5f
            layoutParams = LinearLayout.LayoutParams((availW * titleFrac).toInt(), dp(14))
        })
        meta.addView(ShimmerSkeletonView(this).apply {
            isLight = this@MainActivity.isLight
            cornerRadiusDp = 5f
            layoutParams = LinearLayout.LayoutParams((availW * (titleFrac * 0.62f)).toInt(), dp(11)).apply {
                topMargin = dp(7)
            }
        })
        row.addView(meta)
        return row
    }

    // ── Zero-Gemini Studio Helpers & Automation Loop ──────────────────────
    private fun currentSheetTheme() = StudioSheets.SheetTheme(
        isLight = isLight,
        cPanel = cPanel,
        cInset = cInset,
        cBorder = cBorder,
        cText = cText,
        cSub = cSub,
        cAccent = cAccent,
        cGreen = cGreen
    )

    private fun openResonanceLinkSheet() {
        StudioSheets.showResonanceLinkSheet(
            ctx = this,
            scope = lifecycleScope,
            theme = currentSheetTheme(),
            localStore = store,
            featureStore = featureStore,
            currentTrack = { currentTrack },
            currentPosSec = { (PlaybackService.instance?.getExoPlayer()?.currentPosition ?: 0L) / 1000.0 },
            queue = { queue.toList() },
            queueIndex = { queueIndex },
            dsp = { dsp },
            onPullFromPcSuccess = { res ->
                val tr = res.track ?: return@showResonanceLinkSheet
                pendingSeekAfterLoadMs = (res.positionSec * 1000.0).toLong()
                pendingHandoffDsp = res.audioSettings
                if (res.queue.isNotEmpty()) {
                    queue.clear()
                    queue.addAll(res.queue)
                    val idx = res.queue.indexOfFirst { it.id == tr.id }.takeIf { it >= 0 } ?: res.queueIndex.coerceIn(0, queue.lastIndex)
                    queueIndex = idx
                    playTrack(queue[idx], keepQueue = true)
                } else {
                    playTrack(tr)
                }
                toast("Continued from PC at ${res.positionSec.toInt()}s")
            },
            onSendToPcSuccess = {
                PlaybackService.instance?.getExoPlayer()?.pause()
                toast("Handed off playback to Windows PC")
            },
            onLibrarySynced = {
                renderActiveTab()
                if (::nowPlaying.isInitialized) nowPlaying.refreshMarkers()
            }
        )
    }

    private fun openIntegrationsSheet() {
        StudioSheets.showIntegrationsSettingsSheet(
            ctx = this,
            scope = lifecycleScope,
            theme = currentSheetTheme(),
            featureStore = featureStore,
            onOpenLinkSheet = { openResonanceLinkSheet() },
            onOpenGeminiKeySheet = { showApiKeySheet() },
            onSettingsChanged = {
                if (activeTab == "library") renderActiveTab()
                if (::nowPlaying.isInitialized) nowPlaying.refreshMarkers()
            }
        )
    }

    private fun toggleHighlightsReel() {
        highlightsReelActive = !highlightsReelActive
        reelSoughtForTrackId = null
        reelTrackStartedPosMs = PlaybackService.instance?.getExoPlayer()?.currentPosition ?: 0L
        toast(if (highlightsReelActive) "Highlights Reel ON (20s/track)" else "Highlights Reel OFF")
        if (::nowPlaying.isInitialized) nowPlaying.refreshQueueList()
    }

    private fun fetchSponsorSegmentsForTrack(track: Track) {
        sponsorJob?.cancel()
        if (track.source == "local" || track.id.length != 11) {
            currentSponsorSegments = emptyList()
            if (::nowPlaying.isInitialized) nowPlaying.refreshMarkers()
            return
        }
        sponsorJob = lifecycleScope.launch {
            val segs = SponsorBlockClient.fetchSegments(track.id)
            if (currentTrack?.id == track.id) {
                currentSponsorSegments = segs
                if (::nowPlaying.isInitialized) nowPlaying.refreshMarkers()
            }
        }
    }

    private fun downloadTrackOffline(track: Track) {
        toast("Caching \"${track.title}\" for offline playback...")
        lifecycleScope.launch {
            try {
                LocalLibraryManager.downloadForOffline(this@MainActivity, track)
                toast("Saved offline: ${track.title}")
                if (activeTab == "library") renderActiveTab()
            } catch (e: Exception) {
                toast("Offline save failed: ${e.message}")
            }
        }
    }

    private fun buildLocalAndOfflineView(localTracks: List<Track>, offlineIds: Set<String>): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(24))
        }

        // Resolve cached offline tracks from known metadata (favorites, playlists, history, current)
        val catalog = linkedMapOf<String, Track>()
        currentTrack?.let { catalog[it.id] = it }
        store.getFavorites().forEach { catalog.putIfAbsent(it.id, it) }
        store.getPlaylists().forEach { pl -> pl.tracks.forEach { catalog.putIfAbsent(it.id, it) } }
        store.getUniqueRecentTracks(80).forEach { catalog.putIfAbsent(it.id, it) }
        val offlineTracks = offlineIds.map { id ->
            catalog[id] ?: Track(id = id, title = "Cached Track ($id)", uploader = "Offline Cache")
        }

        // 1. Local Device Audio section
        val localHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        localHdr.addView(TextView(this).apply {
            text = "Device Audio (${localTracks.size})"
            setTextColor(cText)
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (localTracks.isNotEmpty()) {
            localHdr.addView(pillTabButton("Play all", false) { playList(localTracks, 0) })
        }
        col.addView(localHdr)

        if (localTracks.isEmpty()) {
            col.addView(emptyHint("Tap + Import Audio above to add MP3, FLAC, M4A, or WAV files from your phone."))
        } else {
            for (tr in localTracks) {
                col.addView(buildStandardTrackRow(tr, isActive = currentTrack?.id == tr.id) { toRemove ->
                    featureStore.removeLocalTrack(toRemove.id)
                    renderActiveTab()
                })
            }
        }

        // 2. Offline Cached Songs section
        val offHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(6))
        }
        offHdr.addView(TextView(this).apply {
            text = "Offline Cached (${offlineTracks.size})"
            setTextColor(cText)
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (offlineTracks.isNotEmpty()) {
            offHdr.addView(pillTabButton("Play all", false) { playList(offlineTracks, 0) })
        }
        col.addView(offHdr)

        if (offlineTracks.isEmpty()) {
            col.addView(emptyHint("Tap ⋮ on any track and choose Save offline to listen without internet."))
        } else {
            for (tr in offlineTracks) {
                col.addView(buildStandardTrackRow(tr, isActive = currentTrack?.id == tr.id) { toRemove ->
                    LocalLibraryManager.deleteOfflineFile(this, toRemove.id)
                    toast("Deleted offline copy")
                    renderActiveTab()
                })
            }
        }

        scroll.addView(col)
        return scroll
    }

    private fun runPlaybackAutomationTick(
        svc: PlaybackService,
        frame: VizFrame,
        playing: Boolean,
        posMs: Long,
        durMs: Long,
        nowMs: Long
    ) {
        val tr = currentTrack ?: return
        val posSec = posMs / 1000.0
        val durSec = durMs / 1000.0

        // 1. Crossfade smooth volume fade-in after track handoff
        val xfSec = featureStore.crossfadeSec
        if (xfSec > 0 && crossfadeFadeInStartedAt > 0L) {
            val elapsed = (nowMs - crossfadeFadeInStartedAt) / 1000f
            val vol = (elapsed / xfSec.toFloat()).coerceIn(0.08f, 1f)
            svc.setCrossfadeVolume(vol)
            if (vol >= 0.99f) {
                crossfadeFadeInStartedAt = 0L
                svc.setCrossfadeVolume(1f)
            }
        }

        if (!playing) return

        // 2. SponsorBlock Auto-Skip
        if (featureStore.sponsorBlockEnabled && currentSponsorSegments.isNotEmpty()) {
            for (seg in currentSponsorSegments) {
                val key = seg.uuid.ifBlank { "${seg.startSec}-${seg.endSec}" }
                if (!skippedSegmentUuids.contains(key) && posSec >= seg.startSec && posSec < seg.endSec - 0.5) {
                    skippedSegmentUuids.add(key)
                    val targetMs = (seg.endSec * 1000.0).toLong()
                    if (durMs > 0L && targetMs >= durMs - 1000L) {
                        onTrackFinished()
                    } else {
                        svc.seekTo(targetMs)
                    }
                    toast("Skipped ${seg.category.replace('_', ' ')}")
                    return
                }
            }
        }

        // 3. Highlights Reel (20s preview per track starting from Cue 1 or 25% mark)
        if (highlightsReelActive && durMs > 25_000L) {
            if (reelSoughtForTrackId != tr.id) {
                reelSoughtForTrackId = tr.id
                val cue1 = featureStore.getHotCues(tr.id).firstOrNull()
                val startMs = if (cue1 != null && cue1.timeSec * 1000.0 < durMs - 10_000L) {
                    (cue1.timeSec * 1000.0).toLong()
                } else {
                    (durMs * 0.25).toLong()
                }
                reelTrackStartedPosMs = startMs
                svc.seekTo(startMs)
                return
            } else if (posMs - reelTrackStartedPosMs >= 20_000L) {
                playNext()
                return
            }
        }

        // 4. Smooth Crossfade Lead-Out near track end (only if there is a next track!)
        val hasNext = repeatMode == 1 || shuffleOn || (queueIndex + 1 < queue.size)
        if (xfSec > 0 && repeatMode != 2 && hasNext && durSec > xfSec + 10.0 && queue.size > 1) {
            val remaining = (durSec - posSec).toFloat()
            if (remaining in 0f..xfSec.toFloat()) {
                val vol = (remaining / xfSec.toFloat()).coerceIn(0.05f, 1f)
                svc.setCrossfadeVolume(vol)
                if (remaining <= 0.65f && crossfadeTriggeredForTrackId != tr.id) {
                    crossfadeTriggeredForTrackId = tr.id
                    pendingCrossfadeFadeIn = true
                    playNext()
                    return
                }
            } else if (crossfadeFadeInStartedAt == 0L) {
                svc.setCrossfadeVolume(1f)
            }
        } else if (crossfadeFadeInStartedAt == 0L) {
            svc.setCrossfadeVolume(1f)
        }

        // 5. ListenBrainz Scrobble once played >= 30s (or >= 50% for short tracks)
        val lbToken = featureStore.listenBrainzToken
        if (lbToken.isNotBlank() && scrobbledTrackId != tr.id && durMs > 15_000L) {
            val threshold = min(30_000L, durMs / 2L)
            if (posMs >= threshold) {
                scrobbledTrackId = tr.id
                lifecycleScope.launch { ListenBrainzClient.submitScrobble(lbToken, tr) }
            }
        }

        // 6. Capture Local Sonic Features & Enrich Media Notification Subtitle with BPM
        if (posMs >= 15_000L && sonicSavedTrackId != tr.id) {
            sonicSavedTrackId = tr.id
            val feat = svc.audioTap.getRunningSonicFeatures()
            featureStore.saveSonicFeatures(tr.id, feat)
        }
        if (frame.bpm > 0) {
            svc.updateMediaSubtitle(tr, frame.bpm)
        }
    }

    // ── Small UI Builders ─────────────────────────────────────────────────
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun spaceX(dpVal: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1) }
    private fun divider() = View(this).apply {
        setBackgroundColor(cBorder)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun pillTabButton(label: String, active: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (active) (if (isLight) Color.WHITE else Color.parseColor("#0D0E10")) else cText)
        background = MobileUiKit.pillDrawable(
            this@MainActivity,
            if (active) cText else cInset,
            if (active) Color.TRANSPARENT else cBorder,
            999
        )
        setPadding(dp(14), dp(7), dp(14), dp(7))
        MobileUiKit.attachPressScale(this, 0.94f)
        setOnClickListener { onClick() }
    }

    private fun accentPill(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = MobileUiKit.pillDrawable(this@MainActivity, cAccent, Color.TRANSPARENT, 999)
        setPadding(dp(15), dp(7), dp(15), dp(7))
        MobileUiKit.attachPressScale(this, 0.94f)
        setOnClickListener { onClick() }
    }

    private fun emptyHint(msg: String) = TextView(this).apply {
        text = msg
        setTextColor(cSub)
        textSize = 13.5f
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(36), dp(24), dp(24))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
