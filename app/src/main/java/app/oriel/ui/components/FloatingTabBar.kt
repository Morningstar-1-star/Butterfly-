/*
 * Floating chrome adapted from BitChord (GPL-3.0): FloatingBottomBar.kt,
 * GlassNavBar.kt (standalone Search circle), FrostedTopBar.kt (glass circles,
 * topBarContentPadding) and BottomFadeScrim.kt.
 */
package app.oriel.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.oriel.ui.glass.glassContentColor
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.GLASS_PRESS_SCALE
import app.oriel.ui.theme.GlassSpring
import app.oriel.ui.theme.LiquidPill
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalLiquidGlassEnabled
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.fade
import app.oriel.ui.theme.motion
import app.oriel.ui.theme.pressEffect
import app.oriel.ui.theme.smoothstep
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The bar at rest: icons alone, so it stops short of spanning a wide screen. */
internal val BAR_REST_WIDTH = 388.dp
/** How far the bar draws in while the reader scrolls on down the page; it comes back on the way up. */
private const val BAR_COMPACT_SCALE = 0.9f

// ---- floating tab bar ----------------------------------------------------------------------

/** A tab; [avatar] is a picture of whoever is signed in, in place of the [icon]. */
data class BottomTab(val label: String, val icon: ImageVector, val avatar: String? = null)

/** How far the pill swells under a press (the mock's +5 px). */
private val PILL_PRESS_GROW = 5.dp

/**
 * Floating glass tab bar with a two-edge selection blob and a separate Search circle. Glass off:
 * one frosted pill, Search its last tab. Drag along the tabs to move the blob.
 */
@Composable
fun FloatingTabBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    searchSelected: Boolean,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    searchField: (@Composable (Modifier) -> Unit)? = null,
    compact: Boolean = false,
) {
    // Scaled in its layer, toward the bottom edge: nothing is measured or recomposed as it changes size.
    val dock = LocalDock.current
    val folds = LocalLiquidMotion.current && LocalLiquidGlassEnabled.current
    val reduce = LocalReduceAnimation.current
    val folded = folds && compact && !searchSelected
    LaunchedEffect(folded, searchSelected, reduce) {
        // Opened from the folded bar, Search finds it drawn in already: it's let out unseen, behind the field.
        if (folds && searchSelected && dock.fold.value > 0f) { delay(600); dock.fold.snapTo(0f); return@LaunchedEffect }
        val to = if (folded) 1f else 0f
        if (reduce) dock.fold.snapTo(to) else dock.fold.animateTo(to, (if (folded) Sp.Page else Sp.Snappy).unit)
    }
    val scale = animateFloatAsState(if (compact && !searchSelected && !folds) BAR_COMPACT_SCALE else 1f, motion(GlassSpring), label = "barScale")
    val sized = modifier.graphicsLayer {
        transformOrigin = TransformOrigin(0.5f, 1f)
        scaleX = scale.value
        scaleY = scale.value
    }
    if (LocalLiquidMotion.current) LiquidFloatingTabBar(tabs, selectedIndex, onTabSelected, searchSelected, onSearch, sized, searchField)
    else ClassicFloatingTabBar(tabs, selectedIndex, onTabSelected, searchSelected, onSearch, sized)
}

/** How far the indicator draws out along its travel at full stride, and how much of that its height gives back. */
private const val STRETCH = 0.16f

private const val SQUASH = 0.5f

/**
 * Liquid motion off: a travelling indicator that stretches as it moves (scaled along its lag
 * behind the target), and Search a circle that swells under the finger.
 */
