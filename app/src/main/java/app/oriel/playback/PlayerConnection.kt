package app.oriel.playback

import android.content.ComponentName
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Stable
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.oriel.AppGraph
import app.oriel.core.extras.Segment
import app.oriel.core.stream.AudioPreference
import app.oriel.core.model.Video
import app.oriel.core.stream.StreamRequest
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One queue row: its position in the player's playlist and the video. */
data class QueueEntry(val index: Int, val video: Video)

/** One of the playing video's sound tracks, for the Audio track menu. */
class AudioTrackOption(
    val name: String,
    val language: String?,
    val isOriginal: Boolean,
    val selected: Boolean,
    internal val group: TrackGroup,
)

/** The less usual states [PlayerConnection.preview] can show. */
@VisibleForTesting
internal class PreviewState(val behindLiveMs: Long? = null, val buffering: Boolean = false, val audioOnly: Boolean = false)

/** How long the way back from a long seek is offered. */
private const val WAY_BACK_MS = 6_000L

/** Whether a seek went far enough to offer the way back: half a minute, or a tenth of a shorter video. */
internal fun worthGoingBack(fromMs: Long, toMs: Long, durationMs: Long): Boolean =
    durationMs > 0 && abs(toMs - fromMs) >= min(30_000L, durationMs / 10).coerceAtLeast(5_000L)

/** Cards that sit on screen warm at most one stream per this long, less where answers come fast; see [PlayerConnection.warmAhead]. */
private const val QUIET_WARM_INTERVAL_MS = 8_000L
private const val ROOMY_WARM_INTERVAL_MS = 3_500L

/**
 * The UI's handle on playback.
 *
 * State comes from a MediaController (the same view a lock screen or a watch
 * gets); what needs more than the session protocol carries (playlists,
 * quality, audio-only, SponsorBlock) goes straight to the in-process service.
 * Everything is a StateFlow so composables observe exactly the slice they draw.
 */
@Stable
class PlayerConnection(private val context: Context, private val graph: AppGraph) {
    private val scope: CoroutineScope = MainScope()
    private var controller: MediaController? = null
    private val pending = ArrayList<(MediaController) -> Unit>()
    private var serviceJob: Job? = null

    private val _current = MutableStateFlow<Video?>(null)
    val current: StateFlow<Video?> = _current.asStateFlow()
    private val _queue = MutableStateFlow<List<QueueEntry>>(emptyList())
    val queue: StateFlow<List<QueueEntry>> = _queue.asStateFlow()
    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    private val _playWhenReady = MutableStateFlow(false)
    val playWhenReady: StateFlow<Boolean> = _playWhenReady.asStateFlow()
    private val _buffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = _buffering.asStateFlow()
    private val _watching = MutableStateFlow(false)
    /** A video with a picture is playing, or stopped only to load more: the screen stays on for it. */
    val watching: StateFlow<Boolean> = _watching.asStateFlow()
    private val _ended = MutableStateFlow(false)
    val ended: StateFlow<Boolean> = _ended.asStateFlow()
    private val _repeat = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeat: StateFlow<Int> = _repeat.asStateFlow()
    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle.asStateFlow()
    private val _speed = MutableStateFlow(1f)
    val speed: StateFlow<Float> = _speed.asStateFlow()
    private val _duration = MutableStateFlow(C.TIME_UNSET)
    val duration: StateFlow<Long> = _duration.asStateFlow()
    private val _videoSize = MutableStateFlow(VideoSize.UNKNOWN)
    val videoSize: StateFlow<VideoSize> = _videoSize.asStateFlow()
    private val _hasNext = MutableStateFlow(false)
    val hasNext: StateFlow<Boolean> = _hasNext.asStateFlow()
    private val _hasPrevious = MutableStateFlow(false)
    val hasPrevious: StateFlow<Boolean> = _hasPrevious.asStateFlow()
    private val _isLive = MutableStateFlow(false)
    val isLive: StateFlow<Boolean> = _isLive.asStateFlow()
    private val _audioTracks = MutableStateFlow<List<AudioTrackOption>>(emptyList())
    /** The sound tracks the player can switch between now: more than one only for a dubbed video on Auto (HLS). */
    val audioTracks: StateFlow<List<AudioTrackOption>> = _audioTracks.asStateFlow()

