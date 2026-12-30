package app.oriel.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.OrielApp
import app.oriel.core.model.Video
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class ReadyVideosTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app get() = ApplicationProvider.getApplicationContext<OrielApp>()
    private fun item(id: String) = MediaItems.build(Video(id, "Test"), 1080, adaptive = true)

    @Test
    fun handsOverOnlyWhatWasReadiedAndOnlyOnce() {
        val ready = ReadyVideos(app, app.graph)
        try {
            assertNull(ready.take(item("aaaaaaaaaaa"), 0))
            ready.ready(item("aaaaaaaaaaa"), 0, full = false)
            assertNull("another video", ready.take(item("bbbbbbbbbbb"), 0))
            assertNull("another place in it", ready.take(item("aaaaaaaaaaa"), 60_000))
            assertNotNull(ready.take(item("aaaaaaaaaaa"), 0))
            assertNull("taken", ready.take(item("aaaaaaaaaaa"), 0))
        } finally { ready.close() }
    }

    @Test
    fun keepsTheNewestFewAndForgetsAllOnClear() {
        val ready = ReadyVideos(app, app.graph)
        try {
            val ids = listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd")
            ids.forEach { ready.ready(item(it), 0, full = false) }
            assertNull(ready.take(item(ids[0]), 0))
            assertNotNull(ready.take(item(ids[3]), 0))
            ready.clear()
            assertNull(ready.take(item(ids[2]), 0))
        } finally { ready.close() }
    }
}
