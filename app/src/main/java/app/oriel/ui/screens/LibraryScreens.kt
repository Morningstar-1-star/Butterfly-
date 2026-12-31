package app.oriel.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import app.oriel.sources.ExternalStreams
import app.oriel.sources.HomeSourceMixer
import app.oriel.ui.components.ChoiceChip
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.AppGraph
import app.oriel.core.Topic
import app.oriel.core.YouTube
import app.oriel.core.model.Feed
import app.oriel.core.model.Playlist
import app.oriel.core.model.Video
import app.oriel.data.WatchEntry
import app.oriel.playback.QueueContext
import app.oriel.ui.AlertAction
import app.oriel.ui.AlertSpec
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ChannelRow
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.FeedLayoutAction
import app.oriel.ui.components.HeadAction
import app.oriel.ui.components.ListHead
import app.oriel.ui.components.LocalAmbient
import app.oriel.ui.components.LocalPlayFrom
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.Mosaic
import app.oriel.ui.components.NewPlaylistDialog
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PlaylistTile
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.SectionHeader
import app.oriel.ui.components.SegmentedControl
import app.oriel.ui.components.cardSkeletons
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.feedShelves
import app.oriel.ui.components.gridItems
import app.oriel.ui.components.lead
import app.oriel.ui.components.listLength
import app.oriel.ui.components.rememberMosaic
import app.oriel.ui.components.videoCards
import app.oriel.util.Thumbnails
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** With how far in it was left, in whole percent: a resume point moving a few seconds doesn't redraw its card. */
internal fun Video.resumed(positionMs: Long?): Video {
    val length = durationSec ?: 0
    return if (positionMs != null && length > 0) copy(progress = ((positionMs / 10f / length).toInt() / 100f).coerceIn(0f, 1f)) else this
}

/** Playing from whichever is tapped; ambient glow stays exclusively on video playback. */
@Composable
internal fun ListPage(first: Video?, playFrom: ((Video) -> Unit)?, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalPlayFrom provides playFrom, content = content)

/** A list of videos kept on this device, played from any of them; shared by Watch later and Liked. */
@Composable
private fun VideoListScreen(title: String, videos: List<Video>, empty: String, emptyIcon: ImageVector) {
    val app = LocalAppState.current
    val context = remember(title) { QueueContext(title = title) }
    val shown = remember(videos) { videos.distinctBy { it.id } }
    val mosaic = rememberMosaic(title)
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)
    ListPage(shown.firstOrNull(), { v -> app.playPlaylist(shown, shown.indexOfFirst { it.id == v.id }.coerceAtLeast(0), context) }) {
        PageScaffold(title = title, state = rememberPageState(), onBack = app::back, actions = { FeedLayoutAction() }) {
            if (shown.isEmpty()) {
                item(key = "empty", contentType = "message") { MessageState(empty, icon = emptyIcon) }
                return@PageScaffold
            }
            item(key = "head", contentType = "head") {
                ListHead(listLength(shown), listOf(
                    HeadAction("Shuffle", OrielIcons.Shuffle) { app.playPlaylist(shown, 0, context, shuffle = true) },
                    HeadAction("Play all", OrielIcons.Play, filled = true) { app.playPlaylist(shown, 0, context) },
                ))
            }
            videoCards("list", shown, mosaic, columns)
        }
    }
}

