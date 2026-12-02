package com.example.ui.player

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import com.example.model.AudioTrackOption
import com.example.model.CaptionOption
import com.example.model.PlayableStreamOption
import com.example.model.StreamData
import com.example.ui.player.session.PlaybackSession
import com.example.util.SubtitleCue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GlobalPlayerManager: Public facade for video playback across Butterfly.
 * Delegated to [PlaybackSession] for modular architecture and separation of concerns
 * (UI State -> PlaybackSession -> PlayerCore / Media3).
 */
object GlobalPlayerManager {

    enum class SubtitleMode {
        OFF,
        BILIBILI_ORIGINAL,
        BILIBILI_TRANSLATED,
        EXTERNAL_PROVIDER,
        AI_LIVE_CAPTIONS
    }

    private var sessionInstance: PlaybackSession? = null

    private fun getOrCreateSession(context: Context? = null): PlaybackSession {
        var s = sessionInstance
        if (s == null) {
            synchronized(this) {
                s = sessionInstance
                if (s == null) {
                    val ctx = context?.applicationContext ?: try {
                        com.example.MainApplication.appContext
                    } catch (_: Throwable) {
                        null
                    }
                    if (ctx != null) {
                        s = PlaybackSession(ctx)
                        sessionInstance = s
                    }
                }
            }
        }
        return s ?: throw IllegalStateException("GlobalPlayerManager requires Application Context")
    }

    val activeStreamData: StateFlow<StreamData?>
        get() = getOrCreateSession().activeStreamData

    val currentPositionMs: StateFlow<Long>
        get() = getOrCreateSession().currentPositionMs

    val durationMs: StateFlow<Long>
        get() = getOrCreateSession().durationMs

    val bufferedPositionMs: StateFlow<Long>
        get() = getOrCreateSession().bufferedPositionMs

    val progressFraction: StateFlow<Float>
        get() = getOrCreateSession().progressFraction

    val bufferedFraction: StateFlow<Float>
        get() = getOrCreateSession().bufferedFraction

    val isPlaying: StateFlow<Boolean>
        get() = getOrCreateSession().isPlaying

    val isBuffering: StateFlow<Boolean>
        get() = getOrCreateSession().isBuffering

    val playerError: StateFlow<String?>
        get() = getOrCreateSession().playerError

    val firstFrameRendered: StateFlow<Boolean>
        get() = getOrCreateSession().firstFrameRendered

    val audioTracks: StateFlow<List<AudioTrackOption>>
        get() = getOrCreateSession().audioTracks

    val subtitleMode: StateFlow<SubtitleMode>
        get() = getOrCreateSession().subtitleMode

    val bilibiliSubtitleTracks: StateFlow<List<CaptionOption>>
        get() = getOrCreateSession().bilibiliSubtitleTracks

    val selectedSubtitleTrack: StateFlow<CaptionOption?>
        get() = getOrCreateSession().selectedSubtitleTrack

    val bilibiliCues: StateFlow<List<SubtitleCue>>
        get() = getOrCreateSession().bilibiliCues

    val targetCaptionLanguage: StateFlow<String>
        get() = getOrCreateSession().targetCaptionLanguage

    val currentActiveSubtitleText: StateFlow<String>
        get() = getOrCreateSession().currentActiveSubtitleText

    val currentActiveTranslatedText: StateFlow<String>
        get() = getOrCreateSession().currentActiveTranslatedText

    val isLoopEnabled: StateFlow<Boolean>
        get() = getOrCreateSession().isLoopEnabled

    val loopStartMs: StateFlow<Long?>
        get() = getOrCreateSession().loopStartMs

    val loopEndMs: StateFlow<Long?>
        get() = getOrCreateSession().loopEndMs

    val loopCountTarget: StateFlow<Int>
        get() = getOrCreateSession().loopCountTarget

    val loopCountRemaining: StateFlow<Int>
        get() = getOrCreateSession().loopCountRemaining

    val videoAspectRatio: StateFlow<Float>
        get() = getOrCreateSession().videoAspectRatio

    val areControlsVisible: StateFlow<Boolean>
        get() = getOrCreateSession().areControlsVisible

    val playbackEnded: StateFlow<Boolean>
        get() = getOrCreateSession().playbackEnded

