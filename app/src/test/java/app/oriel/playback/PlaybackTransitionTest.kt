package app.oriel.playback

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.core.model.Video
import app.oriel.playback.lab.LabRun
import app.oriel.playback.lab.Net
import app.oriel.playback.lab.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class PlaybackTransitionTest {
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val rate = AtomicLong(40_000_000)
    private fun start(kind: String, audioPauseMs: Long = 0, allowSpeculation: Boolean = true, resolved: Boolean = false) = LabRun(
        ApplicationProvider.getApplicationContext(), Scenario(Net("transition", { rate.get() }, audioPauseMs = audioPauseMs), 2f, kind, resolved = resolved), allowSpeculation,
    ).also { it.start() }

    @Test fun aPreloadedVideoKeepsItsOwnTransferWhenThePreviousVideoEnds() {
        val loads = VideoLoads()
        val current = MediaPeriodId("current")
        fun event(id: MediaPeriodId) = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, id, 0, Timeline.EMPTY, 0, current, 0, 0)
        val format = Format.Builder().setWidth(240).setHeight(426).build()
        val data = MediaLoadData(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_VIDEO, format, C.SELECTION_REASON_INITIAL, null, 0, 5_000)
        val first = LoadEventInfo(1, DataSpec(Rungs.uri("current", 1080)), 0)
        val next = LoadEventInfo(2, DataSpec(Rungs.uri("next", 720)), 0)
        loads.onLoadStarted(event(current), first, data, 0)
        loads.onLoadStarted(event(MediaPeriodId("next")), next, data, 0)
        loads.onLoadCompleted(event(current), first, data)
        assertEquals(next.dataSpec.uri.toString(), loads["next"]?.address)
        assertEquals(null, loads["current"]?.address)
        assertEquals(240, loads["next"]?.height)
        assertEquals(426, loads["next"]?.rawHeight)
        assertEquals(256, Rungs.escapeHeight(listOf(256), loads["next"]!!.rawHeight, 2f))
        assertEquals(720, shortEdge(Format.NO_VALUE, 720))
    }

    @Test fun collapseOnTheNextVideosFirstSegmentCanStillPrepareAnotherFile() = nextVideo(seek = false)

    @Test fun aBufferedSeekKeepsWatchingTheSlowVideoRead() = nextVideo(seek = true)

    private fun nextVideo(seek: Boolean) {
        val run = start(MediaItems.KIND_ABR, audioPauseMs = 100)
        val player = run.player
        try {
            until { player.isPlaying && player.totalBufferedDuration > 10_000 }
            rate.set(900_000)
            if (seek) player.pause()
            player.setMediaItem(MediaItems.build(Video("inventedABC", "Next"), 1080))
            player.prepare()
            if (seek) {
                until { player.bufferedPosition > 750 }
                player.seekTo(300)
                player.play()
            }
            until { player.isPlaying && player.currentPosition > 1_000 && (player.videoFormat?.height ?: 0) in 1 until 1080 }
            assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
        } finally {
            run.finish()
        }
    }

    @Test fun slowAudioCannotRestartACompletedVideoSegment() {
        val run = start(MediaItems.KIND_AV, audioPauseMs = 210, resolved = true)
        val player = run.player
        try {
            until { player.isPlaying && player.currentPosition > 1_000 }
            assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
            assertTrue(player.videoFormat?.height == 1080)
        } finally {
            val result = run.finish()
            assertTrue(result.row(), result.restarts == 0)
        }
    }

    @Test fun aMeteredLineCanSettleOnAMiddleHeight() {
        rate.set(4_000_000)
        val run = start(MediaItems.KIND_AV, allowSpeculation = false)
        val player = run.player
        try {
            until { player.isPlaying && (player.videoFormat?.height ?: 0) in 360..720 }
        } finally {
            run.finish()
        }
    }

    @Test fun changingTheFileCeilingKeepsTheCompletedSegments() = ceilingDuringOutage(MediaItems.KIND_AV)

    @Test fun changingTheHlsCeilingKeepsTheCompletedSegments() = ceilingDuringOutage(MediaItems.KIND_ABR)

    private fun ceilingDuringOutage(kind: String) {
        val run = start(kind)
        val player = run.player
        try {
            until { player.isPlaying && player.totalBufferedDuration > 18_000 }
            rate.set(0)
            val position = player.currentPosition
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setMaxVideoSize(854, 854).build()
            until { player.currentPosition > position + 2_000 }
            assertTrue(player.totalBufferedDuration > 10_000)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setMaxVideoSize(1920, 1920).build()
            until { player.currentPosition > position + 4_000 }
            assertTrue(player.totalBufferedDuration > 8_000)
        } finally {
            run.finish()
        }
    }

    private fun until(condition: () -> Boolean) {
        val start = System.nanoTime()
        val clock = android.os.SystemClock.elapsedRealtimeNanos()
        while (!condition()) {
            Thread.sleep(5)
            val elapsed = System.nanoTime() - start
            assertTrue("playback did not progress within 18 seconds", elapsed < 18_000_000_000L)
            val simulated = android.os.SystemClock.elapsedRealtimeNanos() - clock
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos((elapsed - simulated).coerceAtLeast(0)))
        }
    }
}
