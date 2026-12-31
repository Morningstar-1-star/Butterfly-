package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.Topic
import app.oriel.core.model.Video
import app.oriel.sources.OnDeviceSources
import app.oriel.ui.LocalAppState
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.quietInk
import app.oriel.ui.navigation.SourcesRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.TopicRoute
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.accent
import app.oriel.util.Thumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext

/**
 * Liquid-glass Explore hub modeled after the uploaded redesign:
 * - Clean non-overlapping header (`largeTitle = false`)
 * - Featured Hero carousel card with pager dots & "Play" pill
 * - Rich YouTube category shelves (Music, Gaming, News, Sports, Learning, Live) with 16:9 thumbnails & "View All" pills
 * - Compact Butterfly Sources strip with direct access to all curated extractors
 */
@Composable
fun ExploreScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val sourcesPrefs by graph.sourcesConfig.state.collectAsState()
    val catalog = remember(sourcesPrefs.sextbEnabled) {
        OnDeviceSources.catalog(includeAdult = sourcesPrefs.sextbEnabled)
    }
    val topicVideos = remember { mutableStateMapOf<Topic, List<Video>>() }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            Topic.entries.map { topic ->
                async {
                    val vids = runCatching {
                        graph.yt.topic(topic, fresh = false)
                            .shelves
                            .flatMap { it.items }
                            .filterIsInstance<Video>()
                            .distinctBy { it.id }
                            .take(10)
                    }.getOrDefault(emptyList())
                    topic to vids
                }
            }.awaitAll()
        }
        loaded.forEach { (topic, vids) ->
            if (vids.isNotEmpty()) topicVideos[topic] = vids
        }
    }

    val heroVideos = remember(topicVideos.size, topicVideos[Topic.MUSIC], topicVideos[Topic.NEWS], topicVideos[Topic.GAMING], topicVideos[Topic.SPORTS]) {
        buildList {
            listOf(Topic.MUSIC, Topic.NEWS, Topic.GAMING, Topic.SPORTS, Topic.LEARNING, Topic.LIVE).forEach { t ->
                topicVideos[t]?.firstOrNull()?.let(::add)
            }
        }.distinctBy { it.id }.take(6)
    }

    val cardBg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.085f else 0.05f)

    PageScaffold(
        title = "Explore",
        state = rememberPageState(),
        tab = Tab.SHORTS,
        width = PageWidth.Feed,
        largeTitle = false,
        actions = {
            ActionPill("Sources", OrielIcons.Globe, onClick = { app.navigate(SourcesRoute) })
        },
    ) {
        // Featured Hero Carousel
        if (heroVideos.isNotEmpty()) {
            item(key = "hero-carousel") {
                val pager = rememberPagerState(pageCount = { heroVideos.size })
                Column(Modifier.padding(top = 6.dp, bottom = 10.dp)) {
                    HorizontalPager(
                        state = pager,
                        contentPadding = PaddingValues(horizontal = FEED_GAP),
                        pageSpacing = 12.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) { idx ->
                        val v = heroVideos[idx]
                        HeroExploreCard(v) { app.openVideo(v) }
                    }
                    if (heroVideos.size > 1) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            repeat(heroVideos.size) { i ->
                                val active = pager.currentPage == i
                                Box(
                                    Modifier.padding(horizontal = 3.dp)
                                        .size(width = if (active) 18.dp else 6.dp, height = 6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (active) MaterialTheme.colorScheme.onSurface
                                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
                                        ),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            item(key = "hero-skeleton") {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 6.dp)
                        .aspectRatio(16f / 10f)
                        .clip(RoundedCornerShape(CARD_CORNER + 4.dp))
                        .background(cardBg),
                )
            }
        }

        // Compact Butterfly Sources strip
        item(key = "bf-sources-strip") {
            Column(Modifier.padding(top = 4.dp, bottom = 10.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "Butterfly Sources",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    )
                    ActionPill("Open all", OrielIcons.Chevron, onClick = { app.navigate(SourcesRoute) })
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    catalog.forEach { entry ->
                        Row(
                            Modifier.clip(CircleShape)
                                .background(cardBg)
                                .clickable { app.navigate(SourcesRoute) }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (entry.adult) OrielIcons.Stream else OrielIcons.Play,
                                null,
                                tint = accent(),
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(entry.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Category thumbnail shelves
        Topic.entries.forEach { topic ->
            val vids = topicVideos[topic].orEmpty()
            item(key = "topic:${topic.name}") {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                topic.title,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (vids.isNotEmpty()) "Featured right now" else "Loading category…",
                                style = MaterialTheme.typography.labelMedium,
                                color = quietInk(),
                            )
                        }
                        ActionPill("View All", null, onClick = { app.navigate(TopicRoute(topic.name)) })
                    }
                    if (vids.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(vids, key = { "${topic.name}:${it.id}" }) { v ->
                                ExploreThumbCard(v) { app.openVideo(v) }
                            }
                        }
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(3) {
                                Box(
                                    Modifier.width(240.dp).aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(cardBg),
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "explore-tip") {
            Text(
                "Shorts are hidden while Explore mode is active. Switch back anytime in Settings → Appearance.",
                style = MaterialTheme.typography.labelMedium,
                color = quietInk(),
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 14.dp),
            )
        }
    }
}

@Composable
private fun HeroExploreCard(video: Video, onClick: () -> Unit) {
    val thumb = remember(video.id, video.thumbnail) { Thumbnails.of(video, 720) }
    Box(
        Modifier.fillMaxWidth()
            .aspectRatio(16f / 10f)
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick),
    ) {
        RemoteImage(thumb, Modifier.fillMaxSize(), RoundedCornerShape(22.dp), border = false)
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.45f to Color.Black.copy(alpha = 0.25f),
                    1f to Color.Black.copy(alpha = 0.86f),
                ),
            ),
        )
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    video.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(video.channel?.name, video.viewsText).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            Row(
                Modifier.clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.24f))
                    .clickable(onClick = onClick)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("Play", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
                Icon(OrielIcons.Play, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun ExploreThumbCard(video: Video, onClick: () -> Unit) {
    val thumb = remember(video.id, video.thumbnail) { Thumbnails.of(video, 480) }
    val bg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.08f else 0.045f)
    Column(
        Modifier.width(248.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            RemoteImage(thumb, Modifier.fillMaxSize(), RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp), border = false)
            video.durationSec?.takeIf { it > 0 }?.let { sec ->
                val dur = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)
                else "%d:%02d".format(sec / 60, sec % 60)
                Text(
                    dur,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                video.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(video.channel?.name, video.viewsText).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = quietInk(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}
