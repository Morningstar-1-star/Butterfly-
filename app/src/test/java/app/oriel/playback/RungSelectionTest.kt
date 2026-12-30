package app.oriel.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.source.chunk.ChunkHolder
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.trackselection.ExoTrackSelection.Definition
import androidx.media3.exoplayer.trackselection.ForwardingTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.extractor.ChunkIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Which rung is asked for next, for Auto and for a height picked by hand. */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class RungSelectionTest {
    private val heights = intArrayOf(1080, 720, 480, 360, 240, 144)
    private val bitrates = intArrayOf(4_500_000, 2_400_000, 1_100_000, 550_000, 250_000, 110_000)
    private val group = TrackGroup(
        *Array(heights.size) { Format.Builder().setId("$it").setSampleMimeType(MimeTypes.VIDEO_H264).setHeight(heights[it]).setWidth(heights[it] * 16 / 9).setAverageBitrate(bitrates[it]).build() },
    )
    private var now = 0L
    private val throughput = Throughput { now }
    private var estimate = 0L
    private var hold = false
    private val ceilings = Ceilings()
    private val meter = object : BandwidthMeter {
        override fun getBitrateEstimate() = throughput.steady() ?: estimate
        override fun getTransferListener(): TransferListener? = null
        override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) = Unit
        override fun removeEventListener(eventListener: BandwidthMeter.EventListener) = Unit
    }
    private val selection by lazy {
        RungSelection(group, IntArray(heights.size) { it }, C.SELECTION_REASON_UNKNOWN, meter, RungSelection.Line(throughput, ceilings = ceilings) { hold }, ImmutableList.of())
    }

    /** The line carries [bps] for [ms], seen by the meter. */
    private fun line(bps: Long, ms: Long = 3_000) = repeat((ms / 20).toInt()) {
        throughput.begin()
        now += 20
        throughput.end((bps / 8 / 50).toInt())
    }

    private fun pick(inHandS: Double, speed: Float = 1f): Int {
        selection.onPlaybackSpeed(speed)
        selection.updateSelectedTrack(0, (inHandS * 1e6 * speed).toLong(), C.TIME_UNSET, emptyList(), emptyArray())
        return selection.selectedFormat.height
    }

    private fun segment() = object : MediaChunk(
        ByteArrayDataSource(byteArrayOf(1)), DataSpec(Rungs.uri("invented", 1080)), group.getFormat(0),
        C.SELECTION_REASON_INITIAL, null, 0, 5_000_000, 0, null,
    ) {
        override fun cancelLoad() = Unit
        override fun load() = Unit
        override fun isLoadCompleted() = false
    }

    @Test fun aManualPickCanPrepareTheCeilingInsideAutosMargin() {
        val files = listOf(0, 1, 2).map { Rung(heights[it], group.getFormat(it), Rungs.uri("invented", heights[it])) }
        fun prepare(available: Long) = Rungs.worth(files, selection.fileBudget(available, bitrates[0])) { it.height <= 720 }
        assertEquals(null, prepare(5_000_000))
        hold = true
        assertEquals(1080, prepare(5_000_000)?.height)
        assertEquals(null, prepare(4_000_000))
    }

    @Test fun waitingForAnUpgradeAllowsLongOpeningSegmentsAndRefillsToFinish() {
        val streams = object : RungStreams {
            var upgraded = false
            override val throughput = this@RungSelectionTest.throughput
            override fun offer(videoId: String, top: Int) = null
            override fun ready(videoId: String, height: Int) = upgraded && height == 1080
            override fun warm(videoId: String, height: Int, headBytes: Long) = Unit
        }
        val rungs = listOf(2, 0, 5).map { Rung(heights[it], group.getFormat(it), Rungs.uri("invented", heights[it])) }
        val segmentUs = 10_000_000L
        rungs.first().index = ChunkIndex(IntArray(3) { 100 }, LongArray(3) { it * 100L }, LongArray(3) { segmentUs }, LongArray(3) { it * segmentUs })
        val ladder = Ladder("invented", streams, rungs, 3 * segmentUs)
        val pick = RungSelection(ladder.group, intArrayOf(0, 1, 2), C.SELECTION_REASON_UNKNOWN, meter, RungSelection.Line(throughput), ImmutableList.of())
        var waits = 0
        val source = RungChunkSource(ladder, ForwardingTrackSelection(pick), ByteArrayDataSource(byteArrayOf(1)), meter) { waits++ }
        val info = LoadingInfo.Builder().setPlaybackSpeed(1.35f).setPlaybackPositionUs(0)
        fun next(at: Long) = ChunkHolder().also { source.getNextChunk(info.build(), at, emptyList(), it) }
        estimate = 20_000_000
        pick.onPlaybackSpeed(1.35f)
        next(0)
        assertEquals(2 * segmentUs, pick.openingLeadUs(1.35f, separate = true))
        line(20_000_000)
        assertTrue(next(segmentUs).chunk != null)
        assertEquals(0, waits)
        next(2 * segmentUs)
        assertEquals(1, waits)
        assertTrue(next(3 * segmentUs).endOfStream)
        info.setLastRebufferRealtimeMs(android.os.SystemClock.elapsedRealtime())
        assertTrue(next(2 * segmentUs).chunk != null)
        assertEquals(1, waits)
        streams.upgraded = true
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(250))
        assertEquals(1080, next(2 * segmentUs).chunk?.trackFormat?.height)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(500))
        assertTrue(pick.isTrackExcluded(2, android.os.SystemClock.elapsedRealtime()))
        assertTrue(pick.excludeTrack(0, 10_000))
        assertEquals(480, next(2 * segmentUs).chunk?.trackFormat?.height)
    }

    @Test fun aGapAfterFastReadsDoesNotSacrificeAPartialSegment() {
        val bytes = ByteArray(716_001)
        val chunk = object : MediaChunk(
            ByteArrayDataSource(bytes), DataSpec(Rungs.uri("invented", 1080)), group.getFormat(0),
            C.SELECTION_REASON_INITIAL, null, 6_000_000, 11_000_000, 0, null,
        ) {
            override fun cancelLoad() = Unit
            override fun isLoadCompleted() = false
            override fun load() {
                dataSource.open(dataSpec)
                dataSource.read(bytes, 0, 1)
                assertFalse(selection.shouldCancelChunkLoad(0, this, emptyList()))
                line(8_000_000, 700)
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(700))
                dataSource.read(bytes, 1, 700_000)
            }
            fun resume() {
                dataSource.read(bytes, 700_001, 16_000)
                dataSource.close()
            }
        }
        line(8_000_000)
        selection.onPlaybackSpeed(2f)
        chunk.load()
        assertFalse(selection.shouldCancelChunkLoad(1_400_000, chunk, emptyList()))
        throughput.begin()
        now += 540
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(540))
        assertFalse(selection.shouldCancelChunkLoad(2_480_000, chunk, emptyList()))
        now += 5_000
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
        throughput.end(0)
        chunk.resume()
        assertFalse(selection.shouldCancelChunkLoad(2_480_000, chunk, emptyList()))
        assertFalse(throughput.doubting())
    }

    @Test fun aCancelledPartialHlsChunkStillInTheQueueForcesALowerRetry() {
        line(600_000)
        val chunk = segment()
        assertTrue(selection.shouldCancelChunkLoad(0, chunk, listOf(chunk)))
        throughput.doubt(40_000_000)
        selection.updateSelectedTrack(0, 0, C.TIME_UNSET, listOf(chunk), emptyArray())
        assertTrue(selection.selectedFormat.height < 1080)
    }

    @Test fun aForcedRetryOfTheSameHlsSegmentDoesNotLoop() {
        line(300_000)
        val first = segment()
        assertTrue(selection.shouldCancelChunkLoad(0, first, emptyList()))
        assertTrue(selection.shouldCancelChunkLoad(0, first, emptyList()))
        assertFalse(selection.shouldCancelChunkLoad(0, segment(), emptyList()))
        selection.onDiscontinuity()
        assertTrue(selection.shouldCancelChunkLoad(0, segment(), emptyList()))
    }

    @Test fun anExplicitTrackOverrideDoesNotInheritOrExpandThePreviousCeiling() {
        val supported = Definition(group, 0, 1, 2, 3)
        val capped = Definition(group, 2, 3)
        ceilings.record(capped, supported)
        assertEquals(supported, ceilings.expand(capped))
        assertFalse(selection.allowed(0))
        val override = Definition(group, 0, 1)
        assertEquals(override, ceilings.expand(override))
        assertTrue(selection.allowed(0))
    }

    @Test fun aMovingCeilingGovernsTheNextChunkEvenWithAFullBuffer() {
        line(20_000_000)
        hold = true
        assertEquals(1080, pick(24.0, 2f))
        ceilings.limit(group).tracks = intArrayOf(3, 4, 5)
        assertEquals(360, pick(24.0, 2f))
        assertTrue(selection.recovering())
        ceilings.limit(group).tracks = intArrayOf(0, 1, 2, 3, 4, 5)
        assertEquals(1080, pick(24.0, 2f))
    }

    @Test fun theOnlyRungUnderANewCeilingMayStillBeTemporarilyExcluded() {
        line(20_000_000)
        selection.excludeTrack(5, 10_000)
        ceilings.limit(group).tracks = intArrayOf(5)
        assertEquals(144, pick(5.0))
    }

    @Test fun aLowerCeilingCanStillAbandonTheHigherChunkInFlight() {
        line(600_000)
        val lower = RungSelection(group, intArrayOf(2, 3, 4, 5), C.SELECTION_REASON_UNKNOWN, meter, RungSelection.Line(throughput), ImmutableList.of())
        assertTrue(lower.shouldCancelChunkLoad(0, segment(), emptyList()))
    }

    @Test fun liveWaitsForItsEdgeWithoutCancellingItAsADeadVodChunk() {
        line(600_000)
        selection.updateSelectedTrack(0, 0, 2_000_000, emptyList(), emptyArray())
        assertFalse(selection.shouldCancelChunkLoad(0, segment(), emptyList()))
    }

    @Test fun aSilentFirstSegmentGetsOneFreshConnection() {
        fun cancel(chunk: MediaChunk) = selection.shouldCancelChunkLoad(0, chunk, emptyList())
        fun waitForReply() {
            now += 1_500
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1_500))
        }

        val first = segment()
        throughput.opening()
        assertFalse(cancel(first))
        waitForReply()
        assertTrue(cancel(first))
        throughput.opened(1_500, answered = false)
        val retry = segment()
        throughput.opening()
        assertFalse(cancel(retry))
        waitForReply()
        assertFalse(cancel(retry))
    }

    @Test fun aGoodLineOpensOnTheTopRung() {
        line(20_000_000)
        assertEquals(1080, pick(0.0))
    }

    @Test fun aRememberedEstimateOpensLower() {
        estimate = 9_000_000
        assertEquals(720, pick(0.0))
    }

    @Test fun aRememberedRateAtSpeedBudgetsAWholeSegment() {
        estimate = 12_000_000
        assertEquals(480, pick(0.0, speed = 1.35f))
        assertEquals(5_000_000L, selection.openingLeadUs(1.35f, separate = false))
        assertEquals(0L, selection.openingLeadUs(1f, separate = false))
        hold = true
        assertEquals(0L, selection.openingLeadUs(1.35f, separate = false))
    }

    @Test fun aSingleFastSampleCannotReleaseAPartialColdSegment() {
        estimate = 12_000_000
        pick(0.0, speed = 2f)
        line(40_000_000, 300)
        assertEquals(5_000_000L, selection.openingLeadUs(2f, separate = false))
        assertEquals(10_000_000L, selection.openingLeadUs(1.7f, separate = true))
        assertEquals(15_000_000L, selection.openingLeadUs(2f, separate = true))
    }

    @Test fun aFileCanCoverAnotherResolveWhileFastDeliveryStillStartsEarly() {
        ceilings.limit(group).tracks = intArrayOf(1, 2, 3, 4, 5)
        line(12_000_000)
        assertEquals(720, pick(0.0, speed = 2f))
        assertEquals(10_000_000L, selection.openingLeadUs(2f, separate = true))
        assertEquals(5_000_000L, selection.openingLeadUs(2f, separate = false))
        line(40_000_000, 10_000)
        assertEquals(0L, selection.openingLeadUs(2f, separate = true))
    }

    @Test fun aShortBurstMustCarryAWholeUpgradeBeforeTheBufferRunsOut() {
        estimate = 9_000_000
        assertEquals(720, pick(0.0))
        line(8_000_000)
        assertEquals(720, pick(3.2))
        assertEquals(1080, pick(4.0))
    }

    @Test fun aPickedHeightOpensOnItsRungWhereTheLineIsRememberedToCarryIt() {
        hold = true
        estimate = 12_000_000
        assertEquals(1080, pick(0.0))
    }

    @Test fun aNearlyEmptyQueueUsesTheLatestDropEvenWhenThePreviousChunkFinished() {
        hold = true
        line(12_000_000)
        assertEquals(1080, pick(5.0, speed = 2f))
        line(300_000, 800)
        assertEquals(144, pick(1.0, speed = 2f))
        assertTrue(selection.recovering())
    }

    @Test fun aFastManualHlsStartNeedsRoomForAnOverlappingSegment() {
        ceilings.limit(group).tracks = intArrayOf(1, 2, 3, 4, 5)
        line(12_000_000)
        assertFalse(selection.needsLead(2f))
        hold = true
        assertEquals(720, pick(0.0, speed = 2f))
        assertFalse(selection.needsLead(1f))
        assertTrue(selection.needsLead(2f))
        line(40_000_000, 10_000)
        assertFalse(selection.needsLead(2f))
    }

    @Test fun anOrdinaryStepDownAtSpeedKeepsLoadingForOutages() {
        line(8_000_000)
        assertEquals(1080, pick(8.0))
        selection.onPlaybackSpeed(2f)
        selection.updateSelectedTrack(0, 16_000_000, C.TIME_UNSET, listOf(segment()), emptyArray())
        assertEquals(720, selection.selectedFormat.height)
        assertFalse(selection.recovering())
    }

    @Test fun twiceTheSpeedNeedsTwiceTheLine() {
        line(8_000_000)
        assertEquals(1080, pick(0.0))
        assertEquals(720, pick(0.0, speed = 2f))
    }

    @Test fun aDistantServerAtSpeedLeavesLittleTimeForTheSegment() {
        line(5_000_000)
        assertEquals(720, pick(8.0))
        throughput.opening()
        now += 800
        throughput.opened(800, answered = true)
        assertEquals(720, pick(8.0))
        assertEquals(360, pick(8.0, speed = 3f))
        assertEquals("and with little in hand, less still", 240, pick(1.0, speed = 3f))
    }

    @Test fun autoKeepsAMarginAPickedHeightDoesNot() {
        line(5_000_000)
        assertEquals(720, pick(8.0))
        hold = true
        assertEquals(1080, pick(8.0))
    }

    @Test fun aPickedHeightRidesADipOnItsBuffer() {
        hold = true
        line(20_000_000)
        assertEquals(1080, pick(15.0))
        line(600_000, 10_000)
        assertEquals("twelve seconds in hand", 1080, pick(12.0))
        assertEquals("three: lower, rather than wait", 360, pick(3.0))
    }

    @Test fun andComesBackWithTheLineNotTheBuffer() {
        hold = true
        line(20_000_000)
        pick(15.0)
        line(600_000, 10_000)
        pick(3.0)
        assertEquals("a full buffer of the lower rung isn't the line carrying the picked one", 360, pick(15.0))
        assertEquals(360, pick(21.0))
        line(20_000_000, 20_000)
        assertEquals(1080, pick(15.0))
    }
}
