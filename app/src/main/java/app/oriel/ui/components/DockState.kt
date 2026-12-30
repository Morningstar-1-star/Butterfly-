package app.oriel.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import app.oriel.ui.theme.Sp

/**
 * The floating tab bar as the reader scrolls: [folded] on the way down a page, open again on the
 * way up. [fold] is how far it has drawn in to its two circles, 0 to 1; read it while laying out
 * or drawing only. It stays 0 where the bar shrinks instead (liquid motion or glass off).
 */
@Stable
class DockState {
    var folded by mutableStateOf(false)
    val fold = Animatable(0f)

    /** Search being drawn in by its button: the page shown coming is only its light until it's let go. */
    var pulling by mutableStateOf(false)
        private set

    /** How far it has been drawn, 0 to 1. Read it while drawing only. */
    val pull = Animatable(0f)

    suspend fun pullTo(p: Float) {
        pulling = true
        pull.snapTo(p.coerceIn(0f, 1f))
    }

    /** Let go short of opening: it slides back out. */
    suspend fun letGo(velocity: Float) {
        pull.animateTo(0f, Sp.Page.unit, velocity)
        pulling = false
    }

    /** The page itself has taken over; what's under it goes on from where the finger left it. */
    suspend fun arrived() {
        pulling = false
        if (pull.value > 0f) pull.animateTo(0f, Sp.Push.unit)
    }
}

val LocalDock = staticCompositionLocalOf { DockState() }
