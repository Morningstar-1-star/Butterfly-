package app.oriel.playback

import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.chunk.BundledChunkExtractor
import androidx.media3.exoplayer.source.chunk.Chunk
import androidx.media3.exoplayer.source.chunk.ChunkExtractor
import androidx.media3.extractor.ChunkIndex
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.EOFException
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What [RungsMediaSource] asks about a video's fixed-quality streams. Each height is a resolve of
 * its own ([StreamDataSources] answers from the resolver), so only the one a video opens on is
 * there to begin with, and the others are asked for as they're likely to be needed.
 */
interface RungStreams {
    /** [height] is the stream's own, of the one resolved for a ceiling; [heights] every one the video comes in. */
    class Offer(val height: Int, val heights: List<Int>)

    /** What the video comes in, once the stream for [top] is resolved. */
    fun offer(videoId: String, top: Int): Offer?

    /** Whether [height]'s stream can be read at once: resolved, and past its address's first seconds of refusals. */
    fun ready(videoId: String, height: Int): Boolean

    val throughput: Throughput
    val speculative: Boolean get() = true
    fun coldAuto(videoId: String, top: Int): Boolean = false

    fun openingHeight(videoId: String, top: Int, speed: Float, restarting: Boolean = false): Int {
        val opening = Rungs.OPENING_HEIGHT
        if (top <= opening || !speculative) return top
        // A restart needs the index and sound again, even when a lower segment is ready.
        val smaller = if (restarting) offer(videoId, opening) != null && compatible(videoId, opening) else speed > 1f && !throughput.proven()
        return if (smaller && coldAuto(videoId, top)) opening else top
    }

    fun acquire(videoId: String) = Unit
    fun release(videoId: String) = Unit
    fun videoBitrate(videoId: String, height: Int): Int? = null
    fun incompatible(videoId: String, height: Int) = Unit
    fun compatible(videoId: String, height: Int) = true

    /** Overlap the two addresses' warm-up on a cold start, before the first index arrives. */
    fun warmOpening(videoId: String, top: Int, speed: Float) {
        if (!speculative || throughput.proven()) return
        val offer = offer(videoId, top) ?: return
        val escape = Rungs.escapeHeight(offer.heights, offer.height, speed) ?: return
        if (!ready(videoId, escape)) warm(videoId, escape, Rungs.HEAD_BYTES)
    }

    /** Gets [height] ready in the background, its first [headBytes] fetched. */
    fun warm(videoId: String, height: Int, headBytes: Long)
}

/** This stream has no index of its segments in its opening: it plays as one file, at one height. */
internal open class NoIndexIOException(message: String = "No segment index") : IOException(message)

internal class CodecMismatchIOException(val height: Int) : NoIndexIOException("Incompatible video codec")

/** One height of a video's fixed-quality streams: a file read a segment at a time, by its own index. */
@OptIn(UnstableApi::class)
internal class Rung(val height: Int, val format: Format, val uri: Uri) {
    var index: ChunkIndex? = null
    var openingExtractor: ChunkExtractor? = null
    var headBytes = Rungs.HEAD_BYTES
    var askedAt = -Rungs.ASK_AGAIN_MS

    fun segment(index: ChunkIndex, i: Int): DataSpec = DataSpec.Builder().setUri(uri).setPosition(index.offsets[i]).setLength(index.sizes[i].toLong()).build()
}

/** The first rung opened with the sound. The others may be above or below it. */
@OptIn(UnstableApi::class)
internal class Ladder(private val videoId: String, private val streams: RungStreams, val rungs: List<Rung>, val durationUs: Long) {
    val group = rungs.map { it.format }.toTypedArray().let(::TrackGroup)
    val opening: Rung get() = rungs.first()

    fun ready(rung: Rung): Boolean = rung === opening || streams.ready(videoId, rung.height)

