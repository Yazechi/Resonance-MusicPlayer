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
import androidx.media3.datasource.DefaultDataSource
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
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zero-permission, Windows-parity real-time 2048-pt Hann-windowed Radix-2 Cooley-Tukey FFT
 * audio analyzer tapped directly inside ExoPlayer's audio pipeline via a timestamped ~3.4s
 * stereo circular PCM ring buffer.
 *
 * - queueInput() performs ZERO FFT work (writes PCM to ring + passes buffer untouched)
 * - analyzeAt(playbackPosMs, dtSec) aligns the 2048-sample analysis window to exact speaker
 *   playback time with zero per-frame allocations and >=12ms spectral-flux gating (120Hz safe)
 */
@OptIn(UnstableApi::class)
class ResonanceAudioTap : BaseAudioProcessor() {

    companion object {
        private const val FFT_SIZE = 2048
        private const val HALF_FFT = FFT_SIZE / 2
        private const val NUM_BANDS = 32
        private const val RING_FRAMES = 163_840 // ~3.41s @ 48kHz stereo
        private const val HIST_LEN = 45

        private val HANN = FloatArray(FFT_SIZE) { i ->
            (0.5 * (1.0 - cos((2.0 * PI * i) / (FFT_SIZE - 1)))).toFloat()
        }

        private val BIT_REV = IntArray(FFT_SIZE).also { tbl ->
            val bits = 11 // log2(2048)
            for (i in 0 until FFT_SIZE) {
                var r = 0
                var x = i
                for (b in 0 until bits) {
                    r = (r shl 1) or (x and 1)
                    x = x ushr 1
                }
                tbl[i] = r
            }
        }

        private val COS_TBL = FloatArray(HALF_FFT) { i ->
            cos((-2.0 * PI * i) / FFT_SIZE).toFloat()
        }

        private val SIN_TBL = FloatArray(HALF_FFT) { i ->
            sin((-2.0 * PI * i) / FFT_SIZE).toFloat()
        }
    }

    @Volatile
    var latestFrame: VizFrame = VizFrame()
        private set

    @Volatile
    private var channels = 2

    @Volatile
    private var sampleRate = 48000

    @Volatile
    private var encoding = C.ENCODING_PCM_16BIT

    // Timestamped ~3.4s stereo circular PCM ring buffer
    private val ringL = FloatArray(RING_FRAMES)
    private val ringR = FloatArray(RING_FRAMES)

    @Volatile
    private var writeTotalFrames = 0L

    @Volatile
    private var anchorPosMs = 0L

    // Dynamic 32-band logarithmic bin edges & pink-noise tilt (rebuilt on sampleRate change)
    private val bandBin0 = IntArray(NUM_BANDS)
    private val bandBin1 = IntArray(NUM_BANDS)
    private val bandTilt = FloatArray(NUM_BANDS)

    // Preallocated zero-GC analysis scratch buffers (used exclusively on UI/Choreographer thread)
    private val monoWin = FloatArray(FFT_SIZE)
    private val fftRe = FloatArray(FFT_SIZE)
    private val fftIm = FloatArray(FFT_SIZE)
    private val magSpec = FloatArray(HALF_FFT)
    private val prevMagSpec = FloatArray(HALF_FFT)
    private val bandsOut = FloatArray(NUM_BANDS)
    private val waveOut = FloatArray(64)

    // 45-frame adaptive spectral-flux onset history
    private val kickFluxHist = FloatArray(HIST_LEN)
    private val snareFluxHist = FloatArray(HIST_LEN)
    private val hatFluxHist = FloatArray(HIST_LEN)
    private var histIdx = 0
    private var histCount = 0
    private var lastKickAt = 0L
    private var lastSnareAt = 0L
    private var lastHatAt = 0L
    private var kickPulse = 0f
    private var snarePulse = 0f
    private var hatPulse = 0f
    private var envPeak = 0.25f

    @Volatile
    private var hasPrevSpec = false
    private var lastFluxPosMs = Long.MIN_VALUE
    private var lastRawKickFlux = 0f
    private var lastRawSnareFlux = 0f
    private var lastRawHatFlux = 0f

