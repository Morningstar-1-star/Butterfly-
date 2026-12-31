package app.oriel.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.oriel.core.model.Video
import app.oriel.data.AccountManager
import app.oriel.data.LibraryState
import app.oriel.data.Profile
import app.oriel.ui.AppState
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.PictureFan
import app.oriel.ui.components.PillSize
import app.oriel.ui.components.SectionHeader
import app.oriel.ui.components.ShelfRow
import app.oriel.ui.components.VideoShelfCard
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rememberMosaic
import app.oriel.ui.components.veil
import app.oriel.ui.components.videoCards
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.navigation.ChannelsRoute
import app.oriel.ui.navigation.HistoryRoute
import app.oriel.ui.navigation.LikedRoute
import app.oriel.ui.navigation.LoginRoute
import app.oriel.ui.navigation.PlaylistsRoute
import app.oriel.ui.navigation.QueueRoute
import app.oriel.ui.navigation.SettingsRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.WatchLaterRoute
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accentOnMedia
import app.oriel.util.Thumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** You: who's here, everything you kept, and what you were in the middle of. */
@Composable
fun YouScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val signedIn by graph.account.signedIn.collectAsState()
    val syncing by graph.account.syncing.collectAsState()
    val library by graph.library.state.collectSlice(::youSummary)
    val queue by app.connection.queue.collectAsState()
    val expired by graph.account.sessionExpired.collectAsState()
    val profile by graph.account.active.collectAsState()
    val profiles by graph.account.profiles.collectAsState()
    // The bell's count, asked each time You comes into view; opening the inbox clears it on YouTube's side.
    // Up here rather than in the row, which the list recomposes and disposes as it scrolls.
    var unseen by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(signedIn, profile.id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            unseen = if (!signedIn) 0 else withContext(Dispatchers.IO) { runCatching { graph.notifications.unseen() }.getOrDefault(0) }
        }
    }
    // Fetch synced YouTube playlists summary so the You tile matches the Playlists screen immediately.
    var remotePlaylistCount by remember(profile.id) { mutableIntStateOf(0) }
    var remotePlaylistThumbs by remember(profile.id) { mutableStateOf<List<String?>>(emptyList()) }
    LaunchedEffect(signedIn, profile.id, syncing) {
        if (!signedIn) {
            remotePlaylistCount = 0
            remotePlaylistThumbs = emptyList()
            return@LaunchedEffect
        }
        val fetched = withContext(Dispatchers.IO) {
            val primary = runCatching { graph.yt.browse(app.oriel.core.YouTube.PLAYLISTS, fresh = false) }.getOrNull()
            val primaryLists = primary?.shelves?.flatMap { it.items }?.filterIsInstance<app.oriel.core.model.Playlist>().orEmpty()
            val resolved = if (primaryLists.isNotEmpty()) primaryLists else {
                runCatching { graph.yt.browse(app.oriel.core.YouTube.LIBRARY, fresh = false) }.getOrNull()
                    ?.shelves?.flatMap { it.items }?.filterIsInstance<app.oriel.core.model.Playlist>().orEmpty()
            }
            resolved.distinctBy { it.id }
        }
        remotePlaylistCount = fetched.size
        remotePlaylistThumbs = fetched.mapNotNull { it.thumbnail }.take(3)
    }
    val totalPlaylistCount = maxOf(library.playlistCount, remotePlaylistCount)
    val playlistFanThumbs = remember(library.playlists, remotePlaylistThumbs) {
        (library.playlists + remotePlaylistThumbs).filterNotNull().distinct().take(3)
    }
    val mosaic = rememberMosaic("you")
    val columns = LocalWindowLayout.current.columns(PageWidth.Feed)
    val queued = remember(queue) { queue.map { Thumbnails.of(it.video, 240) } }

    ListPage(library.lit, null) {
        PageScaffold(
            title = "You", state = rememberPageState(),
            tab = Tab.YOU,
            wash = true,
            largeTitle = false,
            refreshing = syncing,
            onRefresh = if (signedIn) ({ syncLibrary(app) }) else null,
        ) {
            if (signedIn && expired) item(key = "expired", contentType = "card") { SessionExpiredCard(onSignIn = { app.navigate(LoginRoute(reauth = profile.id)) }) }
            item(key = "account", contentType = "account") {
                AccountHead(app, profiles, profile, signedIn, unseen) { unseen = 0; graph.notifications.opened(); app.inbox = true }
                if (!signedIn) {
                    // An account signed out here: its library is still this profile's, and signing in picks the account up again.
                    val back = !profile.isGuest
                    if (back || profiles.all { it.isGuest }) SignInCard(
                        onSignIn = { if (back) app.navigate(LoginRoute(reauth = profile.id)) else app.addAccount = true }, onDismiss = null,
                        text = if (back) "Sign in again to sync this account's likes, subscriptions, Watch later and playlists with YouTube."
                        else "Your library works on this device without an account. Sign in to sync likes, subscriptions, Watch later and playlists with YouTube.",
                    )
                }
            }
            item(key = "library", contentType = "tiles") {
                Column(Modifier.padding(horizontal = FEED_GAP, vertical = FEED_GAP), verticalArrangement = Arrangement.spacedBy(FEED_GAP)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(FEED_GAP)) {
                        KeptTile("History", held(library.historyCount, "video"), library.history.map(::small)) { app.navigate(HistoryRoute) }
                        KeptTile("Watch later", held(library.laterCount, "video"), library.later.map(::small)) { app.navigate(WatchLaterRoute) }
                        KeptTile("Liked", held(library.likedCount, "video"), library.liked.map(::small)) { app.navigate(LikedRoute) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(FEED_GAP)) {
                        KeptTile("Playlists", held(totalPlaylistCount, "playlist"), playlistFanThumbs) { app.navigate(PlaylistsRoute) }
                        KeptTile("Channels", if (library.channelCount == 0) "None yet" else "${library.channelCount} followed", library.channels, round = true) { app.navigate(ChannelsRoute) }
                        KeptTile("Queue", held(queue.size, "video"), queued) { app.navigate(QueueRoute) }
                    }
                }
            }
            if (library.unfinished.isNotEmpty()) {
                item(key = "h-continue", contentType = "header") { SectionHeader("Continue watching") }
                videoCards("continue", library.unfinished, mosaic, columns)
            }
            shelf("later", "Watch later", library.later) { app.navigate(WatchLaterRoute) }
            shelf("liked", "Liked", library.liked) { app.navigate(LikedRoute) }
        }
    }
}

