package com.example.ui.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import com.example.resolver.SourceCandidate
import com.example.resolver.SourceStreamType
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.AspectRatioFrameLayout
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import com.example.model.CaptionOption
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.CachePolicy
import androidx.compose.ui.layout.ContentScale
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import com.example.model.PlayableStreamOption
import com.example.model.StreamData
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun formatCleanQualityLabel(rawLabel: String): String {
    val lower = rawLabel.lowercase().trim()
    return when {
        lower.contains("2160") || lower.contains("4k") -> "2160p (4K)"
        lower.contains("1440") || lower.contains("2k") -> "1440p (2K)"
        lower.contains("1080") || lower.contains("fhd") -> "1080p"
        lower.contains("720") || (lower.contains("hd") && !lower.contains("fhd")) -> "720p"
        lower.contains("480") || lower.contains("sd") -> "480p"
        lower.contains("360") -> "360p"
        lower.contains("240") -> "240p"
        lower.contains("144") -> "144p"
        lower.contains("auto") -> "Auto"
        else -> {
            val match = Regex("""\b(\d{3,4}p)\b""", RegexOption.IGNORE_CASE).find(rawLabel)
            match?.value ?: rawLabel.take(12)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun UniversalVideoPlayer(
    streamOption: PlayableStreamOption?,
    hlsUrl: String?,
    captionOption: CaptionOption?,
    streamData: StreamData? = null,
    previewItem: com.example.model.VideoItem? = null,
    chapters: List<com.example.extractor.chapters.VideoChapter> = emptyList(),
    providerId: String? = null,
    isPlaying: Boolean = true,
    videoId: String? = null,
    initialPositionMs: Long = 0L,
    availableStreamOptions: List<PlayableStreamOption> = emptyList(),
    onSelectStreamOption: (PlayableStreamOption) -> Unit = {},
    onSelectCaptionOption: (CaptionOption?) -> Unit = {},
    failedSourceLogs: List<com.example.model.FailedSourceLog> = emptyList(),
    onProgressUpdate: (positionMs: Long, durationMs: Long) -> Unit = { _, _ -> },
    onBackClick: (() -> Unit)? = null,
    onNextClick: (() -> Unit)? = null,
    onPreviousClick: (() -> Unit)? = null,
    nextEpisodeData: NextEpisodeData? = null,
    onPlayNextEpisode: (() -> Unit)? = null,
    onSwipeDownDrag: ((dragDeltaY: Float) -> Unit)? = null,
    onSwipeDownEnd: ((accumulatedDy: Float) -> Unit)? = null,
    onOpenRelatedVideos: (() -> Unit)? = null,
    isPortraitExpanded: Boolean = false,
    onTogglePortraitExpanded: (() -> Unit)? = null,
    onPortraitCollapseDrag: ((dragDeltaY: Float) -> Unit)? = null,
    onPortraitCollapseEnd: ((accumulatedDy: Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val rawVideoUrl = streamOption?.videoUrl ?: streamOption?.videoStream?.url ?: hlsUrl

    val playbackPrefs = remember(context) { com.example.util.PlaybackPreferences.getInstance(context) }
    val activeStreamData by GlobalPlayerManager.activeStreamData.collectAsState()

    val globalPlaybackSpeed by GlobalPlayerManager.playbackSpeed.collectAsState()
    var playbackSpeed by rememberSaveable { mutableFloatStateOf(globalPlaybackSpeed) }
    var resizeModeState by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var customAspectRatio by remember { mutableStateOf<Float?>(null) }
    var customAspectRatioLabel by remember { mutableStateOf("Default") }
    var customRatiosList by remember { mutableStateOf(listOf("16:8", "18:9", "21:9")) }
    var showAspectRatioSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showChaptersSheet by remember { mutableStateOf(false) }
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var showAudioEnhancementSheet by remember { mutableStateOf(false) }
    var showSponsorBlockSheet by remember { mutableStateOf(false) }
    var showSpeedSubMenu by remember { mutableStateOf(false) }
    var showQualitySubMenu by remember { mutableStateOf(false) }
    var showAudioTrackSubMenu by remember { mutableStateOf(false) }
    var showAdditionalSettingsSubMenu by remember { mutableStateOf(false) }
    var showVideoEffectsSubMenu by remember { mutableStateOf(false) }

    val videoEffectsManager = remember(context) { com.example.ui.player.effects.VideoEffectsManager.getInstance(context) }
    val videoEffectsConfig by videoEffectsManager.config.collectAsState()

    val isAmbientModeEnabled by playbackPrefs.ambientModeEnabled.collectAsState()
    val isLoopVideoEnabled by GlobalPlayerManager.isLoopEnabled.collectAsState()
    val loopStartMs by GlobalPlayerManager.loopStartMs.collectAsState()
    val loopEndMs by GlobalPlayerManager.loopEndMs.collectAsState()
    val loopCountTarget by GlobalPlayerManager.loopCountTarget.collectAsState()
    val loopCountRemaining by GlobalPlayerManager.loopCountRemaining.collectAsState()
    val skipSilenceEnabled by playbackPrefs.skipSilenceEnabled.collectAsState()

    val smartSkipSegments by com.example.smartskip.SmartSkipPlayerEngine.activeSegments.collectAsState()
    val currentPromptSegment by com.example.smartskip.SmartSkipPlayerEngine.currentPromptSegment.collectAsState()
    val skipNotificationText by com.example.smartskip.SmartSkipPlayerEngine.skipNotificationText.collectAsState()
    val skipNotificationCategory by com.example.smartskip.SmartSkipPlayerEngine.skipNotificationCategory.collectAsState()
    val isSkipAnimating by com.example.smartskip.SmartSkipPlayerEngine.isSkipAnimating.collectAsState()

    val audioTracks by GlobalPlayerManager.audioTracks.collectAsState()
    val speedOptions = remember { listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f, 4.0f, 5.0f) }
    var isMusicTrackDetected by remember { mutableStateOf(false) }

    val effectiveChapters = remember(chapters, streamData, activeStreamData) {
        if (chapters.isNotEmpty()) {
            chapters
        } else {
            val fromData = streamData?.chapters?.takeIf { it.isNotEmpty() }
                ?: activeStreamData?.chapters?.takeIf { it.isNotEmpty() }
            if (fromData != null) {
                fromData
            } else {
                val desc = streamData?.description ?: activeStreamData?.description ?: ""
                val dur = GlobalPlayerManager.durationMs.value
                com.example.extractor.chapters.YTCustomChapters.extractChapters(desc, dur)
            }
        }
    }

    // Resolve Default Playback Speed only on initial video change
    LaunchedEffect(videoId, rawVideoUrl) {
        val currentTitle = activeStreamData?.title
        val currentUploader = activeStreamData?.channelName
        val currentDesc = activeStreamData?.description
        val currentTags = activeStreamData?.relatedVideos?.flatMap { it.tags }
        val currentProvider = providerId ?: activeStreamData?.providerId

        val isMusic = com.example.util.PlaybackPreferences.isMusicMedia(
            title = currentTitle,
            uploaderName = currentUploader,
            description = currentDesc,
            tags = currentTags,
            providerId = currentProvider
        )
        isMusicTrackDetected = isMusic

        // Only enforce 1.0x if music video detected AND user enabled disableSpeedForMusic setting
        if (isMusic && playbackPrefs.disableSpeedForMusic.value) {
            playbackSpeed = 1.0f
            GlobalPlayerManager.setPlaybackSpeed(1.0f)
        } else {
            val currentGlobal = GlobalPlayerManager.playbackSpeed.value
            if (currentGlobal != 1.0f) {
                playbackSpeed = currentGlobal
            } else if (playbackSpeed != 1.0f) {
                GlobalPlayerManager.setPlaybackSpeed(playbackSpeed)
            } else {
                val targetSpeed = playbackPrefs.getEffectiveSpeed(isMusic)
                playbackSpeed = targetSpeed
                GlobalPlayerManager.setPlaybackSpeed(targetSpeed)
            }
        }
    }

    val seekbarPrefs = remember { com.example.util.SeekbarPreferences.getInstance(context) }
    val enableTopSpeedGesture by seekbarPrefs.enableTopSpeedGesture.collectAsState()
    val enableSlideToSeek by seekbarPrefs.enableSlideToSeek.collectAsState()
    val enableTapToSeek by seekbarPrefs.enableTapToSeek.collectAsState()
    val hidePlayerSeekbar by seekbarPrefs.hideVideoPlayerSeekbar.collectAsState()
    val enableFullscreenLargeSeekbar by seekbarPrefs.enableFullscreenLargeSeekbar.collectAsState()
    val enableCustomColor by seekbarPrefs.enableCustomSeekbarColor.collectAsState()
    val seekbarColorHex by seekbarPrefs.seekbarColorHex.collectAsState()
    val seekbarAccentColorHex by seekbarPrefs.seekbarAccentColorHex.collectAsState()
    val enableGradientProgress by seekbarPrefs.enableGradientProgress.collectAsState()
    val showHeatmapGraph by seekbarPrefs.showHeatmapGraph.collectAsState()
    val showChapterMarkers by seekbarPrefs.showChapterMarkers.collectAsState()
    val seekHapticsEnabled by seekbarPrefs.seekHapticsEnabled.collectAsState()
    val doubleTapSeekIntervalSecs by seekbarPrefs.doubleTapSeekIntervalSecs.collectAsState()
    val enableSwipeControls by seekbarPrefs.enableSwipeControls.collectAsState()

    var slideSeekTargetMs by remember { mutableStateOf<Long?>(null) }
    var slideSeekDeltaSecs by remember { mutableLongStateOf(0L) }
    var seekbarScrubPositionMs by remember { mutableStateOf<Long?>(null) }

    var showSeekbarSettingsSheet by remember { mutableStateOf(false) }

    // Top Playback Speed Gesture state
    var isDraggingSpeed by remember { mutableStateOf(false) }
    var speedGestureValue by remember { mutableFloatStateOf(playbackSpeed) }
    var initialSpeedOnGestureStart by remember { mutableFloatStateOf(playbackSpeed) }

    // Gesture Controls State
    val coroutineScope = rememberCoroutineScope()
    var isAutoBrightness by remember { mutableStateOf(true) }
    var brightnessLevel by remember { mutableFloatStateOf(0.7f) }
    var volumeLevel by remember { mutableFloatStateOf(0.7f) }
    var gestureNoticeText by remember { mutableStateOf<String?>(null) }
    var gestureNoticeIcon by remember { mutableStateOf<androidx.compose.ui.graphics.vector.ImageVector?>(null) }
    var seekNoticeText by remember { mutableStateOf<String?>(null) }

    // Clean Double-Tap Seek & Play/Pause Feedback States
    var doubleTapSeekDirection by remember { mutableStateOf<String?>(null) }
    var doubleTapAccumulatedSeconds by remember { mutableIntStateOf(0) }
    var doubleTapSeekJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var centerPlayPauseFeedback by remember { mutableStateOf<Boolean?>(null) }
    var centerPlayPauseJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var activeVerticalGestureType by remember { mutableStateOf<String?>(null) }
    var verticalGestureValue by remember { mutableFloatStateOf(0.7f) }
    var verticalGestureJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    var accumulatedDx by remember { mutableFloatStateOf(0f) }
    var accumulatedDy by remember { mutableFloatStateOf(0f) }
    var dragStartPosMs by remember { mutableLongStateOf(0L) }
    var initialBrightness by remember { mutableFloatStateOf(0.7f) }
    var initialVolume by remember { mutableFloatStateOf(0.7f) }
    var isDraggingHorizontally by remember { mutableStateOf(false) }
    var isDraggingVertically by remember { mutableStateOf(false) }
    var showFineScrubbing by remember { mutableStateOf(false) }

    val curPos by GlobalPlayerManager.currentPositionMs.collectAsState()
    val durMs by GlobalPlayerManager.durationMs.collectAsState()

    LaunchedEffect(seekNoticeText) {
        if (seekNoticeText != null) {
            delay(1200)
            seekNoticeText = null
        }
    }

    LaunchedEffect(gestureNoticeText) {
        if (gestureNoticeText != null) {
            delay(1200)
            gestureNoticeText = null
            gestureNoticeIcon = null
        }
    }

    val exoPlayer = remember(context) { GlobalPlayerManager.getExoPlayer(context) }
    val seekSecs = 10

    LaunchedEffect(playbackSpeed) {
        GlobalPlayerManager.setPlaybackSpeed(playbackSpeed)
    }

    // Continuous progress tracking loop
    LaunchedEffect(curPos, durMs) {
        if (durMs > 0 && curPos >= 0) {
            onProgressUpdate(curPos, durMs)
        }
    }

    val globalIsPlaying by GlobalPlayerManager.isPlaying.collectAsState()
    val globalIsBuffering by GlobalPlayerManager.isBuffering.collectAsState()
    val shouldKeepScreenOn = isPlaying || globalIsPlaying || globalIsBuffering
    val localView = androidx.compose.ui.platform.LocalView.current

    DisposableEffect(shouldKeepScreenOn) {
        val window = (context as? android.app.Activity)?.window
            ?: (localView.context as? android.app.Activity)?.window
        if (shouldKeepScreenOn) {
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            localView.keepScreenOn = true
        } else if (!globalIsPlaying && !globalIsBuffering) {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            localView.keepScreenOn = false
        }
        onDispose {
            if (!GlobalPlayerManager.isPlaying.value && !GlobalPlayerManager.isBuffering.value) {
                window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                localView.keepScreenOn = false
            }
        }
    }

    LaunchedEffect(videoId) {
        val activeVid = GlobalPlayerManager.activeStreamData.value?.videoId
        if (videoId != null && activeVid != null && activeVid != videoId) {
            GlobalPlayerManager.stopAndClear()
        }
    }

    LaunchedEffect(streamOption?.videoUrl, streamOption?.videoStream?.url, hlsUrl, captionOption?.languageCode, videoId, streamData?.videoId) {
        val activeVid = GlobalPlayerManager.activeStreamData.value?.videoId
        if (videoId != null && activeVid != null && activeVid != videoId) {
            GlobalPlayerManager.stopAndClear()
        }
        val targetStreamData = streamData ?: return@LaunchedEffect
        if (videoId != null && targetStreamData.videoId != videoId) {
            return@LaunchedEffect
        }
        val playUrl = streamOption?.videoUrl ?: streamOption?.videoStream?.url ?: hlsUrl
        if (playUrl.isNullOrBlank()) {
            return@LaunchedEffect
        }
        if (playUrl.startsWith("vega_") || playUrl.startsWith("vega://") || playUrl.startsWith("olamovies_resolve::")) {
            return@LaunchedEffect
        }
        val curStream = GlobalPlayerManager.activeStreamData.value
        val isSameVideo = curStream != null && (
            (videoId != null && curStream.videoId == videoId) ||
            (curStream.videoId == targetStreamData.videoId)
        )
        val activeOptionUrl = curStream?.selectedStreamOption?.videoUrl
            ?: curStream?.selectedStreamOption?.videoStream?.url
            ?: curStream?.videoUrl
            ?: curStream?.hlsUrl
        val isAlreadyLoaded = GlobalPlayerManager.hasLoadedMedia() && isSameVideo &&
            (activeOptionUrl == playUrl || GlobalPlayerManager.isStreamFailed(playUrl))
        if (isAlreadyLoaded) {
            return@LaunchedEffect
        }
        val curPos = if (isSameVideo) GlobalPlayerManager.currentPositionMs.value.coerceAtLeast(0L) else 0L
        val resumePos = if (curPos > 0L) {
            curPos
        } else {
            initialPositionMs.takeIf { it > 0L }
                ?: videoId?.let { com.example.util.PlaybackResumeManager.getSavedPosition(context, it) }
                ?: 0L
        }
        GlobalPlayerManager.prepareAndPlay(
            context = context,
            streamData = targetStreamData,
            streamOption = streamOption,
            hlsUrl = hlsUrl,
            captionOption = captionOption,
            initialPos = resumePos
        )
    }

    val currentSubMode by GlobalPlayerManager.subtitleMode.collectAsState()
    val selectedSubTrack by GlobalPlayerManager.selectedSubtitleTrack.collectAsState()
    LaunchedEffect(streamData?.videoId, streamData?.captionOptions?.size) {
        if (GlobalPlayerManager.isSubtitleExplicitlyClosed()) return@LaunchedEffect
        val captions = streamData?.captionOptions
        if (!captions.isNullOrEmpty() && selectedSubTrack == null && currentSubMode != GlobalPlayerManager.SubtitleMode.OFF) {
            val bestCaption = captions.firstOrNull {
                it.languageCode.startsWith("en", ignoreCase = true) || it.languageName.contains("english", ignoreCase = true)
            } ?: captions.firstOrNull()
            if (bestCaption != null) {
                GlobalPlayerManager.selectCaptionOption(bestCaption, context)
            }
        }
    }

    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val isLandscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var zoomOffsetX by remember { mutableFloatStateOf(0f) }
    var zoomOffsetY by remember { mutableFloatStateOf(0f) }

    val currentPlayerActivity = remember(context) { context.findActivity() }
    DisposableEffect(isLandscape, currentPlayerActivity) {
        val window = currentPlayerActivity?.window
        if (window != null && isLandscape) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.hide(WindowInsetsCompat.Type.statusBars())
            controller.hide(WindowInsetsCompat.Type.navigationBars())
            controller.hide(WindowInsetsCompat.Type.captionBar())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            onDispose {
                controller.show(WindowInsetsCompat.Type.systemBars())
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
        } else {
            onDispose {}
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            currentPlayerActivity?.let { act ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                val window = act.window
                val lp = window.attributes
                lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
        }
    }

    val areControlsVisible by GlobalPlayerManager.areControlsVisible.collectAsState()

    val playerContainerModifier = if (isLandscape || isPortraitExpanded) {
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    } else {
        modifier
            .fillMaxWidth()
            .background(Color.Black)
    }

    var lastTapTimestamp by remember { mutableLongStateOf(0L) }
    var lastTapPosition by remember { mutableStateOf(Offset.Zero) }
    var playerLayoutCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }

    Box(
        modifier = playerContainerModifier
            .onGloballyPositioned { playerLayoutCoords = it }
            .pointerInput(isLandscape, isPortraitExpanded, doubleTapSeekIntervalSecs, enableTopSpeedGesture, enableSlideToSeek, seekHapticsEnabled) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val startPos = down.position
                    val densityPx = view.context.resources.displayMetrics.density
                    // Never hijack touches started in the bottom seekbar touch zone
                    val seekbarExclusionPx = if (!hidePlayerSeekbar) 46f * densityPx else 0f
                    if (seekbarExclusionPx > 0f && startPos.y >= (size.height - seekbarExclusionPx)) {
                        return@awaitEachGesture
                    }
                    val rootStartPos = playerLayoutCoords?.localToRoot(startPos) ?: startPos
                    val startTime = System.currentTimeMillis()
                    val touchSlop = viewConfiguration.touchSlop
                    var hasPassedSlop = false
                    var isSwipingDownToMinimize = false
                    var isSwipingUpForLandscapeRelated = false
                    var isSwipingUpToCollapsePortrait = false
                    var isPinching = false
                    var initialPinchDistance = 0f
                    var initialZoomOnPinch = zoomScale

                    // Protect device system back gestures & back button: ignore horizontal seeks starting within 36dp of screen edges
                    val edgeThresholdPx = 36f * densityPx
                    val isNearEdge = startPos.x <= edgeThresholdPx || startPos.x >= (size.width - edgeThresholdPx)

                    accumulatedDx = 0f
                    accumulatedDy = 0f
                    dragStartPosMs = GlobalPlayerManager.currentPositionMs.value
                    val currentSysBri = getSystemBrightness(context)
                    initialBrightness = if (isAutoBrightness) currentSysBri else brightnessLevel
                    initialVolume = volumeLevel
                    initialSpeedOnGestureStart = GlobalPlayerManager.playbackSpeed.value
                    speedGestureValue = GlobalPlayerManager.playbackSpeed.value
                    isDraggingHorizontally = false
                    isDraggingVertically = false
                    isDraggingSpeed = false

                    do {
                        val event = awaitPointerEvent()

                        if (event.changes.size >= 2) {
                            // Multi-touch Pinch to Zoom & Pan
                            val p1 = event.changes[0].position
                            val p2 = event.changes[1].position
                            val currentDist = kotlin.math.sqrt((p1.x - p2.x) * (p1.x - p2.x) + (p1.y - p2.y) * (p1.y - p2.y))

                            if (!isPinching) {
                                if (currentDist > 20f) {
                                    isPinching = true
                                    initialPinchDistance = currentDist
                                    initialZoomOnPinch = zoomScale
                                    isDraggingHorizontally = false
                                    isDraggingVertically = false
                                    isDraggingSpeed = false
                                }
                            } else if (initialPinchDistance > 10f) {
                                event.changes.forEach { it.consume() }
                                val factor = currentDist / initialPinchDistance
                                val targetScale = (initialZoomOnPinch * factor).coerceIn(0.5f, 4.0f)
                                zoomScale = targetScale
                                val percent = (targetScale * 100).toInt()
                                gestureNoticeText = "🔍 $percent% Zoom"
                                gestureNoticeIcon = Icons.Default.ZoomIn
                            }
                            continue
                        }

                        if (isPinching) continue

                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) continue
                        val localCurrentPos = change.position
                        val rootCurrentPos = playerLayoutCoords?.localToRoot(localCurrentPos) ?: localCurrentPos
                        val dx = rootCurrentPos.x - rootStartPos.x
                        val dy = rootCurrentPos.y - rootStartPos.y
                        val distSq = dx * dx + dy * dy

                        if (!hasPassedSlop && distSq > touchSlop * touchSlop) {
                            hasPassedSlop = true
                        }

                        if (hasPassedSlop) {
                            // If touch started near horizontal edge and moving horizontally, do not consume or seek -> protect back button/gestures
                            val isHorizontalIntent = kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f
                            if (isNearEdge && isHorizontalIntent) {
                                continue
                            }

                            change.consume()
                            val dragAmountX = rootCurrentPos.x - (rootStartPos.x + accumulatedDx)
                            val dragAmountY = rootCurrentPos.y - (rootStartPos.y + accumulatedDy)
                            accumulatedDx += dragAmountX
                            accumulatedDy += dragAmountY
                            val absDx = kotlin.math.abs(accumulatedDx)
                            val absDy = kotlin.math.abs(accumulatedDy)

                            // Top Playback Speed Gesture check
                            val totalHeight = size.height.toFloat().coerceAtLeast(100f)
                            val isTopZone = startPos.y <= totalHeight * 0.35f

                            // Swipe down to minimize in portrait mode (only when NOT expanded and not speed gesture)
                            if (!isLandscape && !isPortraitExpanded && !isDraggingHorizontally && !isDraggingSpeed && (onSwipeDownDrag != null || onBackClick != null)) {
                                if (isSwipingDownToMinimize || (accumulatedDy > 8f && accumulatedDy > absDx * 1.05f)) {
                                    isSwipingDownToMinimize = true
                                    onSwipeDownDrag?.invoke(dragAmountY)
                                    continue
                                }
                            }

                            // Swipe up in portrait expanded mode to collapse back to standard 16:9 view
                            if (isPortraitExpanded && !isDraggingHorizontally && !isDraggingSpeed) {
                                val isSwipeUpIntent = accumulatedDy < -8f && absDy > absDx * 1.1f
                                if (isSwipingUpToCollapsePortrait || isSwipeUpIntent) {
                                    isSwipingUpToCollapsePortrait = true
                                    onPortraitCollapseDrag?.invoke(dragAmountY)
                                    continue
                                }
                            }

                            // Swipe up in landscape mode for related videos
                            if (isLandscape && onOpenRelatedVideos != null && !isDraggingHorizontally && !isDraggingSpeed) {
                                val totalWidth = size.width.toFloat().coerceAtLeast(100f)
                                val isCenterZone = startPos.x >= totalWidth * 0.35f && startPos.x <= totalWidth * 0.65f
                                val isSwipeUpIntent = accumulatedDy < -16f && absDy > absDx * 1.1f
                                if (isSwipingUpForLandscapeRelated || (isSwipeUpIntent && (areControlsVisible || isCenterZone))) {
                                    isSwipingUpForLandscapeRelated = true
                                    continue
                                }
                            }

                            if (!isDraggingHorizontally && !isDraggingVertically && !isDraggingSpeed && !isSwipingUpForLandscapeRelated) {
                                if (enableTopSpeedGesture && isTopZone && absDx > 10f && absDx > absDy) {
                                    isDraggingSpeed = true
                                } else if (!isNearEdge && absDx > 24f && absDx > absDy * 1.35f) {
                                    isDraggingHorizontally = true
                                } else if (absDy > 16f && absDy > absDx * 1.2f) {
                                    isDraggingVertically = true
                                }
                            }

                            if (isDraggingSpeed) {
                                val totalWidth = size.width.toFloat().coerceAtLeast(100f)
                                val speedDelta = (accumulatedDx / (totalWidth * 0.40f))
                                val rawSpeed = (initialSpeedOnGestureStart + speedDelta).coerceIn(0.25f, 3.0f)
                                val snapped = (Math.round(rawSpeed * 20.0) / 20.0).toFloat().coerceIn(0.25f, 3.0f)
                                if (snapped != speedGestureValue) {
                                    speedGestureValue = snapped
                                    playbackSpeed = snapped
                                    if (seekHapticsEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    GlobalPlayerManager.setPlaybackSpeed(snapped)
                                    playbackPrefs.setDefaultSpeed(snapped)
                                }
                                gestureNoticeText = "⚡ ${String.format(java.util.Locale.US, "%.2f", speedGestureValue)}x Speed"
                                gestureNoticeIcon = Icons.Default.Speed
                            } else if (isDraggingHorizontally) {
                                if (enableSlideToSeek) {
                                    val totalWidth = size.width.toFloat().coerceAtLeast(100f)
                                    val fallbackDur = (previewItem?.durationSeconds?.takeIf { it > 0L }?.times(1000L))
                                        ?: com.example.model.parseDurationToSeconds(previewItem?.displayDuration).takeIf { it > 0L }?.times(1000L)
                                        ?: 0L
                                    val durationMs = GlobalPlayerManager.durationMs.value.takeIf { it > 0L }
                                        ?: fallbackDur.takeIf { it > 0L }
                                        ?: 1L
                                    val maxSweepSecs = (durationMs / 1000L * 0.25f).coerceIn(30f, 240f)
                                    val deltaSecs = ((accumulatedDx / totalWidth) * maxSweepSecs).toLong()
                                    val targetPos = (dragStartPosMs + (deltaSecs * 1000L)).coerceIn(0L, durationMs)

                                    if (seekHapticsEnabled && kotlin.math.abs(deltaSecs - slideSeekDeltaSecs) >= 5L) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    slideSeekTargetMs = targetPos
                                    slideSeekDeltaSecs = deltaSecs
                                    GlobalPlayerManager.seekScrubbing(targetPos)
                                }
                            } else if (isDraggingVertically && !isSwipingUpForLandscapeRelated) {
                                // Volume and Brightness gestures (guarded by Swipe Controls setting)
                                if (enableSwipeControls && !areControlsVisible) {
                                    val totalHeight = size.height.toFloat().coerceAtLeast(100f)
                                    val isLeftZone = startPos.x < size.width * 0.35f
                                    val isRightZone = startPos.x > size.width * 0.65f

                                    if (isLeftZone) {
                                        activeVerticalGestureType = "BRIGHTNESS"
                                        val delta = -accumulatedDy / totalHeight
                                        val rawBrightness = initialBrightness + delta
                                        val activity = context as? Activity
                                            ?: (context as? ContextWrapper)?.baseContext as? Activity

                                        if (isAutoBrightness) {
                                            // When in auto brightness, swiping up past threshold switches to manual brightness
                                            if (delta > 0.05f) {
                                                isAutoBrightness = false
                                                brightnessLevel = (initialBrightness + delta).coerceIn(0.01f, 1.0f)
                                                verticalGestureValue = brightnessLevel
                                                activity?.let { act ->
                                                    val lp = act.window.attributes
                                                    lp.screenBrightness = brightnessLevel
                                                    act.window.attributes = lp
                                                }
                                            } else {
                                                // Kept swiping down or holding -> stays in auto brightness
                                                isAutoBrightness = true
                                                verticalGestureValue = 0f
                                                activity?.let { act ->
                                                    val lp = act.window.attributes
                                                    lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                                                    act.window.attributes = lp
                                                }
                                            }
                                        } else {
                                            // When in manual brightness, dragging down all the way snaps to Auto brightness
                                            if (rawBrightness <= 0.02f) {
                                                isAutoBrightness = true
                                                verticalGestureValue = 0f
                                                activity?.let { act ->
                                                    val lp = act.window.attributes
                                                    lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                                                    act.window.attributes = lp
                                                }
                                            } else {
                                                isAutoBrightness = false
                                                brightnessLevel = rawBrightness.coerceIn(0.01f, 1.0f)
                                                verticalGestureValue = brightnessLevel
                                                activity?.let { act ->
                                                    val lp = act.window.attributes
                                                    lp.screenBrightness = brightnessLevel
                                                    act.window.attributes = lp
                                                }
                                            }
                                        }
                                    } else if (isRightZone) {
                                        activeVerticalGestureType = "VOLUME"
                                        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                                        if (audioManager != null) {
                                            val maxVol = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                                            val delta = -accumulatedDy / totalHeight
                                            volumeLevel = (initialVolume + delta).coerceIn(0f, 1f)
                                            verticalGestureValue = volumeLevel
                                            val targetVol = (volumeLevel * maxVol).toInt()
                                            audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, targetVol, 0)
                                        }
                                    }

                                    verticalGestureJob?.cancel()
                                    verticalGestureJob = coroutineScope.launch {
                                        delay(900)
                                        activeVerticalGestureType = null
                                    }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (isPinching) {
                        if (zoomScale in 0.93f..1.07f) {
                            zoomScale = 1.0f
                            zoomOffsetX = 0f
                            zoomOffsetY = 0f
                        }
                        isPinching = false
                    }

                    if (hasPassedSlop) {
                        if (isSwipingUpToCollapsePortrait) {
                            if (onPortraitCollapseEnd != null) {
                                onPortraitCollapseEnd.invoke(accumulatedDy)
                            } else if (accumulatedDy < -30f) {
                                onTogglePortraitExpanded?.invoke() ?: onBackClick?.invoke()
                            }
                            isSwipingUpToCollapsePortrait = false
                        }
                        if (isSwipingUpForLandscapeRelated) {
                            if (accumulatedDy < -30f) {
                                onOpenRelatedVideos?.invoke()
                            }
                            isSwipingUpForLandscapeRelated = false
                        }
                        if (isSwipingDownToMinimize) {
                            if (onSwipeDownEnd != null) {
                                onSwipeDownEnd.invoke(accumulatedDy)
                            } else {
                                onBackClick?.invoke()
                            }
                            isSwipingDownToMinimize = false
                        }
                        if (isDraggingHorizontally && slideSeekTargetMs != null) {
                            val targetMs = slideSeekTargetMs!!
                            val sign = if (slideSeekDeltaSecs >= 0) "+" else ""
                            GlobalPlayerManager.finishScrubSeek(targetMs)
                            seekNoticeText = "$sign${slideSeekDeltaSecs}s (${formatVideoTimestamp(targetMs)})"
                            slideSeekTargetMs = null
                        }
                        isDraggingSpeed = false
                        isDraggingHorizontally = false
                        isDraggingVertically = false
                        verticalGestureJob?.cancel()
                        verticalGestureJob = coroutineScope.launch {
                            delay(400)
                            activeVerticalGestureType = null
                        }
                    } else {
                        val upTime = System.currentTimeMillis()
                        val duration = upTime - startTime
                        if (duration < 400) {
                            val timeSinceLastTap = upTime - lastTapTimestamp
                            val tapDistSq = (startPos.x - lastTapPosition.x) * (startPos.x - lastTapPosition.x) + (startPos.y - lastTapPosition.y) * (startPos.y - lastTapPosition.y)
                            if (timeSinceLastTap < 350 && tapDistSq < touchSlop * touchSlop * 4) {
                                // DOUBLE TAP
                                lastTapTimestamp = 0L

                                if (zoomScale > 1.07f) {
                                    // Double tap while zoomed resets zoom cleanly to 1.0x (100% Fit)
                                    zoomScale = 1.0f
                                    zoomOffsetX = 0f
                                    zoomOffsetY = 0f
                                    gestureNoticeText = "🔍 100% (Fit)"
                                    gestureNoticeIcon = Icons.Default.ZoomOut
                                } else {
                                    val totalWidth = size.width
                                    val leftBoundary = totalWidth * 0.35f
                                    val rightBoundary = totalWidth * 0.65f
                                    val stepSecs = doubleTapSeekIntervalSecs

                                    if (startPos.x < leftBoundary) {
                                        val newSeconds = if (doubleTapSeekDirection == "LEFT") {
                                            doubleTapAccumulatedSeconds + stepSecs
                                        } else {
                                            stepSecs
                                        }
                                        doubleTapSeekDirection = "LEFT"
                                        doubleTapAccumulatedSeconds = newSeconds

                                        val seekMs = stepSecs * 1000L
                                        val targetPos = (exoPlayer.currentPosition - seekMs).coerceAtLeast(0L)
                                        GlobalPlayerManager.seekTo(targetPos)

                                        doubleTapSeekJob?.cancel()
                                        doubleTapSeekJob = coroutineScope.launch {
                                            delay(650)
                                            doubleTapSeekDirection = null
                                            doubleTapAccumulatedSeconds = 0
                                        }
                                    } else if (startPos.x > rightBoundary) {
                                        val newSeconds = if (doubleTapSeekDirection == "RIGHT") {
                                            doubleTapAccumulatedSeconds + stepSecs
                                        } else {
                                            stepSecs
                                        }
                                        doubleTapSeekDirection = "RIGHT"
                                        doubleTapAccumulatedSeconds = newSeconds

                                        val seekMs = stepSecs * 1000L
                                        val targetPos = exoPlayer.currentPosition + seekMs
                                        GlobalPlayerManager.seekTo(targetPos)

                                        doubleTapSeekJob?.cancel()
                                        doubleTapSeekJob = coroutineScope.launch {
                                            delay(650)
                                            doubleTapSeekDirection = null
                                            doubleTapAccumulatedSeconds = 0
                                        }
                                    } else {
                                        val isCurrentlyPlaying = GlobalPlayerManager.isPlaying.value
                                        if (isCurrentlyPlaying) {
                                            GlobalPlayerManager.pause()
                                            centerPlayPauseFeedback = false
                                        } else {
                                            GlobalPlayerManager.play()
                                            centerPlayPauseFeedback = true
                                        }
                                        centerPlayPauseJob?.cancel()
                                        centerPlayPauseJob = coroutineScope.launch {
                                            delay(600)
                                            centerPlayPauseFeedback = null
                                        }
                                    }
                                }
                            } else {
                                // SINGLE TAP -> Immediately toggle controls visibility
                                lastTapTimestamp = upTime
                                lastTapPosition = startPos
                                GlobalPlayerManager.toggleControlsVisibility()
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val currentPlayerContext = LocalContext.current
        val isBuffering by GlobalPlayerManager.isBuffering.collectAsState()
        val firstFrameRendered by GlobalPlayerManager.firstFrameRendered.collectAsState()
        val playerError by GlobalPlayerManager.playerError.collectAsState()

        val showLoadingIndicator = isBuffering || (!firstFrameRendered && playerError == null)
        val currentStream = streamData ?: activeStreamData?.takeIf { videoId == null || it.videoId == videoId }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = zoomScale,
                    scaleY = zoomScale,
                    translationX = zoomOffsetX,
                    translationY = zoomOffsetY
                )
        ) {
            val hostModifier = if (customAspectRatio != null) {
                Modifier
                    .fillMaxSize()
                    .aspectRatio(customAspectRatio!!)
                    .align(Alignment.Center)
            } else {
                Modifier.fillMaxSize()
            }
            val currentOption = streamOption ?: currentStream?.selectedStreamOption ?: currentStream?.availableStreamOptions?.firstOrNull()
            val isEmbedFormat = currentOption?.format.equals("embed", true) ||
                    (currentOption?.videoUrl?.contains("tubitv.com") == true && currentOption?.videoUrl?.contains(".m3u8") != true && currentOption?.videoUrl?.contains(".mp4") != true)

            if (isEmbedFormat) {
                val embedUrl = currentOption?.videoUrl ?: "https://tubitv.com/"
                val embedCandidate = remember(embedUrl) {
                    SourceCandidate(
                        id = "embed_${embedUrl.hashCode()}",
                        providerId = currentStream?.providerId ?: "tubitv",
                        providerName = currentOption?.sourceName ?: "Tubi TV Web Player",
                        serverName = "Tubi TV Web",
                        type = SourceStreamType.EMBED_WEBVIEW,
                        title = currentStream?.title ?: "Tubi TV Embed",
                        urlOrMagnet = embedUrl,
                        quality = currentOption?.qualityLabel ?: "HD 1080p",
                        headers = currentOption?.headers ?: mapOf(
                            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
                            "Referer" to "https://tubitv.com/",
                            "Origin" to "https://tubitv.com"
                        )
                    )
                }
                EmbedWebViewPlayer(
                    candidate = embedCandidate,
                    onClose = { GlobalPlayerManager.pause() },
                    modifier = hostModifier
                )
            } else {
                PersistentPlayerHost(
                    owner = "PLAYER",
                    useController = false,
                    resizeMode = if (customAspectRatio != null) AspectRatioFrameLayout.RESIZE_MODE_FILL else resizeModeState,
                    onFullscreenClick = {
                        toggleFullscreen(currentPlayerContext)
                    },
                    modifier = hostModifier
                )
            }

            // YouTube-style seamless thumbnail cover:
            // Displayed while buffering / before first frame renders so the player is NEVER a black box!
            val effectiveThumbnailUrl = currentStream?.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: previewItem?.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: (if (videoId != null && videoId.length == 11 && !videoId.startsWith("http")) "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" else null)

            val isPlayingCenter by GlobalPlayerManager.isPlaying.collectAsState()
            val shouldShowThumbnailCover = !firstFrameRendered && playerError == null
            val thumbnailAlpha by animateFloatAsState(
                targetValue = if (shouldShowThumbnailCover && !effectiveThumbnailUrl.isNullOrBlank()) 1f else 0f,
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                label = "youtube_thumbnail_crossfade"
            )

            if (thumbnailAlpha > 0f && !effectiveThumbnailUrl.isNullOrBlank()) {
                Box(
                    modifier = hostModifier
                        .graphicsLayer { alpha = thumbnailAlpha },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(currentPlayerContext)
                            .data(effectiveThumbnailUrl)
                            .crossfade(false)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .build(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Subtle scrim for perfect white spinner contrast against light thumbnails
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.20f))
                    )
                }
            }

            // Real-time video picture effects overlay (Brightness, Contrast, Saturation, AMOLED Deep Black, Night Shield)
            com.example.ui.player.effects.VideoEffectsOverlay(
                config = videoEffectsConfig,
                modifier = hostModifier
            )
        } // Video Surface Zoom Box closed here! Zoom scales only the video, never player controls!

            // YouTube Lightweight White Buffering Spinner Overlay
            if (showLoadingIndicator && playerError == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center),
                    contentAlignment = Alignment.Center
                ) {
                    YouTubeBufferingIndicator(
                        size = 38.dp,
                        strokeWidth = 2.8.dp
                    )
                }
            }

            // Error Overlay if playerError != null
            if (playerError != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                        .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Error",
                            tint = Color(0xFFFF5252),
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Playback Failed",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = playerError ?: "Unable to play stream",
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 11.sp,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 3
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                GlobalPlayerManager.prepareAndPlay(
                                    context = context,
                                    streamData = streamData ?: activeStreamData,
                                    streamOption = streamOption,
                                    hlsUrl = hlsUrl,
                                    captionOption = captionOption,
                                    initialPos = GlobalPlayerManager.currentPositionMs.value
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF))
                        ) {
                            Text("Retry Playback", color = Color.Black, fontWeight = FontWeight.Bold)
                        }

                        val availableOptions = (streamData ?: activeStreamData)?.availableStreamOptions ?: emptyList()
                        val webPlayerOpt = availableOptions.firstOrNull { it.format.equals("embed", true) || it.sourceName.contains("Embed", true) || it.videoUrl?.contains("/embed/") == true }
                        if (webPlayerOpt != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    onSelectStreamOption(webPlayerOpt)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFAD1457))
                            ) {
                                Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Play in Web Player", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Real-Time Subtitles & AI Live Captions Overlay
            SubtitleOverlay()

            val activeScrubPositionMs = seekbarScrubPositionMs ?: slideSeekTargetMs
            val isActivelyScrubbing = activeScrubPositionMs != null

            // Top Header (Title + Actions Toolbar) — cleanly fades out while scrubbing like YouTube
            AnimatedVisibility(
                visible = areControlsVisible && !isActivelyScrubbing,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(100)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.85f),
                                Color.Black.copy(alpha = 0.45f),
                                Color.Transparent
                            )
                        )
                    )
                    .padding(start = 10.dp, end = 12.dp, top = 8.dp, bottom = 16.dp)
            ) {
                val rawTitle = activeStreamData?.title?.takeIf { it.isNotBlank() }
                val currentDisplayTitle = if (!rawTitle.isNullOrBlank()) {
                    rawTitle
                } else {
                    val qLabel = streamOption?.qualityLabel
                    if (!qLabel.isNullOrBlank() && !qLabel.contains("http") && qLabel != "Direct Video Stream") {
                        qLabel
                    } else {
                        "Playing Video"
                    }
                }
                val currentUploader = activeStreamData?.channelName?.takeIf { it.isNotBlank() }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left-side minimize button (Clean YouTube style: no overlapping title text)
                    IconButton(
                        onClick = {
                            if (onBackClick != null) {
                                onBackClick.invoke()
                            } else {
                                (currentPlayerContext as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.onBackPressed()
                                    ?: (currentPlayerContext as? Activity)?.finish()
                            }
                        },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Minimize Player",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    // Right-side actions (ONLY Speed, Caption, Settings - clean YouTube style, no background circles)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Playback Speed Button
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    GlobalPlayerManager.showControls()
                                    showSpeedSubMenu = true
                                    showSettingsSheet = true
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = "Playback Speed",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = if (playbackSpeed == 1.0f) "1.0x" else "${playbackSpeed}x",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }

                        // Subtitles & AI Captions CC Button
                        val subMode by GlobalPlayerManager.subtitleMode.collectAsState()
                        IconButton(
                            onClick = {
                                GlobalPlayerManager.showControls()
                                showSubtitleSheet = true
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ClosedCaption,
                                contentDescription = "Subtitles & AI Live Captions",
                                tint = if (subMode != GlobalPlayerManager.SubtitleMode.OFF) Color(0xFF00E5FF) else Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        // YouTube Video Chapters Button
                        if (effectiveChapters.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    GlobalPlayerManager.showControls()
                                    showChaptersSheet = true
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ViewList,
                                    contentDescription = "Video Chapters",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }

                        // Settings Gear Icon
                        IconButton(
                            onClick = {
                                GlobalPlayerManager.showControls()
                                showSpeedSubMenu = false
                                showQualitySubMenu = false
                                showAudioTrackSubMenu = false
                                showAdditionalSettingsSubMenu = false
                                showSettingsSheet = true
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Player Settings",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }

            // YouTube-Style Center Controls (Previous, Play/Pause, Next) — fades out while scrubbing
            AnimatedVisibility(
                visible = areControlsVisible && !showLoadingIndicator && !isActivelyScrubbing,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(100)),
                modifier = Modifier.align(Alignment.Center)
            ) {
                val isCurrentlyPlayingCenter by GlobalPlayerManager.isPlaying.collectAsState()
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(44.dp)
                    ) {
                        // Previous Video / Rewind Button
                        IconButton(
                            onClick = {
                                GlobalPlayerManager.showControls()
                                if (onPreviousClick != null) {
                                    onPreviousClick.invoke()
                                } else {
                                    val curMs = GlobalPlayerManager.currentPositionMs.value
                                    GlobalPlayerManager.seekTo((curMs - 10000L).coerceAtLeast(0L))
                                }
                            },
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = "Previous Video",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }

                        // Center Big Play/Pause Button
                        IconButton(
                            onClick = {
                                GlobalPlayerManager.showControls()
                                if (isCurrentlyPlayingCenter) {
                                    GlobalPlayerManager.pause()
                                } else {
                                    GlobalPlayerManager.play()
                                }
                            },
                            modifier = Modifier.size(72.dp)
                        ) {
                            Icon(
                                imageVector = if (isCurrentlyPlayingCenter) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isCurrentlyPlayingCenter) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(54.dp)
                            )
                        }

                        // Next Video / Forward Button
                        IconButton(
                            onClick = {
                                GlobalPlayerManager.showControls()
                                if (onNextClick != null) {
                                    onNextClick.invoke()
                                } else {
                                    val curMs = GlobalPlayerManager.currentPositionMs.value
                                    GlobalPlayerManager.seekTo(curMs + 10000L)
                                }
                            },
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = "Next Video",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }


                }
            }

            // Bottom YouTube-Style Section (Duration & Quality ABOVE Progress Bar, Progress Bar perfectly anchored at bottom edge)
            val currentPosMs by GlobalPlayerManager.currentPositionMs.collectAsState()
            val totalDurMs by GlobalPlayerManager.durationMs.collectAsState()
            val bufferedPosMs by GlobalPlayerManager.bufferedPositionMs.collectAsState()
            val fallbackMetaDurMs = remember(previewItem?.durationSeconds, previewItem?.displayDuration) {
                val sec = previewItem?.durationSeconds ?: 0L
                if (sec > 0L) sec * 1000L
                else com.example.model.parseDurationToSeconds(previewItem?.displayDuration).takeIf { it > 0L }?.times(1000L) ?: 0L
            }
            val effectiveDurationMs = if (totalDurMs > 0L) totalDurMs else fallbackMetaDurMs
            LaunchedEffect(currentStream?.videoId, fallbackMetaDurMs) {
                if (fallbackMetaDurMs > 0L) {
                    GlobalPlayerManager.seedDurationIfUnknown(fallbackMetaDurMs)
                }
            }

            val candidateFrames = remember(currentStream, previewItem) {
                val direct = currentStream?.previewThumbnails?.takeIf { it.isNotEmpty() }
                    ?: previewItem?.previewThumbnails?.takeIf { it.isNotEmpty() }
                if (!direct.isNullOrEmpty()) {
                    direct
                } else if (previewItem != null) {
                    com.example.util.PreviewFrameResolver.resolvePreviewFrames(previewItem)
                } else if (currentStream != null) {
                    val dummy = com.example.model.VideoItem(
                        id = currentStream.videoId,
                        title = currentStream.title,
                        uploaderName = currentStream.channelName,
                        thumbnailUrl = currentStream.thumbnailUrl,
                        providerId = currentStream.providerId,
                        previewThumbnails = currentStream.previewThumbnails
                    )
                    com.example.util.PreviewFrameResolver.resolvePreviewFrames(dummy)
                } else emptyList()
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
            ) {
                // Background Gradient Scrim (stays gently active while scrubbing for high contrast)
                AnimatedVisibility(
                    visible = areControlsVisible || isActivelyScrubbing,
                    enter = fadeIn(androidx.compose.animation.core.tween(150)),
                    exit = fadeOut(androidx.compose.animation.core.tween(150)),
                    modifier = Modifier.matchParentSize()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.50f),
                                        Color.Black.copy(alpha = 0.92f)
                                    )
                                )
                            )
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // 1. YouTube Duration & Quality ROW (Cleanly fades out during active scrubbing)
                    AnimatedVisibility(
                        visible = areControlsVisible && !isActivelyScrubbing,
                        enter = fadeIn(androidx.compose.animation.core.tween(150)),
                        exit = fadeOut(androidx.compose.animation.core.tween(100)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 10.dp, bottom = 0.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Left: Current time / Total duration + Quality Chip + Chapter
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val genuineLiveProviders = listOf("stripchat", "chaturbate", "cam4", "cammodels", "bigo_live", "twitch_live")
                                val isLive = genuineLiveProviders.any { providerId?.lowercase() == it || providerId?.lowercase()?.contains(it) == true } && effectiveDurationMs <= 0L
                                if (isLive) {
                                    Box(
                                        modifier = Modifier
                                            .background(Color(0xFFE50914), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "LIVE",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Black
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "${formatVideoTimestamp(currentPosMs)} / ${formatVideoTimestamp(effectiveDurationMs)}",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                    )
                                }

                                // Quick Quality Chip on top of progress bar
                                val rawQLabel = streamOption?.qualityLabel?.takeIf { it.isNotBlank() && it != "Direct Video Stream" } ?: "Auto"
                                val qLabel = remember(rawQLabel) {
                                    formatCleanQualityLabel(rawQLabel).ifBlank { "Auto" }
                                }
                                Surface(
                                    onClick = {
                                        GlobalPlayerManager.showControls()
                                        showQualitySubMenu = true
                                        showSettingsSheet = true
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color.White.copy(alpha = 0.18f),
                                    border = androidx.compose.foundation.BorderStroke(0.5.dp, Color.White.copy(alpha = 0.24f)),
                                    contentColor = Color.White
                                ) {
                                    Text(
                                        text = qLabel,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }

                                // Current Chapter Name (if present)
                                val currentChapter = remember(currentPosMs, effectiveChapters) {
                                    effectiveChapters.lastOrNull { currentPosMs >= it.startTimeMs }
                                }
                                if (currentChapter != null) {
                                    Surface(
                                        onClick = {
                                            GlobalPlayerManager.showControls()
                                            showChaptersSheet = true
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color.White.copy(alpha = 0.16f),
                                        contentColor = Color.White
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "• ${currentChapter.title}",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 130.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            // Right: Aspect Ratio Button & Fullscreen Toggle Button
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                // Aspect Ratio Button (Tap to cycle, Long press for custom ratio sheet)
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .pointerInput(customAspectRatioLabel, resizeModeState) {
                                            detectTapGestures(
                                                onTap = {
                                                    GlobalPlayerManager.showControls()
                                                    val nextLabel: String
                                                    val nextRatio: Float?
                                                    val nextResizeMode: Int
                                                    when (customAspectRatioLabel) {
                                                        "Fit", "Default" -> {
                                                            nextLabel = "Crop (Zoom)"
                                                            nextRatio = null
                                                            nextResizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                                        }
                                                        "Crop (Zoom)", "Crop" -> {
                                                            nextLabel = "Stretch (Fill)"
                                                            nextRatio = null
                                                            nextResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                                                        }
                                                        "Stretch (Fill)", "Stretch" -> {
                                                            nextLabel = "16:9"
                                                            nextRatio = 16f / 9f
                                                            nextResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                                                        }
                                                        "16:9" -> {
                                                            nextLabel = "4:3"
                                                            nextRatio = 4f / 3f
                                                            nextResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                                                        }
                                                        "4:3" -> {
                                                            nextLabel = "21:9"
                                                            nextRatio = 21f / 9f
                                                            nextResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                                                        }
                                                        else -> {
                                                            nextLabel = "Fit"
                                                            nextRatio = null
                                                            nextResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                                        }
                                                    }
                                                    customAspectRatio = nextRatio
                                                    customAspectRatioLabel = nextLabel
                                                    resizeModeState = nextResizeMode
                                                    gestureNoticeText = "📐 Aspect: $nextLabel"
                                                    gestureNoticeIcon = Icons.Default.AspectRatio
                                                    Toast.makeText(context, "Aspect Ratio: $nextLabel", Toast.LENGTH_SHORT).show()
                                                },
                                                onLongPress = {
                                                    GlobalPlayerManager.showControls()
                                                    showAspectRatioSheet = true
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AspectRatio,
                                        contentDescription = "Aspect Ratio (Tap to cycle, Long press for custom)",
                                        tint = if (customAspectRatio != null || resizeModeState != AspectRatioFrameLayout.RESIZE_MODE_FIT) MaterialTheme.colorScheme.primary else Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                // Fullscreen Toggle Button (Clean YouTube style)
                                IconButton(
                                    onClick = {
                                        GlobalPlayerManager.showControls()
                                        if (isPortraitExpanded) {
                                            onTogglePortraitExpanded?.invoke() ?: onBackClick?.invoke()
                                        } else {
                                            toggleFullscreen(currentPlayerContext)
                                        }
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isLandscape || isPortraitExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                        contentDescription = "Toggle Fullscreen",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }

                    // 2. YouTube Precise Progress Bar (Stationary, anchored to bottom with 0 vertical movement)
                    if (!hidePlayerSeekbar) {
                        val activeSeekbarColor = remember(enableCustomColor, seekbarColorHex) {
                            if (enableCustomColor) com.example.util.SeekbarPreferences.parseHexColor(seekbarColorHex, Color(0xFFFFD400))
                            else Color(0xFFFFD400)
                        }
                        val accentSeekbarColor = remember(enableCustomColor, seekbarAccentColorHex) {
                            if (enableCustomColor) com.example.util.SeekbarPreferences.parseHexColor(seekbarAccentColorHex, Color(0xFFFF4081))
                            else Color(0xFFFF4081)
                        }

                        YouTubePreciseSeekBar(
                            currentPositionMs = currentPosMs,
                            durationMs = effectiveDurationMs,
                            bufferedPositionMs = bufferedPosMs,
                            isControlsVisible = areControlsVisible,
                            externalScrubPositionMs = slideSeekTargetMs,
                            segments = smartSkipSegments,
                            chapters = effectiveChapters,
                            heatmap = currentStream?.heatmap,
                            isLandscape = isLandscape,
                            previewFrames = candidateFrames,
                            fallbackThumbnailUrl = currentStream?.thumbnailUrl ?: previewItem?.thumbnailUrl,
                            storyboard = currentStream?.storyboard,
                            mediaUrl = streamOption?.videoUrl ?: streamOption?.videoStream?.url ?: currentStream?.selectedStreamOption?.videoUrl ?: currentStream?.videoUrl ?: hlsUrl,
                            mediaHeaders = streamOption?.headers ?: currentStream?.selectedStreamOption?.headers ?: emptyMap(),
                            activeColor = activeSeekbarColor,
                            accentColor = accentSeekbarColor,
                            thumbColor = activeSeekbarColor,
                            enableGradient = enableGradientProgress,
                            showHeatmap = showHeatmapGraph,
                            showChapters = showChapterMarkers,
                            isLargeSeekbar = enableFullscreenLargeSeekbar && (isLandscape || isPortraitExpanded),
                            enableTapToSeek = enableTapToSeek,
                            hapticsEnabled = seekHapticsEnabled,
                            loopStartMs = loopStartMs,
                            loopEndMs = loopEndMs,
                            onSlideUpForFineScrubbing = {
                                seekbarScrubPositionMs = null
                                showFineScrubbing = true
                            },
                            onSeekStarted = {
                                GlobalPlayerManager.showControls()
                                seekbarScrubPositionMs = currentPosMs
                                GlobalPlayerManager.seekScrubbing(currentPosMs)
                            },
                            onSeekScrubbing = { targetMs ->
                                seekbarScrubPositionMs = targetMs
                                GlobalPlayerManager.showControls()
                                GlobalPlayerManager.seekScrubbing(targetMs)
                            },
                            onSeekFinished = { targetMs ->
                                seekbarScrubPositionMs = null
                                GlobalPlayerManager.finishScrubSeek(targetMs)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            val resolvedPreviewMediaUrl = streamOption?.videoUrl ?: streamOption?.videoStream?.url ?: currentStream?.selectedStreamOption?.videoUrl ?: currentStream?.videoUrl ?: hlsUrl
            val resolvedPreviewHeaders = remember(streamOption, currentStream) {
                LinkedHashMap<String, String>().apply {
                    currentStream?.headers?.let { putAll(it) }
                    currentStream?.selectedStreamOption?.headers?.let { putAll(it) }
                    streamOption?.headers?.let { putAll(it) }
                }
            }
            val needsLiveScrubPreview = currentStream?.storyboard == null && candidateFrames.size <= 1 && !resolvedPreviewMediaUrl.isNullOrBlank()
            LaunchedEffect(needsLiveScrubPreview, resolvedPreviewMediaUrl, activeScrubPositionMs != null) {
                if (needsLiveScrubPreview && !resolvedPreviewMediaUrl.isNullOrBlank()) {
                    LiveScrubPreviewManager.prewarm(context, resolvedPreviewMediaUrl, resolvedPreviewHeaders)
                }
            }

            // Unified YouTube-Style Floating Scene Thumbnail Preview Overlay (full player height, zero squashing or overlap)
            YouTubeScrubPreviewOverlay(
                scrubPositionMs = activeScrubPositionMs,
                durationMs = effectiveDurationMs,
                isLandscape = isLandscape,
                storyboard = currentStream?.storyboard,
                previewFrames = candidateFrames,
                fallbackThumbnailUrl = currentStream?.thumbnailUrl ?: previewItem?.thumbnailUrl,
                mediaUrl = resolvedPreviewMediaUrl,
                mediaHeaders = resolvedPreviewHeaders,
                chapters = effectiveChapters,
                heatmap = currentStream?.heatmap,
                showHeatmap = showHeatmapGraph,
                swipeDeltaSecs = if (seekbarScrubPositionMs == null && slideSeekTargetMs != null) slideSeekDeltaSecs else null,
                modifier = Modifier.fillMaxSize()
            )

                // Playback Diagnostics ("Stats for Nerds") HUD Overlay
                val showDiagnostics by com.example.ui.player.metrics.PlaybackMetricsTracker.showDiagnosticsOverlay.collectAsState()
                if (showDiagnostics) {
                    com.example.ui.player.diagnostics.PlaybackDiagnosticsOverlay(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 12.dp, start = 12.dp),
                        onDismiss = {
                            com.example.ui.player.metrics.PlaybackMetricsTracker.setDiagnosticsOverlayVisible(false)
                        }
                    )
                }

        @Composable
        fun SettingsContentLayout(onClose: () -> Unit) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        showVideoEffectsSubMenu -> "Picture & Video Effects"
                        showQualitySubMenu -> "Video Quality"
                        showSpeedSubMenu -> "Playback Speed"
                        showAudioTrackSubMenu -> "Audio Track & Language"
                        showAdditionalSettingsSubMenu -> "Additional settings"
                        else -> "Settings"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showSpeedSubMenu || showQualitySubMenu || showAudioTrackSubMenu || showAdditionalSettingsSubMenu || showVideoEffectsSubMenu) {
                        TextButton(onClick = {
                            showSpeedSubMenu = false
                            showQualitySubMenu = false
                            showAudioTrackSubMenu = false
                            showAdditionalSettingsSubMenu = false
                            showVideoEffectsSubMenu = false
                        }) {
                            Text("Back", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    if (showQualitySubMenu) {
                        val cleanQualityList = remember(availableStreamOptions) {
                            val cleanMap = LinkedHashMap<String, PlayableStreamOption>()
                            availableStreamOptions.forEach { opt ->
                                val cleanLabel = formatCleanQualityLabel(opt.qualityLabel)
                                if (!cleanMap.containsKey(cleanLabel)) {
                                    cleanMap[cleanLabel] = opt
                                }
                            }
                            cleanMap.entries.sortedByDescending { entry ->
                                Regex("""\d+""").find(entry.key)?.value?.toIntOrNull() ?: 0
                            }
                        }

                        if (cleanQualityList.isEmpty()) {
                            Text(
                                text = "Auto (Default quality stream)",
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp)
                            )
                        } else {
                            cleanQualityList.forEach { entry ->
                                val cleanLabel = entry.key
                                val option = entry.value
                                val isSelected = (streamOption?.qualityLabel == option.qualityLabel ||
                                        streamOption?.videoUrl == option.videoUrl ||
                                        formatCleanQualityLabel(streamOption?.qualityLabel ?: "") == cleanLabel)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            onSelectStreamOption(option)
                                            Toast.makeText(context, "Quality set to $cleanLabel", Toast.LENGTH_SHORT).show()
                                            showQualitySubMenu = false
                                            showSettingsSheet = false
                                        }
                                        .padding(vertical = 14.dp, horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = cleanLabel,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    } else if (showVideoEffectsSubMenu) {
                        com.example.ui.player.effects.VideoEffectsContent(
                            effectsManager = videoEffectsManager,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (showSpeedSubMenu) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isMusicTrackDetected && playbackPrefs.disableSpeedForMusic.collectAsState().value) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "🎵 Music video detected — Automatically playing at 1.0× speed",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                            }

                            // YouTube-style Fine-Tuning Slider Card
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = {
                                                val newSpeed = (playbackSpeed - 0.05f).coerceAtLeast(0.25f)
                                                val rounded = Math.round(newSpeed * 100f) / 100f
                                                playbackSpeed = rounded
                                                GlobalPlayerManager.setPlaybackSpeed(rounded)
                                                playbackPrefs.setDefaultSpeed(rounded)
                                            },
                                            modifier = Modifier
                                                .size(38.dp)
                                                .background(MaterialTheme.colorScheme.surface, CircleShape)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Remove,
                                                contentDescription = "Decrease speed",
                                                tint = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }

                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = "${String.format("%.2f", playbackSpeed)}x",
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = if (Math.abs(playbackSpeed - 1.0f) < 0.03f) "Normal" else "Custom Speed",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        IconButton(
                                            onClick = {
                                                val newSpeed = (playbackSpeed + 0.05f).coerceAtMost(4.0f)
                                                val rounded = Math.round(newSpeed * 100f) / 100f
                                                playbackSpeed = rounded
                                                GlobalPlayerManager.setPlaybackSpeed(rounded)
                                                playbackPrefs.setDefaultSpeed(rounded)
                                            },
                                            modifier = Modifier
                                                .size(38.dp)
                                                .background(MaterialTheme.colorScheme.surface, CircleShape)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Add,
                                                contentDescription = "Increase speed",
                                                tint = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }

                                    // Smooth Slider
                                    Slider(
                                        value = playbackSpeed.coerceIn(0.25f, 3.0f),
                                        onValueChange = { newRaw ->
                                            val rounded = Math.round(newRaw * 20f) / 20f
                                            playbackSpeed = rounded
                                            GlobalPlayerManager.setPlaybackSpeed(rounded)
                                            playbackPrefs.setDefaultSpeed(rounded)
                                        },
                                        valueRange = 0.25f..3.0f,
                                        modifier = Modifier.fillMaxWidth().height(24.dp)
                                    )
                                }
                            }

                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                thickness = 0.5.dp,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )

                            // YouTube Standard Speed Preset Rows
                            val standardYtSpeeds = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                            standardYtSpeeds.forEach { speed ->
                                val isSelected = (Math.abs(playbackSpeed - speed) < 0.03f)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            playbackSpeed = speed
                                            GlobalPlayerManager.setPlaybackSpeed(speed)
                                            playbackPrefs.setDefaultSpeed(speed)
                                            showSpeedSubMenu = false
                                            showSettingsSheet = false
                                        }
                                        .padding(vertical = 12.dp, horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (speed == 1.0f) "Normal" else "${speed}x",
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 15.sp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    } else if (showAudioTrackSubMenu) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Detected Audio Streams & Dubs",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.Gray
                            )

                            if (audioTracks.isNotEmpty()) {
                                audioTracks.forEach { trackOpt ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                GlobalPlayerManager.selectAudioTrack(trackOpt)
                                                Toast.makeText(context, "Audio set to: ${trackOpt.label}", Toast.LENGTH_SHORT).show()
                                                showAudioTrackSubMenu = false
                                                showSettingsSheet = false
                                            }
                                            .padding(vertical = 12.dp, horizontal = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                text = trackOpt.label,
                                                fontWeight = if (trackOpt.isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (trackOpt.isSelected) MaterialTheme.colorScheme.primary else Color.White
                                            )
                                            if (trackOpt.channelInfo.isNotBlank()) {
                                                Text(
                                                    text = trackOpt.channelInfo,
                                                    fontSize = 11.sp,
                                                    color = Color.Gray
                                                )
                                            }
                                        }
                                        if (trackOpt.isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Selected",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            } else {
                                Surface(
                                    color = Color.White.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Standard Dual-Audio / Primary Audio Track",
                                        fontSize = 13.sp,
                                        color = Color.White,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }

                            HorizontalDivider(color = Color.Gray.copy(alpha = 0.3f), modifier = Modifier.padding(vertical = 4.dp))

                            Text(
                                text = "Force Preferred Audio Language",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.Gray
                            )

                            val langOptions = listOf(
                                "auto" to "Auto (Media Default)",
                                "jpn" to "Japanese (日本語 - Orig / Dub)",
                                "eng" to "English (English Dub)",
                                "hin" to "Hindi (हिंदी)",
                                "spa" to "Spanish (Español)",
                                "fre" to "French (Français)",
                                "ger" to "German (Deutsch)",
                                "chi" to "Chinese (中文)",
                                "kor" to "Korean (한국어)"
                            )

                            langOptions.forEach { (code, label) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            GlobalPlayerManager.setPreferredAudioLanguage(code)
                                            Toast.makeText(context, "Preferred audio language: $label", Toast.LENGTH_SHORT).show()
                                            showAudioTrackSubMenu = false
                                            showSettingsSheet = false
                                        }
                                        .padding(vertical = 12.dp, horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = label,
                                        fontWeight = FontWeight.Normal,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    } else if (showAdditionalSettingsSubMenu) {
                        // Additional Settings Sub-menu (Ambient Mode, Loop Video, etc.)
                        Column(
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.padding(vertical = 6.dp)
                        ) {
                            // 1. Ambient Mode Toggle
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .clickable {
                                        playbackPrefs.setAmbientModeEnabled(!isAmbientModeEnabled)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(if (isAmbientModeEnabled) Color(0xFFFF9800).copy(alpha = 0.2f) else Color.White.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.WbIncandescent,
                                            contentDescription = "Ambient mode",
                                            tint = if (isAmbientModeEnabled) Color(0xFFFFB74D) else Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "Ambient mode",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Subtly casts lighting effect matching video colors around the player",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.LightGray.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = isAmbientModeEnabled,
                                    onCheckedChange = {
                                        playbackPrefs.setAmbientModeEnabled(it)
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = Color(0xFFFF9800),
                                        uncheckedThumbColor = Color.LightGray,
                                        uncheckedTrackColor = Color.DarkGray
                                    )
                                )
                            }

                            // 2. Loop Video Toggle
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .clickable {
                                        GlobalPlayerManager.setLoopVideo(!isLoopVideoEnabled, context)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(if (isLoopVideoEnabled) Color(0xFF2196F3).copy(alpha = 0.2f) else Color.White.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Repeat,
                                            contentDescription = "Loop video",
                                            tint = if (isLoopVideoEnabled) Color(0xFF64B5F6) else Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "Loop video",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Continuously repeat playback of the current video",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.LightGray.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = isLoopVideoEnabled,
                                    onCheckedChange = {
                                        GlobalPlayerManager.setLoopVideo(it, context)
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = Color(0xFF2196F3),
                                        uncheckedThumbColor = Color.LightGray,
                                        uncheckedTrackColor = Color.DarkGray
                                    )
                                )
                            }

                            // 2b. Repeat Count Chips (Off / 1x / 2x / 3x / Infinite)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Repeat Count",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    val countBadge = when {
                                        loopCountTarget < 0 -> "Infinite"
                                        loopCountTarget > 0 -> "$loopCountRemaining/${loopCountTarget} left"
                                        else -> "Off"
                                    }
                                    Text(
                                        text = countBadge,
                                        fontSize = 11.sp,
                                        color = Color(0xFF64B5F6)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(0 to "Off", 1 to "1x", 2 to "2x", 3 to "3x", -1 to "∞").forEach { (cnt, label) ->
                                        val selected = loopCountTarget == cnt
                                        Surface(
                                            onClick = { GlobalPlayerManager.setLoopCountTarget(cnt) },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (selected) Color(0xFF2196F3) else Color.White.copy(alpha = 0.08f),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 6.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = label,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // 2c. A-B Scene Loop Bar
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val abStatus = when {
                                    loopStartMs != null && loopEndMs != null -> "${formatVideoTimestamp(loopStartMs!!)} ↔ ${formatVideoTimestamp(loopEndMs!!)}"
                                    loopStartMs != null -> "A: ${formatVideoTimestamp(loopStartMs!!)} (Set B)"
                                    else -> "Loop favorite scene"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "A-B Scene Loop",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = abStatus,
                                        fontSize = 11.sp,
                                        color = if (loopStartMs != null) Color(0xFF00E5FF) else Color.LightGray.copy(alpha = 0.7f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        onClick = { GlobalPlayerManager.setAbLoopStart() },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (loopStartMs != null) Color(0xFF00E5FF).copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(modifier = Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                            Text("Set A", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                    }
                                    Surface(
                                        onClick = { GlobalPlayerManager.setAbLoopEnd() },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (loopEndMs != null) Color(0xFF00E5FF).copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(modifier = Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                            Text("Set B", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                    }
                                    Surface(
                                        onClick = { GlobalPlayerManager.clearAbLoop() },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color.White.copy(alpha = 0.08f),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(modifier = Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                            Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.LightGray)
                                        }
                                    }
                                }
                            }

                            // 2d. Skip Silence Quick Toggle
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .clickable {
                                        playbackPrefs.setSkipSilenceEnabled(!skipSilenceEnabled)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Skip Silence",
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Automatically jump over quiet pauses cleanly",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.LightGray.copy(alpha = 0.8f)
                                    )
                                }
                                Switch(
                                    checked = skipSilenceEnabled,
                                    onCheckedChange = { playbackPrefs.setSkipSilenceEnabled(it) }
                                )
                            }

                            // 3. Battery Saver Quick Toggle
                            val batterySaverManager = remember(context) { com.example.util.BatterySaverManager.getInstance(context) }
                            val isBatterySaverActive by batterySaverManager.isPowerSaveActive.collectAsState()
                            val batterySaverManual by batterySaverManager.manualEnabled.collectAsState()
                            val batteryLevel by batterySaverManager.batteryLevel.collectAsState()

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .clickable {
                                        batterySaverManager.setManualEnabled(!batterySaverManual)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(if (isBatterySaverActive) Color(0xFF4CAF50).copy(alpha = 0.2f) else Color.White.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Bolt,
                                            contentDescription = "Battery Saver",
                                            tint = if (isBatterySaverActive) Color(0xFF81C784) else Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "Battery Saver Mode",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = if (isBatterySaverActive) "Active ($batteryLevel%) • Limiting GPU & network drain" else "Optimizes decoding, caps resolution & disables glow",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isBatterySaverActive) Color(0xFF81C784) else Color.LightGray.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = batterySaverManual,
                                    onCheckedChange = {
                                        batterySaverManager.setManualEnabled(it)
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = Color(0xFF4CAF50),
                                        uncheckedThumbColor = Color.LightGray,
                                        uncheckedTrackColor = Color.DarkGray
                                    )
                                )
                            }

                            // 4. Media Byte Cache & Data Saver Status
                            val cachedSizeBytes = remember { com.example.ui.player.cache.MediaCacheManager.getCacheSizeBytes(context) }
                            val cachedSizeMb = remember(cachedSizeBytes) { String.format("%.1f", cachedSizeBytes / (1024f * 1024f)) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF9C27B0).copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Storage,
                                            contentDescription = "Media Cache",
                                            tint = Color(0xFFBA68C8),
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "Media Byte Cache ($cachedSizeMb MB)",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Saves cellular data by serving replays & backward seeks locally",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.LightGray.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        com.example.ui.player.cache.MediaCacheManager.clearCache(context)
                                        Toast.makeText(context, "Media cache purged", Toast.LENGTH_SHORT).show()
                                    }
                                ) {
                                    Text("Clear", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    } else {
                        // Main Settings Items
                        // 0. Quality Selector
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showQualitySubMenu = true }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.HighQuality,
                                    contentDescription = "Quality",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Quality",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            val currentCleanQuality = streamOption?.qualityLabel?.let { formatCleanQualityLabel(it) } ?: "Auto"
                            Text(
                                text = currentCleanQuality,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 1. Playback Speed
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showSpeedSubMenu = true }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = "Playback Speed",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Playback Speed",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (playbackSpeed == 1.0f) "Normal" else "${playbackSpeed}x",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 1.5 Video Effects & Picture Tuning
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showVideoEffectsSubMenu = true }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = "Video Effects & Picture Tuning",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Video Effects & Picture Tuning",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = videoEffectsConfig.activePreset.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 2. Audio Track & Language Selection
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showAudioTrackSubMenu = true }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Language,
                                    contentDescription = "Audio Track & Language",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Audio Track & Language",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            val activeTrackLabel = audioTracks.find { it.isSelected }?.displayLanguage ?: "Auto"
                            Text(
                                text = activeTrackLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 3. Aspect Ratio Mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showSettingsSheet = false
                                    showAspectRatioSheet = true
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AspectRatio,
                                    contentDescription = "Aspect Ratio",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Aspect Ratio",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (customAspectRatio != null) customAspectRatioLabel else when (resizeModeState) {
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Crop"
                                    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"
                                    else -> "Fit"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 4. Subtitles & AI Live Captions
                        val currentSubMode by GlobalPlayerManager.subtitleMode.collectAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showSettingsSheet = false
                                    showSubtitleSheet = true
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ClosedCaption,
                                    contentDescription = "Subtitles",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Subtitles & AI Live Captions",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = when (currentSubMode) {
                                    GlobalPlayerManager.SubtitleMode.OFF -> "Off"
                                    GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER -> "External Subtitle"
                                    GlobalPlayerManager.SubtitleMode.BILIBILI_TRANSLATED -> "Bilibili Translated"
                                    GlobalPlayerManager.SubtitleMode.BILIBILI_ORIGINAL -> "Bilibili Original"
                                    GlobalPlayerManager.SubtitleMode.AI_LIVE_CAPTIONS -> "Whisper AI Live"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 6. Audio Enhancement
                        val audioEnhancementConfig by com.example.ui.player.audio.AudioEnhancementEngine.config.collectAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showSettingsSheet = false
                                    showAudioEnhancementSheet = true
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = "Audio Enhancement",
                                    tint = if (audioEnhancementConfig.isEnabled) Color(0xFFB388FF) else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Audio Enhancement",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (!audioEnhancementConfig.isEnabled) "Off"
                                else audioEnhancementConfig.selectedPreset.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (audioEnhancementConfig.isEnabled) Color(0xFFB388FF) else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (audioEnhancementConfig.isEnabled) FontWeight.Bold else FontWeight.Normal
                            )
                        }

                        // 6. Smart Skip / SponsorBlock
                        val smartSkipPrefs = remember(context) { com.example.smartskip.SmartSkipPreferences.getInstance(context) }
                        val isSmartSkipOn by smartSkipPrefs.isSmartSkipEnabled.collectAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showSettingsSheet = false
                                    showSponsorBlockSheet = true
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FastForward,
                                    contentDescription = "Smart Skip / SponsorBlock",
                                    tint = if (isSmartSkipOn) Color(0xFF00E676) else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Smart Skip / SponsorBlock",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (isSmartSkipOn) "Enabled (${smartSkipSegments.size} segments)" else "Off",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isSmartSkipOn) Color(0xFF00E676) else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (isSmartSkipOn) FontWeight.Bold else FontWeight.Normal
                            )
                        }

                        // 6.5 YouTube Video Chapters
                        if (effectiveChapters.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        showSettingsSheet = false
                                        showChaptersSheet = true
                                    }
                                    .padding(vertical = 14.dp, horizontal = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ViewList,
                                        contentDescription = "Chapters",
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Chapters",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = "${effectiveChapters.size} chapters",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        // 7. Additional Settings (Ambient Mode, Loop, etc.)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showAdditionalSettingsSubMenu = true
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = "Additional settings",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Additional settings",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "Ambient (${if (isAmbientModeEnabled) "On" else "Off"}) • Loop (${if (isLoopVideoEnabled) "On" else "Off"})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Normal
                            )
                        }

                        // Playback Diagnostics ("Stats for Nerds")
                        val showDiagnosticsState by com.example.ui.player.metrics.PlaybackMetricsTracker.showDiagnosticsOverlay.collectAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    com.example.ui.player.metrics.PlaybackMetricsTracker.toggleDiagnosticsOverlay()
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = "Playback Diagnostics",
                                    tint = if (showDiagnosticsState) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Playback Diagnostics (Stats for Nerds)",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (showDiagnosticsState) "Active" else "Off",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (showDiagnosticsState) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (showDiagnosticsState) FontWeight.Bold else FontWeight.Normal
                            )
                        }

                        // 9. Seekbar & Gestures Settings
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showSettingsSheet = false
                                    showSeekbarSettingsSheet = true
                                }
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LinearScale,
                                    contentDescription = "Seekbar & Gestures",
                                    tint = if (enableCustomColor) com.example.util.SeekbarPreferences.parseHexColor(seekbarColorHex, Color(0xFFFFD400)) else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Seekbar & Gestures",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (enableCustomColor) "Customized" else "Default",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
        }

        // YouTube Style Settings: Modal Bottom Sheet (Portrait) or Slide-in Side Drawer (Landscape)
        if (showSettingsSheet) {
            val isLandscapeSettings = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val dismissSettingsAction: () -> Unit = {
                showSettingsSheet = false
                showSpeedSubMenu = false
                showQualitySubMenu = false
                showAudioTrackSubMenu = false
                showAdditionalSettingsSubMenu = false
                showVideoEffectsSubMenu = false
            }

            if (isLandscapeSettings) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable(onClick = dismissSettingsAction)
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(360.dp)
                            .align(Alignment.CenterEnd)
                            .clickable(enabled = false) {},
                        color = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp),
                        tonalElevation = 8.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(start = 20.dp, end = 20.dp, bottom = 32.dp, top = 16.dp)
                        ) {
                            SettingsContentLayout(onClose = dismissSettingsAction)
                        }
                    }
                }
            } else {
                ModalBottomSheet(
                    onDismissRequest = dismissSettingsAction,
                    containerColor = Color.Black,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 20.dp, end = 20.dp, bottom = 32.dp, top = 8.dp)
                    ) {
                        SettingsContentLayout(onClose = dismissSettingsAction)
                    }
                }
            }
        }

        if (showAspectRatioSheet) {
            AspectRatioSettingsSheet(
                currentCustomRatio = customAspectRatio,
                currentRatioLabel = customAspectRatioLabel,
                customRatiosList = customRatiosList,
                onSelectRatio = { ratio, label ->
                    customAspectRatio = ratio
                    customAspectRatioLabel = label
                    if (ratio == null) {
                        resizeModeState = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    } else {
                        resizeModeState = AspectRatioFrameLayout.RESIZE_MODE_FILL
                    }
                    Toast.makeText(context, "Aspect Ratio set to $label", Toast.LENGTH_SHORT).show()
                },
                onAddCustomRatio = { newRatio ->
                    if (!customRatiosList.contains(newRatio)) {
                        customRatiosList = customRatiosList + newRatio
                    }
                },
                onRemoveCustomRatio = { ratioToRemove ->
                    customRatiosList = customRatiosList - ratioToRemove
                    if (customAspectRatioLabel == ratioToRemove) {
                        customAspectRatio = null
                        customAspectRatioLabel = "Default"
                        resizeModeState = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
                onDismiss = { showAspectRatioSheet = false }
            )
        }

        // Dedicated YouTube Chapters Sheet
        if (showChaptersSheet && effectiveChapters.isNotEmpty()) {
            val currentPosMsForSheet by GlobalPlayerManager.currentPositionMs.collectAsState()
            val totalDurMsForSheet by GlobalPlayerManager.durationMs.collectAsState()

            com.example.ui.components.YouTubeChaptersSheet(
                chapters = effectiveChapters,
                currentPositionMs = currentPosMsForSheet,
                videoDurationMs = totalDurMsForSheet,
                videoThumbnailUrl = streamData?.thumbnailUrl ?: activeStreamData?.thumbnailUrl,
                videoTitle = streamData?.title ?: activeStreamData?.title ?: "",
                onSeekTo = { targetMs ->
                    GlobalPlayerManager.seekTo(targetMs)
                    showChaptersSheet = false
                },
                onDismiss = { showChaptersSheet = false }
            )
        }

        if (showSubtitleSheet) {
            SubtitleSettingsSheet(
                availableCaptions = streamData?.captionOptions ?: emptyList(),
                selectedCaption = captionOption,
                onSelectCaption = { caption ->
                    GlobalPlayerManager.selectCaptionOption(caption, context)
                    onSelectCaptionOption(caption)
                },
                onDismiss = { showSubtitleSheet = false }
            )
        }

        if (showAudioEnhancementSheet) {
            com.example.ui.player.audio.AudioEnhancementSheet(
                onDismissRequest = { showAudioEnhancementSheet = false }
            )
        }

        if (showSponsorBlockSheet) {
            ModalBottomSheet(
                onDismissRequest = { showSponsorBlockSheet = false },
                containerColor = MaterialTheme.colorScheme.background,
                dragHandle = { BottomSheetDefaults.DragHandle() }
            ) {
                com.example.smartskip.SponsorBlockSettingsScreen(
                    onBackClick = { showSponsorBlockSheet = false },
                    modifier = Modifier.fillMaxHeight(0.9f)
                )
            }
        }

        // YouTube Fine Scrubbing Filmstrip Overlay
        val fineScrubRawDur by GlobalPlayerManager.durationMs.collectAsState()
        val fineScrubFallbackDur = remember(previewItem?.durationSeconds, previewItem?.displayDuration) {
            val sec = previewItem?.durationSeconds ?: 0L
            if (sec > 0L) sec * 1000L
            else com.example.model.parseDurationToSeconds(previewItem?.displayDuration).takeIf { it > 0L }?.times(1000L) ?: 0L
        }
        FineScrubbingOverlay(
            isVisible = showFineScrubbing,
            currentPositionMs = GlobalPlayerManager.currentPositionMs.collectAsState().value,
            durationMs = if (fineScrubRawDur > 0L) fineScrubRawDur else fineScrubFallbackDur,
            streamData = streamData ?: activeStreamData,
            previewItem = previewItem,
            onScrubPositionChange = { targetMs -> GlobalPlayerManager.seekScrubbing(targetMs) },
            onConfirmSeek = { targetMs ->
                showFineScrubbing = false
                GlobalPlayerManager.finishScrubSeek(targetMs)
            },
            onCancel = {
                showFineScrubbing = false
                GlobalPlayerManager.finishScrubSeek(GlobalPlayerManager.currentPositionMs.value)
            }
        )

        // Smart Skip Floating Prompt (Manual 'Show button' mode)
        AnimatedVisibility(
            visible = currentPromptSegment != null,
            enter = fadeIn() + androidx.compose.animation.slideInVertically { it / 2 },
            exit = fadeOut() + androidx.compose.animation.slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 72.dp)
        ) {
            currentPromptSegment?.let { segment ->
                Surface(
                    onClick = {
                        com.example.smartskip.SmartSkipPlayerEngine.performManualSkip(context)
                    },
                    shape = RoundedCornerShape(24.dp),
                    color = Color.Black.copy(alpha = 0.88f),
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, segment.category.color),
                    shadowElevation = 8.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(segment.category.color)
                        )
                        Text(
                            text = "Skip ${segment.category.shortName}",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Icon(
                            imageVector = Icons.Default.FastForward,
                            contentDescription = "Skip",
                            tint = segment.category.color,
                            modifier = Modifier.size(18.dp)
                        )
                        IconButton(
                            onClick = { com.example.smartskip.SmartSkipPlayerEngine.dismissPrompt() },
                            modifier = Modifier.size(20.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss",
                                tint = Color.White.copy(alpha = 0.6f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }

        // Netflix-style Next Episode Autoplay Capsule with Fluid Progress Bar (Only for series/episodes)
        if (nextEpisodeData != null) {
            val curPosMsForNextEp by GlobalPlayerManager.currentPositionMs.collectAsState()
            val totalDurMsForNextEp by GlobalPlayerManager.durationMs.collectAsState()
            val isPlayingForNextEp by GlobalPlayerManager.isPlaying.collectAsState()

            NextEpisodeOverlay(
                nextEpisode = nextEpisodeData,
                currentPositionMs = curPosMsForNextEp,
                durationMs = totalDurMsForNextEp,
                isPlaying = isPlayingForNextEp,
                isLandscape = isLandscape,
                onPlayNext = {
                    onPlayNextEpisode?.invoke() ?: onNextClick?.invoke()
                },
                onDismiss = { /* user dismissed countdown */ },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = if (isLandscape) 24.dp else 12.dp,
                        bottom = if (areControlsVisible) 76.dp else if (isLandscape) 24.dp else 16.dp
                    )
            )
        }

        // Smart Skip Notification Toast (e.g. 'Skipped: Sponsor / Intro / Recap')
        AnimatedVisibility(
            visible = skipNotificationText != null,
            enter = fadeIn() + androidx.compose.animation.slideInVertically { -it / 2 },
            exit = fadeOut() + androidx.compose.animation.slideOutVertically { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 56.dp)
        ) {
            val catColor = skipNotificationCategory?.color ?: MaterialTheme.colorScheme.primary
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.88f),
                border = androidx.compose.foundation.BorderStroke(1.dp, catColor.copy(alpha = 0.7f)),
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(catColor)
                    )
                    Text(
                        text = skipNotificationText ?: "",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Icon(
                        imageVector = Icons.Default.FastForward,
                        contentDescription = null,
                        tint = catColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Skip Animation Visual Pulse Effect
        AnimatedVisibility(
            visible = isSkipAnimating,
            enter = fadeIn(androidx.compose.animation.core.tween(100)),
            exit = fadeOut(androidx.compose.animation.core.tween(250)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(3.dp, (skipNotificationCategory?.color ?: Color(0xFF00E676)).copy(alpha = 0.6f))
            )
        }

        // Clean Double-Tap Left (Rewind) Indicator
        AnimatedVisibility(
            visible = doubleTapSeekDirection == "LEFT",
            enter = fadeIn(tween(80)) + scaleIn(initialScale = 0.8f, animationSpec = tween(120)),
            exit = fadeOut(tween(200)) + scaleOut(targetScale = 1.06f, animationSpec = tween(200)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = if (isLandscape) 48.dp else 24.dp)
        ) {
            Box(
                modifier = Modifier.size(68.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((-3).dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .size(16.dp)
                                .graphicsLayer(scaleX = -1f)
                        )
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier
                                .size(13.dp)
                                .graphicsLayer(scaleX = -1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${doubleTapAccumulatedSeconds}s",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        letterSpacing = 0.4.sp
                    )
                }
            }
        }

        // Clean Double-Tap Right (Forward) Indicator
        AnimatedVisibility(
            visible = doubleTapSeekDirection == "RIGHT",
            enter = fadeIn(tween(80)) + scaleIn(initialScale = 0.8f, animationSpec = tween(120)),
            exit = fadeOut(tween(200)) + scaleOut(targetScale = 1.06f, animationSpec = tween(200)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = if (isLandscape) 48.dp else 24.dp)
        ) {
            Box(
                modifier = Modifier.size(68.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((-3).dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(13.dp)
                        )
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${doubleTapAccumulatedSeconds}s",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        letterSpacing = 0.4.sp
                    )
                }
            }
        }

        // Clean Center Double-Tap Play / Pause Indicator
        AnimatedVisibility(
            visible = centerPlayPauseFeedback != null,
            enter = fadeIn(tween(80)) + scaleIn(initialScale = 0.75f, animationSpec = tween(120)),
            exit = fadeOut(tween(220)) + scaleOut(targetScale = 1.20f, animationSpec = tween(220)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier.size(64.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (centerPlayPauseFeedback == true) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = if (centerPlayPauseFeedback == true) "Play" else "Pause",
                    tint = Color.White,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        // YouTube-Style Vertical Gesture HUD (Brightness on left, Volume on right)
        AnimatedVisibility(
            visible = activeVerticalGestureType != null,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(300)),
            modifier = Modifier
                .align(if (activeVerticalGestureType == "BRIGHTNESS") Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = if (isLandscape) 48.dp else 24.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(52.dp)
                    .height(160.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Color.Black.copy(alpha = 0.70f))
                    .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(26.dp))
                    .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxHeight()
                ) {
                    Icon(
                        imageVector = if (activeVerticalGestureType == "BRIGHTNESS") {
                            if (isAutoBrightness) Icons.Default.BrightnessAuto
                            else if (verticalGestureValue < 0.33f) Icons.Default.BrightnessLow
                            else if (verticalGestureValue < 0.66f) Icons.Default.BrightnessMedium
                            else Icons.Default.BrightnessHigh
                        } else if (verticalGestureValue == 0f) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        contentDescription = null,
                        tint = if (activeVerticalGestureType == "BRIGHTNESS" && isAutoBrightness) Color(0xFF64B5F6) else Color.White,
                        modifier = Modifier.size(22.dp)
                    )

                    Box(
                        modifier = Modifier
                            .width(6.dp)
                            .weight(1f)
                            .padding(vertical = 8.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.White.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(
                                    if (activeVerticalGestureType == "BRIGHTNESS" && isAutoBrightness) {
                                        getSystemBrightness(context).coerceIn(0.15f, 1f)
                                    } else {
                                        verticalGestureValue.coerceIn(0f, 1f)
                                    }
                                )
                                .clip(RoundedCornerShape(3.dp))
                                .background(
                                    if (activeVerticalGestureType == "BRIGHTNESS" && isAutoBrightness) Color(0xFF64B5F6) else Color.White
                                )
                        )
                    }

                    Text(
                        text = if (activeVerticalGestureType == "BRIGHTNESS" && isAutoBrightness) "Auto" else "${(verticalGestureValue * 100).toInt()}%",
                        color = if (activeVerticalGestureType == "BRIGHTNESS" && isAutoBrightness) Color(0xFF64B5F6) else Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (activeVerticalGestureType == "BRIGHTNESS" && isAutoBrightness) 10.sp else 11.sp
                    )
                }
            }
        }

        // Gesture & Seek Overlay Notice (for scrub)
        val activeNoticeText = seekNoticeText
        AnimatedVisibility(
            visible = activeNoticeText != null,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = activeNoticeText ?: "",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
        }

        // Slide-to-seek preview is now unified inside YouTubeScrubPreviewOverlay above the seekbar.

        // Top Playback Speed Gesture Floating HUD Pill
        AnimatedVisibility(
            visible = isDraggingSpeed || (gestureNoticeText != null && gestureNoticeIcon == Icons.Default.Speed),
            enter = fadeIn(tween(100)) + scaleIn(initialScale = 0.9f),
            exit = fadeOut(tween(250)) + scaleOut(targetScale = 0.9f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (isLandscape) 28.dp else 16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFA141414),
                border = BorderStroke(1.dp, Color(0xFFFFD400).copy(alpha = 0.6f)),
                shadowElevation = 10.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = "Playback Speed",
                        tint = Color(0xFFFFD400),
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "${String.format(java.util.Locale.US, "%.2f", speedGestureValue)}x",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (isDraggingSpeed) "• Swipe to adjust" else "Speed set",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Seekbar & Gesture Settings Dialog
        if (showSeekbarSettingsSheet) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showSeekbarSettingsSheet = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                com.example.ui.screens.SeekbarSettingsScreen(
                    onBackClick = { showSeekbarSettingsSheet = false }
                )
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

private fun toggleFullscreen(context: Context) {
    val activity = context.findActivity() ?: return
    val currentOrientation = activity.requestedOrientation
    val configOrientation = activity.resources.configuration.orientation
    val isLandscape = configOrientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE ||
            currentOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            currentOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            currentOrientation == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE

    val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)

    if (isLandscape) {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        controller.show(WindowInsetsCompat.Type.systemBars())
        activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
    } else {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
    }
}

@Composable
fun YouTubeBufferingIndicator(
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 40.dp,
    strokeWidth: androidx.compose.ui.unit.Dp = 2.8.dp
) {
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(size),
            color = Color.White.copy(alpha = 0.95f),
            trackColor = Color.White.copy(alpha = 0.20f),
            strokeWidth = strokeWidth,
            strokeCap = StrokeCap.Round
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AspectRatioSettingsSheet(
    currentCustomRatio: Float?,
    currentRatioLabel: String,
    customRatiosList: List<String>,
    onSelectRatio: (Float?, String) -> Unit,
    onAddCustomRatio: (String) -> Unit,
    onRemoveCustomRatio: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var widthInput by remember { mutableStateOf("") }
    var heightInput by remember { mutableStateOf("") }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val presetRatios = remember {
        listOf(
            "Default" to null,
            "4:3" to (4f / 3f),
            "16:9" to (16f / 9f),
            "16:10" to (16f / 10f),
            "21:9" to (21f / 9f),
            "32:9" to (32f / 9f),
            "1:1" to (1f / 1f),
            "2.35:1" to 2.35f,
            "2.39:1" to 2.39f
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp, top = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Aspect Ratio",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Presets
            Text(
                text = "Presets",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                presetRatios.forEach { (label, ratio) ->
                    val isSelected = (currentRatioLabel == label)
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            onSelectRatio(ratio, label)
                        },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Custom Ratios List
            if (customRatiosList.isNotEmpty()) {
                Text(
                    text = "Custom",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    customRatiosList.forEach { ratioStr ->
                        val isSelected = (currentRatioLabel == ratioStr)
                        val parts = ratioStr.split(":")
                        val ratioValue = if (parts.size == 2) {
                            val w = parts[0].toFloatOrNull() ?: 16f
                            val h = parts[1].toFloatOrNull() ?: 9f
                            if (h > 0) w / h else 16f / 9f
                        } else null

                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (ratioValue != null) {
                                    onSelectRatio(ratioValue, ratioStr)
                                }
                            },
                            label = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(ratioStr)
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove",
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clickable { onRemoveCustomRatio(ratioStr) }
                                    )
                                }
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }

            // Add Custom Ratio
            Text(
                text = "Add Custom Ratio (e.g. 16:9)",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = widthInput,
                    onValueChange = { widthInput = it.filter { char -> char.isDigit() } },
                    placeholder = { Text("Width") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                Text(
                    text = ":",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                OutlinedTextField(
                    value = heightInput,
                    onValueChange = { heightInput = it.filter { char -> char.isDigit() } },
                    placeholder = { Text("Height") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                IconButton(
                    onClick = {
                        val w = widthInput.toIntOrNull()
                        val h = heightInput.toIntOrNull()
                        if (w != null && h != null && w > 0 && h > 0) {
                            val newRatioStr = "$w:$h"
                            val calcRatio = w.toFloat() / h.toFloat()
                            onAddCustomRatio(newRatioStr)
                            onSelectRatio(calcRatio, newRatioStr)
                            widthInput = ""
                            heightInput = ""
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add Ratio",
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}

private fun getSystemBrightness(context: Context): Float {
    return try {
        val cr = context.contentResolver
        val brightnessInt = android.provider.Settings.System.getInt(
            cr,
            android.provider.Settings.System.SCREEN_BRIGHTNESS
        )
        (brightnessInt / 255f).coerceIn(0.01f, 1.0f)
    } catch (e: Exception) {
        0.5f
    }
}
