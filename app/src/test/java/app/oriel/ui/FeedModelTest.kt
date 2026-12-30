package app.oriel.ui

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.OrielApp
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.core.model.Chip
import app.oriel.data.AccountManager
import app.oriel.data.ProfileStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import app.oriel.ui.screens.FeedModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Feeds keep themselves current: a shown feed is fetched again once it's
 * old, sooner after something was watched, never while it's being read
 * partway down, and a failed page or refresh says so instead of ending
 * quietly.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class, sdk = [35])
class FeedModelTest {
    private val graph get() = ApplicationProvider.getApplicationContext<OrielApp>().graph

    // Robolectric freezes the wall clock in app code; this one moves when told.
    private var now = 1_000_000_000L
    @Volatile private var loads = 0
    private var failLoads = false
    private var failMore = false

    @Before fun clean() = graph.library.clearHistory()

    private fun model(maxAge: Long = 10 * MINUTE) = FeedModel(
        graph, cacheKey = null,
        load = { loads++; if (failLoads) throw java.net.UnknownHostException("offline test"); feed("v$loads", continuation = "more") },
        more = { if (failMore) throw java.io.IOException("dropped"); feed("next") },
        maxAgeMs = maxAge,
        clock = { now },
    )

    private fun feed(id: String, continuation: String? = null) =
        Feed(shelves = listOf(Shelf(items = listOf(Video(id, "Video $id")), kind = ShelfKind.FEED)), continuation = continuation)

    /** Runs the main looper until [done], while the model's IO work finishes on its own threads. */
    private fun settle(done: () -> Boolean) {
        repeat(4_000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(5)
        }
        error("never settled")
    }

    @Test fun watchingSomethingMakesHomeDueSooner() {
        now = System.currentTimeMillis() - 1
        val m = model()
        settle { m.state.value.feed != null }
        now += 2 * MINUTE
        m.refreshIfStale()
        m.loadMore()
        settle { m.state.value.feed?.items?.size == 2 }
        assertEquals("two minutes old, nothing watched", 1, loads)
        graph.library.addHistory(Video("watched", "Watched"))
        m.refreshIfStale()
        settle { m.state.value.feed?.items?.singleOrNull()?.id == "v2" }
    }

