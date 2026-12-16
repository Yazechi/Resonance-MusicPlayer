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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object LyricsRepository {
    private const val UA = "Resonance-Android/1.1.1 (https://github.com/Yazechi/Resonance-MusicPlayer)"
    private val cache = ConcurrentHashMap<String, LyricsResult>()

    suspend fun fetchLyrics(
        trackId: String,
        rawTitle: String,
        rawArtist: String,
        durationSec: Int = 0,
        forceRefresh: Boolean = false
    ): LyricsResult = withContext(Dispatchers.IO) {
        val key = "${trackId.trim()}::${rawArtist.trim().lowercase()}::${rawTitle.trim().lowercase()}::$durationSec"
        if (!forceRefresh) {
            cache[key]?.takeIf { it.lines.isNotEmpty() }?.let { return@withContext it }
        }

        val candidates = buildCandidates(rawTitle, rawArtist)

        // 1. LRCLIB exact GET (reject >45s duration mismatch)
        for ((artist, title) in candidates.take(3)) {
            if (artist.isBlank()) continue
            try {
                val durQ = if (durationSec > 10) "&duration=$durationSec" else ""
                val url = "https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(title)}$durQ"
                val json = JSONObject(httpGet(url) ?: continue)
                val itemDur = json.optDouble("duration", -1.0)
                if (durationSec > 10 && itemDur > 0.0 && abs(itemDur - durationSec) > 45.0) {
                    continue
                }
                val synced = json.optString("syncedLyrics", "").trim()
                val plain = json.optString("plainLyrics", "").trim()
                if (synced.isNotEmpty()) {
                    val res = parseLrc(synced, "LRCLIB SYNCED")
                    if (res.lines.isNotEmpty()) {
                        cache[key] = res
                        return@withContext res
                    }
                }
                if (plain.isNotEmpty()) {
                    val res = parseLrc(plain, "LRCLIB")
                    if (res.lines.isNotEmpty()) {
                        cache[key] = res
                        return@withContext res
                    }
                }
            } catch (_: Exception) {}
        }

        // 2. LRCLIB search with Windows-parity scoring + duration proximity
        for ((artist, title) in candidates.take(4)) {
            try {
                val qs = if (artist.isNotBlank()) "q=${enc("$artist $title")}" else "track_name=${enc(title)}"
                val txt = httpGet("https://lrclib.net/api/search?$qs") ?: continue
                val arr = JSONArray(txt)
                var bestObj: JSONObject? = null
                var bestScore = Double.NEGATIVE_INFINITY
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val hasSynced = item.optString("syncedLyrics", "").isNotBlank()
                    val hasPlain = item.optString("plainLyrics", "").isNotBlank()
                    if (!hasSynced && !hasPlain) continue
                    val score = scoreLrclibItem(item, title, artist, durationSec)
                    if (score > bestScore) {
                        bestScore = score
                        bestObj = item
                    }
                }
                if (bestObj != null && bestScore >= 18.0) {
                    val synced = bestObj.optString("syncedLyrics", "").trim()
                    val plain = bestObj.optString("plainLyrics", "").trim()
                    val res = if (synced.isNotEmpty()) parseLrc(synced, "LRCLIB SYNCED") else parseLrc(plain, "LRCLIB")
                    if (res.lines.isNotEmpty()) {
                        cache[key] = res
                        return@withContext res
                    }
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
                    val res = parseLrc(lyr, "GENIUS")
                    if (res.lines.isNotEmpty()) {
                        cache[key] = res
                        return@withContext res
                    }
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
                    val res = parseLrc(lyr, "LYRICS.OVH")
                    if (res.lines.isNotEmpty()) {
                        cache[key] = res
                        return@withContext res
                    }
                }
            } catch (_: Exception) {}
        }

        // Never cache empty misses so user retry / manual lookup always works freshly
        LyricsResult("NOT FOUND", false, emptyList())
    }

    private fun normScoreText(s: String): String {
        return s.lowercase()
            .replace(Regex("[^a-z0-9\\u3040-\\u30ff\\u4e00-\\u9fff]+"), " ")
            .trim()
    }

    private fun scoreLrclibItem(
        item: JSONObject,
        targetTitle: String,
        targetArtist: String,
        targetDuration: Int
    ): Double {
        var score = 0.0
        val tNorm = normScoreText(targetTitle)
        val aNorm = normScoreText(targetArtist)
        val itTitle = normScoreText(item.optString("trackName", "").ifBlank { item.optString("name", "") })
        val itArtist = normScoreText(item.optString("artistName", ""))

        if (tNorm.isNotEmpty() && itTitle.isNotEmpty()) {
            if (itTitle == tNorm) {
                score += 50.0
            } else if (itTitle.contains(tNorm) || tNorm.contains(itTitle)) {
                score += 28.0
            } else {
                val tWords = tNorm.split(" ").filter { it.length > 1 }
                if (tWords.isNotEmpty()) {
                    val hits = tWords.count { itTitle.contains(it) }
                    score += (hits.toDouble() / tWords.size) * 24.0
                }
            }
        }

        if (aNorm.isNotEmpty() && itArtist.isNotEmpty()) {
            if (itArtist == aNorm) score += 35.0
            else if (itArtist.contains(aNorm) || aNorm.contains(itArtist)) score += 22.0
        }

        val itemDur = item.optDouble("duration", -1.0)
        if (targetDuration > 0 && itemDur > 0.0) {
            val diff = abs(itemDur - targetDuration)
            when {
                diff <= 4.0 -> score += 18.0
                diff <= 12.0 -> score += 10.0
                diff > 45.0 -> score -= 12.0
            }
        }

        if (item.optString("syncedLyrics", "").isNotBlank()) score += 14.0
        else if (item.optString("plainLyrics", "").isNotBlank()) score += 4.0

        return score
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
        val tsRegex = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
        val offsetRegex = Regex("^\\[offset:([+-]?\\d+)]$", RegexOption.IGNORE_CASE)
        val metaRegex = Regex("^\\[(?:ti|ar|al|au|by|re|ve|length|offset|la|tool|id):[^]]*]$", RegexOption.IGNORE_CASE)
        val inlineWordTsRegex = Regex("<\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?>")

        val rawLines = raw.replace("\r", "").split("\n")
        var offsetMs = 0L
        for (line in rawLines) {
            val om = offsetRegex.find(line.trim())
            if (om != null) {
                offsetMs = om.groupValues[1].toLongOrNull() ?: 0L
                break
            }
        }

        val parsed = mutableListOf<LyricLine>()
        var hasTs = false

        for (rawLine in rawLines) {
            val trimmedLine = rawLine.trim()
            if (trimmedLine.isEmpty()) continue
            if (metaRegex.matches(trimmedLine)) continue

            val matches = tsRegex.findAll(trimmedLine).toList()
            val cleanedText = trimmedLine
                .replace(tsRegex, "")
                .replace(inlineWordTsRegex, "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()

            if (matches.isNotEmpty()) {
                hasTs = true
                for (m in matches) {
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = m.groupValues[2].toLongOrNull() ?: 0L
                    val fracStr = m.groupValues[3]
                    val frac = if (fracStr.isEmpty()) 0L else fracStr.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                    // Standard LRC offset: positive shifts lyrics earlier, negative shifts later
                    val timeMs = (min * 60_000L + sec * 1_000L + frac - offsetMs).coerceAtLeast(0L)
                    parsed.add(LyricLine(timeMs, cleanedText))
                }
            } else if (cleanedText.isNotEmpty()) {
                parsed.add(LyricLine(null, cleanedText))
            }
        }

        val finalLines = if (hasTs) {
            val sorted = parsed.filter { it.timeMs != null }.sortedBy { it.timeMs }
            // Keep instrumental blank timestamped breaks ("") but collapse adjacent blanks & strip leading blanks
            val collapsed = mutableListOf<LyricLine>()
            for (item in sorted) {
                if (item.text.isEmpty()) {
                    if (collapsed.isNotEmpty() && collapsed.last().text.isNotEmpty()) {
                        collapsed.add(item)
                    }
                } else {
                    collapsed.add(item)
                }
            }
            while (collapsed.isNotEmpty() && collapsed.last().text.isEmpty()) {
                collapsed.removeAt(collapsed.lastIndex)
            }
            collapsed
        } else {
            parsed
        }

        return LyricsResult(source = source, synced = hasTs && finalLines.isNotEmpty(), lines = finalLines)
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
