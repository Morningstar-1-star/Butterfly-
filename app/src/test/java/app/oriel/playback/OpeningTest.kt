package app.oriel.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningTest {
    private val opening = Opening()

    @Test fun fastDeliveryCanStartEitherSourceBeforeTheDefaultThreshold() {
        for (separate in listOf(false, true)) {
            assertFalse(opening.ready(separate, 0, 100_000, 1f, false, separate))
            assertFalse(opening.ready(separate, 100, 650_000, 1f, false, separate))
            assertTrue(opening.ready(separate, 250, 750_000, 1f, false, separate))
        }
    }

    @Test fun aProtectedOpeningStopsWaitingAtTheBoundaryOrTimeLimit() {
        fun ready(id: String, ms: Long, bufferedUs: Long) =
            opening.ready(id, ms, bufferedUs, 2f, true, separate = false, leadUs = 4_000_000)
        assertFalse(ready("one", 0, 3_000_000))
        assertTrue(ready("one", 100, 4_000_000))
        assertFalse(ready("two", 200, 3_000_000))
        assertFalse(ready("two", 2_900, 3_100_000))
        assertTrue(ready("two", 2_950, 3_200_000))
    }

    @Test fun aManualHlsSwitchHasTimeForOverlapWithoutExtendingAnAlreadySlowStart() {
        fun ready(id: String, ms: Long, bufferedUs: Long) =
            opening.ready(id, ms, bufferedUs, 2f, true, separate = false, overlap = true)
        assertFalse(ready("one", 0, 100_000))
        assertFalse(ready("one", 600, 3_000_000))
        assertTrue(ready("one", 950, 5_000_000))
        assertFalse(ready("two", 0, 100_000))
        assertFalse(ready("two", 1_600, 2_900_000))
        assertTrue(ready("two", 1_700, 3_000_000))
    }

    @Test fun earlyStartRequiresSpareCapacityAtTheCurrentSpeed() {
        assertFalse(opening.ready("one", 0, 100_000, 2f, false))
        assertFalse(opening.ready("one", 900, 2_000_000, 2f, false))
        assertTrue(opening.ready("one", 1_000, 2_400_000, 2f, false))
        assertFalse(opening.ready("one", 1_050, 2_500_000, 3f, false))
        assertFalse(opening.ready("two", 1_100, 2_500_000, 2f, false))
    }

    @Test fun aTrickleAfterTheFirstBurstGetsTimeForTheBackupToArrive() {
        assertFalse(opening.ready("one", 0, 100_000, 2f, false))
        assertFalse(opening.ready("one", 1_700, 3_000_000, 2f, true))
        assertFalse(opening.ready("one", 2_500, 4_100_000, 2f, true))
        assertFalse(opening.ready("one", 3_700, 4_180_000, 2f, true))
        assertTrue(opening.ready("one", 4_700, 4_240_000, 2f, true))
    }

    @Test fun aQuickPageCannotShortenTheWaitOnASlowFile() {
        assertFalse(opening.ready("one", 0, 100_000, 2f, false))
        assertFalse(opening.ready("one", 600, 1_100_000, 2f, true))
        assertFalse(opening.ready("one", 1_800, 3_100_000, 2f, true))
        assertFalse(opening.ready("one", 2_800, 4_200_000, 2f, true))
        assertTrue(opening.ready("one", 3_800, 5_200_000, 2f, true))
    }

    @Test fun aSeekIntoMoreBufferedMediaDoesNotInheritThePreviousWait() {
        assertFalse(opening.ready("one", 0, 100_000, 1f, false))
        assertTrue(opening.ready("one", 250, 750_000, 1f, false))
        assertTrue(opening.ready("one", 30_000, 1_600_000, 1f, true))
    }

    @Test fun noAddedWaitWhenTheLineKeepsUpAtSpeed() {
        assertFalse(opening.ready("one", 0, 100_000, 4f, false))
        assertTrue(opening.ready("one", 500, 2_500_000, 4f, true))
    }

    @Test fun anOpeningOnlyJustAheadOfPlaybackCanFinishTheFirstSegment() {
        assertFalse(opening.ready("one", 0, 100_000, 1f, false))
        assertFalse(opening.ready("one", 900, 1_600_000, 1f, true))
        assertFalse(opening.ready("one", 2_700, 4_600_000, 1f, true))
        assertTrue(opening.ready("one", 3_000, 5_000_000, 1f, true))
    }

    @Test fun playbackCanStartSoonerWhenTheFirstSegmentIsShortAtSpeed() {
        assertFalse(opening.ready("one", 0, 100_000, 2f, false))
        assertTrue(opening.ready("one", 1_200, 3_000_000, 2f, true))
    }

    @Test fun aSteadyLeadCanStartBeforeTheEndOfTheFirstSegment() {
        assertFalse(opening.ready("one", 0, 100_000, 1f, false))
        assertFalse(opening.ready("one", 1_300, 1_600_000, 1f, true))
        assertFalse(opening.ready("one", 2_500, 3_000_000, 1f, true))
        assertTrue(opening.ready("one", 3_050, 3_600_000, 1f, true))
    }

    @Test fun anOpeningBurstCannotHideASlowdown() {
        assertFalse(opening.ready("one", 0, 100_000, 1f, false))
        assertFalse(opening.ready("one", 900, 1_600_000, 1f, true))
        assertFalse(opening.ready("one", 2_500, 4_400_000, 1f, true))
        assertFalse(opening.ready("one", 3_050, 4_500_000, 1f, true))
    }

    @Test fun aSlowOpeningGetsABoundedWaitForAnotherFile() {
        assertFalse(opening.ready("one", 0, 100_000, 2f, false))
        assertFalse(opening.ready("one", 2_000, 3_000_000, 2f, true))
        assertTrue(opening.ready("one", 4_000, 3_500_000, 2f, true))
    }

    @Test fun theWaitEndsAsSoonAsDeliveryCatchesUpOrTheItemChanges() {
        assertFalse(opening.ready("one", 0, 100_000, 2f, false))
        assertFalse(opening.ready("one", 2_000, 3_000_000, 2f, true))
        assertTrue(opening.ready("one", 2_500, 5_500_000, 2f, true))
        assertTrue(opening.ready("two", 10_000, 5_500_000, 2f, true))
    }
}