    @Test fun aVideoOpenedFromTheFeedStaysInIt() {
        fun page(vararg ids: String, next: String?) = Feed(shelves = listOf(Shelf(items = ids.map { Video(it, it) }, kind = ShelfKind.FEED)), continuation = next)
        repeat(80) { graph.library.addHistory(Video("old$it", "Old $it")) }
        val m = FeedModel(
            graph, null, hideWatched = true, clock = { now },
            load = { page("old0", "a", "b", next = "more") },
            more = { page("seen", "b", "c", next = null) },
        )
        val ids = { m.state.value.feed!!.items.map { it.id } }
        settle { m.state.value.feed != null && !m.state.value.loading }
        graph.library.addHistory(Video("a", "a"))
        graph.library.addHistory(Video("seen", "seen"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("a", "b"), ids())
        m.loadMore()
        settle { !m.state.value.loadingMore && m.state.value.feed!!.continuation == null }
        assertEquals("a later page brings nothing watched, and takes nothing away", listOf("a", "b", "c"), ids())
        m.reload(false, replace = { page("x", next = null) }, key = "Music")
        settle { ids() == listOf("x") }
        m.reload(false, key = null)
        assertEquals("nor does coming back from a chip", listOf("a", "b", "c"), ids())
    }

    @Test fun aBackgroundRefreshWaitsForAReaderWhoScrolledIn() {
        val m = model()
        settle { m.state.value.feed != null && !m.state.value.loading }
        m.readerAt(false)
        now += 11 * MINUTE
        m.refreshIfStale()
        // The next page is only asked for once the refresh has landed, so this waits for exactly that.
        settle { m.loadMore(); m.state.value.feed!!.items.size == 2 }
        assertEquals(2, loads)
        assertEquals("the list being read is still the one shown, and still pages", listOf("v1", "next"), m.state.value.feed!!.items.map { it.id })
        m.readerAt(true)
        assertEquals("back at the top, the copy that landed takes its place", listOf("v2"), m.state.value.feed!!.items.map { it.id })
        assertEquals(0L, m.state.value.refreshVersion)
        now += MINUTE
        m.refreshIfStale()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the held copy counted as loaded when it landed", 2, loads)
    }

    @Test fun aListReadPartwayDownIsNeverChangedUnderTheReader() {
        val m = model()
        settle { m.state.value.feed != null }
        now += 24 * 60 * MINUTE
        m.refreshIfStale(atTop = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, loads)
        // Back at the top, the same old feed is due.
        m.refreshIfStale(atTop = true)
        assertFalse("a background refresh has no spinner", m.state.value.refreshing)
        settle { m.state.value.feed?.items?.first()?.id == "v2" }
    }

    @Test fun aFailedRefreshKeepsTheFeedAndSaysHowOld() {
        val m = model()
        settle { m.state.value.feed != null }
        val loadedAt = m.state.value.updatedAt
        failLoads = true
        now += 11 * MINUTE
        m.reload(true)
        settle { m.state.value.error != null }
        assertEquals(0L, m.state.value.refreshVersion)
        assertEquals("the old copy stays", "v1", m.state.value.feed?.items?.single()?.id)
        assertEquals(loadedAt, m.state.value.updatedAt)
    }

    @Test fun aFeedThatNeverLoadedIsTriedAgain() {
        failLoads = true
        val m = model()
        settle { m.state.value.error != null }
        failLoads = false
        m.refreshIfStale()
        settle { m.state.value.feed != null }
        assertNull(m.state.value.error)
    }

    @Test fun aFailedNextPageCanBeAskedForAgain() {
        val m = model()
        settle { m.state.value.feed != null }
        failMore = true
        m.loadMore()
        settle { m.state.value.moreFailed }
        assertEquals("the token is kept", "more", m.state.value.feed?.continuation)
        failMore = false
        // The list's near-end ticks don't retry on their own: that would ask forever while offline.
        m.loadMore()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("still waiting for Try again", m.state.value.moreFailed)
        m.retryMore()
        settle { !m.state.value.loadingMore && m.state.value.feed?.items?.size == 2 }
        assertFalse(m.state.value.moreFailed)
    }

    /** A chip whose page fails shows the full-page error, not the last page under the new chip. */
    @Test fun aChipThatFailsLeavesNoFeedUnderIt() {
        val m = model()
        settle { m.state.value.feed != null }
        m.reload(false, replace = { throw java.io.IOException("dropped") }, key = "Music")
        settle { m.state.value.error != null }
        assertNull(m.state.value.feed)
        assertFalse(m.state.value.loading)
    }

    @Test fun refreshingDoesNotAppendTheOldFeedsContinuation() {
        val refresh = CompletableDeferred<Feed>()
        val started = CompletableDeferred<Unit>()
        val tokens = ArrayList<String>()
        var calls = 0
        val m = FeedModel(graph, null, load = {
            if (calls++ == 0) feed("old", "old-token")
            else { started.complete(Unit); refresh.await() }
        }, more = { token -> tokens += token; feed("next") })
        settle { m.state.value.feed != null && !m.state.value.loading }
        m.readerAt(false)
        m.reload(true)
        settle { started.isCompleted }
        m.loadMore()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("pagination waits for the replacement feed", emptyList<String>(), tokens)
        assertTrue(m.state.value.refreshing)
        assertEquals("old", m.state.value.feed?.items?.first()?.id)
        refresh.complete(feed("new", "new-token"))
        settle { m.state.value.feed?.items?.first()?.id == "new" && !m.state.value.refreshing }
        m.loadMore()
        settle { !m.state.value.loadingMore && m.state.value.feed?.items?.size == 2 }
        assertEquals(listOf("new-token"), tokens)
        assertEquals(listOf("new", "next"), m.state.value.feed?.items?.map { it.id })
        assertEquals(1L, m.state.value.refreshVersion)
    }

    @Test fun refreshedFilterChipsReplaceTheirOldTokens() {
        val m = FeedModel(graph, null, load = { feed("all").copy(chips = listOf(Chip("Music", "old-token"))) })
        settle { m.baseChips.isNotEmpty() }
        m.reload(true, replace = { feed("music").copy(chips = listOf(Chip("Music", "fresh-token"))) }, key = "Music")
        settle { m.state.value.feed?.items?.first()?.id == "music" }
        assertEquals("fresh-token", m.baseChips.single().token)
    }

    @Test fun aChipLeftIsShownAgainAtOnce() {
        val m = model()
        settle { m.state.value.feed != null && !m.state.value.loading }
        var fetched = 0
        val music: suspend (Boolean) -> Feed = { fetched++; feed("music$fetched") }
        m.reload(false, replace = music, key = "Music")
        settle { m.state.value.feed?.items?.first()?.id == "music1" }
        m.reload(false, key = null)
        assertEquals("All is there without a load", "v1", m.state.value.feed?.items?.first()?.id)
        m.reload(false, replace = music, key = "Music")
        assertEquals("music1", m.state.value.feed?.items?.first()?.id)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nor fetched while still fresh", 1, fetched)
        now += 11 * MINUTE
        m.reload(false, key = null)
        m.reload(false, replace = music, key = "Music")
        settle { m.state.value.feed?.items?.first()?.id == "music2" }
    }

    @Test fun aChipOpensFromItsSavedCopyWhileItLoads() {
        fun home() = FeedModel(graph, "fixture-feed", load = { feed("all") })
        val before = home()
        settle { before.state.value.feed != null && !before.state.value.loading }
        before.reload(false, replace = { feed("music-old") }, key = "Music")
        settle { graph.pages.savedAt("fixture-feed/Music") != null }

        val after = home()
        settle { after.state.value.feed != null && !after.state.value.loading }
        val answer = CompletableDeferred<Feed>()
        after.reload(false, replace = { answer.await() }, key = "Music")
        settle { after.state.value.feed?.items?.first()?.id == "music-old" }
        assertTrue(after.state.value.stale)
        assertFalse(after.state.value.loading)
        answer.complete(feed("music-new"))
        settle { after.state.value.feed?.items?.first()?.id == "music-new" }
        assertFalse(after.state.value.stale)
    }

    private fun save(key: String, feed: Feed) {
        graph.pages.write(key, Feed.serializer(), feed)
        settle { graph.pages.savedAt(key) != null }
    }

    private fun shown(m: FeedModel) = m.state.value.feed?.items?.firstOrNull()?.id

    /** Long enough to decode that the network's answer is in first. */
    private fun slowToRead() =
        Feed(shelves = listOf(Shelf(items = (0..40_000).map { Video("saved$it", "Saved $it") }, kind = ShelfKind.FEED)))

    /** Lets whatever is still on its way land. */
    private fun idleFor(ms: Long) = repeat((ms / 5).toInt()) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }

