package app.oriel.ui.player

import android.app.Activity
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.dp
import app.oriel.ui.components.OrielIcons
import kotlin.math.abs
import kotlin.math.roundToInt

/** What a drag on the fullscreen picture does, besides the shelf and the way out, which are the picture's own. */
internal enum class ScreenDrag { Seek, Brightness, Volume, Speed }

/** The share of the width at each side that swipes for brightness and volume, when that's on. */
private const val LEVEL_SIDE = 0.22f
/** The top band where horizontal swiping smoothly adjusts playback speed. */
private const val SPEED_BAND = 0.22f

/** Which drag a finger down at ([x], [y]) of ([width], [height]) has begun; null leaves it to the picture. */
internal fun screenDrag(moved: Offset, x: Float, y: Float, width: Float, height: Float, seeks: Boolean, levels: Boolean): ScreenDrag? = when {
    abs(moved.x) > abs(moved.y) * 1.2f -> when {
        levels && y < height * SPEED_BAND -> ScreenDrag.Speed
        seeks -> ScreenDrag.Seek
        else -> null
    }
    !levels -> null
    x < width * LEVEL_SIDE -> ScreenDrag.Brightness
    x > width * (1f - LEVEL_SIDE) -> ScreenDrag.Volume
    else -> null
}

/** How much of the video a drag across the whole screen moves through: fine in a short one, still useful in a long one. */
internal fun seekSpan(durationMs: Long): Long = (durationMs / 4).coerceIn(90_000L, 900_000L).coerceAtMost(durationMs)

/** Where a sideways drag over [across] of the screen's width ends up, from [fromMs] in a video [durationMs] long: 0 to 1 of it. */
internal fun dragSeek(fromMs: Long, across: Float, durationMs: Long): Float =
    if (durationMs <= 0) 0f else ((fromMs + across * seekSpan(durationMs)) / durationMs).coerceIn(0f, 1f)

/**
 * One finger's drag, once [pick] claims it as it passes the slop. It sees each move before the
 * picture's own drag does, and takes the ones it claims from it. A second finger cancels.
 */
internal suspend fun PointerInputScope.detectScreenDrag(
    pick: (moved: Offset, from: Offset) -> ScreenDrag?,
    onDrag: (ScreenDrag, moved: Offset) -> Unit,
    onEnd: (ScreenDrag, cancelled: Boolean) -> Unit,
) = awaitEachGesture {
    // On a button too: a press that turns into a drag was never a press.
    val down = awaitFirstDown(requireUnconsumed = false)
    var drag: ScreenDrag? = null
    var over = Offset.Zero
    var done = false
    try {
        while (true) {
            val change = nextOf(down.id) ?: break
            done = !change.pressed
            val moved = change.position - down.position
            if (drag == null) {
                if (done) break
                if (moved.getDistance() < viewConfiguration.touchSlop) continue
                drag = pick(moved, down.position) ?: break
                over = moved
            }
            change.consume()
            if (done) break
            // From where it was claimed, so nothing jumps by the slop.
            onDrag(drag, moved - over)
        }
    } finally {
        drag?.let { onEnd(it, !done) }
    }
}

/** The next change of the finger [id], or null once something else has it or another finger is down. */
private suspend fun AwaitPointerEventScope.nextOf(id: PointerId): PointerInputChange? {
    val changes = awaitPointerEvent().changes
    return changes.firstOrNull { it.id == id }?.takeIf { !it.isConsumed && changes.none { other -> other.id != id && other.pressed } }
}

/** The screen's brightness and the phone's volume under a finger, 0 to 1. */
@Stable
internal class ScreenLevels(private val activity: Activity) {
    private val audio = activity.getSystemService(AudioManager::class.java)
    var showing by mutableStateOf<ScreenDrag?>(null)
        private set
    var level by mutableFloatStateOf(0f)
        private set
    private var from = 0f

    fun begin(kind: ScreenDrag) {
        from = if (kind == ScreenDrag.Volume) volume() else brightness()
        level = from
        showing = kind
    }

    /** [up] is how far the finger has gone up, as a share of the screen's height; most of it is the whole range. */
    fun move(up: Float) {
        val to = (from + up / 0.8f).coerceIn(0f, 1f)
        if (to == level) return
        level = to
        if (showing == ScreenDrag.Volume) setVolume(to) else setBrightness(to.coerceAtLeast(0.01f))
    }

    fun end() {
        showing = null
    }

    /** Gives the screen back to the phone's own brightness. */
    fun letGo() = setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)

    private fun volume(): Float = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    private fun setVolume(to: Float) {
        val step = (to * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
        // Do Not Disturb can refuse it.
        if (step != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
    }

    private fun brightness(): Float = activity.window.attributes.screenBrightness.takeIf { it >= 0f }
        ?: (Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f).coerceIn(0f, 1f)

    private fun setBrightness(to: Float) {
        val window = activity.window
        if (window.attributes.screenBrightness != to) window.attributes = window.attributes.also { it.screenBrightness = to }
    }
}

/** The level under the finger, as a capsule filling from its foot; its glyph turns dark where it's filled. */
@Composable
internal fun LevelGauge(kind: ScreenDrag, level: () -> Float, modifier: Modifier = Modifier) {
    Box(
        modifier.size(46.dp, 156.dp).playerGlass(CircleShape)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Icon(
            if (kind == ScreenDrag.Volume) OrielIcons.Volume else OrielIcons.Brightness, null, tint = Color.White,
            modifier = Modifier.padding(bottom = 14.dp).size(22.dp),
        )
        // Difference against white: what's under the fill is inverted, the glyph with it.
        Box(Modifier.matchParentSize().drawBehind {
            val filled = size.height * level()
            drawRect(Color.White, Offset(0f, size.height - filled), Size(size.width, filled), blendMode = BlendMode.Difference)
        })
    }
}
