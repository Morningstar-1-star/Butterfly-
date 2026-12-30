package app.oriel.ui.screens

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import app.oriel.core.model.ShortInfo
import app.oriel.core.model.ShortSound
import app.oriel.core.model.Video
import app.oriel.ui.AppState
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.toPx
import app.oriel.ui.glass.videoGlass
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.player.enterMotion
import app.oriel.ui.player.exitMotion
import app.oriel.ui.theme.HeartRed
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.motion
import app.oriel.util.ReportKind
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@Composable
internal fun ShortPage(
    app: AppState, id: String, info: ShortInfo?, playback: ShortsPlayback, active: Boolean, room: ShortRoom,
    past: () -> Float, moving: () -> Boolean, onSound: (ShortSound) -> Unit,
) {
    val graph = app.graph
    val player = playback.player
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var paused by remember { mutableStateOf(false) }
    val failure by playback.failed.collectAsState()
    val reduceMotion by rememberUpdatedState(LocalReduceAnimation.current)
    var fast by remember { mutableStateOf(false) }
    val heart = remember { Heart() }
    val liked by graph.library.likedIds.collectAsState()
    val subscribed by graph.library.subscribedIds.collectAsState()
    val video = remember(id, info) { Video(id, info?.title.orEmpty(), channel = info?.channel, isShort = true) }
    // The tap detector lives across recompositions, so it reads these fresh rather than the values it started with.
    val currentLiked by rememberUpdatedState(id in liked)
    val currentVideo by rememberUpdatedState(video)
    val time = remember(player) { ShortTime(player, scope) }
    var aspect by remember { mutableFloatStateOf(PORTRAIT) }
    val frame = remember(room, aspect) { room.frame(aspect) }
    val overlay by animateFloatAsState(if (time.scrubbing) 0f else 1f, motion(tween(160)), label = "shortOverlay")
    LaunchedEffect(active) {
        paused = playback.held && active
        time.follow(active) { !reduceMotion }
    }
    fun togglePlay() {
        val playing = playback.togglePlay()
        paused = !playing
        haptics.play(if (playing) Haptic.Resume else Haptic.Pause)
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            // TalkBack: a double tap plays or pauses, as a tap does; liking is the Like button's.
            .semantics { if (active) onClick(label = if (paused) "Play" else "Pause") { togglePlay(); true } }
            .pointerInput(active) {
            detectTapGestures(
                onTap = {
                    if (!active) return@detectTapGestures
                    togglePlay()
                },
                onDoubleTap = { at ->
                    if (!currentLiked) graph.actions.toggleLike(currentVideo)
                    haptics.play(Haptic.ToggleOn)
                    scope.launch { heart.pop(at, reduceMotion) }
                },
                onLongPress = { if (active) { fast = true; player.setPlaybackSpeed(2f); haptics.play(Haptic.Tick) } },
                onPress = {
                    tryAwaitRelease()
                    if (fast) { fast = false; player.setPlaybackSpeed(1f) }
                },
            )
        },
    ) {
        val picture = Modifier.align(Alignment.TopCenter).padding(top = frame.top).size(frame.width, frame.height)
        Box(Modifier.fillMaxSize().shortSpill(frame)) { Box(picture.clipToBounds()) { ShortPicture(player, id, active, moving) { aspect = it } } }

        AnimatedVisibility(paused, picture.wrapContentSize(), enter = enterMotion(fadeIn() + scaleIn(initialScale = 1.3f)), exit = exitMotion(fadeOut() + scaleOut(targetScale = 0.8f))) {
            Box(Modifier.size(72.dp).videoGlass(CircleShape, 0.45f), contentAlignment = Alignment.Center) {
                Icon(OrielIcons.Play, "Play", tint = Color.White, modifier = Modifier.size(40.dp))
            }
        }
        val failed = failure?.takeIf { it.id == id }
        if (active && failed != null) {
            MessageState(
                failed.message, picture.wrapContentSize().padding(horizontal = 32.dp),
                action = "Try again", onAction = { playback.retry(); paused = false },
                secondary = "Report", onSecondary = { app.reportProblem(ReportKind.PLAYBACK, id) },
            )
        }
        // Fades in and out as the watch page's 2x pill does, rather than popping.
        AnimatedVisibility(fast, Modifier.align(Alignment.TopCenter).padding(top = 96.dp), enter = enterMotion(fadeIn(tween(120)) + scaleIn(initialScale = 0.9f)), exit = exitMotion(fadeOut(tween(160)))) {
            Row(Modifier.videoGlass(RoundedCornerShape(50), 0.5f).padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text("2× ▸▸", style = MaterialTheme.typography.labelLarge, color = Color.White)
            }
        }
        LikeHeart(heart)

        // Under the words, which take their own taps where its touch area reaches them.
        ShortScrubber(time, active, Modifier.align(Alignment.BottomCenter).padding(bottom = room.bar))
        if (info != null) ShortWords(app, info, active, subscribed, onSound, Modifier.align(Alignment.BottomStart).graphicsLayer {
            // The words trail the picture they're on, coming and going.
            val p = past().coerceIn(-1f, 1f)
            alpha = overlay * (1f - abs(p) * 1.8f).coerceIn(0f, 1f)
            translationY = -p * 90.dp.toPx()
        }.shortShade().padding(bottom = room.bar + WORDS_LIFT))
    }
}

/** The heart a double tap leaves where it landed. */
@Stable
private class Heart {
    val progress = Animatable(0f)
    var at by mutableStateOf(Offset.Zero)
        private set

    suspend fun pop(where: Offset, still: Boolean) {
        at = where
        progress.snapTo(0f)
        // Reduced, it just shows at its full size for a moment.
        if (still) { progress.snapTo(0.5f); delay(700); progress.snapTo(1f) } else progress.animateTo(1f, tween(900, easing = LinearEasing))
    }
}

@Composable
private fun LikeHeart(heart: Heart) {
    // Read only in the layer, so the pop doesn't recompose the page each frame: it springs
    // up past full size, settles, then floats up and fades.
    Icon(
        OrielIcons.Heart, null, tint = HeartRed,
        modifier = Modifier.size(96.dp).graphicsLayer {
            val t = heart.progress.value
            val pop = if (t < 0.25f) { val k = t / 0.25f; 0.4f + 0.85f * (1f - (1f - k) * (1f - k)) } else 1.25f - 0.15f * ((t - 0.25f) / 0.2f).coerceAtMost(1f)
            translationX = heart.at.x - 48.dp.toPx(); translationY = heart.at.y - 48.dp.toPx() - 60.dp.toPx() * ((t - 0.6f) / 0.4f).coerceIn(0f, 1f)
            rotationZ = -12f * (1f - t)
            scaleX = pop; scaleY = pop
            alpha = if (t <= 0f || t >= 1f) 0f else 1f - ((t - 0.6f) / 0.4f).coerceIn(0f, 1f)
        },
    )
}