    val playbackSpeed: StateFlow<Float>
        get() = getOrCreateSession().playbackSpeed

    val playbackQueue: StateFlow<List<com.example.model.VideoItem>>
        get() = getOrCreateSession().playbackQueue

    val currentQueueIndex: StateFlow<Int>
        get() = getOrCreateSession().currentQueueIndex

    val hasNextItem: StateFlow<Boolean>
        get() = getOrCreateSession().hasNextItem

    val hasPreviousItem: StateFlow<Boolean>
        get() = getOrCreateSession().hasPreviousItem

    fun addToQueue(video: com.example.model.VideoItem) {
        getOrCreateSession().addToQueue(video)
    }

    fun addPlaylistToQueue(videos: List<com.example.model.VideoItem>) {
        getOrCreateSession().addPlaylistToQueue(videos)
    }

    fun playNextInQueue(video: com.example.model.VideoItem) {
        getOrCreateSession().playNextInQueue(video)
    }

    fun removeFromQueue(index: Int) {
        getOrCreateSession().removeFromQueue(index)
    }

    fun removeFromQueue(video: com.example.model.VideoItem) {
        getOrCreateSession().removeFromQueue(video)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        getOrCreateSession().moveQueueItem(fromIndex, toIndex)
    }

    fun clearQueue() {
        getOrCreateSession().clearQueue()
    }

    fun skipToQueueIndex(index: Int) {
        getOrCreateSession().skipToQueueIndex(index)
    }

    fun skipToNext(): Boolean {
        return getOrCreateSession().skipToNext()
    }

    fun skipToPrevious(): Boolean {
        return getOrCreateSession().skipToPrevious()
    }

    fun getExoPlayer(context: Context): ExoPlayer {
        return getOrCreateSession(context).getExoPlayer()
    }

    fun prepareAndPlay(
        context: Context,
        streamData: StreamData?,
        streamOption: PlayableStreamOption?,
        captionOption: CaptionOption? = null,
        initialPos: Long = 0L,
        hlsUrl: String? = null
    ) {
        val session = getOrCreateSession(context)
        session.prepareAndPlay(context, streamData, streamOption, captionOption, initialPos, hlsUrl)
    }

    fun loadAndPlayStream(
        context: Context,
        streamData: StreamData?,
        streamOption: PlayableStreamOption?,
        captionOption: CaptionOption? = null,
        initialPos: Long = 0L,
        hlsUrl: String? = null
    ) {
        prepareAndPlay(context, streamData, streamOption, captionOption, initialPos, hlsUrl)
    }

    fun togglePlayPause() {
        sessionInstance?.togglePlayPause()
    }

    fun play() {
        sessionInstance?.play()
    }

    fun pause() {
        sessionInstance?.pause()
    }

    fun seekTo(positionMs: Long) {
        sessionInstance?.seekTo(positionMs)
    }

    fun seekScrubbing(positionMs: Long) {
        sessionInstance?.seekScrubbing(positionMs)
    }

    fun finishScrubSeek(positionMs: Long) {
        sessionInstance?.finishScrubSeek(positionMs)
    }

    fun seedDurationIfUnknown(durationMs: Long) {
        sessionInstance?.seedDurationIfUnknown(durationMs)
    }

    fun seekForward(deltaMs: Long = 10000L) {
        sessionInstance?.seekForward(deltaMs)
    }

