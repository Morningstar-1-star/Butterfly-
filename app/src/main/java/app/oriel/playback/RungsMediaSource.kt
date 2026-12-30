package app.oriel.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.SequenceableLoader
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.chunk.ChunkSampleStream
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.Loader
import androidx.media3.extractor.ChunkIndex
import java.io.IOException

/**
 * The picture of a fixed-quality item as a ladder of its own. googlevideo serves each height as one
 * file with an index of its segments in its opening, and every height cuts them at the same times,
 * so the player can take each segment from whichever height the line carries ([RungSelection]), as
 * it does on YouTube's HLS ladder, with no reload between them.
 *
 * It opens on [openingHeight], resolved with the sound. Other heights up to [ceiling] are each a resolve of
 * their own and join as they're made ready ([RungChunkSource]). A stream with no index in its
 * opening, or one read over SABR (a session a request, where this asks a segment at a time), plays as
 * [flat], the one file at one height.
 */
@OptIn(UnstableApi::class)
internal class RungsMediaSource(
    private val item: MediaItem,
    private val openingHeight: Int,
    private val dataSources: DataSource.Factory,
    private val streams: RungStreams,
    private val flat: MediaSource,
    private val errors: LoadErrorHandlingPolicy,
    private val speed: Float = 1f,
    private val ceiling: Int = openingHeight,
) : CompositeMediaSource<Unit>(), Loader.Callback<RungHead> {
    private val videoId = item.mediaId.substringBefore('#')
    private var loader: Loader? = null
    private var transfers: TransferListener? = null
    private var ladder: Ladder? = null
    private var headBytes = 0L

    override fun getMediaItem(): MediaItem = item

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        transfers = mediaTransferListener
        streams.acquire(videoId)
        loader = Loader("Rungs")
        headBytes = Rungs.HEAD_BYTES
        read()
    }

    private fun source(): DataSource = dataSources.createDataSource().also { source -> transfers?.let(source::addTransferListener) }

    private fun read() {
        val head = RungHead(source(), null, Rungs.uri(videoId, openingHeight), headBytes, Format.Builder().build(), speed = speed)
        loader?.startLoading(head, this, errors.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA_INITIALIZATION))
    }

    override fun onLoadCompleted(loadable: RungHead, elapsedRealtimeMs: Long, loadDurationMs: Long) {
        val index = loadable.index
        val picture = loadable.picture
        val extractor = loadable.takeExtractor()
        if (index != null && picture != null) {
            val made = ladder(index, picture)
            made.opening.headBytes = headBytes
            made.opening.openingExtractor = extractor
            ladder = made
            refreshSourceInfo(SinglePeriodTimeline(made.durationUs, true, false, false, null, item))
        } else if (loadable.short) {
            extractor?.release()
            headBytes = minOf(headBytes * 4, Rungs.MOST_HEAD_BYTES)
            read()
        } else {
            extractor?.release()
            prepareChildSource(Unit, flat)
        }
    }

    private fun ladder(index: ChunkIndex, picture: Format): Ladder {
        val bitrate = (index.sizes.sumOf { it.toLong() } * 8_000_000 / index.durationUs).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        val offer = streams.offer(videoId, openingHeight)
        val own = offer?.height?.takeIf { it > 0 } ?: openingHeight
        val opening = Rung(own, Rungs.openingFormat(picture, own, bitrate), Rungs.uri(videoId, openingHeight)).also { it.index = index }
        val limit = if (openingHeight < ceiling) ceiling else own
        val others = offer?.heights.orEmpty().filter { it in 1..limit && it != own }.sortedDescending().map { height ->
            // Each height is resolved on its own and may come in another codec: only the kind of picture is taken as known.
            val format = opening.format.buildUpon().setId(height.toString()).setAverageBitrate(Rungs.bitrate(bitrate, height, own))
                .setCodecs(null).setInitializationData(null).setColorInfo(null).setFrameRate(Format.NO_VALUE.toFloat())
            if (picture.width > 0 && picture.height > 0) format.setWidth(Rungs.scaledWidth(picture.width, own, height)).setHeight(picture.height * height / own)
            Rung(height, format.build(), Rungs.uri(videoId, height))
        }
        return Ladder(videoId, streams, listOf(opening) + others, index.durationUs)
    }

    override fun onLoadCanceled(loadable: RungHead, elapsedRealtimeMs: Long, loadDurationMs: Long, released: Boolean) {
        loadable.takeExtractor()?.release()
    }

    override fun onLoadError(loadable: RungHead, elapsedRealtimeMs: Long, loadDurationMs: Long, error: IOException, errorCount: Int): Loader.LoadErrorAction {
        if (error is NoIndexIOException) {
            prepareChildSource(Unit, flat)
            return Loader.DONT_RETRY
        }
        val load = LoadEventInfo(loadable.loadTaskId, loadable.dataSpec, loadable.uri, loadable.responseHeaders, elapsedRealtimeMs, loadDurationMs, loadable.bytesLoaded())
        val info = LoadErrorHandlingPolicy.LoadErrorInfo(load, MediaLoadData(C.DATA_TYPE_MEDIA_INITIALIZATION), error, errorCount)
        val delayMs = errors.getRetryDelayMsFor(info)
        return if (delayMs == C.TIME_UNSET) Loader.DONT_RETRY_FATAL else Loader.createRetryAction(false, delayMs)
    }

    override fun maybeThrowSourceInfoRefreshError() {
        loader?.maybeThrowError()
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(childSourceId: Unit, mediaSource: MediaSource, newTimeline: Timeline) = refreshSourceInfo(newTimeline)

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod {
        val ladder = ladder ?: return flat.createPeriod(id, allocator, startPositionUs)
        return RungsPeriod(ladder, ::source, bandwidthMeter, RungsPeriod.Parts(allocator, createEventDispatcher(id), createDrmEventDispatcher(id), errors))
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        if (mediaPeriod is RungsPeriod) mediaPeriod.release() else flat.releasePeriod(mediaPeriod)
    }

    override fun releaseSourceInternal() {
        super.releaseSourceInternal()
        loader?.release()
        loader = null
        ladder?.opening?.openingExtractor?.release()
        ladder = null
        streams.release(videoId)
    }
}

