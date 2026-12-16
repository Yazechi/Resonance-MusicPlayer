package com.resonance.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Real-time ExoPlayer BaseAudioProcessor chained BEFORE ResonanceAudioTap in PlaybackService.
 *
 * Implements zero-dependency studio DSP on PCM_16BIT and PCM_FLOAT stereo/mono streams:
 * - Curated AutoEQ Headphone Profiles (~25 models) via cascaded 2nd-order peaking biquads + preamp
 * - BS2B Crossfeed (1st-order IIR lowpass L<->R acoustic feed for natural headphone imaging)
 * - Karaoke Vocal Reduction (Mid/Side matrix preserving sub-bass punch below ~180Hz)
 * - Lo-Fi Cassette (1-pole HP ~200Hz + 1-pole LP ~4.6kHz + warm soft tanh tape saturation)
 * - 8D Orbit (0.14 Hz smooth equal-power sine azimuth panner)
 * - Soft Limiter + full filter state clearing in onFlush() / onReset() (zero seek pops!)
 */
@OptIn(UnstableApi::class)
class ResonanceDspProcessor : BaseAudioProcessor() {

    data class EqBandSpec(val freqHz: Float, val gainDb: Float, val q: Float)

    data class AutoEqProfile(
        val id: String,
        val name: String,
        val category: String,
        val preampDb: Float,
        val bands: List<EqBandSpec>
    )

