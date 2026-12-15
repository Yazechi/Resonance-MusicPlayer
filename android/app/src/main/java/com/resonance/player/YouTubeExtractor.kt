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
    val codec: String,
    val clientLabel: String = "IOS",
    val fallbackUrl: String? = null,
    val fallbackUserAgent: String? = null
)

object YouTubeExtractor {
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private const val IOS_UA =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val ANDROID_UA =
        "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"
    private const val ANDROID_VR_UA =
        "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    private val streamCache = mutableMapOf<String, Pair<Long, ResolvedStream>>()
    private val similarCache = mutableMapOf<String, Pair<Long, List<Track>>>()

    @Volatile
    private var cachedVisitorData: String = ""

    @Volatile
    private var visitorFetchedAt: Long = 0L

    fun invalidateStreamCache(videoId: String) {
        synchronized(streamCache) { streamCache.remove(videoId) }
    }

    private fun ensureVisitorData(): String {
        val now = System.currentTimeMillis()
        if (cachedVisitorData.isNotBlank() && now - visitorFetchedAt < 30 * 60 * 1000L) {
            return cachedVisitorData
        }
        try {
            val body = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "IOS")
                        put("clientVersion", "20.10.4")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
            }
            val resp = postJson(
                urlStr = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
                body = body.toString(),
                headers = mapOf(
                    "User-Agent" to IOS_UA,
                    "X-YouTube-Client-Name" to "5",
                    "X-YouTube-Client-Version" to "20.10.4"
                )
            )
            val vd = JSONObject(resp).optJSONObject("responseContext")?.optString("visitorData", "") ?: ""
            if (vd.isNotBlank()) {
                cachedVisitorData = vd
                visitorFetchedAt = now
            }
        } catch (_: Exception) {
        }
        return cachedVisitorData
    }

    suspend fun search(query: String, limit: Int = 25): List<Track> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()

        extractVideoId(trimmed)?.let { vid ->
            val info = fetchBasicVideoInfo(vid)
            if (info != null) return@withContext listOf(info)
        }

        val body = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20250310.01.00")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("query", trimmed)
            put("params", "EgIQAQ%3D%3D")
        }

        val respStr = postJson(
            urlStr = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false",
            body = body.toString(),
            headers = mapOf(
                "User-Agent" to WEB_UA,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            )
        )
        val root = JSONObject(respStr)
        val results = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        collectVideoRenderers(root, results, seen, limit)
        results
    }

    suspend fun getSimilarTracks(videoId: String, limit: Int = 20): List<Track> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        synchronized(similarCache) {
            similarCache[videoId]?.let { (ts, list) ->
                if (now - ts < 15 * 60 * 1000L && list.isNotEmpty()) return@withContext list
            }
        }

        val results = mutableListOf<Track>()
        val seen = mutableSetOf(videoId)

        // 1. Primary: YouTube Music WEB_REMIX Radio (pure music tracks with durations)
        try {
            val body = JSONObject().apply {
                put("videoId", videoId)
                put("playlistId", "RDAMVM$videoId")
                put("isAudioOnly", true)
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20250310.01.00")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
            }
            val resp = postJson(
                urlStr = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false",
                body = body.toString(),
                headers = mapOf(
                    "User-Agent" to WEB_UA,
                    "Origin" to "https://music.youtube.com",
                    "Referer" to "https://music.youtube.com/"
                )
            )
            collectPlaylistPanelRenderers(JSONObject(resp), results, seen, limit)
        } catch (_: Exception) {
        }

        // 2. Fallback: YouTube standard /next related tracks
        if (results.size < 6) {
            try {
                val body = JSONObject().apply {
                    put("videoId", videoId)
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", "WEB")
                            put("clientVersion", "2.20250310.01.00")
                            put("hl", "en")
                            put("gl", "US")
                        })
                    })
                }
                val resp = postJson(
                    urlStr = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false",
                    body = body.toString(),
                    headers = mapOf(
                        "User-Agent" to WEB_UA,
                        "Origin" to "https://www.youtube.com",
                        "Referer" to "https://www.youtube.com/"
                    )
                )
                collectNextRelatedRenderers(JSONObject(resp), results, seen, limit)
            } catch (_: Exception) {
            }
        }

        if (results.isNotEmpty()) {
            synchronized(similarCache) { similarCache[videoId] = now to results.toList() }
        }
        results
    }

    suspend fun resolveAudioStream(videoId: String, preferAlternative: Boolean = false): ResolvedStream =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!preferAlternative) {
                synchronized(streamCache) {
                    streamCache[videoId]?.let { (ts, cached) ->
                        if (now - ts < 5 * 60 * 1000L) return@withContext cached
                    }
                }
            }

            val visitorData = ensureVisitorData()

            data class ClientSpec(
                val label: String,
                val clientName: String,
                val clientVersion: String,
                val clientIdHeader: String,
                val ua: String,
                val extra: Map<String, Any>
            )

            val allClients = listOf(
                ClientSpec(
                    label = "IOS",
                    clientName = "IOS",
                    clientVersion = "20.10.4",
                    clientIdHeader = "5",
                    ua = IOS_UA,
                    extra = mapOf(
                        "deviceMake" to "Apple",
                        "deviceModel" to "iPhone16,2",
                        "osName" to "iPhone",
                        "osVersion" to "18.3.2.22D82"
                    )
                ),
                ClientSpec(
                    label = "ANDROID",
                    clientName = "ANDROID",
                    clientVersion = "20.10.38",
                    clientIdHeader = "3",
                    ua = ANDROID_UA,
                    extra = mapOf(
                        "androidSdkVersion" to 34,
                        "osName" to "Android",
                        "osVersion" to "14"
                    )
                ),
                ClientSpec(
                    label = "ANDROID_VR",
                    clientName = "ANDROID_VR",
                    clientVersion = "1.71.26",
                    clientIdHeader = "28",
                    ua = ANDROID_VR_UA,
                    extra = mapOf(
                        "deviceMake" to "Oculus",
                        "deviceModel" to "Quest 3",
                        "osName" to "Android",
                        "osVersion" to "12L",
                        "androidSdkVersion" to 32
                    )
                )
            )

            // If retrying after a playback error, flip client order so ANDROID is tried first
            val orderedClients = if (preferAlternative) {
                listOf(allClients[1], allClients[0], allClients[2])
            } else {
                allClients
            }

            var lastErr = "Unable to resolve audio stream"
            val candidates = mutableListOf<ResolvedStream>()

            for (spec in orderedClients) {
                try {
                    val clientObj = JSONObject().apply {
                        put("clientName", spec.clientName)
                        put("clientVersion", spec.clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                        for ((k, v) in spec.extra) put(k, v)
                    }
                    val body = JSONObject().apply {
                        put("videoId", videoId)
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                        put("context", JSONObject().apply { put("client", clientObj) })
                    }

                    // IMPORTANT: Never send Origin header on native IOS/ANDROID Innertube calls!
                    val headers = mutableMapOf(
                        "User-Agent" to spec.ua,
                        "X-YouTube-Client-Name" to spec.clientIdHeader,
                        "X-YouTube-Client-Version" to spec.clientVersion
                    )
                    if (visitorData.isNotBlank()) headers["X-Goog-Visitor-Id"] = visitorData

                    val respStr = postJson(
                        urlStr = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                        body = body.toString(),
                        headers = headers
                    )
                    val json = JSONObject(respStr)
                    val playStatus = json.optJSONObject("playabilityStatus")?.optString("status", "") ?: ""
                    val sd = json.optJSONObject("streamingData")
                    if (sd == null) {
                        val reason = json.optJSONObject("playabilityStatus")?.optString("reason", "") ?: playStatus
                        if (reason.isNotBlank()) lastErr = "${spec.label}: $reason"
                        continue
                    }

                    val adaptive = sd.optJSONArray("adaptiveFormats") ?: JSONArray()
                    val formats = sd.optJSONArray("formats") ?: JSONArray()
                    var durSec = json.optJSONObject("videoDetails")?.optString("lengthSeconds")?.toIntOrNull() ?: 0

                    var bestAudioUrl: String? = null
                    var bestScore = -1
                    var bestBr = 0
                    var bestCodec = "AUDIO"
                    var secondUrl: String? = null
                    var secondScore = -1

                    fun scan(arr: JSONArray, audioOnly: Boolean) {
                        for (i in 0 until arr.length()) {
                            val f = arr.optJSONObject(i) ?: continue
                            val url = f.optString("url", "")
                            if (url.isBlank() || url.contains(".m3u8")) continue
                            val mime = f.optString("mimeType", "")
                            if (audioOnly && !mime.startsWith("audio/")) continue
                            val br = f.optInt("bitrate", 0)
                            // Prefer AAC/mp4a slightly on retry or Opus normally; both are natively supported by Media3
                            val codecBonus = when {
                                preferAlternative && mime.contains("mp4a") -> 45000
                                mime.contains("mp4a") -> 24000
                                mime.contains("opus") -> 28000
                                else -> 0
                            }
                            val score = br + codecBonus
                            if (score > bestScore) {
                                if (bestAudioUrl != null && bestScore > secondScore) {
                                    secondUrl = bestAudioUrl
                                    secondScore = bestScore
                                }
                                bestScore = score
                                bestBr = br
                                bestAudioUrl = url
                                bestCodec = when {
                                    mime.contains("opus") -> "OPUS"
                                    mime.contains("mp4a") -> "AAC"
                                    else -> "AUDIO"
                                }
                                if (durSec <= 0) {
                                    durSec = (f.optString("approxDurationMs").toLongOrNull() ?: 0L).toInt() / 1000
                                }
                            } else if (score > secondScore && url != bestAudioUrl) {
                                secondScore = score
                                secondUrl = url
                            }
                        }
                    }

                    scan(adaptive, true)
                    if (bestAudioUrl == null) scan(formats, false)

                    val chosenUrl = bestAudioUrl
                    if (chosenUrl != null && verifyStreamReachable(chosenUrl, spec.ua)) {
                        val resolved = ResolvedStream(
                            url = chosenUrl,
                            userAgent = spec.ua,
                            durationSeconds = durSec,
                            bitrateKbps = (bestBr.coerceAtLeast(0)) / 1000,
                            codec = bestCodec,
                            clientLabel = spec.label,
                            fallbackUrl = secondUrl,
                            fallbackUserAgent = spec.ua
                        )
                        synchronized(streamCache) { streamCache[videoId] = now to resolved }
                        return@withContext resolved
                    } else if (chosenUrl != null) {
                        // Keep as unverified backup if Range probe timed out
                        candidates.add(
                            ResolvedStream(
                                url = chosenUrl,
                                userAgent = spec.ua,
                                durationSeconds = durSec,
                                bitrateKbps = (bestBr.coerceAtLeast(0)) / 1000,
                                codec = bestCodec,
                                clientLabel = spec.label,
                                fallbackUrl = secondUrl,
                                fallbackUserAgent = spec.ua
                            )
                        )
                    }
                } catch (e: Exception) {
                    lastErr = "${spec.label}: ${e.message ?: "failed"}"
                }
            }

            if (candidates.isNotEmpty()) {
                val best = candidates.first()
                synchronized(streamCache) { streamCache[videoId] = now to best }
                return@withContext best
            }

            // Last-resort public Piped fallback
            val pipedHosts = listOf("https://pipedapi.kavin.rocks", "https://api.piped.private.coffee")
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
                    val finalUrl = bestUrl
                    if (finalUrl != null) {
                        val resolved = ResolvedStream(
                            url = finalUrl,
                            userAgent = WEB_UA,
                            durationSeconds = json.optInt("duration", 0),
                            bitrateKbps = bestBr / 1000,
                            codec = codec,
                            clientLabel = "PIPED"
                        )
                        synchronized(streamCache) { streamCache[videoId] = now to resolved }
                        return@withContext resolved
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: lastErr
                }
            }

            throw IllegalStateException("Stream resolution failed ($lastErr)")
        }

    private fun verifyStreamReachable(urlStr: String, userAgent: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Range", "bytes=0-1023")
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = conn.responseCode
            code == 200 || code == 206
        } catch (_: Exception) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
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

    private fun collectPlaylistPanelRenderers(node: Any?, out: MutableList<Track>, seen: MutableSet<String>, limit: Int) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
                val p = node.optJSONObject("playlistPanelVideoRenderer")
                if (p != null) {
                    val id = p.optString("videoId", "")
                    if (id.length == 11 && seen.add(id)) {
                        val title = extractRunsText(p.optJSONObject("title"))
                        val owner = extractRunsText(p.optJSONObject("shortBylineText"))
                            .ifBlank { extractRunsText(p.optJSONObject("longBylineText")) }
                            .split("•").firstOrNull()?.trim().orEmpty()
                        val durStr = extractRunsText(p.optJSONObject("lengthText"))
                        if (title.isNotBlank()) {
                            out.add(
                                Track(
                                    id = id,
                                    title = title,
                                    uploader = owner.ifBlank { "YouTube Music" },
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
                    collectPlaylistPanelRenderers(node.opt(keys.next()), out, seen, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectPlaylistPanelRenderers(node.opt(i), out, seen, limit)
                }
            }
        }
    }

    private fun collectNextRelatedRenderers(node: Any?, out: MutableList<Track>, seen: MutableSet<String>, limit: Int) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
                val cv = node.optJSONObject("compactVideoRenderer")
                if (cv != null) {
                    val id = cv.optString("videoId", "")
                    if (id.length == 11 && seen.add(id)) {
                        val title = extractRunsText(cv.optJSONObject("title"))
                        val owner = extractRunsText(cv.optJSONObject("shortBylineText"))
                            .ifBlank { extractRunsText(cv.optJSONObject("longBylineText")) }
                        val durStr = extractRunsText(cv.optJSONObject("lengthText"))
                        if (title.isNotBlank() && durStr.isNotBlank()) {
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
                val lv = node.optJSONObject("lockupViewModel")
                if (lv != null) {
                    val id = lv.optString("contentId", "")
                    if (id.length == 11 && seen.add(id)) {
                        val meta = lv.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                        val title = meta?.optJSONObject("title")?.optString("content", "") ?: ""
                        val rows = meta?.optJSONObject("metadata")
                            ?.optJSONObject("contentMetadataViewModel")
                            ?.optJSONArray("metadataRows")
                        val owner = rows?.optJSONObject(0)
                            ?.optJSONArray("metadataParts")
                            ?.optJSONObject(0)
                            ?.optJSONObject("text")
                            ?.optString("content", "") ?: ""
                        if (title.isNotBlank()) {
                            out.add(
                                Track(
                                    id = id,
                                    title = title,
                                    uploader = owner.ifBlank { "YouTube" },
                                    thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                                )
                            )
                        }
                    }
                    return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    collectNextRelatedRenderers(node.opt(keys.next()), out, seen, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectNextRelatedRenderers(node.opt(i), out, seen, limit)
                }
            }
        }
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
                        if (title.isNotBlank() && durStr.isNotBlank()) {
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

    private fun postJson(urlStr: String, body: String, headers: Map<String, String>): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 12000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            for ((k, v) in headers) setRequestProperty(k, v)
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
