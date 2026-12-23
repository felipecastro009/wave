package com.wave.music

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The sleep timer must outlive the UI.
 *
 * Playback is process/service-scoped: swiping the app away keeps the music going. The countdown
 * used to live on `viewModelScope`, so it was cancelled exactly in the scenario the timer exists
 * for — phone locked in recents, music still playing, and no pause at the end.
 *
 * Time is injected (a fake clock plus a tick that advances it instead of waiting), so a thirty
 * minute timer runs in milliseconds and the assertions are exact.
 */
class SleepTimerTest {

    private class FakeClock(start: Long = 1_700_000_000_000L) {
        val millis = AtomicLong(start)
        fun now(): Long = millis.get()
        fun advance(by: Long) {
            millis.addAndGet(by)
        }
    }

    private class FakeStore : SleepTimerStore {
        @Volatile var snapshot: SleepTimerSnapshot? = null
        override fun read(): SleepTimerSnapshot? = snapshot
        override fun write(snapshot: SleepTimerSnapshot?) {
            this.snapshot = snapshot
        }
    }

    /**
     * [gate] turns the ticker into a step-by-step control: time only moves when the test releases
     * one unit, which keeps the countdown value deterministic while the coroutine is in flight.
     */
    private class Harness(
        private val clock: FakeClock,
        store: SleepTimerStore = FakeStore(),
        private val gate: Channel<Unit>? = null
    ) {
        val scope: CoroutineScope = CoroutineScope(SupervisorJob())
        val expired = AtomicInteger(0)
        val timer = SleepTimerController(
            scope = scope,
            store = store,
            now = clock::now,
            onExpired = { expired.incrementAndGet() },
            tick = { ms ->
                gate?.receive()
                clock.advance(ms)
                if (gate == null) yield()
            }
        )

        /** Lets the countdown run to its end on the process scope. */
        suspend fun runToCompletion() {
            scope.coroutineContext[Job]?.children?.forEach { it.join() }
        }

        fun tearDown() = scope.cancel()
    }

    @Test
    fun countdownReachesZeroAndExpiresOnce() = runBlocking {
        val clock = FakeClock()
        val store = FakeStore()
        val h = Harness(clock, store)

        h.timer.set(1)
        assertEquals("a one minute timer starts at 60 seconds", 60, h.timer.remainingSeconds.value)
        assertEquals("the armed timer is written before it starts ticking", 60_000L, store.snapshot?.remainingMs)

        h.runToCompletion()

        assertEquals("expiry pauses exactly once", 1, h.expired.get())
        assertNull("the countdown clears when it ends", h.timer.remainingSeconds.value)
        assertNull("a finished timer is not re-armed after a restart", store.snapshot)
        assertEquals("one minute of clock time elapsed", 60_000L, clock.now() - 1_700_000_000_000L)
        h.tearDown()
    }

    @Test
    fun theDisplayedCountdownTicksDownWhileItRuns() = runBlocking {
        val clock = FakeClock()
        // One second per released tick, so the visible countdown can be observed between ticks.
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val h = Harness(clock, gate = gate)
        h.timer.set(10)
        assertEquals(600, h.timer.remainingSeconds.value)

        gate.send(Unit)
        withTimeout(2_000) { h.timer.remainingSeconds.first { it == 599 } }
        gate.send(Unit)
        withTimeout(2_000) { h.timer.remainingSeconds.first { it == 598 } }
        assertEquals("one second of clock time per published second", 2_000L, clock.now() - 1_700_000_000_000L)
        h.tearDown()
    }

    @Test
    fun cancellingStopsTheCountdownAndItsPersistence() = runBlocking {
        val clock = FakeClock()
        val store = FakeStore()
        val h = Harness(clock, store)

        h.timer.set(30)
        assertEquals(1_800, h.timer.remainingSeconds.value)
        assertEquals(1_800_000L, store.snapshot?.remainingMs)

        h.timer.set(null)

        assertNull("cancel is immediate", h.timer.remainingSeconds.value)
        assertNull("a cancelled timer must not come back after a restart", store.snapshot)
        h.runToCompletion()
        assertEquals("nothing fires after a cancel", 0, h.expired.get())
        h.tearDown()
    }

