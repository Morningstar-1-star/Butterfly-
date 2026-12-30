package app.oriel.ui

import app.oriel.ui.player.fullscreenPullCorner
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerCornerTest {
    @Test fun springOvershootCannotMakeACornerNegative() {
        assertEquals(0f, fullscreenPullCorner(-30f, 70f), 0f)
        assertEquals(0f, fullscreenPullCorner(0f, 70f), 0f)
        assertEquals(10f, fullscreenPullCorner(60f, 70f), 0f)
        assertEquals(70f, fullscreenPullCorner(2000f, 70f), 0f)
    }
}
