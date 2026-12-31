package app.oriel.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.oriel.AppGraph
import app.oriel.core.model.Video
import app.oriel.data.Transport
import app.oriel.core.stream.StreamQuality
import app.oriel.util.AppJson
import app.oriel.util.AtomicJson
import app.oriel.util.CrashLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/** Where the queue came from, and how to continue it once it runs out. */
@Serializable
data class QueueContext(
    val title: String? = null,
    /** The playlist or mix being played, if any. */
    val playlistId: String? = null,
    /** The next page of that playlist, so a long one keeps going past what was loaded. */
    val continuation: String? = null,
    /** A mix (RD…) continues from YouTube's own panel rather than a page token. */
    val isMix: Boolean = false,
)

@Serializable
private data class SavedQueue(
    val videos: List<Video>,
    val index: Int,
    val positionMs: Long,
    val context: QueueContext,
    val audioOnly: Boolean = false,
)

/**
 * Queue semantics on top of ExoPlayer's playlist, owned by the playback
 * service so they keep working with the UI gone:
 *
 * - tapping a video plays it at once; Autoplay lines up what YouTube
 *   recommends next once it's near the end, as the YouTube app does;
 * - a playlist plays in order and pages itself in as it goes; a mix extends
 *   from YouTube's own panel;
 * - quality changes and audio-only mode rebuild the items in place, keeping
 *   the position;
 * - the queue survives process death and is restored paused.
 *
 * Main thread only, like the player it drives.
 */
