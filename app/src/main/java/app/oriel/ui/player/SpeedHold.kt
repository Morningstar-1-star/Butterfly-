package app.oriel.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.oriel.ui.components.Glyphs
import app.oriel.ui.components.SwapIcon
import kotlin.math.abs
import kotlin.math.sign

private val PER_STOP = 44.dp
private val STILL = 10.dp

/** Past this much of the way up, the finger is going to the lock and no longer picks a speed. */
private const val RISING = 0.3f

/** The slowest speed a hold is remembered at: slower than this it was a look at something, not a way through it. */
private const val SLOWEST_KEPT = 1.25f

/** A held press on the picture: faster while it lasts, the finger's sideways way picking how much, and kept if it slides up. */
@Stable
internal class SpeedHold {
    var on by mutableStateOf(false)
        private set
    /** How far up to the lock the finger is, 0 to 1. */
    var rise by mutableFloatStateOf(0f)
        private set
    val keeps: Boolean get() = rise >= 1f
    private var along = 0f
    private var picked = false
    /** The speed it began from, which it goes back to. */
    var before = 1f
        private set
    private var normalled = false

    /** Begins from [current]; returns the speed to play at. */
    fun begin(current: Float, fast: Float): Float {
        before = current
        along = 0f
        rise = 0f
        picked = false
        on = true
        return holdFrom(current, fast).also { normalled = it < current }
    }

    /** The finger went [byDp] sideways and is [upDp] above where it held, of the [reachDp] to the lock: how many stops that turns the ruler. */
    fun move(byDp: Float, upDp: Float, reachDp: Float): Float {
        rise = ((upDp - STILL.value) / (reachDp - STILL.value)).coerceIn(0f, 1f)
        if (rise > RISING) return 0f
        val before = along
        along += byDp
        val turned = past(along) - past(before)
        if (turned != 0f) picked = true
        return turned / PER_STOP.value
    }

    private fun past(dp: Float): Float = sign(dp) * (abs(dp) - STILL.value).coerceAtLeast(0f)

    /** Ends it at [speed]; returns what later holds should play at, when it was picked here. */
    fun end(speed: Float): Float? {
        on = false
        rise = 0f
        return speed.takeIf { picked && !normalled && it >= SLOWEST_KEPT }
    }
}

/** How far up the lock is, in dp, from a finger [y] below the picture's top: within reach however high it holds. */
internal fun lockReach(y: Float): Float = (y * 0.6f).coerceIn(32f, 64f)

/** Every move until the finger that holds lifts, consumed: no swipe or drag starts under a hold. Returns whether it lifted. */
internal suspend fun AwaitPointerEventScope.trackHold(down: PointerInputChange, onMove: (by: Float, up: Float) -> Unit): Boolean {
    var x = down.position.x
    while (true) {
        val event = awaitPointerEvent()
        val finger = event.changes.firstOrNull { it.id == down.id }?.takeIf { it.pressed }
        finger?.let {
            onMove(it.position.x - x, down.position.y - it.position.y)
            x = it.position.x
        }
        // A cancelled gesture ends in an event made up for it, already consumed.
        val lifted = event.changes.none { it.isConsumed }
        event.changes.forEach { it.consume() }
        if (finger == null) return lifted
    }
}

/** What a hold shows: its speed on the ruler, and the lock beside it, filling as the finger rises. */
@Composable
internal fun HoldCapsule(hold: SpeedHold, ruler: RulerState, width: Dp, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        hold.on, modifier,
        enter = enterMotion(fadeIn(tween(120)) + scaleIn(initialScale = 0.92f)), exit = exitMotion(fadeOut(tween(160))),
    ) {
        val locked by remember { derivedStateOf { hold.keeps } }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // As wide as the lock, so the needle is over the picture's middle.
                Spacer(Modifier.width(48.dp))
                SpeedCapsule(ruler, Modifier.widthIn(max = width).weight(1f, fill = false), touch = false)
                HoldLock({ hold.rise }, locked)
            }
            Text(
                if (locked) "Let go to keep" else "Slide up to keep", color = Color.White, modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.labelMedium.copy(shadow = Shadow(Color.Black.copy(alpha = 0.7f), blurRadius = 10f)),
            )
        }
    }
}

@Composable
private fun HoldLock(rise: () -> Float, locked: Boolean) {
    val covered by remember { derivedStateOf { rise() > 0.55f } }
    Box(
        Modifier.size(48.dp).playerGlass(CircleShape).drawBehind {
            val filled = size.height * rise()
            drawRect(Color.White, Offset(0f, size.height - filled), Size(size.width, filled))
        },
        contentAlignment = Alignment.Center,
    ) { SwapIcon(if (locked) Glyphs.LineLock else Glyphs.LineUnlock, null, Modifier.size(21.dp), if (covered) Color.Black else Color.White) }
}
