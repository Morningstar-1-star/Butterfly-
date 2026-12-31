package com.example.subtitle

import android.content.Context
import android.util.Log
import com.example.util.NetworkManager
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Manages on-demand downloading, storage accounting, verification, and 1-tap deletion
 * of on-device speech recognition models (SenseVoiceSmall int8 + Silero VAD) and
 * Google ML Kit offline translation language packs (JA, ZH, KO, EN, HI).
 *
 * Strictly zero bundled `.onnx` models inside APK assets; everything lives in
 * `context.filesDir/subtitle_models/` and can be installed or deleted with 1 tap.
 */
object ModelManager {
    private const val TAG = "SubtitleModelManager"
    private const val SUBTITLE_MODELS_DIR = "subtitle_models"

    // SenseVoiceSmall 2024-07-17 int8 release (supports punctuation + ITN + JA/ZH/YUE/KO/EN)
    private const val SENSE_VOICE_MODEL_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx"
    private const val SENSE_VOICE_TOKENS_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt"
    private const val SILERO_VAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

    const val SENSE_VOICE_FILENAME = "model.int8.onnx"
    const val TOKENS_FILENAME = "tokens.txt"
    const val SILERO_VAD_FILENAME = "silero_vad.onnx"

    // Minimum expected file sizes for integrity checks
    private const val MIN_SENSE_VOICE_BYTES = 180_000_000L // ~228 MB
    private const val MIN_TOKENS_BYTES = 100_000L          // ~315 KB
    private const val MIN_VAD_BYTES = 500_000L             // ~643 KB

    sealed class DownloadState {
        object NotInstalled : DownloadState()
        data class Downloading(
            val progressFraction: Float,
            val statusText: String,
            val downloadedBytes: Long = 0L,
            val totalBytes: Long = 240_193_589L
        ) : DownloadState()
        data class Installed(
            val totalBytesOnDisk: Long,
            val installedMlKitLangs: Set<String>
        ) : DownloadState()
        data class Error(val message: String) : DownloadState()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private val downloadClient: OkHttpClient by lazy {
        NetworkManager.apiClient.newBuilder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.NotInstalled)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private val _storageBytesUsed = MutableStateFlow(0L)
    val storageBytesUsed: StateFlow<Long> = _storageBytesUsed.asStateFlow()

    private val _installedMlKitLanguages = MutableStateFlow<Set<String>>(emptySet())
    val installedMlKitLanguages: StateFlow<Set<String>> = _installedMlKitLanguages.asStateFlow()

    fun getModelsDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, SUBTITLE_MODELS_DIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getSenseVoiceModelFile(context: Context): File =
        File(getModelsDir(context), SENSE_VOICE_FILENAME)

    fun getTokensFile(context: Context): File =
        File(getModelsDir(context), TOKENS_FILENAME)

    fun getSileroVadFile(context: Context): File =
        File(getModelsDir(context), SILERO_VAD_FILENAME)

    /**
     * Checks if all required ONNX files (SenseVoiceSmall int8, tokens.txt, Silero VAD)
     * are present and meet integrity thresholds.
     */
    fun areAsrModelsInstalled(context: Context): Boolean {
        val modelFile = getSenseVoiceModelFile(context)
        val tokensFile = getTokensFile(context)
        val vadFile = getSileroVadFile(context)
        return modelFile.exists() && modelFile.length() >= MIN_SENSE_VOICE_BYTES &&
                tokensFile.exists() && tokensFile.length() >= MIN_TOKENS_BYTES &&
                vadFile.exists() && vadFile.length() >= MIN_VAD_BYTES
    }

    /**
     * Refreshes current disk usage and ML Kit language pack status.
     */
    fun refreshStatus(context: Context) {
        scope.launch {
            val dir = getModelsDir(context)
            val onnxBytes = calculateDirSize(dir)
            val mlKitLangs = getDownloadedMlKitLanguages()
            // Estimate ~30 MB per downloaded non-English ML Kit translation model pack
            val mlKitEstimatedBytes = mlKitLangs.count { it != TranslateLanguage.ENGLISH } * 30_000_000L
            val totalBytes = onnxBytes + mlKitEstimatedBytes
            _storageBytesUsed.value = totalBytes
            _installedMlKitLanguages.value = mlKitLangs

            if (downloadJob?.isActive == true) return@launch

            if (areAsrModelsInstalled(context)) {
                _downloadState.value = DownloadState.Installed(
                    totalBytesOnDisk = totalBytes,
                    installedMlKitLangs = mlKitLangs
                )
            } else {
                _downloadState.value = DownloadState.NotInstalled
            }
        }
    }

