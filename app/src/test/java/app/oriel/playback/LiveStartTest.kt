package app.oriel.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.core.model.Video
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where a live stream opens, through the real queue, player and resolver, on an [InventedLiveStream]. */
@RunWith(AndroidJUnit4::class)
@Config(application = InventedLiveApp::class, sdk = [35])
class LiveStartTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<InventedLiveApp>()
    private val scope = MainScope()
    private val ready = ReadyVideos(app, app.graph)
    private val player get() = ready.player
    private val queue = QueueController(player, app.graph, scope, ready)

    private val video = Video(id = "fakeVideo01", title = "One")
    private val live = Video(id = "fakeVideo03", title = "Now", isLive = true)

    init {
        app.graph.settings.update { it.copy(autoplay = false, persistQueue = true) }
    }

    @After fun close() {
        scope.cancel()
        ready.close()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < until) { "Timed out waiting for $what: ${player.playerError?.cause}" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The queue as the next launch brings it back, played. */
    private fun restore() {
        queue.enterProfile()
        await("the restored queue") { player.mediaItemCount > 0 }
        assertFalse(player.playWhenReady)
        player.play()
    }

    private val window get() = player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window())

    private fun awaitWindow() = await("the live window") { !player.currentTimeline.isEmpty && !window.isPlaceholder }

    private fun assertAtTheEdge() {
        awaitWindow()
        assertTrue(player.isCurrentMediaItemLive)
        assertEquals(window.defaultPositionMs, player.currentPosition)
        assertTrue("the edge is far from the window's start", player.currentPosition > InventedLiveStream.WINDOW_S * 900L)
    }

    @Test fun aTapOpensAtTheEdge() {
        queue.play(listOf(live))
        assertAtTheEdge()
    }

    @Test fun aLinksTimeDoesNot() {
        queue.playVideo(live, positionMs = 90_000)
        assertAtTheEdge()
        queue.playVideo(live, positionMs = 90_000)
        assertAtTheEdge()
    }

    @Test fun laterInAQueueAndShuffledToo() {
        queue.play(listOf(video, live), startIndex = 1)
        assertAtTheEdge()
        queue.play(listOf(live), shuffle = true)
        assertAtTheEdge()
        queue.play(listOf(video, live))
        player.seekToNextMediaItem()
        assertAtTheEdge()
    }

    @Test fun aRestoredQueueAndTheSystemsResumptionToo() {
        queue.play(listOf(live, video))
        awaitWindow()
        player.seekTo(60_000)
        queue.saveNow()
        assertEquals(C.TIME_UNSET, queue.savedQueue()!!.second.second)
        restore()
        assertAtTheEdge()
    }

    @Test fun anOutageBeforeItOpensDoesNotMoveIt() {
        app.stream.offline = true
        queue.play(listOf(live))
        await("the failure") { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)); player.playerError != null }
        app.stream.offline = false
        app.graph.resolver.invalidate(live.id)
        player.prepare()
        assertAtTheEdge()
    }

    @Test fun someoneWhoRewoundStaysThere() {
        queue.play(listOf(live))
        awaitWindow()
        player.seekTo(60_000)
        queue.setHeight(480)
        assertEquals(60_000L, player.currentPosition)
        player.stop()
        player.prepare()
        awaitWindow()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(60_000L, player.currentPosition)
    }

    @Test fun foundToBeLiveWhilePausedItOpensAtTheEdgeAndStaysPaused() {
        queue.play(listOf(live.copy(isLive = false)))
        player.pause()
        queue.switchToLive(0)
        assertAtTheEdge()
        assertFalse(player.playWhenReady)
    }

    @Test fun aLadderRefusedWhilePausedStaysPaused() {
        queue.play(listOf(video))
        assertEquals(MediaItems.KIND_ABR, MediaItems.kind(player.currentMediaItem))
        player.pause()
        queue.switchToProgressive(0)
        assertFalse(player.playWhenReady)
    }

    @Test fun aFinishedStreamsRecordingKeepsTheTimeAskedFor() {
        app.stream.ended = true
        queue.playVideo(live, positionMs = 90_000)
        // Saved before it has loaded, too.
        queue.saveNow()
        restore()
        awaitWindow()
        await("the seek") { player.currentPosition == 90_000L }
        assertFalse(player.isCurrentMediaItemLive)
    }

    @Test fun aRecordingAnsweredAsHlsKeepsItsPlace() {
        app.stream.ended = true
        queue.play(listOf(live.copy(isLive = false)), positionMs = 90_000)
        queue.switchToLive(0)
        awaitWindow()
        await("the place") { player.currentPosition == 90_000L }
    }
}
