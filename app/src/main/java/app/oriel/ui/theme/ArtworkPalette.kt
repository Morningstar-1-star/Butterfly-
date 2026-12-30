/*
 * Adapted from BitChord's ArtworkPalette.kt (GPL-3.0).
 */
package app.oriel.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind

@Immutable
data class ArtworkPalette(
    val background: Color,
    val wash: Color,
    val elevated: Color,
    val accent: Color,
    val onBackground: Color,
    val onBackgroundVariant: Color,
    val divider: Color,
)

/** The page colour, eased to each new value and painted in the draw phase, so a palette arriving never recomposes what's on top of it. */
fun Modifier.animatedBackground(color: Color): Modifier = composed {
    val spec: AnimationSpec<Color> = if (LocalReduceAnimation.current) snap() else tween(260)
    val shown = animateColorAsState(color, spec, label = "pageBackground")
    drawBehind { drawRect(shown.value) }
}

/** The plain scheme as a palette, for surfaces that share the tinted ones' components. */
@Composable
fun themePalette(): ArtworkPalette {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        ArtworkPalette(
            background = scheme.background, wash = scheme.background, elevated = scheme.surfaceVariant, accent = scheme.primary,
            onBackground = scheme.onBackground, onBackgroundVariant = scheme.onSurfaceVariant, divider = scheme.outline,
        )
    }
}
