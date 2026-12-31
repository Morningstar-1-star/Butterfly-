package app.oriel.playback

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.common.MimeTypes
import app.oriel.util.VideoCaps
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

/**
 * How Auto picks a rung, shared by the main player and Shorts.
 *
 * Media3's defaults start every session on a guess from the country (often 360p-720p on a
 * fast line). Here the first pick comes from what this network actually measured last time
 * (kept per Wi-Fi and per mobile), and [RungSelection] takes it from there, for a height picked by
 * hand too: that plays the same ladder, held at its rung. One meter serves
 * both players, so a Short's measurement helps the next video and the other way round.
 */
@UnstableApi
class Abr(context: Context, val throughput: Throughput = Throughput()) {
    private val prefs = context.getSharedPreferences("abr", Context.MODE_PRIVATE)

    /** Whether the main player holds a height picked by hand ([RungSelection]); [QueueController] says. */
    @Volatile var hold = false
    @Volatile internal var pickedAtMs = C.TIME_UNSET

    private val finished: DefaultBandwidthMeter = DefaultBandwidthMeter.Builder(context).apply {
        val wifi = prefs.getLong(KEY_WIFI, DEFAULT_WIFI)
        val cell = prefs.getLong(KEY_CELL, DEFAULT_CELL)
        for (t in WIFI_TYPES) setInitialBitrateEstimate(t, wifi)
        for (t in CELL_TYPES) setInitialBitrateEstimate(t, cell)
        // A switch between Wi-Fi and mobile starts from that network's own estimate.
        setResetOnNetworkTypeChange(true)
    }.build()

    /**
     * What every pick goes by: what the line is carrying ([throughput]), which knows of a collapse
     * while Media3's meter still waits for a transfer to end, and that meter's remembered estimate
     * until a second of this network has been seen. [RungSelection] budgets latency itself, so
     * the meter leaves time to first byte unset to keep Media3 from subtracting it twice.
     */
    val meter: BandwidthMeter = object : BandwidthMeter {
        override fun getBitrateEstimate(): Long = throughput.steady() ?: finished.bitrateEstimate
        override fun getTransferListener(): TransferListener? = finished.transferListener
        override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) = finished.addEventListener(eventHandler, eventListener)
        override fun removeEventListener(eventListener: BandwidthMeter.EventListener) = finished.removeEventListener(eventListener)
    }

    /** [upstream], the network under any cache, with its waits counted by [throughput]. */
    fun measured(upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory { MeasuredDataSource(upstream.createDataSource(), throughput) }

    /**
     * Media3 adapts within one codec, and given H.264 and VP9 ladders that both stop at the
     * screen's height it takes H.264, which has more rungs. Where VP9 decodes in hardware it's
     * asked for first ([VideoCaps.hardwareVp9]). Above 1080p the ladder is VP9 alone, so a 1440p
     * or 4K screen gets it either way.
     */
    fun trackSelector(context: Context, preferVp9: Boolean = VideoCaps.hardwareVp9(), hold: () -> Boolean = { false }): DefaultTrackSelector {
        val ceilings = Ceilings()
        return CeilingTrackSelector(context, ceilings, selectionFactory(hold, ceilings)).apply {
            if (preferVp9) setParameters(buildUponParameters().setPreferredVideoMimeTypes(MimeTypes.VIDEO_VP9, MimeTypes.VIDEO_H264))
        }
    }

    private fun selectionFactory(hold: () -> Boolean, ceilings: Ceilings): ExoTrackSelection.Factory {
        val vod = RungSelection.Factory(RungSelection.Line(throughput, { pickedAtMs }, ceilings, hold))
        val live = AdaptiveTrackSelection.Factory()
        return ExoTrackSelection.Factory { definitions, meter, id, timeline ->
            // The first live chunk has no known distance from the live edge yet.
            val i = timeline.getIndexOfPeriod(id.periodUid)
            val item = if (i == C.INDEX_UNSET) null else timeline.getWindow(timeline.getPeriod(i, Timeline.Period()).windowIndex, Timeline.Window()).mediaItem
            if (MediaItems.kind(item) == MediaItems.KIND_HLS) live.createTrackSelections(definitions, meter, id, timeline)
            else vod.createTrackSelections(definitions.map { ceilings.expand(it) }.toTypedArray(), meter, id, timeline)
        }
    }

    /** Remembers this network's measured bandwidth for the next session's first pick. */
    fun save(metered: Boolean) {
        val estimate = meter.bitrateEstimate
        if (estimate <= 0) return
        // A little under what was measured: a first pick that stalls costs more than one a rung low.
        prefs.edit().putLong(if (metered) KEY_CELL else KEY_WIFI, (estimate * 0.85).toLong().coerceIn(MIN, MAX)).apply()
    }

    companion object {
        private const val KEY_WIFI = "wifi"
        private const val KEY_CELL = "cell"
        private const val DEFAULT_WIFI = 6_000_000L
        private const val DEFAULT_CELL = 2_500_000L
        private const val MIN = 200_000L
        private const val MAX = 80_000_000L
        private val WIFI_TYPES = intArrayOf(C.NETWORK_TYPE_WIFI, C.NETWORK_TYPE_ETHERNET, C.NETWORK_TYPE_OTHER, C.NETWORK_TYPE_UNKNOWN)
        private val CELL_TYPES = intArrayOf(C.NETWORK_TYPE_5G_SA, C.NETWORK_TYPE_5G_NSA, C.NETWORK_TYPE_4G, C.NETWORK_TYPE_3G, C.NETWORK_TYPE_2G, C.NETWORK_TYPE_CELLULAR_UNKNOWN)

        /**
         * Starts on 1.5 s (less when [quick] or delivery is fast), resumes after a stall as [Refill] says, buffers a minute
         * and a half ahead bounded by bytes too (1440p+ heap), keeps 15 s behind for skip-back.
         */
        fun loadControl(quick: () -> Boolean = { false }): LoadControl = QuickStart(quick)
    }
}

