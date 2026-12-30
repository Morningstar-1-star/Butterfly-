package app.oriel.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedQueueWindowTest {
    @Test fun savesAsMuchOfTheQueueAsFitsAroundTheCurrentVideo() {
        assertEquals(0..2, QueueController.savedWindow(3, 1, max = 5))
        assertEquals(0..4, QueueController.savedWindow(10, 0, max = 5))
        assertEquals(4..8, QueueController.savedWindow(10, 6, max = 5))
        assertEquals(5..9, QueueController.savedWindow(10, 9, max = 5))
    }
}
