package com.resonance.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Procedural real-time Ambient Atmosphere Deck synthesized directly to a 24kHz stereo PCM_16BIT
 * AudioTrack on a lightweight daemon thread owned by PlaybackService.
 *
 * Synthesizes 5 independent layers with zero audio asset files:
 * - Rain (decorrelated filtered noise + soft raindrop impulses)
 * - Vinyl Crackle (warm surface hiss + micro dust ticks + soft pops)
 * - Brown Noise (leaky stereo random walk)
 * - Fireplace (warm sub-rumble flame LFO + crisp ember crackles)
 * - Café (warm dual-formant room murmur + faint distant clinks)
 *
 * Automatically suspends its thread (0% CPU/battery) whenever disabled or all volumes are 0!
 */
class AtmosphereEngine {
    companion object {
        private const val SAMPLE_RATE = 24000
        private const val CHUNK_FRAMES = 1024
    }

    @Volatile
    var state: AtmosphereState = AtmosphereState()
        private set

    @Volatile
    private var released = false

    private val wakeLockObj = Object()
    private var workerThread: Thread? = null

    fun updateState(newState: AtmosphereState) {
        state = newState
        if (newState.hasAnyActiveLayer() && !released) {
            ensureThreadStarted()
        }
        synchronized(wakeLockObj) {
            wakeLockObj.notifyAll()
        }
    }

