package app.oriel.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import app.oriel.core.model.Chapter
import app.oriel.playback.PlayerConnection
import app.oriel.sources.ExternalStreams
import app.oriel.ui.AppState
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.Glyphs
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.motion

/** Where the controls stand: the same margins for everything along an edge, wider in fullscreen. */
internal class ControlSpace(val fullscreen: Boolean) {
    val gutter: Dp = if (fullscreen) 28.dp else 16.dp
    val top: Dp = if (fullscreen) 14.dp else 6.dp
    val foot: Dp = if (fullscreen) 4.dp else 0.dp
    /** The bar's middle above the foot of its touch area. */
    val barMiddle: Dp = if (fullscreen) 20.dp else 16.dp
    /** The row of buttons over the bar, reaching down into its touch area where the row is empty. */
    val rowFoot: Dp = barMiddle + 12.dp
    /** Clear of the bar and the row over it. */
    val overBars: Dp = foot + rowFoot + 44.dp
}

/** A glyph's own margin inside its 44dp target, taken back so the glyph itself stands on the gutter. */
private val GLYPH_OVERHANG = 11.dp

@Composable
internal fun TopBar(app: AppState, space: ControlSpace, onCollapse: () -> Unit, onLock: () -> Unit, onSettings: () -> Unit, stay: () -> Unit, modifier: Modifier = Modifier) {
    val captions by app.watch.captions.collectAsState()
    val watch by app.watch.state.collectAsState()
    Row(modifier.fillMaxWidth().padding(top = space.top, start = space.gutter, end = space.gutter), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (space.fullscreen) Text(
            watch.video?.title ?: "", style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        ) else {
            OverlayButton(OrielIcons.Collapse, "Minimise", onCollapse, iconSize = 26.dp, modifier = Modifier.offset(x = -GLYPH_OVERHANG - 3.dp))
            Spacer(Modifier.weight(1f))
        }
        val end = Modifier.offset(x = GLYPH_OVERHANG)
        if (captions.tracks.isNotEmpty()) OverlayButton(
            if (captions.selected != null) OrielIcons.Captions else OrielIcons.CaptionsOff, if (captions.selected != null) "Captions on" else "Captions off",
            onClick = { app.watch.toggleCaptions(); stay() }, iconSize = 23.dp, modifier = end,
        )
        if (space.fullscreen) OverlayButton(Glyphs.LineLock, "Lock the screen", onLock, iconSize = 22.dp, modifier = end)
        OverlayButton(OrielIcons.Settings, "Settings", onSettings, iconSize = 23.dp, modifier = end)
    }
}

/**
 * Play in the middle, with the videos either side of it when there are any. [shown] false, it steps
 * aside; its fade is read in the layer, so only whether it's there to touch is composition's.
 */
@Composable
internal fun Transport(app: AppState, position: MutableLongState, space: ControlSpace, shown: Boolean, steps: Int?, stay: () -> Unit, modifier: Modifier = Modifier) {
    val connection = app.connection
    val haptics = rememberHaptics()
    val hasNext by connection.hasNext.collectAsState()
    val hasPrevious by connection.hasPrevious.collectAsState()
    val queue by connection.queue.collectAsState()
    val at = animateFloatAsState(if (shown) 1f else 0f, motion(spring(stiffness = 600f)), label = "transport")
    val touchable by remember { derivedStateOf { at.value > 0.01f } }
    val canRestart by remember { derivedStateOf { position.longValue > 4000 } }
    // Gone, not only unseen: a tap there is the picture's.
    if (!touchable) return
    Row(
        modifier.graphicsLayer { val t = at.value; alpha = t; scaleX = 0.92f + 0.08f * t; scaleY = scaleX },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (space.fullscreen) 44.dp else if (steps == null) 30.dp else 10.dp),
    ) {
        val queued = queue.size > 1
        if (queued) OverlayButton(OrielIcons.Previous, "Previous", size = 48.dp, iconSize = 30.dp, enabled = hasPrevious || canRestart, onClick = {
            haptics.play(Haptic.SkipPrevious); connection.previous(); stay()
        })
        steps?.let { StepButton(-1, it) { connection.seekBy(-it * 1000L); stay() } }
        PlayButton(app, stay)
        steps?.let { StepButton(1, it) { connection.seekBy(it * 1000L); stay() } }
        if (queued) OverlayButton(OrielIcons.Next, "Next", size = 48.dp, iconSize = 30.dp, enabled = hasNext, onClick = {
            haptics.play(Haptic.SkipNext); connection.next(); stay()
        })
    }
}

private enum class Centre { Loading, Replay, Pause, Play }

private val PLAY_SIZE = 68.dp

