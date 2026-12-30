package app.oriel.playback.lab

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import app.oriel.playback.Abr
import app.oriel.playback.ChunkedDataSource
import app.oriel.playback.MediaItems
import app.oriel.playback.OrielMediaSourceFactory
import app.oriel.playback.Rescue
import app.oriel.playback.RoutingDataSource
import app.oriel.playback.RungStreams
import app.oriel.playback.Rungs
import app.oriel.playback.mediaClient
import okhttp3.OkHttpClient
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The networks every change to playback is measured over. */
object Nets {
    private const val M = 1_000_000L
    private const val K = 1_000L

    val FAST = Net("fast", { 40 * M })
    val SLOW = Net("slow", { 700 * K }, latencyMs = { 60 })
    /** Mid-segment by construction: at 12 Mbit/s something is always in flight. */
    val COLLAPSE = Net("collapse", { if (it < 20_000) 12 * M else 400 * K })
    val BURSTY = Net("bursty", { if (it % 8_000 < 3_000) 8 * M else 300 * K })
    val LATENCY = Net("latency", { 5 * M }, latencyMs = { 800 })
    /** Short silences as lost packets cause, and every other connection going dead without a word. */
    val LOSSY = Net("lossy", { if (it % 3_000 < 400) 0 else 6 * M }, silentAfterMs = { n -> if (n % 2 == 0) 6_000L + n * 700 % 4_000 else null })
    val OUTAGE = Net("outage", { if (it in 15_000..22_999) 0 else 8 * M })
    /** Wi-Fi fading as it's walked away from, dropped, then mobile data. */
    val SWITCH = Net("switch", { if (it < 18_000) 10 * M else if (it < 22_000) 150 * K else 3 * M }, latencyMs = { if (it < 22_000) 20 else 120 }, resetAt = 22_000)

    fun drop(path: String, speed: Float, intermittent: Boolean = true, sound: Boolean = false, offsetMs: Int = 0): Scenario {
        val playing = AtomicBoolean()
        val initial = if (path == MediaItems.KIND_ABR) 5 * M else 12 * M
        val name = (if (intermittent) "pulse" else "steady") + if (sound) "-audio" else ""
        val net = Net(if (offsetMs == 0) name else "$name-$offsetMs", { now ->
            when {
                !playing.get() -> initial
                !intermittent -> 600 * K
                (now + offsetMs) % 1_000 < 120 -> 5 * M
                else -> 0
            }
        }, audioPauseMs = if (sound) 10 else 0)
        return Scenario(net, speed, path) { playing.set(true) }
    }

    val ALL = listOf(FAST, SLOW, COLLAPSE, BURSTY, LATENCY, LOSSY, OUTAGE, SWITCH)

    /** When each network turns bad, for the time to recover. */
    val EVENT_MS = mapOf("collapse" to 20_000L, "outage" to 15_000L, "switch" to 18_000L)
}

/**
 * [path] is a [MediaItems] kind: the ladder, or the fixed-quality streams that play when no ladder
 * is offered. [height] is Auto's ceiling, or a height picked by hand (not [auto]).
 */
class Scenario(
    val net: Net,
    val speed: Float,
    val path: String,
    val auto: Boolean = true,
    val height: Int = 1080,
    val resolved: Boolean = false,
    val onFirstPlay: () -> Unit = {},
) {
    val name get() = "${if (auto) path else if (path == MediaItems.KIND_ABR) "pick" else "pick-av"}/${net.name}/${speed}x"
}

