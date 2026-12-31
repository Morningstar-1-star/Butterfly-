package app.oriel.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.quietInk
import app.oriel.ui.theme.LocalIsDark

data class SearchSourceChoice(val id: String, val label: String)

fun searchSourceChoices(includeAdult: Boolean): List<SearchSourceChoice> = buildList {
    add(SearchSourceChoice("youtube", "YouTube"))
    add(SearchSourceChoice("tmdb", "TMDB"))
    add(SearchSourceChoice("ytdlp", "yt-dlp"))
    OnDeviceSources.catalog(includeAdult).forEach { entry ->
        add(SearchSourceChoice("od:${entry.id}", entry.label))
    }
}

@Composable
fun SearchSourcesRow(
    selectedId: String,
    includeAdult: Boolean,
    onSelect: (SearchSourceChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val choices = androidx.compose.runtime.remember(includeAdult) { searchSourceChoices(includeAdult) }
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        choices.forEach { choice ->
            ChoiceChip(choice.label, selected = selectedId == choice.id) { onSelect(choice) }
        }
    }
}

fun LazyListScope.externalSearchResults(
    sourceLabel: String,
    query: String,
    loading: Boolean,
    error: String?,
    items: List<SourceMediaItem>,
    onRetry: () -> Unit,
    onOpen: (SourceMediaItem) -> Unit,
) {
    when {
        loading -> item(key = "ext-loading") {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { ActivityIndicator() }
        }
        error != null -> item(key = "ext-error") {
            Column(Modifier.fillMaxWidth().padding(PAGE_GUTTER), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                ActionPill("Retry", null, onClick = onRetry)
            }
        }
        query.isBlank() -> item(key = "ext-hint") {
            Text(
                "Type a query above to search $sourceLabel.",
                style = MaterialTheme.typography.bodyMedium,
                color = quietInk(),
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 20.dp),
            )
        }
        items.isEmpty() -> item(key = "ext-empty") {
            Text(
                "No results on $sourceLabel for \"$query\".",
                style = MaterialTheme.typography.bodyMedium,
                color = quietInk(),
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 20.dp),
            )
        }
        else -> {
            item(key = "ext-count") {
                Text(
                    "${items.size} results from $sourceLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = quietInk(),
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                )
            }
            items(items, key = { "ext:${it.id}" }) { item ->
                ExternalResultCard(item) { onOpen(item) }
            }
        }
    }
}

@Composable
private fun ExternalResultCard(item: SourceMediaItem, onClick: () -> Unit) {
    val bg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.08f else 0.045f)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 4.dp)
            .clip(RoundedCornerShape(CARD_CORNER)).background(bg)
            .clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!item.image.isNullOrBlank()) {
            RemoteImage(item.image, Modifier.width(112.dp).aspectRatio(16f / 9f), RoundedCornerShape(10.dp), border = false)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Icon(OrielIcons.Chevron, null, tint = quietInk(), modifier = Modifier.size(16.dp))
    }
}