    val throughput get() = streams.throughput
    val speculative get() = streams.speculative
    fun compatible(rung: Rung) = rung === opening || streams.compatible(videoId, rung.height)
    fun reject(rung: Rung) = streams.incompatible(videoId, rung.height)

    fun warm(rung: Rung) {
        val now = SystemClock.elapsedRealtime()
        if (ready(rung) || now - rung.askedAt < Rungs.ASK_AGAIN_MS) return
        rung.askedAt = now
        streams.warm(videoId, rung.height, Rungs.headBytes(durationUs))
    }
}

@OptIn(UnstableApi::class)
internal object Rungs {
    class OpeningIndex(val speed: Float)
    object AlternateIndex

    const val OPENING_HEIGHT = 480
    const val FILE_LEAD_US = 5_500_000L
    const val HEAD_BYTES = 48L * 1024
    const val MOST_HEAD_BYTES = 4L * 1024 * 1024
    const val ASK_AGAIN_MS = 30_000L
    /** Rungs cut their segments at the same times, give or take a frame's rounding. */
    private const val ALIGN_US = 50_000L

    /** Leave time for the lower file to resolve and its index to arrive before the first switch. */
    fun openingLeadUs(segmentUs: Long, speed: Float): Long {
        val segments = ceil(FILE_LEAD_US * speed / segmentUs).toLong()
        return segments.coerceAtLeast(2) * segmentUs
    }

    private val LONG_EDGES = intArrayOf(256, 426, 640, 854, 1280, 1920, 2560, 3840)

    /** Both dimensions of the opening may be rounded by one pixel, including on cropped videos. */
    fun scaledWidth(width: Int, own: Int, height: Int): Int {
        val scaled = width.toLong() * height
        val edge = LONG_EDGES.firstOrNull { kotlin.math.abs(scaled - it.toLong() * own) <= it + height }
        return edge ?: ((scaled + own) / (2L * own)).toInt().coerceAtLeast(1) * 2
    }

    // A peak from the opening file's btrt would override every estimated average.
    fun openingFormat(picture: Format, height: Int, bitrate: Int): Format =
        picture.buildUpon().setId(height.toString()).setPeakBitrate(Format.NO_VALUE).setAverageBitrate(bitrate).build()

    /** The extractor queues the real format at the boundary, even when the ladder assumed another codec. */
    fun canQueue(expected: Format, actual: Format?, upgrade: Boolean = false, supported: (Format) -> Boolean = ::hardwareDecoder): Boolean {
        val mime = actual?.sampleMimeType ?: return false
        if (mime == expected.sampleMimeType) return true
        val higher = upgrade && (mime == MimeTypes.VIDEO_VP9 || mime == MimeTypes.VIDEO_AV1)
        if (actual.drmInitData != null || mime != MimeTypes.VIDEO_H264 && !higher) return false
        return actual.width > 0 && actual.height > 0 && supported(actual)
    }

    private fun hardwareDecoder(actual: Format): Boolean = try {
        val format = MediaFormatUtil.createMediaFormatFromFormat(actual)
        CodecSpecificDataUtil.getMediaCodecProfileAndLevel(actual)?.let {
            if (!it.isSupportableByMediaCodec) return false
            format.setInteger(MediaFormat.KEY_PROFILE, it.profile)
            format.setInteger(MediaFormat.KEY_LEVEL, it.level)
        }
        MediaCodecUtil.getDecoderInfos(requireNotNull(actual.sampleMimeType), false, false).any {
            it.hardwareAccelerated && it.capabilities?.isFormatSupported(format) == true
        }
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        false
    }

    fun uri(videoId: String, height: Int): Uri = "oriel://video/$videoId?h=$height".toUri()

    /** Enough of a stream's opening to hold its index: a dozen bytes a segment in MP4, about twenty in WebM. */
    fun headBytes(durationUs: Long): Long = HEAD_BYTES + durationUs.coerceAtLeast(0) / 1_000_000 * 6

