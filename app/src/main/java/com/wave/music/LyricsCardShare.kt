package com.wave.music

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Generates a clean, editorial Wave-styled 1080x1350 PNG quote card for a lyric verse
 * using the current artwork's dynamic palette, saved to app cache and shared via FileProvider.
 */
internal object LyricsCardShare {

    fun shareLyricCard(
        context: Context,
        verse: String,
        trackTitle: String,
        artist: String,
        colors: Tones
    ): Boolean = runCatching {
        val bitmap = renderCardBitmap(verse, trackTitle, artist, colors)
        val dir = File(context.cacheDir, "shared_lyrics").apply { mkdirs() }
        val file = File(dir, "wave-lyric-card.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        bitmap.recycle()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "\"$verse\" — $trackTitle · $artist")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    private fun renderCardBitmap(
        verse: String,
        trackTitle: String,
        artist: String,
        colors: Tones
    ): Bitmap {
        val w = 1080
        val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(colors.container.toArgb(), colors.surface.toArgb()),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Subtle inner editorial card frame
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = 0.06f).toArgb()
        }
        canvas.drawRoundRect(RectF(64f, 64f, w - 64f, h - 64f), 48f, 48f, cardPaint)

        // Accent bar
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.accent.toArgb()
        }
        canvas.drawRoundRect(RectF(120f, 140f, 200f, 152f), 6f, 6f, accentPaint)

        // Verse text (auto-sized for crisp readability)
        val textSizePx = when {
            verse.length < 45 -> 82f
            verse.length < 90 -> 66f
            verse.length < 160 -> 54f
            else -> 44f
        }
        val versePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            textSize = textSizePx
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val textWidth = w - 240
        val layout = StaticLayout.Builder.obtain(verse, 0, verse.length, versePaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(12f, 1.05f)
            .setMaxLines(9)
            .build()
        canvas.save()
        val verseTop = ((h - 260 - layout.height) / 2f).coerceIn(220f, 520f)
        canvas.translate(120f, verseTop)
        layout.draw(canvas)
        canvas.restore()

        // Footer metadata
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            textSize = 40f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val artistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = 0.72f).toArgb()
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.accent.toArgb()
            textSize = 26f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(trackTitle.take(36), 120f, h - 200f, titlePaint)
        canvas.drawText(artist.take(44), 120f, h - 152f, artistPaint)
        canvas.drawText("WAVE", 120f, h - 98f, brandPaint)
        return bmp
    }
}
