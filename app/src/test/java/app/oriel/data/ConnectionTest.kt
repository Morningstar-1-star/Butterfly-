package app.oriel.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.TestApp
import app.oriel.core.YouTube
import app.oriel.data.Connection.State
import app.oriel.util.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Losing YouTube and getting it back, with an invented server that can be switched off. */
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class, sdk = [35])
class ConnectionTest {
    @Volatile private var up = true
    private val asked = AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        asked.incrementAndGet()
        if (!up) throw IOException("switched off")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body("{}".toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val yt = YouTube(http)
    private val connection = Connection(NetworkMonitor(ApplicationProvider.getApplicationContext()), { yt }, scope)

    @After fun stop() = scope.cancel()

    @Test fun pageAndPictureRetriesWaitForRecovery() = runBlocking {
        connection.start()
        assertTrue(connection.reaches())
        val unrelated = async(start = CoroutineStart.UNDISPATCHED) { connection.resumed() }
        delay(500)
        assertFalse("a healthy connection cannot fix a page error", unrelated.isCompleted)

        up = false
        assertFalse(connection.reaches())
        withTimeout(5_000) { connection.state.first { it == State.RECONNECTING } }
        val page = async { connection.resumed() }
        val picture = async { connection.pictureAgain(0) }
        delay(2_500)
        assertFalse(page.isCompleted)
        assertFalse(picture.isCompleted)
        up = true
        withTimeout(10_000) {
            unrelated.await()
            page.await()
            picture.await()
        }
        assertTrue(connection.state.value == State.ONLINE)
    }

    @Test fun inTheBackgroundOnlyPlaybackRestartsProbes() = runBlocking {
        connection.onShown(false)
        up = false
        connection.start()
        withTimeout(5_000) { connection.state.first { it == State.RECONNECTING } }
        val before = asked.get()
        delay(2_500)
        assertEquals("no background probes", before, asked.get())

        val playback = async(start = CoroutineStart.UNDISPATCHED) { connection.reached() }
        assertFalse(playback.isCompleted)
        up = true
        withTimeout(10_000) { playback.await() }
        assertTrue(asked.get() > before)
    }
}
