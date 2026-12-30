package app.oriel.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.oriel.data.MiniPlayer
import app.oriel.ui.AppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.VideoHandoff
import app.oriel.ui.components.TAB_BAR_HEIGHT
import app.oriel.ui.components.TopBarContentHeight
import app.oriel.ui.components.floatingBarInsets
import app.oriel.ui.components.toPx
import app.oriel.ui.glass.LocalAppBackdrop
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.DropletShape
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.PlayerSpring
import app.oriel.ui.theme.SheetSpring
import app.oriel.ui.theme.SmoothedVelocity
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.animatedBackground
import app.oriel.ui.theme.midFlight
import app.oriel.ui.theme.motion
import app.oriel.ui.theme.project
import app.oriel.ui.theme.smoothstep
import app.oriel.ui.theme.themePalette
import app.oriel.util.Thumbnails
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val PIP_MAX_WIDTH = 232.dp
private val PIP_MARGIN = 12.dp
internal val PIP_CORNER = 14.dp
/** How small a pinch can make the window, relative to its default size. */
private const val PIP_MIN_SCALE = 0.7f

/** The deceleration a throw is projected with to pick the corner it lands in (about 0.2 s of its speed). */
private const val PIP_THROW_RATE = 0.995f

/**
 * The player as one surface that flies: collapsed, a picture-in-picture window floating over
 * the app in a corner; the same picture grows into the top of the watch page as the sheet
 * rises, and fills the screen in fullscreen. The picture is a single TextureView the whole
 * way, so nothing reloads or flashes mid-flight.
 *
 * Drag the picture down to float it, throw the window to any corner (or away to stop),
 * tap it to open the page; the gesture hands over to a spring at release.
 */
