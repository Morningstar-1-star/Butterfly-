package app.oriel.ui.player

import androidx.compose.runtime.Stable
import app.oriel.AppGraph
import app.oriel.core.CaptionTrack
import app.oriel.core.Cue
import app.oriel.core.Storyboard
import app.oriel.core.extras.ReturnDislike
import app.oriel.core.model.Item
import app.oriel.core.model.Video
import app.oriel.core.model.WatchPage
import app.oriel.playback.PlayerConnection
import app.oriel.ui.screens.friendlyError
import app.oriel.ui.screens.notePageFailure
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class WatchState(
    val video: Video? = null,
    val page: WatchPage? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val related: List<Item> = emptyList(),
    val relatedContinuation: String? = null,
    val loadingMore: Boolean = false,
    val votes: ReturnDislike.Votes? = null,
)

data class CaptionsState(
    val tracks: List<CaptionTrack> = emptyList(),
    val selected: CaptionTrack? = null,
    val translateTo: String? = null,
    val cues: List<Cue> = emptyList(),
    /** Whether YouTube has said what [tracks] there are, none included. */
    val known: Boolean = false,
)

/**
 * Everything the watch page shows about the video that's playing: its page
 * (title, channel, likes, description, chapters, related), comments,
 * captions and Return YouTube Dislike's estimate. It follows the player, so
 * when Autoplay moves on the page moves with it.
 */
