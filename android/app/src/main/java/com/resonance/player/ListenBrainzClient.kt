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

/**
 * Free open-source ListenBrainz Scrobbling Client (`playing_now` + completed `single` listens).
 * Zero API keys required — uses the user's personal ListenBrainz token if configured.
 */
object ListenBrainzClient {
    private const val ENDPOINT = "https://api.listenbrainz.org/1/submit-listens"
    private const val VALIDATE_ENDPOINT = "https://api.listenbrainz.org/1/validate-token"

    data class TokenStatus(val valid: Boolean, val userName: String = "", val message: String = "")

    suspend fun validateToken(token: String): TokenStatus = withContext(Dispatchers.IO) {
        val t = token.trim()
        if (t.isEmpty()) return@withContext TokenStatus(false, message = "Token is empty")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(VALIDATE_ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Authorization", "Token $t")
                setRequestProperty("User-Agent", "Resonance-Android/1.1.1")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            if (code in 200..299 && body.isNotBlank()) {
                val json = JSONObject(body)
                val valid = json.optBoolean("valid", false)
                val user = json.optString("user_name", "")
                val msg = json.optString("message", if (valid) "Connected as $user" else "Invalid token")
                TokenStatus(valid, user, msg)
            } else {
                TokenStatus(false, message = "HTTP $code")
            }
        } catch (e: Exception) {
            TokenStatus(false, message = e.message ?: "Network error")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    suspend fun submitPlayingNow(token: String, track: Track): Boolean =
        submit(token, listenType = "playing_now", track = track, listenedAtSec = null)

    suspend fun submitScrobble(token: String, track: Track, listenedAtSec: Long = System.currentTimeMillis() / 1000L): Boolean =
        submit(token, listenType = "single", track = track, listenedAtSec = listenedAtSec)

    private suspend fun submit(
        token: String,
        listenType: String,
        track: Track,
        listenedAtSec: Long?
    ): Boolean = withContext(Dispatchers.IO) {
        val t = token.trim()
        if (t.isEmpty()) return@withContext false

        val (cleanArtist, cleanTitle) = cleanTrackMetadata(track)
        if (cleanTitle.isBlank()) return@withContext false

        var conn: HttpURLConnection? = null
        try {
            val meta = JSONObject().apply {
                put("artist_name", cleanArtist.ifBlank { "Unknown Artist" })
                put("track_name", cleanTitle)
                put("additional_info", JSONObject().apply {
                    put("media_player", "Resonance Android")
                    put("submission_client", "Resonance-Android")
                    put("submission_client_version", "1.1.1")
                    if (track.durationSeconds > 0) put("duration_ms", track.durationSeconds * 1000L)
                    if (track.source == "youtube" && track.id.length == 11) {
                        put("origin_url", "https://www.youtube.com/watch?v=${track.id}")
                    }
                })
            }
            val item = JSONObject().apply {
                if (listenedAtSec != null) put("listened_at", listenedAtSec)
                put("track_metadata", meta)
            }
            val payload = JSONObject().apply {
                put("listen_type", listenType)
                put("payload", JSONArray().put(item))
            }

            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Authorization", "Token $t")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", "Resonance-Android/1.1.1")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun cleanTrackMetadata(track: Track): Pair<String, String> {
        var artist = track.uploader
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*VEVO$", RegexOption.IGNORE_CASE), "")
            .trim()
        var title = track.title
            .replace(Regex("\\s*[\\(\\[]\\s*(official|lyric|lyrics|audio|video|mv|hd|4k|visualizer)[^\\)\\]]*[\\)\\]]", RegexOption.IGNORE_CASE), "")
            .trim()
        if (title.contains(" - ") && (artist.isBlank() || artist.equals("YouTube", true) || artist.equals("Local Device", true))) {
            artist = title.substringBefore(" - ").trim()
            title = title.substringAfter(" - ").trim()
        }
        return artist to title
    }
}
