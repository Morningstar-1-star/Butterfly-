package app.oriel.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.oriel.ui.theme.ArtworkPalette
import app.oriel.ui.theme.gooEffect
import app.oriel.ui.theme.goo
import app.oriel.ui.theme.metaballNeck
import app.oriel.ui.theme.smoothstep
import kotlin.math.roundToInt

/**
 * The mock's dock goo: as the picture leaves the window's place at [rest] (rising to [full], or
 * the window pulled away by [pan]), a droplet stays behind there, shrinking, tied to the picture
 * by a tail that thins and snaps a third of the way. Fused by the goo layer on Android 12 and up;
 * below, a metaball neck joins them. Composed only meanwhile.
 */
@Composable
internal fun DockDrop(
    rest: Box4,
    full: Box4,
    screen: Box4,
    travel: Float,
    panning: Boolean,
    pan: () -> Offset,
    progress: () -> Float,
    palette: ArtworkPalette,
) {
    val density = LocalDensity.current
    val gooBlur = with(density) { 6.dp.toPx() }
    val fx = remember(gooBlur) { gooEffect(gooBlur) }
    // The mock paints the droplet in the video's own colours (a 135° gradient of its two).
    val color = Brush.linearGradient(listOf(palette.accent.copy(alpha = 1f), palette.wash.copy(alpha = 1f)))
    val neck = remember { Path() }
    // The layer covers the dock and where the picture is until the tail has snapped, no more.
    val reach = rest.lerpTo(full, 0.45f)
    val pad = with(density) { 40.dp.toPx() } + if (panning) travel * 0.45f else 0f
    val gl = (minOf(rest.x, reach.x) - pad).coerceAtLeast(0f)
    val gt = (minOf(rest.y, reach.y) - pad).coerceAtLeast(0f)
    val gr = (maxOf(rest.x + rest.w, reach.x + reach.w) + pad).coerceAtMost(screen.w)
    val gb = (maxOf(rest.y + rest.h, reach.y + reach.h) + pad).coerceAtMost(screen.h)
    Box(
        Modifier
            .layout { m, c ->
                val pl = m.measure(Constraints.fixed((gr - gl).roundToInt().coerceAtLeast(1), (gb - gt).roundToInt().coerceAtLeast(1)))
                layout(c.maxWidth, c.maxHeight) { pl.place(gl.roundToInt(), gt.roundToInt()) }
            }
            .goo(fx)
            .drawBehind {
                val drag = if (panning) pan() else Offset.Zero
                val e = if (panning) (drag.getDistance() / travel) else progress().coerceIn(0f, 1f)
                val at = if (panning) Box4(rest.x + drag.x, rest.y + drag.y, rest.w, rest.h) else rest.lerpTo(full, e)
                val k = 1f - smoothstep(0f, 0.28f, e)
                val bw = rest.w * k
                val bh = rest.h * k
                // Shrinking about a point 85% down, as the mock's blob does.
                val bx = rest.x + (rest.w - bw) / 2f - gl
                val by = rest.y + (rest.h - bh) * 0.85f - gt
                if (k > 0f) drawRoundRect(color, Offset(bx, by), Size(bw, bh), CornerRadius(PIP_CORNER.toPx() * k))
                val tr = 30.dp.toPx() * (1f - smoothstep(0.08f, 0.42f, e))
                val tx = at.x + at.w / 2f - gl
                val ty = if (panning) at.y + at.h / 2f - gt else at.y + at.h - 10.dp.toPx() - gt
                if (tr > 0f) drawCircle(color, tr, Offset(tx, ty))
                // No goo below Android 12: the tail is joined to the drop by a neck instead.
                if (fx == null && k > 0f && tr > 0f) {
                    val br = minOf(bw, bh) / 2f
                    if (metaballNeck(neck, bx + bw / 2f, by + bh / 2f, br, tx, ty, tr, maxDistance = br + tr + travel * 0.3f)) drawPath(neck, color)
                }
            },
    )
}
