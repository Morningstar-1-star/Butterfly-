package app.oriel.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import kotlinx.coroutines.delay

/**
 * Whether what's being composed takes the place of placeholders: they say so while they show
 * ([awaited]), and the rows that follow them take their turns to rise into place. Rows scrolled
 * to later get none and cost nothing.
 */
@Stable
class Arrival {
    var awaited = false
    private var began = 0L
    private var turns = 0

    /** This row's place in the arrival, or -1 when there isn't one. */
    fun turn(): Int {
        val now = System.nanoTime()
        if (awaited) {
            awaited = false
            began = now
            turns = 0
        }
        return if (now - began < WINDOW_NS && turns < MAX_TURNS) turns++ else -1
    }

    private companion object {
        const val WINDOW_NS = 160_000_000L
        const val MAX_TURNS = 8
    }
}

val LocalArrival = staticCompositionLocalOf { Arrival() }

private const val TURN_MS = 34L

/** Rises into place in turn if it's part of an [Arrival]. */
@Composable
fun Modifier.arrives(): Modifier {
    val arrival = LocalArrival.current
    val reduce = LocalReduceAnimation.current
    val turn = remember { if (reduce) -1 else arrival.turn() }
    if (turn < 0) return this
    val at = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(turn * TURN_MS)
        at.animateTo(1f, Sp.Page.unit)
    }
    return graphicsLayer {
        val p = at.value
        if (p == 1f) return@graphicsLayer
        alpha = (p * 1.6f).coerceIn(0f, 1f)
        translationY = (1f - p) * 26.dp.toPx()
        scaleX = 0.97f + 0.03f * p
        scaleY = scaleX
    }
}

/** Springs up from small as it appears: a button or a mark that comes and goes on a control that stays. */
@Composable
fun Modifier.popIn(): Modifier {
    val reduce = LocalReduceAnimation.current
    val at = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { at.animateTo(1f, Sp.Bouncy.unit) }
    return graphicsLayer {
        val p = at.value
        alpha = (p * 2f).coerceIn(0f, 1f)
        scaleX = 0.5f + 0.5f * p
        scaleY = scaleX
    }
}
