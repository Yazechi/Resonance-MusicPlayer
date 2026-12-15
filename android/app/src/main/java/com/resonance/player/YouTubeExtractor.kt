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
    val clientLabel: String = "VISIONOS",
    val fallbackUrl: String? = null,
    val fallbackUserAgent: String? = null
)

data class ImportedPlaylistResult(
    val title: String,
    val tracks: List<Track>
)

object YouTubeExtractor {
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private const val VISIONOS_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    private const val IOS_UA =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val ANDROID_UA =
        "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"

    private val streamCache = mutableMapOf<String, Pair<Long, ResolvedStream>>()
    private val similarCache = mutableMapOf<String, Pair<Long, List<Track>>>()

    @Volatile
    private var cachedVisitorData: String = ""

    @Volatile
    private var visitorFetchedAt: Long = 0L

    fun invalidateStreamCache(videoId: String) {
        synchronized(streamCache) { streamCache.remove(videoId) }
    }

    private fun ensureVisitorData(forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedVisitorData.isNotBlank() && now - visitorFetchedAt < 25 * 60 * 1000L) {
            return cachedVisitorData
        }
        try {
            val body = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "VISIONOS")
                        put("clientVersion", "1.02")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
            }
            val resp = postJson(
                urlStr = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
                body = body.toString(),
                headers = mapOf(
                    "User-Agent" to VISIONOS_UA,
                    "X-YouTube-Client-Name" to "101",
                    "X-YouTube-Client-Version" to "1.02"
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

    /**
     * Native YouTube / YouTube Music playlist importer via Innertube /browse (VL<playlistId>).
     * Handles both modern lockupViewModel and classic playlistVideoRenderer entries + continuations.
     */
    suspend fun fetchYouTubePlaylist(urlOrId: String, maxTracks: Int = 200): ImportedPlaylistResult =
        withContext(Dispatchers.IO) {
            val playlistId = extractPlaylistId(urlOrId)
                ?: throw IllegalArgumentException("Could not find a YouTube playlist ID in that URL")

            val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
            val body = JSONObject().apply {
                put("browseId", browseId)
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20250310.01.00")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
            }
            val headers = mapOf(
                "User-Agent" to WEB_UA,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            )
            val resp = postJson("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", body.toString(), headers)
            val root = JSONObject(resp)

            val title = root.optJSONObject("metadata")
                ?.optJSONObject("playlistMetadataRenderer")
                ?.optString("title", "")
                ?.takeIf { it.isNotBlank() }
                ?: root.optJSONObject("header")
                    ?.optJSONObject("playlistHeaderRenderer")
                    ?.let { extractRunsText(it.optJSONObject("title")) }
                    ?.takeIf { it.isNotBlank() }
                ?: "YouTube Playlist"

            val tracks = mutableListOf<Track>()
            val seen = mutableSetOf<String>()
            collectPlaylistTracks(root, tracks, seen, maxTracks)

            // Follow continuation token once if playlist has >100 items
            var contToken = findContinuationToken(root)
            var pages = 0
            while (!contToken.isNullOrBlank() && tracks.size < maxTracks && pages < 2) {
                pages++
                try {
                    val cBody = JSONObject().apply {
                        put("continuation", contToken)
                        put("context", JSONObject().apply {
                            put("client", JSONObject().apply {
                                put("clientName", "WEB")
                                put("clientVersion", "2.20250310.01.00")
                                put("hl", "en")
                                put("gl", "US")
                            })
                        })
                    }
                    val cResp = postJson("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", cBody.toString(), headers)
                    val cRoot = JSONObject(cResp)
                    val before = tracks.size
                    collectPlaylistTracks(cRoot, tracks, seen, maxTracks)
                    if (tracks.size == before) break
                    contToken = findContinuationToken(cRoot)
                } catch (_: Exception) {
                    break
                }
            }

            if (tracks.isEmpty()) {
                throw IllegalStateException("Playlist is empty or private")
            }
            ImportedPlaylistResult(title = title, tracks = tracks)
        }

    fun extractPlaylistId(input: String): String? {
        val raw = input.trim()
        if (Regex("^(PL|OLAK5uy_|RDCLAK5uy_|UU|FL|LL)[A-Za-z0-9_-]{8,}$").matches(raw)) return raw
        val m = Regex("[?&]list=([A-Za-z0-9_-]+)").find(raw)
        return m?.groupValues?.getOrNull(1)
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

    /**
     * Resolves a full-song ExoPlayer-playable audio stream (unthrottled, HTTP 200/206 from byte 0 to EOF).
     * Uses VISIONOS (client 101) with fresh visitorData — zero PO-token 403 wall — verified with
     * open-ended Range: bytes=0- matching ExoPlayer's real request.
     */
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

            var visitorData = ensureVisitorData(forceRefresh = preferAlternative)

            data class ClientSpec(
                val label: String,
                val clientName: String,
                val clientVersion: String,
                val clientIdHeader: String,
                val ua: String,
                val extra: Map<String, Any>
            )

            // VISIONOS (client 101) has GVS_PO_TOKEN_POLICY=False & REQUIRE_JS_PLAYER=False:
            // returns full-song HTTP 200/206 streams for AAC (itag 140) and OPUS (itag 251).
            val visionOsSpec = ClientSpec(
                label = "VISIONOS",
                clientName = "VISIONOS",
                clientVersion = "1.02",
                clientIdHeader = "101",
                ua = VISIONOS_UA,
                extra = mapOf(
                    "deviceMake" to "Apple",
                    "deviceModel" to "RealityDevice17,1",
                    "osName" to "visionOS",
                    "osVersion" to "26.5.23O471"
                )
            )
            val iosSpec = ClientSpec(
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
            )
            val androidSpec = ClientSpec(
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
            )

            val clients = listOf(visionOsSpec, visionOsSpec, iosSpec, androidSpec)
            var lastErr = "Unable to resolve audio stream"

            for ((attemptIdx, spec) in clients.withIndex()) {
                try {
                    // On 2nd VISIONOS attempt, force a brand new visitorData token
                    if (attemptIdx == 1) {
                        visitorData = ensureVisitorData(forceRefresh = true)
                    }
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

                    // Collect ranked audio candidates so we can verify ExoPlayer open-range reachability
                    data class FormatCandidate(
                        val url: String,
                        val score: Int,
                        val br: Int,
                        val codec: String,
                        val dur: Int
                    )
                    val ranked = mutableListOf<FormatCandidate>()

                    fun scan(arr: JSONArray, audioOnly: Boolean) {
                        for (i in 0 until arr.length()) {
                            val f = arr.optJSONObject(i) ?: continue
                            val url = f.optString("url", "")
                            if (url.isBlank() || url.contains(".m3u8")) continue
                            val mime = f.optString("mimeType", "")
                            if (audioOnly && !mime.startsWith("audio/")) continue
                            val br = f.optInt("bitrate", 0)
                            // Prefer AAC (mp4a / itag 140) first for rock-solid Android hardware decoding,
                            // or Opus (itag 251) on retry
                            val codecBonus = when {
                                !preferAlternative && mime.contains("mp4a") -> 40000
                                preferAlternative && mime.contains("opus") -> 40000
                                mime.contains("opus") -> 28000
                                mime.contains("mp4a") -> 24000
                                else -> 0
                            }
                            val codec = when {
                                mime.contains("mp4a") -> "AAC"
                                mime.contains("opus") -> "OPUS"
                                else -> "AUDIO"
                            }
                            val fDur = if (durSec > 0) durSec
                            else (f.optString("approxDurationMs").toLongOrNull() ?: 0L).toInt() / 1000
                            ranked.add(FormatCandidate(url, br + codecBonus, br, codec, fDur))
                        }
                    }

                    scan(adaptive, true)
                    if (ranked.isEmpty()) scan(formats, false)
                    ranked.sortByDescending { it.score }

                    for (cand in ranked.take(3)) {
                        if (verifyOpenRangeStream(cand.url, spec.ua)) {
                            val backup = ranked.firstOrNull { it.url != cand.url }?.url
                            val resolved = ResolvedStream(
                                url = cand.url,
                                userAgent = spec.ua,
                                durationSeconds = cand.dur,
                                bitrateKbps = (cand.br.coerceAtLeast(0)) / 1000,
                                codec = cand.codec,
                                clientLabel = spec.label,
                                fallbackUrl = backup,
                                fallbackUserAgent = spec.ua
                            )
                            synchronized(streamCache) { streamCache[videoId] = now to resolved }
                            return@withContext resolved
                        }
                    }
                    lastErr = "${spec.label}: HTTP 403 on open range"
                } catch (e: Exception) {
                    lastErr = "${spec.label}: ${e.message ?: "failed"}"
                }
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
                    if (finalUrl != null && verifyOpenRangeStream(finalUrl, WEB_UA)) {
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

    /**
     * Tests with open-ended "Range: bytes=0-" — the EXACT request ExoPlayer makes.
     * Immediately rejects PO-token-blocked URLs that return HTTP 403 on open ranges.
     */
    private fun verifyOpenRangeStream(urlStr: String, userAgent: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Range", "bytes=0-")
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

    private fun collectPlaylistTracks(node: Any?, out: MutableList<Track>, seen: MutableSet<String>, limit: Int) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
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
                val pv = node.optJSONObject("playlistVideoRenderer")
                if (pv != null) {
                    val id = pv.optString("videoId", "")
                    if (id.length == 11 && seen.add(id)) {
                        val title = extractRunsText(pv.optJSONObject("title"))
                        val owner = extractRunsText(pv.optJSONObject("shortBylineText"))
                        val durStr = extractRunsText(pv.optJSONObject("lengthText"))
                        if (title.isNotBlank()) {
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
                    collectPlaylistTracks(node.opt(keys.next()), out, seen, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectPlaylistTracks(node.opt(i), out, seen, limit)
                }
            }
        }
    }

    private fun findContinuationToken(node: Any?): String? {
        if (node == null) return null
        when (node) {
            is JSONObject -> {
                val cc = node.optJSONObject("continuationCommand")
                if (cc != null) {
                    val tok = cc.optString("token", "")
                    if (tok.isNotBlank()) return tok
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val hit = findContinuationToken(node.opt(keys.next()))
                    if (hit != null) return hit
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val hit = findContinuationToken(node.opt(i))
                    if (hit != null) return hit
                }
            }
        }
        return null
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
