package com.resonance.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object ImageLoader {
    private val cache = LruCache<String, Bitmap>(96)
    private val colorCache = LruCache<String, Int>(96)

    fun load(
        scope: CoroutineScope,
        url: String?,
        view: ImageView,
        onColorReady: ((Int) -> Unit)? = null
    ) {
        if (url.isNullOrBlank()) {
            view.setImageDrawable(null)
            return
        }
        view.tag = url
        cache.get(url)?.let { bmp ->
            view.setImageBitmap(bmp)
            view.alpha = 1f
            onColorReady?.let { cb ->
                val c = colorCache.get(url) ?: extractAmbientColor(bmp).also { colorCache.put(url, it) }
                cb(c)
            }
            return
        }
        view.setImageDrawable(null)
        scope.launch(Dispatchers.IO) {
            val bmp = try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "Resonance-Android/1.1")
                }
                conn.inputStream.use { BitmapFactory.decodeStream(it) }.also { conn.disconnect() }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                cache.put(url, bmp)
                val ambient = extractAmbientColor(bmp)
                colorCache.put(url, ambient)
                withContext(Dispatchers.Main) {
                    if (view.tag == url) {
                        view.alpha = 0f
                        view.setImageBitmap(bmp)
                        view.animate().alpha(1f).setDuration(220L).start()
                        onColorReady?.invoke(ambient)
                    }
                }
            }
        }
    }

    /**
     * Samples the center region of album artwork and returns a rich, moody ambient tint
     * suitable for full-screen player & sheet backdrops (inspired by YouTube Music).
     */
    fun extractAmbientColor(bitmap: Bitmap): Int {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return Color.parseColor("#252320")
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var weightSum = 0L
            val stepX = maxOf(1, w / 16)
            val stepY = maxOf(1, h / 16)
            var y = h / 8
            while (y < h * 7 / 8) {
                var x = w / 8
                while (x < w * 7 / 8) {
                    val px = bitmap.getPixel(x, y)
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val maxC = maxOf(r, maxOf(g, b))
                    val minC = minOf(r, minOf(g, b))
                    val sat = maxC - minC
                    // Favor colorful, non-black, non-pure-white pixels
                    if (maxC in 28..235) {
                        val weight = 1L + (sat / 18L)
                        rSum += r * weight
                        gSum += g * weight
                        bSum += b * weight
                        weightSum += weight
                    }
                    x += stepX
                }
                y += stepY
            }
            if (weightSum <= 0L) return Color.parseColor("#262421")
            val avgR = (rSum / weightSum).toInt().coerceIn(0, 255)
            val avgG = (gSum / weightSum).toInt().coerceIn(0, 255)
            val avgB = (bSum / weightSum).toInt().coerceIn(0, 255)
            val hsv = FloatArray(3)
            Color.RGBToHSV(avgR, avgG, avgB, hsv)
            hsv[1] = hsv[1].coerceIn(0.18f, 0.52f)
            hsv[2] = hsv[2].coerceIn(0.24f, 0.36f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            Color.parseColor("#262421")
        }
    }
}
