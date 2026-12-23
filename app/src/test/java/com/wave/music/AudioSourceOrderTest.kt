package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source order is the user's until they change it. Qobuz above YouTube Music is a fresh-install
 * default and a one-time migration (`qobuz_order_v1`), never a rule re-applied on every load or
 * every reorder — that made the arrangement the user picked impossible to keep.
 */
class AudioSourceOrderTest {

    private val qobuz = AudioSourceId.Qobuz
    private val youtube = AudioSourceId.YouTubeMusic

    @Test
    fun aFreshInstallPutsQobuzAboveYouTubeMusic() {
        val defaults = AudioSourceSettings().order
        assertTrue(
            "a new install must start with Qobuz above YouTube Music",
            defaults.indexOf(qobuz) in 0 until defaults.indexOf(youtube)
        )
    }

    @Test
    fun theMigrationMovesQobuzAboveYouTubeMusicOnce() {
        val stored = listOf(AudioSourceId.Downloads, youtube, qobuz, AudioSourceId.MuzoData)
        val migrated = resolveStoredOrder(stored, AudioSourceSettings().order, alreadyMigrated = false)
        assertTrue(
            "an order saved before the migration still gets Qobuz above YouTube Music",
            migrated.indexOf(qobuz) < migrated.indexOf(youtube)
        )
    }

    /** The reported defect: YouTube Music could never be placed above Qobuz. */
    @Test
    fun anOrderChosenAfterTheMigrationIsNotRewritten() {
        val chosen = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            youtube,
            qobuz,
            AudioSourceId.MuzoData
        )
        val loaded = resolveStoredOrder(chosen, AudioSourceSettings().order, alreadyMigrated = true)
        assertEquals("a stored order must load back exactly as the user left it", chosen, loaded)
    }

    /** The same defect on the write path: the reorder used to be reverted before it was saved. */
    @Test
    fun reorderingYouTubeAboveQobuzIsKept() {
        val existing = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            qobuz,
            youtube,
            AudioSourceId.MuzoData
        )
        val dragged = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            youtube,
            qobuz,
            AudioSourceId.MuzoData
        )
        val merged = mergeReorderedSources(dragged, existing)
        assertEquals("dragging YouTube Music above Qobuz must survive", dragged, merged)
    }

    /**
     * Pins why the defect existed: composing the old policy onto the merged reorder silently
     * reverted it, so `setOrder` returned without persisting and the screen reloaded the old
     * arrangement. Reintroducing that composition fails here.
     */
    @Test
    fun applyingTheOldPolicyToAMergedReorderWouldRevertIt() {
        val existing = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            qobuz,
            youtube,
            AudioSourceId.MuzoData
        )
        val dragged = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            youtube,
            qobuz,
            AudioSourceId.MuzoData
        )
        val merged = mergeReorderedSources(dragged, existing)
        assertEquals(dragged, merged)
        assertEquals(
            "the pre-fix path forced this back to the previous arrangement",
            existing,
            ensureQobuzBeforeYouTube(merged)
        )
    }

    @Test
    fun aReorderKeepsSourcesTheUiDidNotSend() {
        val existing = AudioSourceId.entries
        val visibleOnly = listOf(AudioSourceId.LocalFiles, AudioSourceId.YouTubeMusic)
        val merged = mergeReorderedSources(visibleOnly, existing)
        assertEquals(visibleOnly, merged.take(visibleOnly.size))
        assertEquals(
            "sources absent from the reorder are appended, never dropped",
            AudioSourceId.entries.toSet(),
            merged.toSet()
        )
    }

    @Test
    fun aStoredOrderIsNotPaddedIntoTheDefaultArrangement() {
        val chosen = listOf(youtube, qobuz)
        val loaded = resolveStoredOrder(chosen, AudioSourceSettings().order, alreadyMigrated = true)
        assertEquals(chosen, loaded.take(chosen.size))
    }
}
