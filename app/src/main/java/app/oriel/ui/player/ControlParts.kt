package app.oriel.ui.player

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Chapter
import app.oriel.data.CaptionColor
import app.oriel.data.CaptionLook
import app.oriel.data.CaptionSize
import app.oriel.playback.PlayerConnection
import app.oriel.ui.AppState
import app.oriel.ui.LocalAppState
import app.oriel.ui.components.Glyphs
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.SwapIcon
import app.oriel.ui.components.sheetOrigin
import app.oriel.ui.glass.videoGlass
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.LiveRed
import app.oriel.util.Format
import kotlinx.coroutines.delay

/**
 * The finger's lift, as a tap's, or null once it isn't one: another gesture took it, it strayed
 * past the touch slop, or a second finger joined it.
 */
internal suspend fun AwaitPointerEventScope.awaitTapUp(down: PointerInputChange): PointerInputChange? {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (event.changes.any { it.id != down.id && it.pressed }) return null
        if (change.changedToUp()) return change
        if (change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) return null
        // The picture's drag, around this, takes a move in the same pass, after this handler has seen it.
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return null
    }
}

/** The time, which a tap turns between the whole length and what's left at this speed, and the chapter's button. Reads the position once a second, in its own scope. */
@Composable
internal fun TimeAndChapter(
    app: AppState,
    position: MutableLongState,
    duration: Long,
    chapters: List<Chapter>,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onChapters: () -> Unit,
) {
    val shown by remember(position) { derivedStateOf { position.longValue / 1000 * 1000 } }
    val left by app.graph.settings.state.collectSlice { it.timeLeft }
    val speed by app.connection.speed.collectAsState()
    val now = Format.durationMs(shown)
    val rest = when { duration <= 0 -> "--:--"; left -> Format.durationMs(timeLeft(shown, duration, speed)) + " left"; else -> Format.durationMs(duration) }
    val style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.heightIn(min = 44.dp).semantics(mergeDescendants = true) { contentDescription = if (left || duration <= 0) "$now, $rest" else "$now of $rest" }
                .pressClickable(if (left) "Show the whole length" else "Show what's left", enabled, haptic = Haptic.Select) { app.graph.settings.update { it.copy(timeLeft = !left) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(now, style = style, color = Color.White, maxLines = 1, softWrap = false, modifier = Modifier.clearAndSetSemantics {})
            Text(rest, style = style, color = Color.White.copy(alpha = 0.7f), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 9.dp).clearAndSetSemantics {})
        }
        // Before the first one there's still the way to them.
        if (chapters.isNotEmpty()) {
            Row(
                Modifier.weight(1f, fill = false).heightIn(min = 44.dp).sheetOrigin(16.dp).pressClickable("Show the chapters", enabled, onClick = onChapters).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(chapterAt(chapters, shown)?.title ?: "Chapters", style = style, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Icon(OrielIcons.Chevron, null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(start = 5.dp).size(10.dp))
            }
        }
    }
}

internal fun chapterAt(chapters: List<Chapter>, positionMs: Long) = chapters.lastOrNull { it.startMs <= positionMs }

/** Further than this from the edge a live stream is behind; nearer is only its buffer. */
private const val BEHIND_MS = 10_000L

