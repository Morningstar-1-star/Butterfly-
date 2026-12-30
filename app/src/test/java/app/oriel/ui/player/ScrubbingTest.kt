package app.oriel.ui.player

import app.oriel.core.model.Chapter
import app.oriel.playback.worthGoingBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubbingTest {
    private val length = 1_260_000L
    private val chapters = listOf(0L, 62_000L, 245_000L, 610_000L, 980_000L).map { Chapter("at $it", it, null) }

    @Test fun itsFinerFurtherOff() {
        assertEquals("near the bar the finger has it", 1f, scrubGain(40f), 0f)
        assertEquals(0.08f, scrubGain(300f), 0.001f)
        val gains = (0..300 step 10).map { scrubGain(it.toFloat()) }
        assertEquals(gains.sortedDescending(), gains)
    }

    @Test fun backNearTheBarItCatchesUpWithTheFinger() {
        var at = follow(100f, 100f, 200f, 0.1f)
        assertEquals(110f, at, 0.001f)
        at = follow(at, 10f, 210f, 1f)
        assertEquals("its own way and as much again", 130f, at, 0.001f)
        repeat(12) { at = follow(at, 10f, 220f + it * 10, 1f) }
        assertEquals("then with it", 330f, at, 0.001f)
        assertEquals("back the other way", 320f, follow(at, -10f, 320f, 1f), 0.001f)
    }

    @Test fun itCatchesOnAPointAndNoFurther() {
        assertEquals(0.5f, magnet(0.51f, listOf(0.2f, 0.5f), 0.02f), 0f)
        assertEquals(0.53f, magnet(0.53f, listOf(0.2f, 0.5f), 0.02f), 0f)
        assertEquals("close together, each gives way", 0.508f, magnet(0.508f, listOf(0.5f, 0.515f), 0.02f), 0f)
        assertEquals(0.4f, magnet(0.4f, emptyList(), 0.02f), 0f)
    }

    @Test fun aCaughtChapterStartsAtItsStart() {
        for (c in chapters) assertEquals(c.startMs, momentAt(c.startMs.toFloat() / length, length, chapters.map { it.startMs }))
        val long = 36_000_000L
        assertEquals(35_123_457L, momentAt(35_123_457f / long, long, listOf(35_123_457L)))
    }

    @Test fun letGoWhereItBeganItStays() {
        val scrub = Scrub()
        scrub.begin(300_000, length, chapters)
        scrub.move(0.7f)
        assertTrue(scrub.on)
        assertTrue("back on where it was", scrub.move(scrub.origin))
        assertNull(scrub.end(length))
        assertFalse(scrub.on)
    }

    @Test fun anotherVideoByThenIsntSeeked() {
        val scrub = Scrub()
        scrub.begin(300_000, length, chapters)
        scrub.move(0.7f)
        assertNull(scrub.end(length + 1))
    }

    @Test fun aChapterCrossedTicksOnce() {
        val scrub = Scrub()
        scrub.begin(300_000, length, chapters)
        assertFalse("where the finger lands", scrub.move(0.3f))
        assertFalse(scrub.move(0.4f))
        assertTrue(scrub.move(0.5f))
        assertFalse(scrub.move(0.52f))
        assertEquals(655_200L, scrub.end(length)!!.toDouble().toLong() / 100 * 100)
    }

    @Test fun onlyALongWayIsWorthGoingBack() {
        assertTrue(worthGoingBack(300_000, 900_000, length))
        assertFalse("a double tap or two", worthGoingBack(300_000, 320_000, length))
        assertTrue("a tenth of a short one", worthGoingBack(0, 12_000, 100_000))
        assertFalse(worthGoingBack(0, 4_000, 20_000))
        assertFalse("no length known", worthGoingBack(0, 90_000, 0))
    }
}