    private fun ensureThreadStarted() {
        synchronized(wakeLockObj) {
            if (released || workerThread != null) return
            workerThread = Thread({ runLoop() }, "Resonance-Atmosphere").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
                start()
            }
        }
    }

    fun release() {
        released = true
        synchronized(wakeLockObj) {
            wakeLockObj.notifyAll()
        }
        try {
            workerThread?.join(400L)
        } catch (_: Exception) {
        }
        workerThread = null
    }

    private fun runLoop() {
        var track: AudioTrack? = null
        val pcm = ShortArray(CHUNK_FRAMES * 2)

        // Fast deterministic xorshift32 PRNG (zero allocation)
        var rng = 0x5EED1234
        fun nextFloat(): Float {
            rng = rng xor (rng shl 13)
            rng = rng xor (rng ushr 17)
            rng = rng xor (rng shl 5)
            return ((rng ushr 8).toFloat() / 8388608f) - 1f // -1..+1
        }
        fun nextUnit(): Float = (nextFloat() + 1f) * 0.5f

        // Layer DSP states
        var rainLpL = 0f; var rainLpR = 0f; var rainHpL = 0f; var rainHpR = 0f
        var dropEnvL = 0f; var dropEnvR = 0f

        var vinylHiss = 0f
        var vinylPopEnv = 0f
        var vinylPopSign = 1f

        var brownL = 0f; var brownR = 0f

        var fireRumble = 0f
        var firePhase = 0.0
        var emberEnvL = 0f; var emberEnvR = 0f

        var cafeLp1L = 0f; var cafeLp2L = 0f
        var cafeLp1R = 0f; var cafeLp2R = 0f
        var cafeLfo = 0.0
        var clinkEnv = 0f
        var clinkPhase = 0.0

        var isTrackPlaying = false

        try {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CHUNK_FRAMES * 4 * 2)

            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(max(minBuf, CHUNK_FRAMES * 4 * 3))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            while (!released) {
                val st = state
                if (!st.hasAnyActiveLayer()) {
                    if (isTrackPlaying) {
                        try {
                            track.pause()
                            track.flush()
                        } catch (_: Exception) {
                        }
                        isTrackPlaying = false
                    }
                    synchronized(wakeLockObj) {
                        if (!released && !state.hasAnyActiveLayer()) {
                            try {
                                wakeLockObj.wait()
                            } catch (_: InterruptedException) {
                            }
                        }
                    }
                    continue
                }

                if (!isTrackPlaying) {
                    try {
                        track.play()
                        isTrackPlaying = true
                    } catch (_: Exception) {
                        Thread.sleep(100L)
                        continue
                    }
                }

                val vRain = st.rain.coerceIn(0f, 1f)
                val vVinyl = st.vinyl.coerceIn(0f, 1f)
                val vBrown = st.brown.coerceIn(0f, 1f)
                val vFire = st.fireplace.coerceIn(0f, 1f)
                val vCafe = st.cafe.coerceIn(0f, 1f)

                var outIdx = 0
                for (i in 0 until CHUNK_FRAMES) {
                    var sumL = 0f
                    var sumR = 0f

                    // 1. Rain
                    if (vRain > 0.005f) {
                        val nL = nextFloat()
                        val nR = nextFloat()
                        rainLpL += 0.24f * (nL - rainLpL)
                        rainLpR += 0.24f * (nR - rainLpR)
                        rainHpL += 0.03f * (rainLpL - rainHpL)
                        rainHpR += 0.03f * (rainLpR - rainHpR)
                        val bodyL = rainLpL - rainHpL
                        val bodyR = rainLpR - rainHpR
                        if (nextUnit() < 0.0018f) dropEnvL = 0.28f + nextUnit() * 0.25f
                        if (nextUnit() < 0.0018f) dropEnvR = 0.28f + nextUnit() * 0.25f
                        dropEnvL *= 0.965f
                        dropEnvR *= 0.965f
                        sumL += (bodyL * 0.55f + nL * dropEnvL * 0.45f) * vRain * 0.52f
                        sumR += (bodyR * 0.55f + nR * dropEnvR * 0.45f) * vRain * 0.52f
                    }

                    // 2. Vinyl Crackle
                    if (vVinyl > 0.005f) {
                        val w = nextFloat()
                        vinylHiss += 0.14f * (w - vinylHiss)
                        var crackleL = 0f
                        var crackleR = 0f
                        val r = nextUnit()
                        if (r < 0.00055f) {
                            vinylPopEnv = 0.55f + nextUnit() * 0.45f
                            vinylPopSign = if (nextFloat() >= 0f) 1f else -1f
                        } else if (r < 0.0024f) {
                            val tick = (nextFloat() * 0.35f)
                            crackleL += tick
                            crackleR += tick * 0.85f
                        }
                        vinylPopEnv *= 0.88f
                        val pop = vinylPopEnv * vinylPopSign * 0.60f
                        val floor = (w - vinylHiss) * 0.085f
                        sumL += (floor + crackleL + pop) * vVinyl * 0.60f
                        sumR += (floor + crackleR + pop * 0.92f) * vVinyl * 0.60f
                    }

                    // 3. Brown Noise
                    if (vBrown > 0.005f) {
                        brownL = (brownL + nextFloat() * 0.045f) * 0.992f
                        brownR = (brownR + nextFloat() * 0.045f) * 0.992f
                        brownL = brownL.coerceIn(-1f, 1f)
                        brownR = brownR.coerceIn(-1f, 1f)
                        sumL += brownL * vBrown * 0.62f
                        sumR += brownR * vBrown * 0.62f
                    }

                    // 4. Fireplace
                    if (vFire > 0.005f) {
                        firePhase += (2.0 * PI * 0.28) / SAMPLE_RATE
                        if (firePhase > 2.0 * PI) firePhase -= 2.0 * PI
                        val flameMod = 0.72f + 0.28f * sin(firePhase).toFloat()
                        fireRumble += 0.022f * (nextFloat() - fireRumble)
                        if (nextUnit() < 0.00085f) emberEnvL = 0.50f + nextUnit() * 0.50f
                        if (nextUnit() < 0.00085f) emberEnvR = 0.50f + nextUnit() * 0.50f
                        emberEnvL *= 0.91f
                        emberEnvR *= 0.91f
                        val sparkL = nextFloat() * emberEnvL * 0.42f
                        val sparkR = nextFloat() * emberEnvR * 0.42f
                        val base = fireRumble * 2.2f * flameMod
                        sumL += (base + sparkL) * vFire * 0.58f
                        sumR += (base * 0.96f + sparkR) * vFire * 0.58f
                    }

                    // 5. Café Murmur
                    if (vCafe > 0.005f) {
                        cafeLfo += (2.0 * PI * 0.19) / SAMPLE_RATE
                        if (cafeLfo > 2.0 * PI) cafeLfo -= 2.0 * PI
                        val swell = 0.75f + 0.25f * sin(cafeLfo).toFloat()
                        val cL = nextFloat()
                        val cR = nextFloat()
                        cafeLp1L += 0.11f * (cL - cafeLp1L)
                        cafeLp2L += 0.03f * (cafeLp1L - cafeLp2L)
                        cafeLp1R += 0.11f * (cR - cafeLp1R)
                        cafeLp2R += 0.03f * (cafeLp1R - cafeLp2R)
                        val murmurL = (cafeLp1L - cafeLp2L) * 1.4f * swell
                        val murmurR = (cafeLp1R - cafeLp2R) * 1.4f * swell
                        if (nextUnit() < 0.000045f) {
                            clinkEnv = 0.22f
                            clinkPhase = 0.0
                        }
                        var clink = 0f
                        if (clinkEnv > 0.001f) {
                            clinkPhase += (2.0 * PI * 2850.0) / SAMPLE_RATE
                            clink = sin(clinkPhase).toFloat() * clinkEnv
                            clinkEnv *= 0.9965f
                        }
                        sumL += (murmurL + clink * 0.7f) * vCafe * 0.56f
                        sumR += (murmurR + clink * 0.95f) * vCafe * 0.56f
                    }

                    val outL = (tanh(sumL.toDouble()).toFloat() * 28000f).toInt().coerceIn(-32768, 32767).toShort()
                    val outR = (tanh(sumR.toDouble()).toFloat() * 28000f).toInt().coerceIn(-32768, 32767).toShort()
                    pcm[outIdx++] = outL
                    pcm[outIdx++] = outR
                }

                try {
                    track.write(pcm, 0, pcm.size)
                } catch (_: Exception) {
                    Thread.sleep(50L)
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                track?.pause()
                track?.flush()
                track?.release()
            } catch (_: Exception) {
            }
        }
    }
}
