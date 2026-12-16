package com.resonance.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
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
 * Renders crisp 1080x1350 Studio Hardware Lyric Snapshot Cards via Android Bitmap + Canvas
 * and shares them securely on API 26-34 via FileProvider (`cacheDir/shared_cards/lyric_card.png`).
 */
object LyricCardRenderer {
    private const val CARD_W = 1080
    private const val CARD_H = 1350

    fun renderCard(
        track: Track,
        selectedLines: List<String>,
        palette: AlbumPalette,
        artBitmap: Bitmap?,
        includeRomanization: Boolean = false,
        bpm: Int = 0
    ): Bitmap {
        val bmp = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val darkTop = MobileUiKit.blendColors(Color.parseColor("#0D0E12"), palette.primary, 0.55f)
        val darkMid = MobileUiKit.blendColors(Color.parseColor("#111319"), palette.secondary, 0.50f)
        val darkBot = Color.parseColor("#090A0D")

        // 1. Rich Multi-Stop Ambient Background
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, CARD_W * 0.85f, CARD_H.toFloat(),
                intArrayOf(darkTop, darkMid, darkBot),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, CARD_W.toFloat(), CARD_H.toFloat(), bgPaint)

        // Subtle radial glow behind top-right corner
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MobileUiKit.withAlpha(palette.glow, 46)
        }
        canvas.drawCircle(CARD_W * 0.84f, CARD_H * 0.16f, 410f, glowPaint)
        glowPaint.color = MobileUiKit.withAlpha(palette.primary, 52)
        canvas.drawCircle(CARD_W * 0.18f, CARD_H * 0.82f, 380f, glowPaint)

        // 2. Inner Studio Hardware Card Frame
        val pad = 64f
        val frameRect = RectF(pad, pad, CARD_W - pad, CARD_H - pad)
        val frameBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 12, 13, 18)
        }
        val frameStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.argb(46, 255, 255, 255)
        }
        canvas.drawRoundRect(frameRect, 42f, 42f, frameBg)
        canvas.drawRoundRect(frameRect, 42f, 42f, frameStroke)

        // 3. Top Header: Rounded Album Cover + Title & Artist
        val innerX = pad + 54f
        val innerY = pad + 56f
        val artSize = 152f
        val artRect = RectF(innerX, innerY, innerX + artSize, innerY + artSize)

        canvas.save()
        val clipPath = Path().apply { addRoundRect(artRect, 24f, 24f, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        if (artBitmap != null && !artBitmap.isRecycled) {
            val srcW = artBitmap.width.toFloat()
            val srcH = artBitmap.height.toFloat()
            val scale = maxOf(artSize / srcW, artSize / srcH)
            val dw = srcW * scale
            val dh = srcH * scale
            val dx = artRect.left + (artSize - dw) / 2f
            val dy = artRect.top + (artSize - dh) / 2f
            canvas.drawBitmap(artBitmap, null, RectF(dx, dy, dx + dw, dy + dh), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            val phPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MobileUiKit.withAlpha(palette.glow, 90) }
            canvas.drawRect(artRect, phPaint)
        }
        canvas.restore()

        val artBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(60, 255, 255, 255)
        }
        canvas.drawRoundRect(artRect, 24f, 24f, artBorder)

        val metaX = innerX + artSize + 34f
        val metaMaxW = (CARD_W - pad - 54f - metaX).toInt().coerceAtLeast(240)

        val titleTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8F9FB")
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleLayout = StaticLayout.Builder.obtain(track.title, 0, track.title.length, titleTp, metaMaxW)
            .setMaxLines(2)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
        canvas.save()
        canvas.translate(metaX, innerY + 14f)
        titleLayout.draw(canvas)
        canvas.restore()

        val artistTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B8BDC8")
            textSize = 29f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val artistLayout = StaticLayout.Builder.obtain(track.uploader, 0, track.uploader.length, artistTp, metaMaxW)
            .setMaxLines(1)
            .build()
        canvas.save()
        canvas.translate(metaX, innerY + 24f + titleLayout.height)
        artistLayout.draw(canvas)
        canvas.restore()

        // Thin divider line
        val divY = innerY + artSize + 44f
        val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, 255, 255, 255)
            strokeWidth = 2f
        }
        canvas.drawLine(innerX, divY, CARD_W - pad - 54f, divY, divPaint)

        // 4. Center Lyric Quotation Block (1-4 lines, auto-sized to stay crisp and balanced)
        val lines = selectedLines.map { it.trim() }.filter { it.isNotEmpty() }.take(4)
            .ifEmpty { listOf(track.title) }
        val totalChars = lines.sumOf { it.length }
        val lyricFontSize = when {
            lines.size <= 2 && totalChars < 75 -> 60f
            lines.size <= 3 && totalChars < 130 -> 52f
            else -> 44f
        }

        val lyricTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = lyricFontSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(18f, 0f, 4f, Color.argb(90, 0, 0, 0))
        }
        val romTp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 232, 236, 245)
            textSize = (lyricFontSize * 0.50f).coerceIn(22f, 28f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
        }

        val quoteBarX = innerX
        val quoteTextX = innerX + 34f
        val quoteMaxW = (CARD_W - pad - 54f - quoteTextX).toInt().coerceAtLeast(300)

        data class RenderedLine(val main: StaticLayout, val rom: StaticLayout?)
        val rendered = lines.map { ln ->
            val mainL = StaticLayout.Builder.obtain(ln, 0, ln.length, lyricTp, quoteMaxW)
                .setLineSpacing(10f, 1.06f)
                .build()
            val romText = if (includeRomanization && Romanizer.hasNonLatinCjk(ln)) Romanizer.romanize(ln) else ""
            val romL = if (romText.isNotBlank()) {
                StaticLayout.Builder.obtain(romText, 0, romText.length, romTp, quoteMaxW)
                    .setLineSpacing(4f, 1.05f)
                    .build()
            } else null
            RenderedLine(mainL, romL)
        }

        val lineGap = 32f
        val blockHeight = rendered.sumOf { (it.main.height + (it.rom?.height?.plus(8) ?: 0)).toDouble() }.toFloat() +
            lineGap * (rendered.size - 1).coerceAtLeast(0)

        val zoneTop = divY + 34f
        val zoneBottom = CARD_H - pad - 146f
        val startY = (zoneTop + ((zoneBottom - zoneTop) - blockHeight) * 0.45f).coerceAtLeast(zoneTop)

        // Vertical glowing accent quotation bar
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.glow
        }
        val barRect = RectF(
            quoteBarX,
            startY + 6f,
            quoteBarX + 10f,
            (startY + blockHeight).coerceAtMost(zoneBottom)
        )
        canvas.drawRoundRect(barRect, 5f, 5f, barPaint)

        var cursorY = startY
        for (rl in rendered) {
            if (cursorY > zoneBottom - 40f) break
            canvas.save()
            canvas.translate(quoteTextX, cursorY)
            rl.main.draw(canvas)
            canvas.restore()
            cursorY += rl.main.height

            if (rl.rom != null && cursorY < zoneBottom - 20f) {
                cursorY += 8f
                canvas.save()
                canvas.translate(quoteTextX, cursorY)
                rl.rom.draw(canvas)
                canvas.restore()
                cursorY += rl.rom.height
            }
            cursorY += lineGap
        }

        // 5. Studio Hardware Footer (Waveform Badge + RESONANCE STUDIO + BPM)
        val footerY = CARD_H - pad - 102f
        canvas.drawLine(innerX, footerY - 26f, CARD_W - pad - 54f, footerY - 26f, divPaint)

        // Waveform badge circle
        val badgeCx = innerX + 26f
        val badgeCy = footerY + 20f
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.glow }
        canvas.drawCircle(badgeCx, badgeCy, 26f, badgePaint)

        val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val heights = floatArrayOf(12f, 24f, 32f, 20f, 12f)
        val bw = 4.5f
        val gap = 3.5f
        val startWx = badgeCx - ((heights.size * bw + (heights.size - 1) * gap) / 2f)
        for (i in heights.indices) {
            val bh = heights[i]
            val bx = startWx + i * (bw + gap)
            canvas.drawRoundRect(RectF(bx, badgeCy - bh / 2f, bx + bw, badgeCy + bh / 2f), 2.5f, 2.5f, wavePaint)
        }

        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E8ECF5")
            textSize = 25f
            letterSpacing = 0.14f
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
        canvas.drawText("RESONANCE STUDIO", innerX + 68f, footerY + 29f, brandPaint)

        val rightMeta = buildString {
            if (bpm > 0) append("$bpm BPM")
            if (track.duration.isNotBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append(track.duration)
            }
            if (isEmpty()) append("LYRIC SNAPSHOT")
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9DA3B0")
            textSize = 22f
            letterSpacing = 0.08f
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(rightMeta, CARD_W - pad - 54f, footerY + 28f, rightPaint)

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
