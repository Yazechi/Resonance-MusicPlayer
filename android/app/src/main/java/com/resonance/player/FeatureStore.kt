package com.resonance.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Companion local persistence store for all Zero-Gemini Resonance features.
 * Keeps filesDir JSON stores cleanly separated from LocalStore (favorites/playlists/history).
 */
class FeatureStore(context: Context) {
    private val prefs = context.getSharedPreferences("resonance_feature_prefs", Context.MODE_PRIVATE)
    private val dspFile = File(context.filesDir, "track_dsp_memory.json")
    private val cuesFile = File(context.filesDir, "hot_cues.json")
    private val featuresFile = File(context.filesDir, "track_features.json")
    private val localTracksFile = File(context.filesDir, "local_tracks.json")
    private val linerNotesFile = File(context.filesDir, "liner_notes_cache.json")

    private val lock = Any()

    // ── SharedPreferences Settings ────────────────────────────────────────
    var sponsorBlockEnabled: Boolean
        get() = prefs.getBoolean("sponsor_block_enabled", true)
        set(value) = prefs.edit().putBoolean("sponsor_block_enabled", value).apply()

    var crossfadeSec: Int
        get() = prefs.getInt("crossfade_sec", 0).let { if (it in listOf(0, 2, 4, 6)) it else 0 }
        set(value) = prefs.edit().putInt("crossfade_sec", value.coerceIn(0, 6)).apply()

    var vaultDiggerShuffle: Boolean
        get() = prefs.getBoolean("vault_digger_shuffle", true)
        set(value) = prefs.edit().putBoolean("vault_digger_shuffle", value).apply()

    var perTrackAudioMemory: Boolean
        get() = prefs.getBoolean("per_track_audio_memory", true)
        set(value) = prefs.edit().putBoolean("per_track_audio_memory", value).apply()

    var listenBrainzToken: String
        get() = prefs.getString("listenbrainz_token", "") ?: ""
        set(value) = prefs.edit().putString("listenbrainz_token", value.trim()).apply()

    var linkHost: String
        get() = prefs.getString("link_host", "") ?: ""
        set(value) = prefs.edit().putString("link_host", value.trim()).apply()

    var romanizationEnabled: Boolean
        get() = prefs.getBoolean("romanization_enabled", false)
        set(value) = prefs.edit().putBoolean("romanization_enabled", value).apply()

    // ── Per-Track Audio DSP Memory ────────────────────────────────────────
    fun getTrackDsp(trackId: String): AudioDspSettings? {
        if (trackId.isBlank()) return null
        return synchronized(lock) {
            val root = readJsonObject(dspFile)
            root.optJSONObject(trackId)?.let { jsonToDsp(it) }
        }
    }

    fun saveTrackDsp(trackId: String, settings: AudioDspSettings) {
        if (trackId.isBlank()) return
        synchronized(lock) {
            val root = readJsonObject(dspFile)
            root.put(trackId, dspToJson(settings))
            trimJsonObject(root, maxEntries = 200)
            writeJsonObject(dspFile, root)
        }
    }

    fun removeTrackDsp(trackId: String) {
        if (trackId.isBlank()) return
        synchronized(lock) {
            val root = readJsonObject(dspFile)
            root.remove(trackId)
            writeJsonObject(dspFile, root)
        }
    }

    fun dspToJson(d: AudioDspSettings): JSONObject = JSONObject().apply {
        put("speed", d.speed.toDouble())
        put("pitchSemitones", d.pitchSemitones.toDouble())
        put("tapeLink", d.tapeLink)
        put("reverbMix", d.reverbMix)
        put("vibe", d.vibe)
        put("eqPreset", d.eqPreset)
        put("eqBands", JSONArray().apply { d.eqBands.forEach { put(it) } })
        put("autoEqProfile", d.autoEqProfile)
        put("crossfeed", d.crossfeed)
        put("vocalReduction", d.vocalReduction)
        put("lofiCassette", d.lofiCassette)
        put("orbit8d", d.orbit8d)
        put("perTrackMemory", d.perTrackMemory)
    }

