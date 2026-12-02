package com.example.subtitle

import android.content.Context
import android.util.Log
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Real-Time On-Device Speech-to-Text + Offline Translation Engine:
 * Live Audio (16 kHz mono float PCM) → Silero VAD → SenseVoiceSmall int8 (sherpa-onnx)
 * → Google ML Kit On-Device Translation → StateFlow<LiveSubtitleCue>.
 *
 * 100% offline, uncensored, zero video downloads, and zero cloud rate limits.
 */
object LiveSubtitleEngine {
    private const val TAG = "LiveSubtitleEngine"
    private const val SAMPLE_RATE = 16000
    private const val VAD_WINDOW_SIZE = 512

    data class LiveSubtitleCue(
        val originalText: String = "",
        val translatedText: String = "",
        val detectedLang: String = "",
        val timestampMs: Long = System.currentTimeMillis()
    )

    enum class DisplayMode(val label: String) {
        DUAL("Dual (Original + Translated)"),
        TRANSLATED_ONLY("Translated Only"),
        ORIGINAL_ONLY("Original Only")
    }

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engineMutex = Mutex()

    // Bounded non-blocking channel for 16 kHz mono audio chunks from LiveAudioTap
    private val audioChunkChannel = Channel<FloatArray>(capacity = 96)

    @Volatile
    private var offlineRecognizer: OfflineRecognizer? = null
    @Volatile
    private var sileroVad: Vad? = null
    @Volatile
    private var initializedSourceLang: String = ""

    private val translatorsCache = ConcurrentHashMap<String, Translator>()
    private var workerJob: Job? = null
    private var autoClearJob: Job? = null

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _isEngineReady = MutableStateFlow(false)
    val isEngineReady: StateFlow<Boolean> = _isEngineReady.asStateFlow()

    private val _isTranscribing = MutableStateFlow(false)
    val isTranscribing: StateFlow<Boolean> = _isTranscribing.asStateFlow()

    // Source language hint for SenseVoice: "auto", "ja", "zh", "yue", "ko", "en"
    private val _sourceLanguage = MutableStateFlow("auto")
    val sourceLanguage: StateFlow<String> = _sourceLanguage.asStateFlow()

    // Target language for ML Kit translation: "en" (English) or "hi" (Hindi)
    private val _targetLanguage = MutableStateFlow("en")
    val targetLanguage: StateFlow<String> = _targetLanguage.asStateFlow()

    private val _displayMode = MutableStateFlow(DisplayMode.DUAL)
    val displayMode: StateFlow<DisplayMode> = _displayMode.asStateFlow()

    private val _fontSizeSp = MutableStateFlow(17f)
    val fontSizeSp: StateFlow<Float> = _fontSizeSp.asStateFlow()

    private val _bgOpacity = MutableStateFlow(0.65f)
    val bgOpacity: StateFlow<Float> = _bgOpacity.asStateFlow()

    private val _currentCue = MutableStateFlow(LiveSubtitleCue())
    val currentCue: StateFlow<LiveSubtitleCue> = _currentCue.asStateFlow()

    private val _engineStatusText = MutableStateFlow("")
    val engineStatusText: StateFlow<String> = _engineStatusText.asStateFlow()