    /**
     * Downloads SenseVoiceSmall int8, tokens.txt, Silero VAD, and core ML Kit offline
     * translation language packs (Japanese, Chinese, English, Hindi).
     */
    fun startDownloadAllModels(
        context: Context,
        includeHindiPack: Boolean = true
    ) {
        if (downloadJob?.isActive == true) return
        val appContext = context.applicationContext

        downloadJob = scope.launch {
            try {
                val modelsDir = getModelsDir(appContext)
                val expectedTotal = 239_233_841L + 315_894L + 643_854L

                // 1. Download Silero VAD (~0.64 MB)
                val vadFile = getSileroVadFile(appContext)
                if (!vadFile.exists() || vadFile.length() < MIN_VAD_BYTES) {
                    _downloadState.value = DownloadState.Downloading(
                        progressFraction = 0.01f,
                        statusText = "Downloading Silero Voice Activity Detector (2 MB)...",
                        downloadedBytes = 0L,
                        totalBytes = expectedTotal
                    )
                    downloadFileWithResume(
                        url = SILERO_VAD_URL,
                        destFile = vadFile,
                        onProgress = { dl, _ ->
                            _downloadState.value = DownloadState.Downloading(
                                progressFraction = (dl.toFloat() / expectedTotal).coerceIn(0.01f, 0.03f),
                                statusText = "Downloading Silero VAD...",
                                downloadedBytes = dl,
                                totalBytes = expectedTotal
                            )
                        }
                    )
                }

                // 2. Download SenseVoice tokens.txt (~315 KB)
                val tokensFile = getTokensFile(appContext)
                if (!tokensFile.exists() || tokensFile.length() < MIN_TOKENS_BYTES) {
                    _downloadState.value = DownloadState.Downloading(
                        progressFraction = 0.03f,
                        statusText = "Downloading SenseVoice multilingual vocabulary...",
                        downloadedBytes = vadFile.length(),
                        totalBytes = expectedTotal
                    )
                    downloadFileWithResume(
                        url = SENSE_VOICE_TOKENS_URL,
                        destFile = tokensFile,
                        onProgress = { _, _ -> }
                    )
                }

                // 3. Download SenseVoiceSmall int8 ONNX (~228 MB)
                val senseFile = getSenseVoiceModelFile(appContext)
                if (!senseFile.exists() || senseFile.length() < MIN_SENSE_VOICE_BYTES) {
                    val baseOffset = vadFile.length() + tokensFile.length()
                    downloadFileWithResume(
                        url = SENSE_VOICE_MODEL_URL,
                        destFile = senseFile,
                        onProgress = { dl, total ->
                            val effectiveTotal = if (total > 0) total + baseOffset else expectedTotal
                            val currentDl = baseOffset + dl
                            val pct = ((currentDl.toDouble() / effectiveTotal.toDouble()) * 0.82).toFloat().coerceIn(0.04f, 0.85f)
                            val mbDone = currentDl / (1024 * 1024)
                            val mbTotal = effectiveTotal / (1024 * 1024)
                            _downloadState.value = DownloadState.Downloading(
                                progressFraction = pct,
                                statusText = "Downloading SenseVoiceSmall int8 ($mbDone / $mbTotal MB)...",
                                downloadedBytes = currentDl,
                                totalBytes = effectiveTotal
                            )
                        }
                    )
                }

                // 4. Download ML Kit Offline Translation Packs (JA, ZH, EN, optional HI)
                val targetLangs = buildList {
                    add(TranslateLanguage.JAPANESE to "Japanese")
                    add(TranslateLanguage.CHINESE to "Chinese")
                    add(TranslateLanguage.KOREAN to "Korean")
                    if (includeHindiPack) {
                        add(TranslateLanguage.HINDI to "Hindi")
                    }
                }

                targetLangs.forEachIndexed { index, (langCode, langName) ->
                    val progress = 0.86f + (index.toFloat() / targetLangs.size) * 0.12f
                    _downloadState.value = DownloadState.Downloading(
                        progressFraction = progress,
                        statusText = "Downloading ML Kit Offline $langName Translation Pack...",
                        downloadedBytes = expectedTotal,
                        totalBytes = expectedTotal
                    )
                    try {
                        ensureMlKitModelDownloaded(langCode)
                    } catch (e: Exception) {
                        Log.w(TAG, "ML Kit language pack ($langName) download warning: ${e.message}")
                    }
                }

                val onnxBytes = calculateDirSize(modelsDir)
                val mlKitLangs = getDownloadedMlKitLanguages()
                val totalUsed = onnxBytes + (mlKitLangs.count { it != TranslateLanguage.ENGLISH } * 30_000_000L)
                _storageBytesUsed.value = totalUsed
                _installedMlKitLanguages.value = mlKitLangs

                if (areAsrModelsInstalled(appContext)) {
                    _downloadState.value = DownloadState.Installed(
                        totalBytesOnDisk = totalUsed,
                        installedMlKitLangs = mlKitLangs
                    )
                    Log.i(TAG, "All on-device subtitle models installed successfully (${totalUsed / (1024 * 1024)} MB)")
                } else {
                    _downloadState.value = DownloadState.Error("Model verification failed. Please retry download.")
                }
            } catch (ce: CancellationException) {
                Log.i(TAG, "Model download cancelled")
                refreshStatus(appContext)
            } catch (e: Exception) {
                Log.e(TAG, "Model download error", e)
                _downloadState.value = DownloadState.Error(e.message ?: "Download failed. Check internet connection.")
            }
        }
    }

    fun cancelDownload(context: Context) {
        downloadJob?.cancel()
        downloadJob = null
        refreshStatus(context)
    }

