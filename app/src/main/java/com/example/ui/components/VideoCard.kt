package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.model.VideoItem
import com.example.util.PreviewFrameResolver
import kotlinx.coroutines.launch

private val SEASON_EPISODE_REGEX = Regex("""s(\d+)\s*e(\d+)""", RegexOption.IGNORE_CASE)
private val MOVIE_MEDIA_PROVIDERS = setOf(
    "olamovies", "tmdb", "anilist", "jikan", "vega", "vegacloud", "vidsrc", "vidrock", "tubitv", "tubi"
)
private val STANDARD_VIDEO_TUBES = setOf(
    "pornhub", "thumbzilla", "xvideos", "spankbang", "eporner", "xhamster",
    "tnaflix", "noodlemagazine", "rule34video", "dailymotion", "vimeo", "bilibili", "twitch", "beeg"
)
private val POSTER_PROVIDERS = setOf("olamovies", "tmdb", "anilist", "jikan", "vidsrc", "vega", "tubitv", "tubi")
private val THUMB_SCRIM_BRUSH = Brush.verticalGradient(
    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
    startY = 120f
)
private val DURATION_BADGE_SHAPE = RoundedCornerShape(4.dp)
private val PILL_BADGE_SHAPE = RoundedCornerShape(6.dp)
private val DURATION_BADGE_BG = Color.Black.copy(alpha = 0.85f)
private val PILL_BADGE_BG = Color.Black.copy(alpha = 0.88f)
private val PROVIDER_BADGE_BG = Color.Black.copy(alpha = 0.82f)
private val PROVIDER_BADGE_BORDER = Color.White.copy(alpha = 0.22f)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun VideoCard(
    video: VideoItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClickWithOrigin: ((Float) -> Unit)? = null,
    watchProgressFraction: Float = 0f,
    showProviderBadge: Boolean = true,
    onPlayNextInQueue: ((VideoItem) -> Unit)? = null,
    onAddToQueue: ((VideoItem) -> Unit)? = null,
    onSaveToWatchLater: ((VideoItem) -> Unit)? = null,
    onSaveToPlaylist: ((VideoItem) -> Unit)? = null,
    onDownload: ((VideoItem) -> Unit)? = null,
    onShare: ((VideoItem) -> Unit)? = null,
    onNotInterested: ((VideoItem) -> Unit)? = null,
    onDontRecommendChannel: ((VideoItem) -> Unit)? = null,
    onReport: ((VideoItem) -> Unit)? = null,
    onChannelClick: ((String) -> Unit)? = null,
    isWatchLater: Boolean = false,
    isInQueue: Boolean = false,
    reaction: String? = null,
    whyRecommended: String? = null,
    onToggleLike: ((VideoItem) -> Unit)? = null,
    onToggleDislike: ((VideoItem) -> Unit)? = null
) {
    var showBottomSheet by remember { mutableStateOf(false) }
    var localShowOriginal by remember(video.id) { mutableStateOf(false) }
    val cardYPosition = remember { floatArrayOf(0f) }
    val context = LocalContext.current

    val detectedLang = video.detectedLanguage ?: "en"
    val effectiveOriginalTitle = video.originalTitle ?: video.title
    val effectiveTranslatedTitle = video.translatedTitleEN

    val activeTitle = remember(video.id, localShowOriginal, effectiveOriginalTitle, effectiveTranslatedTitle, detectedLang) {
        if (localShowOriginal || detectedLang == "hi") {
            effectiveOriginalTitle
        } else {
            effectiveTranslatedTitle?.takeIf { it.isNotBlank() } ?: video.getDisplayTitle(false, "en")
        }
    }

    val hasTranslation = remember(effectiveOriginalTitle, effectiveTranslatedTitle, detectedLang) {
        detectedLang != "en" &&
        detectedLang != "hi" &&
        !effectiveTranslatedTitle.isNullOrBlank() &&
        !effectiveOriginalTitle.equals(effectiveTranslatedTitle, ignoreCase = true)
    }

    val sourceBadge = remember(video.providerId, video.id, video.uploaderName) {
        com.example.util.SourceTagHelper.getSourceBadge(video)
    }

    val seriesPillText = remember(video.tags, video.title, video.providerId) {
        val tagSeries = video.tags.firstOrNull { it.startsWith("S") && it.contains("ep") }
        if (!tagSeries.isNullOrBlank()) {
            tagSeries
        } else {
            val titleLower = video.title.lowercase()
            val seasonMatch = SEASON_EPISODE_REGEX.find(titleLower)
            if (seasonMatch != null) {
                val s = seasonMatch.groupValues[1].toIntOrNull() ?: 1
                val e = seasonMatch.groupValues[2].toIntOrNull() ?: 1
                "S$s · Ep $e"
            } else if (titleLower.contains("season") || titleLower.contains("s0") || (video.providerId == "torrent" && video.id.contains("tv_"))) {
                "Series"
            } else {
                null
            }
        }
    }

    val isMovieOrMedia = remember(video.providerId, video.id, video.tags, video.title) {
        val pid = (video.providerId ?: "").lowercase()
        pid in MOVIE_MEDIA_PROVIDERS ||
        video.id.startsWith("torrent_") || video.id.startsWith("movie_") || video.id.startsWith("tv_") || video.id.startsWith("anilist_") ||
        video.tags.any { it.startsWith("★") } ||
        video.title.contains("1080p", ignoreCase = true) || video.title.contains("bluray", ignoreCase = true)
    }

    val displayDurationText = remember(video.durationSeconds, video.displayDuration, isMovieOrMedia) {
        if (video.displayDuration.isNotEmpty() && video.displayDuration != "0:00" && video.displayDuration != "00:00") {
            video.displayDuration
        } else if (video.durationSeconds > 0) {
            val h = video.durationSeconds / 3600
            val m = (video.durationSeconds % 3600) / 60
            val s = video.durationSeconds % 60
            if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
        } else if (isMovieOrMedia) {
            "1:45:00"
        } else if (video.providerId in setOf("tencent", "vqq", "qq", "wetv") || video.id.contains("v.qq.com") || video.id.contains("wetv")) {
            "22:00"
        } else {
            ""
        }
    }

    val ratingTag = remember(video.tags) {
        video.tags.firstOrNull { it.startsWith("★") || it.contains("★") }
    }

    val formattedTimeAgo = remember(video.uploadDate, video.id) {
        com.example.util.DateUtils.formatRelativeTime(video.uploadDate, video.id)
    }

    val formattedViewsText = remember(video.formattedViews, video.viewCount) {
        com.example.util.DateUtils.formatViews(video.viewCount, video.formattedViews)
    }

    val effectiveThumbnailUrl = remember(video.thumbnailUrl, video.id, video.providerId) {
        val raw = video.thumbnailUrl?.trim()
        val optimized = com.example.util.ThumbnailOptimizer.getOptimizedThumbnailUrl(raw, preferCompact = true)
        when {
            !optimized.isNullOrBlank() && !optimized.contains("placeholder") && !optimized.contains("blank.gif") && !optimized.contains("loading.gif") -> {
                optimized
            }
            !raw.isNullOrBlank() && !raw.contains("placeholder") && !raw.contains("blank.gif") && !raw.contains("loading.gif") && (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("//")) -> {
                if (raw.startsWith("//")) "https:$raw" else raw
            }
            video.providerId == "spankbang" || video.id.startsWith("spankbang:") -> {
                val fallbackList = listOf(
                    "https://static-ca-cdn.eporner.com/thumbs/static4/1/18/184/18413717/14_360.jpg",
                    "https://static-ca-cdn.eporner.com/thumbs/static4/1/18/184/18427667/14_360.jpg",
                    "https://static-ca-cdn.eporner.com/thumbs/static4/1/18/183/18390762/12_360.jpg"
                )
                fallbackList[kotlin.math.abs(video.id.hashCode()) % fallbackList.size]
            }
            video.id.length == 11 && !video.id.contains("/") -> "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
            (video.providerId == "youtube" || video.providerId == "all") && video.id.contains("v=") -> {
                val vId = video.id.substringAfter("v=").substringBefore("&")
                "https://i.ytimg.com/vi/$vId/hqdefault.jpg"
            }
            video.providerId == "beeg" && video.id.isNotBlank() -> {
                val fileId = Regex("""\d+""").find(video.id)?.value ?: ""
                if (fileId.isNotBlank()) "https://thumbs.externulls.com/240x180/$fileId.jpg" else null
            }
            video.id.startsWith("bunkr_") -> {
                val fId = video.id.removePrefix("bunkr_")
                "https://i.bunkr.site/thumbs/$fId.jpg"
            }
            else -> null
        }
    }

    var isAutoPlaying by remember(video.id) { mutableStateOf(false) }
    var isSwipingPreview by remember(video.id) { mutableStateOf(false) }
    var scrubFraction by remember(video.id) { mutableFloatStateOf(0f) }
    var currentFrameIndex by remember(video.id) { mutableIntStateOf(0) }

    val hasScrubbingTeaser = remember(video.providerId, video.thumbnailUrl, video.previewThumbnails) {
        PreviewFrameResolver.supportsScrubbing(video)
    }

    var previewFrames by remember(video.id, hasScrubbingTeaser) {
        mutableStateOf(
            if (hasScrubbingTeaser) {
                PreviewFrameResolver.getCachedFrames(video) ?: PreviewFrameResolver.resolvePreviewFrames(video)
            } else {
                emptyList()
            }
        )
    }

    val isPreviewActive = (isAutoPlaying || isSwipingPreview) && hasScrubbingTeaser && previewFrames.size > 1

    LaunchedEffect(video.id, isSwipingPreview, isAutoPlaying) {
        if ((isSwipingPreview || isAutoPlaying) && hasScrubbingTeaser && previewFrames.size > 1) {
            PreviewFrameResolver.prefetchFrames(context, previewFrames, maxFrames = 16)
            val validated = PreviewFrameResolver.preloadAndValidateFrames(context, video)
            if (validated.size > 1) {
                previewFrames = validated
                if (currentFrameIndex >= validated.size) {
                    currentFrameIndex = validated.lastIndex
                }
            }
        }
    }

    LaunchedEffect(isAutoPlaying, isPreviewActive, previewFrames.size) {
        if (isAutoPlaying && !isSwipingPreview && isPreviewActive && previewFrames.size > 1) {
            while (isAutoPlaying && !isSwipingPreview) {
                kotlinx.coroutines.delay(140L)
                currentFrameIndex = (currentFrameIndex + 1) % previewFrames.size
                scrubFraction = (currentFrameIndex + 1).toFloat() / previewFrames.size
            }
        }
    }

    val fallbackThumbnailUrls = remember(video.id, effectiveThumbnailUrl) {
        com.example.util.ThumbnailOptimizer.getFallbackThumbnailUrls(video, effectiveThumbnailUrl)
    }
    var fallbackAttempt by remember(video.id, effectiveThumbnailUrl) { mutableIntStateOf(0) }
    var allThumbnailsFailed by remember(video.id, effectiveThumbnailUrl) { mutableStateOf(false) }

    val resolvedThumbnailUrl = remember(effectiveThumbnailUrl, fallbackThumbnailUrls, fallbackAttempt) {
        if (fallbackAttempt == 0) {
            effectiveThumbnailUrl ?: fallbackThumbnailUrls.firstOrNull()
        } else {
            fallbackThumbnailUrls.getOrNull(fallbackAttempt - 1)
        }
    }

    val activeImageUrl = if (isPreviewActive && currentFrameIndex in previewFrames.indices) {
        previewFrames[currentFrameIndex]
    } else {
        resolvedThumbnailUrl
    }

    val thumbnailImageRequest = remember(activeImageUrl, isPreviewActive, context) {
        com.example.util.ThumbnailOptimizer.buildThumbnailRequest(
            context = context,
            url = activeImageUrl,
            crossfadeMillis = if (isPreviewActive) 0 else 160,
            preferCompact = true
        )
    }

    val cardInteractionSource = remember { MutableInteractionSource() }
    val isCardPressed by cardInteractionSource.collectIsPressedAsState()
    val cardPressScale by animateFloatAsState(
        targetValue = if (isCardPressed) 0.985f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
        label = "video_card_press_scale"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (cardPressScale != 1f) {
                    Modifier.graphicsLayer {
                        scaleX = cardPressScale
                        scaleY = cardPressScale
                    }
                } else {
                    Modifier
                }
            )
            .background(MaterialTheme.colorScheme.surface)
            .clickable(
                interactionSource = cardInteractionSource,
                indication = androidx.compose.material3.ripple()
            ) {
                if (onClickWithOrigin != null) {
                    onClickWithOrigin(cardYPosition[0])
                } else {
                    onClick()
                }
            }
    ) {
        // Thumbnail container with Duration Badge and Teaser Playback
        val canSwipeMiniPromo = hasScrubbingTeaser && previewFrames.size > 1
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .then(
                    if (canSwipeMiniPromo) {
                        Modifier.pointerInput(video.id, previewFrames.size) {
                            detectHorizontalDragGestures(
                                onDragStart = { startOffset ->
                                    isSwipingPreview = true
                                    val w = size.width.coerceAtLeast(1)
                                    val frac = (startOffset.x / w.toFloat()).coerceIn(0f, 1f)
                                    scrubFraction = frac
                                    currentFrameIndex = (frac * (previewFrames.size - 1)).toInt()
                                        .coerceIn(0, (previewFrames.size - 1).coerceAtLeast(0))
                                },
                                onDragEnd = {
                                    isSwipingPreview = false
                                },
                                onDragCancel = {
                                    isSwipingPreview = false
                                },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    val w = size.width.coerceAtLeast(1)
                                    val frac = (change.position.x / w.toFloat()).coerceIn(0f, 1f)
                                    scrubFraction = frac
                                    currentFrameIndex = (frac * (previewFrames.size - 1)).toInt()
                                        .coerceIn(0, (previewFrames.size - 1).coerceAtLeast(0))
                                }
                            )
                        }
                    } else {
                        Modifier
                    }
                )
        ) {
            if (thumbnailImageRequest != null && !allThumbnailsFailed) {
                val isStandardVideoTube = remember(video.providerId) {
                    val pid = (video.providerId ?: "").lowercase()
                    pid in STANDARD_VIDEO_TUBES
                }

                val isKnownPosterSource = remember(video.providerId, video.id, video.thumbnailUrl) {
                    val pid = (video.providerId ?: "").lowercase()
                    val thumbLower = (video.thumbnailUrl ?: "").lowercase()
                    !isStandardVideoTube && (
                        pid in POSTER_PROVIDERS ||
                        video.id.startsWith("movie_") || video.id.startsWith("tv_") || video.id.startsWith("torrent_") ||
                        thumbLower.contains("poster") || thumbLower.contains("image.tmdb.org")
                    )
                }

                val handleImageError: () -> Unit = {
                    if (!isPreviewActive) {
                        val nextIdx = fallbackAttempt + 1
                        if (nextIdx <= fallbackThumbnailUrls.size) {
                            fallbackAttempt = nextIdx
                        } else {
                            allThumbnailsFailed = true
                        }
                    }
                }

                if (isKnownPosterSource) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF101010))
                    )
                    AsyncImage(
                        model = thumbnailImageRequest,
                        contentDescription = video.title,
                        contentScale = ContentScale.Fit,
                        onError = { handleImageError() },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    AsyncImage(
                        model = thumbnailImageRequest,
                        contentDescription = video.title,
                        contentScale = ContentScale.Crop,
                        onError = { handleImageError() },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Subtle bottom gradient for badge legibility
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(THUMB_SCRIM_BRUSH)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.surfaceContainerHigh,
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                        shape = CircleShape,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }

            // Normal duration badge
            if (displayDurationText.isNotEmpty() && !isPreviewActive) {
                Text(
                    text = displayDurationText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .background(
                            color = DURATION_BADGE_BG,
                            shape = DURATION_BADGE_SHAPE
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            // Series Season/Episode Pill badge on bottom-left of thumbnail
            if (!seriesPillText.isNullOrEmpty() && !isPreviewActive) {
                Text(
                    text = seriesPillText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .background(
                            color = PILL_BADGE_BG,
                            shape = PILL_BADGE_SHAPE
                        )
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }

            if (showProviderBadge && sourceBadge.name.isNotBlank() && !isPreviewActive) {
                val isAdult = remember(sourceBadge.providerIdKey) {
                    com.example.util.SourceTagHelper.isAdultSource(sourceBadge.providerIdKey)
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(PROVIDER_BADGE_BG, PILL_BADGE_SHAPE)
                        .border(0.5.dp, PROVIDER_BADGE_BORDER, PILL_BADGE_SHAPE)
                        .padding(horizontal = 6.dp, vertical = 2.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SourceBrandLogo(
                        providerId = sourceBadge.providerIdKey,
                        size = 13.dp,
                        isAdultMode = isAdult
                    )
                    Text(
                        text = sourceBadge.name,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // TOP-RIGHT CORNER OVERLAY: WATCH LATER (Tap = Save, Long-Press = Save to Playlist) & QUEUE BUTTONS
            if (!isPreviewActive && (onSaveToWatchLater != null || onAddToQueue != null || onPlayNextInQueue != null)) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 8.dp, end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (onSaveToWatchLater != null || onSaveToPlaylist != null) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.68f))
                                .combinedClickable(
                                    onClick = {
                                        if (onSaveToWatchLater != null) {
                                            val willBeSaved = !isWatchLater
                                            onSaveToWatchLater(video)
                                            Toast.makeText(
                                                context,
                                                if (willBeSaved) "Saved to Watch Later" else "Removed from Watch Later",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            onSaveToPlaylist?.invoke(video)
                                        }
                                    },
                                    onLongClick = {
                                        if (onSaveToPlaylist != null) {
                                            onSaveToPlaylist(video)
                                        } else {
                                            onSaveToWatchLater?.invoke(video)
                                        }
                                    }
                                )
                                .testTag("thumbnail_watch_later_btn"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isWatchLater) Icons.Filled.WatchLater else Icons.Outlined.WatchLater,
                                contentDescription = "Watch Later (Hold for playlists)",
                                tint = if (isWatchLater) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    if (onAddToQueue != null || onPlayNextInQueue != null) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.68f))
                                .combinedClickable(
                                    onClick = {
                                        if (onAddToQueue != null) {
                                            onAddToQueue(video)
                                            Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                                        } else {
                                            onPlayNextInQueue?.invoke(video)
                                            Toast.makeText(context, "Playing next in queue", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onLongClick = {
                                        if (onPlayNextInQueue != null) {
                                            onPlayNextInQueue(video)
                                            Toast.makeText(context, "Playing next in queue", Toast.LENGTH_SHORT).show()
                                        } else {
                                            onAddToQueue?.invoke(video)
                                            Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                .testTag("thumbnail_queue_btn"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isInQueue) Icons.Filled.Check else Icons.Outlined.PlaylistPlay,
                                contentDescription = "Add to queue",
                                tint = if (isInQueue) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // ACTIVE TEASER / SCRUBBING OVERLAY
            if (isPreviewActive) {
                val estimatedSeconds = if (video.durationSeconds > 0) (scrubFraction * video.durationSeconds).toLong() else -1L
                val timeText = if (estimatedSeconds >= 0) {
                    val m = (estimatedSeconds % 3600) / 60
                    val s = estimatedSeconds % 60
                    val h = estimatedSeconds / 3600
                    if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
                } else null

                Surface(
                    color = Color.Black.copy(alpha = 0.88f),
                    shape = RoundedCornerShape(16.dp),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (isAutoPlaying) Icons.Default.SlowMotionVideo else Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color(0xFFFF4081),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (isAutoPlaying) "Playing Teaser • ${currentFrameIndex + 1}/${previewFrames.size}" else "Teaser Clip • Frame ${currentFrameIndex + 1}/${previewFrames.size}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (timeText != null) {
                            Text(
                                text = "($timeText)",
                                color = Color(0xFFFFD54F),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
            }

            // Progress bar on bottom of thumbnail
            if (isPreviewActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(5.dp)
                        .background(Color.Black.copy(alpha = 0.5f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction = scrubFraction.coerceIn(0.01f, 1f))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color(0xFFFF1744), Color(0xFFFF80AB), Color(0xFFFFD54F))
                                )
                            )
                    )
                }
            } else if (watchProgressFraction > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color.DarkGray.copy(alpha = 0.6f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(watchProgressFraction.coerceIn(0.01f, 1f))
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }

        // Info Section
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            val brandInfo = remember(video.uploaderName, video.uploaderAvatarUrl, video.title) {
                com.example.util.ChannelLogoHelper.getBrandInfo(video.uploaderName, video.uploaderAvatarUrl, video.title)
            }

            val targetChannelName = remember(video.uploaderName, brandInfo.brandName) {
                val sanitized = com.example.extractor.TencentProvider.sanitizeTencentChannelName(video.uploaderName)
                val lower = video.uploaderName.lowercase().trim()
                val isGenericSource = lower.contains("vidsrc") || lower.contains("decryptor") || lower.contains("tmdb") ||
                        lower.contains("vixsrc") || lower.contains("vega") || lower.contains("hdhub") ||
                        lower.contains("katmovie") || lower.contains("cinema release") || lower.contains("popular movie") ||
                        lower.contains("verified studio") || lower.contains("official creator") || lower.contains("tv network") ||
                        lower == "t" || lower.contains("wetv") || lower.contains("腾讯") || lower.contains("multi-server") ||
                        lower.contains("1cinevood") || lower.contains("bollyflix") || lower.contains("movies4u")

                val cleanFinal = if (isGenericSource || sanitized.isBlank()) {
                    if (brandInfo.brandName.isNotBlank() && brandInfo.brandName != "Official Creator") brandInfo.brandName else "Verified Creator"
                } else {
                    sanitized
                }
                cleanFinal.replace("_", " ").trim()
            }

            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(brandInfo.backgroundColor)
                    .then(
                        if (onChannelClick != null && targetChannelName.isNotBlank()) {
                            Modifier.clickable { onChannelClick(targetChannelName) }
                        } else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (brandInfo.logoUrls.isNotEmpty()) {
                    val primaryUrl = com.example.extractor.BilibiliProvider.normalizeHttpsUrl(brandInfo.logoUrls.first())
                    val logoImageRequest = remember(primaryUrl, context) {
                        val lowerLogo = primaryUrl.lowercase()
                        ImageRequest.Builder(context)
                            .data(primaryUrl)
                            .setHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                            .apply {
                                if (lowerLogo.contains("hdslb.com") || lowerLogo.contains("biliimg.com") || lowerLogo.contains("bilibili.com")) {
                                    setHeader("Referer", "https://www.bilibili.com/")
                                }
                            }
                            .size(96, 96)
                            .precision(coil.size.Precision.INEXACT)
                            .allowHardware(true)
                            .allowRgb565(true)
                            .crossfade(false)
                            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                            .build()
                    }

                    AsyncImage(
                        model = logoImageRequest,
                        contentDescription = video.uploaderName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = brandInfo.brandShortText,
                        color = brandInfo.textColor,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = if (brandInfo.brandShortText.length > 3) 8.sp else 10.sp,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = activeTitle,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (hasTranslation && !localShowOriginal && !effectiveOriginalTitle.equals(activeTitle, ignoreCase = true)) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = effectiveOriginalTitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Normal
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val youtubeMetadataLine = remember(
                    targetChannelName,
                    formattedViewsText,
                    formattedTimeAgo,
                    ratingTag,
                    seriesPillText
                ) {
                    com.example.util.DateUtils.buildYouTubeMetadataLine(
                        channelName = targetChannelName,
                        formattedViews = formattedViewsText,
                        timeAgo = formattedTimeAgo,
                        extraTag = ratingTag ?: if (targetChannelName.isBlank()) seriesPillText else null
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = youtubeMetadataLine,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            lineHeight = 16.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .then(
                                if (onChannelClick != null && targetChannelName.isNotBlank()) {
                                    Modifier.clickable { onChannelClick(targetChannelName) }
                                } else Modifier
                            )
                    )

                    if (hasTranslation) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            modifier = Modifier.clickable { localShowOriginal = !localShowOriginal }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Translate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = if (localShowOriginal) "Show Translation" else "Original",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            // THREE-DOTS CONTEXT MENU BUTTON
            IconButton(
                onClick = { showBottomSheet = true },
                modifier = Modifier
                    .size(36.dp)
                    .testTag("video_options_button")
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Video options",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showBottomSheet) {
        val sheetState = rememberModalBottomSheetState()
        val scope = rememberCoroutineScope()
        ModalBottomSheet(
            onDismissRequest = { showBottomSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            scrimColor = Color.Black.copy(alpha = 0.6f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .padding(bottom = 32.dp)
            ) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )

                val hasTranslationSheet = detectedLang != "en" &&
                        detectedLang != "hi" &&
                        !effectiveTranslatedTitle.isNullOrBlank() &&
                        effectiveOriginalTitle != effectiveTranslatedTitle
                if (hasTranslationSheet) {
                    VideoOptionMenuItem(
                        icon = Icons.Outlined.Translate,
                        label = if (localShowOriginal) "Show Translated Title (English)" else "Show Original Untouched Title",
                        onClick = {
                            localShowOriginal = !localShowOriginal
                            scope.launch { sheetState.hide() }.invokeOnCompletion {
                                showBottomSheet = false
                            }
                        }
                    )
                }

                VideoOptionMenuItem(
                    icon = Icons.Outlined.PlaylistPlay,
                    label = "Play next in queue",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            onPlayNextInQueue?.invoke(video)
                            Toast.makeText(context, "Playing next in queue", Toast.LENGTH_SHORT).show()
                        }
                    }
                )

                VideoOptionMenuItem(
                    icon = Icons.Outlined.PlaylistAdd,
                    label = "Play last in queue",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            onAddToQueue?.invoke(video)
                            Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                        }
                    }
                )

                VideoOptionMenuItem(
                    icon = Icons.Outlined.WatchLater,
                    label = "Save to Watch Later",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            onSaveToWatchLater?.invoke(video)
                            Toast.makeText(context, "Saved to Watch Later", Toast.LENGTH_SHORT).show()
                        }
                    }
                )

                VideoOptionMenuItem(
                    icon = Icons.Outlined.BookmarkBorder,
                    label = "Save to playlist",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            onSaveToPlaylist?.invoke(video)
                        }
                    }
                )

                VideoOptionMenuItem(
                    icon = Icons.Outlined.FileDownload,
                    label = "Download video",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            onDownload?.invoke(video)
                        }
                    }
                )

                VideoOptionMenuItem(
                    icon = Icons.Outlined.Share,
                    label = "Share",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            if (onShare != null) {
                                onShare.invoke(video)
                            } else {
                                com.example.util.VideoShareHelper.shareVideo(context, video)
                            }
                        }
                    }
                )

                VideoOptionMenuItem(
                    icon = Icons.Outlined.Block,
                    label = "Not interested",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            onNotInterested?.invoke(video)
                            Toast.makeText(context, "We won't recommend this video again", Toast.LENGTH_SHORT).show()
                        }
                    }
                )

                if (onDontRecommendChannel != null && video.uploaderName.isNotBlank()) {
                    VideoOptionMenuItem(
                        icon = Icons.Outlined.DoNotDisturbOn,
                        label = "Don't recommend channel",
                        onClick = {
                            scope.launch { sheetState.hide() }.invokeOnCompletion {
                                showBottomSheet = false
                                onDontRecommendChannel.invoke(video)
                                Toast.makeText(context, "Channel hidden from recommendations", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }

                VideoOptionMenuItem(
                    icon = Icons.Outlined.Flag,
                    label = "Report",
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            showBottomSheet = false
                            if (onReport != null) {
                                onReport.invoke(video)
                            } else {
                                Toast.makeText(context, "Report submitted. Thank you for your feedback.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun VideoOptionMenuItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun QuickActionPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.heightIn(min = 32.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (label.isBlank()) 8.dp else 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label.ifBlank { "Dislike" },
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            if (label.isNotBlank()) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

