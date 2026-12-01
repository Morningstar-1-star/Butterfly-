package com.example.subtitles

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.model.MediaIdentity
import com.example.model.StreamData
import com.example.subtitles.plugin.SubtitlePluginRegistry
import com.example.subtitles.plugin.plugins.SubtitleCatPlugin
import com.example.util.NetworkManager
import com.example.util.SubtitleCue
import com.example.util.SubtitleTranslator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Butterfly Subtitle Manager.
 * Implements the unified subtitle architecture:
 * "Butterfly Core → Subtitle Manager → Provider Plugins → unified results → deduplicate/rank → download"
 *
 * Also supports manual subtitle discovery (custom keyword / JAV code search),
 * manual local file import (.srt / .vtt / .ass), direct subtitle URL / SubtitleCat page / raw SRT text import,
 * and real-time subtitle delay offset adjustment.
 */
object SubtitleManager {
    private const val TAG = "SubtitleManager"
    private const val DEFAULT_PLUGIN_TIMEOUT_MS = 9000L

    private val directClient: OkHttpClient by lazy {
        NetworkManager.scraperClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val _discoveredSubtitles = MutableStateFlow<List<SubtitleItem>>(emptyList())
    val discoveredSubtitles: StateFlow<List<SubtitleItem>> = _discoveredSubtitles.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _activeSubtitleItem = MutableStateFlow<SubtitleItem?>(null)
    val activeSubtitleItem: StateFlow<SubtitleItem?> = _activeSubtitleItem.asStateFlow()

    private val _activeCues = MutableStateFlow<List<SubtitleCue>>(emptyList())
    val activeCues: StateFlow<List<SubtitleCue>> = _activeCues.asStateFlow()

    private val _currentActiveOriginalText = MutableStateFlow("")
    val currentActiveOriginalText: StateFlow<String> = _currentActiveOriginalText.asStateFlow()

    private val _currentActiveTranslatedText = MutableStateFlow("")
    val currentActiveTranslatedText: StateFlow<String> = _currentActiveTranslatedText.asStateFlow()

    private val _selectedLanguage = MutableStateFlow("en")
    val selectedLanguage: StateFlow<String> = _selectedLanguage.asStateFlow()

    private val _preferHearingImpaired = MutableStateFlow(false)
    val preferHearingImpaired: StateFlow<Boolean> = _preferHearingImpaired.asStateFlow()

    private val _subtitleDelayMs = MutableStateFlow(0L)
    val subtitleDelayMs: StateFlow<Long> = _subtitleDelayMs.asStateFlow()

    private val _lastSearchQueryText = MutableStateFlow("")
    val lastSearchQueryText: StateFlow<String> = _lastSearchQueryText.asStateFlow()

    private val _manualStatusMessage = MutableStateFlow<String?>(null)
    val manualStatusMessage: StateFlow<String?> = _manualStatusMessage.asStateFlow()

    private var searchJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    fun setPreferHearingImpaired(prefer: Boolean) {
        _preferHearingImpaired.value = prefer
    }

    fun adjustSubtitleDelayMs(deltaMs: Long) {
        _subtitleDelayMs.value = (_subtitleDelayMs.value + deltaMs).coerceIn(-60_000L, 60_000L)
    }

    fun resetSubtitleDelayMs() {
        _subtitleDelayMs.value = 0L
    }

    fun clearManualStatusMessage() {
        _manualStatusMessage.value = null
    }

    /**
     * Resolves subtitles for playback by running the concurrent discovery pipeline.
     */
    fun resolveSubtitlesForPlayback(
        context: Context,
        streamData: StreamData?,
        mediaIdentity: MediaIdentity? = null,
        onUsableSubtitleFound: ((SubtitleItem) -> Unit)? = null,
        onFallbackToWhisper: (() -> Unit)? = null
    ) {
        searchJob?.cancel()
        _discoveredSubtitles.value = emptyList()
        _activeSubtitleItem.value = null
        _activeCues.value = emptyList()
        _currentActiveOriginalText.value = ""
        _currentActiveTranslatedText.value = ""
        _subtitleDelayMs.value = 0L
        _manualStatusMessage.value = null

        if (streamData == null) {
            onFallbackToWhisper?.invoke()
            return
        }

        val query = buildSearchQuery(streamData, mediaIdentity)
        _lastSearchQueryText.value = SubtitleCatPlugin.extractPrimaryJavCode(streamData.title)
            ?: query.title

        searchJob = scope.launch {
            _isSearching.value = true
            val combinedResults = mutableListOf<SubtitleItem>()

            // Step 1: Detect Embedded Subtitles & Bilibili Native Subtitles
            if (streamData.captionOptions.isNotEmpty()) {
                streamData.captionOptions.forEachIndexed { idx, cap ->
                    val isBilibili = streamData.providerId == "bilibili" ||
                            cap.url.contains("bilibili") ||
                            cap.url.contains("biliapi")

                    val subItem = SubtitleItem(
                        id = "native_${cap.languageCode}_$idx",
                        providerId = if (isBilibili) "bilibili" else "embedded",
                        providerName = if (isBilibili) "Bilibili Subtitles" else "Embedded Subtitle",
                        title = "${cap.languageName} (${cap.languageCode})",
                        languageCode = cap.languageCode,
                        languageName = cap.languageName,
                        format = if (cap.format.contains("json", ignoreCase = true)) SubtitleFormat.JSON else SubtitleFormat.VTT,
                        downloadUrl = cap.url,
                        matchScore = 100,
                        sourceType = if (isBilibili) SubtitleSourceType.BILIBILI else SubtitleSourceType.EMBEDDED
                    )
                    combinedResults.add(subItem)
                }
            }

            // Step 2: Concurrently query all enabled plugins
            val externalSubtitles = searchPluginProviders(context, query)
            combinedResults.addAll(externalSubtitles)

            // Step 3: Deduplicate identical subtitles across providers
            val deduplicated = deduplicateSubtitles(combinedResults)

            // Step 4: Strict Rank: language → release/title match → season/episode → FPS → resolution → HI/Forced → hash
            val ranked = rankSubtitles(deduplicated, query, _selectedLanguage.value, _preferHearingImpaired.value)
            _discoveredSubtitles.value = ranked
            _isSearching.value = false

            if (ranked.isNotEmpty()) {
                val top = ranked.first()
                Log.i(TAG, "Discovered ${ranked.size} subtitle tracks. Top: [${top.providerName}] ${top.title}")
                onUsableSubtitleFound?.invoke(top)
            } else {
                onFallbackToWhisper?.invoke()
            }
        }
    }

    /**
     * Allows the user to manually search SubtitleCat and all enabled subtitle providers
     * using a custom keyword, movie title, or JAV code (e.g., "DDHZ-007").
     */
    fun searchCustomQuery(
        context: Context,
        rawQuery: String,
        onAutoSelectFirst: ((SubtitleItem) -> Unit)? = null
    ) {
        val cleanQuery = rawQuery.trim()
        if (cleanQuery.isBlank()) return
        _lastSearchQueryText.value = cleanQuery
        _manualStatusMessage.value = "Searching subtitles for \"$cleanQuery\"..."

        searchJob?.cancel()
        searchJob = scope.launch {
            _isSearching.value = true
            try {
                // If user pasted a direct SubtitleCat page or .srt/.vtt URL into the search box, load it directly
                if (cleanQuery.startsWith("http://", ignoreCase = true) || cleanQuery.startsWith("https://", ignoreCase = true)) {
                    loadManualSubtitleFromUrlOrText(context, cleanQuery)
                    _isSearching.value = false
                    return@launch
                }

                val customSearchQuery = SubtitleSearchQuery(
                    title = cleanQuery,
                    languageCode = _selectedLanguage.value,
                    releaseName = cleanQuery
                )
                val found = searchPluginProviders(context, customSearchQuery)
                val existingManual = _discoveredSubtitles.value.filter { it.providerId == "manual" }
                val merged = deduplicateSubtitles(existingManual + found)
                val ranked = rankSubtitles(merged, customSearchQuery, _selectedLanguage.value, _preferHearingImpaired.value)
                _discoveredSubtitles.value = ranked
                _manualStatusMessage.value = if (ranked.isNotEmpty()) {
                    "Found ${ranked.size} subtitle track(s) for \"$cleanQuery\""
                } else {
                    "No subtitles found for \"$cleanQuery\""
                }
                if (ranked.isNotEmpty() && onAutoSelectFirst != null) {
                    onAutoSelectFirst(ranked.first())
                }
            } catch (e: Exception) {
                Log.w(TAG, "Custom subtitle search failed: ${e.message}")
                _manualStatusMessage.value = "Search failed: ${e.message}"
            } finally {
                _isSearching.value = false
            }
        }
    }

    /**
     * Manually loads a local subtitle file (.srt, .vtt, .ass, .ssa) chosen via Android Document Picker.
     */
    fun loadManualSubtitleFromUri(
        context: Context,
        uri: Uri,
        onLoaded: ((SubtitleItem) -> Unit)? = null
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                var displayName = "Custom Subtitle.srt"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && cursor.moveToFirst()) {
                        displayName = cursor.getString(nameIdx) ?: displayName
                    }
                }

