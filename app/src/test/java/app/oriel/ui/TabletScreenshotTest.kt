package app.oriel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import app.oriel.core.model.Channel
import app.oriel.core.model.ChannelPage
import app.oriel.core.model.ChannelTab
import app.oriel.core.model.Chip
import app.oriel.core.model.SearchPage
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.ui.screens.ChannelModel
import app.oriel.ui.screens.SearchModel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.ChannelRoute
import app.oriel.ui.navigation.SearchRoute
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = LANDSCAPE)
class TabletScreenshotTest {
    @get:Rule
    val rule = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val graph get() = app.graph
    private var appState: AppState? = null

    private fun settle(rounds: Int = 16) {
        repeat(rounds) {
            waitForArtwork(25)
            ShadowLooper.idleMainLooper()
            rule.mainClock.advanceTimeBy(120)
        }
    }

    private fun shoot(
        name: String,
        theme: ThemeMode = ThemeMode.DARK,
        playing: Boolean = false,
        setup: suspend (AppState) -> Unit = {},
    ) {
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent { Frame(theme, playing, setup) }
        settle()
        settle(8)
        rule.onRoot().captureRoboImage("build/screenshots/tablet_$name.png")
    }

    @Composable
    private fun Frame(theme: ThemeMode, playing: Boolean, setup: suspend (AppState) -> Unit) {
        OrielTheme(theme, reduceAnimation = true, liquidGlass = true) {
            val nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val activity = androidx.activity.compose.LocalActivity.current!!
            val connection = remember { PlayerConnection(activity, graph) }
            val state = remember { AppState(graph, nav, connection, scope, activity) }
            appState = state
            LaunchedEffect(Unit) {
                if (playing) {
                    state.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard)
                    connection.preview(listOf(Fixtures.watch.video!!) + Fixtures.videos.drop(1).take(3), 0, playing = true, positionMs = 300_000)
                }
                nav.currentBackStackEntryFlow.first().lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
                setup(state)
            }
            OrielRoot(state, inPip = false)
        }
    }

    @Category(ScreenshotOnly::class) @Test fun watchLight() = shoot("21_watch_light", ThemeMode.LIGHT, playing = true, setup = { it.sheet.progress.snapTo(1f) })

    @After fun clearPreviews() { SearchModel.previewPage = null; ChannelModel.previewPage = null }

    private fun seedSearchResults() {
        // Videos with a channel and a playlist among them: the grid keeps those on rows of their own.
        SearchModel.previewPage = SearchPage(Feed(
            shelves = listOf(Shelf(items = listOf(Fixtures.subscriptions[0], Fixtures.savedPlaylist) + Fixtures.videos.take(9), kind = ShelfKind.FEED)),
            chips = listOf(Chip("All", selected = true), Chip("Videos", "videos"), Chip("Shorts", "shorts"), Chip("Live", "live")),
        ))
    }

    @Category(ScreenshotOnly::class) @Test fun searchResults() { seedSearchResults(); shoot("15_search_results", setup = { it.navigate(SearchRoute("cabin")) }) }

    private fun loadedChannel() {
        val c = Fixtures.subscriptions[0]
        ChannelModel.previewPage = ChannelPage(
            Channel(c.id, c.title, c.avatar, handle = "@harborworkshop", subscribersText = c.subscribersText, videosText = "212 videos", verified = true),
            banner = "https://yt3.ggpht.com/fixture-banner0=w1060",
            tabs = listOf(ChannelTab("Home", null), ChannelTab("Videos", "videos"), ChannelTab("Shorts", "shorts"), ChannelTab("Playlists", "lists")),
            feed = Feed(shelves = listOf(Shelf(items = Fixtures.videos.take(9), kind = ShelfKind.FEED))), selectedTab = "Home",
        )
    }

    @Category(ScreenshotOnly::class) @Test fun channelLoaded() { loadedChannel(); shoot("16_channel", setup = { it.navigate(ChannelRoute("UCfixture0")) }) }

    @Category(ScreenshotOnly::class) @Test fun channelLoadedLight() { loadedChannel(); shoot("16b_channel_light", ThemeMode.LIGHT, setup = { it.navigate(ChannelRoute("UCfixture0")) }) }

    /** What to watch next is in the right pane, beside the video's column, not under it. */
    @Test fun splitWatchPutsRelatedBesideTheVideo() {
        shoot("20_watch", playing = true, setup = { it.sheet.progress.snapTo(1f) })
        // The Home page is still under the watch page, so a title can match twice: ask about the watch page's own.
        val details = rule.onNodeWithText("1.9M subscribers").fetchSemanticsNode().boundsInRoot
        val related = rule.onAllNodes(hasText(Fixtures.videos[1].title)).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("a related video sits beside the picture", related.any { it.left >= details.right && it.top < details.top })
    }

    @Test fun splitWatchControlsWork() {
        shoot("28_split_controls", playing = true, setup = { it.sheet.progress.snapTo(1f) })
        rule.onNodeWithContentDescription("Full screen").performClick()
        settle(12)
        assertTrue("full screen from the split page", appState!!.sheet.fullscreen)
        rule.runOnUiThread { appState!!.sheet.fullscreen = false }
        settle(12)
        // A tap on the picture brings the controls back.
        rule.onRoot().performTouchInput { click(Offset(800f, 300f)) }
        settle(8)
        rule.onNodeWithContentDescription("Minimise").performClick()
        settle(16)
        assertFalse("Minimise collapses to the floating player", appState!!.sheet.expanded)
    }

    @Test fun narrowingTheWindowReflowsTheFeed() {
        // Tall, so the feed's second row of titles is on screen to be measured.
        var window by mutableStateOf(DpSize(1280.dp, 1500.dp))
        val info = object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize get() = IntSize((window.width.value * 2).toInt(), (window.height.value * 2).toInt())
        }
        rule.mainClock.autoAdvance = false
        val videos = Fixtures.videos.take(3)
        val feed = Feed(shelves = listOf(Shelf(items = videos, kind = ShelfKind.FEED)))
        graph.pages.write("home-false", Feed.serializer(), feed)
        rule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides info) {
                Box(Modifier.requiredSize(window.width, window.height)) { Frame(ThemeMode.DARK, false) {} }
            }
        }
        settle()
        fun y(title: String) = rule.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.top
        val first = videos[0].title
        val third = videos[2].title
        rule.awaitFeedCard(third)
        assertTrue("three across in a wide window", y(third) == y(first))
        window = DpSize(800.dp, 1500.dp)
        settle(20)
        rule.onRoot().captureRoboImage("build/screenshots/tablet_43_turned_portrait.png")
        assertTrue("two across in a narrower window", y(videos[1].title) == y(first) && y(third) > y(first))
        window = DpSize(412.dp, 1500.dp)
        settle(20)
        assertTrue("one column in a phone-width window", y(videos[1].title) > y(first))
        rule.onRoot().captureRoboImage("build/screenshots/tablet_44_split_to_phone_width.png")
    }
}

private const val LANDSCAPE = "w1280dp-h800dp-xhdpi"
