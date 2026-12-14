package com.resonance.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 6-Style Studio Hardware Beat-Reactive Visualizer View (60fps Canvas):
 * SPECTRUM | PULSE | SCOPE | MIRROR | RIBBON | VU
 */
class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var style: String = "spectrum"
    var isLight: Boolean = false

    private val smoothBands = FloatArray(32)
    private val peakBands = FloatArray(32)
    private val peakHold = IntArray(32)
    private var smBass = 0f
    private var smSub = 0f
    private var smMid = 0f
    private var smTreble = 0f
    private var smRmsL = 0f
    private var smRmsR = 0f
    private var smKick = 0f
    private var smSnare = 0f
    private var needleL = 0f
    private var needleR = 0f
    private var velL = 0f
    private var velR = 0f

    private data class Shockwave(var r: Float, var alpha: Float, var speed: Float, val hot: Boolean)
    private val waves = mutableListOf<Shockwave>()
    private var lastWaveAt = 0L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.MONOSPACE
        textSize = 24f
    }
    private val path = Path()
    private val rect = RectF()

    fun updateFrame(frame: VizFrame, playing: Boolean) {
        fun follow(cur: Float, target: Float, att: Float, rel: Float): Float =
            if (target > cur) cur + (target - cur) * att else cur * rel

        smSub = follow(smSub, if (playing) frame.sub else 0f, 0.55f, 0.85f)
        smBass = follow(smBass, if (playing) frame.bass else 0f, 0.58f, 0.84f)
        smMid = follow(smMid, if (playing) frame.mid else 0f, 0.48f, 0.86f)
        smTreble = follow(smTreble, if (playing) frame.treble else 0f, 0.55f, 0.83f)
        smRmsL = follow(smRmsL, if (playing) frame.rmsL else 0f, 0.48f, 0.86f)
        smRmsR = follow(smRmsR, if (playing) frame.rmsR else 0f, 0.48f, 0.86f)
        smKick = follow(smKick, if (playing) frame.kick else 0f, 0.78f, 0.80f)
        smSnare = follow(smSnare, if (playing) frame.snare else 0f, 0.78f, 0.78f)

        for (i in 0 until 32) {
            val target = if (playing && frame.bands.size == 16) {
                val pos = (i / 31f) * 15f
                val lo = pos.toInt()
                val hi = min(15, lo + 1)
                val f = pos - lo
                (frame.bands[lo] * (1f - f) + frame.bands[hi] * f).coerceIn(0.03f, 1f)
            } else 0.03f
            val cur = smoothBands[i]
            val next = if (target > cur) cur + (target - cur) * 0.55f else cur * 0.85f
            smoothBands[i] = next
            if (next >= peakBands[i]) {
                peakBands[i] = next
                peakHold[i] = 12
            } else if (peakHold[i] > 0) {
                peakHold[i]--
            } else {
                peakBands[i] = max(0.03f, peakBands[i] - 0.02f)
            }
        }

        val now = System.currentTimeMillis()
        if (playing && frame.kick > 0.40f && now - lastWaveAt > 170L) {
            lastWaveAt = now
            waves.add(Shockwave(0.18f, min(0.95f, 0.55f + frame.kick * 0.45f), 0.02f + frame.kick * 0.015f, frame.kick > 0.62f))
            if (waves.size > 6) waves.removeAt(0)
        }
        val it = waves.iterator()
        while (it.hasNext()) {
            val w = it.next()
            w.r += w.speed
            w.speed *= 0.985f
            w.alpha *= 0.94f
            if (w.alpha < 0.03f || w.r > 1.3f) it.remove()
        }

        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val accent = if (isLight) Color.parseColor("#E04312") else Color.parseColor("#FF4F17")
        val amber = if (isLight) Color.parseColor("#C85A17") else Color.parseColor("#F59E0B")
        val fg = if (isLight) Color.parseColor("#151618") else Color.parseColor("#F1F2F4")
        val sec = if (isLight) Color.parseColor("#585A60") else Color.parseColor("#8E939E")
        val muted = if (isLight) Color.parseColor("#CFCBC0") else Color.parseColor("#2A2D34")
        val green = if (isLight) Color.parseColor("#16A34A") else Color.parseColor("#22C55E")
        val now = System.currentTimeMillis()

        when (style) {
            "pulse" -> drawPulse(canvas, w, h, accent, fg, muted)
            "scope" -> drawScope(canvas, w, h, accent, fg, muted, now)
            "mirror" -> drawMirror(canvas, w, h, accent, fg, muted)
            "ribbon" -> drawRibbon(canvas, w, h, accent, fg, sec, muted, now)
            "vu" -> drawVu(canvas, w, h, accent, fg, sec, muted, green)
            else -> drawSpectrum(canvas, w, h, accent, amber, fg, muted)
        }
    }

    private fun drawSpectrum(canvas: Canvas, w: Float, h: Float, accent: Int, amber: Int, fg: Int, muted: Int) {
        val cols = 24
        val segs = 12
        val gapX = 5f
        val gapY = 4f
        val colW = (w - gapX * (cols - 1)) / cols
        val segH = (h - gapY * (segs - 1)) / segs

        for (c in 0 until cols) {
            val bIdx = min(31, (c * 31) / (cols - 1))
            val lit = (smoothBands[bIdx] * segs).toInt()
            val pkSeg = min(segs - 1, (peakBands[bIdx] * segs).toInt())
            val x = c * (colW + gapX)
            for (s in 0 until segs) {
                val y = h - (s + 1) * segH - s * gapY
                paint.color = when {
                    s < lit -> if (s >= segs - 3) accent else if (s >= segs - 5) amber else fg
                    s == pkSeg && peakBands[bIdx] > 0.08f -> accent
                    else -> muted
                }
                paint.alpha = if (s < lit || (s == pkSeg && peakBands[bIdx] > 0.08f)) 255 else 55
                canvas.drawRect(x, y, x + colW, y + segH, paint)
            }
        }
        paint.alpha = 255
    }

    private fun drawPulse(canvas: Canvas, w: Float, h: Float, accent: Int, fg: Int, muted: Int) {
        val cx = w / 2f
        val cy = h / 2f
        val maxR = min(w, h) * 0.45f
        val baseR = maxR * (0.40f + smSub * 0.12f + smKick * 0.10f)

        strokePaint.color = muted
        strokePaint.strokeWidth = 2f
        strokePaint.alpha = 110
        canvas.drawCircle(cx, cy, maxR * 0.95f, strokePaint)

        for (sw in waves) {
            strokePaint.color = if (sw.hot) accent else fg
            strokePaint.strokeWidth = if (sw.hot) 4f else 2.5f
            strokePaint.alpha = (sw.alpha * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, baseR + sw.r * maxR * 1.1f, strokePaint)
        }

        val rays = 40
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = 4.5f
        for (i in 0 until rays) {
            val mi = if (i < rays / 2) i else rays - 1 - i
            val bIdx = min(31, (mi * 31) / (rays / 2))
            val lvl = smoothBands[bIdx]
            val ang = (i.toDouble() / rays) * PI * 2.0 - PI / 2.0
            val r0 = baseR + 6f
            val r1 = r0 + lvl * maxR * 0.56f
            strokePaint.color = if (lvl > 0.62f || (mi < 5 && smKick > 0.38f)) accent else fg
            strokePaint.alpha = (95 + lvl * 160).toInt().coerceIn(0, 255)
            canvas.drawLine(
                (cx + cos(ang) * r0).toFloat(),
                (cy + sin(ang) * r0).toFloat(),
                (cx + cos(ang) * r1).toFloat(),
                (cy + sin(ang) * r1).toFloat(),
                strokePaint
            )
        }

        paint.color = accent
        paint.alpha = (25 + smKick * 45).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, baseR, paint)
        paint.alpha = 255

        strokePaint.color = if (smKick > 0.35f) accent else fg
        strokePaint.strokeWidth = 3f
        strokePaint.alpha = 255
        canvas.drawCircle(cx, cy, baseR, strokePaint)
    }

    private fun drawScope(canvas: Canvas, w: Float, h: Float, accent: Int, fg: Int, muted: Int, now: Long) {
        strokePaint.color = muted
        strokePaint.strokeWidth = 1.5f
        strokePaint.alpha = 90
        canvas.drawLine(0f, h / 2f, w, h / 2f, strokePaint)
        for (i in 1..7) canvas.drawLine(w * i / 8f, 0f, w * i / 8f, h, strokePaint)

        val phase = now * 0.009
        val ampL = max(0.04f, smRmsL * 0.72f + smKick * 0.42f)
        val ampR = max(0.04f, smRmsR * 0.72f + smSnare * 0.35f + smKick * 0.22f)

        fun trace(color: Int, amp: Float, offset: Double, strokeW: Float) {
            path.reset()
            for (i in 0..72) {
                val u = i / 72f
                val env = sin(u * PI).pow(0.75).toFloat()
                val v = (sin(u * PI * 4.0 + phase + offset) * (0.45f + smSub * 0.8f + smBass * 0.7f) +
                    sin(u * PI * 11.0 - phase * 1.6 + offset) * (smMid * 0.55f) +
                    cos(u * PI * 24.0 + phase * 2.8) * (smTreble * 0.4f + smSnare * 0.4f)).toFloat()
                val y = h / 2f + v * env * amp * (h * 0.27f)
                if (i == 0) path.moveTo(0f, y) else path.lineTo(u * w, y)
            }
            strokePaint.color = color
            strokePaint.strokeWidth = strokeW
            strokePaint.alpha = 240
            canvas.drawPath(path, strokePaint)
        }
        trace(fg, ampL, 0.0, 3.2f)
        trace(accent, ampR, 0.6, 3.8f)
    }

    private fun drawMirror(canvas: Canvas, w: Float, h: Float, accent: Int, fg: Int, muted: Int) {
        val midY = h / 2f
        val cols = 28
        val gap = 5f
        val barW = (w - gap * (cols - 1)) / cols

        strokePaint.color = if (smKick > 0.38f) accent else muted
        strokePaint.strokeWidth = 2f
        strokePaint.alpha = 180
        canvas.drawLine(0f, midY, w, midY, strokePaint)

        for (c in 0 until cols) {
            val dist = abs(c - (cols - 1) / 2f) / ((cols - 1) / 2f)
            val bIdx = min(31, (dist * 31).toInt())
            val lvl = smoothBands[bIdx]
            val pk = peakBands[bIdx]
            val halfH = max(4f, lvl * (h * 0.44f))
            val pkH = max(6f, pk * (h * 0.45f))
            val x = c * (barW + gap)

            paint.color = if ((dist < 0.28f && (smKick > 0.35f || lvl > 0.55f)) || lvl > 0.72f) accent else fg
            paint.alpha = (95 + lvl * 160).toInt().coerceIn(0, 255)
            canvas.drawRect(x, midY - halfH, x + barW, midY - 1.5f, paint)
            canvas.drawRect(x, midY + 1.5f, x + barW, midY + halfH, paint)

            if (pk > 0.08f) {
                paint.color = accent
                paint.alpha = 245
                canvas.drawRect(x, midY - pkH - 3.5f, x + barW, midY - pkH, paint)
                canvas.drawRect(x, midY + pkH, x + barW, midY + pkH + 3.5f, paint)
            }
        }
        paint.alpha = 255
    }

    private fun drawRibbon(canvas: Canvas, w: Float, h: Float, accent: Int, fg: Int, sec: Int, muted: Int, now: Long) {
        fun ribbon(energy: Float, boost: Float, freq: Double, speed: Double, yBase: Float, maxAmp: Float, color: Int, fillAlpha: Int, strokeW: Float) {
            path.reset()
            path.moveTo(0f, h)
            val ph = now * speed
            for (i in 0..56) {
                val u = i / 56f
                val env = sin(u * PI).toFloat()
                val bIdx = min(31, (u * 31).toInt())
                val wave = (sin(u * PI * freq + ph) * 0.55 + cos(u * PI * freq * 1.7 - ph * 1.3) * 0.35).toFloat()
                val amp = (energy * 0.7f + smoothBands[bIdx] * 0.3f + boost) * maxAmp * env
                val y = (yBase - abs(wave) * amp - energy * maxAmp * 0.2f * env).coerceIn(8f, h - 4f)
                path.lineTo(u * w, y)
            }
            path.lineTo(w, h)
            path.close()
            paint.color = color
            paint.alpha = fillAlpha
            canvas.drawPath(path, paint)
            strokePaint.color = color
            strokePaint.strokeWidth = strokeW
            strokePaint.alpha = 240
            canvas.drawPath(path, strokePaint)
        }

        strokePaint.color = muted
        strokePaint.strokeWidth = 1.5f
        canvas.drawLine(0f, h - 22f, w, h - 22f, strokePaint)

        ribbon(smTreble, smSnare * 0.32f, 8.5, 0.008, h - 24f, h * 0.55f, sec, 22, 2.2f)
        ribbon(smMid, smSnare * 0.18f, 5.0, 0.0055, h - 20f, h * 0.68f, fg, 35, 3.0f)
        ribbon(max(smSub, smBass), smKick * 0.40f, 2.8, 0.0038, h - 16f, h * 0.78f, accent, 58, 4.0f)
        paint.alpha = 255
    }

    private fun drawVu(canvas: Canvas, w: Float, h: Float, accent: Int, fg: Int, sec: Int, muted: Int, green: Int) {
        val tL = min(1f, smRmsL * 0.78f + smKick * 0.25f)
        val tR = min(1f, smRmsR * 0.78f + smSnare * 0.22f + smKick * 0.15f)
        velL = velL * 0.62f + (tL - needleL) * 0.34f
        velR = velR * 0.62f + (tR - needleR) * 0.34f
        needleL = (needleL + velL).coerceIn(0f, 1.05f)
        needleR = (needleR + velR).coerceIn(0f, 1.05f)

        fun dial(cx: Float, cy: Float, r: Float, lvl: Float, lbl: String) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            strokePaint.color = muted
            strokePaint.strokeWidth = 3f
            strokePaint.alpha = 200
            canvas.drawArc(rect, 212f, 116f, false, strokePaint)
            strokePaint.color = accent
            strokePaint.strokeWidth = 4.5f
            canvas.drawArc(rect, 298f, 30f, false, strokePaint)

            val nAng = (212.0 + min(1.04f, lvl) * 116.0) * PI / 180.0
            strokePaint.color = if (lvl > 0.75f) accent else fg
            strokePaint.strokeWidth = 3.5f
            canvas.drawLine(cx, cy, (cx + cos(nAng) * (r - 6f)).toFloat(), (cy + sin(nAng) * (r - 6f)).toFloat(), strokePaint)

            paint.color = accent
            paint.alpha = 255
            canvas.drawCircle(cx, cy, 6f, paint)
            textPaint.color = sec
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(lbl, cx, cy - r * 0.35f, textPaint)
        }

        val r = min(w * 0.22f, h * 0.74f)
        val dy = h - 24f
        dial(w * 0.22f, dy, r, needleL, "VU·L")
        dial(w * 0.78f, dy, r, needleR, "VU·R")

        // Center 4-band studio bars (SUB, BASS, MID, HIGH) + Beat LED
        paint.color = if (smKick > 0.38f) accent else muted
        canvas.drawCircle(w / 2f, 18f, 7f, paint)

        val vals = floatArrayOf(smSub, smBass, smMid, smTreble)
        val barW = 18f
        val gap = 12f
        val totalW = 4 * barW + 3 * gap
        val startX = (w - totalW) / 2f
        val topY = 38f
        val maxH = h - 60f
        for (i in 0..3) {
            val bx = startX + i * (barW + gap)
            paint.color = muted
            paint.alpha = 110
            canvas.drawRect(bx, topY, bx + barW, topY + maxH, paint)
            val bh = max(4f, vals[i] * maxH)
            paint.color = if ((i <= 1 && smKick > 0.38f) || vals[i] > 0.72f) accent else if (vals[i] > 0.5f) green else fg
            paint.alpha = 255
            canvas.drawRect(bx, topY + (maxH - bh), bx + barW, topY + maxH, paint)
        }
    }
}