@Composable
fun WatchLaterScreen() {
    val videos by LocalAppState.current.graph.library.state.collectSlice { it.watchLater }
    var selectedTag by rememberSaveable { mutableStateOf("All") }
    var selectedSubTag by rememberSaveable { mutableStateOf("All") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var index by remember { mutableStateOf<VideoTagClassifier.Index?>(null) }
    var filtered by remember { mutableStateOf(videos) }

    LaunchedEffect(videos) {
        val built = withContext(Dispatchers.Default) { VideoTagClassifier.Index(videos.distinctBy { it.id }) }
        index = built
    }
    LaunchedEffect(index, videos, selectedTag, selectedSubTag, searchQuery) {
        val currentIdx = index
        filtered = if (currentIdx != null) {
            withContext(Dispatchers.Default) { currentIdx.filter(selectedTag, searchQuery, selectedSubTag) }
        } else {
            videos.distinctBy { it.id }
        }
    }

    val tags = index?.filterTags.orEmpty()
    val subTags = remember(index, selectedTag) { index?.subTagsFor(selectedTag).orEmpty() }
    val app = LocalAppState.current
    val context = remember { QueueContext(title = "Watch later") }
    val shown = filtered
    val mosaic = rememberMosaic("Watch later")
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)
    ListPage(shown.firstOrNull(), { v -> app.playPlaylist(shown, shown.indexOfFirst { it.id == v.id }.coerceAtLeast(0), context) }) {
        PageScaffold(title = "Watch later", state = rememberPageState(), onBack = app::back, actions = { FeedLayoutAction() }) {
            if (videos.isNotEmpty()) {
                item(key = "wl-search", contentType = "search") {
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
                if (tags.size > 1) {
                    item(key = "wl-tags", contentType = "tags") {
                        androidx.compose.foundation.layout.Column {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = FEED_GAP, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                tags.forEach { tag ->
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
            if (shown.isEmpty()) {
                item(key = "empty", contentType = "message") {
                    val label = if (searchQuery.isNotBlank()) "No videos match “${searchQuery.trim()}”."
                    else if (videos.isEmpty()) "Videos you save for later appear here."
                    else "No videos match \"$selectedTag\"."
                    MessageState(label, icon = OrielIcons.WatchLater)
                }
                return@PageScaffold
            }
            item(key = "head", contentType = "head") {
                ListHead(listLength(shown), listOf(
                    HeadAction("Shuffle", OrielIcons.Shuffle) { app.playPlaylist(shown, 0, context, shuffle = true) },
                    HeadAction("Play all", OrielIcons.Play, filled = true) { app.playPlaylist(shown, 0, context) },
                ))
            }
            videoCards("list", shown, mosaic, columns)
        }
    }
}

@Composable
fun LikedScreen() {
    val videos by LocalAppState.current.graph.library.state.collectSlice { it.liked }
    VideoListScreen("Liked", videos, "Videos you like appear here.", OrielIcons.Like)
}

/** What's playing and what follows it, as a page: the same queue the watch page has, away from it. */
@Composable
fun QueueScreen() {
    val app = LocalAppState.current
    val queue by app.connection.queue.collectAsState()
    val at by app.connection.currentIndex.collectAsState()
    val left = remember(queue, at) { queue.filter { it.index >= at }.distinctBy { it.video.id } }
    val videos = remember(left) { left.map { it.video } }
    val mosaic = rememberMosaic("queue")
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)
    ListPage(videos.firstOrNull(), { v -> left.firstOrNull { it.video.id == v.id }?.let { app.connection.skipToIndex(it.index); app.sheet.expand() } }) {
        PageScaffold(title = "Queue", state = rememberPageState(), onBack = app::back, actions = { FeedLayoutAction() }) {
            if (videos.isEmpty()) {
                item(key = "empty", contentType = "message") { MessageState("Nothing queued. Hold any video and add it to the queue.", icon = OrielIcons.Queue) }
                return@PageScaffold
            }
            item(key = "head", contentType = "head") {
                val clear = HeadAction("Clear", OrielIcons.Delete) { app.connection.clearUpNext() }
                val play = HeadAction("Play", OrielIcons.Play, filled = true) { app.connection.play(); app.sheet.expand() }
                ListHead(listLength(videos), if (videos.size > 1) listOf(clear, play) else listOf(play))
            }
            videoCards("queue", videos, mosaic, columns)
        }
    }
}

/**
 * History's groups, worked out off the main thread and kept for the page. The search text
 * outlives the process, as the page's other state does.
 */
class HistoryModel(graph: AppGraph, private val saved: SavedStateHandle) : ViewModel() {
    val query: StateFlow<String> = saved.getStateFlow(KEY_QUERY, "")

    fun type(text: String) { saved[KEY_QUERY] = text }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val groups: StateFlow<List<Pair<String, List<Video>>>?> =
        combine(graph.library.state.map { it.history to it.positions }.distinctUntilChanged(), query) { h, q -> h to q.trim() }
            .mapLatest { (kept, q) -> withContext(Dispatchers.Default) { 
                group(kept.first, q).map { (label, entries) -> label to entries.map { it.video.resumed(kept.second[it.video.id]) }.distinctBy { it.id } }
            } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    companion object {
        private const val KEY_QUERY = "query"

        // One calendar and one formatter for the lot: a few thousand entries made one of each apiece.
        internal fun group(history: List<WatchEntry>, q: String, now: Long = System.currentTimeMillis()): List<Pair<String, List<WatchEntry>>> {
            val c = Calendar.getInstance().apply { timeInMillis = now }
            val today = startOfDay(c)
            val month = java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault())
            fun label(ms: Long): String {
                c.timeInMillis = ms
                // Rounded: a day the clocks change on is 23 or 25 hours long.
                val days = ((today - startOfDay(c) + 43_200_000L) / 86_400_000L).toInt()
                return when {
                    days <= 0 -> "Today"
                    days == 1 -> "Yesterday"
                    days < 7 -> "This week"
                    else -> month.format(c.time)
                }
            }
            val matching = if (q.isEmpty()) history else history.filter { e ->
                e.video.title.contains(q, ignoreCase = true) || e.video.channel?.name?.contains(q, ignoreCase = true) == true
            }
            return matching.distinctBy { "${it.video.id}:${it.watchedAt}" }.groupBy { label(it.watchedAt) }.toList()
        }
    }
}

/** History, grouped the way Photos groups days: Today, Yesterday, This week, then by month. */
@Composable
fun HistoryScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val model: HistoryModel = viewModel { HistoryModel(graph, createSavedStateHandle()) }
    val history by graph.library.state.collectSlice { it.history }
    val paused by graph.settings.state.collectSlice { it.pauseHistory }
    val signedIn by graph.account.signedIn.collectAsState()
    val profile by graph.account.active.collectAsState()
    // Signed in, YouTube's own history too: what was watched on other devices and in its apps.
    var onYouTube by rememberSaveable { mutableStateOf(false) }
    // One model per account, so another sign-in never shows the last one's history.
    val remote: FeedModel? = if (signedIn) viewModel(key = "history-remote:${profile.id}") {
        FeedModel(graph, "history", load = { fresh -> graph.yt.browse(YouTube.HISTORY, fresh = fresh) }, maxAgeMs = 60_000L)
    } else null
    val remoteState = remote?.state?.collectAsState()?.value
    val query by model.query.collectAsState()
    val grouped by model.groups.collectAsState()
    val groups = grouped.orEmpty()
    val mosaic = rememberMosaic("history")
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)
    val watched = remember(history) { history.map { it.video }.distinctBy { it.id } }

    fun clear() {
        app.alert = AlertSpec("Clear watch history?", "This clears what Butterfly remembers on this device, and resume positions.", listOf(
            AlertAction("Cancel"),
            AlertAction("Clear", destructive = true) { graph.library.clearHistory() },
        ))
    }
    ListPage(watched.firstOrNull(), null) {
        PageScaffold(
            title = "History", state = rememberPageState(),
            onBack = app::back,
            onAtTop = { remote?.readerAt(it) },
            actions = { FeedLayoutAction() },
            refreshing = onYouTube && remoteState?.refreshing == true,
            onRefresh = if (onYouTube && remote != null) ({ remote.reload(true) }) else null,
            onNearEnd = { if (onYouTube) remote?.loadMore() },
            onShown = { atTop -> if (onYouTube) remote?.refreshIfStale(atTop) },
        ) {
            if (remote != null) item(key = "where", contentType = "segments") {
                SegmentedControl(
                    listOf(false, true), onYouTube, label = { if (it) "On YouTube" else "On this device" },
                    onSelect = { onYouTube = it; if (it) remote.refreshIfStale() },
                    modifier = Modifier.padding(horizontal = FEED_GAP, vertical = 6.dp),
                )
            }
            if (onYouTube && remoteState != null) {
                remoteFeed(remoteState, mosaic, columns, remote)
                return@PageScaffold
            }
            if (watched.isEmpty()) {
                item(key = "empty", contentType = "message") {
                    MessageState(if (paused) "History is paused. Turn it back on in Settings, under Privacy." else "Videos you watch appear here.", icon = OrielIcons.History)
                }
                return@PageScaffold
            }
            item(key = "head", contentType = "head") {
                // Clearing is this device's history only, so it's offered only while that's shown.
                ListHead(if (paused) "Paused · ${Plurals.count(watched.size, "video")}" else listLength(watched), listOf(
                    HeadAction("Clear", OrielIcons.Delete, onClick = ::clear),
                    HeadAction("Play all", OrielIcons.Play, filled = true) { app.playPlaylist(watched, 0, QueueContext(title = "History")) },
                ))
            }
            if (watched.size > 8) item(key = "search", contentType = "search") {
                SearchField(
                    query, model::type, { }, Modifier.padding(horizontal = FEED_GAP, vertical = 4.dp),
                    placeholder = "Find in history", shape = CircleShape, fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                )
            }
            if (grouped != null && groups.isEmpty()) item(key = "no-match", contentType = "message") { MessageState("Nothing in your history matches “${query.trim()}”.", icon = OrielIcons.Search) }
            groups.forEach { (label, videos) ->
                item(key = "h:$label", contentType = "header") { SectionHeader(label) }
                videoCards("h:$label", videos, mosaic, columns)
            }
        }
    }
}

/** The account's own history, under what's kept on this device. */
private fun LazyListScope.remoteFeed(state: FeedState, mosaic: Mosaic, columns: Int, model: FeedModel?) {
    refreshNotice(state, onRetry = { model?.reload(true) })
    val feed = state.feed
    when {
        feed == null && state.loading -> cardSkeletons(3, columns, mosaic.layout)
        feed == null && state.error != null -> item(key = "yth-error", contentType = "message") { MessageState(state.error, action = "Try again", onAction = { model?.reload() }) }
        feed != null && feed.isEmpty -> item(key = "yth-empty", contentType = "message") { MessageState(feed.message ?: "Nothing in your YouTube history yet.") }
        feed != null -> feedShelves(feed, keyPrefix = "yth", columns = columns, mosaic = mosaic)
    }
    feedFooter(state, onRetry = { model?.retryMore() })
}

private fun startOfDay(c: Calendar): Long = (c.clone() as Calendar).apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** The channels followed, by name; one let go of stays in its row until the page is left, to follow again. */
@Composable
fun ChannelsScreen() {
    val app = LocalAppState.current
    val subscriptions by app.graph.library.state.collectSlice { it.subscriptions }
    var kept by remember { mutableStateOf(subscriptions) }
    LaunchedEffect(subscriptions) { kept = (subscriptions + kept).distinctBy { it.id } }
    val channels = remember(kept) { kept.distinctBy { it.id }.sortedBy { it.title.lowercase() } }
    PageScaffold(title = "Channels", state = rememberPageState(), onBack = app::back, width = PageWidth.List) {
        if (channels.isEmpty()) item(key = "empty", contentType = "message") { MessageState("Channels you follow appear here.", icon = OrielIcons.Subscriptions) }
        items(channels, key = { it.id }, contentType = { "channel" }) { ChannelRow(it, feedItem()) }
    }
}

/** A playlist kept here as the feed's own kind, and the next two of its pictures. */
private class Kept(val playlist: Playlist, val more: List<String>)

@Composable
fun PlaylistsScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val localPlaylists by graph.library.state.collectSlice { it.localPlaylists }
    val savedPlaylists by graph.library.state.collectSlice { it.savedPlaylists }
    val shown = remember(localPlaylists, savedPlaylists) {
        localPlaylists.map { p ->
            Kept(
                Playlist("local:" + p.id, p.name, thumbnail = p.videos.firstOrNull()?.let { Thumbnails.of(it, 480) }, countText = Plurals.count(p.videos.size, "video")),
                p.videos.drop(1).take(2).map { Thumbnails.of(it, 240) },
            )
        } + savedPlaylists.map { Kept(it, emptyList()) }
    }.distinctBy { it.playlist.id }
    val signedIn by graph.account.signedIn.collectAsState()
    val profile by graph.account.active.collectAsState()
    var creating by remember { mutableStateOf(false) }
    val remote: FeedModel? = if (signedIn) viewModel(key = "playlists-remote:${profile.id}") {
        FeedModel(graph, "playlists", load = { fresh ->
            val primary = runCatching { graph.yt.browse(YouTube.PLAYLISTS, fresh = fresh) }.getOrNull()
            val primaryLists = primary?.shelves?.flatMap { it.items }?.filterIsInstance<Playlist>().orEmpty()
            if (primary != null && primaryLists.isNotEmpty()) primary
            else runCatching { graph.yt.browse(YouTube.LIBRARY, fresh = fresh) }.getOrNull() ?: primary ?: Feed()
        }, maxAgeMs = 5 * 60_000L)
    } else null
    val remoteState = remote?.state?.collectAsState()?.value
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed).coerceAtLeast(2)
    var plTag by rememberSaveable { mutableStateOf("All") }
    val localIds = remember(localPlaylists) { localPlaylists.map { "local:${it.id}" }.toSet() }
    val plTags = remember(shown, localIds, signedIn) {
        buildList {
            add("All")
            if (shown.any { it.playlist.id in localIds }) add("Local")
            if (shown.any { it.playlist.id !in localIds }) add("Saved")
            if (signedIn) add("YouTube")
        }
    }
    val filteredShown = remember(shown, plTag, localIds) {
        when (plTag) {
            "Local" -> shown.filter { it.playlist.id in localIds }
            "Saved" -> shown.filter { it.playlist.id !in localIds }
            "YouTube" -> emptyList()
            else -> shown
        }
    }
    PageScaffold(
            title = "Playlists", state = rememberPageState(),
            onBack = app::back,
            refreshing = remoteState?.refreshing == true,
            onRefresh = remote?.let { r -> { r.reload(true) } },
            onNearEnd = { remote?.loadMore() },
            onShown = { atTop -> remote?.refreshIfStale(atTop) },
            onAtTop = { remote?.readerAt(it) },
        ) {
            if (plTags.size > 1) {
                item(key = "pl-tags", contentType = "tags") {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = FEED_GAP, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        plTags.forEach { tag -> ChoiceChip(tag, selected = plTag == tag) { plTag = tag } }
                    }
                }
            }
            item(key = "head", contentType = "head") {
                ListHead(if (shown.isEmpty()) "" else Plurals.count(shown.size, "playlist"), listOf(HeadAction("New", OrielIcons.Add) { creating = true }))
            }
            if (filteredShown.isNotEmpty()) {
                gridItems(filteredShown, columns, key = { it.playlist.id }, contentType = { "playlist" }) { PlaylistTile(it.playlist, Modifier.fillMaxWidth(), it.more) }
            }
            if (remoteState != null && plTag != "Local" && plTag != "Saved") {
                item(key = "remote-h", contentType = "header") { SectionHeader("On YouTube") }
                val lists = remoteState.feed?.shelves?.flatMap { it.items }?.filterIsInstance<Playlist>()?.distinctBy { it.id }
                refreshNotice(remoteState, onRetry = { remote?.reload(true) })
                when {
                    lists == null && remoteState.loading -> cardSkeletons(2, columns)
                    lists == null && remoteState.error != null -> item(key = "pl-error", contentType = "message") {
                        MessageState(remoteState.error, action = "Try again", onAction = { remote?.reload() })
                    }
                    lists != null && lists.isEmpty() -> item(key = "pl-empty", contentType = "message") {
                        MessageState("No YouTube playlists returned yet. Try pulling down to refresh.", action = "Retry", onAction = { remote?.reload(true) })
                    }
                    lists != null -> gridItems(lists, columns, key = { "yt:" + it.id }, contentType = { "playlist" }) { PlaylistTile(it, Modifier.fillMaxWidth()) }
                }
                feedFooter(remoteState, onRetry = { remote?.retryMore() })
            }
            if (shown.isEmpty() && remoteState == null) {
                item(key = "empty", contentType = "message") { MessageState("Make a playlist, or save one from YouTube.", icon = OrielIcons.Playlist) }
            }
        }
    if (creating) NewPlaylistDialog(signedIn, onDismiss = { creating = false }) { name, onAccount, private ->
        creating = false
        if (onAccount) graph.actions.createAccountPlaylist(name, private, null) else graph.library.createPlaylist(name)
    }
}

