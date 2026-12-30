package app.oriel.core.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What happens when an answer is late, never comes, or fails. No network: the sends are invented. */
class LinkTest {
    private val stalls = AtomicInteger()
    private val link = Link(deadlineMs = 600, patience = 60L..120L, onStall = { stalls.incrementAndGet() })

    @Test fun aSilentConnectionIsRacedByAFreshOne() = runBlocking {
        val gone = CompletableDeferred<Unit>()
        val a = link.ask(again = true) { spare, begun ->
            if (!spare) try { awaitCancellation() } finally { gone.complete(Unit) }
            begun()
            Answer(200, null, "spare")
        }
        assertEquals("spare", a.text)
        assertTrue(gone.isCompleted, "the silent one is let go")
        assertEquals(1, stalls.get())
        assertTrue(link.answering.value)
    }

    @Test fun anAnswerThatHasBegunIsLeftToFinish() = runBlocking {
        val sent = AtomicInteger()
        val a = link.ask(again = true) { _, begun -> sent.incrementAndGet(); begun(); delay(900); Answer(200, null, "slow line") }
        assertEquals("slow line", a.text)
        assertEquals(1, sent.get())
    }

    @Test fun aWriteIsNeverSentTwice() = runBlocking {
        val sent = AtomicInteger()
        assertFailsWith<IOException> { link.ask(again = false) { _, _ -> sent.incrementAndGet(); awaitCancellation() } }
        assertEquals(1, sent.get())
        assertFalse(link.answering.value)
        assertEquals(Pace.SLOW, link.pace)
    }

    @Test fun theOtherIsWaitedForWhenOneFails() = runBlocking {
        val spareTried = CompletableDeferred<Unit>()
        val a = link.ask(again = true) { spare, begun ->
            if (spare) {
                spareTried.complete(Unit)
                throw IOException("no route")
            }
            spareTried.await()
            yield()
            begun()
            Answer(200, null, "first after all")
        }
        assertEquals("first after all", a.text)
    }

    @Test fun answeringComesBackWithTheNextAnswer() = runBlocking {
        assertFailsWith<IOException> { link.ask(again = true) { _, _ -> throw IOException("down") } }
        assertFalse(link.answering.value)
        val sent = AtomicInteger()
        link.ask(again = true) { _, begun -> sent.incrementAndGet(); begun(); Answer(200, null, "") }
        assertEquals(1, sent.get())
        assertTrue(link.answering.value)
        assertEquals(Pace.FAST, link.pace)
    }

    @Test fun waitsStretchOverASlowLineOnly() {
        assertEquals(5_000, link.patient(5_000), "nothing measured yet")
        link.answered(tookMs = 300)
        assertEquals(5_000, link.patient(5_000))
        link.reset()
        link.answered(tookMs = 2_000)
        assertTrue(link.patient(5_000) > 5_000)
        link.reset()
        link.answered(tookMs = 9_000)
        assertEquals(15_000, link.patient(5_000))
        assertEquals(10_000, link.patient(5_000, most = 2))
    }
}
