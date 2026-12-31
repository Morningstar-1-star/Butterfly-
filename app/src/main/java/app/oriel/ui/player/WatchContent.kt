package app.oriel.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Item
import app.oriel.core.model.Video
import app.oriel.ui.AppState
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.components.AmbientLight
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.CardSize
import app.oriel.ui.components.ItemRow
import app.oriel.ui.components.LoadingRow
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.Mosaic
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.ScrollMeter
import app.oriel.ui.components.SectionHeader
import app.oriel.ui.components.ShortsStrip
import app.oriel.ui.components.TAB_BAR_HEIGHT
import app.oriel.ui.components.VideoCardSkeleton
import app.oriel.ui.components.VideoRow
import app.oriel.ui.components.feedGutter
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.floatingBarInsets
import app.oriel.ui.components.mosaicItems
import app.oriel.ui.components.toPx
import app.oriel.ui.glass.LocalAppBackdrop
import app.oriel.ui.glass.backdrop.backdrops.layerBackdrop
import app.oriel.ui.glass.backdrop.backdrops.rememberLayerBackdrop
import app.oriel.ui.glass.backdropWanted
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.screens.rememberPageState
import app.oriel.ui.theme.ArtworkPalette
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.smoothstep
import app.oriel.util.Thumbnails
import kotlinx.coroutines.delay

/**
 * The watch page under the video, in the light of its picture: its title, who made it, what it's about,
 * what someone said of it, the playlist being played, and what to watch next, with what can be
 * done with it on a dock over them. What it's about and the comments open as panels, the video playing on above.
 */
