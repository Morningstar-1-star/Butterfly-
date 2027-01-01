package app.oriel.sources

import android.content.Context
import app.oriel.core.model.ChannelRef
import app.oriel.core.model.Feed
import app.oriel.core.model.Item
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.ui.AppState
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Mixes videos from user-selected Butterfly sources into the Home feed with source badges,
 * caches results for 10 min (battery savings), pre-resolves queued/saved items in the background,
 * and keeps rawTitle/audioUrl/providerId/sourceLink wired so external streams play reliably,
 * auto-load SubtitleCat captions, and show related videos from the same source.
 */
object HomeSourceMixer {
    const val ID_PREFIX = "srcmix:"
    private const val CACHE_TTL_MS = 10 * 60_000L

    data class Ref(
        val providerId: String,
        val label: String,
        val link: String,
        val title: String,
        val image: String?,
        val rawTitle: String? = null,
        val previewThumbnails: List<String> = emptyList(),
        val previewClipUrl: String? = null,
    )

    private const val MAX_REFS = 400
    private val refs: MutableMap<String, Ref> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Ref>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Ref>?) = size > MAX_REFS
        },
    )

    private val resolvedVideos = ConcurrentHashMap<String, Video>()
    private val prefetchingIds = Collections.synchronizedSet(HashSet<String>())

    @Volatile
    private var cachedKey: String? = null
    @Volatile
    private var cachedAtMs: Long = 0L
    @Volatile
    private var cachedVideos: List<Video> = emptyList()

    fun isMixedId(id: String?): Boolean = id?.startsWith(ID_PREFIX) == true

    fun refOf(id: String?): Ref? = if (id == null) null else refs[id]

    fun resolvedOf(id: String?): Video? {
        if (id == null) return null
        val v = resolvedVideos[id] ?: return null
        if (ExternalStreams.isExternalId(v.id) && ExternalStreams.lookup(ExternalStreams.tokenOf(v.id)) == null) {
            resolvedVideos.remove(id)
            return null
        }
        return v
    }

    fun isSextb(video: Video): Boolean {
        if (refOf(video.id)?.providerId?.equals("sextb", ignoreCase = true) == true) return true
        if (ExternalStreams.isExternalId(video.id)) {
            val e = ExternalStreams.lookup(ExternalStreams.tokenOf(video.id))
            if (e?.providerId?.equals("sextb", ignoreCase = true) == true) return true
            if (e?.sourceName?.startsWith("Sextb", ignoreCase = true) == true) return true
        }
        return video.channel?.name?.startsWith("Sextb", ignoreCase = true) == true
    }

    fun badgeOf(video: Video): String? {
        refOf(video.id)?.let { return it.label }
        if (ExternalStreams.isExternalId(video.id)) {
            val token = ExternalStreams.tokenOf(video.id)
            return ExternalStreams.lookup(token)?.sourceName?.substringBefore(" ·")?.ifBlank { null }
        }
        return null
    }

    suspend fun loadMixedVideos(
        app: AppState,
        selectedIds: Set<String>,
        includeAdult: Boolean,
        force: Boolean = false,
    ): List<Video> = withContext(Dispatchers.IO) {
        val allowed = OnDeviceSources.catalog(includeAdult).map { it.id }.toSet()
        val targets = selectedIds.filter { it in allowed }.sorted().take(6)
        if (targets.isEmpty()) return@withContext emptyList()
        val key = targets.joinToString(",")
        val now = System.currentTimeMillis()
        if (!force && key == cachedKey && cachedVideos.isNotEmpty() && now - cachedAtMs < CACHE_TTL_MS) {
            return@withContext cachedVideos
        }
        val lists = coroutineScope {
            targets.map { pid ->
                async {
                    val label = OnDeviceSources.labelOf(pid)
                    val list = withTimeoutOrNull(14_000L) {
                        runCatching { OnDeviceSources.loadHome(app.graph.context, pid, limit = 12, page = 1) }.getOrDefault(emptyList())
                    }.orEmpty()
                    list.mapNotNull { item ->
                        if (item.link.isBlank() || item.title.isBlank()) return@mapNotNull null
                        val id = "$ID_PREFIX${sha1("$pid|${item.link}")}"
                        refs[id] = Ref(pid, label, item.link, item.title, item.image, item.rawTitle ?: item.title, item.previewThumbnails, item.previewClipUrl)
                        Video(
                            id = id,
                            title = item.title,
                            channel = ChannelRef(label),
                            thumbnail = item.image,
                            isLive = false,
                            previewThumbnails = item.previewThumbnails,
                            previewClipUrl = item.previewClipUrl,
                        )
                    }
                }
            }.awaitAll()
        }
        // Round-robin across selected sources so the mix feels balanced.
        val max = lists.maxOfOrNull { it.size } ?: 0
        val mixed = buildList {
            for (i in 0 until max) {
                for (list in lists) {
                    list.getOrNull(i)?.let(this::add)
                }
            }
        }
        if (mixed.isNotEmpty()) {
            cachedKey = key
            cachedAtMs = now
            cachedVideos = mixed
        }
        mixed
    }

    /** Cached or freshly loaded items from the same provider for Watch "Next" related videos. */
    fun registerRelated(providerId: String, items: List<SourceMediaItem>): List<Video> {
        val label = OnDeviceSources.labelOf(providerId)
        return items.mapNotNull { item ->
            if (item.link.isBlank() || item.title.isBlank()) return@mapNotNull null
            val id = "$ID_PREFIX${sha1("$providerId|${item.link}")}"
            refs[id] = Ref(providerId, label, item.link, item.title, item.image, item.rawTitle ?: item.title, item.previewThumbnails, item.previewClipUrl)
            Video(
                id = id,
                title = item.title,
                channel = ChannelRef(label),
                thumbnail = item.image,
                isLive = false,
                previewThumbnails = item.previewThumbnails,
                previewClipUrl = item.previewClipUrl,
            )
        }
    }

    /** Creates or refreshes a `srcmix:` placeholder [Video] so SourcesScreen opens the player instantly. */
    fun registerItem(item: SourceMediaItem): Video {
        val pid = item.provider.removePrefix("ondevice:").ifBlank { "source" }
        val label = OnDeviceSources.labelOf(pid)
        val id = "$ID_PREFIX${sha1("$pid|${item.link.ifBlank { item.id }}")}"
        refs[id] = Ref(pid, label, item.link, item.title, item.image, item.rawTitle ?: item.title, item.previewThumbnails, item.previewClipUrl)
        return Video(
            id = id,
            title = item.title,
            channel = ChannelRef(label),
            thumbnail = item.image,
            isLive = false,
            previewThumbnails = item.previewThumbnails,
            previewClipUrl = item.previewClipUrl,
        )
    }

    fun mixIntoFeed(feed: Feed, mixed: List<Video>): Feed {
        if (mixed.isEmpty()) return feed
        if (feed.shelves.isEmpty()) {
            return feed.copy(shelves = listOf(Shelf(items = mixed, kind = ShelfKind.FEED)))
        }
        val queue = ArrayDeque(mixed)
        val newShelves = feed.shelves.map { shelf ->
            if (shelf.kind != ShelfKind.FEED) shelf
            else {
                val out = mutableListOf<Item>()
                shelf.items.forEachIndexed { idx, item ->
                    out += item
                    if (idx % 3 == 1 && queue.isNotEmpty()) {
                        out += queue.removeFirst()
                    }
                }
                shelf.copy(items = out)
            }
        }
        val finalShelves = if (queue.isNotEmpty()) {
            newShelves + Shelf(title = "From your sources", items = queue.toList(), kind = ShelfKind.FEED)
        } else {
            newShelves
        }
        return feed.copy(shelves = finalShelves)
    }

    private val _resolving = MutableStateFlow<Set<String>>(emptySet())
    val resolving: StateFlow<Set<String>> = _resolving.asStateFlow()

    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    suspend fun resolveToExternalVideoWithError(
        context: Context,
        videoId: String,
        mediaServer: MediaServerClient? = null,
    ): Pair<Video?, String?> = withContext(Dispatchers.IO) {
        resolvedOf(videoId)?.let { return@withContext it to null }
        val ref = refOf(videoId) ?: return@withContext null to "Source item expired — pull to refresh"
        var lastErr: String? = null
        val local = runCatching {
            OnDeviceSources.resolve(context, ref.providerId, ref.link)
        }.onFailure { lastErr = it.message }.getOrDefault(emptyList())
        val streams = if (local.isNotEmpty()) {
            local
        } else if (ref.providerId.equals("sextb", ignoreCase = true) && mediaServer != null) {
            runCatching { mediaServer.resolveSextb(ref.link) }
                .onFailure { lastErr = it.message }
                .getOrDefault(emptyList())
        } else {
            local
        }
        val best = streams.firstOrNull() ?: return@withContext null to (lastErr ?: "No playable stream found on ${ref.label}")
        val extVideo = ExternalStreams.register(
            url = best.url,
            title = ref.title,
            sourceName = "${ref.label} · ${best.quality}",
            isHls = best.isHls,
            headers = best.headers,
            thumbnail = ref.image,
            audioUrl = best.audioUrl,
            providerId = ref.providerId,
            sourceLink = ref.link,
            channelName = best.channelName,
            channelAvatar = best.channelAvatar,
            description = best.description,
            viewsText = best.viewsText,
            likesText = best.likesText,
            publishedText = best.publishedText,
            durationSec = best.durationSec,
            tags = best.tags,
            cast = best.cast,
            dislikesText = best.dislikesText,
            previewThumbnails = best.previewThumbnails.ifEmpty { ref.previewThumbnails },
            rawTitle = ref.rawTitle ?: ref.title,
            altStreams = streams,
            heatmap = best.heatmap,
        )
        resolvedVideos[videoId] = extVideo
        extVideo to null
    }

    suspend fun resolveToExternalVideo(context: Context, videoId: String): Video? =
        resolveToExternalVideoWithError(context, videoId, null).first

    /** Background pre-resolution triggered when adding a source card to Watch Later or Queue. */
    fun prefetch(app: AppState, video: Video) {
        if (!isMixedId(video.id)) return
        resolvedOf(video.id)?.let { ready ->
            app.connection.replaceQueuedMixed(video.id, ready)
            return
        }
        if (!prefetchingIds.add(video.id)) return
        app.scope.launch {
            try {
                val resolved = resolveToExternalVideo(app.graph.context, video.id)
                if (resolved != null) {
                    app.connection.replaceQueuedMixed(video.id, resolved)
                }
            } finally {
                prefetchingIds.remove(video.id)
            }
        }
    }

    /**
     * Opens the watch page IMMEDIATELY with the card's thumbnail & title (zero 3+s dead wait),
     * then resolves the stream asynchronously and swaps the placeholder to the live `bfsrc:` item.
     */
    fun openMixedVideo(app: AppState, video: Video) {
        resolvedOf(video.id)?.let { ready ->
            app.openVideo(ready)
            return
        }
        val ref = refOf(video.id)
        if (ref == null) {
            app.notice("Source item expired — pull to refresh")
            return
        }
        _errors.value = _errors.value - video.id
        app.openVideo(video)
        if (video.id in _resolving.value) return
        _resolving.value = _resolving.value + video.id
        app.scope.launch {
            try {
                val (extVideo, err) = resolveToExternalVideoWithError(app.graph.context, video.id, app.graph.mediaServer)
                if (extVideo == null) {
                    val msg = err ?: "No playable stream found on ${ref.label}"
                    _errors.value = _errors.value + (video.id to msg)
                    app.notice(msg)
                } else {
                    _errors.value = _errors.value - video.id
                    app.connection.replaceQueuedMixed(video.id, extVideo)
                    if (app.watch.state.value.video?.id == video.id) {
                        app.watch.load(extVideo)
                    }
                }
            } finally {
                _resolving.value = _resolving.value - video.id
            }
        }
    }

    fun retryMixedVideo(app: AppState, video: Video) {
        resolvedVideos.remove(video.id)
        _errors.value = _errors.value - video.id
        openMixedVideo(app, video)
    }

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
}
