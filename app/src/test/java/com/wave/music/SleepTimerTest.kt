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
     * The ticker is always gated: clock time moves only when a test releases a unit, so a published
     * countdown can be read before the clock advances under it.
     *
     * An ungated ticker advanced the fake clock in a loop with nothing to wait for, on a dispatcher
     * of its own. Whether it had already drained thirty minutes by the time an assertion ran was a
     * matter of scheduling — which is why these tests passed on a laptop and failed on a loaded CI
     * runner, measuring the machine instead of the timer.
     */
    private class Harness(
        private val clock: FakeClock,
        store: SleepTimerStore = FakeStore(),
        private val gate: Channel<Unit> = Channel(Channel.UNLIMITED)
    ) {
        val scope: CoroutineScope = CoroutineScope(SupervisorJob())
        val expired = AtomicInteger(0)
        val timer = SleepTimerController(
            scope = scope,
            store = store,
            now = clock::now,
            onExpired = { expired.incrementAndGet() },
            tick = { ms ->
                gate.receive()
                clock.advance(ms)
            }
        )

        /**
         * Releases [seconds] of clock time. A surplus is harmless — the countdown stops taking
         * ticks once it expires — and a countdown being replaced can still claim the tick it was
         * parked on when the cancellation lands, so a test that drives a countdown to its end
         * releases a little more than the countdown needs.
         */
        suspend fun spend(seconds: Int) {
            repeat(seconds) { gate.send(Unit) }
        }

        /** Lets the countdown run to its end on the process scope; a short budget fails, not hangs. */
        suspend fun runToCompletion() {
            withTimeout(30_000) { scope.coroutineContext[Job]?.children?.forEach { it.join() } }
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

        h.spend(60)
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
        val h = Harness(clock)
        h.timer.set(10)
        assertEquals(600, h.timer.remainingSeconds.value)

        h.spend(1)
        withTimeout(2_000) { h.timer.remainingSeconds.first { it == 599 } }
        h.spend(1)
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
        val h = Harness(clock, store)

        h.timer.set(30)
        yield()
        h.timer.set(15)
        assertEquals(900, h.timer.remainingSeconds.value)
        assertEquals(900_000L, store.snapshot?.remainingMs)

        // Drive the replacement to its end.
        h.spend(1_000)
        h.runToCompletion()
        assertEquals("only the second timer fires", 1, h.expired.get())
        h.tearDown()
    }

    @Test
    fun countdownSurvivesTheUiScopeBeingCancelled() = runBlocking {
        val clock = FakeClock()
        val h = Harness(clock)
        val viewModel = CoroutineScope(SupervisorJob())

        h.timer.set(15)
        assertEquals(900, h.timer.remainingSeconds.value)

        // The Activity is gone: the model scope dies, the process runtime's does not.
        viewModel.cancel()
        yield()
        assertEquals("teardown alone does not fire the timer", 0, h.expired.get())
        assertEquals("the timer is still armed after teardown", 900, h.timer.remainingSeconds.value)

        h.spend(1_000)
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
        val first = Harness(clock, store)
        first.timer.set(30)
        first.tearDown()

        clock.advance(10 * 60_000L) // ten minutes pass with the app gone

        // The new process starts with the clock frozen at the gate, so the re-armed value is exact.
        val h = Harness(clock, store)
        h.timer.restore()
        assertEquals("ten of the thirty minutes were spent dead", 1_200, h.timer.remainingSeconds.value)

        val resumedAt = clock.now()
        // 1200 one-second ticks drain the remaining twenty minutes.
        h.spend(1_300)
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
