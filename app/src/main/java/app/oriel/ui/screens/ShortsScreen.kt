package app.oriel.ui.screens

import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.oriel.core.model.ShortInfo
import app.oriel.core.model.ShortSound
import app.oriel.core.model.Video
import app.oriel.playback.WatchReporter
import app.oriel.playback.isUnderWay
import app.oriel.ui.AppState
import app.oriel.ui.BackSwipe
import app.oriel.ui.LiquidPage
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.components.ActionsDock
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.DockAction
import app.oriel.ui.components.GlassCircleButton
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.TAB_BAR_HEIGHT
import app.oriel.ui.components.floatingBarInsets
import app.oriel.ui.glass.LocalAppBackdrop
import app.oriel.ui.glass.backdrop.backdrops.layerBackdrop
import app.oriel.ui.glass.backdrop.backdrops.rememberLayerBackdrop
import app.oriel.ui.glass.backdropWanted
import app.oriel.ui.navigation.ShortsRoute
import app.oriel.ui.theme.DarkIsland
import app.oriel.ui.theme.DropletShape
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.midFlight
import app.oriel.ui.theme.smoothstep
import kotlinx.coroutines.delay

/** A Short on its own page, which has no edge of its own while the Short is still a drop growing out of its poster. */
@Composable
internal fun ShortPage(swipe: BackSwipe, route: ShortsRoute) {
    val cut = remember { mutableStateOf<DropletShape?>(null) }
    LiquidPage(swipe, shaped = { cut.value != null }) {
        CompositionLocalProvider(LocalDrop provides cut) { ShortsScreen(route.startId, route.queue) }
    }
}

/** The drop a Short is while it grows; null once it fills its page. */
private val LocalDrop = staticCompositionLocalOf { mutableStateOf<DropletShape?>(null) }

