package app.oriel.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.oriel.core.model.Video
import app.oriel.playback.PlayerConnection
import app.oriel.ui.AppState
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.BAR_GUTTER
import app.oriel.ui.components.BAR_REST_WIDTH
import app.oriel.ui.components.BAR_SEARCH_GAP
import app.oriel.ui.components.DockState
import app.oriel.ui.components.FLOATING_BAR_MAX_WIDTH
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.SwapIcon
import app.oriel.ui.components.TAB_BAR_HEIGHT
import app.oriel.ui.glass.glassContentColor
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.haptics.Haptic
import kotlin.math.roundToInt

/** The mini player's height over the open tab bar; folded into it, it is as tall as its circles. */
internal val MINI_BAR_HEIGHT = 60.dp
internal val MINI_PICTURE_CORNER = 17.dp
private val MINI_CORNER = 24.dp
private val MINI_PICTURE_HEIGHT = 46.dp
private val MINI_BUTTON = 44.dp

/** How far down the mini player is pulled before letting go stops the video. */
internal val MINI_AWAY = 36.dp

/**
 * Where the mini player sits, in pixels: [up] over the open tab bar, [tucked] between the two
 * circles of the folded one. The [picture] keeps one size in both, so that folding only moves it.
 */
internal class MiniGeometry(val up: Box4, val tucked: Box4, val picture: Box4, private val tuckedPicture: Offset) {
    fun at(fold: Float) = up.lerpTo(tucked, fold.coerceIn(0f, 1f))

    /** How far the picture is from [picture] with the bar folded this much. */
    fun shift(fold: Float): Offset {
        val f = fold.coerceIn(0f, 1f)
        return Offset((tuckedPicture.x - picture.x) * f, (tuckedPicture.y - picture.y) * f)
    }
}

/** [dockTop] is the open tab bar's top edge; [aspect] the video's. */
internal fun Density.miniGeometry(width: Float, dockTop: Float, aspect: Float, rtl: Boolean): MiniGeometry {
    val room = width - 2 * BAR_GUTTER.toPx()
    val dock = TAB_BAR_HEIGHT.toPx()
    val gap = BAR_SEARCH_GAP.toPx()
    val upW = minOf(room, BAR_REST_WIDTH.toPx())
    val upH = MINI_BAR_HEIGHT.toPx()
    val up = Box4((width - upW) / 2f, dockTop - gap - upH, upW, upH)
    val dockW = minOf(room, FLOATING_BAR_MAX_WIDTH.toPx())
    val side = dock + gap
    val tucked = Box4((width - dockW) / 2f + side, dockTop, (dockW - 2 * side).coerceAtLeast(dock), dock)
    val h = MINI_PICTURE_HEIGHT.toPx()
    val w = (h * aspect).coerceIn(28.dp.toPx(), h * 16f / 9f)
    fun pictureIn(bar: Box4): Offset {
        val inset = (bar.h - h) / 2f
        return Offset(if (rtl) bar.x + bar.w - inset - w else bar.x + inset, bar.y + inset)
    }
    val p = pictureIn(up)
    return MiniGeometry(up, tucked, Box4(p.x, p.y, w, h), pictureIn(tucked))
}

/**
 * The collapsed player as part of the dock: a glass bar under the picture (which the player draws
 * over its start), with the title, play and close. It tucks in between the folded tab bar's
 * circles; only the words' width changes there, so they are measured once for each place.
 */
