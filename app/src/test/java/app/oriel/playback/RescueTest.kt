package app.oriel.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The height the fixed-quality streams drop to when Auto has no ladder and the line can't carry them. */
class RescueTest {
    @Test fun anEarlyMeteredBackupRequiresASevereMeasuredShortfall() {
        assertEquals(false, Rescue.needsBackup(250, 1_600_000, 2_400_000, 2f))
        assertEquals(false, Rescue.needsBackup(500, 0, 2_400_000, 2f))
        assertEquals(false, Rescue.needsBackup(500, 1_600_000, 2_400_000, 1f))
        assertEquals(true, Rescue.needsBackup(500, 1_600_000, 2_400_000, 2f))
    }

    @Test fun dropsToAHeightTheLineCarries() {
        assertEquals("arriving at 60% of what 1080p takes", 720, Rescue.lowerHeight(1080, 0.6))
        assertEquals(480, Rescue.lowerHeight(1080, 0.3))
        assertEquals("a line a twentieth the size", 144, Rescue.lowerHeight(1080, 0.05))
    }

    @Test fun alwaysAtLeastOneStep() {
        assertEquals(480, Rescue.lowerHeight(720, 0.79))
    }

    @Test fun nothingUnderTheLowest() {
        assertNull(Rescue.lowerHeight(144, 0.1))
    }
}
