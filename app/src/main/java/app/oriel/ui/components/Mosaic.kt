package app.oriel.ui.components

import app.oriel.core.model.Video
import app.oriel.data.FeedLayout

/**
 * Which videos share a row. A pair stays a pair while both are there, whatever arrives or leaves
 * around it: re-pairing the whole feed because one video went would move everything under the
 * reader. One per page, kept while the page is.
 */
class Mosaic(layout: FeedLayout = FeedLayout.MIXED) {
    var layout: FeedLayout = layout
        private set

    private class Run(val videos: List<Video>, val rows: List<List<Video>>)
    private val runs = LinkedHashMap<String, Run>()

    fun size(row: List<Video>): CardSize = when {
        layout == FeedLayout.COMPACT -> CardSize.ROW
        row.size > 1 -> CardSize.HALF
        else -> CardSize.LARGE
    }

    /** The rows of the run of videos named [key], the same list back while [videos] is the same. */
    fun rows(key: String, videos: List<Video>): List<List<Video>> {
        val before = runs[key]
        if (before != null && (before.videos === videos || before.videos == videos)) return before.rows
        return arrange(videos, before?.rows.orEmpty()).also { runs[key] = Run(videos, it) }
    }

    /**
     * Lays the page out as [next]. Given the list index and key of the first row in view, returns the
     * index its video has now, so the reader stays where they were.
     */
    fun change(next: FeedLayout, index: Int, key: Any?): Int {
        if (next == layout) return index
        layout = next
        var moved = 0
        var found = false
        val id = key as? String
        for ((name, run) in runs.entries.toList()) {
            val rows = arrange(run.videos, emptyList())
            runs[name] = Run(run.videos, rows)
            if (found) continue
            val was = run.rows.indexOfFirst { rowKey(name, it) == id }
            if (was >= 0) {
                val video = run.rows[was].first().id
                moved += rows.indexOfFirst { row -> row.any { it.id == video } } - was
                found = true
            } else moved += rows.size - run.rows.size
        }
        return if (found) (index + moved).coerceAtLeast(0) else index
    }

    private fun arrange(videos: List<Video>, before: List<List<Video>>): List<List<Video>> {
        if (layout != FeedLayout.MIXED) return videos.map(::listOf)
        val led = before.associateBy { it.first().id }
        fun kept(i: Int) = led[videos[i].id]?.let { it.size == 2 && it[1].id == videos.getOrNull(i + 1)?.id } == true
        val rows = ArrayList<List<Video>>(videos.size)
        var pairs = PAIRS
        var i = 0
        while (i < videos.size) {
            val video = videos[i]
            val next = videos.getOrNull(i + 1)
            val pair = when {
                next == null -> false
                kept(i) -> true
                led[video.id]?.size == 1 -> false
                else -> pairs < PAIRS && !kept(i + 1)
            }
            rows += if (pair) listOf(video, next!!) else listOf(video)
            pairs = if (pair) pairs + 1 else 0
            i += if (pair) 2 else 1
        }
        return rows
    }

    companion object {
        /** Rows of two between one full card and the next. */
        private const val PAIRS = 2
        fun rowKey(run: String, row: List<Video>): String = "i$run:${row.first().id}"
    }
}
