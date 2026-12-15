package com.resonance.player

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen mobile Now-Playing experience inspired by YouTube Music & Studio Hardware:
 * - Dynamic album-art ambient gradient backdrop with animated color morphing
 * - Segmented "Cover | Visualizer" top pill with 6-style beat-reactive VisualizerView
 * - Interactive slide-up & tap-to-open 3-tab sheet: UP NEXT | LYRICS | RELATED
 * - Persistent Top Mini-Player (cover, title, play/pause, live compact visualizer, interactive slider)
 *   that slides up and stays docked above the 3-tab sheet!
 */
class NowPlayingController(
    private val ctx: Context,
    private val scope: LifecycleCoroutineScope,
    private val store: LocalStore,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun getQueue(): MutableList<Track>
        fun getQueueIndex(): Int
        fun getCurrentTrack(): Track?
        fun getStreamInfo(): String
        fun isShuffleOn(): Boolean
        fun getRepeatMode(): Int
        fun getDspSettings(): AudioDspSettings
        fun getLyrics(): LyricsResult?
        fun getSimilarTracks(): List<Track>
        fun isLoadingSimilar(): Boolean
        fun onTogglePlayPause()
        fun onPlayNext()
        fun onPlayPrev()
        fun onToggleShuffle()
        fun onCycleRepeat()
        fun onToggleFavorite(track: Track)
        fun onSeekTo(posMs: Long)
        fun onOpenAudioStudio()
        fun onOpenTrackMenu(track: Track, onRemove: (() -> Unit)?)
        fun onOpenPlaylistPicker(track: Track)
        fun onOpenManualLyrics()
        fun onPlayTrackFromQueue(index: Int)
        fun onReorderQueue(from: Int, to: Int)
        fun onRemoveFromQueue(index: Int)
        fun onClearQueue()
        fun onPlaySimilarTrack(track: Track)
        fun onPlaySimilarRadio()
        fun onDismissed()
    }

    // Palette
    private var isLight = false
    private var cAccent = Color.parseColor("#FF4F17")
    private var cText = Color.parseColor("#F5F6F8")
    private var cSub = Color.parseColor("#B4B8C2")
    private var cAmbient = Color.parseColor("#282522")
    private var cSheetBg = Color.parseColor("#1D1B19")

    // Root container
    lateinit var root: FrameLayout
        private set

    // Full player views
    private lateinit var playerSurface: LinearLayout
    private lateinit var coverModeBtn: TextView
    private lateinit var vizModeBtn: TextView
    private lateinit var heroArtworkWrap: FrameLayout
    private lateinit var heroCover: ImageView
    private lateinit var heroVizWrap: LinearLayout
    private lateinit var heroVisualizer: VisualizerView
    private val heroStyleBtns = mutableListOf<Pair<String, TextView>>()
    private lateinit var heroBeatBadge: TextView

    private lateinit var mainTitle: TextView
    private lateinit var mainArtist: TextView
    private lateinit var pillLikeIcon: ImageView
    private lateinit var pillLikeText: TextView
    private lateinit var pillStudioText: TextView
    private lateinit var pillVizText: TextView

    private lateinit var mainSeek: SeekBar
    private lateinit var mainCurTime: TextView
    private lateinit var mainTotTime: TextView
    private lateinit var mainPlayCircle: FrameLayout
    private lateinit var mainPlayIcon: ImageView
    private lateinit var mainShufIcon: ImageView
    private lateinit var mainRepIcon: ImageView

    // Collapsed bottom 3-tab dock
    private lateinit var collapsedSheetDock: LinearLayout

    // Expanded Sheet Overlay (Persistent Top Mini-Player + Visualizer + Slider + 3-Tab ViewPager2)
    private lateinit var expandedLayer: LinearLayout
    private lateinit var topMiniWrap: LinearLayout
    private lateinit var topMiniCover: ImageView
    private lateinit var topMiniTitle: TextView
    private lateinit var topMiniArtist: TextView
    private lateinit var topMiniPlayIcon: ImageView
    private lateinit var topMiniVisualizer: VisualizerView
    private lateinit var topMiniSeek: SeekBar
    private lateinit var topMiniCurTime: TextView
    private lateinit var topMiniTotTime: TextView

    private lateinit var sheetPanel: LinearLayout
    private val sheetTabLabels = mutableListOf<TextView>()
    private lateinit var sheetTabIndicator: View
    private lateinit var sheetPager: ViewPager2

    // Sheet tab views
    private var queueHeaderText: TextView? = null
    private var queueRecycler: RecyclerView? = null
    private var queueEmptyHint: TextView? = null
    private var queueAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder>? = null
    private var queueTouchHelper: ItemTouchHelper? = null

    private var lyricsScroll: ScrollView? = null
    private var lyricsListCol: LinearLayout? = null
    private var lyricsSourcePill: TextView? = null
    private var activeLyricIdx = -1

    private var relatedHeaderText: TextView? = null
    private var relatedRecycler: RecyclerView? = null
    private var relatedEmptyHint: TextView? = null
    private var relatedItems = mutableListOf<Track>()
    private var relatedAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder>? = null

    // State
    var isOpen = false
        private set
    var isSheetExpanded = false
        private set
    private var showVisualizerInHero = false
    private var currentSheetTab = 0 // 0=Up Next, 1=Lyrics, 2=Related
    private var isSeekingMain = false
    private var isSeekingMini = false
    private var dragStartY = 0f

    fun build(): FrameLayout {
        isLight = store.isLightTheme
        cAccent = Color.parseColor(if (isLight) "#E04312" else "#FF4F17")
        cText = if (isLight) Color.parseColor("#161719") else Color.parseColor("#F5F6F8")
        cSub = if (isLight) Color.parseColor("#545760") else Color.parseColor("#B4B8C2")
        cAmbient = if (isLight) Color.parseColor("#ECE8DF") else Color.parseColor("#282522")
        cSheetBg = if (isLight) Color.parseColor("#F7F5EF") else Color.parseColor("#1A1917")

        root = FrameLayout(ctx).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        applyAmbientBackground(cAmbient, animate = false)

        // ── 1. FULL PLAYER LAYER ──────────────────────────────────────────
        playerSurface = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar: ⌄ | [Cover | Visualizer] | Studio | ⋮
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
        }
        val downBtn = MobileUiKit.iconView(ctx, MobileUiKit.Icon.CHEVRON_DOWN, 24, cText, 8).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener { dismiss() }
        }
        topBar.addView(downBtn)

        val segWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = MobileUiKit.pillDrawable(ctx, pillBgColor(), Color.TRANSPARENT, 999)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        coverModeBtn = TextView(ctx).apply {
            text = "Song"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            setOnClickListener { setHeroMode(false) }
        }
        vizModeBtn = TextView(ctx).apply {
            text = "Visualizer"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { setHeroMode(true) }
        }
        segWrap.addView(coverModeBtn)
        segWrap.addView(vizModeBtn)

        val centerHolder = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(segWrap, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        topBar.addView(centerHolder)

        val moreBtn = MobileUiKit.iconView(ctx, MobileUiKit.Icon.MORE_VERT, 22, cText, 8).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener {
                callbacks.getCurrentTrack()?.let { callbacks.onOpenTrackMenu(it, null) }
            }
        }
        topBar.addView(moreBtn)
        playerSurface.addView(topBar)

        // Hero Center (Artwork OR Full 6-Style Visualizer)
        val heroSlot = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                leftMargin = dp(24)
                rightMargin = dp(24)
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }

        // Artwork Card
        heroArtworkWrap = FrameLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        val screenW = ctx.resources.displayMetrics.widthPixels
        val artSide = min(screenW - dp(56), dp(330))
        heroCover = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(MobileUiKit.withAlpha(cText, 18))
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(artSide, artSide, Gravity.CENTER)
            MobileUiKit.applyRoundedOutline(this, 16)
            setOnClickListener { setHeroMode(true) }
        }
        heroArtworkWrap.addView(heroCover)
        heroSlot.addView(heroArtworkWrap)

        // Full 6-Style Visualizer Card (toggled by top "Visualizer" pill)
        heroVizWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = MobileUiKit.cardDrawable(ctx, MobileUiKit.withAlpha(Color.BLACK, if (isLight) 16 else 95), MobileUiKit.withAlpha(cText, 24), 16)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(300),
                Gravity.CENTER
            )
        }
        val vizTopRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        vizTopRow.addView(TextView(ctx).apply {
            text = "LIVE SIGNAL ANALYZER"
            setTextColor(cSub)
            textSize = 10f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        heroBeatBadge = TextView(ctx).apply {
            text = "● BEAT"
            setTextColor(cSub)
            textSize = 10f
            typeface = Typeface.MONOSPACE
        }
        vizTopRow.addView(heroBeatBadge)
        heroVizWrap.addView(vizTopRow)

        val styleScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val styleRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val styleDefs = listOf(
            "spectrum" to "SPECTRUM",
            "pulse" to "PULSE",
            "scope" to "SCOPE",
            "mirror" to "MIRROR",
            "ribbon" to "RIBBON",
            "vu" to "VU METER"
        )
        heroStyleBtns.clear()
        for ((k, lbl) in styleDefs) {
            val b = TextView(ctx).apply {
                text = lbl
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    selectVizStyle(k)
                }
            }
            heroStyleBtns.add(k to b)
            styleRow.addView(b)
        }
        styleScroll.addView(styleRow)
        heroVizWrap.addView(styleScroll)

        heroVisualizer = VisualizerView(ctx).apply {
            style = store.vizStyle
            isLight = this@NowPlayingController.isLight
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(10)
            }
        }
        heroVizWrap.addView(heroVisualizer)
        heroSlot.addView(heroVizWrap)
        playerSurface.addView(heroSlot)

        // Track Title + Artist
        val metaCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(8))
        }
        mainTitle = TextView(ctx).apply {
            text = "No Track Loaded"
            setTextColor(cText)
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        mainArtist = TextView(ctx).apply {
            text = "Pick a song to play"
            setTextColor(cSub)
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        metaCol.addView(mainTitle)
        metaCol.addView(mainArtist)
        playerSurface.addView(metaCol)

        // Action Pills Row (Like | Audio Studio | Visualizer Style | Save) — matching YT Music screenshot!
        val pillsScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(24), dp(4), dp(24), dp(10))
        }
        val pillsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

        // Like Pill
        val likePill = makeActionPill(MobileUiKit.Icon.HEART_OUTLINE, "Like") {
            callbacks.getCurrentTrack()?.let { tr ->
                callbacks.onToggleFavorite(tr)
                pillLikeIcon.animate().scaleX(1.32f).scaleY(1.32f).setDuration(100L).withEndAction {
                    pillLikeIcon.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }.start()
            }
        }
        pillLikeIcon = likePill.getChildAt(0) as ImageView
        pillLikeText = likePill.getChildAt(1) as TextView
        pillsRow.addView(likePill)

        // Audio Studio Pill
        val studioPill = makeActionPill(MobileUiKit.Icon.STUDIO_SLIDERS, "Audio Studio") {
            callbacks.onOpenAudioStudio()
        }
        pillStudioText = studioPill.getChildAt(1) as TextView
        pillsRow.addView(studioPill)

        // Visualizer Style Pill
        val vizPill = makeActionPill(MobileUiKit.Icon.VISUALIZER, store.vizStyle.uppercase()) {
            if (!showVisualizerInHero) {
                setHeroMode(true)
            } else {
                cycleVizStyle()
            }
        }
        pillVizText = vizPill.getChildAt(1) as TextView
        pillsRow.addView(vizPill)

        // Save to Playlist Pill
        val savePill = makeActionPill(MobileUiKit.Icon.ADD_PLAYLIST, "Save") {
            callbacks.getCurrentTrack()?.let { callbacks.onOpenPlaylistPicker(it) }
        }
        pillsRow.addView(savePill)

        pillsScroll.addView(pillsRow)
        playerSurface.addView(pillsScroll)

        // Scrubber / Slider Bar
        val scrubWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(2), dp(18), dp(4))
        }
        mainSeek = SeekBar(ctx).apply {
            max = 100
            MobileUiKit.styleSeekBar(this, cText, MobileUiKit.withAlpha(cText, 55))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) mainCurTime.text = fmtTime(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeekingMain = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeekingMain = false
                    callbacks.onSeekTo((sb?.progress ?: 0) * 1000L)
                }
            })
        }
        val timeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        mainCurTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mainTotTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
        }
        timeRow.addView(mainCurTime)
        timeRow.addView(mainTotTime)
        scrubWrap.addView(mainSeek)
        scrubWrap.addView(timeRow)
        playerSurface.addView(scrubWrap)

        // Transport Controls Row (Shuffle | Prev | Big Circular Play/Pause | Next | Repeat)
        val ctrlRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(14))
        }
        mainShufIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.SHUFFLE, 23, cSub, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener { callbacks.onToggleShuffle() }
        }
        val prevIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.PREV, 28, cText, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachPressScale(this, 0.90f)
            setOnClickListener { callbacks.onPlayPrev() }
        }
        mainPlayCircle = FrameLayout(ctx).apply {
            val circleColor = if (isLight) Color.parseColor("#161719") else Color.WHITE
            background = MobileUiKit.pillDrawable(ctx, circleColor, Color.TRANSPARENT, 999)
            elevation = dp(6).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(66), dp(66)).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
            }
            MobileUiKit.attachPressScale(this, 0.92f)
            setOnClickListener { callbacks.onTogglePlayPause() }
        }
        mainPlayIcon = MobileUiKit.iconView(
            ctx,
            MobileUiKit.Icon.PLAY,
            30,
            if (isLight) Color.WHITE else Color.parseColor("#121315"),
            0
        ).apply {
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
        }
        mainPlayCircle.addView(mainPlayIcon)

        val nextIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.NEXT, 28, cText, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachPressScale(this, 0.90f)
            setOnClickListener { callbacks.onPlayNext() }
        }
        mainRepIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.REPEAT, 23, cSub, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener { callbacks.onCycleRepeat() }
        }
        ctrlRow.addView(mainShufIcon)
        ctrlRow.addView(spaceWeight())
        ctrlRow.addView(prevIcon)
        ctrlRow.addView(mainPlayCircle)
        ctrlRow.addView(nextIcon)
        ctrlRow.addView(spaceWeight())
        ctrlRow.addView(mainRepIcon)
        playerSurface.addView(ctrlRow)

        // Collapsed Bottom 3-Tab Dock (UP NEXT | LYRICS | RELATED) — tap OR slide up!
        collapsedSheetDock = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = MobileUiKit.topRoundedDrawable(ctx, MobileUiKit.withAlpha(cSheetBg, 210), 20)
            setPadding(dp(12), dp(8), dp(12), dp(16))
        }
        val handlePill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(MobileUiKit.withAlpha(cText, 70))
                cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        }
        collapsedSheetDock.addView(handlePill)

        val bottomTabsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tabTitles = listOf("UP NEXT", "LYRICS", "RELATED")
        tabTitles.forEachIndexed { idx, label ->
            val tv = TextView(ctx).apply {
                text = label
                setTextColor(MobileUiKit.withAlpha(cText, 220))
                textSize = 12f
                letterSpacing = 0.08f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { expandSheet(idx) }
            }
            attachSwipeUpToExpand(tv, idx)
            bottomTabsRow.addView(tv)
        }
        attachSwipeUpToExpand(collapsedSheetDock, 0)
        collapsedSheetDock.addView(bottomTabsRow)
        playerSurface.addView(collapsedSheetDock)

        root.addView(playerSurface)

        // ── 2. EXPANDED SHEET LAYER (Persistent Top Mini-Player + Visualizer + Slider + 3-Tab ViewPager2) ─
        buildExpandedSheetLayer()
        root.addView(expandedLayer)

        setHeroMode(false)
        refreshStyleButtons()
        return root
    }

    private fun buildExpandedSheetLayer() {
        expandedLayer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Persistent Top Mini-Player (Cover + Title/Artist + Play/Pause + Live Visualizer + Interactive Slider!)
        topMiniWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topMiniCover = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(MobileUiKit.withAlpha(cText, 24))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            MobileUiKit.applyRoundedOutline(this, 8)
            setOnClickListener { collapseSheet() }
        }
        val miniMeta = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
            setOnClickListener { collapseSheet() }
        }
        topMiniTitle = TextView(ctx).apply {
            text = "No Track Loaded"
            setTextColor(cText)
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topMiniArtist = TextView(ctx).apply {
            text = "Tap to return to player"
            setTextColor(cSub)
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniMeta.addView(topMiniTitle)
        miniMeta.addView(topMiniArtist)

        topMiniPlayIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.PLAY, 24, cText, 8).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener { callbacks.onTogglePlayPause() }
        }
        val miniNext = MobileUiKit.iconView(ctx, MobileUiKit.Icon.NEXT, 22, cText, 8).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener { callbacks.onPlayNext() }
        }
        topRow.addView(topMiniCover)
        topRow.addView(miniMeta)
        topRow.addView(topMiniPlayIcon)
        topRow.addView(miniNext)
        topMiniWrap.addView(topRow)

        // Compact Persistent Live Beat Visualizer Strip right inside Top Mini-Player!
        topMiniVisualizer = VisualizerView(ctx).apply {
            style = store.vizStyle
            isLight = this@NowPlayingController.isLight
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                cycleVizStyle()
            }
        }
        topMiniWrap.addView(topMiniVisualizer)

        // Compact Persistent Interactive Slider Bar + timestamps right under Visualizer!
        val miniScrubRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        }
        topMiniCurTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
        }
        topMiniSeek = SeekBar(ctx).apply {
            max = 100
            MobileUiKit.styleSeekBar(this, cAccent, MobileUiKit.withAlpha(cText, 55))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) topMiniCurTime.text = fmtTime(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeekingMini = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeekingMini = false
                    callbacks.onSeekTo((sb?.progress ?: 0) * 1000L)
                }
            })
        }
        topMiniTotTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
        }
        miniScrubRow.addView(topMiniCurTime)
        miniScrubRow.addView(topMiniSeek)
        miniScrubRow.addView(topMiniTotTime)
        topMiniWrap.addView(miniScrubRow)

        expandedLayer.addView(topMiniWrap)

        // Rounded Sheet Panel holding the 3-Tab Strip + ViewPager2
        sheetPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = MobileUiKit.topRoundedDrawable(ctx, cSheetBg, 24)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // Drag-down handle + 3-Tab Bar
        val sheetHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val dragPill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(MobileUiKit.withAlpha(cText, 65))
                cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        }
        sheetHeader.addView(dragPill)

        val tabStrip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sheetTabLabels.clear()
        listOf("UP NEXT", "LYRICS", "RELATED").forEachIndexed { idx, label ->
            val tv = TextView(ctx).apply {
                text = label
                textSize = 12f
                letterSpacing = 0.08f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    sheetPager.setCurrentItem(idx, true)
                }
            }
            sheetTabLabels.add(tv)
            tabStrip.addView(tv)
        }
        sheetHeader.addView(tabStrip)

        // Animated Underline Indicator Bar
        val indicatorTrack = FrameLayout(ctx).apply {
            setBackgroundColor(MobileUiKit.withAlpha(cText, 24))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
        }
        val tabW = ctx.resources.displayMetrics.widthPixels / 3
        sheetTabIndicator = View(ctx).apply {
            setBackgroundColor(cText)
            layoutParams = FrameLayout.LayoutParams(tabW, dp(2))
        }
        indicatorTrack.addView(sheetTabIndicator)
        sheetHeader.addView(indicatorTrack)

        // Drag down anywhere on sheetHeader to collapse smoothly
        attachSwipeDownToCollapse(sheetHeader)
        attachSwipeDownToCollapse(topMiniWrap)
        sheetPanel.addView(sheetHeader)

        // ViewPager2 for seamless swipe + tap between UP NEXT | LYRICS | RELATED
        sheetPager = ViewPager2(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            offscreenPageLimit = 2
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount(): Int = 3
                override fun getItemViewType(position: Int): Int = position
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val page = when (viewType) {
                        0 -> buildUpNextPage()
                        1 -> buildLyricsPage()
                        else -> buildRelatedPage()
                    }
                    page.layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    return object : RecyclerView.ViewHolder(page) {}
                }
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                    val w = indicatorTrack.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
                    val singleW = w / 3f
                    if (sheetTabIndicator.layoutParams.width != singleW.toInt()) {
                        sheetTabIndicator.layoutParams = FrameLayout.LayoutParams(singleW.toInt(), dp(2))
                    }
                    sheetTabIndicator.translationX = (position + positionOffset) * singleW
                }
                override fun onPageSelected(position: Int) {
                    currentSheetTab = position
                    syncSheetTabColors()
                    if (position == 0) refreshQueueList()
                    else if (position == 1) refreshLyricsView()
                    else if (position == 2) refreshRelatedView()
                }
            })
        }
        sheetPanel.addView(sheetPager)
        expandedLayer.addView(sheetPanel)
        syncSheetTabColors()
    }

    // ── Sheet Page 0: UP NEXT Queue (Drag ≡ to Reorder) ───────────────────
    private fun buildUpNextPage(): View {
        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        queueHeaderText = TextView(ctx).apply {
            text = "Playing from Queue"
            setTextColor(cSub)
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val shufChip = TextView(ctx).apply {
            text = "Shuffle"
            setTextColor(cText)
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            background = MobileUiKit.pillDrawable(ctx, pillBgColor(), Color.TRANSPARENT, 999)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { callbacks.onToggleShuffle() }
        }
        val clearChip = TextView(ctx).apply {
            text = "Clear"
            setTextColor(cSub)
            textSize = 11.5f
            background = MobileUiKit.pillDrawable(ctx, pillBgColor(), Color.TRANSPARENT, 999)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
            setOnClickListener { callbacks.onClearQueue(); refreshQueueList() }
        }
        hdr.addView(queueHeaderText)
        hdr.addView(shufChip)
        hdr.addView(clearChip)
        wrap.addView(hdr)

        queueEmptyHint = TextView(ctx).apply {
            text = "Queue is empty. Search or tap Play Next on any track."
            setTextColor(cSub)
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
            visibility = View.GONE
        }
        wrap.addView(queueEmptyHint)

        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(24))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount(): Int = callbacks.getQueue().size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(9), dp(10), dp(9))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(row) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val q = callbacks.getQueue()
                if (position !in q.indices) return
                val tr = q[position]
                val isCur = position == callbacks.getQueueIndex() || callbacks.getCurrentTrack()?.id == tr.id
                val row = holder.itemView as LinearLayout
                row.removeAllViews()
                row.background = if (isCur) {
                    MobileUiKit.cardDrawable(ctx, MobileUiKit.withAlpha(cText, 24), Color.TRANSPARENT, 0)
                } else {
                    MobileUiKit.cardDrawable(ctx, Color.TRANSPARENT, Color.TRANSPARENT, 0)
                }

                val grip = MobileUiKit.iconView(ctx, MobileUiKit.Icon.DRAG_HANDLE, 20, cSub, 8).apply {
                    setOnTouchListener { _, ev ->
                        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                            queueTouchHelper?.startDrag(holder)
                        }
                        true
                    }
                }
                row.addView(grip)

                val thumb = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(MobileUiKit.withAlpha(cText, 18))
                    layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(2) }
                    MobileUiKit.applyRoundedOutline(this, 7)
                }
                ImageLoader.load(scope, tr.thumbnail, thumb)
                row.addView(thumb)

                val meta = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(12)
                        marginEnd = dp(6)
                    }
                }
                meta.addView(TextView(ctx).apply {
                    text = tr.title
                    setTextColor(if (isCur) cAccent else cText)
                    textSize = 14f
                    setTypeface(null, if (isCur) Typeface.BOLD else Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                meta.addView(TextView(ctx).apply {
                    text = if (tr.duration.isNotBlank()) "${tr.uploader} · ${tr.duration}" else tr.uploader
                    setTextColor(cSub)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(meta)

                val more = MobileUiKit.iconView(ctx, MobileUiKit.Icon.MORE_VERT, 18, cSub, 8).apply {
                    background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
                    setOnClickListener {
                        val pos = holder.bindingAdapterPosition
                        callbacks.onOpenTrackMenu(tr) {
                            if (pos in callbacks.getQueue().indices) {
                                callbacks.onRemoveFromQueue(pos)
                                refreshQueueList()
                            }
                        }
                    }
                }
                row.addView(more)

                row.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos in callbacks.getQueue().indices) callbacks.onPlayTrackFromQueue(pos)
                }
            }
        }
        queueTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from < 0 || to < 0 || from == to) return false
                callbacks.onReorderQueue(from, to)
                adapter.notifyItemMoved(from, to)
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
                refreshQueueList()
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
            override fun isLongPressDragEnabled(): Boolean = true
        })
        queueTouchHelper?.attachToRecyclerView(rv)
        rv.adapter = adapter
        queueAdapter = adapter
        queueRecycler = rv
        wrap.addView(rv)
        refreshQueueList()
        return wrap
    }

    // ── Sheet Page 1: LYRICS (Matching Reference Screenshot #5!) ──────────
    private fun buildLyricsPage(): View {
        val frame = FrameLayout(ctx)
        val scroll = ScrollView(ctx).apply {
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(96))
        }
        scroll.addView(col)
        lyricsScroll = scroll
        lyricsListCol = col
        frame.addView(scroll)

        // Floating Bottom Pills (Search Lyrics + Source Badge — inspired by Screenshot #5)
        val floatBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        val searchPill = makeActionPill(MobileUiKit.Icon.LYRICS_SEARCH, "Search Lyrics", elevated = true) {
            callbacks.onOpenManualLyrics()
        }
        lyricsSourcePill = TextView(ctx).apply {
            text = "LYRICS"
            setTextColor(cSub)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            background = MobileUiKit.pillDrawable(ctx, MobileUiKit.withAlpha(cSheetBg, 235), MobileUiKit.withAlpha(cText, 36), 999)
            setPadding(dp(14), dp(9), dp(14), dp(9))
        }
        floatBar.addView(searchPill)
        floatBar.addView(lyricsSourcePill)
        frame.addView(floatBar)

        refreshLyricsView()
        return frame
    }

    // ── Sheet Page 2: RELATED / Similar Songs ─────────────────────────────
    private fun buildRelatedPage(): View {
        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        relatedHeaderText = TextView(ctx).apply {
            text = "Similar songs"
            setTextColor(cText)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val radioBtn = TextView(ctx).apply {
            text = "Play mix"
            setTextColor(cText)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            background = MobileUiKit.pillDrawable(ctx, pillBgColor(), MobileUiKit.withAlpha(cText, 36), 999)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { callbacks.onPlaySimilarRadio() }
        }
        hdr.addView(relatedHeaderText)
        hdr.addView(radioBtn)
        wrap.addView(hdr)

        relatedEmptyHint = TextView(ctx).apply {
            text = "Loading similar songs..."
            setTextColor(cSub)
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }
        wrap.addView(relatedEmptyHint)

        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(24))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount(): Int = relatedItems.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(9), dp(10), dp(9))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val tr = relatedItems[position]
                val row = holder.itemView as LinearLayout
                row.removeAllViews()
                row.background = MobileUiKit.cardDrawable(ctx, Color.TRANSPARENT, Color.TRANSPARENT, 0)

                val thumb = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(MobileUiKit.withAlpha(cText, 18))
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                    MobileUiKit.applyRoundedOutline(this, 8)
                }
                ImageLoader.load(scope, tr.thumbnail, thumb)
                row.addView(thumb)

                val meta = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(12)
                        marginEnd = dp(6)
                    }
                }
                meta.addView(TextView(ctx).apply {
                    text = tr.title
                    setTextColor(cText)
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                meta.addView(TextView(ctx).apply {
                    text = if (tr.duration.isNotBlank()) "${tr.uploader} · ${tr.duration}" else tr.uploader
                    setTextColor(cSub)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(meta)

                val more = MobileUiKit.iconView(ctx, MobileUiKit.Icon.MORE_VERT, 18, cSub, 8).apply {
                    background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
                    setOnClickListener { callbacks.onOpenTrackMenu(tr, null) }
                }
                row.addView(more)

                row.setOnClickListener { callbacks.onPlaySimilarTrack(tr) }
            }
        }
        rv.adapter = adapter
        relatedAdapter = adapter
        relatedRecycler = rv
        wrap.addView(rv)
        refreshRelatedView()
        return wrap
    }

    // ── Public Lifecycle & State Sync ─────────────────────────────────────
    fun open(initialSheetTab: Int? = null) {
        if (!isOpen) {
            isOpen = true
            root.visibility = View.VISIBLE
            root.alpha = 0f
            root.translationY = ctx.resources.displayMetrics.heightPixels * 0.14f
            root.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator(2.2f))
                .start()
        }
        syncMeta()
        refreshQueueList()
        refreshLyricsView()
        refreshRelatedView()
        if (initialSheetTab != null) {
            expandSheet(initialSheetTab)
        }
    }

    fun dismiss() {
        if (!isOpen) return
        if (isSheetExpanded) {
            collapseSheet()
            return
        }
        isOpen = false
        root.animate()
            .alpha(0f)
            .translationY(ctx.resources.displayMetrics.heightPixels * 0.16f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f))
            .withEndAction {
                root.visibility = View.GONE
                root.translationY = 0f
                callbacks.onDismissed()
            }
            .start()
    }

    fun handleBackPressed(): Boolean {
        if (!isOpen) return false
        if (isSheetExpanded) {
            collapseSheet()
            return true
        }
        dismiss()
        return true
    }

    fun expandSheet(tabIndex: Int) {
        currentSheetTab = tabIndex.coerceIn(0, 2)
        if (!isSheetExpanded) {
            isSheetExpanded = true
            expandedLayer.visibility = View.VISIBLE
            expandedLayer.alpha = 0f
            sheetPanel.translationY = ctx.resources.displayMetrics.heightPixels * 0.35f
            topMiniWrap.translationY = -dp(24).toFloat()

            playerSurface.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(220L).start()
            expandedLayer.animate().alpha(1f).setDuration(220L).start()
            topMiniWrap.animate().translationY(0f).setDuration(260L).setInterpolator(DecelerateInterpolator(2f)).start()
            sheetPanel.animate().translationY(0f).setDuration(280L).setInterpolator(DecelerateInterpolator(2.3f)).start()
        }
        sheetPager.setCurrentItem(currentSheetTab, false)
        syncSheetTabColors()
        refreshQueueList()
        refreshLyricsView()
        refreshRelatedView()
    }

    fun collapseSheet() {
        if (!isSheetExpanded) return
        isSheetExpanded = false
        playerSurface.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240L).start()
        topMiniWrap.animate().translationY(-dp(20).toFloat()).setDuration(200L).start()
        sheetPanel.animate()
            .translationY(ctx.resources.displayMetrics.heightPixels * 0.32f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
        expandedLayer.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction {
                expandedLayer.visibility = View.GONE
                sheetPanel.translationY = 0f
                topMiniWrap.translationY = 0f
            }
            .start()
    }

    fun syncMeta() {
        val tr = callbacks.getCurrentTrack()
        val title = tr?.title ?: "No Track Loaded"
        val artist = tr?.uploader ?: "Select a song"
        val liked = tr != null && store.isFavorite(tr.id)

        mainTitle.text = title
        mainArtist.text = if (callbacks.getStreamInfo().isNotBlank() && callbacks.getStreamInfo() != "READY") {
            "$artist · ${callbacks.getStreamInfo()}"
        } else artist

        topMiniTitle.text = title
        topMiniArtist.text = artist

        pillLikeIcon.setImageDrawable(
            MobileUiKit.VectorIconDrawable(
                if (liked) MobileUiKit.Icon.HEART_FILLED else MobileUiKit.Icon.HEART_OUTLINE,
                if (liked) cAccent else cText,
                dp(18)
            )
        )
        pillLikeText.text = if (liked) "Liked" else "Like"

        val dsp = callbacks.getDspSettings()
        pillStudioText.text = when {
            dsp.vibe == "slowed" -> "Slowed"
            dsp.vibe == "nightcore" -> "Nightcore"
            abs(dsp.speed - 1f) > 0.02f || abs(dsp.pitchSemitones) > 0.2f || dsp.reverbMix > 0 ->
                "${String.format("%.2fx", dsp.speed)} FX"
            else -> "Studio"
        }
        pillVizText.text = store.vizStyle.replaceFirstChar { it.uppercase() }

        // Shuffle & Repeat icons
        val shufOn = callbacks.isShuffleOn()
        mainShufIcon.setImageDrawable(
            MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.SHUFFLE, if (shufOn) cAccent else cSub, dp(23))
        )
        val rep = callbacks.getRepeatMode()
        mainRepIcon.setImageDrawable(
            MobileUiKit.VectorIconDrawable(
                if (rep == 2) MobileUiKit.Icon.REPEAT_ONE else MobileUiKit.Icon.REPEAT,
                if (rep > 0) cAccent else cSub,
                dp(23)
            )
        )

        // Load artwork & morph ambient background color
        ImageLoader.load(scope, tr?.thumbnail, heroCover) { ambient ->
            val target = if (isLight) MobileUiKit.blendColors(Color.parseColor("#F3F1EB"), ambient, 0.16f) else ambient
            applyAmbientBackground(target, animate = true)
        }
        ImageLoader.load(scope, tr?.thumbnail, topMiniCover)
    }

    fun onTick(frame: VizFrame, playing: Boolean, posMs: Long, durMs: Long) {
        if (!isOpen) return

        val playIconType = if (playing) MobileUiKit.Icon.PAUSE else MobileUiKit.Icon.PLAY
        mainPlayIcon.setImageDrawable(
            MobileUiKit.VectorIconDrawable(playIconType, if (isLight) Color.WHITE else Color.parseColor("#121315"), dp(30))
        )
        topMiniPlayIcon.setImageDrawable(
            MobileUiKit.VectorIconDrawable(playIconType, cText, dp(24))
        )

        if (!isSheetExpanded) {
            if (showVisualizerInHero) {
                heroVisualizer.updateFrame(frame, playing)
                heroBeatBadge.setTextColor(if (playing && frame.beat > 0.36f) cAccent else cSub)
            } else if (playing) {
                // Subtle beat-reactive breathing on the album cover
                val pulse = 1f + frame.kick * 0.022f
                heroCover.scaleX = heroCover.scaleX + (pulse - heroCover.scaleX) * 0.35f
                heroCover.scaleY = heroCover.scaleY + (pulse - heroCover.scaleY) * 0.35f
            } else {
                heroCover.scaleX = 1f
                heroCover.scaleY = 1f
            }
        } else {
            // Live persistent compact visualizer inside Top Mini-Player!
            topMiniVisualizer.updateFrame(frame, playing)
        }

        if (durMs > 0L) {
            val maxSec = (durMs / 1000L).toInt().coerceAtLeast(1)
            val curSec = (posMs / 1000L).toInt().coerceIn(0, maxSec)
            if (!isSeekingMain) {
                mainSeek.max = maxSec
                mainSeek.progress = curSec
                mainCurTime.text = fmtTime(curSec)
                mainTotTime.text = fmtTime(maxSec)
            }
            if (!isSeekingMini) {
                topMiniSeek.max = maxSec
                topMiniSeek.progress = curSec
                topMiniCurTime.text = fmtTime(curSec)
                topMiniTotTime.text = fmtTime(maxSec)
            }
        }

        if (isSheetExpanded && currentSheetTab == 1) {
            syncActiveLyric(posMs)
        }
    }

    fun refreshQueueList() {
        val q = callbacks.getQueue()
        queueHeaderText?.text = "Playing from Queue · ${q.size} ${if (q.size == 1) "song" else "songs"}"
        queueEmptyHint?.visibility = if (q.isEmpty()) View.VISIBLE else View.GONE
        queueRecycler?.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
        queueAdapter?.notifyDataSetChanged()
    }

    fun refreshLyricsView() {
        val col = lyricsListCol ?: return
        col.removeAllViews()
        activeLyricIdx = -1
        val res = callbacks.getLyrics()
        if (res == null) {
            lyricsSourcePill?.text = "SEARCHING..."
            col.addView(TextView(ctx).apply {
                text = "Looking up lyrics..."
                setTextColor(cSub)
                textSize = 16f
                setPadding(0, dp(32), 0, dp(16))
            })
            return
        }
        if (res.lines.isEmpty()) {
            lyricsSourcePill?.text = "NOT FOUND"
            col.addView(TextView(ctx).apply {
                text = "No lyrics matched automatically.\nTap Search Lyrics below to search by title or artist."
                setTextColor(cSub)
                textSize = 16f
                setLineSpacing(dp(6).toFloat(), 1f)
                setPadding(0, dp(28), 0, dp(16))
            })
            return
        }
        lyricsSourcePill?.text = res.source
        res.lines.forEachIndexed { idx, line ->
            val tv = TextView(ctx).apply {
                text = line.text
                setTextColor(if (res.synced) MobileUiKit.withAlpha(cText, 125) else MobileUiKit.withAlpha(cText, 235))
                textSize = if (res.synced) 20f else 18f
                setTypeface(null, Typeface.BOLD)
                setLineSpacing(dp(4).toFloat(), 1.05f)
                setPadding(0, dp(10), 0, dp(10))
                if (line.timeMs != null) {
                    setOnClickListener { callbacks.onSeekTo(line.timeMs) }
                }
            }
            col.addView(tv)
        }
    }

    fun refreshRelatedView() {
        val tr = callbacks.getCurrentTrack()
        relatedHeaderText?.text = if (tr != null) "Similar to ${tr.uploader}" else "Similar songs"
        val items = callbacks.getSimilarTracks()
        relatedItems.clear()
        relatedItems.addAll(items)
        relatedAdapter?.notifyDataSetChanged()
        when {
            callbacks.isLoadingSimilar() && items.isEmpty() -> {
                relatedEmptyHint?.text = "Finding similar tracks..."
                relatedEmptyHint?.visibility = View.VISIBLE
                relatedRecycler?.visibility = View.GONE
            }
            items.isEmpty() -> {
                relatedEmptyHint?.text = "Play a song to discover similar music."
                relatedEmptyHint?.visibility = View.VISIBLE
                relatedRecycler?.visibility = View.GONE
            }
            else -> {
                relatedEmptyHint?.visibility = View.GONE
                relatedRecycler?.visibility = View.VISIBLE
            }
        }
    }

    // ── Internal Helpers ──────────────────────────────────────────────────
    private fun syncActiveLyric(posMs: Long) {
        val res = callbacks.getLyrics() ?: return
        if (!res.synced || res.lines.isEmpty()) return
        var active = -1
        for (i in res.lines.indices) {
            val t = res.lines[i].timeMs ?: continue
            if (t <= posMs) active = i else break
        }
        if (active == activeLyricIdx) return
        activeLyricIdx = active
        val col = lyricsListCol ?: return
        for (i in 0 until col.childCount) {
            val tv = col.getChildAt(i) as? TextView ?: continue
            val isCur = i == active
            tv.setTextColor(if (isCur) cText else MobileUiKit.withAlpha(cText, 115))
            tv.textSize = if (isCur) 22f else 19.5f
            if (isCur) {
                val targetY = max(0, tv.top - dp(120))
                lyricsScroll?.smoothScrollTo(0, targetY)
            }
        }
    }

    private fun setHeroMode(visualizer: Boolean) {
        showVisualizerInHero = visualizer
        val activeFill = MobileUiKit.withAlpha(cText, if (isLight) 36 else 44)
        coverModeBtn.background = if (!visualizer) MobileUiKit.pillDrawable(ctx, activeFill, Color.TRANSPARENT, 999) else null
        coverModeBtn.setTextColor(if (!visualizer) cText else cSub)
        vizModeBtn.background = if (visualizer) MobileUiKit.pillDrawable(ctx, activeFill, Color.TRANSPARENT, 999) else null
        vizModeBtn.setTextColor(if (visualizer) cText else cSub)

        if (visualizer) {
            heroArtworkWrap.animate().alpha(0f).setDuration(150L).withEndAction {
                heroArtworkWrap.visibility = View.GONE
            }.start()
            heroVizWrap.visibility = View.VISIBLE
            heroVizWrap.alpha = 0f
            heroVizWrap.animate().alpha(1f).setDuration(180L).start()
        } else {
            heroVizWrap.animate().alpha(0f).setDuration(150L).withEndAction {
                heroVizWrap.visibility = View.GONE
            }.start()
            heroArtworkWrap.visibility = View.VISIBLE
            heroArtworkWrap.alpha = 0f
            heroArtworkWrap.animate().alpha(1f).setDuration(180L).start()
        }
    }

    private fun selectVizStyle(styleKey: String) {
        store.vizStyle = styleKey
        heroVisualizer.style = styleKey
        topMiniVisualizer.style = styleKey
        pillVizText.text = styleKey.replaceFirstChar { it.uppercase() }
        refreshStyleButtons()
    }

    private fun cycleVizStyle() {
        val order = listOf("spectrum", "pulse", "scope", "mirror", "ribbon", "vu")
        val next = order[(order.indexOf(store.vizStyle).coerceAtLeast(0) + 1) % order.size]
        selectVizStyle(next)
    }

    private fun refreshStyleButtons() {
        for ((k, b) in heroStyleBtns) {
            val act = store.vizStyle == k
            b.background = MobileUiKit.pillDrawable(
                ctx,
                if (act) cAccent else MobileUiKit.withAlpha(cText, 20),
                Color.TRANSPARENT,
                999
            )
            b.setTextColor(if (act) Color.WHITE else cSub)
        }
    }

    private fun syncSheetTabColors() {
        sheetTabLabels.forEachIndexed { idx, tv ->
            val act = idx == currentSheetTab
            tv.setTextColor(if (act) cText else cSub)
        }
    }

    private fun applyAmbientBackground(targetColor: Int, animate: Boolean) {
        val startColor = cAmbient
        if (!animate || startColor == targetColor) {
            cAmbient = targetColor
            paintGradient(targetColor)
            return
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            addUpdateListener { anim ->
                val blended = MobileUiKit.blendColors(startColor, targetColor, anim.animatedValue as Float)
                cAmbient = blended
                paintGradient(blended)
            }
            start()
        }
    }

    private fun paintGradient(base: Int) {
        val deep = if (isLight) Color.parseColor("#F3F1EB") else Color.parseColor("#0D0E10")
        val mid = MobileUiKit.blendColors(base, deep, 0.55f)
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(base, mid, deep)
        )
        cSheetBg = if (isLight) {
            MobileUiKit.blendColors(Color.parseColor("#FAF9F5"), base, 0.14f)
        } else {
            MobileUiKit.blendColors(Color.parseColor("#141518"), base, 0.34f)
        }
        if (::sheetPanel.isInitialized) {
            sheetPanel.background = MobileUiKit.topRoundedDrawable(ctx, cSheetBg, 24)
        }
        if (::collapsedSheetDock.isInitialized) {
            collapsedSheetDock.background = MobileUiKit.topRoundedDrawable(ctx, MobileUiKit.withAlpha(cSheetBg, 215), 20)
        }
    }

    private fun attachSwipeUpToExpand(view: View, tabIdx: Int) {
        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = ev.rawY
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val dy = ev.rawY - dragStartY
                    if (dy < -dp(32)) {
                        expandSheet(tabIdx)
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    private fun attachSwipeDownToCollapse(view: View) {
        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = ev.rawY
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val dy = ev.rawY - dragStartY
                    if (dy > dp(42)) {
                        collapseSheet()
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    private fun makeActionPill(
        icon: MobileUiKit.Icon,
        label: String,
        elevated: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val fill = if (elevated) MobileUiKit.withAlpha(cSheetBg, 235) else pillBgColor()
        val stroke = if (elevated) MobileUiKit.withAlpha(cText, 38) else Color.TRANSPARENT
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = MobileUiKit.pillDrawable(ctx, fill, stroke, 999)
            setPadding(dp(14), dp(8), dp(16), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
            addView(MobileUiKit.iconView(ctx, icon, 18, cText, 0))
            addView(TextView(ctx).apply {
                text = label
                setTextColor(cText)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(7), 0, 0, 0)
            })
            MobileUiKit.attachPressScale(this, 0.94f)
            setOnClickListener { onClick() }
        }
    }

    private fun pillBgColor(): Int = MobileUiKit.withAlpha(cText, if (isLight) 18 else 26)

    private fun spaceWeight() = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun fmtTime(sec: Int): String {
        val s = max(0, sec)
        return "${s / 60}:${String.format("%02d", s % 60)}"
    }
}
