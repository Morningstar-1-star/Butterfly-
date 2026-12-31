package app.oriel.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.sources.HomeSourceMixer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.core.YouTube
import app.oriel.core.model.AccountInfo
import app.oriel.core.model.Chip
import app.oriel.core.model.Feed
import app.oriel.data.FeedLayout
import app.oriel.data.HomeComposer
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.LocalAmbient
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.Mosaic
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.PillSize
import app.oriel.ui.components.TopicBar
import app.oriel.ui.components.cardSkeletons
import app.oriel.ui.components.feedPinch
import app.oriel.ui.components.feedShelves
import app.oriel.ui.components.glassPane
import app.oriel.ui.components.lead
import app.oriel.ui.components.rememberFeedPinch
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.navigation.SourcesRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.accent
import app.oriel.util.Thumbnails
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map

/**
 * Home. Signed in, it's YouTube's own recommendations with its topic chips.
 * Signed out YouTube sends an empty page, so Oriel composes one on the
 * device from what you watched and the channels you follow, plus trending
 * topics, and offers the same kind of chips.
 */
@Composable
fun HomeScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val signedIn by graph.account.signedIn.collectAsState()
    val account by graph.account.account.collectAsState()
    val profile by graph.account.active.collectAsState()
    val model: FeedModel = viewModel(key = "home:${profile.id}:$signedIn") {
        FeedModel(graph, cacheKey = "home-$signedIn", load = { fresh ->
            if (signedIn) graph.yt.browse(YouTube.HOME, fresh = fresh) else graph.homeComposer.compose(fresh)
        }, more = { token -> if (token.startsWith(HomeComposer.MORE)) graph.homeComposer.more(token) else graph.yt.more(token) }, hideWatched = true)
    }
    val state by model.state.collectAsState()
    val listState = rememberPageState()
    LaunchedEffect(model, listState) {
        model.state.map { it.refreshVersion }.distinctUntilChanged().drop(1).collect {
            // Stable row keys otherwise keep an old video anchored when the new ranking moves it down.
            listState.requestScrollToItem(0)
        }
    }
    // Another account signing in to this profile reuses its model: its feed goes.
    val owner = accountOwner(account)
    LaunchedEffect(model, owner) {
        if (owner == null || model.owner == owner) return@LaunchedEffect
        val before = model.owner
        model.owner = owner
        if (before != null) { model.selectedChip = null; model.reload(fresh = true) }
    }
    var selected by model::selectedChip
    val baseChips = model.baseChips.ifEmpty { state.feed?.takeIf { selected == null }?.chips.orEmpty() }
    val bannerDismissed by graph.settings.state.collectSlice { it.signInBannerDismissed }
    val haptics = rememberHaptics()
    val feed = state.feed
    val sourcesPrefs by graph.sourcesConfig.state.collectAsState()
    var mixedVideos by remember { mutableStateOf<List<Video>>(emptyList()) }
    LaunchedEffect(sourcesPrefs.homeFeedSources, sourcesPrefs.sextbEnabled, selected) {
        mixedVideos = if (selected == null && sourcesPrefs.homeFeedSources.isNotEmpty()) {
            HomeSourceMixer.loadMixedVideos(app, sourcesPrefs.homeFeedSources, sourcesPrefs.sextbEnabled)
        } else {
            emptyList()
        }
    }
    val hideShorts by graph.settings.state.collectSlice { it.hideShorts }
    val displayFeed = remember(feed, mixedVideos, selected, hideShorts) {
        val base = if (feed == null || selected != null || mixedVideos.isEmpty()) feed
        else HomeSourceMixer.mixIntoFeed(feed, mixedVideos)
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
    val layout = LocalWindowLayout.current
    val columns = layout.columns(PageWidth.Feed)

    // Smooth, jitter-free auto-hide topic bar using true visible-item pixel deltas + hysteresis.
    val barMaxOffsetPx = with(LocalDensity.current) { 108.dp.toPx() }
    val hysteresisPx = with(LocalDensity.current) { 18.dp.toPx() }
    var barHidden by remember { mutableStateOf(false) }
    val barFraction by animateFloatAsState(
        targetValue = if (barHidden) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "topicBarHide",
    )
    LaunchedEffect(listState, hysteresisPx) {
        var prevKey: Any? = null
        var prevOffset = 0
        var accumulated = 0f
        snapshotFlow {
            val first = listState.layoutInfo.visibleItemsInfo.firstOrNull()
            Triple(first?.key, first?.offset ?: 0, listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
        }.collect { (key, itemOffset, pos) ->
            val (idx, scrollOff) = pos
            if (idx == 0 && scrollOff < 24) {
                barHidden = false
                accumulated = 0f
            } else if (key != null && key == prevKey) {
                val dy = (prevOffset - itemOffset).toFloat() // positive = scrolled down
                if (kotlin.math.abs(dy) in 1f..220f) {
                    accumulated = if (accumulated * dy < 0f) dy else accumulated + dy
                    if (accumulated > hysteresisPx && !barHidden) {
                        barHidden = true
                        accumulated = 0f
                    } else if (accumulated < -hysteresisPx && barHidden) {
                        barHidden = false
                        accumulated = 0f
                    }
                }
            }
            prevKey = key
            prevOffset = itemOffset
        }
    }

    fun loaderFor(chip: Chip?): (suspend (Boolean) -> Feed)? {
        if (chip == null) return null
        if (!signedIn) {
            val topic = HomeComposer.topicOf(chip) ?: return null
            return { fresh -> graph.homeComposer.topic(topic, fresh) }
        }
        return { fresh -> graph.homeComposer.filter(chip, fresh) }
    }
    val chips = remember(signedIn, baseChips, selected) {
        if (signedIn) {
            baseChips.mapIndexed { i, c -> c.copy(selected = if (selected == null) i == 0 else c.title == selected) }
        } else HomeComposer.chips(selected?.let { s -> HomeComposer.chips().firstOrNull { it.title == s }?.token })
    }

    val feedLayout by graph.settings.state.collectSlice { it.feedLayout }
    val mosaic = remember(model) { Mosaic(feedLayout) }
    val pinch = rememberFeedPinch()
    val reduce = LocalReduceAnimation.current
    // Bigger cards by [by] steps, or more of them; false at either end.
    fun turn(by: Int): Boolean {
        val next = FeedLayout.entries.getOrNull(mosaic.layout.ordinal - by) ?: return false
        val top = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.offset + it.size > 0 }
        val at = mosaic.change(next, top?.index ?: 0, top?.key)
        graph.settings.update { it.copy(feedLayout = next) }
        haptics.play(Haptic.Select)
        if (listState.firstVisibleItemIndex > 0) listState.requestScrollToItem(at)
        pinch.arrive(by.coerceIn(-1, 1), reduce)
        return true
    }

    fun retry() {
        val chip = chips.firstOrNull { it.selected && it.title == selected }
        model.reload(true, loaderFor(chip), key = chip?.title)
    }

    val pinned = PinnedBar(
        {
            TopicBar(
                chips,
                onSelect = { chip ->
                    // Another feed starts at its top.
                    barHidden = false
                    if (listState.firstVisibleItemIndex > 0) listState.requestScrollToItem(0)
                    val first = chips.firstOrNull()
                    if (chip.title == first?.title || chip.title == selected) {
                        selected = null
                        model.reload(false)
                    } else {
                        model.reload(false, loaderFor(chip) ?: return@TopicBar, key = chip.title)
                        selected = chip.title
                    }
                },
                layout = feedLayout,
                onLayout = { if (!turn(-1)) turn(2) },
                modifier = Modifier.align(Alignment.TopCenter).graphicsLayer {
                    translationY = -barFraction * barMaxOffsetPx
                    alpha = (1f - barFraction).coerceIn(0f, 1f)
                },
                onSources = { app.navigate(SourcesRoute) },
            )
        },
        if (columns == 1) Modifier.feedPinch(pinch, ::turn) else Modifier,
    )
    CompositionLocalProvider(LocalPinnedBar provides pinned) {
        PageScaffold(
            title = null,
            state = listState,
            tab = Tab.HOME,
            refreshing = state.refreshing,
            onRefresh = ::retry,
            onNearEnd = model::loadMore,
            onShown = model::refreshIfStale,
            onAtTop = model::readerAt,
        ) {
            refreshNotice(state, onRetry = ::retry)
            if (!signedIn && !bannerDismissed) item(key = "signin", contentType = "banner") {
                SignInCard(onSignIn = { app.signIn() }, onDismiss = { graph.settings.update { it.copy(signInBannerDismissed = true) } })
            }
            when {
                feed == null && state.loading -> cardSkeletons(5, columns, feedLayout)
                // A chip's page that failed is tried again as that chip, not as the whole feed under it.
                feed == null && state.error != null -> item(key = "error", contentType = "message") { MessageState(state.error!!, action = "Try again", onAction = ::retry) }
                displayFeed != null && displayFeed.isEmpty && !state.loading -> item(key = "empty", contentType = "message") {
                    MessageState(displayFeed.message ?: "Nothing here yet. Watch something or follow a few channels and Home fills in.", icon = OrielIcons.Home)
                }
                displayFeed != null -> {
                    if (state.loading) cardSkeletons(5, columns, feedLayout) else {
                        feedShelves(displayFeed, keyPrefix = "home", columns = columns, shortColumns = layout.shortColumns(PageWidth.Feed), mosaic = mosaic)
                    }
                }
            }
            feedFooter(state, onRetry = model::retryMore)
        }
    }
}