    /**
     * Enables or disables real-time on-device AI subtitles.
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        if (enabled && !ModelManager.areAsrModelsInstalled(appContext)) {
            _engineStatusText.value = "Install AI Subtitle Models (~230 MB) in Settings first"
            _isEnabled.value = false
            return
        }

        _isEnabled.value = enabled
        if (enabled) {
            startEngine(appContext)
        } else {
            _currentCue.value = LiveSubtitleCue()
            _engineStatusText.value = ""
            drainAudioChannel()
        }
    }

    fun setSourceLanguage(context: Context, langCode: String) {
        val normalized = langCode.lowercase().trim()
        if (_sourceLanguage.value == normalized) return
        _sourceLanguage.value = normalized
        if (_isEnabled.value) {
            // Re-configure recognizer with updated source language hint
            engineScope.launch {
                reinitializeRecognizer(context.applicationContext, normalized)
            }
        }
    }

    fun setTargetLanguage(langCode: String) {
        val normalized = langCode.lowercase().trim()
        _targetLanguage.value = normalized
    }

    fun setDisplayMode(mode: DisplayMode) {
        _displayMode.value = mode
    }

    fun setFontSizeSp(sizeSp: Float) {
        _fontSizeSp.value = sizeSp.coerceIn(12f, 28f)
    }

    fun setBgOpacity(opacity: Float) {
        _bgOpacity.value = opacity.coerceIn(0.2f, 0.95f)
    }

    fun clearCurrentCue() {
        _currentCue.value = LiveSubtitleCue()
        drainAudioChannel()
        engineScope.launch {
            engineMutex.withLock {
                try {
                    sileroVad?.reset()
                } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Called non-blockingly from [LiveAudioTap] on the ExoPlayer audio thread.
     */
    fun feedPcm16kMono(samples: FloatArray) {
        if (!_isEnabled.value || samples.isEmpty()) return
        audioChunkChannel.trySend(samples)
    }

    private fun drainAudioChannel() {
        while (audioChunkChannel.tryReceive().isSuccess) {
            // discard stale buffered audio
        }
    }

    private fun startEngine(context: Context) {
        if (workerJob?.isActive == true) return
        workerJob = engineScope.launch {
            val initialized = ensureNativeModelsLoaded(context, _sourceLanguage.value)
            if (!initialized) {
                _isEnabled.value = false
                return@launch
            }

            _engineStatusText.value = "Listening to live video audio..."
            // Fixed 512-sample reusable window buffer for Silero VAD (zero per-frame heap allocations)
            val vadFrame = FloatArray(VAD_WINDOW_SIZE)
            var vadFrameFill = 0

            while (isActive) {
                val chunk = audioChunkChannel.receiveCatching().getOrNull() ?: break
                if (!_isEnabled.value) {
                    vadFrameFill = 0
                    continue
                }

                // Collect any completed speech segments under engineMutex so Vad is never accessed concurrently
                val completedSegments = mutableListOf<FloatArray>()
                engineMutex.withLock {
                    val vad = sileroVad
                    if (vad != null) {
                        try {
                            var offset = 0
                            while (offset < chunk.size) {
                                val needed = VAD_WINDOW_SIZE - vadFrameFill
                                val toCopy = minOf(needed, chunk.size - offset)
                                System.arraycopy(chunk, offset, vadFrame, vadFrameFill, toCopy)
                                vadFrameFill += toCopy
                                offset += toCopy

                                if (vadFrameFill == VAD_WINDOW_SIZE) {
                                    vad.acceptWaveform(vadFrame)
                                    vadFrameFill = 0
                                }
                            }

                            while (!vad.empty()) {
                                val segment = vad.front()
                                vad.pop()
                                val speechSamples = segment.samples
                                if (speechSamples.size >= SAMPLE_RATE / 4) { // >= 0.25s of speech
                                    completedSegments.add(speechSamples)
                                }
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "Error processing live audio chunk in VAD: ${t.message}")
                        }
                    }
                }

                if (completedSegments.isEmpty()) {
                    continue
                }

                // If multiple segments queued up, transcribe the latest 2 to stay real-time with video
                val segmentsToProcess = if (completedSegments.size > 2) {
                    completedSegments.takeLast(2)
                } else {
                    completedSegments
                }
                for (speechSamples in segmentsToProcess) {
                    if (!_isEnabled.value) break
                    transcribeAndTranslateSegment(speechSamples)
                }
            }
        }
    }

