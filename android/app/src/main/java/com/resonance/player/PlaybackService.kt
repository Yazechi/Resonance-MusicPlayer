package com.resonance.player

import android.content.Context
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zero-permission real-time PCM audio analyzer tapped directly inside ExoPlayer's audio pipeline.
 * Computes 16-band spectrum, Stereo L/R RMS, Sub/Bass/Mid/Treble, and adaptive Kick/Snare beat onsets!
 */
@OptIn(UnstableApi::class)
class ResonanceAudioTap : BaseAudioProcessor() {
    @Volatile
    var latestFrame: VizFrame = VizFrame()
        private set

    private var channels = 2
    private var sampleRate = 48000
    private val ringSize = 512
    private val monoRing = FloatArray(ringSize)
    private var ringIdx = 0
    private var samplesSinceEmit = 0
    private var envPeak = 0.25f

    private val bassHist = FloatArray(24)
    private var histIdx = 0
    private var histCount = 0
    private var lastKickAt = 0L
    private var kickPulse = 0f
    private var snarePulse = 0f
    private var prevBass = 0f
    private var prevHigh = 0f

    // Precomputed DFT frequencies (16 log-spaced bins from 50Hz to 12kHz)
    private val bandFreqs = floatArrayOf(50f, 75f, 110f, 160f, 230f, 340f, 500f, 740f, 1100f, 1600f, 2300f, 3300f, 4800f, 6800f, 9400f, 12500f)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        channels = max(1, inputAudioFormat.channelCount)
        sampleRate = max(8000, inputAudioFormat.sampleRate)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val dup = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var sumL = 0.0
        var sumR = 0.0
        var frames = 0

        while (dup.remaining() >= channels * 2) {
            val l = dup.short / 32768f
            val r = if (channels >= 2) dup.short / 32768f else l
            if (channels > 2) {
                dup.position(dup.position() + (channels - 2) * 2)
            }
            sumL += l * l
            sumR += r * r
            val m = (l + r) * 0.5f
            monoRing[ringIdx] = m
            ringIdx = (ringIdx + 1) % ringSize
            frames++
            samplesSinceEmit++
        }

        // Emit frame roughly every ~30ms (~33fps)
        val emitInterval = max(512, sampleRate / 33)
        if (frames > 0 && samplesSinceEmit >= emitInterval) {
            samplesSinceEmit = 0
            val rawL = sqrt(sumL / frames).toFloat()
            val rawR = sqrt(sumR / frames).toFloat()
            val rawRms = (rawL + rawR) * 0.5f
            analyzeWindow(rawRms, rawL, rawR)
        }

        // Pass PCM audio through bit-identically untouched!
        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    private fun analyzeWindow(rawRms: Float, rawL: Float, rawR: Float) {
        if (rawRms < 0.002f) {
            kickPulse *= 0.7f
            snarePulse *= 0.7f
            latestFrame = VizFrame()
            return
        }

        envPeak = max(0.16f, max(envPeak * 0.992f, rawRms))
        val gain = min(3.2f, 0.72f / envPeak)
        val rms = (rawRms * gain).coerceIn(0f, 1f)
        val rmsL = (rawL * gain).coerceIn(0f, 1f)
        val rmsR = (rawR * gain).coerceIn(0f, 1f)

        // Goertzel energy across all 16 real logarithmic bands
        val bands = FloatArray(16)
        val n = 256
        val start = (ringIdx - n + ringSize) % ringSize
        for (b in 0 until 16) {
            val freq = min(bandFreqs[b], sampleRate * 0.46f)
            val omega = (2.0 * PI * freq) / sampleRate
            val coeff = 2.0 * cos(omega)
            var s0 = 0.0
            var s1 = 0.0
            var s2 = 0.0
            for (i in 0 until n) {
                val sample = monoRing[(start + i) % ringSize] * (0.5 - 0.5 * cos(2.0 * PI * i / (n - 1)))
                s0 = sample + coeff * s1 - s2
                s2 = s1
                s1 = s0
            }
            val power = max(0.0, s1 * s1 + s2 * s2 - coeff * s1 * s2)
            val mag = (sqrt(power) / (n * 0.14)).toFloat() * gain * (0.75f + b * 0.045f)
            bands[b] = mag.coerceIn(0f, 1f)
        }

        val sub = ((bands[0] + bands[1]) * 0.5f).coerceIn(0f, 1f)
        val bass = ((bands[2] + bands[3] + bands[4]) / 3f).coerceIn(0f, 1f)
        val mid = ((bands[6] + bands[7] + bands[8] + bands[9]) / 4f).coerceIn(0f, 1f)
        val treble = ((bands[12] + bands[13] + bands[14] + bands[15]) / 4f).coerceIn(0f, 1f)

        val bassEnergy = sub * 0.45f + bass * 0.55f
        val avgBass = if (histCount > 0) {
            var s = 0f
            for (i in 0 until histCount) s += bassHist[i]
            s / histCount
        } else bassEnergy

        val now = System.currentTimeMillis()
        val bassDelta = max(0f, bassEnergy - prevBass)
        if (histCount >= 5 && now - lastKickAt >= 150L && bassEnergy > 0.22f && bassEnergy > avgBass * 1.22f + 0.035f) {
            val hit = (0.45f + (bassEnergy - avgBass) * 2.4f + bassDelta * 1.6f).coerceIn(0f, 1f)
            lastKickAt = now
            kickPulse = max(kickPulse, hit)
        } else {
            kickPulse *= 0.74f
        }

        val highDelta = max(0f, treble - prevHigh)
        if (highDelta > 0.12f && treble > 0.22f) {
            snarePulse = max(snarePulse, (0.4f + highDelta * 2.2f).coerceIn(0f, 1f))
        } else {
            snarePulse *= 0.72f
        }

        bassHist[histIdx] = bassEnergy
        histIdx = (histIdx + 1) % bassHist.size
        if (histCount < bassHist.size) histCount++
        prevBass = bassEnergy
        prevHigh = treble

        val kick = kickPulse.coerceIn(0f, 1f)
        val snare = snarePulse.coerceIn(0f, 1f)
        latestFrame = VizFrame(
            rms = rms,
            rmsL = rmsL,
            rmsR = rmsR,
            sub = sub,
            bass = (bass + kick * 0.25f).coerceIn(0f, 1f),
            mid = mid,
            treble = (treble + snare * 0.2f).coerceIn(0f, 1f),
            kick = kick,
            snare = snare,
            beat = max(kick, snare * 0.65f),
            bands = bands
        )
    }

