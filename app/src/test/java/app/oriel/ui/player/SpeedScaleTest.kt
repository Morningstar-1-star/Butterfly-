package app.oriel.ui.player

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedScaleTest {
    @Test fun everyMarkOnTheRulerReadsBackAsItself() {
        for (mark in 0..(SPEED_STOPS.size - 1) * MARKS_PER_STOP) {
            val speed = speedAt(mark / MARKS_PER_STOP.toFloat())
            assertEquals("mark $mark", speed, speedAt(placeOf(speed)), 0f)
        }
    }

    @Test fun itGoesUpAllTheWay() {
        val speeds = (0..1000).map { speedAt(it / 100f) }
        assertEquals(speeds.sorted(), speeds)
        assertEquals(0.25f, speeds.first(), 0f)
        assertEquals(4f, speeds.last(), 0f)
    }

    @Test fun aNamedSpeedHoldsMoreThanAMark() {
        assertEquals(1f, speedAt(3.13f), 0f)
        assertEquals(1.05f, speedAt(3.16f), 0f)
        assertEquals("off its ends", 4f, speedAt(40f), 0f)
        assertEquals(0.25f, speedAt(-3f), 0f)
    }

    @Test fun aSpeedFromBeforeTheRulerHasItsPlace() {
        assertEquals(4f, placeOf(1.25f), 0.001f)
        assertEquals(LAST_STOP, placeOf(9f), 0f)
        assertEquals(0f, placeOf(0.1f), 0f)
    }

    @Test fun speedsAreNamedShortly() = assertEquals(listOf("1×", "1.25×", "0.5×", "2.1×"), listOf(1f, 1.25f, 0.5f, 2.1f).map(::speedLabel))

    @Test fun aHoldIsNeverSlowerThanItWas() {
        assertEquals(2f, holdFrom(1f, 2f), 0f)
        assertEquals("already as fast: normal, to see it properly", 1f, holdFrom(2f, 2f), 0f)
        assertEquals(1f, holdFrom(3f, 2f), 0f)
    }

    @Test fun whatsLeftIsByTheClock() {
        assertEquals(600_000L, timeLeft(300_000, 1_200_000, 1.5f))
        assertEquals("past its end", 0L, timeLeft(9, 5, 1f))
    }

    @Test fun aHoldTurnsOnlyPastItsStillness() {
        val hold = SpeedHold()
        assertEquals(2f, hold.begin(1f, 2f), 0f)
        assertEquals(0f, hold.move(8f, 0f, 64f), 0f)
        assertEquals("44dp past the first ten", 1f, hold.move(46f, 0f, 64f), 0.001f)
        assertEquals("and back", -1f, hold.move(-46f, 0f, 64f), 0.001f)
        assertEquals(1.75f, hold.end(1.75f)!!, 0f)
    }

    @Test fun aHoldGoingUpToTheLockKeepsItsSpeed() {
        val hold = SpeedHold()
        hold.begin(1f, 2f)
        assertEquals(0f, hold.move(80f, 40f, 64f), 0f)
        hold.move(0f, 64f, 64f)
        assertTrue(hold.keeps)
        assertNull("nothing picked, nothing learned", hold.end(2f))
    }

    @Test fun aHoldThatOnlyLookedIsntLearned() {
        val hold = SpeedHold()
        hold.begin(1f, 2f)
        hold.move(-200f, 0f, 64f)
        assertNull("slower than it's worth", hold.end(0.5f))
        hold.begin(2f, 2f)
        hold.move(60f, 0f, 64f)
        assertNull("it began from normal", hold.end(1.5f))
    }

    @Test fun theLockIsWithinReachHoweverHighTheHold() {
        assertEquals(64, lockReach(200f).roundToInt())
        assertEquals(36, lockReach(60f).roundToInt())
    }
}
