package com.resonance.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlin.math.min

/**
 * Clean native Canvas vector icons & mobile UI craft helpers for Resonance Android.
 * Eliminates raw Unicode glyphs and stock grey AlertDialogs in favor of crisp vector icons,
 * spring press physics, rounded image masks, and styled Material bottom sheets.
 */
object MobileUiKit {

    enum class Icon {
        HOME,
        LIBRARY,
        INSIGHTS,
        AI,
        SEARCH,
        CHEVRON_DOWN,
        BACK,
        PLAY,
        PAUSE,
        NEXT,
        PREV,
        SHUFFLE,
        REPEAT,
        REPEAT_ONE,
        HEART_FILLED,
        HEART_OUTLINE,
        MORE_VERT,
        DRAG_HANDLE,
        STUDIO_SLIDERS,
        PLAY_NEXT,
        ADD_QUEUE,
        ADD_PLAYLIST,
        RADIO,
        REMOVE,
        CLOSE,
        WAVEFORM,
        THEME_SUN,
        THEME_MOON,
        KEY,
        VISUALIZER,
        LYRICS_SEARCH,
        LINK,
        DOWNLOAD,
        BOOK,
        CARD,
        ATMOSPHERE,
        CUE,
        FOLDER,
        SETTINGS
    }

    class VectorIconDrawable(
        private val icon: Icon,
        var color: Int,
        private val sizePx: Int
    ) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()
        private val rect = RectF()

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat().coerceAtLeast(1f)
            val h = b.height().toFloat().coerceAtLeast(1f)
            val s = min(w, h)
            val ox = b.left + (w - s) / 2f
            val oy = b.top + (h - s) / 2f

            fillPaint.color = color
            strokePaint.color = color
            strokePaint.strokeWidth = s * 0.085f

            fun x(u: Float) = ox + u * s
            fun y(v: Float) = oy + v * s