@Composable
private fun ClassicFloatingTabBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    searchSelected: Boolean,
    onSearch: () -> Unit,
    modifier: Modifier,
) {
    val pillShape = RoundedCornerShape(percent = 50)
    val spec = motion(GlassSpring)
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    var rowSize by remember { mutableStateOf(IntSize.Zero) }
    val gapPx = with(density) { 6.dp.toPx() }
    val glass = LocalLiquidGlassEnabled.current
    // Without glass, Search is a tab like the others rather than a circle of its own.
    val items = if (glass) tabs else tabs + BottomTab("Search", OrielIcons.Search)
    val n = items.size
    val select = { i: Int -> if (i >= tabs.size) onSearch() else onTabSelected(i) }
    val tabWidthPx = if (rowSize.width > 0 && n > 0) (rowSize.width - gapPx * (n - 1)) / n else 0f
    val tabStepPx = if (rowSize.width > 0 && n > 0) (rowSize.width + gapPx) / n else 0f
    val shownIndex = if (searchSelected) (if (glass) -1 else tabs.size) else selectedIndex
    val restIndex = shownIndex.coerceAtLeast(0)
    val restTargetPx = if (tabStepPx > 0f) restIndex * tabStepPx else 0f
    // The pill's place, read only in its layer: a tab change or a drag moves it without
    // recomposing the bar. A drag snaps it under the finger; on release it springs on from there.
    val pill = remember { Animatable(0f) }
    var placed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(restTargetPx) {
        if (tabStepPx <= 0f) return@LaunchedEffect
        if (!placed) { pill.snapTo(restTargetPx); placed = true } else pill.animateTo(restTargetPx, spec)
    }
    val pillAlpha = animateFloatAsState(if (shownIndex >= 0) 1f else 0f, fade(160), label = "pillAlpha")
    var lastHapticTab by remember { mutableIntStateOf(restIndex) }
    val currentRest by rememberUpdatedState(restIndex)
    val currentShown by rememberUpdatedState(shownIndex)
    val currentStep by rememberUpdatedState(tabStepPx)
    val currentTarget by rememberUpdatedState(restTargetPx)
    val currentSelect by rememberUpdatedState(select)
    val tint = if (glass) glassContentColor() else null
    // The pill's place is kept in reading order; right to left it's drawn, and dragged, mirrored.
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f

    Row(
        modifier = modifier
            .windowInsetsPadding(floatingBarInsets)
            .padding(horizontal = BAR_GUTTER)
            .padding(bottom = 2.dp)
            .widthIn(max = BAR_REST_WIDTH)
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .glassSurface(pillShape)
                .padding(PILL_INSET),
        ) {
            if (tabWidthPx > 0f) {
                Box(
                    Modifier
                        .width(with(density) { tabWidthPx.toDp() })
                        .height(with(density) { rowSize.height.toDp() })
                        .graphicsLayer {
                            val lag = if (currentStep > 0f) (abs(currentTarget - pill.value) / currentStep).coerceIn(0f, 1f) else 0f
                            translationX = pill.value * sign
                            scaleX = 1f + lag * STRETCH
                            scaleY = 1f - lag * STRETCH * SQUASH
                            alpha = pillAlpha.value
                        }
                        .clip(pillShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .onSizeChanged { rowSize = it }
                    .pointerInput(n) {
                        var totalDrag = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { totalDrag = 0f },
                            onDragCancel = { scope.launch { pill.animateTo(currentTarget, spec) } },
                            onDragEnd = {
                                val step = currentStep
                                var moved = false
                                if (step > 0f) {
                                    val newIndex = (currentRest + totalDrag / step).coerceIn(0f, (n - 1).toFloat()).roundToInt()
                                    if (newIndex != currentShown) { currentSelect(newIndex); moved = true }
                                }
                                if (!moved) scope.launch { pill.animateTo(currentTarget, spec) }
                            },
                            onHorizontalDrag = { _, delta ->
                                val step = currentStep
                                if (step <= 0f) return@detectHorizontalDragGestures
                                totalDrag += delta * sign
                                val f = (currentRest + totalDrag / step).coerceIn(0f, (n - 1).toFloat())
                                scope.launch { pill.snapTo(f * step) }
                                val approx = f.roundToInt()
                                if (approx != lastHapticTab) {
                                    haptics.play(Haptic.Tick)
                                    lastHapticTab = approx
                                }
                            },
                        )
                    },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, tab ->
                    TabItem(
                        tab = tab,
                        selected = index == shownIndex,
                        selectedTint = tint,
                        unselectedTint = tint?.copy(alpha = 0.65f),
                        onClick = { select(index) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (glass) {
            // Search stands apart, as a circle the bar's height.
            val searchTint by animateColorAsState(
                if (searchSelected) tint ?: MaterialTheme.colorScheme.primary else (tint?.copy(alpha = 0.8f) ?: MaterialTheme.colorScheme.onSurface),
                fade(200), label = "searchTint",
            )
            val press = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(1f)
                    .pressEffect(press, scale = GLASS_PRESS_SCALE)
                    .glassSurface(CircleShape)
                    .selectable(searchSelected, press, indication = null, role = Role.Tab) {
                        haptics.play(Haptic.Select)
                        onSearch()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (searchSelected) Box(Modifier.padding(PILL_INSET).fillMaxWidth().aspectRatio(1f).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)))
                Icon(OrielIcons.Search, "Search", tint = searchTint, modifier = Modifier.size(TAB_ICON))
            }
        }
    }
}

@Composable
private fun LiquidFloatingTabBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    searchSelected: Boolean,
    onSearch: () -> Unit,
    modifier: Modifier,
    searchField: (@Composable (Modifier) -> Unit)?,
) {
    val pillShape = RoundedCornerShape(percent = 50)
    val reduce = LocalReduceAnimation.current
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    var rowSize by remember { mutableStateOf(IntSize.Zero) }
    val gapPx = with(density) { 6.dp.toPx() }
    val glass = LocalLiquidGlassEnabled.current
    val items = if (glass) tabs else tabs + BottomTab("Search", OrielIcons.Search)
    val n = items.size
    val select = { i: Int -> if (i >= tabs.size) onSearch() else onTabSelected(i) }
    val tabWidthPx = if (rowSize.width > 0 && n > 0) (rowSize.width - gapPx * (n - 1)) / n else 0f
    val tabStepPx = if (rowSize.width > 0 && n > 0) (rowSize.width + gapPx) / n else 0f
    val shownIndex = if (searchSelected) (if (glass) -1 else tabs.size) else selectedIndex
    val restIndex = shownIndex.coerceAtLeast(0)
    val rowH = rowSize.height.toFloat()
    val scope = rememberCoroutineScope()
    // The blob, read only where it's drawn: a tab change or a drag moves it without recomposing the bar.
    val pill = remember { LiquidPill(0f, 0f, 0f) }
    val placed = remember { booleanArrayOf(false) }
    // A drag's release speed, handed to the spring that carries the blob on to the chosen tab.
    val throwV = remember { floatArrayOf(0f) }
    LaunchedEffect(restIndex, tabStepPx, tabWidthPx, rowH) {
        if (tabStepPx <= 0f) return@LaunchedEffect
        val l = restIndex * tabStepPx
        if (!placed[0]) {
            pill.setNow(this, l, l + tabWidthPx)
            pill.h.snapTo(rowH)
            placed[0] = true
        } else {
            pill.moveTo(scope, l, l + tabWidthPx, throwV[0].takeIf { it != 0f }, reduce)
            throwV[0] = 0f
        }
    }
    val pillAlpha = animateFloatAsState(if (shownIndex >= 0) 1f else 0f, fade(160), label = "pillAlpha")
    val currentRest by rememberUpdatedState(restIndex)
    val currentShown by rememberUpdatedState(shownIndex)
    val currentStep by rememberUpdatedState(tabStepPx)
    val currentWidth by rememberUpdatedState(tabWidthPx)
    val currentSelect by rememberUpdatedState(select)
    val currentReduce by rememberUpdatedState(reduce)
    val tint = if (glass) glassContentColor() else null
    val dark = LocalIsDark.current
    val pillColor = tint?.copy(alpha = if (dark) 0.15f else 0.07f) ?: MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val sign = if (rtl) -1f else 1f
    val pillPath = remember { Path() }
    val ink = MaterialTheme.colorScheme.primary
    val rim = LENS_RIM
    val pressGrow = with(density) { PILL_PRESS_GROW.toPx() }

    // Liquid with glass, Search opens at the bottom: the bar draws in to a circle round the current
    // tab as the search circle opens into the field across the rest, both on the page's own spring
    // or under the finger. [searchField] is the Search page's, handed over while it's open.
    val expanded = glass && searchSelected && searchField != null
    val open = remember { Animatable(if (expanded) 1f else 0f) }
    val dock = LocalDock.current
    // How far it has drawn in to the current tab, for the search field or as the reader scrolls down.
    fun drawnIn() = maxOf(open.value, dock.fold.value.coerceIn(0f, 1f))
    val drawingIn by remember { derivedStateOf { drawnIn() > 0.01f } }
    val comeBack by rememberUpdatedState { if (expanded) onTabSelected(selectedIndex) else dock.folded = false }
    LaunchedEffect(expanded) {
        val to = if (expanded) 1f else 0f
        if (reduce) open.snapTo(to) else open.animateTo(to, Sp.Push.unit)
    }
    val backDrag = rememberBackDrag(open, expanded)
    // Where the search circle rests, the way from there to the open field, the bar's resting width, and the field's width, in px.
    val geo = remember { FloatArray(4) }
    val insets = if (expanded) floatingBarInsets.union(WindowInsets.ime) else floatingBarInsets

    Layout(
        modifier = modifier
            .windowInsetsPadding(insets)
            .padding(horizontal = BAR_GUTTER)
            .padding(bottom = 2.dp)
            // With glass it's given the width the search field opens to; the bar itself rests compact inside it.
            .widthIn(max = if (glass) FLOATING_BAR_MAX_WIDTH else BAR_REST_WIDTH)
            .fillMaxWidth(),
        content = {
        Box(
            Modifier
                .glassSurface(pillShape, lens = {
                    // The chosen tab lies under a lens of its own; drawn in, the bar has nothing left to choose.
                    val pad = PILL_INSET.toPx(density)
                    val settled = !reduce && rowH > 0f
                    if (!settled || pillAlpha.value < 0.5f || drawnIn() > 0.2f) clear()
                    else {
                        val w = tabStepPx * n - gapPx
                        val a = if (rtl) w - pill.r.value else pill.l.value
                        set(pad + a, pad, pad + a + abs(pill.r.value - pill.l.value), pad + rowH)
                    }
                })
                .padding(PILL_INSET),
        ) {
            Row(
                modifier = Modifier
                    // Laid out at the bar's resting width always, so drawing in only crops it.
                    .layout { m, c ->
                        val restW = (geo[2] - 2 * PILL_INSET.toPx()).roundToInt().coerceAtLeast(c.minWidth)
                        val p = m.measure(if (geo[2] > 0f) c.copy(minWidth = restW, maxWidth = restW) else c)
                        layout(c.maxWidth, p.height) { p.placeRelative(0, 0) }
                    }
                    // Opaque again the moment it's back (not 0.99 for the spring's tail): a part-transparent
                    // layer here is drawn offscreen, and over the glass that dropped the tabs for a frame.
                    .graphicsLayer { alpha = if (drawnIn() < 0.02f) 1f else (1f - drawnIn() * 2.2f).coerceIn(0f, 1f) }
                    .selectableGroup()
                    .onSizeChanged { rowSize = it }
                    .drawBehind {
                        val a = pillAlpha.value
                        if (a <= 0f || pill.h.value <= 0f) return@drawBehind
                        pill.path(pillPath, size.height / 2f, reduce, if (rtl) size.width else Float.NaN)
                        drawPath(pillPath, pillColor.copy(alpha = pillColor.alpha * a))
                        if (glass) drawPath(pillPath, rim, alpha = a, style = Stroke(1.2.dp.toPx()))
                    }
                    .pointerInput(n) { slotDrag(pill, scope, sign, pressGrow, { currentStep }, { currentWidth }, { currentRest }, { currentShown }, { currentReduce }, n, haptics, throwV) { currentSelect(it) } },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, tab ->
                    TabItem(
                        tab = tab,
                        selected = index == shownIndex,
                        selectedTint = tint,
                        unselectedTint = tint?.copy(alpha = 0.65f),
                        onClick = {
                            // The blob sets off on the tap itself, not frames later when navigation reports the new tab.
                            if (index < tabs.size && tabStepPx > 0f) pill.moveTo(scope, index * tabStepPx, index * tabStepPx + tabWidthPx, reduce = reduce)
                            select(index)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (expanded || drawingIn) {
                // Drawn in, the bar is the way back: the current tab, in its blob.
                val back = tabs.getOrNull(selectedIndex)
                Box(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = smoothstep(0.15f, 0.6f, drawnIn()) }
                        .clip(CircleShape)
                        .background(pillColor)
                        .clickable(onClickLabel = if (expanded) back?.label?.let { "Back to $it" } else "Show the tabs") {
                            haptics.play(Haptic.Select)
                            comeBack()
                        }
                        .onPlaced { backDrag.at = it }
                        .pointerInput(Unit) {
                            slideDrag(sign, { !currentReduce }, backDrag.slide({ geo[1] }, scope, dock, haptics))
                        },
                    contentAlignment = Alignment.Center,
                ) { back?.let { TabGlyph(it, Modifier.size(TAB_ICON)) { tint ?: ink } } }
            }
        }
        if (glass) {
            // Search stands apart, as a circle the bar's height, that opens into the field.
            val searchTint by animateColorAsState(
                if (searchSelected) tint ?: MaterialTheme.colorScheme.primary else (tint?.copy(alpha = 0.8f) ?: MaterialTheme.colorScheme.onSurface),
                fade(200), label = "searchTint",
            )
            val press = remember { Animatable(0f) }
            val currentOnSearch by rememberUpdatedState(onSearch)
            Box(
                Modifier
                    .graphicsLayer {
                        val k = 1f - 0.06f * press.value * (1f - open.value.coerceIn(0f, 1f))
                        scaleX = k
                        scaleY = k
                    }
                    .glassSurface(pillShape)
                    .selectable(searchSelected, remember { MutableInteractionSource() }, indication = null, role = Role.Tab) {
                        if (!expanded) haptics.play(Haptic.Select)
                        onSearch()
                    }
                    .then(
                        if (expanded) Modifier else Modifier.pointerInput(Unit) {
                            slideDrag(-sign, { !currentReduce }, SearchPull(open, press, dock.takeUnless { rtl }, scope).slide({ geo[1] }, haptics) { currentOnSearch() })
                        },
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (searchSelected && !expanded) Box(Modifier.align(Alignment.Center).padding(PILL_INSET).fillMaxHeight().aspectRatio(1f).clip(CircleShape).background(pillColor))
                // The magnifier slides from the circle's middle to the field's start.
                Icon(
                    OrielIcons.Search, "Search", tint = searchTint,
                    modifier = Modifier.size(TAB_ICON).offset {
                        val icon = TAB_ICON.toPx()
                        val w = geo[3]
                        IntOffset(lerp((w - icon) / 2f, 14.dp.toPx(), open.value.coerceIn(0f, 1f)).roundToInt(), 0)
                    },
                )
                if (expanded) Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = 48.dp, end = 4.dp)
                        .graphicsLayer { alpha = smoothstep(0.7f, 1f, open.value) },
                    contentAlignment = Alignment.CenterStart,
                ) { searchField?.invoke(Modifier.fillMaxSize()) }
            }
        }
        },
    ) { ms, c ->
        val w = c.maxWidth
        if (ms.size == 1) {
            val p = ms[0].measure(c.copy(minWidth = w, maxWidth = w))
            return@Layout layout(w, p.height) { p.placeRelative(0, 0) }
        }
        val gap = BAR_SEARCH_GAP.toPx()
        val h = ms[0].maxIntrinsicHeight(w)
        // At rest the bar and the search circle sit together in the middle; searching, the bar
        // draws in to the start and the field opens across the rest of the width.
        val restBar = minOf(w.toFloat(), BAR_REST_WIDTH.toPx()) - h - gap
        val x0 = (w - (restBar + gap + h)) / 2f
        geo[2] = restBar
        val m = drawnIn()
        val out = dock.fold.value.coerceIn(0f, 1f)
        val barLeft = lerp(x0, 0f, m).coerceIn(0f, x0)
        val barRight = lerp(x0 + restBar, h.toFloat(), m).coerceIn(barLeft + h * 0.6f, x0 + restBar)
        // Folded, the search circle stands at the far edge, leaving the middle to the mini player.
        val circle = lerp(x0 + restBar + gap, (w - h).toFloat(), out)
        val searchLeft = lerp(circle, h + gap, open.value).coerceIn(0f, w - h * 0.6f)
        val searchRight = lerp(circle + h, w.toFloat(), open.value).coerceIn(searchLeft + h * 0.6f, w.toFloat())
        geo[0] = circle
        geo[1] = circle - h - gap
        geo[3] = searchRight - searchLeft
        val bar = ms[0].measure(Constraints.fixed((barRight - barLeft).roundToInt(), h))
        val search = ms[1].measure(Constraints.fixed((searchRight - searchLeft).roundToInt(), h))
        layout(w, h) {
            bar.placeRelative(barLeft.roundToInt(), 0)
            search.placeRelative(searchLeft.roundToInt(), 0)
        }
    }
}

internal val BAR_SEARCH_GAP = 8.dp