@Composable
fun WatchContent(app: AppState, palette: ArtworkPalette, modifier: Modifier = Modifier, split: WatchSplit? = null) {
    val state by app.watch.state.collectAsState()
    val video = state.video ?: return
    // Built over a few frames, top first: all at once, it would hold up the flight it arrives in.
    var built by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (built < BUILD_STEPS) { withFrameNanos { }; built++ } }
    if (built == 0) return
    var commentsOpen by rememberSaveable(video.id) { mutableStateOf(false) }
    var aboutOpen by rememberSaveable(video.id) { mutableStateOf(false) }
    var transcriptOpen by rememberSaveable(video.id) { mutableStateOf(false) }
    var chatOpen by rememberSaveable(video.id) { mutableStateOf(false) }
    var queueOpen by rememberSaveable(video.id) { mutableStateOf(false) }
    val isPlaying by app.connection.isPlaying.collectAsState()
    val ambientMode by app.graph.settings.state.collectSlice { it.ambientMode }
    val queue by app.connection.queue.collectAsState()
    val listState = rememberPageState()
    val relatedState = rememberPageState()
    LaunchedEffect(video.id) { listState.scrollToItem(0); relatedState.scrollToItem(0) }
    // The page outlives its visit; the panels over it don't.
    LaunchedEffect(app.sheet) { snapshotFlow { app.sheet.progress.value < 0.01f }.collect { if (it) { commentsOpen = false; aboutOpen = false; transcriptOpen = false; chatOpen = false; queueOpen = false } } }
    // The list that ends in what to watch next: the page's own, or the second pane's.
    val endList = if (split != null) relatedState else listState
    val nearEnd by remember(endList) { derivedStateOf { endList.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= endList.layoutInfo.totalItemsCount - 4 } == true } }
    LaunchedEffect(nearEnd, state.relatedContinuation) { if (nearEnd) app.watch.loadMoreRelated() }
    // Liquid, a panel grows out of the card or the button that opened it and shrinks back into it.
    val morph = remember { PanelMorph() }
    val about = remember { PanelMorph() }
    val transcript = remember { PanelMorph() }
    val chat = remember { PanelMorph() }
    val queueMorph = remember { PanelMorph() }
    val panels = listOf(morph, about, chat, queueMorph)
    val density = LocalDensity.current
    fun PanelMorph.leave(from: String) {
        this.from = boundsOf(from)
        fromCorner = with(density) { (if (from == "dock") TAB_BAR_HEIGHT / 2 else CARD_CORNER).toPx() }
    }
    val openFrom = { from: String ->
        morph.leave(from)
        app.watch.openComments()
        commentsOpen = true
    }
    // The dock and the panel are glass over the page: the page records itself for them, and they stay outside it.
    val backdrop = rememberLayerBackdrop()
    val glass = backdropWanted()
    Box(modifier.fillMaxSize()) {
        Box((if (split != null) Modifier.padding(top = split.videoHeight).width(split.primaryWidth).fillMaxHeight() else Modifier.fillMaxSize())
            .onPlaced { at -> panels.forEach { it.box = at } }) {
            Box(Modifier.fillMaxSize().clipToBounds().then(if (glass) Modifier.layerBackdrop(backdrop) else Modifier).background(palette.background)) {
                // Live cinematic ambient glow sampling the playing video TextureView (ONLY on Watch page).
                val meter = remember(listState) { ScrollMeter(listState) }
                val activeWatch = app.sheet.expanded && !app.sheet.fullscreen
                LiveVideoAmbient(ambientMode, isPlaying, activeWatch, palette.background, meter::px)
                WatchList(app, video, state, palette, listState, related = split == null && built >= BUILD_STEPS,
                    hasMiniQueue = queue.size >= 2,
                    onCard = { key, at -> (if (key == "about") about else morph).cards[key] = at }) { key ->
                    if (key == "about") { about.leave(key); aboutOpen = true } else openFrom(key)
                }
            }
            CompositionLocalProvider(LocalAppBackdrop provides if (glass) backdrop else null) {
                if (built > 1) Column(
                    Modifier.align(Alignment.BottomCenter)
                        .graphicsLayer { alpha = 1f - smoothstep(0.1f, 0.6f, panels.maxOf { it.progress() }) },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MiniQueueBar(app, onExpand = { queueMorph.leave("dock"); queueOpen = true })
                    WatchDock(
                        app, video, state, onComments = { openFrom("dock") }, onChat = { chat.leave("dock"); chatOpen = true },
                        modifier = Modifier.onPlaced { at -> panels.forEach { it.cards["dock"] = at } },
                    )
                }
                state.page?.let { page ->
                    val list = rememberPageState()
                    LaunchedEffect(video.id) { list.scrollToItem(0) }
                    PagePanel("About", null, aboutOpen, about, list, onBack = { aboutOpen = false }, onClose = { aboutOpen = false }) { AboutPanel(app, video, page, list) { transcriptOpen = true } }
                    val words = rememberPageState()
                    PagePanel("Transcript", null, transcriptOpen, transcript, words, { transcriptOpen = false }, { transcriptOpen = false }, line = { false }) { Transcript(app, video, words) }
                    val lines = rememberPageState()
                    page.chatToken?.let { token ->
                        PagePanel("Live chat", null, chatOpen, chat, lines, { chatOpen = false }, { chatOpen = false }, line = { lines.canScrollForward }) { LiveChat(app, token, lines) }
                    }
                }
                val qList = rememberPageState()
                PagePanel("Queue", queue.size.takeIf { it > 1 }?.toString(), queueOpen, queueMorph, qList, onBack = { queueOpen = false }, onClose = { queueOpen = false }, line = { false }) {
                    QueueSheetContent(app)
                }
                CommentsPanel(app, video, commentsOpen, morph) { commentsOpen = false }
            }
        }
        if (split != null) {
            val groups = remember(state.related) { groupRelated(state.related, true) }
            LazyColumn(state = relatedState, modifier = Modifier.fillMaxSize().padding(start = split.primaryWidth), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
                upNext(app, state, palette, rows = true) { relatedItems(groups, palette, true) }
            }
        }
    }
}

/** Whether to have the page made before it's asked for: ready under the finger, and coming back up builds nothing. */
@Composable
internal fun rememberWarm(): Boolean {
    var warm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(1_200); warm = true }
    return warm
}

/** Another video in place of the one shown: its page comes up from below rather than changing under the eye. */
@Composable
private fun Modifier.newPage(id: String): Modifier {
    val reduce = LocalReduceAnimation.current
    val at = remember { Animatable(1f) }
    val shown = remember { arrayOf(id) }
    LaunchedEffect(id) {
        if (shown[0] == id) return@LaunchedEffect
        shown[0] = id
        if (!reduce) { at.snapTo(0f); at.animateTo(1f, Sp.Page.unit) }
    }
    return graphicsLayer {
        alpha = at.value.coerceIn(0f, 1f)
        translationY = (1f - at.value) * 40.dp.toPx()
    }
}

