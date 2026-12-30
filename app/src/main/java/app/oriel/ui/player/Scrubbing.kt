package app.oriel.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Chapter
import app.oriel.ui.theme.smoothstep
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sign

private const val FULL_UNTIL_DP = 44f
private const val FINEST_FROM_DP = 200f
private const val FINEST = 0.08f
private const val FINE_BELOW = 0.6f
private val MAGNET = 7.dp
private val SWIPE_UP = 48.dp
private val SWIPE_STRAY = 24.dp
private const val SWIPE_MS = 500L
private const val ROUNDING_MS = 12L

/** How much of a finger's sideways way the scrubber takes, [awayDp] from the bar: all of it near it, less and less further off. */
internal fun scrubGain(awayDp: Float): Float = 1f - (1f - FINEST) * smoothstep(FULL_UNTIL_DP, FINEST_FROM_DP, awayDp)

/** [value], or the one of [points] it's within [reach] of. Points close together each hold less. */
internal fun magnet(value: Float, points: List<Float>, reach: Float): Float {
    val nearest = points.minByOrNull { abs(it - value) } ?: return value
    val gap = points.minOf { if (it == nearest) Float.MAX_VALUE else abs(it - nearest) }
    return if (abs(nearest - value) <= min(reach, gap / 3f)) nearest else value
}

/** The moment at [value] of the video. A share this fine can fall just short of the chapter it was taken from; that chapter it is. */
internal fun momentAt(value: Float, durationMs: Long, startsMs: List<Long>): Long {
    val ms = (value.toDouble() * durationMs).roundToLong().coerceIn(0, durationMs.coerceAtLeast(0))
    return startsMs.firstOrNull { it > ms && it - ms <= ROUNDING_MS } ?: ms
}

/** How far short of a point on a bar [width] wide the finger still catches it. */
internal fun Density.magnetReach(width: Float): Float = if (width > 0f) MAGNET.toPx() / width else 0f

/** A scrub under way, on the bar or across the picture: where it is and where it left from. */
@Stable
internal class Scrub {
    var on by mutableStateOf(false)
        private set
    var value by mutableFloatStateOf(0f)
        private set
    /** The finger is far enough off the bar to be moving it finely. */
    var fine by mutableStateOf(false)
    /** Where the video was as the scrub began, 0 to 1 of it. */
    var origin by mutableFloatStateOf(0f)
        private set
    var fromMs = 0L
        private set
    /** The length of the video it began on: another one's by the time it ends isn't seeked. */
    var of = 0L
        private set
    private var starts: List<Long> = emptyList()
    private var fresh = false

    /** What holds the scrubber as it passes: the chapters' starts and the way back. */
    var points: List<Float> = emptyList()
        private set

    fun begin(positionMs: Long, durationMs: Long, chapters: List<Chapter>) {
        fromMs = positionMs
        of = durationMs
        starts = chapters.map { it.startMs }.distinct()
        origin = if (of > 0) (positionMs.toFloat() / of).coerceIn(0f, 1f) else 0f
        points = if (of > 0) starts.filter { it > 0 }.map { it.toFloat() / of } + origin else emptyList()
        value = origin
        fine = false
        fresh = true
        on = true
    }

    /** Whether going to [to] crossed into another chapter or came back to where it began: worth a tick. */
    fun move(to: Float): Boolean {
        val before = value
        value = to
        // Going to the finger as it lands is no crossing.
        if (fresh) return false.also { fresh = false }
        return chapterOf(before) != chapterOf(to) || (to == origin && before != origin)
    }

    private fun chapterOf(value: Float): Int = moment(value).let { ms -> starts.indexOfLast { it <= ms } }

    private fun moment(value: Float): Long = momentAt(value, of, starts)

    fun moment(): Long = moment(value)

    /** Where to seek to, or null when it ended back where it began or over another video. */
    fun end(durationMs: Long): Long? {
        cancel()
        return if (durationMs != of || of <= 0 || value == origin) null else moment()
    }

    fun cancel() {
        on = false
        fine = false
    }
}

/** What the bar does with a finger on it. */
internal class ScrubTouches(val drag: (Boolean) -> Unit, val fine: (Boolean) -> Unit, val move: (Float) -> Unit, val finished: () -> Unit)

/**
 * The bar's own touches: it goes to the finger, and follows it, finer the further off the bar the
 * finger drifts and coming back under it once it's near again.
 */
internal suspend fun PointerInputScope.detectScrub(middle: () -> Float, points: () -> List<Float>, on: ScrubTouches) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val width = size.width.toFloat()
    on.drag(true)
    var at = down.position.x
    on.move((at / width).coerceIn(0f, 1f))
    down.consume()
    var along = 0f
    var strayed = false
    var last = down
    var lifted = false
    try {
        while (true) {
            val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            last = pointer
            // A cancelled gesture ends in an event made up for it, already consumed.
            val ended = !pointer.pressed
            lifted = ended && !pointer.isConsumed
            val moved = pointer.positionChange()
            pointer.consume()
            if (ended) break
            if (moved == Offset.Zero) continue
            along += abs(moved.x)
            strayed = strayed || (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop
            val gain = scrubGain(abs(pointer.position.y - middle()) / density)
            on.fine(gain < FINE_BELOW)
            at = follow(at, moved.x, pointer.position.x, gain).coerceIn(0f, width)
            val to = at / width
            on.move(if (strayed && gain > 0.99f) magnet(to, points(), magnetReach(width)) else to)
        }
        if (lifted && !swipedUp(down, last, along)) on.finished()
    } finally {
        on.drag(false)
    }
}

/** Lifted well above the bar at once, having hardly moved along it: a swipe up the screen that began here, not a seek. */
private fun Density.swipedUp(down: PointerInputChange, last: PointerInputChange, along: Float): Boolean =
    down.position.y - last.position.y >= SWIPE_UP.toPx() && along < SWIPE_STRAY.toPx() && last.uptimeMillis - down.uptimeMillis < SWIPE_MS

/** Where a scrubber at [at] goes as the finger moves [by] to [finger]: near the bar it also makes up what it fell behind while fine. */
internal fun follow(at: Float, by: Float, finger: Float, gain: Float): Float {
    val next = at + by * gain
    if (gain < 0.99f) return next
    val behind = finger - next
    return next + sign(behind) * min(abs(behind), abs(by))
}
