package app.oriel.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.oriel.core.model.ChatMessage
import app.oriel.ui.AppState
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.LoadingRow
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.popIn
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.veil
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.NoticeRow
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent
import kotlinx.coroutines.launch

/** What's being said beside a live stream, the newest at the foot. It keeps up by itself until it's scrolled back. */
@Composable
internal fun LiveChat(app: AppState, token: String, list: LazyListState) {
    val model = app.watch.chat
    val chat by model.state.collectAsState()
    var tries by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    // The page stays under the fullscreen picture, where nobody reads it.
    val covered = app.sheet.fullscreen
    LaunchedEffect(token, tries, covered) { if (!covered) owner.repeatOnLifecycle(Lifecycle.State.STARTED) { model.follow(token) } }
    if (chat.messages.isEmpty()) return when {
        chat.failed -> MessageState("Couldn't load the chat.", action = "Try again", onAction = { tries++ })
        chat.loading -> LoadingRow()
        else -> MessageState(if (chat.over) "The chat is over." else "Nobody has said anything yet.")
    }
    // Where the reader left it when they last let go: at the foot it keeps up, further back it stays.
    var keepsUp by remember { mutableStateOf(true) }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { moving -> if (!moving) keepsUp = !list.canScrollBackward } }
    val newest = chat.messages.first().id
    LaunchedEffect(newest) { if (keepsUp && !list.isScrollInProgress) list.requestScrollToItem(0) }
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceAnimation.current
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, contentPadding = PaddingValues(top = 12.dp, bottom = 14.dp)) {
                items(chat.messages, key = { it.id }) { ChatLine(it) { id -> app.openChannel(id) } }
            }
            if (!keepsUp) JumpPill("Newest", Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                keepsUp = true
                scope.launch { if (reduce || list.firstVisibleItemIndex > 30) list.scrollToItem(0) else list.animateScrollToItem(0) }
            }
        }
        if (chat.failed) NoticeRow("The chat stopped loading.", action = "Try again", onAction = { tries++ })
        else if (chat.over) Text(
            "The chat is over.", style = MaterialTheme.typography.bodyMedium, color = quietInk(),
            modifier = Modifier.padding(horizontal = SHEET_GUTTER, vertical = 12.dp),
        )
    }
}

/** Takes a list that was scrolled away back to where it keeps up: the newest of a chat, the line being said. */
@Composable
internal fun JumpPill(text: String, modifier: Modifier, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        modifier.popIn().clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.heightIn(min = 44.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.background(MaterialTheme.colorScheme.onSurface, CircleShape).padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}

/** Who and what, close together: a chat is skimmed. The stream's own people stand out, and so does a Super Chat. */
@Composable
private fun ChatLine(message: ChatMessage, onAuthor: (String) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val channel = message.channelId
    val paid = if (message.paid != null) Modifier.background(accent().copy(alpha = 0.18f), RoundedCornerShape(16.dp)) else Modifier
    Row(Modifier.padding(horizontal = SHEET_GUTTER - 8.dp, vertical = 1.dp).fillMaxWidth().then(paid).semantics(mergeDescendants = true) {}.padding(horizontal = 8.dp, vertical = 6.dp)) {
        Avatar(
            message.avatar, 26.dp, name = message.author.removePrefix("@"),
            modifier = Modifier.padding(top = 1.dp).clickable(null, TilePress, enabled = channel != null, onClickLabel = "Open the channel") { channel?.let(onAuthor) },
        )
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    message.author, style = MaterialTheme.typography.labelMedium, color = if (message.isOwner) ink else quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).then(if (message.isOwner) Modifier.background(veil(), CircleShape).padding(horizontal = 8.dp, vertical = 1.dp) else Modifier),
                )
                val role = when { message.isOwner -> null; message.isModerator -> "Moderator"; message.isMember -> "Member"; else -> null }
                role?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = accent(), modifier = Modifier.padding(start = 7.dp)) }
                message.paid?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = ink, modifier = Modifier.padding(start = 8.dp)) }
            }
            if (message.text.isNotEmpty()) Text(message.text, style = MaterialTheme.typography.bodyLarge, color = ink)
        }
    }
}