/** Live, or how far behind it and the way back to it. */
@Composable
internal fun LiveBadge(connection: PlayerConnection, enabled: Boolean, modifier: Modifier = Modifier) {
    // Asked by the clock: paused, the position stands still while the edge moves on.
    val behind by produceState(connection.behindLive() / 1000 * 1000, connection) {
        while (true) { value = connection.behindLive() / 1000 * 1000; delay(500) }
    }
    val style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    Row(modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        val late = behind >= BEHIND_MS
        Box(Modifier.size(8.dp).background(if (late) Color.White.copy(alpha = 0.5f) else LiveRed, CircleShape))
        Text(if (late) "${Format.durationMs(behind)} behind" else "Live", style = style, color = Color.White, maxLines = 1, modifier = Modifier.padding(start = 7.dp))
        if (late) Box(
            Modifier.heightIn(min = 44.dp).pressClickable(enabled = enabled, haptic = Haptic.Select) { connection.seekToLiveEdge() }.padding(start = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(Modifier.playerGlass(CircleShape).heightIn(min = 32.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(LiveRed, CircleShape))
                Text("Go live", style = style, color = Color.White, maxLines = 1, modifier = Modifier.padding(start = 7.dp))
            }
        }
    }
}

@Composable
internal fun SeekIndicator(side: Int, seconds: Int, pulse: () -> Float, at: () -> Offset, modifier: Modifier) {
    val shape = if (side < 0) AbsoluteRoundedCornerShape(topRightPercent = 50, bottomRightPercent = 50) else AbsoluteRoundedCornerShape(topLeftPercent = 50, bottomLeftPercent = 50)
    Box(
        modifier
            .clip(shape)
            .drawBehind {
                // A wash over the side, and a ring spreading from the finger: drawn, not recomposed, each frame.
                val p = pulse()
                drawRect(Color.White.copy(alpha = 0.10f))
                // The tap was in the player's coordinates; this box is pinned to its side.
                val tap = at()
                val local = if (side < 0) tap else Offset(tap.x - (size.width / 0.38f - size.width), tap.y)
                drawCircle(Color.White.copy(alpha = 0.16f * (1f - p)), radius = size.maxDimension * (0.15f + 0.9f * p), center = local)
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(if (side < 0) Glyphs.SeekBack else Glyphs.SeekForward, null, tint = Color.White, modifier = Modifier.size(28.dp).graphicsLayer { rotationZ = side * 40f * (1f - pulse()) })
            Spacer(Modifier.height(4.dp))
            Text("$seconds seconds", style = MaterialTheme.typography.labelMedium, color = Color.White)
        }
    }
}

@Composable
internal fun ErrorOverlay(message: String, modifier: Modifier, onRetry: () -> Unit, onReport: () -> Unit) {
    Column(modifier.widthIn(max = 320.dp).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center, maxLines = 3)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ErrorButton("Retry", onRetry)
            ErrorButton("Report", onReport)
        }
    }
}

/** A glass pill on the picture; 44dp tall to touch, as every target is. */
@Composable
private fun ErrorButton(text: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(Modifier.heightIn(min = 44.dp).graphicsLayer { alpha = if (pressed) 0.6f else 1f }.clickable(interaction, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = Color.White, modifier = Modifier.videoGlass(RoundedCornerShape(50)).padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

/** A glyph on the picture over the controls' shade. The touch target is at least 44dp however small it's drawn. [dimmed] shows that it's not enabled. */
@Composable
fun OverlayButton(
    icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    size: Dp = 40.dp, iconSize: Dp = 22.dp, enabled: Boolean = true, dimmed: Boolean = !enabled,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .graphicsLayer { alpha = if (dimmed) 0.35f else 1f }
            .size(maxOf(size, 44.dp))
            // A sheet it opens (settings) grows out of it.
            .sheetOrigin(size / 2)
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).clip(CircleShape).indication(interaction, LocalIndication.current), contentAlignment = Alignment.Center) {
            SwapIcon(icon, contentDescription, Modifier.size(iconSize), Color.White)
        }
    }
}

/** The cue under the position, as Settings has captions look. */
@Composable
fun CaptionsOverlay(captions: CaptionsState, position: MutableLongState, modifier: Modifier = Modifier, large: Boolean = false) {
    if (captions.selected == null || captions.cues.isEmpty()) return
    val now = position.longValue
    val cue = captions.cues.lastOrNull { it.startMs <= now && now < it.endMs } ?: return
    val style by LocalAppState.current.graph.settings.state.collectSlice { Triple(it.captionSize, it.captionLook, it.captionColor) }
    CaptionText(cue.text, style.first, style.second, style.third, modifier, large)
}

@Composable
internal fun CaptionText(text: String, size: CaptionSize, look: CaptionLook, color: CaptionColor, modifier: Modifier = Modifier, large: Boolean = false) {
    val plate = when (look) { CaptionLook.PLATE -> 0.66f; CaptionLook.SOLID -> 1f; CaptionLook.OUTLINE -> 0f }
    val words = MaterialTheme.typography.bodyMedium.copy(
        fontSize = (if (large) 19.sp else 14.sp) * size.scale, lineHeight = (if (large) 25.sp else 19.sp) * size.scale, textAlign = TextAlign.Center,
    )
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = plate)).padding(horizontal = 8.dp, vertical = 3.dp)) {
        if (look == CaptionLook.OUTLINE) Text(
            text, color = Color.Black, modifier = Modifier.clearAndSetSemantics {},
            style = words.copy(drawStyle = Stroke(width = with(LocalDensity.current) { words.fontSize.toPx() } * 0.22f, join = StrokeJoin.Round)),
        )
        Text(text, color = Color(color.argb), style = words)
    }
}
