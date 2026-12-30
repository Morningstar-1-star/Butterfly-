package app.oriel.playback

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.TimeUnit
import java.io.IOException
import kotlin.math.pow
import okhttp3.OkHttpClient

/** A read timeout lets Media3 resume at the next byte even after a renderer has entered the segment. */
internal fun OkHttpClient.Builder.mediaClient(throughput: Throughput): OkHttpClient =
    readTimeout(5, TimeUnit.SECONDS).addInterceptor { chain ->
        val timeout = throughput.readTimeoutMs()
        val attempt = if (timeout != null) chain.withReadTimeout(timeout, TimeUnit.MILLISECONDS) else chain
        try {
            attempt.proceed(chain.request())
        } catch (e: java.net.SocketTimeoutException) {
            throughput.timedOut()
            throw e
        }
    }.build()

/**
 * What the line is carrying, counted only while a read waits on it (a request's wait for its
 * answer is [latencyMs], kept apart), so it can be asked in the middle of a transfer: Media3's
 * meter hears of one when it ends, which for a segment caught by a collapsing connection is far
 * too late. Shared by everything that plays ([Abr.throughput]).
 */
class Throughput(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var fullTimeoutUntil = 0L
    private val reads = HashMap<String, Long>()
    private val progress = object : LinkedHashMap<String, VideoRate>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VideoRate>?) = size > SIZES
    }
    private var waiting = 0
    /** Requests sent and not yet answered: silence, but not yet a transfer to time. */
    private var opening = 0
    private var latencyMs = -1.0
    private var at = 0L
    /** Time reads have waited since the last byte: the line's slowness up to [GAP_MS], an outage beyond. */
    private var gapMs = 0L
    private var sliceMs = 0L
    private var sliceBytes = 0L
    private var silentMs = 0L
    private var lastByteMs = 0L
    private var observedMs = 0L
    private var observedBytes = 0L
    private val quick = Average(QUICK_HALF_LIFE_MS)
    private val slow = Average(SLOW_HALF_LIFE_MS)
    /** The newest slices as (milliseconds, bytes) pairs, oldest overwritten. */
    private val slices = LongArray(SLICES * 2)
    private var next = 0
    private var doubtUntil = 0L
    private var previousRate = 0L
    private var previousAt = 0L
    /** How long the newest transfers are, by address, as their answers said. */
    private val sizes = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > SIZES
    }

    /** A request goes out; [opened] when its answer begins, or it fails. */
    @Synchronized
    fun opening(address: String? = null) {
        if (address != null) reads[address] = clock()
        advance()
        if (waiting + opening == 0) silentMs = 0
        opening++
    }

    @Synchronized
    fun opened(tookMs: Long, answered: Boolean, address: String? = null) {
        if (address != null) reads.remove(address)
        advance()
        opening--
        if (!answered) return
        silentMs = 0
        latencyMs = if (latencyMs < 0) tookMs.toDouble() else latencyMs * (1 - LATENCY_SHARE) + tookMs * LATENCY_SHARE
    }

    @Synchronized
    fun begin(address: String? = null) {
        if (address != null) reads[address] = clock()
        advance()
        if (waiting + opening == 0) silentMs = 0
        waiting++
    }

    @Synchronized
    fun end(bytes: Int, address: String? = null) {
        if (address != null) {
            val since = reads.remove(address)
            if (since != null && bytes > 0) progress.getOrPut(address) { VideoRate() }.add(since, clock(), bytes)
        }
        advance(bytes)
        waiting--
        if (waiting == 0 && bytes <= 0) gapMs = 0
    }

    private fun advance(bytes: Int = 0) {
        val now = clock()
        if (waiting > 0) gapMs += now - at
        if (waiting + opening > 0) silentMs += now - at
        at = now
        if (bytes <= 0) return
        lastByteMs = now
        // A long stretch with nothing at all is an outage or a dead connection, not the line's speed:
        // the averages are of what it carries when it carries anything; [silentMs] counts the rest.
        if (gapMs <= GAP_MS) sliceMs += gapMs
        gapMs = 0
        silentMs = 0
        sliceBytes += bytes
        // A fast line hands over a segment in less than a slice: enough bytes close one too.
        if (sliceMs < SLICE_MS && (sliceBytes < SLICE_BYTES || sliceMs < SHORT_MS)) return
        val bps = sliceBytes * 8_000.0 / sliceMs
        quick.add(sliceMs, bps)
        slow.add(sliceMs, bps)
        slices[next] = sliceMs
        slices[next + 1] = sliceBytes
        next = (next + 2) % slices.size
        observedMs += sliceMs
        observedBytes += sliceBytes
        sliceMs = 0
        sliceBytes = 0
    }

    @Synchronized
    internal fun videoRate(address: String?): Long? = progress[address]?.rate(clock())

    /** The last two seconds can still include the burst that started playback. */
    @Synchronized
    internal fun recoveryRate(address: String?, stalled: Boolean): Long? {
        val recent = lately()?.takeIf { it > 0 }
        val video = videoRate(address)?.takeIf { it > 0 } ?: return recent
        return if (stalled) minOf(video, recent ?: video) else recent ?: video
    }

    @Synchronized
    internal fun readingMs(address: String?): Long = reads[address]?.let { clock() - it } ?: 0L

    @Synchronized
    internal fun timedOut() {
        fullTimeoutUntil = clock() + FULL_TIMEOUT_MS
    }

    /** Only shorten a read after recent fast transfers. A retry after silence gets the full timeout. */
    @Synchronized
    internal fun readTimeoutMs(): Int? {
        if (clock() < fullTimeoutUntil) return null
        if (!proven() || latencyMs !in 0.0..QUICK_REPLY_MS || clock() - lastByteMs >= RECENT_MS) return null
        return EARLY_RETRY_MS.takeIf { quick.value >= QUICK_BPS }
    }

    /** Whether this network has been seen to carry anything worth going by: a second of reading, or a few hundred kilobytes. */
    @Synchronized
    fun proven(): Boolean = observedMs >= MIN_OBSERVED_MS || observedBytes >= MIN_OBSERVED_BYTES

    /**
     * Bits per second to plan on: the lower of a quick and a slow average, so a burst doesn't raise
     * it and a collapse lowers it within seconds. Null until [proven].
     */
    @Synchronized
    fun steady(): Long? {
        advance()
        if (!proven()) return null
        return minOf(quick.value, slow.value).toLong()
    }

    /** Bits per second with plenty in hand to ride out a dip: the slow average alone. */
    @Synchronized
    fun calm(): Long? {
        advance()
        if (!proven()) return null
        return slow.value.toLong()
    }

    @Synchronized
    fun size(address: String, bytes: Long) {
        sizes[address] = bytes
    }

    @Synchronized
    fun sizeOf(address: String): Long? = sizes[address]

    /** How long a request waits for its answer to begin, or null before any has. */
    @Synchronized
    fun latencyMs(): Long? = latencyMs.takeIf { it >= 0 }?.toLong()

    /** Bits per second over the last [windowMs] of reading, outages left out. Null until [proven]. */
    @Synchronized
    fun lately(windowMs: Long = LATELY_MS): Long? {
        advance()
        if (!proven()) return null
        var ms = sliceMs + if (gapMs <= GAP_MS) gapMs else 0
        var bytes = sliceBytes
        var i = next
        repeat(SLICES) {
            i = (i - 2 + slices.size) % slices.size
            if (ms < windowMs) {
                ms += slices[i]
                bytes += slices[i + 1]
            }
        }
        return if (ms <= 0) null else bytes * 8_000 / ms
    }

    /** How long reads have waited without a byte arriving. */
    @Synchronized
    fun silentMs(): Long {
        advance()
        return if (waiting + opening > 0) silentMs else 0
    }

    /** How long a transfer already answered has gone without a byte. */
    @Synchronized
    fun stuckMs(): Long {
        advance()
        return if (waiting > 0) gapMs else 0
    }

    /**
     * A transfer was given up at [bps]: the averages start over from there, as what they remember is
     * the line before it changed, and for [DOUBT_MS] a full buffer is no reason to trust it ([doubting]).
     */
    @Synchronized
    fun doubt(bps: Long) {
        previousRate = 0L
        quick.clear()
        slow.clear()
        quick.add(SLICE_MS, bps.toDouble())
        slow.add(SLICE_MS, bps.toDouble())
        doubtUntil = clock() + DOUBT_MS
    }

    @Synchronized
    fun doubting(): Boolean = clock() < doubtUntil

    /** Two sustained fast transfers after a collapse can be shorter than one slice at the fallback height. */
    @Synchronized
    internal fun completed(bytes: Long, startedMs: Long) {
        val now = clock()
        if (doubtUntil == 0L || bytes < RECOVERY_BYTES) return
        if (now > doubtUntil + DOUBT_MS || startedMs < doubtUntil - DOUBT_MS) return
        val elapsed = (now - startedMs).coerceAtLeast(SHORT_MS)
        val rate = bytes * 8_000 / elapsed
        val recovered = minOf(rate, previousRate)
        if (now - previousAt < RECOVERY_WINDOW_MS && recovered > 3 * slow.value) {
            val budget = recovered * 0.75
            for (average in listOf(quick, slow)) {
                average.clear()
                average.add(MIN_OBSERVED_MS, budget)
            }
            // The old slow samples would immediately cancel the first higher segment.
            slices.fill(0)
            slices[0] = elapsed
            slices[1] = bytes
            next = 2
            sliceMs = 0
            sliceBytes = 0
            doubtUntil = 0L
        }
        previousRate = rate
        previousAt = now
    }

    /** Another network: what was measured was the last one's. */
    @Synchronized
    fun reset() {
        fullTimeoutUntil = 0L
        reads.clear()
        progress.clear()
        quick.clear()
        slow.clear()
        slices.fill(0)
        observedMs = 0
        observedBytes = 0
        latencyMs = -1.0
        sliceMs = 0
        sliceBytes = 0
        gapMs = 0
        silentMs = 0
        at = clock()
        doubtUntil = 0
    }

    private class VideoRate {
        private var start = 0L
        private var last = 0L
        private var bytes = 0L
        private var bps: Long? = null

        fun add(since: Long, now: Long, count: Int) {
            if (now - last > RECENT_MS) {
                bps = null
                bytes = 0
            }
            if (bytes == 0L) start = since
            bytes += count
            last = now
            if (now - start >= SLICE_MS) {
                bps = bytes * 8_000 / (now - start)
                bytes = 0
            }
        }

        fun rate(now: Long) = bps?.takeIf { now - last < RECENT_MS }
    }

    /** An average that forgets by half every [halfLifeMs] of reading. */
    private class Average(private val halfLifeMs: Double) {
        private var sum = 0.0
        private var weight = 0.0
        val value: Double get() = if (weight > 0) sum / weight else 0.0

        fun add(ms: Long, bps: Double) {
            val keep = 0.5.pow(ms / halfLifeMs)
            sum = sum * keep + bps * (1 - keep)
            weight = weight * keep + (1 - keep)
        }

        fun clear() {
            sum = 0.0
            weight = 0.0
        }
    }

    companion object {
        private const val SLICE_MS = 200L
        private const val SLICE_BYTES = 128L * 1024
        private const val FULL_TIMEOUT_MS = 5_000L
        private const val RECOVERY_BYTES = 40L * 1024
        private const val RECOVERY_WINDOW_MS = 5_000L
        private const val SHORT_MS = 20L
        private const val SLICES = 16
        private const val SIZES = 16
        private const val QUICK_REPLY_MS = 250.0
        private const val QUICK_BPS = 1_000_000L
        private const val RECENT_MS = 1_000L
        private const val EARLY_RETRY_MS = 1_200
        private const val GAP_MS = 2_000L
        private const val LATELY_MS = 2_000L
        private const val MIN_OBSERVED_MS = 1_000L
        private const val MIN_OBSERVED_BYTES = 256L * 1024
        private const val QUICK_HALF_LIFE_MS = 2_000.0
        private const val SLOW_HALF_LIFE_MS = 8_000.0
        private const val LATENCY_SHARE = 0.3
        const val DOUBT_MS = 10_000L
    }
}

