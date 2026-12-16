package com.resonance.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Renders crisp Studio Hardware Lyric Snapshot Cards (4:5, 1:1, 9:16) via Android Bitmap + Canvas
 * with 8 themes (including full-bleed blurred artwork & dynamic palette gradient), custom accent color,
 * typography & alignment controls, up to 6 lines or custom quote override, full-script romanization,
 * and toggleable studio metadata. Shares securely on API 26-34 via FileProvider.
 */
object LyricCardRenderer {

    private data class CardPalette(
        val bg: Int,
        val panel: Int,
        val border: Int,
        val text: Int,
        val sub: Int,
        val accent: Int,
        val isLight: Boolean = false,
        val useArtBlur: Boolean = false,
        val useAlbumGrad: Boolean = false
    )

    private fun resolvePalette(themeId: String, palette: AlbumPalette): CardPalette = when (themeId) {
        "signal" -> CardPalette(
            bg = Color.parseColor("#140D0B"),
            panel = Color.parseColor("#1E1410"),
            border = Color.parseColor("#47251A"),
            text = Color.parseColor("#FFF7F3"),
            sub = Color.parseColor("#C4A396"),
            accent = Color.parseColor("#FF5E2B")
        )
        "archival" -> CardPalette(
            bg = Color.parseColor("#F2EFE9"),
            panel = Color.parseColor("#FAF8F3"),
            border = Color.parseColor("#D4CEC0"),
            text = Color.parseColor("#151618"),
            sub = Color.parseColor("#5E6068"),
            accent = Color.parseColor("#E04312"),
            isLight = true
        )
        "midnight" -> CardPalette(
            bg = Color.parseColor("#080D1A"),
            panel = Color.parseColor("#10192D"),
            border = Color.parseColor("#243559"),
            text = Color.parseColor("#EEF4FF"),
            sub = Color.parseColor("#8DA6D4"),
            accent = Color.parseColor("#38BDF8")
        )
        "emerald" -> CardPalette(
            bg = Color.parseColor("#071411"),
            panel = Color.parseColor("#0E231D"),
            border = Color.parseColor("#1E4539"),
            text = Color.parseColor("#ECFFF9"),
            sub = Color.parseColor("#85BFA9"),
            accent = Color.parseColor("#10B981")
        )
        "rose" -> CardPalette(
            bg = Color.parseColor("#160A11"),
            panel = Color.parseColor("#23101B"),
            border = Color.parseColor("#4B2239"),
            text = Color.parseColor("#FFF0F6"),
            sub = Color.parseColor("#C994AE"),
            accent = Color.parseColor("#F43F5E")
        )
        "artblur" -> CardPalette(
            bg = Color.parseColor("#0B0C10"),
            panel = Color.argb(145, 12, 13, 18),
            border = Color.argb(56, 255, 255, 255),
            text = Color.WHITE,
            sub = Color.argb(200, 236, 240, 248),
            accent = palette.glow,
            useArtBlur = true
        )
        "palette" -> CardPalette(
            bg = Color.parseColor("#0D0E12"),
            panel = Color.argb(115, 12, 13, 18),
            border = Color.argb(48, 255, 255, 255),
            text = Color.WHITE,
            sub = Color.argb(195, 226, 230, 240),
            accent = palette.glow,
            useAlbumGrad = true
        )
        else -> CardPalette(
            bg = Color.parseColor("#0D0E10"),
            panel = Color.parseColor("#14161A"),
            border = Color.parseColor("#2B2E36"),
            text = Color.parseColor("#F4F5F7"),
            sub = Color.parseColor("#9096A2"),
            accent = Color.parseColor("#FF4F17")
        )
    }

    private fun drawCoverBitmap(canvas: Canvas, bmp: Bitmap, dst: RectF, paint: Paint) {
        val srcW = bmp.width.toFloat()
        val srcH = bmp.height.toFloat()
        val scale = maxOf(dst.width() / srcW, dst.height() / srcH)
        val sw = (dst.width() / scale).toInt().coerceAtLeast(1)
        val sh = (dst.height() / scale).toInt().coerceAtLeast(1)
        val sx = ((bmp.width - sw) / 2).coerceAtLeast(0)
        val sy = ((bmp.height - sh) / 2).coerceAtLeast(0)
        canvas.drawBitmap(bmp, Rect(sx, sy, (sx + sw).coerceAtMost(bmp.width), (sy + sh).coerceAtMost(bmp.height)), dst, paint)
    }

