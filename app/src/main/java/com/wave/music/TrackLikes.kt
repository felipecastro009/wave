package com.wave.music

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One observable source for track likes. Local favorites remain the offline source; the remote
 * set is the account's liked-video page(s), keyed by the exact video id. A per-key worker coalesces
 * taps into the final desired state and serializes remote work against library reads.
 */
internal class TrackLikesManager(
    private val scope: CoroutineScope,
    private val localLiked: () -> Set<String>,
    private val localSet: suspend (key: String, track: Track?, liked: Boolean) -> Unit,
    private val rateRemote: suspend (track: Track, liked: Boolean) -> Boolean,
    private val fetchRemotePage: suspend (CatalogCursor?) -> CatalogResult<Track>,
    private val accountActive: () -> Boolean,
    private val accountGeneration: () -> Long,
    private val onWarning: (Track) -> Unit = {},
    /**
     * Called once per like that actually reached [liked]: after both the local favorite and the
     * account agreed on the new state. The offline-likes trigger listens here, so a tap that is
     * reverted by a failure never queues a download.
     */
    private val onLikeChanged: (Track, Boolean) -> Unit = { _, _ -> }
) {
    private val _remoteTracks = MutableStateFlow<List<Track>>(emptyList())
    val remoteTracks: StateFlow<List<Track>> = _remoteTracks.asStateFlow()
    private val _pending = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val pending: StateFlow<Map<String, Boolean>> = _pending.asStateFlow()
    private val _localOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val localOverrides: StateFlow<Map<String, Boolean>> = _localOverrides.asStateFlow()

    private val remoteMutex = Mutex()
    private val stateLock = Any()
    private val remote = LinkedHashMap<String, Track>()
    private var remoteLoadedOnce = false
    private val remoteCompleteState = MutableStateFlow(!accountActive())

    /**
     * Whether the account's liked pages have been read to the end. A caller that needs the whole
     * collection — the offline-likes batch promises a size — waits for this before starting.
     */
    val complete: StateFlow<Boolean> = remoteCompleteState.asStateFlow()

    private var remoteComplete: Boolean
        get() = remoteCompleteState.value
        set(value) { remoteCompleteState.value = value }

    private var remoteCursor: CatalogCursor? = null
    private var remoteGeneration = -1L
    private var refreshIds: MutableSet<String>? = null
    private val overrides = LinkedHashMap<String, RemoteOverride>()
    private val seenTokens = mutableSetOf<String>()
    private data class RemoteOverride(val track: Track, val liked: Boolean)
    private val jobs = ConcurrentHashMap<String, Job>()

    fun toggle(key: String, track: Track) {
        if (!key.startsWith("track:")) return
        val current = _pending.value[key] ?: effective(key, track)
        _pending.update { it + (key to !current) }
        startWorker(key, track)
    }

    fun remoteTrackFor(key: String): Track? =
        remoteTracks.value.firstOrNull { libraryKey(LibraryKind.Track, it.id) == key }

    /**
     * The account refused this like, so it is not a like here either.
     *
     * Every layer that was told it was one has to say so: the remote list, the override the tap
     * created, a tap still queued, and the refresh set. Left behind, the heart stayed lit on a track
     * the account had just refused, the track stayed in the liked list, and the next offline batch
     * downloaded it again — the same write the account had already rejected, forever.
     */
    fun forgetRemoteLike(trackId: String) {
        val key = libraryKey(LibraryKind.Track, trackId)
        jobs.remove(key)?.cancel()
        synchronized(stateLock) {
            overrides.remove(trackId)
            remote.remove(trackId)
            refreshIds?.remove(trackId)
            _remoteTracks.value = remote.values.toList()
            _pending.update { it - key }
            _localOverrides.update { it - key }
        }
    }

    fun resetRemote() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        synchronized(stateLock) {
            remote.clear()
            _remoteTracks.value = emptyList()
            _pending.value = emptyMap()
            remoteLoadedOnce = false
            remoteComplete = !accountActive()
            remoteCursor = null
            remoteGeneration = accountGeneration()
            refreshIds = null
            overrides.clear()
            seenTokens.clear()
        }
    }

    suspend fun loadFirstPage(forceRefresh: Boolean = false): Boolean = remoteMutex.withLock {
        loadFirstPageLocked(forceRefresh)
    }

    suspend fun ensureRemoteComplete(): Boolean = remoteMutex.withLock { ensureRemoteCompleteLocked() }

    /**
     * Puts the account's liked pages on screen from disk, before any request.
     *
     * Never overwrites what a request already returned: a cache that arrives after the network is
     * older news. [complete] comes from the cache's freshness, and it decides whether the seeded
     * list may stand for the whole collection — a stale one still shows, it just cannot claim to be
     * complete, so the next caller that needs everything reads the pages instead of trusting it.
     */
    fun seedFromCache(tracks: List<Track>, complete: Boolean): Boolean = synchronized(stateLock) {
        if (tracks.isEmpty() || remoteLoadedOnce || !accountActive()) return false
        remoteGeneration = accountGeneration()
        tracks.forEach { item ->
            val override = overrides[item.id]
            if (override?.liked != false) remote[item.id] = override?.track ?: item
        }
        _remoteTracks.value = remote.values.toList()
        // A stale seed leaves remoteLoadedOnce false on purpose: the next load must read the pages.
        remoteLoadedOnce = complete
        remoteComplete = complete
        remoteCursor = null
        refreshIds = null
        true
    }

    suspend fun awaitIdle() {
        while (true) {
            val snapshot = jobs.values.toList()
            if (snapshot.isEmpty()) return
            snapshot.forEach { it.join() }
        }
    }

    private fun startWorker(key: String, track: Track) {
        if (jobs[key]?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                work(key, track)
            } finally {
                val current = coroutineContext[Job]
                if (current != null) jobs.remove(key, current)
            }
        }
        jobs[key] = job
        job.start()
    }

    private fun effective(key: String, track: Track): Boolean =
        isLocalLiked(key) || (track.id.startsWith(YTM_PREFIX) && isRemoteLiked(track))

    private fun isLocalLiked(key: String): Boolean =
        _localOverrides.value[key] ?: localLiked().contains(key)

    private fun isRemoteLiked(track: Track): Boolean =
        remoteTracks.value.any { it.id == track.id }

    private suspend fun setLocal(key: String, track: Track, desired: Boolean) {
        val previous = _localOverrides.value[key]
        _localOverrides.update { it + (key to desired) }
        try {
            localSet(key, track, desired)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _localOverrides.update {
                if (previous == null) it - key else it + (key to previous)
            }
            throw e
        }
    }

    private suspend fun work(key: String, track: Track) {
        val remoteCapable = track.id.startsWith(YTM_PREFIX)
        while (true) {
            val target = _pending.value[key] ?: return
            val generation = accountGeneration()
            remoteMutex.withLock {
                try {
                    if (generation != accountGeneration()) return
                    if (remoteCapable && accountActive()) {
                        if (!ensureRemoteCompleteLocked()) {
                            if (_pending.value[key] == target) {
                                _pending.update { it - key }
                                onWarning(track)
                            }
                            return
                        }
                    }
                    if (generation != accountGeneration()) return
                    val localNow = isLocalLiked(key)
                    val remoteNow = remoteCapable && accountActive() && isRemoteLiked(track)
                    if (target == (localNow || remoteNow)) {
                        if (_pending.value[key] == target) _pending.update { it - key }
                        return@withLock
                    }
                    var changedLocal = false
                    if (localNow != target) {
                        try {
                            setLocal(key, track, target)
                            changedLocal = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (_pending.value[key] == target) {
                                _pending.update { it - key }
                                onWarning(track)
                            }
                            return@withLock
                        }
                    }
                    if (_pending.value[key] != target || generation != accountGeneration()) return@withLock
                    if (remoteCapable && accountActive() && remoteNow != target) {
                        val ok = try {
                            rateRemote(track, target)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                        if (generation != accountGeneration()) return@withLock
                        if (!ok) {
                            if (changedLocal) {
                                runCatching { setLocal(key, track, localNow) }
                            }
                            if (_pending.value[key] == target) {
                                _pending.update { it - key }
                                onWarning(track)
                                return@withLock
                            }
                            return@withLock
                        }
                        setRemoteLiked(track, target)
                        if (_pending.value[key] != target || generation != accountGeneration()) return@withLock
                    }
                    if (_pending.value[key] != target) return@withLock
                    _pending.update { it - key }
                    onLikeChanged(track, target)
                } finally {
                    // The mutex is released by withLock after this block.
                }
            }
            // If a newer tap arrived while this iteration was running, the loop picks it up.
            if (_pending.value[key] == null) return
        }
    }

    private suspend fun loadFirstPageLocked(forceRefresh: Boolean): Boolean {
        if (!accountActive()) return true
        val generation = accountGeneration()
        if (!forceRefresh && remoteLoadedOnce && remoteGeneration == generation) return true
        if (remoteGeneration != generation) clearRemoteLocked(generation)
        var result = try {
            fetchRemotePage(null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (generation != accountGeneration()) return false
        if (remoteLoadedOnce && _remoteTracks.value.isNotEmpty() &&
            (result is CatalogResult.Empty || (result is CatalogResult.Success && result.items.isEmpty()))) {
            delay(1_500L)
            if (generation != accountGeneration()) return false
            result = try {
                fetchRemotePage(null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
            if (generation != accountGeneration()) return false
        }
        val items = (result as? CatalogResult.Success)?.items.orEmpty().distinctBy(Track::id)
        if (remoteLoadedOnce && _remoteTracks.value.isNotEmpty() && items.isEmpty()) {
            return false
        }
        // The first page is a network read too. Counting only the continuations meant an account
        // whose likes fit in one page never counted a read, so it never wrote the cache back.
        // Counted inside the branches that carry an answer: a failed read is not a page.
        synchronized(stateLock) {
            when (result) {
                is CatalogResult.Success -> {
                    pageReads++
                    refreshIds = items.mapTo(LinkedHashSet()) { it.id }
                    applyRemoteItemsLocked(items)
                    remoteLoadedOnce = true
                    remoteCursor = result.next
                    remoteComplete = result.next == null
                    seenTokens.clear()
                    if (result.next == null) finishRefreshLocked()
                    remoteGeneration = generation
                }
                CatalogResult.Empty -> {
                    pageReads++
                    refreshIds = mutableSetOf()
                    finishRefreshLocked()
                    remoteLoadedOnce = true
                    remoteComplete = true
                    seenTokens.clear()
                    remoteGeneration = generation
                }
                else -> {
                    if (!remoteLoadedOnce) remoteComplete = false
                    return false
                }
            }
        }
        return true
    }

    /**
     * Pages this manager actually read from the account. A seed from the on-disk cache is not a
     * read, and the difference is what stops the cache's TTL from being renewed by its own seed.
     */
    @Volatile
    private var pageReads = 0
    val pagesReadFromNetwork: Int get() = pageReads

    private suspend fun ensureRemoteCompleteLocked(): Boolean {
        if (!accountActive()) return true
        val generation = accountGeneration()
        if (!remoteLoadedOnce || remoteGeneration != generation) {
            if (!loadFirstPageLocked(forceRefresh = false)) return false
        }
        if (remoteComplete) return true
        while (true) {
            val cursor = synchronized(stateLock) { remoteCursor } ?: return true
            val token = cursor.token
            if (token in seenTokens) return false
            val result = try {
                fetchRemotePage(cursor)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
            if (generation != accountGeneration()) return false
            when (result) {
                is CatalogResult.Success -> {
                    pageReads++
                    var finished = false
                    synchronized(stateLock) {
                        seenTokens += token
                        val items = result.items.distinctBy(Track::id)
                        refreshIds?.addAll(items.map { it.id })
                        applyRemoteItemsLocked(items)
                        remoteCursor = result.next
                        if (result.next == null) {
                            finishRefreshLocked()
                            finished = true
                        } else {
                            remoteComplete = false
                        }
                    }
                    if (finished) return true
                }
                CatalogResult.Empty -> {
                    synchronized(stateLock) {
                        seenTokens += token
                        finishRefreshLocked()
                    }
                    return true
                }
                else -> return false
            }
        }
    }

    private fun clearRemoteLocked(generation: Long) {
        synchronized(stateLock) {
            remote.clear()
            _remoteTracks.value = emptyList()
            remoteLoadedOnce = false
            remoteComplete = false
            remoteCursor = null
            remoteGeneration = generation
            refreshIds = null
            overrides.clear()
            seenTokens.clear()
        }
    }

    private fun applyRemoteItemsLocked(items: List<Track>) {
        items.forEach { item ->
            val override = overrides[item.id]
            if (override?.liked != false) remote[item.id] = override?.track ?: item
        }
        overrides.values.forEach { override ->
            if (override.liked) remote[override.track.id] = override.track
        }
        _remoteTracks.value = remote.values.toList()
    }

    private fun finishRefreshLocked() {
        val fetched = refreshIds
        if (fetched != null) {
            val kept = LinkedHashMap<String, Track>()
            remote.values.forEach { if (it.id in fetched) kept[it.id] = it }
            overrides.values.forEach { override ->
                if (override.liked) kept[override.track.id] = override.track
                else kept.remove(override.track.id)
            }
            remote.clear()
            remote.putAll(kept)
            _remoteTracks.value = kept.values.toList()
            overrides.entries.removeAll { (id, override) ->
                if (override.liked) id in fetched else id !in fetched
            }
        }
        refreshIds = null
        remoteCursor = null
        remoteComplete = true
    }

    private fun setRemoteLiked(track: Track, liked: Boolean) {
        synchronized(stateLock) {
            overrides[track.id] = RemoteOverride(track, liked)
            if (liked) {
                if (!remote.containsKey(track.id)) remote[track.id] = track
            } else {
                remote.remove(track.id)
            }
            _remoteTracks.value = remote.values.toList()
        }
    }
}
