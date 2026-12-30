package app.oriel.ui.screens

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import app.oriel.core.model.Video
import app.oriel.ui.components.RemoteImage
import app.oriel.util.Thumbnails

/**
 * A short's picture. Swiped away, it lets go of the player for the next one while still in view:
 * it keeps the frame it was on until it's out of sight, rather than cutting back to its poster.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun ShortPicture(player: ExoPlayer, id: String, active: Boolean, moving: () -> Boolean, onAspect: (Float) -> Unit) {
    val leaving = moving()
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(active, leaving) { if (!leaving) seen = active }
    val video = active || (seen && leaving)
    var framed by remember { mutableStateOf(false) }
    if (video) {
        ContentFrame(
            player = if (active) player else null, modifier = Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
            // Asked for as the swipe starts, ahead of the player going: once it's gone it's too late.
            contentScale = ContentScale.Crop, keepContentOnReset = seen && leaving,
            shutter = { DisposableEffect(Unit) { framed = false; onDispose { framed = true } } },
        )
    }
    LaunchedEffect(framed, active) {
        if (!framed || !active || player.currentMediaItem?.mediaId != id) return@LaunchedEffect
        val size = player.videoSize
        if (size.width > 0 && size.height > 0) onAspect(size.width * size.pixelWidthHeightRatio / size.height)
    }
    // The poster is the shutter: it holds until the first frame, so a swipe never flashes black.
    // It stays in one place whoever plays: put in the shutter's, it would load again.
    val covers = !video || !framed
    RemoteImage(Thumbnails.short(Video(id, "")), Modifier.fillMaxSize().graphicsLayer { alpha = if (covers) 1f else 0f }, RoundedCornerShape(0.dp), border = false)
}
