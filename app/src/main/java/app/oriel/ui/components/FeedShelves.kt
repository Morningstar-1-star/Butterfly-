/*
 * Rows, cards and shelves in the manner of BitChord's Common.kt (GPL-3.0):
 * SongRow → VideoRow, ShelfCard → VideoCard/ShortCard, ShelfRow.
 */
package app.oriel.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import app.oriel.data.FeedLayout
import androidx.compose.runtime.getValue
import app.oriel.ui.LocalAppState
import app.oriel.ui.screens.collectSlice
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Channel
import app.oriel.core.model.Feed
import app.oriel.core.model.Item
import app.oriel.core.model.Playlist
import app.oriel.core.model.Post
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.ui.LocalPageInset
import app.oriel.ui.fullBleed
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember

// ---- shelves -----------------------------------------------------------------------------

/** BitChord's ShelfRow: a snapping LazyRow with the page gutters, 14dp apart. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfRow(items: List<Item>, spacing: Dp = FEED_GAP, content: @Composable (Item) -> Unit) {
    val state = rememberLazyListState()
    val distinct = remember(items) { items.distinctBy { it.id } }
    // On a centred page the row still scrolls to the screen's edges, its first card lined up with the page.
    val inset = LocalPageInset.current
    LazyRow(
        state = state,
        modifier = Modifier.fullBleed(),
        contentPadding = PaddingValues(horizontal = FEED_GAP + inset),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        flingBehavior = rememberSnapFlingBehavior(state),
    ) {
        items(distinct, key = { it.id }) { content(it) }
    }
}

@Composable
fun ItemCarouselCard(item: Item) {
    when (item) {
        is Video -> if (item.isShort) ShortCard(item) else VideoShelfCard(item)
        is Playlist -> PlaylistShelfCard(item)
        is Channel -> ChannelShelfCard(item)
        is Post -> PostCard(item, Modifier.width(300.dp), inset = false)
    }
}

@Composable
fun ItemRow(item: Item) {
    when (item) {
        is Video -> VideoRow(item)
        is Playlist -> PlaylistRow(item)
        is Channel -> ChannelRow(item)
        is Post -> PostCard(item)
    }
}

@Composable
fun ItemCard(item: Item) {
    when (item) {
        is Video -> VideoCard(item)
        is Playlist -> PlaylistRow(item)
        is Channel -> ChannelRow(item)
        is Post -> PostCard(item)
    }
}

/**
 * Items laid [columns] to a row. Each row is one list item, so the page keeps its lazy list, its
 * scroll state and its pull to refresh; one column is the plain list. A short last row leaves its
 * cells the same width as the rest.
 */