    // Live 24-slot kick timestamp IOI BPM estimator (folded into 65..185 BPM) + sonic running averages
    private val kickTimes = LongArray(24)
    private var kickTimeIdx = 0
    private var kickTimeCount = 0
    private val bpmHist = FloatArray(121) // index 0 = 65 BPM .. index 120 = 185 BPM
    @Volatile private var estimatedBpm = 0
    @Volatile private var bpmConfidence = 0f
    @Volatile private var sonicSamples = 0
    private var sonicEnergySum = 0.0
    private var sonicBrightSum = 0.0
    private var sonicBassSum = 0.0

    init {
        rebuildBandBins(sampleRate)
    }

    private fun rebuildBandBins(sr: Int) {
        val binHz = sr.toDouble() / FFT_SIZE.toDouble()
        val minHz = 32.0
        val maxHz = min(15200.0, sr * 0.48)
        for (b in 0 until NUM_BANDS) {
            val f0 = minHz * (maxHz / minHz).pow(b.toDouble() / NUM_BANDS)
            val f1 = minHz * (maxHz / minHz).pow((b + 1).toDouble() / NUM_BANDS)
            val b0 = max(1, floor(f0 / binHz).toInt())
            val b1 = max(b0, min(HALF_FFT - 1, ceil(f1 / binHz).toInt()))
            bandBin0[b] = b0
            bandBin1[b] = b1
            bandTilt[b] = 1f + (b.toFloat() / (NUM_BANDS - 1)) * 1.65f
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        encoding = enc
        channels = max(1, inputAudioFormat.channelCount)
        val newSr = max(8000, inputAudioFormat.sampleRate)
        if (newSr != sampleRate) {
            sampleRate = newSr
            rebuildBandBins(newSr)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val dup = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val ch = channels
        val enc = encoding
        var total = writeTotalFrames

        if (enc == C.ENCODING_PCM_16BIT) {
            val frameBytes = ch * 2
            val inv16 = 1f / 32768f
            while (dup.remaining() >= frameBytes) {
                val l = dup.short * inv16
                val r = if (ch >= 2) dup.short * inv16 else l
                if (ch > 2) {
                    dup.position(dup.position() + (ch - 2) * 2)
                }
                val idx = (total % RING_FRAMES).toInt()
                ringL[idx] = l
                ringR[idx] = r
                total++
            }
        } else if (enc == C.ENCODING_PCM_FLOAT) {
            val frameBytes = ch * 4
            while (dup.remaining() >= frameBytes) {
                val l = dup.float.coerceIn(-1f, 1f)
                val r = if (ch >= 2) dup.float.coerceIn(-1f, 1f) else l
                if (ch > 2) {
                    dup.position(dup.position() + (ch - 2) * 4)
                }
                val idx = (total % RING_FRAMES).toInt()
                ringL[idx] = l
                ringR[idx] = r
                total++
            }
        }

        // Publish updated write cursor AFTER samples are written into ringL/ringR
        writeTotalFrames = total

        // Pass PCM audio through bit-identically untouched!
        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        writeTotalFrames = 0L
        hasPrevSpec = false
        lastFluxPosMs = Long.MIN_VALUE
    }

    override fun onReset() {
        writeTotalFrames = 0L
        anchorPosMs = 0L
        resetState()
    }

    fun setAnchorPosition(posMs: Long) {
        anchorPosMs = max(0L, posMs)
        hasPrevSpec = false
        lastFluxPosMs = Long.MIN_VALUE
    }

    fun resetState() {
        kickFluxHist.fill(0f)
        snareFluxHist.fill(0f)
        hatFluxHist.fill(0f)
        prevMagSpec.fill(0f)
        bandsOut.fill(0f)
        waveOut.fill(0f)
        histIdx = 0
        histCount = 0
        lastKickAt = 0L
        lastSnareAt = 0L
        lastHatAt = 0L
        kickPulse = 0f
        snarePulse = 0f
        hatPulse = 0f
        envPeak = 0.25f
        hasPrevSpec = false
        lastFluxPosMs = Long.MIN_VALUE
        lastRawKickFlux = 0f
        lastRawSnareFlux = 0f
        lastRawHatFlux = 0f
        kickTimes.fill(0L)
        kickTimeIdx = 0
        kickTimeCount = 0
        bpmHist.fill(0f)
        estimatedBpm = 0
        bpmConfidence = 0f
        sonicSamples = 0
        sonicEnergySum = 0.0
        sonicBrightSum = 0.0
        sonicBassSum = 0.0
        writeTotalFrames = 0L
        latestFrame = VizFrame()
    }

    fun getRunningSonicFeatures(): TrackSonicFeatures {
        val n = max(1, sonicSamples)
        return TrackSonicFeatures(
            bpm = estimatedBpm,
            energy = (sonicEnergySum / n).toFloat().coerceIn(0f, 1f),
            brightness = (sonicBrightSum / n).toFloat().coerceIn(0f, 1f),
            bass = (sonicBassSum / n).toFloat().coerceIn(0f, 1f),
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun recordKickAndEstimateBpm(nowMs: Long) {
        kickTimes[kickTimeIdx] = nowMs
        kickTimeIdx = (kickTimeIdx + 1) % kickTimes.size
        if (kickTimeCount < kickTimes.size) kickTimeCount++
        if (kickTimeCount < 6) return

        bpmHist.fill(0f)
        var pairs = 0
        for (i in 0 until kickTimeCount) {
            val tA = kickTimes[i]
            if (tA <= 0L) continue
            for (j in i + 1 until kickTimeCount) {
                val tB = kickTimes[j]
                if (tB <= 0L) continue
                val dt = abs(tA - tB)
                if (dt < 220L || dt > 2200L) continue
                var bpm = 60_000.0 / dt.toDouble()
                while (bpm < 65.0) bpm *= 2.0
                while (bpm > 185.0) bpm *= 0.5
                val bin = (bpm - 65.0).toInt().coerceIn(0, 120)
                bpmHist[bin] += 1.0f
                if (bin > 0) bpmHist[bin - 1] += 0.5f
                if (bin < 120) bpmHist[bin + 1] += 0.5f
                pairs++
            }
        }
        if (pairs < 4) return

        var bestBin = 0
        var bestVal = 0f
        var totalVal = 0f
        for (b in bpmHist.indices) {
            val v = bpmHist[b]
            totalVal += v
            if (v > bestVal) {
                bestVal = v
                bestBin = b
            }
        }
        val candBpm = 65 + bestBin
        val conf = if (totalVal > 0f) (bestVal / (totalVal * 0.25f)).coerceIn(0f, 1f) else 0f
        if (conf >= 0.28f) {
            estimatedBpm = if (estimatedBpm == 0) candBpm else ((estimatedBpm * 3 + candBpm) / 4)
            bpmConfidence = conf
        }
    }

    /**
     * Computes one real-FFT telemetry frame aligned to `playbackPosMs` with zero per-frame allocations.
     */
    fun analyzeAt(playbackPosMs: Long, dtSec: Float = 1f / 60f): VizFrame {
        val written = writeTotalFrames
        val sr = sampleRate
        if (written < FFT_SIZE.toLong() || sr <= 0) {
            return emitSilent(dtSec)
        }

        val dt = dtSec.coerceIn(0.002f, 0.1f)
        val decaySteps = (dt * 60f).coerceIn(0.25f, 3.0f)

        // Align 2048-sample analysis window centered at (playbackPosMs - anchorPosMs)
        val relMs = playbackPosMs - anchorPosMs
        val targetCenter = (relMs * sr) / 1000L
        val oldestValidStart = max(0L, written - RING_FRAMES + 512L)
        val latestValidStart = written - FFT_SIZE

        var startFrame = targetCenter - (FFT_SIZE / 2)
        if (startFrame > latestValidStart) {
            startFrame = latestValidStart
        } else if (startFrame < oldestValidStart) {
            // Playback drifted outside ring window (e.g., DSP speed change) -> snap near live frontier
            val fallbackLag = (sr * 64L) / 1000L
            startFrame = max(oldestValidStart, min(latestValidStart, written - FFT_SIZE - fallbackLag))
        }

        var sumSqL = 0.0
        var sumSqR = 0.0
        var peakL = 0f
        var peakR = 0f

        for (i in 0 until FFT_SIZE) {
            val idx = ((startFrame + i) % RING_FRAMES).toInt()
            val l = ringL[idx]
            val r = ringR[idx]
            monoWin[i] = (l + r) * 0.5f
            sumSqL += (l * l).toDouble()
            sumSqR += (r * r).toDouble()
            val al = abs(l)
            val ar = abs(r)
            if (al > peakL) peakL = al
            if (ar > peakR) peakR = ar
        }

        val rawRmsL = sqrt(sumSqL / FFT_SIZE).toFloat()
        val rawRmsR = sqrt(sumSqR / FFT_SIZE).toFloat()
        val rawRms = sqrt(0.5f * (rawRmsL * rawRmsL + rawRmsR * rawRmsR))
        val rawPeak = max(peakL, peakR)

        if (rawRms < 0.0012f && rawPeak < 0.004f) {
            return emitSilent(dt)
        }

        // In-place 2048-point Hann-windowed Radix-2 Cooley-Tukey FFT
        computeRadix2Fft()

        val binHz = sr.toFloat() / FFT_SIZE.toFloat()

        // Adaptive auto-gain (matches Windows src/fft.js)
        envPeak = max(0.14f, max(envPeak * 0.996f.pow(decaySteps), rawRms * 1.45f))
        val gain = min(2.6f, 0.42f / envPeak)

        fun bandEnergy(hz0: Float, hz1: Float, boost: Float): Float {
            val b0 = max(1, floor(hz0 / binHz).toInt())
            val b1 = min(HALF_FFT - 1, ceil(hz1 / binHz).toInt())
            var sumSq = 0f
            var peakBin = 0f
            val count = max(1, b1 - b0 + 1)
            for (k in b0..b1) {
                val m = magSpec[k]
                sumSq += m * m
                if (m > peakBin) peakBin = m
            }
            val e = sqrt(sumSq / count) * 0.65f + peakBin * 0.35f
            return (e * gain * boost).coerceAtLeast(0f).pow(0.62f).coerceIn(0f, 1f)
        }

        val maxNyq = min(15200f, sr * 0.48f)
        val sub = bandEnergy(22f, 65f, 2.2f)
        val kickZone = bandEnergy(65f, 140f, 2.4f)
        val bassZone = bandEnergy(140f, 280f, 2.5f)
        val lowMid = bandEnergy(280f, 620f, 2.8f)
        val vocal = bandEnergy(620f, 2800f, 3.4f)
        val highMid = bandEnergy(2800f, 6000f, 4.4f)
        val hihatZone = bandEnergy(6000f, maxNyq, 6.2f)

        // Half-wave rectified spectral flux gated to >=12ms timestamp steps (120Hz display safe!)
        val fluxDue = !hasPrevSpec || lastFluxPosMs == Long.MIN_VALUE || abs(playbackPosMs - lastFluxPosMs) >= 12L
        if (fluxDue) {
            fun fluxRange(hz0: Float, hz1: Float): Float {
                if (!hasPrevSpec) return 0f
                val b0 = max(1, floor(hz0 / binHz).toInt())
                val b1 = min(HALF_FFT - 1, ceil(hz1 / binHz).toInt())
                var f = 0f
                for (k in b0..b1) {
                    val diff = magSpec[k] - prevMagSpec[k]
                    if (diff > 0f) f += diff
                }
                return f / max(1, b1 - b0 + 1)
            }

            val rawKickFlux = fluxRange(35f, 145f)
            val rawSnareFlux = fluxRange(1600f, 5800f)
            val rawHatFlux = fluxRange(6200f, min(15000f, maxNyq))
            lastRawKickFlux = rawKickFlux
            lastRawSnareFlux = rawSnareFlux
            lastRawHatFlux = rawHatFlux

            System.arraycopy(magSpec, 0, prevMagSpec, 0, HALF_FFT)
            hasPrevSpec = true
            lastFluxPosMs = playbackPosMs

            fun detectOnset(hist: FloatArray, value: Float, mult: Float, floorVal: Float): Float {
                val n = histCount
                if (n < 8) return 0f
                var sum = 0f
                for (i in 0 until n) sum += hist[i]
                val mean = sum / n
                var varSum = 0f
                for (i in 0 until n) {
                    val d = hist[i] - mean
                    varSum += d * d
                }
                val std = sqrt(varSum / n)
                val thresh = mean + std * mult + floorVal
                return if (value > thresh) {
                    (0.42f + ((value - thresh) / (mean + std + 0.005f)) * 0.65f).coerceIn(0f, 1f)
                } else 0f
            }

            val now = System.currentTimeMillis()
            val kickHit = if (now - lastKickAt >= 145L && kickZone > 0.22f) {
                detectOnset(kickFluxHist, rawKickFlux, 1.35f, 0.0025f)
            } else 0f
            if (kickHit > 0f) {
                lastKickAt = now
                kickPulse = max(kickPulse, kickHit)
                recordKickAndEstimateBpm(now)
            } else {
                kickPulse *= 0.84f.pow(decaySteps)
            }

            val snareHit = if (now - lastSnareAt >= 115L && highMid > 0.16f) {
                detectOnset(snareFluxHist, rawSnareFlux, 1.45f, 0.0009f)
            } else 0f
            if (snareHit > 0f) {
                lastSnareAt = now
                snarePulse = max(snarePulse, snareHit)
            } else {
                snarePulse *= 0.82f.pow(decaySteps)
            }

            val hatHit = if (now - lastHatAt >= 75L && hihatZone > 0.12f) {
                detectOnset(hatFluxHist, rawHatFlux, 1.40f, 0.00045f)
            } else 0f
            if (hatHit > 0f) {
                lastHatAt = now
                hatPulse = max(hatPulse, hatHit)
            } else {
                hatPulse *= 0.80f.pow(decaySteps)
            }

            kickFluxHist[histIdx] = rawKickFlux
            snareFluxHist[histIdx] = rawSnareFlux
            hatFluxHist[histIdx] = rawHatFlux
            histIdx = (histIdx + 1) % HIST_LEN
            if (histCount < HIST_LEN) histCount++
        } else {
            kickPulse *= 0.84f.pow(decaySteps)
            snarePulse *= 0.82f.pow(decaySteps)
            hatPulse *= 0.80f.pow(decaySteps)
        }

        // Spectral centroid
        var centNum = 0f
        var centDen = 0f
        for (k in 1 until HALF_FFT) {
            val m = magSpec[k]
            centNum += k * binHz * m
            centDen += m
        }
        val centroid = if (centDen > 1e-6f) centNum / centDen else 0f

        // True 32-band logarithmic FFT spectrum
        for (b in 0 until NUM_BANDS) {
            val b0 = bandBin0[b]
            val b1 = bandBin1[b]
            var sumSq = 0f
            var maxB = 0f
            val count = max(1, b1 - b0 + 1)
            for (k in b0..b1) {
                val m = magSpec[k]
                sumSq += m * m
                if (m > maxB) maxB = m
            }
            val raw = (sqrt(sumSq / count) * 0.58f + maxB * 0.42f) * gain * 2.55f * bandTilt[b]
            bandsOut[b] = raw.coerceAtLeast(0f).pow(0.60f).coerceIn(0f, 1f)
        }

        // Zero-crossing stabilized 64-sample real PCM oscilloscope waveform (~12ms CRT window)
        val waveStride = max(4, ((sr * 12) / 1000) / 64)
        val maxTrig = max(256, FFT_SIZE - 64 * waveStride - 16)
        var trig = 256
        for (i in 256 until maxTrig) {
            if (monoWin[i - 1] <= 0f && monoWin[i] > 0f) {
                trig = i
                break
            }
        }
        val waveScale = min(2.4f, 0.85f / max(0.18f, rawPeak))
        for (i in 0 until 64) {
            val idx = min(FFT_SIZE - 1, trig + i * waveStride)
            waveOut[i] = (monoWin[idx] * waveScale).coerceIn(-1f, 1f)
        }

        val rms = (rawRms * gain * 1.4f).coerceAtLeast(0f).pow(0.72f).coerceIn(0f, 1f)
        val peak = (rawPeak * min(1.8f, gain)).coerceAtLeast(0f).pow(0.75f).coerceIn(0f, 1f)
        val rmsL = (rawRmsL * gain * 1.4f).coerceAtLeast(0f).pow(0.72f).coerceIn(0f, 1f)
        val rmsR = (rawRmsR * gain * 1.4f).coerceAtLeast(0f).pow(0.72f).coerceIn(0f, 1f)
        val peakLOut = (peakL * min(1.8f, gain)).coerceAtLeast(0f).pow(0.75f).coerceIn(0f, 1f)
        val peakROut = (peakR * min(1.8f, gain)).coerceAtLeast(0f).pow(0.75f).coerceIn(0f, 1f)
        val kick = kickPulse.coerceIn(0f, 1f)
        val snare = snarePulse.coerceIn(0f, 1f)
        val beat = max(kick, snare * 0.65f).coerceIn(0f, 1f)
        val low = (max(sub * 0.5f + kickZone * 0.5f, bassZone * 0.85f) + kick * 0.22f).coerceIn(0f, 1f)
        val bassOut = (max(kickZone, bassZone) + kick * 0.22f).coerceIn(0f, 1f)
        val hihatOut = (hihatZone + hatPulse * 0.30f).coerceIn(0f, 1f)
        val flux = ((lastRawKickFlux + lastRawSnareFlux * 2f + lastRawHatFlux * 3f) * 18f).coerceIn(0f, 1f)

        // Accumulate lightweight running sonic features for Flow Sequencer
        val normBright = (centroid / 4500f).coerceIn(0f, 1f)
        sonicEnergySum += rms.toDouble()
        sonicBrightSum += normBright.toDouble()
        sonicBassSum += bassOut.toDouble()
        sonicSamples++

        val frame = VizFrame(
            rms = rms,
            peak = peak,
            rmsL = rmsL,
            rmsR = rmsR,
            peakL = peakLOut,
            peakR = peakROut,
            flux = flux,
            low = low,
            sub = sub,
            bass = bassOut,
            lowMid = lowMid,
            mid = vocal,
            vocal = vocal,
            highMid = highMid,
            treble = hihatZone,
            hihat = hihatOut,
            kick = kick,
            snare = snare,
            beat = beat,
            centroid = centroid,
            bands = bandsOut,
            wave = waveOut,
            bpm = estimatedBpm,
            bpmConfidence = bpmConfidence
        )
        latestFrame = frame
        return frame
    }

    private fun emitSilent(dtSec: Float): VizFrame {
        val decaySteps = (dtSec.coerceIn(0.002f, 0.1f) * 60f).coerceIn(0.25f, 3.0f)
        kickPulse *= 0.78f.pow(decaySteps)
        snarePulse *= 0.78f.pow(decaySteps)
        hatPulse *= 0.78f.pow(decaySteps)
        bandsOut.fill(0f)
        waveOut.fill(0f)
        val frame = VizFrame(
            kick = kickPulse.coerceIn(0f, 1f),
            snare = snarePulse.coerceIn(0f, 1f),
            beat = max(kickPulse, snarePulse * 0.65f).coerceIn(0f, 1f),
            bands = bandsOut,
            wave = waveOut
        )
        latestFrame = frame
        return frame
    }

    private fun computeRadix2Fft() {
        for (i in 0 until FFT_SIZE) {
            val br = BIT_REV[i]
            fftRe[br] = monoWin[i] * HANN[i]
            fftIm[br] = 0f
        }

        var size = 2
        while (size <= FFT_SIZE) {
            val half = size ushr 1
            val step = FFT_SIZE / size
            var i = 0
            while (i < FFT_SIZE) {
                var twIdx = 0
                for (j in i until i + half) {
                    val k = j + half
                    val wr = COS_TBL[twIdx]
                    val wi = SIN_TBL[twIdx]
                    twIdx += step

                    val rk = fftRe[k]
                    val ik = fftIm[k]
                    val tr = wr * rk - wi * ik
                    val ti = wr * ik + wi * rk

                    val rj = fftRe[j]
                    val ij = fftIm[j]
                    fftRe[k] = rj - tr
                    fftIm[k] = ij - ti
                    fftRe[j] = rj + tr
                    fftIm[j] = ij + ti
                }
                i += size
            }
            size = size shl 1
        }

        val invScale = 2f / (FFT_SIZE * 0.5f) // compensate Hann coherent gain
        for (i in 0 until HALF_FFT) {
            val re = fftRe[i]
            val im = fftIm[i]
            magSpec[i] = sqrt(re * re + im * im) * invScale
        }
    }
}

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var reverb: PresetReverb? = null
    val dspProcessor = ResonanceDspProcessor()
    val audioTap = ResonanceAudioTap()
    val atmosphereEngine = AtmosphereEngine()
    private var lastSubtitleKey: String = ""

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
                    .setAudioProcessors(arrayOf(dspProcessor, audioTap))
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

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                    reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
                    reason == Player.DISCONTINUITY_REASON_SKIP
                ) {
                    audioTap.setAnchorPosition(newPosition.positionMs)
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

    fun seekTo(posMs: Long) {
        val clamped = max(0L, posMs)
        audioTap.setAnchorPosition(clamped)
        player?.seekTo(clamped)
    }

    fun setCrossfadeVolume(vol: Float) {
        player?.volume = vol.coerceIn(0f, 1f)
    }

    fun updateMediaSubtitle(track: Track, bpm: Int) {
        val exo = player ?: return
        val vibeLabel = when (currentDsp.vibe) {
            "slowed" -> "Slowed+Rev"
            "nightcore" -> "Nightcore"
            else -> if (currentDsp.autoEqProfile != "off") ResonanceDspProcessor.findProfile(currentDsp.autoEqProfile).name else ""
        }
        val subtitle = buildList {
            if (vibeLabel.isNotBlank()) add(vibeLabel)
            if (bpm > 0) add("$bpm BPM")
        }.joinToString(" · ")
        val key = "${track.id}::$subtitle"
        if (key == lastSubtitleKey) return
        lastSubtitleKey = key
        try {
            val cur = exo.currentMediaItem ?: return
            if (cur.mediaId != track.id) return
            val updatedMeta = cur.mediaMetadata.buildUpon()
                .setSubtitle(subtitle.ifBlank { null })
                .build()
            exo.replaceMediaItem(exo.currentMediaItemIndex, cur.buildUpon().setMediaMetadata(updatedMeta).build())
        } catch (_: Exception) {
        }
    }

    fun playStream(track: Track, stream: ResolvedStream) {
        val exo = player ?: return
        audioTap.resetState()
        audioTap.setAnchorPosition(0L)
        lastSubtitleKey = ""
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(stream.userAgent)
            .setDefaultRequestProperties(mapOf("Accept-Encoding" to "identity"))
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        val vibeTag = when (currentDsp.vibe) {
            "slowed" -> "Slowed+Rev"
            "nightcore" -> "Nightcore"
            else -> if (track.source == "local") "Local Audio" else null
        }

        val item = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(Uri.parse(stream.url))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.uploader)
                    .setSubtitle(vibeTag)
                    .setArtworkUri(if (track.thumbnail.isNotBlank()) Uri.parse(track.thumbnail) else null)
                    .build()
            )
            .build()

        val source = ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(item)
        exo.setMediaSource(source)
        exo.prepare()
        applyDspSettings(currentDsp)
        exo.volume = 1f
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
        dspProcessor.updateSettings(settings)
        val exo = player ?: return

        val semitoneFactor = 2.0.pow(settings.pitchSemitones / 12.0).toFloat()
        val basePitch = if (settings.tapeLink) settings.speed else 1.0f
        val effectivePitch = (basePitch * semitoneFactor).coerceIn(0.4f, 2.5f)
        val safeSpeed = settings.speed.coerceIn(0.5f, 2.0f)
        exo.playbackParameters = PlaybackParameters(safeSpeed, effectivePitch)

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
        try { atmosphereEngine.release() } catch (_: Exception) {}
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
