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

data class PcLinkStatus(
    val connected: Boolean,
    val host: String,
    val playing: Boolean = false,
    val paused: Boolean = false,
    val track: Track? = null,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val volume: Int = 80,
    val error: String? = null
)

data class PcHandoffResult(
    val ok: Boolean,
    val track: Track? = null,
    val positionSec: Double = 0.0,
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = 0,
    val audioSettings: AudioDspSettings? = null,
    val error: String? = null
)

data class PcSyncResult(
    val ok: Boolean,
    val mergedFavorites: Int = 0,
    val mergedPlaylists: Int = 0,
    val mergedCues: Int = 0,
    val mergedFeatures: Int = 0,
    val message: String = ""
)

/**
 * Resonance Link (Win <-> Android LAN Bridge).
 * Connects over local Wi-Fi to Resonance Windows server (`http://<host>`):
 * - Live PC remote status & transport controls
 * - Seamless Pull from PC / Send to PC handoff at exact timestamp
 * - Two-way Library Sync (Playlists, Favorites, Hot Cues, Sonic Features)
 */
object ResonanceLinkClient {

    fun normalizeBaseUrl(rawHost: String): String {
        val h = rawHost.trim().trimEnd('/')
        if (h.isEmpty()) return ""
        return if (h.startsWith("http://", ignoreCase = true) || h.startsWith("https://", ignoreCase = true)) {
            h
        } else {
            "http://$h"
        }
    }