private fun small(v: Video) = Thumbnails.of(v, 240)

private fun LazyListScope.shelf(key: String, title: String, videos: List<Video>, onMore: () -> Unit) {
    if (videos.isNotEmpty()) item(key = key, contentType = "shelf") {
        Column(Modifier.padding(top = 10.dp)) {
            SectionHeader(title, onMore = onMore)
            ShelfRow(videos) { v -> VideoShelfCard(v as Video, width = 200.dp) }
        }
    }
}

private val BIG = 78.dp
private val SMALL = 44.dp

/** Every account here as a bubble, the one in use the big one: a tap on another swaps them. */
@Composable
private fun AccountHead(app: AppState, profiles: List<Profile>, active: Profile, signedIn: Boolean, unseen: Int, onInbox: () -> Unit) {
    val account by app.graph.account.account.collectAsState()
    val haptics = rememberHaptics()
    val anchor = remember { AnchorHolder() }
    val others = remember(profiles, active) { profiles.filter { it.id != active.id }.sortedWith(compareBy<Profile> { it.isGuest }.thenBy { it.addedAt }) }
    val info = if (active.isGuest) null else account ?: active.info
    val name = when {
        active.isGuest -> "Guest"
        else -> info?.name ?: if (signedIn) "Signed in" else "Signed out"
    }
    Column(Modifier.padding(horizontal = PAGE_GUTTER).padding(top = 6.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimatedContent(
                    active, contentKey = { it.id }, label = "account",
                    transitionSpec = { scaleIn(Sp.Bouncy.spec(), initialScale = SMALL / BIG) + fadeIn() togetherWith scaleOut(targetScale = SMALL / BIG) + fadeOut() },
                ) { shown ->
                    Box(
                        Modifier.accountsAnchor(anchor)
                            .clickable(null, TilePress, onClickLabel = "Manage accounts", role = Role.Button) { haptics.play(Haptic.Expand); app.openAccounts(anchor.bounds) }
                            .semantics { contentDescription = "Accounts" },
                    ) { ProfileDisc(shown, BIG) }
                }
                others.forEach { other ->
                    Box(
                        Modifier.clickable(null, TilePress, onClickLabel = "Switch account", role = Role.Button) { haptics.play(Haptic.Select); switchAccount(app, other) }
                            .semantics { contentDescription = profileName(other) },
                    ) { ProfileDisc(other, SMALL) }
                }
                if (app.graph.account.canAddAccount) HeadCircle(OrielIcons.Add, "Add account") { app.addAccount = true }
            }
            if (signedIn) Bell(unseen, onInbox)
            Spacer(Modifier.width(8.dp))
            HeadCircle(OrielIcons.Settings, "Settings") { app.navigate(SettingsRoute) }
        }
        Text(name, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, lineHeight = 33.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
        val detail = if (active.isGuest) "On this device only" else info?.handle ?: info?.email
        detail?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Bell(unseen: Int, onInbox: () -> Unit) {
    Box {
        HeadCircle(OrielIcons.BellOutline, if (unseen > 0) "Notifications, $unseen new" else "Notifications", onInbox)
        if (unseen > 0) Text(
            if (unseen > 99) "99+" else "$unseen", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.W700), color = Color.Black,
            modifier = Modifier.align(Alignment.TopEnd).clearAndSetSemantics {}.background(accentOnMedia(), CircleShape).padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

private fun switchAccount(app: AppState, profile: Profile) {
    if (app.graph.account.switching.value) return
    app.scope.launch { if (!app.graph.account.switchTo(profile.id)) app.notice("Couldn't switch accounts. Try again.") }
}

@Composable
private fun HeadCircle(icon: ImageVector, description: String, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.size(SMALL).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.background(veil(), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp)) }
}

/** Something kept, as the last few things put in it. */
@Composable
private fun RowScope.KeptTile(name: String, detail: String, pictures: List<String?>, round: Boolean = false, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(CARD_CORNER)
    Column(
        Modifier.weight(1f).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }
            .clip(shape).background(veil()).border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), shape)
            .padding(start = 11.dp, end = 6.dp, top = 14.dp, bottom = 11.dp),
    ) {
        PictureFan(pictures, Modifier.height(56.dp), round = round, faded = pictures.isEmpty())
        Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What You shows of the library: recomposes only when one of these changes, not with every resume point saved. */
private data class YouSummary(
    val history: List<Video>, val historyCount: Int, val unfinished: List<Video>,
    val later: List<Video>, val laterCount: Int, val liked: List<Video>, val likedCount: Int,
    val channels: List<String?>, val channelCount: Int, val playlists: List<String?>, val playlistCount: Int,
) {
    val lit: Video? get() = history.firstOrNull() ?: later.firstOrNull() ?: liked.firstOrNull()
}

private fun youSummary(s: LibraryState) = YouSummary(
    history = s.history.take(3).map { it.video },
    historyCount = s.history.size,
    unfinished = s.history.asSequence().take(60).map { it.video.resumed(s.positions[it.video.id]) }.filter { (it.progress ?: 0f) in 0.02f..0.95f }.distinctBy { it.id }.take(5).toList(),
    later = s.watchLater.take(10),
    laterCount = s.watchLater.size,
    liked = s.liked.take(10),
    likedCount = s.liked.size,
    channels = s.subscriptions.take(3).map { it.avatar },
    channelCount = s.subscriptions.size,
    playlists = (s.localPlaylists.mapNotNull { p -> p.videos.firstOrNull()?.let { Thumbnails.of(it, 240) } } + s.savedPlaylists.mapNotNull { it.thumbnail }).take(3),
    playlistCount = s.localPlaylists.size + s.savedPlaylists.size,
)

/** Syncs the library with the account, and says so when some or all of it didn't come through. */
fun syncLibrary(app: AppState) {
    app.scope.launch {
        when (app.graph.account.sync()) {
            AccountManager.SyncResult.FAILED -> app.notice("Couldn't sync with YouTube", "Try again") { syncLibrary(app) }
            AccountManager.SyncResult.PARTIAL -> app.notice("Some of your library didn't sync", "Try again") { syncLibrary(app) }
            else -> Unit
        }
    }
}

/** YouTube stopped accepting the saved sign-in: the library still works, the account doesn't until it's signed in again. */
@Composable
fun SessionExpiredCard(onSignIn: () -> Unit) {
    Column(
        Modifier.padding(horizontal = FEED_GAP, vertical = 8.dp).widthIn(max = 640.dp).fillMaxWidth().clip(RoundedCornerShape(CARD_CORNER)).background(veil()).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(OrielIcons.SignIn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("Signed out by YouTube", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.padding(top = 6.dp))
        Text("Sign in again to bring back your recommendations, subscriptions and playlists. Your library on this device is still here.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.padding(top = 12.dp))
        ActionPill("Sign in again", OrielIcons.SignIn, onSignIn, filled = true, size = PillSize.Medium)
    }
}

/** What a tile holds: "12 videos", or that there's nothing in it yet. */
private fun held(n: Int, noun: String) = if (n == 0) "Nothing yet" else Plurals.count(n, noun)
