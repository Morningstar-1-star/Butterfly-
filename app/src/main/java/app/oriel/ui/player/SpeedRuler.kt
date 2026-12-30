package app.oriel.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.Haptics
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.accentOnMedia
import app.oriel.ui.theme.accent
import app.oriel.ui.theme.project
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** From one named speed to the next on the ruler. */
internal val SPEED_STEP = 58.dp

/** The font scale the ruler's labels stop growing at. */
private const val LARGEST_LABELS = 1.6f

/** The player takes a new speed this often while the ruler turns: each one restarts its resampler. */
private const val APPLY_EVERY_MS = 80L

/** How long a thrown ruler runs on: shorter than a list, as it has only a few places to go. */
private const val GLIDE = 0.996f

/**
 * The ruler's place under its needle, and the speed that is. It leads the player while a finger or
 * a settle [turning]s it, and follows it the rest of the time.
 */
@Stable
internal class RulerState(start: Float, private val scope: CoroutineScope, private val haptics: Haptics, private val apply: (Float) -> Unit) {
    val place = Animatable(placeOf(start))
    var speed by mutableFloatStateOf(start)
        private set
    var turning by mutableStateOf(false)
        private set
    var reduceMotion = false
    /** Called with the speed it comes to rest at. */
    var onRest: (Float) -> Unit = {}
    private val pending = Channel<Float>(Channel.CONFLATED)

    suspend fun applyPending() {
        for (s in pending) { apply(s); delay(APPLY_EVERY_MS) }
    }

    fun grab() {
        turning = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) { place.stop() }
    }

    fun turnBy(stops: Float) {
        turning = true
        val to = (place.value + stops).coerceIn(0f, LAST_STOP)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { place.snapTo(to) }
        passed()
    }

    /** Lets go at [velocity] stops a second: it runs on to the speed that would take it to. */
    fun settle(velocity: Float = 0f) = goTo(speedAt(place.value + project(velocity, GLIDE)), velocity)

    fun goTo(to: Float, velocity: Float = 0f) {
        turning = true
        scope.launch {
            if (reduceMotion) place.snapTo(placeOf(to)) else place.animateTo(placeOf(to), Sp.Snappy.unit, velocity) { passed() }
            passed()
            turning = false
            pending.tryReceive()
            onRest(speed)
        }
    }

    /** Stops, and leaves the player's speed to whoever took it over. */
    fun drop() {
        turning = false
        pending.tryReceive()
        scope.launch(start = CoroutineStart.UNDISPATCHED) { place.stop() }
    }

    suspend fun follow(to: Float) {
        if (turning || to == speed) return
        speed = to
        if (reduceMotion) place.snapTo(placeOf(to)) else place.animateTo(placeOf(to), Sp.Snappy.unit)
    }

    suspend fun jumpTo(to: Float) {
        speed = to
        place.snapTo(placeOf(to))
    }

    private fun passed() {
        val now = speedAt(place.value)
        if (now == speed) return
        speed = now
        haptics.play(if (now in SPEED_STOPS) Haptic.Tap else Haptic.Tick)
        pending.trySend(now)
    }
}

/** A ruler for the player's speed: [apply] takes each speed as it turns, [onRest] the one it's left at. */
@Composable
internal fun rememberRulerState(speed: Float, apply: (Float) -> Unit, onRest: (Float) -> Unit = {}): RulerState {
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val set by rememberUpdatedState(apply)
    val rest by rememberUpdatedState(onRest)
    val state = remember { RulerState(speed, scope, haptics) { set(it) }.also { it.onRest = { s -> rest(s) } } }
    state.reduceMotion = LocalReduceAnimation.current
    LaunchedEffect(state) { state.applyPending() }
    LaunchedEffect(state, speed) { state.follow(speed) }
    DisposableEffect(state) { onDispose { if (state.turning) rest(state.speed) } }
    return state
}