private const val START_MS = 300
private const val START_US = START_MS * 1_000L

/**
 * On demand, [Opening] can also recognise a fast line while the first segment loads.
 * After running dry it waits for what [Refill] asks. A live stream doesn't: it would fall behind.
 */
@UnstableApi
private class QuickStart(private val quick: () -> Boolean) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    15_000, 15_000, 45_000, 45_000, START_MS, START_MS, 650, 650, C.LENGTH_UNSET, false, false, 10_000, true,
) {
    private val refill = Refill()
    private val opening = Opening()
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    private var video: RungSelection? = null
    private var indexed = false
    private var targetBytes = Int.MAX_VALUE

    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<out ExoTrackSelection?>) {
        super.onTracksSelected(parameters, trackGroups, trackSelections)
        if (parameters.playerId == PlayerId.PRELOAD) return
        targetBytes = calculateTargetBufferBytes(parameters, trackSelections)
        video = trackSelections.firstOrNull { it?.trackGroup?.type == C.TRACK_TYPE_VIDEO } as? RungSelection
        indexed = trackSelections.any { it != null && it.trackGroup.type == C.TRACK_TYPE_VIDEO && it.length() > 1 }
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (!super.shouldContinueLoading(parameters)) return false
        if (parameters.rebuffering || parameters.playerId == PlayerId.PRELOAD) return true
        // Leave room to climb back instead of fetching the rest of a short video at the fallback height.
        return parameters.bufferedDurationUs < 7_000_000L * parameters.playbackSpeed || video?.recovering() != true
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val enough = super.shouldStartPlayback(parameters)
        if (parameters.targetLiveOffsetUs != C.TIME_UNSET) return enough
        val item = item(parameters)
        if (MediaItems.kind(item) == MediaItems.KIND_HLS) return parameters.bufferedDurationUs >= START_US || enough
        if (!parameters.rebuffering) return start(parameters, enough, item)
        if (getAllocator(parameters.playerId).totalBytesAllocated >= targetBytes) return true
        val need = refill.needUs(parameters.lastRebufferRealtimeMs, SystemClock.elapsedRealtime(), parameters.bufferedDurationUs, parameters.playbackSpeed)
        // In media time, and never more than the buffer may hold at any speed.
        return parameters.bufferedDurationUs >= minOf((need * parameters.playbackSpeed).toLong(), MOST_US)
    }

    private fun start(parameters: LoadControl.Parameters, enough: Boolean, item: MediaItem?): Boolean {
        val speed = parameters.playbackSpeed
        val bufferedUs = parameters.bufferedDurationUs
        // Media3 can also start below its time threshold when the allocator is full.
        if (enough && bufferedUs < START_US * speed) return true
        val canStart = enough || bufferedUs >= 500_000 * speed && quick()
        val kind = MediaItems.kind(item)
        val separate = when (kind) {
            MediaItems.KIND_AV -> indexed
            MediaItems.KIND_ABR -> false
            else -> return canStart
        }
        // A replacement is a new period to Media3. A single burst can start it and immediately run dry again.
        if (video?.recovering() == true && MediaItems.restarted(item)) return enough
        val overlap = kind == MediaItems.KIND_ABR && video?.needsLead(speed) == true
        val leadUs = if (parameters.playbackPositionUs == 0L) video?.openingLeadUs(speed, separate) ?: 0L else 0L
        return opening.ready(parameters.mediaPeriodId, SystemClock.elapsedRealtime(), bufferedUs, speed, canStart, separate, overlap, leadUs)
    }

    private fun item(parameters: LoadControl.Parameters): MediaItem? {
        val timeline = parameters.timeline
        val index = timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid)
        if (index == C.INDEX_UNSET) return null
        return timeline.getWindow(timeline.getPeriod(index, period).windowIndex, window).mediaItem
    }

    private companion object {
        const val MOST_US = 30_000_000L
    }
}

