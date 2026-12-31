package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.AppGraph
import app.oriel.core.model.InboxNotification
import app.oriel.core.model.InboxPage
import app.oriel.core.model.Video
import app.oriel.ui.AppState
import app.oriel.data.NotificationKind
import app.oriel.data.kind
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SheetCircle
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.SkeletonLine
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rowLine
import app.oriel.ui.components.shimmer
import app.oriel.ui.navigation.SettingsSectionRoute
import app.oriel.ui.theme.accent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class InboxState(
    val items: List<InboxNotification> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    val error: String? = null,
    val continuation: String? = null,
)

class InboxModel(private val graph: AppGraph) : ViewModel() {
    private val _state = MutableStateFlow(InboxState())
    val state = _state.asStateFlow()
    // The page cache is the active profile's own.
    private val cacheKey = "inbox"

    init {
        // The last inbox shows at once, as every feed's last copy does, while the new one loads.
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { graph.pages.read(cacheKey, InboxPage.serializer()) }
            if (cached != null && _state.value.items.isEmpty()) _state.update { it.copy(items = cached.items, continuation = cached.continuation, loading = false) }
            // Quietly, as feeds refresh their last copy: no spinner over what's already shown.
            load()
        }
    }

    private var job: Job? = null
    private var moreJob: Job? = null

    fun load(refresh: Boolean = false) {
        // A reload replaces the list: a load or next page still on its way belongs to the old one.
        job?.cancel()
        moreJob?.cancel()
        _state.update { it.copy(loading = it.items.isEmpty(), refreshing = refresh, error = null, loadingMore = false, moreFailed = false) }
        val generation = graph.pages.generation
        job = viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { graph.yt.inbox() } }
            r.onSuccess { p -> withContext(Dispatchers.IO) { graph.pages.write(cacheKey, InboxPage.serializer(), p, generation) } }
            _state.update { s ->
                r.fold(
                    { p -> s.copy(items = p.items, continuation = p.continuation, loading = false, refreshing = false, moreFailed = false) },
                    { e -> s.copy(loading = false, refreshing = false, error = friendlyError(e)) },
                )
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        val token = s.continuation ?: return
        if (s.loadingMore || s.moreFailed) return
        _state.update { it.copy(loadingMore = true) }
        moreJob = viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { graph.yt.inbox(token) } }
            _state.update { st ->
                // The list was reloaded meanwhile: this page followed the old one.
                if (st.continuation != token) return@update st
                r.fold(
                    { p ->
                        val seen = st.items.mapTo(HashSet()) { it.id }
                        st.copy(items = st.items + p.items.filter { it.id !in seen }, continuation = p.continuation, loadingMore = false)
                    },
                    { st.copy(loadingMore = false, moreFailed = true) },
                )
            }
        }
    }

    fun retryMore() { _state.update { it.copy(moreFailed = false) }; loadMore() }
}

