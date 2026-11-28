package com.example.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.ui.viewinterop.AndroidView
import com.example.model.StoryboardSpec
import com.example.model.VideoHeatmap
import com.example.util.SeekbarPreferences
import com.example.util.StoryboardPreviewHelper
import com.example.util.StoryboardPreviewImage
import java.io.File
import kotlin.math.roundToInt

fun formatVideoTimestamp(millis: Long): String {
    if (millis <= 0L) return "00:00"
    val totalSeconds = millis / 1000
    val seconds = totalSeconds % 60
    val minutes = (totalSeconds / 60) % 60
    val hours = totalSeconds / 3600
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%02d:%02d", minutes, seconds)
    }
}

/**
 * YouTube-authentic Precise Seek Bar.
 * - Anchored firmly to the bottom edge of the player.
 * - Never moves or jumps vertically when controls toggle.
 * - Smooth real-time left/right drag scrubbing.
 * - Vibrant YouTube Yellow active track and thumb.
 * - High-precision floating preview time & thumbnail bubble hovering above thumb.
 */
@Composable
fun YouTubePreciseSeekBar(
    currentPositionMs: Long,
    durationMs: Long,
    bufferedPositionMs: Long,
    isControlsVisible: Boolean,
    onSeekStarted: () -> Unit,
    onSeekScrubbing: (scrubPositionMs: Long) -> Unit,
    onSeekFinished: (finalPositionMs: Long) -> Unit,
    modifier: Modifier = Modifier,
    onSlideUpForFineScrubbing: (() -> Unit)? = null,
    previewFrames: List<String> = emptyList(),
    fallbackThumbnailUrl: String? = null,
    segments: List<com.example.smartskip.SkipSegment> = emptyList(),
    chapters: List<com.example.extractor.chapters.VideoChapter> = emptyList(),
    heatmap: VideoHeatmap? = null,
    activeColor: Color = Color(0xFFFFD600),
    accentColor: Color = Color(0xFFFF4081),
    bufferedColor: Color = Color.White.copy(alpha = 0.50f),
    inactiveColor: Color = Color.White.copy(alpha = 0.25f),
    thumbColor: Color = Color(0xFFFFD600),
    enableGradient: Boolean = false,
    showHeatmap: Boolean = true,
    showChapters: Boolean = true,
    isLargeSeekbar: Boolean = false,
    enableTapToSeek: Boolean = true,
    hapticsEnabled: Boolean = true,
    isLandscape: Boolean = false,
    storyboard: StoryboardSpec? = null,
    mediaUrl: String? = null,
    mediaHeaders: Map<String, String> = emptyMap(),
    loopStartMs: Long? = null,
    loopEndMs: Long? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val slideUpThresholdPx = remember(density) { with(density) { 42.dp.toPx() } }
    val bubbleLiftPx = remember(density) { with(density) { 30.dp.roundToPx() } }

    val seekbarPrefs = remember(context) { SeekbarPreferences.getInstance(context) }
    val enableCustomThumb by seekbarPrefs.enableCustomThumbImage.collectAsState()
    val customThumbPath by seekbarPrefs.customThumbImagePath.collectAsState()
    val customThumbScaleType by seekbarPrefs.customThumbScaleType.collectAsState()
    val customThumbSizeDp by seekbarPrefs.customThumbSizeDp.collectAsState()
    val customThumbVersion by seekbarPrefs.customThumbVersion.collectAsState()

    var customThumbDrawable by remember { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(enableCustomThumb, customThumbPath, customThumbVersion) {
        if (!enableCustomThumb || customThumbPath.isBlank()) {
            customThumbDrawable = null
        } else {
            customThumbDrawable = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val file = File(customThumbPath)
                    if (file.exists() && file.length() > 0L) {
                        val source = ImageDecoder.createSource(file)
                        ImageDecoder.decodeDrawable(source)
                    } else null
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }

    var isDragging by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableLongStateOf(0L) }
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var bubbleWidthPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(storyboard, isControlsVisible, isDragging) {
        if (storyboard != null && (isControlsVisible || isDragging)) {
            StoryboardPreviewHelper.prefetchStoryboardSheets(context, storyboard)
        }
    }

    val hasValidDuration = durationMs > 0L
    val safeDuration = if (hasValidDuration) durationMs else 1L
    val displayPosition = if (isDragging) scrubPositionMs else if (hasValidDuration) currentPositionMs.coerceIn(0L, safeDuration) else 0L
    val progressFraction = if (hasValidDuration) (displayPosition.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (hasValidDuration) (bufferedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
    val hasHeatmap = showHeatmap && heatmap != null && heatmap.isNotEmpty

    // Auto-hide bottom progress bar after controls go away (stays for 2.5s then fades out completely)
    var isBottomBarTemporarilyVisible by remember { mutableStateOf(true) }

    LaunchedEffect(isControlsVisible, isDragging) {
        if (isControlsVisible || isDragging) {
            isBottomBarTemporarilyVisible = true
        } else {
            kotlinx.coroutines.delay(2500L)
            isBottomBarTemporarilyVisible = false
        }
    }

    val isBarVisible = isControlsVisible || isBottomBarTemporarilyVisible || isDragging
    val seekbarAlpha by animateFloatAsState(
        targetValue = if (isBarVisible) 1f else 0f,
        animationSpec = tween(durationMillis = 350),
        label = "seekbarAlpha"
    )

    // Animated bar thickness and thumb size
    val baseBarHeight = if (isLargeSeekbar) 6.dp else 3.5.dp
    val draggingBarHeight = if (isLargeSeekbar) 7.5.dp else 4.5.dp
    val idleBarHeight = if (isLargeSeekbar) 4.dp else 2.5.dp

    val animatedBarHeight by animateDpAsState(
        targetValue = if (isDragging) draggingBarHeight else if (isControlsVisible) baseBarHeight else idleBarHeight,
        animationSpec = tween(durationMillis = 180),
        label = "barHeight"
    )

    val baseThumbRadius = if (isLargeSeekbar) 6.5.dp else 4.5.dp
    val draggingThumbRadius = if (isLargeSeekbar) 8.5.dp else 6.5.dp

    val animatedThumbRadius by animateDpAsState(
        targetValue = if (isDragging) draggingThumbRadius else if (isControlsVisible) baseThumbRadius else 0.dp,
        animationSpec = tween(durationMillis = 180),
        label = "thumbRadius"
    )

    val animatedThumbAlpha by animateFloatAsState(
        targetValue = if (isDragging || isControlsVisible) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "thumbAlpha"
    )

    // Prefetched storyboard sprite sheets handle crisp frame previews cleanly without crossfade lag
    val hasScenePreview = storyboard != null ||
        previewFrames.size > 1 ||
        !fallbackThumbnailUrl.isNullOrBlank() ||
        !mediaUrl.isNullOrBlank()

    // Fixed height touch wrapper anchored to bottom
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(24.dp)
            .graphicsLayer { alpha = seekbarAlpha }
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) },
        contentAlignment = Alignment.BottomCenter
    ) {
        // Floating YouTube Scrubbing Window with Live Scene Frame & Time (Floats smoothly above thumb)
        AnimatedVisibility(
            visible = isDragging,
            enter = fadeIn(tween(110)) + scaleIn(
                initialScale = 0.88f,
                animationSpec = tween(140, easing = CubicBezierEasing(0.18f, 0.9f, 0.25f, 1.0f))
            ),
            exit = fadeOut(tween(110)) + scaleOut(
                targetScale = 0.88f,
                animationSpec = tween(110)
            ),
            modifier = Modifier.align(Alignment.BottomStart)
        ) {
            val thumbXPx = progressFraction * trackWidthPx
            val halfBubble = bubbleWidthPx / 2f
            val bubbleLeft = (thumbXPx - halfBubble).coerceIn(8f, (trackWidthPx - bubbleWidthPx - 8f).coerceAtLeast(8f))

            Box(
                modifier = Modifier
                    .offset { IntOffset(bubbleLeft.roundToInt(), -bubbleLiftPx) }
                    .onSizeChanged { bubbleWidthPx = it.width }
                    .shadow(14.dp, RoundedCornerShape(12.dp))
                    .background(Color(0xFA141414), RoundedCornerShape(12.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(5.dp)
            ) {
                val currentChapter = remember(scrubPositionMs, chapters) {
                    chapters.lastOrNull { scrubPositionMs >= it.startTimeMs }
                }
                val isNearPeak = hasHeatmap && heatmap != null &&
                        kotlin.math.abs(progressFraction - heatmap.peakFraction) < 0.05f

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(IntrinsicSize.Min)
                ) {
                    if (hasScenePreview) {
                        val cardWidth = if (isLandscape) 168.dp else 148.dp
                        val cardHeight = if (isLandscape) 94.dp else 83.dp
                        Box(
                            modifier = Modifier
                                .width(cardWidth)
                                .height(cardHeight)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black)
                        ) {
                            StoryboardPreviewImage(
                                positionMs = scrubPositionMs,
                                durationMs = safeDuration,
                                storyboard = storyboard,
                                fallbackFrames = previewFrames,
                                fallbackThumbnailUrl = fallbackThumbnailUrl,
                                mediaUrl = mediaUrl,
                                mediaHeaders = mediaHeaders,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (isNearPeak) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(text = "🔥", fontSize = 10.sp)
                            Text(
                                text = "Most Replayed",
                                color = Color(0xFFFFB300),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else if (currentChapter != null) {
                        Text(
                            text = currentChapter.title,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Text(
                        text = "${formatVideoTimestamp(scrubPositionMs)} / ${formatVideoTimestamp(durationMs)}",
                        color = if (isNearPeak) Color(0xFFFFE082) else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )

                    if (onSlideUpForFineScrubbing != null) {
                        Text(
                            text = "Slide up for fine scrub",
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // The Seekbar Canvas Track & Thumb with Unified Tap, Drag & Slide-Up Gestures
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .pointerInput(hasValidDuration, safeDuration, enableTapToSeek, hapticsEnabled, onSlideUpForFineScrubbing) {
                    if (!hasValidDuration) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerId = down.id
                        val startY = down.position.y
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        var startedDrag = false
                        var triggeredFineScrub = false

                        fun updateScrub(x: Float) {
                            val frac = (x / widthPx).coerceIn(0f, 1f)
                            val newPos = (frac * safeDuration).toLong()
                            val prevChapter = if (chapters.isNotEmpty()) chapters.lastOrNull { scrubPositionMs >= it.startTimeMs } else null
                            val nextChapter = if (chapters.isNotEmpty()) chapters.lastOrNull { newPos >= it.startTimeMs } else null
                            if (hapticsEnabled && startedDrag && prevChapter != nextChapter && nextChapter != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            if (newPos != scrubPositionMs) {
                                scrubPositionMs = newPos
                                onSeekScrubbing(newPos)
                            }
                        }

                        if (enableTapToSeek) {
                            isDragging = true
                            onSeekStarted()
                            updateScrub(down.position.x)
                            if (hapticsEnabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            startedDrag = true
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed) {
                                break
                            }
                            val dx = kotlin.math.abs(change.position.x - down.position.x)
                            val dyUp = startY - change.position.y

                            if (dyUp > slideUpThresholdPx && onSlideUpForFineScrubbing != null) {
                                change.consume()
                                isDragging = false
                                triggeredFineScrub = true
                                if (hapticsEnabled) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                                onSeekFinished(scrubPositionMs)
                                onSlideUpForFineScrubbing.invoke()
                                break
                            }

                            if (!startedDrag && dx > viewConfiguration.touchSlop) {
                                isDragging = true
                                onSeekStarted()
                                startedDrag = true
                                if (hapticsEnabled) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }

                            if (startedDrag && change.positionChanged()) {
                                change.consume()
                                updateScrub(change.position.x)
                            }
                        }

                        if (!triggeredFineScrub && startedDrag) {
                            isDragging = false
                            onSeekFinished(scrubPositionMs)
                        } else {
                            isDragging = false
                        }
                    }
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp)
            ) {
                val canvasWidth = size.width
                val canvasHeight = size.height

                // Baseline is locked exactly to the bottom of the canvas (canvasHeight - 4dp)
                // This guarantees ZERO vertical jump or shift when controls toggle
                val barHeightPx = animatedBarHeight.toPx()
                val thumbRadiusPx = animatedThumbRadius.toPx()
                val centerY = canvasHeight - 4.dp.toPx()
                val baselineY = centerY - (barHeightPx / 2f)
                val cornerRadius = CornerRadius(barHeightPx / 2f, barHeightPx / 2f)

                // 0. Heatmap Waveform (Most Replayed Graph) if available
                if (hasHeatmap && heatmap != null && heatmap.points.size >= 4 && isControlsVisible) {
                    val pts = heatmap.points
                    val n = pts.size
                    val maxWaveHeight = 16.dp.toPx()

                    val wavePath = Path()
                    val strokePath = Path()

                    val firstY = baselineY - (pts[0] * maxWaveHeight).coerceAtLeast(1.dp.toPx())
                    wavePath.moveTo(0f, baselineY)
                    wavePath.lineTo(0f, firstY)
                    strokePath.moveTo(0f, firstY)

                    for (i in 0 until n - 1) {
                        val x0 = (i.toFloat() / (n - 1).toFloat()) * canvasWidth
                        val y0 = baselineY - (pts[i] * maxWaveHeight).coerceAtLeast(1.dp.toPx())
                        val x1 = ((i + 1).toFloat() / (n - 1).toFloat()) * canvasWidth
                        val y1 = baselineY - (pts[i + 1] * maxWaveHeight).coerceAtLeast(1.dp.toPx())

                        val midX = (x0 + x1) / 2f
                        wavePath.cubicTo(midX, y0, midX, y1, x1, y1)
                        strokePath.cubicTo(midX, y0, midX, y1, x1, y1)
                    }

                    wavePath.lineTo(canvasWidth, baselineY)
                    wavePath.lineTo(0f, baselineY)
                    wavePath.close()

                    // Unplayed / base heatmap fill
                    drawPath(
                        path = wavePath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.40f),
                                Color.White.copy(alpha = 0.10f)
                            ),
                            startY = baselineY - maxWaveHeight,
                            endY = baselineY
                        )
                    )

                    // Played portion of heatmap highlighted in yellow
                    val activeW = canvasWidth * progressFraction
                    if (activeW > 0f) {
                        clipRect(left = 0f, top = 0f, right = activeW, bottom = canvasHeight) {
                            drawPath(
                                path = wavePath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        activeColor.copy(alpha = 0.65f),
                                        accentColor.copy(alpha = 0.30f)
                                    ),
                                    startY = baselineY - maxWaveHeight,
                                    endY = baselineY
                                )
                            )
                        }
                    }

                    // Top crisp line of heatmap
                    drawPath(
                        path = strokePath,
                        color = Color.White.copy(alpha = 0.75f),
                        style = Stroke(
                            width = 1.2.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }

                // 1. Inactive background track (full width)
                drawRoundRect(
                    color = inactiveColor,
                    topLeft = Offset(0f, centerY - (barHeightPx / 2f)),
                    size = Size(canvasWidth, barHeightPx),
                    cornerRadius = cornerRadius
                )

                // 1.5 Smart Skip / SponsorBlock Segments on Seekbar Track
                if (safeDuration > 0 && segments.isNotEmpty()) {
                    for (seg in segments) {
                        val segStartFrac = (seg.startMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                        val segEndFrac = (seg.endMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                        val segStartX = segStartFrac * canvasWidth
                        val segWidth = ((segEndFrac - segStartFrac) * canvasWidth).coerceAtLeast(3.dp.toPx())

                        drawRoundRect(
                            color = seg.category.color.copy(alpha = 0.9f),
                            topLeft = Offset(segStartX, centerY - (barHeightPx / 2f)),
                            size = Size(segWidth, barHeightPx),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        )
                    }
                }

                // 2. Buffered progress track
                if (bufferedFraction > 0f) {
                    val bufferedWidth = canvasWidth * bufferedFraction
                    drawRoundRect(
                        color = bufferedColor,
                        topLeft = Offset(0f, centerY - (barHeightPx / 2f)),
                        size = Size(bufferedWidth, barHeightPx),
                        cornerRadius = cornerRadius
                    )
                }

                // 3. Active / Played progress track
                val activeWidth = canvasWidth * progressFraction
                if (activeWidth > 0f) {
                    if (enableGradient && activeColor != accentColor) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(activeColor, accentColor),
                                startX = 0f,
                                endX = activeWidth.coerceAtLeast(10f)
                            ),
                            topLeft = Offset(0f, centerY - (barHeightPx / 2f)),
                            size = Size(activeWidth, barHeightPx),
                            cornerRadius = cornerRadius
                        )
                    } else {
                        drawRoundRect(
                            color = activeColor,
                            topLeft = Offset(0f, centerY - (barHeightPx / 2f)),
                            size = Size(activeWidth, barHeightPx),
                            cornerRadius = cornerRadius
                        )
                    }
                }

                // 3.5 YouTube Chapter Separator Gaps (Clean 2dp black notches dividing chapters)
                if (showChapters && chapters.size > 1 && safeDuration > 0) {
                    val gapWidth = 2.dp.toPx()
                    for (ci in 1 until chapters.size) {
                        val ch = chapters[ci]
                        val frac = (ch.startTimeMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                        val x = frac * canvasWidth
                        if (x > gapWidth && x < canvasWidth - gapWidth) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(x - gapWidth / 2f, centerY - (barHeightPx / 2f) - 1.dp.toPx()),
                                size = Size(gapWidth, barHeightPx + 2.dp.toPx())
                            )
                        }
                    }
                }

                // 3.75 A-B Loop Range Highlight & Pins
                if (hasValidDuration && (loopStartMs != null || loopEndMs != null)) {
                    val loopPinColor = Color(0xFF00E5FF)
                    val startFrac = loopStartMs?.let { (it.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) }
                    val endFrac = loopEndMs?.let { (it.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) }
                    if (startFrac != null && endFrac != null && endFrac > startFrac) {
                        val ax = startFrac * canvasWidth
                        val bx = endFrac * canvasWidth
                        drawRoundRect(
                            color = loopPinColor.copy(alpha = 0.72f),
                            topLeft = Offset(ax, centerY - (barHeightPx / 2f)),
                            size = Size((bx - ax).coerceAtLeast(3.dp.toPx()), barHeightPx),
                            cornerRadius = cornerRadius
                        )
                    }
                    val pinW = 2.5.dp.toPx()
                    val pinH = barHeightPx + 8.dp.toPx()
                    listOfNotNull(startFrac, endFrac).forEach { frac ->
                        val px = (frac * canvasWidth).coerceIn(pinW, canvasWidth - pinW)
                        drawRoundRect(
                            color = loopPinColor,
                            topLeft = Offset(px - pinW / 2f, centerY - pinH / 2f),
                            size = Size(pinW, pinH),
                            cornerRadius = CornerRadius(pinW / 2f, pinW / 2f)
                        )
                    }
                }

                // 4. Scrubber Thumb Circle - smooth alpha and radius transition (hidden when custom GIF/image thumb active)
                val hasActiveCustomThumb = enableCustomThumb && customThumbDrawable != null
                if (!hasActiveCustomThumb && thumbRadiusPx > 0.5f && animatedThumbAlpha > 0.05f) {
                    val thumbX = activeWidth.coerceIn(thumbRadiusPx, canvasWidth - thumbRadiusPx)

                    // Outer accent glow when dragging or active
                    if (isDragging) {
                        drawCircle(
                            color = accentColor.copy(alpha = 0.45f * animatedThumbAlpha),
                            radius = thumbRadiusPx + 4.5.dp.toPx(),
                            center = Offset(thumbX, centerY)
                        )
                    }

                    // Main thumb circle
                    drawCircle(
                        color = thumbColor.copy(alpha = animatedThumbAlpha),
                        radius = thumbRadiusPx,
                        center = Offset(thumbX, centerY)
                    )

                    // Inner highlight dot
                    drawCircle(
                        color = Color.White.copy(alpha = animatedThumbAlpha),
                        radius = if (isDragging) 2.4.dp.toPx() else 1.4.dp.toPx(),
                        center = Offset(thumbX, centerY)
                    )
                }
            }

            // 5. Custom Animated GIF / Image Thumb Overlay (ImageDecoder + RenderThread AnimatedImageDrawable)
            val activeDrawable = customThumbDrawable
            if (enableCustomThumb && activeDrawable != null && animatedThumbAlpha > 0.05f && hasValidDuration) {
                val effSizeDp = if (isDragging) (customThumbSizeDp + 6) else customThumbSizeDp
                val isGifPlaying = isControlsVisible || isDragging
                DisposableEffect(activeDrawable, isGifPlaying) {
                    if (activeDrawable is AnimatedImageDrawable) {
                        if (isGifPlaying) activeDrawable.start() else activeDrawable.stop()
                    }
                    onDispose {
                        if (activeDrawable is AnimatedImageDrawable) {
                            activeDrawable.stop()
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .align(Alignment.BottomStart),
                    contentAlignment = Alignment.BottomStart
                ) {
                    AndroidView(
                        factory = { ctx ->
                            ImageView(ctx).apply {
                                scaleType = if (customThumbScaleType == "ORIGINAL") {
                                    ImageView.ScaleType.CENTER_INSIDE
                                } else {
                                    ImageView.ScaleType.FIT_CENTER
                                }
                                setImageDrawable(activeDrawable)
                            }
                        },
                        update = { iv ->
                            val targetScale = if (customThumbScaleType == "ORIGINAL") {
                                ImageView.ScaleType.CENTER_INSIDE
                            } else {
                                ImageView.ScaleType.FIT_CENTER
                            }
                            if (iv.scaleType != targetScale) iv.scaleType = targetScale
                            if (iv.drawable !== activeDrawable) iv.setImageDrawable(activeDrawable)
                            iv.alpha = animatedThumbAlpha
                        },
                        modifier = Modifier
                            .size(effSizeDp.dp)
                            .offset {
                                val sizePx = with(density) { effSizeDp.dp.roundToPx() }
                                val activeX = (trackWidthPx * progressFraction).roundToInt()
                                    .coerceIn(sizePx / 2, (trackWidthPx.roundToInt() - sizePx / 2).coerceAtLeast(sizePx / 2))
                                IntOffset(x = activeX - sizePx / 2, y = 0)
                            }
                    )
                }
            }
        }
    }
}