    private fun offline(): Feed = throw java.net.UnknownHostException("offline test")

    // The paused main looper holds the disk copy back until the test settles.
    @Test fun aSecondLoadBeforeTheDiskAnswersKeepsTheSavedCopy() {
        save("second-load", feed("saved"))
        val m = FeedModel(graph, "second-load", load = { offline() })
        m.reload(true)
        settle { m.state.value.error != null }
        assertEquals("saved", shown(m))
        assertTrue(m.state.value.stale)
        assertFalse(m.state.value.loading)
    }

    @Test fun theSavedCopyNeverReplacesTheNetworks() {
        save("network-first", slowToRead())
        val m = FeedModel(graph, "network-first", load = { feed("new") })
        m.reload(true)
        settle { shown(m) == "new" }
        idleFor(1_500)
        assertEquals("new", shown(m))
        assertFalse(m.state.value.stale)
    }

    @Test fun anEmptyAnswerBeforeTheDiskAnswersKeepsTheSavedCopy() {
        save("empty-first", slowToRead())
        val m = FeedModel(graph, "empty-first", load = { Feed() })
        settle { !m.state.value.loading && (m.state.value.error != null || m.state.value.feed != null) }
        assertEquals("saved0", shown(m))
        assertEquals("Couldn't refresh.", m.state.value.error)
    }

    @Test fun theSavedFeedStaysOutOfAChipAndIsThereOnGoingBack() {
        save("chip-offline", feed("saved"))
        val m = FeedModel(graph, "chip-offline", load = { offline() })
        m.reload(false, replace = { offline() }, key = "Music")
        settle { m.state.value.error != null }
        assertNull(m.state.value.feed)
        m.reload(false)
        settle { m.state.value.error != null }
        assertEquals("saved", shown(m))
    }

    @Test fun aSavedCopyLeftForAChipDoesNotLandOnAFreshLoad() {
        save("left-behind", slowToRead())
        val m = FeedModel(graph, "left-behind", load = { offline() })
        m.reload(false, replace = { offline() }, key = "Music")
        m.reload(true)
        settle { m.state.value.error != null }
        idleFor(1_500)
        assertNull(m.state.value.feed)
    }

    @Test fun aWatchedOutAnswerBeforeTheDiskAnswersKeepsTheSavedCopy() {
        save("watched-first", slowToRead())
        graph.library.addHistory(Video("seen", "Seen"))
        val m = FeedModel(graph, "watched-first", load = { feed("seen") }, hideWatched = true)
        settle { !m.state.value.loading && (m.state.value.error != null || m.state.value.feed != null) }
        assertEquals("saved0", shown(m))
        assertEquals("Couldn't refresh.", m.state.value.error)
    }

