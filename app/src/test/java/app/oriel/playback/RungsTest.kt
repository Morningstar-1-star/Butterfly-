package app.oriel.playback

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.extractor.ChunkIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.playback.lab.InventedMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class RungsTest {
    private val rung = InventedMedia.LADDER.first { it.height == 720 }

    private fun bytes(count: Int, segments: Int = 12): ByteArray = ByteArray(count).also { InventedMedia.file(rung, segments).read(0, it, count) }

    private fun head(bytes: ByteArray, asked: Long = bytes.size.toLong()) =
        RungHead(ByteArrayDataSource(bytes), null, Rungs.uri("invented", 720), asked, Format.Builder().build()).also { it.load() }

    @Test
    fun theOpeningOfAStreamGivesItsFormatAndSegments() {
        val head = head(bytes(Rungs.HEAD_BYTES.toInt()))
        val index = head.index!!
        assertEquals(12, index.length)
        assertEquals(InventedMedia.SEGMENT_MS * 1_000, index.durationsUs[0])
        assertEquals(rung.segmentBytes, index.sizes[3].toLong())
        assertEquals(index.offsets[0] + rung.segmentBytes, index.offsets[1])
        assertEquals(720, head.picture!!.height)
    }

    @Test
    fun onlyTheOpeningIndexTriggersBackupPreparation() {
        val bytes = bytes(Rungs.HEAD_BYTES.toInt())
        val first = head(bytes)
        assertTrue(first.dataSpec.customData is Rungs.OpeningIndex)
        val lower = Rung(360, Format.Builder().setHeight(360).build(), Rungs.uri("invented", 360))
        val next = RungHead(ByteArrayDataSource(bytes), lower, lower.uri, lower.headBytes, lower.format)
        assertSame(Rungs.AlternateIndex, next.dataSpec.customData)
        assertNull(lower.segment(first.index!!, 0).customData)
    }

    @Test fun aSmallerOpeningIsOnlyForColdAutoAtSpeedWithSpeculation() {
        val streams = object : RungStreams {
            override val throughput = Throughput()
            override var speculative = true
            var cold = true
            override fun coldAuto(videoId: String, top: Int) = cold
            var cached = false
            var rejected = false
            override fun offer(videoId: String, top: Int) = if (cached && top == 480) RungStreams.Offer(480, listOf(144, 480, 1080)) else null
            override fun compatible(videoId: String, height: Int) = !rejected
            override fun ready(videoId: String, height: Int) = false
            override fun warm(videoId: String, height: Int, headBytes: Long) = Unit
        }
        fun opening(top: Int = 1080, speed: Float = 2f) = streams.openingHeight("invented", top, speed)
        assertEquals(480, opening())
        assertEquals(480, opening(top = 720))
        assertEquals(360, opening(top = 360))
        assertEquals(1080, opening(speed = 1f))
        streams.cold = false
        assertEquals(1080, opening())
        streams.cold = true
        streams.speculative = false
        assertEquals(1080, opening())

        fun restart() = streams.openingHeight("invented", 1080, 2f, restarting = true)
        streams.speculative = true
        streams.throughput.begin()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        streams.throughput.end(400_000)
        assertTrue(streams.throughput.proven())
        assertEquals(1080, restart())
        streams.cached = true
        assertEquals(1080, opening())
        assertEquals(480, restart())
        streams.rejected = true
        assertEquals(1080, restart())
        streams.rejected = false
        streams.cold = false
        assertEquals(1080, restart())
    }

    @Test fun aPeakInTheFileCannotMaskTheRungsEstimatedRates() {
        val bytes = ByteArray(Rungs.HEAD_BYTES.toInt())
        InventedMedia.file(InventedMedia.Rung(720, 2_400_000, 6_000_000), 12).read(0, bytes, bytes.size)
        val picture = head(bytes).picture!!
        assertEquals(6_000_000, picture.peakBitrate)
        val opening = Rungs.openingFormat(picture, 720, 2_400_000)
        assertEquals(2_400_000, opening.bitrate)
        assertEquals(500_000, opening.buildUpon().setAverageBitrate(500_000).build().bitrate)
    }

    @Test fun anAvcFallbackRequiresHardwareSupportForTheActualFile() {
        val opening = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build()
        val avc = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(640).setHeight(360).build()
        assertTrue(Rungs.canQueue(opening, avc) { it === avc })
        assertFalse(Rungs.canQueue(opening, avc) { false })
        assertFalse(Rungs.canQueue(avc, opening) { true })
        assertFalse(Rungs.canQueue(opening, avc.buildUpon().setHeight(Format.NO_VALUE).build()) { true })
    }

    @Test fun roundedOpeningDimensionsStayWithinTheAdaptiveCeiling() {
        for (height in listOf(720, 1080, 1440, 2160)) {
            assertEquals((height * 16 + 8) / 9, Rungs.scaledWidth(854, 480, height))
        }
        assertEquals(1920, Rungs.scaledWidth(854, 426, 960))
        assertEquals(1920, Rungs.scaledWidth(854, 360, 810))
        assertEquals(1920, Rungs.scaledWidth(854, 362, 816))
        assertEquals(1920, Rungs.scaledWidth(854, 384, 864))
        assertEquals(1920, Rungs.scaledWidth(854, 462, 1040))
        assertEquals(960, Rungs.scaledWidth(640, 480, 720))
        assertEquals(1440, Rungs.scaledWidth(960, 480, 720))
    }

    @Test fun anAvcOpeningCanClimbToHardwareSupportedVp9OrAv1() {
        val avc = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        val vp9 = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).setWidth(1920).setHeight(1080).build()
        assertTrue(Rungs.canQueue(avc, vp9, upgrade = true) { it === vp9 })
        val av1 = vp9.buildUpon().setSampleMimeType(MimeTypes.VIDEO_AV1).build()
        assertTrue(Rungs.canQueue(avc, av1, upgrade = true) { it === av1 })
        assertFalse(Rungs.canQueue(avc, av1, upgrade = true) { false })
        assertFalse(Rungs.canQueue(avc, vp9, upgrade = true) { false })
        assertFalse(Rungs.canQueue(avc, vp9) { true })
        assertFalse(Rungs.canQueue(avc, vp9.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).build(), upgrade = true) { true })
    }

    @Test fun anUnsupportedCodecIsRejectedBeforeItsMediaEntersTheQueue() {
        val bytes = bytes(Rungs.HEAD_BYTES.toInt())
        val lower = Rung(360, Format.Builder().setSampleMimeType("video/avc").build(), Rungs.uri("invented", 360))
        val next = RungHead(ByteArrayDataSource(bytes), lower, lower.uri, lower.headBytes, lower.format)
        val mismatch = assertThrows(CodecMismatchIOException::class.java) { next.load() }
        assertEquals(360, mismatch.height)
        assertNull(next.extractor)
    }

    @Test fun anOversizedBoxCannotAllocateAnUnboundedPeekBuffer() {
        val malformed = java.nio.ByteBuffer.allocate(16).putInt(Int.MAX_VALUE).put("free".toByteArray()).array()
        assertThrows(NoIndexIOException::class.java) { head(malformed) }
    }

    @Test
    fun anOpeningCutShortOfItsIndexAsksForMore() {
        val head = head(bytes(700))
        assertNull(head.index)
        assertTrue(head.short)
    }

    @Test
    fun aStreamWithNoIndexBeforeItsPictureIsSaidSo() {
        val whole = bytes(Rungs.HEAD_BYTES.toInt())
        val sidx = (0..whole.size - 4).first { String(whole, it, 4, Charsets.ISO_8859_1) == "sidx" } - 4
        val size = java.nio.ByteBuffer.wrap(whole, sidx, 4).int
        val without = whole.copyOfRange(0, sidx) + whole.copyOfRange(sidx + size, whole.size)
        assertThrows(NoIndexIOException::class.java) { head(without) }
    }

    @Test
    fun aFileWithItsPictureInOnePieceIsSaidSoAtOnce() {
        fun box(type: String, size: Int) = java.nio.ByteBuffer.allocate(size).putInt(size).put(type.toByteArray()).array()
        val plain = box("ftyp", 24) + box("moov", 600) + box("mdat", 4_000)
        assertThrows(NoIndexIOException::class.java) { head(plain, asked = Rungs.HEAD_BYTES) }
    }

    @Test
    fun anIndexWithoutSizesOrTimesIsNoIndex() {
        assertTrue(Rungs.usable(index(3, 5_000_000)))
        assertTrue(!Rungs.usable(ChunkIndex(intArrayOf(1_000, -5), longArrayOf(0, 1_000), longArrayOf(5_000_000, 5_000_000), longArrayOf(0, 5_000_000))))
        assertTrue(!Rungs.usable(ChunkIndex(intArrayOf(1_000, 1_000), longArrayOf(0, 1_000), longArrayOf(5_000_000, -1), longArrayOf(0, 5_000_000))))
    }

    private fun index(segments: Int, segmentUs: Long) =
        ChunkIndex(IntArray(segments) { 1_000 }, LongArray(segments) { it * 1_000L }, LongArray(segments) { segmentUs }, LongArray(segments) { it * segmentUs })

    @Test
    fun aSwitchOfRungTakesTheSegmentThatFollows() {
        val index = index(4, 5_000_000)
        assertEquals(1, Rungs.segmentAfter(index, 5_000_000))
        // A frame's rounding either way is still the same cut.
        assertEquals(1, Rungs.segmentAfter(index, 4_990_000))
        assertEquals(1, Rungs.segmentAfter(index, 5_010_000))
        assertEquals(4, Rungs.segmentAfter(index, 20_000_000))
        // A rung that cuts elsewhere has no segment to take there.
        assertNull(Rungs.segmentAfter(index, 5_300_000))
    }

    private fun rungs(vararg heights: Int) = heights.map { Rung(it, Format.Builder().setAverageBitrate(Rungs.bitrate(8_000_000, it, 1440)).build(), Rungs.uri("invented", it)) }

    @Test
    fun aWayOutIsKeptReadyWellUnderWhatPlays() {
        val rungs = rungs(1440, 1080, 720, 480, 360, 240, 144)
        assertEquals(360, Rungs.escape(rungs, rungs[0])!!.height)
        assertEquals(240, Rungs.escape(rungs, rungs[1], 1f)!!.height)
        assertEquals(144, Rungs.escape(rungs, rungs[1], 2f)!!.height)
        assertEquals(144, Rungs.escape(rungs, rungs[0], 4f)!!.height)
        assertEquals(144, Rungs.escape(rungs, rungs[4])!!.height)
        assertNull(Rungs.escape(rungs, rungs.last()))
    }

    @Test
    fun aRungIsMadeReadyWhenTheLineCallsForItAndNoneNearItIs() {
        val rungs = rungs(1440, 1080, 720, 480, 360, 240, 144)
        val ready = setOf(rungs[0], rungs[4])
        assertSame(rungs[0], Rungs.worth(rungs, 20_000_000) { it.height == 1080 })
        // The line carries 720p: 360p is all that's ready under it.
        assertSame(rungs[2], Rungs.worth(rungs, 3_000_000, ready::contains))
        // It carries the top, which is ready.
        assertNull(Rungs.worth(rungs, 20_000_000, ready::contains))
        // It carries 480p: 360p, a step under, will do.
        assertNull(Rungs.worth(rungs, 1_300_000, ready::contains))
        // It carries nothing that's ready.
        assertSame(rungs[6], Rungs.worth(rungs, 150_000, ready::contains))
    }
}
