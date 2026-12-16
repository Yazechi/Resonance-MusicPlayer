package com.resonance.player

data class Track(
    val id: String,
    val title: String,
    val uploader: String,
    val duration: String = "",
    val durationSeconds: Int = 0,
    val thumbnail: String = if (id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else "",
    val source: String = "youtube", // "youtube" | "local"
    val localUri: String = "",
    val offlinePath: String = ""
)

data class Playlist(
    val id: String,
    val name: String,
    val description: String = "",
    val tracks: MutableList<Track> = mutableListOf(),
    val createdAt: Long = System.currentTimeMillis()
)

data class HistoryEntry(
    val id: String,
    val title: String,
    val uploader: String,
    val thumbnail: String,
    val durationSeconds: Int,
    val ts: Long
)

data class LyricLine(
    val timeMs: Long?, // null for plain unsynced lyrics
    val text: String
)

data class LyricsResult(
    val source: String,
    val synced: Boolean,
    val lines: List<LyricLine>
)

data class AudioDspSettings(
    val speed: Float = 1.0f,
    val pitchSemitones: Float = 0f,
    val tapeLink: Boolean = false, // true = speed shifts pitch naturally (Slowed+Reverb / Nightcore)
    val reverbMix: Int = 0,        // 0..100
    val vibe: String = "normal",   // normal | slowed | nightcore | custom
    val eqPreset: String = "flat",
    val eqBands: IntArray = intArrayOf(0, 0, 0, 0, 0), // -12..+12 dB
    val autoEqProfile: String = "off",
    val crossfeed: Boolean = false,
    val vocalReduction: Boolean = false,
    val lofiCassette: Boolean = false,
    val orbit8d: Boolean = false,
    val perTrackMemory: Boolean = true
)

data class SponsorSegment(
    val startSec: Double,
    val endSec: Double,
    val category: String,
    val uuid: String = ""
)

data class CuePoint(
    val pad: Int, // 1..4
    val timeSec: Double,
    val note: String = ""
)

data class TrackSonicFeatures(
    val bpm: Int = 0,
    val energy: Float = 0.5f,
    val brightness: Float = 0.5f,
    val bass: Float = 0.5f,
    val updatedAt: Long = System.currentTimeMillis()
)

data class LinerNotes(
    val title: String,
    val artist: String,
    val album: String = "",
    val releaseYear: String = "",
    val label: String = "",
    val tags: List<String> = emptyList(),
    val summary: String = "",
    val wikiUrl: String = "",
    val source: String = "",
    val fetchedAt: Long = System.currentTimeMillis()
)

data class AtmosphereState(
    val enabled: Boolean = false,
    val rain: Float = 0f,
    val vinyl: Float = 0f,
    val brown: Float = 0f,
    val fireplace: Float = 0f,
    val cafe: Float = 0f
) {
    fun hasAnyActiveLayer(): Boolean =
        enabled && (rain > 0.005f || vinyl > 0.005f || brown > 0.005f || fireplace > 0.005f || cafe > 0.005f)
}

data class SmartMix(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val tracks: List<Track>
)

data class AiSuggestion(
    val query: String,
    val reason: String
)

data class AiChatMessage(
    val role: String, // "user" | "assistant"
    val text: String,
    val suggestions: List<AiSuggestion> = emptyList()
)

data class AlbumPalette(
    val primary: Int,
    val secondary: Int,
    val glow: Int
)

data class VizFrame(
    val rms: Float = 0f,
    val peak: Float = 0f,
    val rmsL: Float = 0f,
    val rmsR: Float = 0f,
    val peakL: Float = 0f,
    val peakR: Float = 0f,
    val flux: Float = 0f,
    val low: Float = 0f,
    val sub: Float = 0f,
    val bass: Float = 0f,
    val lowMid: Float = 0f,
    val mid: Float = 0f,
    val vocal: Float = 0f,
    val highMid: Float = 0f,
    val treble: Float = 0f,
    val hihat: Float = 0f,
    val kick: Float = 0f,
    val snare: Float = 0f,
    val beat: Float = 0f,
    val centroid: Float = 0f,
    val bands: FloatArray = FloatArray(32),
    val wave: FloatArray = FloatArray(64),
    val bpm: Int = 0,
    val bpmConfidence: Float = 0f
)

data class TopTrackStat(
    val track: Track,
    val count: Int,
    val sharePct: Int
)

data class TopArtistStat(
    val artist: String,
    val count: Int,
    val sharePct: Int
)

data class DailyPoint(
    val date: String,
    val label: String,
    val count: Int
)

data class InsightsData(
    val range: String,
    val totalPlays: Int,
    val totalMinutes: Int,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val discoveryRate: Int,
    val avgPlaysPerDay: Float,
    val currentStreakDays: Int,
    val longestStreakDays: Int,
    val peakHour: Int?,
    val peakDay: String,
    val persona: String,
    val hourlyDistribution: IntArray,
    val weekdayDistribution: IntArray,
    val dailyActivity: List<DailyPoint>,
    val topTracks: List<TopTrackStat>,
    val topArtists: List<TopArtistStat>
)
