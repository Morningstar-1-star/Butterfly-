package app.oriel.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.FeedLayoutAction
import app.oriel.ui.components.LocalAmbient
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.TextAction
import app.oriel.ui.components.lead
import app.oriel.ui.components.pagePadding
import app.oriel.ui.components.rememberMosaic
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalLiquidGlassEnabled
import app.oriel.ui.theme.LocalLiquidMotion
import app.oriel.util.Thumbnails
import app.oriel.sources.ExternalStreams
import app.oriel.sources.OnDeviceSources
import app.oriel.sources.SearchSourcesRow
import app.oriel.sources.SourceItemSheet
import app.oriel.sources.SourceMediaItem
import app.oriel.sources.externalSearchResults
import app.oriel.sources.searchSourceChoices
import app.oriel.ui.components.OrielSheet
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Search: the field focused on arrival, over recent searches and a few to try; suggestions as you
 * type, with what's already yours that matches (channels you follow, videos you've watched); then
 * the results, titled with what was asked.
 */
@Composable
fun SearchScreen(initial: String?) {
    val app = LocalAppState.current
    val graph = app.graph
    val model: SearchModel = viewModel(key = "search:${initial.orEmpty()}") { SearchModel(graph, initial, createSavedStateHandle()) }
    val state by model.state.collectAsState()
    // Only the recent searches: the whole library moves with every resume point while something plays.
    val recent by graph.library.state.collectSlice { it.searchHistory.distinct().take(20) }
    var focused by remember { mutableStateOf(false) }
    var filtersOpen by remember { mutableStateOf(false) }
    val sourcesPrefs by graph.sourcesConfig.state.collectAsState()
    var activeSourceId by remember { mutableStateOf("youtube") }
    var extItems by remember { mutableStateOf<List<SourceMediaItem>>(emptyList()) }
    var extLoading by remember { mutableStateOf(false) }
    var extError by remember { mutableStateOf<String?>(null) }
    var extSelected by remember { mutableStateOf<SourceMediaItem?>(null) }
    val extScope = rememberCoroutineScope()
    val sourceChoices = remember(sourcesPrefs.sextbEnabled) { searchSourceChoices(sourcesPrefs.sextbEnabled) }
    val activeSourceLabel = sourceChoices.firstOrNull { it.id == activeSourceId }?.label ?: "YouTube"
    val isExternalSearch = activeSourceId != "youtube"
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberPageState()
    val deckState = rememberLazyListState()
    val page = state.page
    val filters = remember(page?.filters) { page?.filters.orEmpty().distinctBy { it.label }.take(24) }
    val showResults = !isExternalSearch && state.submitted != null && (!focused || state.query == state.submitted)
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }

    val resultsShown by rememberUpdatedState(showResults)
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= listState.layoutInfo.totalItemsCount - 6 } == true }
            .collectLatest { near -> while (near) { if (resultsShown) model.loadMore(); kotlinx.coroutines.delay(1_000) } }
    }
    // Looking further through what's offered only puts the keyboard away: the words stay being typed.
    LaunchedEffect(deckState.isScrollInProgress) { if (deckState.isScrollInProgress) keyboard?.hide() }
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress && focused) { focusManager.clearFocus(); keyboard?.hide() } }
    // Liquid with glass, the field is the tab bar's Search droplet at the bottom, as the mock has it.
    val bottomField = LocalLiquidMotion.current && LocalLiquidGlassEnabled.current && LocalTabBarVisible.current
    // At the bottom the field is the tab bar's, composed a frame or two after this page.
    suspend fun focusField() {
        repeat(30) {
            if (focused) return
            runCatching { focus.requestFocus() }
            withFrameNanos { }
        }
    }
    // Arriving with nothing searched yet means you're here to type, as on YouTube: the field takes focus.
    LaunchedEffect(Unit) { if (state.submitted == null) { focusField(); keyboard?.show() } }
    // Search asked for again while open: back to the top of the results, or into the field.
    val shownAt = remember { System.nanoTime() }
    LaunchedEffect(Unit) {
        app.searchAgain.filter { it > shownAt }.collect {
            if (state.submitted != null && listState.firstVisibleItemIndex > 0) listState.animateScrollToItem(0)
            else { focusField(); keyboard?.show() }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current

    fun runExternalSearch(sourceId: String, q: String) {
        val clean = q.trim()
        if (clean.isEmpty()) {
            extItems = emptyList()
            extError = null
            return
        }
        extScope.launch {
            extLoading = true
            extError = null
            runCatching {
                when {
                    sourceId.startsWith("od:") -> OnDeviceSources.search(context, sourceId.removePrefix("od:"), clean)
                    else -> emptyList()
                }
            }.onSuccess { extItems = it }
                .onFailure { extError = it.message ?: "Search failed" }
            extLoading = false
        }
    }

    fun submit(q: String, voice: Boolean = false) {
        focusManager.clearFocus(); keyboard?.hide()
        model.submit(q, voice = voice)
        if (activeSourceId != "youtube") runExternalSearch(activeSourceId, q)
        app.scope.launch { listState.scrollToItem(0) }
    }

    // Voice search: the system's speech recogniser (Google's, on most phones) hears the query
    // and it's searched straight away, as YouTube's microphone does. Hidden where there's none.
    val voiceIntent = remember {
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Search")
    }
    val canListen = remember { voiceIntent.resolveActivity(context.packageManager) != null }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (!heard.isNullOrEmpty()) { model.type(heard); submit(heard, voice = true) }
    }
    val haptics = rememberHaptics()
    val voiceButton: @Composable () -> Unit = {
        Box(
            Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Search by voice") {
                haptics.play(Haptic.Tap)
                focusManager.clearFocus(); keyboard?.hide()
                runCatching { listen.launch(voiceIntent) }
            },
            contentAlignment = Alignment.Center,
        ) { Icon(OrielIcons.Mic, "Search by voice", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
    }
    val field: @Composable (Modifier) -> Unit = remember {
        { m -> BottomSearchField(state.query, model::type, ::submit, m, focus, { focused = it }, if (canListen) voiceButton else null) }
    }
    DisposableEffect(bottomField) {
        if (bottomField) app.searchField = field
        onDispose { if (app.searchField === field) app.searchField = null }
    }

    // Suggestions and recents are one centred column; results are the feed's grid.
    val layout = LocalWindowLayout.current
    val kind = if (showResults) PageWidth.Feed else PageWidth.List
    val columns = layout.columns(kind)
    val mosaic = rememberMosaic(Unit)
    val typing = !showResults && state.query.isNotBlank() && state.query != state.submitted
    val typed = if (typing) state.query.trim() else ""
    val library = remember(graph) { graph.library.state }
    val yours = remember(typed) { if (typed.length < 2) Yours() else Yours.matching(typed, library.value) }
    val deck = bottomField && !showResults && !isExternalSearch
    LaunchedEffect(typed) { deckState.scrollToItem(0) }
    val sourceChipItem: LazyListScope.() -> Unit = {
        item(key = "bf-search-sources") {
            SearchSourcesRow(
                selectedId = activeSourceId,
                includeAdult = sourcesPrefs.sextbEnabled,
                onSelect = { choice ->
                    activeSourceId = choice.id
                    val currentQ = state.submitted ?: state.query
                    if (choice.id != "youtube" && currentQ.isNotBlank()) runExternalSearch(choice.id, currentQ)
                },
            )
        }
    }
    val list: LazyListScope.() -> Unit = {
        sourceChipItem()
        when {
            isExternalSearch -> externalSearchResults(
                sourceLabel = activeSourceLabel,
                query = (state.submitted ?: state.query).trim(),
                loading = extLoading,
                error = extError,
                items = extItems,
                onRetry = { runExternalSearch(activeSourceId, state.submitted ?: state.query) },
                onOpen = { extSelected = it },
            )
            typing -> suggestionItems(Typing(typed, state.suggestions, yours), upward = deck, ::submit) { model.type("$it ") }
            showResults -> {
                resultHeader(state, model, filters.isNotEmpty()) { filtersOpen = true }
                resultItems(state, model, columns, layout.shortColumns(PageWidth.Feed), mosaic)
            }
            else -> idleItems(recent, upward = deck, ::submit, onRemove = graph.library::removeSearch, onClear = graph.library::clearSearches)
        }
    }
    if (deck) SearchDeck(deckState, focused, state.query.length, list)
    else if (bottomField) {
        Box(Modifier.fillMaxSize().imePadding()) {
            PageScaffold(
                title = state.submitted, onBack = app::back, state = listState, largeTitle = false, width = kind,
                actions = { FeedLayoutAction() }, content = list,
            )
        }
    } else Column(
        Modifier.fillMaxSize().then(if (showResults) Modifier.background(MaterialTheme.colorScheme.background) else Modifier.searchGlow(focused, state.query.length, fromTop = true)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.widthIn(max = layout.contentWidth(PageWidth.List)).fillMaxWidth().statusBarsPadding().padding(start = PAGE_GUTTER, end = PAGE_GUTTER - 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(
                state.query, model::type, ::submit, Modifier.weight(1f), focusRequester = focus, onFocus = { focused = it },
                idleTrailing = if (canListen) voiceButton else null,
            )
            AnimatedVisibility(focused || state.submitted != null, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
                Row {
                    Spacer(Modifier.width(4.dp))
                    TextAction("Cancel", { focusManager.clearFocus(); keyboard?.hide(); model.clear() })
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(if (scrolled) MaterialTheme.colorScheme.outlineVariant else Color.Transparent))
        LazyColumn(
            state = listState, contentPadding = pagePadding(top = 0.dp, withTabBar = LocalTabBarVisible.current, horizontal = layout.inset(kind)), content = list,
            modifier = Modifier.fillMaxSize(),
        )
    }
    if (filtersOpen) FiltersSheet(state, model) { filtersOpen = false }
    extSelected?.let { item ->
        OrielSheet({ extSelected = null }, scrollable = true) {
            SourceItemSheet(
                item = item,
                client = graph.mediaServer,
                onPlay = { stream, all ->
                    extSelected = null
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
                        altStreams = all,
                        heatmap = stream.heatmap,
                    )
                    app.openVideo(video)
                },
                onDownload = { stream ->
                    com.example.downloader.DownloadRepository(context).enqueueDownload(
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
}
