package app.oriel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertIsDisplayed
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.model.Feed
import app.oriel.core.stream.AudioPreference
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.HistoryRoute
import app.oriel.ui.navigation.PlaylistsRoute
import app.oriel.ui.navigation.SettingsRoute
import app.oriel.ui.navigation.SettingsSectionRoute
import app.oriel.ui.screens.SettingsSection
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PagesScreenshotTest {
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

    private fun shoot(name: String, theme: ThemeMode = ThemeMode.DARK, screen: Boolean = false, setup: suspend (AppState) -> Unit = {}, after: () -> Unit = {}) {
        rule.mainClock.autoAdvance = false
        graph.pages.write("home-false", Feed.serializer(), Fixtures.homeFeed)
        rule.setContent { Frame(theme, setup) }
        settle()
        after()
        settle(8)
        if (screen) captureScreenRoboImage("build/screenshots/$name.png")
        else rule.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    @Composable
    private fun Frame(theme: ThemeMode, setup: suspend (AppState) -> Unit) {
        OrielTheme(theme, reduceAnimation = true, liquidGlass = true) {
            val nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val activity = androidx.activity.compose.LocalActivity.current!!
            val connection = remember { PlayerConnection(activity, graph) }
            val state = remember { AppState(graph, nav, connection, scope, activity) }
            appState = state
            LaunchedEffect(Unit) {
                nav.currentBackStackEntryFlow.first().lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
                setup(state)
            }
            OrielRoot(state, inPip = false)
        }
    }

    /** A playlist on the phone has actions too: its ⋯ offers Rename and Delete. */
    @Test fun localPlaylistActions() {
        graph.library.createPlaylist("Cabin inspiration", Fixtures.videos.take(5))
        shoot("53c_playlists_actions", screen = true, setup = { it.navigate(PlaylistsRoute) }, after = {
            rule.onAllNodes(hasContentDescription("More")).onFirst().performClick()
        })
        assertEquals("rename offered", 1, rule.onAllNodes(hasText("Rename")).fetchSemanticsNodes().size)
        rule.onNodeWithText("Delete playlist").performClick()
        settle(8)
        // Asked, not done: the playlist is still there until Delete is confirmed.
        assertEquals(1, graph.library.state.value.localPlaylists.size)
        assertEquals("confirmation", 1, rule.onAllNodes(hasText("Delete “Cabin inspiration”?")).fetchSemanticsNodes().size)
    }

    @Category(ScreenshotOnly::class) @Test fun settingsLight() = shoot("61_settings_light", ThemeMode.LIGHT, setup = { it.navigate(SettingsRoute) })

    /** Back from a page pushed over History lands where the reader was, not at the top. */
    @Test fun historyKeepsItsPlace() {
        Fixtures.videos.forEach { graph.library.addHistory(it) }
        shoot("62_history_scrolled", setup = { it.navigate(HistoryRoute) }, after = {
            rule.onNodeWithText("Play all").assertIsDisplayed()
            rule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(9)
        })
        rule.onNodeWithText("Play all").assertDoesNotExist()
        rule.runOnUiThread { appState!!.navigate(SettingsRoute) }
        settle(12)
        rule.runOnUiThread { appState!!.back() }
        settle(12)
        rule.onNodeWithText("History").assertIsDisplayed()
        rule.onNodeWithText("Play all").assertDoesNotExist()
    }

    private fun originalAudioSetting(theme: ThemeMode, name: String) {
        graph.sessionAudio = AudioPreference(language = "es")
        shoot(name, theme, screen = true, setup = { it.navigate(SettingsSectionRoute(SettingsSection.PLAYBACK.name)) }, after = {
            rule.onNodeWithText("Original sound over dubs").performScrollTo()
            rule.onNodeWithText("Original sound over dubs").assertIsDisplayed()
        })
        org.junit.Assert.assertTrue(graph.settings.current.preferOriginalAudio)
        rule.onNodeWithText("Original sound over dubs").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        settle(8)
        org.junit.Assert.assertFalse(graph.settings.current.preferOriginalAudio)
        org.junit.Assert.assertNull(graph.sessionAudio)
    }

    @Test fun originalAudioSettingDark() = originalAudioSetting(ThemeMode.DARK, "87_original_audio_setting_dark")
    @Category(ScreenshotOnly::class) @Test fun originalAudioSettingLight() = originalAudioSetting(ThemeMode.LIGHT, "88_original_audio_setting_light")
}
