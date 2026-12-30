package app.oriel.ui

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.data.MiniPlayer
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.SettingsRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.theme.OrielTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * What each gesture costs the main thread, by frame, and which composables run in it: a guide to
 * where time goes, not a phone's frame times (nothing here runs a GPU). `-Pframes=true` runs it;
 * the reports land in app/build/frames.
 */
@OptIn(InternalComposeTracingApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class FrameCostTest {
    @get:Rule
    val rule = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<TestApp>().graph
    private var appState: AppState? = null
    private val state get() = appState!!
    private val ran = HashMap<String, Int>()
    private var counting = false
    private var back: () -> Unit = {}

    @After fun untrace() = Composer.setTracer(null as CompositionTracer?)

    private fun settle(rounds: Int = 16) = repeat(rounds) {
        Thread.sleep(15)
        ShadowLooper.idleMainLooper(120, TimeUnit.MILLISECONDS)
        rule.mainClock.advanceTimeBy(120)
    }

    private fun start(playing: Boolean, open: Boolean = false) {
        graph.settings.update { it.copy(miniPlayer = MiniPlayer.BAR) }
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress() = counting
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { ran.merge(info, 1, Int::plus) }
            override fun traceEventEnd() = Unit
        })
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent {
            OrielTheme(ThemeMode.DARK, reduceAnimation = false, liquidGlass = true, liquidMotion = true) {
                val nav = rememberNavController()
                val scope = rememberCoroutineScope()
                val activity = androidx.activity.compose.LocalActivity.current!!
                val connection = remember { PlayerConnection(activity, graph) }
                val app = remember { AppState(graph, nav, connection, scope, activity) }
                back = { (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
                appState = app
                LaunchedEffect(Unit) {
                    if (!playing) return@LaunchedEffect
                    app.watch.preview(Fixtures.watch, Fixtures.comments, Fixtures.storyboard)
                    connection.preview(listOf(Fixtures.watch.video!!) + Fixtures.videos.drop(1).take(3), 0, playing = true, positionMs = 300_000)
                    if (open) app.sheet.progress.snapTo(1f)
                }
                OrielRoot(app, inPip = false)
            }
        }
        settle(28)
    }

    /** Runs [n] frames, [act] before each, and writes what they cost. */
    private fun measure(name: String, n: Int, act: (Int) -> Unit = {}) {
        val times = DoubleArray(n)
        ran.clear()
        counting = true
        for (i in 0 until n) {
            act(i)
            val t = System.nanoTime()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            rule.mainClock.advanceTimeBy(16)
            times[i] = (System.nanoTime() - t) / 1e6
        }
        counting = false
        times.sort()
        val report = buildString {
            appendLine("%-22s median %.1f  p90 %.1f  max %.1f ms  composables/frame %.1f".format(name, times[n / 2], times[n * 9 / 10], times[n - 1], ran.values.sum() / n.toFloat()))
            ran.entries.sortedByDescending { it.value }.take(45).forEach { appendLine("  ${it.value}\t${it.key}") }
        }
        File("build/frames").apply { mkdirs() }.resolve("$name.txt").writeText(report)
        println(report.lineSequence().first())
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) = rule.onRoot().performTouchInput(block)

    private fun scroll(name: String, from: Float = 0.7f) {
        touch { down(Offset(width * 0.5f, height * from)) }
        measure("$name-drag", 24) { touch { moveBy(Offset(0f, -height * 0.02f), delayMillis = 16) } }
        touch { up() }
        measure("$name-fling", 40)
        // Back over cards composed before, once everything on the way has been compiled and cached.
        settle(8)
        touch { down(Offset(width * 0.5f, height * 0.3f)) }
        measure("$name-back", 24) { touch { moveBy(Offset(0f, height * 0.02f), delayMillis = 16) } }
        touch { up() }
    }

    @Test fun home() { start(playing = true); measure("home-idle", 60); scroll("home") }

    @Test fun watch() { start(playing = true, open = true); measure("watch-idle", 60); scroll("watch") }

    // Each once to compile and load it, then measured: the first pass is the JVM starting up.
    @Test fun player() {
        start(playing = true)
        repeat(3) { pass ->
            rule.runOnUiThread { state.sheet.expand() }
            measure("player-open", 40)
            settle()
            touch { down(Offset(width * 0.5f, height * 0.12f)) }
            measure("player-drag", 24) { touch { moveBy(Offset(0f, height * 0.02f), delayMillis = 16) } }
            touch { up() }
            measure("player-land", 40)
            if (pass < 2) settle()
        }
    }

    @Test fun pages() {
        start(playing = false)
        repeat(3) {
            listOf(Tab.SUBSCRIPTIONS, Tab.YOU, Tab.HOME).forEach { tab ->
                rule.runOnUiThread { state.selectTab(tab) }
                measure("tab-${tab.name.lowercase()}", 24)
                settle(6)
            }
            rule.runOnUiThread { state.navigate(SettingsRoute) }
            measure("push-settings", 30)
            settle(6)
            rule.onAllNodes(hasText("Quality")).onFirst().performClick()
            measure("sheet-open", 30)
            settle(6)
            repeat(2) { rule.runOnUiThread { back() }; settle(6) }
        }
    }
}
