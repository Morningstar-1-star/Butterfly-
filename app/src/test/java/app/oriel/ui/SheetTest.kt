package app.oriel.ui

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.oriel.data.ThemeMode
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.LocalSheetLayer
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.SheetLayer
import app.oriel.ui.components.SheetLayerHost
import app.oriel.ui.theme.OrielTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** [content] with somewhere for its sheets to open, as [OrielRoot] gives them. */
@Composable
internal fun WithSheets(content: @Composable () -> Unit) {
    val layer = remember { SheetLayer() }
    CompositionLocalProvider(LocalSheetLayer provides layer) {
        Box(Modifier.fillMaxSize()) {
            content()
            SheetLayerHost(layer)
        }
    }
}

/** Every way out of a sheet, and what it keeps of the page that opened it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = app.oriel.TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class SheetTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var open by mutableStateOf(true)
    private var dismissed = 0
    private var pageTaps = 0
    private var after = 0

    private val LocalWord = staticCompositionLocalOf { "none" }

    private fun start(liquid: Boolean = true) {
        rule.setContent {
            OrielTheme(ThemeMode.DARK, liquidMotion = liquid) {
                WithSheets {
                    Box(Modifier.fillMaxSize().clickable { pageTaps++ })
                    CompositionLocalProvider(LocalWord provides "from the page") {
                        if (open) OrielSheet({ dismissed++; open = false }) {
                            val close = LocalSheetClose.current
                            Text("Row", Modifier.fillMaxWidth().height(200.dp))
                            Text(LocalWord.current, Modifier.fillMaxWidth().height(100.dp))
                            Text("Done", Modifier.fillMaxWidth().height(60.dp).clickable { close { after++ } })
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun assertGone() {
        rule.waitForIdle()
        rule.onNodeWithText("Row").assertDoesNotExist()
        assertEquals(1, dismissed)
    }

    @Test fun aTapOnItsBarePartsDoesNothing() {
        start()
        rule.onNodeWithText("from the page").assertIsDisplayed()
        rule.onNodeWithText("Row").performTouchInput { click(center) }
        rule.waitForIdle()
        rule.onNodeWithText("Row").assertIsDisplayed()
        assertEquals(0, pageTaps)
    }

    @Test fun onlyALongDragDismissesTheSheet() {
        start()
        val row = rule.onNodeWithText("Row")
        val at = row.fetchSemanticsNode().positionInWindow.y
        row.performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, 10f), 40) }
            advanceEventTime(400)
            up()
        }
        rule.waitForIdle()
        assertEquals(at, row.fetchSemanticsNode().positionInWindow.y, 1f)
        assertEquals(0, dismissed)

        rule.onRoot().performTouchInput {
            down(Offset(width / 2f, at + 100f))
            repeat(20) { moveBy(Offset(0f, 20f), 16) }
        }
        rule.waitForIdle()
        val moved = row.fetchSemanticsNode().positionInWindow.y - at
        assertTrue("sheet follows the drag", moved > 0f)
        rule.onRoot().performTouchInput { up() }
        assertGone()
    }

    @Test fun sitsClearOfTheSystemBars() {
        start(liquid = false)
        val bare = rule.onNodeWithText("Done").fetchSemanticsNode().boundsInWindow
        val top = rule.onNodeWithText("Row").fetchSemanticsNode().boundsInWindow.top
        rule.runOnUiThread {
            val bars = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 90, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 60))
                .build()
            ViewCompat.dispatchApplyWindowInsets(rule.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), bars)
        }
        rule.waitForIdle()
        assertEquals(bare.bottom - 60f, rule.onNodeWithText("Done").fetchSemanticsNode().boundsInWindow.bottom, 1f)
        assertEquals(top - 60f, rule.onNodeWithText("Row").fetchSemanticsNode().boundsInWindow.top, 1f)
        // Just above the card is the page's scrim, not a strip of the sheet left for the status bar.
        rule.onRoot().performTouchInput { click(Offset(width / 2f, top - 60f - 80f)) }
        assertGone()
        assertEquals(0, pageTaps)
    }

    @Test fun backClosesIt() {
        start()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertGone()
    }

    @Test fun aRowClosesItThenActs() {
        start()
        rule.onNodeWithText("Done").performClick()
        assertGone()
        assertEquals(1, after)
    }
}