                val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                    it.readText()
                }
                if (content.isNullOrBlank()) {
                    _manualStatusMessage.value = "Selected file is empty"
                    return@launch
                }

                val format = detectFormat(displayName, content)
                val parsedCues = SubtitleParser.parse(content, format)
                if (parsedCues.isEmpty()) {
                    _manualStatusMessage.value = "Could not parse subtitle cues from $displayName"
                    return@launch
                }

                val manualItem = SubtitleItem(
                    id = "manual_file_${System.currentTimeMillis()}",
                    providerId = "manual",
                    providerName = "Local File",
                    title = displayName,
                    languageCode = _selectedLanguage.value,
                    languageName = "Manual (${_selectedLanguage.value.uppercase()})",
                    format = format,
                    downloadUrl = uri.toString(),
                    matchScore = 25000,
                    sourceType = SubtitleSourceType.EXTERNAL_PROVIDER,
                    releaseInfo = displayName
                )

                val cacheKey = "${manualItem.id}_${manualItem.languageCode}"
                SubtitleCache.saveDiskCachedSubtitle(context, cacheKey, content)
                SubtitleCache.putMemoryCues(cacheKey, parsedCues)

                _discoveredSubtitles.value = listOf(manualItem) + _discoveredSubtitles.value.filterNot { it.id == manualItem.id }
                _activeSubtitleItem.value = manualItem
                applyCuesWithTranslation(parsedCues, _selectedLanguage.value, detectContentLanguage(parsedCues))
                _manualStatusMessage.value = "Loaded ${parsedCues.size} cues from $displayName"
                onLoaded?.invoke(manualItem)
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading manual subtitle from Uri: ${e.message}")
                _manualStatusMessage.value = "Failed loading file: ${e.message}"
            }
        }
    }

    /**
     * Manually loads subtitles from a direct URL (.srt / .vtt / SubtitleCat detail page URL)
     * or raw pasted SRT/VTT text.
     */
    fun loadManualSubtitleFromUrlOrText(
        context: Context,
        input: String,
        onLoaded: ((SubtitleItem) -> Unit)? = null
    ) {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return

        scope.launch(Dispatchers.IO) {
            _isSearching.value = true
            try {
                val isUrl = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
                var rawContent: String? = null
                var titleLabel = "Manual Subtitle"

                if (isUrl) {
                    titleLabel = trimmed.substringAfterLast("/").substringBefore("?").ifBlank { "URL Subtitle" }
                    val tempItem = SubtitleItem(
                        id = "manual_url_${trimmed.hashCode()}",
                        providerId = if (trimmed.contains("subtitlecat.com", ignoreCase = true)) "subtitlecat" else "manual",
                        providerName = if (trimmed.contains("subtitlecat.com", ignoreCase = true)) "SubtitleCat URL" else "Direct URL",
                        title = titleLabel,
                        languageCode = _selectedLanguage.value,
                        languageName = _selectedLanguage.value.uppercase(),
                        format = detectFormat(titleLabel, ""),
                        downloadUrl = trimmed,
                        matchScore = 25000,
                        sourceType = SubtitleSourceType.EXTERNAL_PROVIDER
                    )
                    rawContent = if (trimmed.contains("subtitlecat.com", ignoreCase = true)) {
                        SubtitleCatPlugin().fetchContent(tempItem)
                    } else {
                        downloadDirect(trimmed, emptyMap())
                    }
                } else {
                    rawContent = trimmed
                    titleLabel = "Pasted Subtitle Track"
                }

                if (rawContent.isNullOrBlank()) {
                    _manualStatusMessage.value = "Could not download or read subtitle content"
                    return@launch
                }

                val format = detectFormat(titleLabel, rawContent)
                val parsedCues = SubtitleParser.parse(rawContent, format)
                if (parsedCues.isEmpty()) {
                    _manualStatusMessage.value = "No valid subtitle timestamps found"
                    return@launch
                }

                val manualItem = SubtitleItem(
                    id = "manual_custom_${System.currentTimeMillis()}",
                    providerId = "manual",
                    providerName = if (isUrl) "Manual URL" else "Pasted SRT",
                    title = titleLabel,
                    languageCode = _selectedLanguage.value,
                    languageName = "Manual (${_selectedLanguage.value.uppercase()})",
                    format = format,
                    downloadUrl = if (isUrl) trimmed else "manual://pasted",
                    matchScore = 25000,
                    sourceType = SubtitleSourceType.EXTERNAL_PROVIDER,
                    releaseInfo = titleLabel
                )

                val cacheKey = "${manualItem.id}_${manualItem.languageCode}"
                SubtitleCache.saveDiskCachedSubtitle(context, cacheKey, rawContent)
                SubtitleCache.putMemoryCues(cacheKey, parsedCues)

                _discoveredSubtitles.value = listOf(manualItem) + _discoveredSubtitles.value.filterNot { it.id == manualItem.id }
                _activeSubtitleItem.value = manualItem
                applyCuesWithTranslation(parsedCues, _selectedLanguage.value, detectContentLanguage(parsedCues))
                _manualStatusMessage.value = "Loaded ${parsedCues.size} subtitle cues"
                onLoaded?.invoke(manualItem)
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading manual subtitle from URL/Text: ${e.message}")
                _manualStatusMessage.value = "Error: ${e.message}"
            } finally {
                _isSearching.value = false
            }
        }
    }

    private fun detectFormat(fileName: String, content: String): SubtitleFormat {
        val lowerName = fileName.lowercase()
        val trimmedContent = content.trimStart()
        return when {
            lowerName.endsWith(".vtt") || trimmedContent.startsWith("WEBVTT", ignoreCase = true) -> SubtitleFormat.VTT
            lowerName.endsWith(".ass") || trimmedContent.contains("[Script Info]", ignoreCase = true) -> SubtitleFormat.ASS
            lowerName.endsWith(".ssa") -> SubtitleFormat.SSA
            lowerName.endsWith(".json") || trimmedContent.startsWith("{") -> SubtitleFormat.JSON
            else -> SubtitleFormat.SRT
        }
    }

    /**
     * Detects if cues contain CJK (Japanese/Chinese/Korean) or Cyrillic characters when a track
     * fell back to an `-orig.srt` file, so `applyCuesWithTranslation` translates it to the user's target language.
     */
    private fun detectContentLanguage(cues: List<SubtitleCue>): String {
        val sample = cues.take(15).joinToString(" ") { it.text }
        if (sample.isBlank()) return _selectedLanguage.value
        val hasHiraganaKatakana = sample.any { it in '\u3040'..'\u30FF' }
        if (hasHiraganaKatakana) return "ja"
        val hasHangul = sample.any { it in '\uAC00'..'\uD7AF' }
        if (hasHangul) return "ko"
        val hasCjkIdeographs = sample.any { it in '\u4E00'..'\u9FFF' }
        if (hasCjkIdeographs) return "zh"
        val hasCyrillic = sample.any { it in '\u0400'..'\u04FF' }
        if (hasCyrillic) return "ru"
        return _selectedLanguage.value
    }

    /**
     * Concurrently searches all enabled provider plugins with individual timeouts.
     */
    suspend fun searchPluginProviders(
        context: Context,
        query: SubtitleSearchQuery,
        timeoutMs: Long = DEFAULT_PLUGIN_TIMEOUT_MS
    ): List<SubtitleItem> = withContext(Dispatchers.IO) {
        val plugins = SubtitlePluginRegistry.getEnabledPlugins(context)
        if (plugins.isEmpty()) {
            Log.w(TAG, "No subtitle plugins are currently enabled in settings")
            return@withContext emptyList()
        }

        supervisorScope {
            val deferredList = plugins.map { plugin ->
                async {
                    try {
                        withTimeoutOrNull(timeoutMs) {
                            plugin.search(query)
                        } ?: run {
                            Log.w(TAG, "Plugin ${plugin.name} timed out after ${timeoutMs}ms")
                            emptyList()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Plugin ${plugin.name} search failed: ${e.message}")
                        emptyList()
                    }
                }
            }
            deferredList.map { it.await() }.flatten()
        }
    }

    /**
     * Deduplicates identical or duplicate subtitles across providers.
     * Keeps the track with higher matchScore and more complete metadata.
     */
    fun deduplicateSubtitles(items: List<SubtitleItem>): List<SubtitleItem> {
        val seenUrls = mutableSetOf<String>()
        val groupedByKey = mutableMapOf<String, SubtitleItem>()

        for (item in items) {
            val normUrl = "${item.downloadUrl.trim()}_${item.languageCode.lowercase()}"
            if (item.downloadUrl.isNotBlank() && seenUrls.contains(normUrl)) {
                continue
            }
            if (item.downloadUrl.isNotBlank()) {
                seenUrls.add(normUrl)
            }

            // Normalization key: language + normalized title + season/episode
            val cleanTitle = normalizeReleaseName(item.releaseInfo ?: item.title)
            val dedupeKey = "${item.languageCode.lowercase()}_${cleanTitle}_s${item.season ?: 0}e${item.episode ?: 0}"

            val existing = groupedByKey[dedupeKey]
            if (existing == null) {
                groupedByKey[dedupeKey] = item
            } else {
                val existingQuality = (if (existing.fps != null) 1 else 0) + (if (existing.resolution != null) 1 else 0)
                val newQuality = (if (item.fps != null) 1 else 0) + (if (item.resolution != null) 1 else 0)
                if (newQuality > existingQuality || item.matchScore > existing.matchScore) {
                    groupedByKey[dedupeKey] = item
                }
            }
        }
        return groupedByKey.values.toList()
    }

    /**
     * Ranks subtitles by:
     * 1. Language (Exact target match > Prefix match > English fallback)
     * 2. JAV DVD Code / Release / Title match (Exact code > Exact name > token overlap)
     * 3. Season & Episode
     * 4. FPS
     * 5. Resolution
     * 6. Hearing Impaired / Forced
     * 7. Hash / Exact match
     */
    fun rankSubtitles(
        items: List<SubtitleItem>,
        query: SubtitleSearchQuery,
        targetLang: String,
        preferHi: Boolean
    ): List<SubtitleItem> {
        val queryTokens = extractTokens(query.releaseName ?: query.title)
        val primaryJavCode = SubtitleCatPlugin.extractPrimaryJavCode("${query.title} ${query.releaseName.orEmpty()}")

        return items.map { item ->
            val score = calculateSubtitleScore(item, query, queryTokens, primaryJavCode, targetLang, preferHi)
            item.copy(matchScore = score)
        }.sortedByDescending { it.matchScore }
    }

    private fun calculateSubtitleScore(
        item: SubtitleItem,
        query: SubtitleSearchQuery,
        queryTokens: Set<String>,
        primaryJavCode: String?,
        targetLang: String,
        preferHi: Boolean
    ): Int {
        var score = 0

        if (item.providerId == "manual") {
            return 50000
        }

        // Inbuilt captions (Bilibili / container) given top baseline
        if (item.sourceType == SubtitleSourceType.EMBEDDED || item.sourceType == SubtitleSourceType.BILIBILI) {
            score += 20000
        }

        // 1. Language Hierarchy
        val itemLang = item.languageCode.lowercase().trim()
        val target = targetLang.lowercase().trim()
        when {
            itemLang == target -> score += 10000
            itemLang.startsWith(target) || target.startsWith(itemLang) -> score += 6000
            itemLang == "en" -> score += 2500
            else -> score += 200
        }

        // 2. JAV Code & Release/Title Match
        val itemText = (item.releaseInfo ?: item.title).lowercase()
        val normQueryTitle = query.title.lowercase().trim()

        if (!primaryJavCode.isNullOrBlank()) {
            val normJav = primaryJavCode.lowercase().replace("-", "")
            val normItem = itemText.replace("-", "").replace("_", "")
            if (normItem.contains(normJav)) {
                score += 8000
            }
        }

        if (normQueryTitle.isNotBlank() && itemText.contains(normQueryTitle)) {
            score += 3000
        }

        val itemTokens = extractTokens(itemText)
        val matchingTokens = queryTokens.intersect(itemTokens)
        score += (matchingTokens.size * 250).coerceAtMost(2500)

        val qualityKeywords = setOf("bluray", "bdrip", "brrip", "web-dl", "webrip", "yify", "rarbg", "x264", "x265", "hevc")
        val commonQuality = qualityKeywords.intersect(matchingTokens)
        score += commonQuality.size * 300

        // 3. Season & Episode Match
        if (query.season != null && query.episode != null) {
            if (item.season == query.season && item.episode == query.episode) {
                score += 3500
            } else if (item.season != null && item.episode != null &&
                (item.season != query.season || item.episode != query.episode)) {
                score -= 20000
            } else {
                val sStr = "s%02de%02d".format(query.season, query.episode)
                val sShort = "%dx%d".format(query.season, query.episode)
                if (itemText.contains(sStr) || itemText.contains(sShort)) {
                    score += 3000
                }
            }
        }

        // 4. FPS Match
        if (query.fps != null && item.fps != null) {
            if (abs(query.fps - item.fps) < 0.05f) {
                score += 1200
            } else if (abs(query.fps - item.fps) < 0.5f) {
                score += 500
            }
        } else if (item.fps != null && abs(item.fps - 23.976f) < 0.05f) {
            score += 300
        }

        // 5. Resolution Match
        val queryRes = query.resolution ?: extractResolution(query.releaseName ?: query.title)
        val itemRes = item.resolution ?: extractResolution(itemText)
        if (queryRes != null && itemRes != null && queryRes.equals(itemRes, ignoreCase = true)) {
            score += 800
        }

        // 6. HI / Forced Match
        if (preferHi) {
            if (item.isHearingImpaired) score += 500
        } else {
            if (!item.isHearingImpaired) score += 500
        }
        if (!item.isAutoGenerated) {
            score += 300
        }

        // 7. Hash / Exact match
        if (!query.movieHash.isNullOrBlank() && query.movieHash == item.movieHash) {
            score += 6000
        }

        score += item.matchScore

        return score
    }

    /**
     * Selects and loads a subtitle track, downloading through its provider plugin.
     */
    fun selectSubtitle(context: Context, item: SubtitleItem?) {
        _activeSubtitleItem.value = item
        if (item == null) {
            _activeCues.value = emptyList()
            _currentActiveOriginalText.value = ""
            _currentActiveTranslatedText.value = ""
            return
        }

        scope.launch(Dispatchers.IO) {
            try {
                val cacheKey = "${item.id}_${item.languageCode}"
                val memoryCues = SubtitleCache.getMemoryCues(cacheKey)
                if (memoryCues != null && memoryCues.isNotEmpty()) {
                    val detectedLang = detectContentLanguage(memoryCues)
                    applyCuesWithTranslation(memoryCues, _selectedLanguage.value, detectedLang)
                    return@launch
                }

                // Check Disk Cache
                var rawContent = SubtitleCache.getDiskCachedSubtitle(context, cacheKey)
                if (rawContent == null) {
                    val plugin = SubtitlePluginRegistry.getPlugin(item.providerId, context)
                    rawContent = if (plugin != null) {
                        plugin.fetchContent(item)
                    } else {
                        downloadDirect(item.downloadUrl, item.headers)
                    }

                    if (!rawContent.isNullOrBlank()) {
                        SubtitleCache.saveDiskCachedSubtitle(context, cacheKey, rawContent)
                    }
                }

                if (!rawContent.isNullOrBlank()) {
                    val parsedCues = SubtitleParser.parse(rawContent, item.format)
                    if (parsedCues.isNotEmpty()) {
                        SubtitleCache.putMemoryCues(cacheKey, parsedCues)
                        val detectedLang = detectContentLanguage(parsedCues)
                        applyCuesWithTranslation(parsedCues, _selectedLanguage.value, detectedLang)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading subtitle: ${e.message}")
            }
        }
    }

    /**
     * Changes user's target language with automatic cue translation.
     */
    fun setSelectedLanguage(targetLang: String) {
        _selectedLanguage.value = targetLang
        val item = _activeSubtitleItem.value
        if (item != null) {
            val cacheKey = "${item.id}_${item.languageCode}"
            val baseCues = SubtitleCache.getMemoryCues(cacheKey)
            if (baseCues != null && baseCues.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    val detectedLang = detectContentLanguage(baseCues)
                    applyCuesWithTranslation(baseCues, targetLang, detectedLang)
                }
            }
        }
    }

    private suspend fun applyCuesWithTranslation(
        baseCues: List<SubtitleCue>,
        targetLang: String,
        sourceLang: String
    ) {
        val activeItem = _activeSubtitleItem.value ?: return
        val cacheKey = "${activeItem.id}_${activeItem.languageCode}"

        val cachedTranslated = SubtitleCache.getTranslatedCues(cacheKey, targetLang)
        if (cachedTranslated != null && cachedTranslated.isNotEmpty()) {
            _activeCues.value = cachedTranslated
            return
        }

        if (targetLang == sourceLang || targetLang == "auto" || targetLang == "orig") {
            _activeCues.value = baseCues
            return
        }

        // First set baseCues immediately so user sees subtitles right away while translation runs
        _activeCues.value = baseCues

        val translated = SubtitleTranslator.translateCues(baseCues, targetLang = targetLang, sourceLang = sourceLang)
        SubtitleCache.putTranslatedCues(cacheKey, targetLang, translated)
        _activeCues.value = translated
    }

    fun updatePlaybackPosition(positionMs: Long) {
        val cues = _activeCues.value
        if (cues.isEmpty()) return

        val adjustedMs = (positionMs - _subtitleDelayMs.value).coerceAtLeast(0L)
        val posSec = adjustedMs / 1000f
        val activeCue = cues.find { posSec >= it.fromSeconds && posSec <= it.toSeconds }
        if (activeCue != null) {
            _currentActiveOriginalText.value = activeCue.text
            _currentActiveTranslatedText.value = activeCue.translatedText ?: activeCue.text
        } else {
            _currentActiveOriginalText.value = ""
            _currentActiveTranslatedText.value = ""
        }
    }

    private fun buildSearchQuery(streamData: StreamData, mediaIdentity: MediaIdentity?): SubtitleSearchQuery {
        val rawTitle = streamData.title
        val primaryJavCode = SubtitleCatPlugin.extractPrimaryJavCode("${streamData.title} ${streamData.videoId}")
        val searchTitle = primaryJavCode ?: SubtitleCatPlugin.extractSearchCandidates(rawTitle).firstOrNull() ?: rawTitle

        var year: Int? = null
        val yearMatch = Regex("\\b(19\\d{2}|20\\d{2})\\b").find(rawTitle)
        if (yearMatch != null) {
            year = yearMatch.groupValues[1].toIntOrNull()
        }

        val resolution = extractResolution(rawTitle)

        return SubtitleSearchQuery(
            title = searchTitle,
            year = year,
            season = mediaIdentity?.season,
            episode = mediaIdentity?.episode,
            tmdbId = mediaIdentity?.tmdbId,
            imdbId = mediaIdentity?.imdbId,
            languageCode = _selectedLanguage.value,
            releaseName = rawTitle,
            mediaIdentity = mediaIdentity,
            resolution = resolution
        )
    }

    private fun extractTokens(text: String): Set<String> {
        return text.lowercase()
            .replace(Regex("[^a-z0-9]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 }
            .toSet()
    }

    private fun normalizeReleaseName(name: String): String {
        return name.lowercase()
            .replace(Regex("[^a-z0-9]"), "")
            .take(30)
    }

    private fun extractResolution(text: String): String? {
        val lower = text.lowercase()
        return when {
            lower.contains("2160p") || lower.contains("4k") -> "2160p"
            lower.contains("1080p") -> "1080p"
            lower.contains("720p") -> "720p"
            lower.contains("480p") -> "480p"
            else -> null
        }
    }

    private suspend fun downloadDirect(url: String, headers: Map<String, String>): String? = withContext(Dispatchers.IO) {
        try {
            val reqBuilder = Request.Builder().url(url)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            if (!headers.containsKey("User-Agent")) {
                reqBuilder.header("User-Agent", NetworkManager.DEFAULT_USER_AGENT)
            }
            if (url.contains("bilibili")) {
                reqBuilder.header("Referer", "https://www.bilibili.com/")
            }
            directClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Direct download failed for $url: ${e.message}")
            null
        }
    }
}
