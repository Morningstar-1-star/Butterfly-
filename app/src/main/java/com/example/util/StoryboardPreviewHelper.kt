package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Size
import com.example.model.StoryboardSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Shared LRU cache, async sprite-sheet loader, and composable renderer for
 * seekbar & fine-scrubbing scene previews.
 *
 * Priority order:
 * 1. [StoryboardSpec] sprite sheets (YouTube/NewPipe/yt-dlp): crops the exact tile
 *    directly on a Compose [Canvas] without re-downloading per timestamp.
 * 2. Discrete preview frame URLs (`fallbackFrames` with > 1 entry).
 * 3. Debounced [MediaMetadataRetriever] keyframe extraction for progressive MP4 URLs.
 * 4. Static [fallbackThumbnailUrl].
 */
object StoryboardPreviewHelper {

    private val sheetBitmapCache = object : LruCache<String, Bitmap>(24) {}
    private val mmrFrameCache = object : LruCache<String, Bitmap>(40) {}
    private val inFlightSheets = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
    private val failedMmrUrls = ConcurrentHashMap.newKeySet<String>()
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun getCachedSheetBitmap(sheetUrl: String?): Bitmap? {
        if (sheetUrl.isNullOrBlank()) return null
        val cached = sheetBitmapCache.get(sheetUrl)
        return if (cached != null && !cached.isRecycled) cached else null
    }

    fun prefetchStoryboardSheets(
        context: Context,
        storyboard: StoryboardSpec?,
        maxSheetsToWarm: Int = 8
    ) {
        if (storyboard == null || storyboard.sheetUrls.isEmpty()) return
        val appContext = context.applicationContext
        storyboard.sheetUrls.take(maxSheetsToWarm).forEach { sheetUrl ->
            if (sheetUrl.isNotBlank() && sheetBitmapCache.get(sheetUrl) == null) {
                prefetchScope.launch {
                    loadSheetBitmap(appContext, sheetUrl)
                }
            }
        }
    }

    fun prefetchDiscreteFrames(
        context: Context,
        frameUrls: List<String>,
        centerIndex: Int,
        radius: Int = 3
    ) {
        if (frameUrls.size <= 1) return
        val appContext = context.applicationContext
        val start = (centerIndex - radius).coerceAtLeast(0)
        val end = (centerIndex + radius).coerceAtMost(frameUrls.lastIndex)
        for (i in start..end) {
            val url = frameUrls[i]
            if (url.isNotBlank()) {
                val request = ThumbnailOptimizer.buildThumbnailRequest(
                    appContext,
                    url,
                    crossfadeMillis = 0,
                    preferCompact = true
                )
                if (request != null) {
                    appContext.imageLoader.enqueue(request)
                }
            }
        }
    }

    suspend fun loadSheetBitmap(context: Context, sheetUrl: String): Bitmap? {
        if (sheetUrl.isBlank()) return null
        sheetBitmapCache.get(sheetUrl)?.let { cached ->
            if (!cached.isRecycled) return cached
        }

        val freshDeferred = CompletableDeferred<Bitmap?>()
        val existing = inFlightSheets.putIfAbsent(sheetUrl, freshDeferred)
        if (existing != null) {
            return existing.await()
        }

        val loaded: Bitmap? = withContext(Dispatchers.IO) {
            try {
                val baseRequest = ThumbnailOptimizer.buildThumbnailRequest(
                    context.applicationContext,
                    sheetUrl,
                    crossfadeMillis = 0,
                    preferCompact = false
                ) ?: ImageRequest.Builder(context.applicationContext)
                    .data(sheetUrl)
                    .build()
                val request = baseRequest.newBuilder()
                    .allowHardware(false)
                    .size(Size.ORIGINAL)
                    .build()
                val result = context.applicationContext.imageLoader.execute(request)
                val drawable = (result as? SuccessResult)?.drawable
                val bmp = when {
                    drawable is BitmapDrawable -> drawable.bitmap
                    drawable != null && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0 -> {
                        Bitmap.createBitmap(
                            drawable.intrinsicWidth,
                            drawable.intrinsicHeight,
                            Bitmap.Config.ARGB_8888
                        ).also { target ->
                            val canvas = AndroidCanvas(target)
                            drawable.setBounds(0, 0, canvas.width, canvas.height)
                            drawable.draw(canvas)
                        }
                    }
                    else -> null
                }
                if (bmp != null && !bmp.isRecycled) {
                    sheetBitmapCache.put(sheetUrl, bmp)
                }
                bmp
            } catch (_: Throwable) {
                null
            }
        }

        inFlightSheets.remove(sheetUrl, freshDeferred)
        freshDeferred.complete(loaded)
        return loaded
    }