    /** About what [height] takes where [knownHeight] takes [knownBps], until it's resolved: a stream's bitrate goes a little under its area. */
    fun bitrate(knownBps: Int, height: Int, knownHeight: Int): Int = (knownBps * (height.toDouble() / knownHeight).pow(1.75)).toInt().coerceAtLeast(1)

    /**
     * The segment of [index] that starts where one on another rung ended, at [endUs]; [ChunkIndex.length]
     * past the last, and null where this rung cuts elsewhere: taking it there would repeat or skip picture.
     */
    fun segmentAfter(index: ChunkIndex, endUs: Long): Int? {
        if (endUs >= index.durationUs - ALIGN_US) return index.length
        val i = index.getChunkIndex(endUs + ALIGN_US)
        return i.takeIf { kotlin.math.abs(index.timesUs[i] - endUs) <= ALIGN_US }
    }

    /** Whether [index] is one a player can read segments by: WebM without a length or duration gives sizes and times that aren't. */
    fun usable(index: ChunkIndex): Boolean = index.length > 0 && index.durationUs > 0 && index.sizes.all { it > 0 } && index.durationsUs.all { it > 0 }

    /** Keep the emergency stream's bytes per second roughly constant as playback speeds up. */
    fun escapeHeight(heights: List<Int>, playing: Int, speed: Float): Int? {
        val lower = heights.filter { it in 1 until playing }
        val limit = playing / (4 * sqrt(speed.coerceAtLeast(1f)))
        return lower.filter { it <= limit }.maxOrNull() ?: lower.minOrNull()
    }

    fun escape(rungs: List<Rung>, playing: Rung, speed: Float = 1f): Rung? {
        val height = escapeHeight(rungs.map { it.height }, playing.height, speed)
        return rungs.firstOrNull { it.height == height }
    }

    /**
     * The rung worth getting ready when the line carries [carriesBps]: the highest it carries, unless
     * one already [ready] is within a step of it. Always prepare the ceiling when it fits.
     */
    fun worth(rungs: List<Rung>, carriesBps: Long, ready: (Rung) -> Boolean): Rung? {
        val fit = rungs.firstOrNull { it.format.bitrate <= carriesBps } ?: rungs.last()
        if (ready(fit)) return null
        if (fit === rungs.first()) return fit
        val best = rungs.firstOrNull { it.format.bitrate <= carriesBps && ready(it) } ?: return fit
        return fit.takeIf { it.height * 5 > best.height * 7 }
    }
}

/**
 * Reads a rung's opening until its format and segment index are known, and no further. [extractor]
 * is then ready for the rung's segments; [short] says the opening asked for ended before the index did.
 */
