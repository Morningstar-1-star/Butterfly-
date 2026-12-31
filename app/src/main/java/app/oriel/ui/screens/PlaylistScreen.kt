package app.oriel.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.AppGraph
import app.oriel.core.model.PlaylistPage
import app.oriel.core.model.Video
import app.oriel.playback.QueueContext
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.ExpandableText
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.HeadAction
import app.oriel.ui.components.ListHead
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.PillAction
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.SwipeToRemove
import app.oriel.ui.components.TextPromptDialog
import app.oriel.ui.components.VideoRow
import app.oriel.ui.components.cardSkeletons
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.listLength
import app.oriel.ui.components.rememberMosaic
import app.oriel.ui.components.rowKeys
import app.oriel.ui.components.toPx
import app.oriel.ui.components.videoCards
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.Haptics
import app.oriel.ui.haptics.rememberHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaylistState(
    val page: PlaylistPage? = null,
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    val error: String? = null,
    val refreshing: Boolean = false,
    /** Play all or Shuffle is fetching the rest of a long playlist first. */
    val fetchingAll: Boolean = false,
)

class PlaylistModel(private val graph: AppGraph, private val id: String) : ViewModel() {
    private val _state = MutableStateFlow(PlaylistState())
    val state: StateFlow<PlaylistState> = _state.asStateFlow()

    private var job: Job? = null
    private var moreJob: Job? = null
    private var allJob: Job? = null

    init { load(false) }

    fun load(fresh: Boolean) {
        // A reload replaces the list: a load, next page or fetch-all still on its way belonged to the old one.
        job?.cancel()
        moreJob?.cancel()
        allJob?.cancel()
        _state.update { it.copy(loading = it.page == null, refreshing = fresh && it.page != null, error = null, loadingMore = false, moreFailed = false, fetchingAll = false) }
        job = viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { graph.yt.playlist(id, fresh) } }
            r.onSuccess { p -> _state.value = PlaylistState(page = p, loading = false) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    graph.notePageFailure("Loading a playlist", e)
                    _state.update { it.copy(loading = false, refreshing = false, error = friendlyError(e)) }
                }
        }
    }

    fun loadMore() {
        val s = _state.value
        val token = s.page?.continuation ?: return
        if (s.loadingMore || s.moreFailed || s.fetchingAll) return
        _state.update { it.copy(loadingMore = true) }
        moreJob = viewModelScope.launch {
            val next = withContext(Dispatchers.IO) { runCatching { graph.yt.more(token) }.getOrNull() }
            _state.update { st ->
                val p = st.page ?: return@update st.copy(loadingMore = false)
                // Reloaded meanwhile: this page followed the old list.
                if (p.continuation != token) return@update st
                // A failed page keeps its token, for the footer's Try again.
                if (next == null) return@update st.copy(loadingMore = false, moreFailed = true)
                val have = p.videos.mapTo(HashSet()) { it.id }
                val more = next.items.filterIsInstance<Video>().filterNot { it.id in have }
                st.copy(loadingMore = false, page = p.copy(videos = p.videos + more, continuation = next.continuation))
            }
        }
    }

    fun retryMore() {
        _state.update { it.copy(moreFailed = false) }
        loadMore()
    }

    /**
     * Every video, following continuations, for Play all / Shuffle on long playlists, then
     * [then] with them. A second tap while it fetches does nothing; the pills show it's busy.
     */
    fun all(then: (List<Video>) -> Unit) {
        if (_state.value.fetchingAll) return
        val start = _state.value.page ?: return
        // This walks the same continuations: a next page landing meanwhile would add them twice.
        moreJob?.cancel()
        _state.update { it.copy(fetchingAll = true, loadingMore = false) }
        allJob = viewModelScope.launch {
            var p = start
            var guard = 0
            while (p.continuation != null && guard++ < 20) {
                val next = withContext(Dispatchers.IO) { runCatching { graph.yt.more(p.continuation!!) }.getOrNull() } ?: break
                val have = p.videos.mapTo(HashSet()) { it.id }
                p = p.copy(videos = p.videos + next.items.filterIsInstance<Video>().filterNot { it.id in have }, continuation = next.continuation)
            }
            _state.update { it.copy(page = p, fetchingAll = false) }
            then(p.videos)
        }
    }
}