    suspend fun extractProgressiveFrame(
        videoUrl: String,
        headers: Map<String, String>,
        positionMs: Long
    ): Bitmap? {
        if (videoUrl.isBlank() || failedMmrUrls.contains(videoUrl)) return null
        val lower = videoUrl.lowercase()
        if (lower.contains(".m3u8") || lower.contains(".mpd") || lower.startsWith("rtmp")) {
            return null
        }

        val bucketMs = (positionMs / 1_500L) * 1_500L
        val cacheKey = "$videoUrl#$bucketMs"
        mmrFrameCache.get(cacheKey)?.let { cached ->
            if (!cached.isRecycled) return cached
        }

        return withContext(Dispatchers.IO) {
            var retriever: MediaMetadataRetriever? = null
            try {
                retriever = MediaMetadataRetriever()
                if (videoUrl.startsWith("http", ignoreCase = true)) {
                    retriever.setDataSource(videoUrl, headers)
                } else {
                    retriever.setDataSource(videoUrl)
                }
                val frame = retriever.getFrameAtTime(
                    (bucketMs.coerceAtLeast(0L)) * 1_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
                if (frame != null && !frame.isRecycled) {
                    mmrFrameCache.put(cacheKey, frame)
                }
                frame
            } catch (_: Throwable) {
                failedMmrUrls.add(videoUrl)
                null
            } finally {
                try {
                    retriever?.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    data class SheetTileCrop(
        val sheetUrl: String,
        val col: Int,
        val row: Int,
        val cols: Int,
        val rows: Int,
        val frameWidth: Int,
        val frameHeight: Int
    )

    fun resolveTileCrop(
        storyboard: StoryboardSpec,
        positionMs: Long,
        durationMs: Long
    ): SheetTileCrop? {
        if (storyboard.sheetUrls.isEmpty()) return null
        val cols = storyboard.framesPerPageX.coerceAtLeast(1)
        val rows = storyboard.framesPerPageY.coerceAtLeast(1)
        val perPage = (cols * rows).coerceAtLeast(1)
        val estimatedTotal = storyboard.sheetUrls.size * perPage
        val total = storyboard.totalCount.coerceAtLeast(1).coerceAtMost(estimatedTotal)

        val rawIndex = if (storyboard.durationPerFrameMs > 0) {
            (positionMs.coerceAtLeast(0L) / storyboard.durationPerFrameMs.toLong()).toInt()
        } else {
            val safeDur = durationMs.coerceAtLeast(1L)
            ((positionMs.toDouble() / safeDur.toDouble()) * (total - 1)).roundToInt()
        }.coerceIn(0, (total - 1).coerceAtLeast(0))

        val sheetIndex = (rawIndex / perPage).coerceIn(0, storyboard.sheetUrls.lastIndex)
        val inSheetIndex = rawIndex % perPage
        val col = inSheetIndex % cols
        val row = inSheetIndex / cols

        return SheetTileCrop(
            sheetUrl = storyboard.sheetUrls[sheetIndex],
            col = col,
            row = row,
            cols = cols,
            rows = rows,
            frameWidth = storyboard.frameWidth,
            frameHeight = storyboard.frameHeight
        )
    }
}

@Composable
fun StoryboardPreviewImage(
    positionMs: Long,
    durationMs: Long,
    storyboard: StoryboardSpec?,
    fallbackFrames: List<String> = emptyList(),
    fallbackThumbnailUrl: String? = null,
    mediaUrl: String? = null,
    mediaHeaders: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val safeDuration = durationMs.coerceAtLeast(1L)

    val tileCrop = remember(storyboard, positionMs, safeDuration) {
        storyboard?.let { StoryboardPreviewHelper.resolveTileCrop(it, positionMs, safeDuration) }
    }

    // Synchronous cache lookup avoids blank frames when crossing back and forth across sheets
    val cachedSheetNow = remember(tileCrop?.sheetUrl) {
        StoryboardPreviewHelper.getCachedSheetBitmap(tileCrop?.sheetUrl)
    }
    var loadedSheetBitmap by remember(storyboard) { mutableStateOf<Pair<String, Bitmap>?>(null) }
    var lastRenderedTile by remember(storyboard) { mutableStateOf<Pair<StoryboardPreviewHelper.SheetTileCrop, Bitmap>?>(null) }

    LaunchedEffect(tileCrop?.sheetUrl) {
        val url = tileCrop?.sheetUrl ?: return@LaunchedEffect
        val bmp = StoryboardPreviewHelper.getCachedSheetBitmap(url)
            ?: StoryboardPreviewHelper.loadSheetBitmap(context, url)
        if (bmp != null && !bmp.isRecycled) {
            loadedSheetBitmap = url to bmp
        }
    }

    // Warm neighboring sheets in both directions so sliding forward or backward stays instant
    LaunchedEffect(storyboard, tileCrop?.sheetUrl) {
        if (storyboard != null && tileCrop != null) {
            val currentIdx = storyboard.sheetUrls.indexOf(tileCrop.sheetUrl)
            if (currentIdx >= 0) {
                listOf(currentIdx + 1, currentIdx - 1, currentIdx + 2).forEach { idx ->
                    storyboard.sheetUrls.getOrNull(idx)?.let { neighborUrl ->
                        if (StoryboardPreviewHelper.getCachedSheetBitmap(neighborUrl) == null) {
                            StoryboardPreviewHelper.loadSheetBitmap(context, neighborUrl)
                        }
                    }
                }
            }
        }
    }

    val discreteFrameIndex = remember(positionMs, safeDuration, fallbackFrames) {
        if (fallbackFrames.size > 1) {
            ((positionMs.toDouble() / safeDuration.toDouble()) * (fallbackFrames.size - 1))
                .roundToInt()
                .coerceIn(0, fallbackFrames.lastIndex)
        } else -1
    }
    val discreteFrameUrl = if (discreteFrameIndex >= 0) fallbackFrames[discreteFrameIndex] else null

    LaunchedEffect(fallbackFrames, discreteFrameIndex) {
        if (discreteFrameIndex >= 0) {
            StoryboardPreviewHelper.prefetchDiscreteFrames(context, fallbackFrames, discreteFrameIndex)
        }
    }

    var mmrBitmap by remember(mediaUrl) { mutableStateOf<Bitmap?>(null) }
    val shouldTryMmr = tileCrop == null && discreteFrameUrl == null && !mediaUrl.isNullOrBlank()
    LaunchedEffect(shouldTryMmr, mediaUrl, positionMs / 1_500L) {
        if (!shouldTryMmr || mediaUrl.isNullOrBlank()) {
            return@LaunchedEffect
        }
        delay(90L)
        val extracted = StoryboardPreviewHelper.extractProgressiveFrame(mediaUrl, mediaHeaders, positionMs)
        if (extracted != null && !extracted.isRecycled) {
            mmrBitmap = extracted
        }
    }

    val activeSheet = when {
        tileCrop == null -> null
        cachedSheetNow != null -> cachedSheetNow
        loadedSheetBitmap?.first == tileCrop.sheetUrl -> loadedSheetBitmap?.second
        else -> null
    }

    if (tileCrop != null && activeSheet != null && !activeSheet.isRecycled) {
        lastRenderedTile = tileCrop to activeSheet
    }

    val tileToDraw = when {
        tileCrop != null && activeSheet != null && !activeSheet.isRecycled -> tileCrop to activeSheet
        tileCrop != null -> lastRenderedTile?.takeIf { !it.second.isRecycled }
        else -> null
    }

    Box(modifier = modifier.background(Color.Black)) {
        if (tileToDraw != null) {
            val (crop, sheetBmp) = tileToDraw
            val imageBitmap = remember(sheetBmp) { sheetBmp.asImageBitmap() }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val bmpW = sheetBmp.width
                val bmpH = sheetBmp.height
                val rawTileW = if (crop.frameWidth > 0) {
                    val expectedW = crop.cols * crop.frameWidth
                    val scale = if (expectedW > 0) bmpW.toFloat() / expectedW.toFloat() else 1f
                    (crop.frameWidth * scale).roundToInt().coerceAtLeast(1)
                } else {
                    (bmpW / crop.cols).coerceAtLeast(1)
                }
                val rawTileH = if (crop.frameHeight > 0) {
                    val expectedW = crop.cols * crop.frameWidth
                    val scale = if (expectedW > 0 && crop.frameWidth > 0) {
                        bmpW.toFloat() / expectedW.toFloat()
                    } else {
                        1f
                    }
                    (crop.frameHeight * scale).roundToInt().coerceAtLeast(1)
                } else {
                    (bmpH / crop.rows).coerceAtLeast(1)
                }

                val srcX = (crop.col * rawTileW).coerceIn(0, (bmpW - 1).coerceAtLeast(0))
                val srcY = (crop.row * rawTileH).coerceIn(0, (bmpH - 1).coerceAtLeast(0))
                val cropW = rawTileW.coerceAtMost(bmpW - srcX).coerceAtLeast(1)
                val cropH = rawTileH.coerceAtMost(bmpH - srcY).coerceAtLeast(1)

                drawImage(
                    image = imageBitmap,
                    srcOffset = IntOffset(srcX, srcY),
                    srcSize = IntSize(cropW, cropH),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(
                        width = size.width.roundToInt().coerceAtLeast(1),
                        height = size.height.roundToInt().coerceAtLeast(1)
                    )
                )
            }
        } else if (discreteFrameUrl != null) {
            AsyncImage(
                model = ThumbnailOptimizer.buildThumbnailRequest(
                    context,
                    discreteFrameUrl,
                    crossfadeMillis = 0,
                    preferCompact = true
                ) ?: ImageRequest.Builder(context)
                    .data(discreteFrameUrl)
                    .crossfade(false)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (mmrBitmap != null && mmrBitmap?.isRecycled == false) {
            val activeMmr = mmrBitmap!!
            val imageBitmap = remember(activeMmr) { activeMmr.asImageBitmap() }
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawImage(
                    image = imageBitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(activeMmr.width, activeMmr.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(
                        width = size.width.roundToInt().coerceAtLeast(1),
                        height = size.height.roundToInt().coerceAtLeast(1)
                    )
                )
            }
        } else if (!fallbackThumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = ThumbnailOptimizer.buildThumbnailRequest(
                    context,
                    fallbackThumbnailUrl,
                    crossfadeMillis = 0,
                    preferCompact = true
                ) ?: ImageRequest.Builder(context)
                    .data(fallbackThumbnailUrl)
                    .crossfade(false)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
