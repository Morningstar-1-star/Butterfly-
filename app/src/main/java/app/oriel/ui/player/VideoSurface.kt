package app.oriel.ui.player

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import app.oriel.core.model.Video
import app.oriel.playback.PlayerConnection
import app.oriel.ui.components.RemoteImage
import app.oriel.util.Thumbnails
import kotlin.math.roundToInt

/**
 * The picture: the service's own player drawn into a TextureView, so the
 * frame can be clipped to the floating window's rounded corners and fly between
 * the two without a black flash. The thumbnail stands in until the first frame.
 * [awake] and playing, it keeps the screen on.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    connection: PlayerConnection, video: Video?, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit,
    audioOnly: Boolean = false, awake: Boolean = true,
) {
    val player by connection.surfacePlayer.collectAsState()
    // A fresh surface has nothing to keep: ContentFrame's own shutter covers it until a frame lands.
    val framed = remember(player) { player?.let(::FramedVideo) }
    DisposableEffect(framed) {
        framed?.let { it.player.addListener(it) }
        onDispose { framed?.let { it.player.removeListener(it) } }
    }
    val watching by connection.watching.collectAsState()
    val screenOn = if (awake && watching && !audioOnly) Modifier.keepScreenOn() else Modifier
    Box(modifier.then(screenOn).background(Color.Black), contentAlignment = Alignment.Center) {
        if (!audioOnly && player != null) {
            ContentFrame(
                player = player,
                modifier = Modifier.fillMaxSize(),
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                contentScale = contentScale,
                keepContentOnReset = true,
                shutter = { if (video != null) Poster(video) },
            )
            if (video != null && framed?.id != video.id) Poster(video)
        } else if (video != null) {
            Poster(video)
        }
    }
}

/**
 * Which video [player]'s picture last showed a frame of. The frame is kept across a re-prepare
 * (no flash on a recovered error), but a different video shows its own poster, not the
 * last one's final frame, until its first frame arrives.
 */
internal class FramedVideo(val player: Player) : Player.Listener {
    var id by mutableStateOf(player.currentMediaItem?.mediaId?.takeIf { player.playbackState == Player.STATE_READY })
        private set

    /** A video running on into the next draws the next one's first frame just before it becomes the current one. */
    private var nextFramed = false

    override fun onRenderedFirstFrame() {
        val current = player.currentMediaItem?.mediaId
        nextFramed = id == current
        id = current
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (nextFramed && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) id = mediaItem?.mediaId
        nextFramed = false
    }
}

@Composable
private fun Poster(video: Video) {
    RemoteImage(Thumbnails.frame(video.id, 720), Modifier.fillMaxSize(), RoundedCornerShape(0.dp), border = false)
}

/**
 * Lays the picture out once, at [width] by [height], and fits it to whatever box it's given by
 * scaling: a TextureView resized on every frame of a flight or a drag is a layout and a new
 * surface transform each time.
 */
internal fun Modifier.scaledPicture(width: Float, height: Float, aspect: Float, zoom: () -> Float): Modifier = background(Color.Black).layout { measurable, constraints ->
    val w = width.roundToInt().coerceAtLeast(1)
    val h = height.roundToInt().coerceAtLeast(1)
    val picture = measurable.measure(Constraints.fixed(w, h))
    val shownH = minOf(h.toFloat(), w / aspect)
    val fit = minOf(constraints.maxWidth / (shownH * aspect), constraints.maxHeight / shownH)
    layout(constraints.maxWidth, constraints.maxHeight) {
        picture.placeWithLayer((constraints.maxWidth - w) / 2, (constraints.maxHeight - h) / 2) {
            scaleX = fit * zoom()
            scaleY = scaleX
        }
    }
}
