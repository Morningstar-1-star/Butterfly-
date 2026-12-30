package app.oriel.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager.PreloadStatus
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.oriel.AppGraph

/** At high speeds the 90 s media buffer cannot hold a full 30 s of playout. */
internal fun Player.hasPlaybackLead(): Boolean {
    if (totalBufferedDuration >= 30_000 * minOf(playbackParameters.speed, 2.5f)) return true
    return duration != C.TIME_UNSET && bufferedPosition >= duration - 1_000
}

/** [Player.isPlaying] is false during the initial load and every rebuffer. */
internal fun Player.needsBandwidth(): Boolean =
    playbackState == Player.STATE_BUFFERING || isPlaying && !hasPlaybackLead()

/**
 * The main player, and the videos likely to be tapped next loaded ahead in its own pipeline, so
 * one of them starts from memory. The loading gives way to whatever is playing. Main thread only.
 */
@OptIn(UnstableApi::class)
class ReadyVideos(context: Context, graph: AppGraph) {
    private class Held(val item: MediaItem, val positionMs: Long, val rank: Int, val full: Boolean) {
        val since = System.nanoTime()
        var used = false
        val uri get() = item.localConfiguration?.uri
    }

    private val held = ArrayList<Held>()
    private var ranks = 0

    private val builder = DefaultPreloadManager.Builder(context) { rank -> wanted(rank) }
        .setMediaSourceFactory(
            OrielMediaSourceFactory(
                graph.dataSources.playback, graph.dataSources.live, graph.adaptive.dataSource, graph::audioPreference,
                graph.dataSources.rungs, { graph.settings.current.defaultSpeed },
                preferLowAudio = { graph.settings.lowAudio(graph.network.metered.value) },
                externalDataSourceFactory = graph.externalDataSources,
                startupBandwidth = { graph.abr.meter.bitrateEstimate },
            ),
        )
        .setRenderersFactory(DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setLoadControl(Abr.loadControl { graph.connection.roomy })
        .setBandwidthMeter(graph.abr.meter)
        .setTrackSelectorFactory { graph.abr.trackSelector(it) { graph.abr.hold }.also { s -> selector = s } }

    /** The one last made: the manager's, as it's built after the player. */
    private lateinit var selector: DefaultTrackSelector

    val player: ExoPlayer = builder.buildExoPlayer(ExoPlayer.Builder(context))
    private val manager: DefaultPreloadManager = builder.build()

    init {
        // Loaded at another size than the player would pick, it would only be loaded again.
        player.addListener(object : Player.Listener {
            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) = selector.setParameters(parameters)
        })
        manager.addListener(object : PreloadManagerListener {
            override fun onError(exception: PreloadException) { held.filter { !it.used && it.item == exception.mediaItem }.forEach(::drop) }
        })
    }

    private fun wanted(rank: Int): PreloadStatus {
        val h = held.firstOrNull { it.rank == rank } ?: return PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
        // A used one too: "not preloaded" clears a source the player hasn't picked up yet.
        return if (!h.full || h.used) PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED
        else PreloadStatus.specifiedRangeLoaded(if (h.positionMs > 0) h.positionMs else C.TIME_UNSET, OPENING_MS)
    }

    /** Loads the opening of [item] from [positionMs], or, not [full], only what comes before any picture or sound. */
    fun ready(item: MediaItem, positionMs: Long, full: Boolean) {
        if (player.currentMediaItem?.mediaId == item.mediaId) return
        val same = held.filter { it.item.mediaId == item.mediaId }
        if (same.any { it.matches(item, positionMs) && (it.full || !full) }) return
        same.forEach(::drop)
        held.filter { !it.used }.dropLast(MOST - 1).forEach(::drop)
        val h = Held(item, positionMs, ++ranks, full)
        held += h
        manager.add(item, h.rank)
        manager.setCurrentPlayingIndex(h.rank)
        manager.invalidate()
    }

    private fun Held.matches(item: MediaItem, positionMs: Long) =
        !used && uri == item.localConfiguration?.uri && this.positionMs == positionMs && System.nanoTime() - since < FRESH_NS

    /** What was loaded of [item], for the player to play from [positionMs]; null if nothing was. [release] it once it's playing. */
    fun take(item: MediaItem, positionMs: Long): MediaSource? {
        release()
        val h = held.firstOrNull { it.matches(item, positionMs) } ?: return null
        val source = manager.getMediaSource(h.item)
        h.used = true
        return source
    }

    /** Lets go of what the player has taken: kept here, a retry would find its old addresses again. */
    fun release() = held.filter { it.used }.forEach(::drop)

    fun clear() = held.toList().forEach(::drop)

    private fun drop(h: Held) {
        held -= h
        manager.remove(h.item)
    }

    /** With the player's own [ExoPlayer.release]. */
    fun close() {
        held.clear()
        manager.release()
        player.release()
    }

    private companion object {
        const val MOST = 3
        /** As much as the player waits for before it starts, and a little over. */
        const val OPENING_MS = 1_200L
        const val FRESH_NS = 20L * 60 * 1_000_000_000
    }
}
