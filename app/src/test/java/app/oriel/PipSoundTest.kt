package app.oriel

import android.app.Activity
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.session.MediaSessionService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.core.model.Video
import app.oriel.playback.InventedLiveApp
import app.oriel.playback.PlaybackService
import app.oriel.playback.PlayerConnection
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivity

/** Robolectric keeps no record of the window's buttons. */
@Implements(Activity::class)
class ShadowPipActivity : ShadowActivity() {
    @Implementation
    fun setPictureInPictureParams(params: PictureInPictureParams) {
        params.actions.takeIf { it.isNotEmpty() }?.let { actions = it }
    }

    companion object {
        var actions: List<RemoteAction> = emptyList()
    }
}

/** Android's picture-in-picture window over the real activity and service: its buttons, and what closing it does. */
@RunWith(AndroidJUnit4::class)
@Config(application = InventedLiveApp::class, sdk = [35], shadows = [ShadowPipActivity::class])
class PipSoundTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<InventedLiveApp>()
    private val service = Robolectric.buildService(PlaybackService::class.java)
    private val activity by lazy { Robolectric.buildActivity(MainActivity::class.java) }
    private lateinit var connection: PlayerConnection
    private val player get() = service.get().exoPlayer
    private val pictureOff get() = C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes

    @Before fun play() {
        ShadowPipActivity.actions = emptyList()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        app.graph.settings.update { it.copy(autoplay = false, prefetchNext = false) }
        val binder = service.create().get().onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), binder)
        connection = PlayerConnection(app, app.graph)
        connection.connect()
        activity.setup()
        connection.play(listOf(Video(id = "fakeVideo03", title = "Now", isLive = true), Video(id = "fakeVideo01", title = "One")))
        await("playback") { player.playWhenReady && player.mediaItemCount == 2 }
        await("the buttons") { buttons().firstOrNull { it.title == "Pause" } != null }
    }

    @After fun close() {
        connection.dispose()
        activity.destroy()
        service.destroy()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < until) { "Timed out waiting for $what" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun settle() = repeat(20) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idle() }

    private fun buttons(): List<RemoteAction> = ShadowPipActivity.actions

    private fun press(title: String) {
        buttons().single { it.title == title }.actionIntent.send()
        settle()
    }

    private fun float() {
        activity.get().enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        settle()
        assertTrue(activity.get().isInPictureInPictureMode)
    }

    private fun stop() {
        activity.pause().stop()
        settle()
    }

    @Test fun soundOnlyPutsTheWindowAwayAndPlaysOn() {
        app.graph.settings.update { it.copy(backgroundPlay = false) }
        float()
        press("Play sound only")
        stop()
        assertTrue(player.playWhenReady)
        assertTrue(pictureOff)
    }

    @Test fun closingTheWindowStillEndsPlaybackEvenAfterSoundOnlyWasUsedOnce() {
        float()
        press("Play sound only")
        stop()
        activity.restart().start().resume()
        await("the picture back") { !pictureOff }
        float()
        stop()
        assertFalse(player.playWhenReady)
    }

    @Test fun playPauseAndNextAreStillThere() {
        float()
        assertEquals(listOf("Play sound only", "Pause", "Next"), buttons().map { it.title })
        press("Pause")
        await("the pause") { !player.playWhenReady && buttons()[1].title == "Play" }
        press("Play")
        await("playing again") { player.playWhenReady }
        press("Next")
        await("the next video") { player.currentMediaItemIndex == 1 }
        await("nothing after it") { !buttons()[2].isEnabled }
    }
}
