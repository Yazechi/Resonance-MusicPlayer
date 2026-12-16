package com.resonance.player

import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure local algorithmic curation & sequencing engine (Zero AI):
 * 1. Vault Digger Anti-Repeat Shuffle (avoids back-to-back artists, weights unplayed/older tracks higher)
 * 2. Smart Auto-Mixes (Forgotten Gems, Late-Night Rotation, Heavy Rotation, Fresh Discoveries)
 * 3. Local Sonic Analysis Flow Sequencer ("arc", "warmup", "winddown", "similar")
 */
object SmartMixEngine {

    /**
     * Vault Digger Anti-Repeat Shuffle:
     * Avoids back-to-back artists whenever alternatives exist and boosts weight of less-recently-played tracks.
     */
    fun pickNextTrackIndex(
        queue: List<Track>,
        currentIndex: Int,
        recentTrackIds: List<String>,
        history: List<HistoryEntry>,
        vaultDiggerEnabled: Boolean
    ): Int {
        if (queue.isEmpty()) return -1
        if (queue.size == 1) return 0

        // Deduplicate by ID & normalized cleaned title so duplicate uploads cannot repeat
        val curTrack = queue.getOrNull(currentIndex)
        val curTitleNorm = normTitle(curTrack?.title.orEmpty())
        val recentNormTitles = recentTrackIds.mapNotNull { id ->
            queue.firstOrNull { it.id == id }?.let { normTitle(it.title) }
        }.toSet()

        val candidates = queue.indices.filter { idx ->
            idx != currentIndex &&
                (curTitleNorm.isBlank() || normTitle(queue[idx].title) != curTitleNorm)
        }.ifEmpty { queue.indices.filter { it != currentIndex } }
        if (candidates.isEmpty()) return currentIndex

        if (!vaultDiggerEnabled) {
            return candidates.random()
        }

        val currentArtist = normArtist(curTrack?.uploader.orEmpty())
        val now = System.currentTimeMillis()

        // Map trackId -> last played timestamp & total play count from history
        val lastPlayedAt = mutableMapOf<String, Long>()
        val playCounts = mutableMapOf<String, Int>()
        for (h in history) {
            playCounts[h.id] = (playCounts[h.id] ?: 0) + 1
            val prev = lastPlayedAt[h.id] ?: 0L
            if (h.ts > prev) lastPlayedAt[h.id] = h.ts
        }

        // Strongly avoid repeating any song played in the current session cycle until all tracks played
        val recentSet = recentTrackIds.takeLast(min(30, max(5, queue.size - 1))).toSet()
        val unplayedInCycle = candidates.filter { idx ->
            val tr = queue[idx]
            !recentSet.contains(tr.id) && (normTitle(tr.title).isBlank() || !recentNormTitles.contains(normTitle(tr.title)))
        }
        val basePool = if (unplayedInCycle.isNotEmpty()) unplayedInCycle else candidates

        // Prefer different artist when available
        val diffArtistCandidates = if (currentArtist.isNotBlank()) {
            basePool.filter { normArtist(queue[it].uploader) != currentArtist }
        } else basePool
        val pool = if (diffArtistCandidates.isNotEmpty()) diffArtistCandidates else basePool
        val weights = DoubleArray(pool.size)
        var totalWeight = 0.0

        for (i in pool.indices) {
            val tr = queue[pool[i]]
            var w = 1.0

            // Strong penalty for tracks played in the current session window
            if (recentSet.contains(tr.id)) {
                w *= 0.14
            } else {
                w *= 1.8
            }

            // Reward "vault" tracks not played recently
            val lastTs = lastPlayedAt[tr.id]
            if (lastTs == null) {
                w *= 2.4 // Fresh/unplayed track boost
            } else {
                val hoursAgo = ((now - lastTs).coerceAtLeast(0L)) / 3_600_000.0
                w *= when {
                    hoursAgo < 1.0 -> 0.35
                    hoursAgo < 12.0 -> 0.85
                    hoursAgo < 72.0 -> 1.5
                    else -> 2.6
                }
            }

            // Mild inverse play-count bonus so hidden tracks surface
            val plays = playCounts[tr.id] ?: 0
            w *= (1.0 / (1.0 + plays * 0.12)).coerceAtLeast(0.35)

            weights[i] = w.coerceAtLeast(0.05)
            totalWeight += weights[i]
        }

        var r = Random.nextDouble(totalWeight)
        for (i in pool.indices) {
            r -= weights[i]
            if (r <= 0.0) return pool[i]
        }
        return pool.last()
    }