/** The title and what it is; the dock over them; then what to watch next. */
private const val BUILD_STEPS = 3

/** The page itself; [related] when what to watch next follows on it rather than in its own pane. */
@Composable
private fun WatchList(
    app: AppState, video: Video, state: WatchState, palette: ArtworkPalette, list: LazyListState, related: Boolean,
    hasMiniQueue: Boolean = false,
    onCard: (String, LayoutCoordinates) -> Unit, onOpen: (String) -> Unit,
) {
    val page = state.page
    val playlist = page?.playlist
    var playlistOpen by rememberSaveable(playlist?.id) { mutableStateOf(false) }
    var titleDescOpen by rememberSaveable(video.id) { mutableStateOf(false) }
    val current by app.connection.current.collectAsState()
    // Wide screens list what's next as rows: a full-width card would be huge.
    val rows = LocalWindowLayout.current.wide
    val groups = remember(state.related, rows) { groupRelated(state.related, rows) }
    val mosaic = remember(video.id) { Mosaic() }
    val clear = TAB_BAR_HEIGHT + floatingBarInsets.asPaddingValues().calculateBottomPadding() + (if (hasMiniQueue) 84.dp else 24.dp)
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().newPage(video.id), contentPadding = PaddingValues(bottom = clear)) {
        item(key = "title") {
            TitleBlock(
                video, palette,
                description = page?.description,
                expanded = titleDescOpen,
                onToggle = { titleDescOpen = !titleDescOpen },
                onOpenAbout = { onOpen("about") },
            )
        }
        item(key = "channel") { ChannelLine(app, video, page?.subscribersText, palette) }
        item(key = "about") {
            AboutLines(
                video, page, palette,
                Modifier.onPlaced { onCard("about", it) },
                hideLead = titleDescOpen || !page?.description.isNullOrBlank(),
            ) { onOpen("about") }
        }
        if (page != null && page.chapters.size > 1) item(key = "chapters") { ChapterStrip(app, page.chapters, palette) }
        if (page?.commentTeaser != null) item(key = "comments") { CommentsTeaser(page, palette, Modifier.onPlaced { onCard("comments", it) }) { onOpen("comments") } }
        if (playlist != null) playlistPanelItems(app, playlist, current?.id, playlistOpen, { playlistOpen = !playlistOpen }, palette)
        if (related) upNext(app, state, palette, rows) { relatedItems(groups, palette, rows, mosaic) }
    }
}

/**
 * The watch page's two panes on a wide landscape screen: the page lays out as the video's
 * column ([primaryWidth] wide, the picture [videoHeight] tall above its details) beside a column
 * of what to watch next.
 */
class WatchSplit(val videoHeight: androidx.compose.ui.unit.Dp, val primaryWidth: androidx.compose.ui.unit.Dp)

private fun LazyListScope.upNext(app: AppState, state: WatchState, palette: ArtworkPalette, rows: Boolean, items: LazyListScope.() -> Unit) {
    when {
        state.loading -> items(4, key = { "rsk$it" }, contentType = { "skeleton" }) { RelatedSkeleton(rows) }
        state.error != null && state.page == null -> item(key = "error") { MessageState(state.error, action = "Try again", onAction = { app.watch.retry() }) }
        else -> {
            if (state.related.isNotEmpty()) item(key = "next") {
                Text(
                    "Next", style = MaterialTheme.typography.titleLarge, color = palette.onBackground,
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER).padding(top = 14.dp, bottom = 6.dp).semantics { heading() },
                )
            }
            items()
        }
    }
    if (state.loadingMore) item(key = "more") { LoadingRow() }
}

