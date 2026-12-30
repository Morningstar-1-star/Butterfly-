package app.oriel.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import app.oriel.ui.theme.PlayerSpring
import app.oriel.ui.theme.rubber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** What's next, drawn up over the fullscreen picture: 0 is out of sight, 1 all the way up. */
@Stable
class FullscreenShelf(private val scope: CoroutineScope) {
    val at = Animatable(0f).apply { updateBounds(lowerBound = 0f) }
    private var from by mutableFloatStateOf(0f)

    /** On screen, or under the finger that pulled it all the way down and may bring it back. The last sliver of its fall isn't waited for. */
    val shown by derivedStateOf { at.value > SHOWN || held }
    /** Its height in px, once it's been laid out: how far a finger takes it. */
    var height = 0f

    /** Whether this drag began with it up: such a drag only moves the shelf, never the picture. */
    val held get() = from > 0f

    fun grab() {
        from = at.value.takeIf { it > SHOWN } ?: 0f
    }

    /** Out of fullscreen there's no shelf: away at once, whatever had hold of it. */
    suspend fun drop() {
        from = 0f
        at.snapTo(0f)
    }

    /** Under a finger [up] px above where it went down; past its top it gives, less and less. */
    fun follow(up: Float, fallback: Float) {
        val travel = height.takeIf { it > 0f } ?: fallback
        val to = from + up / travel
        val eased = if (to <= 1f) to.coerceAtLeast(0f) else 1f + rubber(to - 1f, 0.2f)
        if (eased != at.value) scope.launch(start = CoroutineStart.UNDISPATCHED) { at.snapTo(eased) }
    }

    /** Let go at [velocity] px per second, down positive. */
    fun release(velocity: Float, fallback: Float, reduceMotion: Boolean, cancelled: Boolean) {
        if (!held && at.value == 0f) return
        val open = when {
            cancelled -> held
            velocity < -FLICK -> true
            velocity > FLICK -> false
            else -> at.value > if (held) 0.7f else 0.3f
        }
        from = 0f
        move(open, reduceMotion, -velocity / (height.takeIf { it > 0f } ?: fallback))
    }

    fun move(open: Boolean, reduceMotion: Boolean, velocity: Float = 0f) {
        val to = if (open) 1f else 0f
        scope.launch { if (reduceMotion) at.snapTo(to) else at.animateTo(to, PlayerSpring, velocity) }
    }

    private companion object {
        const val FLICK = 700f
        const val SHOWN = 0.02f
    }
}
