package app.oriel.ui.screens

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A short's page: [width] by [height], with the dock's [bar] at its foot and the [status] bar at its head. */
@Immutable
internal data class ShortRoom(val width: Dp, val height: Dp, val bar: Dp, val status: Dp)

/** Where a short's picture goes on its page: [width] by [height], [top] down from the top. */
@Immutable
internal data class ShortFrame(val width: Dp, val height: Dp, val top: Dp)

internal const val PORTRAIT = 9f / 16f

/** How much taller than whole a picture may grow to fill the page: about 3% off each side. */
private const val GROW = 1.07f

/** The picture of [aspect] (width over height) as full as it goes, standing on the dock where there's room to. */
internal fun ShortRoom.frame(aspect: Float = PORTRAIT): ShortFrame {
    val whole = width / aspect
    if (whole >= height) return ShortFrame(height * aspect, height, 0.dp)
    val room = height - bar
    if (whole >= room) return ShortFrame(width, whole, 0.dp)
    val tall = minOf(room, whole * GROW)
    val left = room - tall
    return ShortFrame(width, tall, maxOf(left / 2, minOf(left, status)))
}