    @Test
    fun reArmingReplacesThePreviousCountdown() = runBlocking {
        val clock = FakeClock()
        val store = FakeStore()
        // The gate keeps the published countdown still: without it the uncapped ticker drains the
        // fake clock faster than this thread can read it, and the assertion below measures whatever
        // the machine happened to reach instead of what re-arming decided.
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val h = Harness(clock, store, gate)

        h.timer.set(30)
        yield()
        h.timer.set(15)
        assertEquals(900, h.timer.remainingSeconds.value)
        assertEquals(900_000L, store.snapshot?.remainingMs)

        // Drive the replacement to its end. The surplus is not a magic number: the countdown being
        // replaced can still claim the tick it was already parked on when the cancellation lands,
        // and that second of clock time is spent by a timer that no longer exists. Feeding exactly
        // the 900 seconds of the new timer left it one short, and a countdown waiting on its gate
        // never finishes — the test hung instead of failing.
        repeat(1_000) { gate.send(Unit) }
        h.runToCompletion()
        assertEquals("only the second timer fires", 1, h.expired.get())
        h.tearDown()
    }

    @Test
    fun countdownSurvivesTheUiScopeBeingCancelled() = runBlocking {
        val clock = FakeClock()
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val h = Harness(clock, gate = gate)
        val viewModel = CoroutineScope(SupervisorJob())

        h.timer.set(15)
        assertEquals(900, h.timer.remainingSeconds.value)

        // The Activity is gone: the model scope dies, the process runtime's does not.
        viewModel.cancel()
        yield()
        assertEquals("teardown alone does not fire the timer", 0, h.expired.get())
        assertEquals("the timer is still armed after teardown", 900, h.timer.remainingSeconds.value)

        repeat(900) { gate.send(Unit) }
        h.runToCompletion()
        assertEquals("the timer fired after the UI scope was gone", 1, h.expired.get())
        assertNull(h.timer.remainingSeconds.value)
        h.tearDown()
    }

    @Test
    fun aNewProcessReArmsTheRemainingTimeFromDisk() = runBlocking {
        val clock = FakeClock()
        val store = FakeStore()

        // The first process arms the timer and dies without its clock moving any further.
        val first = Harness(clock, store, Channel(Channel.UNLIMITED))
        first.timer.set(30)
        first.tearDown()

        clock.advance(10 * 60_000L) // ten minutes pass with the app gone

        // The new process starts with the clock frozen at the gate, so the re-armed value is exact.
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val h = Harness(clock, store, gate)
        h.timer.restore()
        assertEquals("ten of the thirty minutes were spent dead", 1_200, h.timer.remainingSeconds.value)

        val resumedAt = clock.now()
        // 1200 one-second ticks drain the remaining twenty minutes.
        repeat(1_200) { gate.send(Unit) }
        h.runToCompletion()

        assertEquals("only the re-armed timer fires", 1, h.expired.get())
        assertEquals(0, first.expired.get())
        assertEquals("the remaining twenty minutes ran in the new process", 1_200_000L, clock.now() - resumedAt)
        h.tearDown()
    }

    @Test
    fun aTimerThatExpiredWhileTheProcessWasDeadIsClearedAndReported() = runBlocking {
        val clock = FakeClock()
        val store = FakeStore()
        store.write(SleepTimerSnapshot(remainingMs = 5 * 60_000L, savedAtEpochMs = clock.now()))
        clock.advance(6 * 60_000L)

        val h = Harness(clock, store)
        h.timer.restore()

        assertEquals("the runtime is told, so it can make sure nothing plays on", 1, h.expired.get())
        assertNull(h.timer.remainingSeconds.value)
        assertNull("the stale timer is removed", store.snapshot)
        h.tearDown()
    }

    @Test
    fun aWallClockThatMovedBackwardsCannotExtendTheTimer() = runBlocking {
        val clock = FakeClock()
        val store = FakeStore()
        store.write(SleepTimerSnapshot(remainingMs = 30 * 60_000L, savedAtEpochMs = clock.now()))
        clock.advance(-60 * 60_000L) // the user fixed the clock, or DST went backwards

        val h = Harness(clock, store)
        h.timer.restore()

        assertEquals("the timer keeps what was written, never more", 1_800, h.timer.remainingSeconds.value)
        assertEquals(0, h.expired.get())
        h.tearDown()
    }
}