    companion object {
        val AUTO_EQ_PROFILES: List<AutoEqProfile> = listOf(
            AutoEqProfile("off", "Off (Flat Reference)", "Neutral", 0f, emptyList()),
            AutoEqProfile(
                "sony-wh1000xm4", "Sony WH-1000XM4", "ANC Over-Ear", -4.2f,
                listOf(
                    EqBandSpec(60f, -4.5f, 0.9f),
                    EqBandSpec(160f, -3.6f, 0.8f),
                    EqBandSpec(520f, 1.8f, 1.2f),
                    EqBandSpec(2100f, 3.8f, 1.4f),
                    EqBandSpec(5800f, 2.5f, 1.8f),
                    EqBandSpec(11000f, 2.2f, 1.4f)
                )
            ),
            AutoEqProfile(
                "sony-wh1000xm5", "Sony WH-1000XM5", "ANC Over-Ear", -3.8f,
                listOf(
                    EqBandSpec(85f, -3.4f, 0.85f),
                    EqBandSpec(220f, -2.5f, 1.0f),
                    EqBandSpec(1100f, 1.6f, 1.2f),
                    EqBandSpec(2700f, 3.6f, 1.5f),
                    EqBandSpec(6400f, 2.0f, 2.0f),
                    EqBandSpec(12000f, 1.8f, 1.4f)
                )
            ),
            AutoEqProfile(
                "airpods-pro-2", "Apple AirPods Pro 2", "TWS", -2.2f,
                listOf(
                    EqBandSpec(55f, 1.4f, 0.9f),
                    EqBandSpec(240f, -1.6f, 1.1f),
                    EqBandSpec(1600f, 1.2f, 1.3f),
                    EqBandSpec(3400f, 1.8f, 1.6f),
                    EqBandSpec(7500f, -1.4f, 2.1f),
                    EqBandSpec(12500f, 2.0f, 1.4f)
                )
            ),
            AutoEqProfile(
                "apple-airpods-max", "Apple AirPods Max", "ANC Over-Ear", -3.5f,
                listOf(
                    EqBandSpec(65f, -1.2f, 0.9f),
                    EqBandSpec(260f, -1.4f, 1.0f),
                    EqBandSpec(2800f, 3.5f, 1.6f),
                    EqBandSpec(5200f, 2.2f, 2.0f),
                    EqBandSpec(9500f, -1.6f, 2.2f)
                )
            ),
            AutoEqProfile(
                "apple-earpods", "Apple EarPods", "Earbud", -5.8f,
                listOf(
                    EqBandSpec(45f, 5.8f, 0.7f),
                    EqBandSpec(180f, -2.4f, 0.9f),
                    EqBandSpec(1400f, -2.2f, 1.4f),
                    EqBandSpec(3600f, 3.4f, 1.5f),
                    EqBandSpec(8200f, 4.2f, 1.7f)
                )
            ),
            AutoEqProfile(
                "sennheiser-hd600", "Sennheiser HD 600", "Open Studio", -5.2f,
                listOf(
                    EqBandSpec(38f, 5.2f, 0.7f),
                    EqBandSpec(120f, 1.6f, 0.9f),
                    EqBandSpec(320f, -1.2f, 1.1f),
                    EqBandSpec(3400f, -2.1f, 2.0f),
                    EqBandSpec(7500f, 1.4f, 1.8f),
                    EqBandSpec(12000f, 2.0f, 1.3f)
                )
            ),
            AutoEqProfile(
                "sennheiser-hd650", "Sennheiser HD 650 / 6XX", "Open Studio", -5.0f,
                listOf(
                    EqBandSpec(40f, 5.0f, 0.7f),
                    EqBandSpec(160f, -1.5f, 0.9f),
                    EqBandSpec(1800f, 1.2f, 1.2f),
                    EqBandSpec(4200f, 2.4f, 1.6f),
                    EqBandSpec(8800f, 2.0f, 1.8f)
                )
            ),
            AutoEqProfile(
                "sennheiser-hd560s", "Sennheiser HD 560S", "Open Studio", -4.0f,
                listOf(
                    EqBandSpec(35f, 4.0f, 0.7f),
                    EqBandSpec(140f, 1.2f, 0.9f),
                    EqBandSpec(1500f, -1.1f, 1.4f),
                    EqBandSpec(4600f, -2.8f, 2.2f),
                    EqBandSpec(8500f, -1.4f, 2.0f)
                )
            ),
            AutoEqProfile(
                "ath-m50x", "Audio-Technica ATH-M50x", "Closed Studio", -3.4f,
                listOf(
                    EqBandSpec(110f, -2.8f, 0.9f),
                    EqBandSpec(350f, 1.8f, 1.1f),
                    EqBandSpec(1900f, 2.0f, 1.4f),
                    EqBandSpec(4800f, -3.2f, 2.0f),
                    EqBandSpec(9200f, -2.0f, 2.2f)
                )
            ),
            AutoEqProfile(
                "dt770-pro", "Beyerdynamic DT 770 Pro", "Closed Studio", -4.4f,
                listOf(
                    EqBandSpec(45f, 1.8f, 0.8f),
                    EqBandSpec(210f, 3.6f, 1.6f),
                    EqBandSpec(3800f, 2.2f, 1.8f),
                    EqBandSpec(8400f, -5.8f, 2.8f),
                    EqBandSpec(11500f, -2.5f, 2.0f)
                )
            ),
            AutoEqProfile(
                "dt990-pro", "Beyerdynamic DT 990 Pro", "Open Studio", -5.0f,
                listOf(
                    EqBandSpec(42f, 4.2f, 0.7f),
                    EqBandSpec(180f, -2.8f, 0.9f),
                    EqBandSpec(2200f, 2.4f, 1.3f),
                    EqBandSpec(8200f, -6.5f, 2.6f),
                    EqBandSpec(11800f, -3.0f, 2.0f)
                )
            ),
            AutoEqProfile(
                "beyer-dt1990", "Beyerdynamic DT 1990 Pro", "Open Studio", -4.5f,
                listOf(
                    EqBandSpec(40f, 3.8f, 0.75f),
                    EqBandSpec(200f, -1.6f, 1.0f),
                    EqBandSpec(2400f, 1.8f, 1.5f),
                    EqBandSpec(8200f, -6.2f, 3.2f),
                    EqBandSpec(11200f, -2.0f, 2.0f)
                )
            ),
            AutoEqProfile(
                "moondrop-chu2", "Moondrop Chu II", "IEM", -2.0f,
                listOf(
                    EqBandSpec(45f, 1.0f, 0.8f),
                    EqBandSpec(220f, -1.2f, 1.0f),
                    EqBandSpec(3000f, -1.6f, 1.8f),
                    EqBandSpec(6200f, -2.2f, 2.2f),
                    EqBandSpec(11500f, 1.6f, 1.5f)
                )
            ),
            AutoEqProfile(
                "moondrop-aria", "Moondrop Aria", "IEM", -2.2f,
                listOf(
                    EqBandSpec(50f, 1.2f, 0.8f),
                    EqBandSpec(260f, -1.5f, 1.0f),
                    EqBandSpec(2900f, -1.2f, 1.6f),
                    EqBandSpec(7400f, 1.8f, 2.0f),
                    EqBandSpec(12000f, 2.0f, 1.5f)
                )
            ),
            AutoEqProfile(
                "galaxy-buds2-pro", "Samsung Galaxy Buds2 Pro", "TWS", -2.6f,
                listOf(
                    EqBandSpec(60f, -1.2f, 0.9f),
                    EqBandSpec(250f, 1.2f, 1.1f),
                    EqBandSpec(3200f, -1.6f, 1.7f),
                    EqBandSpec(6800f, -3.2f, 2.4f),
                    EqBandSpec(10500f, -1.8f, 2.0f)
                )
            ),
            AutoEqProfile(
                "bose-qc45", "Bose QuietComfort 45", "ANC Over-Ear", -3.0f,
                listOf(
                    EqBandSpec(75f, -1.8f, 0.9f),
                    EqBandSpec(280f, 1.4f, 1.0f),
                    EqBandSpec(2500f, 2.2f, 1.4f),
                    EqBandSpec(6800f, -3.6f, 2.2f),
                    EqBandSpec(10500f, -2.2f, 1.8f)
                )
            ),
            AutoEqProfile(
                "koss-porta-pro", "Koss Porta Pro", "On-Ear Classic", -4.5f,
                listOf(
                    EqBandSpec(40f, 3.8f, 0.75f),
                    EqBandSpec(145f, -4.4f, 0.85f),
                    EqBandSpec(2800f, 3.2f, 1.3f),
                    EqBandSpec(6200f, 3.8f, 1.5f),
                    EqBandSpec(11000f, 2.4f, 1.4f)
                )
            ),
            AutoEqProfile(
                "hyperx-cloud2", "HyperX Cloud II", "Gaming Closed", -3.4f,
                listOf(
                    EqBandSpec(70f, -1.8f, 0.9f),
                    EqBandSpec(320f, 1.8f, 1.2f),
                    EqBandSpec(3600f, 3.4f, 1.8f),
                    EqBandSpec(7800f, -3.2f, 2.4f),
                    EqBandSpec(11000f, 1.6f, 1.6f)
                )
            ),
            AutoEqProfile(
                "kz-zsn-pro", "KZ ZSN Pro", "IEM", -3.8f,
                listOf(
                    EqBandSpec(60f, -2.6f, 0.85f),
                    EqBandSpec(220f, -1.4f, 1.0f),
                    EqBandSpec(2500f, -3.8f, 2.0f),
                    EqBandSpec(5200f, -4.4f, 2.4f),
                    EqBandSpec(9600f, -2.8f, 2.2f)
                )
            ),
            AutoEqProfile(
                "beats-solo3", "Beats Solo3 Wireless", "On-Ear", -3.6f,
                listOf(
                    EqBandSpec(95f, -4.2f, 0.8f),
                    EqBandSpec(260f, -2.4f, 1.0f),
                    EqBandSpec(2400f, 3.2f, 1.4f),
                    EqBandSpec(5600f, 2.6f, 1.8f),
                    EqBandSpec(11000f, 2.2f, 1.5f)
                )
            ),
            AutoEqProfile(
                "hifiman-sundara", "HiFiMAN Sundara", "Planar Open", -4.8f,
                listOf(
                    EqBandSpec(38f, 4.8f, 0.7f),
                    EqBandSpec(1900f, 2.4f, 1.6f),
                    EqBandSpec(4600f, -1.8f, 2.0f),
                    EqBandSpec(8200f, -2.4f, 2.5f),
                    EqBandSpec(12000f, -1.2f, 1.8f)
                )
            ),
            AutoEqProfile(
                "akg-k371", "AKG K371", "Closed Studio", -1.8f,
                listOf(
                    EqBandSpec(55f, -1.2f, 0.9f),
                    EqBandSpec(210f, 1.4f, 1.1f),
                    EqBandSpec(3900f, 1.8f, 1.8f),
                    EqBandSpec(6600f, -1.6f, 2.2f),
                    EqBandSpec(11500f, 1.2f, 1.6f)
                )
            ),
            AutoEqProfile(
                "shure-se215", "Shure SE215", "IEM Stage", -4.6f,
                listOf(
                    EqBandSpec(85f, -3.2f, 0.9f),
                    EqBandSpec(300f, -2.4f, 1.0f),
                    EqBandSpec(2600f, 3.8f, 1.3f),
                    EqBandSpec(6400f, 4.6f, 1.6f),
                    EqBandSpec(11500f, 3.2f, 1.4f)
                )
            ),
            AutoEqProfile(
                "grado-sr80x", "Grado SR80x", "Open On-Ear", -5.2f,
                listOf(
                    EqBandSpec(42f, 5.2f, 0.7f),
                    EqBandSpec(190f, -1.8f, 0.9f),
                    EqBandSpec(2200f, -3.8f, 1.7f),
                    EqBandSpec(4800f, -3.4f, 2.0f),
                    EqBandSpec(9200f, -2.2f, 2.2f)
                )
            ),
            AutoEqProfile(
                "sony-wf1000xm5", "Sony WF-1000XM5", "TWS", -3.2f,
                listOf(
                    EqBandSpec(75f, -2.6f, 0.9f),
                    EqBandSpec(250f, -1.4f, 1.0f),
                    EqBandSpec(2400f, 2.6f, 1.5f),
                    EqBandSpec(5600f, 3.0f, 1.8f),
                    EqBandSpec(10500f, 1.8f, 1.6f)
                )
            )
        )

        private val LEGACY_ALIASES = mapOf(
            "sony_xm4" to "sony-wh1000xm4",
            "sony_xm5" to "sony-wh1000xm5",
            "airpods_pro_2" to "airpods-pro-2",
            "airpods_max" to "apple-airpods-max",
            "apple_earpods" to "apple-earpods",
            "senn_hd600" to "sennheiser-hd600",
            "senn_hd650" to "sennheiser-hd650",
            "senn_hd560s" to "sennheiser-hd560s",
            "ath_m50x" to "ath-m50x",
            "beyer_dt770" to "dt770-pro",
            "beyer_dt990" to "dt990-pro",
            "moondrop_chu2" to "moondrop-chu2",
            "moondrop_aria" to "moondrop-aria",
            "galaxy_buds2_pro" to "galaxy-buds2-pro",
            "bose_qc45" to "bose-qc45",
            "koss_porta_pro" to "koss-porta-pro",
            "hyperx_cloud2" to "hyperx-cloud2",
            "hifiman_sundara" to "hifiman-sundara",
            "shure_se215" to "shure-se215",
            "sony_wf_xm5" to "sony-wf1000xm5"
        )

        fun normalizeProfileId(rawId: String?): String {
            val cleaned = rawId?.trim()?.lowercase().orEmpty()
            if (cleaned.isEmpty() || cleaned == "off") return "off"
            LEGACY_ALIASES[cleaned]?.let { return it }
            val hyphen = cleaned.replace('_', '-')
            return if (AUTO_EQ_PROFILES.any { it.id == hyphen }) hyphen else "off"
        }

        fun findProfile(id: String): AutoEqProfile {
            val norm = normalizeProfileId(id)
            return AUTO_EQ_PROFILES.firstOrNull { it.id == norm } ?: AUTO_EQ_PROFILES.first()
        }
    }

