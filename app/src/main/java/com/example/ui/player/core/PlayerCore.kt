package com.example.ui.player.core

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.example.model.AudioTrackOption
import com.example.ui.player.audio.AudioEnhancementEngine

/**
 * Low-level ExoPlayer / Media3 core manager.
 * Manages player instance creation, renderers factory, audio enhancements sink,
 * load control, and audio/video track selection.
 */
class PlayerCore(
    private val context: Context,
    private val listener: Player.Listener
) {
    private val TAG = "PlayerCore"

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    var player: ExoPlayer? = null
        private set

    init {
        runOnMain {
            initializePlayer()
        }
    }

    private fun initializePlayer() {
        if (player != null) return
        val appContext = context.applicationContext
        val loadControl = SmartAdaptiveLoadControl.create(appContext)
        val bandwidthMeter = AdaptiveBandwidthManager.getBandwidthMeter(appContext)

        val trackSelectionFactory = androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(
            /* minDurationForQualityIncreaseMs = */ 2000,
            /* maxDurationForQualityDecreaseMs = */ 800,
            /* minDurationToRetainAfterDiscardMs = */ 2000,
            /* bandwidthFraction = */ 0.75f
        )
        val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(appContext, trackSelectionFactory).apply {
            parameters = buildUponParameters()
                .setForceHighestSupportedBitrate(false)
                .setMaxVideoSize(3840, 2160)
                .setAllowMultipleAdaptiveSelections(true)
                .build()
        }

        val audioEnhancementProcessor = AudioEnhancementEngine.getAudioProcessor()
        val isEmulator = Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.startsWith("unknown") ||
            Build.MODEL.contains("google_sdk") ||
            Build.MODEL.contains("Emulator") ||
            Build.MODEL.contains("Android SDK built for x86") ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu") ||
            Build.PRODUCT.contains("sdk")

        val customMediaCodecSelector = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
            val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
            if (isEmulator) {
                // In emulator environments, virtual hardware codecs (e.g. goldfish) often lack required system resources
                // and trigger CCodec "Failed to query component interface for required system resources: 6" warnings.
                // Prioritize and isolate standard software decoders (c2.android.*, OMX.google.*) which execute reliably.
                val swDecoders = decoders.filter {
                    it.softwareOnly || it.name.startsWith("c2.android.") || it.name.startsWith("OMX.google.")
                }
                if (swDecoders.isNotEmpty()) {
                    swDecoders
                } else {
                    decoders.sortedWith(
                        compareByDescending<MediaCodecInfo> {
                            it.softwareOnly || it.name.startsWith("c2.android.") || it.name.startsWith("OMX.google.")
                        }.thenBy { it.name.contains("goldfish", ignoreCase = true) }
                    )
                }
            } else {
                decoders
            }
        }

        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink? {
                return try {
                    DefaultAudioSink.Builder(context)
                        .setAudioProcessors(
                            arrayOf(
                                audioEnhancementProcessor,
                                com.example.subtitle.LiveAudioTap.processorInstance
                            )
                        )
                        .setEnableFloatOutput(false)
                        .setEnableAudioTrackPlaybackParams(true)
                        .build()
                } catch (e: Throwable) {
                    Log.w(TAG, "AudioSink build fallback: ${e.message}")
                    null
                }
            }
        }.apply {
            setEnableDecoderFallback(true)
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            setMediaCodecSelector(customMediaCodecSelector)
        }

        val exo = ExoPlayer.Builder(appContext)
            .setRenderersFactory(renderersFactory)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .build()

        exo.playWhenReady = true
        try {
            exo.skipSilenceEnabled = com.example.util.PlaybackPreferences.getInstance(appContext).skipSilenceEnabled.value
        } catch (_: Throwable) {}
        exo.addListener(listener)
        player = exo
    }

    fun ensurePlayerOnMain(): ExoPlayer {
        if (player == null) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                initializePlayer()
            } else {
                val latch = java.util.concurrent.CountDownLatch(1)
                mainHandler.post {
                    try {
                        initializePlayer()
                    } finally {
                        latch.countDown()
                    }
                }
                try {
                    latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: InterruptedException) {}
            }
        }
        return player!!
    }

    fun play() {
        runOnMain {
            player?.playWhenReady = true
            player?.play()
        }
    }

    fun pause() {
        runOnMain {
            player?.playWhenReady = false
            player?.pause()
        }
    }

    fun seekTo(positionMs: Long) {
        runOnMain {
            player?.seekTo(positionMs)
        }
    }

    fun setScrubSeekMode(active: Boolean) {
        runOnMain {
            player?.setSeekParameters(
                if (active) SeekParameters.CLOSEST_SYNC else SeekParameters.DEFAULT
            )
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        runOnMain {
            player?.playbackParameters = PlaybackParameters(speed)
        }
    }

    fun setRepeatMode(repeatMode: Int) {
        runOnMain {
            player?.repeatMode = repeatMode
        }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        runOnMain {
            player?.skipSilenceEnabled = enabled
        }
    }

    fun parseAudioTracks(tracks: Tracks): List<AudioTrackOption> {
        val list = mutableListOf<AudioTrackOption>()
        var groupIdx = 0
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    val rawLang = format.language ?: ""
                    val displayLang = when (rawLang.lowercase()) {
                        "jpn", "ja", "japanese" -> "Japanese (日本語)"
                        "eng", "en", "english" -> "English"
                        "hin", "hi", "hindi" -> "Hindi (हिंदी)"
                        "spa", "es", "spanish" -> "Spanish (Español)"
                        "fre", "fra", "fr", "french" -> "French (Français)"
                        "ger", "deu", "de", "german" -> "German (Deutsch)"
                        "chi", "zho", "zh", "chinese" -> "Chinese (中文)"
                        "kor", "ko", "korean" -> "Korean (한국어)"
                        "por", "pt", "portuguese" -> "Portuguese"
                        "rus", "ru", "russian" -> "Russian"
                        "" -> "Track ${list.size + 1}"
                        else -> rawLang.replaceFirstChar { it.uppercase() }
                    }
                    val label = if (!format.label.isNullOrBlank()) {
                        "${format.label} ($displayLang)"
                    } else {
                        displayLang
                    }
                    val channels = if (format.channelCount > 0) {
                        if (format.channelCount == 2) "Stereo"
                        else if (format.channelCount == 6) "5.1 Surround"
                        else "${format.channelCount} Ch"
                    } else ""

                    val isSelected = group.isTrackSelected(i)
                    list.add(
                        AudioTrackOption(
                            groupIndex = groupIdx,
                            trackIndex = i,
                            label = label,
                            languageCode = rawLang,
                            displayLanguage = displayLang,
                            isSelected = isSelected,
                            channelInfo = channels,
                            trackGroup = group
                        )
                    )
                }
            }
            groupIdx++
        }
        return list
    }

    fun selectAudioTrack(option: AudioTrackOption) {
        runOnMain {
            val exo = player ?: return@runOnMain
            val tracks = exo.currentTracks
            var currentGroupIdx = 0
            for (group in tracks.groups) {
                if (currentGroupIdx == option.groupIndex && group.type == C.TRACK_TYPE_AUDIO) {
                    val override = androidx.media3.common.TrackSelectionOverride(
                        group.mediaTrackGroup,
                        listOf(option.trackIndex)
                    )
                    val paramsBuilder = exo.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .addOverride(override)
                    if (option.languageCode.isNotBlank()) {
                        paramsBuilder.setPreferredAudioLanguage(option.languageCode)
                    }
                    exo.trackSelectionParameters = paramsBuilder.build()
                    break
                }
                currentGroupIdx++
            }
        }
    }

    fun setPreferredAudioLanguage(languageCode: String) {
        runOnMain {
            val exo = player ?: return@runOnMain
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .setPreferredAudioLanguage(languageCode)
                .build()
        }
    }

    fun findOriginalAudioTrack(options: List<AudioTrackOption>): AudioTrackOption? {
        if (options.size <= 1) return null
        return options.firstOrNull { opt ->
            val fmt = opt.trackGroup?.getTrackFormat(opt.trackIndex)
            val isDubRole = fmt != null && (fmt.roleFlags and C.ROLE_FLAG_DUB) != 0
            val lbl = opt.label.lowercase()
            !isDubRole && !lbl.contains("dubbed") && !lbl.contains("auto-dub")
        }
    }

    fun resetPlayback() {
        runOnMain {
            try {
                com.example.subtitle.LiveSubtitleEngine.clearCurrentCue()
                player?.playWhenReady = false
                player?.pause()
                player?.stop()
                player?.clearMediaItems()
            } catch (e: Exception) {
                Log.w(TAG, "Error resetting ExoPlayer playback: ${e.message}")
            }
        }
    }

    fun release() {
        runOnMain {
            try {
                com.example.subtitle.LiveSubtitleEngine.release()
                player?.playWhenReady = false
                player?.stop()
                player?.clearMediaItems()
                player?.removeListener(listener)
                player?.release()
                player = null
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing ExoPlayer: ${e.message}")
            }
        }
    }
}
