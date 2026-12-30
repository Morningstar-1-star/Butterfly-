package app.oriel.ui.player

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Comment
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.toPx
import kotlin.math.exp

/** The video the comments are about: how long it runs, where it is, and a way to move it. */
@Stable
internal class CommentClock(val duration: Long, val position: LongState, val seek: (Long) -> Unit)

/** A comment and the first moment of the video it names. */
@Immutable
internal class TimedComment(val comment: Comment, val at: Long)

private const val SAMPLES = 72
private const val SPREAD = 0.028f

/** Where in the video people comment: the higher it stands, the more of them, with a line at the moment playing. */
@Composable
internal fun CommentRidge(timed: List<TimedComment>, clock: CommentClock) {
    val heights = remember(timed, clock.duration) { ridge(timed, clock.duration) }
    val rest = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f)
    val gone = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    val now = MaterialTheme.colorScheme.primary
    Spacer(
        Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER).padding(bottom = 6.dp).height(44.dp)
            .pointerInput(clock) { detectTapGestures { clock.seek((it.x / size.width * clock.duration).toLong()) } }
            .drawWithCache {
                val path = Path().apply {
                    moveTo(0f, size.height)
                    heights.forEachIndexed { i, h -> lineTo(size.width * i / (SAMPLES - 1), size.height * (1f - 0.92f * h)) }
                    lineTo(size.width, size.height)
                    close()
                }
                onDrawBehind {
                    val x = size.width * (clock.position.longValue.toFloat() / clock.duration).coerceIn(0f, 1f)
                    drawPath(path, rest)
                    clipRect(right = x) { drawPath(path, gone) }
                    drawRect(now, Offset(x - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
                }
            },
    )
}

private fun ridge(timed: List<TimedComment>, duration: Long): FloatArray {
    val h = FloatArray(SAMPLES) { i ->
        val x = i / (SAMPLES - 1f)
        timed.fold(0f) { sum, c -> val d = (x - c.at.toFloat() / duration) / SPREAD; sum + exp(-d * d) }
    }
    val most = h.max().coerceAtLeast(0.001f)
    return FloatArray(SAMPLES) { 0.06f + 0.94f * h[it] / most }
}

/** Brings the comment about the moment playing to the top as the video reaches it, unless the list is being read. */
@Composable
internal fun FollowClock(timed: List<TimedComment>, clock: CommentClock, list: LazyListState) {
    val reached by remember(timed, clock) { derivedStateOf { timed.indexOfLast { it.at <= clock.position.longValue } } }
    LaunchedEffect(reached) { if (reached >= 0 && !list.isScrollInProgress) list.animateScrollToItem(reached) }
}
