package com.wave.music

import java.text.NumberFormat
import java.util.Locale

/** Bytes written so far and the expected total of one offline download; [totalBytes] is 0 or less while unknown. */
internal data class DownloadProgress(val bytes: Long, val totalBytes: Long) {
    /** Completed share in 0..1, or null while the total is unknown (the UI then shows an indeterminate ring). */
    val fraction: Float? get() = if (totalBytes > 0L) (bytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
    val percent: Int get() = ((fraction ?: 0f) * 100f).toInt()
}

/** Percent text in the digits and format of [locale], for accessibility labels. */
internal fun percentLabel(fraction: Float, locale: Locale): String =
    NumberFormat.getPercentInstance(locale).format(fraction.coerceIn(0f, 1f).toDouble())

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