    /**
     * Generates up to 4 dynamic Smart Auto-Mixes strictly from local listening history,
     * favorites, playlists, and sonic features.
     */
    fun computeAutoMixes(localStore: LocalStore, featureStore: FeatureStore): List<SmartMix> {
        val history = localStore.getHistory()
        val favorites = localStore.getFavorites()
        val playlists = localStore.getPlaylists()
        val features = featureStore.getAllSonicFeatures()
        val now = System.currentTimeMillis()

        // Build unified track catalog & stats
        val trackById = linkedMapOf<String, Track>()
        val playCount = mutableMapOf<String, Int>()
        val lastPlayed = mutableMapOf<String, Long>()
        val nightPlays = mutableMapOf<String, Int>()
        val cal = Calendar.getInstance()

        for (f in favorites) trackById[f.id] = f
        for (pl in playlists) {
            for (t in pl.tracks) trackById.putIfAbsent(t.id, t)
        }
        for (h in history) {
            trackById.putIfAbsent(
                h.id,
                Track(
                    id = h.id,
                    title = h.title,
                    uploader = h.uploader,
                    duration = if (h.durationSeconds > 0) "${h.durationSeconds / 60}:${String.format("%02d", h.durationSeconds % 60)}" else "",
                    durationSeconds = h.durationSeconds,
                    thumbnail = h.thumbnail.ifBlank { if (h.id.length == 11) "https://i.ytimg.com/vi/${h.id}/hqdefault.jpg" else "" }
                )
            )
            playCount[h.id] = (playCount[h.id] ?: 0) + 1
            val prev = lastPlayed[h.id] ?: 0L
            if (h.ts > prev) lastPlayed[h.id] = h.ts
            if (h.ts > 0L) {
                cal.timeInMillis = h.ts
                val hr = cal.get(Calendar.HOUR_OF_DAY)
                if (hr >= 21 || hr <= 4) {
                    nightPlays[h.id] = (nightPlays[h.id] ?: 0) + 1
                }
            }
        }

        if (trackById.isEmpty()) return emptyList()
        val mixes = mutableListOf<SmartMix>()

        // 1. Forgotten Gems: liked or played >= 2 times, untouched for >= 3 days (or oldest half)
        val threeDaysMs = 3L * 86_400_000L
        val favIds = favorites.map { it.id }.toSet()
        val gems = trackById.values
            .filter { t ->
                val plays = playCount[t.id] ?: 0
                val last = lastPlayed[t.id] ?: 0L
                (favIds.contains(t.id) || plays >= 2) && (last == 0L || now - last >= threeDaysMs)
            }
            .sortedBy { lastPlayed[it.id] ?: 0L }
            .take(18)
            .ifEmpty {
                // Fallback for newer libraries: oldest played tracks
                trackById.values.filter { (lastPlayed[it.id] ?: 0L) > 0L }
                    .sortedBy { lastPlayed[it.id] ?: Long.MAX_VALUE }
                    .take(14)
            }
        if (gems.size >= 2) {
            mixes.add(
                SmartMix(
                    id = "forgotten_gems",
                    title = "Forgotten Gems",
                    subtitle = "Loved tracks you haven't spun lately",
                    badge = "VAULT",
                    tracks = gems
                )
            )
        }

        // 2. Late-Night Rotation: played 21:00–04:00 or low-energy mellow tracks
        val lateNight = trackById.values
            .sortedByDescending { t ->
                val np = nightPlays[t.id] ?: 0
                val f = features[t.id]
                val mellowBonus = if (f != null) (1f - f.energy) * 2.5f else 0f
                np * 3.0f + mellowBonus
            }
            .filter { (nightPlays[it.id] ?: 0) > 0 || (features[it.id]?.energy ?: 1f) < 0.55f }
            .take(18)
        if (lateNight.size >= 2) {
            mixes.add(
                SmartMix(
                    id = "late_night",
                    title = "Late-Night Rotation",
                    subtitle = "After-hours sessions & mellow grooves",
                    badge = "22:00+",
                    tracks = lateNight
                )
            )
        }

        // 3. Heavy Rotation: most replayed anthems
        val heavy = playCount.entries
            .sortedByDescending { it.value }
            .mapNotNull { trackById[it.key] }
            .take(18)
        if (heavy.size >= 2) {
            mixes.add(
                SmartMix(
                    id = "heavy_rotation",
                    title = "Heavy Rotation",
                    subtitle = "Your top most-played tracks",
                    badge = "ON REPEAT",
                    tracks = heavy
                )
            )
        }

        // 4. Fresh Discoveries: saved or heard once recently
        val fresh = trackById.values
            .filter { (playCount[it.id] ?: 0) <= 1 }
            .sortedByDescending { lastPlayed[it.id] ?: 0L }
            .take(18)
        if (fresh.size >= 2) {
            mixes.add(
                SmartMix(
                    id = "fresh_discoveries",
                    title = "Fresh Discoveries",
                    subtitle = "Saved gems & first-time listens",
                    badge = "FRESH",
                    tracks = fresh
                )
            )
        }

        return mixes
    }

