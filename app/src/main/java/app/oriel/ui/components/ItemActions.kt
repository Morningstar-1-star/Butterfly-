package app.oriel.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Channel
import app.oriel.core.model.Item
import app.oriel.core.model.Playlist
import app.oriel.core.model.Post
import app.oriel.core.model.Video
import app.oriel.ui.AlertAction
import app.oriel.ui.AlertSpec
import app.oriel.ui.AppState
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.navigation.LocalPlaylistRoute
import app.oriel.ui.screens.Plurals
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.motion
import app.oriel.util.Thumbnails

/** The header of an item's sheet: its picture and title, as iOS context menus preview what they act on. */
@Composable
private fun ItemHeader(item: Item) {
    Row(Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        when (item) {
            is Video -> RemoteImage(Thumbnails.of(item, 240), Modifier.width(96.dp).height(54.dp), RoundedCornerShape(8.dp))
            is Channel -> Avatar(item.avatar, 54.dp, name = item.title)
            is Playlist -> RemoteImage(item.thumbnail, Modifier.width(96.dp).height(54.dp), RoundedCornerShape(8.dp))
            is Post -> Avatar(item.author?.avatar, 54.dp, name = item.author?.name)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = when (item) {
                is Video -> item.channel?.name
                is Channel -> item.subscribersText ?: item.handle
                is Playlist -> listOfNotNull(item.owner?.name, item.countText).joinToString(" · ")
                is Post -> item.author?.name
            }
            sub?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        }
    }
}

/**
 * What can be done with an item, as rows: shared by the long-press menu
 * (lifted over the blurred page) and the ⋮ sheet.
 */
@Composable
fun ColumnScope.ItemActions(app: AppState, item: Item, dismiss: () -> Unit) {
    val library by app.graph.library.state.collectAsState()
    fun run(block: () -> Unit) { dismiss(); block() }
    when (item) {
        is Video -> {
            MenuRow("Play next", OrielIcons.Queue, {
                run {
                    val target = app.oriel.sources.HomeSourceMixer.resolvedOf(item.id) ?: item
                    app.connection.playNext(listOf(target))
                    if (app.oriel.sources.HomeSourceMixer.isMixedId(item.id)) app.oriel.sources.HomeSourceMixer.prefetch(app, item)
                    app.notice("Playing next")
                }
            })
            MenuRow("Add to queue", OrielIcons.Playlist, {
                run {
                    val target = app.oriel.sources.HomeSourceMixer.resolvedOf(item.id) ?: item
                    app.connection.addToQueue(listOf(target))
                    if (app.oriel.sources.HomeSourceMixer.isMixedId(item.id)) app.oriel.sources.HomeSourceMixer.prefetch(app, item)
                    app.notice("Added to queue")
                }
            })
            MenuGroupBand()
            val later = library.watchLater.any { it.id == item.id }
            MenuRow(if (later) "Remove from Watch later" else "Save to Watch later", OrielIcons.WatchLater, {
                run {
                    val saved = app.graph.actions.toggleWatchLater(item)
                    if (saved && app.oriel.sources.HomeSourceMixer.isMixedId(item.id)) app.oriel.sources.HomeSourceMixer.prefetch(app, item)
                }
            })
            if (library.liked.any { it.id == item.id }) MenuRow("Unlike", OrielIcons.Like, { run { app.graph.actions.toggleLike(item) } })
            MenuRow("Save to playlist", OrielIcons.Save, { run { app.saveTarget = item } })
            MenuRow("Listen in the background", OrielIcons.AudioOnly, {
                run {
                    app.openVideo(item, expand = false)
                    app.connection.setAudioOnly(true)
                }
            })
            MenuGroupBand()
            MenuRow("Share", OrielIcons.Share, { run { app.share(item) } })
            item.channel?.id?.let { id -> MenuRow("Go to channel", OrielIcons.Person, { run { app.openChannel(id) } }) }
            if (library.history.any { it.video.id == item.id }) {
                MenuRow("Remove from history", OrielIcons.History, { run { app.graph.library.removeHistory(item.id) } }, destructive = true)
            }
        }
        is Channel -> {
            val subscribed = app.graph.library.subscribedIds.collectAsState().value.contains(item.id)
            MenuRow(if (subscribed) "Unfollow" else "Follow", if (subscribed) OrielIcons.Bell else OrielIcons.BellOutline, { run { app.toggleSubscribe(item) } }, destructive = subscribed)
            MenuRow("Share", OrielIcons.Share, { run { app.share(item) } })
        }
        is Playlist -> if (item.id.startsWith("local:")) {
            // A playlist kept on this device: nothing on YouTube to share or save it to.
            val id = item.id.removePrefix("local:")
            MenuRow("Open playlist", OrielIcons.Playlist, { run { app.navigate(LocalPlaylistRoute(id)) } })
            MenuRow("Rename", OrielIcons.Edit, { run { app.renameTarget = item } })
            MenuRow("Delete playlist", OrielIcons.Delete, {
                run {
                    app.alert = AlertSpec("Delete “${item.title}”?", "This removes the playlist from this device. The videos stay on YouTube.", listOf(
                        AlertAction("Cancel"),
                        AlertAction("Delete", destructive = true) { app.graph.library.deleteLocalPlaylist(id) },
                    ))
                }
            }, destructive = true)
        } else {
            if (item.isMix) {
                MenuRow("Play mix", OrielIcons.Play, { run { app.openItem(item) } })
            } else {
                MenuRow("Open playlist", OrielIcons.Playlist, { run { app.openPlaylist(item.id) } })
                val saved = item.id in app.graph.library.savedPlaylistIds.collectAsState().value
                MenuRow(if (saved) "Remove from library" else "Save to library", OrielIcons.Library, { run { app.graph.actions.toggleSaved(item) } })
            }
            MenuRow("Share", OrielIcons.Share, { run { app.share(item) } })
        }
        is Post -> {
            item.video?.let { v -> MenuRow("Play video", OrielIcons.Play, { run { app.openVideo(v) } }) }
            item.author?.id?.let { id -> MenuRow("Go to channel", OrielIcons.Person, { run { app.openChannel(id) } }) }
            MenuRow("Share", OrielIcons.Share, { run { app.share(item) } })
        }
    }
}

