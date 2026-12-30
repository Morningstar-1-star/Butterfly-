package app.oriel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.ui.navigation.Tab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A tab's page is made once, and while another is shown it's neither there to find nor running. */
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class, sdk = [35])
class TabDeckTest {
    @get:Rule
    val rule = createComposeRule()

    @Test fun aPageIsKeptAndRestsWhileAway() {
        val deck = TabDeck()
        val made = HashMap<Tab, Int>()
        var tab by mutableStateOf(Tab.HOME)
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                TabPages(deck, dim = 0.6f, drift = 0.3f) { t -> remember { made.merge(t, 1, Int::plus) }; Text("page ${t.name}") }
                TabStand(deck, tab)
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("page HOME").assertExists()
        assertEquals(Lifecycle.State.RESUMED, deck[Tab.HOME].lifecycle.currentState)

        rule.runOnUiThread { tab = Tab.YOU }
        rule.waitForIdle()
        rule.onNodeWithText("page YOU").assertExists()
        rule.onNodeWithText("page HOME").assertDoesNotExist()
        assertEquals(Lifecycle.State.CREATED, deck[Tab.HOME].lifecycle.currentState)

        rule.runOnUiThread { tab = Tab.HOME }
        rule.waitForIdle()
        rule.onNodeWithText("page HOME").assertExists()
        assertEquals(mapOf(Tab.HOME to 1, Tab.YOU to 1), made.toMap())
    }
}