@kotlin.OptIn(ExperimentalFoundationApi::class)
@OptIn(UnstableApi::class)
@Composable
fun ShortsScreen(startId: String?, queue: List<String> = emptyList()) {
    val app = LocalAppState.current
    val graph = app.graph
    val model: ShortsModel = viewModel(key = "shorts:$startId:${graph.account.active.collectAsState().value.id}") { ShortsModel(graph, startId, queue) }
    val ids by model.ids.collectAsState()
    val infos by model.info.collectAsState()
    val error by model.error.collectAsState()
    val metered by graph.network.metered.collectAsState()
    val height = shortHeight(graph, metered)
    val playback = rememberShortsPlayback(app, height)
    LaunchedEffect(height) { playback.cap(height) }
    val player = playback.player
    val pager = rememberPagerState { ids.size }
    // Liquid motion: the page grows out of the Short tapped to open it.
    val liquid = LocalLiquidMotion.current && !LocalReduceAnimation.current
    val shown by rememberShownPage(pager)
    val origin = remember { app.takeShortOrigin() }
    val grow = remember { Animatable(if (origin != null) 0f else 1f) }
    LaunchedEffect(Unit) { if (grow.value < 1f) { if (liquid) grow.animateTo(1f, Sp.Player.unit) else grow.snapTo(1f) } }
    val boxCoords = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    var commentsFor by remember { mutableStateOf<ShortInfo?>(null) }
    var soundFor by remember { mutableStateOf<ShortSound?>(null) }
    var playing by remember { mutableStateOf(false) }
    var watching by remember { mutableStateOf(false) }
    val reporter = remember { WatchReporter(graph) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (!isPlaying) reporter.paused(player.currentPosition)
            }

            override fun onEvents(player: Player, events: Player.Events) { watching = player.isUnderWay }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            reporter.close()
        }
    }
    // A signed-in viewing reaches YouTube's history as a Short, as the main player's do.
    LaunchedEffect(playing) {
        while (playing) {
            player.currentMediaItem?.mediaId?.let { reporter.playing(it, player.currentPosition, short = true) }
            delay(1_000)
        }
    }

    // The main player rests while Shorts play.
    LaunchedEffect(Unit) { app.connection.pause(); graph.telemetry.track("shorts_open") }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> player.pause()
                Lifecycle.Event.ON_RESUME -> playback.resume()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(shown, ids.size) {
        val id = ids.getOrNull(shown) ?: return@LaunchedEffect
        // The short swiped away is over: its viewing is reported before the next one's begins.
        if (playback.player.currentMediaItem?.mediaId != id) reporter.finish()
        playback.show(ids, shown)
        model.loadInfo(id)
        ids.drop(shown + 1).take(4).forEach { model.loadInfo(it) }
        if (shown >= ids.size - 6) model.loadMore()
    }

    // Into history as soon as it's shown, then again with its title once that's known (which can be
    // after it starts playing, or never if it's swiped past first): a short skipped through still counts as seen.
    val shownId = ids.getOrNull(shown)
    val shownTitle = shownId?.let { infos[it]?.title }
    LaunchedEffect(shownId, shownTitle) {
        if (shownId == null || graph.settings.current.pauseHistory) return@LaunchedEffect
        // Without a title, an entry that already has one is left as it is.
        if (shownTitle == null && graph.library.state.value.history.any { it.video.id == shownId }) return@LaunchedEffect
        graph.library.addHistory(Video(shownId, shownTitle.orEmpty(), channel = infos[shownId]?.channel, isShort = true))
    }

    val barArea = floatingBarInsets.asPaddingValues().calculateBottomPadding() + 2.dp + TAB_BAR_HEIGHT + 4.dp
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val glass = backdropWanted()
    val backdrop = rememberLayerBackdrop()
    DarkIsland {
        val density = LocalDensity.current
        val cut = LocalDrop.current
        Box(
            Modifier
                .fillMaxSize()
                .then(if (watching) Modifier.keepScreenOn() else Modifier)
                .onPlaced { boxCoords[0] = it }
                .then(
                    if (origin != null && liquid) Modifier.graphicsLayer {
                        // Out of the tapped poster as a drop: from its rect and corner to the page,
                        // corners rounding and sides swelling on the way, over-filling a touch.
                        val f = grow.value
                        if (f >= 0.9995f && !grow.isRunning) { cut.value = null; return@graphicsLayer }
                        val b = origin.bounds
                        val w = size.width
                        val h = size.height
                        // Read live: the page may be sliding in under it, and the poster stays put.
                        val at = boxCoords[0]?.takeIf { it.isAttached }?.positionInWindow() ?: androidx.compose.ui.geometry.Offset.Zero
                        val l = lerp(b.left - at.x, 0f, f)
                        val t = lerp(b.top - at.y, 0f, f)
                        val sx = lerp(b.width / w, 1f, f).coerceAtLeast(0.01f)
                        val sy = lerp(b.height / h, 1f, f).coerceAtLeast(0.01f)
                        transformOrigin = TransformOrigin(0f, 0f)
                        translationX = l
                        translationY = t
                        scaleX = sx
                        scaleY = sy
                        val swell = midFlight(f)
                        val r = lerp(origin.corner, 0f, smoothstep(0.55f, 1f, f)) + swell * with(density) { 22.dp.toPx() }
                        cut.value = DropletShape(r / sx, r / sy, side = swell * with(density) { 8.dp.toPx() } / sx, ends = swell * with(density) { 18.dp.toPx() } / sy)
                    }.drawWithContent {
                        val shape = cut.value
                        if (shape == null) drawContent() else with(shape) { clipTo { this@drawWithContent.drawContent() } }
                    }.graphicsLayer { } else Modifier,
                )
                .background(Color.Black),
        ) {
            Box(Modifier.fillMaxSize().then(if (glass) Modifier.layerBackdrop(backdrop) else Modifier)) { when {
                ids.isEmpty() && error != null -> MessageState(error!!, Modifier.align(Alignment.Center), action = "Try again", onAction = model::retry)
                ids.isEmpty() -> ActivityIndicator(Modifier.align(Alignment.Center), size = 30.dp, color = Color.White)
                else -> androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    // On a wide screen the short keeps its portrait shape, centred on black, rather than stretching across it.
                    val column = if (LocalWindowLayout.current.wide) minOf(maxWidth, (if (maxHeight > 600.dp) maxHeight - barArea else maxHeight) * 9f / 16f) else maxWidth
                    val room = ShortRoom(column, maxHeight, barArea, status)
                    VerticalPager(
                    pager,
                    Modifier.width(column).fillMaxHeight(),
                    key = { ids[it] },
                    beyondViewportPageCount = 1,
                    flingBehavior = shortsFling(pager, liquid),
                ) { page ->
                    val id = ids[page]
                    Box(if (liquid) Modifier.stacked(pager, page) else Modifier) { ShortPage(
                        app, id, infos[id], playback, active = page == shown,
                        room = room, past = { pager.past(page) }, moving = { pager.isScrollInProgress },
                        onSound = { soundFor = it },
                    ) }
                    }
                }
            } }
            CompositionLocalProvider(LocalAppBackdrop provides if (glass) backdrop else null) {
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    GlassCircleButton(OrielIcons.Collapse, "Close", { app.back() }, iconSize = 26.dp)
                    shownId?.let { id -> GlassCircleButton(OrielIcons.More, "More", { app.sheetItem = shortVideo(id, infos[id]) }) }
                }
                shownId?.let { id -> ShortDock(app, id, infos[id], Modifier.align(Alignment.BottomCenter)) { commentsFor = it } }
            }
        }
        commentsFor?.let { info -> ShortCommentsSheet(app, info) { commentsFor = null } }
        soundFor?.let { sound -> SoundSheet(app, sound) { soundFor = null } }
    }
}

private fun shortVideo(id: String, info: ShortInfo?) = Video(id, info?.title.orEmpty(), channel = info?.channel, isShort = true)

/** What can be done with the Short on screen, and its comments. */
@Composable
private fun ShortDock(app: AppState, id: String, info: ShortInfo?, modifier: Modifier, onComments: (ShortInfo) -> Unit) {
    val actions = app.graph.actions
    val liked = id in app.graph.library.likedIds.collectAsState().value
    val disliked = id in app.graph.library.dislikedIds.collectAsState().value
    val video = remember(id, info) { shortVideo(id, info) }
    ActionsDock(
        listOf(
            DockAction(OrielIcons.Like, if (liked) "Liked" else "Like", info?.likeCount, liked, OrielIcons.Liked) { actions.toggleLike(video) },
            DockAction(OrielIcons.Dislike, "Dislike", on = disliked, filled = OrielIcons.Disliked) { actions.toggleDislike(video) },
            DockAction(OrielIcons.Save, "Save") { app.saveTarget = video },
            DockAction(OrielIcons.Share, "Share") { app.share(video) },
        ),
        DockAction(OrielIcons.Comments, "Comments", info?.commentsCount, enabled = info?.commentsToken != null) { info?.let(onComments) },
        modifier,
    )
}