/** One track group, the ladder's, and one stream of it at a time. Playback thread only. */
@OptIn(UnstableApi::class)
internal class RungsPeriod(
    private val ladder: Ladder,
    private val dataSource: () -> DataSource,
    private val meter: BandwidthMeter,
    private val parts: Parts,
) : MediaPeriod, SequenceableLoader.Callback<ChunkSampleStream<RungChunkSource>> {
    class Parts(
        val allocator: Allocator,
        val events: MediaSourceEventListener.EventDispatcher,
        val drmEvents: DrmSessionEventListener.EventDispatcher,
        val errors: LoadErrorHandlingPolicy,
    )

    private val groups = TrackGroupArray(ladder.group)
    private var callback: MediaPeriod.Callback? = null
    private var stream: ChunkSampleStream<RungChunkSource>? = null
    private val handler = Handler(checkNotNull(Looper.myLooper()))
    private val retry = Runnable { callback?.onContinueLoadingRequested(this) }

    /** With no chunk to load, Media3 waits for the period to signal that the next one is available. */
    private fun retryAfter(ms: Long) {
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, ms)
    }

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        callback.onPrepared(this)
    }

    override fun maybeThrowPrepareError() = Unit

    override fun getTrackGroups(): TrackGroupArray = groups

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        for (i in selections.indices) {
            val selection = selections[i]
            if (streams[i] != null && selection == null) {
                if (streams[i] === stream) {
                    stream?.release()
                    stream = null
                }
                streams[i] = null
            }
            if (selection == null) continue
            val kept = stream
            if (kept != null && streams[i] === kept) {
                kept.chunkSource.select(selection)
                // A ceiling change invalidates the selection, but both sets use this period's single group.
                if (!mayRetainStreamFlags[i]) {
                    kept.seekToUs(positionUs)
                    streamResetFlags[i] = true
                }
            } else {
                // Its own data source: the stream let go above may still be closing its last read.
                kept?.release()
                val made = ChunkSampleStream(
                    C.TRACK_TYPE_VIDEO, null, null, RungChunkSource(ladder, selection, dataSource(), meter, ::retryAfter), this, parts.allocator, positionUs,
                    DrmSessionManager.DRM_UNSUPPORTED, parts.drmEvents, parts.errors, parts.events, false, C.TIME_UNSET, null,
                )
                stream = made
                streams[i] = made
                streamResetFlags[i] = true
            }
        }
        return positionUs
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        stream?.discardBuffer(positionUs, toKeyframe)
    }

    override fun readDiscontinuity(): Long = C.TIME_UNSET

    override fun seekToUs(positionUs: Long): Long {
        stream?.seekToUs(positionUs)
        return positionUs
    }

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        stream?.getAdjustedSeekPositionUs(positionUs, seekParameters) ?: positionUs

    override fun getBufferedPositionUs(): Long = stream?.bufferedPositionUs ?: C.TIME_END_OF_SOURCE

    override fun getNextLoadPositionUs(): Long = stream?.nextLoadPositionUs ?: C.TIME_END_OF_SOURCE

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = stream?.continueLoading(loadingInfo) ?: false

    override fun isLoading(): Boolean = stream?.isLoading ?: false

    override fun reevaluateBuffer(positionUs: Long) {
        stream?.reevaluateBuffer(positionUs)
    }

    override fun onContinueLoadingRequested(source: ChunkSampleStream<RungChunkSource>) {
        callback?.onContinueLoadingRequested(this)
    }

    fun release() {
        handler.removeCallbacks(retry)
        stream?.release()
        stream = null
        callback = null
    }
}