/**
 * Once the renderer enters a segment it cannot switch out. On a marginal line give the first
 * file time to finish a segment or a smaller one to become available.
 */
internal class Opening {
    private var item: Any? = null
    private var sinceMs = 0L
    private var sinceUs = 0L
    private var lastUs = 0L
    private var started = false
    private var passedAtMs = 0L
    private var sampledAtMs = 0L
    private var sampledUs = 0L
    private var trickling = false

    fun ready(id: Any, nowMs: Long, bufferedUs: Long, speed: Float, canStart: Boolean, separate: Boolean = true, overlap: Boolean = false, leadUs: Long = 0): Boolean {
        val discontinuity = bufferedUs < lastUs || lastUs == 0L
        if (started || id != item || discontinuity) {
            item = id
            sinceMs = nowMs
            sinceUs = bufferedUs
            passedAtMs = 0L
            trickling = false
        }
        lastUs = bufferedUs
        val ready = if (overlap) {
            bufferedUs >= START_US * speed && (bufferedUs >= OVERLAP_US * speed || nowMs - sinceMs >= OVERLAP_MS)
        } else {
            decide(nowMs, bufferedUs, speed, canStart, separate)
        }
        started = ready && (bufferedUs >= leadUs || nowMs - sinceMs >= LEAD_WAIT_MS)
        return started
    }

    private fun decide(nowMs: Long, bufferedUs: Long, speed: Float, canStart: Boolean, separate: Boolean): Boolean {
        val elapsedMs = nowMs - sinceMs
        val pace = (bufferedUs - sinceUs) / (elapsedMs.coerceAtLeast(1) * 1_000 * speed)
        val short = SEGMENT_US <= RESERVE_US * speed
        if (!canStart) return early(elapsedMs, bufferedUs / speed, pace, short)
        if (!separate || elapsedMs == 0L || pace >= HEADROOM) return true
        if (short && pace >= 1f) return true
        // A quick page response doesn't justify starting the fallback timer on a slow file.
        if (bufferedUs < START_US * speed) return false
        return waitForFile(nowMs, bufferedUs, speed, pace)
    }

    private fun early(elapsedMs: Long, playoutUs: Float, pace: Float, short: Boolean): Boolean {
        if (elapsedMs < OBSERVE_MS) return false
        if (pace >= HEADROOM) return playoutUs >= EARLY_US
        return short && pace >= MARGIN && playoutUs >= SHORT_US
    }

