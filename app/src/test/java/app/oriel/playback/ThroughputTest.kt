package app.oriel.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the line carries, known while a transfer is still under way. */
class ThroughputTest {
    private var now = 0L
    private val throughput = Throughput { now }

    /** Reads [bps] for [ms], a read every 20 ms as a socket hands bytes over. */
    private fun read(bps: Long, ms: Long) = repeat((ms / 20).toInt()) {
        throughput.begin()
        now += 20
        throughput.end((bps / 8 / 50).toInt())
    }

    @Test fun saysNothingOfALittleReading() {
        read(800_000, 600)
        assertNull(throughput.steady())
        assertNull(throughput.lately())
        assertTrue(!throughput.proven())
    }

    @Test fun aFastLineIsKnownFromOneSmallSegment() {
        // 340 KB over 40 Mbit/s: seventy milliseconds.
        repeat(7) {
            throughput.begin()
            now += 10
            throughput.end(50_000)
        }
        assertTrue(throughput.proven())
        assertEquals(40_000_000.0, throughput.steady()!!.toDouble(), 4_000_000.0)
    }

    @Test fun measuresASteadyLine() {
        read(8_000_000, 5_000)
        assertEquals(8_000_000.0, throughput.steady()!!.toDouble(), 400_000.0)
        assertEquals(8_000_000.0, throughput.lately()!!.toDouble(), 400_000.0)
    }

    @Test fun knowsOfACollapseMidTransfer() {
        read(12_000_000, 10_000)
        read(400_000, 2_500)
        assertEquals(400_000.0, throughput.lately()!!.toDouble(), 100_000.0)
        assertTrue("already well under what it was: ${throughput.steady()}", throughput.steady()!! < 6_000_000)
    }

    @Test fun aStalledVideoUsesItsOwnSlowTransferDespiteTheOpeningBurst() {
        read(12_000_000, 1_000)
        repeat(5) {
            throughput.begin("video")
            now += 200
            throughput.end(15_000, "video")
        }
        assertTrue(throughput.recoveryRate("video", stalled = false)!! > 4_000_000)
        assertEquals(600_000L, throughput.recoveryRate("video", stalled = true))
        assertEquals(throughput.lately(), throughput.recoveryRate("other", stalled = true))
        now += 1_500
        assertEquals(throughput.lately(), throughput.recoveryRate("video", stalled = true))
    }

    @Test fun aSingleFastReadCannotUndoADropButTwoFastTransfersCan() {
        read(700_000, 3_000)
        throughput.doubt(700_000)
        now += 60
        throughput.completed(70_000, now - 60)
        assertTrue(throughput.doubting())
        assertTrue(throughput.steady()!! < 1_000_000)
        now += 2_000
        throughput.completed(70_000, now - 60)
        assertTrue(!throughput.doubting())
        assertTrue(throughput.steady()!! > 6_000_000)
        assertTrue(throughput.lately()!! > 6_000_000)
    }

    @Test fun oldOrTinyTransfersCannotConfirmRecovery() {
        read(700_000, 3_000)
        throughput.doubt(700_000)
        now += 60
        throughput.completed(70_000, now - 60)
        throughput.completed(30_000, now - 20)
        now += 6_000
        throughput.completed(70_000, now - 60)
        assertTrue(throughput.doubting())
        throughput.reset()
        read(700_000, 1_000)
        throughput.completed(70_000, now - 60)
        assertTrue(throughput.steady()!! < 1_000_000)
    }

    @Test fun aBurstDoesNotRaiseIt() {
        read(500_000, 20_000)
        read(20_000_000, 600)
        assertTrue("${throughput.steady()}", throughput.steady()!! < 2_500_000)
    }

    @Test fun timeNobodyWaitedIsNotTheLinesFault() {
        read(8_000_000, 5_000)
        now += 60_000
        assertEquals(8_000_000.0, throughput.steady()!!.toDouble(), 400_000.0)
        assertEquals(0L, throughput.silentMs())
    }

    @Test fun silenceIsCountedWhileAReadWaits() {
        read(8_000_000, 5_000)
        throughput.begin()
        now += 3_000
        assertEquals(3_000L, throughput.silentMs())
        assertEquals("a dead connection isn't a slow line", 8_000_000.0, throughput.lately()!!.toDouble(), 400_000.0)
    }

    @Test fun anOutageIsNotTheLinesSpeed() {
        read(8_000_000, 5_000)
        throughput.begin()
        now += 8_000
        throughput.end(0)
        read(8_000_000, 1_000)
        assertEquals(8_000_000.0, throughput.steady()!!.toDouble(), 400_000.0)
    }

