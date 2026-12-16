package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Zero-Gemini Liner Notes & Song Lore fetcher powered by MusicBrainz WS/2 + Wikipedia REST API.
 * Results are cached locally in FeatureStore (`liner_notes_cache.json`).
 */
object LinerNotesClient {
    private const val USER_AGENT = "Resonance-Android/1.1.0 (https://github.com/resonance-player)"

    suspend fun fetchLinerNotes(track: Track, featureStore: FeatureStore, forceRefresh: Boolean = false): LinerNotes =
        withContext(Dispatchers.IO) {
            val (artist, title) = cleanTitleArtist(track)
            val cacheKey = "${track.id.ifBlank { title.lowercase() }}::${artist.lowercase()}"

            if (!forceRefresh) {
                featureStore.getCachedLinerNotes(cacheKey)?.let { cached ->
                    if (cached.summary.isNotBlank() || cached.album.isNotBlank() || cached.tags.isNotEmpty()) {
                        return@withContext cached
                    }
                }
            }

            var album = ""
            var releaseYear = ""
            var label = ""
            val tags = linkedSetOf<String>()
            var resolvedArtist = artist
            var resolvedTitle = title

            // 1. MusicBrainz WS/2 Recording Search
            try {
                val qParts = buildString {
                    append("recording:\"")
                    append(title.replace("\"", ""))
                    append("\"")
                    if (artist.isNotBlank() && !artist.equals("YouTube", true) && !artist.equals("Local Device", true)) {
                        append(" AND artist:\"")
                        append(artist.replace("\"", ""))
                        append("\"")
                    }
                }
                val mbUrl = "https://musicbrainz.org/ws/2/recording/?query=${URLEncoder.encode(qParts, "UTF-8")}&fmt=json&limit=3"
                val mbResp = getText(mbUrl)
                if (mbResp.isNotBlank()) {
                    val root = JSONObject(mbResp)
                    val recs = root.optJSONArray("recordings")
                    if (recs != null && recs.length() > 0) {
                        val rec = recs.optJSONObject(0)
                        if (rec != null) {
                            resolvedTitle = rec.optString("title", title).ifBlank { title }
                            val credits = rec.optJSONArray("artist-credit")
                            val firstArtist = credits?.optJSONObject(0)?.optJSONObject("artist")
                            val mbArtist = firstArtist?.optString("name", "") ?: credits?.optJSONObject(0)?.optString("name", "") ?: ""
                            if (mbArtist.isNotBlank()) resolvedArtist = mbArtist

                            val releases = rec.optJSONArray("releases")
                            if (releases != null && releases.length() > 0) {
                                // Prefer official studio release with earliest date
                                var bestRel = releases.optJSONObject(0)
                                for (i in 0 until releases.length()) {
                                    val r = releases.optJSONObject(i) ?: continue
                                    val status = r.optString("status", "")
                                    val date = r.optString("date", "")
                                    if (status.equals("Official", true) && date.length >= 4) {
                                        bestRel = r
                                        break
                                    }
                                }
                                if (bestRel != null) {
                                    album = bestRel.optString("title", "")
                                    releaseYear = bestRel.optString("date", "").take(4)
                                    val rg = bestRel.optJSONObject("release-group")
                                    val primaryType = rg?.optString("primary-type", "") ?: ""
                                    val labelInfo = bestRel.optJSONArray("label-info")
                                    label = labelInfo?.optJSONObject(0)?.optJSONObject("label")?.optString("name", "")
                                        ?.ifBlank { primaryType }
                                        ?: primaryType
                                }
                            }

                            val recTags = rec.optJSONArray("tags")
                            if (recTags != null) {
                                for (i in 0 until minOf(6, recTags.length())) {
                                    val name = recTags.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                                    if (name.isNotBlank()) tags.add(name)
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }

            // 2. Wikipedia REST Page Summary (try Song page first, then Artist page)
            var summary = ""
            var wikiUrl = ""
            var wikiSource = ""
            val wikiCandidates = buildList {
                if (resolvedArtist.isNotBlank()) add("$resolvedTitle ($resolvedArtist song)")
                add("$resolvedTitle (song)")
                add(resolvedTitle)
                if (resolvedArtist.isNotBlank()) add(resolvedArtist)
            }.distinct()

            for (cand in wikiCandidates) {
                val hit = fetchWikiSummary(cand)
                if (hit != null) {
                    val (extract, pageUrl, pageTitle) = hit
                    // Avoid generic disambiguation pages
                    if (!extract.contains("may refer to:", ignoreCase = true) && extract.length >= 45) {
                        summary = extract
                        wikiUrl = pageUrl
                        wikiSource = "Wikipedia · $pageTitle"
                        break
                    }
                }
            }

            val sourceLabel = buildList {
                if (album.isNotBlank() || releaseYear.isNotBlank() || tags.isNotEmpty()) add("MusicBrainz")
                if (wikiSource.isNotBlank()) add(wikiSource)
            }.joinToString(" + ").ifBlank { "Local Metadata" }

            val hasRealData = summary.isNotBlank() || album.isNotBlank() || tags.isNotEmpty()
            val notes = LinerNotes(
                title = resolvedTitle,
                artist = resolvedArtist,
                album = album,
                releaseYear = releaseYear,
                label = label,
                tags = tags.toList().take(8),
                summary = summary.ifBlank { "No Wikipedia liner notes found for this track yet." },
                wikiUrl = wikiUrl,
                source = sourceLabel,
                fetchedAt = System.currentTimeMillis()
            )
            if (hasRealData) {
                featureStore.saveCachedLinerNotes(cacheKey, notes)
            }
            notes
        }

    private fun fetchWikiSummary(pageName: String): Triple<String, String, String>? {
        val clean = pageName.trim().replace(" ", "_")
        if (clean.isEmpty()) return null
        return try {
            val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
            val txt = getText("https://en.wikipedia.org/api/rest_v1/page/summary/$encoded")
            if (txt.isBlank()) return null
            val o = JSONObject(txt)
            val type = o.optString("type", "")
            if (type == "disambiguation") return null
            val extract = o.optString("extract", "").trim()
            if (extract.isBlank()) return null
            val title = o.optString("title", pageName)
            val pageUrl = o.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page", "") ?: ""
            Triple(extract, pageUrl, title)
        } catch (_: Exception) {
            null
        }
    }

    private fun getText(urlStr: String): String {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 7000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return ""
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } catch (_: Exception) {
            ""
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun cleanTitleArtist(track: Track): Pair<String, String> {
        var artist = track.uploader
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*VEVO$", RegexOption.IGNORE_CASE), "")
            .trim()
        var title = track.title
            .replace(Regex("\\s*[\\(\\[]\\s*(official|lyric|lyrics|audio|video|mv|hd|4k|visualizer|remastered|feat\\.?[^\\)\\]]*)[^\\)\\]]*[\\)\\]]", RegexOption.IGNORE_CASE), "")
            .trim()
        if (title.contains(" - ")) {
            val left = title.substringBefore(" - ").trim()
            val right = title.substringAfter(" - ").trim()
            if (artist.isBlank() || artist.equals("YouTube", true) || artist.equals("Local Device", true)) {
                artist = left
                title = right
            } else if (left.equals(artist, ignoreCase = true)) {
                title = right
            }
        }
        return artist to title.ifBlank { track.title }
    }
}
