package com.example.ui.player

import android.content.Context
import androidx.media3.common.PlaybackParameters
import app.oriel.core.model.Video
import app.oriel.sources.ExternalStreams
import com.example.model.CaptionOption
import com.example.model.PlayableStreamOption
import com.example.model.StreamData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridge connecting legacy v1 UnifiedPlaybackResolver to Oriel's liquid-glass player.
 */
object GlobalPlayerManager {
    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    @Volatile var onOpenExternalVideo: ((Video) -> Unit)? = null
    @Volatile var onPause: (() -> Unit)? = null
    @Volatile var positionProvider: (() -> Long)? = null

    class PlayerHandle {
        var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
        fun setPlaybackSpeed(speed: Float) {
            playbackParameters = PlaybackParameters(speed)
        }
    }

    private val handle = PlayerHandle()

    fun getExoPlayer(context: Context): PlayerHandle {
        positionProvider?.let { _currentPositionMs.value = it().coerceAtLeast(0L) }
        return handle
    }

    fun pause() {
        onPause?.invoke()
    }

    fun prepareAndPlay(
        context: Context,
        streamData: StreamData,
        streamOption: PlayableStreamOption,
        hlsUrl: String? = null,
        captionOption: CaptionOption? = null,
        initialPos: Long = 0L,
    ) {
        val url = hlsUrl?.takeIf { it.isNotBlank() } ?: streamOption.videoUrl.orEmpty()
        val headers = streamOption.headers.ifEmpty { streamData.headers }
        val video = ExternalStreams.register(
            url = url,
            title = streamData.title.ifBlank { "Stream" },
            sourceName = "${streamData.providerId ?: streamOption.sourceName} · ${streamOption.qualityLabel}",
            isHls = hlsUrl != null || ExternalStreams.looksLikeHls(url),
            headers = headers,
            thumbnail = streamData.thumbnailUrl,
        )
        _currentPositionMs.value = initialPos
        onOpenExternalVideo?.invoke(video)
    }
}