/** The signed-in bell: uploads from subscriptions, replies, live streams starting. */
@Composable
fun InboxSheet(app: AppState) {
    val model: InboxModel = viewModel(key = "inbox:${app.graph.account.active.collectAsState().value.id}") { InboxModel(app.graph) }
    val state by model.state.collectAsState()
    val rules by app.graph.notifications.rules.collectAsState()
    var all by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("All") }
    val wanted = remember(state.items, rules) { state.items.filter(rules::allows) }
    val baseShown = if (all) state.items else wanted
    val filteredShown = remember(baseShown, filter) {
        when (filter) {
            "Replies & Likes" -> baseShown.filter { it.kind() == NotificationKind.REPLY }
            "Uploads" -> baseShown.filter { it.kind() == NotificationKind.UPLOAD || it.kind() == NotificationKind.LIVE }
            "Other" -> baseShown.filter { it.kind() == NotificationKind.OTHER }
            else -> baseShown
        }
    }
    val list = rememberPageState()
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.let { i -> i.totalItemsCount > 0 && (i.visibleItemsInfo.lastOrNull()?.index ?: 0) >= i.totalItemsCount - 4 } }
            .distinctUntilChanged().filter { it }.collect { model.loadMore() }
    }
    // Pages that are mostly muted would otherwise leave too little to scroll, which is what asks for the next.
    LaunchedEffect(wanted.size, state.items.size) { if (rules.on && wanted.size < FEW && state.items.size in 1..MOST) model.loadMore() }
    OrielSheet({ app.inbox = false }, scrollable = false, maxHeight = 640.dp) {
        val close = LocalSheetClose.current
        SheetTitle("Notifications", trailing = {
            SheetCircle(OrielIcons.Settings, "Notification settings", 17.dp) { close { app.navigate(SettingsSectionRoute(SettingsSection.NOTIFICATIONS.name)) } }
        })
        if (rules.on && state.items.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_GUTTER, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("All", "Replies & Likes", "Uploads", "Other").forEach { chip ->
                    ChoiceChip(chip, selected = filter == chip) { filter = chip }
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth(), list) {
            when {
                !rules.on -> item(key = "off") {
                    MessageState("Notifications are off for this account.", icon = OrielIcons.BellOff, action = "Turn on", onAction = { app.graph.notifications.update { it.copy(on = true) } })
                }
                state.loading -> items(5, key = { "sk$it" }, contentType = { "skeleton" }) { InboxSkeleton() }
                state.error != null && state.items.isEmpty() -> item(key = "error") {
                    MessageState(state.error!!, icon = OrielIcons.Offline, action = "Try again", onAction = { model.load() })
                }
                state.items.isEmpty() -> item(key = "empty") { MessageState("You're all caught up. New uploads and replies show up here.", icon = OrielIcons.Bell) }
                else -> {
                    state.error?.let { e -> item(key = "notice") { NoticeRow(e, action = "Try again", onAction = { model.load(refresh = true) }) } }
                    if (filteredShown.isEmpty()) {
                        item(key = "filtered-empty") {
                            MessageState("No notifications in \"$filter\" yet.", icon = OrielIcons.Bell)
                        }
                    } else {
                        itemsIndexed(filteredShown, key = { _, n -> n.id }, contentType = { _, _ -> "notification" }) { i, n ->
                            InboxRow(n, feedItem(), line = i > 0) {
                                close { open(app, n) }
                            }
                        }
                    }
                }
            }
            val muted = state.items.size - wanted.size
            if (rules.on) {
                mutedFooter(if (all) 0 else muted) { all = true }
                moreFooter(state.loadingMore, state.moreFailed, model::retryMore)
            }
        }
    }
}

private fun LazyListScope.mutedFooter(count: Int, onShow: () -> Unit) {
    if (count > 0) item(key = "muted") { SheetActions(listOf("Show $count muted" to onShow)) }
}

private fun open(app: AppState, n: InboxNotification) {
    when {
        n.videoId != null -> app.openVideo(Video(n.videoId!!, ""))
        n.url != null -> if (!app.openLink("https://www.youtube.com" + n.url)) app.notice("Couldn't open this notification")
    }
}

private const val FEW = 8
private const val MOST = 100

@Composable
private fun InboxRow(n: InboxNotification, modifier: Modifier, line: Boolean, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().rowLine(line)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (n.read) "Read" else "Unread" }
            .padding(horizontal = SHEET_GUTTER, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            RemoteImage(n.thumbnail ?: n.avatar, Modifier.size(92.dp, 52.dp), RoundedCornerShape(10.dp))
            if (n.thumbnail != null) Avatar(n.avatar, 24.dp, Modifier.align(Alignment.BottomStart).offset(x = (-5).dp, y = 5.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(
                n.message, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (n.read) FontWeight.W400 else FontWeight.W500), maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = if (n.read) quietInk() else MaterialTheme.colorScheme.onSurface,
            )
            n.sentText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quietInk(), modifier = Modifier.padding(top = 2.dp)) }
        }
        // A point of the accent, gone once seen.
        if (!n.read) Box(Modifier.size(8.dp).background(accent(), CircleShape))
    }
}

/** Laid out as [InboxRow] is, so rows replace it in place. */
@Composable
private fun InboxSkeleton() = Row(Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(92.dp, 52.dp).clip(RoundedCornerShape(10.dp)).shimmer())
    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) { SkeletonLine(0.9f); Spacer(Modifier.height(6.dp)); SkeletonLine(0.7f); Spacer(Modifier.height(8.dp)); SkeletonLine(0.3f, height = 11.dp) }
}
