package app.oriel.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.oriel.ui.glass.LocalAppBackdrop
import app.oriel.ui.glass.backdrop.drawPlainBackdrop
import app.oriel.ui.glass.backdrop.effects.blur
import app.oriel.ui.glass.glassSurface
import app.oriel.ui.glass.isGlassSupported
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.LocalReduceBlur
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.blobRectPath
import app.oriel.ui.theme.clipRim
import app.oriel.ui.theme.motion
import app.oriel.ui.theme.smoothstep
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Closes the sheet it's read inside: slides it down, then runs [after]. Rows that end the
 * sheet call this rather than the dismiss callback, which would drop it with no exit.
 */
val LocalSheetClose = staticCompositionLocalOf<(after: () -> Unit) -> Unit> { { it() } }

/**
 * Where a sheet grows out of: the tapped button's bounds in the window, its corner radius in px,
 * and its fill (the sheet starts in it). Recorded as the button is pressed ([sheetOrigin]) and
 * taken by the next [OrielSheet] to open, so callers needn't thread it through.
 */
@Immutable
class SheetOrigin(val bounds: Rect, val corner: Float, val tint: Color?)

object SheetOrigins {
    private var origin: SheetOrigin? = null
    private var recordedAt = 0L

    fun record(o: SheetOrigin?) {
        origin = o
        recordedAt = System.nanoTime()
    }

    /** The origin of the press that's opening a sheet now, once. */
    fun take(): SheetOrigin? {
        val o = origin?.takeIf { System.nanoTime() - recordedAt < 600_000_000L }
        origin = null
        return o
    }
}

/** Marks a button as the place the sheet it opens grows out of: its bounds, [corner] and [tint] are recorded as it's pressed. */
@Composable
fun Modifier.sheetOrigin(corner: Dp, tint: Color? = null): Modifier {
    if (!LocalLiquidMotion.current) return this
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val radius = with(LocalDensity.current) { corner.toPx() }
    val fill by rememberUpdatedState(tint)
    return this
        .onPlaced { coordinates[0] = it }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val c = coordinates[0]?.takeIf { it.isAttached } ?: return@awaitEachGesture
                val r = c.boundsInWindow()
                if (r.width > 1f && r.height > 1f) SheetOrigins.record(SheetOrigin(r, minOf(radius, r.height / 2f, r.width / 2f), fill))
            }
        }
}

/** A sheet's place: how open it is, and how far it's dragged below its rest. */
@Stable
private class SheetMorph(val origin: SheetOrigin?) {
    val pw = Animatable(0f)
    val ph = Animatable(0f)
    var closing by mutableStateOf(false)
    /** How far (px) it's been dragged down from its rest. */
    val drag = Animatable(0f)
    /** From the sheet's foot down to the screen's edge, px. */
    var below = 0f
    /** The sheet's place in the window while at rest. */
    var restWindow = Offset.Zero
    val path = Path()

    fun shown() = minOf(pw.value, ph.value).coerceIn(0f, 1f)
}

/** The mock's sheet morph: grows from its button (or the bottom edge), shrinks back on drag or close. */
private fun Modifier.sheetMorph(m: SheetMorph): Modifier = this
    .onPlaced { m.restWindow = it.positionInWindow() }
    .graphicsLayer { translationY = m.drag.value }
    .drawWithContent {
        val drag = m.drag.value
        val k = 1f - 0.42f * smoothstep(0f, size.height * 1.1f, drag)
        val pw = m.pw.value * k
        val ph = m.ph.value * k
        val p = minOf(pw, ph)
        val pc = p.coerceIn(0f, 1f)
        val w = size.width
        val h = size.height
        // Where the button is, in these (dragged) coordinates.
        val o = m.origin
        val src = o?.bounds?.translate(-m.restWindow.x, -m.restWindow.y - drag) ?: Rect(0f, h + m.below, w, h + m.below)
        val srcR = o?.corner ?: SHEET_CORNER.toPx()
        // It lands as a card clear of the screen's edges, not docked to them.
        val inset = SHEET_INSET.toPx()
        var l = lerp(src.left, inset, pw)
        var r = lerp(src.right, w - inset, pw)
        var t = lerp(src.top, 0f, ph)
        var b = lerp(src.bottom, h - inset, ph)
        if (p < 0f) {
            // Plops back into the button with a squash.
            val q = minOf(0.35f, -p)
            val cx = (l + r) / 2f
            val cy = (t + b) / 2f
            val hw = (r - l) / 2f * (1f + q)
            val hh = (b - t) / 2f * (1f - q * 0.8f)
            l = cx - hw; r = cx + hw; t = cy - hh; b = cy + hh
        }
        val ease = smoothstep(0f, 1f, pc)
        val radTop = minOf(lerp(srcR, SHEET_CORNER.toPx(), ease), (r - l) / 2f, (b - t) / 2f).coerceAtLeast(0f)
        val radBottom = radTop
        val sw = kotlin.math.sin(pc * kotlin.math.PI.toFloat())
        val vel = kotlin.math.abs(m.ph.velocity + m.pw.velocity) * 0.5f
        val bs = sw * (8f + (vel * 2f).coerceIn(0f, 10f)) * density
        val bt = sw * 18f * density
        blobRectPath(m.path, l, t, r, b, radTop, bs, bt, radBottom)
        clipRim(m.path, Rect(l, t + radTop, r, b - radBottom)) {
            this@drawWithContent.drawContent()
            // It starts in the button's fill and turns into the sheet's.
            val tint = o?.tint
            val a = 1f - smoothstep(0.02f, 0.45f, pc)
            if (tint != null && a > 0f) drawRect(tint, topLeft = Offset(l - bs * 2f, t - bt * 2f), size = Size(r - l + bs * 4f, b - t + bt * 3f), alpha = a)
        }
    }
    .graphicsLayer { }

