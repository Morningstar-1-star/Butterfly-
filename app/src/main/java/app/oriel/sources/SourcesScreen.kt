package app.oriel.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.ui.LocalAppState
import app.oriel.ui.PageWidth
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.CARD_CORNER
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.FEED_GAP
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetLabel
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetRow
import app.oriel.ui.components.SheetSwitch
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.quietInk
import app.oriel.ui.screens.PageScaffold
import app.oriel.ui.screens.rememberPageState
import app.oriel.ui.theme.LocalIsDark
import com.example.db.OfflineDownloadEntity
import com.example.downloader.DownloadRepository
import com.example.subtitles.SubtitleItem
import com.example.subtitles.SubtitleSearchQuery
import com.example.subtitles.plugin.SubtitlePluginRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Slim Butterfly Sources hub styled natively with liquid-glass chrome.
 * Supports Butterfly's curated native extractors (5 normal + 18+ + Sextb),
 * paginated Load More browsing, Home feed pinning with thumbnail badges, Downloads,
 * and SubtitleCat auto-captions.
 */
@Composable
fun SourcesScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val context = LocalContext.current
    val prefs by graph.sourcesConfig.state.collectAsState()
    val client = graph.mediaServer
    val scope = rememberCoroutineScope()
    val downloadsRepo = remember(context) { DownloadRepository(context) }
    val downloads by downloadsRepo.allDownloads.collectAsState(initial = emptyList())

    var tab by remember { mutableStateOf(SourceTab.ON_DEVICE) }
    var selectedOnDevice by remember { mutableStateOf("moviesmod") }
    var currentPage by remember { mutableStateOf(1) }
    var loadingMore by remember { mutableStateOf(false) }
    var canLoadMore by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<SourceMediaItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<ServerStatus?>(null) }
    var selectedItem by remember { mutableStateOf<SourceMediaItem?>(null) }
    var resolvingId by remember { mutableStateOf<String?>(null) }
    var showConfig by remember { mutableStateOf(false) }

    fun openExternalStream(item: SourceMediaItem, stream: SourceStreamOption) {
        val pid = item.provider.removePrefix("ondevice:").takeIf { it.isNotBlank() }
        val video = ExternalStreams.register(
            url = stream.url,
            title = item.title,
            sourceName = "${stream.server} · ${stream.quality}",
            isHls = stream.isHls,
            headers = stream.headers,
            thumbnail = item.image,
            audioUrl = stream.audioUrl,
            providerId = pid,
            sourceLink = item.link,
            channelName = stream.channelName,
            channelAvatar = stream.channelAvatar,
            description = stream.description,
            viewsText = stream.viewsText,
            likesText = stream.likesText,
            publishedText = stream.publishedText,
            durationSec = stream.durationSec,
            tags = stream.tags,
            cast = stream.cast,
            dislikesText = stream.dislikesText,
            previewThumbnails = stream.previewThumbnails,
            rawTitle = item.rawTitle ?: item.title,
        )
        app.openVideo(video)
    }

    fun quickPlay(item: SourceMediaItem, preferTrailer: Boolean = false) {
        if (resolvingId != null) return
        resolvingId = item.id
        scope.launch {
            try {
                val streams = runCatching {
                    when {
                        item.provider.startsWith("ondevice:") -> OnDeviceSources.resolve(context, item.provider, item.link)
                        item.provider == "sextb" -> {
                            val local = runCatching { OnDeviceSources.resolve(context, "sextb", item.link) }.getOrDefault(emptyList())
                            if (local.isNotEmpty()) local else client.resolveSextb(item.link)
                        }
                        else -> client.resolveProviderStreams(item.provider, item.link, item.type)
                    }
                }.getOrDefault(emptyList())
                val chosen = if (preferTrailer) {
                    streams.firstOrNull { st ->
                        val low = "${st.url} ${st.server} ${st.quality}".lowercase()
                        low.contains("trailer") || low.contains("preview") || low.contains("sample")
                    } ?: run {
                        app.notice("No separate trailer stream on this title")
                        return@launch
                    }
                } else {
                    streams.firstOrNull()
                }
                if (chosen != null) openExternalStream(item, chosen)
                else selectedItem = item
            } finally {
                if (resolvingId == item.id) resolvingId = null
            }
        }
    }

    var subResults by remember { mutableStateOf<List<SubtitleItem>>(emptyList()) }
    var subLoading by remember { mutableStateOf(false) }

    fun runLoad(resetPage: Boolean = true, block: suspend () -> List<SourceMediaItem>) {
        scope.launch {
            if (resetPage) {
                currentPage = 1
                loading = true
                error = null
            } else {
                loadingMore = true
            }
            runCatching { block() }
                .onSuccess { list ->
                    if (resetPage) items = list
                    else items = (items + list).distinctBy { it.link.ifBlank { it.id } }
                    canLoadMore = list.size >= 8
                }
                .onFailure { if (resetPage) error = it.message ?: "Request failed" }
            loading = false
            loadingMore = false
        }
    }

    fun loadNextPage() {
        if (loading || loadingMore || !canLoadMore) return
        val next = currentPage + 1
        currentPage = next
        val q = query.trim()
        when (tab) {
            SourceTab.ON_DEVICE -> runLoad(resetPage = false) {
                if (q.isEmpty()) OnDeviceSources.loadHome(context, selectedOnDevice, limit = 40, page = next)
                else OnDeviceSources.search(context, selectedOnDevice, q, limit = 40, page = next)
            }
            SourceTab.SEXTB -> runLoad(resetPage = false) {
                if (q.isEmpty()) OnDeviceSources.loadHome(context, "sextb", limit = 40, page = next)
                else OnDeviceSources.search(context, "sextb", q, limit = 40, page = next)
            }
            else -> canLoadMore = false
        }
    }

    LaunchedEffect(Unit) {
        scope.launch { status = client.checkStatus() }
        runLoad { OnDeviceSources.loadHome(context, selectedOnDevice) }
    }

    fun submitSearch() {
        val q = query.trim()
        when (tab) {
            SourceTab.ON_DEVICE -> runLoad {
                if (q.isEmpty()) OnDeviceSources.loadHome(context, selectedOnDevice)
                else OnDeviceSources.search(context, selectedOnDevice, q)
            }
            SourceTab.SEXTB -> runLoad {
                if (q.isEmpty()) {
                    val local = runCatching { OnDeviceSources.loadHome(context, "sextb") }.getOrDefault(emptyList())
                    if (local.isNotEmpty()) local else client.sextbFeed()
                } else {
                    val local = runCatching { OnDeviceSources.search(context, "sextb", q) }.getOrDefault(emptyList())
                    if (local.isNotEmpty()) local else client.sextbSearch(q)
                }
            }
            SourceTab.SUBTITLES -> if (q.isNotEmpty()) {
                scope.launch {
                    subLoading = true
                    subResults = withContext(Dispatchers.IO) {
                        val plugins = SubtitlePluginRegistry.getEnabledPlugins(context)
                        val sq = SubtitleSearchQuery(title = q)
                        plugins.flatMap { plugin ->
                            runCatching { plugin.search(sq) }.getOrDefault(emptyList())
                        }
                    }
                    subLoading = false
                }
            }
            SourceTab.DOWNLOADS -> Unit
        }
    }

    val visibleTabs = remember(prefs.sextbEnabled) {
        SourceTab.entries.filter { it != SourceTab.SEXTB || prefs.sextbEnabled }
    }
    val onDeviceList = remember(prefs.sextbEnabled) {
        OnDeviceSources.catalog(includeAdult = prefs.sextbEnabled)
    }

    PageScaffold(
        title = "Sources",
        state = rememberPageState(),
        onBack = app::back,
        width = PageWidth.Feed,
        largeTitle = false,
        titleTrailing = {
            ActionPill("Server", null, onClick = { showConfig = true })
        },
    ) {
        item(key = "status") {
            val activeCount = onDeviceList.size
            val s = status
            val helperLabel = if (s?.online == true) "movie fallback online" else "on-device ready"
            SheetNote("$activeCount On-Device Sources · $helperLabel · SubtitleCat auto-CC")
        }
        item(key = "tabs") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                visibleTabs.forEach { t ->
                    ChoiceChip(t.label, selected = tab == t) {
                        tab = t
                        error = null
                        when (t) {
                            SourceTab.ON_DEVICE -> runLoad { OnDeviceSources.loadHome(context, selectedOnDevice) }
                            SourceTab.SEXTB -> runLoad {
                                val local = runCatching { OnDeviceSources.loadHome(context, "sextb") }.getOrDefault(emptyList())
                                if (local.isNotEmpty()) local else client.sextbFeed()
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }
        if (tab == SourceTab.ON_DEVICE) {
            item(key = "ondevice-chips") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    onDeviceList.forEach { entry ->
                        ChoiceChip(entry.label, selected = selectedOnDevice == entry.id) {
                            selectedOnDevice = entry.id
                            runLoad {
                                if (query.isBlank()) OnDeviceSources.loadHome(context, entry.id)
                                else OnDeviceSources.search(context, entry.id, query.trim())
                            }
                        }
                    }
                }
            }
            item(key = "pin-home") {
                val pinned = selectedOnDevice in prefs.homeFeedSources
                val label = OnDeviceSources.labelOf(selectedOnDevice)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        if (pinned) "$label is mixed into your Home feed" else "Mix $label videos into Home feed",
                        style = MaterialTheme.typography.bodySmall,
                        color = quietInk(),
                        modifier = Modifier.weight(1f),
                    )
                    ActionPill(
                        if (pinned) "Pinned" else "Pin to Home",
                        if (pinned) OrielIcons.Check else OrielIcons.Add,
                        onClick = {
                            graph.sourcesConfig.update {
                                val next = if (pinned) it.homeFeedSources - selectedOnDevice else it.homeFeedSources + selectedOnDevice
                                it.copy(homeFeedSources = next)
                            }
                            app.notice(if (pinned) "Removed $label from Home" else "Pinned $label to Home")
                        },
                    )
                }
            }
        }
        if (tab != SourceTab.DOWNLOADS) {
            item(key = "search") {
                val hint = when (tab) {
                    SourceTab.ON_DEVICE -> "Search ${OnDeviceSources.labelOf(selectedOnDevice)}"
                    SourceTab.SUBTITLES -> "Movie, series, or release code (SubtitleCat)"
                    SourceTab.SEXTB -> "Search Sextb"
                    SourceTab.DOWNLOADS -> ""
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchField(
                        value = query,
                        onValueChange = { query = it },
                        onSearch = { submitSearch() },
                        modifier = Modifier.weight(1f),
                        placeholder = hint,
                    )
                    ActionPill("Go", null, onClick = { submitSearch() })
                }
            }
        }

        when (tab) {
            SourceTab.DOWNLOADS -> {
                if (downloads.isEmpty()) {
                    item(key = "dl-empty") {
                        Text(
                            "No downloads yet. Open any stream in Sources and tap Save.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = quietInk(),
                            modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 20.dp),
                        )
                    }
                } else {
                    items(downloads, key = { it.videoId }) { dl ->
                        DownloadRow(
                            dl = dl,
                            onPlay = {
                                val f = File(dl.localFilePath)
                                if (f.exists()) {
                                    val video = ExternalStreams.register(
                                        url = f.toURI().toString(),
                                        title = dl.title,
                                        sourceName = "Offline · ${dl.qualityLabel}",
                                        isHls = dl.localFilePath.endsWith(".m3u8", true),
                                        thumbnail = dl.thumbnailUrl,
                                    )
                                    app.openVideo(video)
                                } else {
                                    app.notice("Downloaded file missing")
                                }
                            },
                            onDelete = { downloadsRepo.deleteDownload(dl.videoId, dl.localFilePath) },
                        )
                    }
                }
            }
            SourceTab.SUBTITLES -> {
                item(key = "sub-info") {
                    SheetNote("SubtitleCat only — English subtitles auto-load in the player when opening Sextb, MoviesMod, or OlaMovies videos.")
                }
                if (subLoading) {
                    item(key = "sub-loading") { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ActivityIndicator() } }
                } else {
                    items(subResults, key = { "${it.providerId}:${it.id}:${it.downloadUrl}" }) { sub ->
                        SheetRow(
                            title = sub.title,
                            onClick = { app.notice("${sub.languageName} subtitle ready (${sub.providerName})") },
                            detail = "${sub.languageName} · ${sub.providerName}",
                        )
                    }
                }
            }
            else -> {
                if (loading) {
                    item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { ActivityIndicator() }
                    }
                } else if (error != null) {
                    item(key = "error") {
                        Column(Modifier.fillMaxWidth().padding(PAGE_GUTTER), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            ActionPill("Retry", null, onClick = { submitSearch() })
                        }
                    }
                } else if (items.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            "No items returned yet. Try another query, check 18+ toggle in Server settings, or retry.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = quietInk(),
                            modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 20.dp),
                        )
                    }
                } else {
                    items(items, key = { it.id }) { item ->
                        val isSextb = item.provider.contains("sextb", ignoreCase = true)
                        SourceItemRow(
                            item = item,
                            loading = resolvingId == item.id,
                            swipeForTrailer = isSextb,
                            onClick = { quickPlay(item) },
                            onMore = { selectedItem = item },
                            onTrailerSwipe = { quickPlay(item, preferTrailer = true) },
                        )
                    }
                    if (canLoadMore && (tab == SourceTab.ON_DEVICE || tab == SourceTab.SEXTB)) {
                        item(key = "load-more") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                ActionPill(
                                    if (loadingMore) "Loading…" else "Load more",
                                    null,
                                    onClick = { loadNextPage() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedItem?.let { item ->
        OrielSheet({ selectedItem = null }, scrollable = true) {
            SourceItemSheet(
                item = item,
                client = client,
                onPlay = { stream ->
                    selectedItem = null
                    openExternalStream(item, stream)
                },
                onDownload = { stream ->
                    downloadsRepo.enqueueDownload(
                        videoId = "${item.provider}_${stream.url.hashCode()}",
                        title = item.title,
                        channelName = stream.server,
                        thumbnailUrl = item.image,
                        qualityLabel = stream.quality,
                        downloadUrl = stream.url,
                        headers = stream.headers,
                    )
                    app.notice("Download queued: ${item.title}")
                },
            )
        }
    }

    if (showConfig) {
        OrielSheet({ showConfig = false }, scrollable = true) {
            SourcesSettingsPane(
                config = graph.sourcesConfig,
                client = client,
                onStatus = { status = it },
                onClose = { showConfig = false },
            )
        }
    }
}

@Composable
private fun DownloadRow(dl: OfflineDownloadEntity, onPlay: () -> Unit, onDelete: () -> Unit) {
    val bg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.08f else 0.045f)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 4.dp)
            .clip(RoundedCornerShape(CARD_CORNER)).background(bg)
            .clickable(onClick = onPlay).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(dl.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            val mb = dl.downloadedBytes / (1024 * 1024)
            Text("${dl.status} · ${dl.qualityLabel} · ${mb} MB", style = MaterialTheme.typography.bodySmall, color = quietInk())
        }
        ActionPill("Delete", null, onClick = onDelete)
    }
}

