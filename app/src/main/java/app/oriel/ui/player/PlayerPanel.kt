package app.oriel.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.oriel.ui.AppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.components.LocalRowHeight
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.LocalUnfolded
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.DarkIsland
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.project
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * A panel the player opens, made of the video's own colour. In a wide fullscreen it slides in
 * beside the picture; elsewhere, a tall video's fullscreen too, it rises from below as a sheet.
 */
@Composable
internal fun PlayerPanel(app: AppState, title: String, onDismiss: () -> Unit, scrollable: Boolean = true, maxHeight: Dp = 680.dp, content: @Composable ColumnScope.() -> Unit) {
    val video by app.watch.state.collectSlice { it.video?.id }
    val sheet = @Composable { OrielSheet(onDismiss, scrollable, maxHeight, tint = rememberPlayerTint(video, LocalIsDark.current), content = content) }
    when {
        opensBeside(app) -> DarkIsland {
            CompositionLocalProvider(LocalPlayerTint provides rememberPlayerTint(video)) { SidePanel(title, onDismiss, scrollable, content) }
        }
        app.sheet.fullscreen -> DarkIsland(sheet)
        else -> sheet()
    }
}

/** Whether there's room beside the picture: fullscreen, and not held upright on a phone. */
@Composable
internal fun opensBeside(app: AppState): Boolean {
    val window = LocalWindowLayout.current
    return app.sheet.fullscreen && (window.landscape || window.width >= SIDE_WIDTH * 2)
}

private val SIDE_WIDTH = 348.dp
private val SIDE_INSET = 10.dp

/** How far it goes to be gone, in its own widths: the margin and any cut-out beside it are past that. */
private const val AWAY = 1.3f

@Composable
private fun SidePanel(title: String, onDismiss: () -> Unit, scrollable: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceAnimation.current
    val dismiss by rememberUpdatedState(onDismiss)
    // How far in it is, 0 to 1 of its own width and margin.
    val at = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf(false) }
    var width by remember { mutableFloatStateOf(1f) }
    val toEdge = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    fun close(velocity: Float = 0f, after: () -> Unit = {}) {
        if (leaving) return
        leaving = true
        scope.launch {
            if (!reduce) at.animateTo(0f, Sp.SheetClose.unit, velocity)
            dismiss()
            after()
        }
    }
    LaunchedEffect(Unit) { if (reduce) at.snapTo(1f) else at.animateTo(1f, Sp.Sheet.unit) }
    BackHandler { close() }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { close() } }
                .semantics { contentDescription = "Close panel"; onClick("Close") { close(); true } },
        )
        val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End).union(WindowInsets(SIDE_INSET, SIDE_INSET, SIDE_INSET, SIDE_INSET))
        Column(
            Modifier.align(Alignment.CenterEnd).windowInsetsPadding(insets)
                .semantics { paneTitle = title; isTraversalGroup = true }
                .draggable(
                    rememberDraggableState { by ->
                        val to = (at.value - by * toEdge / (width * AWAY)).coerceIn(0f, 1f)
                        if (!leaving) scope.launch(start = CoroutineStart.UNDISPATCHED) { at.snapTo(to) }
                    },
                    Orientation.Horizontal,
                    onDragStopped = { v ->
                        val speed = -v * toEdge / (width * AWAY)
                        if (at.value + project(speed, 0.99f) < 0.5f) close(speed)
                        else if (!leaving) scope.launch { if (reduce) at.snapTo(1f) else at.animateTo(1f, Sp.Sheet.unit, speed) }
                    },
                )
                .onSizeChanged { width = it.width.toFloat() }
                .graphicsLayer { translationX = (1f - at.value) * width * AWAY * toEdge }
                .width(SIDE_WIDTH)
                .playerGlass(RoundedCornerShape(30.dp), 0.9f)
                // Its bare parts take taps too, or they'd close it.
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            CompositionLocalProvider(LocalSheetClose provides { after -> close(after = after) }, LocalUnfolded provides remember { mutableStateOf(null) }, LocalRowHeight provides 44.dp) {
                Column((if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(top = 14.dp, bottom = 8.dp), content = content)
            }
        }
    }
}