            canvas.save()
            when (icon) {
                Icon.HOME -> {
                    path.reset()
                    path.moveTo(x(0.16f), y(0.47f))
                    path.lineTo(x(0.50f), y(0.16f))
                    path.lineTo(x(0.84f), y(0.47f))
                    path.lineTo(x(0.84f), y(0.84f))
                    path.lineTo(x(0.60f), y(0.84f))
                    path.lineTo(x(0.60f), y(0.58f))
                    path.lineTo(x(0.40f), y(0.58f))
                    path.lineTo(x(0.40f), y(0.84f))
                    path.lineTo(x(0.16f), y(0.84f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Icon.LIBRARY -> {
                    strokePaint.strokeWidth = s * 0.085f
                    rect.set(x(0.24f), y(0.18f), x(0.84f), y(0.76f))
                    canvas.drawRoundRect(rect, s * 0.10f, s * 0.10f, strokePaint)
                    path.reset()
                    path.moveTo(x(0.14f), y(0.32f))
                    path.lineTo(x(0.14f), y(0.82f))
                    path.quadTo(x(0.14f), y(0.88f), x(0.20f), y(0.88f))
                    path.lineTo(x(0.70f), y(0.88f))
                    canvas.drawPath(path, strokePaint)
                    // small music note inside
                    canvas.drawCircle(x(0.48f), y(0.58f), s * 0.065f, fillPaint)
                    canvas.drawLine(x(0.54f), y(0.58f), x(0.54f), y(0.34f), strokePaint)
                    canvas.drawLine(x(0.54f), y(0.34f), x(0.66f), y(0.38f), strokePaint)
                }
                Icon.INSIGHTS -> {
                    val r = s * 0.05f
                    rect.set(x(0.16f), y(0.54f), x(0.32f), y(0.84f))
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                    rect.set(x(0.42f), y(0.22f), x(0.58f), y(0.84f))
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                    rect.set(x(0.68f), y(0.38f), x(0.84f), y(0.84f))
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                }
                Icon.AI -> {
                    // 4-point crisp sparkle + small companion star
                    path.reset()
                    path.moveTo(x(0.46f), y(0.12f))
                    path.quadTo(x(0.49f), y(0.46f), x(0.82f), y(0.50f))
                    path.quadTo(x(0.49f), y(0.54f), x(0.46f), y(0.88f))
                    path.quadTo(x(0.43f), y(0.54f), x(0.10f), y(0.50f))
                    path.quadTo(x(0.43f), y(0.46f), x(0.46f), y(0.12f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                    canvas.drawCircle(x(0.80f), y(0.22f), s * 0.07f, fillPaint)
                }
                Icon.SEARCH -> {
                    strokePaint.strokeWidth = s * 0.09f
                    canvas.drawCircle(x(0.45f), y(0.45f), s * 0.25f, strokePaint)
                    canvas.drawLine(x(0.64f), y(0.64f), x(0.84f), y(0.84f), strokePaint)
                }
                Icon.CHEVRON_DOWN -> {
                    strokePaint.strokeWidth = s * 0.095f
                    path.reset()
                    path.moveTo(x(0.22f), y(0.38f))
                    path.lineTo(x(0.50f), y(0.66f))
                    path.lineTo(x(0.78f), y(0.38f))
                    canvas.drawPath(path, strokePaint)
                }
                Icon.BACK -> {
                    strokePaint.strokeWidth = s * 0.095f
                    path.reset()
                    path.moveTo(x(0.60f), y(0.22f))
                    path.lineTo(x(0.32f), y(0.50f))
                    path.lineTo(x(0.60f), y(0.78f))
                    canvas.drawPath(path, strokePaint)
                }
                Icon.PLAY -> {
                    path.reset()
                    path.moveTo(x(0.30f), y(0.20f))
                    path.lineTo(x(0.80f), y(0.50f))
                    path.lineTo(x(0.30f), y(0.80f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Icon.PAUSE -> {
                    val r = s * 0.06f
                    rect.set(x(0.26f), y(0.22f), x(0.43f), y(0.78f))
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                    rect.set(x(0.57f), y(0.22f), x(0.74f), y(0.78f))
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                }
                Icon.NEXT -> {
                    path.reset()
                    path.moveTo(x(0.20f), y(0.24f))
                    path.lineTo(x(0.62f), y(0.50f))
                    path.lineTo(x(0.20f), y(0.76f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                    rect.set(x(0.68f), y(0.24f), x(0.80f), y(0.76f))
                    canvas.drawRoundRect(rect, s * 0.04f, s * 0.04f, fillPaint)
                }
                Icon.PREV -> {
                    rect.set(x(0.20f), y(0.24f), x(0.32f), y(0.76f))
                    canvas.drawRoundRect(rect, s * 0.04f, s * 0.04f, fillPaint)
                    path.reset()
                    path.moveTo(x(0.80f), y(0.24f))
                    path.lineTo(x(0.38f), y(0.50f))
                    path.lineTo(x(0.80f), y(0.76f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Icon.SHUFFLE -> {
                    strokePaint.strokeWidth = s * 0.085f
                    path.reset()
                    path.moveTo(x(0.16f), y(0.30f))
                    path.lineTo(x(0.36f), y(0.30f))
                    path.lineTo(x(0.64f), y(0.70f))
                    path.lineTo(x(0.82f), y(0.70f))
                    canvas.drawPath(path, strokePaint)
                    path.reset()
                    path.moveTo(x(0.16f), y(0.70f))
                    path.lineTo(x(0.36f), y(0.70f))
                    path.lineTo(x(0.64f), y(0.30f))
                    path.lineTo(x(0.82f), y(0.30f))
                    canvas.drawPath(path, strokePaint)
                    // arrowheads
                    canvas.drawLine(x(0.72f), y(0.20f), x(0.84f), y(0.30f), strokePaint)
                    canvas.drawLine(x(0.72f), y(0.40f), x(0.84f), y(0.30f), strokePaint)
                    canvas.drawLine(x(0.72f), y(0.60f), x(0.84f), y(0.70f), strokePaint)
                    canvas.drawLine(x(0.72f), y(0.80f), x(0.84f), y(0.70f), strokePaint)
                }
                Icon.REPEAT, Icon.REPEAT_ONE -> {
                    strokePaint.strokeWidth = s * 0.085f
                    path.reset()
                    path.moveTo(x(0.20f), y(0.44f))
                    path.lineTo(x(0.20f), y(0.32f))
                    path.quadTo(x(0.20f), y(0.24f), x(0.30f), y(0.24f))
                    path.lineTo(x(0.76f), y(0.24f))
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(x(0.66f), y(0.15f), x(0.78f), y(0.24f), strokePaint)
                    canvas.drawLine(x(0.66f), y(0.33f), x(0.78f), y(0.24f), strokePaint)

                    path.reset()
                    path.moveTo(x(0.80f), y(0.56f))
                    path.lineTo(x(0.80f), y(0.68f))
                    path.quadTo(x(0.80f), y(0.76f), x(0.70f), y(0.76f))
                    path.lineTo(x(0.24f), y(0.76f))
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(x(0.34f), y(0.67f), x(0.22f), y(0.76f), strokePaint)
                    canvas.drawLine(x(0.34f), y(0.85f), x(0.22f), y(0.76f), strokePaint)

                    if (icon == Icon.REPEAT_ONE) {
                        canvas.drawCircle(x(0.50f), y(0.50f), s * 0.09f, fillPaint)
                    }
                }
                Icon.HEART_FILLED, Icon.HEART_OUTLINE -> {
                    path.reset()
                    path.moveTo(x(0.50f), y(0.82f))
                    path.cubicTo(x(0.14f), y(0.56f), x(0.14f), y(0.24f), x(0.34f), y(0.22f))
                    path.cubicTo(x(0.44f), y(0.21f), x(0.49f), y(0.29f), x(0.50f), y(0.34f))
                    path.cubicTo(x(0.51f), y(0.29f), x(0.56f), y(0.21f), x(0.66f), y(0.22f))
                    path.cubicTo(x(0.86f), y(0.24f), x(0.86f), y(0.56f), x(0.50f), y(0.82f))
                    path.close()
                    if (icon == Icon.HEART_FILLED) {
                        canvas.drawPath(path, fillPaint)
                    } else {
                        strokePaint.strokeWidth = s * 0.085f
                        canvas.drawPath(path, strokePaint)
                    }
                }
                Icon.MORE_VERT -> {
                    val r = s * 0.075f
                    canvas.drawCircle(x(0.50f), y(0.24f), r, fillPaint)
                    canvas.drawCircle(x(0.50f), y(0.50f), r, fillPaint)
                    canvas.drawCircle(x(0.50f), y(0.76f), r, fillPaint)
                }
                Icon.DRAG_HANDLE -> {
                    strokePaint.strokeWidth = s * 0.085f
                    canvas.drawLine(x(0.20f), y(0.36f), x(0.80f), y(0.36f), strokePaint)
                    canvas.drawLine(x(0.20f), y(0.54f), x(0.80f), y(0.54f), strokePaint)
                    canvas.drawLine(x(0.20f), y(0.72f), x(0.80f), y(0.72f), strokePaint)
                }
                Icon.STUDIO_SLIDERS -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.18f), y(0.28f), x(0.82f), y(0.28f), strokePaint)
                    canvas.drawLine(x(0.18f), y(0.50f), x(0.82f), y(0.50f), strokePaint)
                    canvas.drawLine(x(0.18f), y(0.72f), x(0.82f), y(0.72f), strokePaint)
                    canvas.drawCircle(x(0.34f), y(0.28f), s * 0.085f, fillPaint)
                    canvas.drawCircle(x(0.66f), y(0.50f), s * 0.085f, fillPaint)
                    canvas.drawCircle(x(0.42f), y(0.72f), s * 0.085f, fillPaint)
                }
                Icon.PLAY_NEXT -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.16f), y(0.28f), x(0.78f), y(0.28f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.50f), x(0.52f), y(0.50f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.72f), x(0.52f), y(0.72f), strokePaint)
                    path.reset()
                    path.moveTo(x(0.62f), y(0.46f))
                    path.lineTo(x(0.86f), y(0.62f))
                    path.lineTo(x(0.62f), y(0.78f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Icon.ADD_QUEUE -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.16f), y(0.28f), x(0.76f), y(0.28f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.50f), x(0.76f), y(0.50f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.72f), x(0.48f), y(0.72f), strokePaint)
                    canvas.drawLine(x(0.72f), y(0.58f), x(0.72f), y(0.86f), strokePaint)
                    canvas.drawLine(x(0.58f), y(0.72f), x(0.86f), y(0.72f), strokePaint)
                }
                Icon.ADD_PLAYLIST -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.16f), y(0.30f), x(0.66f), y(0.30f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.52f), x(0.66f), y(0.52f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.74f), x(0.48f), y(0.74f), strokePaint)
                    canvas.drawLine(x(0.74f), y(0.56f), x(0.74f), y(0.84f), strokePaint)
                    canvas.drawLine(x(0.60f), y(0.70f), x(0.88f), y(0.70f), strokePaint)
                }
                Icon.RADIO -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawCircle(x(0.50f), y(0.50f), s * 0.10f, fillPaint)
                    rect.set(x(0.28f), y(0.28f), x(0.72f), y(0.72f))
                    canvas.drawArc(rect, -45f, 90f, false, strokePaint)
                    canvas.drawArc(rect, 135f, 90f, false, strokePaint)
                    rect.set(x(0.14f), y(0.14f), x(0.86f), y(0.86f))
                    canvas.drawArc(rect, -45f, 90f, false, strokePaint)
                    canvas.drawArc(rect, 135f, 90f, false, strokePaint)
                }
                Icon.REMOVE -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.22f), y(0.28f), x(0.78f), y(0.28f), strokePaint)
                    canvas.drawLine(x(0.40f), y(0.18f), x(0.60f), y(0.18f), strokePaint)
                    rect.set(x(0.28f), y(0.28f), x(0.72f), y(0.82f))
                    canvas.drawRoundRect(rect, s * 0.06f, s * 0.06f, strokePaint)
                }
                Icon.CLOSE -> {
                    strokePaint.strokeWidth = s * 0.09f
                    canvas.drawLine(x(0.24f), y(0.24f), x(0.76f), y(0.76f), strokePaint)
                    canvas.drawLine(x(0.76f), y(0.24f), x(0.24f), y(0.76f), strokePaint)
                }
                Icon.WAVEFORM -> {
                    val heights = floatArrayOf(0.28f, 0.56f, 0.78f, 0.46f, 0.26f)
                    val bw = s * 0.10f
                    val gap = s * 0.07f
                    val total = heights.size * bw + (heights.size - 1) * gap
                    val sx = ox + (s - total) / 2f
                    for (i in heights.indices) {
                        val bh = s * heights[i]
                        val bx = sx + i * (bw + gap)
                        val by = oy + (s - bh) / 2f
                        rect.set(bx, by, bx + bw, by + bh)
                        canvas.drawRoundRect(rect, bw / 2f, bw / 2f, fillPaint)
                    }
                }
                Icon.THEME_SUN -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawCircle(x(0.50f), y(0.50f), s * 0.18f, strokePaint)
                    val rays = arrayOf(
                        floatArrayOf(0.50f, 0.14f, 0.50f, 0.24f),
                        floatArrayOf(0.50f, 0.76f, 0.50f, 0.86f),
                        floatArrayOf(0.14f, 0.50f, 0.24f, 0.50f),
                        floatArrayOf(0.76f, 0.50f, 0.86f, 0.50f),
                        floatArrayOf(0.24f, 0.24f, 0.31f, 0.31f),
                        floatArrayOf(0.69f, 0.69f, 0.76f, 0.76f),
                        floatArrayOf(0.76f, 0.24f, 0.69f, 0.31f),
                        floatArrayOf(0.31f, 0.69f, 0.24f, 0.76f)
                    )
                    for (r in rays) canvas.drawLine(x(r[0]), y(r[1]), x(r[2]), y(r[3]), strokePaint)
                }
                Icon.THEME_MOON -> {
                    strokePaint.strokeWidth = s * 0.085f
                    path.reset()
                    path.moveTo(x(0.62f), y(0.20f))
                    path.cubicTo(x(0.30f), y(0.20f), x(0.20f), y(0.54f), x(0.38f), y(0.74f))
                    path.cubicTo(x(0.54f), y(0.90f), x(0.80f), y(0.80f), x(0.82f), y(0.62f))
                    path.cubicTo(x(0.64f), y(0.68f), x(0.46f), y(0.50f), x(0.62f), y(0.20f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Icon.KEY -> {
                    strokePaint.strokeWidth = s * 0.085f
                    canvas.drawCircle(x(0.34f), y(0.50f), s * 0.16f, strokePaint)
                    canvas.drawLine(x(0.50f), y(0.50f), x(0.84f), y(0.50f), strokePaint)
                    canvas.drawLine(x(0.72f), y(0.50f), x(0.72f), y(0.64f), strokePaint)
                    canvas.drawLine(x(0.84f), y(0.50f), x(0.84f), y(0.62f), strokePaint)
                }
                Icon.VISUALIZER -> {
                    val heights = floatArrayOf(0.34f, 0.76f, 0.50f, 0.86f, 0.42f)
                    val bw = s * 0.10f
                    val gap = s * 0.07f
                    val total = heights.size * bw + (heights.size - 1) * gap
                    val sx = ox + (s - total) / 2f
                    for (i in heights.indices) {
                        val bh = s * heights[i]
                        val bx = sx + i * (bw + gap)
                        val by = oy + s * 0.88f - bh
                        rect.set(bx, by, bx + bw, oy + s * 0.88f)
                        canvas.drawRoundRect(rect, bw / 2f, bw / 2f, fillPaint)
                    }
                }
                Icon.LYRICS_SEARCH -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.16f), y(0.26f), x(0.68f), y(0.26f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.48f), x(0.50f), y(0.48f), strokePaint)
                    canvas.drawLine(x(0.16f), y(0.70f), x(0.42f), y(0.70f), strokePaint)
                    canvas.drawCircle(x(0.68f), y(0.64f), s * 0.14f, strokePaint)
                    canvas.drawLine(x(0.78f), y(0.74f), x(0.88f), y(0.84f), strokePaint)
                }
                Icon.LINK -> {
                    strokePaint.strokeWidth = s * 0.085f
                    rect.set(x(0.14f), y(0.38f), x(0.54f), y(0.64f))
                    canvas.drawRoundRect(rect, s * 0.13f, s * 0.13f, strokePaint)
                    rect.set(x(0.46f), y(0.36f), x(0.86f), y(0.62f))
                    canvas.drawRoundRect(rect, s * 0.13f, s * 0.13f, strokePaint)
                    canvas.drawLine(x(0.38f), y(0.50f), x(0.62f), y(0.50f), strokePaint)
                }
                Icon.DOWNLOAD -> {
                    strokePaint.strokeWidth = s * 0.085f
                    canvas.drawLine(x(0.50f), y(0.18f), x(0.50f), y(0.66f), strokePaint)
                    canvas.drawLine(x(0.32f), y(0.50f), x(0.50f), y(0.68f), strokePaint)
                    canvas.drawLine(x(0.68f), y(0.50f), x(0.50f), y(0.68f), strokePaint)
                    canvas.drawLine(x(0.22f), y(0.82f), x(0.78f), y(0.82f), strokePaint)
                }
                Icon.BOOK -> {
                    strokePaint.strokeWidth = s * 0.08f
                    rect.set(x(0.18f), y(0.20f), x(0.50f), y(0.80f))
                    canvas.drawRoundRect(rect, s * 0.06f, s * 0.06f, strokePaint)
                    rect.set(x(0.50f), y(0.20f), x(0.82f), y(0.80f))
                    canvas.drawRoundRect(rect, s * 0.06f, s * 0.06f, strokePaint)
                }
                Icon.CARD -> {
                    strokePaint.strokeWidth = s * 0.08f
                    rect.set(x(0.18f), y(0.16f), x(0.82f), y(0.84f))
                    canvas.drawRoundRect(rect, s * 0.10f, s * 0.10f, strokePaint)
                    canvas.drawLine(x(0.30f), y(0.38f), x(0.70f), y(0.38f), strokePaint)
                    canvas.drawLine(x(0.30f), y(0.54f), x(0.62f), y(0.54f), strokePaint)
                    canvas.drawLine(x(0.30f), y(0.70f), x(0.52f), y(0.70f), strokePaint)
                }
                Icon.ATMOSPHERE -> {
                    strokePaint.strokeWidth = s * 0.08f
                    path.reset()
                    path.moveTo(x(0.24f), y(0.62f))
                    path.cubicTo(x(0.14f), y(0.62f), x(0.14f), y(0.42f), x(0.28f), y(0.40f))
                    path.cubicTo(x(0.32f), y(0.22f), x(0.60f), y(0.20f), x(0.66f), y(0.38f))
                    path.cubicTo(x(0.84f), y(0.38f), x(0.86f), y(0.62f), x(0.72f), y(0.62f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(x(0.34f), y(0.72f), x(0.30f), y(0.84f), strokePaint)
                    canvas.drawLine(x(0.52f), y(0.72f), x(0.48f), y(0.84f), strokePaint)
                    canvas.drawLine(x(0.70f), y(0.72f), x(0.66f), y(0.84f), strokePaint)
                }
                Icon.CUE -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawLine(x(0.28f), y(0.18f), x(0.28f), y(0.84f), strokePaint)
                    path.reset()
                    path.moveTo(x(0.28f), y(0.22f))
                    path.lineTo(x(0.78f), y(0.36f))
                    path.lineTo(x(0.28f), y(0.52f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Icon.FOLDER -> {
                    strokePaint.strokeWidth = s * 0.08f
                    path.reset()
                    path.moveTo(x(0.16f), y(0.28f))
                    path.lineTo(x(0.42f), y(0.28f))
                    path.lineTo(x(0.50f), y(0.36f))
                    path.lineTo(x(0.84f), y(0.36f))
                    path.lineTo(x(0.84f), y(0.78f))
                    path.lineTo(x(0.16f), y(0.78f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                Icon.SETTINGS -> {
                    strokePaint.strokeWidth = s * 0.08f
                    canvas.drawCircle(x(0.50f), y(0.50f), s * 0.16f, strokePaint)
                    canvas.drawCircle(x(0.50f), y(0.50f), s * 0.30f, strokePaint)
                }
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    fun iconView(
        ctx: Context,
        icon: Icon,
        sizeDp: Int,
        color: Int,
        padDp: Int = 0
    ): ImageView {
        val d = ctx.resources.displayMetrics.density
        val sz = (sizeDp * d).toInt()
        val pad = (padDp * d).toInt()
        return ImageView(ctx).apply {
            setImageDrawable(VectorIconDrawable(icon, color, sz))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(sz + pad * 2, sz + pad * 2)
        }
    }

    fun applyRoundedOutline(view: View, radiusDp: Int) {
        val r = radiusDp * view.resources.displayMetrics.density
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, r)
            }
        }
    }

    fun attachSpringPress(view: View, pressedScale: Float = 0.94f, haptic: Boolean = true) {
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (haptic) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(85L)
                        .setInterpolator(DecelerateInterpolator(1.5f))
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(OvershootInterpolator(1.8f))
                        .start()
                }
            }
            false
        }
    }

    fun attachPressScale(view: View, pressedScale: Float = 0.95f) {
        attachSpringPress(view, pressedScale, haptic = true)
    }

    fun enableTabularNumerals(tv: TextView) {
        tv.fontFeatureSettings = "tnum"
    }

    fun enableMarquee(tv: TextView) {
        tv.isSingleLine = true
        tv.maxLines = 1
        tv.ellipsize = TextUtils.TruncateAt.MARQUEE
        tv.marqueeRepeatLimit = -1
        tv.setHorizontallyScrolling(true)
        tv.isSelected = true
    }

    /**
     * GPU-safe translucent glassmorphic surface (2-layer LayerDrawable: translucent base +
     * subtle top vertical specular sheen + hairline border, optionally wrapped in RippleDrawable).
     */
    fun glassSurfaceDrawable(
        ctx: Context,
        fillColor: Int,
        radiusDp: Int = 16,
        strokeColor: Int = Color.parseColor("#26FFFFFF"),
        sheenAlpha: Int = 26,
        withRipple: Boolean = true,
        topOnly: Boolean = false
    ): Drawable {
        val d = ctx.resources.displayMetrics.density
        val r = radiusDp * d
        val radii = if (topOnly) floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) else null

        val base = GradientDrawable().apply {
            setColor(fillColor)
            if (radii != null) cornerRadii = radii else cornerRadius = r
            if (strokeColor != Color.TRANSPARENT) {
                setStroke((1f * d).toInt().coerceAtLeast(1), strokeColor)
            }
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                withAlpha(Color.WHITE, sheenAlpha),
                withAlpha(Color.WHITE, (sheenAlpha * 0.25f).toInt()),
                Color.TRANSPARENT
            )
        ).apply {
            if (radii != null) cornerRadii = radii else cornerRadius = r
        }
        val layer = LayerDrawable(arrayOf(base, sheen))
        if (!withRipple) return layer

        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            if (radii != null) cornerRadii = radii else cornerRadius = r
        }
        return RippleDrawable(ColorStateList.valueOf(withAlpha(Color.WHITE, 34)), layer, mask)
    }

    fun pillDrawable(ctx: Context, fill: Int, stroke: Int = Color.TRANSPARENT, radiusDp: Int = 999): Drawable {
        val d = ctx.resources.displayMetrics.density
        val base = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * d
            if (stroke != Color.TRANSPARENT) setStroke((1 * d).toInt().coerceAtLeast(1), stroke)
        }
        val rippleColor = withAlpha(Color.WHITE, 40)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), base, base)
    }

    fun cardDrawable(ctx: Context, fill: Int, stroke: Int = Color.TRANSPARENT, radiusDp: Int = 14): Drawable {
        val d = ctx.resources.displayMetrics.density
        val base = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * d
            if (stroke != Color.TRANSPARENT) setStroke((1 * d).toInt().coerceAtLeast(1), stroke)
        }
        val rippleColor = withAlpha(Color.WHITE, 28)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), base, base)
    }

    fun topRoundedDrawable(ctx: Context, fill: Int, radiusDp: Int = 24): GradientDrawable {
        val r = radiusDp * ctx.resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    fun styleSeekBar(seekBar: SeekBar, activeColor: Int, trackColor: Int) {
        seekBar.progressTintList = ColorStateList.valueOf(activeColor)
        seekBar.thumbTintList = ColorStateList.valueOf(activeColor)
        seekBar.progressBackgroundTintList = ColorStateList.valueOf(trackColor)
    }

    fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        val inv = 1f - r
        return Color.rgb(
            (Color.red(c1) * inv + Color.red(c2) * r).toInt(),
            (Color.green(c1) * inv + Color.green(c2) * r).toInt(),
            (Color.blue(c1) * inv + Color.blue(c2) * r).toInt()
        )
    }

    fun createStyledBottomSheet(
        ctx: Context,
        bgColor: Int,
        handleColor: Int,
        contentBuilder: (LinearLayout, BottomSheetDialog) -> Unit
    ): BottomSheetDialog {
        val d = ctx.resources.displayMetrics.density
        val dialog = BottomSheetDialog(ctx)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = topRoundedDrawable(ctx, bgColor, 22)
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (24 * d).toInt())
        }
        // Drag handle pill
        val handleWrap = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (12 * d).toInt()
            }
        }
        val handle = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(handleColor)
                cornerRadius = 4 * d
            }
            layoutParams = FrameLayout.LayoutParams((38 * d).toInt(), (4 * d).toInt(), Gravity.CENTER_HORIZONTAL)
        }
        handleWrap.addView(handle)
        root.addView(handleWrap)

        contentBuilder(root, dialog)
        dialog.setContentView(root)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
        }
        return dialog
    }

    fun sheetActionRow(
        ctx: Context,
        icon: Icon,
        label: String,
        subtitle: String? = null,
        textColor: Int,
        subColor: Int,
        iconTint: Int,
        onClick: () -> Unit
    ): LinearLayout {
        val d = ctx.resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardDrawable(ctx, Color.TRANSPARENT, Color.TRANSPARENT, 12)
            setPadding((10 * d).toInt(), (13 * d).toInt(), (10 * d).toInt(), (13 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

            addView(iconView(ctx, icon, 22, iconTint, 2))
            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (14 * d).toInt()
                }
            }
            textCol.addView(TextView(ctx).apply {
                text = label
                setTextColor(textColor)
                textSize = 15f
            })
            if (!subtitle.isNullOrBlank()) {
                textCol.addView(TextView(ctx).apply {
                    text = subtitle
                    setTextColor(subColor)
                    textSize = 12f
                })
            }
            addView(textCol)
            setOnClickListener { onClick() }
        }
    }
}
