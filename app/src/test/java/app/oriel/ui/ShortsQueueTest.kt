package app.oriel.ui

import app.oriel.ui.navigation.shortsAfter
import app.oriel.ui.screens.ShortsModel
import org.junit.Assert.assertEquals
import org.junit.Test

/** A short opened from a list carries on through that list. All ids are invented. */
class ShortsQueueTest {
    @Test fun onlyTheNextShortsAfterTheSelectionAreQueued() {
        val feed = listOf("a", "b", "c", "d", "e")
        assertEquals(listOf("c", "d"), shortsAfter("b", feed, limit = 2))
        assertEquals(emptyList<String>(), shortsAfter("x", feed))
    }

    @Test fun theModelStartsWithTheTappedShortThenTheQueue() {
        assertEquals(listOf("b", "c", "d"), ShortsModel.seed("b", listOf("c", "b", "d")))
        assertEquals(listOf("b"), ShortsModel.seed("b", emptyList()))
        assertEquals(emptyList<String>(), ShortsModel.seed(null, emptyList()))
    }

    @Test fun pastTheLimitWatchedShortsAreBetterThanNone() {
        fun watchedBatch(allowSeen: Boolean) = ShortsModel.unseen(listed = listOf("a"), batch = listOf("a", "b", "b"), seen = setOf("a", "b"), allowSeen = allowSeen)
        assertEquals(emptyList<String>(), watchedBatch(false))
        assertEquals(listOf("b"), watchedBatch(true))
        // Still only the unseen ones when the batch has any.
        assertEquals(listOf("c"), ShortsModel.unseen(listed = emptyList(), batch = listOf("b", "c"), seen = setOf("b"), allowSeen = true))
    }
}