@Composable
fun PlayerHost(app: AppState, withTabBar: Boolean, hidden: Boolean, inPip: Boolean) {
    val connection = app.connection
    val sheet = app.sheet
    val current by connection.current.collectAsState()
    val watchState by app.watch.state.collectAsState()
    // Optimistic: a tapped video opens its page at once, before a cold-starting service
    // has reported it as current; the player catches up underneath.
    val opening by remember { derivedStateOf { sheet.progress.targetValue > 0.5f } }
    val video = current ?: watchState.video?.takeIf { opening }
    val audioOnly by connection.audioOnly.collectAsState()

    if (video == null) {
        // The queue ended or was closed while the page was open. (Checked again here: on the
        // first frame the player may simply not have reported its video yet.)
        LaunchedEffect(Unit) {
            if (connection.current.value != null) return@LaunchedEffect
            // Fullscreen's own effect left with the player; don't strand the bars hidden and the screen sideways.
            if (sheet.fullscreen) {
                sheet.fullscreen = false
                showSystemChrome(app.activity)
            }
            if (sheet.progress.value > 0f) sheet.collapse()
        }
        return
    }
    if (inPip) {
        VideoSurface(connection, video, Modifier.fillMaxSize(), audioOnly = audioOnly)
        return
    }
    val showing by remember { derivedStateOf { sheet.progress.value > 0.001f || sheet.fullscreen } }
    if (hidden && !showing) return

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = rememberHaptics()
    val palette = themePalette()
    val videoSize by connection.videoSize.collectAsState()
    var settingsOpen by remember { mutableStateOf(false) }
    var chaptersOpen by remember { mutableStateOf(false) }
    // Fill is per video and per visit to fullscreen: the next video, or the next time in, starts fitted.
    var zoomed by remember(video.id) { mutableStateOf(false) }
    LaunchedEffect(sheet.fullscreen) { if (!sheet.fullscreen) { zoomed = false; sheet.shelf.drop() } }

    FullscreenEffects(app)
    BackHandler(enabled = sheet.fullscreen) { sheet.fullscreen = false }
    BackHandler(enabled = !sheet.fullscreen && sheet.expanded) { sheet.collapse() }
    LaunchedEffect(video.id) { if (app.watch.state.value.video?.id != video.id) app.watch.load(video) }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val barsBottom = floatingBarInsets.asPaddingValues().calculateBottomPadding() + 2.dp + (if (withTabBar) TAB_BAR_HEIGHT else 0.dp)

    // Collapsed, the picture floats over the app as a picture-in-picture window: it can be
    // thrown to any corner, or away to stop. These hold its drag, relative to
    // the corner it rests in, and the fade of a throw away.
    val pipDrag = remember { androidx.compose.animation.core.Animatable(Offset.Zero, Offset.VectorConverter) }
    // Read when a release runs: the drag handler outlives the composition that set it up.
    val reduceMotion by rememberUpdatedState(LocalReduceAnimation.current)
    val pipGone = remember { androidx.compose.animation.core.Animatable(0f) }
    // 1 while the window is held where letting go puts it away, 0 otherwise;
    // which zone it's in now ([pipZoneAt]) and which it was in last, for drawing it.
    val pipZone = remember { androidx.compose.animation.core.Animatable(0f) }
    var pipZoneSide by remember { mutableIntStateOf(0) }
    var pipZoneEdge by remember { mutableIntStateOf(1) }
    // The liquid part of the flight: stretch with speed, squash on landing, a thumbnail that grows
    // into the picture. All drawn, and only with Liquid motion on; off (or under Reduce motion)
    // it's the plain flight.
    val liquid = LocalLiquidMotion.current && !LocalReduceAnimation.current
    SideEffect { sheet.liquid = liquid }
    val liquidNow by rememberUpdatedState(liquid)
    // Collapsed, it is a bar on the dock, or a window floating free of it.
    val inBar by app.graph.settings.state.collectSlice { it.miniPlayer == MiniPlayer.BAR }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun pipZoneSpring() = if (liquidNow) Sp.Bouncy.unit else androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 700f, visibilityThreshold = 0.001f)
    val dragSpeed = remember { SmoothedVelocity() }
    // The sheet's speed under the finger, in progress per second: read only while drawing.
    var dragVelocity by remember { mutableFloatStateOf(0f) }
    // The same for fullscreen's push and pull under the finger (per second, in the push's units
    // and in screen heights): read only while drawing.
    val fsSpeed = remember { SmoothedVelocity() }
    var fsDragVelocity by remember { mutableFloatStateOf(0f) }
    var drop by remember { mutableStateOf<Drop?>(null) }
    // Which drag has the picture, for the droplet left at the dock: the sheet's, or the window's pan.
    var sheetDragging by remember { mutableStateOf(false) }
    var panning by remember { mutableStateOf(false) }
    // The window's speed under a pan, px per second: read only while drawing.
    val panSpeedX = remember { SmoothedVelocity() }
    val panSpeedY = remember { SmoothedVelocity() }
    val hostInWindow = remember { floatArrayOf(0f, 0f) }
    // A tap's thumbnail is taken up here, as the tap is composed: an effect, a frame later,
    // would show the picture leaving the dock before the thumbnail appeared.
    val seenHandoff = remember { arrayOfNulls<VideoHandoff>(1) }
    sheet.handoff.let { h ->
        if (h !== seenHandoff[0]) {
            seenHandoff[0] = h
            // Only the tap that's happening: not one replayed when the player comes back later.
            if (h != null && liquid && !sheet.fullscreen && System.nanoTime() - h.at < 1_000_000_000L) {
                val from = h.origin?.bounds?.let { Box4(it.left - hostInWindow[0], it.top - hostInWindow[1], it.width, it.height) }
                // With no thumbnail to grow from (a link, a notification) it still rides the sheet,
                // blooming where the picture lands rather than rising out of the dock.
                drop = Drop(from, h.origin?.corner ?: 0f, h.origin?.art ?: Thumbnails.frame(h.videoId, 720), docked = h.fromDock, ghost = h.windowShowing)
            }
        }
    }
    val lastVideo = remember { arrayOfNulls<String>(1) }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .onPlaced { val o = it.positionInWindow(); hostInWindow[0] = o.x; hostInWindow[1] = o.y }
            .graphicsLayer { alpha = 1f - pipGone.value },
    ) {
        val W = constraints.maxWidth.toFloat()
        val H = constraints.maxHeight.toFloat()
        val px = { d: Dp -> with(density) { d.toPx() } }

        // Tall videos get a taller frame on the watch page, as YouTube gives them, up to 62% of the screen.
        val aspect = if (videoSize.width > 0 && videoSize.height > 0) videoSize.width.toFloat() / videoSize.height else 16f / 9f
        // In landscape (a phone turned for fullscreen, a tablet) 16:9 of the width is taller
        // than the cap, so the floor gives way to it rather than forming an empty range.
        val maxH = H * 0.62f
        // A wide tablet in landscape puts what to watch next beside the video, so the picture
        // takes the left part of the screen rather than all of it.
        val split = LocalWindowLayout.current.splitWatch
        val fullW = if (split) W * SPLIT_VIDEO_FRACTION else W
        val fullH = (fullW / aspect).coerceIn(minOf(fullW * 9f / 16f, maxH), maxH)
        val fullVideo = Box4(0f, px(statusTop), fullW, fullH)
        val screen = Box4(0f, 0f, W, H)

        // The window: about half the width for a wide video, as tall as a third of the screen
        // for a tall one, kept clear of the status bar's row of buttons and of the tab bar.
        // A pinch scales that, up to the width of the screen or 45% of its height.
        val margin = px(PIP_MARGIN)
        val baseW = minOf(W * 0.5f, px(PIP_MAX_WIDTH)).let { w -> if (w / aspect > H * 0.3f) H * 0.3f * aspect else w }
        fun pipSizeAt(scale: Float): Offset {
            var w = baseW * scale
            var h = w / aspect
            if (w > W - 2 * margin) { w = W - 2 * margin; h = w / aspect }
            if (h > H * 0.45f) { h = H * 0.45f; w = h * aspect }
            return Offset(w, h)
        }
        val pipMaxScale = pipSizeAt(10f).x / baseW
        val pipSize = pipSizeAt(sheet.pipScale)
        val pipW = pipSize.x
        val pipH = pipSize.y
        val pipTop = px(statusTop) + px(TopBarContentHeight) + margin
        fun cornerAt(i: Int, size: Offset = pipSize) =
            Offset(if (i % 2 == 0) margin else W - size.x - margin, if (i < 2) pipTop else H - px(barsBottom) - size.y - margin)
        val pipBottom = cornerAt(3).y
        val rest = cornerAt(sheet.pipCorner)
        // The window's resting place. A drag moves it in the layer (translation), not the
        // layout: relaying out the TextureView every frame lags.
        val mini = if (inBar) density.miniGeometry(W, H - px(barsBottom), aspect, rtl) else null
        val pipRest = mini?.picture ?: Box4(rest.x, rest.y, pipW, pipH)
        // The mini player tucks into the folded tab bar the same way.
        val pipShift = { pipDrag.value + (mini?.shift(app.dock.fold.value) ?: Offset.Zero) }
        val pipRect = {
            val from = mini?.at(app.dock.fold.value) ?: pipRest
            val d = pipDrag.value
            from.copy(x = from.x + d.x, y = from.y + d.y)
        }
        val travel = ((if (mini != null) pipRest.y else pipBottom) - fullVideo.y).coerceAtLeast(1f)
        // The details start under the picture, or (split) at its top, beside it.
        val contentTop = if (split) fullVideo.y else fullVideo.y + fullVideo.h
        // Where the picture rests at the sheet's progress now: what a drop flies into.
        val pictureAt = {
            val d = mini?.shift(app.dock.fold.value) ?: Offset.Zero
            pipRest.copy(x = pipRest.x + d.x, y = pipRest.y + d.y).lerpTo(fullVideo, sheet.progress.value)
        }
        // The sheet grows out of the tapped thumbnail, not the dock, while one is flying with it.
        val sheetFrom = { drop?.takeIf { it.docked }?.from ?: pipRect() }

        // ---- a new video: its thumbnail hands off into the player ------------------------------
        val handoff = sheet.handoff
        LaunchedEffect(handoff) {
            val d = drop ?: return@LaunchedEffect
            if (handoff == null || seenHandoff[0] !== handoff) return@LaunchedEffect
            if (d.docked) {
                // It flies with the sheet: done when the sheet lands, turns back, or a finger takes it.
                snapshotFlow { sheet.progress.value >= 0.999f || sheet.progress.targetValue < 0.5f || drop !== d }.first { it }
            } else {
                // Into the page already open, the picture wobbles as it's hit (the mock's jelly kick).
                sheet.jiggle()
                d.flight.animateTo(1f, Sp.Player.unit)
            }
            if (drop === d) {
                d.shown.animateTo(0f, androidx.compose.animation.core.tween(220))
                if (drop === d) drop = null
            }
        }
        // A video that changed without a tap (the queue moving on, a link): the new picture blooms
        // in place, the old one giving way under it.
        LaunchedEffect(video.id) {
            val before = lastVideo[0]
            lastVideo[0] = video.id
            if (before == null || before == video.id || !liquid || sheet.fullscreen) return@LaunchedEffect
            val h = sheet.handoff
            if (h != null && h.videoId == video.id && System.nanoTime() - h.at < 3_000_000_000L && h.origin != null) return@LaunchedEffect
            if (drop != null) return@LaunchedEffect
            val d = Drop(null, 0f, Thumbnails.frame(video.id, 720), docked = false, ghost = false)
            drop = d
            sheet.jiggle()
            d.flight.animateTo(1f, Sp.Player.unit)
            if (drop === d) {
                d.shown.animateTo(0f, androidx.compose.animation.core.tween(220))
                if (drop === d) drop = null
            }
        }

        val pipCorner = px(if (inBar) MINI_PICTURE_CORNER else PIP_CORNER)
        val progress = sheet.progress
        val fullscreen = sheet.fullscreen
        val fsAnim = remember { androidx.compose.animation.core.Animatable(0f) }
        // A swipe up that finishes fullscreen hands its speed on, so the flight doesn't pause at release.
        val fsThrow = remember { floatArrayOf(0f) }
        LaunchedEffect(fullscreen) {
            val target = if (fullscreen) 1f else 0f
            val v = fsThrow[0].also { fsThrow[0] = 0f }
            // Liquid, on the mock's player spring: it carries past the screen's edges and back
            // (drawn as a stretch going in and a squash landing on the page), as the flight to the window does.
            if (reduceMotion) fsAnim.snapTo(target) else fsAnim.animateTo(target, if (liquidNow) Sp.Player.unit else PlayerSpring, initialVelocity = v)
        }

        // ---- the drag that moves the sheet ------------------------------------------------
        val tracker = remember { VelocityTracker() }
        var dragTotal by remember { mutableFloatStateOf(0f) }
        var panTotal by remember { mutableStateOf(Offset.Zero) }
        var pinched by remember { mutableStateOf(false) }
        // Past the point where letting go commits (out of fullscreen, into it, the window put away):
        // one tick as the finger crosses it, as iOS marks it, and none again at the release.
        var armed by remember { mutableStateOf(false) }
        fun arm(past: Boolean) {
            if (past && !armed) haptics.play(Haptic.Tick)
            armed = past
        }
        val latestTravel by rememberUpdatedState(travel)
        // The drag started as a swipe up on the floating window (as opposed to one on the page).
        var rising by remember { mutableStateOf(false) }
        fun release() {
            val v = tracker.calculateVelocity().y
            tracker.resetTracking()
            val p = progress.value
            val target = when {
                // A swipe up on the window opens the page unless it's pulled back down: it's
                // already a deliberate gesture, so it needn't be carried halfway.
                rising -> if (v > px(300.dp)) 0f else if (v < -px(150.dp) || p > 0.1f) 1f else 0f
                v < -900f -> 1f
                v > 900f -> 0f
                else -> if (p > 0.5f) 1f else 0f
            }
            rising = false
            haptics.play(if (target == 1f) Haptic.Expand else Haptic.Tap)
            dragVelocity = 0f
            scope.launch { sheet.settle(target, -v / latestTravel) }
        }
        // Follows the finger at once and in order: a snap queued behind the release would
        // cancel the settling spring and leave the sheet where the finger left it.
        fun follow(dy: Float) {
            val p = (progress.value - dy / latestTravel).coerceIn(0f, 1f)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { progress.snapTo(p) }
        }
        // Carries the collapsed player off by [out], stops the video, and is back in place for the next one.
        fun putAway(out: Offset, v: Offset) {
            scope.launch {
                if (reduceMotion) {
                    pipGone.snapTo(1f)
                } else {
                    launch { pipGone.animateTo(1f, androidx.compose.animation.core.tween(240)) }
                    pipDrag.animateTo(pipDrag.value + out, androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 300f), v)
                }
                connection.stop()
                // Back in place once the player is gone, for the next video.
                withTimeoutOrNull(1_500) { connection.current.first { it == null } }
                pipDrag.snapTo(Offset.Zero)
                pipZone.snapTo(0f)
                pipZoneSide = 0
                pipGone.snapTo(0f)
            }
        }
        // The mini player pulled down: past [MINI_AWAY], or flicked, letting go stops the video.
        fun releaseMini() {
            val v = tracker.calculateVelocity().y
            tracker.resetTracking()
            val pulled = pipDrag.value.y
            if (pulled > px(MINI_AWAY) || (v > 900f && pulled > px(8.dp))) {
                if (!armed) haptics.play(Haptic.Tap)
                putAway(Offset(0f, H - pipRest.y), Offset(0f, v))
            } else {
                scope.launch { if (reduceMotion) pipDrag.snapTo(Offset.Zero) else pipDrag.animateTo(Offset.Zero, Sp.Bouncy.spec(Offset(0.5f, 0.5f)), Offset(0f, v)) }
            }
            armed = false
        }
        // The window's throw, as iOS's PiP throws: where the flick would carry it picks the
        // corner, and the spring starts at the finger's speed. Only an explicit throw away puts it
        // away (see [pipRelease]): letting go of it anywhere else on the screen just lands it.
        fun releasePip() {
            val v = tracker.calculateVelocity().let { Offset(it.x, it.y) }
            tracker.resetTracking()
            // A pinch may have left it a size its corner can't take; settle on the size it shows.
            sheet.pipScale = sheet.pipScale.coerceIn(PIP_MIN_SCALE, pipMaxScale)
            val here = rest + pipDrag.value
            val outcome = pipRelease(here.x, here.y, pipW, pipH, W, H, H - px(barsBottom), v.x, v.y, px(PIP_FLING_AWAY), pinched)
            if (outcome != PipRelease.Land) {
                if (!armed) haptics.play(Haptic.Tap)
                armed = false
                putAway(
                    when (outcome) {
                        PipRelease.AwayLeft -> Offset(-W, v.y * 0.15f)
                        PipRelease.AwayRight -> Offset(W, v.y * 0.15f)
                        else -> Offset(v.x * 0.15f, H - here.y)
                    },
                    v,
                )
                return
            }
            armed = false
            if (pipZoneSide != 0) {
                pipZoneSide = 0
                scope.launch { if (reduceMotion) pipZone.snapTo(0f) else pipZone.animateTo(0f, pipZoneSpring()) }
            }
            // Where the throw would carry it, as UIScrollView projects a fling at its normal rate.
            val aim = here + Offset(project(v.x, PIP_THROW_RATE), project(v.y, PIP_THROW_RATE))
            val centre = aim + Offset(pipW / 2, pipH / 2)
            val corner = (0..3).minBy { (cornerAt(it) + Offset(pipW / 2, pipH / 2) - centre).getDistanceSquared() }
            if (corner != sheet.pipCorner) haptics.play(Haptic.Select)
            val from = here - cornerAt(corner)
            sheet.pipCorner = corner
            scope.launch {
                pipDrag.snapTo(from)
                // Tuned with the throw: a little give as it lands, at the finger's speed. Liquid, it
                // lands on the mock's bouncy spring and squashes into its corner.
                if (reduceMotion) pipDrag.snapTo(Offset.Zero)
                else if (liquidNow) pipDrag.animateTo(Offset.Zero, Sp.Bouncy.spec(Offset(0.5f, 0.5f)), v)
                else pipDrag.animateTo(Offset.Zero, androidx.compose.animation.core.spring(dampingRatio = 0.78f, stiffness = 260f), v)
            }
        }
        // Grows and shrinks the window about its own centre, under the fingers; its corner anchor
        // moves with its size, so this returns the drag that takes up the difference.
        fun pinchPip(zoom: Float): Offset {
            pinched = true
            val old = pipSizeAt(sheet.pipScale)
            val scale = (sheet.pipScale * zoom).coerceIn(PIP_MIN_SCALE * 0.9f, pipMaxScale * 1.05f)
            val new = pipSizeAt(scale)
            sheet.pipScale = scale
            return cornerAt(sheet.pipCorner, old) - cornerAt(sheet.pipCorner, new) + (old - new) / 2f
        }
        // The drag handler outlives compositions; these read the window's geometry as it is now.
        val latestReleasePip by rememberUpdatedState({ releasePip() })
        val latestReleaseMini by rememberUpdatedState({ releaseMini() })
        val barNow by rememberUpdatedState(inBar)
        val latestPinchPip by rememberUpdatedState({ zoom: Float -> pinchPip(zoom) })
        // In a zone where letting go puts the window away (as pipRelease judges it): it shrinks
        // and dims there, with a tick as it enters, so the release isn't a surprise.
        val latestArmPip by rememberUpdatedState({ drag: Offset ->
            val side = pipZoneAt(rest.x + drag.x, rest.y + drag.y, pipW, pipH, W, H - px(barsBottom))
            arm(side != 0)
            if (side != pipZoneSide) {
                if (side != 0) pipZoneEdge = side
                pipZoneSide = side
                scope.launch { if (reduceMotion) pipZone.snapTo(if (side != 0) 1f else 0f) else pipZone.animateTo(if (side != 0) 1f else 0f, pipZoneSpring()) }
            }
        })
        // In fullscreen the picture follows a finger down, and lets go of fullscreen past a
        // threshold or on a flick; short of it, it springs back.
        val fsPull = remember { androidx.compose.animation.core.Animatable(0f) }
        fun releaseFullscreen(cancelled: Boolean = false) {
            val v = tracker.calculateVelocity().y
            tracker.resetTracking()
            if (sheet.fullscreen) sheet.shelf.release(v, px(SHELF_TRAVEL), reduceMotion, cancelled)
            // Cancelled (a second finger's pinch took over, the system took the touch), it only springs back.
            val leave = !cancelled && fsPull.value > 0f && (dragTotal > px(72.dp) || (v > 900f && dragTotal > px(16.dp)))
            if (leave) { if (!armed) haptics.play(Haptic.Tap); sheet.fullscreen = false }
            armed = false
            val throwV = if (cancelled || fsPull.value == 0f) 0f else v.coerceIn(-4000f, 4000f)
            // Liquid, the picture that stays springs back with a wobble, the mock's bouncy spring.
            scope.launch { if (reduceMotion) fsPull.snapTo(0f) else fsPull.animateTo(0f, if (liquidNow && !leave) Sp.Bouncy.px else SheetSpring, initialVelocity = throwV) }
        }
        // Expanded, a drag up grows the picture toward fullscreen under the finger (the same
        // flight the button runs, held at the finger's place), and letting go past a quarter of
        // the way, or flicking up, finishes it; short of that it settles back.
        fun pushFullscreen(dragUp: Float) {
            val f = (dragUp / (H * 0.45f)).coerceIn(0f, 1.2f)
            val eased = if (f < 0.85f) f else 0.85f + (f - 0.85f) * 0.3f
            scope.launch(start = CoroutineStart.UNDISPATCHED) { fsAnim.snapTo(eased.coerceIn(0f, 0.95f)) }
        }
        fun releasePush(cancelled: Boolean = false) {
            val v = tracker.calculateVelocity().y
            tracker.resetTracking()
            val go = !cancelled && (fsAnim.value > 0.22f || (v < -900f && dragTotal < -px(16.dp)))
            // The flight's speed in its own units: the push grows over 45% of the screen's height.
            val flight = if (cancelled) 0f else (-v / (H * 0.45f)).coerceIn(-8f, 8f)
            if (go) { if (!armed) haptics.play(Haptic.Expand); fsThrow[0] = flight.coerceAtLeast(0f); sheet.fullscreen = true }
            // PlayerSpring, not SheetSpring: this is a 0-to-1 value, and SheetSpring's half-unit
            // threshold would end the settle at once.
            else scope.launch { if (reduceMotion) fsAnim.snapTo(0f) else fsAnim.animateTo(0f, if (liquidNow) Sp.Bouncy.unit else PlayerSpring, initialVelocity = flight) }
            armed = false
        }
        // The drag handler outlives compositions; these see the screen as it is now, after a resize.
        val latestPushFullscreen by rememberUpdatedState({ dragUp: Float -> pushFullscreen(dragUp) })
        val latestReleaseFullscreen by rememberUpdatedState({ cancelled: Boolean -> releaseFullscreen(cancelled) })
        val latestReleasePush by rememberUpdatedState({ cancelled: Boolean -> releasePush(cancelled) })
        // One handler for every state, deciding as each drag starts: Compose restarts a pointer
        // handler whose code changes, killing a drag in progress.
        val pictureScreen = remember { ScreenPosition() }
        val barScreen = remember { ScreenPosition() }
        val shelfScreen = remember { ScreenPosition() }
        fun dragging(screen: ScreenPosition) = Modifier.screenPosition(screen).pointerInput(Unit) {
            var onDock = false
            var startedExpanded = false
            var startedFullscreen = false
            var floating = false
            detectPictureDrag(
                screen = screen,
                pansFreely = { progress.value < 0.01f && !sheet.fullscreen && !barNow },
                onStart = { mode ->
                    val pan = mode == PictureDrag.Pan
                    onDock = barNow && progress.value < 0.01f && !sheet.fullscreen
                    rising = mode == PictureDrag.Rise || onDock
                    dragTotal = 0f; panTotal = Offset.Zero; pinched = false; armed = false; tracker.resetTracking()
                    dragSpeed.reset(); dragVelocity = 0f
                    fsSpeed.reset(); fsDragVelocity = 0f
                    // A finger takes the player from a thumbnail's flight: it's the player's again.
                    if (drop?.docked == true) drop = null
                    floating = pan
                    panning = pan
                    sheetDragging = !pan
                    panSpeedX.reset(); panSpeedY.reset()
                    startedExpanded = progress.value > 0.99f
                    startedFullscreen = sheet.fullscreen
                    sheet.shelf.grab()
                    if (pan) scope.launch { pipDrag.stop() }
                },
                onEnd = {
                    panning = false
                    sheetDragging = false
                    fsDragVelocity = 0f
                    when {
                        floating -> latestReleasePip()
                        onDock && pipDrag.value.y > 0f -> latestReleaseMini()
                        startedFullscreen -> latestReleaseFullscreen(false)
                        startedExpanded && dragTotal < 0f && progress.value > 0.99f -> latestReleasePush(false)
                        else -> release()
                    }
                },
                // A cancelled drag puts back what it was growing rather than committing it.
                onCancel = {
                    panning = false
                    sheetDragging = false
                    fsDragVelocity = 0f
                    when {
                        floating -> latestReleasePip()
                        onDock && pipDrag.value.y > 0f -> latestReleaseMini()
                        startedFullscreen -> latestReleaseFullscreen(true)
                        startedExpanded && dragTotal < 0f && progress.value > 0.99f -> latestReleasePush(true)
                        else -> release()
                    }
                },
            ) { uptime, delta, zoom ->
                if (floating) {
                    panTotal += delta
                    tracker.addPosition(uptime, panTotal)
                    panSpeedX.add(uptime, panTotal.x)
                    panSpeedY.add(uptime, panTotal.y)
                    val moved = pipDrag.value + delta + (if (zoom != 1f) latestPinchPip(zoom) else Offset.Zero)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { pipDrag.snapTo(moved) }
                    if (!pinched) latestArmPip(moved)
                    return@detectPictureDrag
                }
                val dy = delta.y
                dragTotal += dy
                tracker.addPosition(uptime, Offset(0f, dragTotal))
                if (startedFullscreen) {
                    // Up, it draws what's next over the picture. Down, it resists past the threshold, like a rubber band.
                    if (sheet.fullscreen) sheet.shelf.follow(-dragTotal, px(SHELF_TRAVEL))
                    val pull = if (sheet.shelf.held) 0f else dragTotal.coerceAtLeast(0f)
                    arm(pull > px(72.dp))
                    val limit = px(160.dp)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { fsPull.snapTo(if (pull < limit) pull else limit + (pull - limit) * 0.3f) }
                    fsSpeed.add(uptime, fsPull.value / H)
                    fsDragVelocity = fsSpeed.velocity
                    return@detectPictureDrag
                }
                if (sheet.fullscreen) return@detectPictureDrag
                if (onDock) {
                    val down = if (progress.value > 0f) 0f else dragTotal.coerceAtLeast(0f)
                    if (down != pipDrag.value.y) scope.launch(start = CoroutineStart.UNDISPATCHED) { pipDrag.snapTo(Offset(0f, down)) }
                    arm(down > px(MINI_AWAY))
                    if (down > 0f) return@detectPictureDrag
                }
                if (startedExpanded && dragTotal < 0 && progress.value > 0.99f) {
                    latestPushFullscreen(-dragTotal)
                    arm(fsAnim.value > 0.22f)
                    fsSpeed.add(uptime, fsAnim.value)
                    fsDragVelocity = fsSpeed.velocity
                    return@detectPictureDrag
                }
                if (fsAnim.value > 0f && !sheet.fullscreen) scope.launch(start = CoroutineStart.UNDISPATCHED) { fsAnim.snapTo(0f) }
                follow(dy)
                dragSpeed.add(uptime, progress.value)
                dragVelocity = dragSpeed.velocity
            }
        }

        // ---- the mini player's bar, under the picture --------------------------------------
        val barShowing by remember { derivedStateOf { progress.value < 0.3f && !sheet.fullscreen } }
        if (mini != null && barShowing && !hidden) {
            MiniBar(
                app, video, mini, app.dock,
                Modifier
                    .graphicsLayer {
                        // Not while a thumbnail brings in the first video: there was no bar to leave.
                        alpha = if (drop.let { it?.docked == true && !it.ghost }) 0f else 1f - smoothstep(0f, 0.25f, progress.value)
                        translationY = pipDrag.value.y - progress.value * px(120.dp)
                    }
                    .then(dragging(barScreen)),
            ) { haptics.play(Haptic.Expand); sheet.expand() }
        }

        // ---- the sheet: grows out of the window into the page ------------------------------
        val warm = rememberWarm()
        if (showing || warm) {
            Box(
                Modifier
                    .fillMaxSize()
                    .layout { m, _ ->
                        // The mock's page is the whole screen from the start, its colour fading in;
                        // without motion it grows out of the window.
                        val r = if (liquid) screen else sheetFrom().lerpTo(screen, progress.value)
                        val p = m.measure(Constraints.fixed(r.w.roundToInt().coerceAtLeast(1), r.h.roundToInt().coerceAtLeast(1)))
                        layout(constraints.maxWidth, constraints.maxHeight) { if (showing) p.place(r.x.roundToInt(), r.y.roundToInt()) }
                    }
                    .then(
                        if (liquid) Modifier else Modifier
                            .graphicsLayer {
                                val c = lerp(pipCorner, 0f, (progress.value * 1.4f).coerceAtMost(1f))
                                shape = RoundedCornerShape(c)
                                clip = true
                            }
                            .animatedBackground(palette.background.copy(alpha = 1f)),
                    ),
            ) {
                if (liquid) Box(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = smoothstep(0f, 0.55f, progress.value) }
                        .animatedBackground(palette.background.copy(alpha = 1f)),
                )
                Box(
                    Modifier
                        .layout { m, c ->
                            val p = m.measure(Constraints.fixed(W.roundToInt(), (H - contentTop).roundToInt().coerceAtLeast(1)))
                            layout(c.maxWidth, c.maxHeight) {
                                val from = if (liquid) screen else sheetFrom()
                                val sheetY = lerp(from.y, 0f, progress.value)
                                val sheetX = lerp(from.x, 0f, progress.value)
                                // Liquid, the mock's: the details rise 320 dp into place. Plain, 48.
                                val rise = px(if (liquid) 320.dp else 48.dp)
                                p.place((-sheetX).roundToInt(), (contentTop - sheetY + (1f - progress.value) * rise).roundToInt())
                            }
                        }
                        .graphicsLayer {
                            val fc = fsAnim.value.coerceIn(0f, 1f)
                            if (liquid) {
                                // The mock's: the details fade in from a third of the way, and grow
                                // from 94% as the sheet body does; going fullscreen they fall away
                                // under the picture, shrinking a little as they go.
                                alpha = smoothstep(0.35f, 0.95f, progress.value) * (1f - fc)
                                val k = lerp(0.94f, 1f, smoothstep(0.4f, 1f, progress.value)) * (1f - 0.06f * fc)
                                scaleX = k
                                scaleY = k
                                transformOrigin = TransformOrigin(0.5f, 0f)
                                translationY = fc * px(56.dp)
                            } else {
                                alpha = ((progress.value - 0.3f) / 0.7f).coerceIn(0f, 1f) * (1f - fsAnim.value)
                            }
                            // Into a page already open, the new video's details pour in under the drop.
                            val d = drop
                            if (d != null && !d.docked) {
                                val f = d.flight.value.coerceIn(0f, 1f)
                                // Gentler for a video that changed by itself than for one tapped into.
                                val floor = if (d.from == null) 0.6f else 0.35f
                                alpha *= floor + (1f - floor) * smoothstep(0.2f, 0.9f, f)
                                translationY += (1f - f) * px(if (d.from == null) 16.dp else 40.dp)
                            }
                        },
                ) {
                    WatchContent(app, palette, split = if (split) WatchSplit(with(density) { fullH.toDp() }, with(density) { fullW.toDp() }) else null)
                }
            }
        }

        // ---- the droplet left at the dock --------------------------------------------------------
        val dockShowing by remember(liquid, inBar) {
            derivedStateOf {
                val e = progress.value
                liquid && !inBar && drop == null && !sheet.fullscreen &&
                    ((e > 0.004f && e < 0.5f && (progress.isRunning || sheetDragging)) ||
                        (panning && pipDrag.value.getDistance() / travel in 0.004f..0.5f))
            }
        }
        if (dockShowing) {
            DockDrop(pipRest, fullVideo, screen, travel, panning, { pipDrag.value }, { progress.value }, palette)
        }

        // ---- the picture ----------------------------------------------------------------------
        Box(
            Modifier
                .fillMaxSize()
                .layout { m, _ ->
                    // Absorbed where it floats while the new video grows out of its thumbnail.
                    val absorbing = drop?.docked == true && progress.value < 0.999f
                    val docked = if (absorbing) pipRest else pipRest.lerpTo(fullVideo, progress.value)
                    // The liquid spring's carry past either end is drawn (a stretch, a squash), not laid out.
                    val r = docked.lerpTo(screen, fsAnim.value.coerceIn(0f, 1f))
                    val p = m.measure(Constraints.fixed(r.w.roundToInt().coerceAtLeast(1), r.h.roundToInt().coerceAtLeast(1)))
                    layout(constraints.maxWidth, constraints.maxHeight) { p.place(r.x.roundToInt(), r.y.roundToInt()) }
                }
                .graphicsLayer {
                    val pull = fsPull.value
                    val p = progress.value.coerceIn(0f, 1f)
                    val drag = pipShift() * (1f - p)
                    val corner = lerp(pipCorner, 0f, p) + fullscreenPullCorner(pull, px(20.dp))
                    val d = drop
                    val fs = fsAnim.value
                    if (liquid && (pull != 0f || fs != 0f || fullscreen) && d?.docked != true) {
                        // Into fullscreen and out, the same drop: it stretches along the way with its
                        // speed, its corners round and its sides swell mid-way, it carries past the
                        // screen going in (over-filling it a touch) and squashes onto the page coming
                        // back. Pulled down out of fullscreen, it bulges at the sides as it gives.
                        val fc = fs.coerceIn(0f, 1f)
                        val over = fs - fc
                        val vel = if (fsAnim.isRunning) fsAnim.velocity else if (fsPull.isRunning) fsPull.velocity / H else fsDragVelocity
                        val st = abs((vel * 0.045f).coerceIn(-0.18f, 0.3f)) * 0.6f
                        val land = (-over * 2.2f).coerceIn(0f, 0.35f)
                        val stretchTop = (over * 0.4f).coerceIn(0f, 0.12f)
                        val kx = 1f - st * 0.45f + land * 0.7f - stretchTop * 0.45f
                        val ky = 1f + st - land + stretchTop
                        scaleX = kx
                        scaleY = ky
                        transformOrigin = TransformOrigin(0.5f, if (land > 0.001f) 0f else 0.5f)
                        val swell = midFlight(fc)
                        val pulled = (pull / H).coerceIn(0f, 1f)
                        val r = (corner + swell * px(22.dp)).coerceAtMost(minOf(size.width * kx, size.height * ky) / 2f)
                        val side = swell * (px(8.dp) + (abs(vel) * 2f).coerceIn(0f, 10f) * density.density) + pulled * px(28.dp)
                        shape = DropletShape(r / kx, r / ky, side = side / kx, ends = swell * px(18.dp) / ky)
                    } else if (liquid && d?.docked != true) {
                        // The mock's renderPlayer: a moving drop elongates along its travel (more
                        // near the dock), a landing one squashes on its bottom, and one that flies
                        // past the top stretches up by the overshoot. Mid-flight its corners swell.
                        val v = if (progress.isRunning) progress.velocity else if (sheetDragging) dragVelocity else 0f
                        val st = abs((v * 0.045f).coerceIn(-0.18f, 0.3f)) * (1f - p * 0.75f)
                        val o = sheet.over.value
                        val atTop = progress.targetValue > 0.5f
                        val land = (if (atTop) 0f else (-o * 2.2f).coerceIn(0f, 0.35f)) + sheet.squash.value
                        val stretchTop = if (atTop) (o * 0.8f).coerceIn(0f, 0.25f) else 0f
                        // The window thrown about stretches along its own way, in the same units.
                        val pv = if (pipDrag.isRunning) pipDrag.velocity else if (panning) Offset(panSpeedX.velocity, panSpeedY.velocity) else Offset.Zero
                        val sx = abs((pv.x / travel * 0.045f).coerceIn(-0.18f, 0.3f)) * (1f - p)
                        val sy = abs((pv.y / travel * 0.045f).coerceIn(-0.18f, 0.3f)) * (1f - p)
                        val kx = 1f - st * 0.45f + land * 0.7f + sx - sy * 0.45f
                        val ky = 1f + st - land + stretchTop + sy - sx * 0.45f
                        scaleX = kx
                        scaleY = ky
                        transformOrigin = TransformOrigin(0.5f, if (land > 0.001f) 0.9f else 0.5f)
                        val r = (lerp(pipCorner, 0f, smoothstep(0.55f, 1f, p)) + midFlight(p) * px(22.dp))
                            .coerceAtMost(minOf(size.width * kx, size.height * ky) / 2f)
                        shape = DropletShape(r / kx, r / ky)
                    } else {
                        shape = RoundedCornerShape(corner)
                    }
                    clip = true
                    alpha = if (hidden) progress.value else 1f
                    translationX = drag.x
                    translationY = pull * 0.6f + drag.y
                    val shrink = 1f - (pull / H).coerceIn(0f, 1f) * 0.2f
                    scaleX *= shrink
                    scaleY *= shrink
                    if (d != null) {
                        if (d.docked) {
                            // The window that was playing shrinks into itself and is gone a third of the way up.
                            val gone = if (progress.value >= 0.999f) 0f else if (d.ghost) smoothstep(0f, 0.3f, p) else 1f
                            alpha *= 1f - gone
                            scaleX *= 1f - 0.35f * gone
                            scaleY *= 1f - 0.35f * gone
                        } else {
                            // Gives way under the drop as it arrives, and is whole again by the time it lands.
                            val give = midFlight(d.flight.value)
                            alpha *= 1f - 0.45f * give
                            scaleX *= 1f - 0.05f * give
                            scaleY *= 1f - 0.05f * give
                        }
                    }
                    pressToEdge(pipZone.value * (1f - p), pipZoneEdge, pipCorner.takeIf { liquid }, Offset(pipRest.x, pipRest.y) + drag, Size(W, H - px(barsBottom)))
                }
                .then(dragging(pictureScreen))
                // Pinch to fill or fit. Only two fingers count: one finger is the swipe out of
                // fullscreen, which a full transform detector would swallow as a pan.
                .then(
                    if (fullscreen) Modifier.pointerInput(Unit) {
                        detectPinch { zoom -> (if (zoom > 1.08f) true else if (zoom < 0.93f) false else zoomed).let { if (it != zoomed) { zoomed = it; haptics.play(Haptic.Select) } } }
                    } else Modifier,
                ),
        ) {
            // Fill is the fitted picture scaled until it covers the screen, sprung there and back,
            // rather than a jump between two layouts.
            val screenAspect = W / H
            val fillScale = if (aspect > 0f) maxOf(aspect / screenAspect, screenAspect / aspect) else 1f
            val zoom by androidx.compose.animation.core.animateFloatAsState(
                if (fullscreen && zoomed) fillScale else 1f,
                motion(androidx.compose.animation.core.spring(dampingRatio = 0.86f, stiffness = 380f)),
                label = "fillZoom",
            )
            val controlsShown by remember { derivedStateOf { progress.value > 0.98f || sheet.fullscreen } }
            val badgeShown by remember { derivedStateOf { progress.value >= 0.5f } }
            // Read through derived state: reading the progress here would rebuild the picture every frame of a flight.
            val atDock by remember { derivedStateOf { progress.value < 0.02f } }
            VideoSurface(connection, video, Modifier.scaledPicture(fullW, fullH, aspect) { zoom }, contentScale = ContentScale.Fit, audioOnly = audioOnly, awake = !(inBar && atDock))
            if (audioOnly && badgeShown && !controlsShown) AudioOnlyBadge(Modifier.align(Alignment.Center))
            if (controlsShown) {
                VideoControls(
                    app,
                    mode = if (fullscreen) ControlsMode.Fullscreen else ControlsMode.Expanded,
                    onCollapse = { sheet.collapse() },
                    onFullscreen = { sheet.fullscreen = !sheet.fullscreen },
                    onSettings = { settingsOpen = true },
                    onChapters = { chaptersOpen = true },
                    sheetOpen = chaptersOpen || settingsOpen,
                )
            } else if (atDock && !hidden) {
                if (inBar) Box(Modifier.fillMaxSize().clearAndSetSemantics {}.clickable(remember { MutableInteractionSource() }, indication = null) { haptics.play(Haptic.Expand); sheet.expand() })
                else PipControls(app, onExpand = { haptics.play(Haptic.Expand); sheet.expand() })
            }
        }

        if (fullscreen && sheet.shelf.shown) FullscreenNext(app, sheet.shelf, dragging(shelfScreen))

        // ---- the drop: the tapped thumbnail on its way into the picture -----------------------
        drop?.let { d ->
            HandoffDrop(
                d,
                target = { if (d.docked) fullVideo else pictureAt() },
                targetCorner = { lerp(pipCorner, 0f, progress.value) },
                t = { if (d.docked) progress.value else d.flight.value },
                // In the sheet's units, whichever is moving it: the sheet's own travel or the flight's.
                speed = {
                    if (d.docked) abs(if (progress.isRunning) progress.velocity else dragVelocity)
                    else {
                        val to = pictureAt()
                        val from = d.from ?: to
                        abs(d.flight.velocity) * kotlin.math.hypot(to.x - from.x, to.y - from.y) / travel
                    }
                },
                land = { sheet.squash.value + if (d.docked && progress.targetValue < 0.5f) (-sheet.over.value * 2.2f).coerceIn(0f, 0.35f) else 0f },
                overTop = { if (d.docked) (sheet.over.value * 0.8f).coerceIn(0f, 0.25f) else 0f },
                alpha = { d.shown.value },
                fallback = fullVideo,
            )
        }
    }

    // The pages' backdrop hasn't the player in it to be glass over.
    CompositionLocalProvider(LocalAppBackdrop provides null) {
        if (chaptersOpen) ChaptersSheet(app, onDismiss = { chaptersOpen = false })
        if (settingsOpen) PlayerSettingsSheet(app, { settingsOpen = false }, onPip = { settingsOpen = false; enterPip(app.activity, connection.videoSize.value) })
    }
}

/** How much of a wide screen the video takes on the split watch page; the rest is what to watch next. */
private const val SPLIT_VIDEO_FRACTION = 0.64f