@Composable
private fun SourceItemRow(
    item: SourceMediaItem,
    loading: Boolean = false,
    swipeForTrailer: Boolean = false,
    onClick: () -> Unit,
    onMore: () -> Unit,
    onTrailerSwipe: () -> Unit = {},
) {
    val bg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.08f else 0.045f)
    var dragDx by remember(item.id) { mutableStateOf(0f) }
    val swipeMod = if (swipeForTrailer) {
        Modifier.pointerInput(item.id) {
            detectHorizontalDragGestures(
                onDragStart = { dragDx = 0f },
                onHorizontalDrag = { _, dx -> dragDx += dx },
                onDragEnd = {
                    if (dragDx > 110f) onTrailerSwipe()
                    dragDx = 0f
                },
                onDragCancel = { dragDx = 0f },
            )
        }
    } else Modifier
    Row(
        Modifier.fillMaxWidth().padding(horizontal = FEED_GAP, vertical = 4.dp)
            .clip(RoundedCornerShape(CARD_CORNER)).background(bg)
            .then(swipeMod)
            .clickable(onClick = onClick).padding(start = 10.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!item.image.isNullOrBlank()) {
            Box {
                RemoteImage(
                    item.image,
                    Modifier.width(108.dp).aspectRatio(16f / 9f),
                    RoundedCornerShape(10.dp),
                    border = false,
                    fitWithBackdrop = swipeForTrailer,
                )
                if (loading) {
                    Box(
                        Modifier.matchParentSize().clip(RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) { ActivityIndicator(size = 20.dp) }
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = if (swipeForTrailer) listOfNotNull(item.subtitle, "Swipe → for trailer").joinToString(" · ") else item.subtitle
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (loading && item.image.isNullOrBlank()) {
            ActivityIndicator(size = 18.dp)
        } else {
            Box(
                Modifier.size(34.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable(onClick = onMore),
                contentAlignment = Alignment.Center,
            ) {
                Icon(OrielIcons.More, "Servers & Download", tint = quietInk(), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun ColumnScope.SourceItemSheet(
    item: SourceMediaItem,
    client: MediaServerClient,
    onPlay: (SourceStreamOption) -> Unit,
    onDownload: (SourceStreamOption) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var episodes by remember { mutableStateOf<List<SourceEpisode>>(emptyList()) }
    var streams by remember { mutableStateOf<List<SourceStreamOption>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    fun loadStreams(link: String, type: String) {
        scope.launch {
            loading = true
            error = null
            runCatching {
                when {
                    item.provider.startsWith("ondevice:") -> OnDeviceSources.resolve(context, item.provider, link)
                    item.provider == "sextb" -> {
                        val local = runCatching { OnDeviceSources.resolve(context, "sextb", link) }.getOrDefault(emptyList())
                        if (local.isNotEmpty()) local else client.resolveSextb(link)
                    }
                    else -> client.resolveProviderStreams(item.provider, link, type)
                }
            }.onSuccess { streams = it }
                .onFailure { error = it.message ?: "Resolve failed" }
            loading = false
        }
    }

    LaunchedEffect(item.id) {
        if (!item.provider.startsWith("ondevice:") && item.provider != "sextb" && item.type == "series") {
            episodes = runCatching { client.fetchEpisodes(item.provider, item.link) }.getOrDefault(emptyList())
        }
        if (episodes.isEmpty()) loadStreams(item.link, item.type) else loading = false
    }

    SheetTitle(item.title)
    item.subtitle?.let { SheetNote(it) }
    Spacer(Modifier.height(8.dp))

    if (episodes.isNotEmpty()) {
        SheetLabel("Episodes")
        episodes.take(40).forEachIndexed { idx, ep ->
            SheetRow(ep.title, { loadStreams(ep.link, "series") }, line = idx > 0)
        }
    }

    when {
        loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ActivityIndicator() }
        error != null -> SheetNote(error.orEmpty())
        streams.isEmpty() -> SheetNote("No playable streams returned.")
        else -> {
            SheetLabel("Playable streams (tap Play or row)")
            streams.forEachIndexed { idx, st ->
                val detail = if (st.isHls) "${st.quality} · HLS" else st.quality
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { onPlay(st) }
                        .padding(horizontal = SHEET_GUTTER, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(st.server, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1)
                    }
                    ActionPill("Play", OrielIcons.Play, filled = true, onClick = { onPlay(st) })
                    ActionPill("", OrielIcons.Download, onClick = { onDownload(st) })
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.SourcesSettingsPane(
    config: SourcesConfig,
    client: MediaServerClient,
    onStatus: (ServerStatus) -> Unit = {},
    onClose: () -> Unit = {},
) {
    val prefs by config.state.collectAsState()
    val scope = rememberCoroutineScope()
    var urlDraft by remember(prefs.serverUrl) { mutableStateOf(prefs.serverUrl) }
    var keyDraft by remember(prefs.appKey) { mutableStateOf(prefs.appKey) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }

    SheetTitle("Server settings")
    Column(Modifier.padding(horizontal = SHEET_GUTTER), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = urlDraft,
            onValueChange = { urlDraft = it },
            label = { Text("Butterfly-MediaServer URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = keyDraft,
            onValueChange = { keyDraft = it },
            label = { Text("App Key (optional x-app-key)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill("Save", null, onClick = {
                config.update { it.copy(serverUrl = urlDraft, appKey = keyDraft) }
                statusText = "Saved."
            })
            ActionPill(if (checking) "Pinging…" else "Ping / Wake", null, onClick = {
                config.update { it.copy(serverUrl = urlDraft, appKey = keyDraft) }
                scope.launch {
                    checking = true
                    val res = client.checkStatus()
                    onStatus(res)
                    statusText = if (res.online) {
                        "Online · ${res.providerCount} providers · yt-dlp=${res.ytdlpReady} · TMDB=${res.tmdbReady}"
                    } else {
                        "${res.message} (DoH fallback enabled automatically)"
                    }
                    checking = false
                }
            })
        }
        statusText?.let { SheetNote(it) }
    }
    Spacer(Modifier.height(8.dp))
    SheetSwitch(
        title = "Show 18+ sources (Sextb, Pornhub, etc.)",
        checked = prefs.sextbEnabled,
        onChange = { on -> config.update { it.copy(sextbEnabled = on) } },
        detail = "Enables 18+ (Pornhub, Beeg, xHamster, Eporner) & Sextb",
    )
    SheetLabel("Mix sources into Home feed")
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_GUTTER, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OnDeviceSources.catalog(includeAdult = prefs.sextbEnabled).forEach { entry ->
            val on = entry.id in prefs.homeFeedSources
            ChoiceChip(entry.label, selected = on, multi = true) {
                config.update {
                    val next = if (on) it.homeFeedSources - entry.id else it.homeFeedSources + entry.id
                    it.copy(homeFeedSources = next)
                }
            }
        }
    }
    SheetNote("All multi-source calls use a cookie-free DoH client. YouTube cookies never leave YouTube.")
    SheetRow("Done", onClose, line = true)
}
