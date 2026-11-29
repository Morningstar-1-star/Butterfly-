package com.example.util

import android.content.Context
import android.util.Log
import com.example.db.AppDatabase
import com.example.db.BookmarkEntity
import com.example.db.UserPlaylistEntity
import com.example.extractor.YouTubeExtractorHelper
import com.example.model.VideoItem
import com.example.model.parseDurationToSeconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object SavedVideoTagEnricher {
    private const val TAG = "SavedVideoTagEnricher"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isBatchRunning = AtomicBoolean(false)
    private val hasAutoRunThisSession = AtomicBoolean(false)

    data class BatchTagProgress(
        val isRunning: Boolean = false,
        val processedCount: Int = 0,
        val totalCount: Int = 0,
        val currentTitle: String = ""
    )

    private val _batchProgress = MutableStateFlow(BatchTagProgress())
    val batchProgress: StateFlow<BatchTagProgress> = _batchProgress.asStateFlow()

    fun tagsToJson(tags: List<String>): String {
        val clean = tags.map { it.trim() }.filter { it.isNotBlank() }
        if (clean.isEmpty()) return "[]"
        return clean.joinToString(prefix = "[", postfix = "]", separator = ",") { tag ->
            val escaped = tag.replace("\\", "\\\\").replace("\"", "\\\"")
            "\"$escaped\""
        }
    }

    fun jsonToTags(json: String?): List<String> {
        if (json.isNullOrBlank() || json == "[]") return emptyList()
        val trimmed = json.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return emptyList()
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        if (inner.isBlank()) return emptyList()
        val result = mutableListOf<String>()
        val regex = Regex(""""((?:\\.|[^"\\])*)"""")
        regex.findAll(inner).forEach { match ->
            val value = match.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .trim()
            if (value.isNotBlank()) {
                result.add(value)
            }
        }
        return result
    }

    fun bookmarkEntityToVideoItem(entity: BookmarkEntity): VideoItem {
        val storedTags = jsonToTags(entity.tagsJson)
        val parsedDuration = if (entity.durationSeconds > 0L) {
            entity.durationSeconds
        } else {
            parseDurationToSeconds(entity.duration).coerceAtLeast(0L)
        }

        val base = VideoItem(
            id = entity.videoId,
            title = entity.title,
            uploaderName = entity.channelName,
            thumbnailUrl = entity.thumbnailUrl,
            durationSeconds = parsedDuration,
            description = entity.description,
            category = entity.category,
            tags = storedTags,
            primaryCategory = entity.primaryCategory,
            subcategory = entity.subcategory,
            tagSource = entity.tagSource.takeIf { it.isNotBlank() },
            classifiedAt = entity.classifiedAt,
            tagSchemaVersion = entity.schemaVersion,
            providerId = entity.providerId,
            originalTitle = entity.originalTitle.takeIf { it.isNotBlank() } ?: entity.title,
            translatedTitleEN = entity.translatedTitleEN,
            translatedTitleHI = entity.translatedTitleHI,
            detectedLanguage = entity.detectedLanguage
        )

        return if (
            base.tagSchemaVersion >= SmartTagExtractor.CURRENT_SCHEMA_VERSION &&
            !base.primaryCategory.isNullOrBlank()
        ) {
            base
        } else {
            SmartTagExtractor.applyClassification(
                base,
                source = if (entity.tagSource.isNotBlank()) entity.tagSource else "rule"
            )
        }
    }

    fun videoItemToBookmarkEntity(
        video: VideoItem,
        existingTimestamp: Long? = null
    ): BookmarkEntity {
        val classified = if (
            video.tagSchemaVersion >= SmartTagExtractor.CURRENT_SCHEMA_VERSION &&
            !video.primaryCategory.isNullOrBlank()
        ) {
            video
        } else {
            SmartTagExtractor.applyClassification(
                video,
                source = video.tagSource ?: "rule"
            )
        }

        return BookmarkEntity(
            videoId = classified.id,
            title = classified.title.ifBlank { classified.id },
            channelName = classified.uploaderName,
            thumbnailUrl = classified.thumbnailUrl,
            duration = classified.formattedDuration,
            durationSeconds = classified.durationSeconds.coerceAtLeast(0L),
            description = classified.description?.take(600),
            category = classified.category,
            tagsJson = tagsToJson(classified.tags),
            primaryCategory = classified.primaryCategory,
            subcategory = classified.subcategory,
            tagSource = classified.tagSource ?: "rule",
            classifiedAt = if (classified.classifiedAt > 0L) classified.classifiedAt else System.currentTimeMillis(),
            schemaVersion = SmartTagExtractor.CURRENT_SCHEMA_VERSION,
            providerId = classified.providerId ?: "youtube",
            timestamp = existingTimestamp ?: System.currentTimeMillis(),
            originalTitle = classified.originalTitle ?: classified.title,
            translatedTitleEN = classified.translatedTitleEN,
            translatedTitleHI = classified.translatedTitleHI,
            detectedLanguage = classified.detectedLanguage
        )
    }

    fun serializePlaylistVideos(videos: List<VideoItem>): String {
        val arr = JSONArray()
        videos.forEach { v ->
            val classified = if (
                v.tagSchemaVersion >= SmartTagExtractor.CURRENT_SCHEMA_VERSION &&
                !v.primaryCategory.isNullOrBlank()
            ) {
                v
            } else {
                SmartTagExtractor.applyClassification(v, source = v.tagSource ?: "rule")
            }
            val obj = JSONObject()
            obj.put("id", classified.id)
            obj.put("title", classified.title)
            obj.put("uploaderName", classified.uploaderName)
            obj.put("thumbnailUrl", classified.thumbnailUrl)
            obj.put("providerId", classified.providerId)
            obj.put("durationSeconds", classified.durationSeconds)
            obj.put("description", classified.description?.take(600))
            obj.put("category", classified.category)
            obj.put("primaryCategory", classified.primaryCategory)
            obj.put("subcategory", classified.subcategory)
            obj.put("tagSource", classified.tagSource ?: "rule")
            obj.put("classifiedAt", classified.classifiedAt)
            obj.put("tagSchemaVersion", classified.tagSchemaVersion)
            val tagsArr = JSONArray()
            classified.tags.forEach { tagsArr.put(it) }
            obj.put("tags", tagsArr)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun deserializePlaylistVideos(jsonStr: String): List<VideoItem> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<VideoItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val tagsList = mutableListOf<String>()
                val tagsArr = obj.optJSONArray("tags")
                if (tagsArr != null) {
                    for (j in 0 until tagsArr.length()) {
                        val t = tagsArr.optString(j).trim()
                        if (t.isNotBlank()) tagsList.add(t)
                    }
                }
                val base = VideoItem(
                    id = obj.optString("id"),
                    title = obj.optString("title"),
                    uploaderName = obj.optString("uploaderName"),
                    thumbnailUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
                    providerId = obj.optString("providerId").takeIf { !it.isNullOrEmpty() },
                    durationSeconds = obj.optLong("durationSeconds", 0L),
                    description = obj.optString("description").takeIf { it.isNotBlank() },
                    category = obj.optString("category").takeIf { it.isNotBlank() },
                    primaryCategory = obj.optString("primaryCategory").takeIf { it.isNotBlank() },
                    subcategory = obj.optString("subcategory").takeIf { it.isNotBlank() },
                    tagSource = obj.optString("tagSource").takeIf { it.isNotBlank() },
                    classifiedAt = obj.optLong("classifiedAt", 0L),
                    tagSchemaVersion = obj.optInt("tagSchemaVersion", 0),
                    tags = tagsList
                )
                val finalVideo = if (
                    base.tagSchemaVersion >= SmartTagExtractor.CURRENT_SCHEMA_VERSION &&
                    !base.primaryCategory.isNullOrBlank()
                ) {
                    base
                } else {
                    SmartTagExtractor.applyClassification(base, source = base.tagSource ?: "rule")
                }
                list.add(finalVideo)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Fetches full NewPipe StreamInfo metadata once for a single video (tags, category, description, duration)
     * and returns the enriched & permanently classified VideoItem.
     */
    suspend fun enrichVideoWithRemoteMetadata(video: VideoItem): VideoItem = withContext(Dispatchers.IO) {
        if (video.tagSource == "manual") return@withContext video

        val meta = YouTubeExtractorHelper.fetchVideoMetadataForTagging(
            videoIdOrUrl = video.id,
            providerId = video.providerId
        )

        if (meta != null) {
            val combinedRawTags = (meta.tags + video.tags).distinct()
            val merged = video.copy(
                title = video.title.ifBlank { meta.title },
                uploaderName = video.uploaderName.ifBlank { meta.uploaderName },
                description = (meta.description?.takeIf { it.isNotBlank() } ?: video.description)?.take(600),
                category = meta.category?.takeIf { it.isNotBlank() } ?: video.category,
                durationSeconds = if (video.durationSeconds > 0L) video.durationSeconds else meta.durationSeconds,
                thumbnailUrl = video.thumbnailUrl?.takeIf { it.isNotBlank() } ?: meta.thumbnailUrl,
                tags = combinedRawTags
            )
            SmartTagExtractor.applyClassification(merged, source = "enriched")
        } else {
            SmartTagExtractor.applyClassification(video, source = "enriched_rule")
        }
    }

    /**
     * Enriches a newly saved Watch Later bookmark in the background and persists the result in Room.
     */
    fun enqueueBookmarkEnrichment(
        context: Context,
        video: VideoItem,
        onUpdated: ((VideoItem) -> Unit)? = null
    ) {
        if (video.tagSource == "manual") return
        scope.launch {
            try {
                val enriched = enrichVideoWithRemoteMetadata(video)
                val dao = AppDatabase.getInstance(context).userDataDao()
                val existing = dao.getBookmarkById(enriched.id)
                if (existing != null) {
                    dao.insertBookmark(
                        videoItemToBookmarkEntity(
                            video = enriched,
                            existingTimestamp = existing.timestamp
                        )
                    )
                }
                onUpdated?.invoke(enriched)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Bookmark enrichment note for ${video.id}: ${e.message}")
            }
        }
    }

    /**
     * Enriches a newly added playlist item in the background and persists the updated playlist JSON in Room.
     */
    fun enqueuePlaylistVideoEnrichment(
        context: Context,
        playlistId: String,
        video: VideoItem,
        onUpdated: ((VideoItem) -> Unit)? = null
    ) {
        if (video.tagSource == "manual") return
        scope.launch {
            try {
                val enriched = enrichVideoWithRemoteMetadata(video)
                val dao = AppDatabase.getInstance(context).userDataDao()
                val playlists = dao.getAllPlaylistsList()
                val target = playlists.firstOrNull { it.id == playlistId } ?: return@launch
                val currentVideos = deserializePlaylistVideos(target.videosJson)
                val updatedVideos = currentVideos.map { item ->
                    if (item.id == enriched.id) enriched else item
                }
                dao.insertOrUpdatePlaylist(
                    target.copy(videosJson = serializePlaylistVideos(updatedVideos))
                )
                onUpdated?.invoke(enriched)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Playlist enrichment note for ${video.id}: ${e.message}")
            }
        }
    }

    /**
     * Runs a background batch job over all saved Watch Later bookmarks and Playlists that need
     * enrichment or schema upgrade, updating Room and emitting progress for UI display.
     */
    fun runBatchEnrichmentIfNeeded(
        context: Context,
        forceRescan: Boolean = false
    ) {
        if (!forceRescan && !hasAutoRunThisSession.compareAndSet(false, true)) return
        if (!isBatchRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (!forceRescan) {
                    // Defer automatic background enrichment so app startup and Home feed loading are never contended
                    kotlinx.coroutines.delay(14_000L)
                }
                val dao = AppDatabase.getInstance(context).userDataDao()
                val allBookmarks = dao.getAllBookmarksList()
                val bookmarksToEnrich = allBookmarks.filter { b ->
                    b.tagSource != "manual" && (
                        forceRescan ||
                        b.schemaVersion < SmartTagExtractor.CURRENT_SCHEMA_VERSION ||
                        (b.tagSource != "enriched" && b.tagSource != "enriched_rule") ||
                        b.primaryCategory.isNullOrBlank() ||
                        b.primaryCategory == "trending"
                    )
                }

                val allPlaylists = dao.getAllPlaylistsList()
                val playlistItemsToEnrich = mutableListOf<Pair<String, VideoItem>>()
                for (pl in allPlaylists) {
                    val vids = deserializePlaylistVideos(pl.videosJson)
                    for (v in vids) {
                        if (v.tagSource != "manual" && (
                                forceRescan ||
                                v.tagSchemaVersion < SmartTagExtractor.CURRENT_SCHEMA_VERSION ||
                                (v.tagSource != "enriched" && v.tagSource != "enriched_rule") ||
                                v.primaryCategory.isNullOrBlank() ||
                                v.primaryCategory == "trending"
                            )
                        ) {
                            playlistItemsToEnrich.add(pl.id to v)
                        }
                    }
                }

                val totalWork = bookmarksToEnrich.size + playlistItemsToEnrich.size
                if (totalWork == 0) {
                    _batchProgress.value = BatchTagProgress(isRunning = false)
                    return@launch
                }

                val completedCounter = AtomicInteger(0)
                _batchProgress.value = BatchTagProgress(
                    isRunning = true,
                    processedCount = 0,
                    totalCount = totalWork,
                    currentTitle = bookmarksToEnrich.firstOrNull()?.title
                        ?: playlistItemsToEnrich.firstOrNull()?.second?.title
                        ?: ""
                )

                val semaphore = Semaphore(2)

                // 1. Enrich Watch Later bookmarks in controlled parallel batches
                coroutineScope {
                    bookmarksToEnrich.map { entity ->
                        async {
                            semaphore.withPermit {
                                val baseVideo = bookmarkEntityToVideoItem(entity)
                                _batchProgress.value = _batchProgress.value.copy(
                                    currentTitle = baseVideo.title
                                )
                                val enriched = enrichVideoWithRemoteMetadata(baseVideo)
                                dao.insertBookmark(
                                    videoItemToBookmarkEntity(
                                        video = enriched,
                                        existingTimestamp = entity.timestamp
                                    )
                                )
                                val done = completedCounter.incrementAndGet()
                                _batchProgress.value = BatchTagProgress(
                                    isRunning = true,
                                    processedCount = done,
                                    totalCount = totalWork,
                                    currentTitle = enriched.title
                                )
                            }
                        }
                    }.awaitAll()
                }

                // 2. Enrich Playlist videos
                val enrichedByPlaylist = mutableMapOf<String, MutableMap<String, VideoItem>>()
                coroutineScope {
                    playlistItemsToEnrich.map { (plId, video) ->
                        async {
                            semaphore.withPermit {
                                _batchProgress.value = _batchProgress.value.copy(
                                    currentTitle = video.title
                                )
                                val enriched = enrichVideoWithRemoteMetadata(video)
                                synchronized(enrichedByPlaylist) {
                                    enrichedByPlaylist.getOrPut(plId) { mutableMapOf() }[enriched.id] = enriched
                                }
                                val done = completedCounter.incrementAndGet()
                                _batchProgress.value = BatchTagProgress(
                                    isRunning = true,
                                    processedCount = done,
                                    totalCount = totalWork,
                                    currentTitle = enriched.title
                                )
                            }
                        }
                    }.awaitAll()
                }

                if (enrichedByPlaylist.isNotEmpty()) {
                    val freshPlaylists = dao.getAllPlaylistsList()
                    for (pl in freshPlaylists) {
                        val mapForPl = enrichedByPlaylist[pl.id] ?: continue
                        val currentVids = deserializePlaylistVideos(pl.videosJson)
                        val updatedVids = currentVids.map { v -> mapForPl[v.id] ?: v }
                        dao.insertOrUpdatePlaylist(
                            pl.copy(videosJson = serializePlaylistVideos(updatedVids))
                        )
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Batch tag enrichment error: ${e.message}")
            } finally {
                _batchProgress.value = BatchTagProgress(isRunning = false)
                isBatchRunning.set(false)
            }
        }
    }
}
