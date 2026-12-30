package app.oriel.ui.screens

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.LiveTestApp
import app.oriel.OrielApp
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = LiveTestApp::class, sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class ShortsReadyTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app get() = ApplicationProvider.getApplicationContext<OrielApp>()
    private val id = System.getProperty("oriel.ids")?.substringBefore(',') ?: "dQw4w9WgXcQ"

    @Test
    fun aPrimedShortPlaysAfterClearingTheDiskCache() {
        assumeTrue("live run (-Plive=true)", System.getProperty("oriel.live") == "true")
        app.graph.caches.stream.run { keys.toList().forEach(::removeResource) }
        val shorts = ShortsPlayback(app, app.graph, 1920)
        // Robolectric's AudioTrack never advances.
        shorts.player.trackSelectionParameters = shorts.player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        try {
            var ready: MediaItem? = null
            shorts.preload.addListener(object : PreloadManagerListener {
                override fun onCompleted(mediaItem: MediaItem) { if (mediaItem.mediaId == id) ready = mediaItem }
            })
            shorts.prime(id)
            idle(20_000) { ready != null }
            val item = checkNotNull(ready) { "The short did not finish preloading" }
            val source = checkNotNull(shorts.preload.getMediaSource(item)) { "The preloaded source was lost" }
            var usedPreload = false
            source.addEventListener(Handler(Looper.getMainLooper()), object : MediaSourceEventListener {
                override fun onDownstreamFormatChanged(windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, mediaLoadData: MediaLoadData) {
                    if (mediaLoadData.trackType == C.TRACK_TYPE_VIDEO) usedPreload = true
                }
            })
            app.graph.caches.stream.run { keys.toList().forEach(::removeResource) }
            shorts.show(listOf(id), 0)
            idle(20_000) { (shorts.player.isPlaying && usedPreload) || shorts.player.playerError != null }
            assertTrue("Playback failed (${shorts.player.playerError?.errorCodeName})", shorts.player.isPlaying)
            assertTrue("The preloaded source supplied video to the player", usedPreload)
        } finally { shorts.release() }
    }

    private fun idle(ms: Long, until: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        var last = System.nanoTime()
        while (System.nanoTime() < end && !until()) {
            Thread.sleep(5)
            val t = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos(t - last))
            last = t
        }
    }
}
