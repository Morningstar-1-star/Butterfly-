package app.oriel.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a segment in flight is given up for a lower rung. */
class AbandonTest {
    private val ladder = intArrayOf(5_400_000, 2_880_000, 1_320_000, 660_000, 300_000, 132_000)
    private val segmentUs = 5_000_000L
    private val whole = 5_400_000L / 8 * 5

    /** [slackS] is how long until the playhead reaches the segment, as it plays at [speed]. */
    private fun should(index: Int = 0, loaded: Long = whole / 10, slackS: Double, bps: Long, silentMs: Long = 0, speed: Float = 1f, bytes: Long = 0) =
        Abandon.should(ladder, Abandon.Segment(index, loaded, bytes, segmentUs, (slackS * 1e6).toLong(), (slackS * 1e6 + segmentUs / speed).toLong()), bps, silentMs)

    @Test fun aSegmentCaughtByACollapseIsGivenUp() {
        // 1080p, a tenth loaded, half a minute in hand, the line fallen to 400 kbit/s: a minute to finish.
        assertTrue(should(slackS = 30.0, bps = 400_000))
    }

    @Test fun oneThatArrivesInTimeIsLeftAlone() {
        assertFalse(should(slackS = 10.0, bps = 6_000_000))
        assertFalse("slow, but with a minute and a half in hand", should(slackS = 90.0, bps = 1_500_000))
    }

    @Test fun oneThatStartingOverWouldNotBeatIsFinished() {
        // 240p, most of it here, over a line so slow that even the lowest rung whole would take longer than the rest.
        assertFalse(should(index = 4, loaded = 300_000L / 8 * 5 * 7 / 10, slackS = 0.0, bps = 100_000))
    }

    @Test fun oneThatPlaysAsItArrivesIsLeftAlone() {
        // 720p over 5 Mbit/s with under three seconds in hand: its end arrives long before the playhead does.
        assertFalse(should(index = 1, loaded = 0, slackS = 2.7, bps = 5_000_000))
    }

    @Test fun oneNearlyHereIsFinished() {
        // By its rung's peak bitrate a sixth is still to come, seventeen seconds of it; by its real length, five.
        val loaded = 2_530_000L
        assertTrue(should(loaded = loaded, slackS = 10.0, bps = 390_000))
        assertFalse(should(loaded = loaded, slackS = 10.0, bps = 390_000, bytes = 2_810_000))
    }

    @Test fun theLowestRungHasNothingUnderIt() {
        assertFalse(should(index = ladder.lastIndex, loaded = 1_000, slackS = 0.0, bps = 20_000))
    }

    @Test fun atDoubleSpeedTheSameBufferIsHalfTheTime() {
        // 20 s of video in hand and 9 s left to load: in time at 1×, not at 2×.
        assertFalse(should(loaded = 0, slackS = 20.0, bps = 3_000_000))
        assertTrue(should(loaded = 0, slackS = 10.0, bps = 3_000_000, speed = 2f))
    }

    @Test fun allowTheUsualResponseTimeOnlyBeforeTheFirstByte() {
        assertFalse(Abandon.dead(0, Abandon.overdueMs(1_100, 0, 800)))
        assertTrue(Abandon.dead(0, Abandon.overdueMs(1_100, 100, 800)))
        assertTrue(Abandon.dead(0, Abandon.overdueMs(1_800, 0, 800)))
    }

    @Test fun silenceAfterProgressLeavesTheRetryAtTheNextByte() {
        assertFalse(should(slackS = 2.0, loaded = whole / 3, bps = 400_000, silentMs = 400))
        assertFalse(should(slackS = 2.0, loaded = whole / 3, bps = 0, silentMs = 2_000))
    }

    @Test fun aMeasuredShortfallCanSwitchBetweenBurstsButPreservesADeadSocketsProgress() {
        val segment = Abandon.Segment(2, 120_000L, 687_500L, segmentUs, 1_200_000L, 3_700_000L)
        assertFalse(Abandon.should(ladder, segment, 600_000, 500))
        assertTrue(Abandon.should(ladder, segment, 600_000, 500, measured = true))
        assertFalse(Abandon.should(ladder, segment, 4_000_000, 500, measured = true))
        assertFalse(Abandon.should(ladder, segment, 600_000, 1_500, measured = true))
    }

    @Test fun aHalfLoadedSegmentCanUseMoreOfItsDeadline() {
        // Seven seconds left to load, ten to play. Keep the first half, but still react to a collapse.
        assertFalse(should(slackS = 5.0, loaded = whole / 2, bytes = whole, bps = 1_900_000))
        assertTrue(should(slackS = 5.0, loaded = whole / 2, bytes = whole, bps = 400_000))
    }

    @Test fun aNearlyFinishedTransferWaitsOnlyWhileThereIsTimeForTheFallback() {
        val loaded = whole * 8 / 10
        assertFalse(should(loaded = loaded, bytes = whole, slackS = 5.0, bps = 150_000, speed = 2f))
        assertTrue(should(loaded = loaded, bytes = whole, slackS = 3.0, bps = 150_000, speed = 2f))
    }

    @Test fun aDipCanWaitOnlyWithProgressAndRoomForACompleteFallback() {
        fun canWait(loaded: Long, slackUs: Long, rate: Long, elapsedMs: Long = 0) =
            Abandon.Segment(0, loaded, whole, segmentUs, slackUs, slackUs + segmentUs / 2).canRideDip(ladder.last(), rate, elapsedMs)
        assertTrue(canWait(whole / 3, 10_000_000, 300_000))
        assertFalse(canWait(whole / 3, 10_000_000, 300_000, elapsedMs = 3_000))
        assertFalse(canWait(0, 10_000_000, 300_000))
        assertFalse(canWait(whole / 3, 4_000_000, 300_000))
        assertFalse(canWait(whole / 3, 10_000_000, 60_000))
    }

    @Test fun aDeadConnectionIsAskedAgainOnlyWhenTimeIsShort() {
        assertTrue(should(slackS = 4.0, loaded = 0, bps = 0, silentMs = 2_000))
        assertFalse("the read's own timeout will do", should(slackS = 30.0, loaded = 0, bps = 0, silentMs = 3_000))
        assertFalse("a pause, not a dead connection", should(slackS = 4.0, loaded = 0, bps = 0, silentMs = 1_000))
        assertTrue("with nothing in hand, one second of silence is long", should(slackS = 0.0, loaded = 0, bps = 0, silentMs = 1_000))
    }
}
