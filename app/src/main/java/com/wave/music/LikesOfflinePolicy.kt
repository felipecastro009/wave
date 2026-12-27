package com.wave.music

import android.content.SharedPreferences
import androidx.core.content.edit

/** Network classes the offline-likes rule has to tell apart. "Só no Wi-Fi" is the whole policy. */
internal enum class LikesOfflineNetwork { Local, Metered, Offline }

/** Why a batch of the liked collection did or did not start, so the screen never shows a blank state. */
internal enum class LikesOfflineStart { Started, NothingToDo, IncompleteList, NotOnWifi, Disabled }

/**
 * What the offline-likes batch is doing, in one value.
 *
 * The three flags this replaces could disagree: `running` mirrored a job that the cancel path did not
 * stop, and the two request flags were cleared and re-armed in four different places. The invariant
 * is that the queue decides: if it has work and the connection is local, it is drained — the switch
 * decides what enters the queue, never whether it leaves.
 */
internal enum class LikesOfflinePhase {
    /** Nothing queued and nothing asked for. */
    IDLE,

    /** The queue has work and the connection is local; a drain is about to start. */
    QUEUED,

    /** The drain is running. */
    DRAINING,

    /** The queue has work and the connection is not local. The watcher resumes it. */
    WAITING_NETWORK,

    /** A collection was asked for and its list is not complete yet. The request stands. */
    WAITING_LIST
}

/**
 * The rules of "curtidas offline": whether a like may start a download, and which likes still need
 * a file.
 *
 * Pure Kotlin on purpose — every rule here is decided without Android, a network or a running
 * download, so it is tested directly instead of through the UI. Only YouTube/Opus is in scope
 * (Felipe's decision): the batch assumes the compressed stream the download gate already accepts
 * and never touches the provider gate in [OfflineDownloadManager].
 *
 * The expected-size estimate that used to live here went away with the sentence that printed it:
 * the card counts downloaded against existing now, and an estimate nothing shows is dead weight.
 */
internal object LikesOfflinePolicy {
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
     * What a returned collection read is worth, decided in one place and in an order that is the
     * point.
     *
     * Every defect this had was an ordering one. The result was tested before the epoch, so the guard
     * was unreachable exactly on the account switch it existed for — `completeLikedTracks` returns
     * null *because* the account changed. And the automatic catch-up was then exempted from the epoch
     * altogether, which let a cancelled read queue the whole collection on its return.
     *
     * @param answerCurrent whether the ticket the read was issued with is still the live epoch.
     * @param missing how many liked tracks still need a file; only meaningful with a complete list.
     */
    fun batchDecision(
        automatic: Boolean,
        answerCurrent: Boolean,
        generationChanged: Boolean,
        modeOn: Boolean,
        listComplete: Boolean,
        collectionEnqueued: Boolean,
        missing: Int
    ): LikesOfflineStart = when {
        // The withdrawal comes first, for both callers: a read that outlived its question says
        // nothing about the collection, complete or not.
        !answerCurrent -> LikesOfflineStart.NothingToDo
        generationChanged -> LikesOfflineStart.NothingToDo
        automatic && !modeOn -> LikesOfflineStart.NothingToDo
        !listComplete -> LikesOfflineStart.IncompleteList
        // A second ask while the collection is already queued must not enqueue it twice. The
        // automatic path never asks, so it has no request of its own to avoid repeating.
        !automatic && collectionEnqueued -> LikesOfflineStart.NothingToDo
        missing == 0 -> LikesOfflineStart.NothingToDo
        else -> LikesOfflineStart.Started
    }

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

    /** What is still waiting, so a cancellation can reach the manager's per-chunk guard too. */
    fun ids(): List<String> = synchronized(pending) { pending.keys.toList() }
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

/**
 * What an empty queue means for a request that may still be outstanding.
 *
 * The request is served only when the collection was what drained. A request made while the liked
 * list was still loading, or one that a single new like drained first, leaves the queue empty with
 * the collection still owed — and reading that emptiness as "delivered" cancelled the request in
 * silence, with the card showing nothing at all.
 */
internal fun phaseForEmptyQueue(
    collectionRequested: Boolean,
    collectionEnqueued: Boolean
): LikesOfflinePhase =
    if (collectionRequested && !collectionEnqueued) LikesOfflinePhase.WAITING_LIST
    else LikesOfflinePhase.IDLE

/**
 * Whether the collection still has to be read and queued.
 *
 * The request and the queue are two facts, and only the second says the promise was kept. Asking
 * again was gated on the queue being empty, so a single like sitting in it made the app drain that
 * like, find the queue empty and conclude the collection had been served — while it never had. The
 * card then waited for a list that had already arrived, with nothing left to trigger it.
 */
internal fun collectionNeedsAsking(collectionRequested: Boolean, collectionEnqueued: Boolean): Boolean =
    collectionRequested && !collectionEnqueued
