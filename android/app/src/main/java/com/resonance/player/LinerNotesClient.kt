package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Zero-Gemini Liner Notes & Song Lore fetcher powered by MusicBrainz WS/2 + music-validated Wikipedia REST API.
 * Strictly verifies title + artist similarity before accepting any MusicBrainz recording or Wikipedia page,
 * and resolves English artist aliases (e.g. "ヨルシカ" -> "Yorushika") so international tracks match accurately.
 */
object LinerNotesClient {
    private const val USER_AGENT = "Resonance-Android/1.1.1 (https://github.com/Yazechi/Resonance-MusicPlayer)"

    private val MUSIC_WIKI_RE = Regex(
        "\\b(song|single|album|ep|band|musician|singer|songwriter|vocalist|rapper|composer|producer|dj|duo|trio|group|record|music|musical|rock|pop|hip[- ]hop|jazz|electronic|anime|soundtrack|discography|label|released|debut|studio|track|vocaloid)\\b",
        RegexOption.IGNORE_CASE
    )
    private val VARIANT_WORDS = listOf("remix", "cover", "karaoke", "instrumental", "live", "nightcore", "sped up", "slowed", "piano ver", "8-bit", "acoustic")

    suspend fun fetchLinerNotes(track: Track, featureStore: FeatureStore, forceRefresh: Boolean = false): LinerNotes =
        withContext(Dispatchers.IO) {
            val (artistCandidates, titleCandidates) = extractCandidates(track)
            val primaryArtist = artistCandidates.firstOrNull().orEmpty()
            val primaryTitle = titleCandidates.firstOrNull().orEmpty().ifBlank { track.title }
            val cacheKey = "${track.id.ifBlank { primaryTitle.lowercase() }}::${primaryArtist.lowercase()}"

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
            var resolvedArtist = primaryArtist.ifBlank { track.uploader }
            var resolvedArtistEn = ""
            var resolvedTitle = primaryTitle
            var matchedArtistMbid = ""
            val rawTitleLower = track.title.lowercase()

            // 1. MusicBrainz WS/2 Recording Search with strict scoring & validation
            val mbQueries = buildList {
                if (primaryArtist.isNotBlank() && primaryTitle.isNotBlank()) {
                    add("recording:\"${primaryTitle.replace("\"", "")}\" AND artist:\"${primaryArtist.replace("\"", "")}\"")
                    artistCandidates.getOrNull(1)?.let { alt ->
                        add("recording:\"${primaryTitle.replace("\"", "")}\" AND artist:\"${alt.replace("\"", "")}\"")
                    }
                } else if (primaryTitle.isNotBlank()) {
                    add("recording:\"${primaryTitle.replace("\"", "")}\"")
                }
            }

            var bestRec: JSONObject? = null
            var bestScore = -1.0
            for (q in mbQueries) {
                try {
                    val mbUrl = "https://musicbrainz.org/ws/2/recording/?query=${URLEncoder.encode(q, "UTF-8")}&fmt=json&limit=10"
                    val mbResp = getText(mbUrl)
                    if (mbResp.isBlank()) continue
                    val recs = JSONObject(mbResp).optJSONArray("recordings") ?: continue
                    for (i in 0 until recs.length()) {
                        val rec = recs.optJSONObject(i) ?: continue
                        val sc = scoreRecording(rec, primaryTitle, artistCandidates, rawTitleLower)
                        if (sc > bestScore) {
                            bestScore = sc
                            bestRec = rec
                        }
                    }
                    if (bestRec != null && bestScore >= 165.0) break
                } catch (_: Exception) {}
            }

            if (bestRec != null && bestScore >= 115.0) {
                resolvedTitle = bestRec.optString("title", primaryTitle).ifBlank { primaryTitle }
                val credits = bestRec.optJSONArray("artist-credit")
                val firstCredit = credits?.optJSONObject(0)
                val firstArtistObj = firstCredit?.optJSONObject("artist")
                val mbArtist = firstCredit?.optString("name", "")?.ifBlank { firstArtistObj?.optString("name", "") ?: "" }.orEmpty()
                if (mbArtist.isNotBlank()) resolvedArtist = mbArtist
                matchedArtistMbid = firstArtistObj?.optString("id", "").orEmpty()

                val releases = bestRec.optJSONArray("releases")
                if (releases != null && releases.length() > 0) {
                    var bestRel = releases.optJSONObject(0)
                    for (i in 0 until releases.length()) {
                        val r = releases.optJSONObject(i) ?: continue
                        if (r.optString("status", "").equals("Official", true) && r.optString("date", "").length >= 4) {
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
                if (releaseYear.isBlank()) {
                    releaseYear = bestRec.optString("first-release-date", "").take(4)
                }
                val recTags = bestRec.optJSONArray("tags")
                if (recTags != null) {
                    for (i in 0 until minOf(6, recTags.length())) {
                        val name = recTags.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                        if (name.isNotBlank()) tags.add(name)
                    }
                }
            }

            // 2. MusicBrainz Artist lookup to resolve English alias (e.g., "ヨルシカ" -> "Yorushika") & tags
            val artistWikiNames = mutableListOf<String>()
            try {
                var mbArtistObj: JSONObject? = null
                if (matchedArtistMbid.isNotBlank()) {
                    val txt = getText("https://musicbrainz.org/ws/2/artist/${URLEncoder.encode(matchedArtistMbid, "UTF-8")}?inc=aliases+tags&fmt=json")
                    if (txt.isNotBlank()) mbArtistObj = JSONObject(txt)
                } else if (primaryArtist.isNotBlank()) {
                    val aq = "artist:\"${primaryArtist.replace("\"", "")}\""
                    val txt = getText("https://musicbrainz.org/ws/2/artist/?query=${URLEncoder.encode(aq, "UTF-8")}&fmt=json&limit=5")
                    if (txt.isNotBlank()) {
                        val arr = JSONObject(txt).optJSONArray("artists")
                        var bestAScore = -1
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val a = arr.optJSONObject(i) ?: continue
                                var sc = similarity(primaryArtist, a.optString("name", ""))
                                val aliases = a.optJSONArray("aliases")
                                if (aliases != null) {
                                    for (j in 0 until aliases.length()) {
                                        sc = maxOf(sc, similarity(primaryArtist, aliases.optJSONObject(j)?.optString("name", "").orEmpty()))
                                    }
                                }
                                if (sc >= 75 && sc > bestAScore) {
                                    bestAScore = sc
                                    mbArtistObj = a
                                }
                            }
                        }
                    }
                }
                if (mbArtistObj != null) {
                    if (tags.isEmpty()) {
                        val aTags = mbArtistObj.optJSONArray("tags")
                        if (aTags != null) {
                            for (i in 0 until minOf(6, aTags.length())) {
                                val nm = aTags.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                                if (nm.isNotBlank()) tags.add(nm)
                            }
                        }
                    }
                    val aliases = mbArtistObj.optJSONArray("aliases")
                    if (aliases != null) {
                        var fallbackLatin = ""
                        for (i in 0 until aliases.length()) {
                            val al = aliases.optJSONObject(i) ?: continue
                            val nm = al.optString("name", "").trim()
                            val loc = al.optString("locale", "")
                            if (loc == "en" && al.optBoolean("primary", false) && nm.isNotBlank()) {
                                resolvedArtistEn = nm
                                break
                            }
                            if (loc == "en" && resolvedArtistEn.isBlank() && nm.isNotBlank()) {
                                resolvedArtistEn = nm
                            }
                            if (fallbackLatin.isBlank() && nm.matches(Regex("^[A-Za-z0-9\\s.'&-]{2,}$"))) {
                                fallbackLatin = nm
                            }
                        }
                        if (resolvedArtistEn.isBlank() && fallbackLatin.isNotBlank()) resolvedArtistEn = fallbackLatin
                    }
                    if (resolvedArtistEn.isNotBlank()) artistWikiNames.add(resolvedArtistEn)
                    val officialName = mbArtistObj.optString("name", "").trim()
                    if (officialName.isNotBlank() && !artistWikiNames.contains(officialName)) artistWikiNames.add(officialName)
                }
            } catch (_: Exception) {}

            if (resolvedArtist.isNotBlank() && !artistWikiNames.contains(resolvedArtist)) artistWikiNames.add(resolvedArtist)
            for (ac in artistCandidates) {
                if (ac.isNotBlank() && !artistWikiNames.contains(ac)) artistWikiNames.add(ac)
            }

            // 3. Validated Wikipedia REST Summary (Song -> Artist -> Search -> Album, strictly music-verified)
            var summary = ""
            var summaryScope = ""
            var wikiUrl = ""
            var wikiSource = ""
            val expectedNames = (artistWikiNames + listOf(resolvedArtist, resolvedArtistEn)).filter { it.length >= 2 }.distinct()

            // 3a. Song-specific pages
            val songCandidates = buildList {
                for (a in artistWikiNames.take(2)) add("$resolvedTitle ($a song)")
                add("$resolvedTitle (song)")
            }.distinct()
            for (cand in songCandidates) {
                val hit = fetchWikiSummary(cand, expectedNames)
                if (hit != null) {
                    summary = hit.first; wikiUrl = hit.second; wikiSource = "Wikipedia · ${hit.third}"
                    summaryScope = "track"
                    break
                }
            }

            // 3b. Verified Artist pages
            if (summary.isBlank()) {
                val artistPages = buildList {
                    for (a in artistWikiNames.take(2)) {
                        add("$a (band)")
                        add("$a (musician)")
                        add("$a (singer)")
                        add(a)
                    }
                }.distinct()
                for (cand in artistPages) {
                    val hit = fetchWikiSummary(cand, expectedNames)
                    if (hit != null) {
                        summary = hit.first; wikiUrl = hit.second; wikiSource = "Wikipedia · ${hit.third}"
                        summaryScope = "artist"
                        break
                    }
                }
            }

            // 3c. Wikipedia search fallback for non-English artists
            if (summary.isBlank() && artistWikiNames.isNotEmpty()) {
                val hit = searchWikiMusicPage("\"${artistWikiNames[0]}\" band OR singer OR musician", expectedNames)
                if (hit != null) {
                    summary = hit.first; wikiUrl = hit.second; wikiSource = "Wikipedia · ${hit.third}"
                    summaryScope = "artist"
                }
            }

            // 3d. Album fallback
            if (summary.isBlank() && album.isNotBlank() && !album.equals(resolvedTitle, true)) {
                val hit = fetchWikiSummary("$album (album)", expectedNames)
                if (hit != null) {
                    summary = hit.first; wikiUrl = hit.second; wikiSource = "Wikipedia · ${hit.third}"
                    summaryScope = "album"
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
                artistEn = resolvedArtistEn,
                album = album,
                releaseYear = releaseYear,
                label = label,
                tags = tags.toList().take(8),
                summary = summary.ifBlank { "No verified Wikipedia liner notes matched this recording or artist yet." },
                summaryScope = summaryScope,
                wikiUrl = wikiUrl,
                source = sourceLabel,
                fetchedAt = System.currentTimeMillis()
            )
            if (hasRealData) {
                featureStore.saveCachedLinerNotes(cacheKey, notes)
            }
            notes
        }

    private fun normStr(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKC)
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    private fun compactStr(s: String): String = normStr(s).replace(" ", "")

    private fun similarity(a: String, b: String): Int {
        val ca = compactStr(a)
        val cb = compactStr(b)
        if (ca.isEmpty() || cb.isEmpty()) return 0
        if (ca == cb) return 100
        if (ca.length >= 2 && cb.length >= 2) {
            if (cb.contains(ca)) return (72 + (ca.length.toFloat() / cb.length) * 24).toInt()
            if (ca.contains(cb)) return (68 + (cb.length.toFloat() / ca.length) * 24).toInt()
        }
        val ta = normStr(a).split(" ").filter { it.isNotEmpty() }.toSet()
        val tb = normStr(b).split(" ").filter { it.isNotEmpty() }.toSet()
        val tokScore = if (ta.isNotEmpty() && tb.isNotEmpty()) {
            (2.0 * ta.count { tb.contains(it) } / (ta.size + tb.size) * 85.0)
        } else 0.0
        val biScore = if (ca.length >= 2 && cb.length >= 2) {
            val ba = (0 until ca.length - 1).map { ca.substring(it, it + 2) }.toSet()
            val bb = (0 until cb.length - 1).map { cb.substring(it, it + 2) }.toSet()
            (2.0 * ba.count { bb.contains(it) } / (ba.size + bb.size) * 85.0)
        } else 0.0
        return maxOf(tokScore, biScore).toInt()
    }

    private fun scoreRecording(rec: JSONObject, targetTitle: String, artistCandidates: List<String>, rawTitleLower: String): Double {
        val recTitle = rec.optString("title", "")
        val titleScore = similarity(targetTitle, recTitle)
        if (titleScore < 50) return -1.0

        val recArtists = mutableListOf<String>()
        val credits = rec.optJSONArray("artist-credit")
        if (credits != null) {
            for (i in 0 until credits.length()) {
                val c = credits.optJSONObject(i) ?: continue
                c.optString("name", "").takeIf { it.isNotBlank() }?.let { recArtists.add(it) }
                val aObj = c.optJSONObject("artist")
                aObj?.optString("name", "")?.takeIf { it.isNotBlank() }?.let { recArtists.add(it) }
                aObj?.optString("sort-name", "")?.takeIf { it.isNotBlank() }?.let { recArtists.add(it) }
            }
        }

        var artistScore = 0
        if (artistCandidates.isNotEmpty() && recArtists.isNotEmpty()) {
            for (ac in artistCandidates) {
                for (ra in recArtists) {
                    artistScore = maxOf(artistScore, similarity(ac, ra))
                }
            }
            if (artistScore < 42) return -1.0
        }

        val recLower = recTitle.lowercase()
        var penalty = 0.0
        for (vw in VARIANT_WORDS) {
            if (recLower.contains(vw) && !rawTitleLower.contains(vw)) penalty += 45.0
        }
        val mbScore = rec.optInt("score", 0)
        val releases = rec.optJSONArray("releases")
        var hasOfficial = false
        if (releases != null) {
            for (i in 0 until releases.length()) {
                if (releases.optJSONObject(i)?.optString("status", "").equals("Official", true)) {
                    hasOfficial = true; break
                }
            }
        }
        return titleScore * 1.35 + artistScore * 1.15 + mbScore * 0.2 + (if (hasOfficial) 12.0 else 0.0) - penalty
    }

    private fun fetchWikiSummary(pageName: String, expectedNames: List<String>): Triple<String, String, String>? {
        val clean = pageName.trim().replace(" ", "_")
        if (clean.length < 2) return null
        return try {
            val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
            val txt = getText("https://en.wikipedia.org/api/rest_v1/page/summary/$encoded")
            if (txt.isBlank()) return null
            val o = JSONObject(txt)
            if (o.optString("type", "") == "disambiguation") return null
            val extract = o.optString("extract", "").trim()
            if (extract.length < 40 || extract.contains("may refer to:", ignoreCase = true)) return null
            val title = o.optString("title", pageName)
            val desc = o.optString("description", "")
            val combined = "$title $desc $extract"
            if (!MUSIC_WIKI_RE.containsMatchIn(combined)) return null
            if (expectedNames.isNotEmpty()) {
                val lower = combined.lowercase()
                val matched = expectedNames.any { lower.contains(it.lowercase()) }
                if (!matched && !MUSIC_WIKI_RE.containsMatchIn(desc)) return null
            }
            val pageUrl = o.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page", "") ?: ""
            Triple(extract, pageUrl, title)
        } catch (_: Exception) {
            null
        }
    }

    private fun searchWikiMusicPage(query: String, expectedNames: List<String>): Triple<String, String, String>? {
        return try {
            val txt = getText("https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${URLEncoder.encode(query, "UTF-8")}&srlimit=4&format=json")
            if (txt.isBlank()) return null
            val hits = JSONObject(txt).optJSONObject("query")?.optJSONArray("search") ?: return null
            for (i in 0 until hits.length()) {
                val h = hits.optJSONObject(i) ?: continue
                val t = h.optString("title", "")
                val sn = h.optString("snippet", "")
                if (!MUSIC_WIKI_RE.containsMatchIn("$t $sn")) continue
                val res = fetchWikiSummary(t, expectedNames)
                if (res != null) return res
            }
            null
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

    private fun cleanArtist(raw: String): String {
        val s = raw.trim()
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("VEVO$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\b(Official|Music|Channel|Records|Recordings|TV|Lyrics|YouTube)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
        return if (s.matches(Regex("^(7clouds|nocopyrightsounds|ncs|trap nation|proximity|mrsuicidesheep|nightcore|chill nation|unique vibes|local device|local file)$", RegexOption.IGNORE_CASE))) "" else s
    }

    private fun cleanTitle(raw: String): String = raw.trim()
        .replace(Regex("\\s*\\|.*$"), "")
        .replace(Regex("【[^】]*】"), " ")
        .replace(Regex("『([^』]*)』"), " $1 ")
        .replace(Regex("「([^」]*)」"), " $1 ")
        .replace(Regex("[\\(\\[（][^\\)\\]）]*?\\b(official|video|music video|mv|m/v|audio|lyrics?|visualizer|hd|4k|hq|live|remaster(ed)?|explicit|clean|sub(bed)?|ost|full|ver\\.?|version|sped up|slowed|reverb|nightcore|pv)\\b[^\\)\\]）]*[\\)\\]）]", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\s*[\\(\\[]?\\b(ft\\.?|feat\\.?|featuring)\\b[^\\)\\]]*[\\)\\]]?", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\s{2,}"), " ")
        .trim()

    private fun extractCandidates(track: Track): Pair<List<String>, List<String>> {
        val cleanedTitle = cleanTitle(track.title)
        val cleanedUploader = cleanArtist(track.uploader)
        val uploaderParts = cleanedUploader.split(Regex("\\s*[/,&×・]\\s*")).map { cleanArtist(it) }.filter { it.isNotBlank() }

        val artists = mutableListOf<String>()
        val titles = mutableListOf<String>()
        fun addUnique(list: MutableList<String>, v: String) {
            if (v.isNotBlank() && list.none { it.equals(v, ignoreCase = true) }) list.add(v)
        }

        val dash = Regex("^(.+?)\\s+[-–—]\\s+(.+)$").find(cleanedTitle)
        if (dash != null) {
            addUnique(artists, cleanArtist(dash.groupValues[1]))
            addUnique(titles, dash.groupValues[2].trim())
        } else {
            val slash = Regex("^(.+?)\\s*/\\s*(.+)$").find(cleanedTitle)
            if (slash != null) {
                addUnique(titles, slash.groupValues[1].trim())
                addUnique(artists, cleanArtist(slash.groupValues[2]))
            }
        }
        for (p in uploaderParts) addUnique(artists, p)
        addUnique(artists, cleanedUploader)
        addUnique(titles, cleanedTitle)
        return artists.take(4) to titles.take(3)
    }
}
