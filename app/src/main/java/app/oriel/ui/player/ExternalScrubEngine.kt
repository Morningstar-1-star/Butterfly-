package app.oriel.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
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
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import app.oriel.graph
import app.oriel.sources.ExternalStreams
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent Hardware-Accelerated Media3 Scrub Preview Engine for non-YouTube sources.
 *
 * Ported from Butterfly v0.0.6's working `LiveScrubPreviewManager.kt` onto Oriel's cookie-free
 * DoH / TLS-routing `ExternalStreams` DataSource stack:
 * - Pre-warms a SINGLE lightweight, muted, audio-disabled, lowest-bitrate ExoPlayer when an
 *   external video opens, so manifest/headers are ready BEFORE the user drags the seekbar.
 * - Debounces seeks at 65ms with `SeekParameters.CLOSEST_SYNC` and 1.5s frame buckets.
 * - Captures decoded 256×144 frames into an LRU cache for instant 0ms re-scrubbing.
 * - Automatically releases after 25s idle.
 */
@OptIn(UnstableApi::class)
object ExternalScrubEngine {

    private const val TAG = "ExternalScrubEngine"
    private const val BUCKET_MS = 1_500L
    private const val SEEK_DEBOUNCE_MS = 65L
    private const val IDLE_RELEASE_MS = 25_000L
    private const val CAPTURE_W = 256
    private const val CAPTURE_H = 144

    private val mainHandler = Handler(Looper.getMainLooper())
    private val frameCache = LruCache<String, ImageBitmap>(48)

    private var previewPlayer: ExoPlayer? = null
    private var activeToken: String? = null
    private var activeUrl: String? = null
    private var attachedView: TextureView? = null
    private var targetMs: Long = -1L
    private var lastSeekMs: Long = -1L
    private var lastSeekAtMs: Long = 0L
    private var captureSeq: Long = 0L

    private val _hasFrame = MutableStateFlow(false)
    val hasFrame: StateFlow<Boolean> = _hasFrame.asStateFlow()

    private val _cacheGen = MutableStateFlow(0L)
    val cacheGen: StateFlow<Long> = _cacheGen.asStateFlow()

    private val seekRunnable = Runnable { performPendingSeek() }
    private val idleRunnable = Runnable { releaseOnMain() }

    fun cachedFrame(token: String, positionMs: Long): ImageBitmap? {
        val entry = ExternalStreams.lookup(token) ?: return null
        val bucket = (positionMs.coerceAtLeast(0L) / BUCKET_MS) * BUCKET_MS
        frameCache.get("${entry.url}|$bucket")?.let { return it }
        // Check neighboring bucket so fast scrubbing stays visually responsive.
        frameCache.get("${entry.url}|${(bucket - BUCKET_MS).coerceAtLeast(0L)}")?.let { return it }
        return frameCache.get("${entry.url}|${bucket + BUCKET_MS}")
    }

    /** Pre-warms manifest & decoders before the user touches the seekbar. */
    fun prewarm(context: Context, videoId: String?) {
        if (!ExternalStreams.isExternalId(videoId)) return
        val token = ExternalStreams.tokenOf(videoId!!)
        val appCtx = context.applicationContext
        runOnMain {
            cancelIdle()
            ensurePrepared(appCtx, token)
            scheduleIdle()
        }
    }

    fun requestPreviewAt(context: Context, videoId: String?, positionMs: Long) {
        if (!ExternalStreams.isExternalId(videoId) || positionMs < 0L) return
        val token = ExternalStreams.tokenOf(videoId!!)
        val appCtx = context.applicationContext
        runOnMain {
            cancelIdle()
            ensurePrepared(appCtx, token)
            targetMs = positionMs.coerceAtLeast(0L)

            val now = System.currentTimeMillis()
            val since = now - lastSeekAtMs
            if (lastSeekMs >= 0L && abs(targetMs - lastSeekMs) < 350L) return@runOnMain

            mainHandler.removeCallbacks(seekRunnable)
            if (since >= SEEK_DEBOUNCE_MS || lastSeekMs < 0L) {
                performPendingSeek()
            } else {
                mainHandler.postDelayed(seekRunnable, SEEK_DEBOUNCE_MS - since)
            }
        }
    }

    fun attachTextureView(textureView: TextureView, context: Context, videoId: String?) {
        if (!ExternalStreams.isExternalId(videoId)) return
        val token = ExternalStreams.tokenOf(videoId!!)
        val appCtx = context.applicationContext
        runOnMain {
            cancelIdle()
            val player = ensurePrepared(appCtx, token) ?: return@runOnMain
            if (attachedView !== textureView) {
                attachedView?.let { old -> runCatching { player.clearVideoTextureView(old) } }
                attachedView = textureView
                runCatching {
                    installCaptureListener(textureView)
                    player.setVideoTextureView(textureView)
                }.onFailure { Log.w(TAG, "Attach TextureView failed: ${it.message}") }
            }
            if (targetMs >= 0L) performPendingSeek()
        }
    }

    fun detachTextureView(textureView: TextureView) {
        runOnMain {
            if (attachedView === textureView) {
                runCatching { previewPlayer?.clearVideoTextureView(textureView) }
                attachedView = null
            }
            scheduleIdle()
        }
    }

    fun release() {
        runOnMain { releaseOnMain() }
    }

