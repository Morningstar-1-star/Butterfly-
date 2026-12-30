package app.oriel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.oriel.ui.components.LocalDock
import app.oriel.ui.theme.EDGE_STEPS
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.SmoothedVelocity
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.liquidEdgeCurve
import app.oriel.ui.theme.liquidEdgeX
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * The system back swipe as it happens: where the finger is, and the mock's `pd`, how far (px) the
 * page's edge is dented under it. Read only while drawing.
 */
@Stable
internal class BackSwipe {
    var active = false
    var touchY by mutableFloatStateOf(0f)
    val dent = Animatable(0f)
    val speed = SmoothedVelocity()
}

@Composable
internal fun rememberBackSwipe(enabled: Boolean): BackSwipe {
    val swipe = remember { BackSwipe() }
    val owner = LocalNavigationEventDispatcherOwner.current
    val density = LocalDensity.current.density
    LaunchedEffect(owner, enabled) {
        if (!enabled) return@LaunchedEffect
        val dispatcher = owner?.navigationEventDispatcher ?: return@LaunchedEffect
        coroutineScope {
            dispatcher.transitionState.collect { state ->
                if (state is NavigationEventTransitionState.InProgress) {
                    val e = state.latestEvent
                    swipe.touchY = e.touchY
                    if (!swipe.active) {
                        swipe.active = true
                        swipe.speed.reset()
                    }
                    swipe.speed.add(android.os.SystemClock.uptimeMillis(), e.touchX / density)
                    val depth = (12f + (abs(swipe.speed.velocity) * 0.02f).coerceIn(0f, 26f)) * density
                    launch { swipe.dent.animateTo(depth, Sp.Snappy.px) }
                } else if (swipe.active) {
                    swipe.active = false
                    launch { swipe.dent.animateTo(0f, Sp.Jelly.px) }
                }
            }
        }
    }
    return swipe
}

/** Where a page is in its slide, from its place on the screen, and which way it's going. */
private class PageEdge {
    var x by mutableFloatStateOf(0f)
    var top = 0f
    var forward = false
    /** This slide is (or was) under a back swipe's finger: its edge dents there, not mid-page. */
    var byFinger = false
    /** The slide's speed, px per second (negative moving left, as a push does). */
    val speed = SmoothedVelocity()

    fun moved(newX: Float, newTop: Float, width: Float, swiping: Boolean) {
        speed.add(android.os.SystemClock.uptimeMillis(), newX)
        if (newX < x - 0.5f) forward = true else if (newX > x + 0.5f) forward = false
        top = newTop
        if (swiping && newX > 0f) byFinger = true
        // At rest (on screen, or off it to the right) the next slide starts afresh.
        if (newX <= 0.5f || newX >= width - 0.5f) byFinger = swiping && newX > 0f
        x = newX
    }

    /** How far the edge curves now: positive bulges, negative dents. */
    fun depth(swipe: BackSwipe, maxDent: Float, maxBulge: Float): Float {
        val d = if (byFinger) -swipe.dent.value else 0f
        // Held by the finger, the mock's page has no speed of its own; let go, it does.
        val v = if (swipe.active && byFinger) 0f else (-speed.velocity * 0.012f).coerceIn(-maxDent, maxBulge)
        return d + v
    }

    /** Where down the edge the curve is centred. */
    fun focus(swipe: BackSwipe, height: Float) = if (byFinger) (swipe.touchY - top).coerceIn(0f, height) else height * 0.45f
}

/** Drifts and dims as a page under a push does, for Search drawn [pull] of the way in over it. */
private fun GraphicsLayerScope.giveWay(pull: Float) {
    if (pull <= 0f) return
    translationX = -pull * size.width * LiquidPush.drift
    alpha = 1f - (1f - PUSH_DIM_LIQUID) * pull
}

/**
 * A page with the mock's soft `edgePath` edge: bulges with push speed, dents under a back swipe.
 * Only how the layer is drawn changes, in the draw phase. While [shaped], the content draws its own
 * outline, which can reach past the page, so the page has no edge.
 */
@Composable
internal fun LiquidPage(swipe: BackSwipe, shaped: () -> Boolean = { false }, content: @Composable () -> Unit) {
    if (!LocalLiquidMotion.current) return content()
    val edge = remember { PageEdge() }
    val dock = LocalDock.current
    // Made while Search is being drawn in, this is Search.
    val under = remember { !dock.pulling }
    val density = LocalDensity.current
    val maxBulge = with(density) { 40.dp.toPx() }
    val maxDent = with(density) { 30.dp.toPx() }
    val spread = with(density) { 150.dp.toPx() }
    val shadowWidth = with(density) { 10.dp.toPx() }
    val cut = remember { Path() }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { val at = it.positionInRoot(); edge.moved(at.x, at.y, it.size.width.toFloat(), swipe.active) }
            .drawBehind {
                if (edge.x <= 0.5f || shaped()) return@drawBehind
                edgeShade(edge.depth(swipe, maxDent, maxBulge), edge.focus(swipe, size.height), spread, shadowWidth * 1.2f)
            }
            .graphicsLayer {
                val w = size.width
                if (w <= 0f) return@graphicsLayer
                if (under) giveWay(dock.pull.value)
            }
            .drawWithContent {
                val straight = edge.x / size.width <= 0.001f || shaped()
                cutToEdge(cut, if (straight) 0f else edge.depth(swipe, maxDent, maxBulge), edge.focus(swipe, size.height), spread)
            }
            .graphicsLayer { },
    ) { content() }
}

/**
 * Draws the page cut to its curved edge. The curve cuts only the strip it reaches into: as a clip
 * on the whole page, it's a mask the size of the screen, made again every frame.
 */
private fun ContentDrawScope.cutToEdge(cut: Path, depth: Float, focusY: Float, spread: Float) {
    if (abs(depth) < 0.5f) return drawContent()
    val reach = ceil(abs(depth))
    clipRect(left = reach) { this@cutToEdge.drawContent() }
    cut.reset()
    cut.liquidEdgeCurve(size.height, depth, focusY, spread)
    cut.lineTo(reach, size.height)
    cut.lineTo(reach, 0f)
    cut.close()
    clipPath(cut) { this@cutToEdge.drawContent() }
}

/** The shadow outside the soft edge, darkest against it and gone [width] away: one strip of triangles down the curve (Android 10 and up). */
private fun DrawScope.edgeShade(depth: Float, focusY: Float, spread: Float, width: Float) {
    val n = EDGE_STEPS + 1
    val at = FloatArray(n * 4)
    val colors = IntArray(n * 2)
    for (i in 0 until n) {
        val y = size.height * i / EDGE_STEPS
        val x = liquidEdgeX(y, depth, focusY, spread)
        at[i * 4] = x - width
        at[i * 4 + 1] = y
        at[i * 4 + 2] = x + 1f
        at[i * 4 + 3] = y
        colors[i * 2 + 1] = EDGE_SHADE
    }
    drawIntoCanvas { it.nativeCanvas.drawVertices(android.graphics.Canvas.VertexMode.TRIANGLE_STRIP, at.size, at, 0, null, 0, colors, 0, null, 0, 0, shadePaint) }
}

private const val EDGE_SHADE = 0x22000000
private val shadePaint = android.graphics.Paint()
