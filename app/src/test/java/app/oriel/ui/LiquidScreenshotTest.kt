package app.oriel.ui

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.ChannelRef
import app.oriel.core.model.Feed
import app.oriel.core.model.ShortInfo
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.HistoryRoute
import app.oriel.ui.navigation.HomeRoute
import app.oriel.ui.navigation.ShortsRoute
import app.oriel.ui.screens.ShortsModel
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class LiquidScreenshotTest {
    @get:Rule
    val rule = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val graph get() = app.graph
    private var appState: AppState? = null
    private val state get() = appState!!

    private fun settle(rounds: Int = 16) {
        repeat(rounds) {
            waitForArtwork(25)
            // The system clock too: images cross-fade in by it, not by the compose clock.
            ShadowLooper.idleMainLooper(120, java.util.concurrent.TimeUnit.MILLISECONDS)
            rule.mainClock.advanceTimeBy(120)
        }
    }

    /** Frame by frame, as a phone would draw them. */
    private fun frames(ms: Long) {
        var t = 0L
        while (t < ms) {
            waitForArtwork(6)
            ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
            rule.mainClock.advanceTimeBy(16)
            t += 16
        }
    }

    private fun capture(name: String) = rule.onRoot().captureRoboImage("build/screenshots/$name.png")

    private fun start(playing: Boolean = true, setup: suspend (AppState) -> Unit = {}) {
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent { Frame(playing, setup) }
        settle(28)
    }

    @Composable
    private fun Frame(playing: Boolean, setup: suspend (AppState) -> Unit) {
        OrielTheme(ThemeMode.DARK, reduceAnimation = false, liquidGlass = true, liquidMotion = true) {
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

    /** Dragging the watch page's picture down: it leans long along the way it's pulled, its corners rounding. */
    @Test fun collapseMidDrag() {
        start(setup = { it.sheet.progress.snapTo(1f) })
        rule.onRoot().performTouchInput { down(Offset(width * 0.5f, height * 0.12f)) }
        repeat(14) {
            rule.onRoot().performTouchInput { moveBy(Offset(0f, height * 0.022f), delayMillis = 16) }
            frames(16)
        }
        capture("70_liquid_collapse_mid_drag")
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals("let go moving down, it lands in the window", 0f, state.sheet.progress.value, 0.01f)
    }

    /** Then back up under the same finger, quicker: it stretches the other way. */
    @Test fun expandMidDrag() {
        start(setup = { it.sheet.progress.snapTo(1f) })
        rule.onRoot().performTouchInput { down(Offset(width * 0.5f, height * 0.12f)) }
        repeat(20) {
            rule.onRoot().performTouchInput { moveBy(Offset(0f, height * 0.03f), delayMillis = 16) }
            frames(16)
        }
        repeat(8) {
            rule.onRoot().performTouchInput { moveBy(Offset(0f, -height * 0.035f), delayMillis = 16) }
            frames(16)
        }
        assertTrue("drag moved the player", state.sheet.progress.value < 1f)
        capture("71_liquid_expand_mid_drag")
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals("thrown up, it lands on the watch page", 1f, state.sheet.progress.value, 0.01f)
        assertEquals(0f, state.sheet.squash.value, 0.001f)
    }

    /** A card tapped on Home while a video plays in the window: the card's frame grows into the player as the window is absorbed. */
    @Test fun handoffFromFeedCard() {
        // The window up in the top corner, clear of the card.
        start(setup = { it.sheet.progress.snapTo(0f); it.sheet.pipCorner = 0 })
        rule.awaitFeedCard(Fixtures.videos[4].title)
        rule.onAllNodes(hasText(Fixtures.videos[4].title)).onFirst().performClick()
        frames(112)
        capture("76_liquid_handoff_feed_mid_flight")
        settle()
        assertEquals("the watch page is open", 1f, state.sheet.progress.value, 0.001f)
        assertEquals(Fixtures.videos[4].id, state.watch.state.value.video?.id)
    }

    /** Up next on the watch page: the row's frame flies up into the picture, the old one giving way under it. */
    @Test fun handoffFromUpNext() {
        start(setup = { it.sheet.progress.snapTo(1f) })
        // Up the page to the first of Up next.
        rule.onRoot().performTouchInput { swipe(Offset(width * 0.5f, height * 0.85f), Offset(width * 0.5f, height * 0.45f), 400) }
        settle(6)
        rule.onAllNodes(hasText(Fixtures.videos[1].title)).onFirst().performClick()
        frames(128)
        capture("78_liquid_handoff_up_next_mid_flight")
        settle()
        assertEquals(Fixtures.videos[1].id, state.watch.state.value.video?.id)
        assertEquals(1f, state.sheet.progress.value, 0.001f)
    }

    @Test fun aCancelledBackSwipeCanBeRetried() {
        start(playing = false, setup = { it.navigate(HistoryRoute) })
        settle(8)
        val dispatcher = (state.activity as ComponentActivity).onBackPressedDispatcher
        val y = 1100f
        rule.runOnUiThread { dispatcher.dispatchOnBackStarted(BackEventCompat(4f, y, 0f, BackEventCompat.EDGE_LEFT)) }
        for (i in 1..12) {
            rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(BackEventCompat(4f + i * 40f, y + i * 6f, i * 0.03f, BackEventCompat.EDGE_LEFT)) }
            frames(16)
        }
        frames(64)
        capture("81_liquid_back_swipe_mid_drag")
        rule.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        frames(96)
        capture("82_liquid_back_swipe_released")
        settle()
        assertTrue("cancelled, History stays", state.nav.currentBackStackEntry!!.destination.hasRoute(HistoryRoute::class))

        rule.runOnUiThread { dispatcher.dispatchOnBackStarted(BackEventCompat(4f, 900f, 0f, BackEventCompat.EDGE_LEFT)) }
        for (i in 1..10) {
            rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(BackEventCompat(4f + i * 60f, 900f, i * 0.05f, BackEventCompat.EDGE_LEFT)) }
            frames(16)
        }
        rule.runOnUiThread { dispatcher.onBackPressed() }
        frames(64)
        capture("83_liquid_back_swipe_committing")
        settle()
        assertTrue("popped to Home", state.nav.currentBackStackEntry!!.destination.hasRoute(HomeRoute::class))
    }

    /** A long title is one line over the picture until it's tapped, on a common tall phone. */
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    @Test fun shortsLongTitle() {
        val short = Fixtures.shorts[0]
        val title = "How to fold a whole week of fresh pasta in one minute, with only a rolling pin and a lot of flour #pasta #kitchen"
        ShortsModel.previewInfo = mapOf(short.id to ShortInfo(short.id, title, ChannelRef("Harbor Workshop", "UCfixture0"), likeCount = "12K", commentsCount = "318", commentsToken = "fixture"))
        try {
            start(playing = false, setup = { it.navigate(ShortsRoute(startId = short.id)) })
            settle(24)
            capture("98_short_title")
            val line = rule.onNode(hasText("How to fold", substring = true)).fetchSemanticsNode().size.height
            rule.onNode(hasText("How to fold", substring = true)).performClick()
            settle(8)
            assertTrue("the title opened", rule.onNode(hasText("How to fold", substring = true)).fetchSemanticsNode().size.height > line * 2)
            capture("98_short_title_open")
        } finally {
            ShortsModel.previewInfo = emptyMap()
        }
    }
}