    private fun ensurePrepared(appCtx: Context, token: String): ExoPlayer? {
        val entry = ExternalStreams.lookup(token) ?: return null
        val url = entry.url.trim()
        if (url.isBlank() || url.startsWith("rtmp", ignoreCase = true) || url.startsWith("file:", ignoreCase = true)) {
            return null
        }

        val player = previewPlayer ?: createPlayer(appCtx).also { previewPlayer = it }
        if (activeToken != token || activeUrl != url) {
            activeToken = token
            activeUrl = url
            targetMs = -1L
            lastSeekMs = -1L
            _hasFrame.value = false

            runCatching {
                val dataSources = appCtx.graph.externalDataSources
                val kind = if (entry.isHls) ExternalStreams.KIND_HLS else ExternalStreams.KIND_PROGRESSIVE
                val uri = "${ExternalStreams.URI_SCHEME}://$kind/$token".toUri()
                val isDash = url.lowercase().substringBefore('?').endsWith(".mpd")
                val source = when {
                    entry.isHls -> {
                        val item = MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                        HlsMediaSource.Factory(dataSources).setAllowChunklessPreparation(true).createMediaSource(item)
                    }
                    isDash -> {
                        val item = MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build()
                        DashMediaSource.Factory(dataSources).createMediaSource(item)
                    }
                    else -> {
                        val extractors = DefaultExtractorsFactory()
                            .setConstantBitrateSeekingEnabled(true)
                            .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
                            .setTsExtractorFlags(
                                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
                            )
                        ProgressiveMediaSource.Factory(dataSources, extractors)
                            .createMediaSource(MediaItem.fromUri(uri))
                    }
                }
                player.setMediaSource(source)
                player.playWhenReady = false
                player.prepare()
            }.onFailure {
                Log.w(TAG, "Failed preparing preview source: ${it.message}")
                return null
            }
        }
        return player
    }

    private fun performPendingSeek() {
        val player = previewPlayer ?: return
        val target = targetMs
        if (target < 0L) return

        lastSeekAtMs = System.currentTimeMillis()
        lastSeekMs = target
        runCatching {
            val dur = player.duration
            val clamped = if (dur > 0L && dur != C.TIME_UNSET) {
                target.coerceIn(0L, (dur - 250L).coerceAtLeast(0L))
            } else target.coerceAtLeast(0L)
            player.seekTo(clamped)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            val seq = ++captureSeq
            mainHandler.postDelayed({ if (seq == captureSeq) captureBitmap() }, 90L)
            mainHandler.postDelayed({ if (seq == captureSeq) captureBitmap() }, 240L)
        }.onFailure { Log.w(TAG, "Preview seek failed: ${it.message}") }
    }

    private fun createPlayer(appCtx: Context): ExoPlayer {
        val selector = DefaultTrackSelector(appCtx).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(854, 480)
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .setForceLowestBitrate(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true),
            )
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_000, 2_500, 100, 100)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val renderers = DefaultRenderersFactory(appCtx).setEnableDecoderFallback(true)

        return ExoPlayer.Builder(appCtx, renderers)
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .build()
            .apply {
                volume = 0f
                playWhenReady = false
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        _hasFrame.value = true
                        captureBitmap()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            _hasFrame.value = true
                            mainHandler.postDelayed({ captureBitmap() }, 40L)
                            mainHandler.postDelayed({ captureBitmap() }, 140L)
                        }
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            mainHandler.postDelayed({ captureBitmap() }, 65L)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "Preview player note: ${error.errorCodeName}")
                    }
                })
            }
    }

    private fun installCaptureListener(tv: TextureView) {
        val delegate = tv.surfaceTextureListener
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                delegate?.onSurfaceTextureAvailable(surface, width, height)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                delegate?.onSurfaceTextureSizeChanged(surface, width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean =
                delegate?.onSurfaceTextureDestroyed(surface) ?: true

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                delegate?.onSurfaceTextureUpdated(surface)
                _hasFrame.value = true
                captureBitmap()
            }
        }
    }

    private fun captureBitmap() {
        val tv = attachedView ?: return
        val url = activeUrl ?: return
        val player = previewPlayer ?: return
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return

        runCatching {
            val posMs = if (targetMs >= 0L) targetMs else player.currentPosition.coerceAtLeast(0L)
            val bucketMs = (posMs / BUCKET_MS) * BUCKET_MS
            val bmp: Bitmap = tv.getBitmap(CAPTURE_W, CAPTURE_H) ?: return
            if (!bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                frameCache.put("$url|$bucketMs", bmp.asImageBitmap())
                _cacheGen.value = System.currentTimeMillis()
            }
        }
    }

    private fun cancelIdle() {
        mainHandler.removeCallbacks(idleRunnable)
    }

    private fun scheduleIdle() {
        mainHandler.removeCallbacks(idleRunnable)
        mainHandler.postDelayed(idleRunnable, IDLE_RELEASE_MS)
    }

    private fun releaseOnMain() {
        mainHandler.removeCallbacks(seekRunnable)
        mainHandler.removeCallbacks(idleRunnable)
        attachedView?.let { tv -> runCatching { previewPlayer?.clearVideoTextureView(tv) } }
        attachedView = null
        runCatching { previewPlayer?.release() }
        previewPlayer = null
        activeToken = null
        activeUrl = null
        targetMs = -1L
        lastSeekMs = -1L
        _hasFrame.value = false
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}
