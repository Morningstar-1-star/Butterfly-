package app.oriel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.core.model.Channel
import app.oriel.data.Bell
import app.oriel.data.NotificationRules
import app.oriel.data.ThemeMode
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.screens.ChannelBellSheet
import app.oriel.ui.screens.NotificationSettings
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = app.oriel.TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class NotificationSettingsScreenshotTest {
    @get:Rule
    val rule = createComposeRule()

    private val roof = Channel("UC1", "Roof Garden")
    private var rules by mutableStateOf(NotificationRules().with(roof, Bell.LIVE).with(Channel("UC2", "Kite Club"), Bell.OFF))
    private fun change(to: (NotificationRules) -> NotificationRules) { rules = to(rules) }

    private fun shoot(name: String, theme: ThemeMode, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            OrielTheme(theme, reduceAnimation = true) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { WithSheets { content() } }
            }
        }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        captureScreenRoboImage("build/screenshots/c_$name.png")
    }

    private fun settings(name: String, theme: ThemeMode) = shoot(name, theme) {
        OrielSheet({}) { SheetTitle("Notifications"); NotificationSettings(rules, english = true, ::change) }
    }

    @Category(ScreenshotOnly::class) @Test fun settingsLight() = settings("notifications_light", ThemeMode.LIGHT)

    @Test fun choosingABellChangesThatChannelAlone() {
        shoot("channel_bell_dark", ThemeMode.DARK) { ChannelBellSheet(roof, rules, ::change) {} }
        rule.mainClock.autoAdvance = true
        rule.onNode(hasText("Uploads only")).performClick()
        rule.waitForIdle()
        assertEquals(listOf(Bell.UPLOADS, Bell.OFF), rules.channels.map { it.bell })
    }

    @Test fun resetForgetsEveryChannel() {
        settings("notifications_dark", ThemeMode.DARK)
        rule.mainClock.autoAdvance = true
        rule.onNode(hasText("Reset all")).performClick()
        rule.waitForIdle()
        assertEquals(NotificationRules(), rules)
    }
}
