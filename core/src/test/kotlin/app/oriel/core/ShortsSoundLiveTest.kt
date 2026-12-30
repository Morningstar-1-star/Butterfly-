package app.oriel.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/** Live: a short's sound credit, and the shorts that use the sound. Opt-in (-Plive=true). */
class ShortsSoundLiveTest {
    @Test fun sound() = runBlocking {
        assumeLive()
        val yt = YouTube().apply { setLocale("US", "en") }
        val ids = yt.shorts().ids.take(3)
        assertTrue(ids.isNotEmpty())
        val token = ids.firstNotNullOfOrNull { yt.shortInfo(it).sound?.token }
        assumeTrue(token != null, "No sound credit in this batch")
        assertTrue(yt.soundPage(token!!).shorts.isNotEmpty())
    }
}
