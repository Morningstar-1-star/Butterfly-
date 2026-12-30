package app.oriel.ui.screens

import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import app.oriel.ui.components.toPx
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.motion
import app.oriel.util.Format
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** How far the line along the bottom stands in from the sides. */
internal val SHORT_CORNER = 20.dp

/** Where a Short has got to, and the finger that may be moving it. */
@OptIn(UnstableApi::class)
@Stable
internal class ShortTime(private val player: ExoPlayer, private val scope: CoroutineScope) {
    private val shown = Animatable(0f)
    private var lastSeek = -1f
    var scrubbing by mutableStateOf(false)
        private set
    var at by mutableFloatStateOf(0f)
        private set
    val progress: Float get() = if (scrubbing) at else shown.value
    val length: Long get() = player.duration.coerceAtLeast(0)

    // Polled ten times a second and glided between, so the line moves on every frame; a loop back
    // to the start jumps rather than running backwards.
    suspend fun follow(active: Boolean, smooth: () -> Boolean) = coroutineScope {
        shown.snapTo(0f)
        while (active && isActive) {
            val d = player.duration
            val p = if (d > 0) (player.currentPosition.toFloat() / d).coerceIn(0f, 1f) else 0f
            if (p < shown.value - 0.05f || scrubbing || !smooth()) shown.snapTo(p)
            else launch { shown.animateTo(p, tween(110, easing = LinearEasing)) }
            delay(100)
        }
    }

    fun seekTo(f: Float): Boolean = seek(f, SeekParameters.EXACT).also { if (it) scope.launch { shown.snapTo(f) } }

    fun grab(f: Float) { scrubbing = true; at = f; seek(f, SeekParameters.CLOSEST_SYNC) }

    /** Keyframe seeks while moving, a few for each second's worth of travel; exact on release. */
    fun drag(by: Float) {
        at = (at + by).coerceIn(0f, 1f)
        if (abs(at - lastSeek) > 0.012f) seek(at, SeekParameters.CLOSEST_SYNC)
    }

    fun release() { seekTo(at); scrubbing = false }

    fun cancel() { scrubbing = false }

    private fun seek(f: Float, how: SeekParameters): Boolean {
        val d = player.duration
        if (d <= 0) return false
        player.setSeekParameters(how)
        player.seekTo((f * d).toLong())
        lastSeek = f
        return true
    }
}

/** The line of time along the bottom: drag along it, or tap it, to seek. It swells while held, and the time shows above it. */
@Composable
internal fun ShortScrubber(time: ShortTime, active: Boolean, modifier: Modifier) {
    val haptics = rememberHaptics()
    val thick by animateFloatAsState(if (time.scrubbing) 1f else 0f, motion(spring(dampingRatio = 0.8f, stiffness = 700f)), label = "scrubThick")
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        if (time.scrubbing) ScrubTime({ time.at }, time.length, Modifier.padding(bottom = 64.dp))
        Box(
            Modifier.fillMaxWidth().height(30.dp)
                .pointerInput(active, time) {
                    if (!active) return@pointerInput
                    // The bar is drawn inset by the frame's corners; touches map onto it, not the full width.
                    val inset = SHORT_CORNER.toPx()
                    val track = (size.width - inset * 2).coerceAtLeast(1f)
                    detectHorizontalDragGestures(
                        onDragStart = { o -> haptics.play(Haptic.Tick); time.grab(((o.x - inset) / track).coerceIn(0f, 1f)) },
                        onDragEnd = time::release,
                        onDragCancel = time::cancel,
                    ) { change, dx -> change.consume(); time.drag(dx / track) }
                }
                .pointerInput(active, time) {
                    if (!active) return@pointerInput
                    val inset = SHORT_CORNER.toPx()
                    detectTapGestures { o ->
                        if (time.seekTo(((o.x - inset) / (size.width - inset * 2).coerceAtLeast(1f)).coerceIn(0f, 1f))) haptics.play(Haptic.Tick)
                    }
                }
                .semantics {
                    contentDescription = "Seek"
                    progressBarRangeInfo = ProgressBarRangeInfo(time.progress, 0f..1f)
                    if (active) setProgress { f -> time.seekTo(f.coerceIn(0f, 1f)); true }
                }
                .drawBehind {
                    val h = (2.dp.toPx() + 4.dp.toPx() * thick)
                    val inset = SHORT_CORNER.toPx()
                    val w = size.width - inset * 2
                    val y = size.height - h - 6.dp.toPx()
                    val r = CornerRadius(h / 2)
                    val f = time.progress
                    drawRoundRect(Color.White.copy(alpha = 0.28f), Offset(inset, y), Size(w, h), r)
                    drawRoundRect(Color.White, Offset(inset, y), Size(w * f, h), r)
                    if (thick > 0f) drawCircle(Color.White, radius = 7.dp.toPx() * thick, center = Offset(inset + w * f, y + h / 2))
                },
        )
    }
}

/** The time over the scrubber, in its own scope: each move of the finger recomposes this, not the page. */
@Composable
private fun ScrubTime(at: () -> Float, durationMs: Long, modifier: Modifier) {
    Text(
        "${Format.durationMs((at() * durationMs).toLong())} / ${Format.durationMs(durationMs)}",
        style = MaterialTheme.typography.headlineSmall.copy(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 12f)),
        color = Color.White, modifier = modifier,
    )
}
