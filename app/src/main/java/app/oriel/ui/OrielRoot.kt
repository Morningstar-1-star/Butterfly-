package app.oriel.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.LocalBackgroundTextMeasurementExecutor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.oriel.core.YouTube
import app.oriel.core.warmShorts
import app.oriel.data.MiniPlayer
import app.oriel.ui.components.AlertHost
import app.oriel.ui.components.BottomFadeScrim
import app.oriel.ui.components.BottomTab
import app.oriel.ui.components.ConnectionNotices
import app.oriel.ui.components.FloatingTabBar
import app.oriel.ui.components.HeldContextMenu
import app.oriel.ui.components.ItemActions
import app.oriel.ui.components.ItemActionsSheet
import app.oriel.ui.components.LocalDock
import app.oriel.ui.components.LocalMiniBarShown
import app.oriel.ui.components.LocalSheetLayer
import app.oriel.ui.components.NoticeHost
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.SaveToPlaylistSheet
import app.oriel.ui.components.SheetLayer
import app.oriel.ui.components.SheetLayerHost
import app.oriel.ui.components.SheetScrimHost
import app.oriel.ui.components.TAB_BAR_HEIGHT
import app.oriel.ui.components.TextPromptDialog
import app.oriel.ui.components.floatingBarInsets
import app.oriel.ui.components.toPx
import app.oriel.ui.glass.LocalAppBackdrop
import app.oriel.ui.glass.backdrop.backdrops.layerBackdrop
import app.oriel.ui.glass.backdrop.backdrops.rememberLayerBackdrop
import app.oriel.ui.glass.backdropWanted
import app.oriel.ui.navigation.ChannelRoute
import app.oriel.ui.navigation.ChannelsRoute
import app.oriel.ui.navigation.HistoryRoute
import app.oriel.ui.navigation.HomeRoute
import app.oriel.ui.navigation.LikedRoute
import app.oriel.ui.navigation.LocalPlaylistRoute
import app.oriel.ui.navigation.LoginRoute
import app.oriel.ui.navigation.PlaylistRoute
import app.oriel.ui.navigation.PlaylistsRoute
import app.oriel.sources.SourcesScreen
import app.oriel.ui.navigation.SourcesRoute
import app.oriel.ui.navigation.QueueRoute
import app.oriel.ui.navigation.SearchRoute
import app.oriel.ui.navigation.SettingsRoute
import app.oriel.ui.navigation.SettingsSectionRoute
import app.oriel.ui.navigation.ShortsRoute
import app.oriel.ui.navigation.SubscriptionsRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.TopicRoute
import app.oriel.ui.navigation.WatchLaterRoute
import app.oriel.ui.navigation.YouRoute
import app.oriel.ui.navigation.isAt
import app.oriel.ui.navigation.tabRoot
import app.oriel.ui.player.MINI_BAR_HEIGHT
import app.oriel.ui.player.PlayerHost
import app.oriel.ui.screens.AccountSwitcher
import app.oriel.ui.screens.AddAccountSheet
import app.oriel.ui.screens.ChannelScreen
import app.oriel.ui.screens.ChannelsScreen
import app.oriel.ui.screens.ExploreScreen
import app.oriel.ui.screens.HistoryScreen
import app.oriel.ui.screens.HomeScreen
import app.oriel.ui.screens.InboxSheet
import app.oriel.ui.screens.LikedScreen
import app.oriel.ui.screens.LocalPlaylistScreen
import app.oriel.ui.screens.LocalTabBarVisible
import app.oriel.ui.screens.LoginScreen
import app.oriel.ui.screens.PlaylistScreen
import app.oriel.ui.screens.PlaylistsScreen
import app.oriel.ui.screens.QueueScreen
import app.oriel.ui.screens.ReportSheet
import app.oriel.ui.screens.SearchScreen
import app.oriel.ui.screens.SettingsScreen
import app.oriel.ui.screens.SettingsSectionScreen
import app.oriel.ui.screens.ShortPage
import app.oriel.ui.screens.ShortsGridScreen
import app.oriel.ui.screens.SubscriptionsScreen
import app.oriel.ui.screens.TopicScreen
import app.oriel.ui.screens.UpdateHost
import app.oriel.ui.screens.WatchLaterScreen
import app.oriel.ui.screens.YouScreen
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.screens.searchGlow
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.util.CrashLog
import app.oriel.util.ReportKind
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val TABS = listOf(
    BottomTab("Home", OrielIcons.Home),
    BottomTab("Shorts", OrielIcons.Shorts),
    BottomTab("Following", OrielIcons.Subscriptions),
    BottomTab("You", OrielIcons.You),
)