    private fun waitForFile(nowMs: Long, bufferedUs: Long, speed: Float, pace: Float): Boolean {
        if (bufferedUs >= maxOf(SEGMENT_US, (RESERVE_US * speed).toLong())) return true
        if (passedAtMs == 0L) {
            passedAtMs = nowMs
            sampledAtMs = nowMs
            sampledUs = bufferedUs
        }
        val hasLead = nowMs - sinceMs >= STABLE_MS && bufferedUs >= RESERVE_US * speed
        if (catchingUp(nowMs, bufferedUs, speed, hasLead)) return true
        // A burst can leave most of the first segment stranded just as the wait expires.
        val partial = bufferedUs < SEGMENT_US && trickling
        return nowMs - passedAtMs >= if (pace >= 1f || partial) SEGMENT_WAIT_MS else PATIENCE_MS
    }

    /** The opening burst can hide a slowdown in the average for the whole file. */
    private fun catchingUp(nowMs: Long, bufferedUs: Long, speed: Float, hasLead: Boolean): Boolean {
        val windowMs = nowMs - sampledAtMs
        if (windowMs < SAMPLE_MS) return false
        val gainedUs = bufferedUs - sampledUs
        sampledAtMs = nowMs
        sampledUs = bufferedUs
        val playoutUs = windowMs * 1_000 * speed
        trickling = gainedUs < playoutUs * TRICKLE
        return gainedUs >= playoutUs * (if (hasLead) 1f else HEADROOM)
    }

    private companion object {
        const val LEAD_WAIT_MS = 900L
        const val OVERLAP_MS = 500L
        const val OVERLAP_US = 1_500_000L
        const val OBSERVE_MS = 80L
        const val EARLY_US = 400_000L
        const val SHORT_US = 500_000L
        const val MARGIN = 1.05f
        const val TRICKLE = 0.1f
        const val SAMPLE_MS = 500L
        const val HEADROOM = 1.5f
        const val SEGMENT_US = 3_000_000L
        const val STABLE_MS = 2_000L
        const val SEGMENT_WAIT_MS = 1_000L
        const val RESERVE_US = 1_500_000L
        const val PATIENCE_MS = 800L
    }
}

/**
 * How much must be in hand, as it plays, to go on after running dry. Over a line that keeps running
 * dry, going on with little only stutters, so it's more each time within [MEMORY_MS] of the last.
 * Once video arrives well faster than it plays (a lower rung was taken, the line came back) that
 * wait buys nothing, and [QUICK_US] is enough.
 */
internal class Refill {
    private var at = C.TIME_UNSET
    private var count = 0
    /** Where the buffer stood at the start of the stretch being watched, and what the last stretch showed. */
    private var sinceMs = 0L
    private var sinceUs = 0L
    private var fast = false
    private var sustained = 0
    private var sampledSpeed = 1f

    /** [stalledAtMs] is when the stall being waited out began; [bufferedUs] of video is in hand at [nowMs]. */
    fun needUs(stalledAtMs: Long, nowMs: Long = stalledAtMs, bufferedUs: Long = 0, speed: Float = 1f): Long {
        val newStall = stalledAtMs != at
        if (newStall) {
            count = if (at != C.TIME_UNSET && stalledAtMs - at < MEMORY_MS) count + 1 else 1
            at = stalledAtMs
        }
        if (newStall || sampledSpeed != speed || bufferedUs < sinceUs) {
            sampledSpeed = speed
            sustained = 0
            sinceMs = nowMs
            sinceUs = bufferedUs
            fast = false
        }
        val watchedMs = nowMs - sinceMs
        if (watchedMs >= WATCH_MS) {
            val pace = (bufferedUs - sinceUs) / (watchedMs * 1_000 * speed)
            fast = pace >= FAST
            sustained = if (pace >= SUSTAINABLE) sustained + 1 else 0
            sinceMs = nowMs
            sinceUs = bufferedUs
        }
        if (fast) return QUICK_US
        if (sustained >= 2) return RECOVERED_US
        return NEED_US[(count - 1).coerceIn(0, NEED_US.lastIndex)]
    }

    private companion object {
        const val MEMORY_MS = 90_000L
        const val WATCH_MS = 700L
        /** Arriving this many times faster than it plays. */
        const val FAST = 2
        const val SUSTAINABLE = 1.25f
        const val RECOVERED_US = 1_500_000L
        const val QUICK_US = 1_000_000L
        val NEED_US = longArrayOf(750_000, 2_000_000, 4_000_000)
    }
}
