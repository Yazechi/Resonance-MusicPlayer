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
import kotlin.math.abs
import kotlin.math.min

object ImageLoader {
    private val cache = LruCache<String, Bitmap>(96)
    private val colorCache = LruCache<String, Int>(96)
    private val paletteCache = LruCache<String, AlbumPalette>(96)

    fun defaultPalette(isLight: Boolean = false): AlbumPalette {
        return if (isLight) {
            AlbumPalette(
                primary = Color.parseColor("#E6DDD0"),
                secondary = Color.parseColor("#DCD5CA"),
                glow = Color.parseColor("#E04312")
            )
        } else {
            AlbumPalette(
                primary = Color.parseColor("#2B2320"),
                secondary = Color.parseColor("#1D222B"),
                glow = Color.parseColor("#FF4F17")
            )
        }
    }

    fun getCachedPalette(url: String?): AlbumPalette? {
        if (url.isNullOrBlank()) return null
        return paletteCache.get(url)
    }

    fun getCachedBitmap(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        return cache.get(url)
    }

    suspend fun loadBitmap(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            fetchBitmap(url)?.also { cache.put(url, it) }
        }
    }

    fun load(
        scope: CoroutineScope,
        url: String?,
        view: ImageView,
        onColorReady: ((Int) -> Unit)? = null
    ) {
        if (url.isNullOrBlank()) {
            view.tag = null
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
            val bmp = fetchBitmap(url)
            if (bmp != null) {
                cache.put(url, bmp)
                val pal = extractAlbumPalette(bmp)
                paletteCache.put(url, pal)
                val ambient = colorCache.get(url) ?: extractAmbientColor(bmp).also { colorCache.put(url, it) }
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

    fun loadWithPalette(
        scope: CoroutineScope,
        url: String?,
        view: ImageView,
        fadeIn: Boolean = true,
        onReady: ((AlbumPalette) -> Unit)? = null
    ) {
        if (url.isNullOrBlank()) {
            view.tag = null
            view.setImageDrawable(null)
            onReady?.invoke(defaultPalette(false))
            return
        }
        view.tag = url
        cache.get(url)?.let { bmp ->
            view.animate().cancel()
            view.setImageBitmap(bmp)
            view.alpha = 1f
            val pal = paletteCache.get(url) ?: extractAlbumPalette(bmp).also { paletteCache.put(url, it) }
            onReady?.invoke(pal)
            return
        }
        if (fadeIn) {
            view.setImageDrawable(null)
        }
        scope.launch(Dispatchers.IO) {
            val bmp = fetchBitmap(url)
            if (bmp != null) {
                cache.put(url, bmp)
                val pal = paletteCache.get(url) ?: extractAlbumPalette(bmp).also { paletteCache.put(url, it) }
                if (colorCache.get(url) == null) {
                    colorCache.put(url, extractAmbientColor(bmp))
                }
                withContext(Dispatchers.Main) {
                    if (view.tag == url) {
                        view.animate().cancel()
                        view.setImageBitmap(bmp)
                        if (fadeIn) {
                            view.alpha = 0f
                            view.animate().alpha(1f).setDuration(240L).start()
                        } else {
                            view.alpha = 1f
                        }
                        onReady?.invoke(pal)
                    }
                }
            } else {
                withContext(Dispatchers.Main) {
                    if (view.tag == url) {
                        view.animate().cancel()
                        view.setImageDrawable(null)
                        onReady?.invoke(defaultPalette(false))
                    }
                }
            }
        }
    }

    private fun fetchBitmap(url: String): Bitmap? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Resonance-Android/1.1")
            }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }.also { conn.disconnect() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts a 3-color harmonic AlbumPalette (primary, secondary, glow) using 12 hue buckets.
     * Produces rich atmospheric aurora colors even for dark, monochrome, or high-contrast covers.
     */
    fun extractAlbumPalette(bitmap: Bitmap): AlbumPalette {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return defaultPalette(false)

            val bucketCount = 12
            val weightSum = FloatArray(bucketCount)
            val rSum = FloatArray(bucketCount)
            val gSum = FloatArray(bucketCount)
            val bSum = FloatArray(bucketCount)
            val satSum = FloatArray(bucketCount)

            var neutralWeight = 0f
            var nr = 0f
            var ng = 0f
            var nb = 0f

            val hsv = FloatArray(3)
            val stepX = maxOf(1, w / 20)
            val stepY = maxOf(1, h / 20)
            var y = h / 10
            val yEnd = h * 9 / 10
            val xStart = w / 10
            val xEnd = w * 9 / 10

            while (y < yEnd) {
                var x = xStart
                while (x < xEnd) {
                    val px = bitmap.getPixel(x, y)
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    Color.RGBToHSV(r, g, b, hsv)
                    val hue = hsv[0]
                    val sat = hsv[1]
                    val value = hsv[2]

                    if (value >= 0.09f && !(sat < 0.08f && value > 0.94f)) {
                        val lumWeight = 1f - abs(value - 0.54f) * 0.9f
                        if (sat >= 0.14f) {
                            val bucket = (((hue % 360f) + 360f) % 360f / 30f).toInt().coerceIn(0, bucketCount - 1)
                            val weight = (0.35f + sat * 2.4f) * lumWeight.coerceAtLeast(0.25f)
                            weightSum[bucket] += weight
                            rSum[bucket] += r * weight
                            gSum[bucket] += g * weight
                            bSum[bucket] += b * weight
                            satSum[bucket] += sat * weight
                        } else {
                            val weight = 0.5f * lumWeight.coerceAtLeast(0.2f)
                            neutralWeight += weight
                            nr += r * weight
                            ng += g * weight
                            nb += b * weight
                        }
                    }
                    x += stepX
                }
                y += stepY
            }

            var primaryIdx = -1
            var maxW = 0f
            for (i in 0 until bucketCount) {
                if (weightSum[i] > maxW) {
                    maxW = weightSum[i]
                    primaryIdx = i
                }
            }

            if (primaryIdx < 0 || maxW < 0.5f) {
                if (neutralWeight > 0f) {
                    val ar = (nr / neutralWeight).toInt().coerceIn(0, 255)
                    val ag = (ng / neutralWeight).toInt().coerceIn(0, 255)
                    val ab = (nb / neutralWeight).toInt().coerceIn(0, 255)
                    Color.RGBToHSV(ar, ag, ab, hsv)
                    val p = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1].coerceIn(0.10f, 0.24f), hsv[2].coerceIn(0.22f, 0.34f)))
                    val s = Color.HSVToColor(floatArrayOf((hsv[0] + 35f) % 360f, hsv[1].coerceIn(0.12f, 0.28f), hsv[2].coerceIn(0.18f, 0.28f)))
                    val gl = Color.HSVToColor(floatArrayOf(hsv[0], 0.35f, 0.68f))
                    return AlbumPalette(p, s, gl)
                }
                return defaultPalette(false)
            }

            fun bucketAvgHsv(idx: Int): FloatArray {
                val wt = weightSum[idx].coerceAtLeast(0.001f)
                val ar = (rSum[idx] / wt).toInt().coerceIn(0, 255)
                val ag = (gSum[idx] / wt).toInt().coerceIn(0, 255)
                val ab = (bSum[idx] / wt).toInt().coerceIn(0, 255)
                val out = FloatArray(3)
                Color.RGBToHSV(ar, ag, ab, out)
                return out
            }

            val pHsv = bucketAvgHsv(primaryIdx)
            val primaryColor = Color.HSVToColor(
                floatArrayOf(
                    pHsv[0],
                    pHsv[1].coerceIn(0.32f, 0.72f),
                    pHsv[2].coerceIn(0.30f, 0.50f)
                )
            )

            // Secondary bucket: highest-weight bucket separated by at least 2 hue slots (60 deg)
            var secondaryIdx = -1
            var secW = 0f
            for (i in 0 until bucketCount) {
                val dist = min(abs(i - primaryIdx), bucketCount - abs(i - primaryIdx))
                if (dist >= 2 && weightSum[i] > secW) {
                    secW = weightSum[i]
                    secondaryIdx = i
                }
            }

            val secondaryColor = if (secondaryIdx >= 0 && secW >= maxW * 0.14f) {
                val sHsv = bucketAvgHsv(secondaryIdx)
                Color.HSVToColor(
                    floatArrayOf(
                        sHsv[0],
                        sHsv[1].coerceIn(0.28f, 0.68f),
                        sHsv[2].coerceIn(0.24f, 0.44f)
                    )
                )
            } else {
                // Harmonious analogous-complementary shift for monochromatic covers
                Color.HSVToColor(
                    floatArrayOf(
                        (pHsv[0] + 44f) % 360f,
                        (pHsv[1] * 0.88f).coerceIn(0.24f, 0.62f),
                        (pHsv[2] * 0.82f).coerceIn(0.22f, 0.40f)
                    )
                )
            }

            // Glow: most vibrant bucket among top contenders (or primary boosted)
            var glowIdx = primaryIdx
            var bestGlowScore = (satSum[primaryIdx] / weightSum[primaryIdx].coerceAtLeast(0.001f)) * 1.15f
            for (i in 0 until bucketCount) {
                if (weightSum[i] >= maxW * 0.20f) {
                    val avgSat = satSum[i] / weightSum[i]
                    if (avgSat > bestGlowScore) {
                        bestGlowScore = avgSat
                        glowIdx = i
                    }
                }
            }
            val gHsv = bucketAvgHsv(glowIdx)
            val glowColor = Color.HSVToColor(
                floatArrayOf(
                    gHsv[0],
                    gHsv[1].coerceIn(0.54f, 0.90f),
                    gHsv[2].coerceIn(0.64f, 0.90f)
                )
            )

            AlbumPalette(primaryColor, secondaryColor, glowColor)
        } catch (_: Exception) {
            defaultPalette(false)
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
