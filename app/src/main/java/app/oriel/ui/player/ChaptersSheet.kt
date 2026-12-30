package app.oriel.ui.player

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Chapter
import app.oriel.ui.AppState
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.quietInk
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.TilePress
import app.oriel.util.Format
import app.oriel.util.Thumbnails

/**
 * The video's chapters, from the player: each with its frame, title and start, the one
 * playing marked. A tap jumps there and closes the list. Opens scrolled to the current one.
 */
@Composable
fun ChaptersSheet(app: AppState, onDismiss: () -> Unit) {
    val watch by app.watch.state.collectAsState()
    val videoId = watch.video?.id.orEmpty()
    // Per video: Autoplay can move on while the list is open.
    val pageChapters = watch.page?.chapters
    val chapters = remember(videoId, pageChapters) { pageChapters.orEmpty().distinctBy { it.startMs } }
    val position = rememberPosition(app.connection, 500)
    // Derived, so the list recomposes when the chapter changes, not on every position tick.
    val currentIndex by remember(chapters) { derivedStateOf { chapters.indexOfLast { it.startMs <= position.longValue } } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 1).coerceAtLeast(0))
    val haptics = rememberHaptics()

    PlayerPanel(app, "Chapters", onDismiss, scrollable = false, maxHeight = 600.dp) {
        val close = LocalSheetClose.current
        SheetTitle("Chapters")
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
            itemsIndexed(chapters, key = { _, ch -> ch.startMs }) { i, ch ->
                ChapterRow(ch, videoId, playing = i == currentIndex) {
                    haptics.play(Haptic.Select)
                    app.connection.seekTo(ch.startMs)
                    close {}
                }
            }
        }
    }
}

@Composable
internal fun ChapterRow(chapter: Chapter, videoId: String, playing: Boolean, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clickable(null, TilePress, role = Role.Button, onClick = onClick).semantics { selected = playing }.padding(horizontal = SHEET_GUTTER, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val picture = RoundedCornerShape(12.dp)
        RemoteImage(
            chapter.thumbnail ?: Thumbnails.frame(videoId, 320),
            Modifier.width(118.dp).aspectRatio(16f / 9f).then(if (playing) Modifier.border(2.dp, ink, picture) else Modifier), picture,
        )
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(chapter.title, style = MaterialTheme.typography.titleSmall, color = if (playing) ink else ink.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(Format.durationMs(chapter.startMs) + if (playing) " · playing" else "", style = MaterialTheme.typography.labelMedium, color = quietInk(), modifier = Modifier.padding(top = 2.dp))
        }
    }
}