    private suspend fun ensureNativeModelsLoaded(context: Context, langHint: String): Boolean =
        engineMutex.withLock {
            if (offlineRecognizer != null && sileroVad != null && initializedSourceLang == langHint) {
                _isEngineReady.value = true
                return@withLock true
            }

            if (!ModelManager.areAsrModelsInstalled(context)) {
                _engineStatusText.value = "AI Subtitle models not installed"
                _isEngineReady.value = false
                return@withLock false
            }

            return@withLock try {
                _engineStatusText.value = "Loading SenseVoiceSmall + Silero VAD..."
                val senseModelPath = ModelManager.getSenseVoiceModelFile(context).absolutePath
                val tokensPath = ModelManager.getTokensFile(context).absolutePath
                val vadModelPath = ModelManager.getSileroVadFile(context).absolutePath

                if (sileroVad == null) {
                    val sileroConfig = SileroVadModelConfig(
                        model = vadModelPath,
                        threshold = 0.40f,
                        minSilenceDuration = 0.28f,
                        minSpeechDuration = 0.25f,
                        windowSize = VAD_WINDOW_SIZE,
                        maxSpeechDuration = 3.6f
                    )
                    val vadConfig = VadModelConfig(
                        sileroVadModelConfig = sileroConfig,
                        sampleRate = SAMPLE_RATE,
                        numThreads = 1,
                        provider = "cpu",
                        debug = false
                    )
                    sileroVad = Vad(assetManager = null, config = vadConfig)
                }

                offlineRecognizer?.release()
                val senseVoiceConfig = OfflineSenseVoiceModelConfig(
                    model = senseModelPath,
                    language = langHint.ifBlank { "auto" },
                    useInverseTextNormalization = true
                )
                val modelConfig = OfflineModelConfig(
                    senseVoice = senseVoiceConfig,
                    tokens = tokensPath,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
                val recognizerConfig = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = modelConfig
                )
                offlineRecognizer = OfflineRecognizer(assetManager = null, config = recognizerConfig)
                initializedSourceLang = langHint
                _isEngineReady.value = true
                Log.i(TAG, "SenseVoiceSmall + Silero VAD initialized on CPU (lang=$langHint)")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize sherpa-onnx models", t)
                _engineStatusText.value = "Engine init error: ${t.message}"
                _isEngineReady.value = false
                false
            }
        }

    private suspend fun reinitializeRecognizer(context: Context, newLangHint: String) {
        engineMutex.withLock {
            try {
                offlineRecognizer?.release()
                offlineRecognizer = null
            } catch (_: Throwable) {}
        }
        ensureNativeModelsLoaded(context, newLangHint)
    }

    private suspend fun transcribeAndTranslateSegment(samples16k: FloatArray) {
        // Guard against >30s audio chunks to prevent memory spikes
        val safeSamples = if (samples16k.size > SAMPLE_RATE * 25) {
            samples16k.copyOfRange(0, SAMPLE_RATE * 25)
        } else {
            samples16k
        }

        val rawResult = engineMutex.withLock {
            val recognizer = offlineRecognizer ?: return@withLock null
            _isTranscribing.value = true
            try {
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(safeSamples, SAMPLE_RATE)
                    recognizer.decode(stream)
                    recognizer.getResult(stream)
                } finally {
                    stream.release()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "SenseVoice decode error: ${t.message}")
                null
            } finally {
                _isTranscribing.value = false
            }
        } ?: return

        val cleanedText = cleanSenseVoiceOutput(rawResult.text)
        if (cleanedText.isBlank() || cleanedText.length < 2) return

        val detectedLang = normalizeDetectedLang(rawResult.lang, cleanedText)
        val targetLang = _targetLanguage.value

        val translatedText = if (detectedLang == targetLang) {
            cleanedText
        } else {
            translateOfflineWithMlKit(
                text = cleanedText,
                sourceLang = detectedLang,
                targetLang = targetLang
            )
        }

        val cue = LiveSubtitleCue(
            originalText = cleanedText,
            translatedText = translatedText,
            detectedLang = detectedLang,
            timestampMs = System.currentTimeMillis()
        )
        _currentCue.value = cue
        _engineStatusText.value = ""