class Result(
    val scenario: Scenario,
    val firstFrameMs: Long?,
    val stalls: Int,
    val stallMs: Long,
    val longestStallMs: Long,
    val recoverMs: Long?,
    val playedMs: Long,
    val meanHeight: Int,
    val switches: Int,
    val wastedBytes: Long,
    val sentBytes: Long,
    val errors: Int,
    val timeline: String,
    /** Whether [Rescue] said less than the height picked by hand was showing. */
    val struggling: Boolean,
    val restarts: Int,
) {
    fun row() = listOf(
        scenario.name.substringBefore('/'), scenario.net.name, "${scenario.speed}", firstFrameMs ?: "never", stalls, stallMs, longestStallMs, recoverMs ?: "-",
        playedMs / 1000, meanHeight, switches, wastedBytes / 1024, sentBytes / 1024, errors, timeline,
    ).joinToString("\t")

    companion object {
        const val HEADER = "path\tnet\tspeed\tfirst_frame_ms\tstalls\tstall_ms\tlongest_stall_ms\trecover_ms\tplayed_s\tmean_height\tswitches\twasted_kb\tsent_kb\terrors\tquality_every_5s"
    }
}

/**
 * One player, built as the app builds its own, playing [InventedMedia] over a [ShapedServer], and what
 * became of it. Sound is off: Robolectric's audio track never advances, so nothing would play.
 */
@OptIn(UnstableApi::class)
class LabRun(private val context: Context, val scenario: Scenario, allowSpeculation: Boolean = true) {
    private val server = ShapedServer(scenario.net, SEGMENTS)
    private val abr = Abr(context)
    private val base = "http://127.0.0.1:${server.port}"

    private fun client(connectSeconds: Long) = OkHttpClient.Builder().connectTimeout(connectSeconds, TimeUnit.SECONDS).mediaClient(abr.throughput)

    private fun cached(upstream: DataSource.Factory) = CacheDataSource.Factory().setCache(cache(context)).setUpstreamDataSourceFactory(upstream).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private val adaptive = ResolvingDataSource.Factory(cached(Lab.network(abr, OkHttpDataSource.Factory(client(12))))) { spec ->
        if (spec.uri.scheme == "oriel") spec.buildUpon().setUri("$base/master.m3u8".toUri()).build() else spec
    }

    private val sound = scenario.net.audioPauseMs > 0
    private val files = cached {
        ChunkedDataSource(Lab.network(abr, OkHttpDataSource.Factory(client(8))).createDataSource()) { 10L * 1024 * 1024 }
    }
    private val fixed = ResolvingDataSource.Factory(
        if (!sound) files else DataSource.Factory {
            val audio = cached(OkHttpDataSource.Factory(OkHttpClient())).createDataSource()
            RoutingDataSource(files.createDataSource(), audio) { it.key?.startsWith("v:") == true }
        },
    ) { spec: DataSpec ->
        val h = spec.uri.getQueryParameter("h")
        when {
            spec.uri.scheme != "oriel" -> spec
            spec.uri.host == "video" -> {
                if (spec.customData is Rungs.OpeningIndex) rungs.warmOpening(spec.uri.lastPathSegment!!, h!!.toInt(), scenario.speed)
                spec.buildUpon().setCustomData(spec.uri).setUri("$base/av/$h.mp4".toUri()).setKey("v:${server.port}:$h").build()
            }
            else -> spec.buildUpon().setUri("$base/audio.mp4".toUri()).setKey("a:${server.port}").build()
        }
    }

    /** Every height but the one a video opens on takes a resolve and its address's first seconds of refusals to be ready. */
    private val rungs = object : RungStreams {
        override val speculative = allowSpeculation
        override fun coldAuto(videoId: String, top: Int) = scenario.auto && !scenario.resolved
        private val readyAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
        override fun offer(videoId: String, top: Int) = RungStreams.Offer(top, InventedMedia.LADDER.map { it.height })
        override fun ready(videoId: String, height: Int) = (readyAt[height] ?: Long.MAX_VALUE) <= now()
        override val throughput get() = abr.throughput
        override fun warm(videoId: String, height: Int, headBytes: Long) {
            readyAt.putIfAbsent(height, now() + WARM_MS)
        }
    }

