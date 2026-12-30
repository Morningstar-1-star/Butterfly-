package app.oriel.ui.screens

import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.oriel.ui.theme.smoothstep
import kotlin.math.abs

/** How far the short beneath draws back as the next covers it. */
private const val BACK_SCALE = 0.1f
private const val BACK_DRIFT = 0.76f
private const val BACK_DIM = 0.55f

/** Leaves its page for the next with a flick; a slow drag has to bring it a quarter of the way. */
private const val TURN_AT = 0.25f

/** Where [page] is from the one in view, in pages: above it is positive, gone past; below is negative, still to come. */
internal fun PagerState.past(page: Int): Float = (currentPage - page) + currentPageOffsetFraction

/**
 * Shorts as a stack: the next slides up over the one being left, which sinks back, rounds off and
 * dims under it rather than being pushed out at the same speed.
 */
internal fun Modifier.stacked(pager: PagerState, page: Int): Modifier = this
    .graphicsLayer {
        val past = pager.past(page).coerceIn(-1f, 1f)
        if (past == 0f) return@graphicsLayer
        val radius = 34.dp.toPx() * smoothstep(0f, 0.12f, abs(past))
        if (past > 0f) {
            translationY = past * size.height * BACK_DRIFT
            scaleX = 1f - BACK_SCALE * past
            scaleY = scaleX
        }
        shape = RoundedCornerShape(radius)
        clip = true
    }
    .drawWithContent {
        drawContent()
        val past = pager.past(page).coerceIn(0f, 1f)
        if (past > 0f) drawRect(Color.Black, alpha = BACK_DIM * past)
    }

@Composable
internal fun shortsFling(pager: PagerState, liquid: Boolean): TargetedFlingBehavior =
    if (liquid) PagerDefaults.flingBehavior(pager, snapAnimationSpec = spring(dampingRatio = 0.92f, stiffness = 330f), snapPositionalThreshold = TURN_AT)
    else PagerDefaults.flingBehavior(pager, snapPositionalThreshold = TURN_AT)

/**
 * The page to play: once the finger is off it, the one most in view, without waiting for the
 * snap to come to rest, so the next short is running as it lands.
 */
@Composable
internal fun rememberShownPage(pager: PagerState): IntState {
    val shown = remember(pager) { mutableIntStateOf(pager.currentPage) }
    val held = pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(pager) { snapshotFlow { if (held.value) -1 else pager.currentPage }.collect { if (it >= 0) shown.intValue = it } }
    return shown
}
