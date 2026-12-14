package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object LyricsRepository {
    private const val UA = "Resonance-Android/1.0.0 (https://github.com/Yazechi/Resonance-MusicPlayer)"
    private val cache = mutableMapOf<String, LyricsResult>()

    suspend fun fetchLyrics(rawTitle: String, rawArtist: String, durationSec: Int = 0): LyricsResult? =
        withContext(Dispatchers.IO) {
            val key = "${rawArtist.lowercase()}::${rawTitle.lowercase()}"
            cache[key]?.let { return@withContext it }

            val candidates = buildCandidates(rawTitle, rawArtist)

            // 1. LRCLIB exact GET
            for ((artist, title) in candidates.take(3)) {
                if (artist.isBlank()) continue
                try {
                    val durQ = if (durationSec > 10) "&duration=$durationSec" else ""
                    val url = "https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(title)}$durQ"
                    val json = JSONObject(httpGet(url) ?: continue)
                    val synced = json.optString("syncedLyrics", "").trim()
                    val plain = json.optString("plainLyrics", "").trim()
                    if (synced.isNotEmpty()) {
                        return@withContext parseLrc(synced, "LRCLIB SYNCED").also { cache[key] = it }
                    }
                    if (plain.isNotEmpty()) {
                        return@withContext parseLrc(plain, "LRCLIB").also { cache[key] = it }
                    }
                } catch (_: Exception) {}
            }

            // 2. LRCLIB search
            for ((artist, title) in candidates.take(4)) {
                try {
                    val qs = if (artist.isNotBlank()) "q=${enc("$artist $title")}" else "track_name=${enc(title)}"
                    val txt = httpGet("https://lrclib.net/api/search?$qs") ?: continue
                    val arr = JSONArray(txt)
                    var bestObj: JSONObject? = null
                    var bestScore = -1
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val hasSynced = item.optString("syncedLyrics", "").isNotBlank()
                        val hasPlain = item.optString("plainLyrics", "").isNotBlank()
                        if (!hasSynced && !hasPlain) continue
                        var score = if (hasSynced) 20 else 5
                        val tName = item.optString("trackName", "").lowercase()
                        val aName = item.optString("artistName", "").lowercase()
                        if (tName == title.lowercase()) score += 50
                        else if (tName.contains(title.lowercase()) || title.lowercase().contains(tName)) score += 25
                        if (artist.isNotBlank() && (aName.contains(artist.lowercase()) || artist.lowercase().contains(aName))) score += 25
                        if (score > bestScore) {
                            bestScore = score
                            bestObj = item
                        }
                    }
                    if (bestObj != null && bestScore >= 20) {
                        val synced = bestObj.optString("syncedLyrics", "").trim()
                        val plain = bestObj.optString("plainLyrics", "").trim()
                        val res = if (synced.isNotEmpty()) parseLrc(synced, "LRCLIB SYNCED") else parseLrc(plain, "LRCLIB")
                        cache[key] = res
                        return@withContext res
                    }
                } catch (_: Exception) {}
            }

            // 3. Lyrist (Genius-backed)
            for ((artist, title) in candidates.take(3)) {
                try {
                    val url = if (artist.isNotBlank()) {
                        "https://lyrist.vercel.app/api/${enc(title)}/${enc(artist)}"
                    } else {
                        "https://lyrist.vercel.app/api/${enc(title)}"
                    }
                    val txt = httpGet(url) ?: continue
                    val lyr = JSONObject(txt).optString("lyrics", "").trim()
                    if (lyr.length > 20) {
                        return@withContext parseLrc(lyr, "GENIUS").also { cache[key] = it }
                    }
                } catch (_: Exception) {}
            }

            // 4. lyrics.ovh
            for ((artist, title) in candidates.take(3)) {
                if (artist.isBlank()) continue
                try {
                    val txt = httpGet("https://api.lyrics.ovh/v1/${enc(artist)}/${enc(title)}") ?: continue
                    val lyr = JSONObject(txt).optString("lyrics", "").trim()
                    if (lyr.length > 15) {
                        return@withContext parseLrc(lyr, "LYRICS.OVH").also { cache[key] = it }
                    }
                } catch (_: Exception) {}
            }

            null
        }

    private fun cleanUploader(raw: String): String {
        var s = raw.trim()
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("VEVO$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\b(Official|Music|Channel|Records|TV|Lyrics)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
        if (Regex("^(7clouds|nocopyrightsounds|ncs|trap nation|proximity|nightcore)$", RegexOption.IGNORE_CASE).matches(s)) {
            s = ""
        }
        return s
    }

    private fun stripNoise(raw: String): String {
        return raw.trim()
            .replace(Regex("\\s*\\|.*$"), "")
            .replace(Regex("【[^】]*】"), " ")
            .replace(Regex("『[^』]*』"), " ")
            .replace(Regex("[(\\[][^)\\]]*\\b(official|video|mv|audio|lyrics?|visualizer|hd|4k|live|prod\\.?\\s*by|ost|full|ncs|copyright free|slowed|reverb|nightcore)\\b[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("[\"'“”‘’]"), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    private fun buildCandidates(rawTitle: String, rawArtist: String): List<Pair<String, String>> {
        val uploader = cleanUploader(rawArtist)
        val cleaned = stripNoise(rawTitle)
        val noFeat = cleaned.replace(Regex("\\s*[(\\[]?\\b(?:ft\\.?|feat\\.?|featuring)\\b[^)\\]]*[)\\]]?", RegexOption.IGNORE_CASE), "").trim()
        val out = LinkedHashSet<Pair<String, String>>()

        val dash = Regex("^(.+?)\\s+[-–—]\\s+(.+)$").find(cleaned)
        if (dash != null) {
            val left = dash.groupValues[1].trim()
            val right = dash.groupValues[2].trim()
            out.add(left to right)
            if (uploader.isNotBlank()) out.add(uploader to right)
        }
        val slash = Regex("^(.+?)\\s*/\\s*(.+)$").find(cleaned)
        if (slash != null) {
            val l = slash.groupValues[1].replace(Regex("^.*?-\\s*"), "").trim()
            val r = slash.groupValues[2].trim()
            if (l.isNotBlank() && r.isNotBlank()) out.add(r to l)
        }
        if (uploader.isNotBlank()) out.add(uploader to noFeat.ifBlank { cleaned })
        out.add("" to noFeat.ifBlank { cleaned })
        return out.filter { it.second.isNotBlank() }.take(5)
    }

    fun parseLrc(raw: String, source: String): LyricsResult {
        val regex = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?]")
        val lines = mutableListOf<LyricLine>()
        var hasTs = false
        for (line in raw.replace("\r", "").split("\n")) {
            val matches = regex.findAll(line).toList()
            val text = line.replace(regex, "").trim()
            if (matches.isNotEmpty()) {
                hasTs = true
                for (m in matches) {
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = m.groupValues[2].toLongOrNull() ?: 0L
                    val frac = m.groupValues[3].padEnd(3, '0').toLongOrNull() ?: 0L
                    if (text.isNotEmpty()) {
                        lines.add(LyricLine(min * 60000L + sec * 1000L + frac, text))
                    }
                }
            } else if (text.isNotEmpty()) {
                lines.add(LyricLine(null, text))
            }
        }
        val sorted = if (hasTs) lines.filter { it.timeMs != null }.sortedBy { it.timeMs } else lines
        return LyricsResult(source = source, synced = hasTs, lines = sorted)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun httpGet(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 6000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
        return try {
            if (conn.responseCode !in 200..299) null
            else BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