    private data class DspConfig(
        val autoEqProfile: String = "off",
        val crossfeed: Boolean = false,
        val vocalReduction: Boolean = false,
        val lofiCassette: Boolean = false,
        val orbit8d: Boolean = false
    ) {
        val isActive: Boolean
            get() = autoEqProfile != "off" || crossfeed || vocalReduction || lofiCassette || orbit8d
    }

    private class PeakingBiquad {
        var b0 = 1f
        var b1 = 0f
        var b2 = 0f
        var a1 = 0f
        var a2 = 0f
        var z1L = 0f
        var z2L = 0f
        var z1R = 0f
        var z2R = 0f

        fun configure(sr: Float, freqHz: Float, gainDb: Float, q: Float) {
            val f = freqHz.coerceIn(20f, sr * 0.45f)
            val a = 10.0.pow(gainDb.toDouble() / 40.0)
            val w0 = 2.0 * PI * f / sr.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q.coerceAtLeast(0.2f).toDouble())

            val nb0 = 1.0 + alpha * a
            val nb1 = -2.0 * cosW0
            val nb2 = 1.0 - alpha * a
            val na0 = 1.0 + alpha / a
            val na1 = -2.0 * cosW0
            val na2 = 1.0 - alpha / a

            b0 = (nb0 / na0).toFloat()
            b1 = (nb1 / na0).toFloat()
            b2 = (nb2 / na0).toFloat()
            a1 = (na1 / na0).toFloat()
            a2 = (na2 / na0).toFloat()
        }