    fun jsonToDsp(o: JSONObject): AudioDspSettings {
        val bands = IntArray(5)
        val bArr = o.optJSONArray("eqBands")
        if (bArr != null) {
            for (i in 0 until minOf(5, bArr.length())) {
                bands[i] = bArr.optInt(i, 0).coerceIn(-12, 12)
            }
        }
        return AudioDspSettings(
            speed = o.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            pitchSemitones = o.optDouble("pitchSemitones", 0.0).toFloat().coerceIn(-12f, 12f),
            tapeLink = o.optBoolean("tapeLink", false),
            reverbMix = o.optInt("reverbMix", 0).coerceIn(0, 100),
            vibe = o.optString("vibe", "normal"),
            eqPreset = o.optString("eqPreset", "flat"),
            eqBands = bands,
            autoEqProfile = ResonanceDspProcessor.normalizeProfileId(o.optString("autoEqProfile", "off")),
            crossfeed = o.optBoolean("crossfeed", false),
            vocalReduction = o.optBoolean("vocalReduction", false),
            lofiCassette = o.optBoolean("lofiCassette", false),
            orbit8d = o.optBoolean("orbit8d", false),
            perTrackMemory = o.optBoolean("perTrackMemory", perTrackAudioMemory)
        )
    }

    // ── Hot Cues (Pads 1..4 per track) ────────────────────────────────────
    fun getHotCues(trackId: String): List<CuePoint> {
        if (trackId.isBlank()) return emptyList()
        return synchronized(lock) {
            val root = readJsonObject(cuesFile)
            val arr = root.optJSONArray(trackId) ?: return@synchronized emptyList()
            parseCueArray(arr)
        }
    }

