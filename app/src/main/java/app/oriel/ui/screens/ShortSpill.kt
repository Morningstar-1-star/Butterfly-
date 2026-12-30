package app.oriel.ui.screens

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/** The spill is drawn this much smaller and scaled up, so its blur costs next to nothing on each frame of video. */
private const val SMALL = 8f
private const val SOFT = 3f

/** How far the spill laps over the picture, so no line of the page shows between them as they move. */
private const val LAP = 2f

/** Carries the picture on, mirrored and soft, over whatever the [frame] leaves of the page above and below it. */
@Composable
internal fun Modifier.shortSpill(frame: ShortFrame): Modifier {
    val whole = rememberGraphicsLayer()
    val above = rememberGraphicsLayer()
    val below = rememberGraphicsLayer()
    val blur = remember { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BlurEffect(SOFT, SOFT, TileMode.Clamp) else null }
    return drawWithContent {
        val top = frame.top.toPx()
        val foot = top + frame.height.toPx()
        whole.record { this@drawWithContent.drawContent() }
        drawLayer(whole)
        above.renderEffect = blur
        below.renderEffect = blur
        val small = if (blur != null) SMALL else 1f
        spill(whole, above, small, Strip(seam = top, inward = SMALL + 2 * LAP, from = 0f, tall = if (top >= 1f) top + LAP else 0f, picture = foot - top))
        spill(whole, below, small, Strip(seam = foot, inward = -SMALL - 2 * LAP, from = foot - LAP, tall = if (size.height - foot >= 1f) size.height - foot + LAP else 0f, picture = foot - top))
        val head = 96.dp.toPx()
        drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.4f), 1f to Color.Transparent, endY = head), size = Size(size.width, head))
        if (size.height - foot >= 1f) {
            val dim = Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.35f), startY = foot, endY = size.height)
            drawRect(dim, Offset(0f, foot), Size(size.width, size.height - foot))
        }
    }
}

/**
 * A strip [tall] high starting [from] down the page, mirroring a [picture] this high about the [seam] they share.
 * It reads from a little [inward] of the seam: the empty page past it would leave a dark edge.
 */
private class Strip(val seam: Float, val inward: Float, val from: Float, val tall: Float, val picture: Float)

private fun ContentDrawScope.spill(whole: GraphicsLayer, layer: GraphicsLayer, small: Float, strip: Strip) {
    if (strip.tall < 1f || strip.picture < 1f) return
    val stretch = maxOf(1f, strip.tall / strip.picture)
    layer.clip = true
    layer.record(size = IntSize(ceil(size.width / small).toInt(), ceil(strip.tall / small).toInt())) {
        withTransform({
            scale(1f / small, 1f / small, Offset.Zero)
            translate(0f, strip.seam - strip.from)
            scale(1f, -stretch, Offset.Zero)
            translate(0f, -strip.seam - strip.inward)
        }) { drawLayer(whole) }
    }
    withTransform({
        clipRect(0f, strip.from, size.width, strip.from + strip.tall)
        translate(0f, strip.from)
        scale(small, small, Offset.Zero)
    }) { drawLayer(layer) }
}
