package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audit that close the phase: how much of what this version wrote it cannot explain, and the
 * rates that carry the denominator they divide by.
 */
class EventAuditTest {
    private fun event(
        id: Int,
        surface: String = PlaySurface.SMART_RADIO,
        reason: String = PlayEndReason.COMPLETED,
        skippedEarly: Boolean = false,
        completion: Float = .95f,
        session: String = "s:1",
        trackId: String = "ytm:$id",
        strategy: String = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
    ) = PlayEventRow(
        trackId = trackId, artistKey = "artista", startedAtMs = id * 1_000L,
        playedMs = 180_000L, durationMs = 200_000L, completionRatio = completion,
        skippedEarly = skippedEarly, repeated = false, hourBucket = 10, sourceType = "RADIO",
        endReason = reason, surface = surface, sessionId = session, strategyId = strategy
    )

    private fun impression(session: String, trackId: String, position: Int = 0) = PlayImpressionRow(
        sessionId = session, strategyId = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites),
        queuePosition = position, trackId = trackId, shownAtMs = 0L, generationLatencyMs = 1_200L
    )

    @Test fun theLegacyRowsAreOutsideBothSidesOfEveryNumber() {
        val report = auditEvents(
            events = listOf(
                event(1, reason = PlayEndReason.UNKNOWN_LEGACY),
                event(2, reason = PlayEndReason.UNKNOWN_LEGACY),
                event(3, reason = PlayEndReason.UNKNOWN),
                event(4)
            ),
            v2 = true
        )
        assertEquals(2, report.events)
        assertEquals(2, report.legacyEvents)
        // Dividing by all four would blame the new version for reasons nobody observed in the old.
        assertEquals(.5f, report.unknownShare!!, .001f)
    }

    @Test fun aSurfaceThatCannotExplainItselfShowsUpByItself() {
        val report = auditEvents(
            events = listOf(
                event(1, reason = PlayEndReason.UNKNOWN),
                event(2, reason = PlayEndReason.UNKNOWN),
                event(3, reason = PlayEndReason.UNKNOWN),
                event(4),
                event(5, surface = PlaySurface.LIBRARY),
                event(6, surface = PlaySurface.LIBRARY)
            ),
            v2 = true
        )
        assertEquals(.5f, report.unknownShare!!, .001f)
        assertEquals(listOf(PlaySurface.SMART_RADIO, PlaySurface.LIBRARY), report.bySurface.map { it.surface })
        assertEquals(.75f, report.bySurface[0].unknownShare!!, .001f)
        assertEquals(0f, report.bySurface[1].unknownShare!!, .001f)
    }

    @Test fun theBudgetIsFivePercentOfWhatThisVersionWrote() {
        val atTheEdge = auditEvents(events = (1..20).map { event(it, reason = if (it == 1) PlayEndReason.UNKNOWN else PlayEndReason.COMPLETED) }, v2 = true)
        assertTrue(atTheEdge.withinUnknownBudget!!)
        assertEquals(.05f, atTheEdge.unknownShare!!, .001f)

        val overTheEdge = auditEvents(events = (1..20).map { event(it, reason = if (it <= 2) PlayEndReason.UNKNOWN else PlayEndReason.COMPLETED) }, v2 = true)
        assertFalse(overTheEdge.withinUnknownBudget!!)
    }

    @Test fun withTheFlagOffNothingThatDependsOnTheNewColumnsIsReported() {
        // The rollback build keeps writing and stops reading. It must not report a zero that looks
        // like a measurement.
        val report = auditEvents(
            events = listOf(event(1, reason = PlayEndReason.UNKNOWN, skippedEarly = true), event(2)),
            impressions = listOf(impression("s:1", "ytm:1")),
            v2 = false
        )
        assertEquals(2, report.events)
        assertNull(report.unknownShare)
        assertNull(report.shownEarlySkipRate)
        assertNull(report.shown)
        assertNull(report.tried)
        assertNull(report.acceptanceRate)
        assertNull(report.withinUnknownBudget)
        assertTrue(report.bySurface.isEmpty())
        // What the old columns answer keeps being answered.
        assertEquals(.5f, report.earlySkipRate!!, .001f)
        // Both rows were heard through; only the skip differs.
        assertEquals(1f, report.completionRate!!, .001f)
    }

    @Test fun withTheFlagOffNoColumnTheFlagGuardsIsRead() {
        // The legacy split needs `endReason`, which is exactly what the flag stops reading. Reporting
        // a legacy count with the flag off would be reading the column the build was told to distrust.
        val report = auditEvents(
            events = listOf(
                event(1, reason = PlayEndReason.UNKNOWN_LEGACY),
                event(2, reason = PlayEndReason.USER_SKIP, skippedEarly = true)
            ),
            v2 = false
        )
        assertEquals("nada foi lido", 0, report.legacyEvents)
        assertEquals("a linha entra no que as colunas antigas respondem", 2, report.events)
        assertEquals(.5f, report.earlySkipRate!!, .001f)
    }

    @Test fun aCompletionIsCountedByTheContractsFloor() {
        // The invariant's floor is the same number the reason is decided by: one constant, so the
        // report cannot start counting a completion the reason column refuses to write.
        val report = auditEvents(
            events = listOf(event(1, completion = .79f), event(2, completion = .80f)),
            v2 = true
        )
        assertEquals(.5f, report.completionRate!!, .001f)
    }

    @Test fun m1CarriesTheDenominatorItDividesBy() {
        val report = auditEvents(
            events = listOf(
                event(1, skippedEarly = true),
                event(2, skippedEarly = true),
                event(3)
            ),
            impressions = listOf(impression("s:1", "ytm:1"), impression("s:1", "ytm:3")),
            v2 = true
        )
        // Started: everything the listener played. Shown: only what a generator had offered, which
        // is the population that leaves their own choices out.
        assertEquals(2f / 3f, report.earlySkipRate!!, .001f)
        assertEquals(.5f, report.shownEarlySkipRate!!, .001f)
    }

    @Test fun m1OverShownDividesByWhatWasShownIncludingWhatNobodyTried() {
        val report = auditEvents(
            events = listOf(
                // Offered and skipped.
                event(1, skippedEarly = true),
                // Offered, started and heard through.
                event(2)
                // ytm:3 was offered and never started: it is still part of what the queue showed.
            ),
            impressions = listOf(
                impression("s:1", "ytm:1"), impression("s:1", "ytm:2"), impression("s:1", "ytm:3")
            ),
            v2 = true
        )
        assertEquals(3, report.shown)
        assertEquals(2, report.tried)
        // Dividing by the two entries that were started would say a third of what was heard was
        // skipped; dividing by the three offers is what the shown population means.
        assertEquals(1f / 3f, report.shownEarlySkipRate!!, .001f)
    }

    @Test fun acceptanceCountsDistinctPairsNotQueuePositions() {
        val report = auditEvents(
            events = listOf(event(1)),
            impressions = listOf(
                // The same track offered twice in one queue is one offer; an entry started answers
                // for both positions.
                impression("s:1", "ytm:1", position = 0),
                impression("s:1", "ytm:1", position = 5),
                impression("s:1", "ytm:2", position = 1)
            ),
            v2 = true
        )
        assertEquals(2, report.shown)
        assertEquals(1, report.tried)
        assertEquals(.5f, report.acceptanceRate!!, .001f)
    }

    @Test fun theSameTrackInAnotherSessionIsAnotherOffer() {
        val report = auditEvents(
            events = listOf(
                event(1, session = "s:1", trackId = "ytm:1"),
                event(2, session = "s:2", trackId = "ytm:1")
            ),
            impressions = listOf(impression("s:1", "ytm:1"), impression("s:2", "ytm:1")),
            v2 = true
        )
        assertEquals(2, report.shown)
        assertEquals(2, report.tried)
        assertEquals(1f, report.acceptanceRate!!, .001f)
    }

    @Test fun aManualListenDoesNotAnswerForTheRadiosOfferOfTheSameTrack() {
        // The listener heard the track from the search, and later a radio offered it without being
        // played. Pairing by session and track alone counts that earlier listen as an acceptance of
        // an offer it never answered; the producer is part of the offer's identity.
        val report = auditEvents(
            events = listOf(
                event(1, session = "s:1", trackId = "ytm:1", strategy = PlayStrategy.MANUAL)
            ),
            impressions = listOf(impression("s:1", "ytm:1")),
            v2 = true
        )
        assertEquals(1, report.shown)
        assertEquals(0, report.tried)
        assertEquals(0f, report.acceptanceRate!!, .001f)
    }

    @Test fun theSkipTheRadioCollectedIsNotChargedToTheManualPlay() {
        // The reverse: the radio's offer was skipped, and a manual play of the same track ended
        // early for its own reason. The radio's denominator keeps the offer, and does not inherit a
        // skip it did not collect.
        val report = auditEvents(
            events = listOf(
                event(1, session = "s:1", trackId = "ytm:1", strategy = PlayStrategy.MANUAL, skippedEarly = true)
            ),
            impressions = listOf(impression("s:1", "ytm:1")),
            v2 = true
        )
        assertEquals(1, report.shown)
        assertEquals(0f, report.shownEarlySkipRate!!, .001f)
    }

    @Test fun aDenominatorThatIsACutOfTheWindowSaysSo() {
        // The read hands back at most what a reader can hold. When the window holds more, the shown
        // population is a sample: presented as the population, it would answer a question nobody
        // asked, with a number nobody measured.
        val read = auditEvents(
            events = listOf(event(1)),
            impressions = listOf(impression("s:1", "ytm:1")),
            impressionsTruncated = true,
            v2 = true
        )
        assertEquals(true, read.shownTruncated)

        val whole = auditEvents(
            events = listOf(event(1)),
            impressions = listOf(impression("s:1", "ytm:1")),
            v2 = true
        )
        assertEquals(false, whole.shownTruncated)
        // With the reading off there is no denominator at all, so there is nothing to call a sample.
        val off = auditEvents(events = listOf(event(1)), impressions = listOf(impression("s:1", "ytm:1")), impressionsTruncated = true, v2 = false)
        assertNull(off.shownTruncated)
    }

    @Test fun theEntryThatIsStillPlayingIsNotAnEndNobodyExplains() {
        // The milestone writes the row at 80 % and only the close writes the reason. A report taken
        // while the track is still playing read that `UNKNOWN` as an unexplained end, and charged the
        // budget with an entry that had not ended.
        val playing = event(1, reason = PlayEndReason.UNKNOWN).copy(id = 7L)
        val report = auditEvents(events = listOf(playing, event(2)), openRowId = 7L, v2 = true)
        assertEquals(0f, report.unknownShare!!, .001f)
        assertEquals(true, report.withinUnknownBudget)
        assertEquals("a entrada que ainda toca continua no denominador", 2, report.events)
        assertEquals(1, report.stillPlaying)
        assertEquals(
            "a fatia da superfície também declara a linha aberta",
            1,
            report.bySurface.first { it.surface == PlaySurface.SMART_RADIO }.stillPlaying
        )
        assertEquals(0, report.bySurface.first { it.surface == PlaySurface.SMART_RADIO }.unknown)

        // Without being told which row is open, the same row is one more end nobody can explain.
        val unaware = auditEvents(events = listOf(playing, event(2)), v2 = true)
        assertEquals(.5f, unaware.unknownShare!!, .001f)
        assertEquals(0, unaware.stillPlaying)

        // And with the reading off there is no numerator to correct.
        val off = auditEvents(events = listOf(playing, event(2)), openRowId = 7L, v2 = false)
        assertEquals(0, off.stillPlaying)
        assertNull(off.unknownShare)
    }

    @Test fun nothingMeasuredIsNotZero() {
        val report = auditEvents(events = emptyList(), v2 = true)
        assertEquals(0, report.events)
        assertNull(report.unknownShare)
        assertNull(report.earlySkipRate)
        assertNull(report.completionRate)
        assertNull(report.acceptanceRate)
        assertNull(report.withinUnknownBudget)
        assertTrue(report.bySurface.isEmpty())
        // And a zero worth reporting is still a zero.
        val answered = auditEvents(events = listOf(event(1)), impressions = listOf(impression("s:1", "ytm:1")), v2 = true)
        assertNotNull(answered.unknownShare)
        assertEquals(0f, answered.unknownShare!!, .001f)
    }
}
