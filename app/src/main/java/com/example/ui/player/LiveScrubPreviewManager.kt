package com.example.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.example.ui.player.core.MediaSourceFactoryHelper
import com.example.util.StoryboardPreviewHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Universal Hardware-Accelerated Media3 Scrub Preview Engine.
 *
 * Provides real, time-synced video frame previews while scrubbing on the seekbar
 * for ALL video sources — including HLS streams (`.m3u8`, SEXTB `playlist.txt`, `/index.txt`),
 * DASH (`.mpd`), and progressive MP4/MKV streams requiring custom Referer/Origin/Cookie headers
 * where Android's `MediaMetadataRetriever` fails.
 *
 * Uses a single lightweight, muted, audio-disabled, low-resolution `ExoPlayer` instance
 * with `SeekParameters.CLOSEST_SYNC` and captures decoded frames into `StoryboardPreviewHelper`
 * LRU cache for instant 0ms re-scrubbing.
 */
@OptIn(UnstableApi::class)
object LiveScrubPreviewManager {

    private const val TAG = "LiveScrubPreview"
    private const val BUCKET_DURATION_MS = 1_500L
    private const val SEEK_DEBOUNCE_MS = 65L
    private const val IDLE_RELEASE_TIMEOUT_MS = 25_000L
    private const val CAPTURE_WIDTH = 256
    private const val CAPTURE_HEIGHT = 144

    private val mainHandler = Handler(Looper.getMainLooper())

    private var previewPlayer: ExoPlayer? = null
    private var activeMediaUrl: String? = null
    private var activeHeaders: Map<String, String> = emptyMap()
    private var attachedTextureView: TextureView? = null
    private var targetPositionMs: Long = -1L
    private var lastDispatchedSeekMs: Long = -1L
    private var lastSeekDispatchTimeMs: Long = 0L
    private var seekCaptureSequence: Long = 0L

    private val _hasRenderedFrame = MutableStateFlow(false)
    val hasRenderedFrame: StateFlow<Boolean> = _hasRenderedFrame.asStateFlow()

    private val _frameCacheGeneration = MutableStateFlow(0L)
    val frameCacheGeneration: StateFlow<Long> = _frameCacheGeneration.asStateFlow()

    private val debouncedSeekRunnable = Runnable {
        performPendingSeekOnMain()
    }

    private val idleReleaseRunnable = Runnable {
        releasePlayerOnMain()
    }

    /**
     * Pre-warms the preview player for the current stream so the manifest/header is already parsed
     * before the user starts dragging the seekbar.
     */
    fun prewarm(
        context: Context,
        mediaUrl: String?,
        mediaHeaders: Map<String, String> = emptyMap()
    ) {
        if (mediaUrl.isNullOrBlank()) return
        val appContext = context.applicationContext
        runOnMain {
            cancelIdleRelease()
            ensurePlayerPreparedOnMain(appContext, mediaUrl, mediaHeaders)
            scheduleIdleRelease()
        }
    }

    /**
     * Requests the preview player to seek to [positionMs] for [mediaUrl].
     */
    fun requestPreviewAt(
        context: Context,
        mediaUrl: String?,
        mediaHeaders: Map<String, String>,
        positionMs: Long
    ) {
        if (mediaUrl.isNullOrBlank() || positionMs < 0L) return
        val appContext = context.applicationContext
        runOnMain {
            cancelIdleRelease()
            ensurePlayerPreparedOnMain(appContext, mediaUrl, mediaHeaders)
            val safeTarget = positionMs.coerceAtLeast(0L)
            targetPositionMs = safeTarget

            val now = System.currentTimeMillis()
            val timeSinceLast = now - lastSeekDispatchTimeMs
            if (abs(safeTarget - lastDispatchedSeekMs) < 350L) {
                return@runOnMain
            }

            mainHandler.removeCallbacks(debouncedSeekRunnable)
            if (timeSinceLast >= SEEK_DEBOUNCE_MS || lastDispatchedSeekMs < 0L) {
                performPendingSeekOnMain()
            } else {
                mainHandler.postDelayed(debouncedSeekRunnable, SEEK_DEBOUNCE_MS - timeSinceLast)
            }
        }
    }

