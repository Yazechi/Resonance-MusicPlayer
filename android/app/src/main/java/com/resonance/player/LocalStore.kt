package com.resonance.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

class LocalStore(context: Context) {
    private val prefs = context.getSharedPreferences("resonance_prefs", Context.MODE_PRIVATE)
    private val favFile = File(context.filesDir, "favorites.json")
    private val plFile = File(context.filesDir, "playlists.json")
    private val histFile = File(context.filesDir, "listening_history.json")

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var vizStyle: String
        get() = prefs.getString("viz_style", "spectrum") ?: "spectrum"
        set(value) = prefs.edit().putString("viz_style", value).apply()

    var isLightTheme: Boolean
        get() = prefs.getBoolean("light_theme", false)
        set(value) = prefs.edit().putBoolean("light_theme", value).apply()

    fun getRecentSearches(): MutableList<String> {
        val raw = prefs.getString("recent_searches", "") ?: ""
        if (raw.isBlank()) return mutableListOf()
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
    }

    fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val list = getRecentSearches()
        list.removeAll { it.equals(q, ignoreCase = true) }
        list.add(0, q)
        prefs.edit().putString("recent_searches", list.take(10).joinToString("\n")).apply()
    }

    fun clearRecentSearches() {
        prefs.edit().remove("recent_searches").apply()
    }

    /**
     * Returns strictly deduplicated recently played tracks (most recent first),
     * deduplicated by both track ID and normalized title+uploader so duplicates
     * never appear across the 3x3 Home carousel pages.
     */
    fun getUniqueRecentTracks(limit: Int = 27): List<Track> {
        val out = mutableListOf<Track>()
        val seenIds = mutableSetOf<String>()
        val seenKeys = mutableSetOf<String>()
        for (h in getHistory()) {
            val id = h.id.trim()
            val normKey = "${h.title.trim().lowercase()}|${h.uploader.trim().lowercase()}"
            if (id.isBlank()) continue
            if (!seenIds.add(id)) continue
            if (!seenKeys.add(normKey)) continue
            out.add(
                Track(
                    id = id,
                    title = h.title,
                    uploader = h.uploader,
                    duration = if (h.durationSeconds > 0) "${h.durationSeconds / 60}:${String.format("%02d", h.durationSeconds % 60)}" else "",
                    durationSeconds = h.durationSeconds,
                    thumbnail = h.thumbnail.ifBlank { "https://i.ytimg.com/vi/$id/hqdefault.jpg" }
                )
            )
            if (out.size >= limit) break
        }
        return out
    }

    fun getMaskedApiKey(): String? {
        val k = geminiApiKey.trim()
        if (k.isEmpty()) return null
        return if (k.length <= 8) "••••${k.takeLast(2)}" else "${k.take(4)}•••••••${k.takeLast(4)}"
    }

    // ── Favorites ─────────────────────────────────────────────────────────
    fun getFavorites(): MutableList<Track> = readTrackList(favFile)

    fun saveFavorites(tracks: List<Track>) = writeTrackList(favFile, tracks)

    fun isFavorite(trackId: String): Boolean = getFavorites().any { it.id == trackId }

    fun toggleFavorite(track: Track): Boolean {
        val list = getFavorites()
        val idx = list.indexOfFirst { it.id == track.id }
        val liked = if (idx >= 0) {
            list.removeAt(idx)
            false
        } else {
            list.add(0, track)
            true
        }
        writeTrackList(favFile, list)
        return liked
    }

    // ── Playlists ─────────────────────────────────────────────────────────
    fun getPlaylists(): MutableList<Playlist> {
        if (!plFile.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(plFile.readText())
            val out = mutableListOf<Playlist>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val tracks = mutableListOf<Track>()
                val tArr = o.optJSONArray("tracks") ?: JSONArray()
                for (j in 0 until tArr.length()) {
                    tArr.optJSONObject(j)?.let { tracks.add(jsonToTrack(it)) }
                }
                out.add(
                    Playlist(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        name = o.optString("name", "Playlist"),
                        description = o.optString("description", ""),
                        tracks = tracks,
                        createdAt = o.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun savePlaylists(list: List<Playlist>) {
        val arr = JSONArray()
        for (p in list) {
            val o = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("description", p.description)
                put("createdAt", p.createdAt)
                val tArr = JSONArray()
                p.tracks.forEach { tArr.put(trackToJson(it)) }
                put("tracks", tArr)
            }
            arr.put(o)
        }
        plFile.writeText(arr.toString())
    }

    fun createPlaylist(name: String, description: String = ""): Playlist {
        val all = getPlaylists()
        val pl = Playlist(id = UUID.randomUUID().toString(), name = name.trim().ifBlank { "Untitled" }, description = description.trim())
        all.add(0, pl)
        savePlaylists(all)
        return pl
    }

    fun createPlaylistWithTracks(name: String, tracks: List<Track>, description: String = ""): Playlist {
        val all = getPlaylists()
        val deduped = tracks.distinctBy { it.id }.toMutableList()
        val pl = Playlist(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifBlank { "Imported Playlist" },
            description = description.trim(),
            tracks = deduped
        )
        all.add(0, pl)
        savePlaylists(all)
        return pl
    }

    /**
     * Imports Resonance PC / Android JSON playlists.
     * Accepts: single playlist object { name, tracks }, { playlists: [...] }, array of playlists, or array of tracks.
     */
    fun importFromJson(rawJson: String, fallbackName: String = "Imported Playlist"): List<Playlist> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("JSON file is empty")
        val imported = mutableListOf<Playlist>()

        fun parsePlaylistObj(o: JSONObject, defName: String): Playlist? {
            val tArr = o.optJSONArray("tracks") ?: return null
            val list = mutableListOf<Track>()
            val seen = mutableSetOf<String>()
            for (i in 0 until tArr.length()) {
                val to = tArr.optJSONObject(i) ?: continue
                val id = to.optString("id", "").ifBlank {
                    YouTubeExtractor.extractVideoId(to.optString("url", "")) ?: ""
                }
                val title = to.optString("title", "").trim()
                if (id.isNotBlank() && seen.add(id)) {
                    val durSec = to.optInt("durationSeconds", 0).let {
                        if (it > 0) it else YouTubeExtractor.parseDurationToSeconds(to.optString("duration", ""))
                    }
                    list.add(
                        Track(
                            id = id,
                            title = title.ifBlank { "Track ($id)" },
                            uploader = to.optString("uploader", to.optString("artist", "YouTube")).ifBlank { "YouTube" },
                            duration = to.optString("duration", if (durSec > 0) "${durSec / 60}:${String.format("%02d", durSec % 60)}" else ""),
                            durationSeconds = durSec,
                            thumbnail = to.optString("thumbnail", "").ifBlank {
                                if (id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else ""
                            }
                        )
                    )
                }
            }
            if (list.isEmpty()) return null
            val name = o.optString("name", defName).ifBlank { defName }
            val desc = o.optString("description", "")
            return createPlaylistWithTracks(name, list, desc)
        }

        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            val first = arr.optJSONObject(0)
            if (first != null && first.has("tracks")) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { obj ->
                        parsePlaylistObj(obj, "$fallbackName ${i + 1}")?.let { imported.add(it) }
                    }
                }
            } else {
                val wrap = JSONObject().apply {
                    put("name", fallbackName)
                    put("tracks", arr)
                }
                parsePlaylistObj(wrap, fallbackName)?.let { imported.add(it) }
            }
        } else {
            val obj = JSONObject(trimmed)
            val pls = obj.optJSONArray("playlists")
            if (pls != null) {
                for (i in 0 until pls.length()) {
                    pls.optJSONObject(i)?.let { p ->
                        parsePlaylistObj(p, "$fallbackName ${i + 1}")?.let { imported.add(it) }
                    }
                }
            } else {
                parsePlaylistObj(obj, fallbackName)?.let { imported.add(it) }
            }
        }

        if (imported.isEmpty()) throw IllegalArgumentException("No valid tracks found in JSON file")
        return imported
    }

    /**
     * Imports standard M3U / M3U8 playlists containing YouTube URLs or IDs (matching PC export format).
     */
    fun importFromM3u(rawM3u: String, fallbackName: String = "Imported M3U"): Playlist {
        val lines = rawM3u.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        var plName = fallbackName
        var pendingTitle = ""
        var pendingArtist = ""
        var pendingDur = 0
        val tracks = mutableListOf<Track>()
        val seen = mutableSetOf<String>()

        for (line in lines) {
            when {
                line.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                    plName = line.substringAfter(":").trim().ifBlank { fallbackName }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val body = line.substringAfter(":")
                    val durPart = body.substringBefore(",").trim().toIntOrNull() ?: 0
                    pendingDur = if (durPart > 0) durPart else 0
                    val label = body.substringAfter(",", "").trim()
                    if (label.contains(" - ")) {
                        pendingArtist = label.substringBefore(" - ").trim()
                        pendingTitle = label.substringAfter(" - ").trim()
                    } else {
                        pendingTitle = label
                        pendingArtist = ""
                    }
                }
                line.startsWith("#") -> { /* ignore other M3U comments */ }
                else -> {
                    val vid = YouTubeExtractor.extractVideoId(line)
                    if (vid != null && seen.add(vid)) {
                        val durStr = if (pendingDur > 0) "${pendingDur / 60}:${String.format("%02d", pendingDur % 60)}" else ""
                        tracks.add(
                            Track(
                                id = vid,
                                title = pendingTitle.ifBlank { "YouTube Track ($vid)" },
                                uploader = pendingArtist.ifBlank { "YouTube" },
                                duration = durStr,
                                durationSeconds = pendingDur,
                                thumbnail = "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
                            )
                        )
                    }
                    pendingTitle = ""
                    pendingArtist = ""
                    pendingDur = 0
                }
            }
        }
        if (tracks.isEmpty()) throw IllegalArgumentException("No YouTube tracks found in M3U file")
        return createPlaylistWithTracks(plName, tracks)
    }

    fun exportPlaylistJson(pl: Playlist): String {
        val o = JSONObject().apply {
            put("name", pl.name)
            put("description", pl.description)
            put("exportedAt", System.currentTimeMillis())
            val arr = JSONArray()
            for (t in pl.tracks) arr.put(trackToJson(t))
            put("tracks", arr)
        }
        return o.toString(2)
    }

    fun exportPlaylistM3u(pl: Playlist): String {
        val sb = StringBuilder()
        sb.appendLine("#EXTM3U")
        sb.appendLine("#PLAYLIST:${pl.name}")
        for (t in pl.tracks) {
            val dur = if (t.durationSeconds > 0) t.durationSeconds else -1
            val label = if (t.uploader.isNotBlank()) "${t.uploader} - ${t.title}" else t.title
            sb.appendLine("#EXTINF:$dur,$label")
            sb.appendLine("https://www.youtube.com/watch?v=${t.id}")
        }
        return sb.toString()
    }

    fun deletePlaylist(id: String) {
        val all = getPlaylists()
        all.removeAll { it.id == id }
        savePlaylists(all)
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        val all = getPlaylists()
        val pl = all.find { it.id == playlistId } ?: return
        if (pl.tracks.none { it.id == track.id }) {
            pl.tracks.add(track)
            savePlaylists(all)
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        val all = getPlaylists()
        val pl = all.find { it.id == playlistId } ?: return
        pl.tracks.removeAll { it.id == trackId }
        savePlaylists(all)
    }

    fun reorderPlaylistTrack(playlistId: String, from: Int, to: Int) {
        val all = getPlaylists()
        val pl = all.find { it.id == playlistId } ?: return
        if (from in pl.tracks.indices && to in pl.tracks.indices && from != to) {
            val moved = pl.tracks.removeAt(from)
            pl.tracks.add(to, moved)
            savePlaylists(all)
        }
    }

    // ── Listening History & Live Insights ─────────────────────────────────
    fun getHistory(): MutableList<HistoryEntry> {
        if (!histFile.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(histFile.readText())
            val out = mutableListOf<HistoryEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    HistoryEntry(
                        id = o.optString("id", ""),
                        title = o.optString("title", ""),
                        uploader = o.optString("uploader", ""),
                        thumbnail = o.optString("thumbnail", ""),
                        durationSeconds = o.optInt("durationSeconds", 0),
                        ts = o.optLong("ts", 0L)
                    )
                )
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun recordPlay(track: Track): Boolean {
        val list = getHistory()
        val now = System.currentTimeMillis()
        if (list.isNotEmpty() && list[0].id == track.id && now - list[0].ts < 20_000L) {
            return false
        }
        list.add(
            0,
            HistoryEntry(
                id = track.id,
                title = track.title,
                uploader = track.uploader,
                thumbnail = track.thumbnail,
                durationSeconds = track.durationSeconds,
                ts = now
            )
        )
        while (list.size > 500) list.removeAt(list.lastIndex)
        val arr = JSONArray()
        for (h in list) {
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("title", h.title)
                put("uploader", h.uploader)
                put("thumbnail", h.thumbnail)
                put("durationSeconds", h.durationSeconds)
                put("ts", h.ts)
            })
        }
        histFile.writeText(arr.toString())
        return true
    }

    fun computeInsights(range: String = "all"): InsightsData {
        val full = getHistory()
        val now = System.currentTimeMillis()
        val cutoff = when (range) {
            "7d" -> now - 7L * 86_400_000L
            "30d" -> now - 30L * 86_400_000L
            else -> 0L
        }
        val filtered = if (cutoff > 0L) full.filter { it.ts >= cutoff } else full
        val totalPlays = filtered.size
        val hourly = IntArray(24)
        val weekday = IntArray(7)
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val shortFmt = SimpleDateFormat("MMM d", Locale.US)
        val dayCounts = mutableMapOf<String, Int>()
        val trackCounts = mutableMapOf<String, Pair<Track, Int>>()
        val artistCounts = mutableMapOf<String, Int>()
        var totalSec = 0L

        val cal = Calendar.getInstance()
        for (h in filtered) {
            totalSec += if (h.durationSeconds > 0) h.durationSeconds else 210
            if (h.ts > 0L) {
                cal.timeInMillis = h.ts
                hourly[cal.get(Calendar.HOUR_OF_DAY)]++
                weekday[cal.get(Calendar.DAY_OF_WEEK) - 1]++
                val dk = dayFmt.format(Date(h.ts))
                dayCounts[dk] = (dayCounts[dk] ?: 0) + 1
            }
            val tk = h.id.ifBlank { h.title.lowercase() }
            val existing = trackCounts[tk]
            if (existing != null) {
                trackCounts[tk] = existing.first to (existing.second + 1)
            } else {
                trackCounts[tk] = Track(h.id, h.title, h.uploader, "", h.durationSeconds, h.thumbnail) to 1
            }
            val artist = h.uploader.replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "").trim()
            if (artist.isNotEmpty()) {
                artistCounts[artist] = (artistCounts[artist] ?: 0) + 1
            }
        }

        // 14-day trend
        val daily = mutableListOf<DailyPoint>()
        for (offset in 13 downTo 0) {
            val d = Date(now - offset * 86_400_000L)
            val dk = dayFmt.format(d)
            daily.add(DailyPoint(dk, if (offset == 0) "Today" else shortFmt.format(d), dayCounts[dk] ?: 0))
        }

        // Streaks from full history
        val allDays = full.filter { it.ts > 0L }.map { dayFmt.format(Date(it.ts)) }.toSet()
        val sortedDays = allDays.sorted()
        var longest = 0
        var run = 0
        var prevMs: Long? = null
        for (dk in sortedDays) {
            val ms = dayFmt.parse(dk)?.time ?: continue
            if (prevMs != null && kotlin.math.abs((ms - prevMs) / 86_400_000L) == 1L) run++ else run = 1
            if (run > longest) longest = run
            prevMs = ms
        }
        var curStreak = 0
        val todayDk = dayFmt.format(Date(now))
        val yestDk = dayFmt.format(Date(now - 86_400_000L))
        var cursor = when {
            allDays.contains(todayDk) -> 0
            allDays.contains(yestDk) -> 1
            else -> -1
        }
        if (cursor >= 0) {
            while (allDays.contains(dayFmt.format(Date(now - cursor * 86_400_000L)))) {
                curStreak++
                cursor++
            }
        }

        val topTracks = trackCounts.values
            .sortedByDescending { it.second }
            .take(10)
            .map { (tr, c) -> TopTrackStat(tr, c, if (totalPlays > 0) (c * 100) / totalPlays else 0) }
        val topArtists = artistCounts.entries
            .sortedByDescending { it.value }
            .take(8)
            .map { TopArtistStat(it.key, it.value, if (totalPlays > 0) (it.value * 100) / totalPlays else 0) }

        val peakHour = if (totalPlays > 0) hourly.indices.maxByOrNull { hourly[it] } else null
        val dayNames = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        val peakDay = if (totalPlays > 0) dayNames[weekday.indices.maxByOrNull { weekday[it] } ?: 0] else "--"
        val discovery = if (totalPlays > 0) (trackCounts.size * 100) / totalPlays else 0
        val avgPerDay = if (dayCounts.isNotEmpty()) totalPlays.toFloat() / dayCounts.size else 0f

        val timeVibe = when (peakHour) {
            null -> "STANDBY"
            in 22..23, in 0..3 -> "NIGHT OWL"
            in 4..10 -> "MORNING RITUAL"
            in 11..16 -> "DAYTIME FOCUS"
            else -> "EVENING SESSIONS"
        }
        val styleVibe = when {
            totalPlays == 0 -> "READY"
            discovery >= 72 -> "CRATE DIGGER"
            discovery <= 42 -> "LOYAL REPEATER"
            else -> "BALANCED CURATOR"
        }

        return InsightsData(
            range = range,
            totalPlays = totalPlays,
            totalMinutes = (totalSec / 60L).toInt(),
            uniqueTracks = trackCounts.size,
            uniqueArtists = artistCounts.size,
            discoveryRate = discovery,
            avgPlaysPerDay = avgPerDay,
            currentStreakDays = curStreak,
            longestStreakDays = longest,
            peakHour = peakHour,
            peakDay = peakDay,
            persona = "$timeVibe · $styleVibe",
            hourlyDistribution = hourly,
            weekdayDistribution = weekday,
            dailyActivity = daily,
            topTracks = topTracks,
            topArtists = topArtists
        )
    }

    private fun readTrackList(file: File): MutableList<Track> {
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText())
            val out = mutableListOf<Track>()
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(jsonToTrack(it)) }
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun writeTrackList(file: File, tracks: List<Track>) {
        val arr = JSONArray()
        tracks.forEach { arr.put(trackToJson(it)) }
        file.writeText(arr.toString())
    }

    fun trackToJson(t: Track) = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("uploader", t.uploader)
        put("duration", t.duration)
        put("durationSeconds", t.durationSeconds)
        put("thumbnail", t.thumbnail)
        if (t.source != "youtube") put("source", t.source)
        if (t.localUri.isNotBlank()) put("localUri", t.localUri)
        if (t.offlinePath.isNotBlank()) put("offlinePath", t.offlinePath)
    }

    fun jsonToTrack(o: JSONObject) = Track(
        id = o.optString("id", ""),
        title = o.optString("title", ""),
        uploader = o.optString("uploader", ""),
        duration = o.optString("duration", ""),
        durationSeconds = o.optInt("durationSeconds", 0),
        thumbnail = o.optString("thumbnail", ""),
        source = o.optString("source", "youtube").ifBlank { "youtube" },
        localUri = o.optString("localUri", ""),
        offlinePath = o.optString("offlinePath", "")
    )
}
