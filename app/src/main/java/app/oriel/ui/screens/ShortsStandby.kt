package app.oriel.ui.screens

import app.oriel.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The long side of what Auto allows on this network (1080p shorts are 1920 tall), as the main player. */
internal fun shortHeight(graph: AppGraph, metered: Boolean): Int = (graph.settings.videoHeight(metered) * 16 + 8) / 9

/** The Shorts player, made before the page that plays with it opens rather than while it does. Main thread only. */
internal class ShortsStandby(private val graph: AppGraph, private val scope: CoroutineScope) {
    private var made: ShortsPlayback? = null
    private var expiry: Job? = null

    /** Makes the player, until [take] or [drop]. */
    fun make(): ShortsPlayback =
        made ?: ShortsPlayback(graph.context, graph, shortHeight(graph, graph.network.metered.value)).also { made = it }

    /** The short [id] is pressed: it starts loading, and is let go again if it isn't opened. */
    fun press(id: String) {
        make().prime(id)
        expiry?.cancel()
        expiry = scope.launch { delay(KEEP_MS); drop() }
    }

    fun drop() {
        made?.release()
        made = null
    }

    fun take(): ShortsPlayback? {
        expiry?.cancel()
        return made.also { made = null }
    }

    private companion object {
        const val KEEP_MS = 10_000L
    }
}
