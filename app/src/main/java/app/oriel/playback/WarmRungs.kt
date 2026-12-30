package app.oriel.playback

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import app.oriel.AppGraph
import app.oriel.core.stream.ResolvedStream
import app.oriel.core.stream.StreamRequest
import app.oriel.data.AccountManager
import app.oriel.data.Transport
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.util.WeakHashMap

/** Auxiliary requests belong to the sources using the video, including during a preload handoff. */
@OptIn(UnstableApi::class)
internal class WarmRungs(private val graph: AppGraph, private val cache: CacheDataSource.Factory) : RungStreams, AccountManager.SwitchListener {
    private val users = mutableMapOf<String, Int>()
    private val jobs = mutableMapOf<Pair<String, Int>, Job>()
    private val rejected = WeakHashMap<ResolvedStream, Boolean>()
    private val opened = WeakHashMap<ResolvedStream, Boolean>()

    override val throughput get() = graph.abr.throughput
    override val speculative get() = !graph.network.metered.value && !graph.settings.current.dataSaver

    override fun coldAuto(videoId: String, top: Int): Boolean {
        if (!graph.network.online.value || graph.settings.current.transport == Transport.SABR) return false
        if (graph.abr.hold || !graph.settings.isAuto(graph.network.metered.value)) return false
        return stream(videoId, top) == null
    }

    private fun request(id: String, height: Int) = StreamRequest(id, graph.settings.streamQuality(graph.network.metered.value), height)
    private fun stream(id: String, height: Int) = graph.resolver.cached(request(id, height))

    override fun offer(videoId: String, top: Int): RungStreams.Offer? =
        stream(videoId, top)?.takeUnless { it.isSabr }?.let { RungStreams.Offer(it.video?.height ?: return null, it.availableHeights) }

    override fun videoBitrate(videoId: String, height: Int) = stream(videoId, height)?.video?.bitrate

    @Synchronized override fun ready(videoId: String, height: Int): Boolean {
        val stream = stream(videoId, height) ?: return false
        return stream.video != null && !stream.isSabr && (!stream.isWarmingUp() || opened.containsKey(stream))
    }

    @Synchronized override fun incompatible(videoId: String, height: Int) {
        stream(videoId, height)?.let { rejected[it] = true }
    }

    @Synchronized override fun compatible(videoId: String, height: Int) = !rejected.containsKey(stream(videoId, height))

    @Synchronized override fun acquire(videoId: String) {
        users[videoId] = (users[videoId] ?: 0) + 1
    }

    @Synchronized override fun release(videoId: String) {
        val left = (users[videoId] ?: return) - 1
        if (left > 0) {
            users[videoId] = left
        } else {
            users.remove(videoId)
            jobs.filterKeys { it.first == videoId }.values.forEach(Job::cancel)
        }
    }

    override suspend fun leaving() {
        synchronized(this) {
            users.clear()
            jobs.values.toList().forEach(Job::cancel)
            jobs.clear()
            opened.clear()
            rejected.clear()
        }
    }

    @Synchronized override fun warm(videoId: String, height: Int, headBytes: Long) {
        val key = videoId to height
        if (videoId !in users || key in jobs) return
        val epoch = graph.account.epoch
        val request = request(videoId, height)
        val job = graph.scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            if (graph.account.epoch != epoch) return@launch
            val stream = runCatching { graph.resolver.resolve(request) }.getOrNull() ?: return@launch
            val video = stream.video?.takeUnless { stream.isHls || stream.isSabr } ?: return@launch
            if (graph.account.epoch != epoch) return@launch
            val spec = DataSpec.Builder().setUri(video.url.toUri()).setKey("v:$videoId:${video.itag}").setLength(headBytes).setHttpRequestHeaders(stream.headers).build()
            read(spec, stream, epoch)
        }
        jobs[key] = job
        job.invokeOnCompletion { synchronized(this) { jobs.remove(key, job) } }
        job.start()
    }

    fun cacheOpening(spec: DataSpec, stream: ResolvedStream, epoch: Int) {
        CacheWriter(cache.createDataSource(), spec, null) { _, _, newBytes ->
            // Bytes cached under an earlier URL don't establish readiness of this URL.
            if (newBytes > 0 && spec.key?.startsWith("v:") == true) synchronized(this) {
                if (graph.account.epoch == epoch) opened[stream] = true
            }
        }.cache()
    }

    private suspend fun read(spec: DataSpec, stream: ResolvedStream, epoch: Int) {
        try {
            runInterruptible { cacheOpening(spec, stream, epoch) }
        } catch (_: IOException) {
            // The foreground loader owns retries and refusal handling.
        }
    }
}