/** Tells [throughput] of every wait on the network below it. */
@OptIn(UnstableApi::class)
class MeasuredDataSource(
    private val upstream: DataSource,
    private val throughput: Throughput,
    /** Whether an address is still in its first seconds of refusals, waited out below: how long it takes to answer says nothing of the line. */
    private val fresh: (DataSpec) -> Boolean = { false },
) : DataSource {
    private var address: String? = null
    private var startedMs = 0L
    private var remaining = 0L
    private var bytes = 0L

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val began = SystemClock.elapsedRealtime()
        startedMs = began
        remaining = 0L
        val fresh = fresh(dataSpec) || dataSpec.uri.scheme == "sabr"
        address = (dataSpec.customData as? Uri ?: dataSpec.uri).toString()
        var answered = false
        val timed = address.takeUnless { fresh }
        throughput.opening(timed)
        try {
            return upstream.open(dataSpec).also {
                bytes = it
                remaining = it
                answered = !fresh
                if (it > 0) throughput.size(dataSpec.uri.toString(), dataSpec.position + it)
            }
        } finally {
            throughput.opened(SystemClock.elapsedRealtime() - began, answered, timed)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        throughput.begin(address)
        var read = 0
        try {
            read = upstream.read(buffer, offset, length)
            return read
        } catch (e: IOException) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is java.net.SocketTimeoutException }) throughput.timedOut()
            throw e
        } finally {
            throughput.end(read, address)
            if (read > 0 && remaining > 0) {
                remaining -= read
                if (remaining == 0L) throughput.completed(bytes, startedMs)
            }
        }
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()
}