    fun resetState() {
        envPeak = 0.25f
        histCount = 0
        histIdx = 0
        kickPulse = 0f
        snarePulse = 0f
        latestFrame = VizFrame()
    }
}

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var reverb: PresetReverb? = null
    val audioTap = ResonanceAudioTap()

    companion object {
        @Volatile
        var instance: PlaybackService? = null
            private set

        @Volatile
        var currentDsp: AudioDspSettings = AudioDspSettings()
            private set

        @Volatile
        var onTrackCompleted: (() -> Unit)? = null

        @Volatile
        var onPlaybackError: ((String) -> Unit)? = null
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(audioTap))
                    .build()
            }
        }

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onTrackCompleted?.invoke()
                } else if (playbackState == Player.STATE_READY) {
                    attachAudioEffects(exo.audioSessionId)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val rootCause = error.cause?.message?.takeIf { it.isNotBlank() }
                val detail = rootCause ?: error.message ?: error.errorCodeName
                onPlaybackError?.invoke(detail)
            }
        })

        player = exo
        mediaSession = MediaSession.Builder(this, exo).build()
        applyDspSettings(currentDsp)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    fun getExoPlayer(): ExoPlayer? = player

    fun playStream(track: Track, stream: ResolvedStream) {
        val exo = player ?: return
        audioTap.resetState()
        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(stream.userAgent)
            .setDefaultRequestProperties(mapOf("Accept-Encoding" to "identity"))
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)

        val item = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(Uri.parse(stream.url))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.uploader)
                    .setArtworkUri(if (track.thumbnail.isNotBlank()) Uri.parse(track.thumbnail) else null)
                    .build()
            )
            .build()

        val source = ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(item)
        exo.setMediaSource(source)
        exo.prepare()
        applyDspSettings(currentDsp)
        exo.playWhenReady = true
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return
        try {
            if (equalizer == null) {
                equalizer = Equalizer(0, sessionId).apply { enabled = true }
            }
            if (reverb == null) {
                reverb = PresetReverb(0, sessionId)
            }
            applyDspSettings(currentDsp)
        } catch (_: Exception) {}
    }

    fun applyDspSettings(settings: AudioDspSettings) {
        currentDsp = settings
        val exo = player ?: return

        // Speed + Pitch (Tape Link links pitch to speed naturally; Pitch Semitones adds independent vocal shift)
        val semitoneFactor = 2.0.pow(settings.pitchSemitones / 12.0).toFloat()
        val basePitch = if (settings.tapeLink) settings.speed else 1.0f
        val effectivePitch = (basePitch * semitoneFactor).coerceIn(0.4f, 2.5f)
        val safeSpeed = settings.speed.coerceIn(0.5f, 2.0f)
        exo.playbackParameters = PlaybackParameters(safeSpeed, effectivePitch)

        // Hardware 5-band Equalizer
        try {
            equalizer?.let { eq ->
                val numBands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minLvl = range[0].toInt()
                val maxLvl = range[1].toInt()
                for (b in 0 until min(numBands, settings.eqBands.size)) {
                    val mb = (settings.eqBands[b] * 100).coerceIn(minLvl, maxLvl).toShort()
                    eq.setBandLevel(b.toShort(), mb)
                }
                eq.enabled = settings.eqBands.any { it != 0 }
            }
        } catch (_: Exception) {}

        // Hardware PresetReverb mapped cleanly from reverbMix (0..100%)
        try {
            reverb?.let { rev ->
                if (settings.reverbMix <= 0) {
                    rev.enabled = false
                } else {
                    rev.preset = when {
                        settings.reverbMix < 25 -> PresetReverb.PRESET_SMALLROOM
                        settings.reverbMix < 50 -> PresetReverb.PRESET_MEDIUMROOM
                        settings.reverbMix < 75 -> PresetReverb.PRESET_LARGEHALL
                        else -> PresetReverb.PRESET_PLATE
                    }
                    rev.enabled = true
                }
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { reverb?.release() } catch (_: Exception) {}
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        instance = null
        super.onDestroy()
    }
}
