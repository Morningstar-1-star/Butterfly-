package app.oriel.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.COMMENT_LIMIT
import app.oriel.core.model.AccountInfo
import app.oriel.core.model.Comment
import app.oriel.ui.AppState
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.popIn
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.veil
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.GlyphPress
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent
import kotlinx.coroutines.launch

private val Field = RoundedCornerShape(22.dp)

/** Where a comment is written, at the foot of the others and above the keyboard. [onPosted]: a comment of its own went up. */
@Composable
internal fun CommentWriter(app: AppState, model: CommentsModel, onPosted: suspend () -> Unit) {
    val page = model.state.collectAsState().value.page
    val account by app.graph.account.account.collectAsState()
    val room = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)).padding(horizontal = SHEET_GUTTER - 4.dp).padding(top = 6.dp, bottom = 10.dp)
    // Known only once the comments are here; where they're off or closed there's nothing to write in.
    if (page == null || page.disabledReason != null) return
    if (!app.graph.yt.isSignedIn) SignInToWrite(app, room) else if (page.writeToken != null) Writer(app, model, account, room, onPosted)
}

@Composable
private fun SignInToWrite(app: AppState, modifier: Modifier) {
    Box(
        modifier.heightIn(min = 44.dp).background(veil(), Field).clickable(null, TilePress, role = Role.Button) {
            if (app.sheet.expanded) app.sheet.collapse()
            app.signIn()
        }.padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text("Sign in to comment", style = MaterialTheme.typography.bodyLarge, color = quietInk()) }
}

@Composable
private fun Writer(app: AppState, model: CommentsModel, me: AccountInfo?, modifier: Modifier, onPosted: suspend () -> Unit) {
    val c by model.state.collectAsState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val answering = c.answering
    val editing = c.editing
    var gifSheetOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = answering != null || editing != null) { model.stop() }
    LaunchedEffect(answering?.id, editing?.id) { if (answering != null || editing != null) focus.requestFocus() }
    val label = if (editing != null) "Your comment" else if (answering != null) "Write a reply" else "Comment as ${me.shownName()}"
    val send = {
        val own = answering == null && editing == null
        haptics.play(Haptic.Select)
        model.send(me) { failure ->
            if (failure != null) app.notice(failure) else {
                focusManager.clearFocus()
                if (own) scope.launch { onPosted() }
            }
        }
    }
    Column(modifier) {
        Doing(answering, editing) { haptics.play(Haptic.Tap); model.stop() }
        Row(verticalAlignment = Alignment.Bottom) {
            Avatar(me?.avatar, 32.dp, Modifier.padding(bottom = 6.dp), name = me?.name)
            Row(Modifier.padding(start = 10.dp).weight(1f).background(veil(), Field), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f).heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 11.dp), contentAlignment = Alignment.CenterStart) {
                    if (model.draft.text.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicTextField(
                        value = model.draft, onValueChange = { if (it.text.length <= COMMENT_LIMIT) model.draft = it },
                        enabled = !c.sending, maxLines = 5,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(accent()),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label },
                    )
                }
                Box(
                    Modifier.size(44.dp).clickable(null, GlyphPress, role = Role.Button, onClickLabel = "Attach GIF") {
                        haptics.play(Haptic.Tap)
                        gifSheetOpen = true
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("GIF", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = quietInk())
                }
                if (model.draft.text.isNotBlank()) SendButton(c.sending, send)
            }
        }
    }
    if (gifSheetOpen) {
        GifCommentSheet(
            onDismiss = { gifSheetOpen = false },
            onPick = { url ->
                val prefix = if (model.draft.text.isBlank() || model.draft.text.endsWith(" ")) "" else " "
                val next = (model.draft.text + prefix + url).take(COMMENT_LIMIT)
                model.draft = TextFieldValue(next, TextRange(next.length))
                gifSheetOpen = false
                app.notice("GIF link added to comment")
            },
        )
    }
}

private val QUICK_GIFS = listOf(
    "Applaud" to "https://media.giphy.com/media/l3q2XhfQ8oCkm1Ts4/giphy.gif",
    "Fire" to "https://media.giphy.com/media/l0MYt5jPR6QX5pnqM/giphy.gif",
    "Mind blown" to "https://media.giphy.com/media/xT0xeJpnrWC4XWblEk/giphy.gif",
    "Laughing" to "https://media.giphy.com/media/10JhviFuU2gWD6/giphy.gif",
    "Thumbs up" to "https://media.giphy.com/media/111ebonMs90YLu/giphy.gif",
    "Popcorn" to "https://media.giphy.com/media/pUeXcg80cO8I8/giphy.gif",
)

@Composable
private fun GifCommentSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var customUrl by remember { mutableStateOf("") }
    OrielSheet(onDismiss, scrollable = true) {
        SheetTitle("Add a GIF")
        SheetNote("YouTube's API blocks direct binary GIF uploads from third-party clients, so GIFs are attached as previewable links in Butterfly.")
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_GUTTER, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QUICK_GIFS.take(3).forEach { (label, url) ->
                ChoiceChip(label, selected = false) { onPick(url) }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_GUTTER, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QUICK_GIFS.drop(3).forEach { (label, url) ->
                ChoiceChip(label, selected = false) { onPick(url) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.padding(horizontal = SHEET_GUTTER), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = customUrl,
                onValueChange = { customUrl = it },
                label = { Text("Paste GIF URL (Giphy / Tenor / .gif)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ActionPill("Attach GIF link", null, filled = true, onClick = {
                val u = customUrl.trim()
                if (u.startsWith("http://") || u.startsWith("https://")) onPick(u)
            })
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun AccountInfo?.shownName() = this?.handle ?: this?.name ?: "yourself"

@Composable
private fun Doing(answering: Comment?, editing: Comment?, onStop: () -> Unit) {
    val what = if (editing != null) "Editing your comment" else "Replying to ${answering?.author ?: return}"
    val stop = if (editing != null) "Stop editing" else "Stop replying"
    Row(Modifier.fillMaxWidth().padding(start = 42.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            what, style = MaterialTheme.typography.labelLarge, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 16.dp),
        )
        Box(Modifier.size(44.dp).clickable(null, GlyphPress, role = Role.Button, onClick = onStop), contentAlignment = Alignment.Center) {
            Icon(OrielIcons.Close, stop, tint = quietInk(), modifier = Modifier.size(13.dp))
        }
    }
}

@Composable
private fun SendButton(sending: Boolean, onSend: () -> Unit) {
    Box(Modifier.size(44.dp).clickable(null, GlyphPress, enabled = !sending, role = Role.Button, onClick = onSend), contentAlignment = Alignment.Center) {
        if (sending) ActivityIndicator(size = 20.dp)
        else Box(Modifier.popIn().size(34.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(OrielIcons.Send, "Post", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
        }
    }
}
