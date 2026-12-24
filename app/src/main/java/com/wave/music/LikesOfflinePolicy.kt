package com.wave.music

import android.content.SharedPreferences
import androidx.core.content.edit
import java.text.NumberFormat
import java.util.Locale

/** Network classes the offline-likes rule has to tell apart. "Só no Wi-Fi" is the whole policy. */
internal enum class LikesOfflineNetwork { Local, Metered, Offline }

/** Why a batch of the liked collection did or did not start, so the screen never shows a blank state. */
internal enum class LikesOfflineStart { Started, NothingToDo, IncompleteList, NotOnWifi, Disabled }

/**
 * The rules of "curtidas offline": whether a like may start a download, which likes still need a
 * file, and the space the collection is expected to take.
 *
 * Pure Kotlin on purpose — every rule here is decided without Android, a network or a running
 * download, so it is tested directly instead of through the UI. Only YouTube/Opus is in scope
 * (Felipe's decision): the estimate and the batch both assume the compressed stream the download
 * gate already accepts, and neither touches the provider gate in [OfflineDownloadManager].
 */
internal object LikesOfflinePolicy {
    /**
     * Expected size of one track as an Opus download at the app's usual quality. Decimal megabytes,
     * the unit [sizeLabel] prints, so `AVERAGE_TRACK_BYTES × N` and the printed label agree.
     */
    const val AVERAGE_TRACK_BYTES: Long = 4_800_000L

    private const val BYTES_PER_MEGABYTE = 1_000_000.0
    private const val BYTES_PER_GIGABYTE = 1_000_000_000.0

    /** Expected download size of [trackCount] likes; never negative, so an empty set is 0 bytes. */
    fun estimateBytes(trackCount: Int): Long = trackCount.coerceAtLeast(0).toLong() * AVERAGE_TRACK_BYTES

    /**
     * "[1,4 GB]" or "[480 MB]" in the digits and separators of [locale]. Below one gigabyte the
     * label stays in whole megabytes, which is the resolution a download estimate can honestly
     * claim; above it the tenth is kept because 4,8 GB and 4,3 GB are a visible difference.
     */
    fun sizeLabel(trackCount: Int, locale: Locale): String {
        val bytes = estimateBytes(trackCount).toDouble()
        if (bytes < BYTES_PER_GIGABYTE) {
            val mb = (bytes / BYTES_PER_MEGABYTE).toLong()
            return wholeNumber(locale).format(mb) + " MB"
        }
        val gb = bytes / BYTES_PER_GIGABYTE
        return decimal(locale, maximumFractionDigits = 1).format(gb) + " GB"
    }

    /**
     * Automatic downloads are Wi-Fi only: a metered connection or no connection at all never starts
     * one. Turning the switch on while on mobile data is allowed — the batch simply waits.
     */
    fun permitsDownload(enabled: Boolean, network: LikesOfflineNetwork): Boolean =
        enabled && network == LikesOfflineNetwork.Local

    /**
     * Why the batch of the whole collection cannot be considered yet, or null when it can. Kept
     * separate from the download so "it only starts from a complete list" is a decision with a test,
     * not a comment: a list still paginating would promise a size it cannot honour and skip likes.
     */
    fun batchBlocker(
        enabled: Boolean,
        network: LikesOfflineNetwork,
        listComplete: Boolean
    ): LikesOfflineStart? = when {
        !enabled -> LikesOfflineStart.Disabled
        !permitsDownload(enabled, network) -> LikesOfflineStart.NotOnWifi
        !listComplete -> LikesOfflineStart.IncompleteList
        else -> null
    }

    /**
     * The explicit "download everything now" only asks about the connection and the list. The
     * switch decides nothing: pressing the button is the consent the switch would stand for, so a
     * person who wants the collection offline once should not have to arm automatic downloads for
     * every future like to get it.
     */
    fun manualBatchBlocker(network: LikesOfflineNetwork, listComplete: Boolean): LikesOfflineStart? =
        batchBlocker(enabled = true, network = network, listComplete = listComplete)

    /**
     * The likes that still need a file, in the order they were liked. Already downloaded ones are
     * skipped, and so are unavailable ones: the download gate would reject them anyway, and a queue
     * full of tracks that can never succeed would keep the batch alive forever.
     */
    fun missingLikes(liked: List<Track>, downloadedIds: Set<String>): List<Track> =
        liked.asSequence()
            .filter { it.available && it.id !in downloadedIds }
            .distinctBy(Track::id)
            .toList()

    /**
     * Likes that appeared since [previous]. A like that was already there — or that came back after
     * being unliked — is only returned when it was not in the previous snapshot, which is what makes
     * this an "a new like arrived" trigger rather than "the list was rebuilt".
     */
    fun newlyLiked(previous: Set<String>, current: List<Track>): List<Track> =
        current.asSequence()
            .filter { it.id !in previous }
            .distinctBy(Track::id)
            .toList()

    private fun wholeNumber(locale: Locale): NumberFormat =
        NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false }

    private fun decimal(locale: Locale, maximumFractionDigits: Int): NumberFormat =
        NumberFormat.getNumberInstance(locale).apply {
            isGroupingUsed = false
            this.maximumFractionDigits = maximumFractionDigits
            minimumFractionDigits = 0
        }
}

/**
 * Likes queued for download, keyed by track id so the same heart tapped twice — or a catch-up
 * overlapping a new like — is one entry and one download.
 */
internal class LikesOfflineQueue {
    private val pending = LinkedHashMap<String, Track>()

    fun size(): Int = synchronized(pending) { pending.size }

    /** Adds [tracks]; returns true when at least one of them was not already waiting. */
    fun offer(tracks: List<Track>): Boolean = synchronized(pending) {
        var added = false
        tracks.forEach { track ->
            if (track.available && pending.put(track.id, track) == null) added = true
        }
        added
    }

    /** Hands the whole batch over and empties the queue; empty means there is nothing left to do. */
    fun drain(): List<Track> = synchronized(pending) {
        pending.values.toList().also { pending.clear() }
    }

    /**
     * Drops one track from the queue — an unlike before its download started. It only touches the
     * queue: a file already written stays, because deleting on unlike is not part of this feature.
     */
    fun remove(trackId: String) = synchronized(pending) { pending.remove(trackId) }

    fun clear() = synchronized(pending) { pending.clear() }
}

/**
 * The one bit this feature persists, in `home_preferences`. Deliberately global and not per account:
 * the switch describes this device's storage, and an account switch that silently flipped it would
 * start downloading a collection the person never opted into here.
 */
internal object LikesOfflinePreferences {
    private const val KEY = "likes_offline_enabled"

    fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, false)

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit { putBoolean(KEY, enabled) }
    }
}