/** The speeds on a ruler that turns under a fixed needle. */
@Composable
internal fun SpeedRuler(state: RulerState, modifier: Modifier = Modifier, touch: Boolean = true, onMedia: Boolean = true) {
    val measurer = rememberTextMeasurer(SPEED_STOPS.size)
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val density = LocalDensity.current
    // No larger than fits between two stops; the speed itself is written above at any size.
    val fitting = Density(density.density, density.fontScale.coerceAtMost(LARGEST_LABELS))
    val labels = remember(measurer, style, fitting) { SPEED_STOPS.map { measurer.measure(speedLabel(it), style, density = fitting) } }
    val ink = MaterialTheme.colorScheme.onSurface.takeUnless { onMedia } ?: Color.White
    val needle = if (onMedia) accentOnMedia() else accent()
    val step = with(density) { SPEED_STEP.toPx() }
    val height = with(density) { labels.maxOf { it.size.height }.toDp() } + 19.dp
    Canvas(
        modifier.fillMaxWidth()
            .then(if (touch) Modifier.rulerTouch(state, step) else Modifier)
            .height(height),
    ) { drawRuler(state.place.value, labels, step, ink, needle) }
}

@Composable
private fun Modifier.rulerTouch(state: RulerState, step: Float): Modifier = this
    .semantics {
        contentDescription = "Speed"
        stateDescription = speedLabel(state.speed)
        progressBarRangeInfo = ProgressBarRangeInfo(placeOf(state.speed), 0f..LAST_STOP, SPEED_STOPS.size - 2)
        setProgress { to -> state.goTo(SPEED_STOPS[to.roundToInt().coerceIn(SPEED_STOPS.indices)]); true }
    }
    .pointerInput(state, step) {
        // A tap on a speed turns to it.
        detectTapGestures { at ->
            val stop = (state.place.value + (at.x - size.width / 2f) / step).roundToInt()
            state.goTo(SPEED_STOPS[stop.coerceIn(SPEED_STOPS.indices)])
        }
    }
    .draggable(
        rememberDraggableState { state.turnBy(-it / step) }, Orientation.Horizontal,
        onDragStarted = { state.grab() }, onDragStopped = { state.settle(-it / step) },
    )
    .heightIn(min = 44.dp)

private fun DrawScope.drawRuler(place: Float, labels: List<TextLayoutResult>, step: Float, ink: Color, needle: Color) {
    val middle = size.width / 2
    val line = 1.5.dp.toPx()
    for (mark in 0..(labels.size - 1) * MARKS_PER_STOP) {
        val x = middle + (mark / MARKS_PER_STOP.toFloat() - place) * step
        if (x < 0f || x > size.width) continue
        // Gone by the ends, so nothing is cut off there.
        val seen = ((1f - abs(x - middle) / middle) * 1.9f).coerceIn(0f, 1f)
        val named = mark % MARKS_PER_STOP == 0
        val tall = (if (named) 11.dp else 6.dp).toPx()
        drawRoundRect(ink, Offset(x - line / 2, 9.dp.toPx() - tall / 2), Size(line, tall), CornerRadius(line / 2), alpha = seen * if (named) 0.8f else 0.34f)
        if (named) {
            val label = labels[mark / MARKS_PER_STOP]
            val near = (1f - abs(mark / MARKS_PER_STOP - place)).coerceIn(0f, 1f)
            drawText(label, ink, Offset(x - label.size.width / 2f, 19.dp.toPx()), alpha = seen * seen * (0.6f + 0.4f * near))
        }
    }
    val wide = 2.5.dp.toPx()
    drawRoundRect(needle, Offset(middle - wide / 2, 0f), Size(wide, 18.dp.toPx()), CornerRadius(wide / 2))
}

/** The ruler over the video with its speed above it. */
@Composable
internal fun SpeedCapsule(state: RulerState, modifier: Modifier = Modifier, touch: Boolean = true, onNormal: (() -> Unit)? = null) {
    // The capsule itself takes the taps that miss the ruler, which would hide the controls.
    Box(modifier.playerGlass(RoundedCornerShape(26.dp)).then(if (touch) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            SpeedValue(state)
            SpeedRuler(state, Modifier.padding(top = 4.dp), touch)
        }
        if (onNormal != null && state.speed != 1f) Box(
            Modifier.align(Alignment.TopEnd).heightIn(min = 44.dp).pressClickable(haptic = null, onClick = onNormal).padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) { Text("Normal", style = MaterialTheme.typography.labelLarge, color = Color.White) }
    }
}

@Composable
private fun SpeedValue(state: RulerState) =
    Text(speedLabel(state.speed), style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"), color = Color.White, maxLines = 1)