    @Test fun theSavedFeedBringsItsChipsForWhenOneIsPicked() {
        save("chips", feed("saved").copy(chips = listOf(Chip("All", "all"), Chip("Music", "music"))))
        val m = FeedModel(graph, "chips", load = { offline() })
        settle { m.state.value.error != null }
        m.reload(false, replace = { offline() }, key = "Music")
        settle { m.state.value.error != null }
        assertEquals(listOf("All", "Music"), m.baseChips.map { it.title })
    }

    @Test fun nothingLandsOnAFeedWhoseProfileIsBeingLeft() {
        val signIn = CoroutineScope(Dispatchers.IO).async { graph.account.signIn("SAPISID=fake1; PREF=hl=en", null) }
        settle { signIn.isCompleted }
        val profile = graph.account.active.value.id
        val held = CompletableDeferred<Unit>()
        val listener = object : AccountManager.SwitchListener { override suspend fun leaving() = held.await() }
        try {
            save("leaving", feed("saved"))
            graph.account.addSwitchListener(listener)
            val switch = CoroutineScope(Dispatchers.IO).async { graph.account.switchTo(ProfileStore.GUEST) }
            settle { graph.account.switching.value }
            var asked = false
            val m = FeedModel(graph, "leaving", load = { asked = true; Feed() })
            settle { asked }
            // The empty answer and the disk copy are both in, waiting for the switch.
            idleFor(200)
            assertNull(m.state.value.feed)
            held.complete(Unit)
            settle { switch.isCompleted }
            idleFor(200)
            assertNull(m.state.value.feed)
        } finally {
            held.complete(Unit)
            graph.account.removeSwitchListener(listener)
            val out = CoroutineScope(Dispatchers.IO).async { graph.account.signOut(profile, keepLibrary = false) }
            settle { out.isCompleted }
        }
    }

    @Test fun aRetriedChipDoesNotShowTheFeedItReplaced() {
        val m = model()
        settle { m.state.value.feed != null && !m.state.value.loading }
        val music: suspend (Boolean) -> Feed = { CompletableDeferred<Feed>().await() }
        m.reload(false, replace = music, key = "Music")
        m.reload(true, replace = music, key = "Music")
        assertTrue("skeletons, not the old page", m.state.value.loading)
    }

    @Test fun aSavedCopyReadBeforeTheCacheChangedIsDropped() {
        save("cleared", feed("saved"))
        // A read quick enough to beat the model's own set-up is shown at once; this is about one that isn't.
        val m = generateSequence { FeedModel(graph, "cleared", load = { offline() }) }.first { it.state.value.feed == null }
        // Read by now, but not shown while the main looper is paused.
        Thread.sleep(200)
        graph.pages.clear()
        m.reload(true)
        settle { m.state.value.error != null }
        assertNull(m.state.value.feed)
    }

    @Test fun aSavedCopyDoesNotCrossAccountsInOneProfile() {
        val cookie = "SAPISID=fake1; PREF=hl=en"
        val first = CoroutineScope(Dispatchers.IO).async { graph.account.signIn(cookie, null) }
        settle { first.isCompleted }
        val profile = graph.account.active.value.id
        try {
            // Not read before the model has begun waiting for it, so it's held back with the looper.
            save("reauth", slowToRead())
            val m = FeedModel(graph, "reauth", load = { offline() })
            Thread.sleep(200)
            // Held back from the model until the next account is in place.
            val done = CoroutineScope(Dispatchers.IO).async { graph.account.signIn(cookie, "another", profile) }
            repeat(4_000) { if (!done.isCompleted) Thread.sleep(5) }
            assertTrue(done.isCompleted)
            assertEquals(profile, graph.account.active.value.id)
            settle { m.state.value.error != null }
            assertNull(m.state.value.feed)
        } finally {
            val out = CoroutineScope(Dispatchers.IO).async { graph.account.signOut(profile, keepLibrary = false) }
            settle { out.isCompleted }
        }
    }

    @Test fun aNewRootFeedDoesNotKeepAChipBarFromThePreviousResponse() {
        var first = true
        val m = FeedModel(graph, null, load = {
            feed("home").copy(chips = if (first) listOf(Chip("Music", "old-token")) else emptyList())
        })
        settle { m.baseChips.isNotEmpty() }
        first = false
        m.reload(true)
        settle { !m.state.value.refreshing }
        assertTrue(m.baseChips.isEmpty())
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