@Composable
fun SignInCard(
    onSignIn: () -> Unit,
    onDismiss: (() -> Unit)?,
    text: String = "Sign in to get your recommendations, subscriptions feed, playlists and history from YouTube. Everything else works without an account.",
    /** On a page of glass panes, it's one of them. */
    glass: Boolean = false,
) {
    val glow = accent()
    Column(
        Modifier.padding(horizontal = if (glass) PAGE_GUTTER else FEED_GAP, vertical = 4.dp).widthIn(max = 640.dp).fillMaxWidth()
            .then(if (glass) Modifier.glassPane() else Modifier.clip(RoundedCornerShape(CARD_CORNER)).background(MaterialTheme.colorScheme.surfaceVariant))
            // The accent, faintly, from the corner the icon sits in: the one card on the page that asks for something.
            .drawBehind { drawRect(Brush.radialGradient(listOf(glow.copy(alpha = 0.22f), Color.Transparent), center = Offset.Zero, radius = size.width * 0.8f)) }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(OrielIcons.Person, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("Make it yours", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (onDismiss != null) Icon(OrielIcons.Close, "Dismiss", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onDismiss).padding(12.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        ActionPill("Sign in with Google", OrielIcons.SignIn, onSignIn, filled = true, size = PillSize.Medium)
    }
}

/** Who's signed in, to tell one account's feeds from another's. */
fun accountOwner(account: AccountInfo?): String? = account?.let { it.email ?: it.handle ?: it.name }