/** Deleting a playlist kept only on this phone can't be undone: asked first, as iOS does. */
fun confirmDelete(app: app.oriel.ui.AppState, id: String, name: String, after: () -> Unit = {}) {
    app.alert = AlertSpec("Delete “$name”?", "This removes the playlist from this device. The videos stay on YouTube.", listOf(
        AlertAction("Cancel"),
        AlertAction("Delete", destructive = true) { app.graph.library.deleteLocalPlaylist(id); after() },
    ))
}

@Composable
fun TopicScreen(topicName: String) {
    val app = LocalAppState.current
    val graph = app.graph
    val topic = Topic.entries.firstOrNull { it.name == topicName } ?: Topic.MUSIC
    val model: FeedModel = viewModel(key = "topic:$topicName") { FeedModel(graph, "topic-$topicName", load = { fresh -> graph.yt.topic(topic, fresh) }, maxAgeMs = 30 * 60_000L) }
    val state by model.state.collectAsState()
    val layout = LocalWindowLayout.current
    val columns = layout.columns(PageWidth.Feed)
    val mosaic = rememberMosaic(topic)
    ListPage(state.feed?.lead(), null) { PageScaffold(
        title = topic.title, state = rememberPageState(), onBack = app::back, refreshing = state.refreshing, onRefresh = { model.reload(true) }, onNearEnd = model::loadMore,
        onShown = model::refreshIfStale, onAtTop = model::readerAt, actions = { FeedLayoutAction() },
    ) {
        val feed = state.feed
        refreshNotice(state, onRetry = { model.reload(true) })
        when {
            feed == null && state.loading -> cardSkeletons(4, columns)
            feed == null && state.error != null -> item(key = "error", contentType = "message") { MessageState(state.error!!, action = "Try again", onAction = { model.reload() }) }
            feed != null && feed.isEmpty && !state.loading -> item(key = "empty", contentType = "message") { MessageState(feed.message ?: "Nothing here right now.", action = "Try again", onAction = { model.reload() }) }
            feed != null -> feedShelves(feed, keyPrefix = "topic", columns = columns, shortColumns = layout.shortColumns(PageWidth.Feed), mosaic = mosaic)
        }
        feedFooter(state, onRetry = model::retryMore)
    } }
}
