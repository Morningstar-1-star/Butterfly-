package app.oriel.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.FakeArt
import app.oriel.TestApp
import app.oriel.data.ThemeMode
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.theme.OrielTheme
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.intercept.Interceptor
import coil3.network.HttpException
import coil3.network.NetworkResponse
import coil3.request.ImageResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** A picture that didn't arrive. The picture and its address are invented. */
@OptIn(DelicateCoilApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PicturesTest {
    @get:Rule
    val rule = createComposeRule()

    private val asked = AtomicInteger()

    @After fun restore() = SingletonImageLoader.reset()

    /** Shows one picture whose first request ends in [first], and lets ten seconds pass. */
    private fun show(first: Exception) {
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(context).components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        if (asked.incrementAndGet() == 1) throw first
                        return FakeArt.intercept(chain)
                    }
                })
            }.build(),
        )
        rule.mainClock.autoAdvance = false
        rule.setContent {
            OrielTheme(ThemeMode.DARK, reduceAnimation = true) { RemoteImage("https://i.ytimg.com/vi/aaaaaaaaaaa/mqdefault.jpg", Modifier.size(160.dp, 90.dp)) }
        }
        repeat(100) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
            rule.mainClock.advanceTimeBy(100)
        }
    }

    @Test fun oneTheConnectionLostIsAskedForAgain() {
        show(IOException("connection reset"))
        assertEquals(2, asked.get())
    }

    @Test fun oneYouTubeDoesntHaveIsAskedForOnce() {
        show(HttpException(NetworkResponse(code = 404)))
        assertEquals(1, asked.get())
    }
}