        fun reset() {
            z1L = 0f; z2L = 0f
            z1R = 0f; z2R = 0f
        }

        fun processL(x: Float): Float {
            val y = b0 * x + z1L
            z1L = b1 * x - a1 * y + z2L
            z2L = b2 * x - a2 * y
            return y
        }

        fun processR(x: Float): Float {
            val y = b0 * x + z1R
            z1R = b1 * x - a1 * y + z2R
            z2R = b2 * x - a2 * y
            return y
        }
    }

    @Volatile
    private var config = DspConfig()

    @Volatile
    private var sampleRate = 48000

    @Volatile
    private var channels = 2

    @Volatile
    private var encoding = C.ENCODING_PCM_16BIT

    // Active AutoEQ chain (rebuilt only on profile or sampleRate change on audio thread)
    private var builtProfileId = "off"
    private var builtSampleRate = 0
    private var preampLinear = 1f
    private var eqBiquads: Array<PeakingBiquad> = emptyArray()

    // BS2B Crossfeed 1-pole LP state (~700Hz)
    private var cfLpL = 0f
    private var cfLpR = 0f
    private var cfAlpha = 0.085f

    // Karaoke Vocal Cut mid-bass 1-pole LP state (~180Hz)
    private var karaBassLp = 0f
    private var karaAlpha = 0.023f

    // Lo-Fi Cassette filter states (~200Hz HP + ~4600Hz LP)
    private var lofiHpPrevInL = 0f
    private var lofiHpPrevOutL = 0f
    private var lofiHpPrevInR = 0f
    private var lofiHpPrevOutR = 0f
    private var lofiLpL = 0f
    private var lofiLpR = 0f
    private var lofiHpCoeff = 0.974f
    private var lofiLpAlpha = 0.45f
    private var lofiFlutterPhase = 0.0

    // 8D Orbit phase (0.14 Hz)
    private var orbitPhase = 0.0

    fun updateSettings(settings: AudioDspSettings) {
        config = DspConfig(
            autoEqProfile = normalizeProfileId(settings.autoEqProfile),
            crossfeed = settings.crossfeed,
            vocalReduction = settings.vocalReduction,
            lofiCassette = settings.lofiCassette,
            orbit8d = settings.orbit8d
        )
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        encoding = enc
        channels = max(1, inputAudioFormat.channelCount)
        sampleRate = max(8000, inputAudioFormat.sampleRate)
        recomputeAuxCoeffs(sampleRate.toFloat())
        return inputAudioFormat
    }

    private fun recomputeAuxCoeffs(sr: Float) {
        // BS2B 700Hz 1-pole LP
        cfAlpha = (1.0 - exp(-2.0 * PI * 700.0 / sr)).toFloat().coerceIn(0.01f, 0.9f)
        // Karaoke 180Hz bass preservation LP
        karaAlpha = (1.0 - exp(-2.0 * PI * 180.0 / sr)).toFloat().coerceIn(0.005f, 0.5f)
        // Lo-Fi 200Hz 1-pole HP + 4600Hz 1-pole LP
        val rcHp = 1.0 / (2.0 * PI * 200.0)
        val dt = 1.0 / sr.toDouble()
        lofiHpCoeff = (rcHp / (rcHp + dt)).toFloat().coerceIn(0.8f, 0.999f)
        lofiLpAlpha = (1.0 - exp(-2.0 * PI * 4600.0 / sr)).toFloat().coerceIn(0.05f, 0.95f)
    }

    private fun ensureAutoEqBuilt(profileId: String, sr: Int) {
        if (profileId == builtProfileId && sr == builtSampleRate) return
        builtProfileId = profileId
        builtSampleRate = sr
        val profile = findProfile(profileId)
        if (profile.bands.isEmpty()) {
            preampLinear = 1f
            eqBiquads = emptyArray()
        } else {
            preampLinear = 10.0.pow(profile.preampDb.toDouble() / 20.0).toFloat()
            eqBiquads = Array(profile.bands.size) { idx ->
                val spec = profile.bands[idx]
                PeakingBiquad().apply { configure(sr.toFloat(), spec.freqHz, spec.gainDb, spec.q) }
            }
        }
    }

    private fun clearFilterStates() {
        for (b in eqBiquads) b.reset()
        cfLpL = 0f
        cfLpR = 0f
        karaBassLp = 0f
        lofiHpPrevInL = 0f
        lofiHpPrevOutL = 0f
        lofiHpPrevInR = 0f
        lofiHpPrevOutR = 0f
        lofiLpL = 0f
        lofiLpR = 0f
        lofiFlutterPhase = 0.0
        orbitPhase = 0.0
    }

    override fun onFlush() {
        clearFilterStates()
    }

    override fun onReset() {
        clearFilterStates()
        builtProfileId = "off"
        builtSampleRate = 0
        eqBiquads = emptyArray()
    }

    private fun softLimit(x: Float): Float {
        if (x > 0.92f) {
            return 0.92f + 0.08f * tanh(((x - 0.92f) / 0.08f).toDouble()).toFloat()
        } else if (x < -0.92f) {
            return -0.92f + 0.08f * tanh(((x + 0.92f) / 0.08f).toDouble()).toFloat()
        }
        return x
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val cfg = config
        val out = replaceOutputBuffer(remaining)
        if (!cfg.isActive) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        val sr = sampleRate
        val ch = channels
        val enc = encoding
        ensureAutoEqBuilt(cfg.autoEqProfile, sr)

        val biquads = eqBiquads
        val hasEq = biquads.isNotEmpty()
        val preamp = preampLinear
        val doCrossfeed = cfg.crossfeed && ch >= 2
        val doVocalCut = cfg.vocalReduction && ch >= 2
        val doLofi = cfg.lofiCassette
        val doOrbit = cfg.orbit8d && ch >= 2

        val orbitStep = (2.0 * PI * 0.14) / sr.toDouble()
        val flutterStep = (2.0 * PI * 0.55) / sr.toDouble()

        val inBuf = inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        if (enc == C.ENCODING_PCM_16BIT) {
            val frameBytes = ch * 2
            val inv16 = 1f / 32768f
            while (inBuf.remaining() >= frameBytes) {
                var l = inBuf.short * inv16
                var r = if (ch >= 2) inBuf.short * inv16 else l

                // 1. AutoEQ Cascaded Peaking Biquads
                if (hasEq) {
                    l *= preamp
                    r *= preamp
                    for (i in biquads.indices) {
                        val bq = biquads[i]
                        l = bq.processL(l)
                        r = bq.processR(r)
                    }
                }

                // 2. Karaoke Vocal Reduction (M/S preserving <180Hz center bass)
                if (doVocalCut) {
                    val mid = (l + r) * 0.5f
                    val side = (l - r) * 0.5f
                    karaBassLp += karaAlpha * (mid - karaBassLp)
                    val midHi = mid - karaBassLp
                    val keptMid = karaBassLp + midHi * 0.12f
                    val boostedSide = side * 1.15f
                    l = keptMid + boostedSide
                    r = keptMid - boostedSide
                }

                // 3. BS2B Crossfeed
                if (doCrossfeed) {
                    cfLpL += cfAlpha * (l - cfLpL)
                    cfLpR += cfAlpha * (r - cfLpR)
                    val nl = l * 0.80f + cfLpR * 0.24f
                    val nr = r * 0.80f + cfLpL * 0.24f
                    l = nl
                    r = nr
                }

                // 4. Lo-Fi Cassette (HP 200Hz + LP 4.6kHz + tanh tape saturation)
                if (doLofi) {
                    val hpL = lofiHpCoeff * (lofiHpPrevOutL + l - lofiHpPrevInL)
                    lofiHpPrevInL = l
                    lofiHpPrevOutL = hpL
                    lofiLpL += lofiLpAlpha * (hpL - lofiLpL)

                    val hpR = lofiHpCoeff * (lofiHpPrevOutR + r - lofiHpPrevInR)
                    lofiHpPrevInR = r
                    lofiHpPrevOutR = hpR
                    lofiLpR += lofiLpAlpha * (hpR - lofiLpR)

                    lofiFlutterPhase += flutterStep
                    if (lofiFlutterPhase > 2.0 * PI) lofiFlutterPhase -= 2.0 * PI
                    val warmth = 1.0f + 0.025f * sin(lofiFlutterPhase).toFloat()
                    l = tanh((lofiLpL * 1.55f * warmth).toDouble()).toFloat() * 0.90f
                    r = tanh((lofiLpR * 1.55f * warmth).toDouble()).toFloat() * 0.90f
                }

                // 5. 8D Orbit (0.14 Hz equal-power azimuth rotation)
                if (doOrbit) {
                    orbitPhase += orbitStep
                    if (orbitPhase > 2.0 * PI) orbitPhase -= 2.0 * PI
                    val pan = sin(orbitPhase).toFloat() // -1..+1
                    val angle = (pan * 0.5f + 0.5f) * (PI.toFloat() * 0.5f)
                    val gL = cos(angle) * 1.28f
                    val gR = sin(angle) * 1.28f
                    val depth = 0.86f + 0.14f * cos(orbitPhase).toFloat()
                    val mono = (l + r) * 0.5f
                    l = (l * 0.65f + mono * 0.35f) * gL * depth
                    r = (r * 0.65f + mono * 0.35f) * gR * depth
                }

                val outL = (softLimit(l) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                out.putShort(outL)
                if (ch >= 2) {
                    val outR = (softLimit(r) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    out.putShort(outR)
                    for (extra in 2 until ch) {
                        out.putShort(inBuf.short)
                    }
                }
            }
        } else if (enc == C.ENCODING_PCM_FLOAT) {
            val frameBytes = ch * 4
            while (inBuf.remaining() >= frameBytes) {
                var l = inBuf.float
                var r = if (ch >= 2) inBuf.float else l

                if (hasEq) {
                    l *= preamp
                    r *= preamp
                    for (i in biquads.indices) {
                        val bq = biquads[i]
                        l = bq.processL(l)
                        r = bq.processR(r)
                    }
                }

                if (doVocalCut) {
                    val mid = (l + r) * 0.5f
                    val side = (l - r) * 0.5f
                    karaBassLp += karaAlpha * (mid - karaBassLp)
                    val midHi = mid - karaBassLp
                    val keptMid = karaBassLp + midHi * 0.12f
                    val boostedSide = side * 1.15f
                    l = keptMid + boostedSide
                    r = keptMid - boostedSide
                }

                if (doCrossfeed) {
                    cfLpL += cfAlpha * (l - cfLpL)
                    cfLpR += cfAlpha * (r - cfLpR)
                    val nl = l * 0.80f + cfLpR * 0.24f
                    val nr = r * 0.80f + cfLpL * 0.24f
                    l = nl
                    r = nr
                }

                if (doLofi) {
                    val hpL = lofiHpCoeff * (lofiHpPrevOutL + l - lofiHpPrevInL)
                    lofiHpPrevInL = l
                    lofiHpPrevOutL = hpL
                    lofiLpL += lofiLpAlpha * (hpL - lofiLpL)

                    val hpR = lofiHpCoeff * (lofiHpPrevOutR + r - lofiHpPrevInR)
                    lofiHpPrevInR = r
                    lofiHpPrevOutR = hpR
                    lofiLpR += lofiLpAlpha * (hpR - lofiLpR)

                    lofiFlutterPhase += flutterStep
                    if (lofiFlutterPhase > 2.0 * PI) lofiFlutterPhase -= 2.0 * PI
                    val warmth = 1.0f + 0.025f * sin(lofiFlutterPhase).toFloat()
                    l = tanh((lofiLpL * 1.55f * warmth).toDouble()).toFloat() * 0.90f
                    r = tanh((lofiLpR * 1.55f * warmth).toDouble()).toFloat() * 0.90f
                }

                if (doOrbit) {
                    orbitPhase += orbitStep
                    if (orbitPhase > 2.0 * PI) orbitPhase -= 2.0 * PI
                    val pan = sin(orbitPhase).toFloat()
                    val angle = (pan * 0.5f + 0.5f) * (PI.toFloat() * 0.5f)
                    val gL = cos(angle) * 1.28f
                    val gR = sin(angle) * 1.28f
                    val depth = 0.86f + 0.14f * cos(orbitPhase).toFloat()
                    val mono = (l + r) * 0.5f
                    l = (l * 0.65f + mono * 0.35f) * gL * depth
                    r = (r * 0.65f + mono * 0.35f) * gR * depth
                }

                out.putFloat(softLimit(l).coerceIn(-1f, 1f))
                if (ch >= 2) {
                    out.putFloat(softLimit(r).coerceIn(-1f, 1f))
                    for (extra in 2 until ch) {
                        out.putFloat(inBuf.float)
                    }
                }
            }
        }

        // Copy any trailing partial bytes safely
        if (inBuf.hasRemaining()) {
            out.put(inBuf)
        }
        out.flip()
    }
}