    suspend fun fetchStatus(host: String): PcLinkStatus = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(host)
        if (base.isEmpty()) return@withContext PcLinkStatus(false, host, error = "Enter PC LAN IP:Port (e.g. 192.168.1.5:3000)")
        try {
            val (code, body) = httpRequest("GET", "$base/api/status", null, timeoutMs = 3500)
            if (code !in 200..299) {
                return@withContext PcLinkStatus(false, host, error = "HTTP $code from PC")
            }
            val root = JSONObject(body)
            val res = root.optJSONObject("result") ?: root
            val trObj = res.optJSONObject("meta")
                ?: res.optJSONObject("currentTrack")
                ?: res.optJSONObject("track")
            val track = trObj?.let { parseTrack(it) }
            val statusStr = res.optString("status", "").lowercase()
            val isPlaying = when (statusStr) {
                "playing" -> true
                "paused", "idle", "stopped" -> false
                else -> res.optBoolean("playing", false) && !res.optBoolean("paused", false)
            }
            val paused = when (statusStr) {
                "paused" -> true
                "playing" -> false
                else -> res.optBoolean("paused", !isPlaying && track != null)
            }
            val durSec = res.optDouble("durationSeconds", Double.NaN).let { d ->
                if (!d.isNaN() && d > 0.0) d
                else res.optDouble("duration", track?.durationSeconds?.toDouble() ?: 0.0)
            }.coerceAtLeast(0.0)
            PcLinkStatus(
                connected = true,
                host = host,
                playing = isPlaying,
                paused = paused,
                track = track,
                positionSec = res.optDouble("position", res.optDouble("timePos", 0.0)).coerceAtLeast(0.0),
                durationSec = durSec,
                volume = res.optInt("volume", 80).coerceIn(0, 100)
            )
        } catch (e: Exception) {
            PcLinkStatus(false, host, error = e.message ?: "Unable to reach PC")
        }
    }

    suspend fun sendRemoteCommand(host: String, path: String, bodyJson: String? = null): Boolean =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(host)
            if (base.isEmpty()) return@withContext false
            try {
                val normPath = if (path.startsWith("/")) path else "/$path"
                val (code, _) = httpRequest("POST", "$base$normPath", bodyJson ?: "{}", timeoutMs = 4000)
                code in 200..299
            } catch (_: Exception) {
                false
            }
        }

    suspend fun skipOnPc(host: String, delta: Int): Boolean = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(host)
        if (base.isEmpty() || delta == 0) return@withContext false
        try {
            val action = if (delta > 0) "next" else "prev"
            val cmdBody = JSONObject().apply { put("action", action) }.toString()
            val (cmdCode, cmdResp) = httpRequest("POST", "$base/api/link/command", cmdBody, timeoutMs = 8000)
            if (cmdCode in 200..299) {
                val ok = try {
                    if (cmdResp.isBlank()) true else JSONObject(cmdResp).optBoolean("ok", true)
                } catch (_: Exception) {
                    true
                }
                return@withContext ok
            }
            if (cmdCode != 404) return@withContext false

            // Legacy PC server fallback (no /api/link/command endpoint)
            val (qCode, qBody) = httpRequest("GET", "$base/api/queue", null, timeoutMs = 4000)
            if (qCode !in 200..299) return@withContext false
            val qRoot = JSONObject(qBody)
            val qRes = qRoot.optJSONObject("result") ?: qRoot
            val qArr = qRes.optJSONArray("queue") ?: return@withContext false
            if (qArr.length() == 0) return@withContext false
            val curIdx = qRes.optInt("currentIndex", qRes.optInt("queueIndex", 0))
            val nextIdx = (curIdx + delta).coerceIn(0, qArr.length() - 1)
            val targetObj = qArr.optJSONObject(nextIdx) ?: return@withContext false
            val targetTrack = parseTrack(targetObj) ?: return@withContext false

            val syncBody = JSONObject().apply {
                put("queue", qArr)
                put("queueIndex", nextIdx)
                put("currentIndex", nextIdx)
            }
            httpRequest("POST", "$base/api/queue/sync", syncBody.toString(), timeoutMs = 4000)

            val playBody = JSONObject().apply {
                put("query", if (targetTrack.id.length == 11) "https://www.youtube.com/watch?v=${targetTrack.id}" else targetTrack.id)
                put("track", trackToPayload(targetTrack))
            }
            val (pCode, _) = httpRequest("POST", "$base/api/play", playBody.toString(), timeoutMs = 10000)
            pCode in 200..299
        } catch (_: Exception) {
            false
        }
    }

    suspend fun pullFromPc(host: String): PcHandoffResult = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(host)
        if (base.isEmpty()) return@withContext PcHandoffResult(false, error = "No PC host configured")
        try {
            val (code, body) = httpRequest("GET", "$base/api/link/handoff?pause=1", null, timeoutMs = 5000)
            if (code in 200..299) {
                val root = JSONObject(body)
                val res = root.optJSONObject("result") ?: root
                val track = (res.optJSONObject("track")
                    ?: res.optJSONObject("meta")
                    ?: res.optJSONObject("currentTrack"))?.let { parseTrack(it) }
                val pos = res.optDouble("position", res.optDouble("positionSec", 0.0)).coerceAtLeast(0.0)
                val queueArr = res.optJSONArray("queue")
                val qList = mutableListOf<Track>()
                if (queueArr != null) {
                    for (i in 0 until queueArr.length()) {
                        queueArr.optJSONObject(i)?.let { parseTrack(it) }?.let { qList.add(it) }
                    }
                }
                val qIdx = res.optInt("queueIndex", 0)
                val pulledAudio = (res.optJSONObject("audioSettings") ?: res.optJSONObject("dsp"))?.let { parseAudioSettings(it) }
                if (track == null && qList.isEmpty()) {
                    return@withContext PcHandoffResult(false, error = "PC is not playing a track right now")
                }
                return@withContext PcHandoffResult(
                    ok = true,
                    track = track ?: qList.getOrNull(qIdx.coerceIn(0, qList.lastIndex)),
                    positionSec = pos,
                    queue = qList,
                    queueIndex = qIdx,
                    audioSettings = pulledAudio
                )
            }

            // Graceful fallback for older Resonance Windows servers without /api/link/handoff
            if (code == 404) {
                val st = fetchStatus(host)
                if (!st.connected || st.track == null) {
                    return@withContext PcHandoffResult(false, error = st.error ?: "No active PC track")
                }
                sendRemoteCommand(host, "/api/pause")
                return@withContext PcHandoffResult(
                    ok = true,
                    track = st.track,
                    positionSec = st.positionSec,
                    queue = listOf(st.track),
                    queueIndex = 0
                )
            }
            PcHandoffResult(false, error = "PC handoff returned HTTP $code")
        } catch (e: Exception) {
            PcHandoffResult(false, error = e.message ?: "Pull from PC failed")
        }
    }

    suspend fun sendToPc(
        host: String,
        track: Track,
        posSec: Double,
        queue: List<Track>,
        queueIndex: Int,
        dsp: AudioDspSettings
    ): Boolean = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(host)
        if (base.isEmpty()) return@withContext false
        if (track.source == "local") return@withContext false

        try {
            val filteredQueue = queue.filter { it.source != "local" }.take(100)
            val remappedIndex = filteredQueue.indexOfFirst { it.id == track.id }
                .takeIf { it >= 0 }
                ?: queueIndex.coerceIn(0, (filteredQueue.size - 1).coerceAtLeast(0))

            val payload = JSONObject().apply {
                put("track", trackToPayload(track))
                put("position", posSec.coerceAtLeast(0.0))
                put("queueIndex", remappedIndex)
                put("queue", JSONArray().apply {
                    filteredQueue.forEach { put(trackToPayload(it)) }
                })
                put("audioSettings", JSONObject().apply {
                    put("speed", dsp.speed.toDouble())
                    put("pitchCorrection", !dsp.tapeLink)
                    put("pitchSemitones", dsp.pitchSemitones.toDouble())
                    put("reverbMix", dsp.reverbMix)
                    put("vibe", dsp.vibe)
                    put("eqPreset", dsp.eqPreset)
                    put("eqBands", JSONArray().apply { dsp.eqBands.forEach { put(it) } })
                    put("autoEqProfile", ResonanceDspProcessor.normalizeProfileId(dsp.autoEqProfile))
                    put("preampDb", dsp.preampDb.toDouble())
                    put("stereoBalance", dsp.stereoBalance.toDouble())
                    put("monoDownmix", dsp.monoDownmix)
                    put("stereoWidth", dsp.stereoWidth)
                    put("haasWidener", dsp.haasWidener)
                    put("subBassBoost", dsp.subBassBoost)
                    put("vocalPresence", dsp.vocalPresence)
                    put("tubeWarmth", dsp.tubeWarmth)
                    put("compressorPunch", dsp.compressorPunch)
                    put("crossfeed", dsp.crossfeed)
                    put("crossfeedStrength", dsp.crossfeedStrength)
                    put("vocalReduction", dsp.vocalReduction)
                    put("vocalCutStrength", dsp.vocalCutStrength)
                    put("lofiCassette", dsp.lofiCassette)
                    put("lofiGrit", dsp.lofiGrit)
                    put("orbit8d", dsp.orbit8d)
                    put("orbitSpeed", dsp.orbitSpeed.toDouble())
                })
            }

            val (code, _) = httpRequest("POST", "$base/api/link/handoff", payload.toString(), timeoutMs = 8000)
            if (code in 200..299) return@withContext true

            // Fallback to /api/play + /api/seek if older server
            if (code == 404) {
                val playBody = JSONObject().apply {
                    put("query", "https://www.youtube.com/watch?v=${track.id}")
                    put("track", trackToPayload(track))
                }
                val (playCode, _) = httpRequest("POST", "$base/api/play", playBody.toString(), timeoutMs = 12000)
                if (playCode in 200..299) {
                    if (posSec > 2.0) {
                        val seekBody = JSONObject().apply { put("position", posSec) }
                        httpRequest("POST", "$base/api/seek", seekBody.toString(), timeoutMs = 4000)
                    }
                    return@withContext true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun syncLibrary(
        host: String,
        localStore: LocalStore,
        featureStore: FeatureStore
    ): PcSyncResult = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(host)
        if (base.isEmpty()) return@withContext PcSyncResult(false, message = "Enter PC LAN IP:Port first")

        try {
            val localFavs = localStore.getFavorites().filter { it.source != "local" }
            val localPlaylists = localStore.getPlaylists()
            val localCues = featureStore.getAllHotCues()
            val localFeatures = featureStore.getAllSonicFeatures()

            val payload = JSONObject().apply {
                put("favorites", JSONArray().apply { localFavs.forEach { put(localStore.trackToJson(it)) } })
                put("playlists", JSONArray().apply {
                    for (pl in localPlaylists) {
                        put(JSONObject().apply {
                            put("id", pl.id)
                            put("name", pl.name)
                            put("description", pl.description)
                            put("createdAt", pl.createdAt)
                            put("tracks", JSONArray().apply {
                                pl.tracks.filter { it.source != "local" }.forEach { put(localStore.trackToJson(it)) }
                            })
                        })
                    }
                })
                put("hotCues", JSONObject().apply {
                    for ((tid, cues) in localCues) {
                        put(tid, JSONArray().apply {
                            cues.forEach { c ->
                                put(JSONObject().apply {
                                    put("pad", c.pad)
                                    put("timeSec", c.timeSec)
                                    put("note", c.note)
                                })
                            }
                        })
                    }
                })
                put("trackFeatures", JSONObject().apply {
                    for ((tid, f) in localFeatures) {
                        put(tid, featureStore.featureToJson(f))
                    }
                })
            }

            val (code, body) = httpRequest("POST", "$base/api/link/sync", payload.toString(), timeoutMs = 10000)
            if (code !in 200..299) {
                return@withContext PcSyncResult(false, message = "PC sync endpoint returned HTTP $code")
            }

            val root = JSONObject(body)
            val res = root.optJSONObject("result") ?: root

            // 1. Merge Favorites
            var mergedFavs = 0
            val srvFavs = res.optJSONArray("favorites")
            if (srvFavs != null) {
                val cur = localStore.getFavorites()
                val seen = cur.map { it.id }.toMutableSet()
                for (i in 0 until srvFavs.length()) {
                    val tr = srvFavs.optJSONObject(i)?.let { parseTrack(it) } ?: continue
                    if (seen.add(tr.id)) {
                        cur.add(tr)
                        mergedFavs++
                    }
                }
                if (mergedFavs > 0) localStore.saveFavorites(cur)
            }

            // 2. Merge Playlists (by id or case-insensitive name)
            var mergedPls = 0
            val srvPls = res.optJSONArray("playlists")
            if (srvPls != null) {
                val curPls = localStore.getPlaylists()
                for (i in 0 until srvPls.length()) {
                    val po = srvPls.optJSONObject(i) ?: continue
                    val pId = po.optString("id", "")
                    val pName = po.optString("name", "Synced Playlist").ifBlank { "Synced Playlist" }
                    val tArr = po.optJSONArray("tracks") ?: JSONArray()
                    val incomingTracks = mutableListOf<Track>()
                    for (j in 0 until tArr.length()) {
                        tArr.optJSONObject(j)?.let { parseTrack(it) }?.let { incomingTracks.add(it) }
                    }
                    val existing = curPls.find { (pId.isNotBlank() && it.id == pId) || it.name.equals(pName, ignoreCase = true) }
                    if (existing != null) {
                        val seenT = existing.tracks.map { it.id }.toMutableSet()
                        var changed = false
                        for (t in incomingTracks) {
                            if (seenT.add(t.id)) {
                                existing.tracks.add(t)
                                changed = true
                            }
                        }
                        if (changed) mergedPls++
                    } else if (incomingTracks.isNotEmpty()) {
                        curPls.add(
                            Playlist(
                                id = pId.ifBlank { java.util.UUID.randomUUID().toString() },
                                name = pName,
                                description = po.optString("description", "Synced from PC"),
                                tracks = incomingTracks.distinctBy { it.id }.toMutableList(),
                                createdAt = po.optLong("createdAt", System.currentTimeMillis())
                            )
                        )
                        mergedPls++
                    }
                }
                localStore.savePlaylists(curPls)
            }

            // 3. Merge Hot Cues
            val cuesObj = res.optJSONObject("hotCues") ?: res.optJSONObject("cues")
            var mergedCues = 0
            if (cuesObj != null) {
                val incomingMap = mutableMapOf<String, List<CuePoint>>()
                val keys = cuesObj.keys()
                while (keys.hasNext()) {
                    val tid = keys.next()
                    val arr = cuesObj.optJSONArray(tid) ?: continue
                    val list = mutableListOf<CuePoint>()
                    for (i in 0 until arr.length()) {
                        val co = arr.optJSONObject(i) ?: continue
                        val pad = co.optInt("pad", i + 1)
                        val tSec = co.optDouble("timeSec", co.optDouble("time", -1.0))
                        if (pad in 1..4 && tSec >= 0.0) {
                            list.add(CuePoint(pad, tSec, co.optString("note", "")))
                        }
                    }
                    if (list.isNotEmpty()) incomingMap[tid] = list
                }
                mergedCues = featureStore.mergeHotCues(incomingMap)
            }

            // 4. Merge Sonic Features
            val featObj = res.optJSONObject("sonicFeatures") ?: res.optJSONObject("trackFeatures")
            var mergedFeats = 0
            if (featObj != null) {
                val incomingFeat = mutableMapOf<String, TrackSonicFeatures>()
                val keys = featObj.keys()
                while (keys.hasNext()) {
                    val tid = keys.next()
                    featObj.optJSONObject(tid)?.let { incomingFeat[tid] = featureStore.jsonToFeature(it) }
                }
                mergedFeats = featureStore.mergeSonicFeatures(incomingFeat)
            }

            PcSyncResult(
                ok = true,
                mergedFavorites = mergedFavs,
                mergedPlaylists = mergedPls,
                mergedCues = mergedCues,
                mergedFeatures = mergedFeats,
                message = "Synced · +$mergedFavs favs, +$mergedPls playlists, +$mergedCues cues, +$mergedFeats sonic profiles"
            )
        } catch (e: Exception) {
            PcSyncResult(false, message = "Sync failed: ${e.message ?: "connection error"}")
        }
    }

    private fun parseAudioSettings(o: JSONObject): AudioDspSettings {
        val bands = IntArray(10)
        val bArr = o.optJSONArray("eqBands")
        if (bArr != null) {
            if (bArr.length() == 5) {
                val b = IntArray(5) { bArr.optInt(it, 0).coerceIn(-12, 12) }
                intArrayOf(
                    b[0], b[0], (b[0] + b[1]) / 2, b[1], (b[1] + b[2]) / 2,
                    b[2], (b[2] + b[3]) / 2, b[3], (b[3] + b[4]) / 2, b[4]
                ).copyInto(bands)
            } else {
                for (i in 0 until minOf(10, bArr.length())) {
                    bands[i] = bArr.optInt(i, 0).coerceIn(-12, 12)
                }
            }
        }
        val tapeLink = if (o.has("pitchCorrection")) {
            !o.optBoolean("pitchCorrection", true)
        } else {
            o.optBoolean("tapeLink", false)
        }
        return AudioDspSettings(
            speed = o.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            pitchSemitones = o.optDouble("pitchSemitones", 0.0).toFloat().coerceIn(-12f, 12f),
            tapeLink = tapeLink,
            reverbMix = o.optInt("reverbMix", 0).coerceIn(0, 100),
            vibe = o.optString("vibe", "normal").ifBlank { "normal" },
            eqPreset = o.optString("eqPreset", "flat").ifBlank { "flat" },
            eqBands = bands,
            autoEqProfile = ResonanceDspProcessor.normalizeProfileId(o.optString("autoEqProfile", "off")),
            preampDb = o.optDouble("preampDb", 0.0).toFloat().coerceIn(-12f, 12f),
            stereoBalance = o.optDouble("stereoBalance", 0.0).toFloat().coerceIn(-1f, 1f),
            monoDownmix = o.optBoolean("monoDownmix", false),
            stereoWidth = o.optInt("stereoWidth", 100).coerceIn(0, 200),
            haasWidener = o.optBoolean("haasWidener", false),
            subBassBoost = o.optInt("subBassBoost", 0).coerceIn(0, 100),
            vocalPresence = o.optInt("vocalPresence", 0).coerceIn(0, 100),
            tubeWarmth = o.optInt("tubeWarmth", 0).coerceIn(0, 100),
            compressorPunch = o.optInt("compressorPunch", 0).coerceIn(0, 100),
            crossfeed = o.optBoolean("crossfeed", false),
            crossfeedStrength = o.optInt("crossfeedStrength", 55).coerceIn(10, 100),
            vocalReduction = o.optBoolean("vocalReduction", false),
            vocalCutStrength = o.optInt("vocalCutStrength", 85).coerceIn(20, 100),
            lofiCassette = o.optBoolean("lofiCassette", false),
            lofiGrit = o.optInt("lofiGrit", 55).coerceIn(10, 100),
            orbit8d = o.optBoolean("orbit8d", false),
            orbitSpeed = o.optDouble("orbitSpeed", 0.22).toFloat().coerceIn(0.05f, 0.60f)
        )
    }

    private fun parseTrack(o: JSONObject): Track? {
        val id = o.optString("id", "").ifBlank {
            YouTubeExtractor.extractVideoId(o.optString("url", "")) ?: ""
        }
        if (id.isBlank()) return null
        val durSec = o.optInt("durationSeconds", o.optInt("duration", 0))
        val durStr = o.optString("durationText", "").ifBlank {
            if (durSec > 0) "${durSec / 60}:${String.format("%02d", durSec % 60)}" else ""
        }
        return Track(
            id = id,
            title = o.optString("title", "Track ($id)").ifBlank { "Track ($id)" },
            uploader = o.optString("uploader", o.optString("artist", "YouTube")).ifBlank { "YouTube" },
            duration = durStr,
            durationSeconds = durSec,
            thumbnail = o.optString("thumbnail", "").ifBlank {
                if (id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else ""
            }
        )
    }

    private fun trackToPayload(t: Track): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("uploader", t.uploader)
        put("artist", t.uploader)
        put("duration", t.duration)
        put("durationSeconds", t.durationSeconds)
        put("thumbnail", t.thumbnail)
        if (t.id.length == 11) put("url", "https://www.youtube.com/watch?v=${t.id}")
    }

    private fun httpRequest(method: String, urlStr: String, body: String?, timeoutMs: Int): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "Resonance-Android/1.1.1")
                setRequestProperty("Accept", "application/json")
                if (body != null && method != "GET") {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (body != null && method != "GET") {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else ""
            return code to text
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
