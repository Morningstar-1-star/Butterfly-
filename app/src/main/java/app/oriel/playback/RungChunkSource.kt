package app.oriel.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.chunk.BaseMediaChunkIterator
import androidx.media3.exoplayer.source.chunk.Chunk
import androidx.media3.exoplayer.source.chunk.ChunkExtractor
import androidx.media3.exoplayer.source.chunk.ChunkHolder
import androidx.media3.exoplayer.source.chunk.ChunkSource
import androidx.media3.exoplayer.source.chunk.ContainerMediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.ForwardingTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ChunkIndex

/**
 * Hands the player a [Ladder]'s segments one at a time, each from the rung [selection] picks for it,
 * as Media3's DASH source does for a manifest. A rung that isn't ready is kept out of the pick, and
 * the ones the line is likely to need are asked for ahead ([Rungs.escape], [Rungs.worth]).
 *
 * Playback thread only.
 */
@OptIn(UnstableApi::class)
internal class RungChunkSource(
    private val ladder: Ladder,
    private var selection: ExoTrackSelection,
    private val dataSource: DataSource,
    private val meter: BandwidthMeter,
    private val retryAfter: (Long) -> Unit,
) : ChunkSource {
    private val extractors = arrayOfNulls<ChunkExtractor>(ladder.rungs.size)
    private var lookedAt = -LOOK_MS
    private var speed = 1f
    private var awaitingUpgrade = false

    // MergingMediaPeriod wraps the selection to map formats back to the video track group.
    private val policy: RungSelection?
        get() {
            var pick = selection
            while (pick is ForwardingTrackSelection) pick = pick.wrappedInstance
            return pick as? RungSelection
        }

    init {
        extractors[0] = ladder.opening.openingExtractor
        ladder.opening.openingExtractor = null
    }

    fun select(selection: ExoTrackSelection) {
        this.selection = selection
        lookedAt = -LOOK_MS
    }

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long {
        val index = ladder.opening.index ?: return positionUs
        val i = index.getChunkIndex(positionUs)
        val first = index.timesUs[i]
        val second = if (first < positionUs && i < index.length - 1) index.timesUs[i + 1] else first
        return seekParameters.resolveSeekPositionUs(positionUs, first, second)
    }

    override fun maybeThrowError() = Unit

    override fun getPreferredQueueSize(playbackPositionUs: Long, queue: List<MediaChunk>): Int {
        if (selection.length() < 2) return queue.size
        if (SystemClock.elapsedRealtime() - lookedAt >= LOOK_MS) look(null)
        return selection.evaluateQueueSize(playbackPositionUs, queue)
    }

    override fun shouldCancelLoad(playbackPositionUs: Long, loadingChunk: Chunk, queue: List<MediaChunk>): Boolean {
        look(loadingChunk)
        return selection.shouldCancelChunkLoad(playbackPositionUs, loadingChunk, queue)
    }

    /** Keeps what isn't ready out of the pick for a moment more, and asks for what the line now calls for. */
    private fun look(loading: Chunk?) {
        val now = SystemClock.elapsedRealtime()
        if (loading != null && now - lookedAt < LOOK_MS) return
        lookedAt = now
        policy?.refreshFiles(ladder)
        prepareFit()
    }

    private fun prepareFit() {
        awaitingUpgrade = false
        val index = ladder.opening.index ?: return
        val share = RungSelection.transferShare(index.durationUs / index.length, speed, ladder.throughput.latencyMs() ?: 0, thin = false)
        val available = (meter.bitrateEstimate * share / speed).toLong()
        val candidates = picked().filter(ladder::compatible)
        val top = candidates.firstOrNull() ?: return
        val carries = policy?.fileBudget(available, top.format.bitrate) ?: (available * RungSelection.FRACTION).toLong()
        val fit = Rungs.worth(candidates, carries, ladder::ready) ?: return
        // On mobile, prepare a replacement only after measuring the line or when no allowed file is ready.
        val upgrade = fit.height > ladder.opening.height
        val measureFirst = upgrade || !ladder.speculative
        if (measureFirst && !ladder.throughput.proven() && candidates.any(ladder::ready)) return
        ladder.warm(fit)
        awaitingUpgrade = upgrade && SystemClock.elapsedRealtime() - fit.askedAt < UPGRADE_MS
    }

    /** The rungs the pick is made among, highest first: a ceiling leaves some out. */
    private fun picked(): List<Rung> = (0 until selection.length())
        .filter { policy?.allowed(it) != false }
        .map { ladder.rungs[selection.getIndexInTrackGroup(it)] }.sortedByDescending { it.height }

    override fun getNextChunk(loadingInfo: LoadingInfo, loadPositionUs: Long, queue: List<MediaChunk>, out: ChunkHolder) {
        speed = loadingInfo.playbackSpeed
        if (loadPositionUs >= ladder.durationUs) {
            out.endOfStream = true
            return
        }
        val previous = queue.lastOrNull()
        look(null)
        // A fast line can queue a minute at the opening height while the higher file resolves.
        val aheadUs = loadPositionUs - loadingInfo.playbackPositionUs
        if (awaitingUpgrade && canWaitForUpgrade(loadingInfo, aheadUs)) return retryAfter(LOOK_MS)
        val iterators = iterators(previous, loadPositionUs)
        selection.updateSelectedTrack(loadingInfo.playbackPositionUs, aheadUs, C.TIME_UNSET, queue, iterators)
        val at = selection.selectedIndexInTrackGroup
        val rung = ladder.rungs[at]
        ladder.warm(rung)
        val extractor = extractors[at]
        val index = rung.index
        if (extractor == null || index == null) {
            out.chunk = RungHead(
                dataSource, rung, rung.uri, rung.headBytes, rung.format, selection.selectionReason, selection.selectionData,
                upgrade = rung.height > ladder.opening.height,
            )
            return
        }
        // Only where every rung is left out does the pick land on one that cuts elsewhere: the segment under the cut, then.
        val i = next(index, previous, rung, loadPositionUs) ?: index.getChunkIndex(previous?.endTimeUs ?: loadPositionUs)
        if (i >= index.length) {
            out.endOfStream = true
            return
        }
        // A second segment is asked for by a video being watched, not one only made ready. On a line
        // not yet measured the first may already be too much for it.
        if (ladder.speculative && (previous != null || !ladder.throughput.proven())) Rungs.escape(picked().filter(ladder::compatible), rung, speed)?.let(ladder::warm)
        val startUs = index.timesUs[i]
        out.chunk = ContainerMediaChunk(
            dataSource, rung.segment(index, i), rung.format, selection.selectionReason, selection.selectionData,
            startUs, startUs + index.durationsUs[i], C.TIME_UNSET, C.TIME_UNSET, i.toLong(), 1, 0, extractor,
        )
    }

    private fun canWaitForUpgrade(info: LoadingInfo, aheadUs: Long): Boolean {
        if (info.rebufferedSince(SystemClock.elapsedRealtime() - UPGRADE_MS)) return false
        val lead = if (info.playbackPositionUs == 0L) policy?.openingLeadUs(speed, separate = true) else null
        return aheadUs >= maxOf((Rungs.FILE_LEAD_US * speed).toLong(), lead ?: 0L)
    }

    private fun iterators(previous: MediaChunk?, loadPositionUs: Long) =
        Array(selection.length()) { i ->
            val rung = ladder.rungs[selection.getIndexInTrackGroup(i)]
            val index = rung.index ?: return@Array MediaChunkIterator.EMPTY
            val from = next(index, previous, rung, loadPositionUs)
            // A rung that cuts its segments elsewhere can't be stepped to here; [Rescue] still reaches it, by starting over on it.
            if (from == null) selection.excludeTrack(i, MISALIGNED_MS)
            from?.let { Segments(rung, index, it) } ?: MediaChunkIterator.EMPTY
        }

    private fun next(index: ChunkIndex, previous: MediaChunk?, rung: Rung, loadPositionUs: Long): Int? = when {
        previous == null -> if (loadPositionUs >= index.durationUs) index.length else index.getChunkIndex(loadPositionUs)
        previous.trackFormat === rung.format -> previous.nextChunkIndex.toInt()
        else -> Rungs.segmentAfter(index, previous.endTimeUs)
    }

    override fun onChunkLoadCompleted(chunk: Chunk) {
        if (chunk !is RungHead) return
        val rung = chunk.rung ?: return
        val extractor = chunk.takeExtractor()
        if (extractor != null) {
            extractors[ladder.rungs.indexOf(rung)] = extractor
            rung.index = extractor.chunkIndex
        } else if (chunk.short) {
            rung.headBytes = minOf(rung.headBytes * 4, Rungs.MOST_HEAD_BYTES)
        }
    }

    /** A rung that can't be had (no stream at that height after all, no index in it, a file that's gone) is left out, and the others play on. */
    override fun onChunkLoadError(chunk: Chunk, cancelable: Boolean, loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo, loadErrorHandlingPolicy: LoadErrorHandlingPolicy): Boolean {
        if (loadErrorInfo.exception is NoIndexIOException && chunk is RungHead) chunk.rung?.let(ladder::reject)
        val own = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.any {
            it is NoIndexIOException || it is StreamResolveIOException || it is UnplayableIOException ||
                it is HttpDataSource.InvalidResponseCodeException && it.responseCode in GONE_HTTP
        }
        if (!cancelable || !own || chunk.trackFormat === ladder.opening.format) return false
        val i = selection.indexOf(chunk.trackFormat)
        return i >= 0 && selection.excludeTrack(i, BROKEN_MS)
    }

    override fun release() {
        extractors.forEach { it?.release() }
    }

    private class Segments(private val rung: Rung, private val index: ChunkIndex, from: Int) : BaseMediaChunkIterator(from.toLong(), index.length - 1L) {
        override fun getDataSpec(): DataSpec = rung.segment(index, currentIndex.toInt())
        override fun getChunkStartTimeUs(): Long = index.timesUs[currentIndex.toInt()]
        override fun getChunkEndTimeUs(): Long = chunkStartTimeUs + index.durationsUs[currentIndex.toInt()]
    }

    private companion object {
        const val LOOK_MS = 250L
        const val UPGRADE_MS = 10_000L
        const val MISALIGNED_MS = 1_000L
        const val BROKEN_MS = 60L * 60_000
        /** Not 403: a refused address is the whole video's to recover ([PlaybackService]). */
        val GONE_HTTP = setOf(404, 410, 416)
    }
}
