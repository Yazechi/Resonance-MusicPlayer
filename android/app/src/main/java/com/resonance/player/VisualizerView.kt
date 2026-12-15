package com.resonance.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 6-Style High-DPI Studio Hardware Beat-Reactive Visualizer View (60/90/120Hz dt-independent):
 *   SPECTRUM | PULSE | SCOPE | MIRROR | RIBBON | VU
 *
 * Zero BlurMaskFilter (100% GPU-safe 2-pass luminous glow), zero allocations in onDraw,
 * cached LinearGradients in onSizeChanged, and dedicated compact mode for mini-player strips.
 */
class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var style: String = "spectrum"
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isLight: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildGradients(width.toFloat(), height.toFloat())
                invalidate()
            }
        }

    // Smoothed 32-band spectrum & quadratic-gravity peak holds
    private val smoothBands = FloatArray(32)
    private val peakBands = FloatArray(32)
    private val peakHoldSec = FloatArray(32)
    private val peakVel = FloatArray(32)

    // Real 64-sample PCM oscilloscope with 4-frame phosphor persistence trail
    private val waveTrail = Array(4) { FloatArray(64) }
    private var trailHead = 0
    private var trailTimer = 0f

    // Smoothed telemetry scalars
    private var smSub = 0f
    private var smBass = 0f
    private var smMid = 0f
    private var smTreble = 0f
    private var smHihat = 0f
    private var smRmsL = 0f
    private var smRmsR = 0f
    private var smPeakL = 0f
    private var smPeakR = 0f
    private var smKick = 0f
    private var smSnare = 0f

    // VU ballistic spring-damper state + compact stereo peak hold
    private var needleL = 0f
    private var needleR = 0f
    private var velL = 0f
    private var velR = 0f
    private var vuPeakHoldL = 0f
    private var vuPeakHoldR = 0f
    private var vuPeakTimerL = 0f
    private var vuPeakTimerR = 0f

    // Continuous phase for Ribbon animation (dt-driven)
    private var animTime = 0f

    // Fixed-capacity shockwave pool (zero allocations during playback!)
    private class Shockwave {
        var active = false
        var r = 0f
        var alpha = 0f
        var speed = 0f
        var hot = false
    }
    private val wavePool = Array(6) { Shockwave() }
    private var lastWaveAt = 0L

    // Reusable Paints, Paths & Rects
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
    }
    private val path = Path()
    private val glowPath = Path()
    private val rect = RectF()
    private val vuVals = FloatArray(4)

    // Cached shaders rebuilt in onSizeChanged / theme toggle
    private var mirrorGradTop: LinearGradient? = null
    private var mirrorGradBot: LinearGradient? = null
    private var mirrorHotTop: LinearGradient? = null
    private var mirrorHotBot: LinearGradient? = null
    private var ribbonGradBass: LinearGradient? = null
    private var ribbonGradMid: LinearGradient? = null
    private var ribbonGradHigh: LinearGradient? = null

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    companion object {
        private val SPECTRUM_RULER_LABELS = arrayOf("40", "120", "400", "1.2k", "4k", "12k")
        private val SPECTRUM_RULER_POS = floatArrayOf(0.05f, 0.22f, 0.41f, 0.60f, 0.78f, 0.94f)
        private val VU_DB_FRACS = floatArrayOf(0.0f, 0.24f, 0.42f, 0.56f, 0.67f, 0.74f, 1.0f)
        private val VU_DB_LABELS = arrayOf("-20", "-10", "-7", "-5", "-3", "0", "+3")
        private val VU_BRIDGE_LABELS = arrayOf("SUB", "BAS", "MID", "HI")
    }

    private fun cAccent() = if (isLight) Color.parseColor("#E04312") else Color.parseColor("#FF4F17")
    private fun cAmber() = if (isLight) Color.parseColor("#D97706") else Color.parseColor("#F59E0B")
    private fun cFg() = if (isLight) Color.parseColor("#16171A") else Color.parseColor("#F2F4F8")
    private fun cSec() = if (isLight) Color.parseColor("#585C65") else Color.parseColor("#9298A6")
    private fun cMuted() = if (isLight) Color.parseColor("#D1CDC3") else Color.parseColor("#2A2E37")
    private fun cGreen() = if (isLight) Color.parseColor("#16A34A") else Color.parseColor("#22C55E")

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGradients(w.toFloat(), h.toFloat())
    }

    private fun rebuildGradients(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        val midY = h * 0.5f
        val accent = cAccent()
        val amber = cAmber()
        val fg = cFg()
        val sec = cSec()

        mirrorGradTop = LinearGradient(
            0f, midY, 0f, 0f,
            intArrayOf(MobileUiKit.withAlpha(fg, 120), MobileUiKit.withAlpha(fg, 240), accent),
            floatArrayOf(0f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        mirrorGradBot = LinearGradient(
            0f, midY, 0f, h,
            intArrayOf(MobileUiKit.withAlpha(fg, 120), MobileUiKit.withAlpha(fg, 240), accent),
            floatArrayOf(0f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        mirrorHotTop = LinearGradient(
            0f, midY, 0f, 0f,
            intArrayOf(MobileUiKit.withAlpha(amber, 165), accent, Color.WHITE),
            floatArrayOf(0f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        mirrorHotBot = LinearGradient(
            0f, midY, 0f, h,
            intArrayOf(MobileUiKit.withAlpha(amber, 165), accent, Color.WHITE),
            floatArrayOf(0f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )

        ribbonGradBass = LinearGradient(
            0f, h * 0.12f, 0f, h,
            intArrayOf(MobileUiKit.withAlpha(accent, 115), MobileUiKit.withAlpha(accent, 10)),
            null,
            Shader.TileMode.CLAMP
        )
        ribbonGradMid = LinearGradient(
            0f, h * 0.18f, 0f, h,
            intArrayOf(MobileUiKit.withAlpha(fg, 72), MobileUiKit.withAlpha(fg, 6)),
            null,
            Shader.TileMode.CLAMP
        )
        ribbonGradHigh = LinearGradient(
            0f, h * 0.25f, 0f, h,
            intArrayOf(MobileUiKit.withAlpha(sec, 52), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
    }

    fun updateFrame(frame: VizFrame, playing: Boolean, dtSec: Float = 1f / 60f) {
        val dt = dtSec.coerceIn(0.002f, 0.06f)
        animTime += dt * (if (playing) 1f else 0.25f)
        if (animTime > 10000f) animTime -= 10000f

        fun follow(cur: Float, target: Float, attRate: Float, relRate: Float): Float {
            val rate = if (target > cur) attRate else relRate
            val a = 1f - exp(-dt * rate)
            return cur + (target - cur) * a
        }

        smSub = follow(smSub, if (playing) frame.sub else 0f, 28f, 8.5f)
        smBass = follow(smBass, if (playing) frame.bass else 0f, 30f, 8.5f)
        smMid = follow(smMid, if (playing) frame.mid else 0f, 24f, 7.5f)
        smTreble = follow(smTreble, if (playing) frame.treble else 0f, 28f, 9.5f)
        smHihat = follow(smHihat, if (playing) frame.hihat else 0f, 34f, 11f)
        smRmsL = follow(smRmsL, if (playing) frame.rmsL else 0f, 22f, 7.2f)
        smRmsR = follow(smRmsR, if (playing) frame.rmsR else 0f, 22f, 7.2f)
        smPeakL = follow(smPeakL, if (playing) frame.peakL else 0f, 34f, 9f)
        smPeakR = follow(smPeakR, if (playing) frame.peakR else 0f, 34f, 9f)
        smKick = follow(smKick, if (playing) frame.kick else 0f, 45f, 11f)
        smSnare = follow(smSnare, if (playing) frame.snare else 0f, 45f, 12f)

        // True 32-band spectrum smoothing + quadratic-gravity peak holds
        val bandLen = frame.bands.size
        for (i in 0 until 32) {
            val target = if (playing && bandLen > 0) {
                val raw = if (bandLen == 32) {
                    frame.bands[i]
                } else {
                    val pos = (i / 31f) * (bandLen - 1)
                    val lo = pos.toInt().coerceIn(0, bandLen - 1)
                    val hi = min(bandLen - 1, lo + 1)
                    val f = pos - lo
                    frame.bands[lo] * (1f - f) + frame.bands[hi] * f
                }
                raw.coerceIn(0.02f, 1f)
            } else 0.02f

            val next = follow(smoothBands[i], target, 28f, 8.2f)
            smoothBands[i] = next
            if (next >= peakBands[i]) {
                peakBands[i] = next
                peakHoldSec[i] = 0.22f
                peakVel[i] = 0f
            } else if (peakHoldSec[i] > 0f) {
                peakHoldSec[i] -= dt
            } else {
                peakVel[i] += 1.65f * dt
                peakBands[i] = max(0.02f, peakBands[i] - peakVel[i] * dt)
            }
        }

        // Update 4-frame CRT oscilloscope phosphor trail (~60Hz cadence so 120Hz keeps rich tail)
        trailTimer += dt
        if (trailTimer >= 0.015f) {
            trailTimer = 0f
            trailHead = (trailHead + 1) % waveTrail.size
            val dst = waveTrail[trailHead]
            if (playing && frame.wave.size >= 64) {
                System.arraycopy(frame.wave, 0, dst, 0, 64)
            } else {
                for (i in 0 until 64) dst[i] *= 0.72f
            }
        }

        // VU spring-damper ballistics (dt-independent!)
        val tL = if (playing) min(1.04f, smRmsL * 0.74f + smPeakL * 0.18f + smKick * 0.20f) else 0f
        val tR = if (playing) min(1.04f, smRmsR * 0.74f + smPeakR * 0.18f + smSnare * 0.16f + smKick * 0.12f) else 0f
        val stiffness = 135f
        val damping = 16.5f
        velL += ((tL - needleL) * stiffness - velL * damping) * dt
        velR += ((tR - needleR) * stiffness - velR * damping) * dt
        needleL = (needleL + velL * dt).coerceIn(0f, 1.06f)
        needleR = (needleR + velR * dt).coerceIn(0f, 1.06f)

        // Stereo peak hold for compact VU
        if (needleL >= vuPeakHoldL) { vuPeakHoldL = needleL; vuPeakTimerL = 0.35f }
        else if (vuPeakTimerL > 0f) vuPeakTimerL -= dt
        else vuPeakHoldL = max(0f, vuPeakHoldL - dt * 0.85f)

        if (needleR >= vuPeakHoldR) { vuPeakHoldR = needleR; vuPeakTimerR = 0.35f }
        else if (vuPeakTimerR > 0f) vuPeakTimerR -= dt
        else vuPeakHoldR = max(0f, vuPeakHoldR - dt * 0.85f)

        // Pulse shockwaves (zero allocation pool)
        val now = System.currentTimeMillis()
        if (playing && frame.kick > 0.38f && now - lastWaveAt > 165L) {
            lastWaveAt = now
            var slot = wavePool[0]
            var minAlpha = Float.MAX_VALUE
            for (sw in wavePool) {
                if (!sw.active) {
                    slot = sw
                    break
                }
                if (sw.alpha < minAlpha) {
                    minAlpha = sw.alpha
                    slot = sw
                }
            }
            slot.active = true
            slot.r = 0.16f
            slot.alpha = min(0.95f, 0.56f + frame.kick * 0.44f)
            slot.speed = 0.95f + frame.kick * 0.72f
            slot.hot = frame.kick > 0.58f
        }
        val decayRate = exp(-dt * 3.8f)
        val dragRate = exp(-dt * 0.95f)
        for (sw in wavePool) {
            if (!sw.active) continue
            sw.r += sw.speed * dt
            sw.speed *= dragRate
            sw.alpha *= decayRate
            if (sw.alpha < 0.025f || sw.r > 1.35f) sw.active = false
        }

        if (visibility == VISIBLE) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val compact = h < dp(56f)
        val accent = cAccent()
        val amber = cAmber()
        val fg = cFg()
        val sec = cSec()
        val muted = cMuted()
        val green = cGreen()

        when (style) {
            "pulse" -> drawPulse(canvas, w, h, compact, accent, fg, muted)
            "scope" -> drawScope(canvas, w, h, compact, accent, fg, muted)
            "mirror" -> drawMirror(canvas, w, h, compact, accent, muted)
            "ribbon" -> drawRibbon(canvas, w, h, compact, accent, fg, sec, muted)
            "vu" -> drawVu(canvas, w, h, compact, accent, amber, fg, sec, muted, green)
            else -> drawSpectrum(canvas, w, h, compact, accent, amber, fg, sec, muted)
        }
    }

    // ── 1. SPECTRUM (28×14 rounded LEDs + frequency ruler + glow + gravity peak caps) ─
    private fun drawSpectrum(
        canvas: Canvas,
        w: Float,
        h: Float,
        compact: Boolean,
        accent: Int,
        amber: Int,
        fg: Int,
        sec: Int,
        muted: Int
    ) {
        val cols = if (compact) 20 else 28
        val segs = if (compact) 8 else 14
        val rulerH = if (compact) 0f else dp(16f)
        val plotH = max(dp(12f), h - rulerH)
        val gapX = dp(if (compact) 2.2f else 2.6f)
        val gapY = dp(if (compact) 1.6f else 2.2f)
        val colW = (w - gapX * (cols - 1)) / cols
        val segH = (plotH - gapY * (segs - 1)) / segs
        val corner = min(colW * 0.34f, segH * 0.42f)

        for (c in 0 until cols) {
            val bIdx = min(31, (c * 31) / max(1, cols - 1))
            val lvl = smoothBands[bIdx]
            val lit = (lvl * segs).toInt()
            val pkSeg = min(segs - 1, (peakBands[bIdx] * segs).toInt())
            val x = c * (colW + gapX)

            // Soft 2-pass top glow behind hot column crest
            if (!compact && lit >= segs - 4) {
                val topY = plotH - lit * (segH + gapY)
                paint.color = accent
                paint.alpha = (38 + (lvl * 48f).toInt()).coerceIn(0, 90)
                rect.set(x - dp(1.5f), topY - dp(2f), x + colW + dp(1.5f), topY + segH * 2.4f)
                canvas.drawRoundRect(rect, corner * 1.6f, corner * 1.6f, paint)
            }

            for (s in 0 until segs) {
                val y = plotH - (s + 1) * segH - s * gapY
                val isLit = s < lit
                val isPeak = !isLit && s == pkSeg && peakBands[bIdx] > 0.08f
                paint.color = when {
                    isLit -> when {
                        s >= segs - 3 -> accent
                        s >= segs - 6 -> amber
                        else -> fg
                    }
                    isPeak -> accent
                    else -> muted
                }
                paint.alpha = when {
                    isLit -> 255
                    isPeak -> 240
                    else -> if (isLight) 65 else 42
                }
                rect.set(x, y, x + colW, y + segH)
                canvas.drawRoundRect(rect, corner, corner, paint)
            }
        }
        paint.alpha = 255

        if (!compact) {
            textPaint.color = MobileUiKit.withAlpha(sec, 190)
            textPaint.textSize = sp(8.5f)
            textPaint.textAlign = Paint.Align.CENTER
            val baseY = h - dp(3f)
            for (i in SPECTRUM_RULER_LABELS.indices) {
                canvas.drawText(SPECTRUM_RULER_LABELS[i], w * SPECTRUM_RULER_POS[i], baseY, textPaint)
            }
        }
    }

    // ── 2. PULSE (48 symmetric rays + 24 bezel ticks + glowing bass core + dual-pass shockwaves) ─
    private fun drawPulse(
        canvas: Canvas,
        w: Float,
        h: Float,
        compact: Boolean,
        accent: Int,
        fg: Int,
        muted: Int
    ) {
        val cx = w * 0.5f
        val cy = h * 0.5f

        if (compact) {
            // Sleek horizontal symmetrical pulse wave for compact 34dp mini bar
            val cols = 32
            val gap = dp(2f)
            val barW = (w - gap * (cols - 1)) / cols
            val r = barW * 0.45f
            strokePaint.color = muted
            strokePaint.strokeWidth = dp(1f)
            strokePaint.alpha = 110
            canvas.drawLine(0f, cy, w, cy, strokePaint)
            for (i in 0 until cols) {
                val dist = abs(i - (cols - 1) * 0.5f) / ((cols - 1) * 0.5f)
                val bIdx = min(31, (dist * 31).toInt())
                val lvl = smoothBands[bIdx]
                val halfH = max(dp(2f), lvl * (h * 0.45f) + (1f - dist) * smKick * dp(4f))
                val x = i * (barW + gap)
                val hot = (dist < 0.25f && smKick > 0.3f) || lvl > 0.62f
                paint.color = if (hot) accent else fg
                paint.alpha = (110 + (lvl * 145f).toInt()).coerceIn(0, 255)
                rect.set(x, cy - halfH, x + barW, cy + halfH)
                canvas.drawRoundRect(rect, r, r, paint)
            }
            paint.alpha = 255
            return
        }

        val maxR = min(w, h) * 0.46f
        val baseR = maxR * (0.37f + smSub * 0.11f + smKick * 0.10f)

        // Outer bezel ring + 24 calibrated studio ticks
        strokePaint.color = muted
        strokePaint.strokeWidth = dp(1f)
        strokePaint.alpha = 110
        canvas.drawCircle(cx, cy, maxR * 0.96f, strokePaint)

        for (t in 0 until 24) {
            val ang = (t.toDouble() / 24.0) * PI * 2.0 - PI / 2.0
            val major = (t % 6 == 0)
            val rIn = maxR * (if (major) 0.90f else 0.93f)
            val rOut = maxR * 0.98f
            strokePaint.strokeWidth = dp(if (major) 1.6f else 1.0f)
            strokePaint.alpha = if (major) 170 else 95
            canvas.drawLine(
                (cx + cos(ang) * rIn).toFloat(),
                (cy + sin(ang) * rIn).toFloat(),
                (cx + cos(ang) * rOut).toFloat(),
                (cy + sin(ang) * rOut).toFloat(),
                strokePaint
            )
        }

        // Dual-pass luminous shockwaves
        for (sw in wavePool) {
            if (!sw.active) continue
            val rad = baseR + sw.r * maxR * 0.92f
            val col = if (sw.hot) accent else fg
            // Pass 1: Wide soft glow halo
            strokePaint.color = col
            strokePaint.strokeWidth = dp(if (sw.hot) 5.5f else 3.6f)
            strokePaint.alpha = (sw.alpha * 70f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, rad, strokePaint)
            // Pass 2: Crisp ring core
            strokePaint.strokeWidth = dp(if (sw.hot) 2.0f else 1.4f)
            strokePaint.alpha = (sw.alpha * 245f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, rad, strokePaint)
        }

        // 48 symmetric frequency rays
        val rays = 48
        val halfRays = rays / 2
        val rayW = dp(2.2f)
        for (i in 0 until rays) {
            val mi = if (i < halfRays) i else rays - 1 - i
            val bIdx = min(31, (mi * 31) / max(1, halfRays - 1))
            val lvl = smoothBands[bIdx]
            val ang = (i.toDouble() / rays) * PI * 2.0 - PI / 2.0
            val r0 = baseR + dp(4f)
            val r1 = r0 + lvl * maxR * 0.54f
            val x0 = (cx + cos(ang) * r0).toFloat()
            val y0 = (cy + sin(ang) * r0).toFloat()
            val x1 = (cx + cos(ang) * r1).toFloat()
            val y1 = (cy + sin(ang) * r1).toFloat()
            val hot = lvl > 0.60f || (mi < 6 && smKick > 0.36f)
            val col = if (hot) accent else fg

            if (hot && lvl > 0.45f) {
                strokePaint.color = col
                strokePaint.strokeWidth = rayW * 2.3f
                strokePaint.alpha = (45 + (lvl * 55f).toInt()).coerceIn(0, 110)
                canvas.drawLine(x0, y0, x1, y1, strokePaint)
            }
            strokePaint.color = col
            strokePaint.strokeWidth = rayW
            strokePaint.alpha = (100 + (lvl * 155f).toInt()).coerceIn(0, 255)
            canvas.drawLine(x0, y0, x1, y1, strokePaint)
        }

        // Glowing bass core (2-pass fill + double stroke)
        paint.color = accent
        paint.alpha = (22 + (smSub * 32f + smKick * 48f).toInt()).coerceIn(0, 125)
        canvas.drawCircle(cx, cy, baseR * 1.06f, paint)
        paint.alpha = (30 + (smKick * 55f).toInt()).coerceIn(0, 140)
        canvas.drawCircle(cx, cy, baseR * 0.84f, paint)
        paint.alpha = 255

        strokePaint.color = accent
        strokePaint.strokeWidth = dp(4.5f)
        strokePaint.alpha = (45 + (smKick * 80f).toInt()).coerceIn(0, 145)
        canvas.drawCircle(cx, cy, baseR, strokePaint)

        strokePaint.color = if (smKick > 0.32f) accent else fg
        strokePaint.strokeWidth = dp(1.8f)
        strokePaint.alpha = 255
        canvas.drawCircle(cx, cy, baseR, strokePaint)
    }

    // ── 3. SCOPE (CRT grid + real 64-sample PCM wave + 4-frame phosphor trail + quadratic Bézier + 2-pass beam) ─
    private fun drawScope(
        canvas: Canvas,
        w: Float,
        h: Float,
        compact: Boolean,
        accent: Int,
        fg: Int,
        muted: Int
    ) {
        val midY = h * 0.5f

        // Subtle CRT graticule grid
        strokePaint.color = muted
        strokePaint.strokeWidth = dp(0.8f)
        strokePaint.alpha = if (compact) 60 else 80
        canvas.drawLine(0f, midY, w, midY, strokePaint)
        if (!compact) {
            canvas.drawLine(0f, h * 0.25f, w, h * 0.25f, strokePaint)
            canvas.drawLine(0f, h * 0.75f, w, h * 0.75f, strokePaint)
            for (i in 1..7) {
                canvas.drawLine(w * i / 8f, 0f, w * i / 8f, h, strokePaint)
            }
        }

        val ampScale = h * (if (compact) 0.42f else 0.39f)

        fun buildSmoothWavePath(samples: FloatArray, dst: Path) {
            dst.reset()
            val n = samples.size
            val stepX = w / (n - 1).toFloat()
            var prevX = 0f
            var prevY = midY - samples[0] * ampScale
            dst.moveTo(prevX, prevY)
            for (i in 1 until n) {
                val curX = i * stepX
                val curY = midY - samples[i] * ampScale
                val mx = (prevX + curX) * 0.5f
                val my = (prevY + curY) * 0.5f
                dst.quadTo(prevX, prevY, mx, my)
                prevX = curX
                prevY = curY
            }
            dst.lineTo(prevX, prevY)
        }

        // Draw 3 older phosphor trails oldest -> newest
        val count = waveTrail.size
        for (age in count - 1 downTo 1) {
            val idx = (trailHead - age + count) % count
            buildSmoothWavePath(waveTrail[idx], path)
            val fade = 1f - (age.toFloat() / count.toFloat())
            strokePaint.color = if (age == 1) accent else fg
            strokePaint.strokeWidth = dp(if (compact) 1.2f else 1.6f)
            strokePaint.alpha = (fade * 85f).toInt().coerceIn(14, 110)
            canvas.drawPath(path, strokePaint)
        }

        // Current live real PCM trace — 2-pass luminous CRT beam
        buildSmoothWavePath(waveTrail[trailHead], glowPath)
        val beamCol = if (smKick > 0.35f) accent else MobileUiKit.blendColors(accent, fg, 0.35f)
        // Pass 1: Outer phosphor bloom
        strokePaint.color = accent
        strokePaint.strokeWidth = dp(if (compact) 3.8f else 6.2f)
        strokePaint.alpha = (52 + (smKick * 48f).toInt()).coerceIn(0, 120)
        canvas.drawPath(glowPath, strokePaint)
        // Pass 2: Bright razor core
        strokePaint.color = beamCol
        strokePaint.strokeWidth = dp(if (compact) 1.7f else 2.3f)
        strokePaint.alpha = 255
        canvas.drawPath(glowPath, strokePaint)
    }

    // ── 4. MIRROR (32 cols with cached vertical gradient + rounded tips + glowing peaks) ─
    private fun drawMirror(
        canvas: Canvas,
        w: Float,
        h: Float,
        compact: Boolean,
        accent: Int,
        muted: Int
    ) {
        val midY = h * 0.5f
        val cols = if (compact) 24 else 32
        val gap = dp(if (compact) 2.0f else 2.4f)
        val barW = (w - gap * (cols - 1)) / cols
        val tipR = barW * 0.45f
        val centerGap = dp(1.2f)

        strokePaint.color = if (smKick > 0.35f) accent else muted
        strokePaint.strokeWidth = dp(1f)
        strokePaint.alpha = 165
        canvas.drawLine(0f, midY, w, midY, strokePaint)

        for (c in 0 until cols) {
            val dist = abs(c - (cols - 1) * 0.5f) / ((cols - 1) * 0.5f)
            val bIdx = min(31, (dist * 31f).toInt())
            val lvl = smoothBands[bIdx]
            val pk = peakBands[bIdx]
            val halfH = max(dp(2.5f), lvl * (h * 0.45f))
            val pkH = max(dp(4f), pk * (h * 0.46f))
            val x = c * (barW + gap)
            val hot = (dist < 0.28f && (smKick > 0.34f || lvl > 0.55f)) || lvl > 0.72f

            gradPaint.alpha = (130 + (lvl * 125f).toInt()).coerceIn(0, 255)
            gradPaint.shader = if (hot) mirrorHotTop else mirrorGradTop
            rect.set(x, midY - halfH, x + barW, midY - centerGap)
            canvas.drawRoundRect(rect, tipR, tipR, gradPaint)

            gradPaint.shader = if (hot) mirrorHotBot else mirrorGradBot
            rect.set(x, midY + centerGap, x + barW, midY + halfH)
            canvas.drawRoundRect(rect, tipR, tipR, gradPaint)

            if (!compact && pk > 0.09f) {
                val capH = dp(2.4f)
                // Soft glow pass
                paint.color = accent
                paint.alpha = 70
                rect.set(x - dp(1f), midY - pkH - capH - dp(1f), x + barW + dp(1f), midY - pkH + dp(1f))
                canvas.drawRoundRect(rect, tipR, tipR, paint)
                rect.set(x - dp(1f), midY + pkH - dp(1f), x + barW + dp(1f), midY + pkH + capH + dp(1f))
                canvas.drawRoundRect(rect, tipR, tipR, paint)

                // Crisp peak cap
                paint.color = if (hot) Color.WHITE else accent
                paint.alpha = 245
                rect.set(x, midY - pkH - capH, x + barW, midY - pkH)
                canvas.drawRoundRect(rect, tipR, tipR, paint)
                rect.set(x, midY + pkH, x + barW, midY + pkH + capH)
                canvas.drawRoundRect(rect, tipR, tipR, paint)
            }
        }
        paint.alpha = 255
        gradPaint.alpha = 255
    }

    // ── 5. RIBBON (3 smooth layered quadratic-Bézier ribbons + cached gradient fills + 2-pass glowing crests) ─
    private fun drawRibbon(
        canvas: Canvas,
        w: Float,
        h: Float,
        compact: Boolean,
        accent: Int,
        fg: Int,
        sec: Int,
        muted: Int
    ) {
        val baseOff = if (compact) dp(3f) else dp(12f)
        strokePaint.color = muted
        strokePaint.strokeWidth = dp(1f)
        strokePaint.alpha = 95
        canvas.drawLine(0f, h - baseOff, w, h - baseOff, strokePaint)

        fun drawLayer(
            energy: Float,
            boost: Float,
            freq: Double,
            speed: Double,
            yBase: Float,
            maxAmp: Float,
            crestColor: Int,
            fillGrad: LinearGradient?,
            strokeW: Float
        ) {
            val steps = 40
            val ph = animTime * speed
            path.reset()
            glowPath.reset()

            var prevX = 0f
            var prevY = yBase
            path.moveTo(0f, h)
            path.lineTo(0f, yBase)
            glowPath.moveTo(0f, yBase)

            for (i in 1..steps) {
                val u = i / steps.toFloat()
                val env = sin(u * PI).toFloat()
                val bIdx = min(31, (u * 31f).toInt())
                val wave = (sin(u * PI * freq + ph) * 0.55 + cos(u * PI * freq * 1.65 - ph * 1.25) * 0.35).toFloat()
                val amp = (energy * 0.68f + smoothBands[bIdx] * 0.32f + boost) * maxAmp * env
                val y = (yBase - abs(wave) * amp - energy * maxAmp * 0.22f * env).coerceIn(dp(3f), h - dp(2f))
                val x = u * w
                val mx = (prevX + x) * 0.5f
                val my = (prevY + y) * 0.5f
                path.quadTo(prevX, prevY, mx, my)
                glowPath.quadTo(prevX, prevY, mx, my)
                prevX = x
                prevY = y
            }
            path.lineTo(w, prevY)
            path.lineTo(w, h)
            path.close()
            glowPath.lineTo(w, prevY)

            if (fillGrad != null) {
                gradPaint.shader = fillGrad
                gradPaint.alpha = 255
                canvas.drawPath(path, gradPaint)
            }

            // 2-pass glowing ribbon crest
            strokePaint.color = crestColor
            strokePaint.strokeWidth = strokeW * 2.5f
            strokePaint.alpha = 52
            canvas.drawPath(glowPath, strokePaint)

            strokePaint.strokeWidth = strokeW
            strokePaint.alpha = 245
            canvas.drawPath(glowPath, strokePaint)
        }

        drawLayer(smTreble, smSnare * 0.30f, 8.2, 4.8, h - baseOff - dp(2f), h * 0.55f, sec, ribbonGradHigh, dp(1.2f))
        drawLayer(smMid, smSnare * 0.18f, 4.8, 3.3, h - baseOff, h * 0.68f, fg, ribbonGradMid, dp(1.6f))
        drawLayer(max(smSub, smBass), smKick * 0.38f, 2.7, 2.2, h - baseOff + dp(2f), h * 0.80f, accent, ribbonGradBass, dp(2.2f))
    }

    // ── 6. VU (ANSI calibrated arcs -20..+3 + shadowed ballistic needles + 4-col center LED bridge; compact stereo LED bars!) ─
    private fun drawVu(
        canvas: Canvas,
        w: Float,
        h: Float,
        compact: Boolean,
        accent: Int,
        amber: Int,
        fg: Int,
        sec: Int,
        muted: Int,
        green: Int
    ) {
        if (compact) {
            // Twin horizontal stereo LED VU meters (L top, R bottom) with overload zone & peak markers
            val segs = 22
            val labelW = dp(16f)
            val gapX = dp(2f)
            val barAreaW = max(dp(40f), w - labelW - dp(4f))
            val segW = (barAreaW - gapX * (segs - 1)) / segs
            val rowH = (h - dp(8f)) * 0.5f
            val r = dp(1.6f)

            textPaint.textSize = sp(8.5f)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = sec

            fun drawStereoRow(y: Float, lvl: Float, pk: Float, lbl: String) {
                canvas.drawText(lbl, dp(2f), y + rowH * 0.78f, textPaint)
                val lit = (min(1f, lvl) * segs).toInt()
                val pkIdx = min(segs - 1, (min(1f, pk) * segs).toInt())
                for (s in 0 until segs) {
                    val x = labelW + s * (segW + gapX)
                    val isLit = s < lit
                    val isPk = !isLit && s == pkIdx && pk > 0.06f
                    val col = when {
                        s >= segs - 4 -> accent
                        s >= segs - 8 -> amber
                        else -> green
                    }
                    paint.color = if (isLit || isPk) col else muted
                    paint.alpha = when {
                        isLit -> 255
                        isPk -> 230
                        else -> if (isLight) 65 else 42
                    }
                    rect.set(x, y, x + segW, y + rowH)
                    canvas.drawRoundRect(rect, r, r, paint)
                }
            }

            drawStereoRow(dp(2f), needleL, vuPeakHoldL, "L")
            drawStereoRow(dp(6f) + rowH, needleR, vuPeakHoldR, "R")
            paint.alpha = 255
            return
        }

        val r = min(w * 0.19f, h * 0.66f)
        val dy = h - dp(18f)
        val startDeg = 212f
        val sweepDeg = 116f

        fun drawDial(cx: Float, cy: Float, radius: Float, lvl: Float, lbl: String) {
            rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
            // Base scale arc (-20 to 0 dB)
            strokePaint.color = muted
            strokePaint.strokeWidth = dp(2.2f)
            strokePaint.alpha = 185
            canvas.drawArc(rect, startDeg, sweepDeg * 0.74f, false, strokePaint)

            // Red overload zone (0 to +3 dB) with 2-pass glow
            strokePaint.color = accent
            strokePaint.strokeWidth = dp(5.5f)
            strokePaint.alpha = 55
            canvas.drawArc(rect, startDeg + sweepDeg * 0.74f, sweepDeg * 0.26f, false, strokePaint)
            strokePaint.strokeWidth = dp(2.8f)
            strokePaint.alpha = 245
            canvas.drawArc(rect, startDeg + sweepDeg * 0.74f, sweepDeg * 0.26f, false, strokePaint)

            // ANSI dB ticks: -20, -10, -7, -5, -3, 0, +3
            textPaint.textSize = sp(7.5f)
            textPaint.textAlign = Paint.Align.CENTER
            for (i in VU_DB_FRACS.indices) {
                val frac = VU_DB_FRACS[i]
                val ang = (startDeg + frac * sweepDeg) * PI / 180.0
                val overload = frac >= 0.74f
                strokePaint.color = if (overload) accent else sec
                strokePaint.strokeWidth = dp(if (frac == 0.74f || frac == 0f || frac == 1f) 1.5f else 1.0f)
                strokePaint.alpha = if (overload) 235 else 170
                val rIn = radius - dp(5f)
                val rOut = radius + dp(2f)
                canvas.drawLine(
                    (cx + cos(ang) * rIn).toFloat(),
                    (cy + sin(ang) * rIn).toFloat(),
                    (cx + cos(ang) * rOut).toFloat(),
                    (cy + sin(ang) * rOut).toFloat(),
                    strokePaint
                )
                if (i == 0 || i == 1 || i == 3 || i == 5 || i == 6) {
                    val rTxt = radius - dp(12f)
                    textPaint.color = if (overload) accent else sec
                    canvas.drawText(
                        VU_DB_LABELS[i],
                        (cx + cos(ang) * rTxt).toFloat(),
                        (cy + sin(ang) * rTxt).toFloat() + dp(3f),
                        textPaint
                    )
                }
            }

            // Shadowed ballistic needle
            val clamped = min(1.04f, max(0f, lvl))
            val nAng = (startDeg + clamped * sweepDeg) * PI / 180.0
            val tipX = (cx + cos(nAng) * (radius - dp(3f))).toFloat()
            val tipY = (cy + sin(nAng) * (radius - dp(3f))).toFloat()
            // Subtle drop shadow
            strokePaint.color = Color.BLACK
            strokePaint.strokeWidth = dp(3.0f)
            strokePaint.alpha = 70
            canvas.drawLine(cx + dp(1.5f), cy + dp(2f), tipX + dp(1.5f), tipY + dp(2f), strokePaint)
            // Needle glow if in red zone
            if (clamped > 0.74f) {
                strokePaint.color = accent
                strokePaint.strokeWidth = dp(4.5f)
                strokePaint.alpha = 75
                canvas.drawLine(cx, cy, tipX, tipY, strokePaint)
            }
            // Crisp needle
            strokePaint.color = if (clamped > 0.74f) accent else fg
            strokePaint.strokeWidth = dp(2.0f)
            strokePaint.alpha = 255
            canvas.drawLine(cx, cy, tipX, tipY, strokePaint)

            // Pivot jewel
            paint.color = accent
            paint.alpha = 255
            canvas.drawCircle(cx, cy, dp(4f), paint)
            paint.color = fg
            canvas.drawCircle(cx, cy, dp(1.6f), paint)

            textPaint.color = sec
            textPaint.textSize = sp(9.5f)
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(lbl, cx, cy - radius * 0.34f, textPaint)
        }

        drawDial(w * 0.21f, dy, r, needleL, "VU·L")
        drawDial(w * 0.79f, dy, r, needleR, "VU·R")

        // Live Beat LED at top center (2-pass halo)
        val ledY = dp(10f)
        if (smKick > 0.36f) {
            paint.color = accent
            paint.alpha = (55 + (smKick * 80f).toInt()).coerceIn(0, 145)
            canvas.drawCircle(w * 0.5f, ledY, dp(7.5f), paint)
        }
        paint.color = if (smKick > 0.36f) accent else muted
        paint.alpha = 255
        canvas.drawCircle(w * 0.5f, ledY, dp(3.6f), paint)

        // Center 4-column studio LED bridge (SUB / BAS / MID / HI)
        vuVals[0] = smSub
        vuVals[1] = smBass
        vuVals[2] = smMid
        vuVals[3] = smTreble
        val bridgeScale = if (w < dp(330f)) (w / dp(330f)).coerceIn(0.72f, 1f) else 1f
        val barW = dp(11f) * bridgeScale
        val gap = dp(7f) * bridgeScale
        val totalW = 4 * barW + 3 * gap
        val startX = (w - totalW) * 0.5f
        val topY = dp(24f)
        val botY = h - dp(16f)
        val segs = 10
        val segGap = dp(2f)
        val segH = max(dp(2f), (botY - topY - segGap * (segs - 1)) / segs)
        val segR = dp(1.4f)

        textPaint.textSize = sp(7.5f)
        textPaint.textAlign = Paint.Align.CENTER

        for (i in 0..3) {
            val bx = startX + i * (barW + gap)
            val lit = (vuVals[i] * segs).toInt()
            for (s in 0 until segs) {
                val sy = botY - (s + 1) * segH - s * segGap
                val isLit = s < lit
                paint.color = when {
                    !isLit -> muted
                    s >= segs - 2 || (i <= 1 && smKick > 0.42f && s >= segs - 4) -> accent
                    s >= segs - 4 -> amber
                    else -> green
                }
                paint.alpha = if (isLit) 255 else (if (isLight) 65 else 42)
                rect.set(bx, sy, bx + barW, sy + segH)
                canvas.drawRoundRect(rect, segR, segR, paint)
            }
            textPaint.color = sec
            canvas.drawText(VU_BRIDGE_LABELS[i], bx + barW * 0.5f, h - dp(3f), textPaint)
        }
        paint.alpha = 255
    }
}
