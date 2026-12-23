// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** What an armed timer looks like on disk: how much was left and when that was written. */
internal data class SleepTimerSnapshot(val remainingMs: Long, val savedAtEpochMs: Long)

internal interface SleepTimerStore {
    fun read(): SleepTimerSnapshot?
    fun write(snapshot: SleepTimerSnapshot?)

    /** Nothing survives: the simulated engine lives inside the UI model anyway. */
    object None : SleepTimerStore {
        override fun read(): SleepTimerSnapshot? = null
        override fun write(snapshot: SleepTimerSnapshot?) = Unit
    }
}

internal class PrefsSleepTimerStore(private val prefs: SharedPreferences) : SleepTimerStore {
    override fun read(): SleepTimerSnapshot? {
        if (!prefs.contains(KEY_SAVED_AT)) return null
        val remaining = prefs.getLong(KEY_REMAINING, 0L)
        if (remaining <= 0L) return null
        return SleepTimerSnapshot(remaining, prefs.getLong(KEY_SAVED_AT, 0L))
    }

    override fun write(snapshot: SleepTimerSnapshot?) {
        // apply(), never commit(): arming and cancelling happen on the main thread. A write lost to
        // an immediate process kill only means the timer does not re-arm, which is the safe side.
        prefs.edit {
            if (snapshot == null) {
                remove(KEY_REMAINING)
                remove(KEY_SAVED_AT)
            } else {
                putLong(KEY_REMAINING, snapshot.remainingMs)
                putLong(KEY_SAVED_AT, snapshot.savedAtEpochMs)
            }
        }
    }

    private companion object {
        const val KEY_REMAINING = "remaining_ms"
        const val KEY_SAVED_AT = "saved_at_epoch_ms"
    }
}

/**
 * Sleep timer that must outlive the UI model.
 *
 * Playback is process/service-scoped ([WavePlaybackRuntime]) and keeps running after the Activity
 * and the ViewModel are gone, so a countdown owned by `viewModelScope` was cancelled exactly in the
 * case the timer exists for: the user locks the phone and expects the music to stop by itself.
 * This controller ticks on whatever scope it is given (the process runtime in production), persists
 * the remaining time so a process restart re-arms it, and pauses through [onExpired] instead of
 * through the UI.
 *
 * Time is read from [now] and waited through [tick], both injectable so the countdown is
 * deterministic in tests.
 */
internal class SleepTimerController(
    private val scope: CoroutineScope,
    private val store: SleepTimerStore = SleepTimerStore.None,
    private val now: () -> Long = System::currentTimeMillis,
    private val onExpired: () -> Unit,
    private val tickMs: Long = 1_000L,
    private val tick: suspend (Long) -> Unit = { delay(it) }
) {
    private val _remainingSeconds = MutableStateFlow<Int?>(null)

    /** Remaining whole seconds, or null when no timer is armed. Drives every countdown label. */
    val remainingSeconds: StateFlow<Int?> = _remainingSeconds.asStateFlow()

    private var job: Job? = null
    private var deadlineMs = 0L

    /** Arm for [minutes]; null or a non-positive value cancels. */
    fun set(minutes: Int?) {
        if (minutes == null || minutes <= 0) {
            cancel()
            return
        }
        job?.cancel()
        arm(minutes * 60_000L)
    }

    fun cancel() {
        job?.cancel()
        job = null
        deadlineMs = 0L
        _remainingSeconds.value = null
        store.write(null)
    }

    /**
     * Re-arms from disk after a process restart. The remaining time shrinks by how long the process
     * was gone; a wall clock that moved backwards cannot extend the timer past what was written.
     * A timer that ran out while the process was dead is cleared and reported as expired, so the
     * runtime can make sure nothing starts playing again under an already-finished timer.
     */
    fun restore() {
        val saved = store.read() ?: return
        val elapsed = (now() - saved.savedAtEpochMs).coerceAtLeast(0L)
        val remaining = (saved.remainingMs - elapsed).coerceIn(0L, saved.remainingMs)
        if (remaining <= 0L) {
            cancel()
            onExpired()
            return
        }
        job?.cancel()
        arm(remaining)
    }

    private fun arm(remainingMs: Long) {
        deadlineMs = now() + remainingMs
        store.write(SleepTimerSnapshot(remainingMs, now()))
        publish(remainingMs)
        job = scope.launch {
            while (true) {
                val left = deadlineMs - now()
                if (left <= 0L) break
                tick(minOf(left, tickMs))
                publish(deadlineMs - now())
            }
            deadlineMs = 0L
            _remainingSeconds.value = null
            store.write(null)
            onExpired()
        }
    }

    private fun publish(remainingMs: Long) {
        if (remainingMs <= 0L) {
            _remainingSeconds.value = null
            return
        }
        _remainingSeconds.value = ceil(remainingMs / 1_000.0).toInt()
    }
}
