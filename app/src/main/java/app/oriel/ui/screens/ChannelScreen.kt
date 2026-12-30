package app.oriel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.core.model.Channel
import app.oriel.data.Bell
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.ChipsRow
import app.oriel.ui.components.FeedLayoutAction
import app.oriel.ui.components.LocalAmbient
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.PillAction
import app.oriel.ui.components.LocalPillBell
import app.oriel.ui.components.PillSize
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.SkeletonLine
import app.oriel.ui.components.SubscribePill
import app.oriel.ui.components.TabStrip
import app.oriel.ui.components.VerifiedBadge
import app.oriel.ui.components.cardSkeletons
import app.oriel.ui.components.feedShelves
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rememberMosaic
import app.oriel.ui.components.topBarContentPadding
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.TilePress
import app.oriel.util.Thumbnails

/** A channel, lit by its banner: who it is, then its tabs (Home, Videos, Shorts, Live, Playlists, Posts) with each tab's sort chips under them. */
@Composable
fun ChannelScreen(id: String, params: String?) {
    val app = LocalAppState.current
    val graph = app.graph
    val model: ChannelModel = viewModel(key = "channel:$id:$params") { ChannelModel(graph, id, params) }
    val state by model.state.collectAsState()
    val subscribed by graph.library.subscribedIds.collectAsState()
    val listState = rememberPageState()
    var aboutOpen by remember { mutableStateOf(false) }
    var bellOpen by remember { mutableStateOf(false) }
    val rules by graph.notifications.rules.collectAsState()
    val signedIn by graph.account.signedIn.collectAsState()
    val haptics = rememberHaptics()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val channel = state.page?.channel
    val layout = LocalWindowLayout.current
    val columns = layout.columns(PageWidth.Feed)
    val mosaic = rememberMosaic(state.selectedTab)

    CompositionLocalProvider(LocalAmbient provides (state.page?.banner?.let { Thumbnails.sized(it, 320) } ?: channel?.avatar)) { PageScaffold(
        title = channel?.title ?: "",
        onBack = app::back,
        state = listState,
        edgeToEdge = true,
        largeTitle = false,
        refreshing = state.refreshing,
        onRefresh = model::refresh,
        onNearEnd = model::loadMore,
        actions = {
            FeedLayoutAction()
            PillAction(OrielIcons.Search, if (searching) "Close search" else "Search channel") {
                searching = !searching
                if (!searching) { query = ""; model.clearSearch() }
            }
            channel?.let { PillAction(OrielIcons.Share, "Share") { app.share(it) } }
        },
    ) {
        item(key = "header", contentType = "header") {
            val following = channel?.id in subscribed
            ChannelHead(
                channel, state.page?.aboutToken != null, following, onFollow = { channel?.let(app::toggleSubscribe) },
                // The inbox is the account's: a guest's follows notify no one.
                bell = if (following && signedIn) rules.bellOf(id) else null, onBell = { bellOpen = true },
            ) {
                haptics.play(Haptic.Tap); model.loadAbout(); aboutOpen = true
            }
        }
        if (searching) item(key = "search") {
            SearchField(query, { query = it }, { model.search(it) }, Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp), placeholder = "Search ${channel?.title ?: "channel"}")
        }
        if (state.tabs.isNotEmpty()) item(key = "tabs") {
            TabStrip(
                state.tabs.map { it.title },
                selected = if (state.searchQuery != null) -1 else state.tabs.indexOfFirst { it.title == state.selectedTab },
                onSelect = { i -> model.selectTab(state.tabs[i]) },
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        if (state.sortChips.isNotEmpty()) item(key = "sort") {
            ChipsRow(state.sortChips.mapIndexed { i, c -> c.copy(selected = if (state.selectedSort == null) c.selected || i == 0 && state.sortChips.none { it.selected } else c.title == state.selectedSort) }, onSelect = model::sort)
        }
        val feed = state.feed
        when {
            state.loading || state.loadingTab -> cardSkeletons(4, columns)
            state.error != null && feed == null -> item(key = "error", contentType = "message") { MessageState(state.error!!, action = "Try again", onAction = model::retry) }
            feed != null && feed.isEmpty -> item(key = "empty", contentType = "message") { MessageState(feed.message ?: if (state.searchQuery != null) "No results in this channel." else "Nothing here yet.") }
            feed != null -> {
                state.error?.let { e -> item(key = "notice") { NoticeRow(e, action = "Try again", onAction = model::retry) } }
                feedShelves(feed, keyPrefix = "ch:${state.selectedTab}:${state.searchQuery}", columns = columns, shortColumns = layout.shortColumns(PageWidth.Feed), mosaic = mosaic)
            }
        }
        moreFooter(state.loadingMore, state.moreFailed, model::retryMore)
    } }
    if (bellOpen && channel != null) ChannelBellSheet(channel, rules, graph.notifications::update) { bellOpen = false }
    if (aboutOpen) state.page?.channel?.let { ch ->
        ChannelAboutSheet(ch, state.about, state.aboutFailed, onRetry = model::loadAbout, onDismiss = { aboutOpen = false })
    }
}

/** Whose page it is, on the light of its banner: picture, name and figures, then a line about it beside Follow. */
@Composable
private fun ChannelHead(channel: Channel?, hasAbout: Boolean, following: Boolean, onFollow: () -> Unit, bell: Bell?, onBell: () -> Unit, onAbout: () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER).padding(top = topBarContentPadding() + 4.dp, bottom = 10.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(channel?.avatar, 84.dp, name = channel?.title)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            if (channel == null) {
                SkeletonLine(0.7f, height = 24.dp)
                Spacer(Modifier.height(8.dp))
                SkeletonLine(0.5f)
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (channel.verified) VerifiedBadge()
            }
            Text(
                listOfNotNull(channel.subscribersText, channel.videosText).ifEmpty { listOfNotNull(channel.handle) }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, color = quietInk(), maxLines = 2, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
    // An empty About comes back as YouTube's own placeholder; that's a link, not a preview.
    val preview = remember(channel?.description) {
        channel?.description?.takeIf { it.isNotBlank() && !it.trim().equals("More about this channel", ignoreCase = true) }
            ?.lineSequence()?.filter { it.isNotBlank() }?.take(2)?.joinToString(" ")
    }
    Row(Modifier.padding(top = 10.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        if (channel == null) return@Row
        Box(Modifier.weight(1f)) {
            if (preview != null || hasAbout) Text(
                preview ?: "About this channel", style = MaterialTheme.typography.bodyMedium, color = quietInk(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(null, TilePress, onClickLabel = "About this channel", role = Role.Button, onClick = onAbout)
                    .heightIn(min = 44.dp).wrapContentHeight().padding(end = 14.dp),
            )
        }
        bell?.let { BellButton(it, onBell) }
        CompositionLocalProvider(LocalPillBell provides (bell == null)) { SubscribePill(following, onFollow, size = PillSize.Medium) }
    }
}
