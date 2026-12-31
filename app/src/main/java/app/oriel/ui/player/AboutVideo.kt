package app.oriel.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Video
import app.oriel.core.model.WatchPage
import app.oriel.sources.ExternalStreams
import app.oriel.ui.AppState
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SkeletonLine
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rowLine
import app.oriel.ui.components.veil
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.ArtworkPalette
import app.oriel.ui.theme.CardPress
import app.oriel.ui.theme.LiveRed
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.accent
import kotlinx.coroutines.launch


/**
 * What the video is about, set on the page itself: how many watched and when, then the first
 * thing its author says of it. A tap opens the whole of it ([AboutPanel]).
 */
@Composable
internal fun AboutLines(video: Video, page: WatchPage?, palette: ArtworkPalette, modifier: Modifier, hideLead: Boolean = false, onClick: () -> Unit) {
    val lead = remember(page?.description) {
        lead(page?.description.orEmpty())
            .replace(Regex("""[→\-–>]*\s*Show\s+more\s*>?""", RegexOption.IGNORE_CASE), "")
            .trim()
    }
    val ink = palette.onBackground
    Column(
        Modifier.fillMaxWidth().then(modifier).clickable(null, CardPress, enabled = page != null, onClickLabel = "Open the description", onClick = onClick)
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (video.isLive) Text(
                "LIVE", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.W700), color = Color.White,
                modifier = Modifier.padding(end = 8.dp).background(LiveRed, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
            )
            val facts = listOfNotNull((page?.viewCountShort ?: video.viewsText)?.let { audience(it, video.isLive) }, page?.relativeDate ?: video.publishedText)
            Text(
                facts.joinToString("  ·  "), style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (page != null) Icon(OrielIcons.Chevron, null, tint = ink.copy(alpha = QUIET), modifier = Modifier.padding(start = 6.dp).size(11.dp))
        }
        if (page == null) {
            SkeletonLine(0.95f, height = 11.dp, modifier = Modifier.padding(top = 10.dp))
            SkeletonLine(0.6f, height = 11.dp, modifier = Modifier.padding(top = 8.dp))
        } else if (!hideLead && lead.isNotEmpty()) {
            Text(
                lead, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp), color = ink.copy(alpha = QUIET),
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private fun WatchPage.blurb(): Blurb = blurb(description.orEmpty(), chapters = chapters.isNotEmpty())

/** The whole description: its figures, what the author says, the chapters, their links, and whatever they put after those. */
@Composable
internal fun AboutPanel(app: AppState, video: Video, page: WatchPage, list: LazyListState, onTranscript: () -> Unit) {
    LaunchedEffect(video.id) { app.watch.wantExtras() }
    val captions by app.watch.captions.collectAsState()
    val extEntry = remember(video.id) {
        if (ExternalStreams.isExternalId(video.id)) {
            ExternalStreams.lookup(ExternalStreams.tokenOf(video.id))
        } else null
    }
    val parts = remember(page.description, page.chapters.isEmpty()) { page.blurb() }
    val taps = remember(app) { TextTaps(onTime = { app.connection.seekTo(it) }, onLink = { if (!app.openLink(it)) app.openExternally(it) }) }
    val chapters = remember(page.chapters) { page.chapters.distinctBy { it.startMs } }
    val position = rememberPosition(app.connection, 500)
    val playing by remember(chapters) { derivedStateOf { chapters.indexOfLast { it.startMs <= position.longValue } } }
    val reading = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp)
    val gutter = Modifier.padding(horizontal = SHEET_GUTTER)
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 6.dp, bottom = 32.dp)) {
        item(key = "title") { Text(video.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, modifier = gutter) }
        item(key = "figures") { Figures(video, page, extEntry?.dislikesText) }
        item(key = "ask-ai") { AskAboutVideoCard(app, video, page, gutter) }
        if (captions.tracks.isNotEmpty()) item(key = "transcript") { TranscriptTile(gutter.padding(bottom = 10.dp).animateItem(), onTranscript) }
        if (parts.body.isNotEmpty()) item(key = "body") { LinkedText(parts.body, taps, gutter.padding(top = 4.dp, bottom = 8.dp), style = reading) }
        if (extEntry != null && extEntry.cast.isNotEmpty()) {
            item(key = "ext-cast") {
                AboutHeading("Cast")
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    extEntry.cast.forEach { person ->
                        ChoiceChip(person, selected = false) {}
                    }
                }
            }
        }
        if (extEntry != null && extEntry.tags.isNotEmpty()) {
            item(key = "ext-tags") {
                AboutHeading("Tags")
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    extEntry.tags.take(24).forEach { tag ->
                        ChoiceChip("#$tag", selected = false) {}
                    }
                }
            }
        }
        if (chapters.isNotEmpty()) {
            item(key = "chapters") { AboutHeading("Chapters") }
            itemsIndexed(chapters, key = { _, ch -> "ch${ch.startMs}" }, contentType = { _, _ -> "chapter" }) { i, ch ->
                ChapterRow(ch, video.id, playing = i == playing) { app.connection.seekTo(ch.startMs) }
            }
        }
        if (parts.links.isNotEmpty()) {
            item(key = "links") { AboutHeading("Links") }
            itemsIndexed(parts.links, key = { _, l -> "l${l.url}" }, contentType = { _, _ -> "link" }) { i, link -> LinkRow(link, first = i == 0) { taps.onLink(link.url) } }
        }
        if (parts.smallPrint.isNotEmpty()) item(key = "rest") {
            AboutHeading("Also")
            LinkedText(parts.smallPrint, taps, gutter, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp))
        }
        if (page.description.isNullOrBlank() && extEntry?.cast.isNullOrEmpty() && extEntry?.tags.isNullOrEmpty()) item(key = "none") { Text("No description.", style = MaterialTheme.typography.bodyLarge, color = quietInk(), modifier = gutter.padding(top = 4.dp)) }
    }
}

