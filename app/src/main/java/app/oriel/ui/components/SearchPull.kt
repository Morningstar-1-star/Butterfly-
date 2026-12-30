package app.oriel.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.Haptics
import app.oriel.ui.progressFor
import app.oriel.ui.swipedOut
import app.oriel.ui.theme.Sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The search circle drawn toward the bar: it opens into the field under the finger, and with [dock] the page comes in too. */
internal class SearchPull(private val open: Animatable<Float, *>, private val press: Animatable<Float, *>, private val dock: DockState?, private val scope: CoroutineScope) {
    fun slide(travel: () -> Float, haptics: Haptics, onOpen: () -> Unit): Slide {
        var past = false
        fun now(block: suspend () -> Unit) { scope.launch(start = CoroutineStart.UNDISPATCHED) { block() } }
        return Slide(
            travel,
            onPress = { down -> scope.launch { press.animateTo(if (down) 1f else 0f, Sp.Snappy.unit) } },
            onStart = { past = false },
            onMove = { out, _ ->
                now { open.snapTo(out) }
                now { dock?.pullTo(out) }
                if ((out > 0.35f) != past) { past = !past; haptics.play(Haptic.Tick) }
            },
            onEnd = { done, v ->
                if (done) {
                    haptics.play(Haptic.Select)
                    onOpen()
                } else {
                    scope.launch { open.animateTo(0f, Sp.Page.unit, v) }
                    scope.launch { dock?.letGo(v) }
                }
            },
        )
    }
}

/**
 * The back circle beside the open field, drawn toward it: the system's own back gesture, made by
 * this finger, so the page follows and springs back as it does from the edge.
 */
internal class BackDrag(private val open: Animatable<Float, *>, private val input: DirectNavigationEventInput) {
    var at: LayoutCoordinates? = null
    var onPage = false

    private fun event(out: Float, point: Offset): NavigationEvent {
        val p = at?.takeIf { it.isAttached }?.localToRoot(point) ?: point
        return NavigationEvent(NavigationEvent.EDGE_LEFT, progressFor(out), p.x, p.y)
    }

    fun slide(travel: () -> Float, scope: CoroutineScope, dock: DockState, haptics: Haptics): Slide {
        // On a page scrolled down it's the folded bar that opens instead.
        var back = false
        return Slide(
            travel, onPress = {},
            onStart = { p -> back = onPage; if (back) input.backStarted(event(0f, p)) },
            onMove = { out, p ->
                if (back) input.backProgressed(event(out, p))
                else scope.launch(start = CoroutineStart.UNDISPATCHED) { dock.fold.snapTo(1f - out) }
            },
            onEnd = { done, v ->
                if (done) haptics.play(Haptic.Select)
                when {
                    back -> if (done) input.backCompleted() else input.backCancelled()
                    done -> dock.folded = false
                    else -> scope.launch { dock.fold.animateTo(1f, Sp.Page.unit, -v) }
                }
            },
        )
    }

    /** The field closes and opens again with a back gesture, whichever edge or button it came from. */
    suspend fun follow(states: Flow<NavigationEventTransitionState>) {
        var held = false
        states.collectLatest { s ->
            if (s is NavigationEventTransitionState.InProgress) {
                held = true
                open.snapTo(1f - swipedOut(s.latestEvent.progress))
            } else if (held) {
                held = false
                // Done, the page goes and this with it; still here, it was let go.
                delay(60)
                open.animateTo(1f, Sp.Page.unit)
            }
        }
    }
}

@Composable
internal fun rememberBackDrag(open: Animatable<Float, *>, expanded: Boolean): BackDrag {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val input = remember { DirectNavigationEventInput() }
    val drag = remember { BackDrag(open, input) }
    SideEffect { drag.onPage = expanded }
    DisposableEffect(dispatcher) {
        dispatcher?.addInput(input)
        onDispose { dispatcher?.removeInput(input) }
    }
    LaunchedEffect(dispatcher, expanded) { if (expanded && dispatcher != null) drag.follow(dispatcher.transitionState) }
    return drag
}