@Stable
class WatchModel(private val graph: AppGraph, private val connection: PlayerConnection, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(WatchState())
    val state: StateFlow<WatchState> = _state.asStateFlow()
    val talk = CommentsModel(graph.yt, scope)
    val chat = LiveChatModel(graph.yt)
    private val _captions = MutableStateFlow(CaptionsState())
    val captions: StateFlow<CaptionsState> = _captions.asStateFlow()
    private val _subSearching = MutableStateFlow(false)
    val subSearching: StateFlow<Boolean> = _subSearching.asStateFlow()
    private val _lastSubQuery = MutableStateFlow("")
    val lastSubQuery: StateFlow<String> = _lastSubQuery.asStateFlow()
    private val _lastSubError = MutableStateFlow<String?>(null)
    val lastSubError: StateFlow<String?> = _lastSubError.asStateFlow()
    /** Scrub previews for the video on the page; null until loaded, and for live streams. */
    private val _storyboard = MutableStateFlow<Storyboard?>(null)
    val storyboard: StateFlow<Storyboard?> = _storyboard.asStateFlow()

    private var loadJob: Job? = null
    private var captionsJob: Job? = null
    private var storyboardJob: Job? = null
    private var activeExternalSubKey: String? = null
    private val externalCuesCache = java.util.concurrent.ConcurrentHashMap<String, List<Cue>>()
    private val externalTrackMeta = java.util.concurrent.ConcurrentHashMap<String, com.example.subtitles.SubtitleItem>()
    // Tracked so a new video cancels it: a late answer would otherwise land on whatever the page shows by then.
    private var relatedMoreJob: Job? = null
    /** Released when the current video's captions and storyboard should be fetched; see [load]. */
    private var extrasWanted: CompletableDeferred<Unit>? = null
    private var playlistId: String? = null
    private var index: Int? = null

    init {
        scope.launch {
            connection.current.filterNotNull().distinctUntilChangedBy { it.id }.collect { video ->
                if (_state.value.video?.id != video.id) load(video)
            }
        }
    }

    /** Shows [state] as if it had loaded, for screenshots. */
    @androidx.annotation.VisibleForTesting
    internal fun preview(state: WatchState, comments: CommentsState = CommentsState(), storyboard: Storyboard? = null, captions: CaptionsState = CaptionsState()) {
        _captions.value = captions
        _state.value = state
        talk.clear(comments)
        _storyboard.value = storyboard
    }

    /** Opens [video]'s page; [playlistId] keeps the playlist panel when it was opened from one. */
    fun load(video: Video, playlistId: String? = this.playlistId, index: Int? = null) {
        this.playlistId = playlistId
        this.index = index
        loadJob?.cancel()
        relatedMoreJob?.cancel()
        talk.clear()
        chat.clear()
        if (app.oriel.sources.ExternalStreams.isExternalId(video.id)) {
            captionsJob?.cancel()
            activeExternalSubKey = null
            _subSearching.value = false
            _lastSubError.value = null
            _captions.value = CaptionsState(known = false)
            _storyboard.value = null
            val token = app.oriel.sources.ExternalStreams.tokenOf(video.id)
            val entry = app.oriel.sources.ExternalStreams.lookup(token)
            val initialPage = entry?.let { e -> buildExternalWatchPage(video, e) }
            if (entry != null && entry.comments.isNotEmpty()) {
                talk.clear(
                    CommentsState(
                        page = app.oriel.core.model.CommentsPage(
                            countText = entry.comments.size.toString(),
                            comments = entry.comments,
                        ),
                        comments = entry.comments,
                    ),
                )
            }
            _state.value = WatchState(video = initialPage?.video ?: video, page = initialPage, loading = true)
            val pid = entry?.providerId?.takeIf { it.isNotBlank() }?.lowercase()
            val detectedCode = extractBestSubtitleCode(entry, video)
            _lastSubQuery.value = detectedCode ?: (entry?.rawTitle ?: video.title)
            val shouldAutoSub = pid in setOf("sextb", "moviesmod", "olamovies") || detectedCode != null
            if (shouldAutoSub) {
                loadExternalSubtitles(video.id, video.title, detectedCode ?: (entry?.rawTitle ?: video.title))
            } else {
                _captions.value = CaptionsState(known = true)
            }
            loadJob = scope.launch {
                val enriched = if (entry != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { app.oriel.sources.SourceMetadata.enrich(graph.sourcesHttp, entry) }.getOrNull()
                    }
                } else null
                if (_state.value.video?.id != video.id) return@launch
                if (entry != null && enriched != null) {
                    val updated = app.oriel.sources.ExternalStreams.updateMeta(token) { cur ->
                        cur.copy(
                            channelName = enriched.channelName ?: cur.channelName,
                            channelAvatar = enriched.channelAvatar ?: cur.channelAvatar,
                            description = enriched.description ?: cur.description,
                            viewsText = enriched.viewsText ?: cur.viewsText,
                            likesText = enriched.likesText ?: cur.likesText,
                            publishedText = enriched.publishedText ?: cur.publishedText,
                            durationSec = enriched.durationSec ?: cur.durationSec,
                            tags = if (enriched.tags.isNotEmpty()) enriched.tags else cur.tags,
                            comments = if (enriched.comments.isNotEmpty()) enriched.comments else cur.comments,
                        )
                    } ?: entry
                    val fullPage = buildExternalWatchPage(video, updated)
                    if (updated.comments.isNotEmpty()) {
                        talk.clear(
                            CommentsState(
                                page = app.oriel.core.model.CommentsPage(
                                    countText = updated.comments.size.toString(),
                                    comments = updated.comments,
                                ),
                                comments = updated.comments,
                            ),
                        )
                    }
                    _state.update { it.copy(video = fullPage.video, page = fullPage) }
                    if (_captions.value.tracks.isEmpty()) {
                        val enrichedCode = extractBestSubtitleCode(updated, video)
                        val enrichedKey = enrichedCode ?: (updated.rawTitle ?: video.title)
                        if (enrichedCode != null && enrichedKey != activeExternalSubKey) {
                            _lastSubQuery.value = enrichedCode
                            loadExternalSubtitles(video.id, video.title, enrichedCode)
                        }
                    }
                }
                if (pid != null) {
                    val items = withContext(Dispatchers.IO) {
                        runCatching { app.oriel.sources.OnDeviceSources.loadHome(graph.context, pid, limit = 16, page = 1) }
                            .getOrDefault(emptyList())
                    }
                    if (_state.value.video?.id != video.id) return@launch
                    val relatedVideos = app.oriel.sources.HomeSourceMixer.registerRelated(pid, items)
                        .filterNot { it.title == video.title }
                    _state.update { it.copy(loading = false, related = relatedVideos) }
                } else {
                    _state.update { it.copy(loading = false) }
                }
            }
            return
        }
        _state.value = WatchState(video = video, loading = true)
        loadJob = scope.launch {
            val page = try {
                Result.success(withContext(Dispatchers.IO) { graph.yt.watch(video.id, playlistId, index, video) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            // Another video's page may have been opened meanwhile; this answer isn't its.
            if (_state.value.video?.id != video.id) return@launch
            page.onSuccess { p ->
                // A playlist that no longer contains this video stops being the context.
                if (p.playlist == null) this@WatchModel.playlistId = null
                _state.update { it.copy(page = p, loading = false, related = p.related, relatedContinuation = p.relatedContinuation, video = mergeVideo(video, p)) }
                connection.onWatchMetadata(p)
            }.onFailure { e ->
                graph.notePageFailure("Loading a watch page", e)
                _state.update { it.copy(loading = false, error = friendlyError(e)) }
            }
            if (graph.settings.current.returnDislike && !video.isShort) {
                val votes = withContext(Dispatchers.IO) { runCatching { graph.dislikes.votes(video.id) }.getOrNull() }
                if (_state.value.video?.id == video.id) _state.update { it.copy(votes = votes) }
            }
        }
        // Captions and the scrub storyboard come from one more player request. Unless captions
        // are on, it waits until the video has had a few seconds to start, so it doesn't compete
        // with the first bytes of the video itself; a scrub or the settings sheet asks for it at once.
        val wanted = CompletableDeferred<Unit>().also { extrasWanted = it }
        if (graph.settings.current.captions) wanted.complete(Unit)
        else scope.launch { delay(EXTRAS_DELAY_MS); wanted.complete(Unit) }
        loadCaptions(video.id, wanted)
        loadStoryboard(video, wanted)
    }

    /** A scrub began or the settings sheet opened: fetch this video's captions and storyboard now. */
    fun wantExtras() {
        extrasWanted?.complete(Unit)
    }

    /** Fetched with the captions (one player request serves both). */
    private fun loadStoryboard(video: Video, wanted: Deferred<Unit>) {
        storyboardJob?.cancel()
        _storyboard.value = null
        if (video.isLive || video.isShort) return
        storyboardJob = scope.launch {
            wanted.await()
            val board = withContext(Dispatchers.IO) { runCatching { graph.yt.storyboard(video.id) }.getOrNull() }
            if (_state.value.video?.id == video.id) _storyboard.value = board
        }
    }

    fun retry() = _state.value.video?.let { load(it) }

    /** The page's own copy of the video is richer (title, channel avatar); keep what the card already knew where it isn't. */
    private fun mergeVideo(video: Video, page: WatchPage): Video = page.video.copy(
        thumbnail = page.video.thumbnail ?: video.thumbnail,
        durationSec = page.video.durationSec ?: video.durationSec,
        channel = page.video.channel ?: video.channel,
    )

    fun loadMoreRelated() {
        val s = _state.value
        val token = s.relatedContinuation ?: return
        if (s.loadingMore) return
        val videoId = s.video?.id
        _state.update { it.copy(loadingMore = true) }
        relatedMoreJob = scope.launch {
            val more = runCatching { withContext(Dispatchers.IO) { graph.yt.relatedMore(token) } }.getOrNull()
            _state.update {
                if (it.video?.id != videoId) it
                else if (more == null) it.copy(loadingMore = false)
                else it.copy(related = (it.related + more.items).distinctBy { i -> i.id }, relatedContinuation = more.continuation, loadingMore = false)
            }
        }
    }

    /** Loads the comments the first time they're opened. */
    fun openComments() {
        val c = talk.state.value
        if (c.page != null || c.loading || c.failed) return
        val page = _state.value.page
        talk.load(page?.commentsToken, page?.commentSort.orEmpty())
    }

    // ---- captions --------------------------------------------------------------------------

    private fun loadCaptions(videoId: String, wanted: Deferred<Unit>) {
        captionsJob?.cancel()
        _captions.value = CaptionsState()
        captionsJob = scope.launch {
            wanted.await()
            val tracks = withContext(Dispatchers.IO) { runCatching { graph.yt.captionTracks(videoId) }.getOrDefault(emptyList()) }
            if (_state.value.video?.id != videoId) return@launch
            _captions.value = CaptionsState(tracks = tracks, known = true)
            if (graph.settings.current.captions) preferredTrack(tracks)?.let { selectCaptions(it) }
        }
    }

    /** The user's caption language, else the device's, preferring human captions to auto-generated ones. */
    private fun preferredTrack(tracks: List<CaptionTrack>): CaptionTrack? {
        val wanted = (graph.settings.current.captionLanguage ?: Locale.getDefault().language).lowercase()
        val matching = tracks.filter { it.languageCode.lowercase().substringBefore('-') == wanted.substringBefore('-') }
        return matching.firstOrNull { !it.isAuto } ?: matching.firstOrNull() ?: tracks.firstOrNull { !it.isAuto } ?: tracks.firstOrNull()
    }

    private fun buildExternalWatchPage(video: Video, e: app.oriel.sources.ExternalStreams.Entry): WatchPage {
        val mergedVid = video.copy(
            channel = app.oriel.core.model.ChannelRef(e.channelName ?: e.sourceName, avatar = e.channelAvatar),
            viewsText = e.viewsText ?: video.viewsText,
            publishedText = e.publishedText ?: video.publishedText,
            durationSec = e.durationSec ?: video.durationSec,
        )
        return WatchPage(
            video = mergedVid,
            viewCountShort = e.viewsText,
            relativeDate = e.publishedText,
            likeCount = e.likesText,
            description = e.description?.takeIf { it.isNotBlank() },
            subscribersText = e.sourceName,
            commentsCount = e.comments.takeIf { it.isNotEmpty() }?.size?.toString(),
            commentTeaser = e.comments.firstOrNull()?.text,
            commentTeaserAvatar = e.comments.firstOrNull()?.authorAvatar,
            heatmap = e.heatmap,
        )
    }

    private fun extractBestSubtitleCode(entry: app.oriel.sources.ExternalStreams.Entry?, video: Video): String? {
        val fields = listOfNotNull(entry?.sourceLink, entry?.rawTitle, video.title, entry?.description)
        for (f in fields) {
            com.example.subtitles.plugin.plugins.SubtitleCatPlugin.extractPrimaryJavCode(f)?.let { return it }
        }
        return null
    }

    /** Manually triggers a SubtitleCat search from the in-player Captions menu for any external video. */
    fun searchExternalSubtitles(queryText: String) {
        val video = _state.value.video ?: return
        val q = queryText.trim().ifBlank { return }
        _lastSubQuery.value = q
        loadExternalSubtitles(video.id, video.title, q, force = true)
    }

    /** Automatically fetches and attaches English SubtitleCat captions (parallel top-3 probe + release selector). */
    private fun loadExternalSubtitles(videoId: String, title: String, queryTerm: String, force: Boolean = false) {
        val normKey = queryTerm.trim().lowercase()
        if (!force && activeExternalSubKey == normKey && (captionsJob?.isActive == true || _captions.value.tracks.isNotEmpty())) {
            return
        }
        activeExternalSubKey = normKey
        captionsJob?.cancel()
        _subSearching.value = true
        _lastSubError.value = null
        captionsJob = scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val plugin = com.example.subtitles.plugin.plugins.SubtitleCatPlugin()
                    val code = com.example.subtitles.plugin.plugins.SubtitleCatPlugin.extractPrimaryJavCode(queryTerm)
                    val query = com.example.subtitles.SubtitleSearchQuery(
                        title = code ?: queryTerm,
                        languageCode = "en",
                        releaseName = code ?: title,
                    )
                    val results = withTimeoutOrNull(10_000L) { plugin.search(query) }.orEmpty()
                    if (results.isEmpty()) return@runCatching Triple(emptyList<CaptionTrack>(), null as CaptionTrack?, "No matches on SubtitleCat for \"${code ?: queryTerm.take(28)}\"")

                    val ordered = results.distinctBy { it.downloadUrl }
                        .sortedWith(
                            compareByDescending<com.example.subtitles.SubtitleItem> {
                                it.languageCode.startsWith("en", ignoreCase = true)
                            }.thenByDescending {
                                code != null && it.title.contains(code, ignoreCase = true)
                            }.thenByDescending { it.matchScore },
                        ).take(5)

                    val tracks = ordered.mapIndexed { idx, item ->
                        val shortName = item.releaseInfo.orEmpty().ifBlank { item.title }
                            .replace(Regex("""^\[[^\]]+]\s*"""), "")
                            .take(26)
                            .ifBlank { "Track ${idx + 1}" }
                        val track = CaptionTrack(
                            languageCode = item.languageCode.ifBlank { "en" },
                            name = "SubtitleCat · $shortName",
                            isAuto = false,
                            url = item.downloadUrl,
                        )
                        externalTrackMeta[track.url] = item
                        track
                    }

                    // Probe top 3 candidate detail pages in parallel; first valid SRT wins immediately.
                    val fetched = coroutineScope {
                        ordered.take(3).mapIndexed { idx, cand ->
                            async {
                                val content = withTimeoutOrNull(9_000L) {
                                    runCatching { plugin.fetchContent(cand) }.getOrNull()
                                }?.takeIf { it.isNotBlank() } ?: return@async null
                                val cues = com.example.subtitles.SubtitleParser.parse(content, cand.format)
                                    .map { Cue(startMs = it.fromMs, endMs = it.toMs, text = it.text) }
                                if (cues.isEmpty()) null else Triple(idx, tracks[idx], cues)
                            }
                        }.awaitAll().filterNotNull().minByOrNull { it.first }
                    }

                    if (fetched != null) {
                        externalCuesCache[fetched.second.url] = fetched.third
                        Triple(tracks, fetched.second, null)
                    } else {
                        // Try remaining 2 candidates sequentially if top 3 failed.
                        for (idx in 3 until ordered.size) {
                            val cand = ordered[idx]
                            val content = withTimeoutOrNull(9_000L) {
                                runCatching { plugin.fetchContent(cand) }.getOrNull()
                            }?.takeIf { it.isNotBlank() } ?: continue
                            val cues = com.example.subtitles.SubtitleParser.parse(content, cand.format)
                                .map { Cue(startMs = it.fromMs, endMs = it.toMs, text = it.text) }
                            if (cues.isNotEmpty()) {
                                externalCuesCache[tracks[idx].url] = cues
                                return@runCatching Triple(tracks, tracks[idx], null)
                            }
                        }
                        Triple(tracks, null, "Found ${tracks.size} pages, couldn't fetch SRT (tap to retry)")
                    }
                }.getOrElse { e ->
                    Triple(emptyList(), null, "SubtitleCat error: ${e.message?.take(40) ?: "network"}")
                }
            }
            if (_state.value.video?.id != videoId) return@launch
            _subSearching.value = false
            val (tracks, picked, err) = outcome
            _lastSubError.value = err
            if (picked != null) {
                _captions.value = CaptionsState(
                    tracks = tracks,
                    selected = picked,
                    cues = externalCuesCache[picked.url].orEmpty(),
                    known = true,
                )
            } else {
                _captions.value = CaptionsState(tracks = tracks, known = true)
            }
        }
    }

    fun selectCaptions(track: CaptionTrack?, translateTo: String? = null) {
        if (track != null && track.name.startsWith("SubtitleCat")) {
            val cached = externalCuesCache[track.url]
            if (!cached.isNullOrEmpty()) {
                _captions.update { it.copy(selected = track, translateTo = null, cues = cached) }
                return
            }
        }
        _captions.update { it.copy(selected = track, translateTo = translateTo, cues = emptyList()) }
        if (track == null) return
        scope.launch {
            val cues = withContext(Dispatchers.IO) {
                if (track.name.startsWith("SubtitleCat")) {
                    runCatching {
                        val plugin = com.example.subtitles.plugin.plugins.SubtitleCatPlugin()
                        val item = externalTrackMeta[track.url] ?: com.example.subtitles.SubtitleItem(
                            id = track.url,
                            providerId = "subtitlecat",
                            providerName = "SubtitleCat",
                            title = track.name,
                            languageCode = track.languageCode,
                            languageName = "English",
                            format = com.example.subtitles.SubtitleFormat.SRT,
                            downloadUrl = track.url,
                            sourceType = com.example.subtitles.SubtitleSourceType.EXTERNAL_PROVIDER,
                        )
                        val content = withTimeoutOrNull(10_000L) { plugin.fetchContent(item) }
                            ?.takeIf { it.isNotBlank() } ?: return@runCatching emptyList()
                        com.example.subtitles.SubtitleParser.parse(content, item.format)
                            .map { Cue(startMs = it.fromMs, endMs = it.toMs, text = it.text) }
                            .also { if (it.isNotEmpty()) externalCuesCache[track.url] = it }
                    }.getOrDefault(emptyList())
                } else {
                    runCatching { graph.yt.captionCues(track, translateTo) }.getOrDefault(emptyList())
                }
            }
            _captions.update { if (it.selected == track && it.translateTo == translateTo) it.copy(cues = cues) else it }
        }
    }

    /** The words of the captions that are on, or of those that would be; null when they couldn't be fetched. */
    suspend fun transcript(): List<Cue>? {
        val c = _captions.value
        if (c.selected != null && c.cues.isNotEmpty()) return c.cues
        val track = c.selected ?: preferredTrack(c.tracks) ?: return emptyList()
        return withContext(Dispatchers.IO) { runCatching { graph.yt.captionCues(track, c.translateTo) }.getOrNull() }
    }

    fun toggleCaptions() {
        val c = _captions.value
        if (c.selected != null) {
            selectCaptions(null)
            graph.settings.update { it.copy(captions = false) }
        } else {
            preferredTrack(c.tracks)?.let { selectCaptions(it) }
            graph.settings.update { it.copy(captions = true) }
        }
    }

    private companion object {
        const val EXTRAS_DELAY_MS = 4_000L
    }
}