private val SHEET_INSET = 8.dp
private val SHEET_CORNER = 30.dp

/** How far in each open sheet is, 0 to 1: what [SheetScrimHost] dims and blurs the page by. */
private val SheetScrims = mutableStateListOf<() -> Float>()

/**
 * The page under an open sheet, blurred and dimmed as it is under the account card. Over the pages
 * and outside what the glass samples.
 */
@Composable
fun SheetScrimHost() {
    if (SheetScrims.isEmpty()) return
    val dark = LocalIsDark.current
    val backdrop = LocalAppBackdrop.current
    val reduceBlur = LocalReduceBlur.current || !isGlassSupported()
    val scrim = when {
        reduceBlur && dark -> Color.Black.copy(alpha = 0.62f)
        reduceBlur -> Color.Black.copy(alpha = 0.36f)
        dark -> Color.Black.copy(alpha = 0.38f)
        else -> Color.Black.copy(alpha = 0.16f)
    }
    val blurPx = with(LocalDensity.current) { 24.dp.toPx() } * 0.33f
    val shown = { SheetScrims.maxOfOrNull { it() } ?: 0f }
    Spacer(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = shown() }
            .then(
                if (!reduceBlur && backdrop != null) Modifier.drawPlainBackdrop(backdrop = backdrop, shape = { RectangleShape }, effects = { blur(blurPx * shown().coerceIn(0.05f, 1f)) })
                else Modifier,
            )
            .background(scrim),
    )
}

/**
 * BitChord's sheet, floating: the account card's glass ([glassSurface]) clear of the screen's
 * edges, the page blurred and dimmed behind it, and iOS's grabber. With liquid motion it grows
 * out of the button that opened it ([SheetMorph]; the button marks itself with [sheetOrigin],
 * or a caller passes [origin]). [scrollable] wraps the content in a scroll; sheets that bring
 * their own list (chapters, comments) pass false. With a [tint] it's solid in that colour, and
 * leaves the page as it is: for the player's, whose picture is still being watched.
 */
@Composable
fun OrielSheet(
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    maxHeight: Dp = 680.dp,
    origin: SheetOrigin? = remember { SheetOrigins.take() },
    tint: State<Color>? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val layer = LocalSheetLayer.current ?: return
    // It's drawn in the layer, but it's still the caller's: its theme, back stack entry and state.
    val locals by rememberUpdatedState(currentCompositionLocalContext)
    val dismiss by rememberUpdatedState(onDismiss)
    val body by rememberUpdatedState(content)
    val sheet: @Composable () -> Unit = remember(layer, scrollable, maxHeight, tint) {
        { CompositionLocalProvider(locals) { SheetCard({ dismiss() }, scrollable, maxHeight, origin, tint) { body() } } }
    }
    DisposableEffect(layer, sheet) {
        layer.open += sheet
        onDispose { layer.open -= sheet }
    }
}

/** The sheets open now, drawn by [SheetLayerHost]. */
@Stable
class SheetLayer {
    internal val open = mutableStateListOf<@Composable () -> Unit>()
}

val LocalSheetLayer = staticCompositionLocalOf<SheetLayer?> { null }

/** Where every [OrielSheet] is drawn: over the whole app but in its window, as opening a window of its own holds up a few frames. */
@Composable
fun SheetLayerHost(layer: SheetLayer) {
    layer.open.forEach { sheet -> key(sheet) { sheet() } }
}

