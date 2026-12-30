package app.oriel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.player.PIP_FLING_AWAY
import app.oriel.ui.player.PipRelease
import app.oriel.ui.player.isRise
import app.oriel.ui.player.pipRelease
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.OrielTheme
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The floating window's gestures, as YouTube's. Driven through the whole app with real touch
 * events and the clock run by hand. Liquid motion off unless a test says otherwise: the rules
 * are the same either way.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PlayerGestureTest {
    @get:Rule
    val rule = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<TestApp>().graph
    private var appState: AppState? = null
    private val state get() = appState!!
    private val density = 2f // xhdpi

    private fun settle(rounds: Int = 16) = repeat(rounds) {
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(120)
    }

    private fun start(liquid: Boolean = false, fullscreen: Boolean = false) {
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent { Frame(liquid, fullscreen) }
        settle(24)
    }

    @Composable
    private fun Frame(liquid: Boolean, fullscreen: Boolean) {
        OrielTheme(ThemeMode.DARK, reduceAnimation = false) {
            CompositionLocalProvider(LocalLiquidMotion provides liquid) {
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
                    app.sheet.progress.snapTo(if (fullscreen) 1f else 0f)
                    app.sheet.fullscreen = fullscreen
                }
                OrielRoot(app, inPip = false)
            }
        }
    }

    /** The window's bounds in px. */
    private fun window(): Rect = rule.onNodeWithContentDescription("Video window", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun dp(v: Float) = v * density

    /**
     * A finger down at [from], moved through [path] (offsets from [from], in px) one step every
     * [stepMs], then lifted, the clock following each step so the velocity is the path's own.
     */
    private fun gesture(from: Offset, path: List<Offset>, stepMs: Long = 16) {
        rule.onRoot().performTouchInput {
            down(from)
            for (o in path) moveTo(from + o, delayMillis = stepMs)
            up()
        }
        settle()
    }

    /** [steps] even steps to [to], in px. */
    private fun line(to: Offset, steps: Int) = (1..steps).map { to * (it.toFloat() / steps) }

    private val stops get() = state.connection.stopRequests

    private fun upwardFullscreenFlick() {
        rule.onRoot().performTouchInput {
            down(Offset(width * 0.3f, height * 0.6f))
            repeat(8) { moveBy(Offset(0f, -20f)); advanceEventTime(16) }
            up()
        }
    }

    private fun returnFrames(count: Int = 60) = repeat(count) {
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    @Test fun anotherFlickDuringFullscreenReturnDoesNotCrash() {
        start(fullscreen = true)
        repeat(3) {
            upwardFullscreenFlick()
            returnFrames(3)
        }
        returnFrames()
        assertTrue("repeated flicks stay fullscreen", state.sheet.fullscreen)
        assertEquals("watch page stays open", 1f, state.sheet.progress.value, 0.001f)
        assertEquals("playback was not stopped", 0, stops)
    }

    @Test fun cancelledLiquidFullscreenPullReturnsWithoutLeaving() {
        start(liquid = true, fullscreen = true)
        rule.onRoot().performTouchInput {
            down(0, Offset(width * 0.35f, height * 0.25f))
            repeat(10) { moveBy(0, Offset(0f, 22f)); advanceEventTime(16) }
            // A second finger takes over, cancelling the one-finger pull even past its leave threshold.
            down(1, Offset(width * 0.65f, height * 0.5f))
            moveBy(1, Offset(30f, 0f))
            up(1)
            up(0)
        }
        returnFrames()
        assertTrue("cancelled pull stays fullscreen", state.sheet.fullscreen)
        assertEquals("watch page stays open", 1f, state.sheet.progress.value, 0.001f)
    }

    /** Dragged into the zone past the edge and back out before letting go: it stays. */
    @Test fun dismissalDependsOnWhereTheDragEnds() {
        start()
        val w = window()
        val out = line(Offset(dp(130f), 0f), 30)
        val back = line(Offset(-dp(130f), 0f), 30).map { it + Offset(dp(130f), 0f) }
        gesture(w.center, out + back, stepMs = 25)
        assertEquals("not put away", 0, stops)
        assertEquals("back in its corner", 3, state.sheet.pipCorner)
        gesture(window().center, out, stepMs = 25)
        assertEquals("released past the edge", 1, stops)
    }

    /** A swipe up on it opens the watch page. */
    @Test fun swipeUpExpands() {
        start()
        val w = window()
        gesture(w.center, line(Offset(dp(10f), -dp(120f)), 10), stepMs = 16)
        assertEquals("not put away", 0, stops)
        assertEquals("the watch page", 1f, state.sheet.progress.value, 0.01f)
    }

    @Test fun draggingDownDismissesOnlyWhenItReachesTheTabBar() {
        start()
        gesture(window().center, line(Offset(0f, dp(24f)), 12), stepMs = 40)
        assertEquals("not put away", 0, stops)
        assertEquals("back in its corner", 3, state.sheet.pipCorner)
        gesture(window().center, line(Offset(0f, dp(90f)), 8))
        assertEquals("put away", 1, stops)
    }

    /** A tap opens the watch page. */
    @Test fun tapExpands() {
        start()
        rule.onNodeWithContentDescription("Video window", useUnmergedTree = true).performClick()
        settle()
        assertEquals("the watch page", 1f, state.sheet.progress.value, 0.01f)
    }

    @Test fun throwingAcrossLandsAndFlingingOffTheSideDismisses() {
        start(liquid = true)
        gesture(window().center, line(Offset(-dp(200f), 0f), 12), stepMs = 16)
        assertEquals("not put away", 0, stops)
        assertEquals("bottom-left corner", 2, state.sheet.pipCorner)
        assertTrue("came to rest at the left", window().left in 0f..dp(20f))
        assertEquals("still the window", 0f, state.sheet.progress.value, 0.01f)
        gesture(window().center, line(Offset(-dp(80f), 0f), 6), stepMs = 6)
        assertEquals("put away", 1, stops)
    }

    @Test fun releaseRules() {
        val sw = dp(412f)
        val w = dp(206f)
        val fling = dp(PIP_FLING_AWAY.value)
        val right = sw - w - dp(12f)
        val sh = dp(915f)
        val h = w * 9f / 16f
        val bar = sh - dp(84f)
        val low = bar - h - dp(12f)
        val high = dp(120f)
        fun release(x: Float, y: Float, vx: Float, vy: Float, pinched: Boolean = false) = pipRelease(x, y, w, h, sw, sh, bar, vx, vy, fling, pinched)
        assertEquals("half past, let go", PipRelease.AwayRight, release(right + dp(116f), low, 0f, 0f))
        assertEquals("just under half past", PipRelease.Land, release(sw - w * 0.52f, low, 0f, 0f))
        assertEquals("half past, thrown back in hard", PipRelease.Land, release(right + dp(116f), low, -fling * 1.2f, 0f))
        assertEquals("flung right, too slow", PipRelease.Land, release(right, low, fling * 0.8f, 0f))
        assertEquals("flung down and right: a move", PipRelease.Land, release(right, high, fling * 1.2f, fling * 1.2f))
        assertEquals("pinched past the edge", PipRelease.Land, release(right + dp(116f), low, 0f, 0f, pinched = true))
        assertEquals("half over the tab bar, let go", PipRelease.AwayDown, release(right, bar - h * 0.4f, 0f, 0f))
        assertEquals("just short of half over the tab bar", PipRelease.Land, release(right, bar - h * 0.52f, 0f, 0f))
        assertEquals("over the tab bar, thrown back up hard", PipRelease.Land, release(right, bar - h * 0.4f, 0f, -fling * 1.2f))
        assertEquals("flung down from the top: a move", PipRelease.Land, release(right, high, 0f, fling * 2f))
        assertEquals("flung down, too slow", PipRelease.Land, release(right, low, 0f, fling * 0.8f))
        assertTrue("steeply up rises", isRise(Offset(4f, -10f), 1))
        assertFalse("up toward a corner is a move", isRise(Offset(6f, -10f), 1))
        assertFalse("two fingers is a pinch", isRise(Offset(0f, -10f), 2))
    }
}
