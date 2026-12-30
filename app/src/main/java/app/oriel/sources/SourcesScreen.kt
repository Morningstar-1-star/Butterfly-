package app.oriel.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.SheetLabel
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetRow
import app.oriel.ui.components.SheetSwitch
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.quietInk
import app.oriel.ui.screens.PageScaffold
import app.oriel.ui.screens.rememberPageState
import app.oriel.ui.theme.LocalIsDark
import kotlinx.coroutines.launch

/**
 * Butterfly multi-source browser styled natively with Oriel's liquid-glass chrome.
 * All requests go through the cookie-free [MediaServerClient]; streams play directly
 * in Oriel's own [app.oriel.ui.player.PlayerHost].
 */
@Composable
fun SourcesScreen() {
    val app = LocalAppState.current
    val graph = app.graph
    val prefs by graph.sourcesConfig.state.collectAsState()
    val client = graph.mediaServer
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(SourceTab.TRENDING) }
    var query by remember { mutableStateOf("") }
    var providers by remember { mutableStateOf(MediaServerClient.DEFAULT_PROVIDERS) }
    var items by remember { mutableStateOf<List<SourceMediaItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<ServerStatus?>(null) }
    var selectedItem by remember { mutableStateOf<SourceMediaItem?>(null) }
    var showConfig by remember { mutableStateOf(false) }

    fun runLoad(block: suspend () -> List<SourceMediaItem>) {
        scope.launch {
            loading = true
            error = null
            runCatching { block() }
                .onSuccess { items = it }
                .onFailure { error = it.message ?: "Request failed" }
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        scope.launch {
            status = client.checkStatus()
            providers = runCatching { client.fetchProviders() }.getOrDefault(MediaServerClient.DEFAULT_PROVIDERS)
        }
        runLoad { client.tmdbTrending() }
    }

    fun submitSearch() {
        val q = query.trim()
        when (tab) {
            SourceTab.TRENDING -> runLoad { if (q.isEmpty()) client.tmdbTrending() else client.tmdbSearch(q) }
            SourceTab.PROVIDERS -> if (q.isNotEmpty()) runLoad { client.searchProvider(prefs.selectedProvider, q) }
            SourceTab.YTDLP -> if (q.isNotEmpty()) {
                if (q.startsWith("http://") || q.startsWith("https://")) {
                    selectedItem = SourceMediaItem("ytdlp:$q", "ytdlp", q, link = q, type = "video")
                } else {
                    runLoad { client.ytdlpSearch(q) }
                }
            }
            SourceTab.SEXTB -> runLoad { if (q.isEmpty()) client.sextbFeed() else client.sextbSearch(q) }
        }
    }

    val visibleTabs = remember(prefs.sextbEnabled) {
        SourceTab.entries.filter { it != SourceTab.SEXTB || prefs.sextbEnabled }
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
            val s = status
            val text = when {
                s == null -> "Connecting to MediaServer…"
                s.online -> "Online · ${s.providerCount} providers" + if (s.ytdlpReady) " · yt-dlp ready" else ""
                else -> s.message
            }
            SheetNote(text, Modifier.padding(horizontal = PAGE_GUTTER, vertical = 4.dp))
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
                        if (t == SourceTab.TRENDING) runLoad { client.tmdbTrending() }
                        if (t == SourceTab.SEXTB) runLoad { client.sextbFeed() }
                    }
                }
            }
        }
        if (tab == SourceTab.PROVIDERS) {
            item(key = "providers") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    providers.forEach { p ->
                        ChoiceChip(p.name, selected = prefs.selectedProvider == p.id) {
                            graph.sourcesConfig.update { it.copy(selectedProvider = p.id) }
                            if (query.isNotBlank()) runLoad { client.searchProvider(p.id, query.trim()) }
                        }
                    }
                }
            }
        }
        item(key = "search") {
            val hint = when (tab) {
                SourceTab.TRENDING -> "Search movies & shows (TMDB)"
                SourceTab.PROVIDERS -> "Search ${prefs.selectedProvider}"
                SourceTab.YTDLP -> "Search or paste any video URL"
                SourceTab.SEXTB -> "Search Sextb"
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
                ActionPill("Go", null) { submitSearch() }
            }
        }
        if (loading) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    ActivityIndicator()
                }
            }
        } else if (error != null) {
            item(key = "error") {
                Column(Modifier.fillMaxWidth().padding(PAGE_GUTTER), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    ActionPill("Retry", null) { submitSearch() }
                }
            }
        } else if (items.isEmpty()) {
            item(key = "empty") {
                Text(
                    "Enter a query or pick a source above.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = quietInk(),
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 20.dp),
                )
            }
        } else {
            items(items, key = { it.id }) { item ->
                SourceItemRow(item) { selectedItem = item }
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
                    val video = ExternalStreams.register(
                        url = stream.url,
                        title = item.title,
                        sourceName = "${stream.server} · ${stream.quality}",
                        isHls = stream.isHls,
                        headers = stream.headers,
                        thumbnail = item.image,
                    )
                    app.openVideo(video)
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
private fun SourceItemRow(item: SourceMediaItem, onClick: () -> Unit) {
    val bg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.08f else 0.045f)
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = FEED_GAP, vertical = 4.dp)
            .clip(RoundedCornerShape(CARD_CORNER))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!item.image.isNullOrBlank()) {
            RemoteImage(item.image, Modifier.width(104.dp).aspectRatio(16f / 9f), RoundedCornerShape(10.dp), border = false)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Icon(OrielIcons.Chevron, null, tint = quietInk(), modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun ColumnScope.SourceItemSheet(
    item: SourceMediaItem,
    client: MediaServerClient,
    onPlay: (SourceStreamOption) -> Unit,
) {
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
                when (item.provider) {
                    "unified" -> client.resolveUnified(item)
                    "ytdlp" -> client.ytdlpExtract(link)
                    "sextb" -> client.resolveSextb(link)
                    else -> client.resolveProviderStreams(item.provider, link, type)
                }
            }.onSuccess { streams = it }
                .onFailure { error = it.message ?: "Resolve failed" }
            loading = false
        }
    }

    LaunchedEffect(item.id) {
        if (item.provider !in setOf("unified", "ytdlp", "sextb") && item.type == "series") {
            episodes = runCatching { client.fetchEpisodes(item.provider, item.link) }.getOrDefault(emptyList())
        }
        if (episodes.isEmpty()) loadStreams(item.link, item.type) else loading = false
    }

    SheetTitle(item.title)
    item.subtitle?.let { SheetNote(it, Modifier.padding(horizontal = SHEET_GUTTER)) }
    Spacer(Modifier.height(8.dp))

    if (episodes.isNotEmpty()) {
        SheetLabel("Episodes")
        episodes.take(40).forEachIndexed { idx, ep ->
            SheetRow(ep.title, { loadStreams(ep.link, "series") }, line = idx > 0)
        }
    }

    when {
        loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ActivityIndicator() }
        error != null -> SheetNote(error.orEmpty(), Modifier.padding(horizontal = SHEET_GUTTER, vertical = 12.dp))
        streams.isEmpty() -> SheetNote("No playable streams returned.", Modifier.padding(horizontal = SHEET_GUTTER, vertical = 12.dp))
        else -> {
            SheetLabel("Playable streams")
            streams.forEachIndexed { idx, st ->
                val detail = if (st.isHls) "${st.quality} · HLS" else st.quality
                SheetRow(st.server, { onPlay(st) }, detail = detail, line = idx > 0)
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
            ActionPill("Save", null) {
                config.update { it.copy(serverUrl = urlDraft, appKey = keyDraft) }
                statusText = "Saved."
            }
            ActionPill(if (checking) "Pinging…" else "Ping / Wake", null) {
                config.update { it.copy(serverUrl = urlDraft, appKey = keyDraft) }
                scope.launch {
                    checking = true
                    val res = client.checkStatus()
                    onStatus(res)
                    statusText = if (res.online) {
                        "Online · ${res.providerCount} providers · yt-dlp=${res.ytdlpReady} · TMDB=${res.tmdbReady}"
                    } else {
                        res.message
                    }
                    checking = false
                }
            }
        }
        statusText?.let { SheetNote(it) }
    }
    Spacer(Modifier.height(8.dp))
    SheetSwitch(
        title = "Show 18+ Sextb tab",
        checked = prefs.sextbEnabled,
        onChange = { on -> config.update { it.copy(sextbEnabled = on) } },
        detail = "Routes /sextb/* via Butterfly-MediaServer",
    )
    SheetNote("All multi-source calls use a cookie-free client. YouTube cookies never leave YouTube.", Modifier.padding(horizontal = SHEET_GUTTER, vertical = 10.dp))
    SheetRow("Done", onClose, line = true)
}