@Composable
internal fun MiniBar(app: AppState, video: Video, geometry: MiniGeometry, dock: DockState, modifier: Modifier, onExpand: () -> Unit) {
    val connection = app.connection
    val open by remember { derivedStateOf { dock.fold.value < 0.6f } }
    val tint = glassContentColor()
    val away = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    Box(
        Modifier
            .layout { m, c ->
                val r = geometry.at(dock.fold.value)
                val p = m.measure(Constraints.fixed(r.w.roundToInt(), r.h.roundToInt()))
                layout(c.maxWidth, c.maxHeight) { p.place(r.x.roundToInt(), r.y.roundToInt()) }
            }
            .then(modifier)
            .glassSurface(RoundedCornerShape(MINI_CORNER))
            .semantics { contentDescription = "Now playing" }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Open the watch page", onClick = onExpand),
    ) {
        Column(
            Modifier
                .align(Alignment.CenterStart)
                .clipToBounds()
                .layout { m, c ->
                    val pad = 10.dp.toPx()
                    val button = MINI_BUTTON.toPx()
                    // Measured for the place it's going to, then only cropped on the way there.
                    val to = if (dock.folded) geometry.tucked else geometry.up
                    val start = geometry.picture.w + (to.h - geometry.picture.h) / 2f + pad
                    val room = to.w - start - pad / 2f - button * (if (dock.folded) 1f else 2f)
                    val p = m.measure(Constraints(maxWidth = room.roundToInt().coerceAtLeast(0), maxHeight = c.maxHeight))
                    val now = c.maxWidth - button * lerp(2f, 1f, dock.fold.value.coerceIn(0f, 1f))
                    layout(now.roundToInt().coerceAtLeast(0), p.height) { p.placeRelative(start.roundToInt(), 0) }
                },
        ) {
            Text(video.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val channel = video.channel?.name
            if (!channel.isNullOrBlank()) Text(channel, style = MaterialTheme.typography.labelMedium, color = tint.copy(alpha = 0.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PlayButton(
            connection, tint,
            Modifier.align(Alignment.CenterEnd).graphicsLayer {
                translationX = away * lerp(size.width, 4.dp.toPx(), dock.fold.value.coerceIn(0f, 1f))
            },
        )
        if (open) MiniButton(
            OrielIcons.Xmark, "Close", tint, 13,
            Modifier.align(Alignment.CenterEnd).graphicsLayer { alpha = (1f - dock.fold.value * 2f).coerceIn(0f, 1f) },
        ) { connection.stop() }
        MiniProgress(connection, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun PlayButton(connection: PlayerConnection, tint: Color, modifier: Modifier) {
    val playing by connection.playWhenReady.collectAsState()
    val buffering by connection.buffering.collectAsState()
    if (buffering && playing) {
        Box(
            modifier.size(MINI_BUTTON).semantics { contentDescription = "Loading. Pause" }.pressClickable(haptic = Haptic.Pause) { connection.togglePlay() },
            contentAlignment = Alignment.Center,
        ) { ActivityIndicator(size = 18.dp, color = tint) }
    } else {
        MiniButton(if (playing) OrielIcons.Pause else OrielIcons.Play, if (playing) "Pause" else "Play", tint, 20, modifier, if (playing) Haptic.Pause else Haptic.Resume) { connection.togglePlay() }
    }
}

@Composable
private fun MiniButton(icon: ImageVector, label: String, tint: Color, glyph: Int, modifier: Modifier, haptic: Haptic = Haptic.Tap, onClick: () -> Unit) {
    Box(modifier.size(MINI_BUTTON).pressClickable(haptic = haptic, onClick = onClick), contentAlignment = Alignment.Center) {
        SwapIcon(icon, label, Modifier.size(glyph.dp), tint)
    }
}

/** The video's progress along the bar's bottom edge, between its rounded corners. */
@Composable
private fun MiniProgress(connection: PlayerConnection, modifier: Modifier) {
    val duration by connection.duration.collectAsState()
    val position = rememberPosition(connection, intervalMs = 500)
    val color = MaterialTheme.colorScheme.primary
    if (duration <= 0) return
    Box(
        modifier.fillMaxWidth().padding(horizontal = 22.dp).height(2.dp).drawBehind {
            val w = size.width * (position.longValue.toFloat() / duration).coerceIn(0f, 1f)
            drawRect(color, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f, 0f), Size(w, size.height))
        },
    )
}
