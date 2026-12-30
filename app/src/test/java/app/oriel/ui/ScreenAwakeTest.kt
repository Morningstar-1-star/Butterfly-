package app.oriel.ui

import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Video
import app.oriel.data.MiniPlayer
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.playback.PreviewState
import app.oriel.ui.theme.OrielTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** When the app holds the screen on: a picture playing where it can be watched, and nothing else. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ScreenAwakeTest {
    @get:Rule
    val rule = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<TestApp>().graph
    private lateinit var app: AppState
    private var inPip by mutableStateOf(false)

    private fun settle(rounds: Int = 16) = repeat(rounds) {
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(120)
    }

    private fun start(mini: MiniPlayer = MiniPlayer.BAR) {
        graph.settings.update { it.copy(miniPlayer = mini) }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            OrielTheme(ThemeMode.DARK, reduceAnimation = true) {
                val nav = rememberNavController()
                val scope = rememberCoroutineScope()
                val activity = LocalActivity.current!!
                app = remember { AppState(graph, nav, PlayerConnection(activity, graph), scope, activity) }
                LaunchedEffect(Unit) { app.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard) }
                OrielRoot(app, inPip)
            }
        }
        settle()
    }

    private fun play(playing: Boolean = true, audioOnly: Boolean = false) {
        rule.runOnUiThread { app.connection.preview(listOf(Fixtures.watch.video!!), 0, playing, 300_000, state = PreviewState(audioOnly = audioOnly)) }
        settle()
    }

    private fun open(progress: Float) {
        rule.runOnUiThread { kotlinx.coroutines.runBlocking { app.sheet.progress.snapTo(progress) } }
        settle()
    }

    private val View.awake: Boolean get() = keepScreenOn || (this is ViewGroup && (0 until childCount).any { getChildAt(it).awake })
    private val awake get() = app.activity.window.decorView.awake

    @Test fun onlyAPlayingPictureOnTheWatchPage() {
        start()
        open(1f)
        assertFalse(awake)
        play()
        assertTrue(awake)
        play(playing = false)
        assertFalse("paused", awake)
        play(audioOnly = true)
        assertFalse("sound only", awake)
        play()
        assertTrue(awake)
    }

    @Test fun notForTheMiniBar() {
        start()
        play()
        assertFalse(awake)
        open(1f)
        assertTrue(awake)
        open(0f)
        assertFalse(awake)
    }

    @Test fun forTheFloatingWindow() {
        start(MiniPlayer.WINDOW)
        play()
        assertTrue(awake)
    }

    @Test fun forPictureInPicture() {
        start()
        inPip = true
        play()
        assertTrue(awake)
        play(playing = false)
        assertFalse(awake)
    }

    @Test fun forAShortUntilItsPaused() {
        start()
        rule.runOnUiThread { app.openShort(Video("fakeShort01", "Short", isShort = true)) }
        settle(24)
        assertTrue(awake)
        rule.onRoot().performTouchInput { down(Offset(width / 2f, height * 0.4f)); up() }
        settle()
        assertFalse("paused", awake)
    }
}