    /**
     * 1-Tap Delete: Stops any active engine, deletes `context.filesDir/subtitle_models/`
     * recursively, and removes all downloaded ML Kit translation language packs.
     */
    fun deleteAllModels(context: Context, onComplete: (() -> Unit)? = null) {
        downloadJob?.cancel()
        downloadJob = null
        val appContext = context.applicationContext

        scope.launch {
            try {
                // Stop & release LiveSubtitleEngine first so native file handles are closed
                LiveSubtitleEngine.release()

                val dir = getModelsDir(appContext)
                if (dir.exists()) {
                    dir.deleteRecursively()
                    dir.mkdirs()
                }

                // Delete downloaded ML Kit translation models (JA, ZH, KO, HI, etc.)
                val modelManager = RemoteModelManager.getInstance()
                val downloaded = getDownloadedMlKitLanguages()
                for (lang in downloaded) {
                    if (lang != TranslateLanguage.ENGLISH) {
                        try {
                            val remoteModel = TranslateRemoteModel.Builder(lang).build()
                            deleteMlKitModel(modelManager, remoteModel)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to delete ML Kit model $lang: ${e.message}")
                        }
                    }
                }

                _storageBytesUsed.value = 0L
                _installedMlKitLanguages.value = emptySet()
                _downloadState.value = DownloadState.NotInstalled
                Log.i(TAG, "Deleted all on-device subtitle models and ML Kit packs.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete subtitle models", e)
            } finally {
                if (onComplete != null) {
                    withContext(Dispatchers.Main) {
                        onComplete()
                    }
                }
            }
        }
    }

    suspend fun ensureMlKitModelDownloaded(langCode: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val modelManager = RemoteModelManager.getInstance()
            val model = TranslateRemoteModel.Builder(langCode).build()
            val alreadyDownloaded = isMlKitModelDownloaded(modelManager, model)
            if (alreadyDownloaded) return@withContext true

            val conditions = DownloadConditions.Builder().build()
            suspendCancellableCoroutine<Boolean> { cont ->
                modelManager.download(model, conditions)
                    .addOnSuccessListener {
                        if (cont.isActive) cont.resume(true)
                    }
                    .addOnFailureListener { e ->
                        if (cont.isActive) cont.resumeWithException(e)
                    }
            }
        } catch (e: Exception) {
            Log.w(TAG, "ensureMlKitModelDownloaded($langCode) failed: ${e.message}")
            false
        }
    }

    private suspend fun getDownloadedMlKitLanguages(): Set<String> = withContext(Dispatchers.IO) {
        try {
            val modelManager = RemoteModelManager.getInstance()
            suspendCancellableCoroutine { cont ->
                modelManager.getDownloadedModels(TranslateRemoteModel::class.java)
                    .addOnSuccessListener { models ->
                        val langs = models.mapNotNull { it.language }.toSet()
                        if (cont.isActive) cont.resume(langs)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(emptySet())
                    }
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    private suspend fun isMlKitModelDownloaded(
        manager: RemoteModelManager,
        model: TranslateRemoteModel
    ): Boolean = suspendCancellableCoroutine { cont ->
        manager.isModelDownloaded(model)
            .addOnSuccessListener { exists ->
                if (cont.isActive) cont.resume(exists)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(false)
            }
    }

    private suspend fun deleteMlKitModel(
        manager: RemoteModelManager,
        model: TranslateRemoteModel
    ): Boolean = suspendCancellableCoroutine { cont ->
        manager.deleteDownloadedModel(model)
            .addOnSuccessListener {
                if (cont.isActive) cont.resume(true)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(false)
            }
    }

    private fun downloadFileWithResume(
        url: String,
        destFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ) {
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Butterfly/1.0")
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        downloadClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 416) {
                throw IllegalStateException("HTTP ${response.code} downloading ${destFile.name}")
            }

            if (response.code == 416 && partFile.exists()) {
                partFile.renameTo(destFile)
                onProgress(destFile.length(), destFile.length())
                return
            }

            val isResume = response.code == 206 && existingBytes > 0L
            val body = response.body ?: throw IllegalStateException("Empty response body for ${destFile.name}")
            val contentLength = body.contentLength()
            val totalBytes = if (contentLength > 0) {
                if (isResume) existingBytes + contentLength else contentLength
            } else {
                -1L
            }

            var downloaded = if (isResume) existingBytes else 0L
            FileOutputStream(partFile, isResume).use { fos ->
                val buffer = ByteArray(64 * 1024)
                var lastReportTime = 0L
                val stream = body.byteStream()
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    fos.write(buffer, 0, read)
                    downloaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastReportTime >= 180L) {
                        lastReportTime = now
                        onProgress(downloaded, totalBytes)
                    }
                }
                fos.flush()
            }
            onProgress(downloaded, totalBytes)
        }

        if (destFile.exists()) {
            destFile.delete()
        }
        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }
    }

    private fun calculateDirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) {
                total += file.length()
            }
        }
        return total
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format("%.1f MB", mb)
        } else {
            val kb = bytes.toDouble() / 1024.0
            String.format("%.0f KB", kb)
        }
    }
}
