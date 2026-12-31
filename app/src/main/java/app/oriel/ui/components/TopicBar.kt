package app.oriel.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Chip
import app.oriel.data.FeedLayout
import app.oriel.ui.glass.backdrop.effects.InnerLens
import app.oriel.ui.glass.glassContentColor
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

private val BAR_HEIGHT = 44.dp

/** Home's topics in one glass bar that floats over the feed, and beside it how much of the feed shows at once. */
@Composable
fun TopicBar(chips: List<Chip>, onSelect: (Chip) -> Unit, layout: FeedLayout, onLayout: () -> Unit, modifier: Modifier = Modifier, onSources: (() -> Unit)? = null) {
    val haptics = rememberHaptics()
    val ink = glassContentColor()
    val selected = chips.indexOfFirst { it.selected }
    val blob = rememberSelectionBlob(chips.size, selected)
    val reduce = LocalReduceAnimation.current
    val dark = LocalIsDark.current
    val lens = ink.copy(alpha = if (dark) 0.16f else 0.09f)
    val scroll = rememberScrollState()
    val target = blob.bounds.getOrNull(selected)
    val gutter = with(LocalDensity.current) { 4.dp.toPx() }
    // The chosen topic lies under a second lens, which travels with the row as it scrolls.
    val place: InnerLens.() -> Unit = {
        if (selected < 0 || !blob.placed) clear() else {
            val b = blob.outline(reduce).getBounds().translate(gutter - scroll.value, 0f)
            set(b.left, b.top, b.right, b.bottom)
        }
    }
    LaunchedEffect(selected, target) {
        if (target == null || target.width <= 0f || scroll.viewportSize == 0) return@LaunchedEffect
        val middle = (target.center.x - scroll.viewportSize / 2f).toInt().coerceIn(0, scroll.maxValue)
        if (reduce) scroll.scrollTo(middle) else scroll.animateScrollTo(middle)
    }
    Row(modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = FEED_GAP, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(FEED_GAP)) {
        val shape = RoundedCornerShape(50)
        Box(Modifier.weight(1f).height(BAR_HEIGHT).then(if (chips.isEmpty()) Modifier else Modifier.glassSurface(shape, lens = place).clip(shape))) {
            Row(
                Modifier.horizontalScroll(scroll).padding(horizontal = 4.dp).selectableGroup()
                    .onPlaced { blob.row = it }
                    .drawBehind { if (selected >= 0 && blob.placed) {
                        val lit = blob.outline(reduce)
                        drawPath(lit, lens)
                        if (dark) drawPath(lit, LENS_RIM, style = Stroke(1.dp.toPx()))
                    } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                chips.forEachIndexed { i, chip -> Topic(chip, ink, Modifier.padding(vertical = 4.dp).onPlaced { blob.report(i, it) }) { haptics.play(Haptic.Select); blob.go(i); onSelect(chip) } }
            }
        }
        onSources?.let {
            GlassCircleButton(
                OrielIcons.Stream,
                "Sources", it, iconSize = 20.dp,
            )
        }
        GlassCircleButton(
            layoutIcon(layout),
            "Feed layout: ${layout.label}", onLayout, iconSize = 21.dp,
        )
    }
}

@Composable
private fun Topic(chip: Chip, ink: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        Modifier.height(BAR_HEIGHT).selectable(chip.selected, remember { MutableInteractionSource() }, indication = null, role = Role.Tab, onClick = onClick)
            .then(modifier).padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            chip.title, maxLines = 1, color = ink.copy(alpha = if (chip.selected) 1f else 0.78f),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (chip.selected) FontWeight.W600 else FontWeight.W500),
        )
    }
}

/** How far the feed gives under two fingers before it turns into the next layout. */
private const val GIVE = 0.10f
private const val TURN_OUT = 1.28f
private const val TURN_IN = 0.80f

/**
 * A pinch on the feed: it swells or draws in under the fingers, and past a point turns into the
 * next layout, arriving from the size the fingers left it at. Only its layer moves; the rows are
 * laid out once per turn.
 */
@Stable
class FeedPinch(private val scope: CoroutineScope) {
    internal val scale = Animatable(1f)
    internal val alpha = Animatable(1f)

    /** The new layout is in place: let it settle from slightly bigger ([direction] 1, fewer cards) or smaller. */
    fun arrive(direction: Int, reduce: Boolean) {
        if (reduce) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { scale.snapTo(1f - 0.06f * direction); scale.animateTo(1f, Sp.Bouncy.unit) }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { alpha.snapTo(0.35f); alpha.animateTo(1f, androidx.compose.animation.core.tween(180)) }
    }

    internal fun follow(zoom: Float) {
        val out = (zoom - 1f) / (if (zoom > 1f) TURN_OUT - 1f else 1f - TURN_IN)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { scale.snapTo(1f + out.coerceIn(-1f, 1f) * GIVE) }
    }

    internal fun release() {
        scope.launch { scale.animateTo(1f, Sp.Bouncy.unit) }
    }
}

@Composable
fun rememberFeedPinch(): FeedPinch {
    val scope = rememberCoroutineScope()
    return remember { FeedPinch(scope) }
}

/** [onTurn] gets 1 for bigger cards, -1 for more of them, and says whether there was a layout to turn to. */
@Composable
fun Modifier.feedPinch(pinch: FeedPinch, onTurn: (Int) -> Boolean): Modifier {
    val turn = rememberUpdatedState(onTurn)
    return this
        .pointerInput(pinch) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var zoom = 1f
                var pinching = false
                do {
                    // Before the list sees them: two fingers are a pinch, not a scroll.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2) {
                        zoom *= event.calculateZoom()
                        pinching = true
                        event.changes.forEach { it.consume() }
                        val way = if (zoom > TURN_OUT) 1 else if (zoom < TURN_IN) -1 else 0
                        if (way != 0) {
                            zoom = 1f
                            if (!turn.value(way)) pinch.release()
                        } else if (!pinch.alpha.isRunning) pinch.follow(zoom)
                    } else if (pinching) event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                if (pinching) pinch.release()
            }
        }
        .graphicsLayer {
            scaleX = pinch.scale.value
            scaleY = pinch.scale.value
            alpha = pinch.alpha.value
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
}