    fun getAllHotCues(): Map<String, List<CuePoint>> {
        return synchronized(lock) {
            val root = readJsonObject(cuesFile)
            val out = mutableMapOf<String, List<CuePoint>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                root.optJSONArray(k)?.let { arr ->
                    val list = parseCueArray(arr)
                    if (list.isNotEmpty()) out[k] = list
                }
            }
            out
        }
    }

    fun setHotCue(trackId: String, pad: Int, timeSec: Double, note: String = "") {
        if (trackId.isBlank() || pad !in 1..4) return
        synchronized(lock) {
            val root = readJsonObject(cuesFile)
            val list = root.optJSONArray(trackId)?.let { parseCueArray(it).toMutableList() } ?: mutableListOf()
            list.removeAll { it.pad == pad }
            list.add(CuePoint(pad = pad, timeSec = timeSec.coerceAtLeast(0.0), note = note.trim()))
            list.sortBy { it.pad }
            root.put(trackId, cueListToJson(list))
            writeJsonObject(cuesFile, root)
        }
    }

    fun clearHotCue(trackId: String, pad: Int) {
        if (trackId.isBlank()) return
        synchronized(lock) {
            val root = readJsonObject(cuesFile)
            val list = root.optJSONArray(trackId)?.let { parseCueArray(it).toMutableList() } ?: return
            list.removeAll { it.pad == pad }
            if (list.isEmpty()) root.remove(trackId) else root.put(trackId, cueListToJson(list))
            writeJsonObject(cuesFile, root)
        }
    }

    fun mergeHotCues(incoming: Map<String, List<CuePoint>>): Int {
        if (incoming.isEmpty()) return 0
        var merged = 0
        synchronized(lock) {
            val root = readJsonObject(cuesFile)
            for ((trackId, cues) in incoming) {
                val existing = root.optJSONArray(trackId)?.let { parseCueArray(it).toMutableList() } ?: mutableListOf()
                val byPad = existing.associateBy { it.pad }.toMutableMap()
                for (c in cues) {
                    if (c.pad in 1..4 && !byPad.containsKey(c.pad)) {
                        byPad[c.pad] = c
                        merged++
                    }
                }
                val finalList = byPad.values.sortedBy { it.pad }
                if (finalList.isNotEmpty()) root.put(trackId, cueListToJson(finalList))
            }
            writeJsonObject(cuesFile, root)
        }
        return merged
    }

    private fun parseCueArray(arr: JSONArray): List<CuePoint> {
        val out = mutableListOf<CuePoint>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pad = o.optInt("pad", i + 1)
            val timeSec = o.optDouble("timeSec", o.optDouble("time", -1.0))
            if (pad in 1..4 && timeSec >= 0.0) {
                out.add(CuePoint(pad = pad, timeSec = timeSec, note = o.optString("note", "")))
            }
        }
        return out.sortedBy { it.pad }
    }

    private fun cueListToJson(list: List<CuePoint>): JSONArray = JSONArray().apply {
        for (c in list) {
            put(JSONObject().apply {
                put("pad", c.pad)
                put("timeSec", c.timeSec)
                put("note", c.note)
            })
        }
    }

    // ── Local Sonic Features (BPM / Energy / Brightness / Bass) ───────────
    fun getSonicFeatures(trackId: String): TrackSonicFeatures? {
        if (trackId.isBlank()) return null
        return synchronized(lock) {
            val root = readJsonObject(featuresFile)
            root.optJSONObject(trackId)?.let { jsonToFeature(it) }
        }
    }

    fun getAllSonicFeatures(): Map<String, TrackSonicFeatures> {
        return synchronized(lock) {
            val root = readJsonObject(featuresFile)
            val out = mutableMapOf<String, TrackSonicFeatures>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                root.optJSONObject(k)?.let { out[k] = jsonToFeature(it) }
            }
            out
        }
    }

    fun saveSonicFeatures(trackId: String, feat: TrackSonicFeatures) {
        if (trackId.isBlank()) return
        synchronized(lock) {
            val root = readJsonObject(featuresFile)
            root.put(trackId, featureToJson(feat))
            trimJsonObject(root, maxEntries = 600)
            writeJsonObject(featuresFile, root)
        }
    }

    fun mergeSonicFeatures(incoming: Map<String, TrackSonicFeatures>): Int {
        if (incoming.isEmpty()) return 0
        var merged = 0
        synchronized(lock) {
            val root = readJsonObject(featuresFile)
            for ((trackId, feat) in incoming) {
                val existing = root.optJSONObject(trackId)?.let { jsonToFeature(it) }
                if (existing == null || feat.updatedAt > existing.updatedAt || (existing.bpm == 0 && feat.bpm > 0)) {
                    root.put(trackId, featureToJson(feat))
                    merged++
                }
            }
            trimJsonObject(root, maxEntries = 600)
            writeJsonObject(featuresFile, root)
        }
        return merged
    }

    fun featureToJson(f: TrackSonicFeatures): JSONObject = JSONObject().apply {
        put("bpm", f.bpm)
        put("energy", f.energy.toDouble())
        put("brightness", f.brightness.toDouble())
        put("bass", f.bass.toDouble())
        put("updatedAt", f.updatedAt)
    }

    fun jsonToFeature(o: JSONObject): TrackSonicFeatures = TrackSonicFeatures(
        bpm = o.optInt("bpm", 0).coerceIn(0, 260),
        energy = o.optDouble("energy", 0.5).toFloat().coerceIn(0f, 1f),
        brightness = o.optDouble("brightness", 0.5).toFloat().coerceIn(0f, 1f),
        bass = o.optDouble("bass", 0.5).toFloat().coerceIn(0f, 1f),
        updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
    )

    // ── Local Imported SAF Audio Tracks ───────────────────────────────────
    fun getLocalTracks(): MutableList<Track> {
        return synchronized(lock) {
            if (!localTracksFile.exists()) return@synchronized mutableListOf()
            try {
                val arr = JSONArray(localTracksFile.readText())
                val out = mutableListOf<Track>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val uri = o.optString("localUri", "")
                    if (uri.isBlank()) continue
                    out.add(
                        Track(
                            id = o.optString("id", ""),
                            title = o.optString("title", "Local Audio"),
                            uploader = o.optString("uploader", "Local Device"),
                            duration = o.optString("duration", ""),
                            durationSeconds = o.optInt("durationSeconds", 0),
                            thumbnail = o.optString("thumbnail", ""),
                            source = "local",
                            localUri = uri,
                            offlinePath = o.optString("offlinePath", "")
                        )
                    )
                }
                out
            } catch (_: Exception) {
                mutableListOf()
            }
        }
    }

    fun saveLocalTracks(tracks: List<Track>) {
        synchronized(lock) {
            val arr = JSONArray()
            for (t in tracks) {
                arr.put(JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("uploader", t.uploader)
                    put("duration", t.duration)
                    put("durationSeconds", t.durationSeconds)
                    put("thumbnail", t.thumbnail)
                    put("source", "local")
                    put("localUri", t.localUri)
                    put("offlinePath", t.offlinePath)
                })
            }
            localTracksFile.writeText(arr.toString())
        }
    }

    fun addLocalTracks(newTracks: List<Track>): Int {
        if (newTracks.isEmpty()) return 0
        var added = 0
        synchronized(lock) {
            val existing = getLocalTracks()
            val seenUris = existing.map { it.localUri }.toMutableSet()
            for (t in newTracks) {
                if (t.localUri.isNotBlank() && seenUris.add(t.localUri)) {
                    existing.add(0, t)
                    added++
                }
            }
            if (added > 0) saveLocalTracks(existing)
        }
        return added
    }

    fun removeLocalTrack(trackId: String) {
        synchronized(lock) {
            val existing = getLocalTracks()
            if (existing.removeAll { it.id == trackId }) {
                saveLocalTracks(existing)
            }
        }
    }

    // ── Liner Notes Cache ─────────────────────────────────────────────────
    fun getCachedLinerNotes(cacheKey: String): LinerNotes? {
        if (cacheKey.isBlank()) return null
        return synchronized(lock) {
            val root = readJsonObject(linerNotesFile)
            val o = root.optJSONObject(cacheKey) ?: return@synchronized null
            val tags = mutableListOf<String>()
            val tArr = o.optJSONArray("tags")
            if (tArr != null) {
                for (i in 0 until tArr.length()) {
                    val tg = tArr.optString(i, "").trim()
                    if (tg.isNotEmpty()) tags.add(tg)
                }
            }
            LinerNotes(
                title = o.optString("title", ""),
                artist = o.optString("artist", ""),
                album = o.optString("album", ""),
                releaseYear = o.optString("releaseYear", ""),
                label = o.optString("label", ""),
                tags = tags,
                summary = o.optString("summary", ""),
                wikiUrl = o.optString("wikiUrl", ""),
                source = o.optString("source", ""),
                fetchedAt = o.optLong("fetchedAt", 0L)
            )
        }
    }

    fun saveCachedLinerNotes(cacheKey: String, notes: LinerNotes) {
        if (cacheKey.isBlank()) return
        synchronized(lock) {
            val root = readJsonObject(linerNotesFile)
            root.put(cacheKey, JSONObject().apply {
                put("title", notes.title)
                put("artist", notes.artist)
                put("album", notes.album)
                put("releaseYear", notes.releaseYear)
                put("label", notes.label)
                put("tags", JSONArray().apply { notes.tags.forEach { put(it) } })
                put("summary", notes.summary)
                put("wikiUrl", notes.wikiUrl)
                put("source", notes.source)
                put("fetchedAt", notes.fetchedAt)
            })
            trimJsonObject(root, maxEntries = 120)
            writeJsonObject(linerNotesFile, root)
        }
    }

    // ── Low-Level JSON Helpers ────────────────────────────────────────────
    private fun readJsonObject(file: File): JSONObject {
        if (!file.exists()) return JSONObject()
        return try {
            JSONObject(file.readText())
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun writeJsonObject(file: File, obj: JSONObject) {
        try {
            file.writeText(obj.toString())
        } catch (_: Exception) {
        }
    }

    private fun trimJsonObject(obj: JSONObject, maxEntries: Int) {
        if (obj.length() <= maxEntries) return
        val keys = mutableListOf<String>()
        val it = obj.keys()
        while (it.hasNext()) keys.add(it.next())
        val drop = keys.size - maxEntries
        for (i in 0 until drop) {
            obj.remove(keys[i])
        }
    }
}
