package com.resonance.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Modular Material Bottom Sheets for Resonance Android's Zero-Gemini Studio Suite:
 * - Pro Audio Studio (Vibes, Speed/Pitch/Reverb, AutoEQ 25+ Headphones, Crossfeed, Vocal Cut, Lo-Fi, 8D Orbit, 5-Band EQ, Crossfade)
 * - Atmosphere Deck (Master + Rain / Vinyl / Brown Noise / Fireplace / Café)
 * - Hot Cues & 20s Highlights Reel
 * - Resonance Link (Win <-> Android LAN Remote, Handoff, Two-Way Library Sync)
 * - Liner Notes / Song Lore (MusicBrainz + Wikipedia)
 * - Integrations & Settings (SponsorBlock, Vault Digger, ListenBrainz, Offline Cache)
 * - Lyric Card Creator & Share Sheet (1080x1350 PNG)
 */
object StudioSheets {

    data class SheetTheme(
        val isLight: Boolean,
        val cPanel: Int,
        val cInset: Int,
        val cBorder: Int,
        val cText: Int,
        val cSub: Int,
        val cAccent: Int,
        val cGreen: Int
    )

    private fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()
    private fun fmtSec(sec: Double): String {
        val s = max(0, sec.roundToInt())
        return "${s / 60}:${String.format("%02d", s % 60)}"
    }

