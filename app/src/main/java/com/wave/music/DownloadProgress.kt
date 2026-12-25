package com.wave.music

import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/** Bytes written so far and the expected total of one offline download; [totalBytes] is 0 or less while unknown. */
internal data class DownloadProgress(val bytes: Long, val totalBytes: Long) {
    /** Completed share in 0..1, or null while the total is unknown (the UI then shows an indeterminate ring). */
    val fraction: Float? get() = if (totalBytes > 0L) (bytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
    val percent: Int get() = ((fraction ?: 0f) * 100f).toInt()
}

/**
 * Percent text in the digits and format of [locale], for accessibility labels.
 *
 * Rounded down, never up: the number is read while work is still happening, and "100%" belongs to
 * the finished state alone. Measured on the OPPO, a collection batch at 1621 of 1629 (99.5%) and
 * again at 1628 of 1629 showed "100%" with a bar filled edge to edge — the same false completion
 * Felipe had already reported once.
 */
internal fun percentLabel(fraction: Float, locale: Locale): String =
    NumberFormat.getPercentInstance(locale).apply {
        roundingMode = RoundingMode.DOWN
    }.format(fraction.coerceIn(0f, 1f).toDouble())

/**
 * Cancel and pause requests shared by the download loops. A cancel names track ids so queued tracks of a batch are
 * skipped as well; [consumeCancel] reads and clears the request for one id.
 */
internal class DownloadControl {
    private val cancelled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile var paused = false

    fun cancel(ids: Collection<String>) { cancelled += ids }
    fun isCancelled(id: String) = id in cancelled
    fun consumeCancel(id: String) = cancelled.remove(id)
    fun clear(ids: Collection<String>) { cancelled -= ids.toSet() }
}
