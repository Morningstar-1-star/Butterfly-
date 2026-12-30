package app.oriel.ui.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** The ruler's named speeds, evenly spaced on it; a place on the ruler is counted in these. */
internal val SPEED_STOPS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)

/** The finer marks from one stop to the next. */
internal const val MARKS_PER_STOP = 5
internal val LAST_STOP = SPEED_STOPS.lastIndex.toFloat()

/** How near a stop, as a share of the way to the next, still counts as on it: a little more than its marks get. */
private const val STOP_PULL = 0.14f

internal fun placeOf(speed: Float): Float {
    val s = speed.coerceIn(SPEED_STOPS.first(), SPEED_STOPS.last())
    val i = SPEED_STOPS.indexOfLast { it <= s }.coerceAtMost(SPEED_STOPS.lastIndex - 1)
    return i + (s - SPEED_STOPS[i]) / (SPEED_STOPS[i + 1] - SPEED_STOPS[i])
}

/** The speed at [place]: the mark nearest to it, a named one when it's close. */
internal fun speedAt(place: Float): Float {
    val p = place.coerceIn(0f, LAST_STOP)
    val stop = p.roundToInt()
    if (abs(p - stop) <= STOP_PULL) return SPEED_STOPS[stop]
    val i = floor(p).toInt()
    val mark = ((p - i) * MARKS_PER_STOP).roundToInt()
    val exact = SPEED_STOPS[i] + (SPEED_STOPS[i + 1] - SPEED_STOPS[i]) * mark / MARKS_PER_STOP
    return (exact * 100).roundToInt() / 100f
}

fun speedLabel(speed: Float): String = String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

/** What a hold plays at: the faster speed, or, when that's no faster than now, normal. */
internal fun holdFrom(current: Float, fast: Float): Float = if (current >= fast - 0.01f) 1f else fast

/** What's left of the video as a clock on the wall would have it. */
internal fun timeLeft(positionMs: Long, durationMs: Long, speed: Float): Long = ((durationMs - positionMs).coerceAtLeast(0) / speed.coerceAtLeast(0.1f)).toLong()
