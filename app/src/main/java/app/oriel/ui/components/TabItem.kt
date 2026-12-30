/*
 * Adapted from BitChord (GPL-3.0): FloatingBottomBar.kt.
 */
package app.oriel.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.GlassSpring
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.PressHighlight
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.fade
import app.oriel.ui.theme.motion
import kotlinx.coroutines.launch

private val TAB_VERTICAL_PADDING = 13.dp
internal val TAB_ICON = 26.dp

/** A tab's icon and label give under the finger, the stretch of the indicator aside (liquid motion off). */
private val TabPress = PressHighlight(Color.Transparent, strength = 0f, scale = 0.92f)

@Composable
internal fun TabItem(
    tab: BottomTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedTint: Color? = null,
    unselectedTint: Color? = null,
) {
    val scale = animateFloatAsState(if (selected) 1.08f else 1f, motion(GlassSpring), label = "tabScale")
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceAnimation.current
    val hop = remember { Animatable(1f) }
    val tap = {
        if (!selected) haptics.play(Haptic.Select)
        if (!reduce) scope.launch { hop.animateTo(1f, Sp.Bouncy.unit, initialVelocity = -6f) }
        onClick()
    }
    // Read only where it's drawn, so a tab change's fade doesn't recompose the bar every frame.
    val tint = animateColorAsState(
        if (selected) selectedTint ?: MaterialTheme.colorScheme.primary else unselectedTint ?: MaterialTheme.colorScheme.onSurfaceVariant,
        fade(200), label = "tabTint",
    )
    // Icons alone, as iOS 26's compact bar: the tab's name is its description for TalkBack.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            // Liquid, the blob under it answers the finger instead.
            .then(
                if (LocalLiquidMotion.current) Modifier.selectable(selected, remember { MutableInteractionSource() }, indication = null, role = Role.Tab, onClick = tap)
                else Modifier.selectable(selected, null, TabPress, role = Role.Tab, onClick = tap),
            )
            .semantics { contentDescription = tab.label }
            .padding(vertical = TAB_VERTICAL_PADDING, horizontal = 2.dp),
    ) {
        TabGlyph(tab, Modifier.size(TAB_ICON).graphicsLayer { scaleX = scale.value * hop.value; scaleY = scaleX }) { tint.value }
    }
}

/** The tab's line glyph, or the face of whoever is signed in. */
@Composable
internal fun TabGlyph(tab: BottomTab, modifier: Modifier, tint: () -> Color) {
    if (tab.avatar != null) return Avatar(tab.avatar, TAB_ICON, modifier)
    val glyph = rememberVectorPainter(tab.icon)
    Box(modifier.drawBehind { with(glyph) { draw(size, colorFilter = ColorFilter.tint(tint())) } })
}

/** The light on the lens's edge, from the upper left and caught again opposite. */
internal val LENS_RIM = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.62f), 0.32f to Color.White.copy(alpha = 0.12f),
    0.68f to Color.White.copy(alpha = 0.10f), 1f to Color.White.copy(alpha = 0.42f),
)

internal fun Dp.toPx(density: Density): Float = with(density) { toPx() }
