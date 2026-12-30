package app.oriel.playback

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaSessionService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.core.model.Video
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The UI's handle on playback over the real service, on an [InventedLiveStream]. */
@RunWith(AndroidJUnit4::class)
@Config(application = InventedLiveApp::class, sdk = [35])
class LiveControlsTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<InventedLiveApp>()
    private val service = Robolectric.buildService(PlaybackService::class.java)
    private lateinit var connection: PlayerConnection
    private val player get() = service.get().exoPlayer

    private val video = Video(id = "fakeVideo01", title = "One")
    private val live = Video(id = "fakeVideo03", title = "Now", isLive = true)

    @Before fun open() {
        app.graph.settings.update { it.copy(autoplay = false, prefetchNext = false) }
        val binder = service.create().get().onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), binder)
        connection = PlayerConnection(app, app.graph)
        connection.connect()
        await("the controller") { connection.player != null }
    }

    @After fun close() {
        connection.dispose()
        service.destroy()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < until) { "Timed out waiting for $what: ${player.playerError?.cause}" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun settle() = repeat(20) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idle() }

    private val window get() = player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window())

    private fun awaitLive() = await("the live window") { connection.isLive.value && connection.position() > 0 }

    private fun assertAtTheEdge() {
        awaitLive()
        assertEquals(window.defaultPositionMs, player.currentPosition)
        assertEquals(0L, connection.behindLive())
    }

    @Test fun pickedFromTheQueueItOpensAtTheEdge() {
        connection.play(listOf(live, video))
        awaitLive()
        connection.skipToIndex(1)
        await("the video after it") { player.currentMediaItemIndex == 1 }
        connection.skipToIndex(0)
        await("the stream again") { player.currentMediaItemIndex == 0 }
        assertAtTheEdge()
    }

    @Test fun refusedWhilePausedItAsksAgainButStaysPaused() {
        connection.play(listOf(live))
        awaitLive()
        connection.pause()
        await("the pause") { !player.playWhenReady }
        val asked = app.stream.resolves
        app.stream.refusing = true
        await("a fresh stream") { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); app.stream.resolves > asked }
        settle()
        assertFalse(player.playWhenReady)
    }

    @Test fun previousGoesBackOneRatherThanToTheWindowsStart() {
        connection.play(listOf(video, live), startIndex = 1)
        awaitLive()
        connection.previous()
        await("the video before it") { player.currentMediaItemIndex == 0 }
    }

    @Test fun withNothingBeforeItPreviousGoesLive() {
        connection.play(listOf(live, video))
        awaitLive()
        connection.seekTo(60_000)
        await("the rewind") { player.currentPosition == 60_000L }
        connection.previous()
        await("the edge") { player.currentPosition == window.defaultPositionMs }
    }

    @Test fun theScreenIsWantedWhileAPictureLoadsOrPlaysAndNoLonger() {
        assertFalse(connection.watching.value)
        connection.play(listOf(live))
        awaitLive()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertTrue("through buffering", connection.watching.value)
        connection.pause()
        await("the pause") { !connection.watching.value }
        connection.play()
        await("playing again") { connection.watching.value }
        connection.stop()
        await("the end") { !connection.watching.value }
    }

    @Test fun soundAloneDoesNotWantTheScreen() {
        connection.setAudioOnly(true)
        connection.play(listOf(video))
        await("playback") { connection.playWhenReady.value && connection.current.value != null }
        settle()
        assertFalse(connection.watching.value)
    }

    @Test fun aFailureLetsTheScreenGo() {
        app.stream.offline = true
        connection.play(listOf(live))
        await("the attempt") { connection.watching.value }
        await("the failure") { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)); player.playerError != null }
        await("the screen") { !connection.watching.value }
    }
}
