package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class QueueProvenanceTest {

    @Test fun anEntryNobodyDeclaredIsUnknown() {
        // The app opens on a queue the engine built from the catalog, and it declares nothing.
        val provenance = QueueProvenance()
        assertEquals(EntryOrigin.Unknown, provenance.originOf(0L, "queue:0"))
        assertEquals(PlayStrategy.UNKNOWN, provenance.originOf(0L, "queue:0").strategyId)
    }

    @Test fun anInstalledQueueAnswersWithItsOwnStrategyAndNoRank() {
        val provenance = QueueProvenance()
        provenance.installed(4L, PlayStrategy.MANUAL)
        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), provenance.originOf(4L, "play:2"))
        assertEquals(4L, provenance.installedGeneration)
    }

    @Test fun aDeclaredEntryKeepsItsRankAndTheRestKeepsTheQueueDefault() {
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.TrackSeed)
        provenance.installed(4L, strategy)
        provenance.record(4L, "radio:0", EntryOrigin(strategy, 7))
        assertEquals(EntryOrigin(strategy, 7), provenance.originOf(4L, "radio:0"))
        // Every entry of a generated queue is declared, so an undeclared one falls back to the
        // queue's own strategy — not to a rank it never had.
        assertEquals(EntryOrigin(strategy, -1), provenance.originOf(4L, "radio:1"))
    }

    @Test fun selectingAnEntryInTheSameQueueKeepsTheOrigins() {
        // `playQueued` bumps the generation without replacing the queue. Dropping the origins there
        // would erase the radio that produced the entry the listener just tapped.
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        provenance.installed(4L, strategy)
        provenance.record(4L, "radio:3", EntryOrigin(strategy, 2))
        provenance.reselecting(4L)
        provenance.settleReselection(5L)
        assertEquals(EntryOrigin(strategy, 2), provenance.originOf(5L, "radio:3"))
        assertEquals(EntryOrigin(strategy, -1), provenance.originOf(5L, "radio:9"))
    }

    @Test fun aReadInsideTheReselectionDoesNotEraseTheQueue() {
        // The collector is resumed inside the install, so the new generation is read *before* the
        // caller that issued the selection can say the queue stayed the same. Adopted as unknown,
        // that read cleared the index — and every entry of the radio queue, not just the tapped one,
        // lost its producer. The declaration goes first for the same reason `declaring` does.
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.TrackSeed)
        provenance.installed(4L, strategy)
        provenance.record(4L, "radio:1", EntryOrigin(strategy, 5))
        provenance.reselecting(4L)

        assertEquals(EntryOrigin(strategy, 5), provenance.originOf(5L, "radio:1"))
        provenance.settleReselection(5L)

        assertEquals(EntryOrigin(strategy, 5), provenance.originOf(5L, "radio:1"))
        assertEquals("a fila inteira continua da rádio", EntryOrigin(strategy, -1), provenance.originOf(5L, "radio:2"))
    }

    @Test fun aReselectionThatFoundNothingDoesNotLendTheNextInstallItsOldQueue() {
        // The id is no longer in the queue: nothing moved. A pending re-selection left behind would
        // make the next generation — a real install — inherit the map of the previous queue.
        val provenance = QueueProvenance()
        provenance.installed(4L, PlayStrategy.MANUAL)
        provenance.record(4L, "play:0", EntryOrigin(PlayStrategy.MANUAL, -1))
        provenance.reselecting(4L)
        provenance.settleReselection(null)
        assertEquals(EntryOrigin.Unknown, provenance.originOf(6L, "play:0"))
    }

    @Test fun aQueueTheIndexDidNotDescribeIsNotLentTheProducerOfThePreviousOne() {
        // A queue installed outside the model — the notification without an interface, a restore —
        // never declares itself, and the index keeps describing the queue before it. Selecting an
        // entry of that queue must not carry the old producer over: the ids look the same, the queue
        // is not.
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        provenance.installed(4L, strategy)
        provenance.record(4L, "radio:0", EntryOrigin(strategy, 3))
        // The engine is already on generation 9 when the listener taps an entry of it.
        provenance.reselecting(9L)
        provenance.settleReselection(10L)
        assertEquals(EntryOrigin.Unknown, provenance.originOf(10L, "radio:0"))
        assertEquals(10L, provenance.installedGeneration)
    }

    @Test fun aWriteForAGenerationThatWasReplacedDoesNotRollTheIndexBack() {
        // The autoplay's append arrives after the queue moved on. Writing it into the generation it
        // was read for would clear the index of the queue that is playing.
        val provenance = QueueProvenance()
        provenance.installed(4L, PlayStrategy.MANUAL)
        provenance.record(9L, "play:1", EntryOrigin(PlayStrategy.AUTOPLAY, 3))
        provenance.installed(9L, PlayStrategy.MANUAL)
        provenance.record(4L, "play:0", EntryOrigin(PlayStrategy.AUTOPLAY, 7))
        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), provenance.originOf(9L, "play:0"))
        assertEquals(9L, provenance.installedGeneration)
    }

    @Test fun aDeclarationThatNeverSettledIsNotWhatAReselectionAdopts() {
        // `declaring` and `settle` are two halves of one install. If the install never returns — an
        // exception on the way — the declaration is left behind, and the next read inside a
        // re-selection found it pending: it applied a queue nobody installed over a selection that
        // stays inside the queue that is playing. Each declaration clears the other's leftovers.
        val provenance = QueueProvenance()
        val radio = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        provenance.declaring(radio, mapOf("radio:0" to 2))
        provenance.reselecting(0L)
        assertEquals(EntryOrigin.Unknown, provenance.originOf(1L, "radio:0"))
        assertEquals(1L, provenance.installedGeneration)
    }

    @Test fun aNewInstallationForgetsThePreviousQueue() {
        // A new selection reuses `radio:0` for a track the radio never offered.
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.Discovery)
        provenance.installed(4L, strategy)
        provenance.record(4L, "radio:0", EntryOrigin(strategy, 12))
        provenance.installed(5L, PlayStrategy.MANUAL)
        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), provenance.originOf(5L, "radio:0"))
    }

    @Test fun aReadOfTheQueueThatWasReplacedDoesNotEraseTheOneThatIsPlaying() {
        // The collector is resumed inside the install, but a close can arrive late — after the queue
        // has moved on. Reading the entry that was replaced answers unknown for its own generation
        // and, above all, does not roll the index back: doing that used to clear the map of the queue
        // that is playing, and every entry after the late close lost its producer.
        val provenance = QueueProvenance()
        provenance.installed(4L, PlayStrategy.MANUAL)
        provenance.record(4L, "play:0", EntryOrigin(PlayStrategy.MANUAL, -1))
        val radio = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        provenance.declaring(radio, mapOf("play:0" to 2))
        provenance.settle(5L)
        assertEquals(EntryOrigin.Unknown, provenance.originOf(4L, "play:0"))
        assertEquals(5L, provenance.installedGeneration)
        assertEquals(EntryOrigin(radio, 2), provenance.originOf(5L, "play:0"))
    }

    @Test fun aGenerationNobodyDeclaredReadsAsUnknownAndIsAdopted() {
        // A queue restored after the process died: same ids, no map. It is not the choice that put
        // those ids there, so the read answers unknown instead of inheriting `manual`.
        val provenance = QueueProvenance()
        provenance.installed(4L, PlayStrategy.MANUAL)
        provenance.record(4L, "play:0", EntryOrigin(PlayStrategy.MANUAL, -1))
        assertEquals(EntryOrigin.Unknown, provenance.originOf(9L, "play:0"))
        assertEquals(9L, provenance.installedGeneration)
    }

    @Test fun anEntryDeclaredBeforeTheQueueIsReadStillLandsInTheQueueThatIsPlaying() {
        // The autoplay appends to a restored queue whose generation the model never declared, and
        // the append arrives before any read of that queue. Written into the previous generation's
        // map, it would be dropped by the first read — and the autoplay would vanish from the metric
        // exactly in the session where it is the only policy that ran.
        val provenance = QueueProvenance()
        provenance.installed(4L, PlayStrategy.MANUAL)
        provenance.record(9L, "play:1", EntryOrigin(PlayStrategy.AUTOPLAY, 3))
        assertEquals(EntryOrigin(PlayStrategy.AUTOPLAY, 3), provenance.originOf(9L, "play:1"))
        // And the queue it adopted is unknown for everything else, including the entry it replaced.
        assertEquals(EntryOrigin.Unknown, provenance.originOf(9L, "play:0"))
    }

    @Test fun theCeilingDropsTheOldestEntryNotTheNewest() {
        val provenance = QueueProvenance(capacity = 2)
        provenance.installed(4L, PlayStrategy.MANUAL)
        provenance.record(4L, "a", EntryOrigin(PlayStrategy.AUTOPLAY, 0))
        provenance.record(4L, "b", EntryOrigin(PlayStrategy.AUTOPLAY, 1))
        provenance.record(4L, "c", EntryOrigin(PlayStrategy.AUTOPLAY, 2))
        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), provenance.originOf(4L, "a"))
        assertEquals(EntryOrigin(PlayStrategy.AUTOPLAY, 1), provenance.originOf(4L, "b"))
        assertEquals(EntryOrigin(PlayStrategy.AUTOPLAY, 2), provenance.originOf(4L, "c"))
    }

    @Test fun aDeclarationInFlightIsWhatTheFirstEntrySees() {
        // The collector is resumed inside the install, so the first entry of a queue is read before
        // the engine has even assigned the generation. The declaration has to be there already.
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.TrackSeed)
        provenance.declaring(strategy, mapOf("radio:0" to 4, "radio:1" to 9))

        assertEquals(EntryOrigin(strategy, 4), provenance.originOf(7L, "radio:0"))
        assertEquals(EntryOrigin(strategy, 9), provenance.originOf(7L, "radio:1"))
        // And the entry the listener opened with its declaration consumed is not re-declared later.
        provenance.settle(7L)
        assertEquals(EntryOrigin(strategy, 4), provenance.originOf(7L, "radio:0"))
    }

    @Test fun aDeclarationForAQueueThatWasNotInstalledIsDropped() {
        // Nothing playable: the engine kept the current queue, and the declaration belongs to a queue
        // that never existed. Keeping it would label the next real install with the wrong policy.
        val provenance = QueueProvenance()
        provenance.declaring(PlayStrategy.radio(RadioGenerator.RadioMode.Discovery), mapOf("radio:0" to 1))
        provenance.settle(null)
        assertEquals(EntryOrigin.Unknown, provenance.originOf(8L, "radio:0"))
    }

    @Test fun aDeclarationNobodyReadIsAppliedWhenTheInstallSettles() {
        val provenance = QueueProvenance()
        val strategy = PlayStrategy.AUTOPLAY
        provenance.declaring(strategy, mapOf("e1" to 2))
        provenance.settle(6L)
        assertEquals(EntryOrigin(strategy, 2), provenance.originOf(6L, "e1"))
        assertEquals(EntryOrigin(strategy, -1), provenance.originOf(6L, "e2"))
    }

    @Test fun everyStrategyLabelIsNonBlankAndVersioned() {
        // Invariante 4 do contrato: todo evento escrito pela versão nova tem `strategyId` não vazio.
        val labels = listOf(
            PlayStrategy.AUTOPLAY, PlayStrategy.MANUAL, PlayStrategy.RESTORED, PlayStrategy.UNKNOWN
        ) + RadioGenerator.RadioMode.entries.map(PlayStrategy::radio)
        assertEquals(labels.size, labels.filter(String::isNotBlank).distinct().size)
        assertNotEquals(PlayStrategy.MANUAL, PlayStrategy.radio(RadioGenerator.RadioMode.TrackSeed))
    }
}
