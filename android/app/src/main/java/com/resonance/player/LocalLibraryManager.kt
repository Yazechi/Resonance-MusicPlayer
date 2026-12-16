package com.resonance.player

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Manages:
 * 1. Scoped Storage (SAF) Local Device Audio Import (`content://` URIs + MediaMetadataRetriever)
 * 2. Offline YouTube Audio Caching (`filesDir/offline_cache/<id>.m4a`) with progress callbacks
 */
object LocalLibraryManager {

    private fun offlineDir(context: Context): File =
        File(context.filesDir, "offline_cache").apply { if (!exists()) mkdirs() }

    fun getOfflineFile(context: Context, trackId: String): File? {
        if (trackId.isBlank()) return null
        val safeId = sanitizeId(trackId)
        val f = File(offlineDir(context), "$safeId.m4a")
        return if (f.exists() && f.length() > 16_384L) f else null
    }

    fun listOfflineIds(context: Context): Set<String> {
        val dir = offlineDir(context)
        val files = dir.listFiles() ?: return emptySet()
        return files.asSequence()
            .filter { it.isFile && it.name.endsWith(".m4a") && it.length() > 16_384L }
            .map { it.name.removeSuffix(".m4a") }
            .toSet()
    }

    fun getOfflineCacheStats(context: Context): Pair<Int, Long> {
        val dir = offlineDir(context)
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".m4a") && it.length() > 16_384L } ?: emptyList()
        return files.size to files.sumOf { it.length() }
    }

    fun deleteOfflineFile(context: Context, trackId: String): Boolean {
        val safeId = sanitizeId(trackId)
        val f = File(offlineDir(context), "$safeId.m4a")
        return if (f.exists()) f.delete() else false
    }

    fun clearOfflineCache(context: Context): Int {
        val dir = offlineDir(context)
        val files = dir.listFiles() ?: return 0
        var count = 0
        for (f in files) {
            if (f.isFile && f.delete()) count++
        }
        return count
    }

    suspend fun downloadForOffline(
        context: Context,
        track: Track,
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        if (track.source == "local") {
            throw IllegalArgumentException("Local device audio is already offline")
        }
        val safeId = sanitizeId(track.id)
        val finalFile = File(offlineDir(context), "$safeId.m4a")
        val partFile = File(offlineDir(context), "$safeId.m4a.part")

        val stream = YouTubeExtractor.resolveAudioStream(track.id)
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(stream.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 20000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", stream.userAgent)
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download returned HTTP $code")
            }
            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1
            val buf = ByteArray(16_384)
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (totalBytes > 0L) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (partFile.length() < 16_384L) {
                partFile.delete()
                throw IllegalStateException("Downloaded audio file was incomplete")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            onProgress(100)
            finalFile
        } catch (e: Exception) {
            try { partFile.delete() } catch (_: Exception) {}
            throw e
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    suspend fun importLocalUris(
        context: Context,
        uris: List<Uri>,
        featureStore: FeatureStore
    ): List<Track> = withContext(Dispatchers.IO) {
        val imported = mutableListOf<Track>()
        for (uri in uris) {
            try {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }

                val displayName = queryDisplayName(context, uri)
                var title = displayName.substringBeforeLast(".").ifBlank { "Local Audio" }
                var artist = "Local Device"
                var durationSec = 0

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.trim()?.takeIf { it.isNotEmpty() }?.let { title = it }
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.trim()?.takeIf { it.isNotEmpty() }?.let { artist = it }
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                            ?.trim()?.takeIf { it.isNotEmpty() }?.let { artist = it }
                    val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (durMs > 0L) durationSec = (durMs / 1000L).toInt()
                } catch (_: Exception) {
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                }

                val id = "local_" + shortHash(uri.toString())
                val durStr = if (durationSec > 0) "${durationSec / 60}:${String.format("%02d", durationSec % 60)}" else ""
                imported.add(
                    Track(
                        id = id,
                        title = title,
                        uploader = artist,
                        duration = durStr,
                        durationSeconds = durationSec,
                        thumbnail = "",
                        source = "local",
                        localUri = uri.toString()
                    )
                )
            } catch (_: Exception) {
            }
        }
        if (imported.isNotEmpty()) {
            featureStore.addLocalTracks(imported)
        }
        imported
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: uri.lastPathSegment ?: "Local Audio"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Local Audio"
        }
    }

    private fun sanitizeId(id: String): String =
        id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)

    private fun shortHash(input: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return md.take(8).joinToString("") { "%02x".format(it) }
    }
}
