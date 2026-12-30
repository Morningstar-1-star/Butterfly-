package app.oriel.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.chunk.Chunk
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.google.common.collect.ImmutableList
import java.lang.ref.WeakReference

/**
 * Auto's pick of a rung, with what Media3's own leaves out:
 *
 * - seconds in hand are counted as they play, so at 2× ten seconds of video is five;
 * - with plenty in hand it goes by the line's average, and with less by the lower of that and the
 *   last few seconds ([Throughput]);
 * - with little in hand (the start, a seek, after running dry) what the player starts on must also
 *   arrive within that little, so the picture opens on the highest rung that comes at once, lower
 *   while the estimate is only a remembered one;
 * - a segment that won't arrive before it's needed is given up for a lower one ([Abandon]). Media3
 *   never cancels a transfer, and one begun on a fast line and caught by a slow one otherwise
 *   holds everything up until it ends;
 * - a height picked by hand ([Line.hold]) is the ladder's top rung here, and is kept wherever the
 *   line carries it with nothing to spare, and through a dip while ten seconds are in hand. It gives
 *   way only to a wait, and comes back when the line carries it again, not when the buffer has
 *   refilled: that would flap between the two.
 */
@OptIn(UnstableApi::class)
internal class RungSelection(
    group: TrackGroup,
    tracks: IntArray,
    type: Int,
    private val meter: BandwidthMeter,
    line: Line,
    checkpoints: ImmutableList<AdaptationCheckpoint>,
) : AdaptiveTrackSelection(
    group, tracks, type, meter, RISE_MS.toLong(), HOLD_MS.toLong(), RETAIN_MS.toLong(), DEFAULT_MAX_WIDTH_TO_DISCARD, DEFAULT_MAX_HEIGHT_TO_DISCARD, FRACTION,
    DEFAULT_BUFFERED_FRACTION_TO_LIVE_EDGE_FOR_QUALITY_INCREASE, checkpoints, Clock.DEFAULT,
) {
    private val throughput = line.throughput
    private val limit = line.ceilings.limit(group)
    private val pendingFiles = BooleanArray(tracks.size)
    private val hold = line.hold
    private val pickedAtMs = line.pickedAtMs
    private var applied = C.TIME_UNSET
    private var loweredUntil = 0L
    private var speed = 1f
    private var openingUs = USUAL_SEGMENT_US
    private var coldStart = false
    private var live = false
    /** The picked height's rung while a pick is made under [hold], and whether the buffer can carry it through a dip. */
    private var held: Format? = null
    private var riding = false
    /** The transfer last given up; and, where the line was why, where its segment starts and its rung's bitrate: not asked for at that rung again. */
    private var gaveUp: WeakReference<Chunk>? = null
    private var gaveUpAtUs = C.TIME_UNSET
    private var gaveUpStartUs = C.TIME_UNSET
    private var retriedAtUs = C.TIME_UNSET
    /** The transfer whose bytes are being watched, how many it had, and when that last changed. */
    private var watched: WeakReference<Chunk>? = null
    private var watchedBytes = 0L
    private var movedAt = 0L
    private var firstAt = 0L
    private var firstBytes = 0L
    private var atRiskSince = C.TIME_UNSET
    private var gaveUpBitrate = 0
    private var under = Int.MAX_VALUE
    /** While a pick is made with little in hand: how soon its segment must arrive, and how long that segment is. */
    private var withinUs = C.TIME_UNSET
    private var segmentUs = C.TIME_UNSET
    /** While a pick is made with enough in hand to ride out a dip. */
    private var comfortable = false

    /** A manual target can use the full line once buffered, so its file must be available by then. */
    fun fileBudget(available: Long, target: Int): Long =
        if (hold() && target <= available) available else (available * FRACTION).toLong()

    fun allowed(index: Int) = limit.tracks?.contains(getIndexInTrackGroup(index)) != false

    /** File readiness can change before a timed exclusion expires. Keep it separate from load errors. */
    fun refreshFiles(ladder: Ladder) {
        for (i in pendingFiles.indices) {
            val rung = ladder.rungs[getIndexInTrackGroup(i)]
            pendingFiles[i] = !ladder.ready(rung) || !ladder.compatible(rung)
        }
        // A new ceiling can leave no ready file. Let the selector request one and wait for it.
        if (pendingFiles.indices.none { allowed(it) && !pendingFiles[it] }) pendingFiles.fill(false)
    }

    private fun excluded(index: Int, nowMs: Long) = pendingFiles[index] || super.isTrackExcluded(index, nowMs)

    override fun isTrackExcluded(index: Int, nowMs: Long): Boolean {
        if (!allowed(index)) return true
        if (!excluded(index, nowMs)) return false
        // A lower ceiling may leave only temporarily excluded tracks. Keep the lowest available.
        return (0 until length()).any { allowed(it) && (it > index || !excluded(it, nowMs)) }
    }

    fun recovering() = !live && selectedIndex > 0 && (throughput.doubting() || SystemClock.elapsedRealtime() < loweredUntil)

    /** Once playback enters the first segment it can only be replaced by restarting the item. */
    fun openingLeadUs(speed: Float, separate: Boolean): Long {
        if (live || speed <= 1f || hold()) return 0
        if (selectedIndex == length() - 1) return 0
        if (coldStart && separate && selectedFormat.height in 1..Rungs.OPENING_HEIGHT) return Rungs.openingLeadUs(openingUs, speed)
        val rate = throughput.steady() ?: 0L
        if (rate >= selectedFormat.bitrate * maxOf(7f, speed * 3)) return if (coldStart) openingUs else 0
        return if (separate && (coldStart || rate >= selectedFormat.bitrate * 4L)) 2 * openingUs else openingUs
    }

    /** At speed an HLS switch may have to fetch the preceding segment too. */
    fun needsLead(speed: Float): Boolean {
        if (!hold() || speed < 2f) return false
        val rate = throughput.steady() ?: return true
        return rate * FRACTION < selectedFormat.bitrate * speed * 3
    }

    override fun onPlaybackSpeed(playbackSpeed: Float) {
        super.onPlaybackSpeed(playbackSpeed)
        speed = playbackSpeed
    }

    override fun updateSelectedTrack(
        playbackPositionUs: Long,
        bufferedDurationUs: Long,
        availableDurationUs: Long,
        queue: List<MediaChunk>,
        mediaChunkIterators: Array<out MediaChunkIterator>,
    ) {
        live = availableDurationUs != C.TIME_UNSET
        if (live) {
            super.updateSelectedTrack(playbackPositionUs, bufferedDurationUs, availableDurationUs, queue, mediaChunkIterators)
            return
        }
        val inHandUs = (bufferedDurationUs / speed).toLong()
        segmentUs = segmentUs(queue, mediaChunkIterators)
        withinUs = if (inHandUs < THIN_US) maxOf(inHandUs, QUICK_US) else C.TIME_UNSET
        if (withinUs != C.TIME_UNSET) checkForDrop()
        comfortable = inHandUs >= HOLD_MS * 1_000L && !throughput.doubting()
        // Just after a segment was given up, plenty in hand is no reason to ask for the same rung again.
        val counted = if (throughput.doubting()) minOf(inHandUs, HOLD_MS * 1_000L - 1) else inHandUs
        val top = if (hold()) (0 until length()).firstOrNull { !isTrackExcluded(it, SystemClock.elapsedRealtime()) } else null
        held = top?.let(::getFormat)
        under = if ((queue.lastOrNull { it.isLoadCompleted }?.endTimeUs ?: NOTHING_US) == gaveUpAtUs) gaveUpBitrate else Int.MAX_VALUE
        riding = top == selectedIndex && inHandUs >= RIDE_US && !throughput.doubting()
        val previous = selectedIndex
        try {
            super.updateSelectedTrack(playbackPositionUs, counted, availableDurationUs, queue, mediaChunkIterators)
            rememberOpening(queue, mediaChunkIterators)
            if (selectedIndex > previous && !allowed(previous)) loweredUntil = SystemClock.elapsedRealtime() + Throughput.DOUBT_MS
        } finally {
            withinUs = C.TIME_UNSET
            comfortable = false
            held = null
            under = Int.MAX_VALUE
        }
    }

    private fun rememberOpening(queue: List<MediaChunk>, iterators: Array<out MediaChunkIterator>) {
        if (queue.isNotEmpty()) return
        coldStart = !throughput.proven()
        openingUs = segmentUs(queue, iterators).takeIf { it > 0 } ?: USUAL_SEGMENT_US
    }

    private fun checkForDrop() {
        if (throughput.doubting()) return
        val recent = throughput.lately(NOW_MS) ?: return
        if (recent > 0 && recent * 4 < meter.bitrateEstimate) throughput.doubt(recent)
    }

    private fun segmentUs(queue: List<MediaChunk>, iterators: Array<out MediaChunkIterator>): Long =
        queue.lastOrNull()?.let { it.endTimeUs - it.startTimeUs } ?: iterators.getOrNull(selectedIndex)?.let { next ->
            next.reset()
            if (next.next()) (next.chunkEndTimeUs - next.chunkStartTimeUs).also { next.reset() } else null
        } ?: USUAL_SEGMENT_US

    override fun canSelectFormat(format: Format, trackBitrate: Int, effectiveBitrate: Long): Boolean {
        if (live) return super.canSelectFormat(format, trackBitrate, effectiveBitrate)
        if (trackBitrate >= under) return false
        val picked = format === held
        if (picked && riding) return true
        // Before anything has been measured here the estimate is another day's, or another network's:
        // gone by in full only for a height the person asked for.
        val trust = if (picked || throughput.proven()) 1.0 else UNPROVEN
        val thin = withinUs != C.TIME_UNSET
        val keeping = trackBitrate <= selectedFormat.bitrate
        val allowed = allowed(effectiveBitrate, thin, keeping) * trust
        // A height picked by hand needs no margin once a few seconds are in hand: the buffer is the margin.
        if (trackBitrate > if (picked && !thin) allowed / FRACTION else allowed) return false
        return !thin || startsInTime(trackBitrate, trust, keeping)
    }

    /** The bitrate the line keeps up with, of [effectiveBitrate] as Media3 has it from the estimate. */
    private fun allowed(effectiveBitrate: Long, thin: Boolean, keeping: Boolean): Double {
        val estimate = meter.bitrateEstimate
        // With plenty in hand the line's average is what counts, not its last dip: the buffer rides that out.
        val calm = throughput.calm()?.takeIf { keeping && comfortable && estimate > 0 }
        // Each segment waits for its answer before a byte of it comes: on a distant server, at speed, that's
        // much of the time it has. With little in hand another rung's playlist may have to be asked for first.
        val reach = transferShare(segmentUs, speed, throughput.latencyMs() ?: 0, thin)
        return (if (calm != null) effectiveBitrate * (calm.toDouble() / estimate) else effectiveBitrate.toDouble()) * reach
    }

    private fun startsInTime(trackBitrate: Int, trust: Double, keeping: Boolean): Boolean {
        if (segmentUs <= 0) return true
        // At speed a remembered rate must cover a whole opening segment, including the playlist wait.
        val cold = speed > 1f && trust < 1.0
        val startUs = if (keeping && !cold) minOf(segmentUs, (START_US * speed).toLong()) else segmentUs
        val budgetUs = if (cold) maxOf(withinUs, COLD_US) else withinUs
        val transferUs = budgetUs - (throughput.latencyMs() ?: 0) * 1_000
        return trackBitrate.toDouble() * startUs <= meter.bitrateEstimate * FRACTION * trust * maxOf(transferUs, withinUs / 4)
    }

    override fun evaluateQueueSize(playbackPositionUs: Long, queue: List<MediaChunk>): Int {
        if (live || !hold() || queue.isEmpty()) return super.evaluateQueueSize(playbackPositionUs, queue)
        val picked = pickedAtMs()
        if (picked == applied || SystemClock.elapsedRealtime() - picked > RISE_MS) return queue.size
        val top = (0 until length()).firstOrNull(::allowed)?.let(::getFormat) ?: return queue.size
        val steady = throughput.steady() ?: return queue.size
        if (throughput.doubting() || isTrackExcluded(indexOf(top), SystemClock.elapsedRealtime()) || steady * FRACTION < top.bitrate * speed) return queue.size
        // Keep enough to fetch the replacement even when the user's pick is above 720p.
        val from = queue.indexOfFirst { it.startTimeUs - playbackPositionUs >= RIDE_US * speed && it.trackFormat.bitrate < top.bitrate }
        applied = picked
        return if (from >= 0) from else queue.size
    }

    override fun shouldCancelChunkLoad(playbackPositionUs: Long, loadingChunk: Chunk, queue: List<MediaChunk>): Boolean {
        if (live || loadingChunk !is MediaChunk) return false
        // Asked again until the transfer has stopped: the answer stands.
        if (loadingChunk === gaveUp?.get()) return true
        val bitrate = loadingChunk.trackFormat.bitrate
        // Even the very first connection can die before there's a bitrate to measure.
        val lately = throughput.lately() ?: 0L
        val slackUs = ((loadingChunk.startTimeUs - playbackPositionUs).coerceAtLeast(0) / speed).toLong()
        // What the line does this moment counts as much: the last two seconds still hold some of what it did before.
        val now = minOf(throughput.lately(NOW_MS) ?: lately, lately)
        val silentMs = silentMs(loadingChunk)
        val pace = transferRate(slackUs)
        // The meter counts an unfinished gap as slow delivery even before the next burst arrives.
        val limit = pace ?: Long.MAX_VALUE
        val paused = pace?.takeIf { silentMs >= Abandon.PAUSE_MS }
        val rate = paused ?: minOf(expectedRate(slackUs, lately, now), limit)
        // A rung left out for now is no rung to give this one up for.
        val open = alternatives(bitrate) ?: return false
        val segment = segment(loadingChunk, slackUs)
        if (!Abandon.should(open, segment, rate, silentMs, pace != null)) return false
        // A connection gone dead says nothing of the line: the same rung is asked for again, on another.
        if (Abandon.dead(slackUs, silentMs)) {
            retriedAtUs = loadingChunk.startTimeUs
        } else {
            val recent = paused ?: minOf(now, limit)
            if (keepTransfer(loadingChunk, segment, open.last(), recent)) return false
            gaveUpAtUs = queue.lastOrNull { it.isLoadCompleted }?.endTimeUs ?: NOTHING_US
            gaveUpStartUs = loadingChunk.startTimeUs
            gaveUpBitrate = bitrate
            recent.takeIf { it > 0 }?.let(throughput::doubt)
        }
        gaveUp = WeakReference(loadingChunk)
        return true
    }

    private fun keepTransfer(chunk: MediaChunk, segment: Abandon.Segment, lowestBitrate: Int, recentBps: Long): Boolean {
        // HLS can require the same segment again after a seek. Canceling it again loops without progress.
        if (gaveUpStartUs != C.TIME_UNSET && chunk.startTimeUs == gaveUpStartUs && chunk.trackFormat.bitrate >= gaveUpBitrate) return true
        val now = SystemClock.elapsedRealtime()
        if (atRiskSince == C.TIME_UNSET) atRiskSince = now
        return segment.canRideDip(lowestBitrate, recentBps, now - atRiskSince)
    }

    private fun expectedRate(slackUs: Long, lately: Long, now: Long) = when {
        slackUs >= RIDE_US -> maxOf(lately, (throughput.calm() ?: 0) / 2)
        slackUs < THIN_US && now * 4 < lately -> now
        else -> (lately + now) / 2
    }

    private fun segment(loading: MediaChunk, slackUs: Long): Abandon.Segment {
        val durationUs = loading.endTimeUs - loading.startTimeUs
        val bytes = loading.dataSpec.length.takeIf { it > 0 } ?: throughput.sizeOf(loading.dataSpec.uri.toString()) ?: 0
        // On a distant server another rung is two answers away: its index or playlist, then the segment.
        val againUs = maxOf(Abandon.AGAIN_US, (throughput.latencyMs() ?: 0) * 2_000)
        return Abandon.Segment(0, loading.bytesLoaded(), bytes, durationUs, slackUs, slackUs + (durationUs / speed).toLong(), againUs)
    }

    /** How long [loading] itself has gone without a byte: the line's own silence may be another transfer's (the sound, a rung being made ready). */
    private fun silentMs(loading: Chunk): Long {
        val now = SystemClock.elapsedRealtime()
        val bytes = loading.bytesLoaded()
        val changed = loading !== watched?.get()
        if (changed) atRiskSince = C.TIME_UNSET
        // Media3 can resume the same chunk on a fresh socket after timeout and backoff.
        val resumed = bytes != watchedBytes && now - movedAt >= Abandon.SILENT_LEAST_MS
        if (changed || watchedBytes == 0L || resumed) {
            firstAt = now
            firstBytes = bytes
        }
        if (changed || bytes != watchedBytes) {
            watched = WeakReference(loading)
            watchedBytes = bytes
            movedAt = now
        }
        val silence = now - movedAt
        // After one fresh connection, leave a slow reply to the socket timeout instead of canceling forever.
        if (loading.startTimeUs == retriedAtUs) return 0
        return Abandon.overdueMs(silence, bytes, throughput.latencyMs() ?: 0)
    }

    /** Count a gap only after bytes have arrived on both sides of it. */
    private fun transferRate(slackUs: Long): Long? {
        val elapsed = movedAt - firstAt
        if (elapsed < NOW_MS || slackUs >= THIN_US || hold()) return null
        return ((watchedBytes - firstBytes) * 8_000 / elapsed).takeIf { it > 0 }
    }

    override fun onDiscontinuity() {
        super.onDiscontinuity()
        retriedAtUs = C.TIME_UNSET
        gaveUpAtUs = C.TIME_UNSET
        gaveUpStartUs = C.TIME_UNSET
    }

    /** A ceiling change can leave the in-flight chunk above every track in the new selection. */
    private fun alternatives(bitrate: Int): IntArray? {
        if (bitrate <= 0) return null
        val now = SystemClock.elapsedRealtime()
        val lower = (0 until length()).filter { getFormat(it).bitrate in 1 until bitrate && !isTrackExcluded(it, now) }
        return IntArray(lower.size + 1) { if (it == 0) bitrate else getFormat(lower[it - 1]).bitrate }
    }

    /** What every pick goes by: the line, and whether a height picked by hand is to be held. */
    class Line(val throughput: Throughput, val pickedAtMs: () -> Long = { C.TIME_UNSET }, val ceilings: Ceilings = Ceilings(), val hold: () -> Boolean = { false })

    class Factory(private val line: Line) : AdaptiveTrackSelection.Factory(RISE_MS, HOLD_MS, RETAIN_MS, FRACTION) {
        override fun createAdaptiveTrackSelection(
            group: TrackGroup,
            tracks: IntArray,
            type: Int,
            bandwidthMeter: BandwidthMeter,
            adaptationCheckpoints: ImmutableList<AdaptationCheckpoint>,
        ): AdaptiveTrackSelection = RungSelection(group, tracks, type, bandwidthMeter, line, adaptationCheckpoints)
    }

    companion object {
        /** A higher rung once this much is in hand; Media3 waits for ten seconds. Under [THIN_US] it must still arrive in time. */
        private const val RISE_MS = 3_000
        /** With this much in hand a slower line doesn't lower the rung yet: the buffer rides it out, and [Abandon] watches. */
        private const val HOLD_MS = 20_000
        private const val RETAIN_MS = 20_000
        const val FRACTION = 0.8f
        private const val THIN_US = 5_000_000L
        /** With this much in hand a segment in flight is given time for the line to pick up again. */
        private const val RIDE_US = 10_000_000L
        /** How soon what the player starts on must arrive when nothing is in hand, and how much video that is ([Abr.loadControl]). */
        private const val QUICK_US = 1_500_000L
        private const val COLD_US = 1_800_000L
        private const val START_US = 1_500_000L
        private const val NOW_MS = 600L
        private const val LEAST_REACH = 0.25
        private const val UNPROVEN = 0.5
        /** Before a rung's playlist is here to say: asking for the wrong one costs a request for a playlist that's never used. */
        private const val USUAL_SEGMENT_US = 5_000_000L
        /** Where a segment given up had none before it, as no time is. */
        private const val NOTHING_US = Long.MIN_VALUE

        /** The share of a segment's playing time left for bytes after the server answers. */
        fun transferShare(segmentUs: Long, speed: Float, latencyMs: Long, thin: Boolean): Double {
            val waitUs = latencyMs * 1_000.0 * speed * if (thin) 2 else 1
            return if (segmentUs > 0) (1 - waitUs / segmentUs).coerceAtLeast(LEAST_REACH) else 1.0
        }
    }
}

