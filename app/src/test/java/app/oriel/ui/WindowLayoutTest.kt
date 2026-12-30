package app.oriel.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the window's size becomes columns, widths and panes. */
class WindowLayoutTest {
    private fun layout(w: Int, h: Int, smallest: Int = minOf(w, h)) = WindowLayout(w.dp, h.dp, smallest.dp)

    @Test fun phoneKeepsItsLayoutInEveryOrientation() {
        val portrait = layout(412, 915)
        val landscape = layout(915, 412)
        for (l in listOf(portrait, landscape)) {
            assertFalse(l.wide)
            assertFalse(l.splitWatch)
            PageWidth.entries.forEach { kind ->
                assertEquals(1, l.columns(kind))
                assertEquals(0.dp, l.inset(kind))
            }
            assertEquals(3, l.shortColumns(PageWidth.Feed))
        }
    }

    @Test fun tabletGridsFollowTheWindowWidth() {
        fun checkGrid(width: Int, videos: Int, shorts: Int) {
            val window = layout(width, 900, smallest = 700)
            assertEquals("videos at ${width}dp", videos, window.columns(PageWidth.Feed))
            assertEquals("shorts at ${width}dp", shorts, window.shortColumns(PageWidth.Feed))
        }
        checkGrid(560, 1, 3)
        checkGrid(600, 2, 4)
        checkGrid(1000, 3, 6)
        checkGrid(1400, 4, 8)
    }

    @Test fun widePagesAreCentredAndListsStaySingleColumn() {
        val wide = layout(2400, 1500)
        for (kind in PageWidth.entries) {
            assertTrue(wide.inset(kind) > 0.dp)
            assertEquals(wide.width, wide.contentWidth(kind) + wide.inset(kind) * 2)
        }
        assertEquals(1, wide.columns(PageWidth.List))
        assertEquals(1, wide.columns(PageWidth.Form))
        assertEquals(0.dp, layout(600, 960).inset(PageWidth.List))
    }

    @Test fun watchPageSplitsOnlyOnWideLandscapeTablets() {
        assertTrue(layout(1280, 800).splitWatch)
        assertFalse("portrait tablet", layout(800, 1280).splitWatch)
        assertTrue("small tablet, landscape", layout(960, 600).splitWatch)
        assertFalse("tablet split to a narrow window", layout(500, 800, smallest = 800).splitWatch)
    }
}
