package app.oriel.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import app.oriel.ui.navigation.isAt
import app.oriel.ui.navigation.SearchRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.tabRoot
import app.oriel.ui.theme.Sp

/** Where a page stands along the tab bar, Search last; null for a page pushed on one. */
private fun NavBackStackEntry.place(): Int? = tabRoot()?.ordinal ?: Tab.entries.size.takeIf { isSearch() }

internal fun NavBackStackEntry.isRoot(): Boolean = place() != null

private fun NavBackStackEntry.isSearch(): Boolean = destination.isAt(SearchRoute::class)

/**
 * How pages push: the new page slides in whole from the right over the old one, which drifts
 * left and dims toward the black behind it rather than fading away. Push and
 * pop share one spring, as UIKit's do; the dim rides the same one so the two finish together.
 */
internal class PushStyle(val spring: androidx.compose.animation.core.FiniteAnimationSpec<IntOffset>, val dimSpring: androidx.compose.animation.core.FiniteAnimationSpec<Float>, val drift: Float, val liquid: Boolean)

/**
 * iOS push: critically damped, the page beneath drifting a third of the way. Kept here rather
 * than in Motion.kt: it's the one IntOffset spring, and only pushes use it.
 */
internal val ClassicPush = PushStyle(
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 380f, visibilityThreshold = IntOffset.VisibilityThreshold),
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 380f),
    drift = 1f / 3f,
    liquid = false,
)

/** The mock's push: its spring (response 0.5, damping 0.88, a whisker of overshoot), the page beneath drifting 28%. */
internal val LiquidPush = PushStyle(Sp.Push.spec(IntOffset.VisibilityThreshold), Sp.Push.unit, drift = 0.28f, liquid = true)

/** How opaque the page beneath stays over black: about UIKit's dimming in each mode, and the mock's 40% in both. */
internal const val PUSH_DIM_DARK = 0.7f
internal const val PUSH_DIM_LIGHT = 0.88f
internal const val PUSH_DIM_LIQUID = 0.6f

/**
 * The edge swipe's curve. It's seeked by the gesture's progress, so near the start it has to be
 * about linear for the page to stay under the finger; it eases out at the end so a release
 * lands softly instead of stopping dead.
 */
private val SwipeBackEasing = CubicBezierEasing(0.4f, 0.4f, 0.65f, 1f)
private const val SWIPE_BACK_MS = 340

private fun AnimatedContentTransitionScope<NavBackStackEntry>.isTabSwitch(tabSwitchEntry: String?) =
    (initialState.isRoot() && targetState.isRoot()) || targetState.id == tabSwitchEntry

/** Which way the tab bar was moved along: 1 toward its end, -1 toward its start. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.way(): Int =
    if ((targetState.place() ?: 0) < (initialState.place() ?: 0)) -1 else 1

/*
 * Tabs lie side by side in the bar's order, Search after the last: the page on top slides whole
 * from or to its own side over the other, which drifts and dims under it, as a push does.
 * [pulled] is how much of the way in the finger has already brought Search.
 */
internal fun AnimatedContentTransitionScope<NavBackStackEntry>.push(style: PushStyle, forward: Boolean, tabSwitchEntry: String?, dim: Float, pulled: Float = 0f): EnterTransition {
    val way = if (isTabSwitch(tabSwitchEntry)) way() else if (forward) 1 else -1
    val left = if (targetState.isSearch()) 1f - pulled else 1f
    if (forward) return slideInHorizontally(style.spring) { (it * left).toInt() * way }
    return slideInHorizontally(style.spring) { drift(it, style) * -way } + fadeIn(style.dimSpring, initialAlpha = dim)
}

/** The page beneath's offset at full drift, for a page [width] wide. */
private fun drift(width: Int, style: PushStyle): Int = if (style.liquid) -(width * style.drift).toInt() else -width / 3

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pushAway(style: PushStyle, forward: Boolean, tabSwitchEntry: String?, dim: Float): ExitTransition {
    val way = if (isTabSwitch(tabSwitchEntry)) way() else if (forward) 1 else -1
    if (!forward) return slideOutHorizontally(style.spring) { -it * way }
    return slideOutHorizontally(style.spring) { drift(it, style) * way } + fadeOut(style.dimSpring, targetAlpha = dim)
}

internal fun swipeBackIn(style: PushStyle, dim: Float): EnterTransition =
    slideInHorizontally(tween(SWIPE_BACK_MS, easing = SwipeBackEasing)) { drift(it, style) } + fadeIn(tween(SWIPE_BACK_MS, easing = SwipeBackEasing), initialAlpha = dim)

internal fun swipeBackOut(): ExitTransition = slideOutHorizontally(tween(SWIPE_BACK_MS, easing = SwipeBackEasing)) { it }

/** How far a page is out, 0 to 1, once a back gesture is at [progress]. */
internal fun swipedOut(progress: Float): Float = SwipeBackEasing.transform(progress.coerceIn(0f, 1f))

/** The back gesture's progress that has a page [out] of the way: [swipedOut] the other way round. */
internal fun progressFor(out: Float): Float {
    var low = 0f
    var high = 1f
    repeat(12) { val mid = (low + high) / 2f; if (swipedOut(mid) < out) low = mid else high = mid }
    return (low + high) / 2f
}
