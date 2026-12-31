package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.VerifiedBadge
import app.oriel.ui.components.quietInk
import app.oriel.ui.navigation.SourcesRoute
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.TopicRoute
import app.oriel.ui.theme.LiveRed
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.accent
import app.oriel.util.Thumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext

/**
 * Explore hub closely modeled on the uploaded liquid-glass YouTube Explore mockups:
 *  - Featured Hero Carousel cards with "Explore" wordmark, top-right Cast/Sources + More glass buttons,
 *    centered pager dots above the title, channel + verified badge + views, and "Watch Live ▶" / "Play ▶" pill
 *  - Horizontal category shelves (Live Now, News, Sports, Music, Gaming, Learning, Fashion) with rounded cards,
 *    avatar + title + verified badge + views + ⋮ menu button, and "View All" pills
 *  - Inline sub-category filter pills strip ("Top Stories", "Sports", "News", ...) above the second hero block
 *  - Repeating Hero + Shelf rhythm for deep visual scrolling + "Open Music" action button + Butterfly Sources strip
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
    var selectedTopic by remember { mutableStateOf<Topic?>(null) }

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
                            .take(14)
                    }.getOrDefault(emptyList())
                    topic to vids
                }
            }.awaitAll()
        }
        loaded.forEach { (topic, vids) ->
            if (vids.isNotEmpty()) topicVideos[topic] = vids
        }
    }

    val liveHero = remember(topicVideos.size, selectedTopic) {
        val primary = if (selectedTopic != null) topicVideos[selectedTopic!!].orEmpty()
        else (topicVideos[Topic.LIVE].orEmpty().take(2) + topicVideos[Topic.GAMING].orEmpty().take(2) + topicVideos[Topic.SPORTS].orEmpty().take(1))
        primary.distinctBy { it.id }.take(5)
    }
    val newsHero = remember(topicVideos.size) {
        topicVideos[Topic.NEWS].orEmpty().take(5)
    }
    val sportsHero = remember(topicVideos.size) {
        topicVideos[Topic.SPORTS].orEmpty().take(5)
    }

    val isDark = LocalIsDark.current
    val cardBg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.08f else 0.05f)
    val glassBorder = Color.White.copy(alpha = if (isDark) 0.14f else 0.45f)

    val moreFeed = remember(topicVideos.size, selectedTopic) {
        val pool = if (selectedTopic != null) listOf(topicVideos[selectedTopic!!].orEmpty().drop(4))
        else Topic.entries.map { topicVideos[it].orEmpty().drop(4) }
        val max = pool.maxOfOrNull { it.size } ?: 0
        buildList {
            for (i in 0 until max) {
                for (b in pool) b.getOrNull(i)?.let(::add)
            }
        }.distinctBy { it.id }.take(24)
    }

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
        // Section 1: Hero Carousel #1 (Live / Featured)
        item(key = "hero-1") {
            if (liveHero.isNotEmpty()) {
                ExploreHeroCarousel(
                    videos = liveHero,
                    label = "Explore",
                    onPlay = { app.openVideo(it) },
                    onSources = { app.navigate(SourcesRoute) },
                    onMore = { app.showMenu(it) },
                )
            } else {
                HeroSkeleton(cardBg)
            }
        }

        // Section 2: Live Now Shelf
        if (selectedTopic == null || selectedTopic == Topic.LIVE) {
            item(key = "shelf-live") {
                ExploreTopicShelf(
                    title = "Live Now",
                    videos = topicVideos[Topic.LIVE].orEmpty(),
                    showLiveBadge = true,
                    cardBg = cardBg,
                    onViewAll = { app.navigate(TopicRoute(Topic.LIVE.name)) },
                    onPlay = { app.openVideo(it) },
                    onMore = { app.showMenu(it) },
                )
            }
        }

        // Inline Category Filter Pill Strip (matches screenshot 1)
        item(key = "inline-pills") {
            Row(
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChip("Top Stories", selected = selectedTopic == null) { selectedTopic = null }
                Topic.entries.forEach { t ->
                    ChoiceChip(if (t == Topic.LIVE) "Live" else t.title, selected = selectedTopic == t) {
                        selectedTopic = if (selectedTopic == t) null else t
                    }
                }
            }
        }

        // Section 3: Hero Carousel #2 (News) + News Shelf
        if (selectedTopic == null || selectedTopic == Topic.NEWS) {
            if (newsHero.isNotEmpty()) {
                item(key = "hero-news") {
                    ExploreHeroCarousel(
                        videos = newsHero,
                        label = "Explore",
                        onPlay = { app.openVideo(it) },
                        onSources = { app.navigate(SourcesRoute) },
                        onMore = { app.showMenu(it) },
                    )
                }
            }
            item(key = "shelf-news") {
                ExploreTopicShelf(
                    title = "News",
                    videos = topicVideos[Topic.NEWS].orEmpty(),
                    cardBg = cardBg,
                    onViewAll = { app.navigate(TopicRoute(Topic.NEWS.name)) },
                    onPlay = { app.openVideo(it) },
                    onMore = { app.showMenu(it) },
                )
            }
        }

        // Section 4: Hero Carousel #3 (Sports) + Sports Shelf
        if (selectedTopic == null || selectedTopic == Topic.SPORTS) {
            if (sportsHero.isNotEmpty()) {
                item(key = "hero-sports") {
                    ExploreHeroCarousel(
                        videos = sportsHero,
                        label = "Explore",
                        onPlay = { app.openVideo(it) },
                        onSources = { app.navigate(SourcesRoute) },
                        onMore = { app.showMenu(it) },
                    )
                }
            }
            item(key = "shelf-sports") {
                ExploreTopicShelf(
                    title = "Sports",
                    videos = topicVideos[Topic.SPORTS].orEmpty(),
                    cardBg = cardBg,
                    onViewAll = { app.navigate(TopicRoute(Topic.SPORTS.name)) },
                    onPlay = { app.openVideo(it) },
                    onMore = { app.showMenu(it) },
                )
            }
        }

        // Section 5: Music Shelf + "Open Music" pill (matches screenshot 4)
        if (selectedTopic == null || selectedTopic == Topic.MUSIC) {
            item(key = "shelf-music") {
                Column {
                    ExploreTopicShelf(
                        title = "Music",
                        videos = topicVideos[Topic.MUSIC].orEmpty(),
                        cardBg = cardBg,
                        onViewAll = { app.navigate(TopicRoute(Topic.MUSIC.name)) },
                        onPlay = { app.openVideo(it) },
                        onMore = { app.showMenu(it) },
                    )
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = PAGE_GUTTER, vertical = 4.dp)
                            .clip(CircleShape)
                            .background(if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black)
                            .clickable { app.navigate(TopicRoute(Topic.MUSIC.name)) }
                            .padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Open Music",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                        Spacer(Modifier.width(6.dp))
                        Icon(OrielIcons.Play, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Remaining Category Shelves (Gaming, Learning, Fashion)
        listOf(Topic.GAMING, Topic.LEARNING, Topic.FASHION)
            .filter { selectedTopic == null || selectedTopic == it }
            .forEach { topic ->
                item(key = "shelf:${topic.name}") {
                    ExploreTopicShelf(
                        title = topic.title,
                        videos = topicVideos[topic].orEmpty(),
                        cardBg = cardBg,
                        onViewAll = { app.navigate(TopicRoute(topic.name)) },
                        onPlay = { app.openVideo(it) },
                        onMore = { app.showMenu(it) },
                    )
                }
            }

        // Compact Butterfly Sources strip
        item(key = "bf-sources-strip") {
            Column(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Butterfly Sources", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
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
                                .border(0.6.dp, glassBorder, CircleShape)
                                .clickable { app.navigate(SourcesRoute) }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (entry.adult) OrielIcons.Stream else OrielIcons.Play,
                                null,
                                tint = accent(),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(entry.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Deep Vertical Feed ("More to Explore")
        if (moreFeed.isNotEmpty()) {
            item(key = "more-title") {
                Text(
                    if (selectedTopic != null) "More in ${selectedTopic!!.title}" else "More to Explore",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER).padding(top = 14.dp, bottom = 4.dp),
                )
            }
            items(moreFeed, key = { "more:${it.id}" }) { v ->
                ExploreWideCard(v, cardBg, glassBorder, onPlay = { app.openVideo(v) }, onMore = { app.showMenu(v) })
            }
        }
    }
}

@Composable
private fun HeroSkeleton(cardBg: Color) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 6.dp)
            .aspectRatio(16f / 11f)
            .clip(RoundedCornerShape(24.dp))
            .background(cardBg),
    )
}

@Composable
private fun ExploreHeroCarousel(
    videos: List<Video>,
    label: String,
    onPlay: (Video) -> Unit,
    onSources: () -> Unit,
    onMore: (Video) -> Unit,
) {
    val pager = rememberPagerState(pageCount = { videos.size })
    val shape = RoundedCornerShape(24.dp)
    Box(Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 6.dp)) {
        HorizontalPager(state = pager, pageSpacing = 12.dp, modifier = Modifier.fillMaxWidth()) { idx ->
            val video = videos[idx]
            val thumb = remember(video.id, video.thumbnail) { Thumbnails.of(video, 720) }
            Box(
                Modifier.fillMaxWidth()
                    .aspectRatio(16f / 11f)
                    .clip(shape)
                    .background(Color.Black)
                    .clickable { onPlay(video) },
            ) {
                RemoteImage(thumb, Modifier.fillMaxSize(), shape, border = false)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.28f),
                            0.35f to Color.Transparent,
                            0.62f to Color.Black.copy(alpha = 0.45f),
                            1f to Color.Black.copy(alpha = 0.92f),
                        ),
                    ),
                )
                // Top overlay bar matching screenshots: "Explore" left + 2 glass icon buttons right
                Row(
                    Modifier.align(Alignment.TopStart).fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HeroCircleButton(OrielIcons.Globe, "Sources", onSources)
                        HeroCircleButton(OrielIcons.More, "More") { onMore(video) }
                    }
                }
                // Bottom block: pager dots centered, title, channel + verified + views, Watch Live/Play pill
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    if (videos.size > 1) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            repeat(videos.size) { i ->
                                val active = pager.currentPage == i
                                Box(
                                    Modifier.padding(horizontal = 3.dp)
                                        .size(width = if (active) 7.dp else 5.dp, height = 5.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = if (active) 1f else 0.42f)),
                                )
                            }
                        }
                    }
                    Text(
                        video.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.size(8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 10.dp)) {
                            video.channel?.name?.takeIf { it.isNotBlank() }?.let { ch ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        ch,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (video.channel?.verified == true) VerifiedBadge(Color.White.copy(alpha = 0.85f))
                                }
                            }
                            video.viewsText?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.72f),
                                    maxLines = 1,
                                )
                            }
                        }
                        Row(
                            Modifier.clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.22f))
                                .border(0.7.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                                .clickable { onPlay(video) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                if (video.isLive) "Watch Live" else "Play",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                            Icon(OrielIcons.Play, null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroCircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier.size(34.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.42f))
            .border(0.6.dp, Color.White.copy(alpha = 0.30f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(17.dp))
    }
}

@Composable
private fun ExploreTopicShelf(
    title: String,
    videos: List<Video>,
    showLiveBadge: Boolean = false,
    cardBg: Color,
    onViewAll: () -> Unit,
    onPlay: (Video) -> Unit,
    onMore: (Video) -> Unit,
) {
    Column(Modifier.padding(top = 10.dp, bottom = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "View All",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clip(CircleShape)
                    .background(cardBg)
                    .clickable(onClick = onViewAll)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
        if (videos.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(videos.take(8), key = { "$title:${it.id}" }) { v ->
                    ExploreShelfCard(v, showLiveBadge || v.isLive, cardBg, onPlay = { onPlay(v) }, onMore = { onMore(v) })
                }
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(3) {
                    Box(Modifier.width(268.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(cardBg))
                }
            }
        }
    }
}

@Composable
private fun ExploreShelfCard(
    video: Video,
    live: Boolean,
    cardBg: Color,
    onPlay: () -> Unit,
    onMore: () -> Unit,
) {
    val thumb = remember(video.id, video.thumbnail) { Thumbnails.of(video, 480) }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.width(276.dp)
            .clip(shape)
            .background(cardBg)
            .clickable(onClick = onPlay),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            RemoteImage(thumb, Modifier.fillMaxSize(), RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp), border = false)
            if (live) {
                Text(
                    "● LIVE",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(LiveRed)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            } else video.durationSec?.takeIf { it > 0 }?.let { sec ->
                val dur = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)
                else "%d:%02d".format(sec / 60, sec % 60)
                Text(
                    dur,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(video.channel?.avatar, 32.dp, name = video.channel?.name)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    video.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val ch = video.channel?.name.orEmpty()
                    val views = video.viewsText.orEmpty()
                    val line = listOf(ch, views).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(
                        line,
                        style = MaterialTheme.typography.labelSmall,
                        color = quietInk(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (video.channel?.verified == true) VerifiedBadge(quietInk())
                }
            }
            Box(
                Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onMore),
                contentAlignment = Alignment.Center,
            ) {
                Icon(OrielIcons.More, "More", tint = quietInk(), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ExploreWideCard(
    video: Video,
    cardBg: Color,
    glassBorder: Color,
    onPlay: () -> Unit,
    onMore: () -> Unit,
) {
    val thumb = remember(video.id, video.thumbnail) { Thumbnails.of(video, 720) }
    val shape = RoundedCornerShape(CARD_CORNER + 4.dp)
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = FEED_GAP, vertical = 6.dp)
            .clip(shape)
            .background(cardBg)
            .border(0.5.dp, glassBorder, shape)
            .clickable(onClick = onPlay),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            RemoteImage(thumb, Modifier.fillMaxSize(), RoundedCornerShape(topStart = CARD_CORNER + 4.dp, topEnd = CARD_CORNER + 4.dp), border = false)
            if (video.isLive) {
                Text(
                    "● LIVE",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(LiveRed)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(video.channel?.avatar, 36.dp, name = video.channel?.name)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(video.channel?.name, video.viewsText, video.publishedText).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelMedium, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(34.dp).clip(CircleShape).clickable(onClick = onMore), contentAlignment = Alignment.Center) {
                Icon(OrielIcons.More, "More", tint = quietInk(), modifier = Modifier.size(18.dp))
            }
        }
    }
}
