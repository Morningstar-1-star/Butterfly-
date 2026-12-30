package app.oriel.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetCircle
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.toPx
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.smoothstep
import kotlinx.coroutines.launch

// ---- panels ------------------------------------------------------------------------------

internal val PANEL_INSET = 8.dp
internal val PANEL_CORNER = 30.dp
private const val PANEL_BACKING = 0.6f

/**
 * A panel over the page under the video: the sheets' own glass, clear of the edges. A drag down
 * on its header, or on the list once it's at its top, closes it.
 */
@Composable
internal fun Panel(title: String, count: String?, scrolled: () -> Boolean, onClose: () -> Unit, morph: PanelMorph? = null, content: @Composable () -> Unit) {
    // The panel follows a drag down on its header, and closes past 80dp or on a flick down; short of that it springs back.
    // Liquid, the drag is the morph's (which draws it) and goes up too, rubber-banded.
    val own = remember { androidx.compose.animation.core.Animatable(0f) }
    val drag = morph?.drag ?: own
    val liquid = morph != null
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val close by androidx.compose.runtime.rememberUpdatedState(onClose)
    val haptics = rememberHaptics()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val pullToClose = remember {
        object {
            val closeAt = with(density) { 80.dp.toPx() }
            val back = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.86f, stiffness = 520f)
            var armed = false

            fun moveTo(y: Float) {
                // One tick as it passes the point where letting go closes it.
                val past = y > closeAt
                if (past && !armed) haptics.play(Haptic.Tick)
                armed = past
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { drag.snapTo(y) }
            }

            fun settle(velocity: Float) {
                armed = false
                if (drag.value > closeAt || (velocity > 1000f && drag.value > 0f)) {
                    morph?.closeVelocity = velocity
                    close()
                } else scope.launch { drag.animateTo(0f, if (liquid) Sp.Sheet.px else back, velocity) }
            }

            // The list's scroll and the panel's pull are one gesture, as in an iOS sheet: at the
            // list's top a pull down moves the panel, and pushing back up gives that back before
            // the list scrolls again. Flings never pull it: one that reaches the top just bounces.
            val connection = object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput || available.y >= 0f || drag.value <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                    val used = maxOf(available.y, -drag.value)
                    moveTo(drag.value + used)
                    return androidx.compose.ui.geometry.Offset(0f, used)
                }

                override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput || available.y <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                    moveTo(drag.value + available.y)
                    return androidx.compose.ui.geometry.Offset(0f, available.y)
                }

                override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    if (drag.value <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                    settle(available.y)
                    return available
                }
            }
        }
    }
    Column(
        Modifier.fillMaxSize().graphicsLayer { translationY = morph?.shift() ?: own.value }
            .padding(horizontal = PANEL_INSET).padding(bottom = PANEL_INSET)
            .glassSurface(RoundedCornerShape(PANEL_CORNER), panel = true)
            // Pages of small text: the glass is only its edges.
            .background(MaterialTheme.colorScheme.background.copy(alpha = PANEL_BACKING), RoundedCornerShape(PANEL_CORNER))
            .nestedScroll(pullToClose.connection)
            .then(
                if (morph == null) Modifier else Modifier.graphicsLayer {
                    val pc = morph.progress()
                    alpha = smoothstep(0.55f, 0.95f, pc)
                    val k = lerp(0.94f, 1f, smoothstep(0.4f, 1f, pc))
                    scaleX = k
                    scaleY = k
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                },
            ),
    ) {
        // The header moves with its drag, so the finger is followed on the screen, not in the header's own coordinates.
        val headerScreen = remember { ScreenPosition() }
        Column(Modifier.fillMaxWidth().screenPosition(headerScreen).pointerInput(Unit) {
            val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
            var total = 0f
            var lastY = 0f
            detectVerticalDragGestures(
                onDragStart = { at -> total = 0f; lastY = headerScreen.of(at).y; tracker.resetTracking() },
                onDragEnd = { pullToClose.settle(tracker.calculateVelocity().y) },
                onDragCancel = { pullToClose.armed = false; scope.launch { drag.animateTo(0f, if (liquid) Sp.Sheet.px else pullToClose.back) } },
            ) { change, _ ->
                val y = headerScreen.of(change.position).y
                val dy = y - lastY
                lastY = y
                total += dy
                tracker.addPosition(change.uptimeMillis, androidx.compose.ui.geometry.Offset(0f, total))
                // Not above where it rests, unless it's liquid and gives.
                pullToClose.moveTo(if (liquid) drag.value + dy else (drag.value + dy).coerceAtLeast(0f))
            }
        }) {
            Box(Modifier.padding(top = 7.dp, bottom = 5.dp).align(Alignment.CenterHorizontally).size(36.dp, 5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)))
            PanelHeader(title, count, onClose)
        }
        val line by androidx.compose.animation.core.animateFloatAsState(if (scrolled()) 1f else 0f, androidx.compose.animation.core.tween(180), label = "panelLine")
        val divider = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
        Box(Modifier.fillMaxWidth().height(0.5.dp).drawBehind { drawRect(divider, alpha = line) })
        content()
    }
}

/** A panel's title with its count after it, and the ✕. */
@Composable
internal fun PanelHeader(title: String, count: String?, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = SHEET_GUTTER, end = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, modifier = Modifier.semantics { heading() })
        Text(
            count.orEmpty(), style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.W500), color = quietInk(), maxLines = 1,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
        SheetCircle(OrielIcons.Close, "Close", 13.dp, onClose)
    }
}