    /**
     * Binds a [TextureView] to display live hardware-decoded scrub frames and capture bitmaps into cache.
     */
    fun attachTextureView(
        textureView: TextureView,
        context: Context,
        mediaUrl: String?,
        mediaHeaders: Map<String, String>
    ) {
        if (mediaUrl.isNullOrBlank()) return
        val appContext = context.applicationContext
        runOnMain {
            cancelIdleRelease()
            val player = ensurePlayerPreparedOnMain(appContext, mediaUrl, mediaHeaders) ?: return@runOnMain
            if (attachedTextureView !== textureView) {
                attachedTextureView?.let { oldView ->
                    try {
                        player.clearVideoTextureView(oldView)
                    } catch (_: Throwable) {}
                }
                attachedTextureView = textureView
                try {
                    installSurfaceCaptureListener(textureView)
                    player.setVideoTextureView(textureView)
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed setting preview TextureView: ${e.message}")
                }
            }
            if (targetPositionMs >= 0L) {
                performPendingSeekOnMain()
            }
        }
    }

    /**
     * Detaches [textureView] when the scrub preview overlay hides, keeping the player warm briefly.
     */
    fun detachTextureView(textureView: TextureView) {
        runOnMain {
            if (attachedTextureView === textureView) {
                try {
                    previewPlayer?.clearVideoTextureView(textureView)
                } catch (_: Throwable) {}
                attachedTextureView = null
            }
            scheduleIdleRelease()
        }
    }

    /**
     * Immediately releases the preview player.
     */
    fun release() {
        runOnMain {
            releasePlayerOnMain()
        }
    }

    private fun ensurePlayerPreparedOnMain(
        appContext: Context,
        mediaUrl: String,
        mediaHeaders: Map<String, String>
    ): ExoPlayer? {
        val cleanUrl = mediaUrl.trim()
        if (cleanUrl.isBlank() || cleanUrl.startsWith("rtmp", ignoreCase = true)) return null

        var player = previewPlayer
        if (player == null) {
            player = createPreviewExoPlayer(appContext)
            previewPlayer = player
        }

        if (activeMediaUrl != cleanUrl) {
            activeMediaUrl = cleanUrl
            activeHeaders = mediaHeaders
            targetPositionMs = -1L
            lastDispatchedSeekMs = -1L
            _hasRenderedFrame.value = false

            try {
                val mediaSource = buildPreviewMediaSource(appContext, cleanUrl, mediaHeaders)
                player.setMediaSource(mediaSource)
                player.playWhenReady = false
                player.prepare()
            } catch (e: Throwable) {
                Log.w(TAG, "Failed preparing preview MediaSource for $cleanUrl: ${e.message}")
                return null
            }
        }
        return player
    }