@Composable
fun PlaylistScreen(id: String) {
    val app = LocalAppState.current
    val graph = app.graph
    val model: PlaylistModel = viewModel(key = "playlist:$id") { PlaylistModel(graph, id) }
    val state by model.state.collectAsState()
    val saved by graph.library.savedPlaylistIds.collectAsState()
    val page = state.page
    val playlist = page?.playlist
    val context = { QueueContext(title = playlist?.title, playlistId = id) }
    val allDistinct = remember(page?.videos) { page?.videos.orEmpty().distinctBy { it.id } }
    var selectedTag by rememberSaveable(id) { mutableStateOf("All") }
    var selectedSubTag by rememberSaveable(id) { mutableStateOf("All") }
    var searchQuery by rememberSaveable(id) { mutableStateOf("") }
    var tagIndex by remember(id) { mutableStateOf<VideoTagClassifier.Index?>(null) }
    var shown by remember(id) { mutableStateOf(allDistinct) }
    LaunchedEffect(allDistinct) {
        tagIndex = withContext(Dispatchers.Default) { VideoTagClassifier.Index(allDistinct) }
    }
    LaunchedEffect(tagIndex, allDistinct, selectedTag, selectedSubTag, searchQuery) {
        val idx = tagIndex
        shown = if (idx != null) withContext(Dispatchers.Default) { idx.filter(selectedTag, searchQuery, selectedSubTag) } else allDistinct
    }
    val filterTags = tagIndex?.filterTags.orEmpty()
    val subTags = remember(tagIndex, selectedTag) { tagIndex?.subTagsFor(selectedTag).orEmpty() }
    val mosaic = rememberMosaic(id)
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)

    // The whole playlist, not just the part scrolled to so far.
    fun playAll(shuffle: Boolean) = if (selectedTag == "All" && searchQuery.isBlank()) {
        model.all { vids -> app.playPlaylist(vids, 0, context(), shuffle) }
    } else {
        app.playPlaylist(shown, 0, context(), shuffle)
    }

    ListPage(shown.firstOrNull(), { v -> app.playPlaylist(shown, shown.indexOfFirst { it.id == v.id }.coerceAtLeast(0), context()) }) {
        PageScaffold(
            title = playlist?.title ?: "", state = rememberPageState(),
            onBack = app::back,
            refreshing = state.refreshing,
            onRefresh = { model.load(true) },
            onNearEnd = model::loadMore,
            // None until the playlist is in: an empty pill draws as a sliver at the bar's end.
            actions = if (playlist == null) null else ({
                if (id != "WL" && id != "LL") {
                    val isSaved = id in saved
                    PillAction(if (isSaved) OrielIcons.Check else OrielIcons.Add, if (isSaved) "Remove from library" else "Save to library") { graph.actions.toggleSaved(playlist) }
                }
                PillAction(OrielIcons.Share, "Share") { app.share(playlist) }
            }),
        ) {
            if (playlist != null) item(key = "head", contentType = "head") {
                val able = shown.isNotEmpty() && !state.fetchingAll
                Column {
                    ListHead(listOfNotNull(playlist.owner?.name, if (selectedTag == "All" && searchQuery.isBlank()) page.metadata.firstOrNull() ?: playlist.countText else listLength(shown)).joinToString(" · "), listOf(
                        HeadAction("Shuffle", OrielIcons.Shuffle, enabled = able) { playAll(true) },
                        HeadAction("Play all", OrielIcons.Play, filled = true, enabled = able) { playAll(false) },
                    ))
                    page.description?.takeIf { it.isNotBlank() }?.let {
                        ExpandableText(it, Modifier.padding(horizontal = PAGE_GUTTER).padding(bottom = 10.dp).fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant, collapsedLines = 2)
                    }
                }
            }
            if (allDistinct.isNotEmpty()) {
                item(key = "pl-search", contentType = "search") {
                    SearchField(
                        searchQuery,
                        { searchQuery = it },
                        { },
                        Modifier.padding(horizontal = FEED_GAP, vertical = 4.dp),
                        placeholder = "Search title, channel, or tag",
                        shape = CircleShape,
                        fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    )
                }
                if (filterTags.size > 1) {
                    item(key = "pl-tags", contentType = "tags") {
                        Column {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = FEED_GAP, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                filterTags.forEach { tag ->
                                    ChoiceChip(tag, selected = selectedTag == tag) {
                                        selectedTag = tag
                                        selectedSubTag = "All"
                                    }
                                }
                            }
                            AnimatedVisibility(visible = subTags.size > 1) {
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = FEED_GAP).padding(bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    subTags.forEach { sub ->
                                        ChoiceChip(sub, selected = selectedSubTag == sub) { selectedSubTag = sub }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (page != null && state.error != null && !state.refreshing) item(key = "notice") { NoticeRow(state.error!!, action = "Try again", onAction = { model.load(true) }) }
            when {
                state.loading -> cardSkeletons(4, columns, mosaic.layout)
                state.error != null && page == null -> item(key = "error") { MessageState(state.error!!, action = "Try again", onAction = { model.load(true) }) }
                page != null && shown.isEmpty() -> item(key = "empty", contentType = "message") {
                    MessageState(
                        if (allDistinct.isEmpty()) "This playlist is empty."
                        else if (searchQuery.isNotBlank()) "No videos match “${searchQuery.trim()}”."
                        else "No videos match \"$selectedTag\".",
                    )
                }
                page != null -> videoCards("pl", shown, mosaic, columns)
            }
            moreFooter(state.loadingMore, state.moreFailed, model::retryMore)
        }
    }
}

@Composable
fun LocalPlaylistScreen(id: String) {
    val app = LocalAppState.current
    val graph = app.graph
    val found by graph.library.state.collectSlice { s -> s.localPlaylists.firstOrNull { it.id == id } }
    val playlist = found ?: run {
        PageScaffold(title = "Playlist", state = rememberPageState(), onBack = app::back) { item(key = "gone", contentType = "message") { MessageState("This playlist was deleted.") } }
        return
    }
    val context = remember(playlist.name) { QueueContext(title = playlist.name) }
    var editing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val drag = rememberRowDrag(playlist.videos) { from, to -> graph.library.moveInLocalPlaylist(id, from, to) }
    val shown = drag.shown
    val keys = remember(shown) { rowKeys(shown) }
    var selectedTag by rememberSaveable(id) { mutableStateOf("All") }
    var selectedSubTag by rememberSaveable(id) { mutableStateOf("All") }
    var searchQuery by rememberSaveable(id) { mutableStateOf("") }
    var tagIndex by remember(id) { mutableStateOf<VideoTagClassifier.Index?>(null) }
    var cards by remember(id) { mutableStateOf(playlist.videos.distinctBy { it.id }) }
    LaunchedEffect(playlist.videos) {
        tagIndex = withContext(Dispatchers.Default) { VideoTagClassifier.Index(playlist.videos.distinctBy { it.id }) }
    }
    LaunchedEffect(tagIndex, playlist.videos, selectedTag, selectedSubTag, searchQuery) {
        val idx = tagIndex
        cards = if (idx != null) withContext(Dispatchers.Default) { idx.filter(selectedTag, searchQuery, selectedSubTag) } else playlist.videos.distinctBy { it.id }
    }
    val filterTags = tagIndex?.filterTags.orEmpty()
    val localSubTags = remember(tagIndex, selectedTag) { tagIndex?.subTagsFor(selectedTag).orEmpty() }
    val mosaic = rememberMosaic(id)
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)
    ListPage(cards.firstOrNull(), { v -> app.playPlaylist(cards, cards.indexOfFirst { it.id == v.id }.coerceAtLeast(0), context) }) {
        PageScaffold(
            title = playlist.name, state = rememberPageState(),
            onBack = app::back,
            actions = {
                if (playlist.videos.isNotEmpty()) PillAction(if (editing) OrielIcons.Check else OrielIcons.Reorder, if (editing) "Done" else "Reorder") { editing = !editing }
                PillAction(OrielIcons.Edit, "Rename") { renaming = true }
                PillAction(OrielIcons.Delete, "Delete playlist") { confirmDelete(app, id, playlist.name, after = app::back) }
            },
        ) {
            if (playlist.videos.isEmpty()) {
                item(key = "empty", contentType = "message") { MessageState("Save videos here from their ⋯ menu or the watch page's Save button.") }
                return@PageScaffold
            }
            if (!editing) {
                item(key = "local-search", contentType = "search") {
                    SearchField(
                        searchQuery,
                        { searchQuery = it },
                        { },
                        Modifier.padding(horizontal = FEED_GAP, vertical = 4.dp),
                        placeholder = "Search title, channel, or tag",
                        shape = CircleShape,
                        fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    )
                }
                if (filterTags.size > 1) {
                    item(key = "local-tags", contentType = "tags") {
                        Column {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = FEED_GAP, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                filterTags.forEach { tag ->
                                    ChoiceChip(tag, selected = selectedTag == tag) {
                                        selectedTag = tag
                                        selectedSubTag = "All"
                                    }
                                }
                            }
                            AnimatedVisibility(visible = localSubTags.size > 1) {
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = FEED_GAP).padding(bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    localSubTags.forEach { sub ->
                                        ChoiceChip(sub, selected = selectedSubTag == sub) { selectedSubTag = sub }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "head", contentType = "head") {
                val activeList = if (editing) playlist.videos else cards
                ListHead(listLength(activeList), listOf(
                    HeadAction("Shuffle", OrielIcons.Shuffle, enabled = activeList.isNotEmpty()) { app.playPlaylist(activeList, 0, context, shuffle = true) },
                    HeadAction("Play all", OrielIcons.Play, filled = true, enabled = activeList.isNotEmpty()) { app.playPlaylist(activeList, 0, context) },
                ))
            }
            if (!editing) {
                if (cards.isEmpty()) {
                    item(key = "no-match", contentType = "message") {
                        MessageState(if (searchQuery.isNotBlank()) "No videos match “${searchQuery.trim()}”." else "No videos match \"$selectedTag\".")
                    }
                    return@PageScaffold
                }
                return@PageScaffold videoCards("local", cards, mosaic, columns)
            }
            // Rows to take in hand: dragged by the handle, swiped away.
            itemsIndexed(shown, key = { i, _ -> keys[i] }, contentType = { _, _ -> "row" }) { i, v ->
                val key = keys[i]
                SwipeToRemove({ graph.library.removeFromLocalPlaylist(id, v.id) }, with(drag) { (if (held == key) Modifier.lifted() else feedItem()).measured(key) }) {
                    VideoRow(v, index = i + 1, onClick = { app.playPlaylist(playlist.videos, i, context) }, trailing = {
                        Icon(OrielIcons.DragHandle, "Move", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(44.dp).padding(10.dp).let { with(drag) { it.handle(key) } })
                    })
                }
            }
        }
    }
    if (renaming) TextPromptDialog("Rename playlist", playlist.name, "Save", onDismiss = { renaming = false }) { name ->
        graph.library.renameLocalPlaylist(id, name); renaming = false
    }
}

/** While a row is held, the list is reordered here as the finger moves and written once on release. */
@Stable
private class RowDrag(private val scope: CoroutineScope, private val haptics: Haptics) {
    var saved: List<Video> = emptyList()
    var onMove: (Int, Int) -> Unit = { _, _ -> }
    private var working by mutableStateOf<List<Video>>(emptyList())
    var held by mutableStateOf<String?>(null)
        private set
    private val offset = Animatable(0f)
    private val heights = HashMap<String, Int>()
    private var from = -1
    val shown: List<Video> get() = if (held != null) working else saved

    fun Modifier.lifted(): Modifier = zIndex(1f).graphicsLayer {
        translationY = offset.value
        scaleX = 1.03f; scaleY = 1.03f
        shadowElevation = 18.dp.toPx()
        shape = RoundedCornerShape(12.dp)
        clip = true
    }

    fun Modifier.measured(key: String): Modifier = onSizeChanged { heights[key] = it.height }

    /** The row lifts, follows the finger, and the others step aside as it passes their middles. */
    fun Modifier.handle(key: String): Modifier = pointerInput(key) {
        detectDragGestures(
            onDragStart = {
                working = saved
                from = rowKeys(saved).indexOf(key)
                held = key
                haptics.play(Haptic.Tick)
            },
            onDragEnd = {
                val to = rowKeys(working).indexOf(key)
                if (from >= 0 && to >= 0 && to != from) onMove(from, to)
                scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 600f)); held = null }
                haptics.play(Haptic.Select)
            },
            onDragCancel = { scope.launch { offset.animateTo(0f); held = null } },
        ) { change, amount -> change.consume(); drag(key, amount.y) }
    }

    private fun drag(key: String, dy: Float) {
        var y = offset.value + dy
        val at = rowKeys(working).indexOf(key)
        val h = (heights[key] ?: 1).toFloat()
        val to = if (y > h / 2 && at < working.lastIndex) at + 1 else if (y < -h / 2 && at > 0) at - 1 else at
        if (to != at) {
            working = working.toMutableList().apply { add(to, removeAt(at)) }
            y -= (to - at) * h
            haptics.play(Haptic.Tick)
        }
        scope.launch { offset.snapTo(y) }
    }
}

@Composable
private fun rememberRowDrag(videos: List<Video>, onMove: (Int, Int) -> Unit): RowDrag {
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    return remember { RowDrag(scope, haptics) }.also { it.saved = videos; it.onMove = onMove }
}
