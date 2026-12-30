package app.oriel.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Chapter
import app.oriel.ui.AppState
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.ArtworkPalette
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accentOnMedia
import app.oriel.util.Format

private val Frame = RoundedCornerShape(14.dp)
private val Badge = RoundedCornerShape(8.dp)

/** The video's parts in order, each a picture to jump to. The one playing shows how far along it is, and the strip keeps up with it. */
@Composable
internal fun ChapterStrip(app: AppState, chapters: List<Chapter>, palette: ArtworkPalette) {
    val parts = remember(chapters) { chapters.distinctBy { it.startMs } }
    val position = rememberPosition(app.connection, 500)
    val playing by remember(parts) { derivedStateOf { parts.indexOfLast { it.startMs <= position.longValue } } }
    val list = rememberLazyListState((playing - 1).coerceAtLeast(0))
    val haptics = rememberHaptics()
    val reduce = LocalReduceAnimation.current
    val accent = accentOnMedia()
    LaunchedEffect(playing) {
        if (playing < 0 || list.isScrollInProgress) return@LaunchedEffect
        val to = (playing - 1).coerceAtLeast(0)
        if (reduce) list.scrollToItem(to) else list.animateScrollToItem(to)
    }
    LazyRow(
        Modifier.fillMaxWidth(), list, PaddingValues(horizontal = PAGE_GUTTER, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), flingBehavior = rememberSnapFlingBehavior(list),
    ) {
        itemsIndexed(parts, key = { _, part -> part.startMs }) { i, part ->
            val on = i == playing
            Column(
                Modifier.width(136.dp).clickable(null, TilePress, role = Role.Button, onClickLabel = "Play from here") {
                    haptics.play(Haptic.Select)
                    app.connection.seekTo(part.startMs)
                }.semantics { selected = on },
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(Frame).background(palette.onBackground.copy(alpha = 0.09f))) {
                    part.thumbnail?.let { RemoteImage(it, Modifier.fillMaxSize(), Frame) }
                    Text(
                        Format.durationMs(part.startMs), style = MaterialTheme.typography.labelMedium, color = Color.White,
                        modifier = Modifier.align(Alignment.BottomStart).padding(7.dp).clip(Badge).drawBehind {
                            drawRect(Color.Black.copy(alpha = 0.62f))
                            if (!on) return@drawBehind
                            val end = parts.getOrNull(i + 1)?.startMs ?: app.connection.duration.value
                            val along = if (end > part.startMs) (position.longValue - part.startMs).toFloat() / (end - part.startMs) else 0f
                            val inset = 7.dp.toPx()
                            val thick = 2.dp.toPx()
                            val y = size.height - 4.dp.toPx() - thick
                            val whole = size.width - inset * 2
                            drawRect(Color.White.copy(alpha = 0.35f), Offset(inset, y), Size(whole, thick))
                            drawRect(accent, Offset(inset, y), Size(whole * along.coerceIn(0.05f, 1f), thick))
                        }.padding(start = 7.dp, end = 7.dp, top = 2.5.dp, bottom = if (on) 8.dp else 2.5.dp),
                    )
                    if (on) Box(Modifier.fillMaxSize().border(2.dp, palette.onBackground, Frame))
                }
                Text(
                    part.title, style = MaterialTheme.typography.labelMedium, color = palette.onBackground.copy(alpha = if (on) 1f else QUIET),
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
                )
            }
        }
    }
}
