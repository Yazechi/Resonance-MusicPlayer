package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight SponsorBlock API client for skipping non-music sections, intros, and outros.
 * Caches segments per videoId (including empty 404 results) so repeated listens are instant.
 */
object SponsorBlockClient {
    private val cache = ConcurrentHashMap<String, List<SponsorSegment>>()

    fun getCached(videoId: String): List<SponsorSegment> = cache[videoId] ?: emptyList()

    suspend fun fetchSegments(videoId: String): List<SponsorSegment> = withContext(Dispatchers.IO) {
        if (videoId.length != 11) return@withContext emptyList()
        cache[videoId]?.let { return@withContext it }

        var conn: HttpURLConnection? = null
        try {
            val cats = URLEncoder.encode("""["music_offtopic","intro","outro"]""", "UTF-8")
            val vid = URLEncoder.encode(videoId, "UTF-8")
            val urlStr = "https://sponsor.ajay.app/api/skipSegments?videoID=$vid&categories=$cats"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", "Resonance-Android/1.1.0")
            }
            val code = conn.responseCode
            if (code == 404) {
                cache[videoId] = emptyList()
                return@withContext emptyList()
            }
            if (code !in 200..299) return@withContext emptyList()

            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val arr = JSONArray(body)
            val list = mutableListOf<SponsorSegment>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val seg = obj.optJSONArray("segment") ?: continue
                if (seg.length() < 2) continue
                val start = seg.optDouble(0, -1.0)
                val end = seg.optDouble(1, -1.0)
                val cat = obj.optString("category", "music_offtopic")
                val uuid = obj.optString("UUID", "")
                if (start >= 0.0 && end > start + 1.0) {
                    list.add(SponsorSegment(startSec = start, endSec = end, category = cat, uuid = uuid))
                }
            }
            val sorted = list.sortedBy { it.startSec }
            cache[videoId] = sorted
            sorted
        } catch (_: Exception) {
            emptyList()
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
