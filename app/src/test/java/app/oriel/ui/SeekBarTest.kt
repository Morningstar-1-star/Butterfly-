package app.oriel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.ui.player.ThinSlider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What counts as a seek on the scrubber. */
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class SeekBarTest {
    @get:Rule
    val rule = createComposeRule()

    private fun seeksAfter(move: Offset): Int {
        var seeks = 0
        rule.setContent {
            Box(Modifier.size(400.dp, 300.dp), contentAlignment = Alignment.BottomCenter) {
                ThinSlider(value = { 0f }, onValueChange = {}, onValueChangeFinished = { seeks++ })
            }
        }
        rule.onNodeWithContentDescription("Seek").performTouchInput {
            down(center)
            moveBy(move / 2f)
            moveBy(move / 2f)
            up()
        }
        rule.waitForIdle()
        return seeks
    }

    @Test fun aTapSeeks() = assertEquals(1, seeksAfter(Offset.Zero))

    @Test fun aDragAlongItSeeksHoweverFarTheFingerDriftsUp() = assertEquals(1, seeksAfter(Offset(240f, -160f)))

    @Test fun aSwipeUpThatBeganOnItDoesnt() = assertEquals(0, seeksAfter(Offset(8f, -220f)))

    @Test fun aTouchTheSystemTakesIsNoSeek() {
        var seeks = 0
        rule.setContent { ThinSlider(value = { 0f }, onValueChange = {}, onValueChangeFinished = { seeks++ }) }
        rule.onNodeWithContentDescription("Seek").performTouchInput { down(center); moveBy(Offset(60f, 0f)); cancel() }
        rule.waitForIdle()
        assertEquals(0, seeks)
    }

    @Test fun pastTheEndAndBackItMovesAtOnce() {
        var at = 0.5f
        rule.setContent {
            Box(Modifier.size(400.dp, 400.dp), contentAlignment = Alignment.BottomCenter) { ThinSlider(value = { at }, onValueChange = { at = it }) }
        }
        rule.onNodeWithContentDescription("Seek").performTouchInput {
            down(Offset(60f, centerY))
            moveBy(Offset(-300f, 0f))
            moveBy(Offset(0f, -600f))
            moveBy(Offset(200f, 0f))
        }
        rule.waitForIdle()
        assertTrue("$at", at > 0f)
    }

    @Test fun withNothingToSeekInItTakesNoTouches() {
        var moves = 0
        rule.setContent { ThinSlider(value = { 0f }, onValueChange = { moves++ }, enabled = false) }
        rule.onNodeWithContentDescription("Seek").performTouchInput { down(center); moveBy(Offset(60f, 0f)); up() }
        rule.waitForIdle()
        assertEquals(0, moves)
    }
}
