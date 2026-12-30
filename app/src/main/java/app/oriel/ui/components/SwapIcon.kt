package app.oriel.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import app.oriel.ui.theme.EaseOutCubic
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.midFlight
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch

/** An icon that turns into the next one it's given: the old shrinks away as the new springs out of it. */
@Composable
fun SwapIcon(icon: ImageVector, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    val reduce = LocalReduceAnimation.current
    val swap = remember { Animatable(1f) }
    var shown by remember { mutableStateOf(icon) }
    var gone by remember { mutableStateOf<ImageVector?>(null) }
    LaunchedEffect(icon) {
        if (icon == shown) return@LaunchedEffect
        if (reduce) { shown = icon; return@LaunchedEffect }
        gone = shown
        shown = icon
        swap.snapTo(0f)
        swap.animateTo(1f, Sp.Snappy.unit)
        gone = null
    }
    Box(modifier) {
        gone?.let {
            Icon(
                it, null, tint = tint,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val p = swap.value.coerceIn(0f, 1f)
                    alpha = (1f - p * 1.8f).coerceIn(0f, 1f)
                    scaleX = 1f - 0.5f * p
                    scaleY = scaleX
                    rotationZ = 35f * p
                },
            )
        }
        Icon(
            shown, contentDescription, tint = tint,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val p = swap.value
                if (p == 1f) return@graphicsLayer
                alpha = ((p - 0.2f) * 1.8f).coerceIn(0f, 1f)
                scaleX = 0.5f + 0.5f * p
                scaleY = scaleX
                rotationZ = -35f * (1f - p)
            },
        )
    }
}

/** How far out, in icon widths, the drops fly. */
private const val SPLASH = 1.05f
private const val DROPS = 7

/**
 * A glyph that fills like a glass when it's turned on: [filled] rises behind a wave, and with
 * [splash] a ring of drops leaves the top. Turned off, it drains.
 */
@Composable
fun FillIcon(outline: ImageVector, filled: ImageVector, on: Boolean, splash: () -> Boolean, contentDescription: String?, tint: Color, modifier: Modifier = Modifier) {
    val reduce = LocalReduceAnimation.current
    val level = remember { Animatable(if (on) 1f else 0f) }
    val drops = remember { Animatable(1f) }
    val line = rememberVectorPainter(outline)
    val full = rememberVectorPainter(filled)
    val wave = remember { Path() }
    LaunchedEffect(on) {
        val to = if (on) 1f else 0f
        if (reduce || !splash()) { level.snapTo(to); return@LaunchedEffect }
        if (on) launch { drops.snapTo(0f); drops.animateTo(1f, tween(560, easing = EaseOutCubic)) }
        level.animateTo(to, tween(if (on) 340 else 220, easing = EaseOutCubic))
    }
    val say = if (contentDescription == null) Modifier else Modifier.semantics { this.contentDescription = contentDescription; role = Role.Image }
    Box(
        modifier.then(say).drawBehind {
            fillTo(level.value, line, full, ColorFilter.tint(tint), wave)
            splash(drops.value, tint)
        },
    )
}

/** [full] up to [level], under a wave while it moves, and [line] the rest of the way. */
private fun DrawScope.fillTo(level: Float, line: Painter, full: Painter, ink: ColorFilter, wave: Path) {
    if (level >= 1f) return with(full) { draw(size, colorFilter = ink) }
    with(line) { draw(size, colorFilter = ink) }
    if (level <= 0f) return
    val top = size.height * (1f - level)
    val swell = size.height * 0.16f * midFlight(level)
    wave.rewind()
    wave.moveTo(0f, top)
    wave.cubicTo(size.width * 0.33f, top - swell, size.width * 0.66f, top + swell, size.width, top)
    wave.lineTo(size.width, size.height)
    wave.lineTo(0f, size.height)
    wave.close()
    clipPath(wave) { with(full) { draw(size, colorFilter = ink) } }
}

/** The ring of drops, [p] of the way out and shrinking as they go. */
private fun DrawScope.splash(p: Float, tint: Color) {
    if (p >= 1f) return
    val far = size.width * (0.45f + (SPLASH - 0.45f) * p)
    repeat(DROPS) { i ->
        val a = (i * 360f / DROPS - 90f) * (PI.toFloat() / 180f)
        drawCircle(tint, radius = size.width * 0.075f * (1f - p), center = center + Offset(cos(a) * far, sin(a) * far))
    }
}
