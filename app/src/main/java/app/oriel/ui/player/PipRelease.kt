package app.oriel.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import app.oriel.ui.theme.DropletShape
import kotlin.math.abs

/**
 * A throw this fast (per second), mostly sideways and toward the side the window is already on,
 * or mostly down from the bottom half onto the tab bar, puts it away. Slower, or toward the far
 * side, it's a move: it lands in a corner.
 */
internal val PIP_FLING_AWAY = 1400.dp

/** The share of the window that has to be past a side edge (or down over the tab bar) for letting go there to put it away. */
internal const val PIP_AWAY_OVER = 0.5f

internal enum class PipRelease { Land, AwayLeft, AwayRight, AwayDown }

/** Down: the put-away zone over the tab bar, as [pipZoneAt] reports it. */
internal const val PIP_ZONE_DOWN = 2

/**
 * Which put-away zone a window at ([x], [y]), [w] by [h], is in on a screen [screenW] wide whose
 * tab bar starts at [bottomEdge]: -1 left, 1 right, [PIP_ZONE_DOWN] down, 0 none. Past two at
 * once, the one it's further into.
 */
internal fun pipZoneAt(x: Float, y: Float, w: Float, h: Float, screenW: Float, bottomEdge: Float): Int {
    val left = -x / w
    val right = (x + w - screenW) / w
    val down = (y + h - bottomEdge) / h
    val most = maxOf(left, right, down)
    return when {
        most <= PIP_AWAY_OVER -> 0
        most == down -> PIP_ZONE_DOWN
        most == left -> -1
        else -> 1
    }
}

/**
 * Put away only on clear intent: released past a zone (unless thrown back in), or thrown at
 * [flingPx] toward the side it's on, or down from the bottom half. Otherwise it lands in the
 * corner the throw carries it to. A pinch never puts it away.
 */
internal fun pipRelease(
    x: Float, y: Float, w: Float, h: Float, screenW: Float, screenH: Float, bottomEdge: Float,
    vx: Float, vy: Float, flingPx: Float, pinched: Boolean,
): PipRelease {
    if (pinched) return PipRelease.Land
    when (pipZoneAt(x, y, w, h, screenW, bottomEdge)) {
        -1 -> if (vx < flingPx) return PipRelease.AwayLeft
        1 -> if (vx > -flingPx) return PipRelease.AwayRight
        PIP_ZONE_DOWN -> if (vy > -flingPx) return PipRelease.AwayDown
    }
    val sideways = abs(vx) > abs(vy) * 1.5f
    val downward = vy > abs(vx) * 1.5f
    val centre = x + w / 2f
    return when {
        sideways && vx <= -flingPx && centre < screenW / 2f -> PipRelease.AwayLeft
        sideways && vx >= flingPx && centre > screenW / 2f -> PipRelease.AwayRight
        downward && vy >= flingPx && y + h / 2f > screenH / 2f -> PipRelease.AwayDown
        else -> PipRelease.Land
    }
}

/**
 * Held by [zone] (0 to 1) where letting go puts it away, the window shrinks toward the [edge] it's
 * past and dims; liquid, with its [corner] radius in px, it also flattens against that edge like a
 * drop pressed on glass. [at] is its top left in the [area] it's put away from.
 */
internal fun GraphicsLayerScope.pressToEdge(zone: Float, edge: Int, corner: Float?, at: Offset, area: Size) {
    if (zone <= 0.001f) return
    val k = 1f - 0.14f * zone
    scaleX *= k
    scaleY *= k
    alpha *= 1f - 0.45f * zone
    val along = 1f + 0.06f * zone
    val against = 1f - 0.1f * zone
    if (edge == PIP_ZONE_DOWN) {
        transformOrigin = TransformOrigin(0.5f, ((area.height - at.y) / size.height).coerceIn(0f, 1f))
        if (corner == null) return
        scaleX *= along
        scaleY *= against
        shape = DropletShape(corner / scaleX, corner / scaleY, ends = zone * 6.dp.toPx() / scaleY)
    } else {
        val edgeX = if (edge < 0) 0f else area.width
        transformOrigin = TransformOrigin(((edgeX - at.x) / size.width).coerceIn(0f, 1f), 0.5f)
        if (corner == null) return
        scaleX *= against
        scaleY *= along
        shape = DropletShape(corner / scaleX, corner / scaleY, side = zone * 6.dp.toPx() / scaleX)
    }
}
