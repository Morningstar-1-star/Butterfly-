package app.oriel.ui.theme

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Clips [draw] to [path], all of [core] being inside it. A clip to a curve is a mask the size of what
 * it cuts, made on the CPU and sent to the GPU whenever the curve changes: for a page, most of a
 * frame. So only the rim is cut with it, and [core] drawn plainly. [draw] runs up to five times, so
 * it should be one layer. [lap] px of overlap hide the joins where the layer is scaled, for what's opaque.
 */
internal fun DrawScope.clipRim(path: Path, core: Rect, lap: Float = 0f, draw: DrawScope.() -> Unit) {
    val left = ceil(core.left)
    val top = ceil(core.top)
    val right = floor(core.right)
    val bottom = floor(core.bottom)
    if (right - left < 1f || bottom - top < 1f) return clipPath(path) { draw() }
    val all = path.getBounds()
    fun rim(l: Float, t: Float, r: Float, b: Float) {
        if (r > l && b > t) clipRect(l, t, r, b) { clipPath(path) { draw() } }
    }
    clipRect(left, top, right, bottom) { draw() }
    rim(floor(all.left), floor(all.top), ceil(all.right), top + lap)
    rim(floor(all.left), bottom - lap, ceil(all.right), ceil(all.bottom))
    rim(floor(all.left), top, left + lap, bottom)
    rim(right - lap, top, ceil(all.right), bottom)
}