/** Spinner, play, pause and replay, scaling into each other on a disc that stays. */
@Composable
private fun PlayButton(app: AppState, stay: () -> Unit) {
    val connection = app.connection
    val haptics = rememberHaptics()
    val playing by connection.playWhenReady.collectAsState()
    val buffering by connection.buffering.collectAsState()
    val ended by connection.ended.collectAsState()
    val reduce = LocalReduceAnimation.current
    val centre = when { buffering -> Centre.Loading; ended -> Centre.Replay; playing -> Centre.Pause; else -> Centre.Play }
    val press = { haptics.play(if (playing) Haptic.Pause else Haptic.Resume); connection.togglePlay(); stay() }
    // Loading still answers a tap: it pauses (or plays) as the button it covers would.
    val name = when (centre) {
        Centre.Loading -> if (playing) "Loading. Pause" else "Loading. Play"
        Centre.Replay -> "Replay"; Centre.Pause -> "Pause"; Centre.Play -> "Play"
    }
    Box(
        Modifier.size(PLAY_SIZE)
            .clearAndSetSemantics { contentDescription = name; role = Role.Button; onClick { press(); true } }
            .pressClickable(haptic = null, onClick = press)
            .liquidGlassPlayButton(),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            centre,
            transitionSpec = {
                if (reduce) EnterTransition.None togetherWith ExitTransition.None
                else (fadeIn(tween(140)) + scaleIn(spring(dampingRatio = 0.7f, stiffness = 700f), initialScale = 0.6f))
                    .togetherWith(fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.6f))
                    .using(SizeTransform(clip = false))
            },
            contentAlignment = Alignment.Center, label = "centre",
        ) { c ->
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                val icon = when (c) { Centre.Loading -> null; Centre.Replay -> OrielIcons.Replay; Centre.Pause -> OrielIcons.Pause; Centre.Play -> OrielIcons.Play }
                if (icon == null) ActivityIndicator(size = 34.dp, color = Color.White)
                else androidx.compose.material3.Icon(icon, null, tint = Color.White, modifier = Modifier.size(40.dp))
            }
        }
    }
}

/** What the bottom of the picture needs from the controls around it. */
internal class BottomActions(val onChapters: () -> Unit, val onNext: () -> Unit, val onFullscreen: () -> Unit, val stay: () -> Unit, val keep: () -> Unit)

/**
 * The time, the chapter, the speed and the way to fullscreen over the scrubber. The preview rises
 * in the row's place while scrubbing, and the speed's ruler while [rail] is on.
 */
@Composable
internal fun BottomBar(
    app: AppState,
    position: MutableLongState,
    scrub: Scrub,
    ruler: RulerState,
    rail: Boolean,
    setRail: (Boolean) -> Unit,
    space: ControlSpace,
    does: BottomActions,
    modifier: Modifier = Modifier,
) {
    val connection = app.connection
    val duration by connection.duration.collectAsState()
    val isLive by connection.isLive.collectAsState()
    val watch by app.watch.state.collectAsState()
    val chapters = watch.page?.chapters.orEmpty()
    val heatmap = remember(watch.video?.id, watch.page?.heatmap) {
        val ext = watch.video?.id?.takeIf { ExternalStreams.isExternalId(it) }
            ?.let { ExternalStreams.lookup(ExternalStreams.tokenOf(it))?.heatmap }
        watch.page?.heatmap?.takeIf { it.size >= 4 } ?: ext.orEmpty()
    }
    Box(modifier.fillMaxWidth().padding(start = space.gutter, end = space.gutter, bottom = space.foot)) {
        val rowShown = !scrub.on && !rail
        val row = animateFloatAsState(if (rowShown) 1f else 0f, motion(spring(stiffness = 900f)), label = "bottomRow")
        Row(
            // Over the scrubber, whose touch area reaches up under it.
            Modifier.zIndex(1f).align(Alignment.BottomStart).padding(bottom = space.rowFoot).fillMaxWidth().heightIn(min = 44.dp).graphicsLayer { alpha = row.value }
                .then(if (rowShown) Modifier else Modifier.clearAndSetSemantics {}),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isLive) LiveBadge(connection, rowShown, Modifier.weight(1f))
            else TimeAndChapter(app, position, duration, chapters, rowShown, Modifier.weight(1f)) { does.keep(); does.onChapters() }
            if (!isLive) {
                val repeat by connection.repeat.collectAsState()
                val looping = repeat == Player.REPEAT_MODE_ONE
                OverlayButton(
                    Glyphs.LoopOne, if (looping) "Loop on" else "Loop off",
                    onClick = { connection.toggleLoop(); does.stay() },
                    iconSize = 21.dp, enabled = rowShown, dimmed = !looping,
                )
            }
            if (!isLive) SpeedPill(ruler, rowShown, does.keep, setRail)
            if (space.fullscreen) OverlayButton(
                OrielIcons.Playlist, "What's next", does.onNext,
                iconSize = 25.dp, enabled = rowShown, dimmed = false, modifier = Modifier.offset(x = GLYPH_OVERHANG / 2),
            )
            OverlayButton(
                if (space.fullscreen) OrielIcons.FullscreenExit else OrielIcons.Fullscreen, if (space.fullscreen) "Exit full screen" else "Full screen",
                does.onFullscreen, iconSize = 27.dp, enabled = rowShown, dimmed = false, modifier = Modifier.offset(x = GLYPH_OVERHANG),
            )
        }
        if (scrub.on) ScrubRise(app, scrub, chapters, Modifier.align(Alignment.BottomStart).padding(bottom = space.barMiddle + if (heatmap.size >= 4) 36.dp else 14.dp), if (space.fullscreen) 208.dp else 148.dp)
        androidx.compose.animation.AnimatedVisibility(
            rail && !isLive, Modifier.zIndex(2f).align(Alignment.BottomCenter).padding(bottom = space.barMiddle + 14.dp).widthIn(max = 460.dp),
            enter = enterMotion(fadeIn(tween(120)) + scaleIn(spring(dampingRatio = 0.8f, stiffness = 700f), initialScale = 0.94f)), exit = exitMotion(fadeOut(tween(120))),
        ) { SpeedCapsule(ruler, Modifier.fillMaxWidth()) { ruler.goTo(1f) } }
        if (!isLive) Scrubber(app, connection, position, scrub, duration, chapters, heatmap, space, does, Modifier.align(Alignment.BottomStart))
    }
}

