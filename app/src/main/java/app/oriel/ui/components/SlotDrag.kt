/*
 * Floating chrome adapted from BitChord (GPL-3.0): FloatingBottomBar.kt,
 * GlassNavBar.kt (standalone Search circle), FrostedTopBar.kt (glass circles,
 * topBarContentPadding) and BottomFadeScrim.kt.
 */
package app.oriel.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.theme.LiquidPill
import app.oriel.ui.theme.project
import app.oriel.ui.theme.rubber
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The mock's `slotDrag`: past the slop the blob follows the finger, rubber-banding at the ends,
 * and lands where the fling projects. [throwV] hands [select] the release speed. Slot i spans
 * [i × step, i × step + width].
 */
internal suspend fun PointerInputScope.slotDrag(
    pill: LiquidPill,
    scope: kotlinx.coroutines.CoroutineScope,
    sign: Float,
    pressGrow: Float,
    step: () -> Float,
    width: () -> Float,
    rest: () -> Int,
    shown: () -> Int,
    reduce: () -> Boolean,
    n: Int,
    haptics: app.oriel.ui.haptics.Haptics,
    throwV: FloatArray,
    select: (Int) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val rowH = size.height.toFloat()
    pill.heightTo(scope, rowH + pressGrow, reduce())
    val tracker = VelocityTracker()
    tracker.addPosition(down.uptimeMillis, down.position)
    var dragging = false
    var moved = Offset.Zero
    var last = down
    var lastSlot = shown()
    // Reading order: right to left, x runs from the right edge.
    fun local(x: Float) = if (sign < 0f) size.width - x else x
    fun pick(c: Float): Int {
        val s = step()
        return if (s <= 0f) rest() else ((c - width() / 2f) / s).roundToInt().coerceIn(0, n - 1)
    }
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (!change.pressed) { last = change; break }
        moved += change.positionChange()
        tracker.addPosition(change.uptimeMillis, change.position)
        if (!dragging && abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y) * 1.2f) dragging = true
        if (dragging) {
            change.consume()
            val s = step()
            val w = width()
            if (s > 0f) {
                val minC = w / 2f
                val maxC = (n - 1) * s + w / 2f
                var c = local(change.position.x)
                val band = 50.dp.toPx()
                c = when {
                    c < minC -> minC - rubber(minC - c, band)
                    c > maxC -> maxC + rubber(c - maxC, band)
                    else -> c
                }
                pill.moveTo(scope, c - w / 2f, c + w / 2f, reduce = reduce())
                val slot = pick(c)
                if (slot != lastSlot) { haptics.play(Haptic.Tick); lastSlot = slot }
            }
        }
        last = change
    }
    pill.heightTo(scope, rowH, reduce())
    if (dragging) {
        val v = tracker.calculateVelocity().x * sign
        val target = pick(local(last.position.x) + project(v, 0.99f) * 0.35f)
        throwV[0] = v
        if (target != shown()) select(target)
        else {
            val l = target * step()
            pill.moveTo(scope, l, l + width(), v, reduce())
            throwV[0] = 0f
        }
    }
}

/** Let go faster than this a second, a [slideDrag] finishes however short it was. */
private val FLICK = 320.dp

/** What a [slideDrag] moves. Positions are in the dragged thing's own coordinates. */
internal class Slide(
    /** How far the finger goes for the whole way, px. */
    val travel: () -> Float,
    val onPress: (down: Boolean) -> Unit,
    val onStart: (at: Offset) -> Unit = {},
    /** [out] is how much of the way it has gone, 0 to 1. */
    val onMove: (out: Float, at: Offset) -> Unit,
    /** Let go: [done] when far or fast enough to finish, at [velocity] ways per second. */
    val onEnd: (done: Boolean, velocity: Float) -> Unit,
)

/**
 * A finger that went down, followed by its moves: what it's on is carried along with it, so
 * positions in the thing's own coordinates shift under it.
 */
private class Track(private val sign: Float, private val travel: () -> Float) {
    private val tracker = VelocityTracker()
    private var gone = Offset.Zero
    private var from = 0f
    var dragging = false
        private set

    /** How much of the way it has gone since the drag began. */
    val out: Float get() = ((gone.x - from) * sign / travel().coerceAtLeast(1f)).coerceIn(0f, 1f)
    val speed: Float get() = tracker.calculateVelocity().x * sign

    fun add(change: PointerInputChange) {
        gone += change.positionChange()
        tracker.addPosition(change.uptimeMillis, gone)
    }

    /** Whether it has just gone far enough sideways to be a drag. */
    fun begins(slop: Float): Boolean {
        if (dragging || abs(gone.x) <= slop || abs(gone.x) <= abs(gone.y)) return false
        from = gone.x
        dragging = true
        return true
    }
}

/** Something slid along by the finger, exactly as far as the finger goes; [sign] is the way it goes. Taps are the clickable's. */
internal suspend fun PointerInputScope.slideDrag(sign: Float, enabled: () -> Boolean, slide: Slide) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val track = Track(sign, slide.travel)
    track.add(down)
    var ended = false
    slide.onPress(true)
    try {
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            track.add(change)
            if (!change.pressed) break
            if (enabled() && track.begins(viewConfiguration.touchSlop)) slide.onStart(change.position)
            if (track.dragging) { change.consume(); slide.onMove(track.out, change.position) }
        }
        ended = true
    } finally {
        slide.onPress(false)
        // Taken away mid-drag, it's let go where it is.
        if (track.dragging && !ended) slide.onEnd(false, 0f)
    }
    if (!track.dragging) return@awaitEachGesture
    val flick = FLICK.toPx()
    val done = track.speed > flick || (track.out > 0.35f && track.speed > -flick / 2f)
    slide.onEnd(done, track.speed / slide.travel().coerceAtLeast(1f))
}
