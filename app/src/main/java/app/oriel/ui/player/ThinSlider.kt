/*
 * The iOS capsule scrubber with no thumb, adapted from BitChord's
 * ThinSlider.kt (GPL-3.0), without its DJ-crossfade pulse. Added: a buffered
 * track, chapter gaps, and SponsorBlock segments drawn in place.
 */
package app.oriel.ui.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import coil3.compose.AsyncImage
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.oriel.core.extras.Segment
import app.oriel.ui.theme.motion

/** SponsorBlock's own category colours, so a sponsor reads as one wherever it's seen. */
fun segmentColor(category: String): Color = when (category) {
    "sponsor" -> Color(0xFF00D400)
    "selfpromo" -> Color(0xFFFFFF00)
    "interaction" -> Color(0xFFCC00FF)
    "intro" -> Color(0xFF00FFFF)
    "outro" -> Color(0xFF0202ED)
    "music_offtopic" -> Color(0xFFFF9900)
    "preview" -> Color(0xFF008FD6)
    "filler" -> Color(0xFF7300FF)
    else -> Color.White
}

/**
 * [value], [buffered] and [origin] are read while drawing, so the playing position moves the fill
 * without recomposing anything.
 */
@Composable
fun ThinSlider(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    /** Off, it lets touches through to what's under it. */
    enabled: Boolean = true,
    onDragStateChange: (Boolean) -> Unit = {},
    onValueChangeFinished: (() -> Unit)? = null,
    onFine: (Boolean) -> Unit = {},
    buffered: () -> Float = { 0f },
    loading: Boolean = false,
    durationMs: Long = 0,
    chapterStartsMs: List<Long> = emptyList(),
    segments: List<Segment> = emptyList(),
    /** What the scrubber catches on as it's dragged past. */
    points: () -> List<Float> = { emptyList() },
    /** Where a drag began, marked on the bar while it lasts. */
    origin: () -> Float? = { null },
    idleHeight: Dp = 5.dp,
    activeHeight: Dp = 11.dp,
    touchHeight: Dp = 44.dp,
    /** From the foot of the touch area up to the bar's middle. */
    middle: Dp = touchHeight / 2,
    /** Optional custom seekbar fill colour (0 = default crisp white). */
    fillColorArgb: Long = 0L,
    /** Optional custom local image URI rendered as the seekbar thumb. */
    thumbImageUri: String? = null,
    /** Normalized 0..1 "most replayed" heatmap curve rendered smoothly above the seekbar track. */
    heatmap: List<Float> = emptyList(),
) {
    var dragging by remember { mutableStateOf(false) }
    val onChange by rememberUpdatedState(onValueChange)
    val onFinished by rememberUpdatedState(onValueChangeFinished)
    val onDrag by rememberUpdatedState(onDragStateChange)
    val onFineChange by rememberUpdatedState(onFine)
    val catches by rememberUpdatedState(points)
    val currentValue by rememberUpdatedState(value)
    // Read in draw only: the capsule swells under the finger without re-measuring anything.
    val grow = animateFloatAsState(if (dragging) 1f else 0f, motion(spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium)), label = "sliderHeight")
    val atStart by remember { derivedStateOf { currentValue() <= 0f } }
    val fillFactor = animateFloatAsState(if (loading && atStart) 0f else 1f, motion(tween(450, easing = FastOutSlowInEasing)), label = "fill")
    // One path, refilled each frame, rather than a new one per frame of a drag.
    val capsule = remember { Path() }
    val heatPath = remember { Path() }
    val heatStroke = remember { Path() }
    val sheen = rememberSheen(loading)

    val fillColor = if (fillColorArgb != 0L) Color(fillColorArgb).copy(alpha = 0.95f) else FILL
    val hasHeatmap = heatmap.size >= 4
    val heatHeight = if (hasHeatmap) (if (activeHeight > 12.dp) 26.dp else 20.dp) else 0.dp
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(touchHeight + heatHeight)
            // TalkBack: announced as a position, and swiping up or down (or "set progress") seeks.
            .semantics {
                contentDescription = "Seek"
                progressBarRangeInfo = ProgressBarRangeInfo(currentValue().coerceIn(0f, 1f), 0f..1f)
                if (enabled) setProgress { target ->
                    onChange(target.coerceIn(0f, 1f))
                    onFinished?.invoke()
                    true
                }
            }
            .pointerInput(middle, enabled) {
                if (enabled) detectScrub(
                    middle = { size.height - middle.toPx() }, points = { catches() },
                    on = ScrubTouches(drag = { dragging = it; onDrag(it) }, fine = { onFineChange(it) }, move = { onChange(it) }, finished = { onFinished?.invoke() }),
                )
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        val barWidthPx = constraints.maxWidth.toFloat()
        Canvas(Modifier.fillMaxWidth().padding(bottom = middle - activeHeight / 2).height(activeHeight + heatHeight)) {
            val h = idleHeight.toPx() + (activeHeight.toPx() - idleHeight.toPx()) * grow.value
            val trackTop = size.height - activeHeight.toPx()
            val heatMaxPx = heatHeight.toPx()
            if (hasHeatmap && heatMaxPx > 2f) {
                drawHeatmap(
                    points = heatmap,
                    fillPath = heatPath,
                    strokePath = heatStroke,
                    baseY = trackTop + (activeHeight.toPx() - h) / 2f - 1.5.dp.toPx(),
                    maxHeight = heatMaxPx - 2.dp.toPx(),
                    progress = value().coerceIn(0f, 1f),
                    activeColor = fillColor,
                    boost = dragging,
                )
            }
            capsule.reset()
            capsule.addRoundRect(RoundRect(0f, 0f, size.width, h, CornerRadius(h / 2f)))
            translate(top = trackTop + (activeHeight.toPx() - h) / 2f) {
                clipPath(capsule) {
                    val bar = Size(size.width, h)
                    drawRect(REST, size = bar)
                    drawRect(BUFFERED, size = Size(bar.width * buffered().coerceIn(0f, 1f), h))
                    if (durationMs > 0) segments.forEach { drawSegment(it, durationMs, bar) }
                    val filled = bar.width * value().coerceIn(0f, 1f) * fillFactor.value
                    if (filled > 0f) {
                        val fillW = filled.coerceAtLeast(h).coerceAtMost(bar.width)
                        drawRoundRect(fillColor, size = Size(fillW, h), cornerRadius = CornerRadius(h / 2f))
                        // Top specular highlight for liquid-glass depth on the seekbar fill.
                        drawRect(
                            Brush.verticalGradient(
                                0f to Color.White.copy(alpha = 0.40f),
                                0.55f to Color.Transparent,
                                endY = h * 0.55f,
                            ),
                            size = Size(fillW, h * 0.55f),
                        )
                    }
                    if (loading) sheen.draw(this, bar)
                    if (durationMs > 0) drawChapterGaps(chapterStartsMs, durationMs, bar)
                }
                // Delicate translucent liquid-glass rim tracing the capsule track.
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.28f),
                    size = Size(size.width, h),
                    cornerRadius = CornerRadius(h / 2f),
                    style = Stroke(width = 0.75.dp.toPx()),
                )
            }
            origin()?.let {
                translate(top = trackTop) { drawOrigin(it) }
            }
        }
        if (!thumbImageUri.isNullOrBlank()) {
            val thumbSize = if (dragging) 24.dp else 18.dp
            val thumbPx = with(androidx.compose.ui.platform.LocalDensity.current) { thumbSize.toPx() }
            val xPx = (barWidthPx * value().coerceIn(0f, 1f) - thumbPx / 2f)
                .coerceIn(0f, (barWidthPx - thumbPx).coerceAtLeast(0f))
            AsyncImage(
                model = thumbImageUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = middle - thumbSize / 2)
                    .offset { IntOffset(xPx.roundToInt(), 0) }
                    .size(thumbSize)
                    .clip(CircleShape),
            )
        }
    }
}

