package app.oriel.ui.player

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Comment
import kotlin.math.roundToInt

/**
 * NicoNico / Danmaku-style scrolling overlay comments inspired by Morphe patches.
 * Feeds directly from the playing video's YouTube comments and glides smoothly across lanes.
 */
@Composable
fun DanmakuOverlay(
    comments: List<Comment>,
    enabled: Boolean,
    opacity: Float,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled || comments.isEmpty()) return
    val sanitized = remember(comments) {
        comments.mapNotNull { c ->
            val t = c.text.replace('\n', ' ').trim()
            if (t.isBlank()) null else t.take(72)
        }.take(40)
    }
    if (sanitized.isEmpty()) return

    var clockMs by remember(sanitized) { mutableLongStateOf(0L) }
    LaunchedEffect(playing, sanitized) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clockMs += ((now - last) / 1_000_000L).coerceIn(0L, 100L)
            last = now
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val laneCount = 5
        val laneHeight = heightPx * 0.58f / laneCount
        val topMargin = heightPx * 0.12f
        val cycleMs = 9_500L
        val staggerMs = 2_100L

        val style = remember(opacity) {
            TextStyle(
                color = Color.White.copy(alpha = opacity.coerceIn(0.25f, 1f)),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = (opacity * 0.9f).coerceIn(0.2f, 0.95f)),
                    offset = Offset(1.5f, 1.5f),
                    blurRadius = 3f,
                ),
            )
        }

        sanitized.forEachIndexed { idx, text ->
            val elapsed = clockMs - idx * staggerMs
            if (elapsed >= 0L) {
                val loopT = (elapsed % (cycleMs + (sanitized.size * 400L))).toFloat()
                if (loopT in 0f..cycleMs.toFloat()) {
                    val progress = loopT / cycleMs.toFloat()
                    val x = widthPx - progress * (widthPx + widthPx * 0.95f)
                    val lane = idx % laneCount
                    val y = topMargin + lane * laneHeight
                    Text(
                        text = text,
                        style = style,
                        maxLines = 1,
                        modifier = Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) },
                    )
                }
            }
        }
    }
}
