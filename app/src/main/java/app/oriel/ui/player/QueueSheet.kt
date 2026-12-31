package app.oriel.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import app.oriel.playback.QueueEntry
import app.oriel.ui.AppState
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.quietInk
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.accent
import app.oriel.util.Format
import app.oriel.util.Thumbnails

/**
 * YouTube-style compact floating Queue bar sitting right above the Watch dock.
 * Displays "Next: <title>", "Queue · x/y", and expands into the reorderable [QueueSheet].
 */
@Composable
internal fun MiniQueueBar(
    app: AppState,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val queue by app.connection.queue.collectAsState()
    val currentIndex by app.connection.currentIndex.collectAsState()
    if (queue.size < 2) return
    val pos = queue.indexOfFirst { it.index == currentIndex }.takeIf { it >= 0 } ?: 0
    val nextEntry = queue.getOrNull(pos + 1)
    val dark = LocalIsDark.current
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .glassSurface(shape)
            .clip(shape)
            .clickable(onClick = onExpand)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(OrielIcons.Queue, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                nextEntry?.video?.title?.let { "Next: $it" } ?: "End of queue",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Queue · ${pos + 1}/${queue.size}",
                style = MaterialTheme.typography.labelMedium,
                color = if (dark) Color.White.copy(alpha = 0.68f) else Color.Black.copy(alpha = 0.62f),
                maxLines = 1,
            )
        }
        Icon(Icons.Rounded.KeyboardArrowUp, "Expand queue", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
    }
}

/**
 * Full YouTube-style temporary Queue panel body: Loop, Shuffle, Clear,
 * active item highlight, move up/down reorder controls, remove, and tap-to-play.
 */
@Composable
internal fun QueueSheetContent(app: AppState) {
    val queue by app.connection.queue.collectAsState()
    val currentIndex by app.connection.currentIndex.collectAsState()
    val repeat by app.connection.repeat.collectAsState()
    val shuffle by app.connection.shuffle.collectAsState()
    val looping = repeat == Player.REPEAT_MODE_ONE

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionPill(
                if (looping) "Loop on" else "Loop",
                if (looping) OrielIcons.Loop else OrielIcons.Repeat,
                filled = looping,
                onClick = { app.connection.toggleLoop() },
            )
            ActionPill(
                if (shuffle) "Shuffled" else "Shuffle",
                OrielIcons.Shuffle,
                filled = shuffle,
                onClick = { app.connection.toggleShuffle() },
            )
            Spacer(Modifier.weight(1f))
            if (queue.size > 1) {
                ActionPill("Clear", OrielIcons.Delete, onClick = { app.connection.clearUpNext() })
            }
        }
        if (queue.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Queue is empty.", style = MaterialTheme.typography.bodyLarge, color = quietInk())
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
            ) {
                itemsIndexed(queue, key = { _, e -> "${e.index}:${e.video.id}" }) { rowIdx, entry ->
                    val isCurrent = entry.index == currentIndex
                    QueueSheetRow(
                        entry = entry,
                        isCurrent = isCurrent,
                        canMoveUp = rowIdx > 0,
                        canMoveDown = rowIdx < queue.lastIndex,
                        onPlay = { app.connection.skipToIndex(entry.index) },
                        onMoveUp = {
                            val target = queue[rowIdx - 1].index
                            app.connection.moveItem(entry.index, target)
                        },
                        onMoveDown = {
                            val target = queue[rowIdx + 1].index
                            app.connection.moveItem(entry.index, target)
                        },
                        onRemove = { app.connection.removeItem(entry.index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueSheetRow(
    entry: QueueEntry,
    isCurrent: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val activeBg = accent().copy(alpha = if (LocalIsDark.current) 0.16f else 0.11f)
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (isCurrent) Modifier.background(activeBg) else Modifier)
            .clickable(onClick = onPlay)
            .padding(horizontal = SHEET_GUTTER, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(96.dp).aspectRatio(16f / 9f)) {
            RemoteImage(Thumbnails.of(entry.video, 320), Modifier.fillMaxSize(), RoundedCornerShape(8.dp), border = false)
            entry.video.durationSec?.takeIf { it > 0 }?.let { sec ->
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(Format.duration(sec.toLong()), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
            if (isCurrent) {
                Box(
                    Modifier.align(Alignment.Center).size(26.dp).clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.6f))
                        .border(0.8.dp, accent(), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OrielIcons.Play, "Playing", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.video.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium),
                color = if (isCurrent) accent() else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(entry.video.channel?.name, entry.video.viewsText).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, style = MaterialTheme.typography.labelSmall, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Rounded.KeyboardArrowUp,
                "Move up",
                tint = if (canMoveUp) MaterialTheme.colorScheme.onSurfaceVariant else Color.Transparent,
                modifier = Modifier.size(22.dp).clip(CircleShape).clickable(enabled = canMoveUp, onClick = onMoveUp),
            )
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                "Move down",
                tint = if (canMoveDown) MaterialTheme.colorScheme.onSurfaceVariant else Color.Transparent,
                modifier = Modifier.size(22.dp).clip(CircleShape).clickable(enabled = canMoveDown, onClick = onMoveDown),
            )
        }
        Icon(
            OrielIcons.Close,
            "Remove",
            tint = quietInk(),
            modifier = Modifier.padding(start = 2.dp).size(28.dp).clip(CircleShape).clickable(onClick = onRemove).padding(6.dp),
        )
    }
}
