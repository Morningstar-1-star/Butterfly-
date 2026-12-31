package app.oriel.ui.screens

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.AppGraph
import app.oriel.core.YouTube
import app.oriel.core.model.Chip
import app.oriel.core.model.Feed
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.data.HomeComposer
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalPageInset
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.ChipsRow
import app.oriel.ui.components.FeedLayoutAction
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.cardSkeletons
import app.oriel.ui.components.feedShelves
import app.oriel.ui.components.lead
import app.oriel.ui.components.longPressMenuClickable
import app.oriel.ui.components.rememberMosaic
import app.oriel.ui.components.veil
import app.oriel.ui.fullBleed
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.navigation.ChannelsRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent
import app.oriel.util.Format
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Subscriptions: YouTube's own feed when signed in; signed out, the latest
 * uploads of the channels followed in Oriel, fetched in parallel and merged
 * newest first.
 */
@Composable
fun SubscriptionsScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val signedIn by graph.account.signedIn.collectAsState()
    val channels by graph.library.state.collectSlice { it.subscriptions }
    // One model per account: signing out and in as someone else never shows the last one's feed.
    val profile by graph.account.active.collectAsState()
    val model: FeedModel = viewModel(key = "subs:${profile.id}:$signedIn") {
        FeedModel(graph, cacheKey = "subs-$signedIn", load = { fresh ->
            if (signedIn) graph.yt.browse(YouTube.SUBSCRIPTIONS, fresh = fresh) else localSubscriptionFeed(graph, fresh = fresh)
        }, maxAgeMs = 5 * 60_000L)
    }
    val state by model.state.collectAsState()
    var filter by rememberSaveable { mutableStateOf(SubsFilter.All) }
    val fullFeed = state.feed
    val filters = remember(fullFeed) { SubsFilter.entries.filter { it != SubsFilter.Live || fullFeed?.items?.any { i -> (i as? Video)?.isLive == true } == true } }
    // Live picked, then the feed refreshed with nothing live: back to All rather than an empty list under no chip.
    LaunchedEffect(filters) { if (filter !in filters) filter = SubsFilter.All }
    val hideShorts by graph.settings.state.collectSlice { it.hideShorts }
    val feed = remember(fullFeed, filter, hideShorts) {
        val base = fullFeed?.let { filter.apply(it) }
        if (base == null || !hideShorts) base
        else base.copy(
            shelves = base.shelves.mapNotNull { shelf ->
                if (shelf.kind == ShelfKind.SHORTS || shelf.kind == ShelfKind.SHORTS_GRID) null
                else {
                    val kept = shelf.items.filterNot { it is Video && it.isShort }
                    if (kept.isEmpty()) null else shelf.copy(items = kept)
                }
            },
        )
    }
    val haptics = rememberHaptics()
    val layout = LocalWindowLayout.current
    val columns = layout.columns(PageWidth.Feed)
    val mosaic = rememberMosaic(model)
    // The channel strip leads with whoever uploaded last, as YouTube's does.
    val strip = remember(channels, fullFeed) {
        val order = HashMap<String, Int>()
        fullFeed?.items?.forEachIndexed { i, item -> (item as? Video)?.channel?.id?.let { order.putIfAbsent(it, i) } }
        channels.distinctBy { it.id }.sortedBy { order[it.id] ?: Int.MAX_VALUE }.take(40)
    }
    // Signed out the feed is made from the channels followed here: following or dropping one remakes it.
    // Kept on the model, which outlives the tab.
    val followedIds = remember(channels) { channels.map { it.id }.toSet() }
    LaunchedEffect(followedIds) {
        val before = model.builtFrom
        model.builtFrom = followedIds
        if (!signedIn && before != null && before != followedIds) model.reload(fresh = false, quiet = true)
    }

    val fresh = remember(fullFeed) { 
        fullFeed?.items.orEmpty().filterIsInstance<Video>()
            .filter { it.isLive || (Format.ageSeconds(it.publishedText) ?: Long.MAX_VALUE) < 86_400L }.mapNotNull { it.channel?.id }.toSet()
    }

    ListPage(feed?.lead(), null) { PageScaffold(
        title = "Following", state = rememberPageState(),
        tab = Tab.SUBSCRIPTIONS,
        largeTitle = false,
        actions = { FeedLayoutAction() },
        refreshing = state.refreshing,
        onRefresh = { model.reload(true) },
        onNearEnd = model::loadMore,
        onShown = model::refreshIfStale,
        onAtTop = model::readerAt,
    ) {
        if (channels.isNotEmpty()) item(key = "channels", contentType = "channels") {
            LazyRow(Modifier.fullBleed(), contentPadding = PaddingValues(horizontal = PAGE_GUTTER + LocalPageInset.current, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(strip, key = { it.id }, contentType = { "channel" }) { ch ->
                    // Held, the channel's own menu (Unfollow, Share), as every other item has.
                    val onTap = Modifier.longPressMenuClickable(onClick = { haptics.play(Haptic.Tap); app.openChannel(ch.id) }, onLongClick = { app.showMenu(ch) })
                    StripCircle(ch.title, fresh = ch.id in fresh, onTap) { Avatar(ch.avatar, 58.dp, name = ch.title) }
                }
                item(key = "all", contentType = "all") {
                    StripCircle("All", fresh = false, Modifier.clickable(role = Role.Button) { haptics.play(Haptic.Tap); app.navigate(ChannelsRoute) }) {
                        Box(Modifier.size(58.dp).background(veil(), CircleShape), contentAlignment = Alignment.Center) { Icon(OrielIcons.Chevron, null, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        }
        if (fullFeed != null && !fullFeed.isEmpty) item(key = "filters", contentType = "chips") {
            ChipsRow(filters.map { Chip(it.title, selected = it == filter) }, onSelect = { c -> filter = filters.first { it.title == c.title } })
        }
        refreshNotice(state, onRetry = { model.reload(true) })
        when {
            !signedIn && channels.isEmpty() -> item(key = "none", contentType = "message") {
                Column {
                    MessageState("Follow channels and their new videos gather here.", icon = OrielIcons.Subscriptions)
                    SignInCard(onSignIn = { app.signIn() }, onDismiss = null, text = "Or sign in to bring your YouTube subscriptions with you.")
                }
            }
            feed == null && state.loading -> cardSkeletons(4, columns)
            feed == null && state.error != null -> item(key = "error", contentType = "message") { MessageState(state.error!!, action = "Try again", onAction = { model.reload() }) }
            feed != null && feed.isEmpty -> item(key = "empty", contentType = "message") { MessageState(feed.message ?: if (filter == SubsFilter.All) "No new videos from your channels." else "Nothing ${filter.empty} from your channels.") }
            feed != null -> feedShelves(feed, keyPrefix = "subs", columns = columns, shortColumns = layout.shortColumns(PageWidth.Feed), mosaic = mosaic)
        }
        feedFooter(state, onRetry = model::retryMore)
    } }
}

/** A channel in the strip; [fresh] marks one with something new today. */
@Composable
private fun StripCircle(name: String, fresh: Boolean, modifier: Modifier, picture: @Composable () -> Unit) {
    val dot = accent()
    val page = MaterialTheme.colorScheme.background
    CompositionLocalProvider(LocalIndication provides TilePress) {
        Column(Modifier.width(64.dp).then(modifier), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                picture()
                if (fresh) Box(
                    Modifier.align(Alignment.BottomEnd).size(15.dp).background(page, CircleShape).padding(2.5.dp).background(dot, CircleShape)
                        .semantics { contentDescription = "New today" },
                )
            }
            Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 5.dp))
        }
    }
}

/** YouTube's Subscriptions filters, applied here to the feed already loaded. */
private enum class SubsFilter(val title: String, val empty: String) {
    All("All", ""), Today("Today", "new today"), Videos("Videos", "but Shorts"), Shorts("Shorts", "in Shorts"), Live("Live", "live");

    fun apply(feed: Feed): Feed = when (this) {
        All -> feed
        Shorts -> {
            val shorts = feed.items.filterIsInstance<Video>().filter { it.isShort }.distinctBy { it.id }
            feed.copy(shelves = if (shorts.isEmpty()) emptyList() else listOf(Shelf(items = shorts, kind = ShelfKind.SHORTS_GRID)))
        }
        else -> feed.copy(shelves = feed.shelves.filter { it.kind != ShelfKind.SHORTS && it.kind != ShelfKind.SHORTS_GRID }.map { shelf ->
            shelf.copy(items = shelf.items.filter { item ->
                val v = item as? Video ?: return@filter this == Videos
                !v.isShort && when (this) {
                    Today -> (Format.ageSeconds(v.publishedText) ?: Long.MAX_VALUE) < 86_400L || v.isLive
                    Live -> v.isLive
                    else -> true
                }
            })
        }.filter { it.items.isNotEmpty() })
    }
}

/** The newest uploads of the locally followed channels, newest first. */
suspend fun localSubscriptionFeed(graph: AppGraph, limit: Int = 30, fresh: Boolean = false): Feed = coroutineScope {
    val gate = Semaphore(6)
    val channels = graph.library.state.value.subscriptions.take(limit)
    val results = channels.map { ch ->
        async {
            gate.withPermit {
                runCatching { graph.yt.channel(ch.id, HomeComposer.VIDEOS_TAB, fresh = fresh).feed.items.filterIsInstance<Video>().take(8) }
                    .map { list -> list.map { v -> if (v.channel == null) v.copy(channel = ch.ref()) else v } }
            }
        }
    }.awaitAll()
    // One channel failing leaves a gap; every one failing is offline or YouTube refusing, which
    // the page says (with Try again) rather than "No new videos".
    if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
    val uploads = results.flatMap { it.getOrDefault(emptyList()) }
    val (shorts, videos) = uploads.distinctBy { it.id }.partition { it.isShort }
    val sorted = videos.sortedBy { Format.ageSeconds(it.publishedText) ?: Long.MAX_VALUE }
    val shelves = buildList {
        if (sorted.isNotEmpty()) add(Shelf(items = sorted.take(6), kind = ShelfKind.FEED))
        if (shorts.isNotEmpty()) add(Shelf(title = "Shorts", items = shorts.take(12), kind = ShelfKind.SHORTS))
        if (sorted.size > 6) add(Shelf(items = sorted.drop(6), kind = ShelfKind.FEED))
    }
    Feed(shelves = shelves)
}