    /**
     * Local Sonic Analysis Flow Sequencer.
     * Reorders any queue or playlist using captured { bpm, energy, brightness, bass } vectors:
     * - "arc": Chill -> Peak -> Cool-down festival curve
     * - "warmup": Ascending energy & BPM
     * - "winddown": Descending energy & BPM
     * - "similar": Greedy 4D Euclidean nearest-neighbor chain starting from currentTrack
     */
    private fun normTitle(raw: String): String {
        return raw.lowercase()
            .replace(Regex("【[^】]*】|『[^』]*』"), " ")
            .replace(Regex("[\\(\\[（][^\\)\\]）]*?(official|video|mv|audio|lyric|lyrics|hd|4k|live|full|ver\\.?|version)[^\\)\\]）]*?[\\)\\]）]"), " ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), "")
            .trim()
    }

    private fun normArtist(raw: String): String {
        return raw.trim().lowercase()
            .replace(Regex("\\s*-\\s*topic$"), "")
            .replace(Regex("vevo$"), "")
            .replace(Regex("\\b(official|music|channel)\\b"), "")
            .trim()
    }

    fun sequenceByFlow(
        tracks: List<Track>,
        currentTrack: Track?,
        mode: String,
        featuresMap: Map<String, TrackSonicFeatures>
    ): List<Track> {
        if (tracks.size <= 1) return tracks

        fun vec(t: Track): TrackSonicFeatures {
            return featuresMap[t.id] ?: estimateFallbackFeatures(t)
        }

        fun intensity(t: Track): Float {
            val f = vec(t)
            val bpmNorm = if (f.bpm > 0) ((f.bpm - 65f) / 120f).coerceIn(0f, 1f) else 0.5f
            return f.energy * 0.50f + bpmNorm * 0.30f + f.bass * 0.12f + f.brightness * 0.08f
        }

        return when (mode.lowercase()) {
            "warmup" -> tracks.sortedBy { intensity(it) }
            "winddown" -> tracks.sortedByDescending { intensity(it) }
            "arc" -> {
                val sorted = tracks.sortedBy { intensity(it) }
                val rise = mutableListOf<Track>()
                val fall = mutableListOf<Track>()
                sorted.forEachIndexed { idx, t ->
                    if (idx % 2 == 0) rise.add(t) else fall.add(t)
                }
                fall.reverse()
                rise + fall
            }
            "similar" -> {
                val remaining = tracks.toMutableList()
                val start = currentTrack?.let { ct -> remaining.find { it.id == ct.id } } ?: remaining.first()
                remaining.remove(start)
                val ordered = mutableListOf(start)
                while (remaining.isNotEmpty()) {
                    val lastFeat = vec(ordered.last())
                    var bestIdx = 0
                    var bestDist = Float.MAX_VALUE
                    for (i in remaining.indices) {
                        val d = sonicDistance(lastFeat, vec(remaining[i]))
                        if (d < bestDist) {
                            bestDist = d
                            bestIdx = i
                        }
                    }
                    ordered.add(remaining.removeAt(bestIdx))
                }
                ordered
            }
            else -> tracks
        }
    }

    private fun sonicDistance(a: TrackSonicFeatures, b: TrackSonicFeatures): Float {
        val bpmA = (if (a.bpm > 0) a.bpm else 118) / 200f
        val bpmB = (if (b.bpm > 0) b.bpm else 118) / 200f
        val dBpm = (bpmA - bpmB) * 1.1f
        val dE = (a.energy - b.energy) * 1.3f
        val dBr = a.brightness - b.brightness
        val dBa = a.bass - b.bass
        return sqrt((dBpm * dBpm + dE * dE + dBr * dBr + dBa * dBa).toDouble()).toFloat()
    }

    private fun estimateFallbackFeatures(track: Track): TrackSonicFeatures {
        val h = abs(track.id.hashCode())
        val lower = "${track.title} ${track.uploader}".lowercase()
        var energy = 0.48f + ((h % 30) / 100f)
        var bpm = 92 + (h % 58)
        var bass = 0.45f + (((h / 7) % 35) / 100f)
        var bright = 0.45f + (((h / 13) % 35) / 100f)
        when {
            lower.contains("lofi") || lower.contains("chill") || lower.contains("acoustic") || lower.contains("piano") || lower.contains("slowed") -> {
                energy = (energy * 0.55f).coerceIn(0.15f, 0.48f)
                bpm = (72 + (h % 26))
            }
            lower.contains("phonk") || lower.contains("edm") || lower.contains("nightcore") || lower.contains("remix") || lower.contains("metal") -> {
                energy = (0.72f + (h % 24) / 100f).coerceIn(0.70f, 0.96f)
                bpm = (128 + (h % 42))
                bass = (bass + 0.22f).coerceIn(0f, 1f)
            }
        }
        return TrackSonicFeatures(bpm = bpm, energy = energy, brightness = bright, bass = bass)
    }
}