    // Service-side state.
    private val _queueTitle = MutableStateFlow<String?>(null)
    val queueTitle: StateFlow<String?> = _queueTitle.asStateFlow()
    private val _audioOnly = MutableStateFlow(false)
    val audioOnly: StateFlow<Boolean> = _audioOnly.asStateFlow()
    private val _heightOverride = MutableStateFlow<Int?>(null)
    val heightOverride: StateFlow<Int?> = _heightOverride.asStateFlow()
    private val _sleepAt = MutableStateFlow<Long?>(null)
    val sleepAt: StateFlow<Long?> = _sleepAt.asStateFlow()
    private val _sleepAtEnd = MutableStateFlow(false)
    val sleepAtEnd: StateFlow<Boolean> = _sleepAtEnd.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _segments = MutableStateFlow<List<Segment>>(emptyList())
    val segments: StateFlow<List<Segment>> = _segments.asStateFlow()
    private val _skipped = MutableStateFlow<Segment?>(null)
    val skipped: StateFlow<Segment?> = _skipped.asStateFlow()
    private val _surfacePlayer = MutableStateFlow<Player?>(null)
    /** The player to draw video from: the service's own, in-process, so frames never cross a binder. */
    val surfacePlayer: StateFlow<Player?> = _surfacePlayer.asStateFlow()

    val player: Player? get() = controller

    /** The connection being made, so taps before it lands queue on it rather than each opening another (never released). */
    private var connecting: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    fun connect() {
        if (controller != null || connecting != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        connecting = future
        future.addListener({
            if (connecting === future) connecting = null
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) { pending.clear(); return@addListener }
            controller = c
            c.addListener(listener)
            applyVideoVisibility(c)
            syncAll(c)
            pending.forEach { it(c) }
            pending.clear()
        }, ContextCompat.getMainExecutor(context))
        serviceJob?.cancel()
        serviceJob = scope.launch {
            PlaybackService.instance.collectLatest { service ->
                _surfacePlayer.value = service?.exoPlayer
                service ?: return@collectLatest
                launch { service.queue.context.collect { _queueTitle.value = it.title } }
                launch { service.queue.audioOnly.collect { _audioOnly.value = it } }
                launch { service.queue.heightOverride.collect { _heightOverride.value = it } }
                launch { service.sleepAt.collect { _sleepAt.value = it } }
                launch { service.sleepAtEnd.collect { _sleepAtEnd.value = it } }
                launch { service.lastError.collect { _error.value = it } }
                launch { service.segments.collect { _segments.value = it } }
                launch { service.skipped.collect { _skipped.value = it } }
            }
        }
    }

    fun release() {
        connecting?.let { MediaController.releaseFuture(it) }
        connecting = null
        serviceJob?.cancel()
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }

    fun dispose() {
        release()
        scope.cancel()
    }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let(action) ?: run {
            pending += action
            connect()
        }
    }

    /** Runs [action] against the playback service, starting it first if needed. */
    private fun withService(action: (PlaybackService) -> Unit) {
        PlaybackService.instance.value?.let { return action(it) }
        withController { }
        scope.launch { action(PlaybackService.instance.filterNotNull().first()) }
    }

    // ---- state sync ----------------------------------------------------------------------

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) syncQueue(player)
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) dropWayBack()
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED)) syncCurrent(player)
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) syncPlayback(player)
            if (events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) _repeat.value = player.repeatMode
            if (events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) _shuffle.value = player.shuffleModeEnabled
            if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) _speed.value = player.playbackParameters.speed
            if (events.contains(Player.EVENT_VIDEO_SIZE_CHANGED)) _videoSize.value = player.videoSize
            if (events.contains(Player.EVENT_TRACKS_CHANGED)) _audioTracks.value = audioOptions(player.currentTracks)
        }
    }

    private fun syncPlayback(player: Player) {
        _isPlaying.value = player.isPlaying
        _playWhenReady.value = player.playWhenReady
        _buffering.value = player.playbackState == Player.STATE_BUFFERING
        _ended.value = player.playbackState == Player.STATE_ENDED
        _duration.value = player.duration
        _isLive.value = player.isCurrentMediaItemLive
        _watching.value = player.isUnderWay && MediaItems.hasPicture(player.currentMediaItem)
    }

    private fun syncAll(player: Player) {
        syncQueue(player)
        syncCurrent(player)
        syncPlayback(player)
        _repeat.value = player.repeatMode
        _shuffle.value = player.shuffleModeEnabled
        _speed.value = player.playbackParameters.speed
        _videoSize.value = player.videoSize
        _audioTracks.value = audioOptions(player.currentTracks)
    }

    private fun syncCurrent(player: Player) {
        _current.value = MediaItems.video(player.currentMediaItem)
        _currentIndex.value = player.currentMediaItemIndex
        _duration.value = player.duration
        _hasNext.value = player.hasNextMediaItem()
        _hasPrevious.value = player.hasPreviousMediaItem()
        _isLive.value = player.isCurrentMediaItemLive
        _watching.value = player.isUnderWay && MediaItems.hasPicture(player.currentMediaItem)
    }

    /** The queue in play order. */
    private fun syncQueue(player: Player) {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) {
            _queue.value = emptyList()
            return
        }
        val order = ArrayList<Int>(timeline.windowCount)
        var index = timeline.getFirstWindowIndex(player.shuffleModeEnabled)
        while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order += index
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        val window = Timeline.Window()
        _queue.value = order.mapNotNull { i -> MediaItems.video(timeline.getWindow(i, window).mediaItem)?.let { QueueEntry(i, it) } }
        _hasNext.value = player.hasNextMediaItem()
        _hasPrevious.value = player.hasPreviousMediaItem()
    }

    // ---- reading position ---------------------------------------------------------------

    private var previewPosition = 0L

    fun position(): Long = controller?.currentPosition ?: previewPosition

    private var previewBehind = 0L

    /** How far a live stream is behind its edge. */
    fun behindLive(): Long {
        val c = controller ?: return previewBehind
        if (c.currentTimeline.isEmpty) return 0L
        val edge = c.currentTimeline.getWindow(c.currentMediaItemIndex, Timeline.Window()).defaultPositionMs
        return if (edge == C.TIME_UNSET) 0L else (edge - c.currentPosition).coerceAtLeast(0L)
    }

    fun bufferedPosition(): Long = controller?.bufferedPosition ?: previewPosition

    /** Puts the UI-facing state into a given shape without a player, for screenshot tests. */
    @VisibleForTesting
    internal fun preview(
        queue: List<Video>, index: Int, playing: Boolean, positionMs: Long, title: String? = null,
        audioTracks: List<AudioTrackOption> = emptyList(), state: PreviewState = PreviewState(),
    ) {
        _queue.value = queue.mapIndexed { i, v -> QueueEntry(i, v) }
        _current.value = queue.getOrNull(index)
        _currentIndex.value = index
        _hasNext.value = index < queue.lastIndex
        _hasPrevious.value = index > 0
        _isPlaying.value = playing
        _playWhenReady.value = playing
        _watching.value = playing
        _duration.value = (queue.getOrNull(index)?.durationSec ?: 0) * 1000L
        _queueTitle.value = title
        _audioTracks.value = audioTracks
        previewPosition = positionMs
        _isLive.value = state.behindLiveMs != null
        previewBehind = state.behindLiveMs ?: 0L
        _buffering.value = state.buffering
        _audioOnly.value = state.audioOnly
    }

    // ---- actions -------------------------------------------------------------------------

    fun play(videos: List<Video>, startIndex: Int = 0, context: QueueContext = QueueContext(), shuffle: Boolean = false) =
        withService { it.queue.play(videos, startIndex, context, shuffle = shuffle) }

    fun playVideo(video: Video, context: QueueContext = QueueContext(), positionMs: Long? = null) =
        withService { it.queue.playVideo(video, context, positionMs) }

    /** Starts resolving [video]'s stream at the quality it will play at, so a play that follows soon starts warm. */
    fun warm(video: Video) = withService { s -> prefetch(video, s.queue.height(), graph.network.metered.value) }

    /** Fetches what a tap on [video] needs first: Auto's HLS manifest, or the fixed-height streams. */
    private fun prefetch(video: Video, height: Int?, metered: Boolean) {
        val queue = PlaybackService.instance.value?.queue
        val ladder = queue?.adaptive(video) ?: (height != null && graph.settings.isAuto(metered))
        if (ladder) graph.scope.launch(Dispatchers.IO) { runCatching { graph.yt.adaptiveManifest(video.id) } }
        else graph.resolver.prefetch(StreamRequest(video.id, graph.settings.streamQuality(metered), height))
    }

    private fun Video.isRecorded() = !isLive && !isUpcoming && id.isNotBlank()

    /** The page a tap asks for along with the stream; for a Short, both. */
    private fun warmPage(video: Video) {
        if (!video.isRecorded()) return
        graph.scope.launch(Dispatchers.IO) {
            if (!video.isShort) runCatching { graph.yt.watch(video.id, origin = video) }
            else { runCatching { graph.yt.adaptiveManifest(video.id) }; runCatching { graph.yt.shortInfo(video.id) } }
        }
    }

    private var lastQuietWarm = 0L

    private fun mayWarmQuietly(): Boolean {
        if (!graph.settings.current.prefetching || !graph.connection.steady) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastQuietWarm < if (graph.connection.roomy) ROOMY_WARM_INTERVAL_MS else QUIET_WARM_INTERVAL_MS) return false
        if (PlaybackService.instance.value?.exoPlayer?.needsBandwidth() == true) return false
        lastQuietWarm = now
        return true
    }

    /**
     * Resolves [video] ahead of a tap. [pressed] is a finger on the card: always. Otherwise only
     * unmetered, with prefetching on, at most every few seconds, and never while the playing
     * video is still filling its buffer.
     */
    fun warmAhead(video: Video, pressed: Boolean) {
        if (pressed) warmPage(video)
        if (video.isShort || !video.isRecorded()) return
        val metered = graph.network.metered.value
        if (!pressed) {
            if (metered || !mayWarmQuietly()) return
            if (graph.connection.roomy) warmPage(video)
        }
        // Held or tapped on mobile data, only the few kilobytes before any picture.
        val queue = PlaybackService.instance.value?.queue
        val room = pressed || graph.connection.roomy
        val full = !metered && graph.settings.current.prefetching
        if (room && queue?.ready(video, full) == true) return
        val height = queue?.height() ?: if (_audioOnly.value) null else graph.settings.videoHeight(metered)
        prefetch(video, height, metered)
    }

    fun playNext(videos: List<Video>) = withService { it.queue.playNext(videos) }
    fun addToQueue(videos: List<Video>) = withService { it.queue.addToQueue(videos) }
    fun replaceQueuedMixed(mixedId: String, resolved: Video) = withService { it.queue.replaceMixedItem(mixedId, resolved) }

    fun togglePlay() = withController { c ->
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
        if (c.playWhenReady) c.pause() else c.play()
    }

    fun pause() = controller?.pause()
    fun play() = withController { it.play() }

    fun next() = withController { it.seekToNextMediaItem() }

    /** Restarts the video past its first seconds, otherwise goes back one. A live stream has no start to go back to. */
    fun previous() = withController { c ->
        val live = c.isCurrentMediaItemLive
        when {
            c.hasPreviousMediaItem() && (live || c.currentPosition <= 4_000) -> c.seekToPreviousMediaItem()
            live -> c.seekToDefaultPosition()
            else -> seekTo(0)
        }
    }

    fun seekTo(positionMs: Long) {
        offerWayBack(positionMs)
        withController { it.seekTo(positionMs) }
    }

    private val _leftAt = MutableStateFlow<Long?>(null)
    /** Where the video was before a long seek, for a few seconds after it. */
    val leftAt: StateFlow<Long?> = _leftAt.asStateFlow()
    private var leftJob: Job? = null

    private fun offerWayBack(toMs: Long) {
        val from = position()
        if (_isLive.value || !worthGoingBack(from, toMs, _duration.value)) return
        leftJob?.cancel()
        _leftAt.value = from
        leftJob = scope.launch {
            delay(WAY_BACK_MS)
            _leftAt.value = null
        }
    }

    private fun dropWayBack() {
        leftJob?.cancel()
        _leftAt.value = null
    }

    fun goBack() {
        val to = _leftAt.value ?: return
        dropWayBack()
        withController { it.seekTo(to) }
    }

    fun seekBy(deltaMs: Long) = withController { c ->
        val duration = c.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + deltaMs).coerceIn(0, duration))
    }
    fun seekToLiveEdge() = withController { it.seekToDefaultPosition() }

    fun skipToIndex(index: Int) = withController { c ->
        c.seekToDefaultPosition(index)
        c.play()
    }

    fun moveItem(from: Int, to: Int) = withController { it.moveMediaItem(from, to) }
    fun removeItem(index: Int) = withController { it.removeMediaItem(index) }

    fun clearUpNext() = withController { c ->
        if (c.mediaItemCount > c.currentMediaItemIndex + 1) c.removeMediaItems(c.currentMediaItemIndex + 1, c.mediaItemCount)
    }

    /** Stops and empties the queue: closing the mini player. */
    fun stop() {
        stopRequests++
        withController { c ->
            c.stop()
            c.clearMediaItems()
        }
    }

    /** How many times [stop] was asked for: what a screenshot test, which has no player, can check. */
    @VisibleForTesting
    internal var stopRequests = 0
        private set

    fun toggleLoop() = withController { c ->
        c.repeatMode = if (c.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
    }

    fun toggleShuffle() = withController { c ->
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }

    fun onWatchMetadata(page: app.oriel.core.model.WatchPage) = withService { it.queue.onWatchMetadata(page) }

    /** [remember] keeps it for the videos after this one and the next launch; a held speed isn't. */
    /** A live stream keeps its own speed, whatever was still setting another as it came on. */
    fun setSpeed(speed: Float, remember: Boolean = true) {
        if (_isLive.value && speed != 1f) return
        if (remember && graph.settings.current.defaultSpeed != speed) graph.settings.update { it.copy(defaultSpeed = speed) }
        // Ahead of the player's own word, so what's drawn never trails the finger.
        _speed.value = speed
        withController { it.playbackParameters = PlaybackParameters(speed) }
    }
    fun setAudioOnly(enabled: Boolean) = withService { it.queue.setAudioOnly(enabled) }
    fun setHeight(height: Int?) = withService { it.queue.setHeight(height) }
    fun currentHeight(): Int? {
        val service = PlaybackService.instance.value ?: return null
        val top = service.queue.streamHeight()
        val item = service.exoPlayer.currentMediaItem ?: return top
        if (MediaItems.kind(item) != MediaItems.KIND_AV) return top
        val showing = videoSize.value.height
        val quality = graph.settings.streamQuality(graph.network.metered.value)
        val original = graph.resolver.cached(StreamRequest(item.mediaId, quality, top))
        return if (showing > 0 && original?.video?.height != showing) showing else top
    }

    /** Fall back to the rendered dimensions when no matching stream details are cached. */
    fun currentAdaptive(): Boolean {
        val player = PlaybackService.instance.value?.exoPlayer ?: return false
        return when (MediaItems.kind(player.currentMediaItem)) {
            MediaItems.KIND_ABR -> true
            MediaItems.KIND_AV -> {
                val id = player.currentMediaItem?.mediaId ?: return false
                val stream = graph.resolver.cached(StreamRequest(id, graph.settings.streamQuality(graph.network.metered.value), currentHeight()))
                stream?.video?.height != videoSize.value.height || videoSize.value.width < videoSize.value.height
            }
            else -> false
        }
    }
    fun undoSkip() = withService { it.undoSkip() }
    fun retry() = withService { it.retry() }

    private var videoVisible = true

    /** Whether video frames are wanted at all. Only a preference: it never starts the service. */
    fun setVideoVisible(visible: Boolean) {
        videoVisible = visible
        controller?.let(::applyVideoVisibility)
    }

    private fun applyVideoVisibility(c: MediaController) {
        val disabled = C.TRACK_TYPE_VIDEO in c.trackSelectionParameters.disabledTrackTypes
        if (disabled == !videoVisible) return
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !videoVisible).build()
    }

    /**
     * Plays [option]'s sound from here on, in place: a track selection, so the position and
     * play state carry on. The videos after this one start the same way this session.
     */
    fun selectAudioTrack(option: AudioTrackOption) {
        graph.sessionAudio = if (option.isOriginal || option.language == null) {
            AudioPreference(preferOriginal = true)
        } else {
            AudioPreference(preferOriginal = graph.settings.current.preferOriginalAudio, language = option.language)
        }
        withController { c ->
            // The first of the group's renditions: the codec AudioRenditionOrder put first for Sound quality.
            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(option.group, 0)).build()
        }
    }

    fun setSleepTimer(minutes: Int) = withService { it.setSleepTimer(minutes) }
    fun sleepAtEndOfVideo() = withService { it.sleepAtEndOfVideo() }
    fun cancelSleepTimer() = withService { it.cancelSleepTimer() }

    fun currentMediaItem(): MediaItem? = controller?.currentMediaItem
}

/** Playing, or about to once more has loaded: not paused, ended, failed, or silenced by another app. */
internal val Player.isUnderWay: Boolean
    get() = playWhenReady && playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
        (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)

/** [tracks]' sound tracks a menu can offer: one per language (Media3 groups each language's codecs). */
internal fun audioOptions(tracks: Tracks): List<AudioTrackOption> =
    tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }.mapIndexed { i, g ->
        val format = g.getTrackFormat(0)
        AudioTrackOption(
            name = format.label?.takeUnless { it.isBlank() }
                ?: format.language?.let { java.util.Locale.forLanguageTag(it).displayName }?.takeUnless { it.isBlank() }
                ?: "Track ${i + 1}",
            language = format.language,
            isOriginal = format.roleFlags and C.ROLE_FLAG_MAIN != 0,
            selected = g.isSelected,
            group = g.mediaTrackGroup,
        )
    }
