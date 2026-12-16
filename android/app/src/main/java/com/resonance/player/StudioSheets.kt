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
        var dsp = initialDsp.copy(eqBands = initialDsp.eqBands.copyOf())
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

            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.74f).toInt()
            val scroll = ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH)
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(ctx, 4), 0, dp(ctx, 18))
            }

            val speedLbl = TextView(ctx).apply { setTextColor(theme.cAccent); textSize = 11.5f; typeface = Typeface.MONOSPACE }
            val pitchLbl = TextView(ctx).apply { setTextColor(theme.cAccent); textSize = 11.5f; typeface = Typeface.MONOSPACE }
            val revLbl = TextView(ctx).apply { setTextColor(theme.cAccent); textSize = 11.5f; typeface = Typeface.MONOSPACE }
            val speedBar = SeekBar(ctx).apply { max = 150; MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder) }
            val pitchBar = SeekBar(ctx).apply { max = 48; MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder) }
            val revBar = SeekBar(ctx).apply { max = 100; MobileUiKit.styleSeekBar(this, theme.cAccent, theme.cBorder) }
            lateinit var tapeBtn: TextView

            val vibeBtns = mutableListOf<Pair<String, TextView>>()
            val eqPresetBtns = mutableListOf<Pair<String, TextView>>()
            val autoEqBtns = mutableListOf<Pair<String, TextView>>()
            val xfadeBtns = mutableListOf<Pair<Int, TextView>>()
            val eqBandBars = mutableListOf<Pair<TextView, SeekBar>>()
            val eqFreqLabels = arrayOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")

            fun syncUi() {
                speedLbl.text = "PLAYBACK SPEED · ${String.format("%.2fx", dsp.speed)}"
                pitchLbl.text = "VOICE PITCH · ${if (dsp.pitchSemitones > 0) "+" else ""}${String.format("%.1f", dsp.pitchSemitones)} st"
                revLbl.text = "REVERB MIX · ${dsp.reverbMix}%"
                speedBar.progress = ((dsp.speed - 0.5f) * 100f).toInt().coerceIn(0, 150)
                pitchBar.progress = ((dsp.pitchSemitones + 12f) * 2f).toInt().coerceIn(0, 48)
                revBar.progress = dsp.reverbMix.coerceIn(0, 100)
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

            // Vibes
            col.addView(sectionLabel(ctx, theme, "VIBE PRESETS", topDp = 4))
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

            speedBar.setOnSeekBarChangeListener(simpleSeek { p ->
                dsp = dsp.copy(speed = 0.5f + p / 100f, vibe = "custom")
                push()
            })
            pitchBar.setOnSeekBarChangeListener(simpleSeek { p ->
                dsp = dsp.copy(pitchSemitones = (p / 2f) - 12f, vibe = "custom")
                push()
            })
            revBar.setOnSeekBarChangeListener(simpleSeek { p ->
                dsp = dsp.copy(reverbMix = p, vibe = "custom")
                push()
            })
            col.addView(speedLbl.apply { setPadding(dp(ctx, 4), dp(ctx, 10), 0, dp(ctx, 2)) })
            col.addView(speedBar)
            col.addView(pitchLbl.apply { setPadding(dp(ctx, 4), dp(ctx, 6), 0, dp(ctx, 2)) })
            col.addView(pitchBar)
            col.addView(revLbl.apply { setPadding(dp(ctx, 4), dp(ctx, 6), 0, dp(ctx, 2)) })
            col.addView(revBar)

            // AutoEQ Headphone Profiles (~25 curated profiles)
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

            // Hardware Spatial & FX Switches
            col.addView(sectionLabel(ctx, theme, "SPATIAL & HARDWARE DSP"))
            val (cfRow, _) = toggleRow(ctx, theme, "BS2B Crossfeed", "Natural speaker-like stereo imaging for headphones", dsp.crossfeed) {
                dsp = dsp.copy(crossfeed = it); push()
            }
            val (karaRow, _) = toggleRow(ctx, theme, "Karaoke Vocal Cut", "Mid/Side center vocal attenuation while keeping bass punchy", dsp.vocalReduction) {
                dsp = dsp.copy(vocalReduction = it); push()
            }
            val (lofiRow, _) = toggleRow(ctx, theme, "Lo-Fi Cassette", "200Hz–4.6kHz tape bandlimit + warm soft saturation", dsp.lofiCassette) {
                dsp = dsp.copy(lofiCassette = it); push()
            }
            val (orbitRow, _) = toggleRow(ctx, theme, "8D Orbit", "Smooth 0.14 Hz circular azimuth panning", dsp.orbit8d) {
                dsp = dsp.copy(orbit8d = it); push()
            }
            val (memRow, _) = toggleRow(ctx, theme, "Per-Track Audio Memory", "Auto-save & restore DSP settings per song", featureStore.perTrackAudioMemory) {
                featureStore.perTrackAudioMemory = it
                dsp = dsp.copy(perTrackMemory = it)
                push()
            }
            col.addView(cfRow)
            col.addView(karaRow)
            col.addView(lofiRow)
            col.addView(orbitRow)
            col.addView(memRow)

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

            // 5-Band EQ
            col.addView(sectionLabel(ctx, theme, "5-BAND GRAPHIC EQUALIZER"))
            val eqScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val eqRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val eqMap = listOf(
                "flat" to intArrayOf(0, 0, 0, 0, 0),
                "bass" to intArrayOf(7, 4, 0, -1, 1),
                "vocal" to intArrayOf(-2, 1, 5, 4, 1),
                "warm" to intArrayOf(4, 3, 1, -2, -3),
                "bright" to intArrayOf(-1, 0, 2, 5, 6)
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

            for (i in 0 until 5) {
                val lbl = TextView(ctx).apply {
                    setTextColor(theme.cSub)
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setPadding(dp(ctx, 4), dp(ctx, 8), 0, dp(ctx, 2))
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
            fun remoteSkip(delta: Int) {
                val host = hostInput.text.toString().trim()
                if (host.isBlank()) return
                scope.launch {
                    ResonanceLinkClient.skipOnPc(host, delta)
                    refreshPc()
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
            bodyHolder.addView(TextView(ctx).apply {
                text = "Querying MusicBrainz & Wikipedia..."
                setTextColor(theme.cSub)
                textSize = 13.5f
                setPadding(0, dp(ctx, 16), 0, dp(ctx, 20))
            })
            col.addView(bodyHolder)

            scope.launch {
                val notes = LinerNotesClient.fetchLinerNotes(track, featureStore)
                bodyHolder.removeAllViews()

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

                val sumScroll = ScrollView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (ctx.resources.displayMetrics.heightPixels * 0.36f).toInt()
                    )
                }
                sumScroll.addView(TextView(ctx).apply {
                    text = notes.summary
                    setTextColor(theme.cText)
                    textSize = 14f
                    setLineSpacing(dp(ctx, 4).toFloat(), 1.12f)
                })
                bodyHolder.addView(sumScroll)

                bodyHolder.addView(TextView(ctx).apply {
                    text = "Source: ${notes.source}"
                    setTextColor(theme.cSub)
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setPadding(0, dp(ctx, 10), 0, dp(ctx, 4))
                })
            }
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

    // ── 7. LYRIC CARD CREATOR SHEET ───────────────────────────────────────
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
        if (rawLines.isEmpty()) {
            Toast.makeText(ctx, "Load lyrics first to create a Lyric Card", Toast.LENGTH_SHORT).show()
            return
        }

        val selectedIndices = linkedSetOf(0)
        if (rawLines.size > 1) selectedIndices.add(1)
        var useRom = includeRomanization
        var previewBmp: Bitmap? = null
        var previewImgRef: ImageView? = null
        var artBmp: Bitmap? = ImageLoader.getCachedBitmap(track.thumbnail)

        val dialog = MobileUiKit.createStyledBottomSheet(ctx, theme.cPanel, MobileUiKit.withAlpha(theme.cText, 60)) { rootCol, dlg ->
            val hdr = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 8))
            }
            hdr.addView(TextView(ctx).apply {
                text = "Share Lyric Card"
                setTextColor(theme.cText)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            lateinit var previewImg: ImageView
            lateinit var countLabel: TextView

            fun rebuildPreview() {
                val chosen = selectedIndices.sorted().mapNotNull { rawLines.getOrNull(it) }.take(4)
                countLabel.text = "Selected ${chosen.size}/4 lines · Tap lines below"
                val bmp = LyricCardRenderer.renderCard(
                    track = track,
                    selectedLines = chosen,
                    palette = palette,
                    artBitmap = artBmp,
                    includeRomanization = useRom,
                    bpm = bpm
                )
                val old = previewBmp
                previewBmp = bmp
                previewImg.setImageBitmap(bmp)
                if (old != null && old != bmp && !old.isRecycled) {
                    old.recycle()
                }
            }

            lateinit var romBtn: TextView
            romBtn = pillBtn(ctx, theme, "ROM", useRom) {
                useRom = !useRom
                romBtn.setTextColor(if (useRom) Color.WHITE else theme.cText)
                romBtn.background = MobileUiKit.pillDrawable(
                    ctx,
                    if (useRom) theme.cAccent else theme.cInset,
                    if (useRom) Color.TRANSPARENT else theme.cBorder,
                    999
                )
                rebuildPreview()
            }
            hdr.addView(romBtn)
            rootCol.addView(hdr)

            // Preview Image (4:5 aspect ratio scaled nicely)
            val prevWrap = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            previewImg = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 180), dp(ctx, 225))
                MobileUiKit.applyRoundedOutline(this, 12)
            }
            previewImgRef = previewImg
            prevWrap.addView(previewImg)
            rootCol.addView(prevWrap)

            countLabel = TextView(ctx).apply {
                text = "Selected 2/4 lines · Tap lines below"
                setTextColor(theme.cSub)
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(0, dp(ctx, 8), 0, dp(ctx, 8))
            }
            rootCol.addView(countLabel)

            // Line Picker Scroll
            val lineScroll = ScrollView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (ctx.resources.displayMetrics.heightPixels * 0.28f).toInt()
                )
            }
            val lineCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val lineViews = mutableListOf<TextView>()

            fun syncLineStyles() {
                lineViews.forEachIndexed { idx, tv ->
                    val sel = selectedIndices.contains(idx)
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
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(ctx, 12), dp(ctx, 9), dp(ctx, 12), dp(ctx, 9))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(ctx, 6)
                    }
                    setOnClickListener {
                        if (selectedIndices.contains(idx)) {
                            if (selectedIndices.size > 1) selectedIndices.remove(idx)
                        } else {
                            if (selectedIndices.size >= 4) {
                                Toast.makeText(ctx, "Max 4 lines per card", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            selectedIndices.add(idx)
                        }
                        syncLineStyles()
                        rebuildPreview()
                    }
                }
                lineViews.add(tv)
                lineCol.addView(tv)
            }
            lineScroll.addView(lineCol)
            rootCol.addView(lineScroll)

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

            syncLineStyles()
            rebuildPreview()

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
