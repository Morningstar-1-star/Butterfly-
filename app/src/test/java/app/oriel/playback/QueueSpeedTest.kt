package app.oriel.playback

import android.os.Looper
import android.net.Uri
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.data.AudioQuality
import app.oriel.data.Transport
import app.oriel.core.model.Video
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Which speed a video starts at, through the real queue and player. */
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class, sdk = [35])
class QueueSpeedTest {
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private val scope = MainScope()
    private lateinit var ready: ReadyVideos
    private lateinit var queue: QueueController
    private val player get() = ready.player
    private val speed get() = player.playbackParameters.speed

    private val first = Video(id = "fakeVideo01", title = "One")
    private val second = Video(id = "fakeVideo02", title = "Two")
    private val live = Video(id = "fakeVideo03", title = "Now", isLive = true)

    @Before fun open() {
        ready = ReadyVideos(app, app.graph)
        queue = QueueController(player, app.graph, scope, ready)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = queue.onTransition()
        })
        app.graph.settings.update { it.copy(defaultSpeed = 1.5f, autoplay = false) }
    }

    @After fun close() {
        queue.close()
        scope.cancel()
        ready.close()
    }

    @Test fun liveUpdatesAnEstimateProvenByAnEarlierVideo() {
        val abr = app.graph.abr
        val step = Duration.ofMillis(100)
        repeat(12) {
            abr.throughput.begin()
            ShadowSystemClock.advanceBy(step)
            abr.throughput.end(500_000)
        }
        val fast = abr.meter.bitrateEstimate
        val source = app.graph.dataSources.liveSource {
            object : DataSource by ByteArrayDataSource(ByteArray(200_000)) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    ShadowSystemClock.advanceBy(step)
                    return length
                }
            }
        }.createDataSource()
        try {
            source.open(DataSpec(Uri.parse("https://example.invalid/invented")))
            val buffer = ByteArray(5_000)
            repeat(40) { source.read(buffer, 0, buffer.size) }
            assertTrue(abr.meter.bitrateEstimate < fast / 2)
        } finally {
            source.close()
        }
    }

    @Test fun anIncompatibleFileCanReopenOnItsOwnCodecWithoutLosingPosition() {
        app.graph.settings.update { it.copy(audioQuality = AudioQuality.HIGH) }
        queue.setHeight(1440)
        queue.play(listOf(first), positionMs = 12_000)
        assertTrue(queue.reopenFile(480))
        assertEquals(480, queue.streamHeight())
        assertEquals(1440, queue.height())
        assertEquals(12_000L, player.currentPosition)
        assertEquals(false, queue.reopenFile(480))
    }

    @Test fun changingTheLadderCeilingKeepsTheItemButFallbackUsesTheLatestPick() {
        app.graph.settings.update { it.copy(audioQuality = AudioQuality.NORMAL) }
        queue.play(listOf(first), positionMs = 12_000)
        val original = player.currentMediaItem
        queue.setHeight(480)
        assertEquals(original, player.currentMediaItem)
        assertEquals(480, queue.streamHeight())
        assertEquals(12_000L, player.currentPosition)
        assertEquals(854, player.trackSelectionParameters.maxVideoWidth)
        queue.switchToProgressive(0)
        assertEquals(MediaItems.KIND_AV, MediaItems.kind(player.currentMediaItem))
        assertEquals(480, MediaItems.height(player.currentMediaItem))
        assertEquals(12_000L, player.currentPosition)
    }

    @Test fun manualHighAudioAndForcedSabrUseTheFileResolver() {
        app.graph.settings.update { it.copy(audioQuality = AudioQuality.HIGH, dataSaver = false) }
        queue.setHeight(720)
        assertEquals(MediaItems.KIND_AV, MediaItems.kind(queue.item(first)))
        app.graph.settings.update { it.copy(transport = Transport.SABR, audioQuality = AudioQuality.NORMAL) }
        queue.setHeight(null)
        assertEquals(MediaItems.KIND_AV, MediaItems.kind(queue.item(first)))
    }

    @Test fun loweringTheLadderAfterPlaybackStoppedPreparesItAgain() {
        app.graph.settings.update { it.copy(audioQuality = AudioQuality.NORMAL, transport = Transport.AUTO) }
        queue.play(listOf(first))
        player.stop()
        queue.setHeight(480)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
    }

    @Test fun aProgressiveStepDownShowsTheLowerFileAndKeepsTheTarget() {
        queue.setHeight(2160)
        queue.play(listOf(first))
        player.replaceMediaItem(0, MediaItems.build(first, 720))
        assertEquals(720, queue.streamHeight())
        assertEquals(2160, queue.height())
    }

    @Test fun feedPreviewsWaitWhileThePlayerIsBuffering() {
        assertEquals(false, player.needsBandwidth())
        queue.play(listOf(first))
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertEquals(false, player.isPlaying)
        assertEquals(true, player.needsBandwidth())
    }

    @Test fun aPickedHeightMayExceedTheDisplayAndAutoFollowsItAgain() {
        queue.setHeight(2160)
        assertEquals(false, player.trackSelectionParameters.isViewportSizeLimitedByPhysicalDisplaySize)
        assertEquals(MediaItems.KIND_AV, MediaItems.kind(queue.item(first)))
        queue.setHeight(null)
        assertEquals(true, player.trackSelectionParameters.isViewportSizeLimitedByPhysicalDisplaySize)
    }

    @Test fun itStartsAtTheSpeedLastPicked() {
        queue.play(listOf(first))
        assertEquals(1.5f, speed, 0f)
    }

    @Test fun aLiveStreamPlaysAtItsOwn() {
        queue.play(listOf(live))
        assertEquals(1f, speed, 0f)
        queue.play(listOf(first))
        assertEquals("and doesn't change the next one's", 1.5f, speed, 0f)
    }

    @Test fun onlyGoingInOrOutOfALiveStreamChangesIt() {
        queue.play(listOf(first, second, live))
        player.playbackParameters = PlaybackParameters(2f)
        player.seekToNextMediaItem()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a held speed runs on", 2f, speed, 0f)
        player.seekToNextMediaItem()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1f, speed, 0f)
        player.seekToPreviousMediaItem()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1.5f, speed, 0f)
    }

    /** As a headset's button resumes it, past the queue's own start. */
    @Test fun whatTheSystemStartsHasItToo() {
        player.setMediaItems(listOf(queue.item(first)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1.5f, speed, 0f)
    }

    @Test fun aRestoredQueueHasItToo() {
        app.graph.settings.update { it.copy(persistQueue = true) }
        queue.play(listOf(first, second))
        queue.saveNow()
        player.playbackParameters = PlaybackParameters(1f)
        queue.enterProfile()
        val until = System.nanoTime() + 3_000_000_000
        while (player.mediaItemCount == 0 && System.nanoTime() < until) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() }
        assertEquals(2, player.mediaItemCount)
        assertEquals(1.5f, speed, 0f)
    }
}