fun <T> LazyListScope.gridItems(
    items: List<T>,
    columns: Int,
    key: (T) -> Any,
    contentType: (T) -> Any? = { null },
    cell: @Composable LazyItemScope.(T) -> Unit,
) {
    if (columns <= 1) {
        items(items, key = key, contentType = contentType) { cell(it) }
        return
    }
    val rows = items.chunked(columns)
    items(rows, key = { "row:" + key(it.first()) }, contentType = { "row$columns:" + contentType(it.first()) }) { row ->
        Row(feedItem().feedGutter(), horizontalArrangement = Arrangement.spacedBy(FEED_GAP), verticalAlignment = Alignment.Top) {
            row.forEach { Box(Modifier.weight(1f)) { cell(it) } }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** One row of the feed: a card, or two side by side. */
@Composable
private fun MosaicRow(row: List<Video>, size: CardSize, modifier: Modifier) {
    if (row.size == 1) return FeedCard(row[0], size, modifier.fillMaxWidth().feedGutter())
    Row(modifier.fillMaxWidth().feedGutter(), horizontalArrangement = Arrangement.spacedBy(FEED_GAP)) { row.forEach { v -> FeedCard(v, size, Modifier.weight(1f)) } }
}

/** A run of videos named [run], in the rows [mosaic] gives them. */
fun LazyListScope.mosaicItems(run: String, videos: List<Video>, mosaic: Mosaic, shortsFeed: List<String> = emptyList()) =
    items(mosaic.rows(run, videos), key = { Mosaic.rowKey(run, it) }, contentType = { mosaic.size(it) }) { row ->
        CompositionLocalProvider(LocalShortsFeed provides shortsFeed) { MosaicRow(row, mosaic.size(row), feedItem()) }
    }

/** The rows of a feed that keeps the layout chosen on Home, for as long as [key] is the same feed. */
@Composable
fun rememberMosaic(key: Any?): Mosaic {
    val layout by LocalAppState.current.graph.settings.state.collectSlice { it.feedLayout }
    return remember(key, layout) { Mosaic(layout) }
}

private val STRIP_GAP = 2.dp

/** Shorts as one strip of touching posters, three and a bit to a phone's width. */
@Composable
fun ShortsStrip(shorts: List<Video>) {
    val distinct = remember(shorts) { shorts.distinctBy { it.id } }
    LazyRow(Modifier.fillMaxWidth().padding(horizontal = FEED_GAP).clip(RoundedCornerShape(CARD_CORNER)), horizontalArrangement = Arrangement.spacedBy(STRIP_GAP)) {
        items(distinct, key = { it.id }, contentType = { "short" }) { ShortCard(it, width = 124.dp, corner = 0.dp) }
    }
}

/** Placeholder cards while a feed loads, laid out in the columns the feed will have. */
fun LazyListScope.cardSkeletons(count: Int, columns: Int, layout: FeedLayout = FeedLayout.MIXED) {
    if (columns > 1) return gridItems(List(maxOf(count, columns * 2)) { it }, columns, key = { "sk$it" }, contentType = { "skeleton" }) { VideoCardSkeleton(it, size = CardSize.HALF) }
    items(count, key = { "sk$it" }, contentType = { "skeleton" }) { i ->
        when {
            layout == FeedLayout.COMPACT -> VideoCardSkeleton(i, Modifier.feedGutter(), CardSize.ROW)
            layout == FeedLayout.LARGE || i % 3 == 0 -> VideoCardSkeleton(i, Modifier.feedGutter())
            else -> Row(Modifier.feedGutter(), horizontalArrangement = Arrangement.spacedBy(FEED_GAP)) { repeat(2) { VideoCardSkeleton(i + it, Modifier.weight(1f), CardSize.HALF) } }
        }
    }
}

/** A shelf's videos, in the feed's layout, or as rows of a list with no [columns]. */
private fun LazyListScope.videoShelf(shelf: Shelf, k: String, columns: Int?, mosaic: Mosaic, shortsFeed: List<String>) {
    val asRows = columns == null
    if (shelf.title != null) item(key = "h$k", contentType = "header") { SectionHeader(shelf.title!!, shelf.subtitle) }
    val perRow = columns ?: 1
    // Runs of videos share rows; anything else stands alone between them.
    var run = ArrayList<Item>()
    var runs = 0
    fun flush() {
        val done = run
        if (done.isEmpty()) return
        run = ArrayList()
        if (!asRows && perRow == 1) {
            val name = if (runs++ == 0) k else "$k.$runs"
            return mosaicItems(name, done.filterIsInstance<Video>(), mosaic, shortsFeed)
        }
        gridItems(done, perRow, key = { "i$k:${it.id}" }, contentType = { it::class.simpleName + asRows }) { item ->
            CompositionLocalProvider(LocalShortsFeed provides shortsFeed) {
                if (perRow > 1) FeedCard(item as Video, CardSize.HALF, Modifier.fillMaxWidth()) else Box(feedItem()) { ItemRow(item) }
            }
        }
    }
    shelf.items.distinctBy { it.id }.forEach { entry ->
        if (asRows || entry is Video) run.add(entry)
        else {
            flush()
            item(key = "i$k:${entry.id}", contentType = entry::class.simpleName + asRows) {
                CompositionLocalProvider(LocalShortsFeed provides shortsFeed) { Box(feedItem()) { ItemCard(entry) } }
            }
        }
    }
    flush()
    if (shelf.title != null) item(key = "g$k", contentType = "gap") { Spacer(Modifier.height(12.dp)) }
}

private fun LazyListScope.shortsGrid(shelf: Shelf, k: String, shortColumns: Int, shortsFeed: List<String>) {
    val rows = shelf.items.filterIsInstance<Video>().chunked(shortColumns)
    items(rows.size, key = { "r$k:$it" }, contentType = { "shortsRow" }) { r ->
        CompositionLocalProvider(LocalShortsFeed provides shortsFeed) {
            Row(feedItem().padding(bottom = STRIP_GAP), horizontalArrangement = Arrangement.spacedBy(STRIP_GAP)) {
                rows[r].forEach { v -> ShortCard(v, Modifier.weight(1f), width = null, corner = 0.dp) }
                repeat(shortColumns - rows[r].size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * Every [Feed] renders through here, one renderer per shelf kind: home,
 * subscriptions, topics, channel tabs, search. [compact] lays plain feeds out
 * as rows rather than full cards.
 * On a phone runs of videos are laid out by [mosaic]; on a wide window they sit [columns] to a
 * row. Channels, playlists and posts keep a row of their own.
 */
fun LazyListScope.feedShelves(feed: Feed, compact: Boolean = false, keyPrefix: String = "", columns: Int = 1, shortColumns: Int = 3, mosaic: Mosaic = Mosaic()) {
    val feedShorts = feed.shelves.flatMap { it.items }.filter { it is Video && it.isShort }.map { it.id }.distinct()
    feed.shelves.forEachIndexed { s, shelf ->
        val k = "$keyPrefix$s"
        // A shelf of shorts carries on through its own; a list with shorts among its videos, through the list's.
        val shortsFeed = if (shelf.kind == ShelfKind.SHORTS || shelf.kind == ShelfKind.CAROUSEL) shelf.items.filter { it is Video && it.isShort }.map { it.id } else feedShorts
        when (shelf.kind) {
            ShelfKind.FEED, ShelfKind.LIST -> videoShelf(shelf, k, columns.takeUnless { compact || shelf.kind == ShelfKind.LIST }, mosaic, shortsFeed)
            ShelfKind.CAROUSEL -> item(key = "c$k", contentType = "carousel") {
                CompositionLocalProvider(LocalShortsFeed provides shortsFeed) {
                    Column(feedItem().padding(bottom = 18.dp)) {
                        shelf.title?.let { SectionHeader(it, shelf.subtitle) }
                        ShelfRow(shelf.items) { ItemCarouselCard(it) }
                    }
                }
            }
            ShelfKind.SHORTS -> item(key = "s$k", contentType = "shorts") {
                CompositionLocalProvider(LocalShortsFeed provides shortsFeed) {
                    Column(feedItem().padding(top = 6.dp, bottom = 18.dp)) {
                        SectionHeader(shelf.title ?: "Shorts", icon = OrielIcons.Shorts)
                        ShortsStrip(shelf.items.filterIsInstance<Video>())
                    }
                }
            }
            ShelfKind.SHORTS_GRID -> shortsGrid(shelf, k, shortColumns, shortsFeed)
        }
    }
}

/**
 * List keys that survive moves and removals: the video's id, with a count for repeats
 * (a playlist can hold a video twice). Position-based keys re-key every row after an edit,
 * so nothing could animate.
 */
fun rowKeys(videos: List<Video>): List<String> {
    val seen = HashMap<String, Int>()
    return videos.map { v -> val n = seen.merge(v.id, 1, Int::plus)!!; if (n == 1) v.id else "${v.id}#$n" }
}