    private fun performPendingSeekOnMain() {
        val player = previewPlayer ?: return
        val target = targetPositionMs
        if (target < 0L) return

        lastSeekDispatchTimeMs = System.currentTimeMillis()
        lastDispatchedSeekMs = target
        try {
            val dur = player.duration
            val clamped = if (dur > 0L && dur != C.TIME_UNSET) {
                target.coerceIn(0L, (dur - 250L).coerceAtLeast(0L))
            } else {
                target.coerceAtLeast(0L)
            }
            player.seekTo(clamped)
            if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
            }
            val token = ++seekCaptureSequence
            mainHandler.postDelayed({
                if (token == seekCaptureSequence) captureCurrentTextureBitmapOnMain()
            }, 90L)
            mainHandler.postDelayed({
                if (token == seekCaptureSequence) captureCurrentTextureBitmapOnMain()
            }, 220L)
        } catch (e: Throwable) {
            Log.w(TAG, "Preview seek error: ${e.message}")
        }
    }

    private fun createPreviewExoPlayer(appContext: Context): ExoPlayer {
        val trackSelector = DefaultTrackSelector(appContext).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(854, 480)
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .setForceLowestBitrate(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            )
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1_000,
                /* maxBufferMs = */ 2_500,
                /* bufferForPlaybackMs = */ 100,
                /* bufferForPlaybackAfterRebufferMs = */ 100
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
            .apply {
                volume = 0f
                playWhenReady = false
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        _hasRenderedFrame.value = true
                        captureCurrentTextureBitmapOnMain()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            _hasRenderedFrame.value = true
                            mainHandler.postDelayed({ captureCurrentTextureBitmapOnMain() }, 35L)
                            mainHandler.postDelayed({ captureCurrentTextureBitmapOnMain() }, 120L)
                        }
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            mainHandler.postDelayed({ captureCurrentTextureBitmapOnMain() }, 60L)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "Preview player note: ${error.errorCodeName} - ${error.message}")
                    }
                })
            }
    }

    private fun buildPreviewMediaSource(
        appContext: Context,
        mediaUrl: String,
        mediaHeaders: Map<String, String>
    ): MediaSource {
        // If this URL belongs to the currently active stream in GlobalPlayerManager, reuse its full StreamData + headers
        val activeStream = GlobalPlayerManager.activeStreamData.value
        val activeOption = activeStream?.selectedStreamOption
        val mergedHeaders = LinkedHashMap<String, String>().apply {
            activeStream?.headers?.let { putAll(it) }
            activeOption?.headers?.let { putAll(it) }
            putAll(mediaHeaders)
        }

        val lowerUrl = mediaUrl.lowercase()
        val formatLower = activeOption?.format?.lowercase() ?: ""
        val isHls = lowerUrl.contains(".m3u8") ||
            lowerUrl.contains("playlist.txt") ||
            lowerUrl.contains("/index.txt") ||
            lowerUrl.contains("format=m3u8") ||
            formatLower == "hls" ||
            formatLower == "m3u8"
        val isDash = lowerUrl.contains(".mpd") || formatLower == "dash" || formatLower == "mpd"

        val dataSourceFactory = MediaSourceFactoryHelper.createDataSourceFactory(
            targetUrl = mediaUrl,
            streamData = activeStream,
            specificHeaders = mergedHeaders,
            context = appContext
        )

        val uri = Uri.parse(mediaUrl)
        return when {
            isHls -> {
                val item = MediaItem.Builder()
                    .setUri(uri)
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
                HlsMediaSource.Factory(dataSourceFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(item)
            }
            isDash -> {
                val item = MediaItem.Builder()
                    .setUri(uri)
                    .setMimeType(MimeTypes.APPLICATION_MPD)
                    .build()
                DashMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(item)
            }
            else -> {
                val extractorsFactory = DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(true)
                    .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
                    .setTsExtractorFlags(
                        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                            DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
                    )
                val item = MediaItem.fromUri(uri)
                try {
                    ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
                        .createMediaSource(item)
                } catch (_: Throwable) {
                    DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
                        .createMediaSource(item)
                }
            }
        }
    }

    private fun installSurfaceCaptureListener(textureView: TextureView) {
        val delegate = textureView.surfaceTextureListener
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                delegate?.onSurfaceTextureAvailable(surface, width, height)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                delegate?.onSurfaceTextureSizeChanged(surface, width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                return delegate?.onSurfaceTextureDestroyed(surface) ?: true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                delegate?.onSurfaceTextureUpdated(surface)
                _hasRenderedFrame.value = true
                captureCurrentTextureBitmapOnMain()
            }
        }
    }

    private fun captureCurrentTextureBitmapOnMain() {
        val tv = attachedTextureView ?: return
        val url = activeMediaUrl ?: return
        val player = previewPlayer ?: return
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return

        try {
            val posMs = if (targetPositionMs >= 0L) targetPositionMs else player.currentPosition.coerceAtLeast(0L)
            val bucketMs = (posMs / BUCKET_DURATION_MS) * BUCKET_DURATION_MS
            val bmp: Bitmap? = tv.getBitmap(CAPTURE_WIDTH, CAPTURE_HEIGHT)
            if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                StoryboardPreviewHelper.putCapturedPreviewFrame(url, bucketMs, bmp)
                _frameCacheGeneration.value = System.currentTimeMillis()
            }
        } catch (_: Throwable) {
        }
    }

    private fun cancelIdleRelease() {
        mainHandler.removeCallbacks(idleReleaseRunnable)
    }

    private fun scheduleIdleRelease() {
        mainHandler.removeCallbacks(idleReleaseRunnable)
        mainHandler.postDelayed(idleReleaseRunnable, IDLE_RELEASE_TIMEOUT_MS)
    }

    private fun releasePlayerOnMain() {
        mainHandler.removeCallbacks(debouncedSeekRunnable)
        mainHandler.removeCallbacks(idleReleaseRunnable)
        try {
            attachedTextureView?.let { tv ->
                previewPlayer?.clearVideoTextureView(tv)
            }
        } catch (_: Throwable) {}
        attachedTextureView = null
        try {
            previewPlayer?.release()
        } catch (_: Throwable) {}
        previewPlayer = null
        activeMediaUrl = null
        activeHeaders = emptyMap()
        targetPositionMs = -1L
        lastDispatchedSeekMs = -1L
        _hasRenderedFrame.value = false
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
