package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.model.StoryboardSpec
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.model.parseDurationToSeconds
import com.example.ui.player.LiveScrubPreviewManager
import com.example.ui.player.formatVideoTimestamp
import com.example.util.PreviewFrameResolver
import com.example.util.StoryboardPreviewHelper
import com.example.util.StoryboardPreviewImage
import com.example.util.ThumbnailOptimizer
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.roundToInt

/**
 * Universal Interactive Screenshot & Scene Timing Gallery.
 * Supports:
 * 1. Sprite-sheet storyboards (YouTube / yt-dlp / StoryboardSpec)
 * 2. Validated discrete preview frames (SpankBang, Eporner, Xvideos, XNXX, Pornhub, xHamster, Rule34, TXXX)
 * 3. Progressive MP4/MKV keyframe extraction via MediaMetadataRetriever + LiveScrubPreviewManager cache
 * 4. Proper CDN Referer/Origin headers & error-safe fallback to primary thumbnail
 */
@Composable
fun InteractiveTimelinePreviewStrip(
    currentPositionMs: Long,
    durationMs: Long,
    streamData: StreamData?,
    previewItem: VideoItem?,
    onSeekTo: (timestampMs: Long) -> Unit,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = true
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var isExpanded by remember { mutableStateOf(initiallyExpanded) }
    var isGridView by remember { mutableStateOf(false) }

    val targetVideoItem = remember(streamData?.videoId, previewItem?.id, streamData?.thumbnailUrl, previewItem?.thumbnailUrl, streamData?.previewThumbnails, previewItem?.previewThumbnails) {
        when {
            previewItem != null && !streamData?.previewThumbnails.isNullOrEmpty() -> {
                previewItem.copy(previewThumbnails = streamData!!.previewThumbnails)
            }
            previewItem != null -> previewItem
            streamData != null -> VideoItem(
                id = streamData.videoId,
                title = streamData.title,
                uploaderName = streamData.channelName,
                thumbnailUrl = streamData.thumbnailUrl,
                providerId = streamData.providerId,
                previewThumbnails = streamData.previewThumbnails
            )
            else -> null
        }
    }

    val storyboard = streamData?.storyboard
    val hasStoryboard = storyboard != null && storyboard.sheetUrls.isNotEmpty()
    val fallbackThumbnailUrl = streamData?.thumbnailUrl?.takeIf { it.isNotBlank() }
        ?: previewItem?.thumbnailUrl?.takeIf { it.isNotBlank() }
        ?: ""

    val candidateFrames: List<String> = remember(targetVideoItem, fallbackThumbnailUrl) {
        if (targetVideoItem == null) {
            emptyList()
        } else {
            val resolved = PreviewFrameResolver.resolvePreviewFrames(targetVideoItem)
            if (resolved.isNotEmpty()) resolved
            else if (fallbackThumbnailUrl.isNotBlank()) listOf(fallbackThumbnailUrl)
            else emptyList()
        }
    }

    var validatedFrames by remember(targetVideoItem?.id, candidateFrames) {
        mutableStateOf(
            targetVideoItem?.let { PreviewFrameResolver.getCachedFrames(it) } ?: candidateFrames
        )
    }

    LaunchedEffect(targetVideoItem?.id, candidateFrames, hasStoryboard) {
        if (!hasStoryboard && targetVideoItem != null && candidateFrames.size > 1) {
            val valid = PreviewFrameResolver.preloadAndValidateFrames(context, targetVideoItem)
            if (valid.isNotEmpty()) {
                validatedFrames = valid
            }
        } else if (hasStoryboard && storyboard != null) {
            StoryboardPreviewHelper.prefetchStoryboardSheets(context, storyboard)
        }
    }

    val metadataDurationMs = remember(previewItem?.durationSeconds, previewItem?.displayDuration) {
        val sec = previewItem?.durationSeconds ?: 0L
        if (sec > 0L) sec * 1000L
        else parseDurationToSeconds(previewItem?.displayDuration).takeIf { it > 0L }?.times(1000L) ?: 0L
    }
    val effectiveDuration = if (durationMs > 0L) durationMs else metadataDurationMs
    val safeDuration = effectiveDuration.coerceAtLeast(10_000L)

    val mediaUrl = streamData?.selectedStreamOption?.videoUrl
        ?: streamData?.selectedStreamOption?.videoStream?.url
        ?: streamData?.videoUrl
        ?: streamData?.hlsUrl
    val mediaHeaders = remember(streamData?.headers, streamData?.selectedStreamOption?.headers) {
        LinkedHashMap<String, String>().apply {
            streamData?.headers?.let { putAll(it) }
            streamData?.selectedStreamOption?.headers?.let { putAll(it) }
        }
    }

    // Calculate timeline cards across storyboard, validated frames, chapters, or keyframe timestamps
    val timelineCards: List<TimelineFrameData> = remember(
        hasStoryboard,
        storyboard,
        validatedFrames,
        safeDuration,
        effectiveDuration,
        streamData?.chapters,
        fallbackThumbnailUrl
    ) {
        val chapters = streamData?.chapters ?: emptyList()
        when {
            hasStoryboard -> {
                val totalPoints = if (chapters.size > 1) chapters.size.coerceAtMost(18) else 12
                if (chapters.size > 1) {
                    chapters.mapIndexed { index, ch ->
                        TimelineFrameData(
                            index = index,
                            imageUrl = fallbackThumbnailUrl,
                            timestampMs = ch.startTimeMs.coerceIn(0L, safeDuration),
                            timeLabel = formatVideoTimestamp(ch.startTimeMs),
                            chapterTitle = ch.title,
                            useStoryboard = true
                        )
                    }
                } else {
                    (0 until totalPoints).map { index ->
                        val timeMs = ((index.toDouble() / (totalPoints - 1).coerceAtLeast(1)) * safeDuration).toLong()
                        TimelineFrameData(
                            index = index,
                            imageUrl = fallbackThumbnailUrl,
                            timestampMs = timeMs,
                            timeLabel = formatVideoTimestamp(timeMs),
                            useStoryboard = true
                        )
                    }
                }
            }
            validatedFrames.size > 1 -> {
                validatedFrames.mapIndexed { index, url ->
                    val timeMs = ((index.toDouble() / (validatedFrames.size - 1).coerceAtLeast(1)) * safeDuration).toLong()
                    val matchedChapter = chapters.lastOrNull { timeMs >= it.startTimeMs }
                    TimelineFrameData(
                        index = index,
                        imageUrl = url,
                        timestampMs = timeMs,
                        timeLabel = formatVideoTimestamp(timeMs),
                        chapterTitle = matchedChapter?.title
                    )
                }
            }
            chapters.size > 1 -> {
                chapters.mapIndexed { index, ch ->
                    TimelineFrameData(
                        index = index,
                        imageUrl = validatedFrames.firstOrNull() ?: fallbackThumbnailUrl,
                        timestampMs = ch.startTimeMs,
                        timeLabel = formatVideoTimestamp(ch.startTimeMs),
                        chapterTitle = ch.title
                    )
                }
            }
            effectiveDuration > 15_000L && (!mediaUrl.isNullOrBlank() || fallbackThumbnailUrl.isNotBlank()) -> {
                val totalPoints = 10
                val baseThumb = validatedFrames.firstOrNull() ?: fallbackThumbnailUrl
                (0 until totalPoints).map { i ->
                    val timeMs = ((i.toDouble() / (totalPoints - 1).coerceAtLeast(1)) * safeDuration).toLong()
                    TimelineFrameData(
                        index = i,
                        imageUrl = baseThumb,
                        timestampMs = timeMs,
                        timeLabel = formatVideoTimestamp(timeMs)
                    )
                }
            }
            else -> emptyList()
        }
    }

    // Background keyframe extraction for progressive streams that lack storyboard/discrete frames
    val extractedKeyframes = remember(mediaUrl) { mutableStateMapOf<Long, Bitmap>() }
    val frameCacheGen by LiveScrubPreviewManager.frameCacheGeneration.collectAsState()
    LaunchedEffect(isExpanded, hasStoryboard, validatedFrames.size, mediaUrl, timelineCards.size) {
        if (!isExpanded || hasStoryboard || validatedFrames.size > 1 || mediaUrl.isNullOrBlank() || timelineCards.isEmpty()) {
            return@LaunchedEffect
        }
        if (!StoryboardPreviewHelper.isStreamingManifestUrl(mediaUrl)) {
            val semaphore = Semaphore(2)
            timelineCards.forEach { card ->
                if (extractedKeyframes[card.timestampMs] == null) {
                    launch {
                        semaphore.withPermit {
                            val cached = StoryboardPreviewHelper.getCachedPreviewFrame(
                                videoUrl = mediaUrl,
                                positionMs = card.timestampMs,
                                allowLatestFallback = false
                            )
                            val bmp = cached ?: StoryboardPreviewHelper.extractProgressiveFrame(
                                videoUrl = mediaUrl,
                                headers = mediaHeaders,
                                positionMs = card.timestampMs
                            )
                            if (bmp != null && !bmp.isRecycled) {
                                extractedKeyframes[card.timestampMs] = bmp
                            }
                        }
                    }
                }
            }
        }
    }

    if (timelineCards.isEmpty()) return

    val activeIndex = remember(currentPositionMs, timelineCards) {
        timelineCards.indexOfLast { currentPositionMs >= it.timestampMs }.coerceAtLeast(0)
    }

    LaunchedEffect(activeIndex, isExpanded, isGridView) {
        if (isExpanded && !isGridView && !listState.isScrollInProgress && activeIndex in timelineCards.indices) {
            val targetIndex = (activeIndex - 1).coerceAtLeast(0)
            listState.animateScrollToItem(targetIndex)
        }
    }

    val arrowRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        label = "arrowRotation"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { isExpanded = !isExpanded }
                    .padding(vertical = 4.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Screenshots & Scene Timing",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "${timelineCards.size}",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = "Tap any screenshot to jump & play from that timing",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            fontSize = 11.sp
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isExpanded) {
                        IconButton(
                            onClick = { isGridView = !isGridView },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = if (isGridView) Icons.Default.ViewCarousel else Icons.Default.GridView,
                                contentDescription = "Toggle Grid/Carousel",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { isExpanded = !isExpanded },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = if (isExpanded) "Collapse screenshots" else "Expand screenshots",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(arrowRotation)
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    if (isGridView) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 130.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            itemsIndexed(timelineCards, key = { idx, item -> "${item.timestampMs}_$idx" }) { index, item ->
                                val liveBitmap = extractedKeyframes[item.timestampMs]
                                    ?: remember(mediaUrl, item.timestampMs, frameCacheGen) {
                                        if (!item.useStoryboard && validatedFrames.size <= 1) {
                                            StoryboardPreviewHelper.getCachedPreviewFrame(
                                                videoUrl = mediaUrl,
                                                positionMs = item.timestampMs,
                                                allowLatestFallback = false
                                            )
                                        } else null
                                    }
                                ScreenshotTimingCard(
                                    item = item,
                                    isActive = index == activeIndex,
                                    durationMs = safeDuration,
                                    storyboard = if (item.useStoryboard) storyboard else null,
                                    fallbackThumbnailUrl = fallbackThumbnailUrl,
                                    extractedBitmap = liveBitmap,
                                    onSeekTo = onSeekTo
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    coroutineScope.launch {
                                        val currentFirst = listState.firstVisibleItemIndex
                                        val prevIndex = (currentFirst - 3).coerceAtLeast(0)
                                        listState.animateScrollToItem(prevIndex)
                                    }
                                },
                                modifier = Modifier
                                    .size(32.dp)
                                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBackIos,
                                    contentDescription = "Previous screenshot timings",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp).offset(x = 2.dp)
                                )
                            }

                            LazyRow(
                                state = listState,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp)
                            ) {
                                itemsIndexed(timelineCards, key = { idx, item -> "${item.timestampMs}_$idx" }) { index, item ->
                                    val liveBitmap = extractedKeyframes[item.timestampMs]
                                        ?: remember(mediaUrl, item.timestampMs, frameCacheGen) {
                                            if (!item.useStoryboard && validatedFrames.size <= 1) {
                                                StoryboardPreviewHelper.getCachedPreviewFrame(
                                                    videoUrl = mediaUrl,
                                                    positionMs = item.timestampMs,
                                                    allowLatestFallback = false
                                                )
                                            } else null
                                        }
                                    ScreenshotTimingCard(
                                        item = item,
                                        isActive = index == activeIndex,
                                        durationMs = safeDuration,
                                        storyboard = if (item.useStoryboard) storyboard else null,
                                        fallbackThumbnailUrl = fallbackThumbnailUrl,
                                        extractedBitmap = liveBitmap,
                                        onSeekTo = onSeekTo
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    coroutineScope.launch {
                                        val currentFirst = listState.firstVisibleItemIndex
                                        val nextIndex = (currentFirst + 3).coerceAtMost(timelineCards.size - 1)
                                        listState.animateScrollToItem(nextIndex)
                                    }
                                },
                                modifier = Modifier
                                    .size(32.dp)
                                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                                    contentDescription = "Next screenshot timings",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ScreenshotTimingCard(
    item: TimelineFrameData,
    isActive: Boolean,
    durationMs: Long,
    storyboard: StoryboardSpec? = null,
    fallbackThumbnailUrl: String = "",
    extractedBitmap: Bitmap? = null,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val borderColor by animateColorAsState(
        targetValue = if (isActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.20f),
        label = "frameBorder"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isActive) 2.5.dp else 1.dp,
        label = "frameBorderWidth"
    )

    var useFallbackImage by remember(item.imageUrl) { mutableStateOf(false) }
    val displayUrl = if (useFallbackImage && fallbackThumbnailUrl.isNotBlank()) fallbackThumbnailUrl else item.imageUrl

    Surface(
        modifier = modifier
            .width(140.dp)
            .height(88.dp)
            .clickable {
                onSeekTo(item.timestampMs)
            },
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF181818),
        border = BorderStroke(borderWidth, borderColor),
        shadowElevation = if (isActive) 6.dp else 2.dp
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            when {
                extractedBitmap != null && !extractedBitmap.isRecycled -> {
                    val imgBitmap = remember(extractedBitmap) { extractedBitmap.asImageBitmap() }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawImage(
                            image = imgBitmap,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(extractedBitmap.width, extractedBitmap.height),
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(
                                width = size.width.roundToInt().coerceAtLeast(1),
                                height = size.height.roundToInt().coerceAtLeast(1)
                            )
                        )
                    }
                }
                storyboard != null -> {
                    StoryboardPreviewImage(
                        positionMs = item.timestampMs,
                        durationMs = durationMs,
                        storyboard = storyboard,
                        fallbackThumbnailUrl = fallbackThumbnailUrl,
                        enableLiveVideoPreview = false,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                displayUrl.isNotBlank() -> {
                    AsyncImage(
                        model = ThumbnailOptimizer.buildThumbnailRequest(
                            context = context,
                            url = displayUrl,
                            crossfadeMillis = 150,
                            preferCompact = true
                        ) ?: ImageRequest.Builder(context)
                            .data(displayUrl)
                            .crossfade(true)
                            .build(),
                        onError = {
                            if (!useFallbackImage && fallbackThumbnailUrl.isNotBlank() && fallbackThumbnailUrl != item.imageUrl) {
                                useFallbackImage = true
                            }
                        },
                        contentDescription = "Scene at ${item.timeLabel}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Vignette gradient
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.60f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.75f)
                            )
                        )
                    )
            )

            // Top-Left Exact Timestamp Badge (Click to play from here)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                    .border(0.5.dp, if (isActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = item.timeLabel,
                    color = if (isActive) MaterialTheme.colorScheme.primary else Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            // Top-Right Scene Index
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(
                    text = "#${item.index + 1}",
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            // Bottom-Left Chapter / Scene info
            if (!item.chapterTitle.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                        .widthIn(max = 85.dp)
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = item.chapterTitle,
                        color = Color.White,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            // Active Playing indicator
            if (isActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "PLAYING",
                        color = Color.Black,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }
    }
}

data class TimelineFrameData(
    val index: Int,
    val imageUrl: String,
    val timestampMs: Long,
    val timeLabel: String,
    val chapterTitle: String? = null,
    val useStoryboard: Boolean = false
)
