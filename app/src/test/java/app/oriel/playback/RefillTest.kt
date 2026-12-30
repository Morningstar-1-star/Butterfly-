package app.oriel.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How much a video that ran dry waits for before going on. */
class RefillTest {
    @Test fun repeatedStallsIncreaseTheWaitUntilAQuietSpell() {
        val refill = Refill()
        val initial = refill.needUs(1_000)
        assertEquals("same stall", initial, refill.needUs(1_000))
        val second = refill.needUs(31_000)
        val third = refill.needUs(61_000)
        assertTrue(initial > 0 && second > initial && third > second)
        assertEquals("capped", third, refill.needUs(91_000))
        assertEquals("reset", initial, refill.needUs(181_000))
    }

    @Test fun videoArrivingFasterThanItPlaysGoesOnAtOnce() {
        val refill = Refill()
        refill.needUs(1_000)
        // A third stall in a row asks for ten seconds, until a second shows four arriving.
        assertEquals(6_000_000, refill.needUs(31_000))
        assertEquals(10_000_000, refill.needUs(61_000, nowMs = 61_000, bufferedUs = 0))
        assertEquals(1_500_000, refill.needUs(61_000, nowMs = 62_000, bufferedUs = 4_000_000))
    }

    @Test fun atDoubleSpeedItTakesTwiceTheVideoToCountAsFast() {
        val refill = Refill()
        refill.needUs(1_000, nowMs = 1_000, bufferedUs = 0, speed = 2f)
        assertEquals(3_000_000, refill.needUs(1_000, nowMs = 2_000, bufferedUs = 3_000_000, speed = 2f))
        assertEquals(1_500_000, refill.needUs(1_000, nowMs = 3_000, bufferedUs = 8_000_000, speed = 2f))
    }

    @Test fun sustainedHeadroomEndsTheRepeatStallPenaltyAtPlaybackSpeed() {
        val refill = Refill()
        refill.needUs(1_000)
        refill.needUs(2_000)
        fun need(ms: Long, buffered: Long, speed: Float = 1.7f) = refill.needUs(3_000, 3_000 + ms, buffered, speed)
        assertEquals(10_000_000, need(0, 0))
        assertEquals(10_000_000, need(700, 1_600_000))
        assertEquals(10_000_000, need(1_400, 2_000_000))
        assertEquals(10_000_000, need(2_100, 3_600_000))
        assertEquals(2_000_000, need(2_800, 5_200_000))
        assertEquals(10_000_000, need(2_900, 5_300_000, speed = 2f))
    }

    @Test fun aTrickleStillWaits() {
        val refill = Refill()
        refill.needUs(1_000, nowMs = 1_000, bufferedUs = 0)
        assertEquals(3_000_000, refill.needUs(1_000, nowMs = 5_000, bufferedUs = 400_000))
    }
}