/** Lays text out ahead of the frame that shows it, on threads the frame isn't using. */
private val TextAhead = Executors.newFixedThreadPool(2) { r -> Thread(r, "text-ahead").apply { isDaemon = true } }

/**
 * The app's frame: pages in a NavHost recorded into the glass backdrop, the
 * floating tab bar and Search circle over them, the player sheet over that,
 * and menus, sheets, alerts and notices on top.
 */
@Composable
fun OrielRoot(app: AppState, inPip: Boolean) {
    val nav = app.nav
    val backStack by nav.currentBackStack.collectAsState()
    val top = backStack.lastOrNull()?.destination
    val selectedTab = backStack.asReversed().firstNotNullOfOrNull { it.tabRoot() } ?: Tab.HOME
    val onSearch = top?.isAt(SearchRoute::class) == true
    // A Short full screen, not the tab's page of them.
    val onShorts = top?.isAt(ShortsRoute::class) == true && backStack.lastOrNull()?.tabRoot() == null
    val onLogin = top?.isAt(LoginRoute::class) == true
    val showTabBar = !onLogin && !onShorts
    val face = app.graph.account.account.collectAsState().value?.avatar
    val hideShorts by app.graph.settings.state.collectSlice { it.hideShorts }
    val tabs = remember(face, hideShorts) {
        TABS.map { t ->
            when {
                hideShorts && t.label == "Shorts" -> BottomTab("Explore", OrielIcons.Globe)
                face != null && t.label == "You" -> t.copy(avatar = face)
                else -> t
            }
        }
    }
    val backdrop = rememberLayerBackdrop()
    val record = backdropWanted()
    val reduce = LocalReduceAnimation.current
    val liquid = LocalLiquidMotion.current
    // The page underneath a push dims toward black, as UIKit's does, in light as in dark.
    val dim = when {
        liquid -> PUSH_DIM_LIQUID
        LocalIsDark.current -> PUSH_DIM_DARK
        else -> PUSH_DIM_LIGHT
    }
    val push = if (liquid) LiquidPush else ClassicPush
    val backSwipe = rememberBackSwipe(liquid)
    val deck = remember { TabDeck().apply { this[Tab.HOME].made = true } }
    MakeTabsAhead(app, deck)

    // The other tabs are got ready while Home is looked at.
    LaunchedEffect(app) {
        if (com.example.util.AppConfig.DEFAULT_OLAMOVIES_BASE_URL.isBlank()) Unit
        val graph = app.graph
        kotlinx.coroutines.delay(3_000)
        if (graph.settings.current.prefetching && !graph.network.metered.value) withContext(Dispatchers.IO) {
            runCatching { graph.yt.warmShorts() }
            if (graph.ahead.allowed && graph.account.signedIn.value) runCatching { graph.yt.browse(YouTube.SUBSCRIPTIONS) }
        }
    }
    ConnectionNotices(app)
    LaunchedEffect(app) { app.graph.actions.notices.collectLatest { app.notice(it) } }
    // Usage counts are opt-in: asked once, a little after the first launch settles, and only in
    // builds that can report. Either answer is kept; Settings › Privacy changes it later.
    // Then, never at the same time, a crash since last time is offered for reporting, once.
    LaunchedEffect(app) {
        val graph = app.graph
        if (graph.telemetry.available && graph.settings.current.telemetry == null) {
            kotlinx.coroutines.delay(4_000)
            // Never over an alert or a report already open: it waits its turn.
            snapshotFlow { app.alert == null && app.report == null }.first { it }
            app.alert = AlertSpec(
                "Help improve Butterfly?",
                "Share anonymous usage counts: app opens, which features get used, crashes, and the app and Android version. Never what you watch or search, and nothing tied to you or your account. You can change this in Settings.",
                listOf(
                    AlertAction("Don't Share") { graph.settings.update { it.copy(telemetry = false) } },
                    AlertAction("Share", emphasized = true) {
                        graph.settings.update { it.copy(telemetry = true) }
                        graph.telemetry.track("app_open", mapOf("signedIn" to graph.account.signedIn.value, "firstRun" to true))
                    },
                ),
            )
        }
        graph.crashesChecked.await()
        val crash = withContext(Dispatchers.IO) { CrashLog.unasked(graph.context) }
        if (crash != null) {
            kotlinx.coroutines.delay(1_500)
            snapshotFlow { app.alert == null && app.report == null }.first { it }
            // Remembered before it's shown: if showing it went wrong too, it isn't asked again and again.
            withContext(Dispatchers.IO) { CrashLog.markAsked(graph.context, crash.time) }
            app.alert = AlertSpec(
                "Butterfly closed unexpectedly",
                "A note of what went wrong is kept on this phone. Sending it helps get it fixed; you'll see everything in it first.",
                listOf(
                    AlertAction("Not now"),
                    AlertAction("Report…", emphasized = true) { app.reportProblem(ReportKind.CRASH) },
                ),
            )
        }
    }
    // Where a crash happens, for its report: the page on top, and whether the watch page covers it.
    val page = top?.route?.substringBefore('/')?.substringBefore('?')?.substringAfterLast('.')?.removeSuffix("Route")
    LaunchedEffect(page) {
        snapshotFlow { app.sheet.expanded }.collect { CrashLog.screen = if (it) "$page, watch page open" else page }
    }

    // The tab bar draws in while the reader scrolls on down a page and comes back as they scroll up.
    val dock = app.dock
    val sheets = remember { SheetLayer() }
    LaunchedEffect(page) { dock.folded = false }
    val barScroll = with(LocalDensity.current) {
        val down = 32.dp.toPx()
        val up = 12.dp.toPx()
        remember(down, up, dock) {
            object : NestedScrollConnection {
                var run = 0f
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    val dy = consumed.y
                    if (dy == 0f) return Offset.Zero
                    // A change of direction starts the count again.
                    run = if (run * dy < 0f) dy else run + dy
                    if (run < -down) dock.folded = true else if (run > up) dock.folded = false
                    return Offset.Zero
                }
            }
        }
    }

    val playing by app.connection.current.collectSlice { it != null }
    val inBar by app.graph.settings.state.collectSlice { it.miniPlayer == MiniPlayer.BAR }
    val miniShown = playing && inBar && !onShorts
    CompositionLocalProvider(
        LocalAppState provides app,
        LocalDock provides dock,
        LocalSheetLayer provides sheets,
        LocalMiniBarShown provides miniShown,
        LocalAppBackdrop provides if (record) backdrop else null,
        LocalTabBarVisible provides showTabBar,
        LocalWindowLayout provides rememberWindowLayout(),
        LocalBackgroundTextMeasurementExecutor provides TextAhead,
    ) {
        if (inPip) {
            PlayerHost(app, withTabBar = false, hidden = false, inPip = true)
            return@CompositionLocalProvider
        }
        val fast by app.graph.settings.state.collectSlice { it.highRefreshRate }
        // Screens that vary their rate otherwise run springs, which outlast the touch, at the lower one.
        Box(if (fast) Modifier.fillMaxSize().preferredFrameRate(FrameRateCategory.High) else Modifier.fillMaxSize()) {
            // Black behind the pages, not the page colour: the dim is the page beneath fading toward
            // it, and on light the page colour would have washed it out to white instead. Every
            // page paints its own background, and nothing fades both pages at once (see below).
            val covered by remember { derivedStateOf { app.sheet.progress.value > 0.999f && !app.sheet.fullscreen } }
            Box(
                // Under the open watch page nothing here shows, so none of it is drawn while the video plays.
                Modifier.fillMaxSize().drawWithContent { if (!covered) drawContent() }
                    .then(if (record) Modifier.layerBackdrop(backdrop) else Modifier).background(Color.Black).nestedScroll(barScroll),
            ) {
                TabPages(deck, dim, if (liquid) LiquidPush.drift else ClassicPush.drift) { tab ->
                    LiquidPage(backSwipe) {
                        when (tab) {
                            Tab.HOME -> HomeScreen()
                            Tab.SHORTS -> if (hideShorts) ExploreScreen() else ShortsGridScreen()
                            Tab.SUBSCRIPTIONS -> SubscriptionsScreen()
                            Tab.YOU -> YouScreen()
                        }
                    }
                }
                NavHost(
                    navController = nav,
                    startDestination = HomeRoute,
                    modifier = Modifier.fillMaxSize(),
                    // Reduce motion snaps pages in and out, as it does every other animation.
                    enterTransition = { deck.turn(targetState, initialState); if (reduce) EnterTransition.None else push(push, true, app.tabSwitchEntry, dim, dock.pull.value) },
                    exitTransition = { if (reduce) ExitTransition.None else pushAway(push, true, app.tabSwitchEntry, dim) },
                    popEnterTransition = { deck.turn(initialState, targetState); if (reduce) EnterTransition.None else push(push, false, app.tabSwitchEntry, dim) },
                    popExitTransition = { if (reduce) ExitTransition.None else pushAway(push, false, app.tabSwitchEntry, dim) },
                    // The edge swipe seeks these with the finger, and on release the rest plays on from there.
                    predictivePopEnterTransition = { deck.turn(initialState, targetState); if (reduce) EnterTransition.None else swipeBackIn(push, dim) },
                    predictivePopExitTransition = { if (reduce) ExitTransition.None else swipeBackOut() },
                ) {
                    composable<HomeRoute> { TabStand(deck, Tab.HOME) }
                    composable<ShortsRoute> { val r = it.toRoute<ShortsRoute>(); if (r.startId == null) TabStand(deck, Tab.SHORTS) else ShortPage(backSwipe, r) }
                    composable<SubscriptionsRoute> { TabStand(deck, Tab.SUBSCRIPTIONS) }
                    composable<YouRoute> { TabStand(deck, Tab.YOU) }
                    composable<SearchRoute> {
                        LaunchedEffect(Unit) { dock.arrived() }
                        LiquidPage(backSwipe) { SearchScreen(it.toRoute<SearchRoute>().query) }
                    }
                    composable<ChannelRoute> { LiquidPage(backSwipe) { val r = it.toRoute<ChannelRoute>(); ChannelScreen(r.id, r.params) } }
                    composable<PlaylistRoute> { LiquidPage(backSwipe) { PlaylistScreen(it.toRoute<PlaylistRoute>().id) } }
                    composable<LocalPlaylistRoute> { LiquidPage(backSwipe) { LocalPlaylistScreen(it.toRoute<LocalPlaylistRoute>().id) } }
                    composable<TopicRoute> { LiquidPage(backSwipe) { TopicScreen(it.toRoute<TopicRoute>().topic) } }
                    composable<HistoryRoute> { LiquidPage(backSwipe) { HistoryScreen() } }
                    composable<WatchLaterRoute> { LiquidPage(backSwipe) { WatchLaterScreen() } }
                    composable<LikedRoute> { LiquidPage(backSwipe) { LikedScreen() } }
                    composable<ChannelsRoute> { LiquidPage(backSwipe) { ChannelsScreen() } }
                    composable<PlaylistsRoute> { LiquidPage(backSwipe) { PlaylistsScreen() } }
                    composable<SettingsRoute> { LiquidPage(backSwipe) { SettingsScreen() } }
                    composable<SettingsSectionRoute> { LiquidPage(backSwipe) { SettingsSectionScreen(it.toRoute<SettingsSectionRoute>().section) } }
                    composable<LoginRoute> { LiquidPage(backSwipe) { LoginScreen(it.toRoute<LoginRoute>().reauth) } }
                    composable<QueueRoute> { LiquidPage(backSwipe) { QueueScreen() } }
                    composable<SourcesRoute> { LiquidPage(backSwipe) { SourcesScreen() } }
                }
                if (dock.pulling) Box(Modifier.zIndex(2f).fillMaxSize().graphicsLayer { translationX = size.width * (1f - dock.pull.value) }.searchGlow(focused = false, typed = 0, fromTop = false))
            }

            if (showTabBar) {
                val sheetProgress = app.sheet.progress
                val barsGone by remember { derivedStateOf { sheetProgress.value > 0.999f || app.sheet.fullscreen } }
                if (!barsGone) {
                    if (!app.litBottom) BottomFadeScrim(Modifier.align(Alignment.BottomCenter))
                    FloatingTabBar(
                            tabs = tabs,
                            selectedIndex = selectedTab.ordinal,
                            onTabSelected = { app.selectTab(Tab.entries[it]) },
                            searchSelected = onSearch,
                            onSearch = { app.openSearch() },
                            searchField = app.searchField,
                            compact = dock.folded,
                            modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer {
                                // The bar sinks away as the player rises over it.
                                val p = sheetProgress.value
                                translationY = p * 140.dp.toPx()
                                alpha = 1f - p
                            },
                        )
                }
            }

            PlayerHost(app, withTabBar = showTabBar, hidden = onShorts || onLogin, inPip = false)

            HeldContextMenu(
                item = app.menuItem,
                held = app.menuHeld,
                onDismiss = app::dismissMenu,
                onPreviewClick = { item -> app.dismissMenu(); app.openItem(item) },
            ) { item -> ItemActions(app, item, app::dismissMenu) }
            AccountSwitcher(app)
            // The player isn't in the backdrop: over it, a sheet dims it, and it and a notice are plain cards.
            val behind = if (record && !app.sheet.expanded) backdrop else null
            CompositionLocalProvider(LocalAppBackdrop provides behind) {
                SheetScrimHost()

                if (app.inbox) InboxSheet(app)
                if (app.addAccount) AddAccountSheet(app)
                app.sheetItem?.let { item -> ItemActionsSheet(app, item) { app.sheetItem = null } }
                app.saveTarget?.let { video -> SaveToPlaylistSheet(app, video) { app.saveTarget = null } }
                app.report?.let { r -> ReportSheet(app, r) { app.report = null } }
                app.renameTarget?.let { p ->
                    TextPromptDialog("Rename playlist", p.title, "Save", onDismiss = { app.renameTarget = null }) { name ->
                        app.graph.library.renameLocalPlaylist(p.id.removePrefix("local:"), name)
                        app.renameTarget = null
                    }
                }
            }
            UpdateHost(app)
            AlertHost(app)
            CompositionLocalProvider(LocalAppBackdrop provides behind) {
                val clear = TAB_BAR_HEIGHT + 14.dp + if (miniShown) MINI_BAR_HEIGHT + 8.dp else 0.dp
                NoticeHost(app, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(floatingBarInsets).imePadding().padding(bottom = clear))
            }
            SheetLayerHost(sheets)
        }
    }
}
