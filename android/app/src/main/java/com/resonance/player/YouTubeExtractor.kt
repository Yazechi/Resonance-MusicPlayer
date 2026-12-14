package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class ResolvedStream(
    val url: String,
    val userAgent: String,
    val durationSeconds: Int,
    val bitrateKbps: Int,
    val codec: String
)

object YouTubeExtractor {
    private const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
    private const val ANDROID_VR_UA = "com.google.android.apps.youtube.vr.oculus/1.56.21 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val IOS_UA = "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"

    private val streamCache = mutableMapOf<String, Pair<Long, ResolvedStream>>()

    suspend fun search(query: String, limit: Int = 25): List<Track> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()

        // Direct YouTube URL / 11-char ID shortcut
        extractVideoId(trimmed)?.let { vid ->
            val info = fetchBasicVideoInfo(vid)
            if (info != null) return@withContext listOf(info)
        }

        val body = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20240826.01.00")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("query", trimmed)
            put("params", "EgIQAQ%3D%3D") // Videos only
        }

        val respStr = postJson("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), WEB_UA)
        val root = JSONObject(respStr)
        val results = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        collectVideoRenderers(root, results, seen, limit)
        results
    }

    suspend fun resolveAudioStream(videoId: String): ResolvedStream = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        streamCache[videoId]?.let { (ts, cached) ->
            if (now - ts < 5 * 60 * 1000L) return@withContext cached
        }

        val clients = listOf(
            Triple("ANDROID_VR", "1.56.21", ANDROID_VR_UA),
            Triple("IOS", "19.29.1", IOS_UA),
            Triple("ANDROID", "19.29.37", "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip")
        )

        var lastErr = "Unable to resolve audio stream"
        for ((clientName, clientVer, ua) in clients) {
            try {
                val body = JSONObject().apply {
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", clientName)
                            put("clientVersion", clientVer)
                            put("hl", "en")
                            put("gl", "US")
                            if (clientName == "ANDROID_VR") {
                                put("deviceMake", "Oculus")
                                put("deviceModel", "Quest 3")
                                put("androidSdkVersion", 32)
                            } else if (clientName == "IOS") {
                                put("deviceMake", "Apple")
                                put("deviceModel", "iPhone16,2")
                            }
                        })
                    })
                }
                val respStr = postJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), ua)
                val json = JSONObject(respStr)
                val sd = json.optJSONObject("streamingData") ?: continue
                val adaptive = sd.optJSONArray("adaptiveFormats") ?: JSONArray()
                val formats = sd.optJSONArray("formats") ?: JSONArray()

                var bestUrl: String? = null
                var bestBitrate = -1
                var bestCodec = "AUDIO"
                var durSec = json.optJSONObject("videoDetails")?.optString("lengthSeconds")?.toIntOrNull() ?: 0

                fun inspectArray(arr: JSONArray, audioOnlyPreferred: Boolean) {
                    for (i in 0 until arr.length()) {
                        val f = arr.optJSONObject(i) ?: continue
                        val url = f.optString("url", "")
                        if (url.isBlank() || url.contains(".m3u8")) continue
                        val mime = f.optString("mimeType", "")
                        if (audioOnlyPreferred && !mime.startsWith("audio/")) continue
                        val br = f.optInt("bitrate", 0)
                        val score = br + if (mime.contains("opus") || mime.contains("mp4a")) 20000 else 0
                        if (score > bestBitrate) {
                            bestBitrate = score
                            bestUrl = url
                            bestCodec = when {
                                mime.contains("opus") -> "OPUS"
                                mime.contains("mp4a") -> "AAC"
                                else -> "AUDIO"
                            }
                            if (durSec <= 0) {
                                durSec = (f.optString("approxDurationMs").toLongOrNull() ?: 0L).toInt() / 1000
                            }
                        }
                    }
                }

                inspectArray(adaptive, true)
                if (bestUrl == null) inspectArray(formats, false)

                if (bestUrl != null) {
                    val resolved = ResolvedStream(
                        url = bestUrl!!,
                        userAgent = ua,
                        durationSeconds = durSec,
                        bitrateKbps = (bestBitrate.coerceAtLeast(0)) / 1000,
                        codec = bestCodec
                    )
                    streamCache[videoId] = now to resolved
                    return@withContext resolved
                }
            } catch (e: Exception) {
                lastErr = e.message ?: lastErr
            }
        }

        // Public Piped API fallback
        val pipedHosts = listOf("https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de")
        for (host in pipedHosts) {
            try {
                val txt = getText("$host/streams/$videoId", WEB_UA)
                val json = JSONObject(txt)
                val streams = json.optJSONArray("audioStreams") ?: continue
                var bestUrl: String? = null
                var bestBr = -1
                var codec = "OPUS"
                for (i in 0 until streams.length()) {
                    val s = streams.optJSONObject(i) ?: continue
                    val u = s.optString("url", "")
                    if (u.isBlank()) continue
                    val br = s.optInt("bitrate", 0)
                    if (br > bestBr) {
                        bestBr = br
                        bestUrl = u
                        codec = s.optString("codec", "OPUS").uppercase().take(6)
                    }
                }
                val finalPipedUrl = bestUrl
                if (finalPipedUrl != null) {
                    val resolved = ResolvedStream(
                        url = finalPipedUrl,
                        userAgent = WEB_UA,
                        durationSeconds = json.optInt("duration", 0),
                        bitrateKbps = bestBr / 1000,
                        codec = codec
                    )
                    streamCache[videoId] = now to resolved
                    return@withContext resolved
                }
            } catch (e: Exception) {
                lastErr = e.message ?: lastErr
            }
        }

        throw IllegalStateException("Stream resolution failed: $lastErr")
    }

    private fun fetchBasicVideoInfo(videoId: String): Track? {
        return try {
            val txt = getText("https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json", WEB_UA)
            val j = JSONObject(txt)
            Track(
                id = videoId,
                title = j.optString("title", videoId),
                uploader = j.optString("author_name", "YouTube"),
                thumbnail = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            )
        } catch (_: Exception) {
            Track(id = videoId, title = "YouTube Track ($videoId)", uploader = "YouTube")
        }
    }

    fun extractVideoId(input: String): String? {
        val raw = input.trim()
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(raw)) return raw
        val m = Regex("(?:v=|youtu\\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})").find(raw)
        return m?.groupValues?.getOrNull(1)
    }

    private fun collectVideoRenderers(node: Any?, out: MutableList<Track>, seen: MutableSet<String>, limit: Int) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    val id = vr.optString("videoId", "")
                    if (id.length == 11 && seen.add(id)) {
                        val title = extractRunsText(vr.optJSONObject("title"))
                        val owner = extractRunsText(vr.optJSONObject("ownerText"))
                            .ifBlank { extractRunsText(vr.optJSONObject("longBylineText")) }
                        val durStr = vr.optJSONObject("lengthText")?.optString("simpleText", "") ?: ""
                        if (title.isNotBlank() && durStr.isNotBlank()) { // skip livestreams without duration
                            out.add(
                                Track(
                                    id = id,
                                    title = title,
                                    uploader = owner.ifBlank { "YouTube" },
                                    duration = durStr,
                                    durationSeconds = parseDurationToSeconds(durStr),
                                    thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                                )
                            )
                        }
                    }
                    return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    collectVideoRenderers(node.opt(keys.next()), out, seen, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectVideoRenderers(node.opt(i), out, seen, limit)
                }
            }
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText", "")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "") ?: "")
        }
        return sb.toString().trim()
    }

    fun parseDurationToSeconds(text: String): Int {
        val parts = text.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private fun postJson(urlStr: String, body: String, userAgent: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 12000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Origin", "https://www.youtube.com")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            .also { conn.disconnect() }
    }

    private fun getText(urlStr: String, userAgent: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("User-Agent", userAgent)
        }
        return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            .also { conn.disconnect() }
    }
}