private val FILL = Color.White.copy(alpha = 0.92f)
private val BUFFERED = Color.White.copy(alpha = 0.40f)
private val REST = Color.White.copy(alpha = 0.22f)

/** Smooth cubic-Bezier "Most Replayed" heatmap wave anchored directly above the capsule track. */
private fun DrawScope.drawHeatmap(
    points: List<Float>,
    fillPath: Path,
    strokePath: Path,
    baseY: Float,
    maxHeight: Float,
    progress: Float,
    activeColor: Color,
    boost: Boolean,
) {
    val count = points.size
    if (count < 4 || size.width <= 1f) return
    val stepX = size.width / (count - 1).toFloat()
    val alphaBase = if (boost) 0.42f else 0.26f
    val alphaPlayed = if (boost) 0.56f else 0.38f

    strokePath.reset()
    val y0 = baseY - points[0].coerceIn(0f, 1f) * maxHeight
    strokePath.moveTo(0f, y0)
    var prevX = 0f
    var prevY = y0
    for (i in 1 until count) {
        val x = i * stepX
        val y = baseY - points[i].coerceIn(0f, 1f) * maxHeight
        val midX = (prevX + x) * 0.5f
        strokePath.cubicTo(midX, prevY, midX, y, x, y)
        prevX = x
        prevY = y
    }

    fillPath.reset()
    fillPath.addPath(strokePath)
    fillPath.lineTo(size.width, baseY)
    fillPath.lineTo(0f, baseY)
    fillPath.close()

    // Base translucent grey curve (matches YouTube's "Most Replayed" silhouette).
    drawPath(fillPath, Color.White.copy(alpha = alphaBase))
    // Brighter played slice clipped up to current playback position.
    val playedX = size.width * progress.coerceIn(0f, 1f)
    if (playedX > 1f) {
        clipRect(left = 0f, top = baseY - maxHeight - 4f, right = playedX, bottom = baseY + 2f) {
            drawPath(fillPath, activeColor.copy(alpha = alphaPlayed))
        }
    }
    // Delicate top contour highlight for clarity over dark & bright frames alike.
    drawPath(strokePath, Color.White.copy(alpha = if (boost) 0.62f else 0.38f), style = Stroke(width = 1.dp.toPx()))
}