/** The frame under the finger, above the thumb and kept inside the picture at the ends; read in layout, so a drag recomposes the preview alone. */
@Composable
private fun ScrubRise(app: AppState, scrub: Scrub, chapters: List<Chapter>, modifier: Modifier, width: Dp) {
    val storyboard by app.watch.storyboard.collectAsState()
    val watch by app.watch.state.collectAsState()
    val duration by app.connection.duration.collectAsState()
    val extEntry = remember(watch.video?.id) {
        val vid = watch.video?.id
        if (ExternalStreams.isExternalId(vid)) {
            ExternalStreams.lookup(ExternalStreams.tokenOf(vid!!))
        } else null
    }
    Column(
        modifier.fillMaxWidth().layout { m, c ->
            val p = m.measure(c.copy(minWidth = 0))
            val x = (scrub.value * c.maxWidth - p.width / 2f).coerceIn(0f, (c.maxWidth - p.width).coerceAtLeast(0).toFloat())
            layout(c.maxWidth, p.height) { p.place(x.toInt(), 0) }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ScrubPreview(
            storyboard = storyboard,
            positionMs = { scrub.moment() },
            chapter = { chapterAt(chapters, scrub.moment())?.title },
            width = width,
            previewThumbnails = extEntry?.previewThumbnails.orEmpty(),
            fallbackThumbnail = extEntry?.thumbnail ?: watch.video?.thumbnail,
            durationMs = duration.coerceAtLeast(0L),
            originMs = scrub.fromMs,
            streamUrl = extEntry?.url,
            streamHeaders = extEntry?.headers.orEmpty(),
            videoId = watch.video?.id,
        )
        if (scrub.fine) Text(
            "Fine", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = Color.Black,
            modifier = Modifier.padding(top = 3.dp).clip(CircleShape).background(Color.White).padding(horizontal = 9.dp, vertical = 1.dp),
        )
    }
}

/** The scrubber, in its own scope so the position's ticks recompose nothing around it. */
@Composable
private fun Scrubber(
    app: AppState,
    connection: PlayerConnection,
    position: MutableLongState,
    scrub: Scrub,
    duration: Long,
    chapters: List<Chapter>,
    heatmap: List<Float>,
    space: ControlSpace,
    does: BottomActions,
    modifier: Modifier,
) {
    val haptics = rememberHaptics()
    val buffering by connection.buffering.collectAsState()
    val segments by connection.segments.collectAsState()
    val seekColor by app.graph.settings.state.collectSlice { it.seekbarColor }
    val thumbUri by app.graph.settings.state.collectSlice { it.seekbarThumbUri }
    val starts = remember(chapters) { chapters.map { it.startMs } }
    val loading by remember(buffering) { derivedStateOf { buffering && position.longValue == 0L } }
    val begin by rememberUpdatedState { if (!scrub.on) scrub.begin(connection.position(), duration, chapters) }
    ThinSlider(
        value = { if (scrub.on) scrub.value else if (duration > 0) position.longValue.toFloat() / duration else 0f },
        onValueChange = { begin(); if (scrub.move(it)) haptics.play(Haptic.Tick) },
        modifier = modifier,
        enabled = duration > 0,
        onDragStateChange = { dragging -> if (dragging) { begin(); does.keep() } else { scrub.cancel(); does.stay() } },
        onValueChangeFinished = { scrub.end(duration)?.let { position.longValue = it; connection.seekTo(it) }; haptics.play(Haptic.Select) },
        onFine = { if (it != scrub.fine) { scrub.fine = it; haptics.play(Haptic.Tick) } },
        buffered = { if (duration > 0) connection.bufferedPosition().toFloat() / duration else 0f },
        loading = loading,
        durationMs = duration.coerceAtLeast(0),
        chapterStartsMs = starts,
        segments = segments,
        points = { scrub.points },
        origin = { if (scrub.on) scrub.origin else null },
        idleHeight = if (space.fullscreen) 6.dp else 4.dp,
        activeHeight = if (space.fullscreen) 14.dp else 10.dp,
        touchHeight = if (space.fullscreen) 48.dp else 44.dp,
        middle = space.barMiddle,
        fillColorArgb = seekColor,
        thumbImageUri = thumbUri,
        heatmap = heatmap,
    )
}