        // Auto-fade subtitle cue if no new speech arrives within 6.5 seconds
        autoClearJob?.cancel()
        autoClearJob = engineScope.launch {
            delay(6500L)
            if (_currentCue.value.timestampMs == cue.timestampMs) {
                _currentCue.value = LiveSubtitleCue()
            }
        }
    }

    /**
     * Strips SenseVoice emotion/event/language special tokens like `<|ja|>`, `<|HAPPY|>`, `<|Speech|>`
     * so only clean dialogue text is displayed and translated.
     */
    private fun cleanSenseVoiceOutput(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(Regex("<\\|[^|>]+\\|>"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun normalizeDetectedLang(rawLangTag: String, text: String): String {
        val tag = rawLangTag.replace("<|", "").replace("|>", "").lowercase().trim()
        when {
            tag == "ja" || tag == "jp" -> return TranslateLanguage.JAPANESE
            tag == "zh" || tag == "yue" || tag == "cn" -> return TranslateLanguage.CHINESE
            tag == "ko" || tag == "kr" -> return TranslateLanguage.KOREAN
            tag == "en" -> return TranslateLanguage.ENGLISH
            tag == "hi" -> return TranslateLanguage.HINDI
        }

        // Character script detection fallback
        for (c in text) {
            val block = Character.UnicodeBlock.of(c)
            if (block == Character.UnicodeBlock.HIRAGANA || block == Character.UnicodeBlock.KATAKANA) {
                return TranslateLanguage.JAPANESE
            }
            if (block == Character.UnicodeBlock.HANGUL_SYLLABLES || block == Character.UnicodeBlock.HANGUL_JAMO) {
                return TranslateLanguage.KOREAN
            }
        }
        for (c in text) {
            val block = Character.UnicodeBlock.of(c)
            if (block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
            ) {
                return if (_sourceLanguage.value == "ja") TranslateLanguage.JAPANESE else TranslateLanguage.CHINESE
            }
        }
        return when (_sourceLanguage.value) {
            "ja" -> TranslateLanguage.JAPANESE
            "zh", "yue" -> TranslateLanguage.CHINESE
            "ko" -> TranslateLanguage.KOREAN
            else -> TranslateLanguage.ENGLISH
        }
    }

    /**
     * Translates recognized text offline using Google ML Kit On-Device Translation.
     * Falls back to [com.example.util.SubtitleTranslator] if the ML Kit language pack
     * is still downloading in the background.
     */
    private suspend fun translateOfflineWithMlKit(
        text: String,
        sourceLang: String,
        targetLang: String
    ): String = withContext(Dispatchers.IO) {
        if (text.isBlank() || sourceLang == targetLang) return@withContext text

        val key = "$sourceLang->$targetLang"
        val translator = translatorsCache.getOrPut(key) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceLang)
                .setTargetLanguage(targetLang)
                .build()
            Translation.getClient(options)
        }

        try {
            val conditions = DownloadConditions.Builder().build()
            val ready = suspendCancellableCoroutine<Boolean> { cont ->
                translator.downloadModelIfNeeded(conditions)
                    .addOnSuccessListener {
                        if (cont.isActive) cont.resume(true)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(false)
                    }
            }

            if (ready) {
                val translated = suspendCancellableCoroutine<String?> { cont ->
                    translator.translate(text)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(null)
                        }
                }
                if (!translated.isNullOrBlank()) {
                    return@withContext translated.trim()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit translation fallback for ($sourceLang->$targetLang): ${e.message}")
        }

        // Fast fallback if ML Kit language pack hasn't finished downloading yet
        return@withContext try {
            com.example.util.SubtitleTranslator.translateText(
                text = text,
                targetLang = targetLang,
                sourceLang = sourceLang
            )
        } catch (_: Exception) {
            text
        }
    }

    /**
     * Releases all native ONNX Runtime and ML Kit resources to prevent RAM leaks.
     */
    fun release() {
        _isEnabled.value = false
        _isEngineReady.value = false
        _isTranscribing.value = false
        _currentCue.value = LiveSubtitleCue()
        autoClearJob?.cancel()
        workerJob?.cancel()
        workerJob = null
        drainAudioChannel()

        engineScope.launch {
            engineMutex.withLock {
                try {
                    offlineRecognizer?.release()
                } catch (_: Throwable) {}
                offlineRecognizer = null

                try {
                    sileroVad?.release()
                } catch (_: Throwable) {}
                sileroVad = null

                translatorsCache.values.forEach { translator ->
                    try {
                        translator.close()
                    } catch (_: Throwable) {}
                }
                translatorsCache.clear()
            }
        }
    }
}