private fun DrawScope.drawSegment(s: Segment, durationMs: Long, bar: Size) {
    val from = bar.width * (s.startMs.toFloat() / durationMs).coerceIn(0f, 1f)
    val to = bar.width * (s.endMs.toFloat() / durationMs).coerceIn(0f, 1f)
    if (to > from) drawRect(segmentColor(s.category).copy(alpha = 0.85f), Offset(from, 0f), Size(to - from, bar.height))
}

/** Chapters part the capsule with hairline gaps, as YouTube's scrubber does. */
private fun DrawScope.drawChapterGaps(startsMs: List<Long>, durationMs: Long, bar: Size) {
    val gap = 2.dp.toPx()
    startsMs.forEach { start ->
        if (start > 0) drawRect(Color.Black.copy(alpha = 0.55f), Offset(bar.width * (start.toFloat() / durationMs) - gap / 2, 0f), Size(gap, bar.height))
    }
}

/** Standing out of the bar, dark-edged so it reads on the fill as well. */
private fun DrawScope.drawOrigin(at: Float) {
    val wide = 3.dp.toPx()
    val tall = 24.dp.toPx()
    val edge = 1.dp.toPx()
    val left = (size.width * at - wide / 2).coerceIn(0f, size.width - wide)
    val top = (size.height - tall) / 2
    drawRoundRect(Color.Black.copy(alpha = 0.35f), Offset(left - edge, top - edge), Size(wide + 2 * edge, tall + 2 * edge), CornerRadius(wide))
    drawRoundRect(Color.White, Offset(left, top), Size(wide, tall), CornerRadius(wide))
}

/** The loading sheen, which runs only while [loading], not every frame the controls are up. */
@Composable
private fun rememberSheen(loading: Boolean): Sheen {
    val sheen = remember { Sheen(listOf(Color.Transparent, FILL.copy(alpha = 0.45f), Color.Transparent)) }
    LaunchedEffect(loading) {
        if (!loading) return@LaunchedEffect
        while (true) { sheen.at.snapTo(0f); sheen.at.animateTo(1f, tween(1000, easing = LinearEasing)) }
    }
    return sheen
}

/** A band of light crossing the bar; its gradient is kept until the band's width changes. */
private class Sheen(private val colors: List<Color>) {
    val at = Animatable(0f)
    private var band = -1f
    private var brush: Brush = Brush.horizontalGradient(colors)

    fun draw(scope: DrawScope, bar: Size) = with(scope) {
        val width = bar.width * 0.34f
        if (width != band) { band = width; brush = Brush.horizontalGradient(colors, startX = 0f, endX = width) }
        val x = -width + (bar.width + width) * at.value
        translate(left = x) { drawRect(brush, topLeft = Offset(-x, 0f), size = bar) }
    }
}
