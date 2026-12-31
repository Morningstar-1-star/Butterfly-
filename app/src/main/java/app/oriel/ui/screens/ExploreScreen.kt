package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.Topic
import app.oriel.sources.OnDeviceSources
import app.oriel.ui.LocalAppState
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.SectionHeader
import app.oriel.ui.components.quietInk
import app.oriel.ui.navigation.SourcesRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.TopicRoute
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.accent

/**
 * Explore tab shown in place of Shorts whenever "Hide Shorts" is enabled.
 * Combines YouTube Topic feeds with direct access to Butterfly's curated Sources.
 */
@Composable
fun ExploreScreen() {
    val app = LocalAppState.current
    val sourcesPrefs by app.graph.sourcesConfig.state.collectAsState()
    val catalog = remember(sourcesPrefs.sextbEnabled) {
        OnDeviceSources.catalog(includeAdult = sourcesPrefs.sextbEnabled)
    }
    val cardBg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.085f else 0.05f)

    PageScaffold(
        title = "Explore",
        state = rememberPageState(),
        tab = Tab.SHORTS,
        width = PageWidth.Feed,
        actions = {
            ActionPill("Sources", OrielIcons.Globe, onClick = { app.navigate(SourcesRoute) })
        },
    ) {
        item(key = "sources-banner") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 6.dp)
                    .clip(RoundedCornerShape(CARD_CORNER))
                    .background(cardBg)
                    .clickable { app.navigate(SourcesRoute) }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(accent().copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OrielIcons.Globe, null, tint = accent(), modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Butterfly Sources", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                    Text(
                        "Browse ${catalog.size} curated sources + MediaServer & downloads",
                        style = MaterialTheme.typography.bodySmall,
                        color = quietInk(),
                        maxLines = 2,
                    )
                }
                Icon(OrielIcons.Chevron, null, tint = quietInk(), modifier = Modifier.size(16.dp))
            }
        }

        item(key = "sources-header") {
            SectionHeader("Quick sources")
        }
        item(key = "sources-grid") {
            val rows = remember(catalog) { catalog.chunked(2) }
            Column(Modifier.padding(horizontal = FEED_GAP), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { entry ->
                            Row(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(cardBg)
                                    .clickable { app.navigate(SourcesRoute) }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (entry.adult) OrielIcons.Stream else OrielIcons.Play,
                                    null,
                                    tint = accent(),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(entry.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        item(key = "topics-header") {
            Spacer(Modifier.height(6.dp))
            SectionHeader("YouTube categories")
        }
        item(key = "topics-grid") {
            val rows = remember { Topic.entries.chunked(2) }
            Column(Modifier.padding(horizontal = FEED_GAP).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { topic ->
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(cardBg)
                                    .clickable { app.navigate(TopicRoute(topic.name)) }
                                    .padding(horizontal = 14.dp, vertical = 16.dp),
                            ) {
                                Text(topic.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        item(key = "explore-tip") {
            Text(
                "Shorts are hidden while Explore mode is active. Switch back anytime in Settings → Appearance.",
                style = MaterialTheme.typography.labelMedium,
                color = quietInk(),
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
            )
        }
    }
}
