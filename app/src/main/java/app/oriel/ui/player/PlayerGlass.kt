package app.oriel.ui.player

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.oriel.ui.components.panelColor
import app.oriel.ui.components.rememberCardTint
import app.oriel.ui.theme.LocalReduceBlur
import app.oriel.util.Thumbnails

private val UNLIT = panelColor(Color.DarkGray.toArgb(), dark = true)

/** What the player's own surfaces are made of: the colour of the video's picture, as its card's panel is. */
internal val LocalPlayerTint = staticCompositionLocalOf<State<Color>> { mutableStateOf(UNLIT) }

/** The colour of [videoId]'s picture; the poster it's read from is on disk already. */
@Composable
internal fun rememberPlayerTint(videoId: String?, dark: Boolean = true): State<Color> =
    rememberCardTint(videoId?.let { Thumbnails.frame(it, 720) }, loaded = true, dark = dark, neutral = if (dark) UNLIT else panelColor(Color.LightGray.toArgb(), dark = false))

/** A control's surface over the video: crisp translucent liquid glass with Fresnel specular sheen and rim, or solid under Reduce transparency. */
@Composable
internal fun Modifier.playerGlass(shape: Shape, alpha: Float = 0.36f): Modifier {
    val tint = LocalPlayerTint.current
    val solid = LocalReduceBlur.current
    val rimBrush = if (solid) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.16f)))
    } else {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.52f),
            0.35f to Color.White.copy(alpha = 0.14f),
            0.78f to Color.White.copy(alpha = 0.08f),
            1f to Color.White.copy(alpha = 0.28f),
        )
    }
    val sheenBrush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.26f),
        0.38f to Color.White.copy(alpha = 0.03f),
        0.78f to Color.Transparent,
        1f to Color.White.copy(alpha = 0.10f),
    )
    return clip(shape)
        .drawBehind {
            drawRect(tint.value, alpha = if (solid) 1f else alpha)
            if (!solid) drawRect(sheenBrush)
        }
        .border(0.9.dp, rimBrush, shape)
}

/**
 * Multi-layer Apple-style circular Liquid Glass treatment for the central Play/Pause/Replay control
 * over video surfaces (matching the app's optical glass aesthetic: shadow halo, translucent dark
 * core, curved Fresnel meniscus, specular crescent, chromatic dispersion edge, and crisp rim).
 */
@Composable
internal fun Modifier.liquidGlassPlayButton(): Modifier {
    val tint = LocalPlayerTint.current
    val solid = LocalReduceBlur.current
    if (solid) {
        return shadow(10.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .drawBehind { drawCircle(tint.value, alpha = 0.94f) }
            .border(1.dp, Color.White.copy(alpha = 0.34f), CircleShape)
    }
    val chromaticRim = Brush.sweepGradient(
        0.00f to Color.White.copy(alpha = 0.68f),
        0.18f to Color(0xFFA6ECFF).copy(alpha = 0.42f),
        0.38f to Color.White.copy(alpha = 0.16f),
        0.58f to Color(0xFFD6B8FF).copy(alpha = 0.34f),
        0.78f to Color.White.copy(alpha = 0.62f),
        1.00f to Color.White.copy(alpha = 0.68f),
    )
    return shadow(
        elevation = 18.dp,
        shape = CircleShape,
        ambientColor = Color.Black.copy(alpha = 0.55f),
        spotColor = Color.Black.copy(alpha = 0.65f),
        clip = false,
    )
        .clip(CircleShape)
        .drawBehind {
            val r = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            // 1. Translucent optical core so the moving video reads softly through the button.
            drawCircle(Color(0xFF0E0E12).copy(alpha = 0.24f), radius = r, center = center)
            drawCircle(tint.value.copy(alpha = 0.18f), radius = r, center = center)
            // 2. Curved Fresnel inner ring (bright edges, clear lens center).
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.Transparent,
                    0.56f to Color.Transparent,
                    0.82f to Color.White.copy(alpha = 0.14f),
                    1.00f to Color.White.copy(alpha = 0.36f),
                    center = center,
                    radius = r,
                ),
                radius = r,
                center = center,
            )
            // 3. Top liquid specular meniscus highlight.
            drawCircle(
                brush = Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = 0.44f),
                    0.26f to Color.White.copy(alpha = 0.12f),
                    0.54f to Color.Transparent,
                    0.84f to Color.Transparent,
                    1.00f to Color.White.copy(alpha = 0.18f),
                ),
                radius = r,
                center = center,
            )
            // 4. Inner chromatic refraction sheen just inside the outer rim.
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF9BE8FF).copy(alpha = 0.24f),
                        Color.Transparent,
                        Color(0xFFE3C4FF).copy(alpha = 0.20f),
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                ),
                radius = (r - 1.5.dp.toPx()).coerceAtLeast(1f),
                center = center,
                style = Stroke(width = 1.4.dp.toPx()),
            )
        }
        .border(1.1.dp, chromaticRim, CircleShape)
}
