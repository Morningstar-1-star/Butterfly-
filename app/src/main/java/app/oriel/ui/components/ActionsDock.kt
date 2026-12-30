package app.oriel.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.oriel.ui.glass.glassContentColor
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.GLASS_PRESS_SCALE
import app.oriel.ui.theme.GlyphPress
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.pressEffect
import kotlinx.coroutines.launch

private val RowInset = 6.dp

/** One thing to do with what's playing, on the [ActionsDock]. [count] stands beside its glyph, which fills to [filled] while [on]. */
class DockAction(val icon: ImageVector, val label: String, val count: String? = null, val on: Boolean = false, val filled: ImageVector? = null, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * The dock over something playing: what the tab bar is to the app, this is to a video. The
 * actions share its pill, and [last] (the comments) has the circle Search has on the tab bar.
 */
@Composable
fun ActionsDock(actions: List<DockAction>, last: DockAction?, modifier: Modifier = Modifier) {
    Row(
        modifier.windowInsetsPadding(floatingBarInsets).padding(horizontal = BAR_GUTTER).padding(bottom = 2.dp).widthIn(max = BAR_REST_WIDTH).fillMaxWidth().height(TAB_BAR_HEIGHT),
        horizontalArrangement = Arrangement.spacedBy(BAR_SEARCH_GAP),
    ) {
        Row(Modifier.weight(1f).fillMaxHeight().glassSurface(RoundedCornerShape(percent = 50)).padding(horizontal = RowInset), verticalAlignment = Alignment.CenterVertically) {
            actions.forEach { a -> Action(a, Modifier.weight(if (a.count == null) 1f else 1.45f).fillMaxHeight()) }
        }
        last?.let { a ->
            val haptics = rememberHaptics()
            val press = remember { MutableInteractionSource() }
            val ink = glassContentColor()
            Column(
                Modifier.size(TAB_BAR_HEIGHT).pressEffect(press, scale = GLASS_PRESS_SCALE).glassSurface(CircleShape)
                    .clickable(press, indication = null, enabled = a.enabled, role = Role.Button) { haptics.play(Haptic.Tap); a.onClick() }
                    .graphicsLayer { alpha = if (a.enabled) 1f else 0.45f },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Icon(a.icon, a.label, tint = ink, modifier = Modifier.size(if (a.count == null) 24.dp else 22.dp))
                a.count?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun Action(a: DockAction, modifier: Modifier) {
    val haptics = rememberHaptics()
    val ink = glassContentColor()
    val reduce = LocalReduceAnimation.current
    // Turned on, the glyph pops past its size and settles; anything else dips and comes back.
    val pop = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    // Only a tap splashes: on Shorts the same dock serves the next one, liked or not.
    val tapped = remember { booleanArrayOf(false) }
    Row(
        modifier.clickable(null, GlyphPress, enabled = a.enabled, onClickLabel = a.label, role = Role.Button) {
            haptics.play(if (a.on) Haptic.ToggleOff else if (a.filled != null) Haptic.ToggleOn else Haptic.Tap)
            tapped[0] = true
            if (!reduce) scope.launch { pop.animateTo(1f, Sp.Bouncy.unit, initialVelocity = if (a.filled != null && !a.on) 9f else -5f) }
            a.onClick()
        },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val glyph = Modifier.size(24.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
        if (a.filled != null) FillIcon(a.icon, a.filled, a.on, { tapped[0].also { tapped[0] = false } }, a.label, ink, glyph)
        else Icon(a.icon, a.label, tint = ink, modifier = glyph)
        a.count?.let { RollingCount(it, ink, Modifier.padding(start = 6.dp)) }
    }
}

/** A count that rolls to its next value, up as it rises and down as it falls. */
@Composable
internal fun RollingCount(count: String, ink: Color, modifier: Modifier) {
    val reduce = LocalReduceAnimation.current
    AnimatedContent(
        count, modifier,
        transitionSpec = {
            if (reduce) return@AnimatedContent EnterTransition.None togetherWith ExitTransition.None
            val up = digits(targetState) >= digits(initialState)
            slideInVertically { if (up) it else -it } + fadeIn() togetherWith slideOutVertically { if (up) -it else it } + fadeOut()
        },
        label = "count",
    ) { Text(it, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1) }
}

private fun digits(s: String): Long = s.filter(Char::isDigit).toLongOrNull() ?: 0
