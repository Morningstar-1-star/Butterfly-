package app.oriel.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Item
import app.oriel.core.model.Video
import app.oriel.playback.QueueEntry
import app.oriel.ui.AppState
import app.oriel.ui.components.VideoThumbnail
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.TilePress

/** How far a finger takes the shelf before it has been laid out and has a height of its own. */
internal val SHELF_TRAVEL = 230.dp
private val CARD_WIDTH = 188.dp

/** A video on the shelf; [index] is its place in the queue, when that's where it's from. */
internal class NextVideo(val video: Video, val index: Int?)

/** What follows in the queue, in the order it plays, then what YouTube suggests. */
internal fun nextVideos(queue: List<QueueEntry>, current: Int, related: List<Item>): List<NextVideo> {
    val playing = queue.firstOrNull { it.index == current }?.video?.id
    val queued = queue.dropWhile { it.index != current }.drop(1).map { NextVideo(it.video, it.index) }
    val suggested = related.filterIsInstance<Video>().filter { !it.isShort }.map { NextVideo(it, null) }
    return (queued + suggested).filter { it.video.id != playing }.distinctBy { it.video.id }
}

/** The shelf over the fullscreen picture: a row of what's next. A tap beside it, Back or a pull down puts it away. [modifier] has the picture's own drag. */
@Composable
internal fun FullscreenNext(app: AppState, shelf: FullscreenShelf, modifier: Modifier) {
    val state by app.watch.state.collectAsState()
    val queue by app.connection.queue.collectAsState()
    val current by app.connection.currentIndex.collectAsState()
    val videos = remember(queue, current, state.related) { nextVideos(queue, current, state.related) }
    val haptics = rememberHaptics()
    val reduce = LocalReduceAnimation.current
    val putAway = { shelf.move(false, reduce) }
    BackHandler(onBack = putAway)
    Box(
        modifier.fillMaxSize()
            .semantics { onClick("Hide what's next") { putAway(); true } }
            .pointerInput(reduce) { detectTapGestures { shelf.move(false, reduce) } }
            .drawBehind { drawRect(SHADE, alpha = shelf.at.value.coerceIn(0f, 1f)) },
    ) {
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .onSizeChanged { shelf.height = it.height.toFloat() }
                .graphicsLayer { translationY = (1f - shelf.at.value) * size.height }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(bottom = 14.dp),
        ) {
            Text("Next", style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.padding(start = 20.dp, bottom = 10.dp).semantics { heading() })
            if (videos.isEmpty()) Text(
                if (state.loading) "Loading…" else "Nothing to show yet.",
                style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(start = 20.dp, bottom = 30.dp),
            )
            val list = rememberLazyListState()
            val nearEnd by remember(list) { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 4 } }
            LaunchedEffect(nearEnd, state.relatedContinuation) { if (nearEnd) app.watch.loadMoreRelated() }
            LazyRow(state = list, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(videos, key = { it.video.id }) { next ->
                    NextCard(next.video) {
                        haptics.play(Haptic.Select)
                        putAway()
                        if (next.index != null) app.connection.skipToIndex(next.index) else app.openVideo(next.video)
                    }
                }
            }
        }
    }
}

private val SHADE = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.2f), 0.45f to Color.Black.copy(alpha = 0.6f), 1f to Color.Black.copy(alpha = 0.94f))

@Composable
private fun NextCard(video: Video, onClick: () -> Unit) {
    Column(Modifier.width(CARD_WIDTH).clickable(null, TilePress, role = Role.Button, onClickLabel = "Play", onClick = onClick)) {
        VideoThumbnail(video, Modifier.fillMaxWidth(), widthHint = CARD_WIDTH)
        Text(
            video.title, style = MaterialTheme.typography.titleSmall, color = Color.White, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            video.channel?.name.orEmpty(), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.66f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}
