package com.example.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.example.model.VideoItem
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.persistentCacheSettings
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest

class FirebaseUserRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {

    constructor(context: Context) : this(
        createConfiguredFirestore(context.applicationContext)
    )

    companion object {
        private const val TAG = "FirebaseUserRepo"
        private const val MAX_SEARCH_HISTORY = 30
        private const val MAX_TAG_WEIGHTS = 180
        private const val MAX_BLOCKED_CHANNELS = 180

        @Volatile
        private var configuredDb: FirebaseFirestore? = null

        fun createConfiguredFirestore(appContext: Context): FirebaseFirestore {
            configuredDb?.let { return it }
            return synchronized(this) {
                configuredDb?.let { return it }
                val databaseId = appContext.getString(R.string.firestore_database_id)
                val instance = FirebaseFirestore.getInstance(databaseId)
                try {
                    val settings = firestoreSettings {
                        setLocalCacheSettings(
                            persistentCacheSettings {
                                // Offline-first local cache to keep reads ultra-low across restarts
                            }
                        )
                    }
                    instance.firestoreSettings = settings
                } catch (e: Exception) {
                    // Settings can only be applied once before first Firestore use
                    Log.d(TAG, "Firestore settings already initialized: ${e.message}")
                }
                configuredDb = instance
                instance
            }
        }

        fun sanitizeDocId(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
            if (cleaned.isNotEmpty() && cleaned.length <= 100 && cleaned == raw.trim()) {
                return cleaned
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .take(8)
                .joinToString("") { "%02x".format(it) }
            val prefix = cleaned.take(48).ifBlank { "doc" }
            return "${prefix}_$digest".take(120)
        }

        /**
         * Stage 1 local scoring & hard-filtering engine (0 API cost).
         * Permanently excludes disliked, notInterested, >= 80% completed, and blocked channels.
         */
        fun scoreAndFilterCandidates(
            candidates: List<VideoItem>,
            userVideosById: Map<String, UserVideoState>,
            taste: TasteProfile,
            limit: Int = 25
        ): List<VideoItem> {
            val blockedLower = taste.blockedChannels.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
            val normalizedWeights = taste.tagWeights.entries.associate { (k, v) -> k.trim().lowercase() to v }

            return candidates
                .distinctBy { it.id }
                .filter { video ->
                    val state = userVideosById[video.id]
                    val channelLower = video.uploaderName.trim().lowercase()
                    val channelIdLower = (video.uploaderUrl ?: "").trim().lowercase()
                    val isBlockedChannel = (channelLower.isNotBlank() && channelLower in blockedLower) ||
                        (channelIdLower.isNotBlank() && channelIdLower in blockedLower)
                    val isDisliked = state?.reaction == "dislike"
                    val isNotInterested = state?.notInterested == true
                    val isCompleted = (state?.watchProgress ?: 0) >= 80
                    !isBlockedChannel && !isDisliked && !isNotInterested && !isCompleted
                }
                .map { video ->
                    val tokens = buildSet {
                        video.primaryCategory?.let { add(it.lowercase()) }
                        video.category?.let { add(it.lowercase()) }
                        video.subcategory?.let { add(it.lowercase()) }
                        video.tags.forEach { add(it.lowercase()) }
                        userVideosById[video.id]?.tags?.allTagKeys()?.forEach { add(it.lowercase()) }
                        video.title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.forEach { add(it) }
                    }
                    var score = 0
                    normalizedWeights.forEach { (tagKey, weight) ->
                        if (tokens.any { it == tagKey || it.contains(tagKey) || tagKey.contains(it) }) {
                            score += weight
                        }
                    }
                    video to score
                }
                .sortedByDescending { it.second }
                .take(limit)
                .map { it.first }
        }
    }

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        }
        return uid
    }

    // --- REALTIME SNAPSHOT OBSERVERS (ONLY COLLECTED WHEN AUTHENTICATED) ---

    fun observeTasteProfile(uid: String): Flow<TasteProfile> = flow {
        require(uid.isNotBlank()) { "UID must not be blank" }
        val path = "users/$uid/settings/taste"
        emitAll(
            db.collection("users").document(uid)
                .collection("settings").document("taste")
                .snapshots()
                .map { snap -> parseTasteProfile(snap) }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeUserVideos(uid: String): Flow<List<UserVideoState>> = flow {
        require(uid.isNotBlank()) { "UID must not be blank" }
        val path = "users/$uid/videos"
        emitAll(
            db.collection("users").document(uid)
                .collection("videos")
                .snapshots()
                .map { querySnap ->
                    querySnap.documents.mapNotNull { doc -> parseUserVideoState(doc) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observePlaylists(uid: String): Flow<List<FirestorePlaylistDoc>> = flow {
        require(uid.isNotBlank()) { "UID must not be blank" }
        val path = "users/$uid/playlists"
        emitAll(
            db.collection("users").document(uid)
                .collection("playlists")
                .snapshots()
                .map { querySnap ->
                    querySnap.toObjects(
                        FirestorePlaylistDoc::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeAppSettings(uid: String): Flow<AppPreferencesDoc?> = flow {
        require(uid.isNotBlank()) { "UID must not be blank" }
        val path = "users/$uid/settings/app"
        emitAll(
            db.collection("users").document(uid)
                .collection("settings").document("app")
                .snapshots()
                .map { snap ->
                    if (!snap.exists()) null
                    else snap.toObject(AppPreferencesDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeSearchHistory(uid: String): Flow<List<SearchHistoryDoc>> = flow {
        require(uid.isNotBlank()) { "UID must not be blank" }
        val path = "users/$uid/search_history"
        emitAll(
            db.collection("users").document(uid)
                .collection("search_history")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(MAX_SEARCH_HISTORY.toLong())
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        SearchHistoryDoc::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    // --- SAFE MUTATIONS (ALL RETURN Result<T> AND LOG STRUCTURED JSON ON FAILURE) ---

    suspend fun upsertUserProfile(user: FirebaseUser): Result<Unit> {
        val uid = user.uid
        val docPath = "users/$uid"
        return try {
            require(auth.currentUser?.uid == uid) { "Signed-in user mismatch" }
            val docRef = db.collection("users").document(uid)
            val existing = docRef.get().await()
            val displayName = (user.displayName?.trim().takeIf { !it.isNullOrBlank() }
                ?: user.email?.substringBefore("@")
                ?: "Butterfly User").take(100)

            if (existing.exists()) {
                val updates = mutableMapOf<String, Any>(
                    "displayName" to displayName,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                user.email?.takeIf { it.isNotBlank() }?.let { updates["email"] = it.take(254) }
                user.photoUrl?.toString()?.takeIf { it.isNotBlank() }?.let { updates["photoURL"] = it.take(2048) }
                docRef.update(updates).await()
            } else {
                val payload = mutableMapOf<String, Any>(
                    "displayName" to displayName,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                user.email?.takeIf { it.isNotBlank() }?.let { payload["email"] = it.take(254) }
                user.photoUrl?.toString()?.takeIf { it.isNotBlank() }?.let { payload["photoURL"] = it.take(2048) }
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveAppSettings(
        theme: String,
        autoplay: Boolean,
        defaultPlaybackSpeed: Double,
        defaultQuality: String
    ): Result<Unit> {
        var docPath = "users/unauthenticated/settings/app"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("settings").document("app")
            docPath = docRef.path
            val payload = mapOf<String, Any>(
                "theme" to theme.trim().ifBlank { "AMOLED_DARK" }.take(40),
                "autoplay" to autoplay,
                "defaultPlaybackSpeed" to defaultPlaybackSpeed.coerceIn(0.25, 4.0),
                "defaultQuality" to defaultQuality.trim().ifBlank { "Auto" }.take(40),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload, SetOptions.merge()).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun upsertVideoState(
        video: VideoItem,
        existingState: UserVideoState?,
        watchLater: Boolean? = null,
        reaction: String? = existingState?.reaction,
        clearReaction: Boolean = false,
        notInterested: Boolean? = null,
        watchProgress: Int? = null,
        tags: AiVideoTags? = existingState?.tags,
        updateLastWatched: Boolean = false
    ): Result<Unit> {
        var docPath = "users/unauthenticated/videos"
        return try {
            val uid = requireUserId()
            val docId = sanitizeDocId(video.id)
            val docRef = db.collection("users").document(uid).collection("videos").document(docId)
            docPath = docRef.path

            val effectiveWatchLater = watchLater ?: existingState?.watchLater ?: false
            val effectiveNotInterested = notInterested ?: existingState?.notInterested ?: false
            val effectiveProgress = (watchProgress ?: existingState?.watchProgress ?: 0).coerceIn(0, 100)
            val effectiveReaction = if (clearReaction) null else reaction?.takeIf { it == "like" || it == "dislike" }

            val rawMap = mutableMapOf<String, Any?>(
                "videoId" to video.id.trim().take(256).ifBlank { docId },
                "title" to video.title.trim().take(500).ifBlank { "Untitled Video" },
                "channel" to video.uploaderName.trim().take(200).ifBlank { "Unknown Channel" },
                "channelId" to (video.uploaderUrl ?: existingState?.channelId)?.trim()?.take(300)?.ifBlank { null },
                "providerId" to (video.providerId ?: existingState?.providerId ?: "youtube").trim().take(64),
                "durationSeconds" to (if (video.durationSeconds >= 0L) video.durationSeconds else (existingState?.durationSeconds ?: 0L)).coerceIn(-1L, 864000L),
                "thumbnail" to (video.thumbnailUrl ?: existingState?.thumbnail)?.trim()?.take(2048)?.ifBlank { null },
                "watchLater" to effectiveWatchLater,
                "notInterested" to effectiveNotInterested,
                "watchProgress" to effectiveProgress,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (clearReaction) {
                rawMap["reaction"] = null
            } else if (effectiveReaction != null) {
                rawMap["reaction"] = effectiveReaction
            }
            if (updateLastWatched) {
                rawMap["lastWatchedAt"] = FieldValue.serverTimestamp()
            }
            if (tags != null) {
                rawMap["tags"] = tags.toFirestoreMap()
            }

            // Preserve explicit null for clearReaction; strip other absent optional keys
            val payload: Map<String, Any?> = rawMap.filter { (key, value) ->
                value != null || (key == "reaction" && clearReaction)
            }
            docRef.set(payload, SetOptions.merge()).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateVideoAiTags(video: VideoItem, existingState: UserVideoState?, aiTags: AiVideoTags): Result<Unit> {
        return upsertVideoState(
            video = video,
            existingState = existingState,
            tags = aiTags
        )
    }

    suspend fun saveTasteProfile(
        currentTaste: TasteProfile,
        tagDeltas: Map<String, Int> = emptyMap(),
        blockChannel: String? = null,
        incrementPendingBy: Int = 0,
        newCachedFeed: List<CachedRecommendedVideo>? = null,
        resetPending: Boolean = false
    ): Result<TasteProfile> {
        var docPath = "users/unauthenticated/settings/taste"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("settings").document("taste")
            docPath = docRef.path

            val mergedWeights = currentTaste.tagWeights.toMutableMap()
            tagDeltas.forEach { (rawTag, delta) ->
                val cleanKey = rawTag.trim().take(50)
                if (cleanKey.isNotBlank() && delta != 0) {
                    val updated = ((mergedWeights[cleanKey] ?: 0) + delta).coerceIn(-100, 200)
                    if (updated == 0) mergedWeights.remove(cleanKey) else mergedWeights[cleanKey] = updated
                }
            }
            // Keep top entries by absolute magnitude within rule bounds
            val boundedWeights = if (mergedWeights.size > MAX_TAG_WEIGHTS) {
                mergedWeights.entries
                    .sortedByDescending { kotlin.math.abs(it.value) }
                    .take(MAX_TAG_WEIGHTS)
                    .associate { it.key to it.value }
            } else {
                mergedWeights
            }

            val mergedBlocked = currentTaste.blockedChannels.toMutableList()
            val cleanBlock = blockChannel?.trim()?.take(160)
            if (!cleanBlock.isNullOrBlank() && mergedBlocked.none { it.equals(cleanBlock, ignoreCase = true) }) {
                mergedBlocked.add(0, cleanBlock)
            }
            val boundedBlocked = mergedBlocked.take(MAX_BLOCKED_CHANNELS)

            val nextPending = if (resetPending) 0
            else (currentTaste.pendingInteractionsCount + incrementPendingBy).coerceIn(0, 10000)

            val effectiveFeed = (newCachedFeed ?: currentTaste.cachedFeed).take(15)

            val payload = mutableMapOf<String, Any>(
                "tagWeights" to boundedWeights,
                "blockedChannels" to boundedBlocked,
                "pendingInteractionsCount" to nextPending,
                "cachedFeed" to effectiveFeed.map { it.toFirestoreMap() },
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (newCachedFeed != null) {
                payload["lastGeneratedAt"] = FieldValue.serverTimestamp()
            }

            docRef.set(payload, SetOptions.merge()).await()

            val updatedTaste = currentTaste.copy(
                tagWeights = boundedWeights,
                blockedChannels = boundedBlocked,
                pendingInteractionsCount = nextPending,
                cachedFeed = effectiveFeed
            )
            Result.success(updatedTaste)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun upsertPlaylist(
        playlistId: String,
        title: String,
        description: String = "",
        videoIds: List<String>
    ): Result<Unit> {
        var docPath = "users/unauthenticated/playlists"
        return try {
            val uid = requireUserId()
            val docId = sanitizeDocId(playlistId)
            val docRef = db.collection("users").document(uid).collection("playlists").document(docId)
            docPath = docRef.path
            val payload = mapOf<String, Any>(
                "title" to title.trim().ifBlank { "Untitled Playlist" }.take(120),
                "description" to description.trim().take(500),
                "videoIds" to videoIds.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(500),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload, SetOptions.merge()).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deletePlaylist(playlistId: String): Result<Unit> {
        var docPath = "users/unauthenticated/playlists"
        return try {
            val uid = requireUserId()
            val docId = sanitizeDocId(playlistId)
            val docRef = db.collection("users").document(uid).collection("playlists").document(docId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun recordSearchHistory(query: String): Result<Unit> {
        var docPath = "users/unauthenticated/search_history"
        return try {
            val uid = requireUserId()
            val cleanQuery = query.trim().take(300)
            if (cleanQuery.isBlank()) return Result.success(Unit)
            val docId = sanitizeDocId("q_${cleanQuery.lowercase()}")
            val colRef = db.collection("users").document(uid).collection("search_history")
            val docRef = colRef.document(docId)
            docPath = docRef.path
            docRef.set(
                mapOf(
                    "query" to cleanQuery,
                    "timestamp" to FieldValue.serverTimestamp()
                )
            ).await()

            // Prune entries older than the latest 30
            val snapshot = colRef.orderBy("timestamp", Query.Direction.DESCENDING).get().await()
            if (snapshot.documents.size > MAX_SEARCH_HISTORY) {
                val batch = db.batch()
                snapshot.documents.drop(MAX_SEARCH_HISTORY).forEach { oldDoc ->
                    batch.delete(oldDoc.reference)
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteSearchHistory(query: String): Result<Unit> {
        var docPath = "users/unauthenticated/search_history"
        return try {
            val uid = requireUserId()
            val docId = sanitizeDocId("q_${query.trim().lowercase()}")
            val docRef = db.collection("users").document(uid).collection("search_history").document(docId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun logSignal(
        type: SignalType,
        videoId: String,
        channel: String? = null,
        tags: List<String> = emptyList()
    ): Result<Unit> {
        var docPath = "users/unauthenticated/signals"
        return try {
            val uid = requireUserId()
            val colRef = db.collection("users").document(uid).collection("signals")
            val docId = sanitizeDocId("sig_${type.value}_${System.currentTimeMillis()}_${videoId.take(16)}")
            val docRef = colRef.document(docId)
            docPath = docRef.path

            val raw = mutableMapOf<String, Any?>(
                "type" to type.value,
                "videoId" to videoId.trim().take(256).ifBlank { "unknown" },
                "channel" to channel?.trim()?.take(200)?.ifBlank { null },
                "tags" to tags.map { it.trim() }.filter { it.isNotBlank() }.take(20),
                "timestamp" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            val payload = raw.filterValues { it != null } as Map<String, Any>
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    // --- SAFE MANUAL PARSING FOR NESTED MAPS / NUMBER COERCION ---

    private fun parseTasteProfile(snap: DocumentSnapshot): TasteProfile {
        if (!snap.exists()) return TasteProfile()
        val data = snap.data ?: return TasteProfile()
        val rawWeights = data["tagWeights"] as? Map<*, *>
        val weights = buildMap {
            rawWeights?.forEach { (k, v) ->
                val key = k as? String
                val score = (v as? Number)?.toInt()
                if (!key.isNullOrBlank() && score != null) put(key, score)
            }
        }
        val blocked = (data["blockedChannels"] as? List<*>)
            ?.mapNotNull { it as? String }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        val pending = (data["pendingInteractionsCount"] as? Number)?.toInt() ?: 0
        val feed = (data["cachedFeed"] as? List<*>)
            ?.mapNotNull { CachedRecommendedVideo.fromMap(it as? Map<*, *>) }
            ?: emptyList()
        val lastGen = snap.getTimestamp("lastGeneratedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        val updated = snap.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

        return TasteProfile(
            tagWeights = weights,
            blockedChannels = blocked,
            pendingInteractionsCount = pending,
            cachedFeed = feed,
            lastGeneratedAt = lastGen,
            updatedAt = updated
        )
    }

    private fun parseUserVideoState(doc: DocumentSnapshot): UserVideoState? {
        val data = doc.data ?: return null
        val videoId = (data["videoId"] as? String)?.ifBlank { doc.id } ?: doc.id
        val title = (data["title"] as? String).orEmpty()
        if (title.isBlank()) return null
        return UserVideoState(
            docId = doc.id,
            videoId = videoId,
            title = title,
            channel = (data["channel"] as? String).orEmpty(),
            channelId = data["channelId"] as? String,
            providerId = data["providerId"] as? String,
            durationSeconds = (data["durationSeconds"] as? Number)?.toLong() ?: 0L,
            thumbnail = data["thumbnail"] as? String,
            watchLater = data["watchLater"] as? Boolean ?: false,
            reaction = data["reaction"] as? String,
            notInterested = data["notInterested"] as? Boolean ?: false,
            watchProgress = (data["watchProgress"] as? Number)?.toInt()?.coerceIn(0, 100) ?: 0,
            lastWatchedAt = doc.getTimestamp("lastWatchedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
            tags = AiVideoTags.fromMap(data["tags"] as? Map<*, *>),
            updatedAt = doc.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        )
    }
}
