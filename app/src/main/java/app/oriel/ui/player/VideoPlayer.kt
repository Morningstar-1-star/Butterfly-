package app.oriel.ui.player

import android.app.Activity
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.oriel.playback.PlayerConnection
import app.oriel.sources.HomeSourceMixer
import app.oriel.ui.AppState
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.popIn
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.EaseOutCubic
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.util.ReportKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The playing position, refreshed every [intervalMs] while composed. Read it in draw/layout lambdas where possible. */
@Composable
fun rememberPosition(connection: PlayerConnection, intervalMs: Long = 200): MutableLongState {
    val state = remember { mutableLongStateOf(connection.position()) }
    LaunchedEffect(connection, intervalMs) {
        while (isActive) {
            state.longValue = connection.position()
            delay(intervalMs)
        }
    }
    return state
}

/** Behind the controls: darkest where the glyphs are, the picture clearest between them. */
private val CONTROLS_SHADE = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.42f), 0.3f to Color.Black.copy(alpha = 0.06f),
    0.52f to Color.Black.copy(alpha = 0.08f), 1f to Color.Black.copy(alpha = 0.66f),
)

/** How long the way back from a kept speed is offered. */
private const val KEPT_MS = 6_000L

/** A stall this short is over before a spinner would be read. */
private const val STALL_MS = 500L

enum class ControlsMode { Expanded, Fullscreen }

/**
 * The controls over the video. A tap shows or hides them, a double tap at a side seeks, a hold
 * plays faster ([SpeedHold]), and in fullscreen a sideways drag seeks. Laid out left to right in
 * any language, as time runs; only the top bar and what's written turn with the page.
 */