@Composable
fun ItemActionsSheet(app: AppState, item: Item, onDismiss: () -> Unit) {
    OrielSheet(onDismiss) {
        val close = LocalSheetClose.current
        ItemHeader(item)
        Spacer(Modifier.height(10.dp))
        Column {
            ItemActions(app, item) { close {} }
        }
    }
}

/**
 * Save to…: Watch later, the playlists kept on the device, and, signed in,
 * the account's own playlists with a tick on those already holding it.
 */
@Composable
fun SaveToPlaylistSheet(app: AppState, video: Video, onDismiss: () -> Unit) {
    val library by app.graph.library.state.collectAsState()
    val signedIn by app.graph.account.signedIn.collectAsState()
    var remote by remember { mutableStateOf<List<Pair<Playlist, Boolean>>?>(null) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(video.id, signedIn) { if (signedIn) remote = app.graph.actions.accountPlaylists(video.id) }

    // The sheet's own close, so finishing a new playlist slides it down rather than cutting it.
    // (A plain holder, not state: it's written while composing.)
    val closeSheet = remember { arrayOfNulls<(() -> Unit) -> Unit>(1) }
    OrielSheet(onDismiss) {
        closeSheet[0] = LocalSheetClose.current
        SheetTitle("Save to playlist")
        val later = library.watchLater.any { it.id == video.id }
        val latest = library.watchLater.firstOrNull()?.let { Thumbnails.of(it, 160) }
        PlaceRow("Watch later", Plurals.count(library.watchLater.size, "video"), latest, later, line = false) { app.graph.actions.toggleWatchLater(video) }
        library.localPlaylists.forEach { p ->
            val has = p.videos.any { it.id == video.id }
            PlaceRow(p.name, Plurals.count(p.videos.size, "video"), p.videos.firstOrNull()?.let { Thumbnails.of(it, 160) }, has) {
                if (has) app.graph.library.removeFromLocalPlaylist(p.id, video.id) else app.graph.actions.addToLocalPlaylist(p, listOf(video))
            }
        }
        if (signedIn) {
            SheetLabel("On YouTube")
            val list = remote
            if (list == null) Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) { ActivityIndicator() }
            else if (list.isEmpty()) SheetNote("No playlists yet")
            else list.forEachIndexed { i, (p, has) ->
                PlaceRow(p.title, p.countText, p.thumbnail, has, line = i > 0) {
                    remote = list.map { if (it.first.id == p.id) it.first to !has else it }
                    app.graph.actions.setInAccountPlaylist(p.id, video, !has, p.title)
                }
            }
        }
        Row(Modifier.fillMaxWidth().rowLine()) { SheetActions(listOf("New playlist" to { creating = true })) }
    }

    if (creating) {
        NewPlaylistDialog(signedIn, onDismiss = { creating = false }) { name, onAccount, private ->
            creating = false
            if (onAccount) app.graph.actions.createAccountPlaylist(name, private, video)
            else app.graph.actions.addToLocalPlaylist(app.graph.library.createPlaylist(name), listOf(video))
            closeSheet[0]?.invoke {} ?: onDismiss()
        }
    }
}

/** Somewhere a video can be kept, ticked when it is. */
@Composable
private fun PlaceRow(name: String, detail: String?, picture: String?, has: Boolean, line: Boolean = true, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val on = animateFloatAsState(if (has) 1f else 0f, motion(Sp.Snappy.unit), label = "tick")
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.rowLine(line).toggleable(has, role = Role.Checkbox) { haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff); onClick() }
            .fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(72.dp, 42.dp).clip(RoundedCornerShape(9.dp)).background(veil()), contentAlignment = Alignment.Center) {
            if (picture != null) RemoteImage(picture, Modifier.fillMaxSize(), RoundedCornerShape(9.dp)) else Icon(OrielIcons.Playlist, null, tint = quietInk(), modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1) }
        }
        Box(
            Modifier.size(26.dp).border(1.5.dp, ink.copy(alpha = 0.35f), CircleShape).clip(CircleShape).drawBehind { drawCircle(ink, size.minDimension / 2 * on.value.coerceAtLeast(0f)) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                OrielIcons.Check, null, tint = MaterialTheme.colorScheme.surface,
                modifier = Modifier.size(14.dp).graphicsLayer { alpha = on.value.coerceIn(0f, 1f); scaleX = on.value; scaleY = on.value },
            )
        }
    }
}
