package app.oriel.ui

import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.CaptionTrack
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.playback.PreviewState
import app.oriel.ui.player.CaptionsState
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val LANDSCAPE = "w915dp-h412dp-xhdpi"

/** The controls over the picture, through the whole app: what they do, and how each of their states looks. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PlayerControlsTest {
    @get:Rule
    val rule = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<TestApp>().graph
    private lateinit var state: AppState
    private val connection get() = state.connection
    private val settings get() = graph.settings.current

    private class Setup(
        val full: Boolean = false, val theme: ThemeMode = ThemeMode.DARK, val rtl: Boolean = false, val solid: Boolean = false, val fontScale: Float = 1f,
        val queue: Int = 1, val state: PreviewState = PreviewState(), /** Still, for the pictures; the tests of a throw or a settle move. */
        val still: Boolean = true,
    )

    private fun settle(rounds: Int = 8) = repeat(rounds) {
        waitForArtwork(15)
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(60)
    }

    private fun start(s: Setup = Setup()) {
        rule.mainClock.autoAdvance = false
        val packages = ApplicationProvider.getApplicationContext<TestApp>().packageManager
        shadowOf(packages).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        val queue = listOf(Fixtures.watch.video!!) + Fixtures.videos.drop(1).take(s.queue - 1)
        rule.setContent {
            OrielTheme(s.theme, reduceAnimation = s.still, reduceBlur = s.solid) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (s.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalDensity provides Density(LocalDensity.current.density, s.fontScale),
                ) {
                    val nav = rememberNavController()
                    val scope = rememberCoroutineScope()
                    val activity = LocalActivity.current!!
                    val connection = remember { PlayerConnection(activity, graph) }
                    val app = remember { AppState(graph, nav, connection, scope, activity) }
                    state = app
                    LaunchedEffect(Unit) {
                        val track = CaptionTrack("en", "English", false, "https://example.com")
                        app.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard, CaptionsState(listOf(track), known = true))
                        connection.preview(queue, 0, playing = false, positionMs = 300_000, state = s.state)
                        app.sheet.progress.snapTo(1f)
                        app.sheet.fullscreen = s.full
                    }
                    OrielRoot(app, inPip = false)
                }
            }
        }
        // The pictures arrive while it's paused, when the controls stay.
        settle(30)
        rule.runOnUiThread { connection.preview(queue, 0, playing = true, positionMs = 300_000, state = s.state) }
        settle(6)
    }

    private fun shoot(name: String) = rule.onRoot().captureRoboImage("build/screenshots/controls/$name.png")

    private fun count(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size
    private fun described(text: String) = rule.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().size

    /** A finger held on the picture, clear of the buttons. */
    private fun hold(at: Offset = Offset(200f, 240f)) {
        rule.onRoot().performTouchInput { down(at) }
        settle(12)
    }

    private fun slide(by: Offset, steps: Int = 10) {
        rule.onRoot().performTouchInput { repeat(steps) { moveBy(by / steps.toFloat(), delayMillis = 20) } }
        settle(5)
    }

    private fun lift() {
        rule.onRoot().performTouchInput { up() }
        settle()
    }

    private fun show() {
        if (described("Settings") == 0) { rule.onRoot().performTouchInput { down(Offset(width / 2f, 90f)); up() }; settle() }
    }

    private fun await(what: String, ready: () -> Boolean) {
        repeat(60) { if (ready()) return; settle(1) }
        throw AssertionError("never: $what")
    }

    @Test fun aHoldIsFasterUntilItLifts() {
        start()
        hold()
        assertEquals(2f, connection.speed.value, 0f)
        rule.onNodeWithText("Slide up to keep").assertIsDisplayed()
        shoot("p_hold")
        lift()
        assertEquals(1f, connection.speed.value, 0f)
        assertEquals("a hold is no choice of speed", 1f, settings.defaultSpeed, 0f)
        assertEquals(0, count("Slide up to keep"))
    }

    @Test fun slidingAlongAHoldPicksItsSpeedAndTheNextHoldHasIt() {
        start()
        hold()
        slide(Offset(2 * (10f + 44f), 0f))
        assertEquals(2.5f, connection.speed.value, 0f)
        lift()
        assertEquals(1f, connection.speed.value, 0f)
        assertEquals(2.5f, settings.holdSpeed, 0f)
        hold()
        assertEquals(2.5f, connection.speed.value, 0f)
        lift()
    }

    @Test fun slidingUpKeepsItAndOffersTheWayBack() {
        start()
        hold()
        slide(Offset(0f, -140f))
        rule.onNodeWithText("Let go to keep").assertIsDisplayed()
        shoot("p_hold_keep")
        lift()
        assertEquals(2f, connection.speed.value, 0f)
        assertEquals("it's the speed now", 2f, settings.defaultSpeed, 0f)
        settle()
        shoot("p_kept")
        rule.onNodeWithContentDescription("Back to 1×").performClick()
        settle()
        assertEquals(1f, connection.speed.value, 0f)
        assertEquals(1f, settings.defaultSpeed, 0f)
        assertEquals(0, described("Back to 1×"))
    }

    @Test fun slidUpAndBackDownItIsntKept() {
        start(Setup(still = false))
        hold()
        slide(Offset(0f, -140f))
        slide(Offset(0f, 130f))
        lift()
        assertEquals(1f, connection.speed.value, 0f)
    }

    @Test fun aHoldThatsCancelledGoesBackToo() {
        start(Setup(still = false))
        hold()
        slide(Offset(0f, -140f))
        rule.onRoot().performTouchInput { cancel() }
        settle()
        assertEquals(1f, connection.speed.value, 0f)
    }

    @Test fun aHoldWhileAlreadyFastIsNormal() {
        start()
        rule.runOnUiThread { connection.setSpeed(3f) }
        settle()
        hold()
        assertEquals(1f, connection.speed.value, 0f)
        lift()
        assertEquals(3f, connection.speed.value, 0f)
    }

    /** What's playing changes under the controls. */
    private fun turnTo(playing: Boolean, behindLiveMs: Long? = null) {
        rule.runOnUiThread { connection.preview(listOf(Fixtures.watch.video!!), 0, playing, positionMs = 300_000, state = PreviewState(behindLiveMs = behindLiveMs)) }
        settle()
    }

    @Test fun liveAHoldDoesNothing() {
        start(Setup(state = PreviewState(behindLiveMs = 0)))
        hold()
        assertEquals(1f, connection.speed.value, 0f)
        lift()
    }

    @Test fun pausedAHoldDoesNothing() {
        start()
        turnTo(playing = false)
        hold()
        assertEquals(1f, connection.speed.value, 0f)
        lift()
    }

    @Test fun aHoldEndsWithItsOwnFinger() {
        start()
        hold()
        rule.onRoot().performTouchInput { down(1, Offset(600f, 300f)) }
        settle(2)
        rule.onRoot().performTouchInput { up(0) }
        settle(2)
        assertEquals(1f, connection.speed.value, 0f)
        rule.onRoot().performTouchInput { up(1) }
    }

    @Test fun aLiveStreamComingOnEndsAHold() {
        start()
        hold()
        turnTo(playing = true, behindLiveMs = 0)
        assertEquals(0, count("Slide up to keep"))
        slide(Offset(120f, 0f))
        assertEquals(1f, connection.speed.value, 0f)
        lift()
        assertEquals(1f, connection.speed.value, 0f)
    }

    @Test fun aLiveStreamComingOnPutsTheRulerAndTheWayBackAway() {
        start()
        hold()
        slide(Offset(0f, -140f))
        lift()
        assertEquals(1, described("Back to 1×"))
        rule.onNodeWithContentDescription("Speed 2×").performClick()
        settle(4)
        turnTo(playing = true, behindLiveMs = 0)
        assertEquals("the ruler", 0, count("Normal"))
        assertEquals("the way back", 0, described("Back to 1×"))
        rule.runOnUiThread { connection.setSpeed(1f); connection.setSpeed(2f) }
        assertEquals("nothing sets it", 1f, connection.speed.value, 0f)
    }

    @Test fun aHoldTakesOverFromARulerStillTurning() {
        start(Setup(still = false))
        rule.onNodeWithContentDescription("Speed 1×").performClick()
        settle(4)
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress).and(hasContentDescription("Speed")))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(8f) }
        rule.onRoot().performTouchInput { down(Offset(200f, 150f)); advanceEventTime(600) }
        settle(20)
        rule.onNodeWithText("Slide up to keep").assertIsDisplayed()
        assertEquals("not chosen", 1f, settings.defaultSpeed, 0f)
        lift()
        assertEquals(1f, settings.defaultSpeed, 0f)
        assertEquals("back to the one last chosen", 1f, connection.speed.value, 0f)
    }

    @Test fun aTapInTheMiddlePutsTheRulerAway() {
        start()
        val middle = rule.onNodeWithContentDescription("Pause").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithContentDescription("Speed 1×").performClick()
        settle()
        rule.onRoot().performTouchInput { down(Offset(middle.center.x, middle.top + 8f)); up() }
        settle()
        assertEquals(0, rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress).and(hasContentDescription("Speed"))).fetchSemanticsNodes().size)
        assertEquals("playing still", 1, described("Pause"))
    }

    @Test fun behindTheRulerThereIsNothingToFind() {
        start()
        rule.onNodeWithContentDescription("Speed 1×").performClick()
        settle()
        assertEquals(0, described("Full screen"))
    }

    @Test fun theWayBackIsSaidOnce() {
        start()
        rule.runOnUiThread { connection.seekTo(900_000) }
        settle()
        assertEquals(1, described("Back to 5:00"))
        assertEquals(0, count("Back to 5:00"))
    }

    @Test fun talkBackSwitchedOnKeepsTheControls() {
        start()
        val manager = ApplicationProvider.getApplicationContext<TestApp>().getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        rule.runOnUiThread { shadowOf(manager).setEnabled(true); shadowOf(manager).setTouchExplorationEnabled(true) }
        settle()
        assertEquals("it's noticed", 1, described("Forward ${settings.doubleTapSeekSec} seconds"))
        fun tap() { rule.onRoot().performTouchInput { down(Offset(412f, 90f)); up() }; settle() }
        tap()
        assertEquals("a tap still hides them", 0, described("Pause"))
        tap()
        assertEquals(1, described("Pause"))
        settle(80)
        assertEquals("they stay", 1, described("Pause"))
    }

    @Test fun pausedALiveStreamFallsBehind() {
        start(Setup(state = PreviewState(behindLiveMs = 0)))
        turnTo(playing = false, behindLiveMs = 0)
        turnTo(playing = false, behindLiveMs = 80_000)
        settle(20)
        rule.onNodeWithText("1:20 behind").assertIsDisplayed()
    }

    @Test fun beforeTheFirstChapterTheyreStillThere() {
        start()
        val page = Fixtures.watch.page!!
        rule.runOnUiThread { state.watch.preview(Fixtures.watch.copy(page = page.copy(chapters = page.chapters.map { it.copy(startMs = it.startMs + 400_000) })), Fixtures.comments, Fixtures.storyboard) }
        settle()
        assertTrue(rule.onAllNodes(hasText("Chapters").and(androidx.compose.ui.test.hasClickAction())).fetchSemanticsNodes().isNotEmpty())
        shoot("p_before_chapters")
    }

    @Test fun translationsLeadBackToTheCaptions() {
        start()
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        rule.onAllNodes(hasText("Captions"))[0].performClick()
        settle(12)
        rule.onNodeWithText("Translate…").performClick()
        settle()
        rule.runOnUiThread { state.activity.let { it as androidx.activity.ComponentActivity }.onBackPressedDispatcher.onBackPressed() }
        settle(12)
        rule.onNodeWithText("Translate…").assertExists()
        rule.onNodeWithText("Translate…").performClick()
        settle()
        shoot("p_translate")
        rule.onNodeWithText("Back to captions").performClick()
        settle()
        rule.onNodeWithText("Translate…").assertExists()
    }

    @Test fun uprightInFullscreenTheSettingsRiseFromBelow() {
        start(Setup(full = true))
        shoot("t_rest")
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        rule.onNodeWithText("Sleep timer").assertExists()
        shoot("t_settings")
        val sheet = rule.onNodeWithText("Quality").fetchSemanticsNode().boundsInRoot
        assertTrue("across the whole width, from the left: $sheet", sheet.left < 60f)
    }

    @Test fun theSpeedOpensItsRuler() {
        start()
        shoot("p_rest")
        rule.onNodeWithContentDescription("Speed 1×").performClick()
        settle()
        val ruler = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress).and(hasContentDescription("Speed"))
        rule.onNode(ruler).performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        await("1.75×") { settings.defaultSpeed == 1.75f }
        settle(2)
        assertEquals(1.75f, connection.speed.value, 0f)
        shoot("p_ruler")
        rule.onNodeWithText("Normal").performClick()
        await("normal") { settings.defaultSpeed == 1f }
        rule.onRoot().performTouchInput { down(Offset(412f, 90f)); up() }
        settle()
        assertEquals("a tap on the picture puts it away", 0, rule.onAllNodes(ruler).fetchSemanticsNodes().size)
        assertEquals("and leaves the controls", 1, described("Settings"))
    }

    @Test fun pressingTheSpeedAndSlidingTurnsItInOneMove() {
        start(Setup(still = false))
        val at = rule.onNodeWithContentDescription("Speed 1×").fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput { down(at); repeat(12) { moveBy(Offset(-20f, 0f), delayMillis = 24) } }
        settle(4)
        assertTrue("faster to the left: ${connection.speed.value}", connection.speed.value in 1.3f..2f)
        assertEquals("not chosen until it's let go", 1f, settings.defaultSpeed, 0f)
        rule.onRoot().performTouchInput { advanceEventTime(200); up() }
        await("it's chosen") { settings.defaultSpeed > 1f }
        assertEquals(settings.defaultSpeed, connection.speed.value, 0f)
    }

    @Test fun theTimeTurnsToWhatsLeft() {
        start()
        val length = Fixtures.watch.video!!.durationSec!! * 1000L
        rule.onNodeWithContentDescription("5:00 of ${app.oriel.util.Format.durationMs(length)}").performClick()
        settle()
        assertTrue(settings.timeLeft)
        rule.runOnUiThread { connection.setSpeed(1.5f) }
        settle()
        rule.onNodeWithContentDescription("5:00, ${app.oriel.util.Format.durationMs(((length - 300_000) / 1.5).toLong())} left").assertExists()
        shoot("p_left")
    }

    @Test fun aLongSeekOffersTheWayBack() {
        start()
        rule.runOnUiThread { connection.seekTo(310_000) }
        settle(2)
        assertNull("not a short one", connection.leftAt.value)
        rule.runOnUiThread { connection.seekTo(900_000) }
        settle()
        shoot("p_way_back")
        rule.onNodeWithContentDescription("Back to 5:00").performClick()
        settle()
        assertNull(connection.leftAt.value)
    }

    @Test fun offTheBarAScrubIsFineAndBackToItsStartIsNoSeek() {
        start()
        val bar = rule.onNodeWithContentDescription("Seek").fetchSemanticsNode().boundsInRoot
        val from = bar.left + bar.width * 300_000f / (Fixtures.watch.video!!.durationSec!! * 1000L)
        val y = bar.bottom - 32f
        rule.onRoot().performTouchInput { down(Offset(from + 60f, y)); repeat(10) { moveBy(Offset(20f, 0f), delayMillis = 40) }; repeat(10) { moveBy(Offset(0f, -28f), delayMillis = 40) } }
        settle(4)
        rule.onNodeWithText("Fine").assertIsDisplayed()
        shoot("p_scrub_fine")
        rule.onRoot().performTouchInput { repeat(10) { moveBy(Offset(0f, 28f), delayMillis = 40) }; repeat(13) { moveBy(Offset(-20f, 0f), delayMillis = 40) } }
        settle(2)
        assertEquals(0, count("Fine"))
        lift()
        assertNull("it went nowhere", connection.leftAt.value)
    }

    @Test fun theTransportIsOnlyWhatThereIs() {
        start()
        assertEquals(1, described("Pause"))
        assertEquals("nothing either side", 0, described("Next"))
        assertEquals("a double tap does it", 0, described("Forward 10 seconds"))
    }

    @Test fun exploringByTouchThereAreButtonsForTheGestures() {
        val manager = ApplicationProvider.getApplicationContext<TestApp>().getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        start(Setup(queue = 4))
        assertEquals(1, described("Forward ${settings.doubleTapSeekSec} seconds"))
        assertEquals(1, described("Next"))
        settle(80)
        assertEquals("they stay", 1, described("Pause"))
        shoot("p_talkback")
    }

    @Test fun behindLiveItSaysSo() {
        start(Setup(state = PreviewState(behindLiveMs = 80_000)))
        rule.onNodeWithText("1:20 behind").assertIsDisplayed()
        rule.onNodeWithText("Go live").assertIsDisplayed()
        shoot("p_live_behind")
    }

    @Test fun atTheEdgeItsJustLive() {
        start(Setup(state = PreviewState(behindLiveMs = 4_000)))
        assertEquals("the badge, and the chat's tab", 2, count("Live"))
        assertEquals(0, count("Go live"))
    }

    @Test fun aStallShowsWithTheControlsAway() {
        start(Setup(state = PreviewState(buffering = true)))
        await("the controls to go") { described("Settings") == 0 }
        settle(12)
        shoot("p_stall")
    }

    @Test fun theSettingsKeepThePictureInView() {
        start()
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        rule.onNodeWithText("Share from 5:00").assertExists()
        shoot("p_settings")
        rule.onNodeWithText("Sleep timer").performClick()
        settle(12)
        rule.onNodeWithText("30 min").assertExists()
        shoot("p_settings_open")
    }

    @Category(ScreenshotOnly::class) @Test fun theSettingsOnALightPage() {
        start(Setup(theme = ThemeMode.LIGHT))
        shoot("p_rest_light")
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        shoot("p_settings_light")
    }

    @Category(ScreenshotOnly::class) @Test fun solidWithoutTransparency() {
        start(Setup(solid = true, queue = 4))
        rule.runOnUiThread { connection.seekTo(900_000) }
        settle()
        shoot("p_solid")
    }

    @Category(ScreenshotOnly::class) @Test fun largeText() {
        start(Setup(fontScale = 1.6f))
        shoot("p_large_text")
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        shoot("p_settings_large_text")
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun fullscreen() {
        start(Setup(full = true))
        shoot("f_rest")
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        assertEquals("the controls leave the picture to it", 0, described("Pause"))
        shoot("f_settings")
        rule.onRoot().performTouchInput { down(Offset(300f, 400f)); up() }
        settle(20)
        assertEquals("a tap beside it closes it", 0, count("Sleep timer"))
        assertTrue(state.sheet.fullscreen)
        show()
        assertEquals(1, described("Pause"))
    }

    @Category(ScreenshotOnly::class) @Test @Config(qualifiers = LANDSCAPE)
    fun fullscreenWithAQueue() {
        start(Setup(full = true, queue = 4))
        rule.runOnUiThread { connection.setSpeed(1.5f); graph.settings.update { it.copy(timeLeft = true) } }
        settle()
        shoot("f_queue")
        rule.onNodeWithContentDescription("Speed 1.5×").performClick()
        settle()
        shoot("f_ruler")
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun fullscreenHold() {
        start(Setup(full = true))
        hold(Offset(600f, 420f))
        slide(Offset(0f, -60f))
        shoot("f_hold")
        lift()
        assertEquals(1f, connection.speed.value, 0f)
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun aPanelIsDraggedAway() {
        start(Setup(full = true, still = false))
        rule.onNodeWithContentDescription("Settings").performClick()
        settle(20)
        val title = rule.onNodeWithText("Quality").fetchSemanticsNode().boundsInRoot
        rule.onRoot().performTouchInput { down(title.center); repeat(12) { moveBy(Offset(45f, 0f), delayMillis = 20) }; up() }
        settle(20)
        assertEquals(0, count("Quality"))
        assertTrue("fullscreen stays", state.sheet.fullscreen)
    }

    @Category(ScreenshotOnly::class) @Test @Config(qualifiers = LANDSCAPE)
    fun theChaptersBesideThePicture() {
        start(Setup(full = true))
        rule.onNodeWithText("Foundations").performClick()
        settle(20)
        shoot("f_chapters")
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun fullscreenScrubCatchesAChapter() {
        start(Setup(full = true))
        val bar = rule.onNodeWithContentDescription("Seek").fetchSemanticsNode().boundsInRoot
        val third = Fixtures.watch.page!!.chapters[3].startMs.toFloat() / (Fixtures.watch.video!!.durationSec!! * 1000L)
        val y = bar.bottom - 40f
        rule.onRoot().performTouchInput { down(Offset(bar.left + bar.width * third - 70f, y)); repeat(8) { moveBy(Offset(10f, 0f), delayMillis = 40) } }
        settle(4)
        shoot("f_scrub")
        rule.onNodeWithText(app.oriel.util.Format.durationMs(Fixtures.watch.page!!.chapters[3].startMs)).assertExists()
        lift()
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun rightToLeftTheTimelineStillRunsRight() {
        start(Setup(full = true, rtl = true))
        rule.onRoot().performTouchInput { val p = Offset(200f, 420f); down(p); up(); advanceEventTime(80); down(p); up() }
        settle(2)
        shoot("f_rtl")
        val seconds = rule.onNodeWithText("${settings.doubleTapSeekSec} seconds").fetchSemanticsNode().boundsInRoot
        assertTrue("back is on the left, under the finger: $seconds", seconds.right < 700f)
        val time = rule.onNodeWithContentDescription("Seek").fetchSemanticsNode().boundsInRoot
        assertTrue(time.width > 1500f)
    }
}
