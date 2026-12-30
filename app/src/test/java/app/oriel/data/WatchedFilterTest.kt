package app.oriel.data

import app.oriel.core.model.Feed
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import org.junit.Assert.assertEquals
import org.junit.Test

/** Watched videos are dropped from any recommendation feed. All data is invented. */
class WatchedFilterTest {
    private fun feed(vararg shelves: Shelf) = Feed(shelves = shelves.toList())
    private fun shelf(vararg ids: String, title: String? = null, kind: ShelfKind = ShelfKind.FEED) =
        Shelf(title = title, items = ids.map { Video(it, "Video $it") }, kind = kind)

    @Test fun watchedVideosAreDroppedFromEveryShelf() {
        val out = HomeComposer.dropWatched(feed(shelf("a", "b"), shelf("b"), shelf("c", "d", kind = ShelfKind.SHORTS)), setOf("b", "c"))
        assertEquals(2, out.shelves.size)
        assertEquals(listOf("a"), out.shelves[0].items.map { it.id })
        assertEquals(listOf("d"), out.shelves[1].items.map { it.id })
    }

    @Test fun onlyPartlyWatchedVideosStayInRecommendations() {
        val videos = listOf(
            Video("partway", "A", progress = 0.4f),
            Video("finishedHere", "B", progress = 1f),
            Video("finishedElsewhere", "C", progress = 0.95f),
        )
        val out = HomeComposer.dropWatched(feed(Shelf(items = videos, kind = ShelfKind.FEED)), setOf("partway", "finishedHere"))
        assertEquals(listOf("partway"), out.items.map { it.id })
    }

    @Test fun aVideoListedInTwoShelvesShowsInTheFirst() {
        val out = HomeComposer.dropRepeats(feed(shelf("a", "b"), shelf("s", kind = ShelfKind.SHORTS), shelf("b", "c", "a"), shelf("a")))
        assertEquals(3, out.shelves.size)
        assertEquals(listOf("a", "b", "s", "c"), out.items.map { it.id })
    }

    @Test fun theContinueWatchingShelfIsNeverFiltered() {
        val f = feed(shelf("a", title = HomeComposer.RESUME_TITLE, kind = ShelfKind.CAROUSEL))
        assertEquals(listOf("a"), HomeComposer.dropWatched(f, setOf("a")).items.map { it.id })
    }
}