@OptIn(UnstableApi::class)
internal class RungHead(
    source: DataSource,
    val rung: Rung?,
    uri: Uri,
    private val bytes: Long,
    format: Format,
    reason: Int = C.SELECTION_REASON_UNKNOWN,
    data: Any? = null,
    speed: Float = 1f,
    private val upgrade: Boolean = false,
) : Chunk(
    source, DataSpec.Builder().setUri(uri).setLength(bytes).setCustomData(if (rung == null) Rungs.OpeningIndex(speed) else Rungs.AlternateIndex).build(),
    C.DATA_TYPE_MEDIA_INITIALIZATION, format, reason, data, C.TIME_UNSET, C.TIME_UNSET, null,
) {
    @Volatile private var canceled = false
    @Volatile var extractor: ChunkExtractor? = null
        private set
    @Volatile var short = false
        private set

    val index: ChunkIndex? get() = extractor?.chunkIndex
    val picture: Format? get() = extractor?.sampleFormats?.firstOrNull { MimeTypes.isVideo(it.sampleMimeType) }

    @Synchronized fun takeExtractor(): ChunkExtractor? = extractor.also { extractor = null }

    override fun cancelLoad() {
        canceled = true
        takeExtractor()?.release()
    }

    override fun load() {
        try {
            val input = DefaultExtractorInput(dataSource, 0, dataSource.open(dataSpec))
            if (dataSource.uri?.scheme == "sabr") throw NoIndexIOException()
            val reading = BundledChunkExtractor(container(input), C.TRACK_TYPE_VIDEO, trackFormat)
            var transferred = false
            try {
                if (parse(reading, input)) synchronized(this) {
                    if (!canceled) {
                        extractor = reading
                        transferred = true
                    }
                }
            } finally {
                if (!transferred) reading.release()
            }
        } finally {
            DataSourceUtil.closeQuietly(dataSource)
        }
    }

    private fun parse(reading: ChunkExtractor, input: DefaultExtractorInput): Boolean {
        reading.init({ _, _ -> Tripwire }, C.TIME_UNSET, C.TIME_UNSET)
        fun known() = reading.chunkIndex != null && reading.sampleFormats != null
        val media = read(reading, input, ::known)
        when {
            canceled -> Unit
            known() -> {
                if (reading.chunkIndex?.let(Rungs::usable) != true) throw NoIndexIOException()
                val actual = reading.sampleFormats?.firstOrNull { MimeTypes.isVideo(it.sampleMimeType) }
                if (rung != null && !Rungs.canQueue(trackFormat, actual, upgrade)) throw CodecMismatchIOException(rung.height)
                return true
            }
            // Nothing more to ask for: the index isn't there, or the file ended before what was asked.
            media || bytes >= Rungs.MOST_HEAD_BYTES || dataSource.bytesRead < bytes -> throw NoIndexIOException()
            else -> short = true
        }
        return false
    }

    private fun container(input: DefaultExtractorInput): Extractor {
        val magic = ByteArray(EBML.size)
        input.peekFully(magic, 0, magic.size)
        input.resetPeekPosition()
        if (magic.contentEquals(EBML)) {
            return MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES or MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA)
        }
        if (!fragmented(input)) throw NoIndexIOException()
        return FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA)
    }

    /** Reads until [known], or what was asked for runs out; true where the picture began first. */
    private fun read(reading: ChunkExtractor, input: DefaultExtractorInput, known: () -> Boolean): Boolean {
        try {
            do {
                val more = !canceled && !known() && reading.read(input)
            } while (more)
        } catch (_: EOFException) {
            return false
        } catch (_: MediaReached) {
            return true
        }
        return false
    }

    /**
     * Whether an MP4's boxes, as far as this opening shows them, are a fragmented file's: a small `moov`,
     * then its index. One with the picture in a single `mdat` has neither, and its extractor would ask
     * for all of it before saying so.
     */
    private fun fragmented(input: DefaultExtractorInput): Boolean {
        val header = ParsableByteArray(BOX_HEADER)
        try {
            while (true) {
                input.peekFully(header.data, 0, BOX_HEADER)
                header.position = 0
                val size = header.readUnsignedInt()
                val type = header.readString(4, Charsets.ISO_8859_1)
                when {
                    type == "sidx" -> return true
                    type == "mdat" || type == "moof" || size < BOX_HEADER -> return false
                    type == "moov" && size > MOST_MOOV_BYTES -> return false
                    size > Rungs.MOST_HEAD_BYTES -> return false
                }
                input.advancePeekPosition((size - BOX_HEADER).toInt())
            }
        } catch (_: EOFException) {
            return true
        } finally {
            input.resetPeekPosition()
        }
    }

    /** The index comes before the first of the picture or not at all. */
    private class MediaReached : IOException()

    private object Tripwire : TrackOutput {
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = throw MediaReached()
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = throw MediaReached()
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
    }

    private companion object {
        val EBML = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
        const val BOX_HEADER = 8
        /** A fragmented file's `moov` describes no samples and is a few kilobytes; one that lists them all runs to megabytes. */
        const val MOST_MOOV_BYTES = 256L * 1024
    }
}