/** Whether a segment in flight should be given up for a lower rung. */
internal object Abandon {
    /**
     * A segment in flight on rung [index], [bytes] long where the server said (0 otherwise: a rung's
     * bitrate is its peak, and takes most segments for larger than they are). [slackUs] is how long
     * until the playhead reaches it and [dueUs] until it leaves it, as it plays: a segment plays as it
     * arrives, so the second is when all of it must be here. [againUs] is what asking for another rung
     * costs before its first byte.
     */
    class Segment(val index: Int, val loadedBytes: Long, val bytes: Long, val durationUs: Long, val slackUs: Long, val dueUs: Long, val againUs: Long = AGAIN_US) {
        /** Recheck during the dip only while a full replacement fits before playback reaches this segment. */
        fun canRideDip(lowestBitrate: Int, recentBps: Long, elapsedMs: Long): Boolean {
            if (elapsedMs >= DIP_MS || recentBps <= 0 || slackUs <= durationUs) return false
            if (bytes <= 0 || loadedBytes < bytes / 8.0) return false
            return againUs + lowestBitrate * durationUs.toDouble() / recentBps + RESERVE_US < slackUs
        }
    }

    /**
     * @param bitrates every rung's, highest first
     * @param latelyBps what the line is taken to carry from here on
     * @param silentMs how long no byte has arrived
     */
    fun should(bitrates: IntArray, segment: Segment, latelyBps: Long, silentMs: Long, measured: Boolean = false): Boolean {
        val index = segment.index
        val segmentUs = segment.durationUs
        // A dead socket can resume a partial transfer at the same byte. A gap between measured bursts can still allow a switch.
        if (dead(segment.slackUs, silentMs)) return segment.loadedBytes == 0L && segment.dueUs < SILENT_DUE_US
        if (segment.loadedBytes > 0 && silentMs >= PAUSE_MS && !measured) return false
        if (index >= bitrates.lastIndex || latelyBps <= 0 || segmentUs <= 0) return false
        val leftUs = segment.remainingBits(bitrates[index]) / latelyBps * 1e6
        val progress = if (segment.bytes > 0) segment.loadedBytes.toDouble() / segment.bytes else 0.0
        val roomUs = segment.dueUs * (ROOM + progress * FINISH_MARGIN)
        if (leftUs <= roomUs + GRACE_US) return false
        fun wholeUs(rung: Int) = bitrates[rung] * (segmentUs / 1e6) / latelyBps * 1e6 + segment.againUs
        if (segment.canWait(progress, wholeUs(bitrates.lastIndex))) return false
        val lower = (index + 1..bitrates.lastIndex).firstOrNull { wholeUs(it) <= maxOf(roomUs, GRACE_US.toDouble()) } ?: bitrates.lastIndex
        // Starting over throws away what has arrived: only when it's clearly the sooner.
        return wholeUs(lower) < leftUs * SOONER
    }