    val player: ExoPlayer = Lab.player(
        context, abr, OrielMediaSourceFactory(fixed, adaptive, adaptive, rungs = rungs, openingSpeed = { scenario.speed }),
        quick = scenario.net === Nets.FAST, hold = !scenario.auto, sound = sound,
    )
    private val rescue = Rescue(player, rungs) { scenario.auto }

    private var preparedAt = 0L
    private var firstFrameMs: Long? = null
    private var stalledAt: Long? = null
    private val stallsAt = ArrayList<Pair<Long, Long>>()
    private var wasted = 0L
    private var errors = 0
    private var failures = 0
    private var heightMs = 0L
    private var playingMs = 0L
    private var lastHeight = 0
    private var switches = 0
    private var struggled = false
    private var restarts = 0
    private var finished = false
    private val givenUp = HashMap<Long, Pair<Int, Long>>()
    private var sampledAt = 0L
    private val buckets = ArrayList<IntArray>()
    private val handler = Handler(Looper.getMainLooper())

    private fun now() = server.now()

    fun start() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !sound).build()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (rescue.replacing) restarts++
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    failures = 0
                    if (firstFrameMs == null) {
                        firstFrameMs = now() - preparedAt
                        scenario.onFirstPlay()
                    }
                    stalledAt?.let { stallsAt += it to now() }
                    stalledAt = null
                } else if (player.playbackState != Player.STATE_ENDED && firstFrameMs != null && stalledAt == null) {
                    stalledAt = now()
                }
            }

            // As PlaybackService.handleError does for a network failure, with YouTube in reach.
            override fun onPlayerError(error: PlaybackException) {
                errors++
                if (++failures <= 3) handler.postDelayed({ if (player.playbackState == Player.STATE_IDLE) player.prepare() }, failures * 2_000L)
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, retryCount: Int) {
                // A segment given up and asked for again on the same rung picks up from the cache: nothing was wasted.
                if (mediaLoadData.dataType == C.DATA_TYPE_MEDIA) {
                    givenUp.remove(mediaLoadData.mediaStartTimeMs)?.let { (height, bytes) -> if (height != mediaLoadData.trackFormat?.height) wasted += bytes }
                }
                if (DEBUG) println("LAB ${scenario.name} ${now()} load ${mediaLoadData.dataType} ${mediaLoadData.trackFormat?.height} ${mediaLoadData.mediaStartTimeMs} retry=$retryCount pos=${player.currentPosition} buf=${player.bufferedPosition}")
            }

            override fun onPositionDiscontinuity(eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (DEBUG) println("LAB ${scenario.name} ${now()} discontinuity $reason ${oldPosition.positionMs} -> ${newPosition.positionMs}")
            }

            override fun onLoadCanceled(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
                if (DEBUG) println("LAB ${scenario.name} ${now()} canceled ${mediaLoadData.trackFormat?.height} ${loadEventInfo.bytesLoaded}")
                if (mediaLoadData.dataType == C.DATA_TYPE_MEDIA && !finished) {
                    val before = givenUp[mediaLoadData.mediaStartTimeMs]?.second ?: 0
                    givenUp[mediaLoadData.mediaStartTimeMs] = (mediaLoadData.trackFormat?.height ?: 0) to maxOf(before, loadEventInfo.bytesLoaded)
                }
            }
        })
        val item = MediaItems.build(app.oriel.core.model.Video("inventedXYZ", "Invented"), scenario.height, adaptive = scenario.path == MediaItems.KIND_ABR)
        player.setMediaItem(item)
        player.setPlaybackSpeed(scenario.speed)
        preparedAt = now()
        sampledAt = preparedAt
        player.prepare()
        player.play()
    }

    /** Called every few milliseconds while the run lasts. */
    fun sample() {
        val now = now()
        val dt = now - sampledAt
        if (dt < 100) return
        scenario.net.resetAt?.let { if (sampledAt < it && now >= it) abr.throughput.reset() }
        sampledAt = now
        val bucket = (now / BUCKET_MS).toInt()
        while (buckets.size <= bucket) buckets += IntArray(2)
        struggled = struggled || rescue.struggling.value
        if (player.isPlaying) {
            val height = player.videoFormat?.height ?: 0
            if (height != lastHeight && lastHeight != 0) switches++
            lastHeight = height
            heightMs += height * dt
            playingMs += dt
            buckets[bucket][0] += dt.toInt()
            buckets[bucket][1] = height
        }
    }

    fun finish(): Result {
        finished = true
        wasted += givenUp.values.sumOf { it.second }
        stalledAt?.let { stallsAt += it to now() }
        val event = Nets.EVENT_MS[scenario.net.name]
        val result = Result(
            scenario, firstFrameMs, stallsAt.size, stallsAt.sumOf { it.second - it.first }, stallsAt.maxOfOrNull { it.second - it.first } ?: 0,
            event?.let { at -> stallsAt.firstOrNull { it.second > at }?.let { it.second - maxOf(it.first, at) } ?: 0 },
            player.currentPosition, if (playingMs > 0) (heightMs / playingMs).toInt() else 0, switches, wasted, server.sent.get(), errors,
            buckets.joinToString(" ") { if (it[0] < BUCKET_MS / 2) "--" else it[1].toString() }, struggled, restarts,
        )
        handler.removeCallbacksAndMessages(null)
        rescue.release()
        player.release()
        server.close()
        return result
    }

    companion object {
        const val SEGMENTS = 72
        const val BUCKET_MS = 5_000L
        const val WARM_MS = 4_500L
        private val DEBUG = System.getProperty("oriel.labOnly") != null
        private var cache: SimpleCache? = null

        @Synchronized
        private fun cache(context: Context): SimpleCache = cache ?: SimpleCache(
            Files.createTempDirectory("lab-media").toFile().also(File::deleteOnExit),
            LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
            StandaloneDatabaseProvider(context),
        ).also { cache = it }

        /** Plays [scenarios] side by side for [wallMs] of real time. Robolectric's clock is stepped along with the real one. */
        fun run(context: Context, scenarios: List<Scenario>, wallMs: Long): List<Result> {
            val runs = scenarios.map { LabRun(context, it) }
            runs.forEach { it.start() }
            val started = System.nanoTime()
            val end = started + wallMs * 1_000_000
            val clock = android.os.SystemClock.elapsedRealtimeNanos()
            while (System.nanoTime() < end) {
                Thread.sleep(5)
                // Robolectric also advances time inside callbacks. Catch up only by what remains.
                val elapsed = System.nanoTime() - started
                val simulated = android.os.SystemClock.elapsedRealtimeNanos() - clock
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos((elapsed - simulated).coerceAtLeast(0)))
                runs.forEach { it.sample() }
            }
            return runs.map { it.finish() }
        }
    }
}

/** How the app puts its player together, kept in one place so the lab measures that and nothing else. */
@OptIn(UnstableApi::class)
object Lab {
    fun network(abr: Abr, upstream: DataSource.Factory): DataSource.Factory = abr.measured(upstream)

    private fun renderers(context: Context, sound: Boolean): RenderersFactory {
        val defaults = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        if (!sound) return defaults
        // Robolectric's AudioTrack never advances. Consume the real audio sample queue without owning the playback clock.
        return RenderersFactory { handler, video, audio, text, metadata ->
            defaults.createRenderers(handler, video, audio, text, metadata).map {
                if (it.trackType == C.TRACK_TYPE_AUDIO) FakeRenderer(C.TRACK_TYPE_AUDIO) else it
            }.toTypedArray()
        }
    }

    fun player(context: Context, abr: Abr, sources: OrielMediaSourceFactory, quick: Boolean, hold: Boolean, sound: Boolean): ExoPlayer =
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(sources)
            .setRenderersFactory(renderers(context, sound))
            .setLoadControl(Abr.loadControl { quick })
            .setBandwidthMeter(abr.meter)
            .setTrackSelector(abr.trackSelector(context, preferVp9 = false) { hold })
            .build()
}