    fun seekBackward(deltaMs: Long = 10000L) {
        sessionInstance?.seekBackward(deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        sessionInstance?.setPlaybackSpeed(speed)
    }

    fun setLoopVideo(enabled: Boolean, context: Context? = null) {
        sessionInstance?.setLoopVideo(enabled, context)
    }

    fun setLoopCountTarget(count: Int) {
        getOrCreateSession().setLoopCountTarget(count)
    }

    fun setAbLoopStart(posMs: Long = currentPositionMs.value) {
        getOrCreateSession().setAbLoopStart(posMs)
    }

    fun setAbLoopEnd(posMs: Long = currentPositionMs.value) {
        getOrCreateSession().setAbLoopEnd(posMs)
    }

    fun clearAbLoop() {
        sessionInstance?.clearAbLoop()
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        sessionInstance?.setSkipSilenceEnabled(enabled)
    }

    fun setSubtitleMode(mode: SubtitleMode, context: Context? = null) {
        sessionInstance?.setSubtitleMode(mode)
    }

    fun setTargetCaptionLanguage(langCode: String) {
        sessionInstance?.setTargetCaptionLanguage(langCode)
    }

    fun selectBilibiliSubtitleTrack(option: CaptionOption?) {
        sessionInstance?.selectBilibiliSubtitleTrack(option)
    }

    fun selectCaptionOption(option: CaptionOption?, context: Context? = null) {
        sessionInstance?.selectCaptionOption(context, option)
    }

    fun isSubtitleExplicitlyClosed(): Boolean = sessionInstance?.userExplicitlyClosedSubtitles ?: false

    fun setSubtitleExplicitlyClosed(closed: Boolean) {
        sessionInstance?.userExplicitlyClosedSubtitles = closed
    }

    fun selectAudioTrack(option: AudioTrackOption) {
        sessionInstance?.selectAudioTrack(option)
    }

    fun setPreferredAudioLanguage(languageCode: String) {
        sessionInstance?.setPreferredAudioLanguage(languageCode)
    }

    fun scheduleControlsAutoHide(delayMs: Long = 2700L) {
        sessionInstance?.scheduleControlsAutoHide(delayMs)
    }

    fun setControlsVisibility(visible: Boolean) {
        sessionInstance?.setControlsVisibility(visible)
    }

    fun showControls(autoHideDelayMs: Long = 2700L) {
        sessionInstance?.showControls(autoHideDelayMs)
    }

    fun hideControls() {
        sessionInstance?.hideControls()
    }

    fun toggleControlsVisibility(autoHideDelayMs: Long = 2700L) {
        sessionInstance?.toggleControlsVisibility(autoHideDelayMs)
    }

    fun clearPlaybackEnded() {
        sessionInstance?.clearPlaybackEnded()
    }

    fun notifyFirstFrameRendered() {
        sessionInstance?.notifyFirstFrameRendered()
    }

    fun resetFirstFrameState() {
        sessionInstance?.resetFirstFrameState()
    }

    fun setPlaybackFailedListener(listener: ((Int?) -> Unit)?) {
        sessionInstance?.setPlaybackFailedListener(listener)
    }

    fun hasLoadedMedia(): Boolean = sessionInstance?.hasLoadedMedia() ?: false

    fun isStreamFailed(url: String?): Boolean = sessionInstance?.isStreamFailed(url) ?: false

    fun stopAndClear() {
        sessionInstance?.stopAndClear()
    }

    fun releasePlayer() {
        sessionInstance?.releasePlayer()
    }

    var onNextVideoRequested: (() -> Unit)? = null

    fun playNext() {
        val cb = onNextVideoRequested
        if (cb != null) {
            cb.invoke()
        } else {
            seekForward(10000L)
        }
    }

    private val _isBackgroundAudioOnly = MutableStateFlow(false)
    val isBackgroundAudioOnly: StateFlow<Boolean> = _isBackgroundAudioOnly.asStateFlow()

    fun setBackgroundAudioOnly(enabled: Boolean) {
        _isBackgroundAudioOnly.value = enabled
    }

    @Volatile
    private var activeSurfaceOwner: String = "PLAYER"
    private var activeHostViewRef: java.lang.ref.WeakReference<androidx.media3.ui.PlayerView>? = null

    fun acquireSurfaceOwner(owner: String) {
        activeSurfaceOwner = owner
    }

    fun isSurfaceOwner(owner: String): Boolean = activeSurfaceOwner == owner

    fun attachHostView(
        owner: String,
        playerView: androidx.media3.ui.PlayerView,
        exoPlayer: ExoPlayer
    ) {
        if (activeSurfaceOwner != owner) return
        val prevView = activeHostViewRef?.get()
        if (prevView != null && prevView !== playerView && prevView.player === exoPlayer) {
            prevView.player = null
        }
        activeHostViewRef = java.lang.ref.WeakReference(playerView)
        if (playerView.player !== exoPlayer) {
            playerView.player = exoPlayer
        }
    }

    fun detachHostView(owner: String, playerView: androidx.media3.ui.PlayerView) {
        val current = activeHostViewRef?.get()
        if (current === playerView) {
            activeHostViewRef = null
        }
        if (playerView.player != null && activeSurfaceOwner == owner) {
            playerView.player = null
        }
    }
}
