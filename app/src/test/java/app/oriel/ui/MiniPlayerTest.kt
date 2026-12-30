package app.oriel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.data.MiniPlayer
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.SearchRoute
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The mini player on the dock, and the tab bar folding around it, through the whole app with real touches. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class MiniPlayerTest {
    @get:Rule
    val rule = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<TestApp>().graph
    private var appState: AppState? = null
    private val state get() = appState!!
    private val density = 2f

    private fun settle(rounds: Int = 16) = repeat(rounds) {
        waitForArtwork(20)
        ShadowLooper.idleMainLooper(120, TimeUnit.MILLISECONDS)
        rule.mainClock.advanceTimeBy(120)
    }

    private fun frames(ms: Long) = repeat((ms / 16).toInt()) {
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        rule.mainClock.advanceTimeBy(16)
    }

    private fun start(theme: ThemeMode = ThemeMode.DARK) {
        graph.settings.update { it.copy(miniPlayer = MiniPlayer.BAR) }
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent { Frame(theme) }
        rule.awaitFeedCard(Fixtures.videos[4].title)
        settle(28)
        if (capturingScreenshots) {
            // Coil starts the crossfade on the first draw.
            rule.onRoot().captureToImage()
            settle(3)
        }
    }

    @Composable
    private fun Frame(theme: ThemeMode) {
        OrielTheme(theme, reduceAnimation = false, liquidGlass = true, liquidMotion = true) {
            val nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val activity = androidx.activity.compose.LocalActivity.current!!
            val connection = remember { PlayerConnection(activity, graph) }
            val app = remember { AppState(graph, nav, connection, scope, activity) }
            appState = app
            LaunchedEffect(Unit) {
                app.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard)
                connection.preview(listOf(Fixtures.watch.video!!) + Fixtures.videos.drop(1).take(3), 0, playing = true, positionMs = 300_000)
                nav.currentBackStackEntryFlow.first().lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
            }
            OrielRoot(app, inPip = false)
        }
    }

    private fun capture(name: String) = rule.onRoot().captureRoboImage("build/screenshots/$name.png")
    private fun bounds(label: String): Rect = rule.onNodeWithContentDescription(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun dp(v: Float) = v * density

    private fun drag(from: Offset, to: Offset, steps: Int, stepMs: Long = 16) {
        rule.onRoot().performTouchInput { down(from) }
        repeat(steps) { i ->
            rule.onRoot().performTouchInput { moveTo(from + to * ((i + 1f) / steps), delayMillis = stepMs) }
            frames(stepMs)
        }
    }

    private fun lift() {
        rule.onRoot().performTouchInput { up() }
        settle()
    }

    private fun scrollDown() {
        drag(Offset(dp(200f), dp(600f)), Offset(0f, -dp(300f)), 12)
        lift()
    }

    @Category(ScreenshotOnly::class) @Test fun light() {
        start(ThemeMode.LIGHT)
        capture("81_mini_bar_light")
        scrollDown()
        capture("83_mini_bar_folded_light")
    }

    @Test fun scrollingDownFoldsItIntoTheDockAndATapBringsTheTabsBack() {
        start()
        capture("80_mini_bar")
        val open = bounds("Now playing")
        assertTrue("the player clears the tabs", open.bottom <= bounds("Home").top)
        drag(Offset(dp(200f), dp(600f)), Offset(0f, -dp(300f)), 12)
        rule.onRoot().performTouchInput { up() }
        capture("82a_mini_bar_folding")
        settle()
        capture("82_mini_bar_folded")
        assertEquals(1f, state.dock.fold.value, 0.01f)
        val tucked = bounds("Now playing")
        val search = bounds("Search")
        assertTrue("lower and narrower", tucked.top > open.top && tucked.width < open.width)
        assertTrue("clear of the search circle", tucked.right < search.left)
        rule.onRoot().performTouchInput { down(Offset(dp(48f), tucked.center.y)); up() }
        settle()
        assertEquals("open again", 0f, state.dock.fold.value, 0.01f)
        assertEquals(open.top, bounds("Now playing").top, 1f)
    }

    @Test fun aTapOpensIt() {
        start()
        rule.onRoot().performTouchInput { down(bounds("Now playing").center); up() }
        settle()
        assertEquals(1f, state.sheet.progress.value, 0.001f)
    }

    @Test fun aSwipeUpOpensIt() {
        start()
        drag(bounds("Now playing").center, Offset(0f, -dp(200f)), 12)
        capture("85_mini_bar_rising")
        lift()
        assertEquals(1f, state.sheet.progress.value, 0.001f)
    }

    @Test fun pullingDownStopsPlaybackOnlyPastTheThreshold() {
        start()
        drag(bounds("Now playing").center, Offset(0f, dp(24f)), 24, 32)
        lift()
        assertEquals("not put away", 0, state.connection.stopRequests)
        drag(bounds("Now playing").center, Offset(0f, dp(60f)), 24, 32)
        lift()
        assertEquals("put away", 1, state.connection.stopRequests)
    }

    @Test fun searchOpensFromTheFoldedBar() {
        start()
        scrollDown()
        assertEquals(1f, state.dock.fold.value, 0.01f)
        rule.onRoot().performTouchInput { down(bounds("Search").center); up() }
        frames(160)
        capture("86_search_from_folded")
        settle()
        assertEquals(0f, state.dock.fold.value, 0.01f)
        assertTrue(state.nav.currentBackStackEntry!!.destination.hasRoute(SearchRoute::class))
        capture("87_search_with_mini_bar")
    }
}