@Composable
private fun CommentsPanel(app: AppState, video: Video, open: Boolean, morph: PanelMorph, onClose: () -> Unit) {
    val talk = app.watch.talk
    val list = rememberPageState()
    LaunchedEffect(video.id) { list.scrollToItem(0) }
    val position = if (open) rememberPosition(app.connection, 500) else null
    val clock = remember(video.id, video.durationSec, position) {
        val length = (video.durationSec ?: 0) * 1000L
        if (length <= 0 || position == null) null else CommentClock(length, position) { app.connection.seekTo(it) }
    }
    val page = app.watch.state.collectAsState().value.page
    // Back steps out one level at a time: the replies, then the panel, and only then (PlayerHost's handler) the watch page.
    val back = { if (talk.state.value.thread != null) talk.closeReplies() else onClose() }
    PagePanel("Comments", page?.commentsCount, open, morph, list, back, onClose) { CommentList(app, talk, list, video.channel?.name, clock) }
}

/** A panel over the page: liquid, out of the card [morph] says and back into it; otherwise up from below. */
@Composable
private fun PagePanel(
    title: String, count: String?, open: Boolean, morph: PanelMorph, list: LazyListState, onBack: () -> Unit, onClose: () -> Unit,
    line: () -> Boolean = { list.canScrollBackward }, content: @Composable () -> Unit,
) {
    // Not in fullscreen, where the panel is hidden and Back leaves it.
    BackHandler(enabled = open && !LocalAppState.current.sheet.fullscreen, onBack)
    val body: @Composable (PanelMorph?) -> Unit = { m -> Panel(title, count, scrolled = line, onClose = onClose, morph = m, content = content) }
    if (LocalLiquidMotion.current && !LocalReduceAnimation.current) {
        LaunchedEffect(open) { morph.run(open) }
        if (morph.shown) {
            val tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.065f).compositeOver(MaterialTheme.colorScheme.background)
            Box(Modifier.fillMaxSize().liquidPanel(morph, PANEL_INSET, PANEL_CORNER, tint)) { body(morph) }
        }
    } else {
        val slide = spring(dampingRatio = 1f, stiffness = 420f, visibilityThreshold = IntOffset.VisibilityThreshold)
        AnimatedVisibility(open, enter = enterMotion(slideInVertically(slide) { it }), exit = exitMotion(slideOutVertically(slide) { it }), modifier = Modifier.fillMaxSize()) { body(null) }
    }
}

/** Consecutive Shorts gathered into a shelf and, unless [rows], consecutive videos into a run; the rest one by one. Keys are ids: a video YouTube lists twice must render once, not crash the list. */
private fun groupRelated(related: List<Item>, rows: Boolean): List<List<Item>> {
    val groups = ArrayList<List<Item>>()
    related.distinctBy { it.id }.forEach { item ->
        val last = groups.lastOrNull()?.first() as? Video
        val joins = item is Video && last != null && last.isShort == item.isShort && (item.isShort || !rows)
        if (joins) groups[groups.lastIndex] = groups.last() + item else groups += listOf(item)
    }
    return groups
}

private fun androidx.compose.foundation.lazy.LazyListScope.relatedItems(groups: List<List<Item>>, palette: ArtworkPalette, rows: Boolean, mosaic: Mosaic = Mosaic()) {
    groups.forEachIndexed { i, group ->
        val first = group.first()
        if (first is Video && first.isShort) {
            item(key = "shorts$i:${first.id}", contentType = "shorts") {
                Column(feedItem().padding(vertical = 8.dp)) {
                    SectionHeader("Shorts", icon = OrielIcons.Shorts, color = palette.onBackground)
                    ShortsStrip(group.filterIsInstance<Video>())
                }
            }
        } else if (first is Video && !rows) {
            mosaicItems("rel$i", group.filterIsInstance<Video>(), mosaic)
        } else {
            item(key = "rel:${first.id}", contentType = first::class.simpleName) {
                Box(feedItem()) {
                    if (first is Video) VideoRow(first, titleColor = palette.onBackground, metaColor = palette.onBackgroundVariant, thumbWidth = 150.dp)
                    else ItemRow(first)
                }
            }
        }
    }
}

@Composable
private fun RelatedSkeleton(rows: Boolean) = if (rows) app.oriel.ui.components.VideoRowSkeleton(0) else VideoCardSkeleton(0, modifier = Modifier.feedGutter())