    private fun makeSoftBlurredBitmap(src: Bitmap): Bitmap {
        val smallW = 28
        val smallH = (28f * src.height / src.width.coerceAtLeast(1)).toInt().coerceIn(18, 48)
        val tiny = Bitmap.createScaledBitmap(src, smallW, smallH, true)
        val mid = Bitmap.createScaledBitmap(tiny, smallW * 4, smallH * 4, true)
        if (tiny != src) tiny.recycle()
        return mid
    }

    fun renderCard(
        track: Track,
        selectedLines: List<String>,
        palette: AlbumPalette,
        artBitmap: Bitmap?,
        config: LyricCardConfig = LyricCardConfig(),
        romanizedMap: Map<String, String> = emptyMap(),
        bpm: Int = 0
    ): Bitmap {
        val cardW = 1080
        val cardH = when (config.aspectRatio) {
            "1:1" -> 1080
            "9:16" -> 1920
            else -> 1350
        }
        val bmp = Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val pal = resolvePalette(config.themeId, palette)
        val accentColor = if (config.accentHex.isNotBlank()) {
            try { Color.parseColor(config.accentHex) } catch (_: Exception) { pal.accent }
        } else pal.accent

        // 1. Background
        canvas.drawColor(pal.bg)
        if (pal.useArtBlur && artBitmap != null && !artBitmap.isRecycled) {
            val blurred = makeSoftBlurredBitmap(artBitmap)
            val bp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            drawCoverBitmap(canvas, blurred, RectF(0f, 0f, cardW.toFloat(), cardH.toFloat()), bp)
            blurred.recycle()
            val dimA = ((config.bgDimPct.coerceIn(15, 85) / 100f) * 255f).toInt()
            canvas.drawColor(Color.argb(dimA, 8, 9, 13))
        } else if (pal.useAlbumGrad) {
            val darkTop = MobileUiKit.blendColors(Color.parseColor("#0D0E12"), palette.primary, 0.55f)
            val darkMid = MobileUiKit.blendColors(Color.parseColor("#111319"), palette.secondary, 0.50f)
            val darkBot = Color.parseColor("#090A0D")
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, cardW * 0.85f, cardH.toFloat(),
                    intArrayOf(darkTop, darkMid, darkBot),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, cardW.toFloat(), cardH.toFloat(), bgPaint)
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MobileUiKit.withAlpha(accentColor, 48) }
            canvas.drawCircle(cardW * 0.84f, cardH * 0.16f, 410f, glowPaint)
            glowPaint.color = MobileUiKit.withAlpha(palette.primary, 52)
            canvas.drawCircle(cardW * 0.18f, cardH * 0.82f, 380f, glowPaint)
        } else if (config.showFrame) {
            // Subtle studio grid
            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = MobileUiKit.withAlpha(pal.border, 55)
                strokeWidth = 1.5f
            }
            var gx = 64f
            while (gx < cardW) {
                canvas.drawLine(gx, 0f, gx, cardH.toFloat(), gridPaint)
                gx += 64f
            }
            var gy = 64f
            while (gy < cardH) {
                canvas.drawLine(0f, gy, cardW.toFloat(), gy, gridPaint)
                gy += 64f
            }
        }

        // 2. Chassis Frame
        val pad = 64f
        if (config.showFrame) {
            val frameRect = RectF(pad, pad, cardW - pad, cardH - pad)
            val frameBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.panel }
            val frameStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = pal.border
            }
            canvas.drawRoundRect(frameRect, 32f, 32f, frameBg)
            canvas.drawRoundRect(frameRect, 32f, 32f, frameStroke)
            val topBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
            canvas.drawRoundRect(RectF(pad + 24f, pad, cardW - pad - 24f, pad + 10f), 5f, 5f, topBar)
        }

        val innerX = pad + 54f
        val innerRight = cardW - pad - 54f
        val innerW = innerRight - innerX
        val headerY = if (config.aspectRatio == "9:16") pad + 96f else pad + 54f
        val artSize = if (config.showArtwork) (if (config.aspectRatio == "1:1") 132f else 156f) else 0f

        // 3. Header: Artwork + Track Metadata
        if (config.showArtwork) {
            val artRect = RectF(innerX, headerY, innerX + artSize, headerY + artSize)
            canvas.save()
            val clipPath = Path().apply { addRoundRect(artRect, 20f, 20f, Path.Direction.CW) }
            canvas.clipPath(clipPath)
            if (artBitmap != null && !artBitmap.isRecycled) {
                drawCoverBitmap(canvas, artBitmap, artRect, Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                canvas.drawRect(artRect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MobileUiKit.withAlpha(accentColor, 90) })
            }
            canvas.restore()
            canvas.drawRoundRect(artRect, 20f, 20f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 2f; color = pal.border
            })
        }

        val lyricTypeface = when (config.fontStyle) {
            "serif" -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            "mono" -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            "sans" -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            else -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val metaX = if (config.showArtwork) innerX + artSize + 32f else innerX
        val metaMaxW = (innerRight - metaX).toInt().coerceAtLeast(240)
        var metaY = headerY + 6f

        if (config.showBpmBadge) {
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                textSize = 22f
                letterSpacing = 0.08f
                typeface = Typeface.MONOSPACE
                isFakeBoldText = true
            }
            val badgeText = if (bpm > 0) "NOW SPINNING · $bpm BPM" else "NOW SPINNING · STUDIO"
            canvas.drawText(badgeText, metaX, metaY + 22f, badgePaint)
            metaY += 36f
        }

        val titleTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.text
            textSize = 38f
            typeface = lyricTypeface
        }
        val titleLayout = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titleTp, metaMaxW)
            .setMaxLines(2)
            .build()
        canvas.save()
        canvas.translate(metaX, metaY)
        titleLayout.draw(canvas)
        canvas.restore()

        val artistTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.sub
            textSize = 27f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val artistLayout = StaticLayout.Builder.obtain(track.uploader, 0, track.uploader.length, artistTp, metaMaxW)
            .setMaxLines(1)
            .build()
        canvas.save()
        canvas.translate(metaX, metaY + titleLayout.height + 8f)
        artistLayout.draw(canvas)
        canvas.restore()

        val headerBottom = maxOf(headerY + artSize, metaY + titleLayout.height + artistLayout.height + 16f)
        val divY = headerBottom + 36f
        val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.border
            strokeWidth = 2f
        }
        canvas.drawLine(innerX, divY, innerRight, divY, divPaint)

        // 4. Center Lyric Quotation Block (up to 6 lines OR custom quote override)
        val customLines = config.customQuoteText
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(6)
        val lines = (if (customLines.isNotEmpty()) customLines else selectedLines.map { it.trim() }.filter { it.isNotEmpty() }.take(6))
            .ifEmpty { listOf(track.title) }

        val layoutAlign = when (config.align) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }

        val lyricFontSize = config.fontSizeSp.coerceIn(34, 66).toFloat()
        val lyricTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.text
            textSize = lyricFontSize
            typeface = lyricTypeface
            if (!pal.isLight) setShadowLayer(14f, 0f, 3f, Color.argb(80, 0, 0, 0))
        }
        val romTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.sub
            textSize = (lyricFontSize * 0.48f).coerceIn(20f, 28f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC)
        }

        val useLeftBar = config.showQuoteAccent && config.align == "left"
        val quoteTextX = if (useLeftBar) innerX + 34f else innerX
        val quoteMaxW = (innerRight - quoteTextX).toInt().coerceAtLeast(300)

        data class RenderedLine(val main: StaticLayout, val rom: StaticLayout?)
        val rendered = lines.map { ln ->
            val mainL = StaticLayout.Builder.obtain(ln, 0, ln.length, lyricTp, quoteMaxW)
                .setAlignment(layoutAlign)
                .setLineSpacing(8f, 1.06f)
                .build()
            val romText = if (config.includeRomanization && Romanizer.hasNonLatinScript(ln)) {
                romanizedMap[ln]?.takeIf { it.isNotBlank() } ?: Romanizer.romanize(ln)
            } else ""
            val romL = if (romText.isNotBlank()) {
                StaticLayout.Builder.obtain(romText, 0, romText.length, romTp, quoteMaxW)
                    .setAlignment(layoutAlign)
                    .setLineSpacing(4f, 1.05f)
                    .build()
            } else null
            RenderedLine(mainL, romL)
        }

        val lineGap = 28f
        val blockHeight = rendered.sumOf { (it.main.height + (it.rom?.height?.plus(8) ?: 0)).toDouble() }.toFloat() +
            lineGap * (rendered.size - 1).coerceAtLeast(0)

        val footerTop = if (config.showBrandFooter || config.customNote.isNotBlank()) cardH - pad - 128f else cardH - pad - 44f
        val zoneTop = divY + 34f
        val startY = (zoneTop + ((footerTop - zoneTop) - blockHeight) * 0.44f).coerceAtLeast(zoneTop)

        if (config.showQuoteAccent) {
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
            if (useLeftBar) {
                canvas.drawRoundRect(
                    RectF(innerX, startY + 6f, innerX + 10f, (startY + blockHeight).coerceAtMost(footerTop - 16f)),
                    5f, 5f, barPaint
                )
            } else {
                val qPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accentColor
                    textSize = 68f
                    typeface = lyricTypeface
                    textAlign = when (config.align) {
                        "center" -> Paint.Align.CENTER
                        "right" -> Paint.Align.RIGHT
                        else -> Paint.Align.LEFT
                    }
                }
                val qx = when (config.align) {
                    "center" -> cardW / 2f
                    "right" -> innerRight
                    else -> innerX
                }
                canvas.drawText("“", qx, (startY - 6f).coerceAtLeast(zoneTop + 34f), qPaint)
            }
        }

        var cursorY = startY
        for (rl in rendered) {
            if (cursorY > footerTop - 36f) break
            canvas.save()
            canvas.translate(quoteTextX, cursorY)
            rl.main.draw(canvas)
            canvas.restore()
            cursorY += rl.main.height

            if (rl.rom != null && cursorY < footerTop - 20f) {
                cursorY += 8f
                canvas.save()
                canvas.translate(quoteTextX, cursorY)
                rl.rom.draw(canvas)
                canvas.restore()
                cursorY += rl.rom.height
            }
            cursorY += lineGap
        }

        // 5. Studio Hardware Footer & Custom Note
        if (config.showBrandFooter || config.customNote.isNotBlank()) {
            val footerY = cardH - pad - 96f
            canvas.drawLine(innerX, footerY - 24f, innerRight, footerY - 24f, divPaint)

            if (config.showBrandFooter) {
                val badgeCx = innerX + 24f
                val badgeCy = footerY + 20f
                canvas.drawCircle(badgeCx, badgeCy, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor })
                val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                val heights = floatArrayOf(11f, 22f, 30f, 18f, 11f)
                val bw = 4.2f
                val gap = 3.2f
                val startWx = badgeCx - ((heights.size * bw + (heights.size - 1) * gap) / 2f)
                for (i in heights.indices) {
                    val bh = heights[i]
                    val bx = startWx + i * (bw + gap)
                    canvas.drawRoundRect(RectF(bx, badgeCy - bh / 2f, bx + bw, badgeCy + bh / 2f), 2f, 2f, wavePaint)
                }

                val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = pal.text
                    textSize = 24f
                    letterSpacing = 0.14f
                    typeface = Typeface.MONOSPACE
                    isFakeBoldText = true
                }
                canvas.drawText("RESONANCE STUDIO", innerX + 62f, footerY + 28f, brandPaint)
            }

            val rightMeta = config.customNote.trim().ifBlank {
                if (!config.showBrandFooter) "" else buildString {
                    if (bpm > 0) append("$bpm BPM")
                    if (track.duration.isNotBlank()) {
                        if (isNotEmpty()) append("  ·  ")
                        append(track.duration)
                    }
                    if (isEmpty()) append("LYRIC SNAPSHOT")
                }
            }
            if (rightMeta.isNotBlank()) {
                val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = pal.sub
                    textSize = 21f
                    letterSpacing = 0.06f
                    typeface = Typeface.MONOSPACE
                    textAlign = Paint.Align.RIGHT
                }
                canvas.drawText(rightMeta.take(44), innerRight, footerY + 28f, rightPaint)
            }
        }

        return bmp
    }

    fun shareCard(context: Context, bitmap: Bitmap, track: Track) {
        val dir = File(context.cacheDir, "shared_cards").apply { if (!exists()) mkdirs() }
        val file = File(dir, "lyric_card.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 96, out)
            out.flush()
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "\"${track.title}\" — ${track.uploader} · Resonance")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share Lyric Card"))
    }
}
