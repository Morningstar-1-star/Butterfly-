package app.oriel.ui.player

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.oriel.core.Storyboard
import app.oriel.graph
import app.oriel.sources.ExternalStreams
import app.oriel.util.Format
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The frame under the finger while scrubbing, supporting:
 *  1. YouTube storyboard sprite sheets
 *  2. External source `previewThumbnails` frame sequences
 *  3. Real exact-timestamp video frames via an ephemeral muted, audio-disabled, lowest-rung ExoPlayer
 *     created ONLY while dragging the seekbar (supports HLS `.m3u8` + MP4 with full DoH/headers/TLS bypass)
 *  4. Fast progressive `MediaMetadataRetriever` fallback & poster cover until the first frame lands.
 */
@Composable
fun ScrubPreview(
    storyboard: Storyboard?,
    positionMs: () -> Long,
    chapter: () -> String?,
    width: Dp,
    modifier: Modifier = Modifier,
    previewThumbnails: List<String> = emptyList(),
    fallbackThumbnail: String? = null,
    durationMs: Long = 0L,
    originMs: Long = 0L,
    streamUrl: String? = null,
    streamHeaders: Map<String, String> = emptyMap(),
    videoId: String? = null,
) {
    val ms = positionMs()
    val title = chapter()
    val frame = storyboard?.frameAt(ms)
    val shadow = Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 8f)
    val shape = RoundedCornerShape(12.dp)
    val deltaMs = ms - originMs
    val isExternal = ExternalStreams.isExternalId(videoId)

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            storyboard != null && frame != null -> {
                PrefetchSheets(storyboard)
                val sheet = rememberSheet(frame.url)
                val lastCell = remember { arrayOfNulls<Triple<ImageBitmap, IntOffset, IntSize>>(1) }
                val level = storyboard.best
                Canvas(
                    Modifier
                        .width(width)
                        .aspectRatio(frame.width.toFloat() / frame.height)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(1.1.dp, Color.White.copy(alpha = 0.78f), shape),
                ) {
                    val cell = sheet?.let { image ->
                        val sx = image.width.toFloat() / (level.columns * level.width)
                        val sy = image.height.toFloat() / (level.rows * level.height)
                        Triple(
                            image,
                            IntOffset((frame.x * sx).roundToInt(), (frame.y * sy).roundToInt()),
                            IntSize((frame.width * sx).roundToInt(), (frame.height * sy).roundToInt()),
                        )
                    }?.also { lastCell[0] = it } ?: lastCell[0] ?: return@Canvas
                    drawImage(
                        cell.first,
                        srcOffset = cell.second,
                        srcSize = cell.third,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        filterQuality = FilterQuality.Medium,
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            previewThumbnails.size > 1 -> {
                val frameUrl = remember(previewThumbnails, ms, durationMs) {
                    if (durationMs > 0L) {
                        val frac = (ms.toFloat() / durationMs.toFloat()).coerceIn(0f, 0.9999f)
                        previewThumbnails[(frac * previewThumbnails.size).toInt().coerceIn(0, previewThumbnails.lastIndex)]
                    } else previewThumbnails.first()
                }
                val bmp = rememberSheet(frameUrl)
                val lastBmp = remember { arrayOfNulls<ImageBitmap>(1) }
                val showBmp = bmp?.also { lastBmp[0] = it } ?: lastBmp[0]
                Box(
                    Modifier
                        .width(width)
                        .aspectRatio(16f / 9f)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.6f))
                        .border(1.1.dp, Color.White.copy(alpha = 0.76f), shape),
                ) {
                    if (showBmp != null) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawImage(
                                showBmp,
                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                filterQuality = FilterQuality.Medium,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            isExternal && videoId != null -> {
                LiveExternalScrubBox(
                    videoId = videoId,
                    ms = ms,
                    width = width,
                    fallbackThumbnail = fallbackThumbnail,
                    shape = shape,
                )
                Spacer(Modifier.height(6.dp))
            }
            !streamUrl.isNullOrBlank() || !fallbackThumbnail.isNullOrBlank() -> {
                val liveFrame = rememberVideoFrame(streamUrl, streamHeaders, ms)
                val fallbackBmp = fallbackThumbnail?.takeIf { it.isNotBlank() }?.let { rememberSheet(it) }
                val lastLive = remember(streamUrl) { arrayOfNulls<ImageBitmap>(1) }
                val showBmp = liveFrame?.also { lastLive[0] = it } ?: lastLive[0] ?: fallbackBmp
                Box(
                    Modifier
                        .width(width)
                        .aspectRatio(16f / 9f)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .border(1.1.dp, Color.White.copy(alpha = 0.76f), shape),
                ) {
                    if (showBmp != null) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawImage(
                                showBmp,
                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                filterQuality = FilterQuality.Medium,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium.copy(shadow = shadow),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = width),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.52f))
                .border(0.65.dp, Color.White.copy(alpha = 0.42f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 2.dp),
        ) {
            Text(
                Format.durationMs(ms),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W700, shadow = shadow),
                color = Color.White,
            )
            if (abs(deltaMs) >= 1_000L) {
                val sign = if (deltaMs > 0) "+" else "−"
                Text(
                    "$sign${Format.durationMs(abs(deltaMs))}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.W600),
                    color = Color.White.copy(alpha = 0.88f),
                )
            }
        }
    }
}

/**
 * Ephemeral muted preview ExoPlayer created strictly while the user drags the seekbar on any
 * external video (HLS `.m3u8` or MP4), picking the lowest video rung with audio disabled so
 * frame previews match the exact timestamp over the app's DoH / header / TLS-routing stack.
 */
@OptIn(UnstableApi::class)
@Composable
private fun LiveExternalScrubBox(
    videoId: String,
    ms: Long,
    width: Dp,
    fallbackThumbnail: String?,
    shape: RoundedCornerShape,
) {
    val context = LocalContext.current
    val token = remember(videoId) { ExternalStreams.tokenOf(videoId) }
    val entry = remember(token) { ExternalStreams.lookup(token) }
    val fallbackBmp = fallbackThumbnail?.takeIf { it.isNotBlank() }?.let { rememberSheet(it) }
    var hasFrame by remember(videoId) { mutableStateOf(false) }

    val previewPlayer = remember(videoId, entry?.url) {
        entry ?: return@remember null
        val selector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setMaxVideoSize(320, 180)
                .setForceLowestBitrate(true)
                .build()
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(500, 2_500, 80, 150)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val dataSources = context.graph.externalDataSources
        val kind = if (entry.isHls) ExternalStreams.KIND_HLS else ExternalStreams.KIND_PROGRESSIVE
        val uri = "${ExternalStreams.URI_SCHEME}://$kind/$token".toUri()
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .apply { if (entry.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        val source = if (entry.isHls) {
            HlsMediaSource.Factory(dataSources).setAllowChunklessPreparation(true).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(dataSources).createMediaSource(mediaItem)
        }
        ExoPlayer.Builder(context)
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .build()
            .apply {
                volume = 0f
                playWhenReady = false
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
                setMediaSource(source, ms.coerceAtLeast(0L))
                prepare()
            }
    }

    DisposableEffect(previewPlayer) {
        val p = previewPlayer ?: return@DisposableEffect onDispose {}
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasFrame = true
            }
        }
        p.addListener(listener)
        onDispose {
            p.removeListener(listener)
            p.release()
        }
    }

    val bucketMs = (ms / 1_000L) * 1_000L
    LaunchedEffect(previewPlayer, bucketMs) {
        val p = previewPlayer ?: return@LaunchedEffect
        delay(80L)
        p.seekTo(bucketMs.coerceAtLeast(0L))
    }

    Box(
        Modifier
            .width(width)
            .aspectRatio(16f / 9f)
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.6f))
            .border(1.1.dp, Color.White.copy(alpha = 0.78f), shape),
    ) {
        if (!hasFrame && fallbackBmp != null) {
            Canvas(Modifier.fillMaxSize()) {
                drawImage(
                    fallbackBmp,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
        if (previewPlayer != null) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv -> previewPlayer.setVideoTextureView(tv) }
                },
                update = { tv -> previewPlayer.setVideoTextureView(tv) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Decoded sheets, kept few: one is ~1.4 MB as pixels, and a scrub rarely spans more than a handful. */
private val sheets = LruCache<String, ImageBitmap>(12)
/** Cached extracted video frames keyed by `url|bucketMs` (3s granularity). */
private val liveFrames = LruCache<String, ImageBitmap>(24)

@Composable
private fun rememberVideoFrame(url: String?, headers: Map<String, String>, ms: Long): ImageBitmap? {
    val cleanUrl = url?.takeIf { it.startsWith("http") && !it.contains("hv-h.phncdn.com", ignoreCase = true) } ?: return null
    val bucketMs = (ms / 3_000L) * 3_000L
    val key = "$cleanUrl|$bucketMs"
    var bmp by remember(cleanUrl) { mutableStateOf(liveFrames.get(key)) }
    LaunchedEffect(key) {
        liveFrames.get(key)?.let {
            bmp = it
            return@LaunchedEffect
        }
        delay(110L)
        val extracted = withContext(Dispatchers.IO) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(cleanUrl, headers.filterKeys { !it.equals("Range", ignoreCase = true) })
                val raw = mmr.getFrameAtTime(bucketMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.getFrameAtTime(ms * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return@withContext null
                val scaled = if (raw.width > 240) {
                    val h = (raw.height * (240f / raw.width)).roundToInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(raw, 240, h, true).also { if (it !== raw) raw.recycle() }
                } else raw
                scaled.asImageBitmap()
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { mmr.release() }
            }
        }
        if (extracted != null) {
            liveFrames.put(key, extracted)
            bmp = extracted
        }
    }
    return bmp
}

@Composable
private fun rememberSheet(url: String): ImageBitmap? {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(sheets.get(url)) }
    LaunchedEffect(url) {
        if (bitmap != null) return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(Size.ORIGINAL)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@LaunchedEffect
        val image = result.image.toBitmap().asImageBitmap()
        sheets.put(url, image)
        bitmap = image
    }
    return bitmap
}

/** Fetches every sheet into the disk cache once a scrub starts (tens of KB each), so each new one decodes from disk. */
@Composable
private fun PrefetchSheets(storyboard: Storyboard) {
    val context = LocalContext.current
    LaunchedEffect(storyboard) {
        val loader = SingletonImageLoader.get(context)
        val level = storyboard.best
        for (i in 0 until level.sheetCount) {
            loader.enqueue(ImageRequest.Builder(context).data(level.sheetUrl(i)).memoryCachePolicy(CachePolicy.DISABLED).size(Size.ORIGINAL).build())
        }
    }
}