@Composable
private fun SheetCard(dismiss: () -> Unit, scrollable: Boolean, maxHeight: Dp, origin: SheetOrigin?, tint: State<Color>?, content: @Composable ColumnScope.() -> Unit) {
    // A plain slide, unless liquid motion is on.
    val plain = LocalReduceAnimation.current || !LocalLiquidMotion.current
    val slide = motion(spring<Float>(dampingRatio = 1f, stiffness = 500f))
    val scope = rememberCoroutineScope()
    val morph = remember { SheetMorph(origin) }
    val close: (() -> Unit) -> Unit = { after ->
        if (!morph.closing) {
            morph.closing = true
            scope.launch {
                val out = if (plain) slide else Sp.SheetClose.unit
                val a = launch { morph.ph.animateTo(0f, out) }
                morph.pw.animateTo(0f, out)
                a.join()
                dismiss()
                after()
            }
        }
    }
    // One lambda for as long as it's open, whatever the motion settings turn to meanwhile.
    val closeNow by rememberUpdatedState(close)
    val leave: (() -> Unit) -> Unit = remember { { closeNow(it) } }
    LaunchedEffect(morph) {
        launch { morph.ph.animateTo(1f, if (plain) slide else Sp.SheetH.unit) }
        launch { morph.pw.animateTo(1f, if (plain) slide else Sp.SheetW.unit) }
    }
    // The keyboard belongs to the page under it.
    val focus = LocalFocusManager.current
    LaunchedEffect(focus) { focus.clearFocus() }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val bars = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)
    morph.below = bars.getBottom(density).toFloat()
    val drag = remember(morph, density) { SheetDrag(morph, scope, density) { leave {} } }
    val overdrag = remember(morph) { SheetOverdrag(scope) { !morph.closing && morph.drag.value == 0f && !scroll.canScrollForward } }
    PredictiveBackHandler(enabled = !morph.closing) { events ->
        try {
            events.collect { drag.pull(it.progress) }
            leave {}
        } catch (e: CancellationException) {
            drag.settle(0f)
            throw e
        }
    }
    // The page behind is blurred and dimmed under it ([SheetScrimHost]), exactly as it is behind
    // the account card, so the two read as the same glass.
    SheetScrim(morph, on = tint == null)
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
        // Covers the page from touch, and from TalkBack, which skips what's wholly covered.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { leave {} } }
                .semantics {
                    contentDescription = "Close sheet"
                    onClick("Close") { leave {}; true }
                },
        )
        // A scrolling sheet stretches as a whole past its top, rather than its content inside it.
        CompositionLocalProvider(
            LocalSheetClose provides leave,
            LocalOnGlass provides true,
            LocalUnfolded provides remember { mutableStateOf(null) },
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalOverscrollFactory provides if (scrollable) null else LocalOverscrollFactory.current,
        ) {
            val body = Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .then(
                    if (plain) Modifier else Modifier.graphicsLayer {
                        // The mock's body: it fades in late and settles from 94%, from its top.
                        val pc = morph.shown()
                        alpha = smoothstep(0.55f, 0.95f, pc)
                        val s = lerp(0.94f, 1f, smoothstep(0.4f, 1f, pc))
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    },
                )
            Column(
                Modifier.widthIn(max = SHEET_MAX_WIDTH).fillMaxWidth()
                    // Outside the morph, which shapes the card alone.
                    .windowInsetsPadding(bars)
                    .semantics { paneTitle = "Sheet"; isTraversalGroup = true }
                    // Outside the layer the drag moves, so the finger's own coordinates hold still.
                    .draggable(rememberDraggableState(drag::by), Orientation.Vertical, onDragStopped = { drag.settle(it) })
                    .nestedScroll(drag)
                    // Its bare parts take taps too, or they'd fall through to the scrim.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .then(if (plain) Modifier.graphicsLayer { translationY = morph.drag.value + (size.height + morph.below) * (1f - morph.ph.value) } else Modifier.sheetMorph(morph))
                    .then(if (scrollable) Modifier.sheetOverdrag(overdrag) else Modifier)
                    .padding(start = SHEET_INSET, end = SHEET_INSET, bottom = SHEET_INSET)
                    // The account card's glass, sampling the page: the morph only shapes it.
                    .sheetSurface(tint),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Grabber { leave {} }
                Column(
                    (if (scrollable) body.verticalScroll(scroll) else body).padding(bottom = 12.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun SheetScrim(morph: SheetMorph, on: Boolean) = DisposableEffect(morph) {
    val shown = { morph.shown() }
    if (on) SheetScrims += shown
    onDispose { SheetScrims -= shown }
}

@Composable
private fun Modifier.sheetSurface(tint: State<Color>?): Modifier {
    val shape = RoundedCornerShape(SHEET_CORNER)
    if (tint == null) return glassSurface(shape, panel = true)
    return clip(shape).drawBehind { drawRect(tint.value) }.border(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), shape)
}

private val SHEET_MAX_WIDTH = 640.dp

/** A sheet dragged down by itself or by its list at the top: let go far or fast enough, it closes. */
private class SheetDrag(
    private val morph: SheetMorph,
    private val scope: CoroutineScope,
    private val density: Density,
    private val close: () -> Unit,
) : NestedScrollConnection {
    /** Where the finger has it: ahead of [SheetMorph.drag] when several moves come in one frame. */
    private var at = 0f

    fun by(delta: Float) {
        if (morph.closing) return
        if (!morph.drag.isRunning) at = morph.drag.value
        moveTo((at + delta).coerceAtLeast(0f))
    }

    fun pull(progress: Float) = moveTo(with(density) { 56.dp.toPx() } * progress)

    private fun moveTo(y: Float) {
        at = y
        scope.launch(start = CoroutineStart.UNDISPATCHED) { morph.drag.snapTo(y) }
    }

    fun settle(velocity: Float) {
        if (morph.closing) return
        val far = with(density) { 56.dp.toPx() }
        val fast = with(density) { 125.dp.toPx() }
        // Let go far down, it goes unless it's thrown back up; short of that, only if it's thrown down.
        val enough = if (morph.drag.value > far) -fast else fast
        if (morph.drag.value > 0f && velocity > enough) close()
        else scope.launch { morph.drag.animateTo(0f, spring(dampingRatio = 1f, stiffness = 500f)) }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
        val up = maxOf(available.y, -morph.drag.value)
        if (up == 0f) return Offset.Zero
        by(up)
        return Offset(0f, up)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
        by(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (morph.drag.value <= 0f) return Velocity.Zero
        settle(available.y)
        return available
    }
}

/**
 * The sheet pulled up past its top: iOS's gives, less and less the further it's pulled, and
 * springs back on release. The finger is watched, never consumed, so the drag and
 * fling-to-dismiss still run.
 */
private class SheetOverdrag(private val scope: CoroutineScope, private val canStretch: () -> Boolean) {
    val stretch = Animatable(0f)

    fun Modifier.stretched(): Modifier = this
        .pointerInput(Unit) {
            val limit = size.height * 0.5f
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                scope.launch { stretch.stop() }
                var over = stretch.value.let { if (it > 0f) unRubber(it, limit) else 0f }
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val dy = change.position.y - change.previousPosition.y
                    over = when {
                        dy < 0f && canStretch() -> over - dy
                        dy > 0f -> (over - dy).coerceAtLeast(0f)
                        else -> over
                    }
                    val shown = rubber(over, limit)
                    scope.launch { stretch.snapTo(shown) }
                }
                scope.launch { stretch.animateTo(0f, spring(dampingRatio = 1f, stiffness = 400f)) }
            }
        }
        // A floating card: it rises whole, its gap from the screen's edge with it.
        .graphicsLayer { translationY = -stretch.value }
}

private fun Modifier.sheetOverdrag(overdrag: SheetOverdrag): Modifier = with(overdrag) { this@sheetOverdrag.stretched() }

/** UIScrollView's rubber band: the further past, the less it gives, never beyond [limit]. */
private fun rubber(x: Float, limit: Float): Float = if (x <= 0f || limit <= 0f) 0f else limit * (1f - 1f / (x * 0.55f / limit + 1f))
private fun unRubber(y: Float, limit: Float): Float = if (y <= 0f || y >= limit) 0f else limit / 0.55f * (1f / (1f - y / limit) - 1f)

/** iOS's grabber. Drawn only; for TalkBack it's the sheet's close, since the drag has no other equivalent. */
@Composable
private fun Grabber(onDismiss: () -> Unit) {
    Box(
        Modifier.padding(top = 7.dp, bottom = 9.dp).size(36.dp, 5.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f))
            .semantics {
                contentDescription = "Close sheet"
                onClick("Close") { onDismiss(); true }
                dismiss { onDismiss(); true }
            },
    )
}

/** A sheet's title row: the title at its start, after the way back where there's one, and the ✕ (or [trailing] before it) at its end. */
@Composable
fun SheetTitle(title: String, onBack: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val close = LocalSheetClose.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = if (onBack == null) SHEET_GUTTER else 8.dp, end = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        onBack?.let { SheetCircle(OrielIcons.Back, "Back", 13.dp, it) }
        Text(
            title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = if (onBack == null) 0.dp else 6.dp, end = 8.dp).semantics { heading() },
        )
        trailing?.invoke()
        SheetCircle(OrielIcons.Close, "Close", 13.dp) { close {} }
    }
}

/** A text button in a sheet's title bar (Cancel, Done, New), with a 44dp hit area. */
@Composable
fun SheetAction(text: String, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).clickable { haptics.play(Haptic.Tap); onClick() }.padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
    }
}