@OptIn(UnstableApi::class)
class QueueController(
    private val player: ExoPlayer,
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val ready: ReadyVideos,
    private val clearError: () -> Unit = {},
) {
    private val _context = MutableStateFlow(QueueContext())
    val context: StateFlow<QueueContext> = _context.asStateFlow()

    /** Sound only: no picture is fetched at all, which is what saves data and battery. */
    private val _audioOnly = MutableStateFlow(false)
    val audioOnly: StateFlow<Boolean> = _audioOnly.asStateFlow()

    /** A height picked from the quality menu; overrides the setting until the app restarts. */
    private val _heightOverride = MutableStateFlow<Int?>(null)
    val heightOverride: StateFlow<Int?> = _heightOverride.asStateFlow()

    private val rescue = Rescue(player, graph.dataSources.rungs) { !pinned() }
    internal val recovering get() = rescue.replacing
    /** The line can't carry the height picked, and less is showing for now; see [Rescue]. */
    val struggling: StateFlow<Boolean> get() = rescue.struggling

    internal fun reopenFile(height: Int) = rescue.reopenFile(height)

    fun close() {
        rescue.release()
        saveNow()
    }

    private var extending: Job? = null
    /**
     * The last video an extension was asked for, and when. [onNearEnd] runs four times a second
     * near the end, and a fetch that keeps failing would otherwise be asked for again every time.
     */
    private var extendTried: Pair<String, Long>? = null
    /** Playing at the live edge, or forcing 1.0x for music tracks. */
    private var liveSpeed: Boolean? = null
    private var musicSpeedActive: Boolean = false
    private var saveJob: Job? = null
    /** The active profile's saved queue: each profile comes back to what it was playing. */
    @Volatile
    private var file = queueFile()

    private fun queueFile() = File(graph.profiles.dir(graph.account.active.value.id), "queue.json")

    private val fileLock = Any()

    /** Set while a switch has let go of one profile and the next isn't in place: nothing is saved to either. */
    private var held = false

    fun height(): Int? = if (_audioOnly.value) null else _heightOverride.value ?: graph.settings.videoHeight(graph.network.metered.value)

    /** A progressive step-down resolves a different file while the user's target stays put. */
    internal fun streamHeight(): Int? {
        val item = player.currentMediaItem
        return if (MediaItems.kind(item) == MediaItems.KIND_AV) MediaItems.height(item) else height()
    }

    /** Videos whose HLS ladder was refused or missing this session: they play on the separate streams. */
    private val noLadder = HashSet<String>()

    /** Whether a height was picked, here or in Settings, rather than Auto. */
    private fun pinned(): Boolean = _heightOverride.value != null || !graph.settings.isAuto(graph.network.metered.value)

    /**
     * Whether [video] plays YouTube's HLS ladder: Auto adapting as it goes, a picked height held at
     * its rung ([RungSelection]). A height above the ladder's plays the fixed-quality streams.
     */
    fun adaptive(video: Video): Boolean {
        if (app.oriel.sources.ExternalStreams.isExternalId(video.id) || app.oriel.sources.HomeSourceMixer.isMixedId(video.id)) return false
        if (_audioOnly.value || video.id in noLadder || graph.settings.current.transport == Transport.SABR) return false
        if (!pinned()) return true
        // HLS has no high-quality Opus rendition. Keep the requested audio on manual picks.
        return (height() ?: 0) <= LADDER_TOP && graph.settings.streamQuality(graph.network.metered.value) != StreamQuality.HIGH
    }

    fun item(video: Video): MediaItem = MediaItems.build(video, height(), adaptive(video))

    init {
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) = startRecording()
        })
        // Auto's ceiling follows the network as it changes, without rebuilding anything:
        // the data saver holds the ladder at 480p, and lifting it lets it climb again.
        scope.launch {
            combine(graph.network.metered, graph.settings.state) { metered, _ -> graph.settings.videoHeight(metered) to graph.settings.isAuto(metered) }
                .distinctUntilChanged()
                .collect { restoreCeiling() }
        }
    }

    /** Puts back the setting's ceiling, after a step-down that was meant for one video. */
    fun restoreCeiling() {
        graph.abr.hold = pinned()
        capAdaptive(_heightOverride.value ?: graph.settings.videoHeight(graph.network.metered.value))
    }

    private fun capAdaptive(height: Int) {
        // Both sides at the long edge of [height]p, so a portrait video's ladder is capped the same.
        val long = (height * 16 + 8) / 9
        val parameters = player.trackSelectionParameters.buildUpon().setMaxVideoSize(long, long)
        // The display size limits Auto, but a manual pick may be above the panel's resolution.
        if (pinned()) parameters.clearViewportSizeConstraints() else parameters.setViewportSizeToPhysicalDisplaySize(true)
        player.trackSelectionParameters = parameters.build()
    }

    private fun startPosition(video: Video): Long =
        if (graph.settings.current.resumePlayback && !video.isLive) graph.library.position(video.id) ?: 0L else 0L

    /**
     * The place asked for in a video marked live. It means something only in a finished stream's
     * recording, and which of the two this is isn't known until the player has its timeline.
     */
    private var recordingStart: Pair<String, Long>? = null

    /** Where the player should open [video] when [positionMs] is asked for. In a live window 0 is the oldest moment, not the start. */
    private fun startAt(video: Video, positionMs: Long): Long {
        recordingStart = (video.id to positionMs).takeIf { video.isLive && positionMs > 0 }
        return if (video.isLive) C.TIME_UNSET else positionMs
    }

    private fun startRecording() {
        val (id, position) = recordingStart ?: return
        if (player.currentMediaItem?.mediaId != id) return
        val window = player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
        if (window.isPlaceholder) return
        recordingStart = null
        if (!window.isLive) player.seekTo(position)
    }

    // ---- starting playback --------------------------------------------------------------

    /** Plays [videos] from [startIndex]; the context says how to continue past the end. */
    fun play(videos: List<Video>, startIndex: Int = 0, context: QueueContext = QueueContext(), positionMs: Long? = null, shuffle: Boolean = false) {
        if (videos.isEmpty()) return
        // Counts only: never which video.
        graph.telemetry.track("video_play", mapOf("short" to videos[startIndex.coerceIn(videos.indices)].isShort, "queue" to (videos.size > 1), "shuffle" to shuffle))
        extending?.cancel()
        extendTried = null
        _context.value = context
        player.shuffleModeEnabled = shuffle
        val start = if (shuffle && startIndex == 0) videos.indices.random() else startIndex.coerceIn(videos.indices)
        val from = startAt(videos[start], positionMs ?: startPosition(videos[start]))
        val loaded = if (videos.size == 1) ready.take(item(videos[0]), from) else null
        if (loaded != null) player.setMediaSource(loaded, from) else player.setMediaItems(videos.map(::item), start, from)
        applySpeed()
        player.prepare()
        player.play()
    }

    /** The speed the player was last left at, or 1.0x for live streams & music when enabled. */
    private fun applySpeed() {
        val currentItem = player.currentMediaItem
        val live = MediaItems.kind(currentItem) == MediaItems.KIND_HLS
        val isMusic = !live && graph.settings.current.forceMusicNormalSpeed &&
            MusicDetector.isMusic(MediaItems.video(currentItem))
        liveSpeed = live
        musicSpeedActive = isMusic
        player.setPlaybackSpeed(if (live || isMusic) 1f else graph.settings.current.defaultSpeed)
    }

    /** Called once full watch metadata loads, catching music videos marked only in their description. */
    fun onWatchMetadata(page: app.oriel.core.model.WatchPage) {
        val currentItem = player.currentMediaItem ?: return
        if (currentItem.mediaId != page.video.id) return
        if (MediaItems.kind(currentItem) == MediaItems.KIND_HLS) return
        val shouldForce = graph.settings.current.forceMusicNormalSpeed && MusicDetector.isMusic(page.video, page)
        if (shouldForce && !musicSpeedActive) {
            musicSpeedActive = true
            player.setPlaybackSpeed(1f)
        } else if (!shouldForce && musicSpeedActive) {
            musicSpeedActive = false
            player.setPlaybackSpeed(graph.settings.current.defaultSpeed)
        }
    }

    /** Updates speed on every track transition (live <-> VOD and music <-> non-music). */
    private fun followLive() {
        val currentItem = player.currentMediaItem
        val live = MediaItems.kind(currentItem) == MediaItems.KIND_HLS
        val isMusic = !live && graph.settings.current.forceMusicNormalSpeed &&
            MusicDetector.isMusic(MediaItems.video(currentItem))
        if (liveSpeed != live || musicSpeedActive != isMusic) applySpeed()
    }

    /** Loads [video] ahead of a tap, if it's one Auto would play: its opening, or, not [full], just its tracks. */
    fun ready(video: Video, full: Boolean): Boolean {
        if (video.isLive || !adaptive(video)) return false
        ready.ready(item(video), startPosition(video), full)
        return true
    }

    /** Plays one video, keeping the playlist it's part of when there is one. */
    fun playVideo(video: Video, context: QueueContext = QueueContext(), positionMs: Long? = null) {
        val current = player.currentMediaItem
        if (current?.mediaId == video.id) {
            if (positionMs != null && !player.isCurrentMediaItemLive) {
                player.seekTo(startAt(MediaItems.video(current) ?: video, positionMs))
                startRecording()
            }
            player.play()
            return
        }
        play(listOf(video), 0, context, positionMs)
        if (context.playlistId != null) maybeExtend(force = true)
    }

    fun playNext(videos: List<Video>) {
        if (videos.isEmpty()) return
        val resolved = videos.map { app.oriel.sources.HomeSourceMixer.resolvedOf(it.id) ?: it }
        if (player.mediaItemCount == 0) return play(resolved)
        player.addMediaItems(player.currentMediaItemIndex + 1, resolved.map(::item))
    }

    fun addToQueue(videos: List<Video>) {
        if (videos.isEmpty()) return
        val resolved = videos.map { app.oriel.sources.HomeSourceMixer.resolvedOf(it.id) ?: it }
        if (player.mediaItemCount == 0) return play(resolved)
        player.addMediaItems(resolved.map(::item))
    }

    /** Swaps a queued srcmix: placeholder for its background-resolved bfsrc: item so playback starts instantly. */
    fun replaceMixedItem(mixedId: String, resolved: Video) {
        val built = item(resolved)
        for (i in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(i).mediaId == mixedId) {
                val isCurrent = i == player.currentMediaItemIndex
                player.replaceMediaItem(i, built)
                if (isCurrent) {
                    if (player.playerError != null) clearError()
                    player.seekTo(i, 0L)
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    // ---- continuing ----------------------------------------------------------------------

    fun onTransition() {
        val currentId = player.currentMediaItem?.mediaId
        if (app.oriel.sources.HomeSourceMixer.isMixedId(currentId) && currentId != null) {
            val cached = app.oriel.sources.HomeSourceMixer.resolvedOf(currentId)
            if (cached != null) {
                replaceMixedItem(currentId, cached)
            } else {
                scope.launch {
                    val ext = app.oriel.sources.HomeSourceMixer.resolveToExternalVideo(graph.context, currentId)
                    if (ext != null) replaceMixedItem(currentId, ext)
                }
            }
        }
        // Pre-resolve the next queued srcmix: video in the background while the current one plays.
        val nextIndex = player.currentMediaItemIndex + 1
        if (nextIndex in 0 until player.mediaItemCount) {
            val nextId = player.getMediaItemAt(nextIndex).mediaId
            if (app.oriel.sources.HomeSourceMixer.isMixedId(nextId) && app.oriel.sources.HomeSourceMixer.resolvedOf(nextId) == null) {
                scope.launch {
                    val ext = app.oriel.sources.HomeSourceMixer.resolveToExternalVideo(graph.context, nextId)
                    if (ext != null) replaceMixedItem(nextId, ext)
                }
            }
        }
        followLive()
        maybeExtend()
    }

    /** Called as playback nears the end of the last item, so Autoplay is ready before it's needed. */
    fun onNearEnd() = maybeExtend()

    private fun maybeExtend(force: Boolean = false) {
        if (player.mediaItemCount == 0) return
        val remaining = player.mediaItemCount - player.currentMediaItemIndex - 1
        if (!force && remaining > EXTEND_WHEN_REMAINING) return
        if (extending?.isActive == true) return
        val ctx = _context.value
        val last = MediaItems.video(player.getMediaItemAt(player.mediaItemCount - 1)) ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        extendTried?.let { (id, at) -> if (!force && id == last.id && now - at < EXTEND_RETRY_MS) return }
        extendTried = last.id to now
        extending = scope.launch {
            when {
                ctx.continuation != null -> {
                    val page = runCatching { withContext(Dispatchers.IO) { graph.yt.more(ctx.continuation) } }.getOrNull() ?: return@launch
                    append(page.items.filterIsInstance<Video>())
                    _context.value = ctx.copy(continuation = page.continuation)
                }
                ctx.playlistId != null -> {
                    val page = runCatching { withContext(Dispatchers.IO) { graph.yt.watch(last.id, ctx.playlistId) } }.getOrNull() ?: return@launch
                    val panel = page.playlist ?: return@launch
                    val after = panel.videos.drop(panel.currentIndex + 1)
                    append(after)
                    _context.value = ctx.copy(title = ctx.title ?: panel.title, isMix = panel.isMix)
                }
                // Autoplay only ever lines up one video, and only once the current one is the last.
                remaining == 0 && graph.settings.current.autoplay -> {
                    val page = runCatching { withContext(Dispatchers.IO) { graph.yt.watch(last.id) } }.getOrNull() ?: return@launch
                    val recent = graph.library.watchedIds()
                    val queued = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
                    val next = page.related.filterIsInstance<Video>().firstOrNull { !it.isShort && !it.isUpcoming && it.id !in recent && it.id !in queued }
                        ?: page.related.filterIsInstance<Video>().firstOrNull { it.id !in queued && !it.isUpcoming }
                    next?.let { append(listOf(it)) }
                }
            }
        }
    }

    /** Appends what isn't queued already. */
    private fun append(videos: List<Video>) {
        val present = HashSet<String>()
        for (i in 0 until player.mediaItemCount) present += player.getMediaItemAt(i).mediaId
        val fresh = videos.filterNot { it.id in present }.distinctBy { it.id }
        if (fresh.isNotEmpty()) player.addMediaItems(fresh.map(::item))
    }

    // ---- quality & audio-only --------------------------------------------------------------

    fun setAudioOnly(enabled: Boolean) {
        if (_audioOnly.value == enabled) return
        _audioOnly.value = enabled
        rebuild()
    }

    /** Picks a height for this session; null goes back to the setting (Auto). */
    fun setHeight(height: Int?) {
        if (height != null) graph.abr.pickedAtMs = android.os.SystemClock.elapsedRealtime()
        _heightOverride.value = height
        restoreCeiling()
        rescue.picked()
        if (!_audioOnly.value) rebuild()
    }

    /** Rebuilds every queued item for the new mode, keeping the position of the current one. */
    private fun rebuild() {
        if (player.mediaItemCount == 0) return
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        val wasPlaying = player.playWhenReady
        val videos = (0 until player.mediaItemCount).mapNotNull { MediaItems.video(player.getMediaItemAt(it)) }
        if (videos.size != player.mediaItemCount) return
        val current = player.currentMediaItem
        if (index + 1 < videos.size) player.replaceMediaItems(index + 1, videos.size, videos.drop(index + 1).map(::item))
        val next = item(videos[index])
        // Changing the ceiling on the same ladder keeps the buffered picture and the chosen audio track.
        val kind = MediaItems.kind(current)
        if (player.playerError != null) clearError()
        val sameLadder = kind == MediaItems.kind(next) && (kind == MediaItems.KIND_ABR || hasFileHeight(next))
        if (kind == MediaItems.KIND_HLS || sameLadder) {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            return
        }
        if (current != next) {
            player.replaceMediaItem(index, next)
            player.seekTo(index, position)
        }
        player.playWhenReady = wasPlaying
        player.prepare()
    }

    private fun hasFileHeight(item: MediaItem): Boolean {
        if (MediaItems.kind(item) != MediaItems.KIND_AV) return false
        val height = MediaItems.height(item) ?: return false
        if (!graph.dataSources.rungs.compatible(item.mediaId, height)) return false
        return player.currentTracks.groups.any { group ->
            group.type == C.TRACK_TYPE_VIDEO && group.length > 1 && (0 until group.length).any {
                group.isTrackSelected(it) && group.getTrackFormat(it).id?.substringAfterLast(':')?.toIntOrNull() == height
            }
        }
    }

    /** The HLS ladder wasn't offered or was refused. Its initial height may predate a change in the ceiling. */
    fun switchToProgressive(index: Int) {
        if (index !in 0 until player.mediaItemCount) return
        val item = player.getMediaItemAt(index)
        if (MediaItems.kind(item) != MediaItems.KIND_ABR) return
        noLadder += item.mediaId
        graph.yt.forgetAdaptiveManifest(item.mediaId)
        val position = if (index == player.currentMediaItemIndex) player.currentPosition else 0L
        player.replaceMediaItem(index, MediaItems.build(MediaItems.video(item) ?: return, height()))
        player.seekTo(index, position)
        player.prepare()
    }

    /** A progressive item turned out to be live: swap it for its HLS manifest. */
    fun switchToLive(index: Int) {
        if (index !in 0 until player.mediaItemCount) return
        val live = MediaItems.asLive(player.getMediaItemAt(index))
        // Some clients answer a finished stream's recording this way too: that keeps its place.
        val position = if (index == player.currentMediaItemIndex) player.currentPosition else 0L
        MediaItems.video(live)?.let { startAt(it, position) }
        player.replaceMediaItem(index, live)
        player.seekToDefaultPosition(index)
        followLive()
        player.prepare()
    }

    // ---- persistence ---------------------------------------------------------------------

    fun scheduleSave() {
        if (held || !graph.settings.current.persistQueue) return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1_000)
            val saved = snapshot()
            withContext(Dispatchers.IO) { write(saved) }
        }
    }

    /** Writes the queue now, on this thread: for the service going away, when a delayed save would be cancelled with it. */
    fun saveNow() {
        if (held || !graph.settings.current.persistQueue) return
        saveJob?.cancel()
        write(snapshot())
    }

    private fun snapshot(): SavedQueue {
        val videos = (0 until player.mediaItemCount).mapNotNull { MediaItems.video(player.getMediaItemAt(it)) }
        val index = player.currentMediaItemIndex.coerceIn(0, (videos.size - 1).coerceAtLeast(0))
        // A window around what's playing, so a long queue played deep into still restores to it.
        val window = savedWindow(videos.size, index)
        val waiting = recordingStart?.takeIf { it.first == player.currentMediaItem?.mediaId }?.second
        val position = waiting ?: if (player.isCurrentMediaItemLive) 0L else player.currentPosition
        return SavedQueue(videos.subList(window.first, window.last + 1), index - window.first, position, _context.value, _audioOnly.value)
    }

    /** From the main thread's [saveNow] and the IO dispatcher's scheduled saves alike, one at a time. */
    private fun write(saved: SavedQueue) = synchronized(fileLock) {
        runCatching { AtomicJson.write(file, AppJson.encodeToString(SavedQueue.serializer(), saved)) }
            .onFailure { CrashLog.nonFatal(graph.context, "Queue save", it) }
        Unit
    }

    private fun readSaved(): SavedQueue? = synchronized(fileLock) {
        // Files from before profiles may still be on their way into the profile's directory.
        runCatching { graph.profiles.adoptLegacyFiles() }
        runCatching { AtomicJson.read(file)?.let { AppJson.decodeFromString(SavedQueue.serializer(), it) } }.getOrNull()?.takeIf { it.videos.isNotEmpty() }
    }

    /**
     * Restores the last session's queue, paused where it was left. It isn't
     * prepared until it's played: preparing would buffer up to a minute of
     * the old video at launch, competing with the first screen for the network
     * and spending data on a video that may never be resumed.
     *
     * The file is read and decoded on IO: the service starts on the main thread during launch.
     * Anything played meanwhile is the queue, and the saved one is left.
     */
    fun restore() {
        if (player.mediaItemCount > 0 || !graph.settings.current.persistQueue) return
        scope.launch {
            val saved = withContext(Dispatchers.IO) { readSaved() } ?: return@launch
            if (player.mediaItemCount == 0) apply(saved)
        }
    }

    private fun apply(saved: SavedQueue) {
        _context.value = saved.context
        _audioOnly.value = saved.audioOnly
        player.playWhenReady = false
        val index = saved.index.coerceIn(saved.videos.indices)
        player.setMediaItems(saved.videos.map(::item), index, startAt(saved.videos[index], saved.positionMs))
        applySpeed()
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) return
                player.removeListener(this)
                if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0 && player.playerError == null) player.prepare()
            }
        })
    }

    /** The profile in use is being left: its queue is written, and nothing is saved again until [enterProfile]. */
    fun leaveProfile() {
        saveNow()
        saveJob?.cancel()
        held = true
    }

    /** The next profile is in place: its queue comes back, paused, as on a cold start. */
    fun enterProfile() {
        file = queueFile()
        // Normally already empty; not if leaving ran out of time, and the last profile's queue mustn't become this one's.
        player.stop()
        player.clearMediaItems()
        held = false
        _context.value = QueueContext()
        _audioOnly.value = false
        restore()
    }

    fun savedQueue(): Pair<List<MediaItem>, Pair<Int, Long>>? {
        val saved = readSaved() ?: return null
        val index = saved.index.coerceIn(saved.videos.indices)
        return saved.videos.map(::item) to (index to startAt(saved.videos[index], saved.positionMs))
    }

    internal companion object {
        private const val EXTEND_WHEN_REMAINING = 2
        const val MAX_SAVED = 300
        private const val EXTEND_RETRY_MS = 30_000L
        /** The tallest rung YouTube's HLS ladder is counted on to have. */
        private const val LADDER_TOP = 1080

        /** Which of [size] queued videos are saved: at most [MAX_SAVED], centred on [index] where the ends allow. */
        fun savedWindow(size: Int, index: Int, max: Int = MAX_SAVED): IntRange {
            val from = (index - max / 2).coerceIn(0, (size - max).coerceAtLeast(0))
            return from until (from + max).coerceAtMost(size)
        }
    }
}
