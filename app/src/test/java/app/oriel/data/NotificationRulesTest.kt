package app.oriel.data

import app.oriel.core.YouTube
import app.oriel.core.model.Channel
import app.oriel.core.model.InboxNotification
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which notifications are shown, and what the bell counts. Every channel and notification is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(application = app.oriel.TestApp::class, sdk = [35])
class NotificationRulesTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Default)
    @After fun end() = scope.cancel()

    private val roof = Channel("UC1", "Roof Garden", "https://yt3.ggpht.com/ytc/roof=s88-c-k")
    private fun note(message: String, avatar: String? = null, url: String? = null) = InboxNotification(message, message, avatar = avatar, url = url)

    private val upload = note("Roof Garden uploaded: Tomatoes is live: a joke")
    private val live = note("Roof Garden is live: Watering")
    private val reply = note("Someone replied: he uploaded: it", url = "/watch?v=AAAAAAAAAAA&lc=x")

    @Test fun kindsAreToldByTheFirstPhraseAndTheLink() {
        assertEquals(NotificationKind.UPLOAD, upload.kind())
        assertEquals(NotificationKind.LIVE, live.kind())
        assertEquals(NotificationKind.REPLY, reply.kind())
        assertEquals(NotificationKind.REPLY, note("Respuesta", url = "/watch?v=AAAAAAAAAAA&lc=x").kind())
        assertEquals(NotificationKind.OTHER, note("Roof Garden subió: Tomates").kind())
    }

    @Test fun eachKindHasItsSwitch() {
        assertFalse(NotificationRules(uploads = false).allows(upload))
        assertTrue(NotificationRules(uploads = false).allows(live))
        assertFalse(NotificationRules(live = false).allows(live))
        assertFalse(NotificationRules(replies = false).allows(reply))
        listOf(upload, live, reply).forEach { assertFalse(NotificationRules(on = false).allows(it)) }
    }

    @Test fun aChannelsOwnBellOutranksTheSwitches() {
        val muted = NotificationRules().with(roof, Bell.OFF)
        assertFalse(muted.allows(upload))
        assertTrue(muted.allows(note("Roof Garden Two uploaded: Beans")))
        assertTrue("replies aren't the channel's to mute", muted.allows(reply))
        assertTrue(NotificationRules(live = false).with(roof, Bell.LIVE).allows(live))
        assertFalse(NotificationRules().with(roof, Bell.LIVE).allows(upload))
        assertEquals(NotificationRules(), muted.with(roof, null))
    }

    @Test fun aChannelIsKnownByItsPictureInAnyLanguage() {
        val other = note("Roof Garden subió: Tomates", avatar = "https://yt3.googleusercontent.com/ytc/roof=s48")
        assertFalse(NotificationRules().with(roof, Bell.OFF).allows(other))
        assertTrue("what it is isn't known, so it isn't held back", NotificationRules().with(roof, Bell.LIVE).allows(other))
    }

    private fun youTube(unseen: () -> Int): YouTube {
        fun item(id: String, message: String) = """{"notificationRenderer":{"notificationId":"$id","shortMessage":{"simpleText":"$message"}}}"""
        val inbox = """{"items":[${item("n1", "Roof Garden uploaded: One")},${item("n2", "Kite Club uploaded: Two")},${item("n3", "Kite Club uploaded: Old")}]}"""
        return YouTube(OkHttpClient.Builder().addInterceptor { chain ->
            val body = if ("get_unseen_count" in chain.request().url.encodedPath) """{"unseenCount":${unseen()}}""" else inbox
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
    }

    @Test fun theBadgeLeavesOutWhatsMutedAndKeepsTheRestUntilOpened() = runBlocking {
        var unseen = 2
        val yt = youTube { unseen }
        val store = Notifications(MutableStateFlow(Profile("a", ProfileKind.ACCOUNT)), { File(folder.root, it) }, { yt }, scope)
        assertEquals(2, store.unseen())
        store.update { it.with(roof, Bell.OFF) }
        assertEquals(1, store.unseen())
        unseen = 0
        assertEquals("reading the inbox emptied YouTube's count, not ours", 1, store.unseen())
        store.opened()
        assertEquals(0, store.unseen())
    }

    @Test fun eachAccountKeepsItsOwn() = runBlocking {
        val profile = MutableStateFlow(Profile("a", ProfileKind.ACCOUNT))
        val dir = { id: String -> File(folder.root, id) }
        val store = Notifications(profile, dir, { error("no network") }, scope)
        store.update { it.with(roof, Bell.OFF) }
        withTimeout(5_000) { while (!File(dir("a"), "notifications.json").exists()) delay(10) }
        profile.value = Profile("b", ProfileKind.ACCOUNT)
        withTimeout(5_000) { while (store.rules.value.channels.isNotEmpty()) delay(10) }
        store.update { it.copy(live = false) }
        profile.value = Profile("a", ProfileKind.ACCOUNT)
        withTimeout(5_000) { while (store.rules.value.channels.isEmpty()) delay(10) }
        assertTrue(store.rules.value.live)
        assertEquals(Bell.OFF, store.rules.value.bellOf("UC1"))
    }
}
