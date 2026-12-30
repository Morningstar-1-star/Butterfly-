/*
 * Section headers, chips, buttons, the search field, the segmented control,
 * message states and skeletons, adapted from BitChord (GPL-3.0): Common.kt,
 * SearchField.kt, Skeletons.kt, DetailScreen.kt (ActionPill, CircleIconButton)
 * and SettingsSheet.kt (SegmentedControl).
 */
package app.oriel.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.oriel.ui.AppState
import app.oriel.ui.glass.glassContentColor
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent
import app.oriel.ui.theme.fade
import app.oriel.ui.theme.motion
import app.oriel.ui.theme.project
import app.oriel.ui.theme.rubber
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---- notice ----------------------------------------------------------------------------------

/** BitChord's QueueActionNotice as a glass pill: what just happened and, where it can be undone, the way back. Announced politely. */
@Composable
fun NoticeBanner(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    val ink = glassContentColor()
    Row(
        modifier.padding(horizontal = BAR_GUTTER).semantics { liveRegion = LiveRegionMode.Polite }
            .glassSurface(RoundedCornerShape(24.dp), panel = true).padding(start = 18.dp, end = if (action == null) 18.dp else 6.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink, modifier = Modifier.weight(1f, fill = false).padding(vertical = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (action != null && onAction != null) {
            Box(Modifier.heightIn(min = 44.dp).clickable(null, TilePress, role = Role.Button, onClick = onAction).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = accent())
            }
        }
    }
}

/** Pushed down it goes; pulled up it gives a little and springs back. */
@Composable
private fun Modifier.flickAway(onGone: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val y = remember { Animatable(0f) }
    val gone by rememberUpdatedState(onGone)
    val far = with(LocalDensity.current) { 40.dp.toPx() }
    return graphicsLayer { translationY = if (y.value < 0f) -rubber(-y.value, size.height) else y.value }
        .draggable(
            rememberDraggableState { d -> scope.launch(start = CoroutineStart.UNDISPATCHED) { y.snapTo(y.value + d) } }, Orientation.Vertical,
            onDragStopped = { v -> if (y.value + project(v) > far) gone() else y.animateTo(0f, Sp.Bouncy.px, v) },
        )
}

/** Brief notices, risen from behind the dock and gone on their own. */
@Composable
fun NoticeHost(app: AppState, modifier: Modifier = Modifier) {
    val notice by app.notice.collectAsState()
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice?.id) {
        val n = notice ?: return@LaunchedEffect
        // Longer when TalkBack or the "time to take action" setting asks for it.
        val base = if (n.action != null) 4_500L else 2_800L
        delay(accessibility?.calculateRecommendedTimeoutMillis(base, containsIcons = false, containsText = true, containsControls = n.action != null) ?: base)
        app.clearNotice(n)
    }
    var last by remember { mutableStateOf<AppState.Notice?>(null) }
    SideEffect { if (notice != null) last = notice }
    val shownNotice = notice ?: last
    AnimatedVisibility(
        notice != null,
        enter = slideInVertically(motion(spring(dampingRatio = 0.8f, stiffness = 420f, visibilityThreshold = IntOffset.VisibilityThreshold))) { it } + fadeIn(fade(180)),
        exit = slideOutVertically(motion(spring(dampingRatio = 1f, stiffness = 520f, visibilityThreshold = IntOffset.VisibilityThreshold))) { it } + fadeOut(fade(200)),
        modifier = modifier,
    ) {
        shownNotice?.let { n ->
            NoticeBanner(n.text, Modifier.flickAway { app.clearNotice(n) }, n.action, n.onAction?.let { act -> { app.clearNotice(n); act() } })
        }
    }
}