    private fun expandDialog(dialog: BottomSheetDialog) {
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                sheet.setBackgroundColor(Color.TRANSPARENT)
                try {
                    val behavior = BottomSheetBehavior.from(sheet)
                    behavior.state = BottomSheetBehavior.STATE_EXPANDED
                    behavior.skipCollapsed = true
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun sectionLabel(ctx: Context, theme: SheetTheme, text: String, topDp: Int = 14) = TextView(ctx).apply {
        this.text = text
        setTextColor(theme.cSub)
        textSize = 10.5f
        typeface = Typeface.MONOSPACE
        setTypeface(typeface, Typeface.BOLD)
        letterSpacing = 0.08f
        setPadding(dp(ctx, 4), dp(ctx, topDp), 0, dp(ctx, 6))
    }

    private fun pillBtn(ctx: Context, theme: SheetTheme, label: String, active: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 12f
        setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (active) Color.WHITE else theme.cText)
        background = MobileUiKit.pillDrawable(
            ctx,
            if (active) theme.cAccent else theme.cInset,
            if (active) Color.TRANSPARENT else theme.cBorder,
            999
        )
        setPadding(dp(ctx, 13), dp(ctx, 7), dp(ctx, 13), dp(ctx, 7))
        MobileUiKit.attachSpringPress(this, 0.94f)
        setOnClickListener { onClick() }
    }

    private fun toggleRow(
        ctx: Context,
        theme: SheetTheme,
        title: String,
        subtitle: String,
        initial: Boolean,
        onToggle: (Boolean) -> Unit
    ): Pair<LinearLayout, (Boolean) -> Unit> {
        var state = initial
        lateinit var badge: TextView
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 12)
            setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ctx, 6)
            }
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(ctx, 10)
            }
        }
        col.addView(TextView(ctx).apply {
            text = title
            setTextColor(theme.cText)
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
        })
        col.addView(TextView(ctx).apply {
            text = subtitle
            setTextColor(theme.cSub)
            textSize = 11.5f
        })
        badge = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(ctx, 11), dp(ctx, 5), dp(ctx, 11), dp(ctx, 5))
        }
        fun refresh(v: Boolean) {
            state = v
            badge.text = if (v) "ON" else "OFF"
            badge.setTextColor(if (v) Color.WHITE else theme.cSub)
            badge.background = MobileUiKit.pillDrawable(
                ctx,
                if (v) theme.cAccent else theme.cPanel,
                if (v) Color.TRANSPARENT else theme.cBorder,
                999
            )
        }
        refresh(initial)
        row.addView(col)
        row.addView(badge)
        MobileUiKit.attachSpringPress(row, 0.98f)
        row.setOnClickListener {
            refresh(!state)
            onToggle(state)
        }
        return row to ::refresh
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    // ── 1. PRO AUDIO STUDIO SHEET ─────────────────────────────────────────
    fun showProAudioStudioSheet(
        ctx: Context,
        theme: SheetTheme,
        initialDsp: AudioDspSettings,
        featureStore: FeatureStore,
        onDspChanged: (AudioDspSettings) -> Unit
    ) {
        val initBands10 = if (initialDsp.eqBands.size == 10) initialDsp.eqBands.copyOf() else IntArray(10) { i ->
            if (initialDsp.eqBands.size == 5) initialDsp.eqBands[i / 2] else initialDsp.eqBands.getOrElse(i) { 0 }
        }
        var dsp = initialDsp.copy(eqBands = initBands10)
        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { rootCol, dlg ->
            val hdr = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 8))
            }
            hdr.addView(TextView(ctx).apply {
                text = "Pro Audio Studio"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            hdr.addView(pillBtn(ctx, theme, "Reset", false) {
                dsp = AudioDspSettings(perTrackMemory = featureStore.perTrackAudioMemory)
                onDspChanged(dsp)
                dlg.dismiss()
                Toast.makeText(ctx, "Audio Studio reset to flat", Toast.LENGTH_SHORT).show()
            })
            rootCol.addView(hdr)

            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.78f).toInt()
            val scroll = ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH)
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(ctx, 4), 0, dp(ctx, 18))
            }

            fun makeMonoLabel() = TextView(ctx).apply {
                setTextColor(theme.cAccent); textSize = 11f; typeface = Typeface.MONOSPACE
                setPadding(dp(ctx, 4), dp(ctx, 8), 0, dp(ctx, 2))
            }
            fun makeSeek(maxVal: Int) = SeekBar(ctx).apply {
                max = maxVal
                MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder)
            }

            val speedLbl = makeMonoLabel()
            val pitchLbl = makeMonoLabel()
            val revLbl = makeMonoLabel()
            val speedBar = makeSeek(150)
            val pitchBar = makeSeek(48)
            val revBar = makeSeek(100)

            val preampLbl = makeMonoLabel()
            val widthLbl = makeMonoLabel()
            val balLbl = makeMonoLabel()
            val subLbl = makeMonoLabel()
            val vocAirLbl = makeMonoLabel()
            val tubeLbl = makeMonoLabel()
            val compLbl = makeMonoLabel()
            val cfStrLbl = makeMonoLabel()
            val vcStrLbl = makeMonoLabel()
            val lofiGritLbl = makeMonoLabel()
            val orbitSpdLbl = makeMonoLabel()

            val preampBar = makeSeek(48)   // -12..+12 in 0.5 dB
            val widthBar = makeSeek(200)   // 0..200%
            val balBar = makeSeek(40)      // -1..+1 in 0.05
            val subBar = makeSeek(100)
            val vocAirBar = makeSeek(100)
            val tubeBar = makeSeek(100)
            val compBar = makeSeek(100)
            val cfStrBar = makeSeek(90)    // 10..100
            val vcStrBar = makeSeek(80)    // 20..100
            val lofiGritBar = makeSeek(90) // 10..100
            val orbitSpdBar = makeSeek(55) // 0.05..0.60

            lateinit var tapeBtn: TextView
            lateinit var cfToggleSync: (Boolean) -> Unit
            lateinit var karaToggleSync: (Boolean) -> Unit
            lateinit var lofiToggleSync: (Boolean) -> Unit
            lateinit var orbitToggleSync: (Boolean) -> Unit
            lateinit var haasToggleSync: (Boolean) -> Unit
            lateinit var monoToggleSync: (Boolean) -> Unit

            val vibeBtns = mutableListOf<Pair<String, TextView>>()
            val eqPresetBtns = mutableListOf<Pair<String, TextView>>()
            val autoEqBtns = mutableListOf<Pair<String, TextView>>()
            val xfadeBtns = mutableListOf<Pair<Int, TextView>>()
            val eqBandBars = mutableListOf<Pair<TextView, SeekBar>>()
            val eqFreqLabels = arrayOf("32Hz", "64Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz")

            fun syncUi() {
                speedLbl.text = "PLAYBACK SPEED · ${String.format("%.2fx", dsp.speed)}"
                pitchLbl.text = "VOICE PITCH · ${if (dsp.pitchSemitones > 0) "+" else ""}${String.format("%.1f", dsp.pitchSemitones)} st"
                revLbl.text = "REVERB MIX · ${dsp.reverbMix}%"
                speedBar.progress = ((dsp.speed - 0.5f) * 100f).toInt().coerceIn(0, 150)
                pitchBar.progress = ((dsp.pitchSemitones + 12f) * 2f).toInt().coerceIn(0, 48)
                revBar.progress = dsp.reverbMix.coerceIn(0, 100)

                preampLbl.text = "MASTER PREAMP · ${if (dsp.preampDb > 0) "+" else ""}${String.format("%.1f", dsp.preampDb)} dB"
                preampBar.progress = ((dsp.preampDb + 12f) * 2f).toInt().coerceIn(0, 48)
                widthLbl.text = "STEREO WIDTH · ${dsp.stereoWidth}%"
                widthBar.progress = dsp.stereoWidth.coerceIn(0, 200)
                val balTxt = when {
                    kotlin.math.abs(dsp.stereoBalance) < 0.03f -> "CENTER"
                    dsp.stereoBalance < 0f -> "L ${(kotlin.math.abs(dsp.stereoBalance) * 100).roundToInt()}%"
                    else -> "R ${(dsp.stereoBalance * 100).roundToInt()}%"
                }
                balLbl.text = "STEREO BALANCE · $balTxt"
                balBar.progress = ((dsp.stereoBalance + 1f) * 20f).roundToInt().coerceIn(0, 40)

                subLbl.text = "SUB-BASS ENHANCER · ${dsp.subBassBoost}%"
                subBar.progress = dsp.subBassBoost.coerceIn(0, 100)
                vocAirLbl.text = "VOCAL PRESENCE & AIR · ${dsp.vocalPresence}%"
                vocAirBar.progress = dsp.vocalPresence.coerceIn(0, 100)
                tubeLbl.text = "TUBE WARMTH · ${dsp.tubeWarmth}%"
                tubeBar.progress = dsp.tubeWarmth.coerceIn(0, 100)
                compLbl.text = "COMPRESSOR PUNCH · ${dsp.compressorPunch}%"
                compBar.progress = dsp.compressorPunch.coerceIn(0, 100)

                cfStrLbl.text = "CROSSFEED STRENGTH · ${dsp.crossfeedStrength}%"
                cfStrBar.progress = (dsp.crossfeedStrength - 10).coerceIn(0, 90)
                vcStrLbl.text = "VOCAL CUT DEPTH · ${dsp.vocalCutStrength}%"
                vcStrBar.progress = (dsp.vocalCutStrength - 20).coerceIn(0, 80)
                lofiGritLbl.text = "LO-FI TAPE GRIT · ${dsp.lofiGrit}%"
                lofiGritBar.progress = (dsp.lofiGrit - 10).coerceIn(0, 90)
                orbitSpdLbl.text = "8D ORBIT SPEED · ${String.format("%.2f", dsp.orbitSpeed)} Hz"
                orbitSpdBar.progress = ((dsp.orbitSpeed - 0.05f) * 100f).roundToInt().coerceIn(0, 55)

                cfToggleSync(dsp.crossfeed)
                karaToggleSync(dsp.vocalReduction)
                lofiToggleSync(dsp.lofiCassette)
                orbitToggleSync(dsp.orbit8d)
                haasToggleSync(dsp.haasWidener)
                monoToggleSync(dsp.monoDownmix)

                tapeBtn.text = if (dsp.tapeLink) "Tape Pitch Link: ON" else "Tape Pitch Link: OFF"
                tapeBtn.setTextColor(if (dsp.tapeLink) Color.WHITE else theme.cText)
                tapeBtn.background = MobileUiKit.pillDrawable(ctx, if (dsp.tapeLink) theme.cAccent else theme.cInset, theme.cBorder, 999)

                for ((k, b) in vibeBtns) {
                    val act = dsp.vibe == k
                    b.setTextColor(if (act) Color.WHITE else theme.cText)
                    b.background = MobileUiKit.pillDrawable(ctx, if (act) theme.cAccent else theme.cInset, theme.cBorder, 999)
                }
                for ((k, b) in eqPresetBtns) {
                    val act = dsp.eqPreset == k
                    b.setTextColor(if (act) Color.WHITE else theme.cText)
                    b.background = MobileUiKit.pillDrawable(ctx, if (act) theme.cAccent else theme.cInset, theme.cBorder, 999)
                }
                val normAutoEq = ResonanceDspProcessor.normalizeProfileId(dsp.autoEqProfile)
                for ((id, b) in autoEqBtns) {
                    val act = normAutoEq == id
                    b.setTextColor(if (act) Color.WHITE else theme.cText)
                    b.background = MobileUiKit.pillDrawable(ctx, if (act) theme.cAccent else theme.cInset, theme.cBorder, 999)
                }
                val cf = featureStore.crossfadeSec
                for ((sec, b) in xfadeBtns) {
                    val act = cf == sec
                    b.setTextColor(if (act) Color.WHITE else theme.cText)
                    b.background = MobileUiKit.pillDrawable(ctx, if (act) theme.cAccent else theme.cInset, theme.cBorder, 999)
                }
                eqBandBars.forEachIndexed { idx, (lbl, sb) ->
                    val db = dsp.eqBands.getOrElse(idx) { 0 }
                    lbl.text = "${eqFreqLabels[idx]}  ${if (db > 0) "+" else ""}${db}dB"
                    sb.progress = (db + 12).coerceIn(0, 24)
                }
            }

            fun push() {
                onDspChanged(dsp)
                syncUi()
            }

            // Global Studio Rack Presets (Built-in + User Saved)
            col.addView(sectionLabel(ctx, theme, "STUDIO RACK PRESETS", topDp = 4))
            val quickScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val quickRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val quickSpecs = listOf(
                "Flat Ref" to dsp.copy(preampDb = 0f, stereoBalance = 0f, monoDownmix = false, stereoWidth = 100, haasWidener = false, subBassBoost = 0, vocalPresence = 0, tubeWarmth = 0, compressorPunch = 0, crossfeed = false, vocalReduction = false, lofiCassette = false, orbit8d = false, eqPreset = "flat", eqBands = IntArray(10)),
                "Vocal Air" to dsp.copy(stereoWidth = 112, subBassBoost = 12, vocalPresence = 58, tubeWarmth = 18, compressorPunch = 22, vocalReduction = false, eqPreset = "vocal", eqBands = intArrayOf(-2, -1, 0, 1, 3, 4, 5, 4, 2, 1)),
                "Club Sub" to dsp.copy(stereoWidth = 125, subBassBoost = 68, vocalPresence = 20, tubeWarmth = 16, compressorPunch = 48, vocalReduction = false, eqPreset = "bass", eqBands = intArrayOf(7, 6, 4, 2, 0, -1, -1, 0, 1, 2)),
                "Warm Vinyl" to dsp.copy(stereoWidth = 105, subBassBoost = 24, vocalPresence = 12, tubeWarmth = 64, compressorPunch = 25, crossfeed = true, crossfeedStrength = 45, vocalReduction = false, eqPreset = "warm", eqBands = intArrayOf(4, 4, 3, 2, 1, 0, -1, -2, -3, -3)),
                "Concert 3D" to dsp.copy(stereoWidth = 140, haasWidener = true, subBassBoost = 25, vocalPresence = 28, tubeWarmth = 15, compressorPunch = 20, reverbMix = 28, vocalReduction = false, eqPreset = "acoustic", eqBands = intArrayOf(2, 2, 1, 1, 2, 1, 2, 3, 3, 2))
            )
            for ((label, presetVal) in quickSpecs) {
                quickRow.addView(pillBtn(ctx, theme, label, false) {
                    dsp = presetVal.copy(eqBands = presetVal.eqBands.copyOf(), perTrackMemory = dsp.perTrackMemory)
                    push()
                    Toast.makeText(ctx, "Applied $label", Toast.LENGTH_SHORT).show()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(ctx, 6)
                    }
                })
            }
            quickScroll.addView(quickRow)
            col.addView(quickScroll)

            val userPresetsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val userPresetsScroll = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 6)
                }
            }
            userPresetsScroll.addView(userPresetsRow)
            fun rebuildUserPresets() {
                userPresetsRow.removeAllViews()
                val saved = featureStore.getDspPresets()
                userPresetsScroll.visibility = if (saved.isEmpty()) View.GONE else View.VISIBLE
                for (p in saved) {
                    userPresetsRow.addView(pillBtn(ctx, theme, "${p.name} ✕", false) {
                        dsp = p.settings.copy(eqBands = p.settings.eqBands.copyOf(), perTrackMemory = dsp.perTrackMemory)
                        push()
                        Toast.makeText(ctx, "Loaded ${p.name}", Toast.LENGTH_SHORT).show()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(ctx, 6)
                        }
                        setOnLongClickListener {
                            featureStore.deleteDspPreset(p.id)
                            rebuildUserPresets()
                            Toast.makeText(ctx, "Deleted preset ${p.name}", Toast.LENGTH_SHORT).show()
                            true
                        }
                    })
                }
            }
            col.addView(userPresetsScroll)
            rebuildUserPresets()

            val saveRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 6)
                }
            }
            val presetNameInput = EditText(ctx).apply {
                hint = "Save current rack as preset..."
                setHintTextColor(theme.cSub)
                setTextColor(theme.cText)
                textSize = 12.5f
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 10)
                setPadding(dp(ctx, 10), dp(ctx, 7), dp(ctx, 10), dp(ctx, 7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(ctx, 6) }
            }
            saveRow.addView(presetNameInput)
            saveRow.addView(pillBtn(ctx, theme, "Save", true) {
                val nm = presetNameInput.text.toString().trim()
                if (nm.isEmpty()) {
                    Toast.makeText(ctx, "Enter a preset name", Toast.LENGTH_SHORT).show()
                } else {
                    featureStore.saveDspPreset(nm, dsp)
                    presetNameInput.setText("")
                    rebuildUserPresets()
                    Toast.makeText(ctx, "Saved global preset: $nm", Toast.LENGTH_SHORT).show()
                }
            })
            col.addView(saveRow)

            // Tone Shapers & Master Stage
            col.addView(sectionLabel(ctx, theme, "TONE SHAPERS & MASTER STAGE"))
            subBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(subBassBoost = p); push() })
            vocAirBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(vocalPresence = p); push() })
            tubeBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(tubeWarmth = p); push() })
            compBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(compressorPunch = p); push() })
            widthBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(stereoWidth = p); push() })
            preampBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(preampDb = (p / 2f) - 12f); push() })
            balBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(stereoBalance = (p / 20f) - 1f); push() })

            col.addView(subLbl); col.addView(subBar)
            col.addView(vocAirLbl); col.addView(vocAirBar)
            col.addView(tubeLbl); col.addView(tubeBar)
            col.addView(compLbl); col.addView(compBar)
            col.addView(widthLbl); col.addView(widthBar)
            col.addView(preampLbl); col.addView(preampBar)
            col.addView(balLbl); col.addView(balBar)

            // Hardware Spatial & FX Switches with Real-Time Intensity Sliders
            col.addView(sectionLabel(ctx, theme, "SPATIAL & HARDWARE DSP FX"))
            val (cfRow, cfSync) = toggleRow(ctx, theme, "BS2B Crossfeed", "Gain-compensated natural speaker imaging", dsp.crossfeed) {
                dsp = dsp.copy(crossfeed = it); push()
            }
            cfToggleSync = cfSync
            cfStrBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(crossfeed = true, crossfeedStrength = p + 10); push() })

            val (karaRow, karaSync) = toggleRow(ctx, theme, "Karaoke Vocal Cut", "Bass-preserving M/S vocal attenuation", dsp.vocalReduction) {
                dsp = dsp.copy(vocalReduction = it); push()
            }
            karaToggleSync = karaSync
            vcStrBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(vocalReduction = true, vocalCutStrength = p + 20); push() })

            val (lofiRow, lofiSync) = toggleRow(ctx, theme, "Lo-Fi Cassette", "Tape bandlimit + wow/flutter + bit grit", dsp.lofiCassette) {
                dsp = dsp.copy(lofiCassette = it); push()
            }
            lofiToggleSync = lofiSync
            lofiGritBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(lofiCassette = true, lofiGrit = p + 10); push() })

            val (orbitRow, orbitSync) = toggleRow(ctx, theme, "8D Orbit", "360° equal-power rotating azimuth soundstage", dsp.orbit8d) {
                dsp = dsp.copy(orbit8d = it); push()
            }
            orbitToggleSync = orbitSync
            orbitSpdBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(orbit8d = true, orbitSpeed = 0.05f + p / 100f); push() })

            val (haasRow, haasSync) = toggleRow(ctx, theme, "Haas Spatial Widener", "12.5ms psychoacoustic stereo soundstage expansion", dsp.haasWidener) {
                dsp = dsp.copy(haasWidener = it); push()
            }
            haasToggleSync = haasSync

            val (monoRow, monoSync) = toggleRow(ctx, theme, "Mono Downmix", "Phase-accurate L+R mono summing", dsp.monoDownmix) {
                dsp = dsp.copy(monoDownmix = it); push()
            }
            monoToggleSync = monoSync

            val (memRow, _) = toggleRow(ctx, theme, "Per-Track Audio Memory", "Auto-save & restore DSP settings per song", featureStore.perTrackAudioMemory) {
                featureStore.perTrackAudioMemory = it
                dsp = dsp.copy(perTrackMemory = it)
                push()
            }
            col.addView(cfRow); col.addView(cfStrLbl); col.addView(cfStrBar)
            col.addView(karaRow); col.addView(vcStrLbl); col.addView(vcStrBar)
            col.addView(lofiRow); col.addView(lofiGritLbl); col.addView(lofiGritBar)
            col.addView(orbitRow); col.addView(orbitSpdLbl); col.addView(orbitSpdBar)
            col.addView(haasRow)
            col.addView(monoRow)
            col.addView(memRow)

            // Vibes & Speed/Pitch/Reverb
            col.addView(sectionLabel(ctx, theme, "SPEED, PITCH & REVERB"))
            val vibeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((k, lbl) in listOf("normal" to "Normal", "slowed" to "Slowed + Rev", "nightcore" to "Nightcore")) {
                val b = TextView(ctx).apply {
                    text = lbl
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(ctx, 13), dp(ctx, 7), dp(ctx, 13), dp(ctx, 7))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(ctx, 8)
                    }
                    setOnClickListener {
                        dsp = when (k) {
                            "slowed" -> dsp.copy(vibe = "slowed", speed = 0.85f, pitchSemitones = 0f, tapeLink = true, reverbMix = 50)
                            "nightcore" -> dsp.copy(vibe = "nightcore", speed = 1.22f, pitchSemitones = 0f, tapeLink = true, reverbMix = 0)
                            else -> dsp.copy(vibe = "normal", speed = 1.0f, pitchSemitones = 0f, tapeLink = false, reverbMix = 0)
                        }
                        push()
                    }
                }
                vibeBtns.add(k to b)
                vibeRow.addView(b)
            }
            col.addView(vibeRow)

            tapeBtn = TextView(ctx).apply {
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(ctx, 13), dp(ctx, 7), dp(ctx, 13), dp(ctx, 7))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 8)
                }
                setOnClickListener {
                    dsp = dsp.copy(tapeLink = !dsp.tapeLink, vibe = "custom")
                    push()
                }
            }
            col.addView(tapeBtn)

            speedBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(speed = 0.5f + p / 100f, vibe = "custom"); push() })
            pitchBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(pitchSemitones = (p / 2f) - 12f, vibe = "custom"); push() })
            revBar.setOnSeekBarChangeListener(simpleSeek { p -> dsp = dsp.copy(reverbMix = p, vibe = "custom"); push() })
            col.addView(speedLbl); col.addView(speedBar)
            col.addView(pitchLbl); col.addView(pitchBar)
            col.addView(revLbl); col.addView(revBar)

            // AutoEQ Headphone Profiles (26 curated profiles)
            col.addView(sectionLabel(ctx, theme, "AUTOEQ HEADPHONE CALIBRATION (BIQUAD IIR)"))
            val autoScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val autoRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (profile in ResonanceDspProcessor.AUTO_EQ_PROFILES) {
                val b = TextView(ctx).apply {
                    text = profile.name
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(ctx, 6)
                    }
                    setOnClickListener {
                        dsp = dsp.copy(autoEqProfile = profile.id)
                        push()
                    }
                }
                autoEqBtns.add(profile.id to b)
                autoRow.addView(b)
            }
            autoScroll.addView(autoRow)
            col.addView(autoScroll)

            // Crossfade
            col.addView(sectionLabel(ctx, theme, "SMOOTH CROSSFADE"))
            val xfRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (sec in listOf(0, 2, 4, 6)) {
                val b = TextView(ctx).apply {
                    text = if (sec == 0) "Off" else "${sec}s"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(ctx, 16), dp(ctx, 7), dp(ctx, 16), dp(ctx, 7))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(ctx, 8)
                    }
                    setOnClickListener {
                        featureStore.crossfadeSec = sec
                        syncUi()
                    }
                }
                xfadeBtns.add(sec to b)
                xfRow.addView(b)
            }
            col.addView(xfRow)

            // 10-Band Studio Parametric EQ
            col.addView(sectionLabel(ctx, theme, "10-BAND PARAMETRIC EQUALIZER"))
            val eqScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val eqRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val eqMap = listOf(
                "flat" to intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                "bass" to intArrayOf(7, 6, 4, 2, 0, -1, -1, 0, 1, 2),
                "vocal" to intArrayOf(-2, -1, 0, 1, 3, 4, 5, 4, 2, 1),
                "warm" to intArrayOf(4, 4, 3, 2, 1, 0, -1, -2, -3, -3),
                "bright" to intArrayOf(-1, -1, 0, 0, 1, 2, 4, 5, 6, 6),
                "electronic" to intArrayOf(6, 5, 2, 0, -1, 1, 3, 4, 5, 4),
                "acoustic" to intArrayOf(2, 2, 1, 1, 2, 1, 2, 3, 3, 2)
            )
            for ((name, bands) in eqMap) {
                val b = TextView(ctx).apply {
                    text = name.replaceFirstChar { it.uppercase() }
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(ctx, 13), dp(ctx, 7), dp(ctx, 13), dp(ctx, 7))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(ctx, 6)
                    }
                    setOnClickListener {
                        dsp = dsp.copy(eqPreset = name, eqBands = bands.copyOf())
                        push()
                    }
                }
                eqPresetBtns.add(name to b)
                eqRow.addView(b)
            }
            eqScroll.addView(eqRow)
            col.addView(eqScroll)

            for (i in 0 until 10) {
                val lbl = TextView(ctx).apply {
                    setTextColor(theme.cSub)
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setPadding(dp(ctx, 4), dp(ctx, 6), 0, dp(ctx, 2))
                }
                val sb = SeekBar(ctx).apply {
                    max = 24
                    MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder)
                    setOnSeekBarChangeListener(simpleSeek { p ->
                        val nextBands = dsp.eqBands.copyOf()
                        nextBands[i] = (p - 12).coerceIn(-12, 12)
                        dsp = dsp.copy(eqPreset = "custom", eqBands = nextBands)
                        push()
                    })
                }
                eqBandBars.add(lbl to sb)
                col.addView(lbl)
                col.addView(sb)
            }

            scroll.addView(col)
            rootCol.addView(scroll)
            syncUi()
        }
        expandDialog(dialog)
        dialog.show()
    }

    // ── 2. ATMOSPHERE DECK SHEET ──────────────────────────────────────────
    fun showAtmosphereDeckSheet(
        ctx: Context,
        theme: SheetTheme,
        engine: AtmosphereEngine,
        onChanged: () -> Unit
    ) {
        var st = engine.state
        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { col, _ ->
            val hdr = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 10))
            }
            hdr.addView(TextView(ctx).apply {
                text = "Atmosphere Deck"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val sliders = mutableListOf<Pair<TextView, SeekBar>>()
            lateinit var masterRefresh: (Boolean) -> Unit

            fun pushState(next: AtmosphereState) {
                st = next
                engine.updateState(next)
                onChanged()
            }

            hdr.addView(pillBtn(ctx, theme, "Silence", false) {
                val cleared = AtmosphereState(enabled = false)
                pushState(cleared)
                masterRefresh(false)
                sliders.forEach { (_, sb) -> sb.progress = 0 }
                val names = listOf("Rain", "Vinyl Crackle", "Brown Noise", "Fireplace", "Café")
                sliders.forEachIndexed { idx, (lbl, _) -> lbl.text = "${names[idx]} · 0%" }
            })
            col.addView(hdr)

            val (masterRow, refreshM) = toggleRow(
                ctx, theme,
                "Live Procedural Ambience",
                "Zero-CPU when idle · Plays behind music with screen off",
                st.enabled
            ) { en ->
                var next = st.copy(enabled = en)
                if (en && !next.hasAnyActiveLayer()) {
                    next = next.copy(rain = 0.35f, vinyl = 0.25f)
                    sliders.getOrNull(0)?.let { (l, s) -> s.progress = 35; l.text = "Rain · 35%" }
                    sliders.getOrNull(1)?.let { (l, s) -> s.progress = 25; l.text = "Vinyl Crackle · 25%" }
                }
                pushState(next)
            }
            masterRefresh = refreshM
            col.addView(masterRow)

            data class LayerDef(val name: String, val get: (AtmosphereState) -> Float, val set: (AtmosphereState, Float) -> AtmosphereState)
            val layers = listOf(
                LayerDef("Rain", { it.rain }, { s, v -> s.copy(rain = v, enabled = true) }),
                LayerDef("Vinyl Crackle", { it.vinyl }, { s, v -> s.copy(vinyl = v, enabled = true) }),
                LayerDef("Brown Noise", { it.brown }, { s, v -> s.copy(brown = v, enabled = true) }),
                LayerDef("Fireplace", { it.fireplace }, { s, v -> s.copy(fireplace = v, enabled = true) }),
                LayerDef("Café", { it.cafe }, { s, v -> s.copy(cafe = v, enabled = true) })
            )
            for (layer in layers) {
                val pct = (layer.get(st) * 100f).roundToInt().coerceIn(0, 100)
                val lbl = TextView(ctx).apply {
                    text = "${layer.name} · $pct%"
                    setTextColor(theme.cText)
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                    setPadding(dp(ctx, 4), dp(ctx, 12), 0, dp(ctx, 3))
                }
                val sb = SeekBar(ctx).apply {
                    max = 100
                    progress = pct
                    MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder)
                    setOnSeekBarChangeListener(simpleSeek { p ->
                        lbl.text = "${layer.name} · $p%"
                        val next = layer.set(st, p / 100f)
                        masterRefresh(next.enabled)
                        pushState(next)
                    })
                }
                sliders.add(lbl to sb)
                col.addView(lbl)
                col.addView(sb)
            }
        }
        expandDialog(dialog)
        dialog.show()
    }

    // ── 3. HOT CUES & HIGHLIGHTS REEL SHEET ───────────────────────────────
    fun showHotCuesSheet(
        ctx: Context,
        theme: SheetTheme,
        track: Track,
        currentPosSec: () -> Double,
        featureStore: FeatureStore,
        isReelActive: Boolean,
        onJumpTo: (Double) -> Unit,
        onToggleReel: () -> Unit,
        onCuesUpdated: () -> Unit
    ) {
        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { col, dlg ->
            col.addView(TextView(ctx).apply {
                text = "Hot Cues & Highlights"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
            })
            col.addView(TextView(ctx).apply {
                text = "${track.title} · Tap a pad to jump or pin the current timestamp."
                setTextColor(theme.cSub)
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(ctx, 3), 0, dp(ctx, 10))
            })

            val noteInput = EditText(ctx).apply {
                hint = "Optional cue label (e.g. Drop, Chorus, Solo)..."
                setHintTextColor(theme.cSub)
                setTextColor(theme.cText)
                textSize = 13.5f
                isSingleLine = true
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
            }
            col.addView(noteInput)

            val padsContainer = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 10)
                }
            }

            fun renderPads() {
                padsContainer.removeAllViews()
                val cueMap = featureStore.getHotCues(track.id).associateBy { it.pad }
                for (pad in 1..4) {
                    val cue = cueMap[pad]
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = MobileUiKit.cardDrawable(
                            ctx,
                            if (cue != null) MobileUiKit.withAlpha(Color.parseColor("#22D3EE"), if (theme.isLight) 28 else 24) else theme.cInset,
                            if (cue != null) Color.parseColor("#22D3EE") else theme.cBorder,
                            12
                        )
                        setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(ctx, 8)
                        }
                        MobileUiKit.attachSpringPress(this, 0.97f)
                        setOnClickListener {
                            if (cue != null) {
                                onJumpTo(cue.timeSec)
                                dlg.dismiss()
                            } else {
                                val t = currentPosSec()
                                featureStore.setHotCue(track.id, pad, t, noteInput.text.toString())
                                noteInput.setText("")
                                onCuesUpdated()
                                renderPads()
                                Toast.makeText(ctx, "Pinned Cue $pad at ${fmtSec(t)}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    val padBadge = TextView(ctx).apply {
                        text = "C$pad"
                        setTextColor(if (cue != null) Color.parseColor("#0B1116") else theme.cSub)
                        textSize = 12f
                        typeface = Typeface.MONOSPACE
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        background = MobileUiKit.pillDrawable(
                            ctx,
                            if (cue != null) Color.parseColor("#22D3EE") else theme.cPanel,
                            theme.cBorder,
                            8
                        )
                        layoutParams = LinearLayout.LayoutParams(dp(ctx, 38), dp(ctx, 32))
                    }
                    row.addView(padBadge)

                    val meta = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(ctx, 12)
                            marginEnd = dp(ctx, 8)
                        }
                    }
                    meta.addView(TextView(ctx).apply {
                        text = if (cue != null) {
                            "${fmtSec(cue.timeSec)}${if (cue.note.isNotBlank()) " · ${cue.note}" else ""}"
                        } else "Empty Pad $pad"
                        setTextColor(theme.cText)
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    meta.addView(TextView(ctx).apply {
                        text = if (cue != null) "Tap pad to jump here" else "Tap pad to pin ${fmtSec(currentPosSec())}"
                        setTextColor(theme.cSub)
                        textSize = 11.5f
                    })
                    row.addView(meta)

                    row.addView(pillBtn(ctx, theme, "Pin Now", false) {
                        val t = currentPosSec()
                        featureStore.setHotCue(track.id, pad, t, noteInput.text.toString())
                        noteInput.setText("")
                        onCuesUpdated()
                        renderPads()
                        Toast.makeText(ctx, "Updated Cue $pad -> ${fmtSec(t)}", Toast.LENGTH_SHORT).show()
                    })

                    if (cue != null) {
                        row.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(dp(ctx, 6), 1) })
                        row.addView(MobileUiKit.iconView(ctx, MobileUiKit.Icon.CLOSE, 17, theme.cSub, 6).apply {
                            background = MobileUiKit.pillDrawable(ctx, Color.TRANSPARENT)
                            setOnClickListener {
                                featureStore.clearHotCue(track.id, pad)
                                onCuesUpdated()
                                renderPads()
                            }
                        })
                    }

                    padsContainer.addView(row)
                }
            }
            renderPads()
            col.addView(padsContainer)

            // Highlights Reel button
            val reelBtn = TextView(ctx).apply {
                text = if (isReelActive) "Stop Highlights Reel (20s/track)" else "Start Highlights Reel (20s/track)"
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = MobileUiKit.pillDrawable(
                    ctx,
                    if (isReelActive) Color.parseColor("#DC2626") else theme.cAccent,
                    Color.TRANSPARENT,
                    14
                )
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 8)
                }
                MobileUiKit.attachSpringPress(this, 0.96f)
                setOnClickListener {
                    onToggleReel()
                    dlg.dismiss()
                }
            }
            col.addView(reelBtn)
        }
        expandDialog(dialog)
        dialog.show()
    }

    // ── 4. RESONANCE LINK SHEET (WIN <-> ANDROID) ─────────────────────────
    fun showResonanceLinkSheet(
        ctx: Context,
        scope: LifecycleCoroutineScope,
        theme: SheetTheme,
        localStore: LocalStore,
        featureStore: FeatureStore,
        currentTrack: () -> Track?,
        currentPosSec: () -> Double,
        queue: () -> List<Track>,
        queueIndex: () -> Int,
        dsp: () -> AudioDspSettings,
        onPullFromPcSuccess: (PcHandoffResult) -> Unit,
        onSendToPcSuccess: () -> Unit,
        onLibrarySynced: () -> Unit
    ) {
        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { rootCol, dlg ->
            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.78f).toInt()
            val scroll = ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

            col.addView(TextView(ctx).apply {
                text = "Resonance Link"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
            })
            col.addView(TextView(ctx).apply {
                text = "Connect to Resonance on your Windows PC over Wi-Fi LAN for live remote control, seamless handoff, and two-way sync."
                setTextColor(theme.cSub)
                textSize = 12.5f
                setPadding(0, dp(ctx, 3), 0, dp(ctx, 10))
            })

            val hostRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val hostInput = EditText(ctx).apply {
                hint = "192.168.1.5:3000"
                setHintTextColor(theme.cSub)
                setTextColor(theme.cText)
                textSize = 14f
                isSingleLine = true
                setText(featureStore.linkHost)
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(ctx, 8)
                }
            }
            val statusCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 10)
                }
            }
            val statusBadge = TextView(ctx).apply {
                text = if (featureStore.linkHost.isBlank()) "● NOT CONNECTED" else "● CHECKING PC..."
                setTextColor(theme.cSub)
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTypeface(typeface, Typeface.BOLD)
            }
            val pcTrackLabel = TextView(ctx).apply {
                text = "Enter your PC's LAN IP:Port and tap Connect."
                setTextColor(theme.cText)
                textSize = 13.5f
                setPadding(0, dp(ctx, 4), 0, 0)
            }
            statusCard.addView(statusBadge)
            statusCard.addView(pcTrackLabel)

            var lastStatus: PcLinkStatus? = null
            lateinit var pcVolBar: SeekBar
            lateinit var pcVolLabel: TextView

            fun refreshPc() {
                val host = hostInput.text.toString().trim()
                featureStore.linkHost = host
                if (host.isBlank()) {
                    statusBadge.text = "● ENTER PC IP:PORT"
                    statusBadge.setTextColor(theme.cSub)
                    return
                }
                statusBadge.text = "● CONNECTING..."
                statusBadge.setTextColor(theme.cAccent)
                scope.launch {
                    val st = ResonanceLinkClient.fetchStatus(host)
                    lastStatus = st
                    if (st.connected) {
                        statusBadge.text = "● CONNECTED · ${if (st.playing) "PLAYING" else "PAUSED"} · VOL ${st.volume}%"
                        statusBadge.setTextColor(theme.cGreen)
                        pcTrackLabel.text = st.track?.let {
                            "${it.title} — ${it.uploader} (${fmtSec(st.positionSec)} / ${fmtSec(st.durationSec)})"
                        } ?: "Connected — PC is idle"
                        pcVolBar.progress = st.volume
                        pcVolLabel.text = "PC VOLUME · ${st.volume}%"
                    } else {
                        statusBadge.text = "● OFFLINE"
                        statusBadge.setTextColor(Color.parseColor("#EF4444"))
                        pcTrackLabel.text = st.error ?: "Could not reach PC"
                    }
                }
            }

            hostRow.addView(hostInput)
            hostRow.addView(pillBtn(ctx, theme, "Connect", true) { refreshPc() })
            col.addView(hostRow)
            col.addView(statusCard)

            // Live PC Remote Controls
            col.addView(sectionLabel(ctx, theme, "LIVE PC REMOTE"))
            val remoteRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            fun remoteCmd(path: String, body: String? = null) {
                val host = hostInput.text.toString().trim()
                if (host.isBlank()) return
                scope.launch {
                    ResonanceLinkClient.sendRemoteCommand(host, path, body)
                    refreshPc()
                }
            }
            var skipping = false
            fun remoteSkip(delta: Int) {
                if (skipping) return
                val host = hostInput.text.toString().trim()
                if (host.isBlank()) return
                skipping = true
                scope.launch {
                    try {
                        ResonanceLinkClient.skipOnPc(host, delta)
                        delay(180)
                        refreshPc()
                    } finally {
                        skipping = false
                    }
                }
            }
            val remoteButtons = listOf(
                "Prev" to { remoteSkip(-1) },
                "-10s" to {
                    val pos = max(0.0, (lastStatus?.positionSec ?: 0.0) - 10.0)
                    remoteCmd("/api/seek", """{"position":$pos}""")
                },
                "Pause" to { remoteCmd("/api/pause") },
                "Play" to { remoteCmd("/api/resume") },
                "+10s" to {
                    val pos = (lastStatus?.positionSec ?: 0.0) + 10.0
                    remoteCmd("/api/seek", """{"position":$pos}""")
                },
                "Next" to { remoteSkip(1) }
            )
            for ((lbl, fn) in remoteButtons) {
                remoteRow.addView(pillBtn(ctx, theme, lbl, false) { fn() }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(ctx, 6)
                    }
                })
            }
            col.addView(HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(remoteRow)
            })

            pcVolLabel = TextView(ctx).apply {
                text = "PC VOLUME · 80%"
                setTextColor(theme.cSub)
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setPadding(dp(ctx, 4), dp(ctx, 10), 0, dp(ctx, 2))
            }
            pcVolBar = SeekBar(ctx).apply {
                max = 100
                progress = 80
                MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) pcVolLabel.text = "PC VOLUME · $p%"
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        val v = sb?.progress ?: 80
                        remoteCmd("/api/volume", """{"level":$v}""")
                    }
                })
            }
            col.addView(pcVolLabel)
            col.addView(pcVolBar)

            // Handoff & Two-Way Sync Actions
            col.addView(sectionLabel(ctx, theme, "HANDOFF & LIBRARY SYNC"))
            val handoffRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val pullBtn = TextView(ctx).apply {
                text = "Pull from PC"
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = MobileUiKit.pillDrawable(ctx, theme.cAccent, Color.TRANSPARENT, 12)
                setPadding(dp(ctx, 12), dp(ctx, 11), dp(ctx, 12), dp(ctx, 11))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(ctx, 8)
                }
                MobileUiKit.attachSpringPress(this, 0.96f)
                setOnClickListener {
                    val host = hostInput.text.toString().trim()
                    featureStore.linkHost = host
                    scope.launch {
                        val res = ResonanceLinkClient.pullFromPc(host)
                        if (res.ok && res.track != null) {
                            onPullFromPcSuccess(res)
                            dlg.dismiss()
                        } else {
                            Toast.makeText(ctx, res.error ?: "Pull failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            val sendBtn = TextView(ctx).apply {
                text = "Send to PC"
                setTextColor(theme.cText)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = MobileUiKit.pillDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 12), dp(ctx, 11), dp(ctx, 12), dp(ctx, 11))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                MobileUiKit.attachSpringPress(this, 0.96f)
                setOnClickListener {
                    val tr = currentTrack()
                    if (tr == null) {
                        Toast.makeText(ctx, "No track playing on phone", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (tr.source == "local") {
                        Toast.makeText(ctx, "Local phone files cannot be sent to PC", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val host = hostInput.text.toString().trim()
                    featureStore.linkHost = host
                    scope.launch {
                        val ok = ResonanceLinkClient.sendToPc(host, tr, currentPosSec(), queue(), queueIndex(), dsp())
                        if (ok) {
                            onSendToPcSuccess()
                            dlg.dismiss()
                        } else {
                            Toast.makeText(ctx, "Failed to hand off to PC", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            handoffRow.addView(pullBtn)
            handoffRow.addView(sendBtn)
            col.addView(handoffRow)

            val syncBtn = TextView(ctx).apply {
                text = "Two-Way Library Sync (Playlists, Favs, Cues, Sonic)"
                setTextColor(theme.cText)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cAccent, 12)
                setPadding(dp(ctx, 14), dp(ctx, 11), dp(ctx, 14), dp(ctx, 11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 10)
                    bottomMargin = dp(ctx, 8)
                }
                MobileUiKit.attachSpringPress(this, 0.97f)
                setOnClickListener {
                    val host = hostInput.text.toString().trim()
                    featureStore.linkHost = host
                    text = "Syncing with PC..."
                    isEnabled = false
                    scope.launch {
                        val res = ResonanceLinkClient.syncLibrary(host, localStore, featureStore)
                        Toast.makeText(ctx, res.message, Toast.LENGTH_LONG).show()
                        text = "Two-Way Library Sync (Playlists, Favs, Cues, Sonic)"
                        isEnabled = true
                        if (res.ok) onLibrarySynced()
                    }
                }
            }
            col.addView(syncBtn)

            scroll.addView(col)
            rootCol.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                // keep nicely bounded
            })
            if (featureStore.linkHost.isNotBlank()) refreshPc()
            // Avoid unused variable warning for maxH
            if (maxH > 0) scroll.isFillViewport = true
        }
        expandDialog(dialog)
        dialog.show()
    }

    // ── 5. LINER NOTES / SONG LORE SHEET ──────────────────────────────────
    fun showLinerNotesSheet(
        ctx: Context,
        scope: LifecycleCoroutineScope,
        theme: SheetTheme,
        track: Track,
        featureStore: FeatureStore
    ) {
        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { col, _ ->
            col.addView(TextView(ctx).apply {
                text = "Liner Notes & Song Lore"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
            })
            col.addView(TextView(ctx).apply {
                text = "${track.title} — ${track.uploader}"
                setTextColor(theme.cSub)
                textSize = 12.5f
                setPadding(0, dp(ctx, 3), 0, dp(ctx, 12))
            })

            val bodyHolder = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            fun loadNotes(force: Boolean) {
                bodyHolder.removeAllViews()
                bodyHolder.addView(TextView(ctx).apply {
                    text = "Querying MusicBrainz & Wikipedia..."
                    setTextColor(theme.cSub)
                    textSize = 13.5f
                    setPadding(0, dp(ctx, 16), 0, dp(ctx, 20))
                })
                scope.launch {
                    val notes = LinerNotesClient.fetchLinerNotes(track, featureStore, forceRefresh = force)
                    bodyHolder.removeAllViews()

                    val artistLine = if (notes.artistEn.isNotBlank() && !notes.artistEn.equals(notes.artist, true)) {
                        "${notes.artist} · ${notes.artistEn}"
                    } else notes.artist
                    if (notes.title.isNotBlank()) {
                        bodyHolder.addView(TextView(ctx).apply {
                            text = "${notes.title} — $artistLine"
                            setTextColor(theme.cText)
                            textSize = 14f
                            setTypeface(null, Typeface.BOLD)
                            setPadding(0, 0, 0, dp(ctx, 8))
                        })
                    }

                    val metaLine = buildList {
                        if (notes.album.isNotBlank()) add("Album: ${notes.album}")
                        if (notes.releaseYear.isNotBlank()) add("Year: ${notes.releaseYear}")
                        if (notes.label.isNotBlank()) add("Label: ${notes.label}")
                    }.joinToString("  ·  ")

                    if (metaLine.isNotBlank()) {
                        bodyHolder.addView(TextView(ctx).apply {
                            text = metaLine
                            setTextColor(theme.cAccent)
                            textSize = 12.5f
                            setTypeface(null, Typeface.BOLD)
                            background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 10)
                            setPadding(dp(ctx, 12), dp(ctx, 9), dp(ctx, 12), dp(ctx, 9))
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(ctx, 10)
                            }
                        })
                    }

                    if (notes.tags.isNotEmpty()) {
                        val tagScroll = HorizontalScrollView(ctx).apply {
                            isHorizontalScrollBarEnabled = false
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(ctx, 10)
                            }
                        }
                        val tagRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                        for (t in notes.tags) {
                            tagRow.addView(TextView(ctx).apply {
                                text = "#$t"
                                setTextColor(theme.cText)
                                textSize = 11.5f
                                typeface = Typeface.MONOSPACE
                                background = MobileUiKit.pillDrawable(ctx, theme.cInset, theme.cBorder, 999)
                                setPadding(dp(ctx, 11), dp(ctx, 5), dp(ctx, 11), dp(ctx, 5))
                                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    marginEnd = dp(ctx, 6)
                                }
                            })
                        }
                        tagScroll.addView(tagRow)
                        bodyHolder.addView(tagScroll)
                    }

                    val scopeHdr = when (notes.summaryScope) {
                        "track" -> "ABOUT THIS TRACK"
                        "artist" -> "ABOUT THE ARTIST"
                        "album" -> "ABOUT THE ALBUM"
                        else -> "BACKGROUND & NOTES"
                    }
                    bodyHolder.addView(sectionLabel(ctx, theme, scopeHdr, topDp = 4))

                    val sumScroll = ScrollView(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            (ctx.resources.displayMetrics.heightPixels * 0.32f).toInt()
                        )
                    }
                    sumScroll.addView(TextView(ctx).apply {
                        text = notes.summary
                        setTextColor(theme.cText)
                        textSize = 14f
                        setLineSpacing(dp(ctx, 4).toFloat(), 1.12f)
                    })
                    bodyHolder.addView(sumScroll)

                    val footRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(ctx, 10), 0, dp(ctx, 4))
                    }
                    footRow.addView(TextView(ctx).apply {
                        text = "Source: ${notes.source}"
                        setTextColor(theme.cSub)
                        textSize = 11f
                        typeface = Typeface.MONOSPACE
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    footRow.addView(pillBtn(ctx, theme, "Refresh", false) { loadNotes(true) })
                    bodyHolder.addView(footRow)
                }
            }
            col.addView(bodyHolder)
            loadNotes(false)
        }
        expandDialog(dialog)
        dialog.show()
    }

    // ── 6. INTEGRATIONS & SETTINGS SHEET ──────────────────────────────────
    fun showIntegrationsSettingsSheet(
        ctx: Context,
        scope: LifecycleCoroutineScope,
        theme: SheetTheme,
        featureStore: FeatureStore,
        onOpenLinkSheet: () -> Unit,
        onOpenGeminiKeySheet: () -> Unit,
        onSettingsChanged: () -> Unit
    ) {
        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { rootCol, dlg ->
            val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

            col.addView(TextView(ctx).apply {
                text = "Studio Hub & Settings"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(ctx, 4), 0, 0, dp(ctx, 8))
            })

            // Quick jump to Resonance Link
            col.addView(MobileUiKit.sheetActionRow(
                ctx, MobileUiKit.Icon.LINK, "Resonance Link (Win ↔ Android)",
                featureStore.linkHost.ifBlank { "Connect PC over LAN for remote, handoff & sync" },
                theme.cText, theme.cSub, theme.cAccent
            ) {
                dlg.dismiss()
                onOpenLinkSheet()
            })

            // Toggles
            col.addView(sectionLabel(ctx, theme, "PLAYBACK AUTOMATION"))
            val (sbRow, _) = toggleRow(
                ctx, theme,
                "SponsorBlock Auto-Skip",
                "Automatically skip non-music intros, outros & skits",
                featureStore.sponsorBlockEnabled
            ) {
                featureStore.sponsorBlockEnabled = it
                onSettingsChanged()
            }
            val (vdRow, _) = toggleRow(
                ctx, theme,
                "Vault Digger Anti-Repeat Shuffle",
                "Avoid back-to-back artists & surface forgotten tracks",
                featureStore.vaultDiggerShuffle
            ) {
                featureStore.vaultDiggerShuffle = it
                onSettingsChanged()
            }
            val (memRow, _) = toggleRow(
                ctx, theme,
                "Per-Track Audio Memory",
                "Remember speed, pitch, AutoEQ & FX per song",
                featureStore.perTrackAudioMemory
            ) {
                featureStore.perTrackAudioMemory = it
                onSettingsChanged()
            }
            col.addView(sbRow)
            col.addView(vdRow)
            col.addView(memRow)

            // ListenBrainz Scrobbling
            col.addView(sectionLabel(ctx, theme, "LISTENBRAINZ SCROBBLING (FREE & OPEN)"))
            val lbInput = EditText(ctx).apply {
                hint = "Paste ListenBrainz user token..."
                setHintTextColor(theme.cSub)
                setTextColor(theme.cText)
                textSize = 13.5f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(featureStore.listenBrainzToken)
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
            }
            col.addView(lbInput)

            val lbStatus = TextView(ctx).apply {
                text = if (featureStore.listenBrainzToken.isNotBlank()) "Token saved · Scrobbles playing_now & completed listens" else "Optional · Get a free token at listenbrainz.org/settings"
                setTextColor(theme.cSub)
                textSize = 11.5f
                setPadding(dp(ctx, 4), dp(ctx, 6), dp(ctx, 4), dp(ctx, 6))
            }
            col.addView(lbStatus)

            val lbBtnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            lbBtnRow.addView(pillBtn(ctx, theme, "Clear", false) {
                lbInput.setText("")
                featureStore.listenBrainzToken = ""
                lbStatus.text = "ListenBrainz token cleared"
                lbStatus.setTextColor(theme.cSub)
            })
            lbBtnRow.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(dp(ctx, 8), 1) })
            lbBtnRow.addView(pillBtn(ctx, theme, "Save & Verify", true) {
                val tok = lbInput.text.toString().trim()
                featureStore.listenBrainzToken = tok
                if (tok.isEmpty()) {
                    lbStatus.text = "Token cleared"
                    return@pillBtn
                }
                lbStatus.text = "Verifying token..."
                lbStatus.setTextColor(theme.cAccent)
                scope.launch {
                    val res = ListenBrainzClient.validateToken(tok)
                    if (res.valid) {
                        lbStatus.text = "● Connected as ${res.userName}"
                        lbStatus.setTextColor(theme.cGreen)
                    } else {
                        lbStatus.text = "● Invalid token (${res.message})"
                        lbStatus.setTextColor(Color.parseColor("#EF4444"))
                    }
                }
            })
            col.addView(lbBtnRow)

            // Offline Cache Management
            col.addView(sectionLabel(ctx, theme, "OFFLINE AUDIO CACHE"))
            val (cnt, bytes) = LocalLibraryManager.getOfflineCacheStats(ctx)
            val mb = String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            val cacheRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
            }
            val cacheLabel = TextView(ctx).apply {
                text = "$cnt cached ${if (cnt == 1) "song" else "songs"} · $mb"
                setTextColor(theme.cText)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            cacheRow.addView(cacheLabel)
            cacheRow.addView(pillBtn(ctx, theme, "Clear Cache", false) {
                val deleted = LocalLibraryManager.clearOfflineCache(ctx)
                cacheLabel.text = "0 cached songs · 0.0 MB"
                Toast.makeText(ctx, "Cleared $deleted cached file(s)", Toast.LENGTH_SHORT).show()
                onSettingsChanged()
            })
            col.addView(cacheRow)

            // Optional Gemini Key link
            col.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(ctx, 8)) })
            col.addView(MobileUiKit.sheetActionRow(
                ctx, MobileUiKit.Icon.KEY, "Gemini AI Curator Key (Optional)",
                "Configure API key for AI chat recommendations",
                theme.cText, theme.cSub, theme.cSub
            ) {
                dlg.dismiss()
                onOpenGeminiKeySheet()
            })

            scroll.addView(col)
            rootCol.addView(scroll)
        }
        expandDialog(dialog)
        dialog.show()
    }

    // ── 7. STUDIO LYRIC CARD CREATOR SHEET ────────────────────────────────
    fun showLyricCardSheet(
        ctx: Context,
        scope: LifecycleCoroutineScope,
        theme: SheetTheme,
        track: Track,
        lyrics: LyricsResult?,
        palette: AlbumPalette,
        includeRomanization: Boolean,
        bpm: Int
    ) {
        val rawLines = lyrics?.lines?.map { it.text.trim() }?.filter { it.isNotEmpty() }.orEmpty()

        val selectedIndices = linkedSetOf<Int>()
        if (rawLines.isNotEmpty()) selectedIndices.add(0)
        if (rawLines.size > 1) selectedIndices.add(1)
        var cardCfg = LyricCardConfig(includeRomanization = includeRomanization)
        var previewBmp: Bitmap? = null
        var previewImgRef: ImageView? = null
        var artBmp: Bitmap? = ImageLoader.getCachedBitmap(track.thumbnail)
        val romMap = mutableMapOf<String, String>()

        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { rootCol, dlg ->
            val hdr = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 8))
            }
            hdr.addView(TextView(ctx).apply {
                text = "Studio Lyric Card"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            lateinit var previewImg: ImageView
            lateinit var countLabel: TextView

            fun rebuildPreview() {
                val chosen = selectedIndices.sorted().mapNotNull { rawLines.getOrNull(it) }.take(6)
                countLabel.text = when {
                    cardCfg.customQuoteText.isNotBlank() ->
                        "Custom quote · ${cardCfg.aspectRatio} · ${cardCfg.themeId.uppercase()}"
                    rawLines.isNotEmpty() ->
                        "Selected ${chosen.size}/6 lines · ${cardCfg.aspectRatio} · ${cardCfg.themeId.uppercase()}"
                    else ->
                        "No lyrics loaded — enter a custom quote below (${cardCfg.aspectRatio})"
                }
                val bmp = LyricCardRenderer.renderCard(
                    track = track,
                    selectedLines = chosen,
                    palette = palette,
                    artBitmap = artBmp,
                    config = cardCfg,
                    romanizedMap = romMap,
                    bpm = bpm
                )
                val old = previewBmp
                previewBmp = bmp
                previewImg.setImageBitmap(bmp)
                if (old != null && old != bmp && !old.isRecycled) {
                    old.recycle()
                }
            }

            fun ensureOnlineRom() {
                if (!cardCfg.includeRomanization || rawLines.isEmpty()) return
                val cacheKey = "${track.id}::${rawLines.size}"
                val cached = Romanizer.getCachedOnline(cacheKey, rawLines.size)
                if (cached != null) {
                    for (i in rawLines.indices) if (cached[i].isNotBlank()) romMap[rawLines[i]] = cached[i]
                    rebuildPreview()
                    return
                }
                scope.launch {
                    val fetched = Romanizer.romanizeLinesOnline(rawLines, cacheKey)
                    if (!dlg.isShowing) return@launch
                    for (i in rawLines.indices) {
                        val r = fetched.getOrNull(i).orEmpty()
                        if (r.isNotBlank()) romMap[rawLines[i]] = r
                    }
                    rebuildPreview()
                }
            }

            rootCol.addView(hdr)

            // Responsive Preview Image (prevents clipping on compact screens)
            val screenH = ctx.resources.displayMetrics.heightPixels
            val prevH = (screenH * 0.24f).toInt().coerceIn(dp(ctx, 152), dp(ctx, 212))
            val prevW = (prevH * 0.82f).toInt()
            val prevWrap = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            previewImg = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(prevW, prevH)
                MobileUiKit.applyRoundedOutline(this, 12)
            }
            previewImgRef = previewImg
            prevWrap.addView(previewImg)
            rootCol.addView(prevWrap)

            countLabel = TextView(ctx).apply {
                setTextColor(theme.cSub)
                textSize = 11f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(0, dp(ctx, 6), 0, dp(ctx, 8))
            }
            rootCol.addView(countLabel)

            // Clean Desktop-Parity Segmented Tabs: Content | Style | Elements
            var activeTab = 0 // 0 = Content, 1 = Style, 2 = Elements
            val tabBar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                background = MobileUiKit.pillDrawable(ctx, theme.cInset, theme.cBorder, 12)
                setPadding(dp(ctx, 3), dp(ctx, 3), dp(ctx, 3), dp(ctx, 3))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(ctx, 8)
                }
            }

            val ctrlScroll = ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                isNestedScrollingEnabled = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (screenH * 0.39f).toInt().coerceIn(dp(ctx, 215), dp(ctx, 370))
                )
            }
            val ctrlCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, dp(ctx, 10))
            }

            val contentPanel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val stylePanel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            val elementsPanel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            val tabPanels = listOf(contentPanel, stylePanel, elementsPanel)
            val tabLabels = listOf("Content", "Style", "Elements")
            val tabButtons = mutableListOf<TextView>()

            fun syncTabs() {
                tabButtons.forEachIndexed { idx, tv ->
                    val act = idx == activeTab
                    tv.setTextColor(if (act) Color.WHITE else theme.cSub)
                    tv.background = if (act) {
                        MobileUiKit.pillDrawable(ctx, theme.cAccent, Color.TRANSPARENT, 9)
                    } else null
                }
                tabPanels.forEachIndexed { idx, panel ->
                    panel.visibility = if (idx == activeTab) View.VISIBLE else View.GONE
                }
                ctrlScroll.scrollTo(0, 0)
            }

            tabLabels.forEachIndexed { idx, lbl ->
                val btn = TextView(ctx).apply {
                    text = lbl
                    textSize = 12.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    MobileUiKit.attachSpringPress(this, 0.96f)
                    setOnClickListener {
                        if (activeTab != idx) {
                            activeTab = idx
                            syncTabs()
                        }
                    }
                }
                tabButtons.add(btn)
                tabBar.addView(btn)
            }
            rootCol.addView(tabBar)

            fun makeChipRow(items: List<Pair<String, String>>, current: () -> String, onPick: (String) -> Unit): View {
                val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                val btns = mutableListOf<Pair<String, TextView>>()
                fun sync() {
                    val cur = current()
                    for ((k, tv) in btns) {
                        val act = k == cur
                        tv.setTextColor(if (act) Color.WHITE else theme.cText)
                        tv.background = MobileUiKit.pillDrawable(ctx, if (act) theme.cAccent else theme.cInset, theme.cBorder, 999)
                    }
                }
                for ((k, lbl) in items) {
                    val tv = TextView(ctx).apply {
                        text = lbl
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(ctx, 6)
                        }
                        setOnClickListener {
                            onPick(k)
                            sync()
                            rebuildPreview()
                        }
                    }
                    btns.add(k to tv)
                    row.addView(tv)
                }
                sync()
                hs.addView(row)
                return hs
            }

            // ── TAB 1: CONTENT (Lyric Line Picker immediately accessible right under preview!) ──
            if (rawLines.isNotEmpty()) {
                val pickerHdr = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(ctx, 4), dp(ctx, 2), dp(ctx, 4), dp(ctx, 6))
                }
                pickerHdr.addView(TextView(ctx).apply {
                    text = "SELECT UP TO 6 LYRIC LINES"
                    setTextColor(theme.cSub)
                    textSize = 10.5f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                    letterSpacing = 0.08f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                val pickerCountBadge = TextView(ctx).apply {
                    text = "${selectedIndices.size}/6"
                    setTextColor(theme.cAccent)
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                }
                pickerHdr.addView(pickerCountBadge)
                contentPanel.addView(pickerHdr)

                val lineViews = mutableListOf<TextView>()
                fun syncLineStyles() {
                    val ordered = selectedIndices.sorted()
                    pickerCountBadge.text = "${selectedIndices.size}/6"
                    lineViews.forEachIndexed { idx, tv ->
                        val selPos = ordered.indexOf(idx)
                        val sel = selPos >= 0
                        tv.text = if (sel) "${selPos + 1}.  ${rawLines[idx]}" else rawLines[idx]
                        tv.setTextColor(if (sel) Color.WHITE else theme.cText)
                        tv.background = MobileUiKit.cardDrawable(
                            ctx,
                            if (sel) theme.cAccent else theme.cInset,
                            if (sel) Color.TRANSPARENT else theme.cBorder,
                            10
                        )
                    }
                }
                rawLines.forEachIndexed { idx, line ->
                    val tv = TextView(ctx).apply {
                        text = line
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setPadding(dp(ctx, 12), dp(ctx, 9), dp(ctx, 12), dp(ctx, 9))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(ctx, 6)
                        }
                        setOnClickListener {
                            if (selectedIndices.contains(idx)) {
                                if (selectedIndices.size > 1) selectedIndices.remove(idx)
                            } else {
                                if (selectedIndices.size >= 6) {
                                    Toast.makeText(ctx, "Max 6 lines per card", Toast.LENGTH_SHORT).show()
                                    return@setOnClickListener
                                }
                                selectedIndices.add(idx)
                            }
                            syncLineStyles()
                            rebuildPreview()
                        }
                    }
                    lineViews.add(tv)
                    contentPanel.addView(tv)
                }
                syncLineStyles()
            } else {
                contentPanel.addView(TextView(ctx).apply {
                    text = "No lyrics loaded for this track yet — type a custom quote below."
                    setTextColor(theme.cSub)
                    textSize = 12.5f
                    background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 10)
                    setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(ctx, 4)
                    }
                })
            }

            // Custom Quote Override & Signature Note
            contentPanel.addView(sectionLabel(ctx, theme, "CUSTOM QUOTE & SIGNATURE NOTE", topDp = 10))
            val customQuoteEdit = EditText(ctx).apply {
                hint = "Optional custom quote (overrides selected lines)..."
                setHintTextColor(theme.cSub); setTextColor(theme.cText); textSize = 12.5f
                minLines = 2
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 10)
                setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) {
                        cardCfg = cardCfg.copy(customQuoteText = s?.toString().orEmpty())
                        rebuildPreview()
                    }
                })
            }
            val customNoteEdit = EditText(ctx).apply {
                hint = "Optional footer note (e.g. @handle)..."
                setHintTextColor(theme.cSub); setTextColor(theme.cText); textSize = 12.5f
                background = MobileUiKit.cardDrawable(ctx, theme.cInset, theme.cBorder, 10)
                setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 6) }
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) {
                        cardCfg = cardCfg.copy(customNote = s?.toString().orEmpty().take(44))
                        rebuildPreview()
                    }
                })
            }
            contentPanel.addView(customQuoteEdit)
            contentPanel.addView(customNoteEdit)

            // ── TAB 2: STYLE (Aspect Ratio, 8 Themes, Accent Color, Font/Align, Font Size) ──
            stylePanel.addView(sectionLabel(ctx, theme, "ASPECT RATIO", topDp = 2))
            stylePanel.addView(makeChipRow(
                listOf("4:5" to "4:5 Portrait", "1:1" to "1:1 Square", "9:16" to "9:16 Story"),
                { cardCfg.aspectRatio }
            ) { cardCfg = cardCfg.copy(aspectRatio = it) })

            stylePanel.addView(sectionLabel(ctx, theme, "THEME & BACKGROUND", topDp = 12))
            stylePanel.addView(makeChipRow(
                listOf(
                    "obsidian" to "Obsidian", "signal" to "Signal", "archival" to "Archival",
                    "midnight" to "Midnight", "emerald" to "Emerald", "rose" to "Rose Noir",
                    "artblur" to "Art Blur", "palette" to "Album Grad"
                ),
                { cardCfg.themeId }
            ) { cardCfg = cardCfg.copy(themeId = it) })

            stylePanel.addView(sectionLabel(ctx, theme, "ACCENT COLOR", topDp = 12))
            stylePanel.addView(makeChipRow(
                listOf(
                    "" to "Auto", "#FF4F17" to "Orange", "#06B6D4" to "Cyan",
                    "#10B981" to "Emerald", "#A855F7" to "Violet", "#F43F5E" to "Rose"
                ),
                { cardCfg.accentHex }
            ) { cardCfg = cardCfg.copy(accentHex = it) })

            stylePanel.addView(sectionLabel(ctx, theme, "FONT & ALIGNMENT", topDp = 12))
            stylePanel.addView(makeChipRow(
                listOf("display" to "Display", "serif" to "Serif", "mono" to "Mono", "sans" to "Clean"),
                { cardCfg.fontStyle }
            ) { cardCfg = cardCfg.copy(fontStyle = it) })
            stylePanel.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(ctx, 6)) })
            stylePanel.addView(makeChipRow(
                listOf("left" to "Align Left", "center" to "Center", "right" to "Align Right"),
                { cardCfg.align }
            ) { cardCfg = cardCfg.copy(align = it) })

            val fsLbl = TextView(ctx).apply {
                text = "FONT SIZE · ${cardCfg.fontSizeSp}px"
                setTextColor(theme.cAccent); textSize = 11f; typeface = Typeface.MONOSPACE
                setPadding(dp(ctx, 4), dp(ctx, 10), 0, dp(ctx, 2))
            }
            val fsBar = SeekBar(ctx).apply {
                max = 32
                progress = (cardCfg.fontSizeSp - 34).coerceIn(0, 32)
                MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder)
                setOnSeekBarChangeListener(simpleSeek { p ->
                    cardCfg = cardCfg.copy(fontSizeSp = p + 34)
                    fsLbl.text = "FONT SIZE · ${cardCfg.fontSizeSp}px"
                    rebuildPreview()
                })
            }
            stylePanel.addView(fsLbl); stylePanel.addView(fsBar)

            // ── TAB 3: ELEMENTS (All 6 Studio Card Element Toggles) ──
            elementsPanel.addView(sectionLabel(ctx, theme, "CARD ELEMENTS", topDp = 2))
            val (romRow, _) = toggleRow(ctx, theme, "Romanization", "Include phonetic romanized sub-lines", cardCfg.includeRomanization) {
                cardCfg = cardCfg.copy(includeRomanization = it); ensureOnlineRom(); rebuildPreview()
            }
            val (artRow, _) = toggleRow(ctx, theme, "Album Artwork", "Show track cover thumbnail in header", cardCfg.showArtwork) {
                cardCfg = cardCfg.copy(showArtwork = it); rebuildPreview()
            }
            val (bpmRow, _) = toggleRow(ctx, theme, "BPM / Studio Badge", "Show live BPM header badge", cardCfg.showBpmBadge) {
                cardCfg = cardCfg.copy(showBpmBadge = it); rebuildPreview()
            }
            val (brandRow, _) = toggleRow(ctx, theme, "Studio Footer", "Show Resonance watermark footer", cardCfg.showBrandFooter) {
                cardCfg = cardCfg.copy(showBrandFooter = it); rebuildPreview()
            }
            val (frameRow, _) = toggleRow(ctx, theme, "Chassis Frame", "Show hardware border & top accent bar", cardCfg.showFrame) {
                cardCfg = cardCfg.copy(showFrame = it); rebuildPreview()
            }
            val (quoteRow, _) = toggleRow(ctx, theme, "Quote Accent", "Show vertical accent bar / quote mark", cardCfg.showQuoteAccent) {
                cardCfg = cardCfg.copy(showQuoteAccent = it); rebuildPreview()
            }
            elementsPanel.addView(romRow); elementsPanel.addView(artRow); elementsPanel.addView(bpmRow)
            elementsPanel.addView(brandRow); elementsPanel.addView(frameRow); elementsPanel.addView(quoteRow)

            ctrlCol.addView(contentPanel)
            ctrlCol.addView(stylePanel)
            ctrlCol.addView(elementsPanel)
            syncTabs()

            ctrlScroll.addView(ctrlCol)
            rootCol.addView(ctrlScroll)

            val shareBtn = TextView(ctx).apply {
                text = "Share Lyric Card PNG"
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = MobileUiKit.pillDrawable(ctx, theme.cAccent, Color.TRANSPARENT, 14)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 10)
                }
                MobileUiKit.attachSpringPress(this, 0.96f)
                setOnClickListener {
                    val bmp = previewBmp ?: return@setOnClickListener
                    try {
                        LyricCardRenderer.shareCard(ctx, bmp, track)
                        dlg.dismiss()
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            rootCol.addView(shareBtn)

            rebuildPreview()
            ensureOnlineRom()

            if (artBmp == null && track.thumbnail.isNotBlank()) {
                scope.launch {
                    val loaded = ImageLoader.loadBitmap(track.thumbnail)
                    if (!dlg.isShowing) return@launch
                    if (loaded != null) {
                        artBmp = loaded
                        rebuildPreview()
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            try {
                previewImgRef?.setImageDrawable(null)
                previewImgRef = null
                previewBmp?.let { if (!it.isRecycled) it.recycle() }
                previewBmp = null
            } catch (_: Exception) {}
        }
        expandDialog(dialog)
        dialog.show()
    }
}