@Composable
private fun AboutHeading(text: String) = Text(
    text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.padding(horizontal = SHEET_GUTTER).padding(top = 22.dp, bottom = 8.dp).semantics { heading() },
)

/** The numbers side by side, then the exact ones under them. */
@Composable
private fun Figures(video: Video, page: WatchPage, dislikes: String? = null) {
    val figures = buildList {
        (page.viewCountShort ?: video.viewsText)?.let { add(it.substringBefore(' ') to if (video.isLive) "watching" else "views") }
        page.likeCount?.let { add(it to "likes") }
        dislikes?.takeIf { it.isNotBlank() }?.let { add(it to "dislikes") }
        shortAge(page.relativeDate)?.let { add(it to "ago") }
    }
    val exact = listOfNotNull(page.viewCount, page.date).joinToString("  ·  ")
    Column(Modifier.padding(horizontal = SHEET_GUTTER, vertical = 14.dp)) {
        if (figures.isNotEmpty()) Row(Modifier.fillMaxWidth().background(veil(), RoundedCornerShape(18.dp)).padding(vertical = 13.dp)) {
            figures.forEach { (value, label) ->
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                    Text(label, style = MaterialTheme.typography.labelMedium, color = quietInk())
                }
            }
        }
        if (exact.isNotEmpty()) Text(exact, style = MaterialTheme.typography.labelMedium, color = quietInk(), modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun AskAboutVideoCard(app: AppState, video: Video, page: WatchPage, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val geminiKey by app.graph.settings.state.collectSlice { it.geminiApiKey }
    var question by remember(video.id) { mutableStateOf("") }
    var answer by remember(video.id) { mutableStateOf<VideoQaAnswer?>(null) }
    var loading by remember(video.id) { mutableStateOf(false) }

    fun ask(prompt: String) {
        if (loading) return
        scope.launch {
            loading = true
            val cues = runCatching { app.watch.transcript() }.getOrNull().orEmpty()
            answer = AskAboutVideo.answer(prompt, video, page, cues, geminiKey, app.graph.okHttp)
            loading = false
        }
    }

    Column(
        modifier.padding(bottom = 12.dp).fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(veil())
            .border(0.6.dp, accent().copy(alpha = 0.25f), RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("✦ Ask about this video", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
            ActionPill("Summarise", null, filled = true, onClick = { ask("Summarise the video") })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                placeholder = { Text("Ask a question…") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            ActionPill(if (loading) "…" else "Ask", OrielIcons.Send, onClick = {
                val q = question.trim()
                if (q.isNotEmpty()) ask(q)
            })
        }
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityIndicator(size = 18.dp)
                Text("Analyzing chapters & transcript…", style = MaterialTheme.typography.bodySmall, color = quietInk())
            }
        }
        answer?.let { ans ->
            Text(ans.text, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp), color = MaterialTheme.colorScheme.onSurface)
            if (ans.timestampsMs.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ans.timestampsMs.forEach { (ms, label) ->
                        ChoiceChip(label, selected = false) { app.connection.seekTo(ms) }
                    }
                }
            }
            Text(ans.source, style = MaterialTheme.typography.labelSmall, color = quietInk())
        }
    }
}

@Composable
private fun TranscriptTile(modifier: Modifier, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        modifier.fillMaxWidth().clickable(null, TilePress, role = Role.Button, onClick = onClick).background(veil(), RoundedCornerShape(18.dp))
            .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(OrielIcons.Transcript, null, tint = ink, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text("Transcript", style = MaterialTheme.typography.titleSmall, color = ink)
            Text("Read along, or find a moment by its words", style = MaterialTheme.typography.labelMedium, color = quietInk())
        }
        Icon(OrielIcons.Chevron, null, tint = quietInk(), modifier = Modifier.size(13.dp))
    }
}

/** A link by the name its author gave it, over where it goes. */
@Composable
private fun LinkRow(link: BlurbLink, first: Boolean, onClick: () -> Unit) {
    val site = remember(link.url) { link.url.substringAfter("://").removePrefix("www.").substringBefore('/') }
    Row(
        Modifier.rowLine(!first, SHEET_GUTTER).fillMaxWidth().clickable(null, TilePress, role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp).padding(horizontal = SHEET_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(link.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!link.label.contains(site, ignoreCase = true)) Text(site, style = MaterialTheme.typography.labelMedium, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(OrielIcons.OpenExternal, null, tint = quietInk(), modifier = Modifier.padding(start = 12.dp).size(16.dp))
    }
}
