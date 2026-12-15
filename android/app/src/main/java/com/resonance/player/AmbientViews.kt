package com.resonance.player

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin, zero-GC-in-onDraw atmospheric custom views for Resonance Android:
 *  - AmbientAuroraView: 3-blob drifting Lissajous aurora + anti-banding noise + palette morph
 *  - ArtworkGlowView: Beat-breathing radial halo behind hero cover art
 *  - EqualizerBarsView: Crisp 3-bar animated now-playing badge with safe lifecycle
 *  - ShimmerSkeletonView: Matrix-translated diagonal shimmer placeholder
 *  - GlowingProgressBarView: Zero-relayout progress strip with 2-pass luminous head dot
 */

class AmbientAuroraView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var isLight: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildBlobShaders()
                invalidate()
            }
        }

    var fadeToBottomColor: Int? = null
        set(value) {
            if (field != value) {
                field = value
                rebuildFadeShader(height.toFloat())
                invalidate()
            }
        }

    private var curPalette: AlbumPalette = ImageLoader.defaultPalette(false)
    private var morphAnimator: ValueAnimator? = null

    private var phase = 0.7f
    private var smBass = 0f
    private var smKick = 0f

    private val blobMatrix = Matrix()
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val noisePaint = Paint().apply {
        shader = sharedNoiseShader
        isFilterBitmap = false
    }
    private val fadePaint = Paint()

    private var blobShader1: RadialGradient? = null
    private var blobShader2: RadialGradient? = null
    private var blobShader3: RadialGradient? = null
    private var fadeShader: LinearGradient? = null

    init {
        rebuildBlobShaders()
    }

    fun setPalette(target: AlbumPalette, animate: Boolean = true) {
        morphAnimator?.cancel()
        morphAnimator = null
        if (!animate || !isAttachedToWindow) {
            curPalette = target
            rebuildBlobShaders()
            invalidate()
            return
        }
        val start = curPalette
        if (start == target) return
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 550L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                curPalette = AlbumPalette(
                    primary = MobileUiKit.blendColors(start.primary, target.primary, f),
                    secondary = MobileUiKit.blendColors(start.secondary, target.secondary, f),
                    glow = MobileUiKit.blendColors(start.glow, target.glow, f)
                )
                rebuildBlobShaders()
                invalidate()
            }
            start()
        }
    }

    fun step(bass: Float, kick: Float, dtSec: Float, playing: Boolean = true) {
        val dt = dtSec.coerceIn(0.001f, 0.08f)
        val aFast = 1f - exp(-dt * 12f)
        val aSlow = 1f - exp(-dt * 4.5f)
        val targetBass = if (playing) bass.coerceIn(0f, 1f) else 0f
        val targetKick = if (playing) kick.coerceIn(0f, 1f) else 0f
        smBass += (targetBass - smBass) * (if (targetBass > smBass) aFast else aSlow)
        smKick += (targetKick - smKick) * (if (targetKick > smKick) aFast else aSlow)
        val speed = if (playing) (0.28f + smBass * 0.42f) else 0.12f
        phase += dt * speed
        if (phase > 628.318f) phase -= 628.318f
        if (visibility == VISIBLE) invalidate()
    }

    private fun rebuildBlobShaders() {
        val a1 = if (isLight) 115 else 195
        val a2 = if (isLight) 95 else 165
        val a3 = if (isLight) 78 else 145

        blobShader1 = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(
                MobileUiKit.withAlpha(curPalette.primary, a1),
                MobileUiKit.withAlpha(curPalette.primary, (a1 * 0.45f).toInt()),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        blobShader2 = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(
                MobileUiKit.withAlpha(curPalette.secondary, a2),
                MobileUiKit.withAlpha(curPalette.secondary, (a2 * 0.42f).toInt()),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        blobShader3 = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(
                MobileUiKit.withAlpha(curPalette.glow, a3),
                MobileUiKit.withAlpha(curPalette.glow, (a3 * 0.36f).toInt()),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.44f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun rebuildFadeShader(h: Float) {
        val bottom = fadeToBottomColor
        if (bottom == null || h <= 0f) {
            fadeShader = null
            fadePaint.shader = null
            return
        }
        fadeShader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.TRANSPARENT,
                MobileUiKit.withAlpha(bottom, 90),
                MobileUiKit.withAlpha(bottom, 220),
                bottom
            ),
            floatArrayOf(0f, 0.45f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        fadePaint.shader = fadeShader
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildFadeShader(h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Base canvas color softly tinted by primary
        val baseDeep = if (isLight) Color.parseColor("#F4F2EC") else Color.parseColor("#0A0B0E")
        val baseMix = if (isLight) 0.10f else 0.22f
        canvas.drawColor(MobileUiKit.blendColors(baseDeep, curPalette.primary, baseMix))

        val breath = 1f + smBass * 0.14f + smKick * 0.10f
        val dim = max(w, h)

        // Blob 1: Primary upper-left / center-top Lissajous orbit
        blobShader1?.let { sh ->
            val cx = w * (0.28f + 0.20f * sin(phase * 0.9f))
            val cy = h * (0.22f + 0.12f * cos(phase * 0.65f))
            val rx = dim * 0.68f * breath
            val ry = dim * 0.58f * breath
            blobMatrix.reset()
            blobMatrix.setScale(rx, ry)
            blobMatrix.postTranslate(cx, cy)
            sh.setLocalMatrix(blobMatrix)
            blobPaint.shader = sh
            blobPaint.alpha = 255
            canvas.drawRect(0f, 0f, w, h, blobPaint)
        }

        // Blob 2: Secondary lower-right / mid-left counter-drift
        blobShader2?.let { sh ->
            val cx = w * (0.76f + 0.18f * cos(phase * 0.72f + 1.4f))
            val cy = h * (0.52f + 0.16f * sin(phase * 0.55f + 0.8f))
            val rx = dim * 0.64f * (1f + smBass * 0.10f)
            val ry = dim * 0.60f * (1f + smBass * 0.10f)
            blobMatrix.reset()
            blobMatrix.setScale(rx, ry)
            blobMatrix.postTranslate(cx, cy)
            sh.setLocalMatrix(blobMatrix)
            blobPaint.shader = sh
            blobPaint.alpha = 255
            canvas.drawRect(0f, 0f, w, h, blobPaint)
        }

        // Blob 3: Glow highlight drifting behind artwork, flaring on kick
        blobShader3?.let { sh ->
            val cx = w * (0.56f + 0.22f * sin(phase * 1.15f + 2.3f))
            val cy = h * (0.30f + 0.14f * cos(phase * 0.85f + 1.1f))
            val r = dim * (0.44f + smKick * 0.16f + smBass * 0.08f)
            blobMatrix.reset()
            blobMatrix.setScale(r, r * 0.88f)
            blobMatrix.postTranslate(cx, cy)
            sh.setLocalMatrix(blobMatrix)
            blobPaint.shader = sh
            blobPaint.alpha = (165 + (smKick * 90f).toInt()).coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, blobPaint)
        }

        // Subtle anti-banding dither noise overlay
        canvas.drawRect(0f, 0f, w, h, noisePaint)

        // Optional vertical fade into canvas (used on Home header)
        if (fadeShader != null) {
            canvas.drawRect(0f, 0f, w, h, fadePaint)
        }
    }

    override fun onDetachedFromWindow() {
        morphAnimator?.cancel()
        morphAnimator = null
        super.onDetachedFromWindow()
    }

    companion object {
        private val sharedNoiseShader: BitmapShader by lazy {
            val size = 64
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(size * size)
            var seed = 0x1A2B3C4D
            for (i in pixels.indices) {
                seed = seed * 1664525 + 1013904223
                val v = (seed ushr 24) and 0xFF
                val bright = if ((v and 1) == 0) 255 else 0
                val alpha = (v and 0x07) // ultra-subtle 0..7 alpha eliminates 8-bit gradient banding
                pixels[i] = Color.argb(alpha, bright, bright, bright)
            }
            bmp.setPixels(pixels, 0, size, 0, 0, size, size)
            BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
    }
}

class ArtworkGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var curColor: Int = Color.parseColor("#FF4F17")
    private var colorAnimator: ValueAnimator? = null
    private var glowShader: RadialGradient? = null
    private val shaderMatrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var smEnergy = 0f
    private var smKick = 0f

    init {
        rebuildShader()
    }

    fun setGlowColor(target: Int, animate: Boolean = true) {
        colorAnimator?.cancel()
        colorAnimator = null
        if (!animate || !isAttachedToWindow) {
            curColor = target
            rebuildShader()
            invalidate()
            return
        }
        val start = curColor
        if (start == target) return
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 450L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                curColor = MobileUiKit.blendColors(start, target, anim.animatedValue as Float)
                rebuildShader()
                invalidate()
            }
            start()
        }
    }

    fun updateEnergy(rms: Float, kick: Float, dtSec: Float, playing: Boolean) {
        val dt = dtSec.coerceIn(0.001f, 0.08f)
        val aAtt = 1f - exp(-dt * 18f)
        val aRel = 1f - exp(-dt * 5.5f)
        val tE = if (playing) rms.coerceIn(0f, 1f) else 0f
        val tK = if (playing) kick.coerceIn(0f, 1f) else 0f
        smEnergy += (tE - smEnergy) * (if (tE > smEnergy) aAtt else aRel)
        smKick += (tK - smKick) * (if (tK > smKick) aAtt else aRel)
        if (visibility == VISIBLE) invalidate()
    }

    private fun rebuildShader() {
        glowShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(
                MobileUiKit.withAlpha(curColor, 155),
                MobileUiKit.withAlpha(curColor, 72),
                MobileUiKit.withAlpha(curColor, 18),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.42f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.shader = glowShader
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val sh = glowShader ?: return
        val cx = w * 0.5f
        val cy = h * 0.52f
        val baseR = min(w, h) * 0.50f
        val r = baseR * (0.86f + smEnergy * 0.10f + smKick * 0.08f)
        shaderMatrix.reset()
        shaderMatrix.setScale(r, r)
        shaderMatrix.postTranslate(cx, cy)
        sh.setLocalMatrix(shaderMatrix)
        paint.alpha = (150 + (smEnergy * 60f + smKick * 45f).toInt()).coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r, paint)
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        colorAnimator = null
        super.onDetachedFromWindow()
    }
}

class EqualizerBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var barColor: Int = Color.parseColor("#FF4F17")
        set(value) {
            if (field != value) {
                field = value
                paint.color = value
                invalidate()
            }
        }

    var isPlaying: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                updateAnimationState()
                invalidate()
            }
        }

    private var phase = 0f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = barColor
    }
    private val rect = RectF()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimationState()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimationState()
    }

    private fun updateAnimationState() {
        if (isAttachedToWindow && isShown && windowVisibility == VISIBLE && isPlaying) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
                    duration = 1050L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        phase = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else if (animator?.isPaused == true) {
                animator?.resume()
            }
        } else {
            stopAnim()
        }
    }

    private fun stopAnim() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bars = 3
        val gap = max(2f, w * 0.14f)
        val bw = (w - gap * (bars - 1)) / bars
        val r = bw * 0.48f
        paint.color = barColor

        for (i in 0 until bars) {
            val lvl = if (isPlaying) {
                val speed = when (i) {
                    0 -> 1f
                    1 -> 2f
                    else -> 1f
                }
                val offset = when (i) {
                    0 -> 0.2f
                    1 -> 1.7f
                    else -> 3.5f
                }
                val wave = 0.5f + 0.5f * sin(phase * speed + offset)
                0.24f + 0.74f * wave
            } else {
                when (i) {
                    0 -> 0.26f
                    1 -> 0.40f
                    else -> 0.22f
                }
            }
            val bh = max(bw, h * lvl)
            val x = i * (bw + gap)
            rect.set(x, h - bh, x + bw, h)
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}

class ShimmerSkeletonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var isLight: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildShader(width.toFloat(), height.toFloat())
                invalidate()
            }
        }

    var cornerRadiusDp: Float = 10f

    private var shimmerPos = 0f
    private var animator: ValueAnimator? = null
    private val rect = RectF()
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderMatrix = Matrix()
    private var shimmerShader: LinearGradient? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader(w.toFloat(), h.toFloat())
    }

    private fun rebuildShader(w: Float, h: Float) {
        basePaint.color = if (isLight) Color.parseColor("#E5E1D8") else Color.parseColor("#1D2026")
        if (w <= 0f || h <= 0f) return
        val highlight = if (isLight) Color.argb(120, 255, 255, 255) else Color.argb(34, 255, 255, 255)
        val bandW = max(w * 0.65f, 120f)
        shimmerShader = LinearGradient(
            0f, 0f, bandW, h * 0.45f,
            intArrayOf(Color.TRANSPARENT, highlight, Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        shimmerPaint.shader = shimmerShader
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnim()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnim()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnim()
    }

    private fun updateAnim() {
        if (isAttachedToWindow && isShown && windowVisibility == VISIBLE) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(-0.6f, 1.6f).apply {
                    duration = 1250L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        shimmerPos = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            stopAnim()
        }
    }

    private fun stopAnim() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = cornerRadiusDp * resources.displayMetrics.density
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, basePaint)

        val sh = shimmerShader ?: return
        shaderMatrix.reset()
        shaderMatrix.setTranslate(shimmerPos * w, 0f)
        sh.setLocalMatrix(shaderMatrix)
        canvas.drawRoundRect(rect, r, r, shimmerPaint)
    }
}

class GlowingProgressBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var trackColor: Int = Color.argb(38, 255, 255, 255)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var accentColor: Int = Color.parseColor("#FF4F17")
        set(value) {
            if (field != value) {
                field = value
                rebuildFillShader(width.toFloat())
                invalidate()
            }
        }

    private var progress = 0f
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()

    fun setProgress(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (kotlin.math.abs(clamped - progress) > 0.0005f || (clamped == 0f && progress != 0f)) {
            progress = clamped
            invalidate()
        }
    }

    private fun rebuildFillShader(w: Float) {
        if (w <= 0f) return
        val brightTip = MobileUiKit.blendColors(accentColor, Color.WHITE, 0.35f)
        fillPaint.shader = LinearGradient(
            0f, 0f, w, 0f,
            accentColor, brightTip,
            Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildFillShader(w.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val barH = max(2f * d, min(h * 0.45f, 2.5f * d))
        val cy = h * 0.5f
        val top = cy - barH * 0.5f
        val bot = cy + barH * 0.5f
        val rad = barH * 0.5f

        trackPaint.color = trackColor
        rect.set(0f, top, w, bot)
        canvas.drawRoundRect(rect, rad, rad, trackPaint)

        if (progress <= 0.001f) return
        val headX = (w * progress).coerceIn(barH, w)
        rect.set(0f, top, headX, bot)
        canvas.drawRoundRect(rect, rad, rad, fillPaint)

        // GPU-safe 2-pass luminous head dot (no BlurMaskFilter)
        val outerR = min(h * 0.48f, 4.2f * d)
        val innerR = min(h * 0.28f, 2.0f * d)
        val dotX = headX.coerceIn(outerR, w - outerR)
        glowPaint.color = MobileUiKit.withAlpha(accentColor, 95)
        canvas.drawCircle(dotX, cy, outerR, glowPaint)
        glowPaint.color = MobileUiKit.blendColors(accentColor, Color.WHITE, 0.55f)
        canvas.drawCircle(dotX, cy, innerR, glowPaint)
    }
}
