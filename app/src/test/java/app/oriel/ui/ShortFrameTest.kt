package app.oriel.ui

import androidx.compose.ui.unit.dp
import app.oriel.ui.screens.PORTRAIT
import app.oriel.ui.screens.ShortRoom
import app.oriel.ui.screens.frame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A short fills its page, losing no more than a sliver off its sides. */
class ShortFrameTest {
    private val bar = 94.dp
    private val status = 36.dp

    @Test fun aTallPhoneShowsItEdgeToEdgeDownToTheDock() {
        val f = ShortRoom(412.dp, 891.dp, bar, status).frame()
        assertEquals(412f, f.width.value, 0.5f)
        assertEquals(891f - 94f, (f.top + f.height).value, 0.5f)
        assertTrue(f.top <= status)
    }

    @Test fun atMostASliverIsLostAndItNeverLeavesThePage() {
        for ((w, h) in listOf(360 to 640, 360 to 800, 412 to 915, 384 to 960, 600 to 800, 800 to 360)) for (aspect in listOf(PORTRAIT, 0.8f, 1f, 16f / 9f)) {
            val f = ShortRoom(w.dp, h.dp, bar, status).frame(aspect)
            val lost = 1f - (f.width / f.height) / aspect
            assertTrue("$w x $h at $aspect loses $lost", lost in -0.001f..0.07f)
            assertTrue("$w x $h at $aspect", f.width.value <= w + 0.5f && f.top.value >= 0f && (f.top + f.height).value <= h + 0.5f)
        }
    }
}
