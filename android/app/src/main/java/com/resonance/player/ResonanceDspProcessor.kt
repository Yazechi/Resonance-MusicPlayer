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
        val eqBands: IntArray = IntArray(10),
        val preampDb: Float = 0f,
        val stereoBalance: Float = 0f,
        val monoDownmix: Boolean = false,
        val stereoWidth: Int = 100,
        val haasWidener: Boolean = false,
        val subBassBoost: Int = 0,
        val vocalPresence: Int = 0,
        val tubeWarmth: Int = 0,
        val compressorPunch: Int = 0,
        val crossfeed: Boolean = false,
        val crossfeedStrength: Int = 55,
        val vocalReduction: Boolean = false,
        val vocalCutStrength: Int = 85,
        val lofiCassette: Boolean = false,
        val lofiGrit: Int = 55,
        val orbit8d: Boolean = false,
        val orbitSpeed: Float = 0.22f
    ) {
        val hasEqBands: Boolean = eqBands.any { it != 0 }
        val isActive: Boolean =
            autoEqProfile != "off" ||
                hasEqBands ||
                kotlin.math.abs(preampDb) >= 0.05f ||
                kotlin.math.abs(stereoBalance) >= 0.02f ||
                monoDownmix ||
                stereoWidth != 100 ||
                haasWidener ||
                subBassBoost > 0 ||
                vocalPresence > 0 ||
                tubeWarmth > 0 ||
                compressorPunch > 0 ||
                crossfeed ||
                vocalReduction ||
                lofiCassette ||
                orbit8d
    }

    private class Biquad {
        var b0 = 1f
        var b1 = 0f
        var b2 = 0f
        var a1 = 0f
        var a2 = 0f
        var z1L = 0f
        var z2L = 0f
        var z1R = 0f
        var z2R = 0f

        fun configurePeaking(sr: Float, freqHz: Float, gainDb: Float, q: Float) {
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

        fun configureLowShelf(sr: Float, freqHz: Float, gainDb: Float, slope: Float = 0.7f) {
            val f = freqHz.coerceIn(20f, sr * 0.45f)
            val a = 10.0.pow(gainDb.toDouble() / 40.0)
            val w0 = 2.0 * PI * f / sr.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slope.coerceIn(0.2f, 2f) - 1.0) + 2.0)
            val twoSqrtA = 2.0 * sqrt(a) * alpha

            val nb0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtA)
            val nb1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
            val nb2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtA)
            val na0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtA
            val na1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
            val na2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtA

            b0 = (nb0 / na0).toFloat()
            b1 = (nb1 / na0).toFloat()
            b2 = (nb2 / na0).toFloat()
            a1 = (na1 / na0).toFloat()
            a2 = (na2 / na0).toFloat()
        }

        fun configureHighShelf(sr: Float, freqHz: Float, gainDb: Float, slope: Float = 0.7f) {
            val f = freqHz.coerceIn(20f, sr * 0.45f)
            val a = 10.0.pow(gainDb.toDouble() / 40.0)
            val w0 = 2.0 * PI * f / sr.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slope.coerceIn(0.2f, 2f) - 1.0) + 2.0)
            val twoSqrtA = 2.0 * sqrt(a) * alpha

            val nb0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtA)
            val nb1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
            val nb2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtA)
            val na0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtA
            val na1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
            val na2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtA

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

    // AutoEQ chain
    private var builtProfileId = "off"
    private var builtSampleRate = 0
    private var autoEqPreampLinear = 1f
    private var autoEqBiquads: Array<Biquad> = emptyArray()

    // 10-Band Studio Parametric EQ chain
    private val eq10Freqs = floatArrayOf(32f, 64f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    private var builtEqBands = IntArray(10)
    private var builtEqSr = 0
    private val eq10Biquads = Array(10) { Biquad() }

    // Tone Shaper Biquads (Sub-Bass, Vocal Presence + Air, Tube Warmth)
    private var builtSubBass = -1
    private var builtVocalPres = -1
    private var builtTubeWarmth = -1
    private var builtToneSr = 0
    private val subBassShelf = Biquad()
    private val vocalPeak = Biquad()
    private val vocalAirShelf = Biquad()
    private val tubeBodyPeak = Biquad()

    // Compressor RMS envelope state
    private var compEnv = 0f

    // BS2B Crossfeed 1-pole LP state (~700Hz)
    private var cfLpL = 0f
    private var cfLpR = 0f
    private var cfAlpha = 0.085f

    // Karaoke Vocal Cut mid-bass 1-pole LP state (~175Hz)
    private var karaBassLp = 0f
    private var karaAlpha = 0.023f

    // Lo-Fi Cassette filter states
    private var lofiHpPrevInL = 0f
    private var lofiHpPrevOutL = 0f
    private var lofiHpPrevInR = 0f
    private var lofiHpPrevOutR = 0f
    private var lofiLpL = 0f
    private var lofiLpR = 0f
    private var lofiFlutterPhase = 0.0

    // Haas 12.5ms circular delay buffer (max 2048 samples @ 96kHz)
    private val haasDelayBuf = FloatArray(2048)
    private var haasIdx = 0

    // 8D Orbit phase
    private var orbitPhase = 0.0

    private fun normalizeEq10(raw: IntArray): IntArray {
        if (raw.size == 10) return IntArray(10) { raw[it].coerceIn(-12, 12) }
        if (raw.size == 5) {
            val b = IntArray(5) { raw[it].coerceIn(-12, 12) }
            return intArrayOf(
                b[0], b[0], (b[0] + b[1]) / 2, b[1], (b[1] + b[2]) / 2,
                b[2], (b[2] + b[3]) / 2, b[3], (b[3] + b[4]) / 2, b[4]
            )
        }
        return IntArray(10) { if (it < raw.size) raw[it].coerceIn(-12, 12) else 0 }
    }

    fun updateSettings(settings: AudioDspSettings) {
        config = DspConfig(
            autoEqProfile = normalizeProfileId(settings.autoEqProfile),
            eqBands = normalizeEq10(settings.eqBands),
            preampDb = settings.preampDb.coerceIn(-12f, 12f),
            stereoBalance = settings.stereoBalance.coerceIn(-1f, 1f),
            monoDownmix = settings.monoDownmix,
            stereoWidth = settings.stereoWidth.coerceIn(0, 200),
            haasWidener = settings.haasWidener,
            subBassBoost = settings.subBassBoost.coerceIn(0, 100),
            vocalPresence = settings.vocalPresence.coerceIn(0, 100),
            tubeWarmth = settings.tubeWarmth.coerceIn(0, 100),
            compressorPunch = settings.compressorPunch.coerceIn(0, 100),
            crossfeed = settings.crossfeed,
            crossfeedStrength = settings.crossfeedStrength.coerceIn(10, 100),
            vocalReduction = settings.vocalReduction,
            vocalCutStrength = settings.vocalCutStrength.coerceIn(20, 100),
            lofiCassette = settings.lofiCassette,
            lofiGrit = settings.lofiGrit.coerceIn(10, 100),
            orbit8d = settings.orbit8d,
            orbitSpeed = settings.orbitSpeed.coerceIn(0.05f, 0.60f)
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
        cfAlpha = (1.0 - exp(-2.0 * PI * 700.0 / sr)).toFloat().coerceIn(0.01f, 0.9f)
        karaAlpha = (1.0 - exp(-2.0 * PI * 175.0 / sr)).toFloat().coerceIn(0.005f, 0.5f)
    }

    private fun ensureFiltersBuilt(cfg: DspConfig, sr: Int) {
        val srF = sr.toFloat()
        if (cfg.autoEqProfile != builtProfileId || sr != builtSampleRate) {
            builtProfileId = cfg.autoEqProfile
            builtSampleRate = sr
            val profile = findProfile(cfg.autoEqProfile)
            if (profile.bands.isEmpty()) {
                autoEqPreampLinear = 1f
                autoEqBiquads = emptyArray()
            } else {
                autoEqPreampLinear = 10.0.pow(profile.preampDb.toDouble() / 20.0).toFloat()
                autoEqBiquads = Array(profile.bands.size) { idx ->
                    val spec = profile.bands[idx]
                    Biquad().apply { configurePeaking(srF, spec.freqHz, spec.gainDb, spec.q) }
                }
            }
        }

        if (sr != builtEqSr || !cfg.eqBands.contentEquals(builtEqBands)) {
            builtEqSr = sr
            builtEqBands = cfg.eqBands.copyOf()
            for (i in 0 until 10) {
                eq10Biquads[i].configurePeaking(srF, eq10Freqs[i], cfg.eqBands[i].toFloat(), 1.4f)
            }
        }

        if (sr != builtToneSr || cfg.subBassBoost != builtSubBass) {
            builtSubBass = cfg.subBassBoost
            subBassShelf.configureLowShelf(srF, 76f, cfg.subBassBoost * 0.105f, 0.72f)
        }
        if (sr != builtToneSr || cfg.vocalPresence != builtVocalPres) {
            builtVocalPres = cfg.vocalPresence
            vocalPeak.configurePeaking(srF, 2900f, cfg.vocalPresence * 0.065f, 1.2f)
            vocalAirShelf.configureHighShelf(srF, 9500f, cfg.vocalPresence * 0.045f, 0.72f)
        }
        if (sr != builtToneSr || cfg.tubeWarmth != builtTubeWarmth) {
            builtTubeWarmth = cfg.tubeWarmth
            tubeBodyPeak.configurePeaking(srF, 200f, cfg.tubeWarmth * 0.038f, 0.9f)
        }
        builtToneSr = sr
    }

    private fun clearFilterStates() {
        for (b in autoEqBiquads) b.reset()
        for (b in eq10Biquads) b.reset()
        subBassShelf.reset()
        vocalPeak.reset()
        vocalAirShelf.reset()
        tubeBodyPeak.reset()
        compEnv = 0f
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
        haasDelayBuf.fill(0f)
        haasIdx = 0
        orbitPhase = 0.0
    }

    override fun onFlush() {
        clearFilterStates()
    }

    override fun onReset() {
        clearFilterStates()
        builtProfileId = "off"
        builtSampleRate = 0
        builtEqSr = 0
        builtToneSr = 0
        autoEqBiquads = emptyArray()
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
        ensureFiltersBuilt(cfg, sr)

        val autoEqs = autoEqBiquads
        val hasAutoEq = autoEqs.isNotEmpty()
        val autoPreamp = autoEqPreampLinear
        val masterPreamp = if (kotlin.math.abs(cfg.preampDb) >= 0.05f) 10.0.pow(cfg.preampDb.toDouble() / 20.0).toFloat() else 1f
        val hasEq10 = cfg.hasEqBands
        val eqBandsArr = cfg.eqBands

        val doSubBass = cfg.subBassBoost > 0
        val doVocalPres = cfg.vocalPresence > 0
        val doTube = cfg.tubeWarmth > 0
        val tubeFrac = cfg.tubeWarmth / 100f
        val tubeDrive = 1.0f + tubeFrac * 1.45f
        val doComp = cfg.compressorPunch > 0
        val compFrac = cfg.compressorPunch / 100f
        val compThr = (0.55f - compFrac * 0.40f).coerceAtLeast(0.08f)
        val compRatio = 1.5f + compFrac * 5.0f
        val compMakeup = 1.0f + compFrac * 0.55f
        val compAttack = (1.0 - exp(-1.0 / (0.012 * sr))).toFloat()
        val compRelease = (1.0 - exp(-1.0 / (0.140 * sr))).toFloat()

        val doVocalCut = cfg.vocalReduction && ch >= 2
        val vocalKeepMid = (1f - (cfg.vocalCutStrength / 100f) * 0.94f).coerceIn(0.04f, 0.85f)
        val vocalSideGain = 1.05f + (cfg.vocalCutStrength / 100f) * 0.16f

        val doCrossfeed = cfg.crossfeed && ch >= 2 && !cfg.monoDownmix
        val cfMix = (0.12f + (cfg.crossfeedStrength / 100f) * 0.24f)

        val doLofi = cfg.lofiCassette
        val lofiG = cfg.lofiGrit / 100f
        val lofiHpHz = 130.0 + lofiG * 140.0
        val lofiLpHz = 5800.0 - lofiG * 3000.0
        val rcHp = 1.0 / (2.0 * PI * lofiHpHz)
        val lofiHpCoeff = (rcHp / (rcHp + 1.0 / sr.toDouble())).toFloat().coerceIn(0.8f, 0.999f)
        val lofiLpAlpha = (1.0 - exp(-2.0 * PI * lofiLpHz / sr.toDouble())).toFloat().coerceIn(0.05f, 0.95f)
        val lofiSteps = (24f + (1f - lofiG) * 180f).coerceIn(24f, 220f)
        val lofiCrushMix = 0.18f + lofiG * 0.42f
        val flutterStep = (2.0 * PI * (1.8 + lofiG * 1.4)) / sr.toDouble()

        val doWidth = cfg.stereoWidth != 100 && ch >= 2
        val widthGain = cfg.stereoWidth / 100f
        val doBalance = kotlin.math.abs(cfg.stereoBalance) >= 0.02f && ch >= 2
        val balGainL = if (cfg.stereoBalance > 0f) (1f - cfg.stereoBalance) else 1f
        val balGainR = if (cfg.stereoBalance < 0f) (1f + cfg.stereoBalance) else 1f

        val doHaas = cfg.haasWidener && ch >= 2 && !cfg.monoDownmix
        val haasSamples = (sr * 0.0125f).toInt().coerceIn(32, haasDelayBuf.size - 1)

        val doOrbit = cfg.orbit8d && ch >= 2 && !cfg.monoDownmix
        val orbitStep = (2.0 * PI * cfg.orbitSpeed.toDouble()) / sr.toDouble()
        val doMono = cfg.monoDownmix && ch >= 2

        val inBuf = inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        fun processSamplePair(inL: Float, inR: Float): Long {
            var l = inL * masterPreamp
            var r = inR * masterPreamp

            // 1. AutoEQ Cascaded Peaking Biquads
            if (hasAutoEq) {
                l *= autoPreamp
                r *= autoPreamp
                for (i in autoEqs.indices) {
                    val bq = autoEqs[i]
                    l = bq.processL(l)
                    r = bq.processR(r)
                }
            }

            // 2. 10-Band Studio Parametric EQ
            if (hasEq10) {
                for (i in 0 until 10) {
                    if (eqBandsArr[i] != 0) {
                        val bq = eq10Biquads[i]
                        l = bq.processL(l)
                        r = bq.processR(r)
                    }
                }
            }

            // 3. Tone Shapers: Sub-Bass, Vocal Air, Tube Warmth
            if (doSubBass) {
                l = subBassShelf.processL(l)
                r = subBassShelf.processR(r)
            }
            if (doVocalPres) {
                l = vocalAirShelf.processL(vocalPeak.processL(l))
                r = vocalAirShelf.processR(vocalPeak.processR(r))
            }
            if (doTube) {
                l = tubeBodyPeak.processL(l)
                r = tubeBodyPeak.processR(r)
                val satL = tanh((l * tubeDrive).toDouble()).toFloat() / tanh(tubeDrive.toDouble()).toFloat()
                val satR = tanh((r * tubeDrive).toDouble()).toFloat() / tanh(tubeDrive.toDouble()).toFloat()
                l = l * (1f - tubeFrac * 0.65f) + satL * (tubeFrac * 0.65f)
                r = r * (1f - tubeFrac * 0.65f) + satR * (tubeFrac * 0.65f)
            }

            // 4. Studio Compressor / Punch
            if (doComp) {
                val lvl = max(kotlin.math.abs(l), kotlin.math.abs(r))
                val coeff = if (lvl > compEnv) compAttack else compRelease
                compEnv += coeff * (lvl - compEnv)
                val gain = if (compEnv > compThr) {
                    val over = compEnv / compThr
                    (over.toDouble().pow(1.0 / compRatio - 1.0)).toFloat() * compMakeup
                } else {
                    compMakeup
                }
                l *= gain
                r *= gain
            }

            // 5. Bass-Preserving Karaoke Vocal Cut
            if (doVocalCut) {
                val mid = (l + r) * 0.5f
                val side = (l - r) * 0.5f
                karaBassLp += karaAlpha * (mid - karaBassLp)
                val midHi = mid - karaBassLp
                val keptMid = karaBassLp + midHi * vocalKeepMid
                val boostedSide = side * vocalSideGain
                l = keptMid + boostedSide
                r = keptMid - boostedSide
            }

            // 6. Lo-Fi Cassette (bandlimit + wow/flutter + bit grit + warm saturation)
            if (doLofi) {
                val hpL = lofiHpCoeff * (lofiHpPrevOutL + l - lofiHpPrevInL)
                lofiHpPrevInL = l; lofiHpPrevOutL = hpL
                lofiLpL += lofiLpAlpha * (hpL - lofiLpL)

                val hpR = lofiHpCoeff * (lofiHpPrevOutR + r - lofiHpPrevInR)
                lofiHpPrevInR = r; lofiHpPrevOutR = hpR
                lofiLpR += lofiLpAlpha * (hpR - lofiLpR)

                lofiFlutterPhase += flutterStep
                if (lofiFlutterPhase > 2.0 * PI) lofiFlutterPhase -= 2.0 * PI
                val flutter = 1.0f + (0.04f + lofiG * 0.08f) * sin(lofiFlutterPhase).toFloat()
                val qL = kotlin.math.round(lofiLpL * lofiSteps) / lofiSteps
                val qR = kotlin.math.round(lofiLpR * lofiSteps) / lofiSteps
                val gritL = lofiLpL * (1f - lofiCrushMix) + qL * lofiCrushMix
                val gritR = lofiLpR * (1f - lofiCrushMix) + qR * lofiCrushMix
                l = tanh((gritL * 1.45f * flutter).toDouble()).toFloat() * 0.94f
                r = tanh((gritR * 1.45f * flutter).toDouble()).toFloat() * 0.94f
            }

            // 7. Stereo Widener & Balance
            if (doWidth) {
                val mid = (l + r) * 0.5f
                val side = (l - r) * 0.5f * widthGain
                l = mid + side
                r = mid - side
            }
            if (doBalance) {
                l *= balGainL
                r *= balGainR
            }

            // 8. Haas Spatial Stereo Enhancer (12.5ms R-channel delay)
            if (doHaas) {
                val readIdx = (haasIdx - haasSamples + haasDelayBuf.size) % haasDelayBuf.size
                val delayedR = haasDelayBuf[readIdx]
                haasDelayBuf[haasIdx] = r
                haasIdx = (haasIdx + 1) % haasDelayBuf.size
                r = r * 0.35f + delayedR * 0.65f
            }

            // 9. BS2B Crossfeed (gain-compensated — zero vocal dimming!)
            if (doCrossfeed) {
                cfLpL += cfAlpha * (l - cfLpL)
                cfLpR += cfAlpha * (r - cfLpR)
                val direct = 1f - cfMix * 0.38f
                val nl = l * direct + cfLpR * cfMix
                val nr = r * direct + cfLpL * cfMix
                l = nl
                r = nr
            }

            // 10. 8D Orbit (equal-power 360-degree rotation at configurable speed)
            if (doOrbit) {
                orbitPhase += orbitStep
                if (orbitPhase > 2.0 * PI) orbitPhase -= 2.0 * PI
                val pan = sin(orbitPhase).toFloat()
                val angle = (pan * 0.5f + 0.5f) * (PI.toFloat() * 0.5f)
                val gL = cos(angle) * 1.32f
                val gR = sin(angle) * 1.32f
                val depth = 0.88f + 0.12f * cos(orbitPhase).toFloat()
                val mono = (l + r) * 0.5f
                l = (l * 0.58f + mono * 0.42f) * gL * depth
                r = (r * 0.58f + mono * 0.42f) * gR * depth
            }

            // 11. Mono Sum Downmix
            if (doMono) {
                val m = (l + r) * 0.5f
                l = m
                r = m
            }

            val fl = softLimit(l).coerceIn(-1f, 1f)
            val fr = softLimit(r).coerceIn(-1f, 1f)
            return (fl.toRawBits().toLong() shl 32) or (fr.toRawBits().toLong() and 0xFFFFFFFFL)
        }

        if (enc == C.ENCODING_PCM_16BIT) {
            val frameBytes = ch * 2
            val inv16 = 1f / 32768f
            while (inBuf.remaining() >= frameBytes) {
                val inL = inBuf.short * inv16
                val inR = if (ch >= 2) inBuf.short * inv16 else inL
                val packed = processSamplePair(inL, inR)
                val fl = Float.fromBits((packed ushr 32).toInt())
                val fr = Float.fromBits((packed and 0xFFFFFFFFL).toInt())
                out.putShort((fl * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                if (ch >= 2) {
                    out.putShort((fr * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                    for (extra in 2 until ch) out.putShort(inBuf.short)
                }
            }
        } else if (enc == C.ENCODING_PCM_FLOAT) {
            val frameBytes = ch * 4
            while (inBuf.remaining() >= frameBytes) {
                val inL = inBuf.float
                val inR = if (ch >= 2) inBuf.float else inL
                val packed = processSamplePair(inL, inR)
                val fl = Float.fromBits((packed ushr 32).toInt())
                val fr = Float.fromBits((packed and 0xFFFFFFFFL).toInt())
                out.putFloat(fl)
                if (ch >= 2) {
                    out.putFloat(fr)
                    for (extra in 2 until ch) out.putFloat(inBuf.float)
                }
            }
        }

        if (inBuf.hasRemaining()) {
            out.put(inBuf)
        }
        out.flip()
    }
}