    private fun Segment.remainingBits(bitrate: Int): Double {
        val loaded = loadedBytes * 8.0
        val total = if (bytes > 0) bytes * 8.0 else maxOf(bitrate * (durationUs / 1e6), loaded * 1.06)
        return total - loaded
    }

    /** A nearly complete segment can ride out a dip while the smallest replacement still fits. */
    private fun Segment.canWait(progress: Double, fallbackUs: Double): Boolean =
        progress >= MOSTLY_HERE && slackUs > againUs + RESERVE_US && fallbackUs < slackUs + (dueUs - slackUs) * ROOM

    /** The normal wait for a first byte isn't a silent socket. */
    fun overdueMs(silenceMs: Long, bytes: Long, latencyMs: Long): Long =
        if (bytes > 0) silenceMs else (silenceMs - latencyMs).coerceAtLeast(0)

    /** Whether a connection has gone dead: three seconds without a byte, or half the time until its segment is needed, down to one. */
    fun dead(slackUs: Long, silentMs: Long): Boolean = silentMs >= (slackUs / 2_000).coerceIn(SILENT_LEAST_MS, SILENT_MS)

    const val PAUSE_MS = 200L
    private const val DIP_MS = 3_000L
    private const val SILENT_MS = 3_000L
    const val SILENT_LEAST_MS = 1_000L
    private const val SILENT_DUE_US = 10_000_000L
    /** The share of the time it has that one segment may take: the rest stays in hand. */
    private const val ROOM = 0.6
    private const val FINISH_MARGIN = 0.3
    private const val MOSTLY_HERE = 0.75
    private const val RESERVE_US = 1_500_000L
    private const val GRACE_US = 500_000L
    /** What asking again costs before its first byte, at the least. */
    const val AGAIN_US = 400_000L
    private const val SOONER = 0.6
}
