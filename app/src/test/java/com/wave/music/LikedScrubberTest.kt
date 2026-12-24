package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The scrubber is the only way to reach the end of a 1627-row list without minutes of flicking, so
 * the arithmetic that decides where a drag lands is tested apart from the gesture that feeds it.
 */
class LikedScrubberTest {
    @Test fun theTopOfTheTrackIsTheFirstRow() {
        assertEquals(0, scrubberIndex(0f, 1627))
    }

    @Test fun theBottomOfTheTrackIsTheLastRow() {
        assertEquals(1626, scrubberIndex(1f, 1627))
    }

    @Test fun theMiddleLandsInTheMiddle() {
        assertEquals(813, scrubberIndex(0.5f, 1627))
    }

    @Test fun aDragPastEitherEndStaysInsideTheList() {
        assertEquals(1626, scrubberIndex(4f, 1627))
        assertEquals(0, scrubberIndex(-2f, 1627))
    }

    @Test fun aShortListHasNowhereToGo() {
        assertEquals(0, scrubberIndex(0.9f, 1))
        assertEquals(0, scrubberIndex(0.9f, 0))
    }

    @Test fun theLabelIsTheFirstLetterInUpperCase() {
        assertEquals("C", scrubberLabel("céu de concreto"))
        assertEquals("V", scrubberLabel("  Vento Sul"))
    }

    @Test fun aTitleThatDoesNotStartWithALetterGetsTheGenericMark() {
        assertEquals("#", scrubberLabel("1984"))
        assertEquals("#", scrubberLabel("   "))
    }
}