@Composable
fun VideoControls(
    app: AppState,
    mode: ControlsMode,
    onCollapse: () -> Unit,
    onFullscreen: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onChapters: () -> Unit = {},
    /** A sheet the controls opened (chapters, settings) is up: they stay while it is, and hide again after. */
    sheetOpen: Boolean = false,
) {
    val connection = app.connection
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val playing by connection.playWhenReady.collectAsState()
    val buffering by connection.buffering.collectAsState()
    val ended by connection.ended.collectAsState()
    val duration by connection.duration.collectAsState()
    val isLive by connection.isLive.collectAsState()
    val error by connection.error.collectAsState()
    val mixResolving by app.sourcesResolving()
    val mixErrors by app.sourcesErrors()
    val currentVid = app.watch.state.collectAsState().value.video
    val activeMixResolving = currentVid?.id?.let { it in mixResolving } == true
    val activeMixError = currentVid?.id?.let { mixErrors[it] }
    val effectiveError = error ?: activeMixError
    val audioOnly by connection.audioOnly.collectAsState()
    val speed by connection.speed.collectAsState()
    val captions by app.watch.captions.collectAsState()
    val watch by app.watch.state.collectAsState()
    val talk by app.watch.talk.state.collectAsState()
    val danmakuOn by app.graph.settings.state.collectSlice { it.danmakuEnabled }
    val danmakuOpacity by app.graph.settings.state.collectSlice { it.danmakuOpacity }
    LaunchedEffect(danmakuOn, watch.page?.commentsToken) {
        if (danmakuOn && watch.page?.commentsToken != null) app.watch.openComments()
    }
    val chapters = watch.page?.chapters.orEmpty()
    val exploring by rememberTouchExploration(app.activity)
    // Pre-warm the persistent scrub-preview engine as soon as an external video opens (v0.0.6 parity).
    LaunchedEffect(watch.video?.id) {
        ExternalScrubEngine.prewarm(app.graph.context, watch.video?.id)
    }

    var visible by remember { mutableStateOf(true) }
    // Built the frame after the page lands, not in it, and faded in.
    var landed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { landed = true }
    val scrub = remember { Scrub() }
    // Fullscreen only; leaving it any other way (a rotation) unlocks.
    var locked by remember(mode) { mutableStateOf(false) }
    LaunchedEffect(scrub.on) { if (scrub.on) app.watch.wantExtras() }
    var hideJob by remember { mutableStateOf<Job?>(null) }
    // Hidden, only captions need the position, and with none showing nothing does: polled at a walk.
    val position = rememberPosition(connection, if (visible) 200 else if (captions.selected != null) 250 else 1_000)

    // The speed's ruler, over the bottom row or turned by a hold.
    var rail by remember { mutableStateOf(false) }
    val ruler = rememberRulerState(speed, apply = { connection.setSpeed(it, remember = false) }, onRest = { connection.setSpeed(it) })
    val hold = remember { SpeedHold() }
    val held = rememberRulerState(speed, apply = { if (hold.on) connection.setSpeed(it, remember = false) })
    var kept by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(kept) { if (kept != null) { delay(KEPT_MS); kept = null } }

    fun scheduleHide() {
        hideJob?.cancel()
        // TalkBack users find the controls by touch; ones that vanish under the finger can't be found.
        if (exploring) return
        hideJob = scope.launch {
            delay(3_200)
            if (playing && !scrub.on && !rail) visible = false
        }
    }
    LaunchedEffect(playing) { if (playing) scheduleHide() else visible = true }
    // Opening the chapters cancels the hide; closing them starts it again.
    LaunchedEffect(sheetOpen) { if (sheetOpen) hideJob?.cancel() else if (playing && visible) scheduleHide() }
    LaunchedEffect(rail, ruler.turning) {
        if (!rail || ruler.turning || exploring) return@LaunchedEffect
        delay(2_600)
        rail = false
        scheduleHide()
    }
    BackHandler(rail) { rail = false; scheduleHide() }

    // Double-tap seeking: each tap on a side adds the step and restarts the label.
    val step = app.graph.settings.current.doubleTapSeekSec
    var seekSide by remember { mutableIntStateOf(0) }
    var seekAmount by remember { mutableIntStateOf(0) }
    var seekJob by remember { mutableStateOf<Job?>(null) }
    val seekPulse = remember { Animatable(0f) }
    // Read when a gesture runs, which outlives the composition that set it up.
    val reduceMotion by rememberUpdatedState(LocalReduceAnimation.current)
    var seekAt by remember { mutableStateOf(Offset.Zero) }

    // Fullscreen: sideways seeks, with the scrubber's own preview; the sides can set brightness and volume.
    val shelf = app.sheet.shelf
    val fullscreen = mode == ControlsMode.Fullscreen
    val inFullscreen by rememberUpdatedState(fullscreen)
    val levels = remember { ScreenLevels(app.activity) }
    val sideSwipes by app.graph.settings.state.collectSlice { it.sideSwipes }
    var speedDragStart by remember { mutableStateOf<Float?>(null) }
    var speedDragNow by remember { mutableStateOf<Float?>(null) }
    if (fullscreen) DisposableEffect(Unit) { onDispose { levels.letGo() } }
    val density = LocalDensity.current
    val onScreenDrag by rememberUpdatedState { drag: ScreenDrag, moved: Offset, size: IntSize ->
        when (drag) {
            ScreenDrag.Seek -> {
                if (!scrub.on) { scrub.begin(connection.position(), duration, chapters); rail = false; visible = true; hideJob?.cancel(); haptics.play(Haptic.Tick) }
                // The magnet's reach is the finger's way, which goes less far here than on the bar.
                val reach = density.magnetReach(size.width.toFloat()) * seekSpan(scrub.of) / scrub.of.coerceAtLeast(1)
                if (scrub.move(magnet(dragSeek(scrub.fromMs, moved.x / size.width, scrub.of), scrub.points, reach))) haptics.play(Haptic.Tick)
            }
            ScreenDrag.Speed -> {
                val base = speedDragStart ?: connection.speed.value.also { speedDragStart = it; haptics.play(Haptic.Tick) }
                val raw = (base + (moved.x / size.width.coerceAtLeast(1)) * 2.5f).coerceIn(0.25f, 3.0f)
                val snapped = (kotlin.math.round(raw * 20f) / 20f)
                speedDragNow = snapped
                connection.setSpeed(snapped, remember = false)
            }
            ScreenDrag.Brightness, ScreenDrag.Volume -> {
                if (levels.showing == null) { levels.begin(drag); haptics.play(Haptic.Tick) }
                levels.move(-moved.y / size.height)
            }
        }
    }
    val onScreenDragEnd by rememberUpdatedState { drag: ScreenDrag, cancelled: Boolean ->
        when (drag) {
            ScreenDrag.Seek -> {
                val to = scrub.end(duration)
                if (!cancelled && to != null) { position.longValue = to; connection.seekTo(to); haptics.play(Haptic.Select) }
                scheduleHide()
            }
            ScreenDrag.Speed -> {
                speedDragNow?.let { if (!cancelled) connection.setSpeed(it) }
                speedDragStart = null
                speedDragNow = null
            }
            ScreenDrag.Brightness, ScreenDrag.Volume -> levels.end()
        }
    }
    val seekable by rememberUpdatedState(!isLive && duration > 0 && error == null)

    val holdable by rememberUpdatedState(playing && !isLive && !ended)
    fun beginHold() {
        rail = false
        // From a ruler still turning it goes back to the speed last chosen, not one it was passing.
        val from = if (ruler.turning) app.graph.settings.current.defaultSpeed else connection.speed.value
        ruler.drop()
        visible = false
        hideJob?.cancel()
        haptics.play(Haptic.Tick)
        val to = hold.begin(from, app.graph.settings.current.holdSpeed)
        connection.setSpeed(to, remember = false)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { held.jumpTo(to) }
    }
    fun moveHold(by: Float, up: Float, reach: Float) {
        if (!hold.on) return
        val kept = hold.keeps
        val stops = with(density) { hold.move(by.toDp().value, up.toDp().value, reach) }
        if (stops != 0f) held.turnBy(stops)
        if (hold.keeps != kept) haptics.play(if (kept) Haptic.ToggleOff else Haptic.ToggleOn)
    }
    fun endHold(lifted: Boolean) {
        if (!hold.on) return
        val keep = lifted && hold.keeps && !connection.isLive.value
        val at = held.speed
        held.drop()
        hold.end(at)?.let { s -> app.graph.settings.update { it.copy(holdSpeed = s) } }
        if (keep) {
            connection.setSpeed(at)
            if (at != hold.before) kept = hold.before
            visible = true
            scheduleHide()
        } else {
            // A live stream that came on under the hold plays at its own speed.
            connection.setSpeed(if (connection.isLive.value) 1f else hold.before, remember = false)
            haptics.play(Haptic.Tap)
        }
    }
    DisposableEffect(Unit) { onDispose { endHold(lifted = false) } }
    // A live stream has only its own speed: whatever was setting another is over.
    LaunchedEffect(isLive) { if (isLive) { endHold(lifted = false); ruler.drop(); ruler.jumpTo(connection.speed.value); rail = false; kept = null } }

    var stalled by remember { mutableStateOf(false) }
    val waiting = buffering && playing && !ended && error == null
    LaunchedEffect(waiting) { if (waiting) delay(STALL_MS); stalled = waiting }

    val direction = LocalLayoutDirection.current
    CompositionLocalProvider(LocalPlayerTint provides rememberPlayerTint(watch.video?.id), LocalLayoutDirection provides LayoutDirection.Ltr) { Box(
        modifier
            .fillMaxSize()
            .semantics {
                onClick(label = "Show controls") { visible = true; scheduleHide(); true }
                // The double-tap seeks, for TalkBack, where a double tap is the activation.
                if (!isLive) customActions = listOf(
                    CustomAccessibilityAction("Back $step seconds") { connection.seekBy(-step * 1000L); true },
                    CustomAccessibilityAction("Forward $step seconds") { connection.seekBy(step * 1000L); true },
                )
            }
            // Always there, and only picking a drag in fullscreen: added or removed, it would restart the handler below it.
            .pointerInput(Unit) {
                detectScreenDrag(
                    pick = { moved, from -> if (!inFullscreen || scrub.on) null else screenDrag(moved, from.x, from.y, size.width.toFloat(), size.height.toFloat(), seekable, sideSwipes) },
                    onDrag = { drag, moved -> onScreenDrag(drag, moved, size) },
                    onEnd = { drag, cancelled -> onScreenDragEnd(drag, cancelled) },
                )
            }
            // Not keyed on anything that changes mid-video: a restart would cancel a hold.
            .pointerInput(step) {
                fun seek(side: Int, at: Offset) {
                    haptics.play(Haptic.Tick)
                    if (seekSide != side) seekAmount = 0
                    seekSide = side
                    seekAt = at
                    seekAmount += step
                    connection.seekBy(side * step * 1000L)
                    seekJob?.cancel()
                    seekJob = scope.launch {
                        seekPulse.snapTo(0f)
                        if (reduceMotion) { delay(650); seekPulse.snapTo(1f) }
                        else seekPulse.animateTo(1f, tween(650, easing = EaseOutCubic))
                        delay(250)
                        seekSide = 0
                        seekAmount = 0
                    }
                }
                fun sideOf(x: Float) = when {
                    x < size.width * 0.38f -> -1
                    x > size.width * 0.62f -> 1
                    else -> 0
                }
                fun toggleControls() {
                    if (rail) { rail = false; scheduleHide(); return }
                    visible = !visible
                    if (visible) scheduleHide()
                }
                // Hand-rolled rather than detectTapGestures, which holds every single tap back by
                // the double-tap timeout: here a tap in the middle toggles the controls at once,
                // and while a seek streak is running each further tap on a side seeks again at once,
                // as YouTube's player does. Only a first tap on a side waits to see if a second follows.
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var cancelled = false
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        awaitTapUp(down).also { if (it == null) cancelled = true }
                    }
                    if (cancelled) return@awaitEachGesture
                    if (up == null) {
                        // The speed goes back however the hold ends, even if the gesture itself is cancelled.
                        var lifted = false
                        try {
                            if (holdable) beginHold()
                            val reach = lockReach(down.position.y.toDp().value)
                            lifted = trackHold(down) { by, up -> moveHold(by, up, reach) }
                        } finally {
                            endHold(lifted)
                        }
                        return@awaitEachGesture
                    }
                    up.consume()
                    val side = sideOf(down.position.x)
                    when {
                        side != 0 && seekSide != 0 -> seek(side, down.position)
                        side == 0 -> toggleControls()
                        else -> {
                            val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
                            if (second == null) toggleControls()
                            else {
                                // A second touch that turns into a drag (down to the window, out
                                // of fullscreen) is that drag's, not a seek.
                                val secondUp = awaitTapUp(second)
                                if (secondUp != null) {
                                    secondUp.consume()
                                    seek(sideOf(second.position.x).takeIf { it != 0 } ?: side, second.position)
                                }
                            }
                        }
                    }
                }
            },
    ) {
        val space = remember(fullscreen) { ControlSpace(fullscreen) }
        // A panel beside the picture has the controls' place; one below it leaves them theirs.
        val shown = landed && !(fullscreen && (shelf.shown || sheetOpen)) && (visible || effectiveError != null || ended)
        // Never beside a cut-out's inset as well as the margin: whichever is wider.
        val insets = if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets(left = space.gutter, right = space.gutter))) else Modifier
        // Captions sit above the bottom row when the controls show, near the bottom when they don't.
        val cueBottom = if (shown) space.overBars + 2.dp else 14.dp
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            DanmakuOverlay(
                comments = talk.comments,
                enabled = danmakuOn && !isLive,
                opacity = danmakuOpacity,
                playing = playing && !buffering,
            )
            CaptionsOverlay(captions, position, Modifier.align(Alignment.BottomCenter).padding(bottom = cueBottom, start = 24.dp, end = 24.dp), large = fullscreen)
        }

        var lastSide by remember { mutableIntStateOf(1) }
        if (seekSide != 0) lastSide = seekSide
        AnimatedVisibility(
            seekSide != 0,
            enter = enterMotion(fadeIn(tween(120))),
            exit = exitMotion(fadeOut(tween(220))),
            modifier = Modifier.align(if (lastSide < 0) Alignment.CenterStart else Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.38f),
        ) {
            SeekIndicator(lastSide, seekAmount, { seekPulse.value }, { seekAt }, Modifier.fillMaxSize())
        }

        AnimatedVisibility(shown, enter = enterMotion(fadeIn(spring(stiffness = 700f))), exit = exitMotion(fadeOut(spring(stiffness = 500f))), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(CONTROLS_SHADE)) {
                Box(Modifier.fillMaxSize().then(insets)) {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        TopBar(app, space, onCollapse, onLock = { haptics.play(Haptic.Select); locked = true; visible = false }, onSettings = onSettings, stay = ::scheduleHide)
                    }
                    if (effectiveError == null && !activeMixResolving) Transport(
                        app, position, space, shown = !scrub.on && !rail, steps = step.takeIf { exploring && !isLive },
                        stay = ::scheduleHide, modifier = Modifier.align(Alignment.Center),
                    )
                    if (activeMixResolving && effectiveError == null) {
                        ActivityIndicator(Modifier.align(Alignment.Center), size = 38.dp, color = Color.White)
                    }
                    BottomBar(
                        app, position, scrub, ruler, rail, { rail = it }, space,
                        BottomActions(onChapters, { haptics.play(Haptic.Expand); shelf.move(true, reduceMotion) }, onFullscreen, stay = ::scheduleHide, keep = { hideJob?.cancel() }),
                        Modifier.align(Alignment.BottomCenter),
                    )
                    effectiveError?.let { message ->
                        CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            ErrorOverlay(
                                message, Modifier.align(Alignment.Center),
                                onRetry = {
                                    haptics.play(Haptic.Tap)
                                    if (activeMixError != null && currentVid != null) {
                                        HomeSourceMixer.retryMixedVideo(app, currentVid)
                                    } else {
                                        connection.retry()
                                    }
                                },
                                onReport = { haptics.play(Haptic.Tap); app.reportProblem(ReportKind.PLAYBACK, watch.video?.id ?: connection.current.value?.id) },
                            )
                        }
                    }
                }
            }
        }

        // With the controls away, what they'd have said about the picture is said on its own.
        if (!shown && !hold.on) {
            if (stalled) ActivityIndicator(Modifier.align(Alignment.Center).popIn(), size = 34.dp, color = Color.White)
            else if (audioOnly) AudioOnlyBadge(Modifier.align(Alignment.Center))
        }
        HoldCapsule(hold, held, if (fullscreen) 300.dp else 268.dp, Modifier.align(Alignment.TopCenter).then(insets).padding(top = if (fullscreen) 20.dp else 12.dp))
        ControlNotice(
            connection, kept, undoKept = { kept?.let(connection::setSpeed); kept = null }, tight = !fullscreen && shown,
            shown = !scrub.on && !rail && !hold.on && !(fullscreen && shelf.shown),
            modifier = Modifier.align(Alignment.BottomStart).then(insets).padding(start = space.gutter, bottom = if (shown) space.overBars - 10.dp else 12.dp),
        )
        levels.showing?.let { kind ->
            // Across from the hand, which would cover it.
            LevelGauge(kind, { levels.level }, Modifier.align(if (kind == ScreenDrag.Volume) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 56.dp).popIn())
        }
        speedDragNow?.let { s ->
            Box(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = if (fullscreen) 26.dp else 14.dp)
                    .clip(CircleShape)
                    .playerGlass(CircleShape, 0.55f)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            ) {
                Text("${"%.2f".format(s)}×", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = Color.White)
            }
        }

        if (locked) LockLayer { locked = false; visible = true; scheduleHide() }
    } }
}

/** Whether TalkBack, or anything else that explores by touch, is on, as it's switched. */
@Composable
private fun rememberTouchExploration(activity: Activity): State<Boolean> {
    val manager = remember { activity.getSystemService(AccessibilityManager::class.java) }
    val on = remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on.value = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

@Composable
private fun AppState.sourcesResolving() = HomeSourceMixer.resolving.collectAsState()

@Composable
private fun AppState.sourcesErrors() = HomeSourceMixer.errors.collectAsState()
