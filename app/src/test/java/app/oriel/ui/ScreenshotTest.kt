package app.oriel.ui

import androidx.compose.ui.test.onNodeWithContentDescription
import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.pinch
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.SearchRoute
import app.oriel.ui.navigation.ShortsRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import app.oriel.ui.navigation.SettingsRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import app.oriel.util.ReportKind
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Rule
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.experimental.categories.Category
import app.oriel.ui.navigation.tabRoot
import app.oriel.ui.navigation.HomeRoute
import app.oriel.ui.navigation.ChannelRoute
import app.oriel.ui.navigation.PlaylistRoute
import app.oriel.ui.navigation.YouRoute
import androidx.navigation.toRoute
import app.oriel.ui.navigation.LocalPlaylistRoute
import androidx.navigation.NavDestination.Companion.hasRoute
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The whole app frame (OrielRoot) rendered offline with fixture data: pages
 * come from the stale-while-revalidate disk cache and the local library, the
 * player from the connection's preview state. Images are drawn by FakeArt.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ScreenshotTest {
    @get:Rule
    val rule = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val graph get() = app.graph
    private var appState: AppState? = null

    /** Shimmers never idle, so the clock runs by hand. */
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
        playing: Boolean = true,
        setup: suspend (AppState) -> Unit = {},
        after: () -> Unit = {},
        /** The whole screen, sheets' windows included, rather than the app's root alone. */
        screen: Boolean = false,
    ) {
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent { Frame(theme, playing, setup) }
        settle()
        after()
        settle(8)
        if (screen) captureScreenRoboImage("build/screenshots/$name.png")
        else rule.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    @Composable
    private fun Frame(theme: ThemeMode, playing: Boolean, setup: suspend (AppState) -> Unit) {
        OrielTheme(theme, reduceAnimation = true, liquidGlass = true) {
            val nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val activity = LocalContext.current as Activity
            val connection = remember { PlayerConnection(activity, graph) }
            val state = remember { AppState(graph, nav, connection, scope, activity) }
            appState = state
            LaunchedEffect(Unit) {
                if (playing) {
                    state.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard)
                    connection.preview(listOf(Fixtures.watch.video!!) + Fixtures.videos.drop(1).take(3), 0, playing = true, positionMs = 300_000)
                }
                // As a first tap would: navigate() drops pushes from a page still settling in.
                nav.currentBackStackEntryFlow.first().lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
                setup(state)
            }
            OrielRoot(state, inPip = false)
        }
    }

    @Category(ScreenshotOnly::class) @Test fun home() = shoot("01_home")

    @Category(ScreenshotOnly::class) @Test fun homeLight() = shoot("02_home_light", theme = ThemeMode.LIGHT)

    @Category(ScreenshotOnly::class) @Test fun watch() = shoot("03_watch", setup = { it.sheet.progress.snapTo(1f) })

    @Category(ScreenshotOnly::class) @Test fun comments() = shoot("04_comments", setup = { it.sheet.progress.snapTo(1f) }, after = {
        rule.onAllNodes(hasContentDescription("Comments")).onFirst().performClick()
    })

    /** The Reorder gesture itself: hold the first row's handle, drag it two rows down, let go. */
    @Test fun localPlaylistDragReorders() {
        graph.library.createPlaylist("Cabin inspiration", Fixtures.videos.take(5))
        val id = graph.library.state.value.localPlaylists.first().id
        val before = graph.library.state.value.localPlaylists.first().videos.map { it.id }
        shoot("25_playlist_dragging", playing = false, setup = { it.navigate(LocalPlaylistRoute(id)) }, after = {
            settle(4)
            rule.onNodeWithContentDescription("Reorder").performClick()
            settle(4)
            rule.onRoot().captureRoboImage("build/screenshots/24_playlist_reorder.png")
            val handles = rule.onAllNodes(hasContentDescription("Move"), useUnmergedTree = true).fetchSemanticsNodes()
            val row = handles[1].boundsInRoot.center.y - handles[0].boundsInRoot.center.y
            val grip = handles[0].boundsInRoot.center
            rule.onRoot().performTouchInput {
                down(grip)
                // In small steps, as a finger moves, past two neighbours' middles.
                repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, row * 2.1f / 20)); advanceEventTime(16) }
            }
            settle(6)
        })
        // Mid-drag: nothing written yet.
        org.junit.Assert.assertEquals(before, graph.library.state.value.localPlaylists.first().videos.map { it.id })
        rule.onRoot().performTouchInput { up() }
        settle(8)
        val after = graph.library.state.value.localPlaylists.first().videos.map { it.id }
        org.junit.Assert.assertEquals(listOf(before[1], before[2], before[0]) + before.drop(3), after)
    }

    @Category(ScreenshotOnly::class) @Test fun settings() = shoot("08_settings", playing = false, setup = { it.navigate(SettingsRoute) })

    @Test @Config(qualifiers = "w915dp-h412dp-xhdpi")
    fun fullscreenLocked() {
        shoot("10b_fullscreen_locked", setup = { it.sheet.progress.snapTo(1f); it.sheet.fullscreen = true }, after = {
            rule.onNodeWithContentDescription("Lock the screen").performClick()
            settle()
        })
        rule.onRoot().performTouchInput { down(center); moveBy(Offset(0f, 300f)); up() }
        settle()
        assertTrue("a swipe doesn't leave fullscreen", appState!!.sheet.fullscreen)
        rule.onNodeWithText("Unlock").performClick()
        settle(4)
        rule.onNodeWithContentDescription("Lock the screen").assertExists()
    }

    /** Light page from the artwork: the accent (replies, links) must still read on it. */
    @Category(ScreenshotOnly::class) @Test fun commentsLight() = shoot("15_comments_light", theme = ThemeMode.LIGHT, setup = { it.sheet.progress.snapTo(1f) }, after = {
        rule.onAllNodes(hasContentDescription("Comments")).onFirst().performClick()
    })

    /** Comments that failed to load say so, with Try again. */
    @Test fun commentsFailed() = shoot("15b_comments_failed", setup = {
        it.sheet.progress.snapTo(1f)
        it.watch.preview(Fixtures.watch, Fixtures.comments.copy(comments = emptyList(), error = "Couldn't load comments", failed = true), Fixtures.storyboard)
    }, after = {
        rule.onAllNodes(hasContentDescription("Comments")).onFirst().performClick()
        settle(8)
        val retry = hasText("Try again").and(hasAnySibling(hasText("Couldn't load comments")))
        assertEquals("retry offered for the failed comments", 1, count(retry))
        rule.onNode(retry).assertIsDisplayed()
    })

    /** Holding for 2x and then moving the finger down is still the hold, not the swipe out. */
    @Test @Config(qualifiers = "w915dp-h412dp-xhdpi")
    fun holdThenDragKeepsFullscreen() {
        shoot("18b_fullscreen_hold_drag", setup = { it.sheet.progress.snapTo(1f); it.sheet.fullscreen = true }, after = {
            rule.onRoot().performTouchInput { down(Offset(width * 0.3f, height * 0.25f)) }
            rule.mainClock.advanceTimeBy(900)
            assertEquals("2× hold active", 1, count(hasText("2×")))
            rule.onRoot().performTouchInput {
                for (i in 1..10) moveTo(Offset(width * 0.3f, height * (0.25f + i * 0.05f)))
                up()
            }
        })
        assertTrue("the hold keeps fullscreen", appState!!.sheet.fullscreen)
        assertEquals("released", 0, count(hasText("2×")))
    }

    /** A slow sideways drag on the picture is nobody's gesture: it doesn't sit out the timeout and turn into the 2x hold. */
    @Test fun slowSidewaysDragIsNoHold() {
        shoot("18c_slow_drag_no_hold", setup = { it.sheet.progress.snapTo(1f) }, after = {
            rule.onRoot().performTouchInput { down(Offset(70f, 320f)) }
            repeat(12) {
                rule.mainClock.advanceTimeBy(50)
                rule.onRoot().performTouchInput { moveBy(Offset(10f, 0f)) }
            }
            settle(2)
            assertEquals("no 2x", 0, rule.onAllNodes(hasText("2×")).fetchSemanticsNodes().size)
            rule.onRoot().performTouchInput { up() }
        })
    }

    /** A tap on a side and then a drag (here a short pull on the fullscreen picture) is the drag's: it doesn't seek. */
    @Test @Config(qualifiers = "w915dp-h412dp-xhdpi")
    fun tapThenDragDoesntSeek() {
        shoot("18d_tap_then_drag_no_seek", setup = { it.sheet.progress.snapTo(1f); it.sheet.fullscreen = true }, after = {
            val at = Offset(300f, 400f)
            rule.onRoot().performTouchInput { down(at); up() }
            rule.mainClock.advanceTimeBy(100)
            rule.onRoot().performTouchInput {
                down(at)
                repeat(8) { moveBy(Offset(0f, 6f)); advanceEventTime(16) }
                up()
            }
            settle(2)
            assertEquals("no seek", 0, rule.onAllNodes(hasText("seconds", substring = true)).fetchSemanticsNodes().size)
        })
        assertTrue("still fullscreen", appState!!.sheet.fullscreen)
    }

    /** Back with the comments open closes the comments, not the watch page under them. */
    @Test fun backClosesPanelFirst() {
        fun panelOpen() = rule.onAllNodes(hasContentDescription("Close")).fetchSemanticsNodes().isNotEmpty()
        shoot("19_back_closes_panel", setup = { it.sheet.progress.snapTo(1f) }, after = {
            rule.onAllNodes(hasContentDescription("Comments")).onFirst().performClick()
            settle(8)
            assertTrue("comments open", panelOpen())
            androidx.test.espresso.Espresso.pressBack()
        })
        assertFalse("back closed the comments", panelOpen())
        assertTrue("the watch page is still open", appState!!.sheet.expanded)
    }

    /** With the comments' list at its top, a pull down on the list pulls the panel down and closes it, as an iOS sheet does. */
    @Test fun pullDownOnListClosesPanel() {
        fun panelOpen() = rule.onAllNodes(hasContentDescription("Close")).fetchSemanticsNodes().isNotEmpty()
        shoot("19b_pull_closes_panel", setup = { it.sheet.progress.snapTo(1f) }, after = {
            rule.onAllNodes(hasContentDescription("Comments")).onFirst().performClick()
            settle(8)
            assertTrue("comments open", panelOpen())
            // A frame between moves, as on a phone, so the panel moves under the finger as it pulls.
            rule.onRoot().performTouchInput { down(Offset(width * 0.5f, height * 0.6f)) }
            repeat(30) {
                rule.mainClock.advanceTimeBy(16)
                rule.onRoot().performTouchInput { moveBy(Offset(0f, 15f)) }
            }
            rule.mainClock.advanceTimeBy(200)
            rule.onRoot().performTouchInput { up() }
            settle(8)
        })
        assertFalse("the pull closed the comments", panelOpen())
        assertTrue("the watch page is still open", appState!!.sheet.expanded)
    }

    /**
     * A short opened from Home is a page on Home's stack: the tab bar still says Home, and
     * tapping Home goes back to the feed.
     */
    @Test fun homeTabLeavesAShortOpenedFromHome() {
        shoot("23_home_after_short", playing = false, after = {
            appState!!.openShort(Fixtures.videos[0].copy(isShort = true))
            settle(8)
            assertTrue("the short is open", appState!!.nav.currentBackStackEntry!!.destination.hasRoute(ShortsRoute::class))
            assertEquals("and it belongs to Home", null, appState!!.nav.currentBackStackEntry!!.tabRoot())
            appState!!.selectTab(Tab.HOME)
            settle(8)
        })
        assertTrue("back on Home", appState!!.nav.currentBackStackEntry!!.destination.hasRoute(HomeRoute::class))
    }

    private fun top() = appState!!.nav.currentBackStackEntry!!

    /** Channel B opened from channel A stacks on it, and back goes to A. */
    @Test fun channelFromChannelGoesBackToTheFirst() {
        shoot("60_channel_from_channel", playing = false, after = {
            appState!!.openChannel(CHANNEL_A)
            settle(8)
            appState!!.openChannel(CHANNEL_B)
            settle(8)
            // The same channel again is no push.
            appState!!.openChannel(CHANNEL_B)
            settle(8)
            assertEquals(ChannelRoute(CHANNEL_B), top().toRoute<ChannelRoute>())
            appState!!.back()
            settle(8)
        })
        assertEquals("back on the first channel", ChannelRoute(CHANNEL_A), top().toRoute<ChannelRoute>())
        appState!!.back()
        settle(8)
        assertTrue("then Home", top().destination.hasRoute(HomeRoute::class))
    }

    /** Search, then You, then Home: Home, not Search restored over it; Search comes back from its button. */
    @Test fun searchThenYouThenHome() {
        shoot("61_search_you_home", playing = false, after = {
            appState!!.openSearch()
            settle(8)
            assertTrue("search is open", top().destination.hasRoute(SearchRoute::class))
            appState!!.selectTab(Tab.YOU)
            settle(8)
            assertTrue("on You", top().destination.hasRoute(YouRoute::class))
            appState!!.selectTab(Tab.HOME)
            settle(8)
        })
        assertTrue("on Home", top().destination.hasRoute(HomeRoute::class))
        appState!!.openSearch()
        settle(8)
        assertTrue("search opens again", top().destination.hasRoute(SearchRoute::class))
    }

    /** Home, a channel, Search, then Home: Home's tab comes back as it was left, on the channel. */
    @Test fun homeChannelSearchHome() {
        shoot("62_home_channel_search_home", playing = false, after = {
            appState!!.openChannel(CHANNEL_A)
            settle(8)
            appState!!.openSearch()
            settle(8)
            assertTrue("search is open", top().destination.hasRoute(SearchRoute::class))
            appState!!.selectTab(Tab.HOME)
            settle(8)
        })
        assertEquals("back on Home's channel", ChannelRoute(CHANNEL_A), top().toRoute<ChannelRoute>())
        appState!!.back()
        settle(8)
        assertTrue("then Home", top().destination.hasRoute(HomeRoute::class))
    }

    /** Shared text: the first YouTube link in it, without the punctuation after it; anything else isn't opened. */
    @Test fun sharedTextOpensTheFirstYouTubeLink() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Frame(ThemeMode.DARK, playing = false) {} }
        settle()
        fun share(text: String) = appState!!.handleIntent(android.content.Intent(android.content.Intent.ACTION_SEND).putExtra(android.content.Intent.EXTRA_TEXT, text))
        assertTrue(share("Look at this (https://example.com/a) and https://www.youtube.com/playlist?list=PLtest123!"))
        settle(8)
        assertEquals(PlaylistRoute("PLtest123"), top().toRoute<PlaylistRoute>())
        assertTrue(share("“https://youtube.com/channel/$CHANNEL_B”."))
        settle(8)
        assertEquals(ChannelRoute(CHANNEL_B), top().toRoute<ChannelRoute>())
        assertFalse("not a video id", share("https://youtu.be/nope"))
        assertFalse("not YouTube", share("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(share("https://www.youtube.com/hashtag/cats."))
        settle(8)
        assertEquals(SearchRoute("#cats"), top().toRoute<SearchRoute>())
        assertTrue(share("https://YOUTU.BE/dQw4w9WgXcQ"))
    }

    @Test fun swipeUpNeedsEnoughTravelToGoFullscreen() {
        shoot("34_swiped_up_fullscreen", setup = { it.sheet.progress.snapTo(1f) }, after = {
            rule.onRoot().performTouchInput { swipe(Offset(width * 0.22f, height * 0.16f), Offset(width * 0.22f, height * 0.14f), 500) }
            settle()
            assertFalse(appState!!.sheet.fullscreen)
            assertTrue(appState!!.sheet.expanded)
            rule.onRoot().performTouchInput { swipe(Offset(width * 0.22f, height * 0.16f), Offset(width * 0.22f, height * 0.02f), 220) }
        })
        assertTrue(appState!!.sheet.fullscreen)
    }

    /** Its play/pause and close are always on it, with no press needed; close stops playback. */
    @Test fun pipWindowShowsCloseAndPlay() {
        shoot("21b_pip_controls", setup = { it.sheet.progress.snapTo(0f) })
        assertTrue("play/pause showing", rule.onAllNodes(hasContentDescription("Pause").or(hasContentDescription("Play"))).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithContentDescription("Close", useUnmergedTree = true).performClick()
        settle(4)
        assertEquals("playback was stopped", 1, appState!!.connection.stopRequests)
    }

    /** Two fingers spread on the window make it bigger, and it stays that size in its corner. */
    @Test fun pipWindowPinchesBigger() {
        shoot("31_pip_pinched", setup = { it.sheet.progress.snapTo(0f) }, after = {
            val window = rule.onNodeWithContentDescription("Video window", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val c = window.center
            val d = window.width * 0.15f
            rule.onRoot().performTouchInput {
                pinch(c - Offset(d, 0f), c - Offset(d * 3, 0f), c + Offset(d, 0f), c + Offset(d * 3, 0f), 400)
            }
            settle(16)
        })
        assertTrue("bigger: ${appState!!.sheet.pipScale}", appState!!.sheet.pipScale > 1.3f)
        assertEquals("not stopped", 0, appState!!.connection.stopRequests)
        assertEquals("still collapsed", 0f, appState!!.sheet.progress.value, 0.01f)
    }

    /** A diagonal throw from the top right to the bottom left lands in that corner; it doesn't put the window away. */
    @Test fun pipWindowDiagonalThrowLandsInACorner() {
        shoot("27b_pip_diagonal", setup = { it.sheet.progress.snapTo(0f); it.sheet.pipCorner = 1 }, after = {
            val window = rule.onNodeWithContentDescription("Video window", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            // Let go above the tab bar: dragged half onto it, letting go puts the window away.
            rule.onRoot().performTouchInput { swipe(window.center, Offset(width * 0.02f, height * 0.6f), 180) }
            settle(16)
        })
        assertEquals("bottom-left corner", 2, appState!!.sheet.pipCorner)
        assertEquals("not stopped", 0, appState!!.connection.stopRequests)
    }

    private val report = ReportRequest(ReportKind.PLAYBACK, "https://youtu.be/${Fixtures.videos[0].id}", "It stops after a few seconds and says it couldn't play the video.")

    // Counted, not fetched one-or-throw: a miss in a tree this big (the whole app under the
    // sheet) prints every node into the failure message, which takes the better part of an hour.
    private fun count(matcher: androidx.compose.ui.test.SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    /** The sheet scrolled by a finger, with the clock run by hand so the fling settles. */
    private fun scrollSheet() {
        repeat(2) {
            rule.onAllNodes(hasText("Something's broken")).onFirst().performTouchInput { swipeUp(startY = bottom + 600f, endY = top - 400f, durationMillis = 300) }
            settle(10)
        }
    }

    @Category(ScreenshotOnly::class) @Test fun reportSheetLight() = shoot("37_report_sheet_light", theme = ThemeMode.LIGHT, playing = false, screen = true, setup = { it.report = report })

    @Test fun reportPreview() {
        shoot("40_report_preview", playing = false, screen = true, setup = { it.report = report }, after = {
            assertEquals(1, count(hasContentDescription("What happened?")))
            assertEquals(1, count(hasContentDescription("Video link")))
            assertEquals(1, count(hasText("A video won't play").and(androidx.compose.ui.test.isSelected())))
            assertEquals(1, count(hasText("Include diagnostics").and(androidx.compose.ui.test.isOn())))
            scrollSheet()
            assertEquals("share row", 1, count(hasText("Share…")))
            assertEquals("issue row", 1, count(hasText("Open a GitHub issue")))
            rule.onAllNodes(hasText("Preview report")).onFirst().performClick()
            settle(8)
        })
        val preview = hasText(report.description, substring = true)
            .and(hasText(report.videoLink!!, substring = true))
            .and(hasText("Settings:", substring = true))
        assertEquals("description, link and diagnostics in the preview", 1, count(preview))
    }

    private companion object {
        const val CHANNEL_A = "UCaaaaaaaaaaaaaaaaaaaaaa"
        const val CHANNEL_B = "UCbbbbbbbbbbbbbbbbbbbbbb"
    }
}
