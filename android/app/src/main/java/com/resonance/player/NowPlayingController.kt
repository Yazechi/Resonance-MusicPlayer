package com.resonance.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.PopupMenu
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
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
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen mobile Now-Playing experience inspired by Apple Music, YouTube Music & Studio Hardware:
 * - Layer 0 AmbientAuroraView drifting behind full player & 3-tab sheet
 * - Dual-deck hero artwork with ArtworkGlowView halo, crossfade/directional slide, and play/pause settle
 * - Segmented "Song | Visualizer" top pill with 6-style beat-reactive VisualizerView
 * - Axis-locked 1:1 finger-tracking gestures + bulletproof ViewPager2 tab indicator
 * - Zero-relayout Karaoke Lyrics with shimmer loading, fade masks, scroll-pause, and ±0.5s sync offset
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
        fun onOpenAtmosphere()
        fun onOpenHotCues()
        fun onOpenLinerNotes()
        fun onOpenLyricCard()
        fun onApplySonicFlow(mode: String)
        fun getActiveSonicFlow(): String
        fun onToggleHighlightsReel()
        fun isHighlightsReelActive(): Boolean
        fun isAtmosphereActive(): Boolean
        fun isRomanizationEnabled(): Boolean
        fun onToggleRomanization(): Boolean
        fun getSponsorSegments(): List<SponsorSegment>
        fun getHotCues(): List<CuePoint>
    }

    // Palette
    private var isLight = false
    private var cAccent = Color.parseColor("#FF4F17")
    private var cText = Color.parseColor("#F5F6F8")
    private var cSub = Color.parseColor("#B4B8C2")
    private var cSheetBg = Color.parseColor("#1A1917")
    private var currentPalette: AlbumPalette = ImageLoader.defaultPalette(false)

    // Root gesture-intercepting container + Layer 0 Aurora
    lateinit var root: FrameLayout
        private set
    private lateinit var auroraView: AmbientAuroraView

    // Full player views
    private lateinit var playerSurface: LinearLayout
    private lateinit var coverModeBtn: TextView
    private lateinit var vizModeBtn: TextView
    private lateinit var heroArtworkWrap: FrameLayout
    private lateinit var artGlowView: ArtworkGlowView
    private lateinit var artDeck: FrameLayout
    private lateinit var heroCoverBack: ImageView
    private lateinit var heroCoverFront: ImageView
    private lateinit var heroVizWrap: LinearLayout
    private lateinit var heroVisualizer: VisualizerView
    private val heroStyleBtns = mutableListOf<Pair<String, TextView>>()
    private lateinit var heroBeatBadge: TextView
    private lateinit var pillsScroll: HorizontalScrollView
    private lateinit var styleScroll: HorizontalScrollView

    private lateinit var mainTitle: TextView
    private lateinit var mainArtist: TextView
    private lateinit var mainBpmBadge: TextView
    private lateinit var pillLikeIcon: ImageView
    private lateinit var pillLikeText: TextView
    private lateinit var pillStudioText: TextView
    private lateinit var pillVizText: TextView
    private lateinit var pillAtmoText: TextView
    private lateinit var pillCueText: TextView

    private lateinit var mainSeek: SeekBar
    private lateinit var seekMarkerOverlay: SeekbarMarkerOverlayView
    private lateinit var mainCurTime: TextView
    private lateinit var mainTotTime: TextView
    private var lastDisplayedBpm = 0
    private lateinit var mainPlayCircle: FrameLayout
    private lateinit var mainPlayIcon: ImageView
    private lateinit var mainShufIcon: ImageView
    private lateinit var mainRepIcon: ImageView

    // Cached Play/Pause drawables (zero per-frame allocations!)
    private lateinit var mainPlayDrawable: Drawable
    private lateinit var mainPauseDrawable: Drawable
    private lateinit var topMiniPlayDrawable: Drawable
    private lateinit var topMiniPauseDrawable: Drawable
    private var lastPlayingIconState: Boolean? = null

    // Collapsed bottom 3-tab dock
    private lateinit var collapsedSheetDock: LinearLayout

    // Expanded Sheet Overlay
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
    private lateinit var sheetHeader: LinearLayout
    private val sheetTabLabels = mutableListOf<TextView>()
    private lateinit var indicatorTrack: FrameLayout
    private lateinit var sheetTabIndicator: View
    private lateinit var sheetPager: ViewPager2
    private var suppressPagerCallbacks = false

    // Sheet tab views: Queue
    private var queueHeaderText: TextView? = null
    private var queueReelChip: TextView? = null
    private var queueRecycler: RecyclerView? = null
    private var queueEmptyHint: TextView? = null
    private var queueAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder>? = null
    private var queueTouchHelper: ItemTouchHelper? = null
    private var activeQueueEqBars: EqualizerBarsView? = null
    private var isQueueDragging = false

    // Sheet tab views: Karaoke Lyrics
    private var lyricsScroll: ScrollView? = null
    private var lyricsListCol: LinearLayout? = null
    private var lyricsSourcePill: TextView? = null
    private var lyricsTopFade: View? = null
    private var lyricsBottomFade: View? = null
    private var lyricsOffsetPill: LinearLayout? = null
    private var lyricsOffsetLabel: TextView? = null
    private var lyricsRomBtn: TextView? = null
    private var activeLyricIdx = -1
    private var lyricOffsetMs = 0L
    private var lastManualLyricsScrollAt = 0L
    private var lastRenderedLyricsKey: String? = null
    private var romanizeInFlightKey: String? = null
    private var romanizeFallbackKey: String? = null
    private var romanizeFallbackLines: List<String>? = null
    private var lastKnownPosMs = 0L
    private var lastKnownTrackMatches = false

    // Sheet tab views: Related
    private var relatedHeaderText: TextView? = null
    private var relatedRecycler: RecyclerView? = null
    private var relatedEmptyHint: TextView? = null
    private var relatedItems = mutableListOf<Track>()
    private var relatedAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder>? = null

    // Artwork transition & play/pause settle state
    private var lastLoadedTrackId: String? = null
    private var pendingSwipeDirection = 0 // -1 = next, +1 = prev, 0 = crossfade
    private var artBaseScale = 1.0f
    private var artSidePx = 0

    // State
    var isOpen = false
        private set
    var isSheetExpanded = false
        private set
    private var showVisualizerInHero = false
    private var currentSheetTab = 0 // 0=Up Next, 1=Lyrics, 2=Related
    private var isSeekingMain = false
    private var isSeekingMini = false
    private var isCurrentlyPlaying = false
    private var lastCurSec = -1
    private var lastMaxSec = -1

    private enum class GestureMode { NONE, SHEET_OPEN_DRAG, SHEET_CLOSE_DRAG, PLAYER_DISMISS_DRAG, ART_SWIPE }

    /**
     * Lightweight transparent overlay rendered directly over mainSeek showing:
     * - Amber SponsorBlock segments (music_offtopic / intro / outro)
     * - Cyan Hot Cue 1..4 vertical ticks
     */
    private inner class SeekbarMarkerOverlayView(context: Context) : View(context) {
        private val sbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 245, 158, 11) // Amber #F59E0B
        }
        private val cuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#22D3EE") // Cyan
        }
        private val rect = RectF()
        var durationSec: Double = 0.0
        var segments: List<SponsorSegment> = emptyList()
        var cues: List<CuePoint> = emptyList()

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val dur = durationSec
            if (dur <= 1.0 || (segments.isEmpty() && cues.isEmpty())) return
            val padL = dp(16).toFloat()
            val padR = dp(16).toFloat()
            val trackW = (width - padL - padR).coerceAtLeast(1f)
            val cy = height * 0.5f

            val segH = dp(4).toFloat()
            for (seg in segments) {
                val f0 = (seg.startSec / dur).toFloat().coerceIn(0f, 1f)
                val f1 = (seg.endSec / dur).toFloat().coerceIn(f0, 1f)
                val x0 = padL + f0 * trackW
                val x1 = max(x0 + dp(3).toFloat(), padL + f1 * trackW)
                rect.set(x0, cy - segH * 0.5f, x1, cy + segH * 0.5f)
                canvas.drawRoundRect(rect, segH * 0.5f, segH * 0.5f, sbPaint)
            }

            val tickW = dp(3).toFloat()
            val tickH = dp(12).toFloat()
            for (cue in cues) {
                val frac = (cue.timeSec / dur).toFloat().coerceIn(0f, 1f)
                val cx = padL + frac * trackW
                rect.set(cx - tickW * 0.5f, cy - tickH * 0.5f, cx + tickW * 0.5f, cy + tickH * 0.5f)
                canvas.drawRoundRect(rect, tickW * 0.5f, tickW * 0.5f, cuePaint)
            }
        }
    }

    /**
     * Precision directional touch interceptor with strict axis locking and 1:1 finger tracking.
     */
    private inner class PlayerGestureContainer(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var mode = GestureMode.NONE
        private var velocityTracker: VelocityTracker? = null
        private var startedInExcludedView = false
        private var startedOnArtwork = false
        private var startedOnSheetHeaderOrMini = false
        private var startedInBottomDock = false
        private var dockTabAtDown = 0

        private fun isPointInside(view: View?, rawX: Float, rawY: Float): Boolean {
            if (view == null || view.visibility != View.VISIBLE || !view.isShown) return false
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val rect = Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
            return rect.contains(rawX.toInt(), rawY.toInt())
        }

        private fun canActiveTabScrollUp(): Boolean {
            return when (currentSheetTab) {
                0 -> queueRecycler?.canScrollVertically(-1) == true
                1 -> lyricsScroll?.canScrollVertically(-1) == true
                else -> relatedRecycler?.canScrollVertically(-1) == true
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mode = GestureMode.NONE
                    downX = ev.rawX
                    downY = ev.rawY
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }

                    startedInExcludedView = isQueueDragging ||
                        isPointInside(mainSeek, ev.rawX, ev.rawY) ||
                        isPointInside(topMiniSeek, ev.rawX, ev.rawY) ||
                        (!isSheetExpanded && isPointInside(pillsScroll, ev.rawX, ev.rawY)) ||
                        (!isSheetExpanded && showVisualizerInHero && isPointInside(styleScroll, ev.rawX, ev.rawY))

                    startedOnArtwork = !isSheetExpanded && !showVisualizerInHero && isPointInside(artDeck, ev.rawX, ev.rawY)
                    startedOnSheetHeaderOrMini = isSheetExpanded && (
                        isPointInside(topMiniWrap, ev.rawX, ev.rawY) ||
                            isPointInside(sheetHeader, ev.rawX, ev.rawY)
                        )
                    startedInBottomDock = !isSheetExpanded && isPointInside(collapsedSheetDock, ev.rawX, ev.rawY)
                    if (startedInBottomDock) {
                        val loc = IntArray(2)
                        collapsedSheetDock.getLocationOnScreen(loc)
                        val innerLeft = loc[0] + collapsedSheetDock.paddingLeft
                        val innerW = (collapsedSheetDock.width - collapsedSheetDock.paddingLeft - collapsedSheetDock.paddingRight)
                            .coerceAtLeast(1)
                        val relX = (ev.rawX - innerLeft).coerceIn(0f, innerW.toFloat() - 1f)
                        dockTabAtDown = ((relX / innerW) * 3f).toInt().coerceIn(0, 2)
                    }
                    return false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (startedInExcludedView || isQueueDragging) return false
                    velocityTracker?.addMovement(ev)
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    val absDx = abs(dx)
                    val absDy = abs(dy)

                    if (mode == GestureMode.NONE) {
                        if (absDy > touchSlop && absDy > absDx * 1.38f) {
                            if (isSheetExpanded) {
                                if (dy > 0f && (startedOnSheetHeaderOrMini || !canActiveTabScrollUp())) {
                                    mode = GestureMode.SHEET_CLOSE_DRAG
                                    prepareSheetCloseDrag()
                                    return true
                                }
                            } else {
                                if (dy < 0f) {
                                    mode = GestureMode.SHEET_OPEN_DRAG
                                    prepareSheetOpenDrag(if (startedInBottomDock) dockTabAtDown else currentSheetTab)
                                    return true
                                } else if (dy > 0f) {
                                    mode = GestureMode.PLAYER_DISMISS_DRAG
                                    return true
                                }
                            }
                        } else if (startedOnArtwork && absDx > touchSlop && absDx > absDy * 1.38f) {
                            mode = GestureMode.ART_SWIPE
                            return true
                        }
                    }
                    return mode != GestureMode.NONE
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    mode = GestureMode.NONE
                    return false
                }
            }
            return false
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (mode == GestureMode.NONE) return super.onTouchEvent(ev)
            velocityTracker?.addMovement(ev)
            val dx = ev.rawX - downX
            val dy = ev.rawY - downY
            val h = height.coerceAtLeast(1).toFloat()

            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    when (mode) {
                        GestureMode.SHEET_OPEN_DRAG -> {
                            val progress = (-dy / (h * 0.55f)).coerceIn(0f, 1f)
                            applySheetTransitionFraction(progress)
                        }
                        GestureMode.SHEET_CLOSE_DRAG -> {
                            val progress = (1f - (dy / (h * 0.55f))).coerceIn(0f, 1f)
                            applySheetTransitionFraction(progress)
                        }
                        GestureMode.PLAYER_DISMISS_DRAG -> {
                            val clamped = max(0f, dy)
                            root.translationY = clamped
                            root.alpha = (1f - (clamped / (h * 0.85f))).coerceIn(0.35f, 1f)
                        }
                        GestureMode.ART_SWIPE -> {
                            artDeck.translationX = dx * 0.65f
                            artDeck.alpha = (1f - (abs(dx) / (width * 0.8f))).coerceIn(0.45f, 1f)
                        }
                        GestureMode.NONE -> {}
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    val finishedMode = mode
                    mode = GestureMode.NONE

                    when (finishedMode) {
                        GestureMode.SHEET_OPEN_DRAG -> {
                            val shouldOpen = (-dy > dp(64)) || (vy < -650f)
                            if (shouldOpen) finishExpandSheet() else finishCollapseSheet()
                        }
                        GestureMode.SHEET_CLOSE_DRAG -> {
                            val shouldClose = (dy > dp(72)) || (vy > 650f)
                            if (shouldClose) finishCollapseSheet() else finishExpandSheet()
                        }
                        GestureMode.PLAYER_DISMISS_DRAG -> {
                            val shouldDismiss = (dy > dp(96)) || (vy > 750f)
                            if (shouldDismiss) {
                                dismiss()
                            } else {
                                root.animate().translationY(0f).alpha(1f)
                                    .setDuration(200L).setInterpolator(DecelerateInterpolator(2f)).start()
                            }
                        }
                        GestureMode.ART_SWIPE -> {
                            val threshold = dp(68).toFloat()
                            if (dx < -threshold || vx < -700f) {
                                artDeck.animate().translationX(-width * 0.35f).alpha(0f).setDuration(130L).withEndAction {
                                    pendingSwipeDirection = -1
                                    artDeck.translationX = 0f
                                    artDeck.alpha = 1f
                                    callbacks.onPlayNext()
                                }.start()
                            } else if (dx > threshold || vx > 700f) {
                                artDeck.animate().translationX(width * 0.35f).alpha(0f).setDuration(130L).withEndAction {
                                    pendingSwipeDirection = 1
                                    artDeck.translationX = 0f
                                    artDeck.alpha = 1f
                                    callbacks.onPlayPrev()
                                }.start()
                            } else {
                                artDeck.animate().translationX(0f).alpha(1f).setDuration(180L)
                                    .setInterpolator(DecelerateInterpolator(2f)).start()
                            }
                        }
                        GestureMode.NONE -> {}
                    }
                    return true
                }
            }
            return true
        }
    }

    fun build(): FrameLayout {
        isLight = store.isLightTheme
        cAccent = Color.parseColor(if (isLight) "#E04312" else "#FF4F17")
        cText = if (isLight) Color.parseColor("#161719") else Color.parseColor("#F5F6F8")
        cSub = if (isLight) Color.parseColor("#545760") else Color.parseColor("#B4B8C2")
        cSheetBg = if (isLight) Color.parseColor("#F7F5EF") else Color.parseColor("#1A1917")
        currentPalette = ImageLoader.defaultPalette(isLight)

        val playIconColorMain = if (isLight) Color.WHITE else Color.parseColor("#121315")
        mainPlayDrawable = MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.PLAY, playIconColorMain, dp(30))
        mainPauseDrawable = MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.PAUSE, playIconColorMain, dp(30))
        topMiniPlayDrawable = MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.PLAY, cText, dp(24))
        topMiniPauseDrawable = MobileUiKit.VectorIconDrawable(MobileUiKit.Icon.PAUSE, cText, dp(24))
        lastPlayingIconState = null

        root = PlayerGestureContainer(ctx).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setBackgroundColor(if (isLight) Color.parseColor("#F4F2EC") else Color.parseColor("#0A0B0E"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ── LAYER 0: DRIFTING AMBIENT AURORA ──────────────────────────────
        auroraView = AmbientAuroraView(ctx).apply {
            isLight = this@NowPlayingController.isLight
            setPalette(currentPalette, animate = false)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(auroraView)

        // ── 1. FULL PLAYER LAYER ──────────────────────────────────────────
        playerSurface = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar: ⌄ | [Song | Visualizer] | ⋮
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
        }
        val downBtn = MobileUiKit.iconView(ctx, MobileUiKit.Icon.CHEVRON_DOWN, 24, cText, 8).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener { dismiss() }
        }
        topBar.addView(downBtn)

        val segWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                pillBgColor(),
                radiusDp = 999,
                strokeColor = glassStrokeColor(),
                sheenAlpha = if (isLight) 34 else 22,
                withRipple = false
            )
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
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener {
                callbacks.getCurrentTrack()?.let { callbacks.onOpenTrackMenu(it, null) }
            }
        }
        topBar.addView(moreBtn)
        playerSurface.addView(topBar)

        // Hero Center (Dual-deck Artwork + Glow Halo OR Full 6-Style Visualizer)
        val heroSlot = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                leftMargin = dp(20)
                rightMargin = dp(20)
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }

        heroArtworkWrap = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        val screenW = ctx.resources.displayMetrics.widthPixels
        artSidePx = min(screenW - dp(56), dp(328))

        artGlowView = ArtworkGlowView(ctx).apply {
            setGlowColor(currentPalette.glow, animate = false)
            layoutParams = FrameLayout.LayoutParams(artSidePx + dp(72), artSidePx + dp(72), Gravity.CENTER)
        }
        heroArtworkWrap.addView(artGlowView)

        artDeck = FrameLayout(ctx).apply {
            setBackgroundColor(MobileUiKit.withAlpha(cText, 16))
            elevation = dp(12).toFloat()
            layoutParams = FrameLayout.LayoutParams(artSidePx, artSidePx, Gravity.CENTER)
            MobileUiKit.applyRoundedOutline(this, 18)
            setOnClickListener { setHeroMode(true) }
        }
        heroCoverBack = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        heroCoverFront = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        artDeck.addView(heroCoverBack)
        artDeck.addView(heroCoverFront)
        heroArtworkWrap.addView(artDeck)
        heroSlot.addView(heroArtworkWrap)

        // Full 6-Style Visualizer Card (Glass Surface)
        heroVizWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                MobileUiKit.withAlpha(if (isLight) Color.WHITE else Color.BLACK, if (isLight) 165 else 118),
                radiusDp = 18,
                strokeColor = glassStrokeColor(),
                sheenAlpha = if (isLight) 42 else 22,
                withRipple = false
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(304),
                Gravity.CENTER
            )
        }
        val vizTopRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        vizTopRow.addView(TextView(ctx).apply {
            text = "LIVE FFT SIGNAL ANALYZER"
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

        styleScroll = HorizontalScrollView(ctx).apply {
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
                MobileUiKit.attachSpringPress(this, 0.93f)
                setOnClickListener { selectVizStyle(k) }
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
        heroSlot.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            val w = r - l
            val h = b - t
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            if (w == (oldR - oldL) && h == (oldB - oldT)) return@addOnLayoutChangeListener
            val clampedSide = min(min(w - dp(8), h - dp(8)), dp(328)).coerceAtLeast(dp(140))
            val vizH = min(h, dp(304)).coerceAtLeast(dp(150))
            heroSlot.post {
                if (artSidePx != clampedSide || artDeck.layoutParams.width != clampedSide) {
                    artSidePx = clampedSide
                    artDeck.layoutParams = FrameLayout.LayoutParams(clampedSide, clampedSide, Gravity.CENTER)
                    val glowSz = clampedSide + dp(72)
                    artGlowView.layoutParams = FrameLayout.LayoutParams(glowSz, glowSz, Gravity.CENTER)
                }
                if (heroVizWrap.layoutParams.height != vizH) {
                    heroVizWrap.layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        vizH,
                        Gravity.CENTER
                    )
                }
            }
        }
        playerSurface.addView(heroSlot)

        // Track Title (Marquee) + Artist
        val metaCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(8))
        }
        mainTitle = TextView(ctx).apply {
            text = "No Track Loaded"
            setTextColor(cText)
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            MobileUiKit.enableMarquee(this)
        }
        val artistRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        mainArtist = TextView(ctx).apply {
            text = "Pick a song to play"
            setTextColor(cSub)
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mainBpmBadge = TextView(ctx).apply {
            text = ""
            setTextColor(cAccent)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            visibility = View.GONE
            background = MobileUiKit.pillDrawable(ctx, MobileUiKit.withAlpha(cAccent, 28), MobileUiKit.withAlpha(cAccent, 95), 999)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        }
        artistRow.addView(mainArtist)
        artistRow.addView(mainBpmBadge)
        metaCol.addView(mainTitle)
        metaCol.addView(artistRow)
        playerSurface.addView(metaCol)

        // Action Pills Row (Glassmorphic)
        pillsScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(24), dp(4), dp(24), dp(10))
        }
        val pillsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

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

        val studioPill = makeActionPill(MobileUiKit.Icon.STUDIO_SLIDERS, "Audio Studio") {
            callbacks.onOpenAudioStudio()
        }
        pillStudioText = studioPill.getChildAt(1) as TextView
        pillsRow.addView(studioPill)

        val vizPill = makeActionPill(MobileUiKit.Icon.VISUALIZER, store.vizStyle.uppercase()) {
            if (!showVisualizerInHero) setHeroMode(true) else cycleVizStyle()
        }
        pillVizText = vizPill.getChildAt(1) as TextView
        pillsRow.addView(vizPill)

        val atmoPill = makeActionPill(MobileUiKit.Icon.ATMOSPHERE, "Atmosphere") {
            callbacks.onOpenAtmosphere()
        }
        pillAtmoText = atmoPill.getChildAt(1) as TextView
        pillsRow.addView(atmoPill)

        val cuesPill = makeActionPill(MobileUiKit.Icon.CUE, "Cues") {
            callbacks.onOpenHotCues()
        }
        pillCueText = cuesPill.getChildAt(1) as TextView
        pillsRow.addView(cuesPill)

        val lorePill = makeActionPill(MobileUiKit.Icon.BOOK, "Lore") {
            callbacks.onOpenLinerNotes()
        }
        pillsRow.addView(lorePill)

        val savePill = makeActionPill(MobileUiKit.Icon.ADD_PLAYLIST, "Save") {
            callbacks.getCurrentTrack()?.let { callbacks.onOpenPlaylistPicker(it) }
        }
        pillsRow.addView(savePill)

        pillsScroll.addView(pillsRow)
        playerSurface.addView(pillsScroll)

        // Scrubber / Slider Bar (with Tabular Numerals)
        val scrubWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(2), dp(18), dp(4))
        }
        val seekFrame = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        mainSeek = SeekBar(ctx).apply {
            max = 100
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
            MobileUiKit.styleSeekBar(this, cText, MobileUiKit.withAlpha(cText, 55))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) mainCurTime.text = fmtTime(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeekingMain = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeekingMain = false
                    lastCurSec = -1
                    callbacks.onSeekTo((sb?.progress ?: 0) * 1000L)
                }
            })
        }
        seekMarkerOverlay = SeekbarMarkerOverlayView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24), Gravity.CENTER_VERTICAL)
        }
        seekFrame.addView(mainSeek)
        seekFrame.addView(seekMarkerOverlay)
        val timeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        mainCurTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            MobileUiKit.enableTabularNumerals(this)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mainTotTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            MobileUiKit.enableTabularNumerals(this)
        }
        timeRow.addView(mainCurTime)
        timeRow.addView(mainTotTime)
        scrubWrap.addView(seekFrame)
        scrubWrap.addView(timeRow)
        playerSurface.addView(scrubWrap)

        // Transport Controls Row
        val ctrlRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(14))
        }
        mainShufIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.SHUFFLE, 23, cSub, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener { callbacks.onToggleShuffle() }
        }
        val prevIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.PREV, 28, cText, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener {
                pendingSwipeDirection = 1
                callbacks.onPlayPrev()
            }
        }
        mainPlayCircle = FrameLayout(ctx).apply {
            val circleColor = if (isLight) Color.parseColor("#161719") else Color.WHITE
            background = MobileUiKit.pillDrawable(ctx, circleColor, Color.TRANSPARENT, 999)
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(66), dp(66)).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
            }
            MobileUiKit.attachSpringPress(this, 0.90f)
            setOnClickListener { callbacks.onTogglePlayPause() }
        }
        mainPlayIcon = ImageView(ctx).apply {
            setImageDrawable(mainPlayDrawable)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
        }
        mainPlayCircle.addView(mainPlayIcon)

        val nextIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.NEXT, 28, cText, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener {
                pendingSwipeDirection = -1
                callbacks.onPlayNext()
            }
        }
        mainRepIcon = MobileUiKit.iconView(ctx, MobileUiKit.Icon.REPEAT, 23, cSub, 10).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.90f)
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

        // Collapsed Bottom 3-Tab Dock (Glassmorphic)
        collapsedSheetDock = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(12), dp(8), dp(12), dp(16))
        }
        val handlePill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(MobileUiKit.withAlpha(cText, 75))
                cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        }
        collapsedSheetDock.addView(handlePill)

        val bottomTabsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listOf("UP NEXT", "LYRICS", "RELATED").forEachIndexed { idx, label ->
            val tv = TextView(ctx).apply {
                text = label
                setTextColor(MobileUiKit.withAlpha(cText, 225))
                textSize = 12f
                letterSpacing = 0.08f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { expandSheet(idx) }
            }
            bottomTabsRow.addView(tv)
        }
        collapsedSheetDock.addView(bottomTabsRow)
        playerSurface.addView(collapsedSheetDock)

        root.addView(playerSurface)

        // ── 2. EXPANDED SHEET LAYER ───────────────────────────────────────
        buildExpandedSheetLayer()
        root.addView(expandedLayer)

        applyPalette(currentPalette, animate = false)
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

        // Persistent Top Mini-Player
        topMiniWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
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
            MobileUiKit.enableMarquee(this)
        }
        topMiniArtist = TextView(ctx).apply {
            text = "Swipe down or tap to return"
            setTextColor(cSub)
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniMeta.addView(topMiniTitle)
        miniMeta.addView(topMiniArtist)

        topMiniPlayIcon = ImageView(ctx).apply {
            setImageDrawable(topMiniPlayDrawable)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(8)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener { callbacks.onTogglePlayPause() }
        }
        val miniNext = MobileUiKit.iconView(ctx, MobileUiKit.Icon.NEXT, 22, cText, 8).apply {
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.88f)
            setOnClickListener {
                pendingSwipeDirection = -1
                callbacks.onPlayNext()
            }
        }
        topRow.addView(topMiniCover)
        topRow.addView(miniMeta)
        topRow.addView(topMiniPlayIcon)
        topRow.addView(miniNext)
        topMiniWrap.addView(topRow)

        topMiniVisualizer = VisualizerView(ctx).apply {
            style = store.vizStyle
            isLight = this@NowPlayingController.isLight
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply {
                topMargin = dp(8)
            }
            setOnClickListener { cycleVizStyle() }
        }
        topMiniWrap.addView(topMiniVisualizer)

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
            MobileUiKit.enableTabularNumerals(this)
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
                    lastCurSec = -1
                    callbacks.onSeekTo((sb?.progress ?: 0) * 1000L)
                }
            })
        }
        topMiniTotTime = TextView(ctx).apply {
            text = "0:00"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            MobileUiKit.enableTabularNumerals(this)
        }
        miniScrubRow.addView(topMiniCurTime)
        miniScrubRow.addView(topMiniSeek)
        miniScrubRow.addView(topMiniTotTime)
        topMiniWrap.addView(miniScrubRow)

        expandedLayer.addView(topMiniWrap)

        // Rounded Glass Sheet Panel holding the 3-Tab Strip + ViewPager2
        sheetPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        sheetHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(0, dp(8), 0, 0)
        }
        val dragPill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(MobileUiKit.withAlpha(cText, 75))
                cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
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
                    currentSheetTab = idx
                    syncSheetTabColors()
                    sheetPager.setCurrentItem(idx, true)
                }
            }
            sheetTabLabels.add(tv)
            tabStrip.addView(tv)
        }
        sheetHeader.addView(tabStrip)

        indicatorTrack = FrameLayout(ctx).apply {
            setBackgroundColor(MobileUiKit.withAlpha(cText, 24))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if ((right - left) != (oldRight - oldLeft)) {
                    post { syncSheetTabIndicator(currentSheetTab, 0f) }
                }
            }
        }
        val tabW = ctx.resources.displayMetrics.widthPixels / 3
        sheetTabIndicator = View(ctx).apply {
            setBackgroundColor(cText)
            layoutParams = FrameLayout.LayoutParams(tabW, dp(2))
        }
        indicatorTrack.addView(sheetTabIndicator)
        sheetHeader.addView(indicatorTrack)
        sheetPanel.addView(sheetHeader)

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
                    if (!suppressPagerCallbacks) {
                        syncSheetTabIndicator(position, positionOffset)
                    }
                }
                override fun onPageSelected(position: Int) {
                    if (suppressPagerCallbacks) return
                    currentSheetTab = position
                    syncSheetTabColors()
                    when (position) {
                        0 -> refreshQueueList()
                        1 -> {
                            refreshLyricsView()
                            if (lastKnownTrackMatches) {
                                lyricsScroll?.post { syncActiveLyric(lastKnownPosMs, forceScroll = true) }
                            }
                        }
                        else -> refreshRelatedView()
                    }
                }
                override fun onPageScrollStateChanged(state: Int) {
                    if (state == ViewPager2.SCROLL_STATE_IDLE) {
                        currentSheetTab = sheetPager.currentItem.coerceIn(0, 2)
                        syncSheetTabColors()
                        syncSheetTabIndicator(currentSheetTab, 0f)
                    }
                }
            })
        }
        sheetPanel.addView(sheetPager)
        expandedLayer.addView(sheetPanel)
        syncSheetTabColors()
        syncSheetTabIndicator(currentSheetTab, 0f)
    }

    private fun syncSheetTabIndicator(position: Int, offset: Float) {
        if (!::indicatorTrack.isInitialized || !::sheetTabIndicator.isInitialized) return
        val w = indicatorTrack.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val singleW = w / 3f
        val targetW = singleW.toInt().coerceAtLeast(1)
        if (sheetTabIndicator.layoutParams.width != targetW) {
            sheetTabIndicator.layoutParams = FrameLayout.LayoutParams(targetW, dp(2))
        }
        sheetTabIndicator.translationX = (position.coerceIn(0, 2) + offset.coerceIn(0f, 1f)) * singleW
    }

    // ── Live 1:1 Sheet Transition Helpers ─────────────────────────────────
    private fun prepareSheetOpenDrag(tabIndex: Int) {
        val target = tabIndex.coerceIn(0, 2)
        currentSheetTab = target

        // Make expandedLayer VISIBLE *before* switching ViewPager2 item so layout/indicator never desyncs!
        expandedLayer.visibility = View.VISIBLE
        suppressPagerCallbacks = true
        sheetPager.setCurrentItem(target, false)
        suppressPagerCallbacks = false

        syncSheetTabColors()
        syncSheetTabIndicator(target, 0f)
        refreshQueueList()
        refreshLyricsView()
        refreshRelatedView()
        applySheetTransitionFraction(0f)

        sheetPager.post {
            if (sheetPager.currentItem != currentSheetTab) {
                suppressPagerCallbacks = true
                sheetPager.setCurrentItem(currentSheetTab, false)
                suppressPagerCallbacks = false
            }
            syncSheetTabColors()
            syncSheetTabIndicator(currentSheetTab, 0f)
            if (currentSheetTab == 1 && lastKnownTrackMatches) {
                syncActiveLyric(lastKnownPosMs, forceScroll = true)
            }
        }
    }

    private fun prepareSheetCloseDrag() {
        playerSurface.visibility = View.VISIBLE
        applySheetTransitionFraction(1f)
    }

    private fun applySheetTransitionFraction(f: Float) {
        val frac = f.coerceIn(0f, 1f)
        val h = root.height.takeIf { it > 0 } ?: ctx.resources.displayMetrics.heightPixels
        expandedLayer.alpha = frac
        sheetPanel.translationY = (1f - frac) * h * 0.45f
        topMiniWrap.translationY = -(1f - frac) * dp(22)
        playerSurface.alpha = 1f - frac
        val sc = 1f - frac * 0.055f
        playerSurface.scaleX = sc
        playerSurface.scaleY = sc
        // Shared-feel upward shrink of hero artwork toward top mini cover
        if (::artDeck.isInitialized) {
            artDeck.translationY = -frac * dp(44)
        }
    }

    private fun finishExpandSheet() {
        isSheetExpanded = true
        expandedLayer.visibility = View.VISIBLE
        playerSurface.animate().alpha(0f).scaleX(0.945f).scaleY(0.945f).setDuration(200L)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        artDeck.animate().translationY(-dp(44).toFloat()).setDuration(200L)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        expandedLayer.animate().alpha(1f).setDuration(200L).start()
        topMiniWrap.animate().translationY(0f).setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        sheetPanel.animate().translationY(0f).setDuration(240L)
            .setInterpolator(DecelerateInterpolator(2.2f)).start()

        sheetPager.post {
            syncSheetTabColors()
            syncSheetTabIndicator(currentSheetTab, 0f)
            if (currentSheetTab == 1 && lastKnownTrackMatches) {
                syncActiveLyric(lastKnownPosMs, forceScroll = true)
            }
        }
    }

    private fun finishCollapseSheet() {
        isSheetExpanded = false
        val h = root.height.takeIf { it > 0 } ?: ctx.resources.displayMetrics.heightPixels
        playerSurface.visibility = View.VISIBLE
        playerSurface.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        artDeck.animate().translationY(0f).setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        topMiniWrap.animate().translationY(-dp(22).toFloat()).setDuration(200L).start()
        sheetPanel.animate().translationY(h * 0.42f).setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        expandedLayer.animate().alpha(0f).setDuration(200L).withEndAction {
            if (!isSheetExpanded) {
                expandedLayer.visibility = View.GONE
                sheetPanel.translationY = 0f
                topMiniWrap.translationY = 0f
            }
        }.start()
    }

    // ── Sheet Page 0: UP NEXT Queue ───────────────────────────────────────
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
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        lateinit var flowChip: TextView
        fun refreshFlowChipLabel() {
            val mode = callbacks.getActiveSonicFlow()
            val lbl = when (mode) {
                "arc" -> "Arc"
                "warmup" -> "Warm-Up"
                "winddown" -> "Wind-Down"
                "similar" -> "Similar"
                else -> "Flow"
            }
            val active = mode != "default" && mode.isNotBlank()
            flowChip.text = lbl
            flowChip.setTextColor(if (active) Color.WHITE else cText)
            flowChip.background = if (active) {
                MobileUiKit.pillDrawable(ctx, cAccent, Color.TRANSPARENT, 999)
            } else {
                MobileUiKit.glassSurfaceDrawable(ctx, pillBgColor(), 999, glassStrokeColor(), 18)
            }
        }
        flowChip = TextView(ctx).apply {
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            MobileUiKit.attachSpringPress(this, 0.93f)
            setOnClickListener { anchor ->
                val pop = PopupMenu(ctx, anchor)
                pop.menu.add(0, 0, 0, "Default Order")
                pop.menu.add(0, 1, 1, "Energy Arc (Chill -> Peak -> Cool)")
                pop.menu.add(0, 2, 2, "Warm-Up (Rising Energy)")
                pop.menu.add(0, 3, 3, "Wind-Down (Cooling Energy)")
                pop.menu.add(0, 4, 4, "Similar Vibe (4D Match)")
                pop.setOnMenuItemClickListener { item ->
                    val mode = when (item.itemId) {
                        0 -> "default"
                        1 -> "arc"
                        2 -> "warmup"
                        3 -> "winddown"
                        else -> "similar"
                    }
                    callbacks.onApplySonicFlow(mode)
                    refreshFlowChipLabel()
                    refreshQueueList()
                    true
                }
                pop.show()
            }
        }
        refreshFlowChipLabel()
        val reelChip = TextView(ctx).apply {
            text = "Reel"
            setTextColor(if (callbacks.isHighlightsReelActive()) Color.WHITE else cText)
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            background = if (callbacks.isHighlightsReelActive()) {
                MobileUiKit.pillDrawable(ctx, cAccent, Color.TRANSPARENT, 999)
            } else {
                MobileUiKit.glassSurfaceDrawable(ctx, pillBgColor(), 999, glassStrokeColor(), 18)
            }
            setPadding(dp(11), dp(6), dp(11), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
            MobileUiKit.attachSpringPress(this, 0.93f)
            setOnClickListener {
                callbacks.onToggleHighlightsReel()
                refreshQueueList()
            }
        }
        queueReelChip = reelChip
        val shufChip = TextView(ctx).apply {
            text = "Shuffle"
            setTextColor(cText)
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            background = MobileUiKit.glassSurfaceDrawable(ctx, pillBgColor(), 999, glassStrokeColor(), 18)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
            MobileUiKit.attachSpringPress(this, 0.93f)
            setOnClickListener { callbacks.onToggleShuffle() }
        }
        val clearChip = TextView(ctx).apply {
            text = "Clear"
            setTextColor(cSub)
            textSize = 11.5f
            background = MobileUiKit.glassSurfaceDrawable(ctx, pillBgColor(), 999, glassStrokeColor(), 18)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
            MobileUiKit.attachSpringPress(this, 0.93f)
            setOnClickListener { callbacks.onClearQueue(); refreshQueueList() }
        }
        hdr.addView(queueHeaderText)
        hdr.addView(flowChip)
        hdr.addView(reelChip)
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
                    MobileUiKit.cardDrawable(ctx, MobileUiKit.withAlpha(cAccent, 26), Color.TRANSPARENT, 0)
                } else {
                    MobileUiKit.cardDrawable(ctx, Color.TRANSPARENT, Color.TRANSPARENT, 0)
                }

                val grip = MobileUiKit.iconView(ctx, MobileUiKit.Icon.DRAG_HANDLE, 20, cSub, 8).apply {
                    setOnTouchListener { _, ev ->
                        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                            isQueueDragging = true
                            queueTouchHelper?.startDrag(holder)
                        }
                        true
                    }
                }
                row.addView(grip)

                val thumbFrame = FrameLayout(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(2) }
                    MobileUiKit.applyRoundedOutline(this, 7)
                }
                val thumb = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(MobileUiKit.withAlpha(cText, 18))
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                ImageLoader.load(scope, tr.thumbnail, thumb)
                thumbFrame.addView(thumb)

                if (isCur) {
                    val scrim = View(ctx).apply {
                        setBackgroundColor(Color.argb(128, 0, 0, 0))
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    }
                    val eqBars = EqualizerBarsView(ctx).apply {
                        barColor = cAccent
                        isPlaying = isCurrentlyPlaying
                        layoutParams = FrameLayout.LayoutParams(dp(18), dp(15), Gravity.CENTER)
                    }
                    activeQueueEqBars = eqBars
                    thumbFrame.addView(scrim)
                    thumbFrame.addView(eqBars)
                }
                row.addView(thumbFrame)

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
                    isQueueDragging = true
                    viewHolder?.itemView?.animate()?.scaleX(1.02f)?.scaleY(1.02f)?.alpha(0.92f)?.setDuration(120L)?.start()
                }
            }
            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                isQueueDragging = false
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

    // ── Sheet Page 1: KARAOKE LYRICS ──────────────────────────────────────
    private fun buildLyricsPage(): View {
        val frame = FrameLayout(ctx)
        val scroll = ScrollView(ctx).apply {
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_MOVE) {
                    lastManualLyricsScrollAt = System.currentTimeMillis()
                }
                false
            }
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(24), dp(42), dp(24), dp(128))
        }
        scroll.addView(col)
        lyricsScroll = scroll
        lyricsListCol = col
        frame.addView(scroll)

        // Top & bottom 48dp smooth fade overlays
        val topFade = View(ctx).apply {
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48),
                Gravity.TOP
            )
        }
        val bottomFade = View(ctx).apply {
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(72),
                Gravity.BOTTOM
            )
        }
        lyricsTopFade = topFade
        lyricsBottomFade = bottomFade
        updateLyricsFadeMasks()
        frame.addView(topFade)
        frame.addView(bottomFade)

        // Bottom Floating Bar: [Search] + [Source] + [ -0.5s | SYNC | +0.5s ]
        val floatWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(6), dp(14), dp(16))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        // Compact [ −0.5s | SYNC | +0.5s ] offset pill (visible for synced lyrics)
        val offsetPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                MobileUiKit.withAlpha(cSheetBg, 232),
                radiusDp = 999,
                strokeColor = glassStrokeColor(),
                sheenAlpha = 20,
                withRipple = false
            )
            setPadding(dp(4), dp(2), dp(4), dp(2))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        val minusBtn = TextView(ctx).apply {
            text = "−0.5s"
            setTextColor(cText)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.92f)
            setOnClickListener { adjustLyricOffset(-500L) }
        }
        val syncLbl = TextView(ctx).apply {
            text = "SYNC"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            MobileUiKit.enableTabularNumerals(this)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            setOnClickListener {
                lyricOffsetMs = 0L
                updateOffsetPillText()
                if (lastKnownTrackMatches) syncActiveLyric(lastKnownPosMs, forceScroll = true)
            }
        }
        val plusBtn = TextView(ctx).apply {
            text = "+0.5s"
            setTextColor(cText)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
            MobileUiKit.attachSpringPress(this, 0.92f)
            setOnClickListener { adjustLyricOffset(500L) }
        }
        offsetPill.addView(minusBtn)
        offsetPill.addView(syncLbl)
        offsetPill.addView(plusBtn)
        lyricsOffsetPill = offsetPill
        lyricsOffsetLabel = syncLbl
        floatWrap.addView(offsetPill)

        val floatBarScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val floatBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val searchPill = makeActionPill(MobileUiKit.Icon.LYRICS_SEARCH, "Search", elevated = true) {
            callbacks.onOpenManualLyrics()
        }
        val romBtn = TextView(ctx).apply {
            text = "ROM"
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
            MobileUiKit.attachSpringPress(this, 0.93f)
            setOnClickListener {
                callbacks.onToggleRomanization()
                updateRomButtonStyle()
                refreshLyricsView(force = true)
            }
        }
        lyricsRomBtn = romBtn
        updateRomButtonStyle()

        val cardPill = makeActionPill(MobileUiKit.Icon.CARD, "Card", elevated = true) {
            callbacks.onOpenLyricCard()
        }
        lyricsSourcePill = TextView(ctx).apply {
            text = "LYRICS"
            setTextColor(cSub)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                MobileUiKit.withAlpha(cSheetBg, 232),
                radiusDp = 999,
                strokeColor = glassStrokeColor(),
                sheenAlpha = 18,
                withRipple = false
            )
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        floatBar.addView(searchPill)
        floatBar.addView(romBtn)
        floatBar.addView(cardPill)
        floatBar.addView(lyricsSourcePill)
        floatBarScroll.addView(floatBar)
        floatWrap.addView(floatBarScroll)
        frame.addView(floatWrap)

        refreshLyricsView(force = true)
        return frame
    }

    private fun updateRomButtonStyle() {
        val btn = lyricsRomBtn ?: return
        val on = callbacks.isRomanizationEnabled()
        btn.setTextColor(if (on) Color.WHITE else cText)
        btn.background = if (on) {
            MobileUiKit.pillDrawable(ctx, cAccent, Color.TRANSPARENT, 999)
        } else {
            MobileUiKit.glassSurfaceDrawable(
                ctx,
                MobileUiKit.withAlpha(cSheetBg, 232),
                radiusDp = 999,
                strokeColor = glassStrokeColor(),
                sheenAlpha = 20,
                withRipple = true
            )
        }
    }

    fun getCurrentPalette(): AlbumPalette = currentPalette
    fun getCurrentBpm(): Int = lastDisplayedBpm

    fun refreshMarkers() {
        if (!::seekMarkerOverlay.isInitialized) return
        val tr = callbacks.getCurrentTrack()
        val dur = max(lastMaxSec.toDouble(), tr?.durationSeconds?.toDouble() ?: 0.0)
        seekMarkerOverlay.durationSec = dur
        seekMarkerOverlay.segments = callbacks.getSponsorSegments()
        seekMarkerOverlay.cues = callbacks.getHotCues()
        seekMarkerOverlay.invalidate()

        if (::pillCueText.isInitialized) {
            val cCount = seekMarkerOverlay.cues.size
            pillCueText.text = if (cCount > 0) "Cues ($cCount)" else "Cues"
        }
        if (::pillAtmoText.isInitialized) {
            pillAtmoText.text = if (callbacks.isAtmosphereActive()) "Atmo ●" else "Atmosphere"
        }
    }

    private fun adjustLyricOffset(deltaMs: Long) {
        lyricOffsetMs = (lyricOffsetMs + deltaMs).coerceIn(-15_000L, 15_000L)
        updateOffsetPillText()
        lastManualLyricsScrollAt = 0L
        if (lastKnownTrackMatches) {
            syncActiveLyric(lastKnownPosMs, forceScroll = true)
        }
    }

    private fun updateOffsetPillText() {
        val lbl = lyricsOffsetLabel ?: return
        if (lyricOffsetMs == 0L) {
            lbl.text = "SYNC"
            lbl.setTextColor(cSub)
        } else {
            val sec = lyricOffsetMs / 1000.0
            val sign = if (lyricOffsetMs > 0L) "+" else ""
            lbl.text = "${sign}${String.format("%.1fs", sec)}"
            lbl.setTextColor(cAccent)
        }
    }

    private fun updateLyricsFadeMasks() {
        lyricsTopFade?.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(cSheetBg, MobileUiKit.withAlpha(cSheetBg, 180), Color.TRANSPARENT)
        )
        lyricsBottomFade?.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(cSheetBg, MobileUiKit.withAlpha(cSheetBg, 210), Color.TRANSPARENT)
        )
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
            background = MobileUiKit.glassSurfaceDrawable(ctx, pillBgColor(), 999, glassStrokeColor(), 20)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            MobileUiKit.attachSpringPress(this, 0.93f)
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
            .translationY(ctx.resources.displayMetrics.heightPixels * 0.22f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f))
            .withEndAction {
                root.visibility = View.GONE
                root.translationY = 0f
                root.alpha = 1f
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
        prepareSheetOpenDrag(tabIndex)
        finishExpandSheet()
    }

    fun collapseSheet() {
        if (!isSheetExpanded) return
        finishCollapseSheet()
    }

    fun syncMeta() {
        val tr = callbacks.getCurrentTrack()
        val title = tr?.title ?: "No Track Loaded"
        val artist = tr?.uploader ?: "Select a song"
        val liked = tr != null && store.isFavorite(tr.id)

        if (mainTitle.text.toString() != title) {
            mainTitle.text = title
            mainTitle.isSelected = true
        }
        mainArtist.text = if (callbacks.getStreamInfo().isNotBlank() && callbacks.getStreamInfo() != "READY") {
            "$artist · ${callbacks.getStreamInfo()}"
        } else artist

        if (topMiniTitle.text.toString() != title) {
            topMiniTitle.text = title
            topMiniTitle.isSelected = true
        }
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
            dsp.autoEqProfile != "off" -> "AutoEQ"
            dsp.lofiCassette -> "Lo-Fi"
            dsp.orbit8d -> "8D"
            dsp.vocalReduction -> "Karaoke"
            dsp.crossfeed -> "BS2B"
            abs(dsp.speed - 1f) > 0.02f || abs(dsp.pitchSemitones) > 0.2f || dsp.reverbMix > 0 ->
                "${String.format("%.2fx", dsp.speed)} FX"
            else -> "Studio"
        }
        pillVizText.text = store.vizStyle.replaceFirstChar { it.uppercase() }
        refreshMarkers()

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

        // Track switch transition on Dual-Deck Artwork + reset lyric offset
        val newId = tr?.id
        if (newId != lastLoadedTrackId) {
            val prevDrawable = heroCoverFront.drawable
            val dir = pendingSwipeDirection
            pendingSwipeDirection = 0
            lastLoadedTrackId = newId
            lyricOffsetMs = 0L
            lastManualLyricsScrollAt = 0L
            activeLyricIdx = -1
            lastCurSec = -1
            lastMaxSec = -1
            lastDisplayedBpm = 0
            if (::mainBpmBadge.isInitialized) mainBpmBadge.visibility = View.GONE
            if (::heroBeatBadge.isInitialized) heroBeatBadge.text = "● BEAT"
            updateOffsetPillText()

            if (prevDrawable != null) {
                heroCoverBack.animate().cancel()
                heroCoverBack.setImageDrawable(prevDrawable)
                heroCoverBack.alpha = 1f
                heroCoverBack.translationX = 0f
            } else {
                heroCoverBack.setImageDrawable(null)
            }

            ImageLoader.loadWithPalette(scope, tr?.thumbnail, heroCoverFront, fadeIn = false) { pal ->
                applyPalette(pal, animate = true)
                heroCoverFront.animate().cancel()
                val startX = if (dir != 0) (-dir) * artSidePx * 0.28f else 0f
                heroCoverFront.translationX = startX
                heroCoverFront.alpha = 0f
                heroCoverFront.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(260L)
                    .setInterpolator(DecelerateInterpolator(2.1f))
                    .start()

                if (prevDrawable != null) {
                    heroCoverBack.animate()
                        .alpha(0f)
                        .translationX(dir * artSidePx * 0.22f)
                        .setDuration(240L)
                        .withEndAction {
                            heroCoverBack.setImageDrawable(null)
                            heroCoverBack.translationX = 0f
                        }
                        .start()
                }
            }
            ImageLoader.load(scope, tr?.thumbnail, topMiniCover)
        } else if (heroCoverFront.drawable == null && !tr?.thumbnail.isNullOrBlank()) {
            ImageLoader.loadWithPalette(scope, tr?.thumbnail, heroCoverFront, fadeIn = true) { pal ->
                applyPalette(pal, animate = true)
            }
            ImageLoader.load(scope, tr?.thumbnail, topMiniCover)
        }
    }

    fun onTick(
        frame: VizFrame,
        playing: Boolean,
        posMs: Long,
        durMs: Long,
        dtSec: Float = 1f / 60f,
        trackMatchesExo: Boolean = true
    ) {
        isCurrentlyPlaying = playing
        if (!isOpen) return

        val dt = dtSec.coerceIn(0.002f, 0.06f)

        // Cached play/pause icons (zero allocations!)
        if (lastPlayingIconState != playing) {
            lastPlayingIconState = playing
            mainPlayIcon.setImageDrawable(if (playing) mainPauseDrawable else mainPlayDrawable)
            topMiniPlayIcon.setImageDrawable(if (playing) topMiniPauseDrawable else topMiniPlayDrawable)
            activeQueueEqBars?.isPlaying = playing
        }

        // Layer 0 ambient aurora breathing
        auroraView.step(frame.bass, frame.kick, dt, playing)

        // Live BPM badge update (zero per-frame text churn: updates only when integer BPM changes!)
        if (playing && frame.bpm > 0 && frame.bpm != lastDisplayedBpm) {
            lastDisplayedBpm = frame.bpm
            mainBpmBadge.text = "$lastDisplayedBpm BPM"
            mainBpmBadge.visibility = View.VISIBLE
            heroBeatBadge.text = "● $lastDisplayedBpm BPM"
        }

        if (!isSheetExpanded) {
            if (showVisualizerInHero) {
                heroVisualizer.updateFrame(frame, playing, dt)
                heroBeatBadge.setTextColor(if (playing && frame.beat > 0.36f) cAccent else cSub)
            } else {
                // Apple-Music play/pause cover settle (0.91 paused <-> 1.00 playing) + subtle kick pulse
                val settleTarget = if (playing) 1.0f else 0.91f
                val settleAlpha = 1f - exp(-dt * 9.5f)
                artBaseScale += (settleTarget - artBaseScale) * settleAlpha
                val kickBoost = if (playing) frame.kick * 0.018f else 0f
                val finalScale = artBaseScale + kickBoost
                artDeck.scaleX = finalScale
                artDeck.scaleY = finalScale
                artGlowView.updateEnergy(frame.rms, frame.kick, dt, playing)
                artGlowView.alpha = if (playing) 1f else 0.45f
            }
        } else {
            topMiniVisualizer.updateFrame(frame, playing, dt)
        }

        lastKnownTrackMatches = trackMatchesExo
        if (trackMatchesExo) {
            lastKnownPosMs = posMs
            if (durMs > 0L) {
                val maxSec = (durMs / 1000L).toInt().coerceAtLeast(1)
                val curSec = (posMs / 1000L).toInt().coerceIn(0, maxSec)
                if (curSec != lastCurSec || maxSec != lastMaxSec) {
                    val curChanged = curSec != lastCurSec
                    val maxChanged = maxSec != lastMaxSec
                    lastCurSec = curSec
                    lastMaxSec = maxSec
                    val curStr = if (curChanged) fmtTime(curSec) else null
                    val maxStr = if (maxChanged) fmtTime(maxSec) else null
                    if (!isSeekingMain) {
                        if (maxChanged) {
                            mainSeek.max = maxSec
                            mainTotTime.text = maxStr
                            seekMarkerOverlay.durationSec = maxSec.toDouble()
                            seekMarkerOverlay.invalidate()
                        }
                        if (curChanged) {
                            mainSeek.progress = curSec
                            mainCurTime.text = curStr
                        }
                    }
                    if (!isSeekingMini) {
                        if (maxChanged) {
                            topMiniSeek.max = maxSec
                            topMiniTotTime.text = maxStr
                        }
                        if (curChanged) {
                            topMiniSeek.progress = curSec
                            topMiniCurTime.text = curStr
                        }
                    }
                }
            }
            if (isSheetExpanded && currentSheetTab == 1) {
                syncActiveLyric(posMs, forceScroll = false)
            }
        } else if (lastCurSec != 0 || lastMaxSec != -1) {
            lastCurSec = 0
            lastMaxSec = -1
            if (!isSeekingMain) {
                mainSeek.progress = 0
                mainCurTime.text = "0:00"
            }
            if (!isSeekingMini) {
                topMiniSeek.progress = 0
                topMiniCurTime.text = "0:00"
            }
        }
    }

    fun refreshQueueList() {
        activeQueueEqBars = null
        val q = callbacks.getQueue()
        val reelOn = callbacks.isHighlightsReelActive()
        queueHeaderText?.text = if (reelOn) "Highlights Reel (20s) · ${q.size}" else "Up Next · ${q.size}"
        queueReelChip?.let { chip ->
            chip.text = if (reelOn) "Reel ●" else "Reel"
            chip.setTextColor(if (reelOn) Color.WHITE else cText)
            chip.background = if (reelOn) {
                MobileUiKit.pillDrawable(ctx, cAccent, Color.TRANSPARENT, 999)
            } else {
                MobileUiKit.glassSurfaceDrawable(ctx, pillBgColor(), 999, glassStrokeColor(), 18)
            }
        }
        queueEmptyHint?.visibility = if (q.isEmpty()) View.VISIBLE else View.GONE
        queueRecycler?.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
        queueAdapter?.notifyDataSetChanged()
    }

    fun refreshLyricsView(force: Boolean = false) {
        val col = lyricsListCol ?: return
        val res = callbacks.getLyrics()
        val trId = callbacks.getCurrentTrack()?.id ?: ""
        val romOn = callbacks.isRomanizationEnabled()
        val stateKey = if (res == null) {
            "LOADING::$trId::$romOn"
        } else {
            "$trId::$romOn::${res.source}::${res.synced}::${res.lines.size}::${res.lines.firstOrNull()?.text.orEmpty()}"
        }
        if (!force && stateKey == lastRenderedLyricsKey) {
            return
        }
        lastRenderedLyricsKey = stateKey
        col.removeAllViews()
        activeLyricIdx = -1

        if (res == null) {
            lyricsSourcePill?.text = "SEARCHING..."
            lyricsOffsetPill?.visibility = View.GONE
            val widths = floatArrayOf(0.76f, 0.58f, 0.88f, 0.64f, 0.82f, 0.48f, 0.72f)
            val availW = (ctx.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(180))
            for (wFrac in widths) {
                val skel = ShimmerSkeletonView(ctx).apply {
                    isLight = this@NowPlayingController.isLight
                    cornerRadiusDp = 8f
                    layoutParams = LinearLayout.LayoutParams((availW * wFrac).toInt(), dp(22)).apply {
                        topMargin = dp(10)
                        bottomMargin = dp(10)
                    }
                }
                col.addView(skel)
            }
            return
        }

        if (res.lines.isEmpty()) {
            lyricsSourcePill?.text = "NOT FOUND"
            lyricsOffsetPill?.visibility = View.GONE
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
        lyricsOffsetPill?.visibility = if (res.synced) View.VISIBLE else View.GONE
        updateOffsetPillText()

        val romCacheKey = "$trId::${res.lines.size}"
        if (!romOn || romanizeFallbackKey != romCacheKey) {
            romanizeFallbackKey = null
            romanizeFallbackLines = null
        }
        val cachedRomList = if (romOn) Romanizer.getCachedOnline(romCacheKey, res.lines.size) else null
        val onlineRomList = cachedRomList
            ?: if (romOn && romanizeFallbackKey == romCacheKey && romanizeFallbackLines?.size == res.lines.size) {
                romanizeFallbackLines
            } else null
        if (romOn && onlineRomList == null && romanizeInFlightKey != romCacheKey && res.lines.any { Romanizer.hasNonLatinScript(it.text) }) {
            romanizeInFlightKey = romCacheKey
            scope.launch {
                try {
                    val fetched = Romanizer.romanizeLinesOnline(res.lines.map { it.text }, romCacheKey)
                    if (fetched.size == res.lines.size && callbacks.getCurrentTrack()?.id.orEmpty() == trId && callbacks.isRomanizationEnabled()) {
                        romanizeFallbackKey = romCacheKey
                        romanizeFallbackLines = fetched
                        lastRenderedLyricsKey = ""
                        refreshLyricsView(force = true)
                    }
                } finally {
                    if (romanizeInFlightKey == romCacheKey) romanizeInFlightKey = null
                }
            }
        }

        res.lines.forEachIndexed { idx, line ->
            val isInstrumental = line.text.isEmpty()
            val romLine = if (!isInstrumental && romOn && Romanizer.hasNonLatinScript(line.text)) {
                onlineRomList?.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: Romanizer.romanize(line.text)
            } else ""
            val displayText: CharSequence = if (isInstrumental) {
                "•  •  •"
            } else if (romLine.isNotBlank()) {
                SpannableStringBuilder(line.text).apply {
                    val start = length
                    append("\n")
                    append(romLine)
                    setSpan(RelativeSizeSpan(0.60f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(StyleSpan(Typeface.ITALIC), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(MobileUiKit.withAlpha(cText, 170)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else {
                line.text
            }
            val tv = TextView(ctx).apply {
                text = displayText
                setTextColor(cText)
                textSize = if (res.synced) 21.5f else 18.5f
                setTypeface(null, Typeface.BOLD)
                setLineSpacing(dp(4).toFloat(), 1.08f)
                setPadding(0, dp(10), 0, dp(10))
                pivotX = 0f
                if (res.synced) {
                    alpha = if (isInstrumental) 0.25f else 0.50f
                    scaleX = 0.92f
                    scaleY = 0.92f
                } else {
                    alpha = 0.92f
                }
                if (line.timeMs != null) {
                    setOnClickListener {
                        lastManualLyricsScrollAt = 0L
                        val targetMs = (line.timeMs - lyricOffsetMs).coerceAtLeast(0L)
                        callbacks.onSeekTo(targetMs)
                        syncActiveLyric(targetMs, forceScroll = true)
                    }
                }
            }
            col.addView(tv)
        }

        if (res.synced && lastKnownTrackMatches) {
            lyricsScroll?.post { syncActiveLyric(lastKnownPosMs, forceScroll = true) }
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
    private fun syncActiveLyric(posMs: Long, forceScroll: Boolean = false) {
        val res = callbacks.getLyrics() ?: return
        if (!res.synced || res.lines.isEmpty()) return

        val effectivePosMs = posMs + lyricOffsetMs
        var active = -1
        for (i in res.lines.indices) {
            val t = res.lines[i].timeMs ?: continue
            if (t <= effectivePosMs) active = i else break
        }
        if (active == activeLyricIdx && !forceScroll) return
        val changed = active != activeLyricIdx
        activeLyricIdx = active

        val col = lyricsListCol ?: return
        val scroll = lyricsScroll
        val now = System.currentTimeMillis()
        val canAutoScroll = forceScroll || (now - lastManualLyricsScrollAt >= 3500L)

        for (i in 0 until col.childCount) {
            val tv = col.getChildAt(i) as? TextView ?: continue
            val isCur = i == active
            val isPast = active >= 0 && i < active
            val isInstrumental = res.lines.getOrNull(i)?.text?.isEmpty() == true

            val targetScale = when {
                isCur -> 1.04f
                isPast -> 0.90f
                else -> 0.92f
            }
            val targetAlpha = when {
                isCur -> if (isInstrumental) 0.72f else 1.0f
                isPast -> if (isInstrumental) 0.18f else 0.34f
                else -> if (isInstrumental) 0.24f else 0.50f
            }

            if (changed || forceScroll) {
                tv.pivotX = 0f
                tv.pivotY = tv.height * 0.5f
                if (isCur) {
                    tv.setShadowLayer(dp(12).toFloat(), 0f, 0f, MobileUiKit.withAlpha(currentPalette.glow, 135))
                } else {
                    tv.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
                }
                tv.animate().cancel()
                tv.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .alpha(targetAlpha)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator(1.8f))
                    .start()
            }

            if (isCur && canAutoScroll && scroll != null) {
                val scrollH = scroll.height.takeIf { it > 0 } ?: dp(360)
                val targetY = max(0, tv.top - (scrollH * 0.34f).toInt())
                scroll.smoothScrollTo(0, targetY)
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
            tv.setTextColor(if (idx == currentSheetTab) cText else cSub)
        }
    }

    private fun applyPalette(palette: AlbumPalette, animate: Boolean) {
        currentPalette = palette
        if (::auroraView.isInitialized) {
            auroraView.setPalette(palette, animate = animate)
        }
        if (::artGlowView.isInitialized) {
            artGlowView.setGlowColor(palette.glow, animate = animate)
        }

        cSheetBg = if (isLight) {
            MobileUiKit.blendColors(Color.parseColor("#FAF9F5"), palette.primary, 0.14f)
        } else {
            MobileUiKit.blendColors(Color.parseColor("#131418"), palette.primary, 0.30f)
        }

        if (::sheetPanel.isInitialized) {
            sheetPanel.background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                MobileUiKit.withAlpha(cSheetBg, if (isLight) 244 else 238),
                radiusDp = 24,
                strokeColor = glassStrokeColor(),
                sheenAlpha = if (isLight) 34 else 20,
                withRipple = false,
                topOnly = true
            )
        }
        if (::collapsedSheetDock.isInitialized) {
            collapsedSheetDock.background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                MobileUiKit.withAlpha(cSheetBg, if (isLight) 225 else 205),
                radiusDp = 22,
                strokeColor = glassStrokeColor(),
                sheenAlpha = if (isLight) 36 else 22,
                withRipple = false,
                topOnly = true
            )
        }
        updateLyricsFadeMasks()
    }

    private fun makeActionPill(
        icon: MobileUiKit.Icon,
        label: String,
        elevated: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val fill = if (elevated) MobileUiKit.withAlpha(cSheetBg, 232) else pillBgColor()
        val stroke = glassStrokeColor()
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = MobileUiKit.glassSurfaceDrawable(
                ctx,
                fill,
                radiusDp = 999,
                strokeColor = stroke,
                sheenAlpha = if (isLight) 34 else 22,
                withRipple = true
            )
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
            MobileUiKit.attachSpringPress(this, 0.94f)
            setOnClickListener { onClick() }
        }
    }

    private fun glassStrokeColor(): Int = if (isLight) Color.argb(38, 20, 22, 26) else Color.parseColor("#26FFFFFF")
    private fun pillBgColor(): Int = MobileUiKit.withAlpha(if (isLight) Color.WHITE else cText, if (isLight) 150 else 26)
    private fun spaceWeight() = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()
    private fun fmtTime(sec: Int): String {
        val s = max(0, sec)
        return "${s / 60}:${String.format("%02d", s % 60)}"
    }
}