    @Test fun aShortWaitIsTheLinesSpeed() {
        repeat(10) {
            throughput.begin()
            now += 1_000
            throughput.end(50_000)
        }
        assertEquals(400_000.0, throughput.steady()!!.toDouble(), 20_000.0)
    }

    @Test fun aRequestsWaitIsLatencyNotThroughput() {
        throughput.opening()
        now += 800
        throughput.opened(800, answered = true)
        read(5_000_000, 3_000)
        assertEquals(5_000_000.0, throughput.steady()!!.toDouble(), 250_000.0)
        assertEquals(800L, throughput.latencyMs())
    }

    @Test fun aRequestNeverAnsweredIsSilence() {
        read(5_000_000, 3_000)
        throughput.opening()
        now += 4_000
        assertEquals(4_000L, throughput.silentMs())
        assertEquals("but not a transfer gone dead: it hasn't begun", 0L, throughput.stuckMs())
    }

    @Test fun aTransferGoneDeadIsStuck() {
        read(5_000_000, 3_000)
        throughput.begin()
        now += 1_800
        assertEquals(1_800L, throughput.stuckMs())
    }

    @Test fun calmIsTheAverageOfALineThatComesAndGoes() {
        repeat(4) {
            read(8_000_000, 3_000)
            read(300_000, 5_000)
        }
        val calm = throughput.calm()!!
        assertTrue("$calm", calm in 1_000_000..4_000_000)
        assertTrue("the dip it's in counts for less: ${throughput.steady()} under $calm", throughput.steady()!! < calm)
    }

    @Test fun aGivenUpTransferStartsTheAveragesOver() {
        read(12_000_000, 10_000)
        throughput.doubt(400_000)
        assertEquals(400_000L, throughput.steady())
        assertTrue(throughput.doubting())
        // The line comes back: believed within seconds, not held down for the whole of the doubt.
        read(12_000_000, 4_000)
        assertTrue("${throughput.steady()}", throughput.steady()!! > 8_000_000)
        assertTrue(throughput.doubting())
        now += Throughput.DOUBT_MS
        assertTrue(!throughput.doubting())
    }

    @Test fun onlyARecentFastTransferShortensTheTimeout() {
        throughput.opening()
        throughput.opened(80, answered = true)
        assertNull(throughput.readTimeoutMs())
        read(5_000_000, 2_000)
        assertEquals(1_200, throughput.readTimeoutMs())
        throughput.begin()
        now += 1_200
        throughput.end(0)
        assertNull(throughput.readTimeoutMs())
        read(5_000_000, 200)
        assertEquals(5_000_000L, throughput.lately())
        throughput.reset()
        assertNull(throughput.readTimeoutMs())
    }

    @Test fun slowAndDistantServersKeepTheNormalTimeout() {
        throughput.opening()
        throughput.opened(800, answered = true)
        read(5_000_000, 2_000)
        assertNull(throughput.readTimeoutMs())
        throughput.reset()
        throughput.opening()
        throughput.opened(80, answered = true)
        read(400_000, 2_000)
        assertNull(throughput.readTimeoutMs())
    }

    @Test fun audioProgressCannotHideAStuckVideoReadOrShortenItsRetry() {
        throughput.opening()
        throughput.opened(30, true)
        read(8_000_000, 2_000)
        throughput.begin("video")
        repeat(15) {
            throughput.begin("audio")
            now += 100
            throughput.end(50_000, "audio")
        }
        assertEquals(1_500L, throughput.readingMs("video"))
        assertEquals(0L, throughput.readingMs("audio"))
        assertEquals(4_000_000L, throughput.videoRate("audio"))
        assertNull(throughput.videoRate("video"))
        throughput.end(0, "video")
        throughput.timedOut()
        read(8_000_000, 1_000)
        assertNull(throughput.readTimeoutMs())
        read(8_000_000, 5_000)
        assertEquals(1_200, throughput.readTimeoutMs())
    }

    @Test fun waitingForVideoHeadersIsVisibleWhileOtherRequestsFinish() {
        throughput.opening("video")
        read(1_000_000, 1_600)
        assertEquals(1_600L, throughput.readingMs("video"))
        throughput.opened(1_600, false, "video")
        assertEquals(0L, throughput.readingMs("video"))
    }

    @Test fun anotherNetworkStartsOver() {
        read(12_000_000, 10_000)
        throughput.reset()
        assertNull(throughput.steady())
    }
}
