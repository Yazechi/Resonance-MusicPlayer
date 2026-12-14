package com.resonance.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object ImageLoader {
    private val cache = LruCache<String, Bitmap>(80)

    fun load(scope: CoroutineScope, url: String?, view: ImageView) {
        if (url.isNullOrBlank()) {
            view.setImageDrawable(null)
            return
        }
        view.tag = url
        cache.get(url)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageDrawable(null)
        scope.launch(Dispatchers.IO) {
            val bmp = try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "Resonance-Android/1.0")
                }
                conn.inputStream.use { BitmapFactory.decodeStream(it) }.also { conn.disconnect() }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                cache.put(url, bmp)
                withContext(Dispatchers.Main) {
                    if (view.tag == url) view.setImageBitmap(bmp)
                }
            }
        }
    }
}
