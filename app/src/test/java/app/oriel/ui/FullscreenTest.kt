package app.oriel.ui

import android.media.AudioManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.Cue
import app.oriel.data.CaptionColor
import app.oriel.data.CaptionLook
import app.oriel.data.CaptionSize
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.playback.QueueEntry
import app.oriel.ui.player.CaptionsState
import app.oriel.ui.player.dragSeek
import app.oriel.ui.player.nextVideos
import app.oriel.ui.player.screenDrag
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** What a finger does on the fullscreen picture: what's next from below, seeking sideways, and the sides' levels. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w915dp-h412dp-xhdpi")
class FullscreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val graph get() = context.graph
    private lateinit var state: AppState
    private val shelf get() = state.sheet.shelf

    private fun settle(rounds: Int = 14) = repeat(rounds) {
        waitForArtwork(15)
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(120)
    }

    private fun start(captions: CaptionsState = CaptionsState()) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            OrielTheme(ThemeMode.DARK, reduceAnimation = false) {
                val nav = rememberNavController()
                val scope = rememberCoroutineScope()
                val activity = LocalActivity.current!!
                val connection = remember { PlayerConnection(activity, graph) }
                val app = remember { AppState(graph, nav, connection, scope, activity) }
                state = app
                LaunchedEffect(Unit) {
                    app.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard, captions)
                    connection.preview(listOf(Fixtures.watch.video!!) + Fixtures.videos.drop(1).take(3), 0, playing = true, positionMs = 300_000)
                    app.sheet.progress.snapTo(1f)
                    app.sheet.fullscreen = true
                }
                OrielRoot(app, inPip = false)
            }
        }
        settle(24)
    }

    private fun drag(from: Offset, by: Offset, steps: Int = 12, lift: Boolean = true) {
        rule.onRoot().performTouchInput {
            down(Offset(width * from.x, height * from.y))
            repeat(steps) { moveBy(by / steps.toFloat(), delayMillis = 24) }
            if (lift) up()
        }
        settle(if (lift) 14 else 2)
    }

    private fun shoot(name: String) = rule.onRoot().captureRoboImage("build/screenshots/$name.png")

    @Test fun swipesOpenAndCloseWhatsNextBeforeLeavingFullscreen() {
        start()
        drag(Offset(0.5f, 0.8f), Offset(0f, -300f))
        assertEquals(1f, shelf.at.value, 0.01f)
        rule.onNodeWithText("Next").assertIsDisplayed()
        shoot("90_fullscreen_next")
        assertTrue(state.sheet.fullscreen)
        drag(Offset(0.5f, 0.15f), Offset(0f, 330f))
        assertEquals(0f, shelf.at.value, 0.01f)
        assertTrue("the picture stays", state.sheet.fullscreen)
        drag(Offset(0.5f, 0.15f), Offset(0f, 330f))
        assertFalse("the next pull leaves", state.sheet.fullscreen)
    }

    @Test fun itFollowsTheFinger() {
        start()
        drag(Offset(0.5f, 0.8f), Offset(0f, -200f), lift = false)
        assertTrue("part way: ${shelf.at.value}", shelf.at.value in 0.2f..0.8f)
        shoot("91_fullscreen_next_part_way")
        rule.onRoot().performTouchInput { repeat(12) { moveBy(Offset(0f, 16f), delayMillis = 24) }; up() }
        settle()
        assertEquals("taken back down", 0f, shelf.at.value, 0.01f)
        assertTrue(state.sheet.fullscreen)
    }

    @Test fun backClosesTheShelfOpenedByTheButton() {
        start()
        rule.onNodeWithContentDescription("What's next").performClick()
        settle()
        rule.onNodeWithText("Next").assertIsDisplayed()
        rule.runOnUiThread { (state.activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
        settle()
        assertFalse(shelf.shown)
        assertTrue(state.sheet.fullscreen)
    }

    @Test fun aSidewaysDragSeeks() {
        start()
        fun named() = rule.onAllNodes(hasText("Foundations"), useUnmergedTree = true).fetchSemanticsNodes().size
        val before = named()
        drag(Offset(0.4f, 0.5f), Offset(500f, 10f), lift = false)
        settle()
        shoot("92_fullscreen_seek")
        assertTrue("the preview names its chapter", named() > before)
        assertEquals("it's no swipe up", 0f, shelf.at.value, 0.01f)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertTrue(state.sheet.fullscreen)
    }

    @Test fun aDragAcrossTheScreenGoesThroughASpanOfTheVideo() {
        val hour = 3_600_000L
        val forward = dragSeek(hour / 2, 0.5f, hour)
        assertTrue(forward > 0.5f && forward < 1f)
        assertEquals(1f - forward, dragSeek(hour / 2, -0.5f, hour), 0.0001f)
        assertEquals("not past its end", 1f, dragSeek(hour - 1_000, 1f, hour), 0f)
        assertEquals("nor before its start", 0f, dragSeek(1_000, -1f, hour), 0f)
        assertEquals("a short one is crossed whole", 0.5f, dragSeek(0, 0.5f, 60_000), 0.0001f)
        assertEquals("nothing to seek in", 0f, dragSeek(5_000, 0.5f, 0), 0f)
    }

    @Test fun theSidesSetTheLevelsOnceAskedFor() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 4, 0)
        start()
        drag(Offset(0.92f, 0.7f), Offset(0f, -250f))
        assertEquals("off, it's the shelf's", 4, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals(1f, shelf.at.value, 0.01f)
        rule.runOnUiThread { shelf.move(false, true); graph.settings.update { it.copy(sideSwipes = true) } }
        settle()
        drag(Offset(0.92f, 0.7f), Offset(0f, -250f), lift = false)
        shoot("93_fullscreen_volume")
        rule.onRoot().performTouchInput { up() }
        settle()
        assertTrue("louder", audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 4)
        assertEquals(0f, shelf.at.value, 0.01f)
        drag(Offset(0.08f, 0.7f), Offset(0f, -200f), lift = false)
        shoot("94_fullscreen_brightness")
        assertTrue(state.activity.window.attributes.screenBrightness > 0.5f)
        rule.onRoot().performTouchInput { up() }
        rule.runOnUiThread { state.sheet.fullscreen = false }
        settle()
        assertEquals("the phone's own again", -1f, state.activity.window.attributes.screenBrightness, 0f)
    }

    @Category(ScreenshotOnly::class) @Test fun captionsWearTheirStyle() {
        graph.settings.update { it.copy(captionSize = CaptionSize.LARGE, captionLook = CaptionLook.OUTLINE, captionColor = CaptionColor.YELLOW) }
        val track = app.oriel.core.CaptionTrack("en", "English", false, "https://example.com")
        start(CaptionsState(listOf(track), track, cues = listOf(Cue(290_000, 330_000, "We set the first post before the rain came.")), known = true))
        settle(40)
        shoot("95_fullscreen_captions")
    }

    @Test fun aSidewaysDragWithoutASeekableVideoIsIgnored() {
        assertNull(screenDrag(Offset(20f, 5f), 500f, 1000f, width = 1000f, height = 2000f, seeks = false, levels = true))
    }

    @Test fun theQueueComesBeforeSuggestions() {
        val v = Fixtures.videos
        val queue = listOf(QueueEntry(2, v[2]), QueueEntry(0, v[0]), QueueEntry(1, v[1]))
        val next = nextVideos(queue, 0, listOf(v[0], Fixtures.shorts[0], v[1], v[5]))
        assertEquals(listOf(v[1].id to 1, v[5].id to null), next.map { it.video.id to it.index })
    }
}
