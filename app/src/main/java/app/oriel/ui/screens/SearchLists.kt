package app.oriel.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.oriel.core.Topic
import app.oriel.core.model.Channel
import app.oriel.core.model.Video
import app.oriel.data.LibraryState
import app.oriel.ui.components.ChannelRow
import app.oriel.ui.components.ChipFlow
import app.oriel.ui.components.ChipsRow
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.FilterChip
import app.oriel.ui.components.LoadingRow
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.Mosaic
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetAction
import app.oriel.ui.components.SheetLabel
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.TextAction
import app.oriel.ui.components.VideoRow
import app.oriel.ui.components.cardSkeletons
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.feedShelves
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.TilePress

@Composable
private fun SearchHeading(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = PAGE_GUTTER, end = PAGE_GUTTER - 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextAction(action, onAction)
    }
}

/** What the library already has that matches a search being typed: opened without searching. */
internal class Yours(val channels: List<Channel> = emptyList(), val videos: List<Video> = emptyList()) {
    companion object {
        fun matching(typed: String, library: LibraryState): Yours = Yours(
            library.subscriptions.filter { it.title.contains(typed, ignoreCase = true) }.take(2),
            library.history.asSequence().map { it.video }.filter { it.title.contains(typed, ignoreCase = true) }.distinctBy { it.id }.take(3).toList(),
        )
    }
}

/** Before anything is typed: the searches made here before, then a few to try; [upward] when they're read up from the field. */
internal fun LazyListScope.idleItems(recent: List<String>, upward: Boolean, submit: (String) -> Unit, onRemove: (String) -> Unit, onClear: () -> Unit) {
    if (recent.isNotEmpty()) {
        val heading = { item(key = "recent-h") { SearchHeading("Recent", "Clear", onClear) } }
        if (!upward) heading()
        items(recent, key = { "r:$it" }, contentType = { "suggestion" }) { q ->
            SuggestionRow(AnnotatedString(q), OrielIcons.History, onClick = { submit(q) }, onFill = null, feedItem()) { onRemove(q) }
        }
        if (upward) heading()
    }
    item(key = "try") {
        Column(Modifier.padding(top = 10.dp, bottom = if (upward) 10.dp else 0.dp)) {
            SearchHeading("Try")
            ChipFlow(Modifier.padding(horizontal = PAGE_GUTTER)) {
                Topic.entries.forEach { t -> TryChip(t.title) { submit(t.title) } }
            }
        }
    }
}

@Composable
private fun TryChip(text: String, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.heightIn(min = 44.dp)
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), CircleShape).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)) }
}

/** The words so far, and what goes with them. */
internal class Typing(val typed: String, val suggestions: List<String>, val yours: Yours)

/** While it's typed: the words as they stand, how they might go on, and what's yours that matches; [upward] as in [idleItems]. */
internal fun LazyListScope.suggestionItems(typing: Typing, upward: Boolean, submit: (String) -> Unit, fill: (String) -> Unit) {
    val typed = typing.typed
    val yours = typing.yours
    item(key = "typed", contentType = "suggestion") { SuggestionRow(AnnotatedString(typed), OrielIcons.Search, onClick = { submit(typed) }, onFill = null) }
    items(typing.suggestions.distinct().filterNot { it.equals(typed, ignoreCase = true) }, key = { "s:$it" }, contentType = { "suggestion" }) { s ->
        SuggestionRow(completion(typed, s), OrielIcons.Search, onClick = { submit(s) }, onFill = { fill(s) }, feedItem())
    }
    if (yours.channels.isEmpty() && yours.videos.isEmpty()) return
    val heading = { item(key = "yours") { SearchHeading("Straight to") } }
    if (!upward) heading()
    items(yours.channels, key = { "yc:${it.id}" }, contentType = { "channel" }) { Box(feedItem()) { ChannelRow(it) } }
    items(yours.videos, key = { "yv:${it.id}" }, contentType = { "video" }) { Box(feedItem()) { VideoRow(it, thumbWidth = 104.dp) } }
    if (upward) heading()
}

/** The results' own chips, with the full filters behind the first, and what's on, each with its own ✕. */
internal fun LazyListScope.resultHeader(state: SearchState, model: SearchModel, hasFilters: Boolean, openFilters: () -> Unit) {
    state.page?.correctedQuery?.let { c ->
        item(key = "corrected") {
            Text(
                "Showing results for “$c”", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
            )
        }
    }
    if (state.chips.isNotEmpty() || hasFilters) item(key = "chips") {
        val chips = state.chips.mapIndexed { i, c -> c.copy(selected = if (state.selectedChip == null) i == 0 else c.title == state.selectedChip) }
        ChipsRow(chips, onSelect = model::chip, leading = if (hasFilters) ({
            FilterChip(if (state.picked.isEmpty()) "Filters" else "Filters · ${state.picked.size}", state.picked.isNotEmpty(), leading = OrielIcons.Tune, onClick = openFilters)
        }) else null)
    }
    if (state.picked.isNotEmpty()) item(key = "picked") {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_GUTTER, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.picked.forEach { f -> FilterChip(f.label, false, leading = OrielIcons.Close, role = Role.Button) { model.filter(f) } }
            if (state.picked.size > 1) FilterChip("Clear all", false, role = Role.Button) { model.filter(null) }
        }
    }
}

internal fun LazyListScope.resultItems(state: SearchState, model: SearchModel, columns: Int, shortColumns: Int, mosaic: Mosaic) {
    val page = state.page
    when {
        page == null && state.loading -> cardSkeletons(5, columns)
        page == null -> state.error?.let { e -> item(key = "error", contentType = "message") { MessageState(e, action = "Try again", onAction = model::retry) } }
        page.feed.isEmpty -> item(key = "none", contentType = "message") { MessageState(page.feed.message ?: "No results for “${state.submitted}”.", icon = OrielIcons.Search) }
        else -> {
            if (state.loading) item(key = "reloading") { LoadingRow() }
            else state.error?.let { e -> item(key = "notice") { NoticeRow(e, action = "Try again", onAction = model::retry) } }
            feedShelves(page.feed, keyPrefix = "search", columns = columns, shortColumns = shortColumns, mosaic = mosaic)
        }
    }
    moreFooter(state.loadingMore, state.moreFailed, model::retryMore)
}

/**
 * Every filter, from the unfiltered page and marked from the shown one: what's on, and what can't
 * go with it. Picks apply at once and the sheet stays, so several can be set in one go.
 */
@Composable
internal fun FiltersSheet(state: SearchState, model: SearchModel, onDismiss: () -> Unit) {
    val shown = state.page?.filters.orEmpty()
    OrielSheet(onDismiss) {
        SheetTitle("Filters", trailing = { if (state.picked.isNotEmpty()) SheetAction("Reset") { model.filter(null) } })
        state.allFilters.ifEmpty { shown }.groupBy { it.group }.forEach { (group, options) ->
            SheetLabel(group)
            ChipFlow(Modifier.padding(horizontal = SHEET_GUTTER)) {
                options.forEach { f ->
                    val on = state.picked.any { it.label == f.label } || (f.params == null && state.picked.none { it.group == f.group })
                    // One that can't go with the others stays in its place, faint.
                    val off = !on && shown.any { it.label == f.label && it.disabled }
                    ChoiceChip(f.label, on, enabled = !off) { if (!(on && f.params == null)) model.filter(f) }
                }
            }
        }
        if (state.loading) LoadingRow()
    }
}
