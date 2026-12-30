package app.oriel.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.data.ThemeMode
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.OrielTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class LiquidSettingTest {
    @get:Rule
    val rule = createComposeRule()

    @Test fun reduceMotionOverridesLiquidMotionWhileEnabled() {
        val reduced = mutableStateOf(false)
        var liquid = false
        rule.setContent {
            OrielTheme(ThemeMode.DARK, reduceAnimation = reduced.value, liquidMotion = true) {
                liquid = LocalLiquidMotion.current
            }
        }
        rule.runOnIdle {
            assertTrue(liquid)
            reduced.value = true
        }
        rule.runOnIdle { assertFalse(liquid) }
    }
}
