package com.example.firebase

import android.content.Context
import android.util.Log
import com.example.model.VideoItem
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.Collections

class FirebaseAiCoordinator(
    private val appContext: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "FirebaseAiCoord"
        private const val AUTO_REFRESH_INTERACTION_THRESHOLD = 3
    }

    private val repo by lazy { FirebaseUserRepository(appContext) }
    private val gemini by lazy { GeminiAiService() }

    val firebaseUser: StateFlow<FirebaseUser?> = FirebaseAuthManager.currentUser

    private val _tasteProfile = MutableStateFlow(TasteProfile())
    val tasteProfile: StateFlow<TasteProfile> = _tasteProfile.asStateFlow()

    private val _userVideoStates = MutableStateFlow<Map<String, UserVideoState>>(emptyMap())
    val userVideoStates: StateFlow<Map<String, UserVideoState>> = _userVideoStates.asStateFlow()

    private val _forYouFeedState = MutableStateFlow<AiUiState<List<VideoItem>>>(AiUiState.Idle)
    val forYouFeedState: StateFlow<AiUiState<List<VideoItem>>> = _forYouFeedState.asStateFlow()

    private val _smartSearchState = MutableStateFlow<AiUiState<List<VideoItem>>>(AiUiState.Idle)
    val smartSearchState: StateFlow<AiUiState<List<VideoItem>>> = _smartSearchState.asStateFlow()

    private val _firebaseSyncError = MutableStateFlow<String?>(null)
    val firebaseSyncError: StateFlow<String?> = _firebaseSyncError.asStateFlow()

    private val _isTaggingInProgress = MutableStateFlow(false)
    val isTaggingInProgress: StateFlow<Boolean> = _isTaggingInProgress.asStateFlow()

    private val listenerJobs = mutableListOf<Job>()
    private var authObserverJob: Job? = null
    private var forYouJob: Job? = null
    private var smartSearchJob: Job? = null
    private var activeUid: String? = null

    private val taggingInFlight = Collections.synchronizedSet(mutableSetOf<String>())
    private val completedRewardedIds = Collections.synchronizedSet(mutableSetOf<String>())
    private val quickSkipPenalizedIds = Collections.synchronizedSet(mutableSetOf<String>())

    private var candidateProvider: (() -> List<VideoItem>)? = null
    private var onRemotePreferencesCb: ((AppPreferencesDoc) -> Unit)? = null
    private var onRemoteSearchHistoryCb: ((List<String>) -> Unit)? = null
    private var onRemoteUserVideosCb: ((List<UserVideoState>) -> Unit)? = null
    private var onRemotePlaylistsCb: ((List<FirestorePlaylistDoc>) -> Unit)? = null

    fun start(
        candidatesProvider: () -> List<VideoItem>,
        onRemotePreferences: (AppPreferencesDoc) -> Unit,
        onRemoteSearchHistory: (List<String>) -> Unit,
        onRemoteUserVideos: (List<UserVideoState>) -> Unit,
        onRemotePlaylists: (List<FirestorePlaylistDoc>) -> Unit
    ) {
        this.candidateProvider = candidatesProvider
        this.onRemotePreferencesCb = onRemotePreferences
        this.onRemoteSearchHistoryCb = onRemoteSearchHistory
        this.onRemoteUserVideosCb = onRemoteUserVideos
        this.onRemotePlaylistsCb = onRemotePlaylists

        FirebaseAuthManager.ensureListening()

        authObserverJob?.cancel()
        authObserverJob = scope.launch {
            FirebaseAuthManager.currentUser.collect { user ->
                if (user != null && user.uid.isNotBlank()) {
                    if (activeUid != user.uid) {
                        attachSyncListeners(user)
                    }
                } else {
                    stopSyncListeners()
                }
            }
        }
    }

    fun onSignedIn(user: FirebaseUser) {
        if (user.uid.isNotBlank() && activeUid != user.uid) {
            attachSyncListeners(user)
        }
    }

    private fun attachSyncListeners(user: FirebaseUser) {
        stopSyncListeners()
        val uid = user.uid
        activeUid = uid
        _firebaseSyncError.value = null

        scope.launch(Dispatchers.IO) {
            repo.upsertUserProfile(user).onFailure { err ->
                _firebaseSyncError.value = err.localizedMessage
            }
        }

        // 1. Taste & Cached Recommendation Doc (1 single doc read on startup!)
        listenerJobs += scope.launch(Dispatchers.IO) {
            repo.observeTasteProfile(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Taste observer ended: ${e.message}")
                    if (FirebaseAuthManager.currentUser.value?.uid == uid) {
                        _firebaseSyncError.value = e.localizedMessage
                    }
                }
                .collect { taste ->
                    _tasteProfile.value = taste
                    if (taste.cachedFeed.isNotEmpty() && _forYouFeedState.value !is AiUiState.Loading) {
                        _forYouFeedState.value = AiUiState.Success(taste.cachedFeed.map { it.toVideoItem() })
                    }
                    if (taste.pendingInteractionsCount >= AUTO_REFRESH_INTERACTION_THRESHOLD) {
                        val candidates = candidateProvider?.invoke().orEmpty()
                        if (candidates.size >= 4 && forYouJob?.isActive != true) {
                            refreshForYouRecommendations(forceRefresh = false, allowInitialGeneration = false)
                        }
                    }
                }
        }

        // 2. Unified Per-User Video State (watchLater, reaction, notInterested, watchProgress, tags)
        listenerJobs += scope.launch(Dispatchers.IO) {
            repo.observeUserVideos(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "UserVideos observer ended: ${e.message}")
                    if (FirebaseAuthManager.currentUser.value?.uid == uid) {
                        _firebaseSyncError.value = e.localizedMessage
                    }
                }
                .collect { states ->
                    val map = states.associateBy { it.videoId.ifBlank { it.docId } }
                    _userVideoStates.value = map
                    onRemoteUserVideosCb?.invoke(states)
                }
        }

        // 3. Playlists
        listenerJobs += scope.launch(Dispatchers.IO) {
            repo.observePlaylists(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Playlists observer ended: ${e.message}")
                }
                .collect { playlists ->
                    onRemotePlaylistsCb?.invoke(playlists)
                }
        }

        // 4. App Preferences
        listenerJobs += scope.launch(Dispatchers.IO) {
            repo.observeAppSettings(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "AppSettings observer ended: ${e.message}")
                }
                .collect { appPrefs ->
                    if (appPrefs != null) {
                        onRemotePreferencesCb?.invoke(appPrefs)
                    }
                }
        }

        // 5. Search History (latest 30)
        listenerJobs += scope.launch(Dispatchers.IO) {
            repo.observeSearchHistory(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "SearchHistory observer ended: ${e.message}")
                }
                .collect { queries ->
                    val strings = queries.mapNotNull { it.query.trim().takeIf { q -> q.isNotBlank() } }
                    onRemoteSearchHistoryCb?.invoke(strings)
                }
        }
    }

    fun stopSyncListeners() {
        listenerJobs.forEach { it.cancel() }
        listenerJobs.clear()
        activeUid = null
        _firebaseSyncError.value = null
    }

    fun signOut(context: Context, onComplete: () -> Unit = {}) {
        FirebaseAuthManager.signOut(
            context = context,
            scope = scope,
            beforeSignOut = {
                stopSyncListeners()
            },
            onSignOutComplete = {
                _tasteProfile.value = TasteProfile()
                _userVideoStates.value = emptyMap()
                _forYouFeedState.value = AiUiState.Idle
                _smartSearchState.value = AiUiState.Idle
                onComplete()
            }
        )
    }

    fun clearSyncError() {
        _firebaseSyncError.value = null
    }

    // --- USER INTERACTIONS -> FIRESTORE + TASTE WEIGHTS + GEMINI AUTO-TAGGING ---

    fun onWatchLaterChanged(video: VideoItem, isAdded: Boolean) {
        val existing = _userVideoStates.value[video.id]
        updateLocalState(video, existing) { base ->
            base.copy(watchLater = isAdded)
        }
        val uid = currentSignedInUid()
        scope.launch(Dispatchers.IO) {
            if (uid != null) {
                repo.upsertVideoState(
                    video = video,
                    existingState = existing,
                    watchLater = isAdded
                )
            }
            if (isAdded) {
                val initialDeltas = extractTagDeltas(video, existing?.tags, delta = 1)
                applyTasteDelta(tagDeltas = initialDeltas, incrementPendingBy = 1)
                if (existing?.tags == null) {
                    autoTagVideoIfNeeded(video, weightDelta = 1)
                }
            }
        }
    }

    fun onReactionChanged(video: VideoItem, reaction: String?) {
        val existing = _userVideoStates.value[video.id]
        val clearReaction = reaction == null
        updateLocalState(video, existing) { base ->
            base.copy(reaction = reaction)
        }
        if (reaction == "dislike") {
            removeVideoFromCachedForYou(video.id)
        }

        val uid = currentSignedInUid()
        scope.launch(Dispatchers.IO) {
            if (uid != null) {
                repo.upsertVideoState(
                    video = video,
                    existingState = existing,
                    reaction = reaction,
                    clearReaction = clearReaction
                )
            }
            when (reaction) {
                "like" -> {
                    val deltas = extractTagDeltas(video, existing?.tags, delta = 3)
                    applyTasteDelta(tagDeltas = deltas, incrementPendingBy = 1)
                    if (existing?.tags == null) {
                        autoTagVideoIfNeeded(video, weightDelta = 3)
                    }
                }
                "dislike" -> {
                    val deltas = extractTagDeltas(video, existing?.tags, delta = -5)
                    applyTasteDelta(
                        tagDeltas = deltas,
                        incrementPendingBy = 1,
                        removeVideoIdFromCache = video.id
                    )
                }
            }
        }
    }

    fun onNotInterested(video: VideoItem) {
        val existing = _userVideoStates.value[video.id]
        updateLocalState(video, existing) { base ->
            base.copy(notInterested = true)
        }
        removeVideoFromCachedForYou(video.id)

        val uid = currentSignedInUid()
        scope.launch(Dispatchers.IO) {
            if (uid != null) {
                repo.upsertVideoState(
                    video = video,
                    existingState = existing,
                    notInterested = true
                )
                repo.logSignal(
                    type = SignalType.NOT_INTERESTED,
                    videoId = video.id,
                    channel = video.uploaderName,
                    tags = extractTagKeys(video, existing?.tags)
                )
            }
            val deltas = extractTagDeltas(video, existing?.tags, delta = -5)
            applyTasteDelta(
                tagDeltas = deltas,
                incrementPendingBy = 1,
                removeVideoIdFromCache = video.id
            )
        }
    }

    fun onBlockChannel(video: VideoItem) {
        val channelName = video.uploaderName.trim()
        if (channelName.isBlank()) return
        removeChannelFromCachedForYou(channelName, video.uploaderUrl)

        val uid = currentSignedInUid()
        scope.launch(Dispatchers.IO) {
            if (uid != null) {
                repo.logSignal(
                    type = SignalType.BLOCK_CHANNEL,
                    videoId = video.id,
                    channel = channelName,
                    tags = extractTagKeys(video, _userVideoStates.value[video.id]?.tags)
                )
            }
            val deltas = extractTagDeltas(video, _userVideoStates.value[video.id]?.tags, delta = -5)
            applyTasteDelta(
                tagDeltas = deltas,
                blockChannel = channelName,
                incrementPendingBy = 1,
                removeChannelFromCache = channelName
            )
        }
    }

    fun onWatchProgressUpdated(video: VideoItem, progressPercent: Int, updateLastWatched: Boolean = true) {
        val clamped = progressPercent.coerceIn(0, 100)
        val existing = _userVideoStates.value[video.id]
        val mergedProgress = maxOf(existing?.watchProgress ?: 0, clamped)
        updateLocalState(video, existing) { base ->
            base.copy(watchProgress = mergedProgress)
        }

        val uid = currentSignedInUid()
        scope.launch(Dispatchers.IO) {
            if (uid != null) {
                repo.upsertVideoState(
                    video = video,
                    existingState = existing,
                    watchProgress = mergedProgress,
                    updateLastWatched = updateLastWatched
                )
            }
            // Completed (>= 80%): +2 tag weight once per session/video
            if (mergedProgress >= 80 && completedRewardedIds.add(video.id)) {
                val deltas = extractTagDeltas(video, existing?.tags, delta = 2)
                applyTasteDelta(
                    tagDeltas = deltas,
                    incrementPendingBy = 1,
                    removeVideoIdFromCache = video.id
                )
            }
        }
    }

    fun onQuickSkipDetected(video: VideoItem, progressPercent: Int) {
        if (progressPercent !in 1..9) return
        if (!quickSkipPenalizedIds.add(video.id)) return
        val existing = _userVideoStates.value[video.id]
        val uid = currentSignedInUid()
        scope.launch(Dispatchers.IO) {
            if (uid != null) {
                repo.logSignal(
                    type = SignalType.QUICK_SKIP,
                    videoId = video.id,
                    channel = video.uploaderName,
                    tags = extractTagKeys(video, existing?.tags)
                )
            }
            val deltas = extractTagDeltas(video, existing?.tags, delta = -2)
            applyTasteDelta(tagDeltas = deltas, incrementPendingBy = 1)
        }
    }

    fun onPlaylistUpserted(playlistId: String, title: String, description: String = "", videoIds: List<String>) {
        if (currentSignedInUid() == null) return
        scope.launch(Dispatchers.IO) {
            repo.upsertPlaylist(
                playlistId = playlistId,
                title = title,
                description = description,
                videoIds = videoIds
            )
        }
    }

    fun onPlaylistDeleted(playlistId: String) {
        if (currentSignedInUid() == null) return
        scope.launch(Dispatchers.IO) {
            repo.deletePlaylist(playlistId)
        }
    }

    fun onSearchQueryRecorded(query: String) {
        if (currentSignedInUid() == null) return
        scope.launch(Dispatchers.IO) {
            repo.recordSearchHistory(query)
        }
    }

    fun onSearchQueryRemoved(query: String) {
        if (currentSignedInUid() == null) return
        scope.launch(Dispatchers.IO) {
            repo.deleteSearchHistory(query)
        }
    }

    fun onAppPreferencesChanged(
        theme: String,
        autoplay: Boolean,
        playbackSpeed: Double,
        defaultQuality: String
    ) {
        if (currentSignedInUid() == null) return
        scope.launch(Dispatchers.IO) {
            repo.saveAppSettings(
                theme = theme,
                autoplay = autoplay,
                defaultPlaybackSpeed = playbackSpeed,
                defaultQuality = defaultQuality
            )
        }
    }

    // --- FEATURE A: SMART WATCH-LATER & LIKE AUTO-TAGGING (GEMINI) ---

    private fun autoTagVideoIfNeeded(video: VideoItem, weightDelta: Int) {
        if (!taggingInFlight.add(video.id)) return
        scope.launch(Dispatchers.IO) {
            _isTaggingInProgress.value = true
            try {
                val result = gemini.extractVideoTags(video)
                result.onSuccess { aiTags ->
                    val currentState = _userVideoStates.value[video.id]
                    updateLocalState(video, currentState) { base ->
                        base.copy(tags = aiTags)
                    }
                    if (currentSignedInUid() != null) {
                        repo.updateVideoAiTags(video, currentState, aiTags)
                    }
                    val aiDeltas = aiTags.allTagKeys().associateWith { weightDelta }
                    applyTasteDelta(tagDeltas = aiDeltas, incrementPendingBy = 0)
                }.onFailure { err ->
                    Log.w(TAG, "Gemini auto-tag skipped for ${video.id}: ${err.message}")
                }
            } finally {
                taggingInFlight.remove(video.id)
                _isTaggingInProgress.value = taggingInFlight.isNotEmpty()
            }
        }
    }

    // --- FEATURE D: 2-STAGE YOUTUBE-STYLE "FOR YOU" ENGINE ---

    fun refreshForYouRecommendations(
        forceRefresh: Boolean = false,
        allowInitialGeneration: Boolean = true
    ) {
        val taste = _tasteProfile.value
        val hasCached = taste.cachedFeed.isNotEmpty()
        val needsAutoRefresh = taste.pendingInteractionsCount >= AUTO_REFRESH_INTERACTION_THRESHOLD

        // Strict caching guard: serve cachedFeed immediately with 0 Gemini calls when fresh
        if (!forceRefresh && hasCached && !needsAutoRefresh) {
            _forYouFeedState.value = AiUiState.Success(taste.cachedFeed.map { it.toVideoItem() })
            return
        }
        if (!forceRefresh && !hasCached && !allowInitialGeneration) {
            return
        }

        forYouJob?.cancel()
        forYouJob = scope.launch(Dispatchers.IO) {
            val rawCandidates = candidateProvider?.invoke().orEmpty()
            if (rawCandidates.isEmpty()) {
                if (hasCached) {
                    _forYouFeedState.value = AiUiState.Success(taste.cachedFeed.map { it.toVideoItem() })
                } else {
                    _forYouFeedState.value = AiUiState.Error("Loading feed candidates — tap Refresh in a moment.")
                }
                return@launch
            }

            _forYouFeedState.value = AiUiState.Loading

            // Stage 1: Local zero-cost filtering & tag-weight scoring -> Top 25
            val stage1Candidates = FirebaseUserRepository.scoreAndFilterCandidates(
                candidates = rawCandidates,
                userVideosById = _userVideoStates.value,
                taste = taste,
                limit = 25
            )
            if (stage1Candidates.isEmpty()) {
                _forYouFeedState.value = AiUiState.Success(emptyList())
                return@launch
            }

            val topPositive = taste.tagWeights.entries
                .filter { it.value > 0 }
                .sortedByDescending { it.value }
                .take(6)
                .map { it.key to it.value }
            val topNegative = taste.tagWeights.entries
                .filter { it.value < 0 }
                .sortedBy { it.value }
                .take(5)
                .map { it.key to it.value }

            // Stage 2: Gemini re-ranking + crisp whyRecommended reason badges
            val aiResult = gemini.rerankForYouRecommendations(
                candidates = stage1Candidates,
                topPositiveTags = topPositive,
                topNegativeTags = topNegative
            )

            aiResult.onSuccess { rankedPairs ->
                val byId = stage1Candidates.associateBy { it.id }
                val cachedEntries = rankedPairs.mapNotNull { (vid, reason) ->
                    val video = byId[vid] ?: return@mapNotNull null
                    CachedRecommendedVideo(
                        videoId = video.id,
                        title = video.title,
                        channel = video.uploaderName,
                        channelId = video.uploaderUrl ?: "",
                        providerId = video.providerId ?: "youtube",
                        thumbnail = video.thumbnailUrl ?: "",
                        durationSeconds = video.durationSeconds,
                        whyRecommended = reason
                    )
                }.ifEmpty {
                    stage1Candidates.take(12).map { video ->
                        CachedRecommendedVideo(
                            videoId = video.id,
                            title = video.title,
                            channel = video.uploaderName,
                            channelId = video.uploaderUrl ?: "",
                            providerId = video.providerId ?: "youtube",
                            thumbnail = video.thumbnailUrl ?: "",
                            durationSeconds = video.durationSeconds,
                            whyRecommended = "Matched to your interests"
                        )
                    }
                }

                // Update local taste state immediately and persist to Firestore if signed in
                val updatedLocalTaste = _tasteProfile.value.copy(
                    cachedFeed = cachedEntries,
                    pendingInteractionsCount = 0
                )
                _tasteProfile.value = updatedLocalTaste
                _forYouFeedState.value = AiUiState.Success(cachedEntries.map { it.toVideoItem() })

                if (currentSignedInUid() != null) {
                    repo.saveTasteProfile(
                        currentTaste = _tasteProfile.value,
                        newCachedFeed = cachedEntries,
                        resetPending = true
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Gemini For You re-ranking failed: ${err.message}")
                if (hasCached) {
                    _forYouFeedState.value = AiUiState.Success(taste.cachedFeed.map { it.toVideoItem() })
                } else {
                    _forYouFeedState.value = AiUiState.Error(
                        err.localizedMessage ?: "Couldn't refresh For You recommendations. Please try again."
                    )
                }
            }
        }
    }

    // --- FEATURE C: NATURAL-LANGUAGE SMART SEARCH (LOCAL-FIRST HYBRID) ---

    fun runSmartLibrarySearch(query: String, savedLibraryVideos: List<VideoItem>) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            _smartSearchState.value = AiUiState.Idle
            return
        }

        smartSearchJob?.cancel()
        smartSearchJob = scope.launch(Dispatchers.IO) {
            _smartSearchState.value = AiUiState.Loading
            val stateMap = _userVideoStates.value
            val compactSaved = savedLibraryVideos.distinctBy { it.id }.map { video ->
                val state = stateMap[video.id]
                state ?: UserVideoState(
                    docId = video.id,
                    videoId = video.id,
                    title = video.title,
                    channel = video.uploaderName,
                    channelId = video.uploaderUrl,
                    providerId = video.providerId,
                    durationSeconds = video.durationSeconds,
                    thumbnail = video.thumbnailUrl,
                    tags = if (video.primaryCategory != null || video.tags.isNotEmpty()) {
                        AiVideoTags(
                            category = video.primaryCategory ?: video.category ?: "General",
                            subtopics = video.tags.take(3),
                            format = "Video",
                            vibe = "",
                            estimatedMinutes = if (video.durationSeconds > 0) (video.durationSeconds / 60).toInt() else 0
                        )
                    } else null
                )
            }

            if (compactSaved.isEmpty()) {
                _smartSearchState.value = AiUiState.Success(emptyList())
                return@launch
            }

            val result = gemini.smartSearchSavedVideos(cleanQuery, compactSaved)
            result.onSuccess { matchedIds ->
                val videoById = savedLibraryVideos.associateBy { it.id }
                val matchedVideos = matchedIds.mapNotNull { id ->
                    videoById[id] ?: stateMap[id]?.toVideoItem()
                }
                _smartSearchState.value = AiUiState.Success(matchedVideos)
            }.onFailure { err ->
                _smartSearchState.value = AiUiState.Error(
                    err.localizedMessage ?: "AI Smart Search failed. Please try again."
                )
            }
        }
    }

    fun clearSmartLibrarySearch() {
        smartSearchJob?.cancel()
        _smartSearchState.value = AiUiState.Idle
    }

    // --- INTERNAL HELPERS ---

    private fun currentSignedInUid(): String? =
        FirebaseAuthManager.currentUser.value?.uid?.takeIf { it.isNotBlank() }

    private fun updateLocalState(
        video: VideoItem,
        existing: UserVideoState?,
        transform: (UserVideoState) -> UserVideoState
    ) {
        val base = existing ?: UserVideoState(
            docId = FirebaseUserRepository.sanitizeDocId(video.id),
            videoId = video.id,
            title = video.title,
            channel = video.uploaderName,
            channelId = video.uploaderUrl,
            providerId = video.providerId,
            durationSeconds = video.durationSeconds,
            thumbnail = video.thumbnailUrl
        )
        val updated = transform(base)
        _userVideoStates.value = _userVideoStates.value + (video.id to updated)
    }

    private suspend fun applyTasteDelta(
        tagDeltas: Map<String, Int>,
        blockChannel: String? = null,
        incrementPendingBy: Int = 0,
        removeVideoIdFromCache: String? = null,
        removeChannelFromCache: String? = null
    ) {
        val current = _tasteProfile.value
        val updatedWeights = current.tagWeights.toMutableMap()
        tagDeltas.forEach { (rawTag, delta) ->
            val key = rawTag.trim().take(50)
            if (key.isNotBlank() && delta != 0) {
                val next = ((updatedWeights[key] ?: 0) + delta).coerceIn(-100, 200)
                if (next == 0) updatedWeights.remove(key) else updatedWeights[key] = next
            }
        }
        val updatedBlocked = current.blockedChannels.toMutableList().apply {
            val clean = blockChannel?.trim()?.take(160)
            if (!clean.isNullOrBlank() && none { it.equals(clean, ignoreCase = true) }) {
                add(0, clean)
            }
        }
        val filteredFeed = current.cachedFeed.filterNot { item ->
            (removeVideoIdFromCache != null && item.videoId == removeVideoIdFromCache) ||
                (removeChannelFromCache != null && item.channel.equals(removeChannelFromCache, ignoreCase = true))
        }
        val nextPending = (current.pendingInteractionsCount + incrementPendingBy).coerceIn(0, 10000)

        val localUpdated = current.copy(
            tagWeights = updatedWeights,
            blockedChannels = updatedBlocked,
            pendingInteractionsCount = nextPending,
            cachedFeed = filteredFeed
        )
        _tasteProfile.value = localUpdated

        if (currentSignedInUid() != null) {
            repo.saveTasteProfile(
                currentTaste = current,
                tagDeltas = tagDeltas,
                blockChannel = blockChannel,
                incrementPendingBy = incrementPendingBy,
                newCachedFeed = if (removeVideoIdFromCache != null || removeChannelFromCache != null) filteredFeed else null
            )
        }

        if (nextPending >= AUTO_REFRESH_INTERACTION_THRESHOLD && forYouJob?.isActive != true) {
            val candidates = candidateProvider?.invoke().orEmpty()
            if (candidates.size >= 4) {
                refreshForYouRecommendations(forceRefresh = false, allowInitialGeneration = false)
            }
        }
    }

    private fun removeVideoFromCachedForYou(videoId: String) {
        val currentFeed = _tasteProfile.value.cachedFeed
        if (currentFeed.any { it.videoId == videoId }) {
            val filtered = currentFeed.filterNot { it.videoId == videoId }
            _tasteProfile.value = _tasteProfile.value.copy(cachedFeed = filtered)
            val currentUi = _forYouFeedState.value
            if (currentUi is AiUiState.Success) {
                _forYouFeedState.value = AiUiState.Success(currentUi.data.filterNot { it.id == videoId })
            }
        }
    }

    private fun removeChannelFromCachedForYou(channelName: String, channelUrl: String?) {
        val lowerName = channelName.trim().lowercase()
        val lowerUrl = channelUrl?.trim()?.lowercase().orEmpty()
        val filtered = _tasteProfile.value.cachedFeed.filterNot { item ->
            item.channel.trim().lowercase() == lowerName ||
                (lowerUrl.isNotBlank() && item.channelId.trim().lowercase() == lowerUrl)
        }
        _tasteProfile.value = _tasteProfile.value.copy(cachedFeed = filtered)
        val currentUi = _forYouFeedState.value
        if (currentUi is AiUiState.Success) {
            _forYouFeedState.value = AiUiState.Success(
                currentUi.data.filterNot {
                    it.uploaderName.trim().lowercase() == lowerName ||
                        (lowerUrl.isNotBlank() && (it.uploaderUrl ?: "").trim().lowercase() == lowerUrl)
                }
            )
        }
    }

    private fun extractTagKeys(video: VideoItem, aiTags: AiVideoTags?): List<String> {
        return buildList {
            if (aiTags != null) addAll(aiTags.allTagKeys())
            video.primaryCategory?.takeIf { it.isNotBlank() }?.let { add(it.trim()) }
            video.category?.takeIf { it.isNotBlank() }?.let { add(it.trim()) }
            video.subcategory?.takeIf { it.isNotBlank() }?.let { add(it.trim()) }
            video.tags.take(4).forEach { if (it.isNotBlank()) add(it.trim()) }
        }.distinctBy { it.lowercase() }.take(8)
    }

    private fun extractTagDeltas(video: VideoItem, aiTags: AiVideoTags?, delta: Int): Map<String, Int> {
        return extractTagKeys(video, aiTags).associateWith { delta }
    }
}
