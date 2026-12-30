package app.oriel.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Feed
import app.oriel.core.model.Playlist
import app.oriel.core.model.Video
import app.oriel.data.FeedLayout
import app.oriel.ui.LocalAppState
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.Plurals
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.CardPress
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent

/** Where a video on this page plays from, when a tap should start the whole list there rather than the video alone. */
val LocalPlayFrom = compositionLocalOf<((Video) -> Unit)?> { null }

/** One thing to do with a whole list: a quiet pill, or a [filled] one for what the list is for. */
class HeadAction(val label: String, val icon: ImageVector, val filled: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/** The line under a list's title: how much is in it, and what to do with all of it. */
@Composable
fun ListHead(text: String, actions: List<HeadAction>, modifier: Modifier = Modifier) = Row(
    modifier.padding(start = PAGE_GUTTER, end = FEED_GAP, top = 2.dp, bottom = 6.dp).fillMaxWidth().heightIn(min = 44.dp),
    horizontalArrangement = Arrangement.spacedBy(FEED_GAP), verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = quietInk(), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    actions.forEach { HeadPill(it) }
}

@Composable
private fun HeadPill(a: HeadAction) {
    val haptics = rememberHaptics()
    val ink = if (a.filled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.clickable(null, TilePress, enabled = a.enabled, role = Role.Button) { haptics.play(Haptic.Tap); a.onClick() }.padding(vertical = 3.dp)
            .clip(CircleShape).background(if (a.filled) MaterialTheme.colorScheme.primary else veil())
            .graphicsLayer { alpha = if (a.enabled) 1f else 0.5f }.heightIn(min = 38.dp).padding(start = 13.dp, end = 15.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(a.icon, null, tint = ink, modifier = Modifier.size(17.dp))
        Text(a.label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
    }
}

private fun app.oriel.data.Settings.nextLayout() = update { it.copy(feedLayout = FeedLayout.entries[(it.feedLayout.ordinal + 1) % FeedLayout.entries.size]) }

/** The first video a feed's page takes its light from. */
fun Feed.lead(): Video? = items.firstNotNullOfOrNull { i -> (i as? Video)?.takeIf { !it.isShort } }

/** How much of a list shows at once, on the page's bar: the feed's own setting, turned to the next. */
@Composable
fun FeedLayoutAction() {
    val settings = LocalAppState.current.graph.settings
    val layout by settings.state.collectSlice { it.feedLayout }
    PillAction(layoutIcon(layout), "Feed layout: ${layout.label}") { settings.nextLayout() }
}

internal fun layoutIcon(layout: FeedLayout): ImageVector = when (layout) {
    FeedLayout.LARGE -> Glyphs.LayoutLarge
    FeedLayout.MIXED -> Glyphs.LayoutMixed
    FeedLayout.COMPACT -> Glyphs.LayoutCompact
}

/** A run of videos as the feed lays them out: by [mosaic] on a phone, [columns] to a row on a wide window. */
fun LazyListScope.videoCards(run: String, videos: List<Video>, mosaic: Mosaic, columns: Int) {
    if (columns <= 1) return mosaicItems(run, videos, mosaic)
    gridItems(videos, columns, key = { "i$run:${it.id}" }, contentType = { "card" }) { FeedCard(it, CardSize.HALF, Modifier.fillMaxWidth()) }
}

/** "12 videos · 7 h 29 min". */
fun listLength(videos: List<Video>): String {
    val minutes = videos.sumOf { (it.durationSec ?: 0).toLong() } / 60
    val time = when {
        minutes < 1 -> null
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
    return listOfNotNull(Plurals.count(videos.size, "video"), time).joinToString(" · ")
}

/** Up to three pictures fanned out as a hand of cards, or [round] ones overlapping; a shade of the accent stands in for one missing. */
@Composable
fun PictureFan(pictures: List<String?>, modifier: Modifier = Modifier, round: Boolean = false, faded: Boolean = false) = Box(modifier) {
    val edge = MaterialTheme.colorScheme.background
    val shape = if (round) CircleShape else RoundedCornerShape(9.dp)
    for (i in 2 downTo 0) {
        val url = pictures.getOrNull(i)
        Box(
            Modifier.offset(x = (i * (if (round) 20 else 14)).dp, y = if (round) 0.dp else (i * 3).dp)
                .graphicsLayer { rotationZ = if (round) 0f else i * 7f; alpha = if (faded) 0.4f else 1f }
                .size(if (round) 42.dp else 66.dp, 42.dp).clip(shape).background(edge).padding(1.5.dp).clip(shape),
        ) {
            if (url != null) RemoteImage(url, Modifier.fillMaxSize(), RectangleShape, border = false)
            else Box(Modifier.fillMaxSize().background(accent().copy(alpha = 0.75f - 0.13f * i)))
        }
    }
}

/** A playlist as a card like a video's: its cover, with two more of its pictures beside it when [more] has them. */
@Composable
fun PlaylistTile(playlist: Playlist, modifier: Modifier = Modifier, more: List<String> = emptyList()) {
    val app = LocalAppState.current
    val cover = playlist.thumbnail
    var loaded by remember(cover) { mutableStateOf(false) }
    val tint = rememberCardTint(cover.orEmpty(), loaded)
    val rim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    CompositionLocalProvider(LocalIndication provides CardPress) {
        Column(
            modifier.longPressMenuClickable(onClick = { app.openItem(playlist) }, onLongClick = { app.showMenu(playlist) })
                .clip(RoundedCornerShape(CARD_CORNER)).drawBehind { drawRect(tint.value) }.border(1.dp, rim, RoundedCornerShape(CARD_CORNER)),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    if (cover != null) RemoteImage(cover, Modifier.weight(0.68f).fillMaxHeight(), RectangleShape, border = false, onLoaded = { loaded = true })
                    else Box(Modifier.weight(0.68f).fillMaxHeight(), contentAlignment = Alignment.Center) { Icon(OrielIcons.Playlist, null, tint = quietInk(), modifier = Modifier.size(28.dp)) }
                    if (more.isNotEmpty()) Column(Modifier.weight(0.32f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        more.take(2).forEach { RemoteImage(it, Modifier.weight(1f).fillMaxWidth(), RectangleShape, border = false) }
                    }
                }
                playlist.countText?.let {
                    Text(
                        if (playlist.isMix) "Mix" else it, style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(7.dp))
                            .background(Color.Black.copy(alpha = 0.58f)).padding(horizontal = 7.dp, vertical = 2.5.dp),
                    )
                }
            }
            Row(Modifier.padding(start = 11.dp, top = 7.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(playlist.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val owner = playlist.owner?.name ?: if (playlist.id.startsWith("local:")) "On this phone" else "Playlist"
                    Text(owner, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                MoreButton({ app.showMenu(playlist) })
            }
        }
    }
}
