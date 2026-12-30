package app.oriel.data

import android.content.Context
import app.oriel.core.model.Feed
import app.oriel.core.model.Video
import app.oriel.util.Thumbnails
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Gets what's further down a page before it's scrolled to, while there's room on the connection for it. */
class Ahead(private val context: Context, private val settings: Settings, private val connection: Connection, private val scope: CoroutineScope) {
    private var pages: Job? = null

    /** Whether to fetch anything nobody asked for yet. */
    val allowed: Boolean get() = settings.current.prefetching && connection.roomy

    /** [page] was just shown: its pictures, then the page after it by [more], which keeps what it loads. */
    fun of(page: Feed, more: suspend (token: String) -> Feed) {
        if (!allowed) return
        pages?.cancel()
        pages = scope.launch(Dispatchers.IO) {
            pictures(page, FIRST)
            // Behind what the screen itself is still loading.
            delay(SETTLE_MS)
            val token = page.continuation ?: return@launch
            if (allowed) runCatching { more(token) }.getOrNull()?.let { pictures(it, NEXT) }
        }
    }

    private fun pictures(page: Feed, count: Int) {
        val metrics = context.resources.displayMetrics
        val width = minOf(metrics.widthPixels, metrics.heightPixels)
        val loader = SingletonImageLoader.get(context)
        page.items.filterIsInstance<Video>().filterNot { it.isShort }.take(count).forEach { v ->
            loader.enqueue(ImageRequest.Builder(context).data(Thumbnails.of(v, width)).size(width, width * 9 / 16).crossfade(false).build())
        }
    }

    private companion object {
        const val FIRST = 12
        const val NEXT = 4
        const val SETTLE_MS = 700L
    }
}
