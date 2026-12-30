package app.oriel.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Video
import app.oriel.ui.AppState
import app.oriel.ui.components.LoadingRow
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.veil
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent
import app.oriel.ui.theme.fade
import app.oriel.util.Format
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** What's said in the video, to read along with, search, and jump around by. It follows the video while the line playing is in sight. */
@Composable
internal fun Transcript(app: AppState, video: Video, list: LazyListState) {
    val captions by app.watch.captions.collectAsState()
    var tries by remember { mutableIntStateOf(0) }
    var failed by remember(video.id) { mutableStateOf(false) }
    var lines by remember(video.id) { mutableStateOf<List<TranscriptLine>?>(null) }
    LaunchedEffect(video.id, captions.known, captions.selected, captions.translateTo, tries) {
        app.watch.wantExtras()
        if (!captions.known) return@LaunchedEffect
        failed = false
        val cues = app.watch.transcript()
        if (cues != null) lines = transcriptLines(cues) else failed = true
    }
    var query by rememberSaveable(video.id) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val all = lines
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime)) {
        when {
            failed && all == null -> MessageState("Couldn't load the transcript.", action = "Try again", onAction = { tries++ })
            all == null -> LoadingRow()
            all.isEmpty() -> MessageState("This video has no captions to read.")
            else -> {
                SearchField(
                    query, { query = it }, { focus.clearFocus() }, Modifier.padding(horizontal = SHEET_GUTTER - 4.dp).padding(bottom = 8.dp),
                    placeholder = "Find in the transcript", shape = RoundedCornerShape(50), fill = veil(),
                )
                Lines(app, all, query.trim(), list)
            }
        }
    }
}

@Composable
private fun Lines(app: AppState, all: List<TranscriptLine>, query: String, list: LazyListState) {
    val shown = remember(all, query) { if (query.isEmpty()) all else all.filter { it.text.contains(query, ignoreCase = true) } }
    if (shown.isEmpty()) return MessageState("Nobody says “$query”.")
    val position = rememberPosition(app.connection, 300)
    val playing by remember(all) { derivedStateOf { all.indexOfLast { it.startMs <= position.longValue } } }
    val reduce = LocalReduceAnimation.current
    val scope = rememberCoroutineScope()
    var follows by rememberFollows(list, all, query, playing)
    val haptics = rememberHaptics()
    val now = all.getOrNull(playing)?.startMs
    val mark = accent()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp)) {
            items(shown, key = { it.startMs.toString() + it.text.hashCode() }) { line ->
                Line(line, line.startMs == now, query, mark) { haptics.play(Haptic.Select); app.connection.seekTo(line.startMs) }
            }
        }
        if (query.isEmpty() && !follows) JumpPill("Now", Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
            follows = true
            scope.launch { list.toLine(playing, reduce) }
        }
    }
}

/**
 * Whether [list] keeps to the line being said, which it does until the reader scrolls that out of sight, and again
 * once it's back in: a seek or a skipped segment is followed, reading ahead isn't undone.
 */
@Composable
private fun rememberFollows(list: LazyListState, all: List<TranscriptLine>, query: String, playing: Int): MutableState<Boolean> {
    val reduce = LocalReduceAnimation.current
    val at by rememberUpdatedState(playing)
    val follows = remember(all, query) { mutableStateOf(true) }
    fun inSight() = list.layoutInfo.visibleItemsInfo.any { it.index == at - 1 || it.index == at }
    LaunchedEffect(all, query) { list.scrollToItem(if (query.isEmpty()) (at - 1).coerceAtLeast(0) else 0) }
    LaunchedEffect(list, all, query) { snapshotFlow { list.isScrollInProgress }.drop(1).collect { moving -> if (!moving) follows.value = inSight() } }
    LaunchedEffect(playing) {
        if (query.isNotEmpty() || list.isScrollInProgress) return@LaunchedEffect
        if (inSight()) follows.value = true
        if (follows.value) list.toLine(playing, reduce)
    }
    return follows
}

/** With the line before [index] at the top, so what was just said can still be read. */
private suspend fun LazyListState.toLine(index: Int, reduce: Boolean) =
    (index - 1).coerceAtLeast(0).let { if (reduce) scrollToItem(it) else animateScrollToItem(it) }

@Composable
private fun Line(line: TranscriptLine, playing: Boolean, query: String, mark: Color, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val colour by animateColorAsState(if (playing || query.isNotEmpty()) ink else quietInk(), fade(), label = "line")
    val words = remember(line.text, query, mark) { marked(line.text, query, mark) }
    Row(
        Modifier.fillMaxWidth().clickable(null, TilePress, role = Role.Button, onClickLabel = "Play from here", onClick = onClick)
            .semantics { selected = playing }.heightIn(min = 44.dp).padding(horizontal = SHEET_GUTTER, vertical = 9.dp),
    ) {
        Text(
            Format.durationMs(line.startMs), style = MaterialTheme.typography.labelMedium, color = if (playing) ink else quietInk(),
            modifier = Modifier.widthIn(min = 48.dp).padding(top = 3.dp, end = 10.dp),
        )
        Text(words, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp), color = colour, modifier = Modifier.weight(1f))
    }
}

private fun marked(text: String, query: String, mark: Color) = buildAnnotatedString {
    append(text)
    if (query.isEmpty()) return@buildAnnotatedString
    var at = text.indexOf(query, ignoreCase = true)
    while (at >= 0) {
        addStyle(SpanStyle(background = mark.copy(alpha = 0.35f)), at, at + query.length)
        at = text.indexOf(query, at + query.length, ignoreCase = true)
    }
}
