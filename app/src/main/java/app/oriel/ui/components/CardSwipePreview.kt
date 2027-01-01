package app.oriel.ui.components

import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.oriel.graph
import app.oriel.sources.ExternalStreams
import coil3.compose.AsyncImage

/** True strictly when a source card provides real preview frames or a muted preview clip URL. */
fun hasInlinePreview(previewThumbnails: List<String>, previewClipUrl: String?): Boolean =
    previewThumbnails.size > 1 || !previewClipUrl.isNullOrBlank()

/**
 * Attaches horizontal L->R swipe-to-preview gesture ONLY when [enabled] is true.
 * Never conflicts with tap-to-play main video; lifts cleanly back to cover when released.
 */
fun Modifier.inlineSwipePreview(
    enabled: Boolean,
    key: Any,
    onActive: (Boolean) -> Unit,
    onFraction: (Float) -> Unit,
): Modifier {
    if (!enabled) return this
    return pointerInput(key) {
        var totalDx = 0f
        detectHorizontalDragGestures(
            onDragStart = {
                totalDx = 0f
                onActive(true)
                onFraction(0f)
            },
            onHorizontalDrag = { change, dragAmount ->
                change.consume()
                totalDx += dragAmount
                val span = size.width.toFloat().coerceAtLeast(1f)
                onFraction((totalDx / span).coerceIn(0f, 1f))
            },
            onDragEnd = {
                onActive(false)
                onFraction(0f)
            },
            onDragCancel = {
                onActive(false)
                onFraction(0f)
            },
        )
    }
}

/**
 * Inline thumbnail preview overlay shown while swiping L->R across supported 18+ source cards.
 * Uses frame sequence scrubbing first; falls back to an ephemeral muted clip ExoPlayer only if
 * `previewClipUrl` is provided and no frame list exists.
 */
@Composable
fun InlineSwipePreviewOverlay(
    previewThumbnails: List<String>,
    previewClipUrl: String?,
    fraction: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!active) return
    val hasFrames = previewThumbnails.size > 1
    Box(modifier.background(Color.Black)) {
        if (hasFrames) {
            val idx = (fraction.coerceIn(0f, 0.9999f) * previewThumbnails.size).toInt()
                .coerceIn(0, previewThumbnails.lastIndex)
            AsyncImage(
                model = previewThumbnails[idx],
                contentDescription = "Preview frame ${idx + 1}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Compact frame indicator bar along bottom edge.
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 5.dp)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.28f)),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction.coerceIn(0.05f, 1f))
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }
        } else if (!previewClipUrl.isNullOrBlank()) {
            InlineMutedClipPlayer(previewClipUrl, Modifier.fillMaxSize())
        }
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.65f))
                .border(0.5.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(6.dp))
                .padding(horizontal = 5.dp, vertical = 1.5.dp),
        ) {
            Text(
                "PREVIEW",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.W700),
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun InlineMutedClipPlayer(url: String, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember(url) {
        val ds = context.graph.externalDataSources
        val item = MediaItem.fromUri(url.toUri())
        val source = if (ExternalStreams.looksLikeHls(url)) {
            HlsMediaSource.Factory(ds).createMediaSource(item)
        } else {
            ProgressiveMediaSource.Factory(ds).createMediaSource(item)
        }
        ExoPlayer.Builder(context).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            playWhenReady = true
            setMediaSource(source)
            prepare()
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    AndroidView(
        factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
        onRelease = { tv -> player.clearVideoTextureView(tv) },
        modifier = modifier,
    )
}
