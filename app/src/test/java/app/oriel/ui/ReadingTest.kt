package app.oriel.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.CaptionTrack
import app.oriel.core.Cue
import app.oriel.core.model.ChatMessage
import app.oriel.core.model.ChatPage
import app.oriel.core.model.CommentsPage
import app.oriel.data.CaptionLook
import app.oriel.data.ThemeMode
import app.oriel.playback.PlayerConnection
import app.oriel.ui.navigation.SettingsRoute
import app.oriel.ui.player.CaptionsState
import app.oriel.ui.player.CommentsState
import app.oriel.ui.player.LiveChatState
import app.oriel.ui.player.TranscriptLine
import app.oriel.ui.player.WatchState
import app.oriel.ui.player.transcriptLines
import app.oriel.ui.player.with
import app.oriel.ui.theme.OrielTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The transcript, live chat, a comment of one's own, and the caption styles. Every word is invented. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ReadingTest {
    @get:Rule
    val rule = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<TestApp>().graph
    private lateinit var state: AppState

    private fun settle(rounds: Int = 16) = repeat(rounds) {
        waitForArtwork(20)
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(100)
    }

    private fun start(theme: ThemeMode, watch: WatchState = Fixtures.watch, comments: CommentsState = Fixtures.comments, open: Boolean = true, setup: (AppState) -> Unit = {}) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            OrielTheme(theme, reduceAnimation = true) {
                val nav = rememberNavController()
                val scope = rememberCoroutineScope()
                val activity = LocalActivity.current!!
                val connection = remember { PlayerConnection(activity, graph) }
                val app = remember { AppState(graph, nav, connection, scope, activity) }
                state = app
                LaunchedEffect(Unit) {
                    app.watch.preview(watch, comments, Fixtures.storyboard, captions)
                    connection.preview(listOf(watch.video!!), 0, playing = true, positionMs = 300_000)
                    setup(app)
                    app.sheet.progress.snapTo(if (open) 1f else 0f)
                }
                OrielRoot(app, inPip = false)
            }
        }
        settle(24)
    }

    private fun shoot(name: String) = captureScreenRoboImage("build/screenshots/$name.png")

    private val said = listOf(
        "So the first thing we did was walk the whole shore,", "looking for ground that stays dry in spring.", "It took most of a morning.",
        "Then the posts went in, one at a time,", "and every one of them had to be level.", "You can hear the rain starting here.",
        "We nearly stopped, but the tarp held", "and the stove was already on its way.", "That evening we lit it for the first time.",
    )
    private val track = CaptionTrack("en", "English", false, "https://example.com")
    private val captions = CaptionsState(
        listOf(track), track, known = true,
        cues = List(90) { Cue(it * 14_000L, it * 14_000L + 4_000, said[it % said.size]) },
    )

    private fun transcript(theme: ThemeMode, name: String) {
        start(theme)
        rule.onNode(opensDescription).performClick()
        settle()
        shoot("${name}_about")
        rule.onNodeWithText("Transcript").performClick()
        settle()
        shoot(name)
        rule.onNode(hasSetTextAction()).performTextInput("stove")
        settle()
        rule.onAllNodes(hasText(said.first { "stove" in it })).onFirst().assertIsDisplayed()
        rule.onNodeWithText(said[0]).assertDoesNotExist()
        shoot("${name}_search")
    }

    @Test fun transcriptDark() = transcript(ThemeMode.DARK, "96_transcript_dark")
    @Category(ScreenshotOnly::class) @Test fun transcriptLight() = transcript(ThemeMode.LIGHT, "97_transcript_light")

    private val chat = listOf(
        ChatMessage("m1", "@morningkayak", null, "UC1", "is that the same lake as last year?"),
        ChatMessage("m2", "@harborworkshop", null, "UC0", "It is! Same bay, other side.", isOwner = true),
        ChatMessage("m3", "@quietbuilder", null, "UC2", "the fog looks unreal", isMember = true),
        ChatMessage("m4", "@lumberlane", null, "UC3", "For the new stove, keep going", paid = "€10.00"),
        ChatMessage("m5", "@nordicmaps", null, "UC4", "Please keep the chat friendly, everyone.", isModerator = true),
        ChatMessage("m6", "@tinroof", null, "UC5", "hello from a very rainy balcony"),
    )

    private fun liveChat(theme: ThemeMode, name: String) {
        val live = Fixtures.watch.let { w -> w.copy(video = w.video!!.copy(isLive = true), page = w.page!!.copy(chatToken = "chat", video = w.video!!.copy(isLive = true))) }
        start(theme, live) { app -> app.watch.chat.preview("chat", LiveChatState(chat.asReversed(), loading = false)) }
        shoot("${name}_page")
        rule.onAllNodes(hasContentDescription("Live chat")).onFirst().performClick()
        settle()
        rule.onNodeWithText(chat.last().text).assertIsDisplayed()
        shoot(name)
    }

    @Test fun liveChatDark() = liveChat(ThemeMode.DARK, "98_live_chat_dark")
    @Category(ScreenshotOnly::class) @Test fun liveChatLight() = liveChat(ThemeMode.LIGHT, "99_live_chat_light")

    private fun ownComment(theme: ThemeMode, name: String) {
        val mine = Fixtures.comments.comments[2].copy(id = "own", author = "@tester", text = "I built one like this with my sister.", editToken = "e", deleteToken = "d")
        graph.yt.cookie = "SAPISID=fake1"
        start(theme, comments = Fixtures.comments.copy(page = CommentsPage(countText = "3.1K", writeToken = "w"), comments = listOf(mine) + Fixtures.comments.comments))
        rule.onAllNodes(hasContentDescription("Comments")).onFirst().performClick()
        settle()
        rule.onNodeWithContentDescription("Edit or delete your comment").performClick()
        settle()
        shoot("${name}_ask")
        rule.onNodeWithText("Edit").performClick()
        settle()
        shoot("${name}_edit")
        assertEquals("I built one like this with my sister.", state.watch.talk.draft.text)
    }

    @Test fun ownCommentDark() = ownComment(ThemeMode.DARK, "100_own_comment_dark")
    @Category(ScreenshotOnly::class) @Test fun ownCommentLight() = ownComment(ThemeMode.LIGHT, "101_own_comment_light")

    private fun captionStyle(theme: ThemeMode, name: String) {
        start(theme, open = false)
        rule.runOnUiThread { state.navigate(SettingsRoute) }
        settle()
        rule.onNode(hasText("Playback") or hasContentDescription("Playback")).performClick()
        settle()
        shoot("${name}_closed")
        rule.onNodeWithText("Caption style").performClick()
        settle()
        rule.onNodeWithText("Outline").performClick()
        settle()
        shoot(name)
        assertEquals(CaptionLook.OUTLINE, graph.settings.current.captionLook)
    }

    @Test fun captionStyleDark() = captionStyle(ThemeMode.DARK, "102_caption_style_dark")
    @Category(ScreenshotOnly::class) @Test fun captionStyleLight() = captionStyle(ThemeMode.LIGHT, "103_caption_style_light")

    @Test fun captionsReadAsText() {
        val lines = transcriptLines(
            listOf(
                Cue(0, 2_000, "We walked\nthe shore"), Cue(1_500, 4_000, "We walked the shore"), Cue(4_000, 6_000, "all morning."), Cue(6_000, 7_000, " "),
                Cue(12_000, 13_000, "No."), Cue(13_000, 14_000, "No."), Cue(14_000, 16_000, ">> It really did."),
            ),
        )
        assertEquals(listOf(TranscriptLine(0, "We walked the shore all morning."), TranscriptLine(12_000, "No. No."), TranscriptLine(14_000, ">> It really did.")), lines)
    }

    @Test fun aLongSpeechBreaksAtItsSentences() {
        val lines = transcriptLines(List(12) { Cue(it * 2_000L, it * 2_000L + 2_000, if (it % 2 == 1) "until the tarp was up again." else "and we carried on in the rain") })
        assertTrue(lines.size > 1)
        assertTrue(lines.all { it.text.endsWith("again.") })
        assertEquals(List(6) { "and we carried on in the rain until the tarp was up again." }.joinToString(" "), lines.joinToString(" ") { it.text })
    }

    @Test fun theChatKeepsTheNewestAndDropsWhatsTakenDown() {
        val shown = chat.take(3).asReversed()
        val after = shown.with(ChatPage(listOf(chat[2], chat[3], chat[4]), removedIds = setOf("m1"), removedAuthors = setOf("UC2")))
        assertEquals(listOf("m5", "m4", "m2"), after.map { it.id })
    }
}
