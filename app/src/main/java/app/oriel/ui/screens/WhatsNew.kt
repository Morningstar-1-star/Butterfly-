package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.oriel.BuildConfig
import app.oriel.ui.AppState
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SheetLabel
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetUnfold
import app.oriel.ui.components.quietInk
import app.oriel.update.NoteLine
import app.oriel.update.Release
import app.oriel.update.ReleaseHistory
import app.oriel.update.ReleaseNotes
import app.oriel.update.SemVer
import app.oriel.update.Updates
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Release notes: headings, bullets that hang, and paragraphs. */
@Composable
internal fun Notes(lines: List<NoteLine>, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth()) {
    val ink = MaterialTheme.colorScheme.onSurface
    lines.forEachIndexed { i, line ->
        val words = buildAnnotatedString {
            line.runs.forEach { r -> if (r.strong) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(r.text) } else append(r.text) }
        }
        when (line.kind) {
            NoteLine.Kind.HEADING -> Text(
                words, style = MaterialTheme.typography.titleMedium, color = ink,
                modifier = Modifier.padding(top = if (i == 0) 0.dp else 16.dp, bottom = 4.dp).semantics { heading() },
            )
            NoteLine.Kind.BULLET -> Row(Modifier.padding(vertical = 4.dp)) {
                Box(Modifier.padding(top = 9.dp, end = 12.dp).size(5.dp).background(quietInk(), CircleShape))
                Text(words, style = MaterialTheme.typography.bodyLarge, color = ink)
            }
            NoteLine.Kind.TEXT -> Text(words, style = MaterialTheme.typography.bodyLarge, color = ink, modifier = Modifier.padding(vertical = 4.dp))
        }
    }
}

/** A release's whole notes, or what to say when it has none. */
@Composable
internal fun Notes(release: Release, modifier: Modifier = Modifier) {
    val lines = remember(release) { ReleaseNotes.parse(release.notes) }
    if (lines.isEmpty()) Text("Fixes and improvements.", style = MaterialTheme.typography.bodyLarge, color = quietInk(), modifier = modifier) else Notes(lines, modifier)
}

internal fun releaseDate(release: Release): String? = release.published?.let {
    runCatching { OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) }.getOrNull()
}

@Composable
internal fun WhatsNew(app: AppState) {
    val context = LocalContext.current
    val updates = remember(context) { Updates.get(context) }
    val state by updates.state.collectAsState()
    LaunchedEffect(updates) { updates.openHistory() }
    WhatsNew(state.history, BuildConfig.VERSION_NAME, state.betaUpdates, updates::openHistory, app::openExternally)
}

/** What's in the version on this phone, then in any that were passed over to get to it, then in older ones. */
@Composable
internal fun WhatsNew(history: ReleaseHistory, installed: String, betas: Boolean, retry: () -> Unit, open: (String) -> Unit) {
    val here = remember(installed) { SemVer.parse(installed) } ?: return
    val past = remember(history.releases, here, betas) { ReleaseNotes.between(history.releases, FIRST, here, betas || here.isPreRelease) }
    val from = remember(history.from) { history.from?.let(SemVer::parse) }
    val lead = past.firstOrNull()
    if (lead == null) {
        when {
            history.loading -> Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) { ActivityIndicator() }
            history.failed -> {
                SheetNote("GitHub, where the notes are kept, didn't answer.")
                SheetActions(listOf("Try again" to retry))
            }
            else -> SheetNote("There are no notes for this version yet.")
        }
        return
    }
    val passed = if (from == null) emptyList() else past.drop(1).filter { it.semVer > from }
    SheetNote(listOfNotNull("Butterfly ${lead.version}", releaseDate(lead)).joinToString(" · "))
    Notes(lead, Modifier.padding(horizontal = SHEET_GUTTER, vertical = 4.dp))
    passed.forEach { r ->
        SheetLabel("Also new since $from, in ${r.version}", Modifier.padding(top = 8.dp))
        Notes(r, Modifier.padding(horizontal = SHEET_GUTTER))
    }
    val older = past.drop(1 + passed.size)
    if (older.isNotEmpty()) {
        SheetLabel("Earlier", Modifier.padding(top = 8.dp))
        older.forEachIndexed { i, r -> SheetUnfold(r.version, releaseDate(r).orEmpty(), line = i > 0) { Notes(r) } }
    }
    SheetActions(listOf("Open on GitHub" to { open(lead.page) }), Modifier.padding(top = 6.dp))
}

private val FIRST = SemVer.parse("0.0.0")!!
