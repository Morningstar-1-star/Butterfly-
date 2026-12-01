package com.example.ui

import android.app.Application
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.model.ExtractorErrorDetails
import com.example.model.ExtractorErrorType
import com.example.extractor.YouTubeExtractorHelper
import com.example.model.AppScreen
import com.example.model.CaptionOption
import com.example.model.FeedErrorDetails
import com.example.model.PlayableStreamOption
import com.example.model.ProviderUiItem
import com.example.model.StreamData
import com.example.model.UserPlaylist
import com.example.model.UserProfile
import com.example.model.ServerScanState
import com.example.model.ServerNode
import com.example.model.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import com.example.model.SearchSuggestionItem
import com.example.model.SearchFilterState

import com.example.db.AppDatabase
import com.example.db.WatchHistoryEntity
import com.example.db.BookmarkEntity
import com.example.db.LikedVideoEntity
import com.example.db.UserPlaylistEntity
import com.example.db.OfflineDownloadEntity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

enum class ThemeMode {
    AMOLED_DARK,
    LIGHT
}

enum class AppAccentColor(val label: String, val color: Color) {
    YELLOW("Electric Yellow", Color(0xFFFFD600)),
    MONOCHROME("Black & White", Color(0xFFFFFFFF)),
    CYAN("Cyan Blue", Color(0xFF00E5FF)),
    PINK("Neon Pink", Color(0xFFFF4081)),
    PURPLE("Royal Purple", Color(0xFFAB47BC)),
    GREEN("Emerald Green", Color(0xFF00E676))
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val app: Application = application

    override fun <T : Application> getApplication(): T {
        val base = runCatching { super.getApplication<T>() }.getOrNull()
        @Suppress("UNCHECKED_CAST")
        return (base ?: app) as T
    }

    private val DIVERSE_TOPICS = listOf(
        "trending videos 2026",
        "popular movies 2026",
        "top music hits",
        "4k nature landscape",
        "gaming highlights",
        "science technology documentary",
        "official movie trailers",
        "tech news reviews",
        "viral video clips",
        "popular anime episodes",
        "internet archive movies",
        "classic comedy shows"
    )

    private val userDataDao = AppDatabase.getInstance(application).userDataDao()

    private fun serializeVideos(videos: List<VideoItem>): String {
        return com.example.util.SavedVideoTagEnricher.serializePlaylistVideos(videos)
    }

    private fun deserializeVideos(jsonStr: String): List<VideoItem> {
        return com.example.util.SavedVideoTagEnricher.deserializePlaylistVideos(jsonStr)
    }

    val libraryRepository = com.example.repository.LibraryRepository(application)
    private val prefs = application.getSharedPreferences("app_user_prefs", android.content.Context.MODE_PRIVATE)
    private val settingsPrefs = application.getSharedPreferences("app_settings_prefs", android.content.Context.MODE_PRIVATE)

    // --- Firebase Auth, Cloud Firestore (Offline Cache) & Gemini AI Coordinator ---
    private val firebaseCoordinator = com.example.firebase.FirebaseAiCoordinator(
        appContext = application.applicationContext,
        scope = viewModelScope
    )
    val firebaseUser: StateFlow<com.google.firebase.auth.FirebaseUser?> = firebaseCoordinator.firebaseUser
    val tasteProfile: StateFlow<com.example.firebase.TasteProfile> = firebaseCoordinator.tasteProfile
    val userVideoStates: StateFlow<Map<String, com.example.firebase.UserVideoState>> = firebaseCoordinator.userVideoStates
    val forYouFeedState: StateFlow<com.example.firebase.AiUiState<List<VideoItem>>> = firebaseCoordinator.forYouFeedState
    val smartSearchState: StateFlow<com.example.firebase.AiUiState<List<VideoItem>>> = firebaseCoordinator.smartSearchState
    val firebaseSyncError: StateFlow<String?> = firebaseCoordinator.firebaseSyncError
    val isAiTaggingInProgress: StateFlow<Boolean> = firebaseCoordinator.isTaggingInProgress

    fun onFirebaseSignedIn(user: com.google.firebase.auth.FirebaseUser) {
        firebaseCoordinator.onSignedIn(user)
    }

    fun signOutFirebase(context: android.content.Context, onComplete: () -> Unit = {}) {
        firebaseCoordinator.signOut(context, onComplete)
    }

    fun clearFirebaseSyncError() {
        firebaseCoordinator.clearSyncError()
    }

    fun refreshForYouRecommendations(forceRefresh: Boolean = true) {
        firebaseCoordinator.refreshForYouRecommendations(
            forceRefresh = forceRefresh,
            allowInitialGeneration = true
        )
    }

    fun runSmartLibrarySearch(query: String) {
        val combinedSaved = buildList {
            addAll(_watchLaterList.value)
            addAll(_likedVideos.value)
            addAll(_watchHistory.value)
        }.distinctBy { it.id }
        firebaseCoordinator.runSmartLibrarySearch(query, combinedSaved)
    }

    fun clearSmartLibrarySearch() {
        firebaseCoordinator.clearSmartLibrarySearch()
    }

    fun syncAppPreferencesToFirebase() {
        val playbackPrefs = com.example.util.PlaybackPreferences.getInstance(getApplication())
        firebaseCoordinator.onAppPreferencesChanged(
            theme = _themeMode.value.name,
            autoplay = playbackPrefs.autoplayNextVideo.value,
            playbackSpeed = playbackPrefs.defaultSpeed.value.toDouble(),
            defaultQuality = playbackPrefs.defaultResolution.value
        )
    }

    private val _failedSourceLogs = MutableStateFlow<List<com.example.model.FailedSourceLog>>(emptyList())
    val failedSourceLogs: StateFlow<List<com.example.model.FailedSourceLog>> = _failedSourceLogs.asStateFlow()

    private val _showFailedSources = MutableStateFlow<Boolean>(false)
    val showFailedSources: StateFlow<Boolean> = _showFailedSources.asStateFlow()

    fun toggleShowFailedSources() {
        _showFailedSources.value = !_showFailedSources.value
    }

    fun recordFailedSource(log: com.example.model.FailedSourceLog) {
        _failedSourceLogs.value = (_failedSourceLogs.value + log).takeLast(100)
    }

    // Theme & Appearance Settings
    val secureDnsPrefs = com.example.util.SecureDnsPreferences.getInstance(application)
    val isSecureDnsEnabled: StateFlow<Boolean> = secureDnsPrefs.isSecureDnsEnabled
    val isMaxProtection: StateFlow<Boolean> = secureDnsPrefs.isMaxProtection
    val selectedDnsProvider: StateFlow<com.example.util.DnsProvider> = secureDnsPrefs.selectedProvider
    val customDnsUrl: StateFlow<String> = secureDnsPrefs.customDnsUrl

    private val _dnsTestResult = MutableStateFlow<com.example.util.DnsTestResult?>(null)
    val dnsTestResult: StateFlow<com.example.util.DnsTestResult?> = _dnsTestResult.asStateFlow()

    private val _dnsProviderLatencies = MutableStateFlow<Map<com.example.util.DnsProvider, Long>>(emptyMap())
    val dnsProviderLatencies: StateFlow<Map<com.example.util.DnsProvider, Long>> = _dnsProviderLatencies.asStateFlow()

    private val _isTestingDnsLatencies = MutableStateFlow(false)
    val isTestingDnsLatencies: StateFlow<Boolean> = _isTestingDnsLatencies.asStateFlow()

    fun setSecureDnsEnabled(enabled: Boolean) {
        secureDnsPrefs.setSecureDnsEnabled(enabled)
        com.example.util.SecureDnsManager.update(getApplication())
    }

    fun setMaxProtection(max: Boolean) {
        secureDnsPrefs.setMaxProtection(max)
        com.example.util.SecureDnsManager.update(getApplication())
    }

    fun setSelectedDnsProvider(provider: com.example.util.DnsProvider) {
        secureDnsPrefs.setSelectedProvider(provider)
        com.example.util.SecureDnsManager.update(getApplication())
    }

    fun setCustomDnsUrl(url: String) {
        secureDnsPrefs.setCustomDnsUrl(url)
        com.example.util.SecureDnsManager.update(getApplication())
    }

    fun refreshDnsLatencies() {
        viewModelScope.launch {
            _isTestingDnsLatencies.value = true
            _dnsProviderLatencies.value = com.example.util.SecureDnsManager.measureAllProviderLatencies(getApplication())
            _isTestingDnsLatencies.value = false
        }
    }

    fun runDnsDiagnosticTest(testDomain: String = "youtube.com") {
        viewModelScope.launch {
            _dnsTestResult.value = com.example.util.SecureDnsManager.testDnsResolution(getApplication(), testDomain)
        }
    }

    // Always default adult mode to false on fresh app launch
    private val _adultContentEnabled = MutableStateFlow(false)
    val adultContentEnabled: StateFlow<Boolean> = _adultContentEnabled.asStateFlow()

    private val _showThumbnailTags = MutableStateFlow(
        settingsPrefs.getBoolean("show_thumbnail_tags", true)
    )
    val showThumbnailTags: StateFlow<Boolean> = _showThumbnailTags.asStateFlow()

    fun setShowThumbnailTags(show: Boolean) {
        _showThumbnailTags.value = show
        settingsPrefs.edit().putBoolean("show_thumbnail_tags", show).apply()
    }

    private val adultIdsList = listOf(
        "supjav", "supajav", "sextb", "123av", "javtiful", "jav_all", "pornhub", "xvideos", "xnxx", "hellporno", "stripchat", "chaturbate", "cam4", "cammodels",
        "noodlemagazine", "thisvid", "tnaflix", "spankbang", "playvid", "txxx", "eporner", "hanime1", "redtube",
        "xhamster", "beeg", "4tube", "rule34video", "youporn"
    )
    private val normalIdsList = listOf(
        "youtube", "rutube", "olamovies", "tencent", "dailymotion", "bilibili", "archive", "archive_org", "torrent"
    )
    val defaultDisabledProviderIds = emptySet<String>()
    val defaultEnabledNormalIdsList = normalIdsList

    fun setAdultContentEnabled(enabled: Boolean) {
        _adultContentEnabled.value = enabled
        // Keep preference false so cold app launch always starts in normal mode
        settingsPrefs.edit().putBoolean("adult_content_enabled", false).apply()
        val currentSet = _enabledProviderIds.value.toMutableSet()
        if (enabled) {
            // Save current normal providers so they can never be lost
            val normalOnly = currentSet.filter { !isAdultProviderId(it) }.toSet()
            if (normalOnly.isNotEmpty()) {
                settingsPrefs.edit().putStringSet("normal_enabled_provider_ids", normalOnly).apply()
            }
            // Load saved adult providers or defaults
            val savedAdult = settingsPrefs.getStringSet("adult_enabled_provider_ids", null)
            val adultToEnable = if (savedAdult.isNullOrEmpty()) adultIdsList else savedAdult
            currentSet.addAll(adultToEnable)
            currentSet.add("all")
            currentSet.add("xnxx")
            currentSet.add("hellporno")
            currentSet.add("stripchat")
            currentSet.add("chaturbate")
            currentSet.add("supjav")
            if (!isAdultProviderId(_activeProviderId.value) && _activeProviderId.value != "all") {
                _activeProviderId.value = "all"
            }
        } else {
            // When exiting adult mode: Save adult providers state
            val adultOnly = currentSet.filter { isAdultProviderId(it) }.toSet()
            if (adultOnly.isNotEmpty()) {
                settingsPrefs.edit().putStringSet("adult_enabled_provider_ids", adultOnly).apply()
            }
            // Restore normal providers: ALWAYS ensure normal providers are fully enabled and never wiped!
            val savedNormal = settingsPrefs.getStringSet("normal_enabled_provider_ids", null)
            val normalToEnable = if (savedNormal.isNullOrEmpty() || savedNormal.filter { it != "all" && !isAdultProviderId(it) }.isEmpty()) {
                defaultEnabledNormalIdsList
            } else {
                savedNormal.filter { !isAdultProviderId(it) }
            }
            currentSet.addAll(normalToEnable)
            currentSet.add("all")
            // Remove adult providers from the active set
            currentSet.removeAll(adultIdsList.toSet())
            if (isAdultProviderId(_activeProviderId.value)) {
                _activeProviderId.value = "all"
            }
        }
        _enabledProviderIds.value = currentSet
        settingsPrefs.edit().putStringSet("enabled_provider_ids", currentSet).apply()
        refreshProvidersList()
        loadTrending(forceRefresh = true)
    }

    fun toggleProviderEnabled(providerId: String, isEnabled: Boolean) {
        val currentSet = _enabledProviderIds.value.toMutableSet()
        val idsToToggle = when (providerId.lowercase()) {
            "archive_org", "archive", "ia" -> listOf("archive_org", "archive", "ia")
            "tencent", "vqq", "qq", "wetv" -> listOf("tencent", "vqq", "qq", "wetv")
            "bilibili", "bili" -> listOf("bilibili", "bili")
            "youtube", "yt" -> listOf("youtube", "yt")
            "rutube", "rt" -> listOf("rutube", "rt")
            "dailymotion", "dm" -> listOf("dailymotion", "dm")
            "disney", "disneyplus" -> listOf("disney", "disneyplus")
            "hotstar", "jiohotstar", "hotstarseries" -> listOf("hotstar", "jiohotstar", "hotstarseries")
            "hbo", "hbomax", "max" -> listOf("hbo", "hbomax", "max")
            "bun-tel-meg", "bunkr", "telegram", "mega" -> listOf("bun-tel-meg", "bunkr", "telegram", "mega")
            else -> listOf(providerId)
        }

        if (isEnabled) {
            currentSet.addAll(idsToToggle)
        } else {
            currentSet.removeAll(idsToToggle)
            if (idsToToggle.contains(_activeProviderId.value)) {
                _activeProviderId.value = "all"
            }
            // Immediately purge any items matching the disabled provider from trending feed, search, and cache
            _trendingVideos.value = _trendingVideos.value.filter { item ->
                isItemProviderEnabled(item.providerId, currentSet)
            }
            _searchResults.value = _searchResults.value.filter { item ->
                isItemProviderEnabled(item.providerId, currentSet)
            }
            com.example.util.HomeFeedCacheManager.saveCachedFeed(getApplication(), _trendingVideos.value)
        }
        _enabledProviderIds.value = currentSet

        // Persist separately by type so switching modes NEVER corrupts or disables the other
        if (isAdultProviderId(providerId)) {
            val adultOnly = currentSet.filter { isAdultProviderId(it) }.toSet()
            settingsPrefs.edit().putStringSet("adult_enabled_provider_ids", adultOnly).apply()
        } else {
            val normalOnly = currentSet.filter { !isAdultProviderId(it) }.toSet()
            settingsPrefs.edit().putStringSet("normal_enabled_provider_ids", normalOnly).apply()
        }
        settingsPrefs.edit().putStringSet("enabled_provider_ids", currentSet).apply()
        refreshProvidersList()
        loadTrending(forceRefresh = true)
    }

    fun isItemProviderEnabled(itemProviderId: String?, enabledSet: Set<String> = _enabledProviderIds.value): Boolean {
        val pid = (itemProviderId ?: "youtube").lowercase().trim()
        if (pid.isBlank()) return true
        if (enabledSet.contains(pid)) return true
        return enabledSet.any { enabledId ->
            if (enabledId.equals("all", ignoreCase = true)) false
            else com.example.util.SourceTagHelper.matchesProvider(pid, enabledId)
        }
    }

    private val _themeMode = MutableStateFlow(
        try { ThemeMode.valueOf(settingsPrefs.getString("theme_mode", ThemeMode.AMOLED_DARK.name) ?: ThemeMode.AMOLED_DARK.name) } catch (e: Exception) { ThemeMode.AMOLED_DARK }
    )
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _accentColor = MutableStateFlow(
        try { AppAccentColor.valueOf(settingsPrefs.getString("accent_color", AppAccentColor.YELLOW.name) ?: AppAccentColor.YELLOW.name) } catch (e: Exception) { AppAccentColor.YELLOW }
    )
    val accentColor: StateFlow<AppAccentColor> = _accentColor.asStateFlow()

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        settingsPrefs.edit().putString("theme_mode", mode.name).apply()
        syncAppPreferencesToFirebase()
    }

    fun setAccentColor(accent: AppAccentColor) {
        _accentColor.value = accent
        settingsPrefs.edit().putString("accent_color", accent.name).apply()
    }

    // --- Universal Language & Translation Settings ---
    private val _appDisplayLanguage = MutableStateFlow(
        settingsPrefs.getString("app_display_language", "en") ?: "en"
    )
    val appDisplayLanguage: StateFlow<String> = _appDisplayLanguage.asStateFlow()

    private val _autoTranslateMetadata = MutableStateFlow(
        settingsPrefs.getBoolean("auto_translate_metadata", true)
    )
    val autoTranslateMetadata: StateFlow<Boolean> = _autoTranslateMetadata.asStateFlow()

    private val _showOriginalTitles = MutableStateFlow(
        settingsPrefs.getBoolean("show_original_titles", false)
    )
    val showOriginalTitles: StateFlow<Boolean> = _showOriginalTitles.asStateFlow()

    fun setAppDisplayLanguage(lang: String) {
        val validLang = if (lang == "hi") "hi" else "en"
        _appDisplayLanguage.value = validLang
        com.example.util.UiStrings.currentLang = validLang
        settingsPrefs.edit().putString("app_display_language", validLang).apply()
    }

    fun setAutoTranslateMetadata(enabled: Boolean) {
        _autoTranslateMetadata.value = enabled
        settingsPrefs.edit().putBoolean("auto_translate_metadata", enabled).apply()
        if (enabled) {
            triggerBackgroundFeedTranslation()
        }
    }

    fun toggleShowOriginalTitles() {
        val newShow = !_showOriginalTitles.value
        _showOriginalTitles.value = newShow
        settingsPrefs.edit().putBoolean("show_original_titles", newShow).apply()
    }

    fun setShowOriginalTitles(show: Boolean) {
        _showOriginalTitles.value = show
        settingsPrefs.edit().putBoolean("show_original_titles", show).apply()
    }

    fun triggerBackgroundFeedTranslation() {
        if (!_autoTranslateMetadata.value) return
        val db = AppDatabase.getInstance(getApplication())
        viewModelScope.launch(Dispatchers.IO) {
            val currentTrending = _trendingVideos.value
            val translatedTrending = currentTrending.map { item ->
                com.example.util.UniversalTranslator.translateVideoItem(item, db)
            }
            withContext(Dispatchers.Main) {
                _trendingVideos.value = translatedTrending
            }

            val currentSearch = _searchResults.value
            if (currentSearch.isNotEmpty()) {
                val translatedSearch = currentSearch.map { item ->
                    com.example.util.UniversalTranslator.translateVideoItem(item, db)
                }
                withContext(Dispatchers.Main) {
                    _searchResults.value = translatedSearch
                }
            }
        }
    }

    // --- App Opening Animation Engine ---
    enum class OpeningAnimationStyle(
        val id: String,
        val title: String,
        val subtitle: String,
        val badge: String? = null
    ) {
        CLASSIC_BUTTERFLY(
            id = "classic_butterfly",
            title = "Classic 3D Butterfly",
            subtitle = "Cinematic 3D butterfly flap & portal zoom transition"
        );

        companion object {
            fun fromId(id: String?): OpeningAnimationStyle = CLASSIC_BUTTERFLY
        }
    }

    private val _isOpeningAnimationEnabled = MutableStateFlow(
        settingsPrefs.getBoolean("opening_animation_enabled", false)
    )
    val isOpeningAnimationEnabled: StateFlow<Boolean> = _isOpeningAnimationEnabled.asStateFlow()

    private val _showOpeningAnimation = MutableStateFlow(
        settingsPrefs.getBoolean("opening_animation_enabled", false)
    )
    val showOpeningAnimation: StateFlow<Boolean> = _showOpeningAnimation.asStateFlow()

    private val _openingAnimationStyle = MutableStateFlow(
        OpeningAnimationStyle.fromId(
            settingsPrefs.getString("opening_animation_style", OpeningAnimationStyle.CLASSIC_BUTTERFLY.id)
        )
    )
    val openingAnimationStyle: StateFlow<OpeningAnimationStyle> = _openingAnimationStyle.asStateFlow()

    fun dismissOpeningAnimation() {
        _showOpeningAnimation.value = false
    }

    fun replayOpeningAnimation() {
        _showOpeningAnimation.value = true
    }

    fun setOpeningAnimationEnabled(enabled: Boolean) {
        _isOpeningAnimationEnabled.value = enabled
        settingsPrefs.edit().putBoolean("opening_animation_enabled", enabled).apply()
        if (!enabled) {
            _showOpeningAnimation.value = false
        }
    }

    fun setOpeningAnimationStyle(style: OpeningAnimationStyle) {
        _openingAnimationStyle.value = style
        settingsPrefs.edit().putString("opening_animation_style", style.id).apply()
    }

    // --- Battery Saver & Performance Optimization Engine ---
    val batterySaverManager: com.example.util.BatterySaverManager = com.example.util.BatterySaverManager.getInstance(getApplication())
    val isPowerSaveActive: StateFlow<Boolean> = batterySaverManager.isPowerSaveActive
    val batteryLevel: StateFlow<Int> = batterySaverManager.batteryLevel
    val isBatteryCharging: StateFlow<Boolean> = batterySaverManager.isCharging
    val isOsPowerSave: StateFlow<Boolean> = batterySaverManager.isOsPowerSave
    val batterySaverManualEnabled: StateFlow<Boolean> = batterySaverManager.manualEnabled
    val batterySaverAutoOnLow: StateFlow<Boolean> = batterySaverManager.autoOnLowBattery
    val batterySaverLowBatteryThreshold: StateFlow<Int> = batterySaverManager.lowBatteryThreshold
    val batterySaverResolutionCap: StateFlow<String> = batterySaverManager.resolutionCap
    val batterySaverDisableAmbient: StateFlow<Boolean> = batterySaverManager.disableAmbientGlow
    val batterySaverLowPowerTorrent: StateFlow<Boolean> = batterySaverManager.lowPowerTorrent
    val batterySaverDisableAnimations: StateFlow<Boolean> = batterySaverManager.disableAnimations
    val batterySaverPureBlackAmoled: StateFlow<Boolean> = batterySaverManager.pureBlackAmoled
    val batterySaverAudioOnlyForMusic: StateFlow<Boolean> = batterySaverManager.audioOnlyForMusic

    private val _appCacheSizeBytes = MutableStateFlow(0L)
    val appCacheSizeBytes: StateFlow<Long> = _appCacheSizeBytes.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            com.example.recommendation.UserActivityMemory.init(application)
            com.example.util.TimeAndDataManager.init(application)
            _appCacheSizeBytes.value = batterySaverManager.calculateCacheSizeBytes()
        }
    }

    fun refreshAppCacheSize() {
        viewModelScope.launch(Dispatchers.IO) {
            _appCacheSizeBytes.value = batterySaverManager.calculateCacheSizeBytes()
        }
    }

    fun clearAppCache(): Long {
        val freed = batterySaverManager.clearAppCaches()
        _appCacheSizeBytes.value = batterySaverManager.calculateCacheSizeBytes()
        return freed
    }

    fun setBatterySaverManual(enabled: Boolean) {
        batterySaverManager.setManualEnabled(enabled)
    }

    fun setBatterySaverAutoOnLow(enabled: Boolean) {
        batterySaverManager.setAutoOnLowBattery(enabled)
    }

    fun setBatterySaverLowThreshold(threshold: Int) {
        batterySaverManager.setLowBatteryThreshold(threshold)
    }

    fun setBatterySaverResolutionCap(cap: String) {
        batterySaverManager.setResolutionCap(cap)
    }

    fun setBatterySaverDisableAmbient(disabled: Boolean) {
        batterySaverManager.setDisableAmbientGlow(disabled)
    }

    fun setBatterySaverLowPowerTorrent(enabled: Boolean) {
        batterySaverManager.setLowPowerTorrent(enabled)
    }

    fun setBatterySaverDisableAnimations(disabled: Boolean) {
        batterySaverManager.setDisableAnimations(disabled)
    }

    fun setBatterySaverPureBlackAmoled(enabled: Boolean) {
        batterySaverManager.setPureBlackAmoled(enabled)
    }

    fun setBatterySaverAudioOnlyForMusic(enabled: Boolean) {
        batterySaverManager.setAudioOnlyForMusic(enabled)
    }

    val repositories: StateFlow<List<String>> = MutableStateFlow<List<String>>(emptyList()).asStateFlow()
    val extensionStatuses: StateFlow<List<String>> = MutableStateFlow<List<String>>(emptyList()).asStateFlow()

    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _selectedChannelName = MutableStateFlow<String?>(null)
    val selectedChannelName: StateFlow<String?> = _selectedChannelName.asStateFlow()

    private val _selectedChannelAvatarUrl = MutableStateFlow<String?>(null)
    val selectedChannelAvatarUrl: StateFlow<String?> = _selectedChannelAvatarUrl.asStateFlow()

    private val _channelVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    val channelVideos: StateFlow<List<VideoItem>> = _channelVideos.asStateFlow()

    private val _channelDetails = MutableStateFlow<com.example.model.ChannelDetails?>(null)
    val channelDetails: StateFlow<com.example.model.ChannelDetails?> = _channelDetails.asStateFlow()

    private val _isChannelLoading = MutableStateFlow(false)
    val isChannelLoading: StateFlow<Boolean> = _isChannelLoading.asStateFlow()

    private val _videoComments = MutableStateFlow<List<com.example.model.VideoComment>>(emptyList())
    val videoComments: StateFlow<List<com.example.model.VideoComment>> = _videoComments.asStateFlow()

    private val _isCommentsLoading = MutableStateFlow(false)
    val isCommentsLoading: StateFlow<Boolean> = _isCommentsLoading.asStateFlow()

    private val _totalCommentsCount = MutableStateFlow<Long?>(null)
    val totalCommentsCount: StateFlow<Long?> = _totalCommentsCount.asStateFlow()

    private val _commentsContinuation = MutableStateFlow<String?>(null)
    private val _isLoadingMoreComments = MutableStateFlow(false)
    val isLoadingMoreComments: StateFlow<Boolean> = _isLoadingMoreComments.asStateFlow()

    private val _videoReactions = MutableStateFlow<List<VideoItem>>(emptyList())
    val videoReactions: StateFlow<List<VideoItem>> = _videoReactions.asStateFlow()

    private val _isReactionsLoading = MutableStateFlow(false)
    val isReactionsLoading: StateFlow<Boolean> = _isReactionsLoading.asStateFlow()

    private var reactionsJob: Job? = null
    private var lastReactionTitle: String? = null
    fun loadVideoReactions(videoTitle: String?, videoId: String? = null, forceRefresh: Boolean = false) {
        val title = videoTitle?.trim() ?: ""
        if (title.isBlank() || title == "Loading video...") return
        if (!forceRefresh && title == lastReactionTitle && _videoReactions.value.isNotEmpty()) return

        lastReactionTitle = title
        reactionsJob?.cancel()
        reactionsJob = viewModelScope.launch(Dispatchers.IO) {
            _isReactionsLoading.value = true
            try {
                val queries = com.example.util.ReactionHelper.buildReactionSearchQueries(title)
                val discovered = mutableListOf<VideoItem>()

                for (query in queries.take(3)) {
                    when (val res = YouTubeExtractorHelper.searchVideos(query, getApplication())) {
                        is com.example.model.FeedResult.Success -> {
                            val items = res.items.filter { it.id != videoId && com.example.util.ReactionHelper.isReactionVideo(it) }
                            discovered.addAll(items)
                        }
                        else -> {}
                    }
                    if (discovered.size >= 25) break
                }

                if (discovered.isEmpty() && queries.isNotEmpty()) {
                    for (q in queries.take(2)) {
                        when (val fallbackRes = YouTubeExtractorHelper.searchVideos(q, getApplication())) {
                            is com.example.model.FeedResult.Success -> {
                                discovered.addAll(fallbackRes.items.filter { it.id != videoId })
                            }
                            else -> {}
                        }
                        if (discovered.isNotEmpty()) break
                    }
                }

                _videoReactions.value = discovered.distinctBy { it.id }
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadVideoReactions error: ${e.message}")
            } finally {
                _isReactionsLoading.value = false
            }
        }
    }

    private var commentsJob: Job? = null
    fun loadVideoComments(videoId: String, providerId: String? = null, videoTitle: String? = null) {
        commentsJob?.cancel()
        _totalCommentsCount.value = null
        _commentsContinuation.value = null
        commentsJob = viewModelScope.launch(Dispatchers.IO) {
            _isCommentsLoading.value = true
            try {
                val result = com.example.util.CommentExtractorHelper.fetchCommentsResult(
                    videoId = videoId,
                    providerId = providerId,
                    videoTitle = videoTitle
                )
                _videoComments.value = result.comments
                _totalCommentsCount.value = result.totalCommentsCount
                _commentsContinuation.value = result.continuationToken
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadVideoComments error: ${e.message}")
            } finally {
                _isCommentsLoading.value = false
            }
        }
    }

    fun loadMoreComments(videoId: String, providerId: String? = null) {
        val continuation = _commentsContinuation.value
        if (continuation.isNullOrBlank() || _isLoadingMoreComments.value) return

        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingMoreComments.value = true
            try {
                val nextResult = com.example.util.CommentExtractorHelper.fetchMoreYouTubeComments(videoId, continuation)
                if (nextResult.comments.isNotEmpty()) {
                    val combined = (_videoComments.value + nextResult.comments).distinctBy { it.id }
                    _videoComments.value = combined
                    if (nextResult.totalCommentsCount != null && nextResult.totalCommentsCount > 0) {
                        _totalCommentsCount.value = nextResult.totalCommentsCount
                    }
                    _commentsContinuation.value = nextResult.continuationToken
                } else {
                    _commentsContinuation.value = null
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadMoreComments error: ${e.message}")
            } finally {
                _isLoadingMoreComments.value = false
            }
        }
    }

    fun addComment(commentText: String, videoId: String) {
        val text = commentText.trim()
        if (text.isBlank()) return
        val newComment = com.example.model.VideoComment(
            id = "user_cmt_${System.currentTimeMillis()}",
            authorName = "You",
            authorAvatarUrl = "https://images.unsplash.com/photo-1535713875002-d1d0cf377fde?w=150&auto=format&fit=crop&q=80",
            commentText = text,
            timeAgo = "Just now",
            likeCount = 1,
            isLikedByMe = true,
            sourceBadge = "Your Comment"
        )
        _videoComments.value = listOf(newComment) + _videoComments.value
    }

    fun toggleCommentLike(commentId: String) {
        _videoComments.value = _videoComments.value.map { c ->
            if (c.id == commentId) {
                val nowLiked = !c.isLikedByMe
                c.copy(
                    isLikedByMe = nowLiked,
                    likeCount = if (nowLiked) c.likeCount + 1 else (c.likeCount - 1).coerceAtLeast(0)
                )
            } else c
        }
    }

    private val _tvSeasons = MutableStateFlow<List<com.example.model.SeriesSeason>>(emptyList())
    val tvSeasons: StateFlow<List<com.example.model.SeriesSeason>> = _tvSeasons.asStateFlow()

    private val _isResolvingDecryptor = MutableStateFlow(false)
    val isResolvingDecryptor: StateFlow<Boolean> = _isResolvingDecryptor.asStateFlow()

    private val _isSeasonsLoading = MutableStateFlow(false)
    val isSeasonsLoading: StateFlow<Boolean> = _isSeasonsLoading.asStateFlow()

    private var seasonsJob: Job? = null
    fun loadTvSeasons(streamData: StreamData) {
        seasonsJob?.cancel()
        _tvSeasons.value = emptyList()
        _isSeasonsLoading.value = false

        val prov = (streamData.providerId ?: "").lowercase()
        if (prov == "olamovies") {
            val vidLower = streamData.videoId.lowercase()
            val titleLower = streamData.title.lowercase()
            val isOlaSeries = streamData.channelName.contains("Series", ignoreCase = true) ||
                vidLower.contains("/tv-series/") || vidLower.contains("/tv-shows/") ||
                streamData.tags.any { it.equals("series", true) || it.equals("tv", true) } ||
                Regex("""(?i)\b(season\s*\d+|s\d{1,2}(?:-s\d{1,2}|e\d{1,3})?)\b""").containsMatchIn(titleLower)
            if (!isOlaSeries) {
                return
            }

            seasonsJob = viewModelScope.launch(Dispatchers.IO) {
                _isSeasonsLoading.value = true
                try {
                    val parentPath = streamData.videoId.removePrefix("olamovies::").trim()
                    val (cleanTitle, _) = com.example.extractor.OlaMoviesProvider.extractCleanCinemaTitle(streamData.title, parentPath)
                    val resolvedTmdbId = com.example.util.TMDBHelper.resolveTmdbAndImdb(cleanTitle, "tv").first.orEmpty()
                    val tmdbStreamProxy = streamData.copy(
                        videoId = if (resolvedTmdbId.isNotBlank()) "tv_${resolvedTmdbId}" else streamData.videoId,
                        title = cleanTitle.ifBlank { streamData.title },
                        providerId = "tmdb",
                        availableStreamOptions = emptyList(),
                        tags = listOf("series")
                    )
                    val tmdbSeasons = com.example.util.TMDBHelper.fetchTvSeasonsAndEpisodes(tmdbStreamProxy)
                    if (tmdbSeasons.isNotEmpty()) {
                        val mapped = tmdbSeasons.map { season ->
                            season.copy(
                                episodes = season.episodes.map { ep ->
                                    ep.copy(
                                        id = "olamovies_ep::${resolvedTmdbId}::${ep.seasonNumber}::${ep.episodeNumber}::${cleanTitle}::${parentPath}",
                                        providerId = "olamovies"
                                    )
                                }
                            )
                        }
                        _tvSeasons.value = mapped
                    } else {
                        val meta = com.example.extractor.OlaMoviesProvider.getCachedMeta(streamData.videoId)
                        val episodeLinks = meta?.directLinks.orEmpty().filter { dl ->
                            val t = dl.title.lowercase()
                            !t.contains(".zip") && !t.contains("zip [") && !t.startsWith("pack:") && dl.episodeNumber != null
                        }
                        if (episodeLinks.isNotEmpty()) {
                            val grouped = episodeLinks.groupBy { it.seasonNumber ?: 1 }.toSortedMap()
                            _tvSeasons.value = grouped.map { (sNum, dls) ->
                                val epList = dls.distinctBy { it.episodeNumber }.sortedBy { it.episodeNumber }.map { dl ->
                                    val eNum = dl.episodeNumber ?: 1
                                    com.example.model.EpisodeItem(
                                        id = "olamovies_resolve::${dl.link}::${dl.quality} • S%02dE%02d::${meta?.path ?: parentPath}".format(sNum, eNum),
                                        seasonNumber = sNum,
                                        episodeNumber = eNum,
                                        title = dl.title,
                                        durationText = dl.quality,
                                        thumbnailUrl = streamData.thumbnailUrl,
                                        providerId = "olamovies",
                                        viewsText = "OlaMovies",
                                        overview = dl.groupTitle
                                    )
                                }
                                com.example.model.SeriesSeason(
                                    seasonNumber = sNum,
                                    seasonName = "Season $sNum",
                                    episodes = epList
                                )
                            }
                        } else {
                            _tvSeasons.value = emptyList()
                        }
                    }
                } catch (e: Exception) {
                    Log.w("MainViewModel", "OlaMovies loadTvSeasons error: ${e.message}")
                    _tvSeasons.value = emptyList()
                } finally {
                    _isSeasonsLoading.value = false
                }
            }
            return
        }

        val isTorrentOrVega = prov == "torrent" || prov == "vega" || prov.startsWith("vega_") ||
                prov.startsWith("tmdb") || prov == "decryptor" || prov == "vidsrc"
        val isArchive = prov == "archive" || prov == "archive_org" || prov == "archive.org"
        val isArchiveMultiVideo = isArchive && streamData.availableStreamOptions.size > 1

        if (!isTorrentOrVega && !isArchiveMultiVideo) {
            return
        }

        if (isTorrentOrVega) {
            val titleLower = streamData.title.lowercase()
            val isTvSeries = titleLower.contains("season") || titleLower.contains("s0") ||
                    titleLower.contains("s1") || titleLower.contains("s2") ||
                    titleLower.contains("episode") || titleLower.contains("ep0") ||
                    titleLower.contains(" complete ") || streamData.videoId.contains("tv_") ||
                    streamData.videoId.contains(":tv:") || streamData.videoId.contains("/tv/") ||
                    streamData.tags.any { it.equals("series", true) || it.equals("tv", true) }
            if (!isTvSeries) {
                return
            }
        }

        seasonsJob = viewModelScope.launch(Dispatchers.IO) {
            _isSeasonsLoading.value = true
            try {
                val seasons = com.example.util.TMDBHelper.fetchTvSeasonsAndEpisodes(streamData)
                _tvSeasons.value = seasons
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadTvSeasons error: ${e.message}")
                _tvSeasons.value = emptyList()
            } finally {
                _isSeasonsLoading.value = false
            }
        }
    }

    private val _subscriptionVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    val subscriptionVideos: StateFlow<List<VideoItem>> = _subscriptionVideos.asStateFlow()

    private val _isSubscriptionLoading = MutableStateFlow(false)
    val isSubscriptionLoading: StateFlow<Boolean> = _isSubscriptionLoading.asStateFlow()

    private val _isPipMode = MutableStateFlow(false)
    val isPipMode: StateFlow<Boolean> = _isPipMode.asStateFlow()

    fun setPipMode(enabled: Boolean) {
        _isPipMode.value = enabled
    }

    private val adultProviderIds = setOf(
        "supjav", "sextb", "123av", "javtiful", "jav_all", "all_jav", "javplayer", "eporner",
        "pornhub", "xvideos", "xnxx", "hellporno", "stripchat", "4tube", "beeg", "rule34video", "redtube", "xhamster",
        "youporn", "apijav", "hanime1", "cam4", "cammodels",
        "chaturbate", "noodlemagazine", "thisvid", "tnaflix", "spankbang",
        "playvid", "txxx"
    )

    fun isAdultProviderId(providerId: String?): Boolean {
        if (providerId.isNullOrBlank()) return false
        val lower = providerId.lowercase()
        return adultProviderIds.any { lower.contains(it) }
    }

    fun isNormalProvider(providerId: String?): Boolean {
        if (providerId.isNullOrBlank()) return true
        return !isAdultProviderId(providerId)
    }

    fun isAdultVideoItem(item: VideoItem): Boolean {
        if (isAdultProviderId(item.providerId)) return true
        if (isNormalProvider(item.providerId)) return false
        val text = "${item.title} ${item.uploaderName} ${item.description}".lowercase()
        if (com.example.metadata.JavIdParser.isJavCode(item.title) ||
            com.example.util.AdultModelMatcher.isModelInText(text)) {
            return true
        }
        val adultKeywords = listOf("supjav", "sextb", "eporner", "pornhub", "xvideos", "4tube", "beeg", "rule34video", "redtube", "xhamster", "youporn", "apijav", "hanime1", "cam4", "cammodels", "chaturbate", "noodlemagazine", "thisvid", "tnaflix", "spankbang", "playvid", "txxx", "adult", "nsfw", "porn", "xxx", "erotic", "hentai")
        return adultKeywords.any { text.contains(it) }
    }

    fun isAdultSearchQuery(query: String): Boolean {
        if (com.example.metadata.JavIdParser.isJavCode(query) ||
            com.example.util.AdultModelMatcher.isAdultQuery(query)) {
            return true
        }
        val q = query.lowercase()
        val adultKeywords = listOf("supjav", "sextb", "eporner", "pornhub", "xvideos", "4tube", "beeg", "rule34video", "redtube", "xhamster", "youporn", "apijav", "hanime1", "cam4", "cammodels", "chaturbate", "noodlemagazine", "thisvid", "tnaflix", "spankbang", "playvid", "txxx", "adult", "nsfw", "porn", "xxx", "erotic", "hentai")
        return adultKeywords.any { q.contains(it) }
    }
    fun isAdultDownload(entity: OfflineDownloadEntity): Boolean {
        val combined = "${entity.title} ${entity.channelName} ${entity.videoId}".lowercase()
        return isAdultSearchQuery(combined)
    }

    fun isDemoOrPlaceholderVideo(item: VideoItem): Boolean {
        val lowerId = item.id.lowercase()
        val lowerTitle = item.title.lowercase()
        val lowerDesc = (item.description ?: "").lowercase()
        val demoPatterns = listOf(
            "bigbuckbunny", "big buck bunny",
            "elephantsdream", "elephants dream",
            "forbiggerblazes", "for bigger blazes",
            "for bigger escape", "for bigger fun",
            "tears of steel", "tearsofsteel", "sintel"
        )
        return demoPatterns.any { lowerId.contains(it) || lowerTitle.contains(it) || lowerDesc.contains(it) }
    }

    private val _activeProviderId = MutableStateFlow("all")
    val activeProviderId: StateFlow<String> = _activeProviderId.asStateFlow()

    private val _enabledProviderIds = MutableStateFlow<Set<String>>({
        // Cold app launch always defaults to normal non-adult sources
        settingsPrefs.edit().putBoolean("adult_content_enabled", false).apply()
        val removedIds = setOf(
            "vimeo", "twitch", "bigo", "hotstar", "crunchyroll", "sonyliv",
            "amazonminitv", "discoveryplus", "disney", "hbo", "curiositystream",
            "googledrive", "imdb", "mxplayer", "popcorntv", "tubitv", "tubi",
            "decryptor", "tmdb_embed", "vidsrc", "nuvio",
            "bun-tel-meg", "bunkr", "telegram", "mega"
        )
        val baseSet = (setOf("all", "youtube", "rutube", "olamovies", "tencent", "dailymotion", "bilibili", "archive", "archive_org", "torrent") + defaultEnabledNormalIdsList).toMutableSet()
        if (!settingsPrefs.getBoolean("clean_sources_v4", false)) {
            settingsPrefs.edit()
                .putStringSet("enabled_provider_ids", baseSet)
                .putStringSet("normal_enabled_provider_ids", baseSet)
                .putBoolean("clean_sources_v4", true)
                .apply()
        }
        val saved = settingsPrefs.getStringSet("enabled_provider_ids", null)?.filterNot { it in removedIds }?.toSet()
        val savedNormal = settingsPrefs.getStringSet("normal_enabled_provider_ids", null)?.filterNot { it in removedIds }?.toSet()

        val resolved = if (!savedNormal.isNullOrEmpty() && savedNormal.filter { it != "all" && !isAdultProviderId(it) }.isNotEmpty()) {
            val s = savedNormal.filter { !isAdultProviderId(it) }.toMutableSet()
            s.add("all")
            s
        } else if (saved != null && saved.isNotEmpty()) {
            val normalInSaved = saved.filter { pid -> pid != "all" && !isAdultProviderId(pid) }
            val filtered = saved.toMutableSet()
            filtered.add("all")
            if (normalInSaved.isEmpty()) {
                filtered.addAll(baseSet)
            }
            filtered
        } else {
            baseSet
        }
        if (!settingsPrefs.getBoolean("olamovies_enabled_v1", false)) {
            resolved.add("olamovies")
            settingsPrefs.edit()
                .putStringSet("enabled_provider_ids", resolved)
                .putStringSet("normal_enabled_provider_ids", resolved)
                .putBoolean("olamovies_enabled_v1", true)
                .apply()
        }
        if (!settingsPrefs.getBoolean("rutube_enabled_v1", false)) {
            resolved.add("rutube")
            settingsPrefs.edit()
                .putStringSet("enabled_provider_ids", resolved)
                .putStringSet("normal_enabled_provider_ids", resolved)
                .putBoolean("rutube_enabled_v1", true)
                .apply()
        }
        resolved
    }())
    val enabledProviderIds: StateFlow<Set<String>> = _enabledProviderIds.asStateFlow()

    private val _availableProviders = MutableStateFlow<List<ProviderUiItem>>(emptyList())
    val availableProviders: StateFlow<List<ProviderUiItem>> = _availableProviders.asStateFlow()

    val vegaRepository = com.example.vega.VegaProviderRepository(getApplication())
    val installedVegaProviders: StateFlow<List<com.example.vega.InstalledVegaProvider>> = vegaRepository.installedProviders
    val isVegaMasterEnabled: StateFlow<Boolean> = vegaRepository.isVegaMasterEnabled
    val vegaServerUrl: StateFlow<String> = vegaRepository.serverUrl

    private val _availableVegaProviders = MutableStateFlow<List<String>>(com.example.vega.VegaProviderRegistry.getAllProviderIds())
    val availableVegaProviders: StateFlow<List<String>> = _availableVegaProviders.asStateFlow()

    private val _isFetchingVegaProviders = MutableStateFlow(false)
    val isFetchingVegaProviders: StateFlow<Boolean> = _isFetchingVegaProviders.asStateFlow()

    private val _vegaProviderError = MutableStateFlow<String?>(null)
    val vegaProviderError: StateFlow<String?> = _vegaProviderError.asStateFlow()

    private val _providerHealthMap = MutableStateFlow<Map<String, String>>(emptyMap())
    val providerHealthMap: StateFlow<Map<String, String>> = _providerHealthMap.asStateFlow()

    private val _isTestingVegaHealth = MutableStateFlow(false)
    val isTestingVegaHealth: StateFlow<Boolean> = _isTestingVegaHealth.asStateFlow()

    // VidSrc Multi-Server Repository & States
    val vidSrcRepository = com.example.extractor.vidsrc.VidSrcProviderRepository.getInstance(getApplication())
    val installedVidSrcProviders: StateFlow<List<com.example.extractor.vidsrc.InstalledVidSrcProvider>> = vidSrcRepository.installedProviders
    val isVidSrcMasterEnabled: StateFlow<Boolean> = vidSrcRepository.isMasterEnabled
    val availableVidSrcProviders: List<com.example.extractor.vidsrc.VidSrcProviderInfo> = vidSrcRepository.getAllAvailableProviders()
    private val _isTestingVidSrcHealth = MutableStateFlow(false)
    val isTestingVidSrcHealth: StateFlow<Boolean> = _isTestingVidSrcHealth.asStateFlow()
    val vidSrcHealthMap: StateFlow<Map<String, String>> = vidSrcRepository.healthMap

    // Decryptor Multi-Server Repository & States
    val decryptorRepository = com.example.decryptor.DecryptorProviderRepository.getInstance(getApplication())
    val installedDecryptorProviders: StateFlow<List<com.example.decryptor.InstalledDecryptorProvider>> = decryptorRepository.installedProviders
    val isDecryptorMasterEnabled: StateFlow<Boolean> = decryptorRepository.isMasterEnabled
    val availableDecryptorProviders: List<com.example.decryptor.DecryptorProviderInfo> = decryptorRepository.getAllAvailableProviders()
    private val _isTestingDecryptorHealth = MutableStateFlow(false)
    val isTestingDecryptorHealth: StateFlow<Boolean> = _isTestingDecryptorHealth.asStateFlow()
    val decryptorHealthMap: StateFlow<Map<String, String>> = decryptorRepository.healthMap

    // TMDB Embed Multi-Source Repository & States
    val tmdbRepository = com.example.extractor.tmdbembed.TMDBEmbedProviderRepository.getInstance(getApplication())
    val installedTMDBProviders: StateFlow<List<com.example.extractor.tmdbembed.InstalledTMDBProvider>> = tmdbRepository.installedProviders
    val isTMDBMasterEnabled: StateFlow<Boolean> = tmdbRepository.isMasterEnabled
    val availableTMDBProviders: List<com.example.extractor.tmdbembed.TMDBProviderInfo> = tmdbRepository.getAllAvailableProviders()
    private val _isTestingTMDBHealth = MutableStateFlow(false)
    val isTestingTMDBHealth: StateFlow<Boolean> = _isTestingTMDBHealth.asStateFlow()
    val tmdbHealthMap: StateFlow<Map<String, String>> = tmdbRepository.healthMap

    // Nuvio Multi-Source Provider Repository & States
    val nuvioRepository = com.example.extractor.nuvio.NuvioProviderRepository.getInstance(getApplication())
    val installedNuvioProviders: StateFlow<List<com.example.extractor.nuvio.InstalledNuvioProvider>> = nuvioRepository.installedProviders
    val isNuvioMasterEnabled: StateFlow<Boolean> = nuvioRepository.isMasterEnabled
    val availableNuvioProviders: List<com.example.extractor.nuvio.NuvioScraperManifestItem> = nuvioRepository.getAllAvailableProviders()
    val nuvioHealthMap: StateFlow<Map<String, String>> = nuvioRepository.healthMap

    private val _watchProgressMap = MutableStateFlow<Map<String, Float>>(emptyMap())
    val watchProgressMap: StateFlow<Map<String, Float>> = _watchProgressMap.asStateFlow()

    private val _watchPositionMsMap = MutableStateFlow<Map<String, Long>>(emptyMap())
    val watchPositionMsMap: StateFlow<Map<String, Long>> = _watchPositionMsMap.asStateFlow()

    private val _hiddenVideoIds = MutableStateFlow<Set<String>>(
        prefs.getStringSet("hidden_video_ids", emptySet()) ?: emptySet()
    )
    val hiddenVideoIds: StateFlow<Set<String>> = _hiddenVideoIds.asStateFlow()

    private val _notInterestedChannels = MutableStateFlow<Set<String>>(
        prefs.getStringSet("blocked_channels", emptySet()) ?: emptySet()
    )
    val notInterestedChannels: StateFlow<Set<String>> = _notInterestedChannels.asStateFlow()

    private val _notInterestedVideoIds = MutableStateFlow<Set<String>>(
        prefs.getStringSet("hidden_video_ids", emptySet()) ?: emptySet()
    )
    val notInterestedVideoIds: StateFlow<Set<String>> = _notInterestedVideoIds.asStateFlow()

    private val _dislikedVideoIds = MutableStateFlow<Set<String>>(com.example.recommendation.UserActivityMemory.getDislikedVideoIds())
    val dislikedVideoIds: StateFlow<Set<String>> = _dislikedVideoIds.asStateFlow()

    private val _appOpenStreak = MutableStateFlow<Int>(
        settingsPrefs.getInt("app_open_streak_days", 1)
    )
    val appOpenStreak: StateFlow<Int> = _appOpenStreak.asStateFlow()

    private val _longestAppStreak = MutableStateFlow<Int>(
        settingsPrefs.getInt("longest_app_streak_days", 1)
    )
    val longestAppStreak: StateFlow<Int> = _longestAppStreak.asStateFlow()

    fun isBlockedVideo(item: VideoItem): Boolean {
        if (isDemoOrPlaceholderVideo(item)) return true

        val vid = item.id.trim()
        val ch = item.uploaderName?.trim()?.lowercase() ?: ""
        val hidden = _hiddenVideoIds.value
        val notInt = _notInterestedVideoIds.value
        val blockedChans = _notInterestedChannels.value
        val disliked = _dislikedVideoIds.value

        if (vid.isNotEmpty() && (hidden.contains(vid) || notInt.contains(vid) || disliked.contains(vid) || com.example.recommendation.UserActivityMemory.isDisliked(vid))) return true
        if (ch.isNotEmpty() && (blockedChans.contains(ch) || com.example.recommendation.UserActivityMemory.getDislikedChannels().contains(ch))) return true

        // Filter out videos where watched fraction >= 85%
        val watchedFraction = _watchProgressMap.value[vid] ?: 0f
        if (watchedFraction >= 0.85f) return true

        return false
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _activeSearchSanitizedResult = MutableStateFlow<com.example.util.SmartSearchSanitizer.CleanQueryResult?>(null)
    val activeSearchSanitizedResult: StateFlow<com.example.util.SmartSearchSanitizer.CleanQueryResult?> = _activeSearchSanitizedResult.asStateFlow()

    private val _searchSuggestions = MutableStateFlow<List<SearchSuggestionItem>>(emptyList())
    val searchSuggestions: StateFlow<List<SearchSuggestionItem>> = _searchSuggestions.asStateFlow()

    private val _searchResults = MutableStateFlow<List<VideoItem>>(emptyList())
    val searchResults: StateFlow<List<VideoItem>> = combine(
        _searchResults,
        _adultContentEnabled,
        _activeProviderId
    ) { list, adultEnabled, activeProv ->
        val isAdultContext = adultEnabled || isAdultProviderId(activeProv) || isAdultSearchQuery(_searchQuery.value)
        list.filter { item ->
            if (isBlockedVideo(item)) return@filter false
            if (isAdultContext) {
                (isAdultVideoItem(item) || isAdultProviderId(item.providerId)) && !isNormalProvider(item.providerId)
            } else {
                !isAdultVideoItem(item) && !isAdultProviderId(item.providerId)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _searchFilter = MutableStateFlow(SearchFilterState())
    val searchFilter: StateFlow<SearchFilterState> = _searchFilter.asStateFlow()

    private val _directUrlMatchItem = MutableStateFlow<VideoItem?>(null)
    val directUrlMatchItem: StateFlow<VideoItem?> = _directUrlMatchItem.asStateFlow()

    private val _detectedCategoryTags = MutableStateFlow<List<String>>(emptyList())
    val detectedCategoryTags: StateFlow<List<String>> = _detectedCategoryTags.asStateFlow()

    private val _clipboardUrlSuggestion = MutableStateFlow<String?>(null)
    val clipboardUrlSuggestion: StateFlow<String?> = _clipboardUrlSuggestion.asStateFlow()

    fun updateSearchFilter(filter: SearchFilterState) {
        val oldFilter = _searchFilter.value
        _searchFilter.value = filter
        val oldSource = oldFilter.sourceProviderId
        val newSource = filter.sourceProviderId
        val sourceChanged = !newSource.equals(oldSource, ignoreCase = true)
        val cleanId = if (newSource.equals("ALL", ignoreCase = true)) "all" else newSource.lowercase()
        _activeProviderId.value = cleanId
        if (cleanId != "all" && !_enabledProviderIds.value.contains(cleanId)) {
            _enabledProviderIds.value = _enabledProviderIds.value + cleanId
        }
        if (_searchQuery.value.isNotBlank()) {
            if (sourceChanged) {
                // Instantly clear old results from previous source and set searching state
                _searchResults.value = emptyList()
                _isSearching.value = true
                performSearch(_searchQuery.value)
            } else if (filter != oldFilter) {
                performSearch(_searchQuery.value)
            }
        }
    }

    fun setSearchSourceProvider(sourceId: String) {
        updateSearchFilter(_searchFilter.value.copy(sourceProviderId = sourceId))
    }

    fun resetSearchFilter() {
        _searchFilter.value = SearchFilterState()
        _activeProviderId.value = "all"
        if (_searchQuery.value.isNotBlank()) {
            _searchResults.value = emptyList()
            _isSearching.value = true
            performSearch(_searchQuery.value)
        }
    }

    fun checkClipboardForVideoUrl() {
        viewModelScope.launch(Dispatchers.Main) {
            try {
                val clipManager = getApplication<android.app.Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val primaryClip = clipManager?.primaryClip
                if (primaryClip != null && primaryClip.itemCount > 0) {
                    val clipText = primaryClip.getItemAt(0)?.text?.toString()?.trim() ?: ""
                    if (clipText.isNotBlank()) {
                        val analysis = com.example.util.CategoryTagDetector.analyzeQuery(clipText)
                        if (analysis.isUrl) {
                            _clipboardUrlSuggestion.value = clipText
                            return@launch
                        }
                    }
                }
                _clipboardUrlSuggestion.value = null
            } catch (e: Exception) {
                _clipboardUrlSuggestion.value = null
            }
        }
    }

    fun clearClipboardSuggestion() {
        _clipboardUrlSuggestion.value = null
    }

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val initialCachedHomeFeed: List<VideoItem> = try {
        com.example.util.HomeFeedCacheManager.loadCachedFeed(application)
    } catch (_: Exception) {
        emptyList()
    }

    private val _trendingVideos = MutableStateFlow<List<VideoItem>>(initialCachedHomeFeed)
    val trendingVideos: StateFlow<List<VideoItem>> = combine(
        _trendingVideos,
        _adultContentEnabled,
        _activeProviderId
    ) { list, adultEnabled, activeProv ->
        val isAdultContext = adultEnabled || isAdultProviderId(activeProv)
        list.filter { item ->
            if (isBlockedVideo(item)) return@filter false
            if (activeProv != "all") {
                if (isAdultProviderId(activeProv)) {
                    (isAdultVideoItem(item) || isAdultProviderId(item.providerId)) && !isNormalProvider(item.providerId)
                } else {
                    !isAdultVideoItem(item) && !isAdultProviderId(item.providerId)
                }
            } else {
                if (isAdultContext) {
                    (isAdultVideoItem(item) || isAdultProviderId(item.providerId)) && !isNormalProvider(item.providerId)
                } else {
                    !isAdultVideoItem(item) && !isAdultProviderId(item.providerId)
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialCachedHomeFeed)

    private val _isLoadingTrending = MutableStateFlow(initialCachedHomeFeed.isEmpty())
    val isLoadingTrending: StateFlow<Boolean> = _isLoadingTrending.asStateFlow()

    private val _isFeedRefreshing = MutableStateFlow(false)
    val isFeedRefreshing: StateFlow<Boolean> = _isFeedRefreshing.asStateFlow()

    private val playbackDispatcher = Dispatchers.IO.limitedParallelism(12)
    private var feedLoadingJob: kotlinx.coroutines.Job? = null

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore.asStateFlow()

    private val _playerRecommendations = MutableStateFlow<List<VideoItem>>(emptyList())
    val playerRecommendations: StateFlow<List<VideoItem>> = combine(
        _playerRecommendations,
        _adultContentEnabled,
        _activeProviderId
    ) { list, adultEnabled, activeProv ->
        val isAdultContext = adultEnabled || isAdultProviderId(activeProv) || isAdultProviderId(_activeVideoId.value)
        list.filter { item ->
            if (isBlockedVideo(item)) return@filter false
            if (isAdultContext) {
                (isAdultVideoItem(item) || isAdultProviderId(item.providerId)) && !isNormalProvider(item.providerId)
            } else {
                !isAdultVideoItem(item) && !isAdultProviderId(item.providerId)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var playerRecsPage = 1
    private val _isLoadingPlayerRecs = MutableStateFlow(false)
    val isLoadingPlayerRecs: StateFlow<Boolean> = _isLoadingPlayerRecs.asStateFlow()

    private var currentTrendingPage = 1
    private var currentSearchPage = 1

    private val _feedError = MutableStateFlow<FeedErrorDetails?>(null)
    val feedError: StateFlow<FeedErrorDetails?> = _feedError.asStateFlow()

    private val _activeVideoId = MutableStateFlow<String?>(null)
    val activeVideoId: StateFlow<String?> = _activeVideoId.asStateFlow()

    private val _playbackCardOriginY = MutableStateFlow<Float?>(null)
    val playbackCardOriginY: StateFlow<Float?> = _playbackCardOriginY.asStateFlow()

    fun setPlaybackCardOriginY(y: Float?) {
        _playbackCardOriginY.value = y
    }

    private val _activeVideoItem = MutableStateFlow<VideoItem?>(null)
    val activeVideoItem: StateFlow<VideoItem?> = _activeVideoItem.asStateFlow()

    private val _extractionResult = MutableStateFlow<YouTubeExtractorHelper.ExtractionResult?>(null)
    val extractionResult: StateFlow<YouTubeExtractorHelper.ExtractionResult?> = _extractionResult.asStateFlow()

    private val _isExtracting = MutableStateFlow(false)
    val isExtracting: StateFlow<Boolean> = _isExtracting.asStateFlow()

    private val _selectedStreamOption = MutableStateFlow<PlayableStreamOption?>(null)
    val selectedStreamOption: StateFlow<PlayableStreamOption?> = _selectedStreamOption.asStateFlow()

    private val _serverScanState = MutableStateFlow(ServerScanState())
    val serverScanState: StateFlow<ServerScanState> = _serverScanState.asStateFlow()

    fun selectServerNode(nodeId: String) {
        val node = _serverScanState.value.nodes.find { it.id == nodeId }
        if (node?.streamOption != null) {
            _selectedStreamOption.value = node.streamOption
            _serverScanState.value = _serverScanState.value.copy(selectedNodeId = nodeId)
        }
    }

    fun selectServerIndex(index: Int) {
        val currentNode = _serverScanState.value.nodes.getOrNull(index - 1)
        _serverScanState.value = _serverScanState.value.copy(activeServerIndex = index)
        if (currentNode != null) {
            selectServerNode(currentNode.id)
        }
    }

    private val _playbackQueue = MutableStateFlow<List<VideoItem>>(emptyList())
    val playbackQueue: StateFlow<List<VideoItem>> = combine(
        _playbackQueue,
        _hiddenVideoIds,
        _notInterestedVideoIds,
        _notInterestedChannels,
        _adultContentEnabled
    ) { list, hidden, notInt, blockedChans, adultEnabled ->
        list.filter { item ->
            val vid = item.id.trim()
            val ch = item.uploaderName?.trim()?.lowercase() ?: ""
            val isBlocked = (vid.isNotEmpty() && (hidden.contains(vid) || notInt.contains(vid))) ||
                    (ch.isNotEmpty() && blockedChans.contains(ch))
            !isBlocked && (adultEnabled || !isAdultVideoItem(item))
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _watchLaterList = MutableStateFlow<List<VideoItem>>(emptyList())
    val watchLaterList: StateFlow<List<VideoItem>> = combine(
        _watchLaterList,
        _hiddenVideoIds,
        _notInterestedVideoIds,
        _notInterestedChannels,
        _adultContentEnabled
    ) { list, hidden, notInt, blockedChans, adultEnabled ->
        list.filter { item ->
            val vid = item.id.trim()
            val ch = item.uploaderName?.trim()?.lowercase() ?: ""
            val isBlocked = (vid.isNotEmpty() && (hidden.contains(vid) || notInt.contains(vid))) ||
                    (ch.isNotEmpty() && blockedChans.contains(ch))
            !isBlocked && (adultEnabled || !isAdultVideoItem(item))
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Watch History, Watch Progress (YouTube-style red bar), Likes & Dislikes Pattern Understanding
    private val _watchHistory = MutableStateFlow<List<VideoItem>>(emptyList())
    val watchHistory: StateFlow<List<VideoItem>> = combine(
        _watchHistory,
        _hiddenVideoIds,
        _notInterestedVideoIds,
        _notInterestedChannels,
        _adultContentEnabled
    ) { list, hidden, notInt, blockedChans, adultEnabled ->
        list.filter { item ->
            val vid = item.id.trim()
            val ch = item.uploaderName?.trim()?.lowercase() ?: ""
            val isBlocked = (vid.isNotEmpty() && (hidden.contains(vid) || notInt.contains(vid))) ||
                    (ch.isNotEmpty() && blockedChans.contains(ch))
            !isBlocked && (adultEnabled || !isAdultVideoItem(item))
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _likedVideoIds = MutableStateFlow<Set<String>>(emptySet())
    val likedVideoIds: StateFlow<Set<String>> = _likedVideoIds.asStateFlow()

    private val _likedVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    val likedVideos: StateFlow<List<VideoItem>> = _likedVideos.asStateFlow()

    fun markNotInterested(video: VideoItem) {
        val cleanVid = video.id.trim()
        if (cleanVid.isEmpty()) return

        val updatedIds = _hiddenVideoIds.value + cleanVid
        _hiddenVideoIds.value = updatedIds
        _notInterestedVideoIds.value = _notInterestedVideoIds.value + cleanVid
        prefs.edit().putStringSet("hidden_video_ids", updatedIds).apply()

        _trendingVideos.value = _trendingVideos.value.filterNot { it.id == cleanVid }
        _searchResults.value = _searchResults.value.filterNot { it.id == cleanVid }
        _recommendedVideos.value = _recommendedVideos.value.filterNot { it.id == cleanVid }
        _playbackQueue.value = _playbackQueue.value.filterNot { it.id == cleanVid }
        _watchLaterList.value = _watchLaterList.value.filterNot { it.id == cleanVid }
        _watchHistory.value = _watchHistory.value.filterNot { it.id == cleanVid }

        firebaseCoordinator.onNotInterested(video)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                userDataDao.deleteBookmark(cleanVid)
                userDataDao.deleteWatchHistory(cleanVid)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error deleting bookmark/history for not-interested item", e)
            }
        }
        if (_activeVideoId.value == cleanVid) {
            playNextInQueue()
        }
        updateRecommendedVideosAsync()
    }

    fun dontRecommendChannel(video: VideoItem) {
        val cleanChannel = video.uploaderName.trim()
        if (cleanChannel.isBlank()) {
            markNotInterested(video)
            return
        }
        val updatedChans = _notInterestedChannels.value + cleanChannel.lowercase()
        _notInterestedChannels.value = updatedChans
        prefs.edit().putStringSet("blocked_channels", updatedChans).apply()

        _trendingVideos.value = _trendingVideos.value.filterNot { isBlockedVideo(it) }
        _searchResults.value = _searchResults.value.filterNot { isBlockedVideo(it) }
        _recommendedVideos.value = _recommendedVideos.value.filterNot { isBlockedVideo(it) }
        _playbackQueue.value = _playbackQueue.value.filterNot { isBlockedVideo(it) }
        _watchLaterList.value = _watchLaterList.value.filterNot { isBlockedVideo(it) }
        _watchHistory.value = _watchHistory.value.filterNot { isBlockedVideo(it) }

        firebaseCoordinator.onBlockChannel(video)

        if (_activeVideoItem.value?.uploaderName.equals(cleanChannel, ignoreCase = true)) {
            playNextInQueue()
        }
        updateRecommendedVideosAsync()
    }

    fun markNotInterested(videoId: String, channelName: String? = null) {
        val cleanVid = videoId.trim()
        if (cleanVid.isEmpty()) return
        val cleanChannel = channelName?.trim() ?: ""

        val updatedIds = _hiddenVideoIds.value + cleanVid
        _hiddenVideoIds.value = updatedIds
        _notInterestedVideoIds.value = _notInterestedVideoIds.value + cleanVid
        val updatedChans = if (cleanChannel.isNotBlank()) {
            _notInterestedChannels.value + cleanChannel.lowercase()
        } else {
            _notInterestedChannels.value
        }
        _notInterestedChannels.value = updatedChans

        prefs.edit()
            .putStringSet("hidden_video_ids", updatedIds)
            .putStringSet("blocked_channels", updatedChans)
            .apply()

        // 3. Purge immediately from all in-memory lists
        _trendingVideos.value = _trendingVideos.value.filterNot { isBlockedVideo(it) }
        _searchResults.value = _searchResults.value.filterNot { isBlockedVideo(it) }
        _recommendedVideos.value = _recommendedVideos.value.filterNot { isBlockedVideo(it) }
        _playbackQueue.value = _playbackQueue.value.filterNot { isBlockedVideo(it) }
        _watchLaterList.value = _watchLaterList.value.filterNot { isBlockedVideo(it) }
        _watchHistory.value = _watchHistory.value.filterNot { isBlockedVideo(it) }

        val match = (_trendingVideos.value + _searchResults.value + _recommendedVideos.value + _watchHistory.value + listOfNotNull(_activeVideoItem.value))
            .firstOrNull { it.id == cleanVid }
            ?: VideoItem(id = cleanVid, title = cleanVid, uploaderName = cleanChannel)
        firebaseCoordinator.onNotInterested(match)

        // 4. Remove from Room DB bookmarks & history asynchronously
        viewModelScope.launch(Dispatchers.IO) {
            try {
                userDataDao.deleteBookmark(cleanVid)
                userDataDao.deleteWatchHistory(cleanVid)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error deleting bookmark/history for not-interested item", e)
            }
        }

        // 5. If currently playing this video, close or advance player
        if (_activeVideoId.value == cleanVid) {
            playNextInQueue()
        }

        // 6. Update recommendations engine
        updateRecommendedVideosAsync()
    }

    fun removeNotInterested(videoId: String) {
        val cleanVid = videoId.trim()
        if (cleanVid.isEmpty()) return
        val updatedIds = _hiddenVideoIds.value - cleanVid
        _hiddenVideoIds.value = updatedIds
        _notInterestedVideoIds.value = _notInterestedVideoIds.value - cleanVid
        prefs.edit().putStringSet("hidden_video_ids", updatedIds).apply()
        updateRecommendedVideosAsync()
    }

    fun setNotInterestedData(hiddenIds: Set<String>, blockedChannels: Set<String>) {
        _hiddenVideoIds.value = hiddenIds
        _notInterestedVideoIds.value = hiddenIds
        _notInterestedChannels.value = blockedChannels
        _trendingVideos.value = _trendingVideos.value.filterNot { isBlockedVideo(it) }
        _searchResults.value = _searchResults.value.filterNot { isBlockedVideo(it) }
        _recommendedVideos.value = _recommendedVideos.value.filterNot { isBlockedVideo(it) }
        _playbackQueue.value = _playbackQueue.value.filterNot { isBlockedVideo(it) }
        _watchLaterList.value = _watchLaterList.value.filterNot { isBlockedVideo(it) }
        _watchHistory.value = _watchHistory.value.filterNot { isBlockedVideo(it) }
        updateRecommendedVideosAsync()
    }

    /**
     * Serializes all user watch history, bookmarks, liked videos, playlists,
     * dislike preferences, and blocklists into a portable JSON string.
     */
    fun exportUserDataJson(): String {
        val historyEntities = _watchHistory.value.map { video ->
            WatchHistoryEntity(
                videoId = video.id,
                title = video.title ?: video.id,
                channelName = video.uploaderName ?: "",
                thumbnailUrl = video.thumbnailUrl,
                providerId = video.providerId ?: "youtube",
                progressFraction = _watchProgressMap.value[video.id] ?: 0.5f
            )
        }

        val bookmarkEntities = _watchLaterList.value.map { video ->
            com.example.util.SavedVideoTagEnricher.videoItemToBookmarkEntity(video)
        }

        val likedEntities = _likedVideos.value.map { video ->
            LikedVideoEntity(
                videoId = video.id,
                title = video.title ?: video.id,
                channelName = video.uploaderName ?: "",
                thumbnailUrl = video.thumbnailUrl,
                providerId = video.providerId ?: "youtube"
            )
        }

        val playlistEntities = _userPlaylists.value.map { pl ->
            UserPlaylistEntity(
                id = pl.id,
                title = pl.title,
                createdAt = System.currentTimeMillis(),
                videosJson = serializeVideos(pl.videos)
            )
        }

        val backupData = com.example.util.UserDataBackupManager.BackupData(
            watchHistory = historyEntities,
            bookmarks = bookmarkEntities,
            likedVideos = likedEntities,
            dislikedVideoIds = _dislikedVideoIds.value.toList(),
            playlists = playlistEntities,
            hiddenVideoIds = _hiddenVideoIds.value.toList(),
            notInterestedVideoIds = _notInterestedVideoIds.value.toList(),
            notInterestedChannels = _notInterestedChannels.value.toList(),
            recentSearches = _recentSearches.value,
            watchProgressMap = _watchProgressMap.value
        )

        return com.example.util.UserDataBackupManager.exportToJson(backupData)
    }

    /**
     * Imports user profile JSON string, updating Room database, SharedPreferences, and live ViewModel state.
     */
    suspend fun importUserDataJson(jsonString: String): com.example.util.UserDataBackupManager.ImportSummary = withContext(Dispatchers.IO) {
        val backup = com.example.util.UserDataBackupManager.importFromJson(jsonString)

        // 1. Save to Room DB
        backup.watchHistory.forEach { userDataDao.insertWatchHistory(it) }
        backup.bookmarks.forEach { userDataDao.insertBookmark(it) }
        backup.likedVideos.forEach { userDataDao.insertLikedVideo(it) }
        backup.playlists.forEach { userDataDao.insertOrUpdatePlaylist(it) }

        // 2. Update SharedPreferences blocklists
        val updatedHidden = (_hiddenVideoIds.value + backup.hiddenVideoIds + backup.notInterestedVideoIds).toSet()
        val updatedBlockedChans = (_notInterestedChannels.value + backup.notInterestedChannels).toSet()

        prefs.edit()
            .putStringSet("hidden_video_ids", updatedHidden)
            .putStringSet("blocked_channels", updatedBlockedChans)
            .apply()

        // 3. Update State Flows in memory
        _hiddenVideoIds.value = updatedHidden
        _notInterestedVideoIds.value = (_notInterestedVideoIds.value + backup.notInterestedVideoIds).toSet()
        _notInterestedChannels.value = updatedBlockedChans
        _dislikedVideoIds.value = (_dislikedVideoIds.value + backup.dislikedVideoIds).toSet()
        _watchProgressMap.value = _watchProgressMap.value + backup.watchProgressMap

        if (backup.recentSearches.isNotEmpty()) {
            val combinedSearches = (_recentSearches.value + backup.recentSearches).distinct()
            _recentSearches.value = combinedSearches
            saveRecentSearches(combinedSearches)
        }

        // 4. Trigger AI recommendation engine re-calculation
        updateRecommendedVideosAsync()

        com.example.util.UserDataBackupManager.ImportSummary(
            historyCount = backup.watchHistory.size,
            bookmarkCount = backup.bookmarks.size,
            likedCount = backup.likedVideos.size,
            playlistCount = backup.playlists.size,
            blockedChannelsCount = backup.notInterestedChannels.size,
            hiddenCount = backup.hiddenVideoIds.size
        )
    }

    suspend fun restoreGoogleDriveBackup(): Boolean = withContext(Dispatchers.IO) {
        val backup = com.example.util.GoogleDriveSyncManager.restoreFromGoogleDrive(getApplication())
        var totalRestored = 0

        backup.history.forEach { video ->
            userDataDao.insertWatchHistory(
                WatchHistoryEntity(
                    videoId = video.id,
                    title = video.title ?: video.id,
                    channelName = video.uploaderName ?: "",
                    thumbnailUrl = video.thumbnailUrl,
                    providerId = video.providerId ?: "youtube",
                    progressFraction = 0.5f
                )
            )
            totalRestored++
        }

        backup.likedVideos.forEach { video ->
            userDataDao.insertLikedVideo(
                LikedVideoEntity(
                    videoId = video.id,
                    title = video.title ?: video.id,
                    channelName = video.uploaderName ?: "",
                    thumbnailUrl = video.thumbnailUrl,
                    providerId = video.providerId ?: "youtube"
                )
            )
            totalRestored++
        }

        backup.watchLaterList.forEach { video ->
            userDataDao.insertBookmark(
                com.example.util.SavedVideoTagEnricher.videoItemToBookmarkEntity(video)
            )
            totalRestored++
        }

        backup.playlists.forEach { pl ->
            userDataDao.insertOrUpdatePlaylist(
                UserPlaylistEntity(
                    id = pl.id,
                    title = pl.title,
                    createdAt = System.currentTimeMillis(),
                    videosJson = serializeVideos(pl.videos)
                )
            )
            totalRestored++
        }

        val json = com.example.util.GoogleDriveSyncManager.getBackupJson(getApplication())
        if (!json.isNullOrBlank()) {
            try {
                importUserDataJson(json)
            } catch (_: Exception) {}
        }
        totalRestored > 0
    }

    private val _isSearchExpanded = MutableStateFlow(false)
    val isSearchExpanded: StateFlow<Boolean> = _isSearchExpanded.asStateFlow()

    fun setSearchExpanded(expanded: Boolean) {
        _isSearchExpanded.value = expanded
        if (!expanded) {
            searchJob?.cancel()
            suggestionJob?.cancel()
            _isSearching.value = false
            _searchQuery.value = ""
            _searchResults.value = emptyList()
            _searchSuggestions.value = emptyList()
            _directUrlMatchItem.value = null
            _activeSearchSanitizedResult.value = null
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        suggestionJob?.cancel()
        _isSearching.value = false
        _searchQuery.value = ""
        _searchResults.value = emptyList()
        _searchSuggestions.value = emptyList()
        _directUrlMatchItem.value = null
        _isSearchExpanded.value = false
        _activeSearchSanitizedResult.value = null
    }

    private val _recommendedVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    val recommendedVideos: StateFlow<List<VideoItem>> = combine(
        _recommendedVideos,
        _hiddenVideoIds,
        _notInterestedVideoIds,
        _notInterestedChannels,
        _adultContentEnabled
    ) { list, hidden, notInt, blockedChans, adultEnabled ->
        list.filter { item ->
            !isBlockedVideo(item) && (adultEnabled || !isAdultVideoItem(item))
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun updateRecommendedVideosAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _recommendedVideos.value = getRecommendedVideos()
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error updating recommendations", e)
            }
        }
    }

    private var lastRecordedProgressTime = 0L

    fun recordWatchProgress(videoId: String, currentPositionMs: Long, totalDurationMs: Long) {
        val now = System.currentTimeMillis()
        val elapsedWallClockMs = if (lastRecordedProgressTime > 0L) (now - lastRecordedProgressTime).coerceIn(0L, 10000L) else 0L
        if (lastRecordedProgressTime > 0L && now - lastRecordedProgressTime < 1500L) return
        lastRecordedProgressTime = now

        val matchingItem = (_searchResults.value + _trendingVideos.value + _watchHistory.value + listOfNotNull(_activeVideoItem.value)).firstOrNull { it.id == videoId }

        // Live stream or unmetered stream
        if (totalDurationMs <= 0L) {
            if (matchingItem != null && elapsedWallClockMs in 1000L..10000L) {
                com.example.recommendation.UserActivityMemory.recordDwellTime(matchingItem, elapsedWallClockMs, currentPositionMs, 0L, getApplication())
                com.example.util.TimeAndDataManager.recordWatchTime(elapsedWallClockMs / 1000L, matchingItem.providerId)
            }
            return
        }

        if (elapsedWallClockMs in 1000L..10000L) {
            com.example.util.TimeAndDataManager.recordWatchTime(elapsedWallClockMs / 1000L, matchingItem?.providerId)
        }

        val fraction = (currentPositionMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
        val currentFraction = _watchProgressMap.value[videoId] ?: -1f
        if (kotlin.math.abs(fraction - currentFraction) >= 0.01f) {
            _watchProgressMap.value = _watchProgressMap.value + (videoId to fraction)
            _watchPositionMsMap.value = _watchPositionMsMap.value + (videoId to currentPositionMs)
            com.example.util.PlaybackResumeManager.savePosition(getApplication(), videoId, currentPositionMs, totalDurationMs)

            if (matchingItem != null) {
                com.example.recommendation.UserActivityMemory.recordWatchActivity(matchingItem, fraction, currentPositionMs, totalDurationMs, getApplication())
                if (elapsedWallClockMs in 1000L..10000L) {
                    com.example.recommendation.UserActivityMemory.recordDwellTime(matchingItem, elapsedWallClockMs, currentPositionMs, totalDurationMs, getApplication())
                }
            }
            scheduleDebouncedProgressSync(videoId, fraction, matchingItem)
        }
    }

    private var progressSyncJob: Job? = null
    private val pendingProgressUpdates = java.util.concurrent.ConcurrentHashMap<String, Pair<Float, VideoItem?>>()

    private fun scheduleDebouncedProgressSync(videoId: String, fraction: Float, item: VideoItem?) {
        pendingProgressUpdates[videoId] = Pair(fraction, item)
        progressSyncJob?.cancel()
        progressSyncJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(5000L)
            flushPendingProgressSync()
        }
    }

    private suspend fun flushPendingProgressSync() {
        val updates = pendingProgressUpdates.toMap()
        pendingProgressUpdates.clear()
        for ((vid, pair) in updates) {
            val frac = pair.first
            val item = pair.second ?: VideoItem(id = vid, title = vid, uploaderName = "")
            val percent = (frac * 100f).toInt().coerceIn(0, 100)
            firebaseCoordinator.onWatchProgressUpdated(item, percent, updateLastWatched = true)
        }
    }

    fun recordVideoView(video: VideoItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val enriched = if (video.tags.isEmpty()) {
                video.copy(tags = com.example.util.SmartTagExtractor.extractSemanticKeywords(video))
            } else video
            withContext(Dispatchers.Main) {
                val filtered = _watchHistory.value.filterNot { it.id == enriched.id }
                _watchHistory.value = listOf(enriched) + filtered
            }
            val savedFraction = com.example.util.PlaybackResumeManager.getSavedFraction(getApplication(), enriched.id)
            val savedPos = com.example.util.PlaybackResumeManager.getSavedPosition(getApplication(), enriched.id)
            if (savedFraction > 0f || savedPos > 0L) {
                withContext(Dispatchers.Main) {
                    if (savedFraction > 0f) {
                        _watchProgressMap.value = _watchProgressMap.value + (video.id to savedFraction)
                    }
                    if (savedPos > 0L) {
                        _watchPositionMsMap.value = _watchPositionMsMap.value + (video.id to savedPos)
                    }
                }
            }
            // Defer heavy disk DB writes, remote sync and recommendation recalculations
            // by 400ms so they do not compete with the video player enter transition and first frame decoding
            delay(400L)
            val effectiveFraction = _watchProgressMap.value[video.id] ?: savedFraction
            val historyEntity = WatchHistoryEntity(
                videoId = video.id,
                title = video.title ?: video.id,
                channelName = video.uploaderName ?: "",
                thumbnailUrl = video.thumbnailUrl,
                providerId = video.providerId,
                progressFraction = effectiveFraction
            )
            try {
                userDataDao.insertWatchHistory(historyEntity)
                val pct = (effectiveFraction * 100f).toInt().coerceIn(0, 100)
                firebaseCoordinator.onWatchProgressUpdated(enriched, pct, updateLastWatched = true)
            } catch (t: Throwable) {
                Log.e("MainViewModel", "Error saving watch history", t)
            }
            com.example.recommendation.UserActivityMemory.recordWatchActivity(enriched, savedFraction, savedPos, 0L, getApplication())
            updateRecommendedVideosAsync()
        }
    }

    fun removeFromWatchHistory(video: VideoItem) {
        _watchHistory.value = _watchHistory.value.filterNot { it.id == video.id }
        viewModelScope.launch(Dispatchers.IO) {
            userDataDao.deleteWatchHistory(video.id)
        }
    }

    fun clearWatchHistory() {
        _watchHistory.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            userDataDao.clearWatchHistory()
        }
    }

    fun toggleLikeVideo(videoId: String) {
        val current = _likedVideoIds.value
        val matchingItem = (_searchResults.value + _trendingVideos.value + _watchHistory.value + _watchLaterList.value + _playerRecommendations.value + listOfNotNull(_activeVideoItem.value)).firstOrNull { it.id == videoId }
        val itemToSave = matchingItem ?: VideoItem(id = videoId, title = videoId, uploaderName = "")
        if (current.contains(videoId)) {
            _likedVideoIds.value = current - videoId
            _likedVideos.value = _likedVideos.value.filterNot { it.id == videoId }
            com.example.recommendation.UserActivityMemory.removeLike(videoId, getApplication())
            firebaseCoordinator.onReactionChanged(itemToSave, null)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    userDataDao.deleteLikedVideo(videoId)
                } catch (t: Throwable) {
                    Log.e("MainViewModel", "Error deleting liked video", t)
                }
            }
        } else {
            _likedVideoIds.value = current + videoId
            _dislikedVideoIds.value = _dislikedVideoIds.value - videoId
            _likedVideos.value = listOf(itemToSave) + _likedVideos.value.filterNot { it.id == videoId }
            com.example.recommendation.UserActivityMemory.removeDislike(videoId, getApplication())
            com.example.recommendation.UserActivityMemory.recordLike(itemToSave, getApplication())
            firebaseCoordinator.onReactionChanged(itemToSave, "like")
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    userDataDao.insertLikedVideo(
                        LikedVideoEntity(
                            videoId = videoId,
                            title = itemToSave.title ?: videoId,
                            channelName = itemToSave.uploaderName ?: "",
                            thumbnailUrl = itemToSave.thumbnailUrl,
                            providerId = itemToSave.providerId
                        )
                    )
                } catch (t: Throwable) {
                    Log.e("MainViewModel", "Error inserting liked video", t)
                }
            }
        }
        updateRecommendedVideosAsync()
        repersonalizeHomeFeed()
    }

    fun toggleDislikeVideo(videoId: String) {
        val current = _dislikedVideoIds.value
        val matchingItem = (_searchResults.value + _trendingVideos.value + _watchHistory.value + _watchLaterList.value + _playerRecommendations.value + listOfNotNull(_activeVideoItem.value)).firstOrNull { it.id == videoId }
        val itemToDislike = matchingItem ?: VideoItem(id = videoId, title = videoId, uploaderName = "")
        if (current.contains(videoId)) {
            _dislikedVideoIds.value = current - videoId
            com.example.recommendation.UserActivityMemory.removeDislike(videoId, getApplication())
            firebaseCoordinator.onReactionChanged(itemToDislike, null)
        } else {
            _dislikedVideoIds.value = current + videoId
            _likedVideoIds.value = _likedVideoIds.value - videoId
            _likedVideos.value = _likedVideos.value.filterNot { it.id == videoId }
            com.example.recommendation.UserActivityMemory.removeLike(videoId, getApplication())
            com.example.recommendation.UserActivityMemory.recordDislike(itemToDislike, getApplication())
            firebaseCoordinator.onReactionChanged(itemToDislike, "dislike")
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    userDataDao.deleteLikedVideo(videoId)
                } catch (t: Throwable) {
                    Log.e("MainViewModel", "Error deleting liked video", t)
                }
            }
            // Instantly remove disliked video from visible recommendations
            _playerRecommendations.value = _playerRecommendations.value.filterNot { it.id == videoId }
            _recommendedVideos.value = _recommendedVideos.value.filterNot { it.id == videoId }
            _trendingVideos.value = _trendingVideos.value.filterNot { it.id == videoId }
        }
        updateRecommendedVideosAsync()
        repersonalizeHomeFeed()
    }

    fun setLikedVideoIds(ids: Set<String>) {
        _likedVideoIds.value = ids
    }

    fun setDislikedVideoIds(ids: Set<String>) {
        _dislikedVideoIds.value = ids
    }

    fun setWatchProgressMap(map: Map<String, Float>) {
        _watchProgressMap.value = map
    }

    fun setWatchHistory(history: List<VideoItem>) {
        _watchHistory.value = history
    }

    fun setRecentSearches(searches: List<String>) {
        _recentSearches.value = searches
        saveRecentSearches(searches)
        refreshSearchDrivenRecommendations()
        repersonalizeHomeFeed()
    }

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
        saveRecentSearches(emptyList())
    }

    fun clearHistory() {
        clearWatchHistory()
    }

    fun setWatchLaterList(list: List<VideoItem>) {
        _watchLaterList.value = list
    }

    fun setUserPlaylists(playlists: List<UserPlaylist>) {
        _userPlaylists.value = playlists
    }

    /**
     * Smart Multi-Signal Recommendation Engine Pipeline:
     * Ranks videos using multi-signal taste vectors, completion ratios,
     * search intent & search tokens, subscribed creators affinity, time-of-day circadian learning, and channel diversity caps.
     */
    private fun getLiveTasteVector(candidatePool: List<VideoItem> = emptyList()): com.example.recommendation.SmartRecommendationEngine.TasteVector {
        return com.example.recommendation.SmartRecommendationEngine.computeTasteVector(
            watchHistory = _watchHistory.value,
            watchProgressMap = _watchProgressMap.value,
            likedVideoIds = _likedVideoIds.value,
            dislikedVideoIds = _dislikedVideoIds.value,
            bookmarks = _watchLaterList.value,
            notInterestedChannels = _notInterestedChannels.value,
            recentSearches = _recentSearches.value,
            watchPositionMsMap = _watchPositionMsMap.value,
            userPlaylists = _userPlaylists.value,
            candidatePool = candidatePool,
            subscribedChannels = _subscribedChannels.value,
            likedVideos = _likedVideos.value
        )
    }

    /**
     * Dynamically repersonalizes the home screen feed when user likes, dislikes,
     * watches, searches, subscribes, or saves videos, mirroring the official YouTube app.
     */
    fun repersonalizeHomeFeed() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val adultEnabled = _adultContentEnabled.value
                val current = _trendingVideos.value
                val freshDiscovered = mutableListOf<VideoItem>()

                // 1. Proactively query fresh videos for latest subscribed creators
                val topSubs = _subscribedChannels.value.take(4)
                for (sub in topSubs) {
                    try {
                        val results = YouTubeExtractorHelper.searchYouTube(sub.name, getApplication()).take(5)
                        freshDiscovered.addAll(results)
                    } catch (_: Exception) {}
                }

                // 2. Proactively query fresh videos for latest searches
                val latestSearch = _recentSearches.value.firstOrNull { it.isNotBlank() }
                if (!latestSearch.isNullOrBlank()) {
                    try {
                        val searchResults = if (adultEnabled) {
                            com.example.extractor.MultiSourceProvider.search(getApplication(), "xnxx", latestSearch, 6)
                        } else {
                            YouTubeExtractorHelper.searchYouTube(latestSearch, getApplication()).take(6)
                        }
                        freshDiscovered.addAll(searchResults)
                    } catch (_: Exception) {}
                }

                // 3. Proactively query fresh videos for recently liked creators / topics
                val latestLiked = _likedVideos.value.take(3)
                for (liked in latestLiked) {
                    if (liked.uploaderName.isNotBlank() && liked.uploaderName != "YouTube") {
                        try {
                            val channelVideos = YouTubeExtractorHelper.searchYouTube(liked.uploaderName, getApplication()).take(4)
                            freshDiscovered.addAll(channelVideos)
                        } catch (_: Exception) {}
                    }
                }

                // 4. Proactively query fresh videos for recently watched video topic
                val latestWatched = _watchHistory.value.firstOrNull()
                if (latestWatched != null && latestWatched.title.isNotBlank()) {
                    val cleanKeywords = com.example.util.SmartTagExtractor.extractSemanticKeywords(latestWatched).take(2).joinToString(" ")
                    if (cleanKeywords.isNotBlank()) {
                        try {
                            val topicVideos = YouTubeExtractorHelper.searchYouTube(cleanKeywords, getApplication()).take(5)
                            freshDiscovered.addAll(topicVideos)
                        } catch (_: Exception) {}
                    }
                }

                val candidatePool = (freshDiscovered + current + _subscriptionVideos.value.take(15) + _searchDrivenRecommendations.value.take(10))
                    .distinctBy { (it.providerId ?: "") + "_" + it.id }
                    .filterNot { isBlockedVideo(it) }
                    .filter {
                        if (adultEnabled) (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                        else !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                    }

                val taste = getLiveTasteVector(candidatePool = candidatePool)
                val ranked = com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
                    candidates = candidatePool,
                    tasteVector = taste,
                    activeVideo = null,
                    blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value + _dislikedVideoIds.value + com.example.recommendation.UserActivityMemory.getDislikedVideoIds(),
                    blockedChannels = _notInterestedChannels.value + com.example.recommendation.UserActivityMemory.getDislikedChannels()
                )
                if (ranked.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        _trendingVideos.value = ranked
                        _recommendedVideos.value = ranked.take(25)
                    }
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "repersonalizeHomeFeed error", e)
            }
        }
    }

    fun getRecommendedVideos(): List<VideoItem> {
        val allAvailable = (_trendingVideos.value + _searchResults.value + _searchDrivenRecommendations.value)
            .distinctBy { (it.providerId ?: "") + "_" + it.id }
            .filterNot { isBlockedVideo(it) }
        if (allAvailable.isEmpty()) return emptyList()

        val tasteVector = getLiveTasteVector(candidatePool = allAvailable)

        val ranked = com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
            candidates = allAvailable,
            tasteVector = tasteVector,
            activeVideo = _activeVideoItem.value,
            blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value,
            blockedChannels = _notInterestedChannels.value
        )

        return ranked.take(25)
    }

    /**
     * Re-ranks any candidate video list (e.g. Home Feed or Search) using the user's live taste vector with search intent awareness.
     */
    fun rankFeedWithRecommendations(rawList: List<VideoItem>): List<VideoItem> {
        if (rawList.isEmpty()) return emptyList()
        val tasteVector = getLiveTasteVector(candidatePool = rawList)

        return com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
            candidates = rawList,
            tasteVector = tasteVector,
            activeVideo = null,
            blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value,
            blockedChannels = _notInterestedChannels.value
        )
    }

    /**
     * Retrieves the current user AI taste profile summary based on all tracked signals.
     */
    fun getUserTasteSummary(): com.example.recommendation.SmartRecommendationEngine.TasteSummary {
        val tasteVector = getLiveTasteVector()
        return com.example.recommendation.SmartRecommendationEngine.buildTasteSummary(tasteVector)
    }

    // Contextual Search-Driven Recommendations for Home Screen
    private val _searchDrivenRecommendations = MutableStateFlow<List<VideoItem>>(emptyList())
    val searchDrivenRecommendations: StateFlow<List<VideoItem>> = _searchDrivenRecommendations.asStateFlow()

    private val _latestSearchIntent = MutableStateFlow<String?>(null)
    val latestSearchIntent: StateFlow<String?> = _latestSearchIntent.asStateFlow()

    private var searchRecsJob: kotlinx.coroutines.Job? = null

    fun refreshSearchDrivenRecommendations() {
        searchRecsJob?.cancel()
        searchRecsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val latest = _recentSearches.value.firstOrNull { q ->
                    q.isNotBlank() &&
                    !q.startsWith("http://", ignoreCase = true) &&
                    !q.startsWith("https://", ignoreCase = true) &&
                    !q.startsWith("www.", ignoreCase = true) &&
                    !q.startsWith("Link", ignoreCase = true) &&
                    !q.contains("copy link", ignoreCase = true) &&
                    !q.contains("how to copy", ignoreCase = true)
                } ?: _directUrlMatchItem.value?.let { v ->
                    val clean = v.title.replace(Regex("(?i)\\[.*?\\]|\\(.*?\\)|official music video|official video|full movie|hd|4k|1080p"), "").trim()
                    if (clean.isNotBlank() && !clean.contains("Direct Video Link", ignoreCase = true)) clean else v.uploaderName
                }?.takeIf { it.isNotBlank() && !it.contains("Verified", ignoreCase = true) }

                if (latest.isNullOrBlank()) {
                    _searchDrivenRecommendations.value = emptyList()
                    _latestSearchIntent.value = null
                    return@launch
                }

                _latestSearchIntent.value = latest

                // Proactively discover related media across providers matching current context
                val discovered = mutableListOf<VideoItem>()
                val isAdultContext = isAdultProviderId(_activeProviderId.value) || (_adultContentEnabled.value && isAdultSearchQuery(latest))
                val enabledSet = _enabledProviderIds.value

                if (isAdultContext) {
                    // Adult mode recommendations: query ENABLED adult providers only
                    if (enabledSet.contains("eporner")) {
                        try {
                            val epItems = com.example.extractor.EpornerProvider.search(latest, 8)
                            discovered.addAll(epItems)
                        } catch (_: Exception) {}
                    }

                    if (enabledSet.contains("spankbang")) {
                        try {
                            val sbItems = com.example.extractor.SpankBangProvider.search(latest, 1).take(6)
                            discovered.addAll(sbItems)
                        } catch (_: Exception) {}
                    }

                    if (enabledSet.contains("xnxx")) {
                        try {
                            val xnItems = com.example.extractor.XnxxProvider.search(latest, 1).take(6)
                            discovered.addAll(xnItems)
                        } catch (_: Exception) {}
                    }

                    if (enabledSet.contains("hellporno")) {
                        try {
                            val hpItems = com.example.extractor.HellPornoProvider.search(latest, 1).take(6)
                            discovered.addAll(hpItems)
                        } catch (_: Exception) {}
                    }
                } else {
                    // Normal mode recommendations: query ENABLED normal providers only (YouTube, TMDB, Archive)
                    if (enabledSet.contains("youtube")) {
                        try {
                            val ytItems = com.example.extractor.YouTubeExtractorHelper.searchYouTube(latest, getApplication())
                            discovered.addAll(ytItems.take(8))
                        } catch (e: Exception) {
                            Log.w("MainViewModel", "Search recs YT error", e)
                        }
                    }

                    if (enabledSet.contains("tmdb")) {
                        try {
                            val tmdbItems = com.example.extractor.MultiSourceProvider.search(getApplication(), "tmdb", latest, 6)
                            discovered.addAll(tmdbItems)
                        } catch (_: Exception) {}
                    }

                    if (enabledSet.contains("archive_org")) {
                        try {
                            val archiveItems = com.example.extractor.ArchiveOrgProvider.search(latest, 1)
                            discovered.addAll(archiveItems.take(4))
                        } catch (_: Exception) {}
                    }
                }

                val cleanFiltered = discovered
                    .filterNot { isBlockedVideo(it) }
                    .filter {
                        if (isAdultContext) {
                            (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                        } else {
                            !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                        }
                    }
                    .distinctBy { (it.providerId ?: "") + "_" + it.id }

                val tasteVector = getLiveTasteVector(candidatePool = cleanFiltered)

                val ranked = com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
                    candidates = cleanFiltered,
                    tasteVector = tasteVector,
                    blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value,
                    blockedChannels = _notInterestedChannels.value
                )

                _searchDrivenRecommendations.value = ranked.take(12)
            } catch (e: Exception) {
                Log.w("MainViewModel", "Failed to refresh search recommendations", e)
            }
        }
    }

    private val _userPlaylists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val userPlaylists: StateFlow<List<UserPlaylist>> = _userPlaylists.asStateFlow()

    fun addToQueue(video: VideoItem) {
        if (_activeVideoId.value == null || !com.example.ui.player.GlobalPlayerManager.hasLoadedMedia()) {
            playVideo(video.id, video.providerId)
        } else {
            // Append to end of Media3 ConcatenatingMediaSource queue without duplicates
            _playbackQueue.value = _playbackQueue.value.filterNot { it.id == video.id } + video
            com.example.ui.player.GlobalPlayerManager.addToQueue(video)
        }
    }

    fun addPlaylistToQueue(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        if (_activeVideoId.value == null || !com.example.ui.player.GlobalPlayerManager.hasLoadedMedia()) {
            val first = videos.first()
            playVideo(first.id, first.providerId)
            if (videos.size > 1) {
                val remaining = videos.drop(1)
                _playbackQueue.value = _playbackQueue.value + remaining
                com.example.ui.player.GlobalPlayerManager.addPlaylistToQueue(remaining)
            }
        } else {
            _playbackQueue.value = _playbackQueue.value + videos
            com.example.ui.player.GlobalPlayerManager.addPlaylistToQueue(videos)
        }
    }

    fun playNextInQueue(video: VideoItem) {
        if (_activeVideoId.value == null || !com.example.ui.player.GlobalPlayerManager.hasLoadedMedia()) {
            playVideo(video.id, video.providerId)
        } else {
            // Insert at front of Media3 queue without duplicates
            _playbackQueue.value = listOf(video) + _playbackQueue.value.filterNot { it.id == video.id }
            com.example.ui.player.GlobalPlayerManager.playNextInQueue(video)
        }
    }

    fun playFromQueue(video: VideoItem) {
        val currentQueue = _playbackQueue.value
        val idx = currentQueue.indexOfFirst { it.id == video.id }
        if (idx != -1) {
            val nextQueue = currentQueue.filterNot { it.id == video.id }
            _playbackQueue.value = nextQueue
            com.example.ui.player.GlobalPlayerManager.skipToQueueIndex(idx + 1)
        } else {
            playVideo(video.id, video.providerId)
        }
    }

    fun removeFromQueue(video: VideoItem) {
        _playbackQueue.value = _playbackQueue.value.filterNot { it.id == video.id }
        com.example.ui.player.GlobalPlayerManager.removeFromQueue(video)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val list = _playbackQueue.value.toMutableList()
        if (fromIndex in list.indices && toIndex in list.indices) {
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            _playbackQueue.value = list
            com.example.ui.player.GlobalPlayerManager.moveQueueItem(fromIndex + 1, toIndex + 1)
        }
    }

    fun clearQueue() {
        _playbackQueue.value = emptyList()
        com.example.ui.player.GlobalPlayerManager.clearQueue()
    }

    fun rescanSavedVideoTags() {
        com.example.util.SavedVideoTagEnricher.runBatchEnrichmentIfNeeded(
            context = getApplication(),
            forceRescan = true
        )
    }

    fun addToWatchLater(video: VideoItem) {
        val enriched = com.example.util.SmartTagExtractor.applyClassification(
            video,
            source = video.tagSource ?: "rule"
        )
        val existingIndex = _watchLaterList.value.indexOfFirst { it.id == enriched.id }
        if (existingIndex < 0) {
            _watchLaterList.value = listOf(enriched) + _watchLaterList.value
            com.example.recommendation.UserActivityMemory.recordBookmark(enriched, getApplication())
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    userDataDao.insertBookmark(
                        com.example.util.SavedVideoTagEnricher.videoItemToBookmarkEntity(enriched)
                    )
                    // Enrich once in background using NewPipe StreamInfo (tags, category, description, duration)
                    com.example.util.SavedVideoTagEnricher.enqueueBookmarkEnrichment(
                        context = getApplication(),
                        video = enriched
                    )
                    firebaseCoordinator.onWatchLaterChanged(enriched, isAdded = true)
                } catch (t: Throwable) {
                    Log.e("MainViewModel", "Error adding to Watch Later", t)
                }
            }
            repersonalizeHomeFeed()
        } else {
            // Update existing bookmark metadata/poster if changed
            val currentList = _watchLaterList.value.toMutableList()
            currentList[existingIndex] = enriched
            _watchLaterList.value = currentList
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val existing = userDataDao.getBookmarkById(enriched.id)
                    userDataDao.insertBookmark(
                        com.example.util.SavedVideoTagEnricher.videoItemToBookmarkEntity(
                            video = enriched,
                            existingTimestamp = existing?.timestamp
                        )
                    )
                    firebaseCoordinator.onWatchLaterChanged(enriched, isAdded = true)
                } catch (_: Throwable) {}
            }
        }
    }

    fun isExploreMediaSaved(mediaId: String): Boolean {
        return _watchLaterList.value.any { it.id == mediaId }
    }

    fun toggleSaveExploreMedia(item: com.example.model.ExploreMediaItem) {
        val isAlreadySaved = isExploreMediaSaved(item.id)
        if (isAlreadySaved) {
            val existingItem = _watchLaterList.value.firstOrNull { it.id == item.id }
                ?: VideoItem(id = item.id, title = item.title, uploaderName = item.mediaType.label)
            _watchLaterList.value = _watchLaterList.value.filterNot { it.id == item.id }
            viewModelScope.launch(Dispatchers.IO) {
                userDataDao.deleteBookmark(item.id)
                firebaseCoordinator.onWatchLaterChanged(existingItem, isAdded = false)
            }
        } else {
            val baseItem = VideoItem(
                id = item.id,
                title = item.title,
                uploaderName = "${item.mediaType.label} • ${if (item.releaseYear.isNotBlank()) item.releaseYear else "Popular"}",
                thumbnailUrl = item.posterUrl ?: item.backdropUrl,
                providerId = item.source.name.lowercase(),
                description = item.overview
            )
            val videoItem = com.example.util.SmartTagExtractor.applyClassification(baseItem, source = "enriched")
            _watchLaterList.value = listOf(videoItem) + _watchLaterList.value.filterNot { it.id == item.id }
            com.example.recommendation.UserActivityMemory.recordBookmark(videoItem, getApplication())
            viewModelScope.launch(Dispatchers.IO) {
                userDataDao.insertBookmark(
                    com.example.util.SavedVideoTagEnricher.videoItemToBookmarkEntity(videoItem)
                )
                firebaseCoordinator.onWatchLaterChanged(videoItem, isAdded = true)
            }
        }
    }

    fun removeFromWatchLater(video: VideoItem) {
        _watchLaterList.value = _watchLaterList.value.filter { it.id != video.id }
        viewModelScope.launch(Dispatchers.IO) {
            userDataDao.deleteBookmark(video.id)
            firebaseCoordinator.onWatchLaterChanged(video, isAdded = false)
        }
    }

    fun removeWatchedFromWatchLater() {
        val historyIds = _watchHistory.value.map { it.id }.toSet()
        val progressMap = _watchProgressMap.value
        val toRemove = _watchLaterList.value.filter { video ->
            val prog = progressMap[video.id] ?: 0f
            prog >= 0.85f || historyIds.contains(video.id)
        }
        if (toRemove.isNotEmpty()) {
            val toRemoveIds = toRemove.map { it.id }.toSet()
            _watchLaterList.value = _watchLaterList.value.filterNot { toRemoveIds.contains(it.id) }
            viewModelScope.launch(Dispatchers.IO) {
                toRemove.forEach {
                    userDataDao.deleteBookmark(it.id)
                    firebaseCoordinator.onWatchLaterChanged(it, isAdded = false)
                }
            }
        }
    }

    fun removeUnavailableFromWatchLater() {
        val toRemove = _watchLaterList.value.filter { video ->
            video.id.isBlank() || video.title.isNullOrBlank() || isBlockedVideo(video)
        }
        if (toRemove.isNotEmpty()) {
            val toRemoveIds = toRemove.map { it.id }.toSet()
            _watchLaterList.value = _watchLaterList.value.filterNot { toRemoveIds.contains(it.id) }
            viewModelScope.launch(Dispatchers.IO) {
                toRemove.forEach {
                    userDataDao.deleteBookmark(it.id)
                    firebaseCoordinator.onWatchLaterChanged(it, isAdded = false)
                }
            }
        }
    }

    fun clearWatchLater() {
        val prev = _watchLaterList.value
        _watchLaterList.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            userDataDao.clearBookmarks()
            prev.forEach { firebaseCoordinator.onWatchLaterChanged(it, isAdded = false) }
        }
    }

    fun setWatchLaterOrder(reorderedList: List<VideoItem>) {
        _watchLaterList.value = reorderedList
    }

    fun removeWatchedFromPlaylist(playlistId: String) {
        val historyIds = _watchHistory.value.map { it.id }.toSet()
        val progressMap = _watchProgressMap.value
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                val updatedVideos = pl.videos.filterNot { video ->
                    val prog = progressMap[video.id] ?: 0f
                    prog >= 0.85f || historyIds.contains(video.id)
                }
                val updated = pl.copy(videos = updatedVideos)
                viewModelScope.launch(Dispatchers.IO) {
                    val vJson = serializeVideos(updated.videos)
                    userDataDao.insertOrUpdatePlaylist(
                        UserPlaylistEntity(id = playlistId, title = pl.title, videosJson = vJson)
                    )
                    firebaseCoordinator.onPlaylistUpserted(playlistId, pl.title, "", updated.videos.map { it.id })
                }
                updated
            } else pl
        }
    }

    fun removeUnavailableFromPlaylist(playlistId: String) {
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                val updatedVideos = pl.videos.filterNot { video ->
                    video.id.isBlank() || video.title.isNullOrBlank() || isBlockedVideo(video)
                }
                val updated = pl.copy(videos = updatedVideos)
                viewModelScope.launch(Dispatchers.IO) {
                    val vJson = serializeVideos(updated.videos)
                    userDataDao.insertOrUpdatePlaylist(
                        UserPlaylistEntity(id = playlistId, title = pl.title, videosJson = vJson)
                    )
                    firebaseCoordinator.onPlaylistUpserted(playlistId, pl.title, "", updated.videos.map { it.id })
                }
                updated
            } else pl
        }
    }

    fun clearPlaylist(playlistId: String) {
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                val updated = pl.copy(videos = emptyList())
                viewModelScope.launch(Dispatchers.IO) {
                    userDataDao.insertOrUpdatePlaylist(
                        UserPlaylistEntity(id = playlistId, title = pl.title, videosJson = "[]")
                    )
                    firebaseCoordinator.onPlaylistUpserted(playlistId, pl.title, "", emptyList())
                }
                updated
            } else pl
        }
    }

    fun reorderPlaylist(playlistId: String, newVideos: List<VideoItem>) {
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                val updated = pl.copy(videos = newVideos)
                viewModelScope.launch(Dispatchers.IO) {
                    val vJson = serializeVideos(updated.videos)
                    userDataDao.insertOrUpdatePlaylist(
                        UserPlaylistEntity(id = playlistId, title = pl.title, videosJson = vJson)
                    )
                    firebaseCoordinator.onPlaylistUpserted(playlistId, pl.title, "", updated.videos.map { it.id })
                }
                updated
            } else pl
        }
    }

    fun createPlaylist(title: String) {
        val newId = System.currentTimeMillis().toString()
        val newPl = UserPlaylist(id = newId, title = title, videos = emptyList())
        _userPlaylists.value = _userPlaylists.value + newPl
        viewModelScope.launch(Dispatchers.IO) {
            userDataDao.insertOrUpdatePlaylist(
                UserPlaylistEntity(id = newId, title = title, videosJson = "[]")
            )
            firebaseCoordinator.onPlaylistUpserted(newId, title, "", emptyList())
        }
    }

    fun createPlaylistWithVideo(title: String, video: VideoItem) {
        val enriched = com.example.util.SmartTagExtractor.applyClassification(
            video,
            source = video.tagSource ?: "rule"
        )
        val newId = System.currentTimeMillis().toString()
        val newPl = UserPlaylist(id = newId, title = title, videos = listOf(enriched))
        _userPlaylists.value = _userPlaylists.value + newPl
        com.example.recommendation.UserActivityMemory.recordPlaylistAdd(enriched, title, getApplication())
        viewModelScope.launch(Dispatchers.IO) {
            val vJson = serializeVideos(newPl.videos)
            userDataDao.insertOrUpdatePlaylist(
                UserPlaylistEntity(id = newId, title = title, videosJson = vJson)
            )
            com.example.util.SavedVideoTagEnricher.enqueuePlaylistVideoEnrichment(
                context = getApplication(),
                playlistId = newId,
                video = enriched
            )
            firebaseCoordinator.onPlaylistUpserted(newId, title, "", newPl.videos.map { it.id })
        }
        updateRecommendedVideosAsync()
        repersonalizeHomeFeed()
    }

    /**
     * Atomically adds [video] to the first existing playlist or creates a new playlist with [video]
     * in a single local DB and Firestore write, avoiding concurrent create+append races.
     */
    fun saveToDefaultOrFirstPlaylist(video: VideoItem, defaultTitle: String = "Favorites") {
        val current = _userPlaylists.value
        if (current.isNotEmpty()) {
            addToPlaylist(current.first().id, video)
            return
        }
        val enriched = com.example.util.SmartTagExtractor.applyClassification(
            video,
            source = video.tagSource ?: "rule"
        )
        val newId = System.currentTimeMillis().toString()
        val newPl = UserPlaylist(id = newId, title = defaultTitle, videos = listOf(enriched))
        _userPlaylists.value = listOf(newPl)
        com.example.recommendation.UserActivityMemory.recordPlaylistAdd(enriched, defaultTitle, getApplication())
        viewModelScope.launch(Dispatchers.IO) {
            val vJson = serializeVideos(newPl.videos)
            userDataDao.insertOrUpdatePlaylist(
                UserPlaylistEntity(id = newId, title = defaultTitle, videosJson = vJson)
            )
            com.example.util.SavedVideoTagEnricher.enqueuePlaylistVideoEnrichment(
                context = getApplication(),
                playlistId = newId,
                video = enriched
            )
            firebaseCoordinator.onPlaylistUpserted(newId, defaultTitle, "", newPl.videos.map { it.id })
        }
        updateRecommendedVideosAsync()
        repersonalizeHomeFeed()
    }

    fun addToPlaylist(playlistId: String, video: VideoItem) {
        val enriched = com.example.util.SmartTagExtractor.applyClassification(
            video,
            source = video.tagSource ?: "rule"
        )
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                if (pl.videos.none { it.id == enriched.id }) {
                    val updated = pl.copy(videos = pl.videos + enriched)
                    com.example.recommendation.UserActivityMemory.recordPlaylistAdd(enriched, pl.title, getApplication())
                    viewModelScope.launch(Dispatchers.IO) {
                        val vJson = serializeVideos(updated.videos)
                        userDataDao.insertOrUpdatePlaylist(
                            UserPlaylistEntity(id = playlistId, title = pl.title, videosJson = vJson)
                        )
                        com.example.util.SavedVideoTagEnricher.enqueuePlaylistVideoEnrichment(
                            context = getApplication(),
                            playlistId = playlistId,
                            video = enriched
                        )
                        firebaseCoordinator.onPlaylistUpserted(playlistId, pl.title, "", updated.videos.map { it.id })
                    }
                    updated
                } else pl
            } else pl
        }
        updateRecommendedVideosAsync()
        repersonalizeHomeFeed()
    }

    fun removeFromPlaylist(playlistId: String, video: VideoItem) {
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                val updated = pl.copy(videos = pl.videos.filter { it.id != video.id })
                viewModelScope.launch(Dispatchers.IO) {
                    val vJson = serializeVideos(updated.videos)
                    userDataDao.insertOrUpdatePlaylist(
                        UserPlaylistEntity(id = playlistId, title = pl.title, videosJson = vJson)
                    )
                    firebaseCoordinator.onPlaylistUpserted(playlistId, pl.title, "", updated.videos.map { it.id })
                }
                updated
            } else pl
        }
    }

    fun deletePlaylist(playlistId: String) {
        _userPlaylists.value = _userPlaylists.value.filter { it.id != playlistId }
        viewModelScope.launch(Dispatchers.IO) {
            userDataDao.deletePlaylist(playlistId)
            firebaseCoordinator.onPlaylistDeleted(playlistId)
        }
    }

    fun renamePlaylist(playlistId: String, newTitle: String) {
        _userPlaylists.value = _userPlaylists.value.map { pl ->
            if (pl.id == playlistId) {
                val updated = pl.copy(title = newTitle)
                viewModelScope.launch(Dispatchers.IO) {
                    val vJson = serializeVideos(updated.videos)
                    userDataDao.insertOrUpdatePlaylist(
                        UserPlaylistEntity(id = playlistId, title = newTitle, videosJson = vJson)
                    )
                    firebaseCoordinator.onPlaylistUpserted(playlistId, newTitle, "", updated.videos.map { it.id })
                }
                updated
            } else pl
        }
    }

    fun playNextInQueue() {
        if (com.example.ui.player.GlobalPlayerManager.skipToNext()) {
            return
        }
        val currentQueue = _playbackQueue.value
        if (currentQueue.isNotEmpty()) {
            val nextVideo = currentQueue.first()
            _playbackQueue.value = currentQueue.drop(1)
            playVideo(nextVideo.id, nextVideo.providerId)
        } else {
            val curId = _activeVideoId.value
            val candidate = _playerRecommendations.value.firstOrNull { it.id != curId && !isBlockedVideo(it) }
                ?: _trendingVideos.value.firstOrNull { it.id != curId && !isBlockedVideo(it) }
            if (candidate != null) {
                playVideo(candidate.id, candidate.providerId)
            }
        }
    }

    // User Profile & SharedPreferences Persistence
    private val profilePrefs = getApplication<Application>().getSharedPreferences("user_profile_prefs", android.content.Context.MODE_PRIVATE)

    // Subscriptions Management
    private val subPrefs = getApplication<Application>().getSharedPreferences("subscriptions_prefs", android.content.Context.MODE_PRIVATE)

    private fun loadSubscribedChannels(): List<com.example.model.SubscribedChannel> {
        val jsonStr = subPrefs.getString("subscribed_channels_json", null)
        if (!jsonStr.isNullOrBlank()) {
            try {
                val arr = JSONArray(jsonStr)
                val list = mutableListOf<com.example.model.SubscribedChannel>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    list.add(
                        com.example.model.SubscribedChannel(
                            id = obj.optString("id"),
                            name = obj.optString("name"),
                            handle = obj.optString("handle"),
                            avatarUrl = obj.optString("avatarUrl").takeIf { it.isNotBlank() },
                            subscriberCount = obj.optString("subscriberCount", "1.2M subscribers"),
                            hasUnreadUpdates = obj.optBoolean("hasUnreadUpdates", true),
                            notificationEnabled = obj.optBoolean("notificationEnabled", true),
                            description = obj.optString("description")
                        )
                    )
                }
                return list
            } catch (e: Exception) {
                // fallback
            }
        }
        return emptyList()
    }

    private val _subscribedChannels = MutableStateFlow<List<com.example.model.SubscribedChannel>>(loadSubscribedChannels())
    val subscribedChannels: StateFlow<List<com.example.model.SubscribedChannel>> = _subscribedChannels.asStateFlow()

    private val _selectedSubscriptionChannelId = MutableStateFlow<String?>(null)
    val selectedSubscriptionChannelId: StateFlow<String?> = _selectedSubscriptionChannelId.asStateFlow()

    private val _subscriptionFilterChip = MutableStateFlow("All")
    val subscriptionFilterChip: StateFlow<String> = _subscriptionFilterChip.asStateFlow()

    fun selectSubscriptionChannel(channelId: String?) {
        _selectedSubscriptionChannelId.value = if (_selectedSubscriptionChannelId.value == channelId) null else channelId
    }

    fun setSubscriptionFilterChip(chip: String) {
        _subscriptionFilterChip.value = chip
    }

    fun isSubscribed(channelName: String): Boolean {
        if (channelName.isBlank()) return false
        val clean = channelName.trim().lowercase()
        return _subscribedChannels.value.any { it.name.trim().lowercase() == clean || it.handle.trim().lowercase() == clean }
    }

    fun toggleSubscription(channelName: String, avatarUrl: String? = null, handle: String? = null) {
        if (channelName.isBlank()) return
        val clean = channelName.trim()
        val existing = _subscribedChannels.value.find { it.name.equals(clean, ignoreCase = true) }
        val updatedList = if (existing != null) {
            _subscribedChannels.value.filter { it.id != existing.id }
        } else {
            val newChan = com.example.model.SubscribedChannel(
                id = clean.lowercase().replace("[^a-z0-9]".toRegex(), "_").take(30),
                name = clean,
                handle = handle ?: "@${clean.replace(" ", "")}",
                avatarUrl = avatarUrl,
                subscriberCount = "Subscribed",
                hasUnreadUpdates = false
            )
            listOf(newChan) + _subscribedChannels.value
        }
        _subscribedChannels.value = updatedList
        saveSubscribedChannels(updatedList)

        val isNowSub = updatedList.any { it.name.equals(clean, ignoreCase = true) }
        _channelDetails.value?.let { current ->
            if (current.name.equals(clean, ignoreCase = true)) {
                _channelDetails.value = current.copy(isSubscribed = isNowSub)
            }
        }

        loadSubscriptionFeed()
        repersonalizeHomeFeed()
    }

    fun reloadSubscriptions() {
        _subscribedChannels.value = loadSubscribedChannels()
        loadSubscriptionFeed()
    }

    private var subscriptionFeedJob: Job? = null
    fun loadSubscriptionFeed() {
        subscriptionFeedJob?.cancel()
        subscriptionFeedJob = viewModelScope.launch(Dispatchers.IO) {
            _isSubscriptionLoading.value = true
            try {
                val subs = _subscribedChannels.value
                val feed = mutableListOf<VideoItem>()
                val existingFeed = _trendingVideos.value + _recommendedVideos.value

                if (subs.isNotEmpty()) {
                    // 1. First collect existing cached items matching subscribed creators
                    subs.forEach { sub ->
                        val matching = existingFeed.filter { item ->
                            item.uploaderName.equals(sub.name, ignoreCase = true) ||
                            item.uploaderName.contains(sub.name, ignoreCase = true) ||
                            sub.name.contains(item.uploaderName, ignoreCase = true)
                        }
                        feed.addAll(matching)
                    }

                    // 2. Fetch fresh videos from top subscribed creators
                    for (sub in subs.take(6)) {
                        try {
                            val results = YouTubeExtractorHelper.searchYouTube(sub.name, getApplication())
                            val matches = results.filter {
                                it.uploaderName.equals(sub.name, ignoreCase = true) ||
                                it.uploaderName.contains(sub.name, ignoreCase = true) ||
                                sub.name.contains(it.uploaderName, ignoreCase = true)
                            }.take(8)
                            if (matches.isNotEmpty()) {
                                feed.addAll(matches)
                            } else {
                                feed.addAll(results.take(4))
                            }
                        } catch (e: Exception) {
                            Log.w("MainViewModel", "Failed fetching feed for ${sub.name}: ${e.message}")
                        }
                    }
                }

                // If feed is still small, enrich with top trending items
                if (feed.size < 6 && existingFeed.isNotEmpty()) {
                    feed.addAll(existingFeed.take(15))
                }

                _subscriptionVideos.value = feed.distinctBy { it.id }
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadSubscriptionFeed failed: ${e.message}")
            } finally {
                _isSubscriptionLoading.value = false
            }
        }
    }

    fun toggleSubscriptionNotification(channelId: String) {
        val updated = _subscribedChannels.value.map {
            if (it.id == channelId) it.copy(notificationEnabled = !it.notificationEnabled) else it
        }
        _subscribedChannels.value = updated
        saveSubscribedChannels(updated)
    }

    private fun saveSubscribedChannels(channels: List<com.example.model.SubscribedChannel>) {
        val arr = JSONArray()
        channels.forEach { ch ->
            val obj = JSONObject()
            obj.put("id", ch.id)
            obj.put("name", ch.name)
            obj.put("handle", ch.handle)
            obj.put("avatarUrl", ch.avatarUrl ?: "")
            obj.put("subscriberCount", ch.subscriberCount)
            obj.put("hasUnreadUpdates", ch.hasUnreadUpdates)
            obj.put("notificationEnabled", ch.notificationEnabled)
            obj.put("description", ch.description)
            arr.put(obj)
        }
        subPrefs.edit().putString("subscribed_channels_json", arr.toString()).apply()
    }

    private val _userProfile = MutableStateFlow(
        UserProfile(
            name = profilePrefs.getString("user_name", "Lucifer") ?: "Lucifer",
            handle = profilePrefs.getString("user_handle", "@lucifer") ?: "@lucifer",
            bio = profilePrefs.getString("user_bio", "Passionate video lover & content curator.") ?: "Passionate video lover & content curator.",
            avatarUrl = profilePrefs.getString("user_avatar_url", null),
            avatarPreset = profilePrefs.getString("user_avatar_preset", "purple") ?: "purple"
        )
    )
    val userProfile: StateFlow<UserProfile> = _userProfile.asStateFlow()

    fun updateUserProfile(name: String, handle: String, bio: String, avatarUrl: String?, avatarPreset: String = "purple") {
        val updatedName = name.ifBlank { "Lucifer" }
        val updatedHandle = if (handle.startsWith("@")) handle else "@$handle"
        val updatedBio = bio.ifBlank { "Passionate video lover & content curator." }
        val updatedAvatarUrl = avatarUrl?.ifBlank { null }

        val updated = UserProfile(
            name = updatedName,
            handle = updatedHandle,
            bio = updatedBio,
            avatarUrl = updatedAvatarUrl,
            avatarPreset = avatarPreset
        )
        _userProfile.value = updated

        profilePrefs.edit()
            .putString("user_name", updated.name)
            .putString("user_handle", updated.handle)
            .putString("user_bio", updated.bio)
            .putString("user_avatar_url", updated.avatarUrl)
            .putString("user_avatar_preset", updated.avatarPreset)
            .apply()
    }

    // Session Greeting state (plays only on app launch / restart)
    private val _hasShownGreeting = MutableStateFlow(false)
    val hasShownGreeting: StateFlow<Boolean> = _hasShownGreeting.asStateFlow()

    fun markGreetingShown() {
        _hasShownGreeting.value = true
    }

    // Offline Downloads State & Bottom Sheet Management
    private val _offlineDownloads = MutableStateFlow<List<OfflineDownloadEntity>>(emptyList())
    val offlineDownloads: StateFlow<List<OfflineDownloadEntity>> = combine(_offlineDownloads, _adultContentEnabled) { list, adultEnabled ->
        if (adultEnabled) list else list.filterNot { isAdultDownload(it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val downloadRepository by lazy { com.example.downloader.DownloadRepository(app) }

    var downloadSheetVideoItem by mutableStateOf<VideoItem?>(null)
        private set
    var downloadSheetStreamData by mutableStateOf<StreamData?>(null)
        private set
    var isDownloadSheetVisible by mutableStateOf(false)
        private set

    fun showDownloadSheet(videoItem: VideoItem, streamData: StreamData? = null) {
        downloadSheetVideoItem = videoItem
        downloadSheetStreamData = streamData
        isDownloadSheetVisible = true
    }

    fun dismissDownloadSheet() {
        isDownloadSheetVisible = false
        downloadSheetVideoItem = null
        downloadSheetStreamData = null
    }

    fun startDownload(
        videoId: String,
        title: String,
        channelName: String,
        thumbnailUrl: String?,
        qualityLabel: String,
        streamOption: PlayableStreamOption? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var selectedOption = streamOption
            if (selectedOption == null || selectedOption.videoUrl.isNullOrBlank()) {
                val extraction = YouTubeExtractorHelper.fetchStreamData(videoId, getApplication())
                if (extraction is YouTubeExtractorHelper.ExtractionResult.Success) {
                    val available = extraction.streamData.availableStreamOptions
                    val cleanTag = qualityLabel.filter { it.isDigit() }
                    selectedOption = available.firstOrNull { it.isMuxed && it.qualityLabel.contains(cleanTag) }
                        ?: available.firstOrNull { it.qualityLabel.contains(cleanTag) }
                        ?: available.firstOrNull { it.isMuxed }
                        ?: extraction.streamData.selectedStreamOption
                        ?: available.firstOrNull()
                }
            }

            val targetUrl = selectedOption?.videoUrl ?: selectedOption?.videoStream?.url
            if (targetUrl.isNullOrBlank()) {
                Log.e("MainViewModel", "Could not resolve playable download URL for $videoId")
                return@launch
            }

            downloadRepository.enqueueDownload(
                videoId = videoId,
                title = title,
                channelName = channelName,
                thumbnailUrl = thumbnailUrl,
                qualityLabel = selectedOption?.qualityLabel?.ifBlank { qualityLabel } ?: qualityLabel,
                downloadUrl = targetUrl,
                headers = selectedOption?.headers ?: emptyMap()
            )
        }
    }

    fun pauseDownload(videoId: String) {
        downloadRepository.pauseDownload(videoId)
    }

    fun resumeDownload(videoId: String) {
        val dl = _offlineDownloads.value.firstOrNull { it.videoId == videoId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var targetUrl = _selectedStreamOption.value?.videoUrl
            var headers = _selectedStreamOption.value?.headers ?: emptyMap()

            if (targetUrl.isNullOrBlank()) {
                val extraction = YouTubeExtractorHelper.fetchStreamData(videoId, getApplication())
                if (extraction is YouTubeExtractorHelper.ExtractionResult.Success) {
                    val available = extraction.streamData.availableStreamOptions
                    val cleanTag = dl.qualityLabel.filter { it.isDigit() }
                    val option = available.firstOrNull { it.isMuxed && it.qualityLabel.contains(cleanTag) }
                        ?: available.firstOrNull { it.qualityLabel.contains(cleanTag) }
                        ?: available.firstOrNull { it.isMuxed }
                        ?: extraction.streamData.selectedStreamOption
                        ?: available.firstOrNull()

                    targetUrl = option?.videoUrl
                    headers = option?.headers ?: emptyMap()
                }
            }

            if (!targetUrl.isNullOrBlank()) {
                downloadRepository.resumeDownload(
                    videoId = videoId,
                    title = dl.title,
                    channelName = dl.channelName,
                    thumbnailUrl = dl.thumbnailUrl,
                    qualityLabel = dl.qualityLabel,
                    downloadUrl = targetUrl,
                    headers = headers
                )
            }
        }
    }

    fun deleteDownload(videoId: String, localFilePath: String? = null) {
        downloadRepository.deleteDownload(videoId, localFilePath)
    }

    fun clearAllDownloads() {
        _offlineDownloads.value.forEach { dl ->
            downloadRepository.deleteDownload(dl.videoId, dl.localFilePath)
        }
    }

    fun playOfflineDownload(download: OfflineDownloadEntity) {
        val rawPath = download.localFilePath
        val fileUri = if (rawPath.startsWith("file://") || rawPath.startsWith("content://")) {
            rawPath
        } else {
            val file = java.io.File(rawPath)
            "file://${file.absolutePath}"
        }
        val isHls = rawPath.endsWith(".m3u8", ignoreCase = true)

        val option = PlayableStreamOption(
            qualityLabel = download.qualityLabel,
            format = if (isHls) "hls" else "mp4",
            isMuxed = true,
            videoUrl = fileUri
        )

        val streamData = StreamData(
            videoId = download.videoId,
            videoUrl = fileUri,
            title = download.title,
            channelName = download.channelName,
            thumbnailUrl = download.thumbnailUrl,
            availableStreamOptions = listOf(option),
            selectedStreamOption = option,
            providerId = "offline"
        )

        _activeVideoId.value = download.videoId
        _activeVideoItem.value = VideoItem(
            id = download.videoId,
            title = download.title,
            uploaderName = download.channelName,
            thumbnailUrl = download.thumbnailUrl,
            providerId = "offline"
        )
        _selectedStreamOption.value = option
        _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(streamData)
        _isExtracting.value = false
        _isPlaying.value = true
        _currentScreen.value = AppScreen.PLAYER

        com.example.ui.player.GlobalPlayerManager.prepareAndPlay(
            context = getApplication(),
            streamData = streamData,
            streamOption = option,
            hlsUrl = if (isHls) fileUri else null,
            captionOption = null
        )
    }

    private val _selectedCaptionOption = MutableStateFlow<CaptionOption?>(null)
    val selectedCaptionOption: StateFlow<CaptionOption?> = _selectedCaptionOption.asStateFlow()

    private val _isPlaying = MutableStateFlow(true)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    fun togglePlayback() {
        _isPlaying.value = !_isPlaying.value
    }

    private var activePlaybackJob: Job? = null
    private var selectStreamJob: Job? = null
    private var backgroundSourceDiscoveryJob: Job? = null

    fun closeVideo() {
        val closingVideo = _activeVideoItem.value
        val closingId = _activeVideoId.value
        if (closingVideo != null && closingId != null) {
            val frac = _watchProgressMap.value[closingId] ?: 0f
            val pct = (frac * 100f).toInt().coerceIn(0, 100)
            if (pct in 1..9) {
                firebaseCoordinator.onQuickSkipDetected(closingVideo, pct)
            }
        }
        activePlaybackJob?.cancel()
        activePlaybackJob = null
        selectStreamJob?.cancel()
        selectStreamJob = null
        backgroundSourceDiscoveryJob?.cancel()
        backgroundSourceDiscoveryJob = null
        unifiedResolutionJob?.cancel()
        unifiedResolutionJob = null
        com.example.ui.player.GlobalPlayerManager.stopAndClear()
        _activeVideoId.value = null
        _activeVideoItem.value = null
        _extractionResult.value = null
        _selectedStreamOption.value = null
        _selectedCaptionOption.value = null
        _isExtracting.value = false
        _isPlaying.value = false
        if (_currentScreen.value == AppScreen.PLAYER) {
            _currentScreen.value = AppScreen.HOME
        }
    }

    init {
        firebaseCoordinator.start(
            candidatesProvider = {
                buildList {
                    addAll(_trendingVideos.value)
                    addAll(_recommendedVideos.value)
                    addAll(_searchResults.value)
                    addAll(_subscriptionVideos.value)
                }.distinctBy { it.id }
            },
            onRemotePreferences = { remotePrefs ->
                viewModelScope.launch(Dispatchers.Main) {
                    try {
                        val parsedTheme = ThemeMode.valueOf(remotePrefs.theme)
                        if (_themeMode.value != parsedTheme) {
                            _themeMode.value = parsedTheme
                            settingsPrefs.edit().putString("theme_mode", parsedTheme.name).apply()
                        }
                    } catch (_: Exception) {}
                    try {
                        val playbackPrefs = com.example.util.PlaybackPreferences.getInstance(getApplication())
                        playbackPrefs.setAutoplayNextVideo(remotePrefs.autoplay)
                        playbackPrefs.setDefaultSpeed(remotePrefs.defaultPlaybackSpeed.toFloat())
                        if (remotePrefs.defaultQuality.isNotBlank()) {
                            playbackPrefs.setDefaultResolution(remotePrefs.defaultQuality)
                        }
                    } catch (_: Exception) {}
                }
            },
            onRemoteSearchHistory = { remoteQueries ->
                if (remoteQueries.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.Main) {
                        val merged = (remoteQueries + _recentSearches.value)
                            .distinctBy { it.lowercase() }
                            .take(30)
                        _recentSearches.value = merged
                        saveRecentSearches(merged)
                    }
                }
            },
            onRemoteUserVideos = { remoteStates ->
                viewModelScope.launch(Dispatchers.Main) {
                    if (remoteStates.isEmpty()) return@launch
                    val watchLaterFromCloud = remoteStates
                        .filter { it.watchLater && !it.notInterested }
                        .sortedByDescending { it.updatedAt?.seconds ?: 0L }
                        .map { it.toVideoItem() }
                    if (watchLaterFromCloud.isNotEmpty()) {
                        val mergedWl = (watchLaterFromCloud + _watchLaterList.value).distinctBy { it.id }
                        _watchLaterList.value = mergedWl
                    }
                    val likedFromCloud = remoteStates
                        .filter { it.reaction == "like" }
                        .sortedByDescending { it.updatedAt?.seconds ?: 0L }
                    if (likedFromCloud.isNotEmpty()) {
                        _likedVideoIds.value = _likedVideoIds.value + likedFromCloud.map { it.videoId }.toSet()
                        _likedVideos.value = (likedFromCloud.map { it.toVideoItem() } + _likedVideos.value).distinctBy { it.id }
                    }
                    val dislikedIds = remoteStates.filter { it.reaction == "dislike" }.map { it.videoId }.toSet()
                    if (dislikedIds.isNotEmpty()) {
                        _dislikedVideoIds.value = _dislikedVideoIds.value + dislikedIds
                    }
                    val notIntIds = remoteStates.filter { it.notInterested }.map { it.videoId }.toSet()
                    if (notIntIds.isNotEmpty()) {
                        _notInterestedVideoIds.value = _notInterestedVideoIds.value + notIntIds
                        _hiddenVideoIds.value = _hiddenVideoIds.value + notIntIds
                    }
                    val progressAdditions = remoteStates
                        .filter { it.watchProgress > 0 }
                        .associate { it.videoId to (it.watchProgress / 100f).coerceIn(0f, 1f) }
                    if (progressAdditions.isNotEmpty()) {
                        _watchProgressMap.value = _watchProgressMap.value + progressAdditions
                    }
                    val historyFromCloud = remoteStates
                        .filter { it.lastWatchedAt != null }
                        .sortedByDescending { it.lastWatchedAt?.seconds ?: 0L }
                        .map { it.toVideoItem() }
                    if (historyFromCloud.isNotEmpty()) {
                        _watchHistory.value = (historyFromCloud + _watchHistory.value).distinctBy { it.id }
                    }
                }
            },
            onRemotePlaylists = { remotePlaylists ->
                if (remotePlaylists.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.Main) {
                        val videoLookup = (
                            _watchLaterList.value +
                            _likedVideos.value +
                            _watchHistory.value +
                            firebaseCoordinator.userVideoStates.value.values.map { it.toVideoItem() }
                        ).associateBy { it.id }
                        val existingById = _userPlaylists.value.associateBy { it.id }
                        val mergedPlaylists = remotePlaylists.map { doc ->
                            val localPl = existingById[doc.id]
                            val localVideosById = localPl?.videos?.associateBy { it.id }.orEmpty()
                            val videos = doc.videoIds.mapNotNull { vid ->
                                localVideosById[vid] ?: videoLookup[vid]
                            }
                            UserPlaylist(
                                id = doc.id,
                                title = doc.title.ifBlank { localPl?.title ?: "Playlist" },
                                videos = if (videos.isNotEmpty()) videos else (localPl?.videos ?: emptyList())
                            )
                        }
                        val remoteIds = mergedPlaylists.map { it.id }.toSet()
                        val localOnly = _userPlaylists.value.filterNot { it.id in remoteIds }
                        _userPlaylists.value = mergedPlaylists + localOnly
                    }
                }
            }
        )
        refreshProvidersList()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
        val lastDate = settingsPrefs.getString("last_app_open_date", null)
        val currentStreak = settingsPrefs.getInt("app_open_streak_days", 1)
        val longestStreak = settingsPrefs.getInt("longest_app_streak_days", 1)
        if (lastDate != today) {
            val yesterday = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(System.currentTimeMillis() - 86400000L))
            val newStreak = if (lastDate == yesterday) currentStreak + 1 else 1
            val newLongest = maxOf(longestStreak, newStreak)
            settingsPrefs.edit()
                .putString("last_app_open_date", today)
                .putInt("app_open_streak_days", newStreak)
                .putInt("longest_app_streak_days", newLongest)
                .apply()
            _appOpenStreak.value = newStreak
            _longestAppStreak.value = newLongest
        }

        viewModelScope.launch(Dispatchers.IO) {
            launch {
                userDataDao.getWatchHistoryFlow().collect { historyEntities ->
                    _watchHistory.value = historyEntities.map { entity ->
                        VideoItem(
                            id = entity.videoId,
                            title = entity.title,
                            uploaderName = entity.channelName,
                            thumbnailUrl = entity.thumbnailUrl,
                            providerId = entity.providerId
                        )
                    }
                    val progressMap = historyEntities.associate { it.videoId to it.progressFraction }
                    _watchProgressMap.value = _watchProgressMap.value + progressMap
                }
            }
            launch {
                userDataDao.getBookmarksFlow().collect { bookmarkEntities ->
                    _watchLaterList.value = bookmarkEntities.map { entity ->
                        com.example.util.SavedVideoTagEnricher.bookmarkEntityToVideoItem(entity)
                    }
                    if (bookmarkEntities.isNotEmpty()) {
                        com.example.util.SavedVideoTagEnricher.runBatchEnrichmentIfNeeded(getApplication())
                    }
                }
            }
            launch {
                userDataDao.getLikedVideosFlow().collect { likedEntities ->
                    _likedVideoIds.value = likedEntities.map { it.videoId }.toSet()
                    _likedVideos.value = likedEntities.map { entity ->
                        VideoItem(
                            id = entity.videoId,
                            title = entity.title,
                            uploaderName = entity.channelName,
                            thumbnailUrl = entity.thumbnailUrl,
                            providerId = entity.providerId
                        )
                    }
                }
            }
            launch {
                userDataDao.getPlaylistsFlow().collect { playlistEntities ->
                    _userPlaylists.value = playlistEntities.map { entity ->
                        UserPlaylist(
                            id = entity.id,
                            title = entity.title,
                            videos = deserializeVideos(entity.videosJson)
                        )
                    }
                }
            }
            launch {
                userDataDao.getOfflineDownloadsFlow().collect { downloads ->
                    _offlineDownloads.value = downloads
                }
            }
            launch {
                val cached = com.example.util.HomeFeedCacheManager.loadCachedFeed(getApplication())
                    .ifEmpty { com.example.util.HomeFeedCache.loadFeed(getApplication()) }
                if (cached.isNotEmpty() && _trendingVideos.value.isEmpty()) {
                    _trendingVideos.value = cached
                    _isLoadingTrending.value = false
                }
            }
            launch {
                com.example.ui.player.GlobalPlayerManager.setPlaybackFailedListener {
                    viewModelScope.launch(Dispatchers.Main) {
                        tryNextFallbackStream()
                    }
                }
                com.example.ui.player.GlobalPlayerManager.onNextVideoRequested = {
                    viewModelScope.launch(Dispatchers.Main) {
                        playNextInQueue()
                    }
                }
                syncWithGlobalPlayer()
            }
        }
    }

    fun syncWithGlobalPlayer() {
        val stream = com.example.ui.player.GlobalPlayerManager.activeStreamData.value
        if (stream != null) {
            val hadActiveVideo = _activeVideoId.value != null
            if (_activeVideoId.value == null || _activeVideoId.value != stream.videoId) {
                _activeVideoId.value = stream.videoId
                _activeVideoItem.value = VideoItem(
                    id = stream.videoId,
                    title = stream.title,
                    uploaderName = stream.channelName,
                    thumbnailUrl = stream.thumbnailUrl,
                    viewCount = stream.viewCount,
                    providerId = stream.providerId
                )
                _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(stream)
                _selectedStreamOption.value = stream.selectedStreamOption
            }
            _isPlaying.value = com.example.ui.player.GlobalPlayerManager.isPlaying.value
            if (!hadActiveVideo) {
                _currentScreen.value = AppScreen.PLAYER
            }
        }
    }

    fun navigateToScreen(screen: AppScreen) {
        _currentScreen.value = screen
    }

    fun updateVegaServerUrl(newUrl: String) {
        val cleanUrl = newUrl.trim().trimEnd('/')
        if (cleanUrl.isNotBlank()) {
            vegaRepository.setServerUrl(cleanUrl)
            fetchAvailableVegaProviders()
        }
    }

    fun fetchAvailableVegaProviders() {
        _isFetchingVegaProviders.value = true
        _vegaProviderError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentServer = vegaRepository.getServerUrl()
                val list = com.example.vega.VegaProviderClient.getAvailableProviders(currentServer)
                _availableVegaProviders.value = list
                if (list.isEmpty()) {
                    _vegaProviderError.value = "No providers currently returned from server ($currentServer)"
                }
            } catch (e: Exception) {
                _vegaProviderError.value = e.message ?: "Failed to reach server"
            } finally {
                _isFetchingVegaProviders.value = false
            }
        }
    }

    fun installAllVegaProviders() {
        viewModelScope.launch(Dispatchers.IO) {
            val available = _availableVegaProviders.value
            if (available.isNotEmpty()) {
                vegaRepository.installAllProviders(available)
                val newKeys = available.map { "vega_${it.trim().lowercase()}" }.toSet()
                _enabledProviderIds.value = _enabledProviderIds.value + newKeys
                refreshProvidersList()
                loadTrending(forceRefresh = true)
            }
        }
    }

    fun testVegaProvidersHealth() {
        if (_isTestingVegaHealth.value) return
        _isTestingVegaHealth.value = true
        val currentInstalled = vegaRepository.getInstalledProviders()

        viewModelScope.launch(Dispatchers.IO) {
            val map = java.util.concurrent.ConcurrentHashMap<String, String>()
            currentInstalled.forEach { prov ->
                map[prov.id] = "Testing..."
            }
            _providerHealthMap.value = map.toMap()

            // Test providers concurrently in batches for instant results
            currentInstalled.chunked(8).forEach { batch ->
                kotlinx.coroutines.coroutineScope {
                    val deferredList = batch.map { prov ->
                        this.async(Dispatchers.IO) {
                            try {
                                val currentServer = vegaRepository.getServerUrl()
                                val baseUrl = com.example.vega.VegaProviderRegistry.getBaseUrl(prov.id).trim()
                                if (baseUrl.isBlank()) {
                                    map[prov.id] = "UNKNOWN (No Endpoint)"
                                } else {
                                    val res = com.example.vega.VegaProviderClient.search(prov.id, "2024", currentServer)
                                    if (res.isNotEmpty()) {
                                        map[prov.id] = "READY (${res.size} items)"
                                    } else {
                                        val altRes = com.example.vega.VegaProviderClient.search(prov.id, "spider", currentServer)
                                        if (altRes.isNotEmpty()) {
                                            map[prov.id] = "READY (${altRes.size} items)"
                                        } else {
                                            val isHealthy = com.example.vega.VegaProviderClient.checkServerHealth(currentServer)
                                            map[prov.id] = if (isHealthy) "READY" else "STANDBY (Server Waking)"
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                val errType = e.javaClass.simpleName
                                map[prov.id] = "OFFLINE ($errType)"
                            }
                            _providerHealthMap.value = map.toMap()
                        }
                    }
                    deferredList.forEach { it.await() }
                }
            }
            _isTestingVegaHealth.value = false
        }
    }

    fun setVegaMasterEnabled(enabled: Boolean) {
        vegaRepository.setVegaMasterEnabled(enabled)
        refreshProvidersList()
        loadTrending(forceRefresh = true)
    }

    fun uninstallAllVegaProviders() {
        vegaRepository.uninstallAllProviders()
        val vegaKeys = _enabledProviderIds.value.filter { it.startsWith("vega_") }.toSet()
        _enabledProviderIds.value = _enabledProviderIds.value - vegaKeys
        if (_activeProviderId.value.startsWith("vega_")) {
            _activeProviderId.value = "all"
        }
        refreshProvidersList()
        loadTrending(forceRefresh = true)
    }

    fun installVegaProvider(id: String) {
        val cleanId = id.trim().lowercase()
        val formattedName = com.example.vega.VegaProviderClient.formatProviderDisplayName(cleanId)
        if (!vegaRepository.isVegaMasterEnabled()) {
            vegaRepository.setVegaMasterEnabled(true)
        }
        vegaRepository.installProvider(cleanId, formattedName)
        _enabledProviderIds.value = _enabledProviderIds.value + "vega_$cleanId"
        refreshProvidersList()
    }

    fun uninstallVegaProvider(id: String) {
        val cleanId = id.trim().lowercase()
        vegaRepository.uninstallProvider(cleanId)
        val vegaKey = "vega_$cleanId"
        if (_activeProviderId.value == vegaKey) {
            _activeProviderId.value = "all"
        }
        _enabledProviderIds.value = _enabledProviderIds.value - vegaKey
        refreshProvidersList()
        loadTrending(forceRefresh = true)
    }

    fun toggleVegaProvider(id: String, isEnabled: Boolean) {
        val cleanId = id.trim().lowercase()
        vegaRepository.setProviderEnabled(cleanId, isEnabled)
        val vegaKey = "vega_$cleanId"
        if (isEnabled) {
            _enabledProviderIds.value = _enabledProviderIds.value + vegaKey
        } else {
            if (_activeProviderId.value == vegaKey) {
                _activeProviderId.value = "all"
            }
            _enabledProviderIds.value = _enabledProviderIds.value - vegaKey
        }
        refreshProvidersList()
    }

    // --- VidSrc Provider Controls ---
    fun setVidSrcMasterEnabled(enabled: Boolean) {
        vidSrcRepository.setMasterEnabled(enabled)
        refreshProvidersList()
    }

    fun installVidSrcProvider(id: String) {
        vidSrcRepository.installProvider(id)
        refreshProvidersList()
    }

    fun uninstallVidSrcProvider(id: String) {
        vidSrcRepository.uninstallProvider(id)
        refreshProvidersList()
    }

    fun toggleVidSrcProvider(id: String, isEnabled: Boolean) {
        vidSrcRepository.toggleProvider(id, isEnabled)
        refreshProvidersList()
    }

    fun installAllVidSrcProviders() {
        vidSrcRepository.installAll()
        refreshProvidersList()
    }

    fun uninstallAllVidSrcProviders() {
        vidSrcRepository.uninstallAll()
        refreshProvidersList()
    }

    fun testVidSrcHealth() {
        if (_isTestingVidSrcHealth.value) return
        _isTestingVidSrcHealth.value = true
        viewModelScope.launch {
            try {
                vidSrcRepository.testHealth()
            } finally {
                _isTestingVidSrcHealth.value = false
            }
        }
    }

    // --- Decryptor Provider Controls ---
    fun setDecryptorMasterEnabled(enabled: Boolean) {
        decryptorRepository.setMasterEnabled(enabled)
        refreshProvidersList()
    }

    fun installDecryptorProvider(id: String) {
        decryptorRepository.installProvider(id)
        refreshProvidersList()
    }

    fun uninstallDecryptorProvider(id: String) {
        decryptorRepository.uninstallProvider(id)
        refreshProvidersList()
    }

    fun toggleDecryptorProvider(id: String, isEnabled: Boolean) {
        decryptorRepository.toggleProvider(id, isEnabled)
        refreshProvidersList()
    }

    fun installAllDecryptorProviders() {
        decryptorRepository.installAll()
        refreshProvidersList()
    }

    fun uninstallAllDecryptorProviders() {
        decryptorRepository.uninstallAll()
        refreshProvidersList()
    }

    fun testDecryptorHealth() {
        if (_isTestingDecryptorHealth.value) return
        _isTestingDecryptorHealth.value = true
        viewModelScope.launch {
            try {
                decryptorRepository.testHealth()
            } finally {
                _isTestingDecryptorHealth.value = false
            }
        }
    }

    // --- TMDB Embed Provider Controls ---
    fun setTMDBMasterEnabled(enabled: Boolean) {
        tmdbRepository.setMasterEnabled(enabled)
        refreshProvidersList()
    }

    fun installTMDBProvider(id: String) {
        tmdbRepository.installProvider(id)
        refreshProvidersList()
    }

    fun uninstallTMDBProvider(id: String) {
        tmdbRepository.uninstallProvider(id)
        refreshProvidersList()
    }

    fun toggleTMDBProvider(id: String, isEnabled: Boolean) {
        tmdbRepository.toggleProvider(id, isEnabled)
        refreshProvidersList()
    }

    fun installAllTMDBProviders() {
        tmdbRepository.installAll()
        refreshProvidersList()
    }

    fun uninstallAllTMDBProviders() {
        tmdbRepository.uninstallAll()
        refreshProvidersList()
    }

    fun testTMDBHealth() {
        if (_isTestingTMDBHealth.value) return
        _isTestingTMDBHealth.value = true
        viewModelScope.launch {
            try {
                tmdbRepository.testHealth()
            } finally {
                _isTestingTMDBHealth.value = false
            }
        }
    }

    fun setNuvioMasterEnabled(enabled: Boolean) {
        nuvioRepository.setMasterEnabled(enabled)
        refreshProvidersList()
    }

    fun toggleNuvioProvider(id: String, isEnabled: Boolean) {
        nuvioRepository.toggleProvider(id, isEnabled)
        refreshProvidersList()
    }

    fun removeNuvioProvider(id: String) {
        nuvioRepository.removeProvider(id)
        refreshProvidersList()
    }

    fun installNuvioProvider(item: com.example.extractor.nuvio.NuvioScraperManifestItem) {
        nuvioRepository.installProvider(item)
        refreshProvidersList()
    }

    fun syncNuvioManifest(onComplete: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val count = nuvioRepository.syncManifestOnline()
            refreshProvidersList()
            onComplete(count)
        }
    }

    fun testNuvioProvider(id: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val res = nuvioRepository.testProviderLive(id)
            onResult(res)
        }
    }

    fun reloadProviders() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshProvidersList()
            loadTrending()
        }
    }

    fun setActiveProvider(providerId: String) {
        feedLoadingJob?.cancel()
        feedLoadingJob = null
        // Stop any background/previous source video if user switches source tabs on the home screen
        if (_currentScreen.value != AppScreen.PLAYER) {
            activePlaybackJob?.cancel()
            activePlaybackJob = null
            selectStreamJob?.cancel()
            selectStreamJob = null
            com.example.ui.player.GlobalPlayerManager.stopAndClear()
            _activeVideoId.value = null
            _activeVideoItem.value = null
            _extractionResult.value = null
            _isPlaying.value = false
        }
        _isLoadingTrending.value = true
        _isFeedRefreshing.value = false
        _searchResults.value = emptyList()
        _trendingVideos.value = emptyList()
        _searchQuery.value = ""
        _activeProviderId.value = providerId
        if (providerId.startsWith("vega_")) {
            com.example.vega.VegaProviderClient.isVegaGloballyEnabled = true
            if (!vegaRepository.isVegaMasterEnabled()) {
                vegaRepository.setVegaMasterEnabled(true)
            }
        }
        if (isAdultProviderId(providerId)) {
            _adultContentEnabled.value = true
            try {
                // Keep persistent pref as false so app always launches in normal mode after close/reopen
                settingsPrefs.edit().putBoolean("adult_content_enabled", false).apply()
            } catch (_: Exception) {}
        } else if (providerId == "rutube" || providerId == "olamovies" || providerId == "tencent" || providerId == "youtube" || providerId == "dailymotion" || providerId == "archive_org" || providerId == "torrent" || providerId == "sonyliv" || providerId == "hotstar" || providerId == "bilibili" || providerId == "amazonminitv" || providerId == "crunchyroll" || providerId.startsWith("vega_")) {
            _adultContentEnabled.value = false
            try {
                settingsPrefs.edit().putBoolean("adult_content_enabled", false).apply()
            } catch (_: Exception) {}
        }
        if (!_enabledProviderIds.value.contains(providerId)) {
            _enabledProviderIds.value = _enabledProviderIds.value + providerId
        }
        refreshProvidersList()
        loadTrending(forceRefresh = true)
    }

    fun toggleProviderEnabled(providerId: String) {
        val current = _enabledProviderIds.value
        val newState = !current.contains(providerId)
        toggleProviderEnabled(providerId, newState)
    }

    private fun refreshProvidersList() {
        val activeId = _activeProviderId.value
        val adultEnabled = _adultContentEnabled.value
        val enabledSet = _enabledProviderIds.value.toMutableSet()

        if (!enabledSet.contains("all")) {
            enabledSet.add("all")
            _enabledProviderIds.value = enabledSet
            try { settingsPrefs.edit().putStringSet("enabled_provider_ids", enabledSet).apply() } catch (_: Exception) {}
        }

        val uiList = mutableListOf<ProviderUiItem>()

        if (adultEnabled) {
            uiList.add(
                ProviderUiItem(
                    id = "all",
                    name = "All 18+ Sources",
                    description = "Aggregated 18+ feed combining all enabled adult providers",
                    category = "18+",
                    isEnabled = enabledSet.contains("all"),
                    isDefault = (activeId == "all")
                )
            )
            val adultProviders = listOf(
                Triple("xnxx", "XNXX", "XNXX HD adult video tube catalog & high-speed streaming"),
                Triple("hellporno", "HellPorno", "HellPorno HD adult video streams & categories"),
                Triple("stripchat", "Stripchat (Live Cams)", "Live interactive adult webcam broadcast rooms & models"),
                Triple("chaturbate", "Chaturbate (Live Cams)", "Live interactive adult webcam rooms & broadcast shows"),
                Triple("sextb", "SEXТB (StreamTB)", "SEXТB Asian & Japanese adult video catalog with native StreamTB HLS resolution"),
                Triple("supjav", "SupJav (FHD Stream)", "SupJav Asian & Japanese adult video catalog with TVLogy & StreamWish 1080p HLS"),
                Triple("123av", "123AV (JAV & Player)", "123AV Japanese Adult Video catalog & JAVPlayer HLS direct streams"),
                Triple("javtiful", "Javtiful (JAV)", "Javtiful trending JAV video catalog & high-speed streaming"),
                Triple("jav_all", "All JAV Sources", "Aggregated JAV trending feed & releases across all JAV providers"),
                Triple("pornhub", "Pornhub", "Pornhub video catalog, playlists, users & Thumbzilla"),
                Triple("xvideos", "XVideos", "XVideos video catalog"),
                Triple("cam4", "CAM4 (Live Shows)", "Live adult webcam performers & shows"),
                Triple("cammodels", "CamModels (Live)", "Live webcam models stream catalog"),
                Triple("noodlemagazine", "NoodleMagazine", "NoodleMagazine video catalog & high-speed streaming"),
                Triple("thisvid", "ThisVid", "ThisVid video catalog & playlists"),
                Triple("tnaflix", "TNAFlix", "TNAFlix video streaming catalog"),
                Triple("spankbang", "SpankBang", "SpankBang HD/4K video catalog & direct streams"),
                Triple("playvid", "Playvid", "Playvid high quality video catalog & streams"),
                Triple("txxx", "TXXX", "TXXX HD adult video tube catalog"),
                Triple("eporner", "Eporner", "Eporner video catalog"),
                Triple("hanime1", "Hanime1", "Hanime1 Anime & HLS video catalog"),
                Triple("redtube", "RedTube", "RedTube video catalog"),
                Triple("xhamster", "XHamster", "XHamster video catalog"),
                Triple("beeg", "Beeg", "Beeg video catalog"),
                Triple("4tube", "4tube", "4tube video catalog"),
                Triple("rule34video", "Rule34Video", "Rule34Video animation catalog"),
                Triple("youporn", "YouPorn", "YouPorn video catalog")
            )
            for ((id, name, desc) in adultProviders) {
                uiList.add(
                    ProviderUiItem(
                        id = id,
                        name = name,
                        description = desc,
                        category = "18+",
                        isEnabled = enabledSet.contains(id),
                        isDefault = (activeId == id)
                    )
                )
            }
        } else {
            // Mainstream / Normal provider sources (Clean, working providers only)
            uiList.add(
                ProviderUiItem(
                    id = "all",
                    name = "All Sources",
                    description = "Unified feed across all enabled video sources",
                    category = "Aggregator",
                    isEnabled = enabledSet.contains("all"),
                    isDefault = (activeId == "all")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "youtube",
                    name = "YouTube",
                    description = "Fast HD video streams, channels & global catalog",
                    category = "Video",
                    isEnabled = enabledSet.contains("youtube"),
                    isDefault = (activeId == "youtube")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "rutube",
                    name = "RuTube",
                    description = "Global videos, movies, gaming & creator channels",
                    category = "Video",
                    isEnabled = enabledSet.contains("rutube"),
                    isDefault = (activeId == "rutube")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "olamovies",
                    name = "OlaMovies",
                    description = "Movies, TV Series & 4K UHD direct streams (HubCloud / Gofile / Drive)",
                    category = "Cinema",
                    isEnabled = enabledSet.contains("olamovies"),
                    isDefault = (activeId == "olamovies")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "bilibili",
                    name = "Bilibili",
                    description = "Anime, ACG, gaming & HD creator streams",
                    category = "Video",
                    isEnabled = enabledSet.contains("bilibili"),
                    isDefault = (activeId == "bilibili")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "tencent",
                    name = "Tencent Video",
                    description = "Dramas, donghua, movies & series (v.qq.com)",
                    category = "Video/Cinema",
                    isEnabled = enabledSet.contains("tencent"),
                    isDefault = (activeId == "tencent")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "dailymotion",
                    name = "Dailymotion",
                    description = "Global videos, music, news & creator channels",
                    category = "Video",
                    isEnabled = enabledSet.contains("dailymotion"),
                    isDefault = (activeId == "dailymotion")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "archive_org",
                    name = "Archive.org",
                    description = "Classic cinema, public domain films & open video library",
                    category = "Library",
                    isEnabled = enabledSet.contains("archive_org"),
                    isDefault = (activeId == "archive_org")
                )
            )
            uiList.add(
                ProviderUiItem(
                    id = "torrent",
                    name = "Cinema & Anime (P2P)",
                    description = "Movies, TV Series & Anime via Butterfly MediaServer",
                    category = "Torrent",
                    providerType = com.example.model.ProviderType.TORRENT,
                    isEnabled = enabledSet.contains("torrent"),
                    isDefault = (activeId == "torrent")
                )
            )

            // Dynamic Vega Providers installed by user (only when master enabled)
            if (vegaRepository.isVegaMasterEnabled()) {
                val installedVega = vegaRepository.getInstalledProviders()
                for (vp in installedVega) {
                    val vId = "vega_${vp.id}"
                    uiList.add(
                        ProviderUiItem(
                            id = vId,
                            name = vp.name,
                            description = "Vega media provider: ${vp.name}",
                            category = "Vega",
                            providerType = com.example.model.ProviderType.VEGA,
                            isEnabled = vp.isEnabled && enabledSet.contains(vId),
                            isDefault = (activeId == vId)
                        )
                    )
                }
            }

            // Dynamic VidSrc Individual Server Mirrors installed by user
            if (vidSrcRepository.isMasterEnabled.value) {
                val installedVidSrc = vidSrcRepository.installedProviders.value
                for (vsp in installedVidSrc) {
                    val vId = "vidsrc_${vsp.id}"
                    uiList.add(
                        ProviderUiItem(
                            id = vId,
                            name = vsp.name,
                            description = "VidSrc cloud mirror: ${vsp.name}",
                            category = "VidSrc",
                            providerType = com.example.model.ProviderType.EMBED,
                            isEnabled = vsp.isEnabled && enabledSet.contains(vId),
                            isDefault = (activeId == vId)
                        )
                    )
                }
            }

            // Dynamic Decryptor Individual Stream Engines installed by user
            if (decryptorRepository.isMasterEnabled.value) {
                val installedDec = decryptorRepository.installedProviders.value
                for (dec in installedDec) {
                    val dId = "decryptor_${dec.id}"
                    uiList.add(
                        ProviderUiItem(
                            id = dId,
                            name = dec.name,
                            description = "Decryptor stream engine: ${dec.name}",
                            category = "Decryptor",
                            providerType = com.example.model.ProviderType.DECRYPTOR,
                            isEnabled = dec.isEnabled && enabledSet.contains(dId),
                            isDefault = (activeId == dId)
                        )
                    )
                }
            }

            // Dynamic TMDB Individual Embed Sources installed by user
            if (tmdbRepository.isMasterEnabled.value) {
                val installedTMDB = tmdbRepository.installedProviders.value
                for (tp in installedTMDB) {
                    val tId = "tmdb_${tp.id}"
                    uiList.add(
                        ProviderUiItem(
                            id = tId,
                            name = tp.name,
                            description = "TMDB cinema source: ${tp.name}",
                            category = "TMDB",
                            providerType = com.example.model.ProviderType.EMBED,
                            isEnabled = tp.isEnabled && enabledSet.contains(tId),
                            isDefault = (activeId == tId)
                        )
                    )
                }
            }

            // Dynamic Nuvio Multi-Source Scrapers
            if (nuvioRepository.isMasterEnabled.value) {
                val installedNuvio = nuvioRepository.installedProviders.value
                for (np in installedNuvio) {
                    val nId = "nuvio_${np.id}"
                    uiList.add(
                        ProviderUiItem(
                            id = nId,
                            name = np.name,
                            description = np.description.ifBlank { "Nuvio streaming provider: ${np.name}" },
                            category = "Nuvio",
                            providerType = com.example.model.ProviderType.NUVIO,
                            isEnabled = np.isEnabled && (enabledSet.isEmpty() || enabledSet.contains(nId)),
                            isDefault = (activeId == nId)
                        )
                    )
                }
            }
        }

        _availableProviders.value = uiList

        // Ensure active provider matches the current mode's provider list
        if (uiList.none { it.id == _activeProviderId.value }) {
            _activeProviderId.value = uiList.firstOrNull()?.id ?: "all"
        }
    }

    private val videoCacheRepo = com.example.db.VideoCacheRepository(application)

    private val searchPrefs = application.getSharedPreferences("user_recent_searches", android.content.Context.MODE_PRIVATE)

    private fun loadRecentSearches(): List<String> {
        val raw = searchPrefs.getString("recent_history", null) ?: return emptyList()
        return try {
            raw.split("|||").filter { query ->
                query.isNotBlank() &&
                !query.startsWith("http://", ignoreCase = true) &&
                !query.startsWith("https://", ignoreCase = true) &&
                !query.startsWith("www.", ignoreCase = true) &&
                !query.startsWith("Link", ignoreCase = true) &&
                !query.contains("copy link", ignoreCase = true) &&
                !query.contains("how to copy", ignoreCase = true)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveRecentSearches(list: List<String>) {
        searchPrefs.edit().putString("recent_history", list.joinToString("|||")).apply()
    }

    private val _recentSearches = MutableStateFlow<List<String>>(loadRecentSearches())
    val recentSearches: StateFlow<List<String>> = combine(_recentSearches, _adultContentEnabled) { searches, adultEnabled ->
        if (adultEnabled) searches else searches.filterNot { isAdultSearchQuery(it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _trendingTopics = MutableStateFlow<List<String>>(com.example.util.ExploreMediaHelper.getCuratedTrendingTopics())
    val trendingTopics: StateFlow<List<String>> = _trendingTopics.asStateFlow()

    fun loadTrendingTopics() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val topics = com.example.util.ExploreMediaHelper.fetchTrendingSearchTopics()
                if (topics.isNotEmpty()) {
                    _trendingTopics.value = topics
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "Failed to load real trending topics: ${e.message}")
            }
        }
    }

    init {
        refreshProvidersList()
        loadTrending()
        viewModelScope.launch(Dispatchers.IO) {
            // Defer non-critical background tasks so app startup and initial video playback are instant
            kotlinx.coroutines.delay(2000L)
            try {
                loadTrendingTopics()
            } catch (_: Exception) {}
            try {
                loadSubscriptionFeed()
            } catch (_: Exception) {}
            try {
                fetchAvailableVegaProviders()
            } catch (e: Exception) {
                Log.w("MainViewModel", "Remote Vega note: ${e.message}")
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            videoCacheRepo.searchHistoryFlow.collect { roomSearches ->
                if (roomSearches.isNotEmpty()) {
                    val prev = _recentSearches.value
                    _recentSearches.value = roomSearches
                    if (prev.isNotEmpty() && prev != roomSearches) {
                        refreshSearchDrivenRecommendations()
                    }
                }
            }
        }
        com.example.ui.player.GlobalPlayerManager.setPlaybackFailedListener {
            viewModelScope.launch(Dispatchers.Main) {
                tryNextFallbackStream()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Defer prefetching and search recommendations so app startup is instant, lightweight, and butter-smooth
            kotlinx.coroutines.delay(3500L)
            if (_recentSearches.value.isNotEmpty()) {
                refreshSearchDrivenRecommendations()
            }
            if (_trendingVideos.value.isNotEmpty()) {
                com.example.util.ThumbnailOptimizer.preloadThumbnails(getApplication(), _trendingVideos.value.take(8))
            }
        }
    }

    fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.isBlank() ||
            q.startsWith("http://", ignoreCase = true) ||
            q.startsWith("https://", ignoreCase = true) ||
            q.startsWith("www.", ignoreCase = true) ||
            q.startsWith("Link", ignoreCase = true) ||
            q.contains("copy link", ignoreCase = true) ||
            q.contains("how to copy", ignoreCase = true)
        ) return
        val filtered = _recentSearches.value.filterNot { it.equals(q, ignoreCase = true) }
        val updated = (listOf(q) + filtered).take(20)
        _recentSearches.value = updated
        saveRecentSearches(updated)
        refreshSearchDrivenRecommendations()
        viewModelScope.launch {
            videoCacheRepo.addSearchQuery(q)
            firebaseCoordinator.onSearchQueryRecorded(q)
        }
    }

    fun removeRecentSearch(query: String) {
        val updated = _recentSearches.value.filterNot { it.equals(query, ignoreCase = true) }
        _recentSearches.value = updated
        saveRecentSearches(updated)
        refreshSearchDrivenRecommendations()
        viewModelScope.launch {
            videoCacheRepo.removeSearchQuery(query)
            firebaseCoordinator.onSearchQueryRemoved(query)
        }
    }

    fun clearAllRecentSearches() {
        _recentSearches.value = emptyList()
        saveRecentSearches(emptyList())
        _searchDrivenRecommendations.value = emptyList()
        _latestSearchIntent.value = null
        viewModelScope.launch {
            videoCacheRepo.clearSearchHistory()
        }
    }

    fun filterRankAndDeduplicateSearchResults(
        rawResults: List<VideoItem>,
        query: String
    ): List<VideoItem> {
        val qClean = query.trim().lowercase()
        if (qClean.isBlank()) return rawResults.distinctBy { "${it.providerId}_${it.id}" }

        val stopWords = setOf("a", "an", "the", "in", "of", "to", "for", "is", "and", "or", "on", "at", "by", "with", "from", "it", "video", "full", "hd")
        val queryTokens = qClean.split(Regex("[\\s\\-_/:]+")).filter { it.isNotBlank() }
        val significantTokens = queryTokens.filterNot { stopWords.contains(it) && queryTokens.size > 1 }
        val searchTokens = if (significantTokens.isNotEmpty()) significantTokens else queryTokens

        val scoredList = mutableListOf<Pair<VideoItem, Double>>()

        for (item in rawResults) {
            if (item.id.isBlank()) continue
            if (isBlockedVideo(item)) continue
            if (!com.example.util.LanguageFilterHelper.isAllowedVideoItem(item)) continue
            if (!_adultContentEnabled.value && isAdultVideoItem(item)) continue

            val titleLower = item.title.lowercase()
            val channelLower = (item.uploaderName ?: "").lowercase()
            val descLower = (item.description ?: "").lowercase()

            var score = 0.0

            if (titleLower == qClean) {
                score += 3000.0
            } else if (titleLower.contains(qClean)) {
                score += 1500.0
            } else if (qClean.contains(titleLower) && titleLower.length >= 4) {
                score += 800.0
            }

            if (channelLower == qClean) {
                score += 2000.0
            } else if (channelLower.contains(qClean) || qClean.contains(channelLower)) {
                score += 1000.0
            }

            var matchedTokensCount = 0
            for (token in searchTokens) {
                var tokenMatched = false
                if (titleLower.contains(token)) {
                    score += 400.0
                    tokenMatched = true
                }
                if (channelLower.contains(token)) {
                    score += 300.0
                    tokenMatched = true
                }
                if (descLower.contains(token)) {
                    score += 100.0
                    tokenMatched = true
                }
                if (tokenMatched) matchedTokensCount++
            }

            if (matchedTokensCount == 0) {
                continue
            }

            if (searchTokens.size > 1 && matchedTokensCount >= searchTokens.size) {
                score += 1000.0
            }

            if (item.providerId == "youtube") {
                score += 150.0
            }
            if (item.viewCount > 0) {
                score += Math.min(300.0, Math.log10(item.viewCount.toDouble() + 1.0) * 40.0)
            }

            scoredList.add(item to score)
        }

        val sortedCandidates = scoredList.sortedByDescending { it.second }.map { it.first }

        val finalResults = mutableListOf<VideoItem>()
        val seenIds = mutableSetOf<String>()
        val seenNormTitles = mutableSetOf<String>()

        for (item in sortedCandidates) {
            val uniqueKey = "${item.providerId}_${item.id}"
            if (seenIds.contains(uniqueKey) || seenIds.contains(item.id)) continue

            val normTitle = normalizeTitleForCleanDeduplication(item.title)
            if (normTitle.length > 5 && seenNormTitles.contains(normTitle)) {
                continue
            }

            seenIds.add(uniqueKey)
            seenIds.add(item.id)
            if (normTitle.length > 5) {
                seenNormTitles.add(normTitle)
            }
            finalResults.add(item)
        }

        return finalResults
    }

    private fun normalizeTitleForCleanDeduplication(title: String): String {
        return title.lowercase()
            .replace(Regex("\\[(4k|1080p|720p|hd|uhd|official video|official music video|official audio|official trailer|full movie|trailer)\\]"), "")
            .replace(Regex("\\((4k|1080p|720p|hd|uhd|official video|official music video|official audio|official trailer|full movie|trailer)\\)"), "")
            .replace(Regex("[^a-z0-9]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun openChannel(channelName: String, avatarUrl: String? = null, channelUrlOrId: String? = null) {
        val trimmed = channelName.trim()
        if (trimmed.isBlank()) return
        val cleanAvatar = avatarUrl ?: com.example.util.ChannelLogoHelper.getBrandInfo(trimmed, avatarUrl).logoUrls.firstOrNull()
        _selectedChannelName.value = trimmed
        _selectedChannelAvatarUrl.value = cleanAvatar
        _currentScreen.value = AppScreen.CHANNEL
        loadChannelDetails(trimmed, cleanAvatar, channelUrlOrId)
    }

    private var channelLoadJob: Job? = null
    fun loadChannelDetails(channelName: String, avatarUrl: String? = null, channelUrlOrId: String? = null) {
        channelLoadJob?.cancel()
        channelLoadJob = viewModelScope.launch(Dispatchers.IO) {
            _isChannelLoading.value = true
            try {
                val brand = com.example.util.ChannelLogoHelper.getBrandInfo(channelName, avatarUrl)
                val isAdult = com.example.extractor.AdultChannelExtractor.isAdultChannel(channelName, channelUrlOrId)
                val isStudio = com.example.util.StudioDetector.isStudioName(channelName) ||
                                (channelUrlOrId != null && (channelUrlOrId.contains("torrent") || channelUrlOrId.contains("vega")))

                val isBilibili = channelUrlOrId?.contains("bilibili", ignoreCase = true) == true ||
                                 channelUrlOrId?.contains("space.bilibili.com", ignoreCase = true) == true ||
                                 channelUrlOrId?.contains("live.bilibili.com", ignoreCase = true) == true ||
                                 _activeProviderId.value == "bilibili"

                val isDailymotion = channelUrlOrId?.contains("dailymotion", ignoreCase = true) == true ||
                                     channelUrlOrId?.contains("dai.ly", ignoreCase = true) == true ||
                                     _activeProviderId.value == "dailymotion"

                if (isDailymotion) {
                    val dmDetails = com.example.extractor.DailymotionProvider.fetchChannelDetails(
                        channelNameOrUrl = channelUrlOrId ?: channelName,
                        fallbackAvatar = avatarUrl
                    )
                    _channelDetails.value = dmDetails
                    _channelVideos.value = dmDetails.videos
                } else if (isBilibili) {
                    val biliDetails = com.example.extractor.BilibiliProvider.fetchChannelDetails(
                        channelNameOrUrl = channelUrlOrId ?: channelName,
                        fallbackAvatar = avatarUrl
                    )
                    _channelDetails.value = biliDetails
                    _channelVideos.value = biliDetails.videos
                } else if (isAdult) {
                    val adultDetails = com.example.extractor.AdultChannelExtractor.fetchAdultChannelDetails(
                        channelName = channelName,
                        fallbackAvatar = avatarUrl,
                        channelUrlOrId = channelUrlOrId
                    )
                    _channelDetails.value = adultDetails
                    _channelVideos.value = adultDetails.videos
                } else if (isStudio) {
                    val targetStudioName = brand.brandName.ifBlank { channelName }
                    val targetLogo = avatarUrl ?: brand.logoUrls.firstOrNull()
                    val studioVideos = fetchStudioCatalogVideos(targetStudioName, targetLogo)

                    val studioDetails = com.example.model.ChannelDetails(
                        channelId = channelName.lowercase().replace("[^a-z0-9]".toRegex(), "_").take(30),
                        name = targetStudioName,
                        handle = "@${targetStudioName.replace(" ", "").lowercase()}",
                        avatarUrl = targetLogo,
                        subscriberCount = brand.subscriberCountText.ifBlank { "Official Studio • Verified" },
                        videoCount = "${studioVideos.size} Movies & Series",
                        description = "Official Studio Channel for $targetStudioName. Featuring movie & series releases, BitTorrent streams, and studio catalog.",
                        isSubscribed = isSubscribed(channelName),
                        videos = studioVideos
                    )
                    _channelDetails.value = studioDetails
                    _channelVideos.value = studioVideos
                } else {
                    val initialVideos = (_trendingVideos.value + _recommendedVideos.value).filter { item ->
                        item.uploaderName.equals(channelName, ignoreCase = true) ||
                        item.uploaderName.contains(channelName, ignoreCase = true)
                    }

                    val initialDetails = com.example.model.ChannelDetails(
                        channelId = channelName.lowercase().replace("[^a-z0-9]".toRegex(), "_").take(30),
                        name = channelName,
                        handle = "@${channelName.replace(" ", "").lowercase()}",
                        avatarUrl = avatarUrl ?: brand.logoUrls.firstOrNull(),
                        subscriberCount = brand.subscriberCountText.ifBlank { "850K subscribers" },
                        videoCount = if (initialVideos.isNotEmpty()) "${initialVideos.size} videos" else "90+ videos",
                        isSubscribed = isSubscribed(channelName),
                        videos = initialVideos
                    )
                    _channelDetails.value = initialDetails
                    _channelVideos.value = initialVideos

                    // Fetch real channel information and uploads
                    val fetched = YouTubeExtractorHelper.fetchChannelDetails(
                        channelNameOrUrl = channelUrlOrId ?: channelName,
                        context = getApplication(),
                        fallbackAvatar = avatarUrl
                    )
                    val isSub = isSubscribed(fetched.name) || isSubscribed(channelName)
                    val finalDetails = fetched.copy(
                        isSubscribed = isSub,
                        avatarUrl = fetched.avatarUrl ?: avatarUrl ?: brand.logoUrls.firstOrNull()
                    )
                    _channelDetails.value = finalDetails
                    _channelVideos.value = finalDetails.videos
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadChannelDetails failed for $channelName: ${e.message}")
            } finally {
                _isChannelLoading.value = false
            }
        }
    }

    private suspend fun fetchStudioCatalogVideos(studioName: String, studioLogoUrl: String?): List<VideoItem> {
        val resultList = mutableListOf<VideoItem>()
        val cleanLogo = studioLogoUrl ?: com.example.util.ChannelLogoHelper.getBrandInfo(studioName, studioLogoUrl).logoUrls.firstOrNull()

        // 1. Local feed matches
        val localMatches = (_trendingVideos.value + _recommendedVideos.value + _searchResults.value).filter { item ->
            item.uploaderName.equals(studioName, ignoreCase = true) ||
            item.uploaderName.contains(studioName, ignoreCase = true) ||
            com.example.util.StudioDetector.detectStudio(item.title, item.id.contains("tv")).equals(studioName, ignoreCase = true)
        }.map { item ->
            item.copy(uploaderName = studioName, uploaderAvatarUrl = cleanLogo ?: item.uploaderAvatarUrl)
        }
        resultList.addAll(localMatches)

        // 2. Fetch ExploreMedia / TMDB items matching studio
        try {
            val helper = com.example.util.ExploreMediaHelper
            val searchQuery = com.example.util.StudioDetector.getStudioSearchQuery(studioName)
            val exploreItems = helper.searchAll(searchQuery) +
                               helper.fetchCategoryItems(com.example.model.ExploreMediaType.MOVIE) +
                               helper.fetchCategoryItems(com.example.model.ExploreMediaType.TV)

            val studioMatched = exploreItems.filter { item ->
                val detected = com.example.util.StudioDetector.detectStudio(item.title, item.mediaType == com.example.model.ExploreMediaType.TV)
                detected.equals(studioName, ignoreCase = true) || item.title.contains(searchQuery, ignoreCase = true)
            }.map { item ->
                val yearStr = if (!item.releaseYear.isNullOrBlank()) " (${item.releaseYear})" else ""
                val thumb = item.backdropUrl?.ifBlank { null } ?: item.posterUrl
                VideoItem(
                    id = "torrent_media_${item.id}",
                    title = "${item.title}$yearStr",
                    uploaderName = studioName,
                    uploaderAvatarUrl = cleanLogo,
                    thumbnailUrl = thumb,
                    durationSeconds = -1L,
                    providerId = "torrent",
                    description = item.overview ?: "",
                    uploadDate = item.releaseYear
                )
            }
            resultList.addAll(studioMatched)
        } catch (e: Exception) {
            Log.w("MainViewModel", "fetchStudioCatalogVideos error for $studioName: ${e.message}")
        }

        return resultList.distinctBy { if (it.id.isNotBlank()) it.id else it.title }
    }

    private var suggestionJob: kotlinx.coroutines.Job? = null

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        suggestionJob?.cancel()

        val q = query.trim()
        if (q.isBlank()) {
            _searchSuggestions.value = emptyList()
            return
        }

        suggestionJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(120L)
            if (!isActive) return@launch

            val suggestions = com.example.util.UniversalSearchSuggestionEngine.getSuggestions(
                query = q,
                adultEnabled = _adultContentEnabled.value,
                activeProviderId = _activeProviderId.value,
                recentSearches = _recentSearches.value
            )

            if (isActive) {
                _searchSuggestions.value = suggestions
            }
        }
    }

    private val searchFastCache = java.util.concurrent.ConcurrentHashMap<String, List<VideoItem>>()
    private var searchJob: kotlinx.coroutines.Job? = null

    fun loadHomeCategoryTopic(category: String) {
        val cleanTag = category.trim()
        if (cleanTag.isBlank() || cleanTag.equals("All", ignoreCase = true)) {
            loadTrending(forceRefresh = true)
            return
        }
        feedLoadingJob?.cancel()
        _isLoadingTrending.value = true
        _feedError.value = null
        feedLoadingJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val activeProv = _activeProviderId.value.lowercase()
                val adultEnabled = _adultContentEnabled.value || isAdultProviderId(activeProv)
                val enabledSet = _enabledProviderIds.value
                val collected = java.util.Collections.synchronizedList(mutableListOf<VideoItem>())

                supervisorScope {
                    if (adultEnabled) {
                        val targetAdult = if (activeProv == "all") {
                            listOf("supjav", "sextb", "123av", "xnxx", "eporner", "spankbang", "pornhub")
                        } else {
                            listOf(activeProv)
                        }
                        targetAdult.forEach { p ->
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(7000L) {
                                    com.example.extractor.MultiSourceProvider.search(getApplication(), p, cleanTag, 20, 1)
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                    } else {
                        if ((activeProv == "all" || activeProv == "youtube") && enabledSet.contains("youtube")) {
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                    com.example.extractor.YouTubeExtractorHelper.searchYouTube(cleanTag, getApplication())
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                        if ((activeProv == "all" || activeProv == "bilibili") && enabledSet.contains("bilibili")) {
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                    com.example.extractor.BilibiliProvider.searchBilibili(cleanTag, 1, 20)
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                        if ((activeProv == "all" || activeProv == "tencent") && enabledSet.contains("tencent")) {
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                    com.example.extractor.TencentProvider.search(cleanTag, 20)
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                        if ((activeProv == "all" || activeProv == "olamovies") && enabledSet.contains("olamovies")) {
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(8000L) {
                                    com.example.extractor.OlaMoviesProvider.search(cleanTag, 20, 1, getApplication())
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                        if ((activeProv == "all" || activeProv == "dailymotion") && enabledSet.contains("dailymotion")) {
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                    com.example.extractor.DailymotionProvider.search(cleanTag, 15)
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                        if ((activeProv == "all" || activeProv == "rutube") && enabledSet.contains("rutube")) {
                            launch(Dispatchers.IO) {
                                val res = kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                    com.example.extractor.RutubeProvider.search(cleanTag, 20, 1)
                                } ?: emptyList()
                                if (res.isNotEmpty()) synchronized(collected) { collected.addAll(res) }
                            }
                        }
                    }
                }
                val items = synchronized(collected) { collected.toList() }
                    .distinctBy { (it.providerId ?: "") + "_" + it.id }
                if (items.isNotEmpty()) {
                    _trendingVideos.value = com.example.util.UniversalTranslator.translateVideoItemList(items)
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "loadHomeCategoryTopic error: ${e.message}")
            } finally {
                _isLoadingTrending.value = false
                _isFeedRefreshing.value = false
            }
        }
    }

    private val prefetchedDirectUrlStreams = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, StreamData>>()

    fun performSearch(query: String? = null, exactLiteral: Boolean = false) {
        val rawInput = (query ?: _searchQuery.value).trim()
        if (rawInput.isBlank()) return
        if (query != null && _searchQuery.value != rawInput) {
            _searchQuery.value = rawInput
        }

        val tagAnalysis = com.example.util.CategoryTagDetector.analyzeQuery(rawInput)
        _detectedCategoryTags.value = tagAnalysis.detectedTags

        val rawCleanQuery = if (!exactLiteral && tagAnalysis.cleanTitle.isNotBlank()) tagAnalysis.cleanTitle else rawInput
        var sanitized = if (exactLiteral) {
            com.example.util.SmartSearchSanitizer.CleanQueryResult(
                originalQuery = rawInput,
                cleanQuery = rawInput,
                wasCleaned = false,
                didYouMean = null,
                noiseDescription = null
            )
        } else {
            com.example.util.SmartSearchSanitizer.sanitizeQuery(rawCleanQuery)
        }
        _activeSearchSanitizedResult.value = sanitized

        var searchTarget = sanitized.cleanQuery
        var correctedTarget = sanitized.didYouMean
        if (!tagAnalysis.isUrl) {
            addRecentSearch(searchTarget)
        }

        searchJob?.cancel()
        _isSearching.value = true
        _searchResults.value = emptyList()
        _directUrlMatchItem.value = null

        currentSearchPage = 1

        searchJob = viewModelScope.launch(Dispatchers.IO) {
            _feedError.value = null
            try {
                // If query is a URL, resolve direct link video metadata directly and return immediately without searching other videos
                if (tagAnalysis.isUrl) {
                    try {
                        val targetUrl = tagAnalysis.cleanTitle.ifBlank { rawInput.trim() }
                        val provId = tagAnalysis.detectedProviderId ?: "youtube"
                        if (provId == "sextb") {
                            com.example.extractor.SextbProvider.registerPageUrl(targetUrl, targetUrl)
                        }
                        val extResult = kotlinx.coroutines.withTimeoutOrNull(14000L) {
                            com.example.extractor.YouTubeExtractorHelper.resolveStream(targetUrl, getApplication(), provId)
                        }
                        val directVideo = if (extResult is com.example.extractor.YouTubeExtractorHelper.ExtractionResult.Success) {
                            val stream = extResult.streamData
                            val now = System.currentTimeMillis()
                            val effectiveId = stream.videoId.ifBlank { targetUrl }
                            prefetchedDirectUrlStreams[targetUrl] = now to stream
                            prefetchedDirectUrlStreams[rawInput.trim()] = now to stream
                            prefetchedDirectUrlStreams[effectiveId] = now to stream
                            if (provId == "sextb") {
                                com.example.extractor.SextbProvider.registerPageUrl(effectiveId, targetUrl)
                            }
                            VideoItem(
                                id = effectiveId,
                                title = stream.title.ifBlank { "Direct Video Link" },
                                uploaderName = stream.channelName.ifBlank { provId.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.ROOT) else it.toString() } },
                                uploaderUrl = targetUrl,
                                uploaderAvatarUrl = stream.channelAvatarUrl,
                                thumbnailUrl = stream.thumbnailUrl,
                                providerId = provId,
                                description = stream.description
                            )
                        } else {
                            VideoItem(
                                id = targetUrl,
                                title = "Direct Video Link ($provId)",
                                uploaderName = provId.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.ROOT) else it.toString() },
                                uploaderUrl = targetUrl,
                                thumbnailUrl = null,
                                providerId = provId,
                                description = targetUrl
                            )
                        }
                        val translatedHero = com.example.util.UniversalTranslator.translateVideoItem(directVideo)
                        _directUrlMatchItem.value = translatedHero
                        _searchResults.value = listOf(translatedHero)
                        _isSearching.value = false

                        if (translatedHero.title.isNotBlank() && !translatedHero.title.contains("Direct Video Link", ignoreCase = true)) {
                            val cleanTitle = translatedHero.title
                                .replace(Regex("(?i)\\[.*?\\]|\\(.*?\\)|official music video|official video|full movie|hd|4k|1080p"), "")
                                .trim()
                            if (cleanTitle.isNotBlank()) {
                                addRecentSearch(cleanTitle)
                            }
                        }
                        return@launch
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Direct URL match extraction note: ${e.message}")
                    }
                } else if (rawCleanQuery.length >= 3 && com.example.util.SmartSearchSanitizer.findFuzzyMatch(rawCleanQuery) == null) {
                    // Smart async typo correction (YouTube / Google / DDG suggest)
                    try {
                        val smart = com.example.util.SmartSearchSanitizer.resolveSmartQuery(rawCleanQuery)
                        if (smart.didYouMean != null && !smart.cleanQuery.equals(searchTarget, ignoreCase = true)) {
                            sanitized = smart
                            _activeSearchSanitizedResult.value = smart
                            searchTarget = smart.cleanQuery
                            correctedTarget = smart.didYouMean
                        }
                    } catch (e: Exception) {
                        Log.d("MainViewModel", "Smart query resolution note: ${e.message}")
                    }
                }

                val isBiliSearch = searchTarget.startsWith("bilisearch", ignoreCase = true)
                val filterSource = _searchFilter.value.sourceProviderId.trim()
                val isFilterActive = filterSource.isNotBlank() && !filterSource.equals("ALL", ignoreCase = true)
                val activeProv = when {
                    isBiliSearch -> "bilibili"
                    isFilterActive -> filterSource.lowercase()
                    else -> _activeProviderId.value.lowercase()
                }
                val isProvAdult = isAdultProviderId(activeProv)
                val isQueryAdult = tagAnalysis.isAdultTagDetected || isAdultSearchQuery(searchTarget)
                val adultEnabled = _adultContentEnabled.value || isProvAdult || isQueryAdult
                val enabledSet = _enabledProviderIds.value

                val collectedList = java.util.Collections.synchronizedList(mutableListOf<VideoItem>())

                val updateUiResults: suspend () -> Unit = {
                    if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != false && _searchQuery.value.isNotBlank()) {
                        val snapshot = synchronized(collectedList) { collectedList.toList() }
                        val distinct = snapshot.distinctBy { (it.providerId ?: "") + "_" + it.id }
                        val filtered = distinct.filter {
                            if (activeProv != "all") {
                                com.example.util.SourceTagHelper.matchesProvider(it.providerId, activeProv)
                            } else {
                                if (adultEnabled) {
                                    (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                                } else {
                                    !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                                }
                            }
                        }
                        val liveTaste = getLiveTasteVector(filtered)
                        val ranked = com.example.util.SearchRelevanceScorer.rankSearchResults(
                            items = filtered,
                            query = searchTarget,
                            correctedQuery = correctedTarget ?: sanitized.cleanQuery,
                            userTasteVector = liveTaste,
                            preserveProviderResults = (activeProv != "all")
                        )
                        val translatedResults = com.example.util.UniversalTranslator.translateVideoItemList(ranked)
                        if (_searchQuery.value.isNotBlank()) {
                            _searchResults.value = translatedResults
                        }
                    }
                }

                supervisorScope {
                    val isSpecificSource = (activeProv != "all")

                    if (isSpecificSource) {
                        // SINGLE SOURCE DEDICATED SEARCH: Query ONLY the selected source
                        launch(Dispatchers.IO) {
                            try {
                                val singleResults: List<VideoItem> = when (activeProv) {
                                    "youtube", "yt" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(9000L) {
                                            com.example.extractor.YouTubeExtractorHelper.searchYouTube(searchTarget, getApplication())
                                        } ?: emptyList()
                                    }
                                    "bilibili", "bili" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(9000L) {
                                            com.example.extractor.BilibiliProvider.searchBilibili(searchTarget, 1, 30)
                                        } ?: emptyList()
                                    }
                                    "dailymotion", "dm" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(8000L) {
                                            com.example.extractor.DailymotionProvider.search(searchTarget, 30)
                                        } ?: emptyList()
                                    }
                                    "rutube", "rt" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(8000L) {
                                            com.example.extractor.RutubeProvider.search(searchTarget, 30, 1)
                                        } ?: emptyList()
                                    }
                                    "archive_org", "archive", "ia" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(9000L) {
                                            com.example.extractor.ArchiveOrgProvider.search(searchTarget, 1)
                                        } ?: emptyList()
                                    }
                                    "tencent", "vqq", "qq", "wetv" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(10000L) {
                                            com.example.extractor.TencentProvider.search(searchTarget, 30)
                                        } ?: emptyList()
                                    }
                                    "tmdb_embed", "tmdb", "tmdb_movies" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(10000L) {
                                            com.example.extractor.TMDBEmbedProvider.search(searchTarget, 30, context = getApplication())
                                        } ?: emptyList()
                                    }
                                    "vidsrc" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(10000L) {
                                            com.example.extractor.VidSrcProvider.search(searchTarget, 30)
                                        } ?: emptyList()
                                    }
                                    "decryptor" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(10000L) {
                                            com.example.extractor.DecryptorProvider.search(searchTarget, 30)
                                        } ?: emptyList()
                                    }
                                    "nuvio" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(10000L) {
                                            com.example.extractor.NuvioProvider.search(searchTarget, 30, context = getApplication())
                                        } ?: emptyList()
                                    }
                                    "tubitv", "tubi" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(9000L) {
                                            com.example.extractor.TubiTvProvider.search(searchTarget, 30)
                                        } ?: emptyList()
                                    }
                                    "olamovies", "ola" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(12000L) {
                                            com.example.extractor.OlaMoviesProvider.search(searchTarget, 30, 1, getApplication())
                                        } ?: emptyList()
                                    }
                                    "torrent", "jikan_anime", "anime" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(9000L) {
                                            searchTorrentMedia(searchTarget)
                                        } ?: emptyList()
                                    }
                                    "eporner" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(7000L) {
                                            com.example.extractor.EpornerProvider.search(searchTarget, 30)
                                        } ?: emptyList()
                                    }
                                    "spankbang" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(7000L) {
                                            com.example.extractor.SpankBangProvider.search(searchTarget, 30, 1)
                                        } ?: emptyList()
                                    }
                                    "xnxx" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(7000L) {
                                            com.example.extractor.XnxxProvider.search(searchTarget, 30, 1)
                                        } ?: emptyList()
                                    }
                                    "hellporno" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(7000L) {
                                            com.example.extractor.HellPornoProvider.search(searchTarget, 30, 1)
                                        } ?: emptyList()
                                    }
                                    "sextb" -> {
                                        kotlinx.coroutines.withTimeoutOrNull(12000L) {
                                            com.example.extractor.SextbProvider.search(searchTarget, 30, 1, getApplication())
                                        } ?: emptyList()
                                    }
                                    else -> {
                                        if (activeProv.startsWith("vega_")) {
                                            val rawVegaId = activeProv.removePrefix("vega_")
                                            kotlinx.coroutines.withTimeoutOrNull(15000L) {
                                                val vResults = com.example.vega.VegaProviderClient.search(rawVegaId, searchTarget)
                                                vResults.map { vItem ->
                                                    val isTv = vItem.title.contains("season", ignoreCase = true) || vItem.title.contains("series", ignoreCase = true) || vItem.title.contains("s0", ignoreCase = true)
                                                    val studio = com.example.util.StudioDetector.detectStudio(vItem.title, isTv)
                                                    val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, vItem.title).logoUrls.firstOrNull()
                                                    VideoItem(
                                                        id = "vega_${rawVegaId}::${vItem.link}",
                                                        title = vItem.title,
                                                        uploaderName = studio,
                                                        uploaderAvatarUrl = studioLogo,
                                                        thumbnailUrl = vItem.imageUrl ?: "",
                                                        durationSeconds = -1L,
                                                        providerId = activeProv
                                                    )
                                                }
                                            } ?: emptyList()
                                        } else {
                                            kotlinx.coroutines.withTimeoutOrNull(12000L) {
                                                com.example.extractor.MultiSourceProvider.search(getApplication(), activeProv, searchTarget, 30)
                                            } ?: emptyList()
                                        }
                                    }
                                }
                                val normalizedResults = singleResults.map { item ->
                                    if (item.providerId.isNullOrBlank() || item.providerId == "unknown") {
                                        item.copy(providerId = activeProv)
                                    } else item
                                }
                                if (normalizedResults.isNotEmpty()) {
                                    synchronized(collectedList) { collectedList.addAll(normalizedResults) }
                                    updateUiResults()
                                }
                            } catch (e: Exception) {
                                Log.w("MainViewModel", "Single source search note for $activeProv: ${e.message}")
                            }
                        }
                    } else if (adultEnabled) {
                        // MULTI SOURCE 18+ SEARCH: Query ONLY adult sources in parallel
                        // 0. SEXTB & SupJav (High priority for JAV codes, actresses, and full movies)
                        if (enabledSet.contains("sextb")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val stbResults = kotlinx.coroutines.withTimeoutOrNull(8500L) {
                                        com.example.extractor.SextbProvider.search(searchTarget, 24, 1, getApplication())
                                    } ?: emptyList()
                                    if (stbResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(stbResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        if (enabledSet.contains("supjav")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val sjResults = kotlinx.coroutines.withTimeoutOrNull(8500L) {
                                        com.example.extractor.SupJavProvider.search(searchTarget, 20, 1)
                                    } ?: emptyList()
                                    if (sjResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(sjResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 1. Eporner
                        if (enabledSet.contains("eporner")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val epResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.EpornerProvider.search(searchTarget, 25)
                                    } ?: emptyList()
                                    if (epResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(epResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 2. SpankBang
                        if (enabledSet.contains("spankbang")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val sbResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.SpankBangProvider.search(searchTarget, 20, 1)
                                    } ?: emptyList()
                                    if (sbResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(sbResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 3. XNXX
                        if (enabledSet.contains("xnxx")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val xnResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.XnxxProvider.search(searchTarget, 20, 1)
                                    } ?: emptyList()
                                    if (xnResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(xnResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 4. HellPorno
                        if (enabledSet.contains("hellporno")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val hpResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.HellPornoProvider.search(searchTarget, 20, 1)
                                    } ?: emptyList()
                                    if (hpResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(hpResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 5. Additional Adult Multi-Sources
                        val otherAdultSources = listOf("pornhub", "xvideos", "stripchat", "chaturbate", "123av")
                            .filter { enabledSet.contains(it) }
                        val multiSourceSemaphore = Semaphore(4)
                        otherAdultSources.forEach { prov ->
                            launch(Dispatchers.IO) {
                                multiSourceSemaphore.withPermit {
                                    try {
                                        val provResults = kotlinx.coroutines.withTimeoutOrNull(6500L) {
                                            com.example.extractor.MultiSourceProvider.search(getApplication(), prov, searchTarget, 20)
                                        } ?: emptyList()
                                        if (provResults.isNotEmpty()) {
                                            synchronized(collectedList) { collectedList.addAll(provResults) }
                                            updateUiResults()
                                        }
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    } else {
                        // MULTI SOURCE NORMAL SEARCH: Strictly ENABLED normal providers only (no 18+ sources)
                        // 1. YouTube
                        if (!isBiliSearch && (enabledSet.contains("youtube") || activeProv == "all")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val ytResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.YouTubeExtractorHelper.searchYouTube(searchTarget, getApplication())
                                    } ?: emptyList()
                                    if (ytResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(ytResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 2. Bilibili
                        if (enabledSet.contains("bilibili") || isBiliSearch || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val biliResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.BilibiliProvider.searchBilibili(searchTarget, 1, 20)
                                    } ?: emptyList()
                                    if (biliResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(biliResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 3. Tencent Video (WeTV)
                        if (enabledSet.contains("tencent") || enabledSet.contains("wetv") || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val tencentResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.TencentProvider.search(searchTarget, 20)
                                    } ?: emptyList()
                                    if (tencentResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(tencentResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 3b. OlaMovies (Native Worker proxy)
                        if (enabledSet.contains("olamovies") || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val olaResults = kotlinx.coroutines.withTimeoutOrNull(8000L) {
                                        com.example.extractor.OlaMoviesProvider.search(searchTarget, 24, 1, getApplication())
                                    } ?: emptyList()
                                    if (olaResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(olaResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 3c. RuTube
                        if (enabledSet.contains("rutube") || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val rtResults = kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                        com.example.extractor.RutubeProvider.search(searchTarget, 20, 1)
                                    } ?: emptyList()
                                    if (rtResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(rtResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 4. TMDB Embed (Only if user installed and enabled it)
                        val tmdbActive = tmdbRepository.isMasterEnabled.value && tmdbRepository.installedProviders.value.any { it.isEnabled }
                        if (tmdbActive && (enabledSet.contains("tmdb_embed") || enabledSet.contains("tmdb") || activeProv == "all")) {
                            launch(Dispatchers.IO) {
                                try {
                                    val tmdbResults = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                        com.example.extractor.TMDBEmbedProvider.search(searchTarget, 20, context = getApplication())
                                    } ?: emptyList()
                                    if (tmdbResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(tmdbResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 6. Dailymotion
                        if (enabledSet.contains("dailymotion") || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val dmResults = kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                        com.example.extractor.DailymotionProvider.search(searchTarget, 20)
                                    } ?: emptyList()
                                    if (dmResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(dmResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 7. Archive.org
                        if (enabledSet.contains("archive_org") || enabledSet.contains("archive") || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val archResults = kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                        com.example.extractor.ArchiveOrgProvider.search(searchTarget, 1)
                                    } ?: emptyList()
                                    if (archResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(archResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        // 8. Torrent / Anime
                        if (enabledSet.contains("torrent") || activeProv == "all") {
                            launch(Dispatchers.IO) {
                                try {
                                    val tResults = kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                        searchTorrentMedia(searchTarget)
                                    } ?: emptyList()
                                    if (tResults.isNotEmpty()) {
                                        synchronized(collectedList) { collectedList.addAll(tResults) }
                                        updateUiResults()
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                    }

                    // 8. Installed & Enabled Vega Providers (Movies/Series) - strictly disabled in 18+ mode!
                    if (!adultEnabled) {
                        val installedVega = if (isBiliSearch) emptyList() else vegaRepository.getInstalledProviders().filter { it.isEnabled || isSpecificSource }
                        val targetVega = when {
                            activeProv.startsWith("vega_") -> {
                                val raw = activeProv.removePrefix("vega_")
                                installedVega.filter { it.id.equals(raw, ignoreCase = true) }.ifEmpty {
                                    listOf(
                                        com.example.vega.InstalledVegaProvider(
                                            id = raw,
                                            name = com.example.vega.VegaProviderClient.formatProviderDisplayName(raw),
                                            isEnabled = true
                                        )
                                    )
                                }
                            }
                            activeProv == "all" -> installedVega
                            else -> emptyList()
                        }

                        val currentVegaServer = vegaRepository.getServerUrl()
                        targetVega.forEach { vegaProv ->
                            launch(Dispatchers.IO) {
                                try {
                                    val timeoutMs = if (isSpecificSource) 20000L else 15000L
                                    val vResults = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                                        com.example.vega.VegaProviderClient.search(vegaProv.id, searchTarget, currentVegaServer)
                                    } ?: emptyList()
                                    if (vResults.isNotEmpty()) {
                                        val videoItems = vResults.map { vItem ->
                                            val isTv = vItem.title.contains("season", ignoreCase = true) || vItem.title.contains("series", ignoreCase = true) || vItem.title.contains("s0", ignoreCase = true)
                                            val studio = com.example.util.StudioDetector.detectStudio(vItem.title, isTv)
                                            val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, vItem.title).logoUrls.firstOrNull()
                                            VideoItem(
                                                id = "vega_${vegaProv.id}::${vItem.link}",
                                                title = vItem.title,
                                                uploaderName = studio,
                                                uploaderAvatarUrl = studioLogo,
                                                thumbnailUrl = vItem.imageUrl ?: "",
                                                durationSeconds = -1L,
                                                providerId = "vega_${vegaProv.id}"
                                            )
                                        }
                                        synchronized(collectedList) { collectedList.addAll(videoItems) }
                                        updateUiResults()
                                    }
                                } catch (e: Exception) {
                                    Log.w("MainViewModel", "Vega search error for ${vegaProv.id}: ${e.message}")
                                }
                            }
                        }
                    }
                }

                updateUiResults()
            } catch (e: Exception) {
                Log.e("MainViewModel", "performSearch error", e)
            } finally {
                _isSearching.value = false
            }
        }
    }

    private var homeRefreshCounter = 0

    fun refreshFeed() {
        _searchResults.value = emptyList()
        _searchQuery.value = ""
        _isFeedRefreshing.value = true
        _isLoadingTrending.value = true
        _trendingVideos.value = emptyList()
        loadTrending(forceRefresh = true)
    }

    fun loadTrending(forceRefresh: Boolean = false) {
        currentTrendingPage = 1
        if (forceRefresh) {
            _trendingVideos.value = emptyList()
            _searchResults.value = emptyList()
            _isFeedRefreshing.value = true
            _isLoadingTrending.value = true
            homeRefreshCounter++
            com.example.util.HomeFeedCacheManager.clearCache(getApplication())
            com.example.util.ExploreMediaHelper.clearCache()
        } else {
            if (_trendingVideos.value.isEmpty() && _activeProviderId.value == "all" && !_adultContentEnabled.value) {
                val cached = com.example.util.HomeFeedCacheManager.loadCachedFeed(getApplication())
                    .ifEmpty { com.example.util.HomeFeedCache.loadFeed(getApplication()) }
                if (cached.isNotEmpty()) {
                    _trendingVideos.value = cached
                    _isLoadingTrending.value = false
                }
            }
            val hasCachedItems = _trendingVideos.value.isNotEmpty()
            if (!hasCachedItems) {
                _isLoadingTrending.value = true
            }
            _isFeedRefreshing.value = false
        }
        val targetPage = if (forceRefresh) ((homeRefreshCounter - 1) % 6) + 1 else 1

        feedLoadingJob?.cancel()
        feedLoadingJob = viewModelScope.launch(Dispatchers.IO) {
            _feedError.value = null
            if (forceRefresh) {
                _trendingVideos.value = emptyList()
                _searchResults.value = emptyList()
            }
            try {
                val activeProv = _activeProviderId.value
                val isProvAdult = isAdultProviderId(activeProv)
                val adultEnabled = _adultContentEnabled.value || isProvAdult
                val enabledSet = _enabledProviderIds.value

                val feedLock = Any()
                val pendingItems = mutableListOf<VideoItem>()
                val committedKeys = HashSet<String>()
                val initialExistingFeed = if (!forceRefresh) _trendingVideos.value else emptyList()
                var hasCommittedHead = initialExistingFeed.isNotEmpty()
                if (hasCommittedHead) {
                    initialExistingFeed.forEach { committedKeys.add((it.providerId ?: "") + "_" + it.id) }
                }
                val feedSeed = System.currentTimeMillis()

                // Helper to produce a clean, YouTube-prioritized balanced batch without contiguous provider blocks
                fun buildBalancedFeed(items: List<VideoItem>, applyPersonalization: Boolean): List<VideoItem> {
                    val filtered = items
                        .distinctBy { (it.providerId ?: "") + "_" + it.id }
                        .filter {
                            if (!com.example.util.LanguageFilterHelper.isAllowedVideoItem(it)) return@filter false
                            if (!isItemProviderEnabled(it.providerId, enabledSet)) return@filter false
                            if (activeProv != "all") {
                                val matches = com.example.util.SourceTagHelper.matchesProvider(it.providerId, activeProv)
                                if (isProvAdult) {
                                    matches && (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                                } else {
                                    matches && !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                                }
                            } else {
                                if (adultEnabled) {
                                    (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                                } else {
                                    !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                                }
                            }
                        }

                    if (activeProv != "all") {
                        return filtered
                    }

                    val baseList = if (!adultEnabled) {
                        val ytItems = filtered.filter { it.providerId == "youtube" || it.providerId.isNullOrBlank() }
                        val otherByProvider = filtered
                            .filterNot { it.providerId == "youtube" || it.providerId.isNullOrBlank() }
                            .groupBy { it.providerId ?: "other" }
                            .mapValues { (provId, list) ->
                                list.shuffled(java.util.Random(feedSeed xor provId.hashCode().toLong())).take(5).toMutableList()
                            }
                            .toMutableMap()

                        // Build a randomized non-YouTube queue where no provider appears twice in a row
                        val interleavedOthers = mutableListOf<VideoItem>()
                        val rng = java.util.Random(feedSeed)
                        var lastOtherProv: String? = null
                        while (otherByProvider.values.any { it.isNotEmpty() }) {
                            val activeKeys = otherByProvider.filterValues { it.isNotEmpty() }.keys.toList()
                            val candidateKeys = activeKeys.filter { it != lastOtherProv }.ifEmpty { activeKeys }
                            val chosenKey = candidateKeys[rng.nextInt(candidateKeys.size)]
                            val bucket = otherByProvider[chosenKey]!!
                            interleavedOthers.add(bucket.removeAt(0))
                            lastOtherProv = chosenKey
                        }

                        if (ytItems.isEmpty()) {
                            interleavedOthers
                        } else {
                            val combined = mutableListOf<VideoItem>()
                            var ytIdx = 0
                            var otherIdx = 0
                            // Top 3 slots strictly YouTube
                            repeat(3) {
                                if (ytIdx < ytItems.size) {
                                    combined.add(ytItems[ytIdx++])
                                }
                            }
                            // Interleave 2 YouTube videos followed by 1 random non-YouTube video
                            while (ytIdx < ytItems.size || otherIdx < interleavedOthers.size) {
                                repeat(2) {
                                    if (ytIdx < ytItems.size) {
                                        combined.add(ytItems[ytIdx++])
                                    }
                                }
                                if (otherIdx < interleavedOthers.size) {
                                    combined.add(interleavedOthers[otherIdx++])
                                }
                            }
                            combined
                        }
                    } else {
                        val groupedByProvider = filtered.groupBy { it.providerId ?: "other" }
                            .mapValues { (provId, list) ->
                                list.shuffled(java.util.Random(feedSeed xor provId.hashCode().toLong())).toMutableList()
                            }
                        val balancedList = mutableListOf<VideoItem>()
                        val rng = java.util.Random(feedSeed)
                        var lastProv: String? = null
                        while (groupedByProvider.values.any { it.isNotEmpty() }) {
                            val activeKeys = groupedByProvider.filterValues { it.isNotEmpty() }.keys.toList()
                            val candidateKeys = activeKeys.filter { it != lastProv }.ifEmpty { activeKeys }
                            val chosenKey = candidateKeys[rng.nextInt(candidateKeys.size)]
                            balancedList.add(groupedByProvider[chosenKey]!!.removeAt(0))
                            lastProv = chosenKey
                        }
                        if (balancedList.isNotEmpty()) balancedList else filtered
                    }

                    if (applyPersonalization && activeProv == "all") {
                        val taste = getLiveTasteVector(candidatePool = baseList)
                        if (taste.totalInteractions > 0 || taste.searchTokens.isNotEmpty() || _subscribedChannels.value.isNotEmpty() || _likedVideoIds.value.isNotEmpty()) {
                            val blendedCandidates = (baseList + _subscriptionVideos.value.take(12) + _searchDrivenRecommendations.value.take(8))
                                .distinctBy { (it.providerId ?: "") + "_" + it.id }
                                .filterNot { isBlockedVideo(it) }
                                .filter {
                                    if (!isItemProviderEnabled(it.providerId, enabledSet)) return@filter false
                                    if (adultEnabled) isAdultVideoItem(it) && !isNormalProvider(it.providerId)
                                    else !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                                }
                            val ranked = com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
                                candidates = blendedCandidates,
                                tasteVector = taste,
                                activeVideo = null,
                                blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value + _dislikedVideoIds.value + com.example.recommendation.UserActivityMemory.getDislikedVideoIds(),
                                blockedChannels = _notInterestedChannels.value + com.example.recommendation.UserActivityMemory.getDislikedChannels()
                            )
                            if (ranked.isNotEmpty()) return ranked
                        }
                    }
                    return baseList
                }

                // --- MULTI-TIER SCHEDULING WITH GLOBAL CONCURRENCY & CIRCUIT BREAKER ---
                val provLimit = if (activeProv == "all") 16 else 50
                val globalLimiter = kotlinx.coroutines.sync.Semaphore(12)

                var pendingBatchJob: kotlinx.coroutines.Job? = null

                // STRICT APPEND-ONLY COMMIT:
                // Once initial items are on screen, NEVER re-sort or insert above existing items.
                // Any later provider arrivals are strictly appended to the tail so scrolling never jumps or swaps videos.
                fun commitFeedUpdate() {
                    val batchToProcess: List<VideoItem>
                    val isHeadCommit: Boolean
                    synchronized(feedLock) {
                        if (pendingItems.isEmpty()) return
                        batchToProcess = ArrayList(pendingItems)
                        pendingItems.clear()
                        isHeadCommit = !hasCommittedHead
                    }

                    val balancedBatch = buildBalancedFeed(
                        items = batchToProcess,
                        applyPersonalization = isHeadCommit
                    )
                    if (balancedBatch.isEmpty()) return

                    synchronized(feedLock) {
                        if (!hasCommittedHead) {
                            val freshHead = balancedBatch.filter { item ->
                                committedKeys.add((item.providerId ?: "") + "_" + item.id)
                            }
                            if (freshHead.isNotEmpty()) {
                                _trendingVideos.value = freshHead
                                hasCommittedHead = true
                                _isLoadingTrending.value = false
                                _isFeedRefreshing.value = false
                            }
                        } else {
                            val currentList = _trendingVideos.value
                            val tailOnly = balancedBatch.filter { item ->
                                committedKeys.add((item.providerId ?: "") + "_" + item.id)
                            }
                            if (tailOnly.isNotEmpty()) {
                                _trendingVideos.value = currentList + tailOnly
                                _isLoadingTrending.value = false
                                _isFeedRefreshing.value = false
                            }
                        }
                    }
                }

                // Coalesces fast arrivals briefly (~220ms for initial batch, ~450ms for tail batches) to prevent UI churn
                fun updateFeedProgressively(newItems: List<VideoItem>) {
                    if (newItems.isEmpty()) return
                    val shouldCommitImmediately: Boolean
                    synchronized(feedLock) {
                        val unseen = newItems.filter { !committedKeys.contains((it.providerId ?: "") + "_" + it.id) }
                        if (unseen.isEmpty()) return
                        pendingItems.addAll(unseen)
                        shouldCommitImmediately = !hasCommittedHead && pendingItems.size >= 10
                    }
                    if (shouldCommitImmediately) {
                        pendingBatchJob?.cancel()
                        commitFeedUpdate()
                    } else if (pendingBatchJob == null || pendingBatchJob?.isCompleted == true) {
                        val debounceMs = if (hasCommittedHead) 450L else 220L
                        pendingBatchJob = launch(Dispatchers.IO) {
                            kotlinx.coroutines.delay(debounceMs)
                            commitFeedUpdate()
                        }
                    }
                }

                // Helper to safely execute a provider task with isolation, health checks, and fast timeout
                suspend fun fetchSafely(providerId: String, timeoutMs: Long = 3500L, block: suspend () -> List<VideoItem>): List<VideoItem> {
                    val start = System.currentTimeMillis()
                    val effectiveTimeout = if (providerId in listOf("thisvid", "stripchat")) 10000L else timeoutMs
                    return try {
                        globalLimiter.withPermit {
                            val items = kotlinx.coroutines.withTimeoutOrNull(effectiveTimeout) { block() } ?: emptyList()
                            if (items.isNotEmpty()) {
                                com.example.resolver.health.ProviderHealthManager.recordSuccess(
                                    providerId = providerId,
                                    domain = null,
                                    latencyMs = System.currentTimeMillis() - start
                                )
                            }
                            items
                        }
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Feed provider note for $providerId: ${e.message}")
                        emptyList()
                    }
                }

                // === PRIORITY 1: FAST PRIMARY ESSENTIAL PROVIDERS ===
                supervisorScope {
                    // 0. Selected Vega Provider (Instant dispatch when a specific Vega source tab is selected, with automatic catalog fallback if scraper is dead)
                    if (!adultEnabled && activeProv.startsWith("vega_")) {
                        val raw = activeProv.removePrefix("vega_")
                        val installedVega = vegaRepository.getInstalledProviders()
                        val targetVegaProv = installedVega.firstOrNull { it.id.equals(raw, ignoreCase = true) }
                            ?: com.example.vega.InstalledVegaProvider(
                                id = raw,
                                name = com.example.vega.VegaProviderClient.formatProviderDisplayName(raw),
                                isEnabled = true
                            )
                        val currentVegaServer = vegaRepository.getServerUrl()
                        launch(Dispatchers.IO) {
                            val vResults = fetchSafely("vega_${targetVegaProv.id}", 9000L) {
                                val list = com.example.vega.VegaProviderClient.getHomeContent(targetVegaProv.id, currentVegaServer)
                                list.map { vItem ->
                                    val isTv = vItem.title.contains("season", ignoreCase = true) || vItem.title.contains("series", ignoreCase = true) || vItem.title.contains("s0", ignoreCase = true)
                                    val studio = com.example.util.StudioDetector.detectStudio(vItem.title, isTv)
                                    val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, vItem.title).logoUrls.firstOrNull()
                                    VideoItem(
                                        id = "vega_${targetVegaProv.id}::${vItem.link}",
                                        title = vItem.title,
                                        uploaderName = studio,
                                        uploaderAvatarUrl = studioLogo,
                                        thumbnailUrl = vItem.imageUrl ?: "",
                                        durationSeconds = -1L,
                                        providerId = "vega_${targetVegaProv.id}"
                                    )
                                }
                            }
                            if (vResults.isNotEmpty()) {
                                updateFeedProgressively(vResults)
                            }
                        }
                    }

                    // 1. YouTube (Instant dispatch - Mainstream top priority)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "youtube") && enabledSet.contains("youtube")) {
                        launch(Dispatchers.IO) {
                            val ytItems = fetchSafely("youtube", 8000L) {
                                com.example.extractor.YouTubeExtractorHelper.fetchYouTubeTrending(getApplication(), targetPage, forceRefresh)
                            }
                            if (ytItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") ytItems.take(36) else ytItems)
                            }
                        }
                    }

                    // 1b. RuTube (Mainstream only)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "rutube") && enabledSet.contains("rutube")) {
                        launch(Dispatchers.IO) {
                            val rtItems = fetchSafely("rutube", if (activeProv == "rutube") 10000L else 4500L) {
                                com.example.extractor.RutubeProvider.getHome(provLimit, targetPage)
                            }
                            if (rtItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") rtItems.shuffled().take(5) else rtItems)
                            }
                        }
                    }

                    // 2. Archive.org (Mainstream only)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "archive_org") && enabledSet.contains("archive_org")) {
                        launch(Dispatchers.IO) {
                            val arcItems = fetchSafely("archive_org", if (activeProv == "archive_org") 8000L else 3500L) {
                                com.example.extractor.ArchiveOrgProvider.getHome(targetPage)
                            }
                            if (arcItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") arcItems.shuffled().take(5) else arcItems)
                            }
                        }
                    }

                    // 3. Dailymotion (Mainstream only)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "dailymotion") && enabledSet.contains("dailymotion")) {
                        launch(Dispatchers.IO) {
                            val dmItems = fetchSafely("dailymotion", if (activeProv == "dailymotion") 10000L else 4500L) {
                                com.example.extractor.MultiSourceProvider.getHome(getApplication(), "dailymotion", provLimit, targetPage)
                            }
                            if (dmItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") dmItems.shuffled().take(5) else dmItems)
                            }
                        }
                    }

                    // 4. Bilibili (Mainstream only)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "bilibili") && enabledSet.contains("bilibili")) {
                        launch(Dispatchers.IO) {
                            val biliItems = fetchSafely("bilibili", if (activeProv == "bilibili") 10000L else 4000L) {
                                com.example.extractor.BilibiliProvider.getHomeVideos(targetPage, provLimit)
                            }
                            if (biliItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") biliItems.shuffled().take(5) else biliItems)
                            }
                        }
                    }

                    // 5. Tencent Video (Mainstream only)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "tencent") && enabledSet.contains("tencent")) {
                        launch(Dispatchers.IO) {
                            val tencentItems = fetchSafely("tencent", if (activeProv == "tencent") 10000L else 4000L) {
                                com.example.extractor.MultiSourceProvider.getHome(getApplication(), "tencent", provLimit, targetPage)
                            }
                            if (tencentItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") tencentItems.shuffled().take(5) else tencentItems)
                            }
                        }
                    }

                    // 5b. OlaMovies (Mainstream Movies & TV Series via Worker - fixed page/limit parameter order)
                    if (!adultEnabled && (activeProv == "all" || activeProv == "olamovies") && enabledSet.contains("olamovies")) {
                        launch(Dispatchers.IO) {
                            val olaItems = fetchSafely("olamovies", if (activeProv == "olamovies") 10000L else 6000L) {
                                com.example.extractor.OlaMoviesProvider.getHome(page = targetPage, limit = provLimit, context = getApplication())
                            }
                            if (olaItems.isNotEmpty()) {
                                updateFeedProgressively(if (activeProv == "all") olaItems.shuffled().take(5) else olaItems)
                            }
                        }
                    }

                    // 6. Eporner (if adult content enabled)
                    if (adultEnabled && (activeProv == "all" || activeProv == "eporner") && enabledSet.contains("eporner")) {
                        launch(Dispatchers.IO) {
                            val epItems = fetchSafely("eporner", 3500L) {
                                com.example.extractor.EpornerProvider.getHome(provLimit, targetPage)
                            }
                            if (epItems.isNotEmpty()) {
                                updateFeedProgressively(epItems)
                            }
                        }
                    }

                    // 7. XNXX (if adult content enabled)
                    if (adultEnabled && (activeProv == "all" || activeProv == "xnxx") && enabledSet.contains("xnxx")) {
                        launch(Dispatchers.IO) {
                            val xnxxItems = fetchSafely("xnxx", if (activeProv == "xnxx") 12000L else 5000L) {
                                com.example.extractor.MultiSourceProvider.getHome(getApplication(), "xnxx", provLimit, targetPage)
                            }
                            if (xnxxItems.isNotEmpty()) {
                                updateFeedProgressively(xnxxItems)
                            }
                        }
                    }
                    // 8. SpankBang (if adult content enabled)
                    if (adultEnabled && (activeProv == "all" || activeProv == "spankbang") && enabledSet.contains("spankbang")) {
                        launch(Dispatchers.IO) {
                            val sbItems = fetchSafely("spankbang", if (activeProv == "spankbang") 8000L else 3500L) {
                                com.example.extractor.SpankBangProvider.getHome(provLimit, targetPage)
                            }
                            if (sbItems.isNotEmpty()) {
                                updateFeedProgressively(sbItems)
                            }
                        }
                    }

                    // 9. HellPorno (if adult content enabled)
                    if (adultEnabled && (activeProv == "all" || activeProv == "hellporno") && enabledSet.contains("hellporno")) {
                        launch(Dispatchers.IO) {
                            val hpItems = fetchSafely("hellporno", if (activeProv == "hellporno") 8000L else 3500L) {
                                com.example.extractor.HellPornoProvider.getHome(provLimit, targetPage)
                            }
                            if (hpItems.isNotEmpty()) {
                                updateFeedProgressively(hpItems)
                            }
                        }
                    }
                }

                // Smoothly dismiss loading only if items are already present, otherwise allow subsequent priorities to complete
                if (_trendingVideos.value.isNotEmpty()) {
                    _isLoadingTrending.value = false
                    _isFeedRefreshing.value = false
                }

                if (!isActive) return@launch

                // === PRIORITY 2: SECONDARY FAST MULTISOURCE PROVIDERS ===
                val fastMultiSources = if (adultEnabled) {
                    if (activeProv == "all") {
                        listOf("hellporno", "stripchat", "chaturbate", "supjav", "123av", "pornhub", "xvideos", "spankbang")
                    } else {
                        listOf(
                            "sextb", "123av", "javtiful", "jav_all",
                            "hanime1", "pornhub", "beeg",
                            "cam4", "cammodels", "chaturbate", "stripchat", "noodlemagazine", "thisvid", "tnaflix",
                            "spankbang", "playvid", "txxx", "xnxx", "hellporno"
                        )
                    }
                } else {
                    emptyList()
                }
                val targetFastSources = when {
                    activeProv == "all" -> fastMultiSources.filter { enabledSet.contains(it) && (if (adultEnabled) isAdultProviderId(it) && !isNormalProvider(it) else !isAdultProviderId(it)) }
                    activeProv.startsWith("vidsrc") || activeProv.startsWith("decryptor") || activeProv.startsWith("tmdb") || activeProv.startsWith("nuvio") -> listOf(activeProv).filter { enabledSet.contains(it) }
                    else -> if (fastMultiSources.contains(activeProv) && enabledSet.contains(activeProv)) listOf(activeProv) else emptyList()
                }

                if (targetFastSources.isNotEmpty()) {
                    supervisorScope {
                        targetFastSources.forEach { prov ->
                            launch(Dispatchers.IO) {
                                val srcItems = fetchSafely(prov, if (activeProv != "all") 12000L else 3500L) {
                                    com.example.extractor.MultiSourceProvider.getHome(getApplication(), prov, provLimit, targetPage)
                                }
                                if (srcItems.isNotEmpty()) {
                                    updateFeedProgressively(srcItems)
                                }
                            }
                        }
                    }
                }

                if (!isActive) return@launch

                // === PRIORITY 3: HEAVY SCRAPERS, VEGA CATALOGS & BITTORRENT (BACKGROUND DISPATCH) ===
                val heavyAdultSources = listOf("xvideos", "4tube", "rule34video", "redtube", "xhamster", "youporn")
                val targetHeavySources = when {
                    activeProv == "all" && adultEnabled -> heavyAdultSources.take(2).filter { enabledSet.contains(it) }
                    activeProv != "all" && heavyAdultSources.contains(activeProv) && enabledSet.contains(activeProv) -> listOf(activeProv)
                    else -> emptyList()
                }

                supervisorScope {
                    // Heavy adult scrapers
                    targetHeavySources.forEach { prov ->
                        launch(Dispatchers.IO) {
                            val srcItems = fetchSafely(prov, if (activeProv != "all") 12000L else 4000L) {
                                com.example.extractor.MultiSourceProvider.getHome(getApplication(), prov, provLimit, targetPage)
                            }
                            if (srcItems.isNotEmpty()) {
                                updateFeedProgressively(srcItems)
                            }
                        }
                    }

                    // Torrent Trending Feed (only when dedicated torrent tab is selected, keeping Home fast & minimal)
                    if (activeProv == "torrent" && enabledSet.contains("torrent")) {
                        launch(Dispatchers.IO) {
                            val torrentItems = fetchSafely("torrent", 3500L) {
                                fetchTorrentTrendingFeed()
                            }
                            if (torrentItems.isNotEmpty()) {
                                updateFeedProgressively(torrentItems)
                            }
                        }
                    }
                }

                // Final commit of any pending throttled items
                pendingBatchJob?.cancel()
                commitFeedUpdate()

                // Final cache save (single consolidated write)
                if (_trendingVideos.value.isNotEmpty()) {
                    com.example.util.HomeFeedCacheManager.saveCachedFeed(getApplication(), _trendingVideos.value)
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("MainViewModel", "loadTrending failed", e)
            } finally {
                _isLoadingTrending.value = false
                _isFeedRefreshing.value = false
            }
        }
    }

    fun loadMoreContent() {
        if (_isLoadingMore.value || _isLoadingTrending.value || _isSearching.value) return
        _isLoadingMore.value = true

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val q = _searchQuery.value
                val isSearchMode = _searchResults.value.isNotEmpty() || q.isNotBlank()
                val activeProv = _activeProviderId.value
                val adultEnabled = _adultContentEnabled.value
                val enabledSet = _enabledProviderIds.value

                val newItems = mutableListOf<VideoItem>()

                if (isSearchMode && q.isNotBlank()) {
                    currentSearchPage++
                    val effectiveSearchQuery = _activeSearchSanitizedResult.value?.cleanQuery?.takeIf { it.isNotBlank() } ?: q
                    val parallelSearchFetched = kotlinx.coroutines.supervisorScope {
                        val tasks = mutableListOf<kotlinx.coroutines.Deferred<List<VideoItem>>>()
                        if (!adultEnabled && (activeProv == "all" || activeProv == "youtube") && enabledSet.contains("youtube")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                    com.example.extractor.YouTubeExtractorHelper.searchYouTube(effectiveSearchQuery, getApplication())
                                } ?: emptyList()
                            })
                        }
                        if (!adultEnabled && (activeProv == "all" || activeProv == "archive_org") && enabledSet.contains("archive_org")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                    com.example.extractor.ArchiveOrgProvider.search(effectiveSearchQuery, currentSearchPage)
                                } ?: emptyList()
                            })
                        }
                        if (((activeProv == "all" && adultEnabled) || activeProv == "eporner") && enabledSet.contains("eporner")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                    com.example.extractor.EpornerProvider.search(effectiveSearchQuery, 25, currentSearchPage)
                                } ?: emptyList()
                            })
                        }
                        if (activeProv == "all") {
                            val multiProvs = if (adultEnabled) listOf(
                                "sextb", "123av", "javtiful", "pornhub", "xvideos", "xnxx", "hellporno"
                            ) else listOf(
                                "rutube", "tencent", "dailymotion", "bilibili"
                            )
                            multiProvs.filter { enabledSet.contains(it) }.forEach { p ->
                                tasks.add(async {
                                    kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                        com.example.extractor.MultiSourceProvider.search(getApplication(), p, effectiveSearchQuery, 10, currentSearchPage)
                                    } ?: emptyList()
                                })
                            }
                        } else if (activeProv != "youtube" && activeProv != "archive_org" && activeProv != "eporner" && enabledSet.contains(activeProv)) {
                            if (adultEnabled || !isAdultProviderId(activeProv)) {
                                tasks.add(async {
                                    kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                        com.example.extractor.MultiSourceProvider.search(getApplication(), activeProv, effectiveSearchQuery, 20, currentSearchPage)
                                    } ?: emptyList()
                                })
                            }
                        }
                        tasks.flatMap {
                            try { it.await() } catch (_: Exception) { emptyList() }
                        }
                    }
                    newItems.addAll(parallelSearchFetched)
                    val filtered = newItems.filter {
                        if (!isItemProviderEnabled(it.providerId, enabledSet)) return@filter false
                        if (activeProv != "all") {
                            val matches = com.example.util.SourceTagHelper.matchesProvider(it.providerId, activeProv)
                            if (isAdultProviderId(activeProv)) {
                                matches && (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                            } else {
                                matches && !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                            }
                        } else {
                            if (adultEnabled) {
                                (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                            } else {
                                !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                            }
                        }
                    }
                    val rankedPage = com.example.util.SearchRelevanceScorer.rankSearchResults(
                        items = filtered,
                        query = q,
                        correctedQuery = effectiveSearchQuery,
                        userTasteVector = getLiveTasteVector(filtered)
                    )
                    val currentList = _searchResults.value
                    val currentIds = currentList.mapTo(HashSet()) { (it.providerId ?: "") + "_" + it.id }
                    val uniqueNew = rankedPage.filter { !currentIds.contains((it.providerId ?: "") + "_" + it.id) }
                    _searchResults.value = currentList + uniqueNew
                    com.example.util.ThumbnailOptimizer.preloadThumbnails(getApplication(), uniqueNew)
                } else {
                    currentTrendingPage++
                    val parallelFetched = kotlinx.coroutines.supervisorScope {
                        val tasks = mutableListOf<kotlinx.coroutines.Deferred<List<VideoItem>>>()
                        if (!adultEnabled && (activeProv == "all" || activeProv == "youtube") && enabledSet.contains("youtube")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                    val ytMore = com.example.extractor.YouTubeExtractorHelper.fetchYouTubeTrending(getApplication(), currentTrendingPage)
                                    if (activeProv == "all") ytMore.take(20) else ytMore
                                } ?: emptyList()
                            })
                        }
                        if (!adultEnabled && (activeProv == "all" || activeProv == "archive_org") && enabledSet.contains("archive_org")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                    val arcMore = com.example.extractor.ArchiveOrgProvider.getHome(currentTrendingPage)
                                    if (activeProv == "all") arcMore.shuffled().take(4) else arcMore
                                } ?: emptyList()
                            })
                        }
                        if (((activeProv == "all" && adultEnabled) || activeProv == "eporner") && enabledSet.contains("eporner")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                    com.example.extractor.EpornerProvider.getHome(if (activeProv == "all") 16 else 40, currentTrendingPage)
                                } ?: emptyList()
                            })
                        }
                        if (((activeProv == "all" && adultEnabled) || activeProv == "spankbang") && enabledSet.contains("spankbang")) {
                            tasks.add(async {
                                kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                    com.example.extractor.SpankBangProvider.getHome(if (activeProv == "all") 12 else 30, currentTrendingPage)
                                } ?: emptyList()
                            })
                        }
                        if (activeProv == "all") {
                            val multiProvs = if (adultEnabled) listOf(
                                "sextb", "123av", "javtiful", "pornhub", "xvideos", "xnxx", "hellporno"
                            ) else listOf(
                                "rutube", "tencent", "dailymotion", "bilibili"
                            )
                            multiProvs.filter { enabledSet.contains(it) }.forEach { p ->
                                tasks.add(async {
                                    kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                        val moreItems = com.example.extractor.MultiSourceProvider.getHome(getApplication(), p, 10, currentTrendingPage)
                                        if (!adultEnabled) moreItems.shuffled().take(4) else moreItems
                                    } ?: emptyList()
                                })
                            }
                        } else if (activeProv != "youtube" && activeProv != "archive_org" && activeProv != "eporner" && activeProv != "spankbang" && enabledSet.contains(activeProv)) {
                            if (adultEnabled || !isAdultProviderId(activeProv)) {
                                tasks.add(async {
                                    kotlinx.coroutines.withTimeoutOrNull(6000L) {
                                        com.example.extractor.MultiSourceProvider.getHome(getApplication(), activeProv, 40, currentTrendingPage)
                                    } ?: emptyList()
                                })
                            }
                        }
                        tasks.flatMap {
                            try { it.await() } catch (_: Exception) { emptyList() }
                        }
                    }
                    newItems.addAll(parallelFetched)
                    val filtered = newItems.filter {
                        if (!isItemProviderEnabled(it.providerId, enabledSet)) return@filter false
                        if (activeProv != "all") {
                            val matches = com.example.util.SourceTagHelper.matchesProvider(it.providerId, activeProv)
                            if (isAdultProviderId(activeProv)) {
                                matches && (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                            } else {
                                matches && !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                            }
                        } else {
                            if (adultEnabled) {
                                (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                            } else {
                                !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                            }
                        }
                    }
                    val balancedNew = if (activeProv == "all") {
                        val ytList = filtered.filter { it.providerId == "youtube" || it.providerId.isNullOrBlank() }
                        val otherBuckets = filtered
                            .filterNot { it.providerId == "youtube" || it.providerId.isNullOrBlank() }
                            .groupBy { it.providerId ?: "other" }
                            .mapValues { (_, list) -> list.shuffled().toMutableList() }
                            .toMutableMap()
                        val otherShuffled = mutableListOf<VideoItem>()
                        val rng = java.util.Random()
                        var lastP: String? = null
                        while (otherBuckets.values.any { it.isNotEmpty() }) {
                            val keys = otherBuckets.filterValues { it.isNotEmpty() }.keys.toList()
                            val candidates = keys.filter { it != lastP }.ifEmpty { keys }
                            val chosen = candidates[rng.nextInt(candidates.size)]
                            otherShuffled.add(otherBuckets[chosen]!!.removeAt(0))
                            lastP = chosen
                        }
                        if (ytList.isEmpty()) {
                            otherShuffled
                        } else {
                            val merged = mutableListOf<VideoItem>()
                            var yIdx = 0
                            var oIdx = 0
                            while (yIdx < ytList.size || oIdx < otherShuffled.size) {
                                repeat(2) {
                                    if (yIdx < ytList.size) merged.add(ytList[yIdx++])
                                }
                                if (oIdx < otherShuffled.size) merged.add(otherShuffled[oIdx++])
                            }
                            merged
                        }
                    } else {
                        filtered
                    }
                    val currentList = _trendingVideos.value
                    val currentIds = currentList.mapTo(HashSet()) { (it.providerId ?: "") + "_" + it.id }
                    val uniqueNew = balancedNew.filter { !currentIds.contains((it.providerId ?: "") + "_" + it.id) }
                    _trendingVideos.value = currentList + uniqueNew
                    com.example.util.ThumbnailOptimizer.preloadThumbnails(getApplication(), uniqueNew)
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "loadMoreContent failed", e)
            } finally {
                _isLoadingMore.value = false
            }
        }
    }

    fun loadMorePlayerRecommendations(streamData: StreamData? = null) {
        if (_isLoadingPlayerRecs.value) return
        _isLoadingPlayerRecs.value = true

        viewModelScope.launch(Dispatchers.IO) {
            try {
                playerRecsPage++
                val vid = streamData?.videoId ?: _activeVideoId.value ?: ""
                val title = streamData?.title ?: _activeVideoItem.value?.title ?: ""
                val channel = streamData?.channelName ?: _activeVideoItem.value?.uploaderName ?: ""
                val providerId = streamData?.providerId ?: _activeVideoItem.value?.providerId ?: "youtube"

                val activeItem = _activeVideoItem.value ?: streamData?.let {
                    VideoItem(
                        id = it.videoId,
                        title = it.title,
                        uploaderName = it.channelName,
                        tags = it.tags,
                        providerId = it.providerId,
                        durationSeconds = _activeVideoItem.value?.durationSeconds ?: 0
                    )
                }

                val isAdultPlaying = isAdultProviderId(providerId) ||
                        (activeItem != null && isAdultVideoItem(activeItem)) ||
                        isAdultSearchQuery(title)

                val discovered = mutableListOf<VideoItem>()

                // 1. Primary Goldmine: Real related items extracted from streamData
                if (streamData != null && streamData.relatedVideos.isNotEmpty()) {
                    val streamRelated = streamData.relatedVideos.filter {
                        it.id != vid && if (isAdultPlaying) (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                                        else !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                    }
                    discovered.addAll(streamRelated)
                }

                // 2. Build rich search terms from title, channel, and keywords
                val cleanWords = title
                    .replace(Regex("(?i)\\[.*?\\]|\\(.*?\\)|-|_|\\||#\\S+|official|trailer|video|hd|4k|1080p|full movie|season|episode|release"), " ")
                    .split("\\s+".toRegex())
                    .filter { it.isNotBlank() && it.length > 2 }

                val searchTerms = mutableListOf<String>()
                if (cleanWords.size >= 2) {
                    searchTerms.add(cleanWords.take(3).joinToString(" "))
                }
                if (channel.isNotBlank() && !channel.contains("Torrent", ignoreCase = true) && channel != "Butterfly Stream") {
                    searchTerms.add(channel)
                }
                if (cleanWords.size >= 3) {
                    searchTerms.add(cleanWords.takeLast(2).joinToString(" "))
                }
                if (title.isNotBlank()) {
                    searchTerms.add(title.take(35))
                }

                val targetTerm = if (searchTerms.isNotEmpty()) {
                    searchTerms[(playerRecsPage - 1) % searchTerms.size]
                } else {
                    if (isAdultPlaying) "4k hd video" else DIVERSE_TOPICS[(playerRecsPage - 1) % DIVERSE_TOPICS.size]
                }

                val enabledSet = _enabledProviderIds.value
                if (isAdultPlaying) {
                    // STRICTLY ADULT SOURCES ONLY (Only enabled providers)
                    val primaryProv = providerId.lowercase()
                    if (enabledSet.contains(primaryProv)) {
                        when {
                            primaryProv.contains("eporner") -> {
                                try {
                                    discovered.addAll(com.example.extractor.EpornerProvider.search(targetTerm, 15).filter { it.id != vid })
                                } catch (_: Exception) {}
                            }
                            primaryProv.contains("spankbang") -> {
                                try {
                                    discovered.addAll(com.example.extractor.SpankBangProvider.search(targetTerm, playerRecsPage).filter { it.id != vid })
                                } catch (_: Exception) {}
                            }
                            primaryProv.contains("xnxx") -> {
                                try {
                                    discovered.addAll(com.example.extractor.XnxxProvider.search(targetTerm, playerRecsPage).filter { it.id != vid })
                                } catch (_: Exception) {}
                            }
                            primaryProv.contains("hellporno") -> {
                                try {
                                    discovered.addAll(com.example.extractor.HellPornoProvider.search(targetTerm, playerRecsPage).filter { it.id != vid })
                                } catch (_: Exception) {}
                            }
                            else -> {
                                try {
                                    discovered.addAll(com.example.extractor.MultiSourceProvider.search(getApplication(), primaryProv, targetTerm, 15, playerRecsPage).filter { it.id != vid })
                                } catch (_: Exception) {}
                            }
                        }
                    }

                    // Proactively fill with top enabled adult providers if discovered is still small
                    if (discovered.size < 12) {
                        val adultFallbacks = listOf("eporner", "spankbang", "xnxx", "hellporno", "pornhub", "xvideos").filter { enabledSet.contains(it) }
                        for (fallbackProv in adultFallbacks) {
                            if (fallbackProv != primaryProv && discovered.size < 25) {
                                try {
                                    val more = com.example.extractor.MultiSourceProvider.search(getApplication(), fallbackProv, targetTerm, 10, 1)
                                    discovered.addAll(more.filter { it.id != vid })
                                } catch (_: Exception) {}
                            }
                        }
                    }
                } else {
                    // STRICTLY NORMAL SOURCES ONLY
                    if (activeItem != null) {
                        val clipAnalysis = com.example.recommendation.ClipToFullContentHelper.analyzeVideo(activeItem)
                        if (clipAnalysis.type != com.example.recommendation.ClipToFullContentHelper.ClipType.NOT_A_CLIP && clipAnalysis.searchQueries.isNotEmpty()) {
                            for (fullQ in clipAnalysis.searchQueries.take(3)) {
                                try {
                                    when (val fullRes = YouTubeExtractorHelper.searchVideos(fullQ, getApplication())) {
                                        is com.example.model.FeedResult.Success -> {
                                            discovered.addAll(fullRes.items.filter { it.id != vid && !isAdultVideoItem(it) })
                                        }
                                        else -> {}
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                    }

                    val cleanProvider = providerId.lowercase()
                    if ((cleanProvider.contains("bilibili") || vid.startsWith("BV") || vid.startsWith("av")) && enabledSet.contains("bilibili")) {
                        try {
                            val biliItems = com.example.extractor.BilibiliProvider.searchBilibili(targetTerm, 1, 20)
                            discovered.addAll(biliItems.filter { it.id != vid && !isAdultVideoItem(it) })
                        } catch (_: Exception) {}
                    } else if ((cleanProvider.contains("tencent") || cleanProvider.contains("vqq")) && enabledSet.contains("tencent")) {
                        try {
                            val tencentItems = com.example.extractor.MultiSourceProvider.search(getApplication(), "tencent", targetTerm, 15, 1)
                            discovered.addAll(tencentItems.filter { it.id != vid && !isAdultVideoItem(it) })
                        } catch (_: Exception) {}
                    } else if (cleanProvider in setOf("animepahe", "gogoanime") && enabledSet.contains(cleanProvider)) {
                        try {
                            val animeItems = com.example.extractor.MultiSourceProvider.search(getApplication(), cleanProvider, targetTerm, 15, 1)
                            discovered.addAll(animeItems.filter { it.id != vid && !isAdultVideoItem(it) })
                        } catch (_: Exception) {}
                    } else if (cleanProvider in setOf("olamovies", "dailymotion", "vimeo", "archive", "archive_org") && enabledSet.contains(cleanProvider)) {
                        try {
                            val provItems = com.example.extractor.MultiSourceProvider.search(getApplication(), cleanProvider, targetTerm, 15, 1)
                            discovered.addAll(provItems.filter { it.id != vid && !isAdultVideoItem(it) })
                        } catch (_: Exception) {}
                    } else if (cleanProvider.startsWith("vidsrc") || cleanProvider.startsWith("tmdb") || cleanProvider.startsWith("decryptor")) {
                        try {
                            val tmdbItems = com.example.extractor.MultiSourceProvider.search(getApplication(), "tmdb", targetTerm, 10, 1)
                            discovered.addAll(tmdbItems.filter { it.id != vid && !isAdultVideoItem(it) })
                        } catch (_: Exception) {}
                    }

                    if (discovered.size < 12) {
                        try {
                            when (val res = YouTubeExtractorHelper.searchVideos(targetTerm, getApplication())) {
                                is com.example.model.FeedResult.Success -> {
                                    val items = res.items.filter { it.id != vid && !isAdultVideoItem(it) }
                                    discovered.addAll(items)
                                }
                                else -> {}
                            }
                        } catch (_: Exception) {}
                    }

                    if (discovered.isEmpty()) {
                        val fallbackTopic = DIVERSE_TOPICS[playerRecsPage % DIVERSE_TOPICS.size]
                        try {
                            when (val res = YouTubeExtractorHelper.searchVideos(fallbackTopic, getApplication())) {
                                is com.example.model.FeedResult.Success -> {
                                    discovered.addAll(res.items.filter { it.id != vid && !isAdultVideoItem(it) })
                                }
                                else -> {}
                            }
                        } catch (_: Exception) {}
                    }

                    if (discovered.isEmpty()) {
                        discovered.addAll(_trendingVideos.value.filter { it.id != vid && !isAdultVideoItem(it) }.take(20))
                    }
                }

                val tasteVector = getLiveTasteVector(candidatePool = discovered)
                val currentPlaying = _activeVideoItem.value ?: streamData?.let {
                    VideoItem(
                        id = it.videoId,
                        title = it.title,
                        uploaderName = it.channelName,
                        tags = it.tags,
                        durationSeconds = _activeVideoItem.value?.durationSeconds ?: 0
                    )
                }

                val rankedDiscovered = com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
                    candidates = discovered,
                    tasteVector = tasteVector,
                    activeVideo = currentPlaying,
                    blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value + _dislikedVideoIds.value + com.example.recommendation.UserActivityMemory.getDislikedVideoIds(),
                    blockedChannels = _notInterestedChannels.value + com.example.recommendation.UserActivityMemory.getDislikedChannels()
                )

                val current = _playerRecommendations.value
                val combined = (rankedDiscovered + current)
                    .distinctBy { it.id }
                    .filterNot { isBlockedVideo(it) }

                // Pin any confirmed Full Movie, Full Match, Full Episode or Reaction Next Part to the top (#1 spot)
                val sortedCombined = if (currentPlaying != null) {
                    combined.sortedByDescending { item ->
                        if (com.example.recommendation.ClipToFullContentHelper.evaluateFullCounterpart(currentPlaying, item).first) {
                            1000f
                        } else 0f
                    }
                } else combined

                val finalIsolatedRecs = sortedCombined.filter { recItem ->
                    if (isAdultPlaying) {
                        (isAdultVideoItem(recItem) || isAdultProviderId(recItem.providerId)) && !isNormalProvider(recItem.providerId)
                    } else {
                        !isAdultVideoItem(recItem) && !isAdultProviderId(recItem.providerId)
                    }
                }

                _playerRecommendations.value = finalIsolatedRecs

                // Ensure home feed keeps filling up as well
                if (_trendingVideos.value.size < 60) {
                    loadMoreContent()
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "loadMorePlayerRecommendations error", e)
            } finally {
                _isLoadingPlayerRecs.value = false
            }
        }
    }

    fun rankFallbackRelated(pool: List<VideoItem>, activeId: String? = null, activeVideo: VideoItem? = null): List<VideoItem> {
        val cleanPool = pool.filter { it.id != activeId && !isBlockedVideo(it) }
        val tasteVector = getLiveTasteVector(candidatePool = cleanPool)
        val currentPlaying: VideoItem? = activeVideo ?: _activeVideoItem.value ?: com.example.ui.player.GlobalPlayerManager.activeStreamData.value?.let {
            VideoItem(
                id = it.videoId,
                title = it.title,
                uploaderName = it.channelName,
                tags = it.tags,
                durationSeconds = _activeVideoItem.value?.durationSeconds ?: 0
            )
        }
        val isAdultPlaying = (currentPlaying != null && (isAdultVideoItem(currentPlaying) || isAdultProviderId(currentPlaying.providerId) || isAdultSearchQuery(currentPlaying.title))) ||
                isAdultProviderId(_activeProviderId.value)

        val isolatedPool = cleanPool.filter { item ->
            if (isAdultPlaying) (isAdultVideoItem(item) || isAdultProviderId(item.providerId)) && !isNormalProvider(item.providerId)
            else !isAdultVideoItem(item) && !isAdultProviderId(item.providerId)
        }

        val ranked = com.example.recommendation.SmartRecommendationEngine.rankCandidateVideos(
            candidates = isolatedPool,
            tasteVector = tasteVector,
            activeVideo = currentPlaying,
            blockedVideoIds = _hiddenVideoIds.value + _notInterestedVideoIds.value + _dislikedVideoIds.value + com.example.recommendation.UserActivityMemory.getDislikedVideoIds(),
            blockedChannels = _notInterestedChannels.value + com.example.recommendation.UserActivityMemory.getDislikedChannels()
        )
        return if (currentPlaying != null) {
            ranked.sortedByDescending { item ->
                if (com.example.recommendation.ClipToFullContentHelper.evaluateFullCounterpart(currentPlaying, item).first) {
                    1000f
                } else 0f
            }
        } else {
            ranked
        }
    }

    fun playVideo(video: VideoItem, originY: Float? = null) {
        if (originY != null && originY >= 0f) {
            _playbackCardOriginY.value = originY
        }
        playVideo(video.id, video.providerId, initialItem = video, originY = originY)
    }

    fun playVideo(videoIdOrUrl: String, providerIdHint: String? = null, initialItem: VideoItem? = null, originY: Float? = null) {
        if (originY != null && originY >= 0f) {
            _playbackCardOriginY.value = originY
        }
        val cleanIdOrUrl = videoIdOrUrl.trim()
        if (cleanIdOrUrl.isEmpty()) return

        playerRecsPage = 1
        _playerRecommendations.value = emptyList()
        _videoReactions.value = emptyList()

        // Cancel background feed loading immediately to free up all CPU, thread & network resources for instant playback
        feedLoadingJob?.cancel()
        feedLoadingJob = null
        _isFeedRefreshing.value = false
        _isLoadingTrending.value = false

        if (cleanIdOrUrl == _activeVideoId.value &&
            _extractionResult.value is YouTubeExtractorHelper.ExtractionResult.Success &&
            com.example.ui.player.GlobalPlayerManager.hasLoadedMedia() &&
            com.example.ui.player.GlobalPlayerManager.activeStreamData.value?.videoId == cleanIdOrUrl
        ) {
            _currentScreen.value = AppScreen.PLAYER
            _isPlaying.value = true
            com.example.ui.player.GlobalPlayerManager.play()
            return
        }

        // Immediately cancel any in-flight extraction / playback preparation
        activePlaybackJob?.cancel()
        activePlaybackJob = null
        selectStreamJob?.cancel()
        selectStreamJob = null
        backgroundSourceDiscoveryJob?.cancel()
        backgroundSourceDiscoveryJob = null
        fallbackAttemptsCount = 0

        // Immediately halt and clear any ongoing ExoPlayer or WebView playback
        com.example.ui.player.GlobalPlayerManager.stopAndClear()

        // Resolve target provider
        var targetProviderId = providerIdHint ?: initialItem?.providerId
        if (targetProviderId.isNullOrEmpty() || targetProviderId == "all") {
            val matchingItem = initialItem
                ?: (_searchResults.value + _trendingVideos.value + _watchHistory.value + _recommendedVideos.value + _subscriptionVideos.value + _searchDrivenRecommendations.value + _channelVideos.value).firstOrNull { it.id == cleanIdOrUrl }
            targetProviderId = matchingItem?.providerId
        }
        if (targetProviderId.isNullOrEmpty() || targetProviderId == "all") {
            targetProviderId = when {
                cleanIdOrUrl.contains("mega.nz", ignoreCase = true) || cleanIdOrUrl.contains("mega.io", ignoreCase = true) || cleanIdOrUrl.contains("mega.co.nz", ignoreCase = true) || cleanIdOrUrl.contains("#F!") || cleanIdOrUrl.contains("#!") || cleanIdOrUrl.startsWith("mega_") -> "mega"
                cleanIdOrUrl.startsWith("tg_") || cleanIdOrUrl.contains("t.me/") -> "telegram"
                cleanIdOrUrl.contains("youtube.com", ignoreCase = true) || cleanIdOrUrl.contains("youtu.be", ignoreCase = true) -> "youtube"
                cleanIdOrUrl.contains("rutube.ru", ignoreCase = true) || cleanIdOrUrl.startsWith("rutube:", ignoreCase = true) -> "rutube"
                cleanIdOrUrl.contains("dailymotion.com", ignoreCase = true) || cleanIdOrUrl.contains("dai.ly", ignoreCase = true) -> "dailymotion"
                cleanIdOrUrl.contains("eporner.com", ignoreCase = true) -> "eporner"
                cleanIdOrUrl.contains("archive.org", ignoreCase = true) -> "archive_org"
                cleanIdOrUrl.contains("pornhub.com", ignoreCase = true) || cleanIdOrUrl.contains("phncdn.com", ignoreCase = true) -> "pornhub"
                cleanIdOrUrl.contains("rule34video.com", ignoreCase = true) -> "rule34video"
                cleanIdOrUrl.contains("xvideos.com", ignoreCase = true) -> "xvideos"
                cleanIdOrUrl.contains("xhamster.com", ignoreCase = true) -> "xhamster"
                cleanIdOrUrl.contains("redtube.com", ignoreCase = true) -> "redtube"
                cleanIdOrUrl.contains("youporn.com", ignoreCase = true) -> "youporn"
                cleanIdOrUrl.contains("4tube.com", ignoreCase = true) -> "4tube"
                cleanIdOrUrl.contains("beeg.com", ignoreCase = true) -> "beeg"
                cleanIdOrUrl.contains("bilibili", ignoreCase = true) || cleanIdOrUrl.contains("b23.tv", ignoreCase = true) || cleanIdOrUrl.contains("biliintl", ignoreCase = true) || cleanIdOrUrl.startsWith("bili:", ignoreCase = true) || cleanIdOrUrl.startsWith("bilibili:", ignoreCase = true) || cleanIdOrUrl.startsWith("bilisearch", ignoreCase = true) || Regex("^(?:BV1[0-9A-Za-z]{9}|(?:av|ep|ss|md)\\d+)$", RegexOption.IGNORE_CASE).matches(cleanIdOrUrl) -> "bilibili"
                cleanIdOrUrl.contains("v.qq.com", ignoreCase = true) || cleanIdOrUrl.contains("video.qq.com", ignoreCase = true) || cleanIdOrUrl.startsWith("tencent:", ignoreCase = true) || cleanIdOrUrl.startsWith("vqq:", ignoreCase = true) -> "tencent"
                cleanIdOrUrl.contains("xnxx.com", ignoreCase = true) || cleanIdOrUrl.startsWith("xnxx:", ignoreCase = true) -> "xnxx"
                cleanIdOrUrl.contains("hellporno.com", ignoreCase = true) || cleanIdOrUrl.contains("hellporno.tv", ignoreCase = true) || cleanIdOrUrl.startsWith("hellporno:", ignoreCase = true) -> "hellporno"
                cleanIdOrUrl.contains("stripchat.com", ignoreCase = true) || cleanIdOrUrl.startsWith("stripchat:", ignoreCase = true) -> "stripchat"
                cleanIdOrUrl.contains("vimeo.com", ignoreCase = true) -> "vimeo"
                cleanIdOrUrl.contains("hotstar.com", ignoreCase = true) || cleanIdOrUrl.contains("jiohotstar.com", ignoreCase = true) -> "hotstar"
                cleanIdOrUrl.contains("amazon.in/minitv", ignoreCase = true) || cleanIdOrUrl.contains("amazonminitv", ignoreCase = true) || cleanIdOrUrl.startsWith("minitv:", ignoreCase = true) -> "amazonminitv"
                cleanIdOrUrl.contains("discoveryplus", ignoreCase = true) || cleanIdOrUrl.startsWith("discoveryplus:", ignoreCase = true) -> "discoveryplus"
                cleanIdOrUrl.contains("disneyplus.com", ignoreCase = true) || cleanIdOrUrl.contains("disney.com", ignoreCase = true) || cleanIdOrUrl.startsWith("disney:", ignoreCase = true) -> "disney"
                cleanIdOrUrl.contains("max.com", ignoreCase = true) || cleanIdOrUrl.contains("hbo.com", ignoreCase = true) || cleanIdOrUrl.contains("hbomax.com", ignoreCase = true) || cleanIdOrUrl.startsWith("hbo:", ignoreCase = true) || cleanIdOrUrl.startsWith("hbomax:", ignoreCase = true) || cleanIdOrUrl.startsWith("max:", ignoreCase = true) -> "hbo"
                cleanIdOrUrl.contains("curiositystream.com", ignoreCase = true) || cleanIdOrUrl.startsWith("curiositystream:", ignoreCase = true) || cleanIdOrUrl.startsWith("curiosity:", ignoreCase = true) -> "curiositystream"
                cleanIdOrUrl.contains("drive.google.com", ignoreCase = true) || cleanIdOrUrl.contains("docs.google.com", ignoreCase = true) || cleanIdOrUrl.startsWith("gdrive:", ignoreCase = true) || cleanIdOrUrl.startsWith("googledrive:", ignoreCase = true) -> "googledrive"
                cleanIdOrUrl.contains("imdb.com", ignoreCase = true) || cleanIdOrUrl.startsWith("imdb:", ignoreCase = true) -> "imdb"
                cleanIdOrUrl.contains("mxplayer.in", ignoreCase = true) || cleanIdOrUrl.startsWith("mxplayer:", ignoreCase = true) -> "mxplayer"
                cleanIdOrUrl.contains("popcorntime", ignoreCase = true) || cleanIdOrUrl.startsWith("popcorntv:", ignoreCase = true) -> "popcorntv"
                cleanIdOrUrl.startsWith("olamovies::", ignoreCase = true) || cleanIdOrUrl.startsWith("olamovies_resolve::", ignoreCase = true) || cleanIdOrUrl.contains("olamovies.", ignoreCase = true) || cleanIdOrUrl.contains("ol-am.top", ignoreCase = true) -> "olamovies"
                cleanIdOrUrl.contains("tubitv.com", ignoreCase = true) || cleanIdOrUrl.contains("tubi.tv", ignoreCase = true) || cleanIdOrUrl.startsWith("tubitv:", ignoreCase = true) || cleanIdOrUrl.startsWith("tubi:", ignoreCase = true) -> "tubitv"
                cleanIdOrUrl.contains("decryptor", ignoreCase = true) || cleanIdOrUrl.startsWith("decryptor:", ignoreCase = true) -> "decryptor"
                cleanIdOrUrl.startsWith("tmdb_") -> {
                    val sub = cleanIdOrUrl.substringBefore(":").lowercase()
                    if (sub == "tmdb_embed") "tmdb_embed" else sub
                }
                cleanIdOrUrl.startsWith("tmdb:") || cleanIdOrUrl.contains("tmdb_embed", ignoreCase = true) -> "tmdb_embed"
                cleanIdOrUrl.startsWith("movie_") || cleanIdOrUrl.startsWith("tv_") -> "tmdb_embed"
                cleanIdOrUrl.contains("vidsrc", ignoreCase = true) || cleanIdOrUrl.startsWith("vidsrc:", ignoreCase = true) -> "vidsrc"
                cleanIdOrUrl.contains("bitchute.com", ignoreCase = true) -> "bitchute"
                cleanIdOrUrl.contains("rumble.com", ignoreCase = true) -> "rumble"
                cleanIdOrUrl.contains("tiktok.com", ignoreCase = true) -> "tiktok"
                cleanIdOrUrl.contains("reddit.com", ignoreCase = true) -> "reddit"
                cleanIdOrUrl.contains("twitch.tv", ignoreCase = true) -> "twitch"
                cleanIdOrUrl.contains("bigo.tv", ignoreCase = true) || cleanIdOrUrl.contains("bigolive.tv", ignoreCase = true) || cleanIdOrUrl.startsWith("bigo:", ignoreCase = true) -> "bigo"
                cleanIdOrUrl.contains("hanime1.me", ignoreCase = true) || cleanIdOrUrl.contains("hanime1.com", ignoreCase = true) || cleanIdOrUrl.startsWith("hanime1:", ignoreCase = true) || cleanIdOrUrl.startsWith("hanime:", ignoreCase = true) -> "hanime1"
                cleanIdOrUrl.contains("soundcloud.com", ignoreCase = true) -> "soundcloud"
                cleanIdOrUrl.contains("bandcamp.com", ignoreCase = true) -> "bandcamp"
                cleanIdOrUrl.contains("cam4.com", ignoreCase = true) || cleanIdOrUrl.startsWith("cam4:", ignoreCase = true) -> "cam4"
                cleanIdOrUrl.contains("cammodels.com", ignoreCase = true) || cleanIdOrUrl.startsWith("cammodels:", ignoreCase = true) -> "cammodels"
                cleanIdOrUrl.contains("chaturbate.com", ignoreCase = true) || cleanIdOrUrl.startsWith("chaturbate:", ignoreCase = true) -> "chaturbate"
                cleanIdOrUrl.contains("noodlemagazine.com", ignoreCase = true) || cleanIdOrUrl.startsWith("noodlemagazine:", ignoreCase = true) || cleanIdOrUrl.startsWith("noodlemag:", ignoreCase = true) -> "noodlemagazine"
                cleanIdOrUrl.contains("thisvid.com", ignoreCase = true) || cleanIdOrUrl.startsWith("thisvid:", ignoreCase = true) -> "thisvid"
                cleanIdOrUrl.contains("tnaflix.com", ignoreCase = true) || cleanIdOrUrl.startsWith("tnaflix:", ignoreCase = true) -> "tnaflix"
                cleanIdOrUrl.contains("crunchyroll.com", ignoreCase = true) || cleanIdOrUrl.startsWith("crunchyroll:", ignoreCase = true) -> "crunchyroll"
                cleanIdOrUrl.contains("sonyliv.com", ignoreCase = true) || cleanIdOrUrl.startsWith("sonyliv:", ignoreCase = true) -> "sonyliv"
                cleanIdOrUrl.contains("spankbang.com", ignoreCase = true) || cleanIdOrUrl.startsWith("spankbang:", ignoreCase = true) -> "spankbang"
                cleanIdOrUrl.contains("playvid.com", ignoreCase = true) || cleanIdOrUrl.contains("playvids.com", ignoreCase = true) || cleanIdOrUrl.startsWith("playvid:", ignoreCase = true) -> "playvid"
                cleanIdOrUrl.contains("txxx.com", ignoreCase = true) || cleanIdOrUrl.startsWith("txxx:", ignoreCase = true) -> "txxx"
                cleanIdOrUrl.contains("sextb", ignoreCase = true) || cleanIdOrUrl.contains("stbturbo", ignoreCase = true) || cleanIdOrUrl.contains("streamtb", ignoreCase = true) || cleanIdOrUrl.startsWith("sextb:", ignoreCase = true) -> "sextb"
                cleanIdOrUrl.startsWith("123av_", ignoreCase = true) || cleanIdOrUrl.contains("123av", ignoreCase = true) || cleanIdOrUrl.contains("javplayer", ignoreCase = true) -> "123av"
                cleanIdOrUrl.startsWith("javtiful_", ignoreCase = true) || cleanIdOrUrl.contains("javtiful", ignoreCase = true) -> "javtiful"
                _activeProviderId.value != "all" && _activeProviderId.value.isNotBlank() -> _activeProviderId.value
                else -> "all"
            }
        }

        Log.d("MainViewModel", "playVideo for: '$cleanIdOrUrl' on provider: $targetProviderId")

        // Record in watch history for pattern understanding & recommendation engine
        val currentMatch = initialItem
            ?: sequenceOf(
                _searchResults.value,
                _trendingVideos.value,
                _recommendedVideos.value,
                _subscriptionVideos.value,
                _searchDrivenRecommendations.value,
                _channelVideos.value,
                _watchHistory.value,
                _playerRecommendations.value,
                _watchLaterList.value,
                _likedVideos.value,
                _playbackQueue.value
            ).flatten().firstOrNull { it.id == cleanIdOrUrl }
        if (currentMatch?.uploaderUrl?.isNotBlank() == true) {
            com.example.extractor.SextbProvider.registerPageUrl(cleanIdOrUrl, currentMatch.uploaderUrl!!)
        }
        val isYtId = cleanIdOrUrl.length == 11 && !cleanIdOrUrl.all { it.isDigit() } && (targetProviderId == null || targetProviderId == "youtube")
        val initialVideoItem = currentMatch ?: VideoItem(
            id = cleanIdOrUrl,
            title = if (isYtId) "YouTube Video" else cleanIdOrUrl,
            uploaderName = targetProviderId?.replaceFirstChar { it.uppercase() } ?: "Video",
            thumbnailUrl = if (isYtId) "https://i.ytimg.com/vi/$cleanIdOrUrl/hqdefault.jpg" else null,
            providerId = targetProviderId ?: "unknown"
        )
        _activeVideoItem.value = initialVideoItem

        if (targetProviderId == "tencent" || cleanIdOrUrl.contains("v.qq.com") || cleanIdOrUrl.startsWith("tencent:") || cleanIdOrUrl.startsWith("vqq:") || cleanIdOrUrl.contains("wetv")) {
            com.example.extractor.TencentProvider.registerMetadata(cleanIdOrUrl, initialVideoItem.title, initialVideoItem.durationSeconds)
        }

        if (currentMatch != null) {
            recordVideoView(currentMatch)
        } else {
            recordVideoView(initialVideoItem)
        }

        // Fast metadata prefetch for instant UI rendering (title, author)
        if (isYtId && (currentMatch == null || currentMatch.title == cleanIdOrUrl)) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val client = com.example.util.NetworkManager.apiClient
                    val req = okhttp3.Request.Builder()
                        .url("https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$cleanIdOrUrl&format=json")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string()
                            if (!body.isNullOrEmpty()) {
                                val json = org.json.JSONObject(body)
                                val title = json.optString("title")
                                val author = json.optString("author_name")
                                val thumb = json.optString("thumbnail_url")
                                if (title.isNotBlank()) {
                                    _activeVideoItem.value = _activeVideoItem.value?.copy(
                                        title = title,
                                        uploaderName = if (author.isNotBlank()) author else _activeVideoItem.value?.uploaderName ?: "YouTube",
                                        thumbnailUrl = if (thumb.isNotBlank()) thumb else _activeVideoItem.value?.thumbnailUrl
                                    )
                                }
                            }
                        }
                    }
                } catch (ignored: Exception) {
                }
            }
        }

        _activeVideoId.value = cleanIdOrUrl
        fallbackAttemptsCount = 0
        lastFallbackAttemptTime = 0L
        _isExtracting.value = true
        _extractionResult.value = null
        _selectedStreamOption.value = null
        _selectedCaptionOption.value = null
        _isPlaying.value = true
        _tvSeasons.value = emptyList()
        _isSeasonsLoading.value = false
        com.example.ui.player.GlobalPlayerManager.resetFirstFrameState()

        // Immediately navigate to dedicated player screen
        dismissOpeningAnimation()
        _currentScreen.value = AppScreen.PLAYER

        // Launch extraction job immediately with dedicated high-priority playbackDispatcher
        activePlaybackJob = viewModelScope.launch(playbackDispatcher) {
            try {
                val result = if (cleanIdOrUrl.startsWith("torrent_") || targetProviderId == "torrent" || initialVideoItem.providerId == "torrent") {
                    val movieOrSeriesTitle = initialVideoItem.title
                    val cleanTitle = movieOrSeriesTitle.replace(Regex("""\s*\(\d{4}\).*"""), "").trim()
                    val isTv = cleanIdOrUrl.contains("tv_") || cleanIdOrUrl.contains("series")
                    val mediaType = if (isTv) "tv" else "movie"
                    val resolvedTmdbId = Regex("""\d+""").find(cleanIdOrUrl)?.value
                        ?: com.example.util.TMDBHelper.resolveTmdbAndImdb(cleanTitle, mediaType).first
                        ?: ""
                    val tmdbReq = com.example.extractor.tmdbembed.TMDBMediaRequest(
                        tmdbId = resolvedTmdbId,
                        mediaType = mediaType,
                        title = cleanTitle
                    )
                    val directOptions = java.util.Collections.synchronizedList(mutableListOf<PlayableStreamOption>())
                    try {
                        coroutineScope {
                            val tmdbJob = async {
                                try {
                                    com.example.extractor.tmdbembed.TMDBEmbedExtractorEngine.resolveStreamOptions(getApplication(), tmdbReq)
                                } catch (_: Exception) { emptyList() }
                            }
                            val nuvioJob: kotlinx.coroutines.Deferred<List<PlayableStreamOption>>? = if (nuvioRepository.isMasterEnabled.value) {
                                async {
                                    try {
                                        com.example.extractor.nuvio.NuvioProviderEngine.resolveNuvioStreams(getApplication(), tmdbReq)
                                    } catch (_: Exception) { emptyList() }
                                }
                            } else null
                            directOptions.addAll(tmdbJob.await())
                            if (nuvioJob != null) {
                                directOptions.addAll(nuvioJob.await())
                            }
                        }
                    } catch (_: Exception) {}

                    if (directOptions.isEmpty()) {
                        val serverRes = com.example.vega.VegaProviderClient.resolveFullVegaPlayback("autoEmbed", cleanTitle)
                        if (serverRes.success) {
                            serverRes.streams.forEach { st ->
                                directOptions.add(
                                    PlayableStreamOption(
                                        qualityLabel = "${st.quality} • ${st.server}",
                                        format = st.format.lowercase(),
                                        isMuxed = true,
                                        videoUrl = st.url,
                                        providerType = com.example.model.ProviderType.VEGA,
                                        headers = st.headers,
                                        sourceName = st.server
                                    )
                                )
                            }
                        }
                    }

                    if (directOptions.isNotEmpty()) {
                        val studio = com.example.util.StudioDetector.detectStudio(initialVideoItem.title, isTv)
                        val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, initialVideoItem.title).logoUrls.firstOrNull()
                        val streamData = StreamData(
                            videoId = cleanIdOrUrl,
                            title = initialVideoItem.title,
                            channelName = studio,
                            channelAvatarUrl = studioLogo,
                            description = initialVideoItem.description,
                            availableStreamOptions = directOptions,
                            selectedStreamOption = directOptions.first(),
                            providerId = "tmdb",
                            providerType = com.example.model.ProviderType.DIRECT
                        )
                        YouTubeExtractorHelper.ExtractionResult.Success(streamData)
                    } else {
                        YouTubeExtractorHelper.ExtractionResult.Error(
                            ExtractorErrorDetails(
                                errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                                message = "No playable streams found on Butterfly-MediaServer for $movieOrSeriesTitle",
                                rawExceptionName = "StreamResolutionException",
                                fullStackTrace = "Searched Butterfly-MediaServer, TMDBEmbed, and Nuvio",
                                urlOrId = cleanIdOrUrl
                            )
                        )
                    }
                } else if (cleanIdOrUrl.startsWith("vega_") || targetProviderId?.startsWith("vega_") == true) {
                    val fullId = cleanIdOrUrl
                    val parts = fullId.split("::", limit = 2)
                    val rawProv = if (parts.size == 2) {
                        parts[0].removePrefix("vega_")
                    } else {
                        (targetProviderId ?: "vega_").removePrefix("vega_")
                    }
                    val link = if (parts.size == 2) parts[1] else cleanIdOrUrl

                    val movieOrSeriesTitle = initialVideoItem.title.ifBlank {
                        parts.getOrNull(1)?.substringAfterLast("/")?.replace("-", " ")?.replace("/", "") ?: ""
                    }
                    val cleanSearchTitle = com.example.util.StreamCategorizer.extractCleanSearchTitle(movieOrSeriesTitle)
                    val isTv = cleanIdOrUrl.contains("tv", ignoreCase = true) ||
                            cleanIdOrUrl.contains("series", ignoreCase = true) ||
                            movieOrSeriesTitle.contains("season", ignoreCase = true) ||
                            movieOrSeriesTitle.contains("s0", ignoreCase = true)
                    val mediaType = if (isTv) "tv" else "movie"

                    // Race the selected Vega provider against fast TMDB/VidSrc/Nuvio fallback streams so dead Vega sources auto-skip without hanging
                    coroutineScope {
                        val vegaDeferred = async {
                            withTimeoutOrNull(11000L) {
                                com.example.vega.VegaProviderClient.resolveFullVegaPlayback(rawProv, link)
                            }
                        }
                        val fallbackDeferred = async {
                            val directOptions = java.util.Collections.synchronizedList(mutableListOf<PlayableStreamOption>())
                            try {
                                val resolvedTmdbId = com.example.util.TMDBHelper.resolveTmdbAndImdb(cleanSearchTitle.ifBlank { movieOrSeriesTitle }, mediaType).first
                                    ?: Regex("""\b(\d{3,8})\b""").find(cleanIdOrUrl)?.value
                                    ?: ""
                                if (resolvedTmdbId.isNotBlank()) {
                                    val tmdbReq = com.example.extractor.tmdbembed.TMDBMediaRequest(
                                        tmdbId = resolvedTmdbId,
                                        mediaType = mediaType,
                                        title = cleanSearchTitle.ifBlank { movieOrSeriesTitle }
                                    )
                                    coroutineScope {
                                        launch {
                                            try {
                                                val cinemaStreams = withTimeoutOrNull(8500L) {
                                                    com.example.extractor.tmdbembed.TMDBEmbedExtractorEngine.resolveStreamOptions(getApplication(), tmdbReq)
                                                }.orEmpty()
                                                cinemaStreams.forEach { opt ->
                                                    directOptions.add(
                                                        opt.copy(
                                                            qualityLabel = "[Butterfly Server] ${opt.qualityLabel}",
                                                            sourceName = "Butterfly Server"
                                                        )
                                                    )
                                                }
                                            } catch (_: Exception) {}
                                        }
                                        launch {
                                            try {
                                                val wasmStreams = withTimeoutOrNull(8000L) {
                                                    com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveViaWasmDecryption(
                                                        context = getApplication(),
                                                        tmdbId = resolvedTmdbId,
                                                        isTv = isTv,
                                                        season = 1,
                                                        episode = 1,
                                                        title = cleanSearchTitle.ifBlank { movieOrSeriesTitle },
                                                        providerName = "Butterfly Server"
                                                    )
                                                }.orEmpty()
                                                directOptions.addAll(wasmStreams)
                                            } catch (_: Exception) {}
                                        }
                                        if (nuvioRepository.isMasterEnabled.value) {
                                            launch {
                                                try {
                                                    val nuvioStreams = withTimeoutOrNull(9000L) {
                                                        com.example.extractor.nuvio.NuvioProviderEngine.resolveNuvioStreams(getApplication(), tmdbReq)
                                                    }.orEmpty()
                                                    directOptions.addAll(nuvioStreams)
                                                } catch (_: Exception) {}
                                            }
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w("MainViewModel", "Butterfly Server cinema fallback note: ${e.message}")
                            }
                            directOptions.toList()
                        }

                        val resolution = vegaDeferred.await()

                        val vegaOptions = if (resolution != null && resolution.success && resolution.streams.isNotEmpty()) {
                            resolution.streams.map { st ->
                                val label = if (st.server.isNotBlank() && st.server != "Direct") {
                                    "${st.quality} • ${st.server}"
                                } else {
                                    st.quality
                                }
                                PlayableStreamOption(
                                    qualityLabel = label,
                                    format = st.format.lowercase(),
                                    isMuxed = true,
                                    videoUrl = st.url,
                                    audioUrl = null,
                                    providerType = com.example.model.ProviderType.VEGA,
                                    headers = st.headers,
                                    sourceName = st.server.ifBlank { rawProv }
                                )
                            }
                        } else emptyList()

                        // Only await slower embed/WASM fallbacks if Vega returned no playable streams
                        val fallbackOptions = if (vegaOptions.isNotEmpty()) {
                            fallbackDeferred.cancel()
                            emptyList()
                        } else {
                            fallbackDeferred.await()
                        }

                        val combinedOptions = (vegaOptions + fallbackOptions).distinctBy { it.videoUrl }
                        if (combinedOptions.isNotEmpty()) {
                            val resolvedMeta = resolution?.meta
                            val updatedTitle = resolvedMeta?.title?.ifBlank { null } ?: initialVideoItem.title.ifBlank { movieOrSeriesTitle }
                            val updatedDescription = resolvedMeta?.synopsis ?: initialVideoItem.description
                            val studio = com.example.util.StudioDetector.detectStudio(updatedTitle, isTv)
                            val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, updatedTitle).logoUrls.firstOrNull()
                            val primaryOpt = combinedOptions.first()
                            val streamData = StreamData(
                                videoId = cleanIdOrUrl,
                                title = updatedTitle,
                                channelName = studio.ifBlank { "Butterfly MediaServer" },
                                channelAvatarUrl = studioLogo ?: initialVideoItem.uploaderAvatarUrl,
                                description = updatedDescription?.ifBlank { null } ?: "Direct Cloud Media Stream • Full HD",
                                availableStreamOptions = combinedOptions,
                                selectedStreamOption = primaryOpt,
                                providerId = targetProviderId ?: "vega_$rawProv",
                                providerType = primaryOpt.providerType,
                                headers = primaryOpt.headers
                            )
                            YouTubeExtractorHelper.ExtractionResult.Success(streamData)
                        } else {
                            val errMsg = resolution?.errorMessage
                                ?: "[Butterfly MediaServer] Could not extract direct video streams for '$movieOrSeriesTitle'."
                            YouTubeExtractorHelper.ExtractionResult.Error(
                                ExtractorErrorDetails(
                                    errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                                    message = errMsg,
                                    rawExceptionName = "VegaResolutionException",
                                    fullStackTrace = "Stage: ${resolution?.stageReached ?: "NO_STREAMS"}",
                                    urlOrId = cleanIdOrUrl
                                )
                            )
                        }
                    }
                } else {
                    val uploaderHttpUrl = initialVideoItem.uploaderUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    if (targetProviderId == "sextb" && uploaderHttpUrl != null) {
                        com.example.extractor.SextbProvider.registerPageUrl(cleanIdOrUrl, uploaderHttpUrl)
                    }

                    // Reuse prefetched direct link StreamData if resolved within the last 90 seconds
                    val now = System.currentTimeMillis()
                    val cachedEntry = prefetchedDirectUrlStreams.remove(cleanIdOrUrl)
                        ?: (if (uploaderHttpUrl != null) prefetchedDirectUrlStreams.remove(uploaderHttpUrl) else null)
                    val freshPrefetchedStream = cachedEntry?.takeIf { (now - it.first) < 90_000L && it.second.availableStreamOptions.isNotEmpty() }?.second

                    val effectiveTargetToResolve = if (
                        targetProviderId == "sextb" &&
                        !cleanIdOrUrl.startsWith("http") &&
                        uploaderHttpUrl != null &&
                        uploaderHttpUrl.contains("sextb", ignoreCase = true)
                    ) {
                        uploaderHttpUrl
                    } else {
                        cleanIdOrUrl
                    }

                    val primaryTimeoutMs = if (
                        targetProviderId == "olamovies" ||
                        cleanIdOrUrl.startsWith("olamovies")
                    ) 25000L else 18000L
                    val primaryResult = if (freshPrefetchedStream != null) {
                        YouTubeExtractorHelper.ExtractionResult.Success(freshPrefetchedStream)
                    } else {
                        kotlinx.coroutines.withTimeoutOrNull(primaryTimeoutMs) {
                            YouTubeExtractorHelper.resolveStream(effectiveTargetToResolve, getApplication(), targetProviderId)
                        } ?: YouTubeExtractorHelper.ExtractionResult.Error(
                            ExtractorErrorDetails(
                                errorType = ExtractorErrorType.NETWORK_ERROR,
                                message = "Stream extraction timed out. Trying backup sources...",
                                rawExceptionName = "TimeoutException",
                                fullStackTrace = "resolveStream exceeded ${primaryTimeoutMs / 1000}s timeout",
                                urlOrId = cleanIdOrUrl
                            )
                        )
                    }

                    // Auto-skip dead movie/series sources (Nuvio, VidSrc, Decryptor, TMDB, OlaMovies) by cascading to working cinema mirrors
                    val isCinemaProvider = targetProviderId == "olamovies" ||
                            targetProviderId?.startsWith("nuvio") == true ||
                            targetProviderId?.startsWith("vidsrc") == true ||
                            targetProviderId?.startsWith("decryptor") == true ||
                            targetProviderId?.startsWith("tmdb") == true ||
                            cleanIdOrUrl.startsWith("olamovies") ||
                            cleanIdOrUrl.startsWith("nuvio") ||
                            cleanIdOrUrl.startsWith("vidsrc") ||
                            cleanIdOrUrl.startsWith("decryptor") ||
                            cleanIdOrUrl.startsWith("tmdb")

                    if (primaryResult is YouTubeExtractorHelper.ExtractionResult.Error && isCinemaProvider) {
                        val (cleanCinemaTitle, _) = com.example.extractor.OlaMoviesProvider.extractCleanCinemaTitle(
                            initialVideoItem.title,
                            cleanIdOrUrl
                        )
                        val fallbackTitle = cleanCinemaTitle.ifBlank {
                            com.example.util.StreamCategorizer.extractCleanSearchTitle(initialVideoItem.title)
                        }
                        val epParse = Regex("""^olamovies_ep::([^:]*)::(\d+)::(\d+)::([^:]*)""").find(cleanIdOrUrl)
                        val isTv = epParse != null ||
                            cleanIdOrUrl.contains("/tv-", true) ||
                            cleanIdOrUrl.contains("tv_", true) ||
                            cleanIdOrUrl.contains(":tv:", true) ||
                            cleanIdOrUrl.contains("series", true) ||
                            initialVideoItem.title.contains("season", true)
                        val epSeason = epParse?.groupValues?.get(2)?.toIntOrNull() ?: 1
                        val epNumber = epParse?.groupValues?.get(3)?.toIntOrNull() ?: 1
                        val rescueTitle = epParse?.groupValues?.get(4)?.ifBlank { null }
                            ?: fallbackTitle.ifBlank { initialVideoItem.title }
                        val mediaType = if (isTv) "tv" else "movie"
                        val rescueOptions = java.util.Collections.synchronizedList(mutableListOf<PlayableStreamOption>())
                        try {
                            val explicitTmdbId = epParse?.groupValues?.get(1)?.ifBlank { null }
                                ?: if (!cleanIdOrUrl.startsWith("olamovies")) {
                                    Regex("""(?::|/)(\d{3,8})(?::|/|$)""").find(cleanIdOrUrl)?.groupValues?.getOrNull(1)
                                } else null
                            val tmdbId = explicitTmdbId
                                ?: com.example.util.TMDBHelper.resolveTmdbAndImdb(rescueTitle, mediaType).first
                                ?: ""
                            coroutineScope {
                                if (tmdbId.isNotBlank()) {
                                    val tmdbReq = com.example.extractor.tmdbembed.TMDBMediaRequest(
                                        tmdbId = tmdbId,
                                        mediaType = mediaType,
                                        title = rescueTitle,
                                        season = epSeason,
                                        episode = epNumber
                                    )
                                    launch {
                                        try {
                                            val list = withTimeoutOrNull(8500L) {
                                                com.example.extractor.tmdbembed.TMDBEmbedExtractorEngine.resolveStreamOptions(getApplication(), tmdbReq)
                                            }.orEmpty()
                                            rescueOptions.addAll(list)
                                        } catch (_: Exception) {}
                                    }
                                    launch {
                                        try {
                                            val list = withTimeoutOrNull(8000L) {
                                                com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveViaWasmDecryption(
                                                    context = getApplication(),
                                                    tmdbId = tmdbId,
                                                    isTv = isTv,
                                                    season = epSeason,
                                                    episode = epNumber,
                                                    title = rescueTitle,
                                                    providerName = targetProviderId ?: "Auto-Fallback"
                                                )
                                            }.orEmpty()
                                            rescueOptions.addAll(list)
                                        } catch (_: Exception) {}
                                    }
                                    launch {
                                        try {
                                            val list = withTimeoutOrNull(8500L) {
                                                com.example.extractor.nuvio.NuvioProviderEngine.resolveNuvioStreams(getApplication(), tmdbReq)
                                            }.orEmpty()
                                            rescueOptions.addAll(list)
                                        } catch (_: Exception) {}
                                    }
                                }
                                if (rescueTitle.isNotBlank()) {
                                    launch {
                                        try {
                                            val unified = withTimeoutOrNull(15000L) {
                                                com.example.vega.VegaProviderClient.resolveUnified(
                                                    title = rescueTitle,
                                                    tmdbId = tmdbId,
                                                    isTv = isTv,
                                                    season = epSeason,
                                                    episode = epNumber
                                                )
                                            }.orEmpty()
                                            unified.forEach { st ->
                                                if (st.url.isNotBlank()) {
                                                    rescueOptions.add(
                                                        PlayableStreamOption(
                                                            qualityLabel = "${st.quality.ifBlank { "HD" }} • ${st.server}",
                                                            format = st.format.lowercase(),
                                                            isMuxed = true,
                                                            videoUrl = st.url,
                                                            audioUrl = null,
                                                            providerType = com.example.model.ProviderType.DIRECT,
                                                            headers = st.headers,
                                                            sourceName = st.server
                                                        )
                                                    )
                                                }
                                            }
                                        } catch (_: Exception) {}
                                    }
                                }
                            }
                        } catch (_: Exception) {}

                        if (rescueOptions.isNotEmpty()) {
                            val deduped = rescueOptions.distinctBy { it.videoUrl }
                            val firstOpt = deduped.first()
                            YouTubeExtractorHelper.ExtractionResult.Success(
                                StreamData(
                                    videoId = cleanIdOrUrl,
                                    videoUrl = firstOpt.videoUrl ?: "",
                                    title = initialVideoItem.title,
                                    channelName = initialVideoItem.uploaderName.ifBlank { "Cinema Direct" },
                                    channelAvatarUrl = initialVideoItem.uploaderAvatarUrl,
                                    description = initialVideoItem.description,
                                    availableStreamOptions = deduped,
                                    selectedStreamOption = firstOpt,
                                    hlsUrl = if (firstOpt.videoUrl?.contains(".m3u8", true) == true) firstOpt.videoUrl else null,
                                    providerId = targetProviderId ?: "tmdb",
                                    thumbnailUrl = initialVideoItem.thumbnailUrl,
                                    providerType = firstOpt.providerType,
                                    headers = firstOpt.headers
                                )
                            )
                        } else {
                            primaryResult
                        }
                    } else {
                        primaryResult
                    }
                }

                if (!isActive || _activeVideoId.value != cleanIdOrUrl) return@launch
                _extractionResult.value = result
                if (result is YouTubeExtractorHelper.ExtractionResult.Error) {
                    withContext(Dispatchers.Main) {
                        com.example.ui.player.GlobalPlayerManager.stopAndClear()
                    }
                }
                if (result is YouTubeExtractorHelper.ExtractionResult.Success) {
                    val primary = result.streamData.selectedStreamOption
                        ?: result.streamData.availableStreamOptions.firstOrNull { it.isMuxed && !(it.videoUrl ?: it.audioUrl).isNullOrBlank() }
                        ?: result.streamData.availableStreamOptions.firstOrNull { !(it.videoUrl ?: it.audioUrl).isNullOrBlank() }
                    _selectedStreamOption.value = primary
                    _selectedCaptionOption.value = result.streamData.captionOptions.firstOrNull()

                    // Ensure native ExoPlayer is always active, clear any embed webview candidate
                    unifiedPlayback.setActiveCandidate(null)

                    // Immediately start playback on GlobalPlayerManager for the newly extracted video
                    if (primary != null) {
                        withContext(Dispatchers.Main) {
                            if (_activeVideoId.value == cleanIdOrUrl) {
                                selectStreamOption(primary)
                            }
                        }
                    }

                    val streamThumb = result.streamData.thumbnailUrl?.takeIf { it.isNotBlank() && !it.contains("blank.gif") && !it.contains("loading.gif") }
                    val currentActive = _activeVideoItem.value

                    fun isPlaceholderTitle(t: String?): Boolean {
                        if (t.isNullOrBlank()) return true
                        val lower = t.trim().lowercase()
                        return lower == "bilibili" || lower == "bilibili video" || lower == "video" ||
                                lower == "youtube video" || lower == "xvideos" || lower.startsWith("video_")
                    }

                    fun isPlaceholderChannel(c: String?): Boolean {
                        if (c.isNullOrBlank()) return true
                        val lower = c.trim().lowercase()
                        return lower == "bilibili" || lower == "bilibili video" || lower == "video" ||
                                lower == "youtube" || lower == "xvideos"
                    }

                    val incomingTitle = result.streamData.title.takeIf { !isPlaceholderTitle(it) }
                    val incomingChannel = result.streamData.channelName.takeIf { !isPlaceholderChannel(it) }

                    val finalTitle = if (currentActive != null && !isPlaceholderTitle(currentActive.title)) {
                        if (incomingTitle != null && incomingTitle.length > currentActive.title.length) incomingTitle else currentActive.title
                    } else {
                        incomingTitle ?: currentActive?.title ?: ""
                    }

                    val finalChannel = if (currentActive != null && !isPlaceholderChannel(currentActive.uploaderName)) {
                        currentActive.uploaderName
                    } else {
                        incomingChannel ?: currentActive?.uploaderName ?: result.streamData.channelName.ifBlank { "Channel" }
                    }

                    val finalAvatar = result.streamData.channelAvatarUrl?.takeIf { it.isNotBlank() } ?: currentActive?.uploaderAvatarUrl
                    val finalThumb = streamThumb ?: currentActive?.thumbnailUrl

                    _activeVideoItem.value = _activeVideoItem.value?.copy(
                        title = finalTitle,
                        uploaderName = finalChannel,
                        thumbnailUrl = finalThumb,
                        uploaderAvatarUrl = finalAvatar
                    )
                    if (result.streamData.relatedVideos.isNotEmpty()) {
                        val isAdultPlaying = isAdultProviderId(targetProviderId) || isAdultProviderId(result.streamData.providerId) || isAdultSearchQuery(result.streamData.title)
                        _playerRecommendations.value = result.streamData.relatedVideos.filter {
                            if (isAdultPlaying) (isAdultVideoItem(it) || isAdultProviderId(it.providerId)) && !isNormalProvider(it.providerId)
                            else !isAdultVideoItem(it) && !isAdultProviderId(it.providerId)
                        }
                    }
                    loadTvSeasons(result.streamData)

                    val mediaTitle = result.streamData.title
                    val cleanMediaTitle = com.example.util.StreamCategorizer.extractCleanSearchTitle(mediaTitle)
                    val isMovieOrTv = cleanIdOrUrl.startsWith("torrent_") || targetProviderId == "torrent" ||
                            initialVideoItem.providerId == "torrent" || targetProviderId == "cinematv" ||
                            targetProviderId == "movie"
                    if (isMovieOrTv && cleanMediaTitle.isNotBlank()) {
                        val tmdbId = Regex("""\d+""").find(cleanIdOrUrl)?.value
                        fetchVegaAndDirectOptionsForTitle(
                            title = cleanMediaTitle,
                            tmdbId = tmdbId,
                            mediaType = if (cleanIdOrUrl.contains("tv") || cleanIdOrUrl.contains("series")) "tv" else "movie"
                        ) { extraOptions ->
                            val currentExt = _extractionResult.value
                            if (currentExt is YouTubeExtractorHelper.ExtractionResult.Success && _activeVideoId.value == cleanIdOrUrl) {
                                val currentList = currentExt.streamData.availableStreamOptions
                                val merged = (currentList + extraOptions).distinctBy { it.videoUrl ?: it.qualityLabel }
                                val updatedStreamData = currentExt.streamData.copy(availableStreamOptions = merged)
                                _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(updatedStreamData)
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) return@launch
                if (!isActive || _activeVideoId.value != cleanIdOrUrl) return@launch
                Log.e("MainViewModel", "playVideo caught exception: ${e.localizedMessage}", e)
                _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.UNKNOWN,
                        message = "Playback error: ${e.localizedMessage}",
                        rawExceptionName = e.javaClass.name,
                        fullStackTrace = e.stackTraceToString(),
                        urlOrId = cleanIdOrUrl
                    )
                )
            } finally {
                if (_activeVideoId.value == cleanIdOrUrl) {
                    _isExtracting.value = false
                }
            }
        }
    }

    fun applyBatterySaverCapIfNeeded(options: List<PlayableStreamOption>): List<PlayableStreamOption> {
        if (!batterySaverManager.isPowerSaveActive.value) return options
        val capLabel = batterySaverManager.resolutionCap.value.lowercase()
        val capHeight = when {
            capLabel.contains("240") -> 240
            capLabel.contains("360") -> 360
            capLabel.contains("480") -> 480
            capLabel.contains("720") -> 720
            capLabel.contains("1080") -> 1080
            else -> 480
        }
        val filtered = options.filter { opt ->
            val label = opt.qualityLabel.lowercase()
            val height = Regex("""(\d{3,4})p?""").find(label)?.groupValues?.get(1)?.toIntOrNull()
                ?: if (label.contains("4k") || label.contains("2160")) 2160
                else if (label.contains("1080")) 1080
                else if (label.contains("720")) 720
                else if (label.contains("480")) 480
                else if (label.contains("360")) 360
                else 480
            height <= capHeight
        }
        return filtered.ifEmpty { options }
    }

    private fun startServerAutoScanner(options: List<PlayableStreamOption>) {
        if (options.isEmpty()) return
        val cappedOptions = applyBatterySaverCapIfNeeded(options)
        viewModelScope.launch(Dispatchers.IO) {
            var selected: PlayableStreamOption? = null
            for (option in cappedOptions) {
                val url = option.videoUrl ?: option.audioUrl ?: ""
                if (url.isBlank()) continue
                selected = option
                break
            }
            _selectedStreamOption.value = selected ?: cappedOptions.firstOrNull() ?: options.firstOrNull()
        }
    }

    private var lastFallbackAttemptTime = 0L
    private var fallbackAttemptsCount = 0

    fun tryNextFallbackStream(errorCode: Int? = null) {
        val now = System.currentTimeMillis()
        if (now - lastFallbackAttemptTime < 1200L) {
            return
        }
        lastFallbackAttemptTime = now

        val activePlayerOption = com.example.ui.player.GlobalPlayerManager.activeStreamData.value?.selectedStreamOption
        if (activePlayerOption != null && _selectedStreamOption.value?.videoUrl != activePlayerOption.videoUrl) {
            _selectedStreamOption.value = activePlayerOption
            if (com.example.ui.player.GlobalPlayerManager.isPlaying.value || com.example.ui.player.GlobalPlayerManager.isBuffering.value) {
                return
            }
        }

        val current = _selectedStreamOption.value ?: return
        val ext = _extractionResult.value
        if (ext is YouTubeExtractorHelper.ExtractionResult.Success) {
            val options = ext.streamData.availableStreamOptions
            val currentIndex = options.indexOfFirst { it.videoUrl == current.videoUrl }
            val nextIndex = if (currentIndex >= 0) currentIndex + 1 else 1
            val isBilibili = ext.streamData.providerId.equals("bilibili", ignoreCase = true) ||
                ext.streamData.videoId.startsWith("BV", ignoreCase = true)

            // For Bilibili, try all extracted CDN mirrors & progressive/DASH options before invoking yt-dlp
            val shouldTriggerYtDlp = if (isBilibili) {
                nextIndex >= options.size || fallbackAttemptsCount >= 8
            } else {
                errorCode == 403 || nextIndex >= options.size || fallbackAttemptsCount >= 5
            }

            if (shouldTriggerYtDlp) {
                fallbackAttemptsCount++
                val rawVideoId = ext.streamData.videoId
                val isInternalCinemaOrUnsupported = rawVideoId.startsWith("olamovies", ignoreCase = true) ||
                    rawVideoId.startsWith("decryptor", ignoreCase = true) ||
                    rawVideoId.startsWith("tmdb", ignoreCase = true) ||
                    rawVideoId.startsWith("vidsrc", ignoreCase = true) ||
                    rawVideoId.startsWith("nuvio", ignoreCase = true) ||
                    rawVideoId.startsWith("movie_", ignoreCase = true) ||
                    rawVideoId.startsWith("tv_", ignoreCase = true) ||
                    rawVideoId.startsWith("vega_", ignoreCase = true)
                val targetForYtDlp = if (isBilibili && !rawVideoId.startsWith("http", ignoreCase = true)) {
                    if (rawVideoId.startsWith("BV", ignoreCase = true) || rawVideoId.startsWith("av", ignoreCase = true)) {
                        "https://www.bilibili.com/video/$rawVideoId"
                    } else if (rawVideoId.startsWith("ep", ignoreCase = true) || rawVideoId.startsWith("ss", ignoreCase = true)) {
                        "https://www.bilibili.com/bangumi/play/$rawVideoId"
                    } else {
                        "https://www.bilibili.com/video/$rawVideoId"
                    }
                } else {
                    rawVideoId
                }
                if (isInternalCinemaOrUnsupported || (!targetForYtDlp.startsWith("http", ignoreCase = true) && !isBilibili)) {
                    Log.w("MainViewModel", "[Fallback] Skipping yt-dlp recovery for non-URL cinema ID: $rawVideoId")
                    return
                }
                Log.w("MainViewModel", "[Fallback] HTTP $errorCode / formats exhausted for video $targetForYtDlp. Triggering yt-dlp resolver recovery...")
                val fallbackVideoId = _activeVideoId.value
                selectStreamJob?.cancel()
                selectStreamJob = viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val ytDlpResult = withTimeoutOrNull(14_000L) {
                            com.example.extractor.YtDlpResolver.extractStreamInfo(getApplication(), targetForYtDlp)
                        }
                        if (ytDlpResult is YouTubeExtractorHelper.ExtractionResult.Success) {
                            withContext(Dispatchers.Main) {
                                if (_activeVideoId.value != fallbackVideoId) return@withContext
                                _extractionResult.value = ytDlpResult
                                val bestOption = ytDlpResult.streamData.selectedStreamOption
                                    ?: ytDlpResult.streamData.availableStreamOptions.firstOrNull { it.isMuxed && !(it.videoUrl ?: it.audioUrl).isNullOrBlank() }
                                    ?: ytDlpResult.streamData.availableStreamOptions.firstOrNull()
                                if (bestOption != null) {
                                    _selectedStreamOption.value = bestOption
                                    selectStreamOption(bestOption)
                                }
                            }
                            return@launch
                        }
                    } catch (e: Exception) {
                        Log.e("MainViewModel", "[Fallback] yt-dlp fallback extraction error: ${e.message}")
                    }
                }
            } else if (nextIndex < options.size && fallbackAttemptsCount < 8) {
                fallbackAttemptsCount++
                val nextOption = options[nextIndex]
                Log.d("MainViewModel", "[Fallback] Playback failed for '${current.qualityLabel}'. Auto switching ($fallbackAttemptsCount/8) to backup option: '${nextOption.qualityLabel}'")
                selectStreamOption(nextOption)
            } else {
                Log.w("MainViewModel", "[Fallback] All fallback stream options exhausted.")
            }
        }
    }

    fun selectStreamOption(option: PlayableStreamOption) {
        selectStreamJob?.cancel()
        selectStreamJob = null
        _selectedStreamOption.value = option
        val targetVideoId = _activeVideoId.value
        val ext = _extractionResult.value
        if (ext is YouTubeExtractorHelper.ExtractionResult.Success) {
            val activePlayerVideoId = com.example.ui.player.GlobalPlayerManager.activeStreamData.value?.videoId
            val isSamePlayingVideo = activePlayerVideoId != null && activePlayerVideoId == ext.streamData.videoId
            val currentPos = if (isSamePlayingVideo) {
                com.example.ui.player.GlobalPlayerManager.currentPositionMs.value.coerceAtLeast(0L)
            } else {
                0L
            }
            if (!isSamePlayingVideo && activePlayerVideoId != null) {
                com.example.ui.player.GlobalPlayerManager.stopAndClear()
            }
            val updatedStreamData = ext.streamData.copy(selectedStreamOption = option)
            _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(updatedStreamData)

            val url = option.videoUrl ?: ""

            // Clear any active embed player candidate so native player is always used
            unifiedPlayback.setActiveCandidate(null)

            val isEmbedUrl = (option.format.equals("embed", ignoreCase = true) ||
                    url.contains("/embed/", true) || url.contains("vidsrc.", true) ||
                    url.contains("vidrock.net", true) || url.contains("2embed.", true) ||
                    url.contains("vidlink.", true)) && !url.contains(".m3u8", true) && !url.contains(".mp4", true)

            if (isEmbedUrl && url.startsWith("http")) {
                com.example.ui.player.GlobalPlayerManager.pause()
                selectStreamJob = viewModelScope.launch {
                    val sniffed = try {
                        com.example.extractor.vidsrc.VidSrcStreamExtractor.sniffEmbedUrl(getApplication(), url)
                    } catch (e: Exception) {
                        null
                    }
                    if (_activeVideoId.value != targetVideoId) return@launch
                    val playableOpt = if (sniffed != null && !sniffed.videoUrl.isNullOrBlank()) {
                        option.copy(
                            videoUrl = sniffed.videoUrl,
                            format = sniffed.format,
                            headers = sniffed.headers
                        )
                    } else {
                        option
                    }
                    val directData = ext.streamData.copy(
                        selectedStreamOption = playableOpt,
                        availableStreamOptions = ext.streamData.availableStreamOptions.map { if (it == option) playableOpt else it }
                    )
                    _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(directData)
                    _selectedStreamOption.value = playableOpt
                    com.example.ui.player.GlobalPlayerManager.prepareAndPlay(
                        context = getApplication(),
                        streamData = directData,
                        streamOption = playableOpt,
                        hlsUrl = if (playableOpt.format.contains("m3u8", true) || playableOpt.videoUrl?.contains(".m3u8", true) == true) playableOpt.videoUrl else null,
                        captionOption = _selectedCaptionOption.value,
                        initialPos = currentPos
                    )
                }
                return
            }

            // Handle OlaMovies on-demand quality/episode link resolution (Stage 2)
            if (url.startsWith("olamovies_resolve::")) {
                com.example.ui.player.GlobalPlayerManager.pause()
                selectStreamJob = viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val parts = url.removePrefix("olamovies_resolve::").split("::", limit = 3)
                        val label = parts.getOrNull(1).orEmpty().ifBlank { option.qualityLabel }
                        withContext(Dispatchers.Main) {
                            if (_activeVideoId.value == targetVideoId) {
                                android.widget.Toast.makeText(getApplication(), "Resolving OlaMovies stream ($label)...", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        val streamData = com.example.extractor.OlaMoviesProvider.getStreamData(url, getApplication())
                        val primary = streamData.selectedStreamOption
                            ?: streamData.availableStreamOptions.firstOrNull { it.videoUrl?.startsWith("olamovies_resolve::") == false }
                            ?: throw com.example.extractor.OlaMoviesProvider.OlaMoviesException("No playable stream returned for $label")
                        val isHls = primary.videoUrl?.contains(".m3u8", ignoreCase = true) == true
                        val playableOption = primary.copy(
                            qualityLabel = if (primary.qualityLabel.contains(label)) primary.qualityLabel else "$label • ${primary.qualityLabel}",
                            format = if (isHls) "hls" else primary.format.ifBlank { "mkv" }
                        )
                        withContext(Dispatchers.Main) {
                            if (_activeVideoId.value != targetVideoId) return@withContext
                            _selectedStreamOption.value = playableOption
                            val freshSuccess = _extractionResult.value as? YouTubeExtractorHelper.ExtractionResult.Success
                            if (freshSuccess != null) {
                                val updatedOptions = freshSuccess.streamData.availableStreamOptions.map {
                                    if (it.videoUrl == url) playableOption else it
                                }
                                val freshData = freshSuccess.streamData.copy(
                                    videoUrl = playableOption.videoUrl ?: "",
                                    selectedStreamOption = playableOption,
                                    availableStreamOptions = updatedOptions,
                                    headers = playableOption.headers
                                )
                                _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(freshData)
                                com.example.ui.player.GlobalPlayerManager.prepareAndPlay(
                                    context = getApplication(),
                                    streamData = freshData,
                                    streamOption = playableOption,
                                    hlsUrl = if (isHls) playableOption.videoUrl else null,
                                    captionOption = _selectedCaptionOption.value,
                                    initialPos = 0L
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            if (_activeVideoId.value == targetVideoId) {
                                tryNextFallbackStream()
                            }
                        }
                    }
                }
                return
            }

            // Handle Vega stream resolution if url is encoded with vega_
            if (url.startsWith("vega_") || url.startsWith("vega://") || (!url.startsWith("http") && option.providerType == com.example.model.ProviderType.VEGA)) {
                com.example.ui.player.GlobalPlayerManager.pause()
                selectStreamJob = viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val raw = url.removePrefix("vega://").removePrefix("vega_")
                        val parts = raw.split("::")
                        val provId = if (parts.isNotEmpty()) parts[0] else "vega"
                        val postLink = if (parts.size >= 2) parts[1] else raw
                        val targetLink = if (parts.size >= 3) parts[2] else postLink

                        withContext(Dispatchers.Main) {
                            if (_activeVideoId.value == targetVideoId) {
                                android.widget.Toast.makeText(getApplication(), "Connecting to Butterfly-MediaServer ($provId)...", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }

                        val currentServer = vegaRepository.getServerUrl()
                        val res = kotlinx.coroutines.withTimeoutOrNull(12000L) {
                            com.example.vega.VegaProviderClient.resolveFullVegaPlayback(provId, targetLink.ifBlank { postLink }, currentServer)
                        }

                        if (res != null && res.success && res.streams.isNotEmpty()) {
                            val st = res.streams.first()
                            val playableOption = option.copy(
                                videoUrl = st.url,
                                format = st.format.lowercase(),
                                headers = st.headers
                            )
                            withContext(Dispatchers.Main) {
                                if (_activeVideoId.value != targetVideoId) return@withContext
                                _selectedStreamOption.value = playableOption
                                val freshSuccess = _extractionResult.value as? YouTubeExtractorHelper.ExtractionResult.Success
                                if (freshSuccess != null) {
                                    val freshData = freshSuccess.streamData.copy(selectedStreamOption = playableOption)
                                    _extractionResult.value = YouTubeExtractorHelper.ExtractionResult.Success(freshData)
                                    com.example.ui.player.GlobalPlayerManager.prepareAndPlay(
                                        context = getApplication(),
                                        streamData = freshData,
                                        streamOption = playableOption,
                                        hlsUrl = if (st.url.contains(".m3u8")) st.url else null,
                                        captionOption = _selectedCaptionOption.value,
                                        initialPos = currentPos
                                    )
                                }
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                if (_activeVideoId.value == targetVideoId) {
                                    tryNextFallbackStream()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            if (_activeVideoId.value == targetVideoId) {
                                tryNextFallbackStream()
                            }
                        }
                    }
                }
                return
            }

            val firstSub = option.subtitles.firstOrNull()
            if (firstSub != null && _selectedCaptionOption.value == null) {
                _selectedCaptionOption.value = firstSub
            }

            val isHls = url.contains(".m3u8", ignoreCase = true) || option.format.contains("m3u8", ignoreCase = true) || option.format.contains("hls", ignoreCase = true)

            com.example.ui.player.GlobalPlayerManager.prepareAndPlay(
                context = getApplication(),
                streamData = updatedStreamData,
                streamOption = option,
                hlsUrl = if (isHls) url else null,
                captionOption = _selectedCaptionOption.value ?: firstSub,
                initialPos = currentPos
            )
        }
    }

    fun fetchVegaAndDirectOptionsForTitle(
        title: String,
        tmdbId: String? = null,
        mediaType: String = "movie",
        season: Int? = null,
        episode: Int? = null,
        onDiscovered: (List<PlayableStreamOption>) -> Unit
    ) {
        val cleanSearch = com.example.util.StreamCategorizer.extractCleanSearchTitle(title)
        if (cleanSearch.isBlank()) return

        backgroundSourceDiscoveryJob?.cancel()
        backgroundSourceDiscoveryJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val discovered = java.util.Collections.synchronizedList(mutableListOf<PlayableStreamOption>())

                // 1. Resolve TMDB / IMDB ID if missing
                val (resolvedTmdb, resolvedImdb) = if (tmdbId.isNullOrBlank()) {
                    com.example.util.TMDBHelper.resolveTmdbAndImdb(
                        title = cleanSearch,
                        mediaType = mediaType
                    )
                } else {
                    Pair(tmdbId, null)
                }
                val effectiveId = resolvedTmdb ?: tmdbId ?: resolvedImdb

                // 2. VidSrc High-Speed Cloud Streams
                if (!effectiveId.isNullOrBlank()) {
                    val isTv = mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)
                    val s = season ?: 1
                    val ep = episode ?: 1

                    val vidsrcStreams = com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveMultiServerOptions(
                        context = getApplication(),
                        tmdbIdOrUrl = effectiveId,
                        mediaType = if (isTv) "tv" else "movie",
                        season = s,
                        episode = ep,
                        title = title,
                        providerName = "VidSrc"
                    )
                    discovered.addAll(vidsrcStreams)
                }

                // 3. Decryptor Independent Multi-Server Extraction (Nxsha HLS Engine)
                if (com.example.util.AppConfig.isDecryptorEnabled() && (!effectiveId.isNullOrBlank() || cleanSearch.isNotBlank())) {
                    _isResolvingDecryptor.value = true
                    try {
                        val isTv = mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)
                        val s = season ?: 1
                        val ep = episode ?: 1
                        val queryTarget = resolvedTmdb ?: tmdbId ?: effectiveId ?: cleanSearch

                        val decryptorResult = com.example.decryptor.DecryptorProviderClient.extract(
                            context = getApplication(),
                            tmdbIdOrUrl = queryTarget,
                            mediaType = if (isTv) "tv" else "movie",
                            season = s,
                            episode = ep,
                            title = cleanSearch
                        )

                        if (decryptorResult.success && decryptorResult.servers.isNotEmpty()) {
                            val decryptorOptions = decryptorResult.servers.map { server ->
                                val captions = com.example.decryptor.DecryptorProviderClient.convertSubtitlesToCaptions(server.subtitles)
                                val qCat = com.example.util.StreamCategorizer.detectQualityFromText(server.quality)
                                PlayableStreamOption(
                                    qualityLabel = "Decryptor • ${server.name} • ${server.quality} (${server.type.uppercase()})",
                                    format = server.type.lowercase(),
                                    isMuxed = true,
                                    videoUrl = server.effectivePlayableUrl,
                                    audioUrl = null,
                                    providerType = com.example.model.ProviderType.DECRYPTOR,
                                    headers = server.headers,
                                    sourceName = "Decryptor",
                                    qualityCategory = qCat,
                                    sizeText = "",
                                    seeders = -1,
                                    subtitles = captions,
                                    serverStatus = server.status,
                                    releaseTitle = "${server.name} [${server.status}] - $cleanSearch"
                                )
                            }
                            discovered.addAll(decryptorOptions)
                            withContext(Dispatchers.Main) {
                                onDiscovered(discovered.toList())
                            }
                        } else {
                            // High-speed direct multi-server fallback for Decryptor
                            val decryptorFallbacks = com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveMultiServerOptions(
                                context = getApplication(),
                                tmdbIdOrUrl = queryTarget,
                                mediaType = if (isTv) "tv" else "movie",
                                season = s,
                                episode = ep,
                                title = cleanSearch,
                                providerName = "Decryptor"
                            )
                            discovered.addAll(decryptorFallbacks)
                            withContext(Dispatchers.Main) {
                                onDiscovered(discovered.toList())
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Decryptor provider extraction notice: ${e.message}")
                    } finally {
                        _isResolvingDecryptor.value = false
                    }
                }

                // 3.5 Nuvio Multi-Source Provider Extraction (UHDMovies, MoviesMod, MoviesDrive, 4KHDHub, HDHub4u, etc.)
                if (nuvioRepository.isMasterEnabled.value && (!effectiveId.isNullOrBlank() || cleanSearch.isNotBlank() || title.isNotBlank())) {
                    try {
                        val isTv = mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)
                        val s = season ?: 1
                        val ep = episode ?: 1
                        val targetTmdbId = resolvedTmdb ?: tmdbId ?: effectiveId?.filter { it.isDigit() } ?: ""
                        val finalSearchTitle = cleanSearch.ifBlank { title.ifBlank { effectiveId ?: "" } }

                        val nuvioReq = com.example.extractor.tmdbembed.TMDBMediaRequest(
                            tmdbId = targetTmdbId,
                            mediaType = if (isTv) "tv" else "movie",
                            season = s,
                            episode = ep,
                            title = finalSearchTitle
                        )
                        val nuvioStreams = com.example.extractor.nuvio.NuvioProviderEngine.resolveNuvioStreams(
                            context = getApplication(),
                            request = nuvioReq
                        )
                        if (nuvioStreams.isNotEmpty()) {
                            discovered.addAll(nuvioStreams)
                            withContext(Dispatchers.Main) {
                                onDiscovered(discovered.toList())
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Nuvio provider extraction notice: ${e.message}")
                    }
                }

                // 3.6 TMDB Embed Multi-Source Extraction (13 Sources: VixSrc, NetMirror, Videasy, Vidlink, CastleTV, etc.)
                if (com.example.extractor.tmdbembed.TMDBEmbedConfig.isMasterEnabled(getApplication()) && (!effectiveId.isNullOrBlank() || cleanSearch.isNotBlank() || title.isNotBlank())) {
                    try {
                        val isTv = mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)
                        val s = season ?: 1
                        val ep = episode ?: 1
                        val targetTmdbId = resolvedTmdb ?: tmdbId ?: effectiveId?.filter { it.isDigit() } ?: ""
                        val finalSearchTitle = cleanSearch.ifBlank { title.ifBlank { effectiveId ?: "" } }

                        val tmdbReq = com.example.extractor.tmdbembed.TMDBMediaRequest(
                            tmdbId = targetTmdbId,
                            mediaType = if (isTv) "tv" else "movie",
                            season = s,
                            episode = ep,
                            title = finalSearchTitle
                        )
                        val tmdbStreams = com.example.extractor.tmdbembed.TMDBEmbedExtractorEngine.resolveStreamOptions(
                            context = getApplication(),
                            request = tmdbReq
                        )
                        if (tmdbStreams.isNotEmpty()) {
                            discovered.addAll(tmdbStreams)
                            withContext(Dispatchers.Main) {
                                onDiscovered(discovered.toList())
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "TMDB Embed extraction notice: ${e.message}")
                    }
                }

                // 4. Vega Providers Search & Metadata Match
                val currentServer = vegaRepository.getServerUrl()
                val installed = vegaRepository.getInstalledProviders().filter { it.isEnabled }
                val targetProviders = if (installed.isNotEmpty()) {
                    installed.map { it.id }
                } else {
                    listOf("hdhub4u", "vega", "4khdhub", "topmovies")
                }

                kotlinx.coroutines.coroutineScope {
                    targetProviders.forEach { provId ->
                        launch {
                            try {
                                val searchResults = kotlinx.coroutines.withTimeoutOrNull(15000L) {
                                    com.example.vega.VegaProviderClient.search(provId, cleanSearch, currentServer)
                                } ?: emptyList()

                                searchResults.forEach { vResult ->
                                    if (com.example.util.StreamCategorizer.titlesMatch(cleanSearch, vResult.title)) {
                                        val provDisplayName = com.example.vega.VegaProviderClient.formatProviderDisplayName(provId)
                                        var foundGroups = false

                                        // Quick metadata lookup for direct quality linkList
                                        try {
                                            val meta = kotlinx.coroutines.withTimeoutOrNull(12000L) {
                                                com.example.vega.VegaProviderClient.getMeta(provId, vResult.link, currentServer)
                                            }
                                            if (meta != null && meta.linkList.isNotEmpty()) {
                                                meta.linkList.forEach { group ->
                                                    val directLink = group.directLinks.firstOrNull()?.link ?: vResult.link
                                                    val rawQuality = group.quality.ifBlank { group.title }
                                                    val qCat = com.example.util.StreamCategorizer.detectQualityFromText(rawQuality)
                                                    val isDV = group.title.contains("Dolby Vision", true) || group.title.contains("DV", true)
                                                    val isHdr = group.title.contains("HDR", true)
                                                    val size = com.example.util.StreamCategorizer.extractSizeFromText(group.title)
                                                    val option = PlayableStreamOption(
                                                        qualityLabel = "Vega • $provDisplayName • $rawQuality",
                                                        format = "mkv",
                                                        isMuxed = true,
                                                        videoUrl = "vega_${provId}::${vResult.link}::${directLink}",
                                                        audioUrl = null,
                                                        providerType = com.example.model.ProviderType.VEGA,
                                                        sourceName = "Vega",
                                                        qualityCategory = qCat,
                                                        sizeText = size,
                                                        seeders = -1,
                                                        isDolbyVision = isDV,
                                                        isHdr = isHdr,
                                                        codec = if (group.title.contains("HEVC", true) || group.title.contains("x265", true)) "HEVC" else "x264",
                                                        releaseTitle = vResult.title
                                                    )
                                                    discovered.add(option)
                                                    foundGroups = true
                                                }
                                            }
                                        } catch (_: Exception) {}

                                        if (!foundGroups) {
                                            val qCat = com.example.util.StreamCategorizer.detectQualityFromText(vResult.title)
                                            val isDV = vResult.title.contains("Dolby Vision", true) || vResult.title.contains("DV", true)
                                            val isHdr = vResult.title.contains("HDR", true)
                                            val size = com.example.util.StreamCategorizer.extractSizeFromText(vResult.title)
                                            val option = PlayableStreamOption(
                                                qualityLabel = "Vega • $provDisplayName • ${if (qCat.isNotBlank()) qCat else "1080p"} (Direct)",
                                                format = "mkv",
                                                isMuxed = true,
                                                videoUrl = "vega_${provId}::${vResult.link}",
                                                audioUrl = null,
                                                providerType = com.example.model.ProviderType.VEGA,
                                                sourceName = "Vega",
                                                qualityCategory = qCat,
                                                sizeText = size,
                                                seeders = -1,
                                                isDolbyVision = isDV,
                                                isHdr = isHdr,
                                                codec = if (vResult.title.contains("HEVC", true) || vResult.title.contains("x265", true)) "HEVC" else "x264",
                                                releaseTitle = vResult.title
                                            )
                                            discovered.add(option)
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w("MainViewModel", "Vega title search failed for $provId: ${e.message}")
                            }
                        }
                    }
                }

                if (discovered.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        onDiscovered(discovered.toList())
                    }
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "fetchVegaAndDirectOptionsForTitle error: ${e.message}")
            }
        }
    }

    fun selectCaptionOption(caption: CaptionOption?) {
        _selectedCaptionOption.value = caption
    }

    fun playEpisode(episode: com.example.model.EpisodeItem, streamData: StreamData? = null) {
        val currentStream = streamData ?: (_extractionResult.value as? YouTubeExtractorHelper.ExtractionResult.Success)?.streamData
        val provider = currentStream?.providerId ?: ""

        // 1. Direct stream option match (skip for explicit TMDB/OlaMovies episode switches so other episodes resolve fresh!)
        val isExplicitEpisodeSwitch = episode.id.startsWith("olamovies_ep::") ||
            episode.id.startsWith("olamovies_resolve::") ||
            episode.id.startsWith("tv_") ||
            episode.id.startsWith("tmdb_") ||
            episode.id.contains(":tv:")
        if (!isExplicitEpisodeSwitch && currentStream?.availableStreamOptions?.isNotEmpty() == true) {
            val matchingOption = currentStream.availableStreamOptions.firstOrNull { option ->
                option.videoUrl == episode.id ||
                option.qualityLabel.contains(episode.title, ignoreCase = true) ||
                option.qualityLabel.contains(String.format("%02dx%02d", episode.seasonNumber, episode.episodeNumber), ignoreCase = true) ||
                option.qualityLabel.contains("s${episode.seasonNumber}e${episode.episodeNumber}", ignoreCase = true) ||
                option.qualityLabel.contains("S0${episode.seasonNumber}E0${episode.episodeNumber}", ignoreCase = true)
            }
            if (matchingOption != null) {
                selectStreamOption(matchingOption)
                return
            } else if (episode.id.startsWith("http")) {
                val newOption = PlayableStreamOption(
                    qualityLabel = "${episode.title} (Direct)",
                    format = "mp4",
                    isMuxed = true,
                    videoUrl = episode.id,
                    providerType = com.example.model.ProviderType.DIRECT,
                    headers = if (provider == "archive_org") mapOf("Referer" to "https://archive.org/") else emptyMap()
                )
                selectStreamOption(newOption)
                return
            }
        }

        // 2. Search and play episode via resolver
        val title = currentStream?.title ?: _activeVideoItem.value?.title ?: ""
        val cleanTitle = com.example.util.TMDBHelper.cleanTitleForSearch(title)
        val resolvedEpProvider = when {
            episode.id.startsWith("olamovies") -> "olamovies"
            episode.id.startsWith("tmdb_") || episode.id.startsWith("tv_") || episode.id.contains(":tv:") -> "tmdb_embed"
            else -> provider.ifBlank { "tmdb_embed" }
        }

        val epVideoItem = VideoItem(
            id = episode.id,
            title = "$cleanTitle - S${episode.seasonNumber}E${episode.episodeNumber}: ${episode.title}",
            uploaderName = currentStream?.channelName ?: "TV Series",
            thumbnailUrl = episode.thumbnailUrl ?: currentStream?.thumbnailUrl,
            providerId = resolvedEpProvider
        )
        _activeVideoItem.value = epVideoItem
        playVideo(episode.id, resolvedEpProvider)
    }

    private suspend fun fetchTorrentTrendingFeed(): List<VideoItem> {
        val helper = com.example.util.ExploreMediaHelper
        val movies = helper.fetchCategoryItems(com.example.model.ExploreMediaType.MOVIE).take(15)
        val tv = helper.fetchCategoryItems(com.example.model.ExploreMediaType.TV).take(15)
        val anime = helper.fetchCategoryItems(com.example.model.ExploreMediaType.ANIME).take(15)

        val combined = (movies + tv + anime).shuffled()
        return combined.map { item ->
            val isTv = item.mediaType == com.example.model.ExploreMediaType.TV
            val isAnime = item.mediaType == com.example.model.ExploreMediaType.ANIME
            val yearStr = if (!item.releaseYear.isNullOrBlank()) " (${item.releaseYear})" else ""
            val thumb = item.backdropUrl?.ifBlank { null } ?: item.posterUrl
            val studio = item.studio?.ifBlank { null } ?: com.example.util.StudioDetector.detectStudio(item.title, isTv)
            val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, item.title).logoUrls.firstOrNull()
            
            val ratingVal = if (item.rating > 0) item.rating else 8.0
            val ratingStr = "★ ${String.format(java.util.Locale.US, "%.1f", ratingVal)}"
            val fakeViews = (ratingVal * 11500).toLong() + (kotlin.math.abs(item.title.hashCode()) % 50000)
            
            val durationSec = if (isAnime) {
                1440L
            } else if (isTv) {
                (35 + (kotlin.math.abs(item.title.hashCode()) % 26)) * 60L
            } else {
                (95 + (kotlin.math.abs(item.title.hashCode()) % 55)) * 60L
            }

            val tags = mutableListOf<String>()
            tags.add(ratingStr)
            if (isTv && item.episodesCount != null && item.episodesCount > 0) {
                val seasons = (item.episodesCount / 10).coerceAtLeast(1)
                tags.add("S$seasons · ${item.episodesCount} ep")
            } else if (isTv || isAnime) {
                val epHash = (kotlin.math.abs(item.title.hashCode()) % 24) + 8
                val seasonHash = (kotlin.math.abs(item.title.hashCode()) % 4) + 1
                tags.add("S$seasonHash · $epHash ep")
            }

            VideoItem(
                id = "torrent_media_${item.id}",
                title = "${item.title}$yearStr",
                uploaderName = studio,
                uploaderAvatarUrl = studioLogo,
                thumbnailUrl = thumb,
                durationSeconds = durationSec,
                viewCount = fakeViews,
                providerId = if (isAnime) "jikan_anime" else "torrent",
                tags = tags,
                description = item.overview ?: "",
                uploadDate = item.releaseYear ?: "2026"
            )
        }
    }

    private suspend fun searchTorrentMedia(query: String): List<VideoItem> {
        val helper = com.example.util.ExploreMediaHelper
        val results = helper.searchAll(query)
        return results.map { item ->
            val isTv = item.mediaType == com.example.model.ExploreMediaType.TV
            val isAnime = item.mediaType == com.example.model.ExploreMediaType.ANIME
            val yearStr = if (!item.releaseYear.isNullOrBlank()) " (${item.releaseYear})" else ""
            val thumb = item.backdropUrl?.ifBlank { null } ?: item.posterUrl
            val studio = item.studio?.ifBlank { null } ?: com.example.util.StudioDetector.detectStudio(item.title, isTv)
            val studioLogo = com.example.util.ChannelLogoHelper.getBrandInfo(studio, null, item.title).logoUrls.firstOrNull()
            
            val ratingVal = if (item.rating > 0) item.rating else 8.0
            val ratingStr = "★ ${String.format(java.util.Locale.US, "%.1f", ratingVal)}"
            val fakeViews = (ratingVal * 11500).toLong() + (kotlin.math.abs(item.title.hashCode()) % 50000)
            
            val durationSec = if (isAnime) {
                1440L
            } else if (isTv) {
                (35 + (kotlin.math.abs(item.title.hashCode()) % 26)) * 60L
            } else {
                (95 + (kotlin.math.abs(item.title.hashCode()) % 55)) * 60L
            }

            val tags = mutableListOf<String>()
            tags.add(ratingStr)
            if (isTv && item.episodesCount != null && item.episodesCount > 0) {
                val seasons = (item.episodesCount / 10).coerceAtLeast(1)
                tags.add("S$seasons · ${item.episodesCount} ep")
            } else if (isTv || isAnime) {
                val epHash = (kotlin.math.abs(item.title.hashCode()) % 24) + 8
                val seasonHash = (kotlin.math.abs(item.title.hashCode()) % 4) + 1
                tags.add("S$seasonHash · $epHash ep")
            }

            VideoItem(
                id = "torrent_media_${item.id}",
                title = "${item.title}$yearStr",
                uploaderName = studio,
                uploaderAvatarUrl = studioLogo,
                thumbnailUrl = thumb,
                durationSeconds = durationSec,
                viewCount = fakeViews,
                providerId = if (isAnime) "jikan_anime" else "torrent",
                tags = tags,
                description = item.overview ?: "",
                uploadDate = item.releaseYear ?: "2026"
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        unifiedPlayback.release()
    }

    // --- Unified Source Resolver (Butterfly-MediaServer + Direct Providers) ---
    private val unifiedResolver by lazy { com.example.resolver.UnifiedSourceResolver.getInstance(app) }
    private val unifiedPlayback by lazy { com.example.resolver.UnifiedPlaybackResolver.getInstance(app) }

    private val _unifiedCandidates = MutableStateFlow<List<com.example.resolver.SourceCandidate>>(emptyList())
    val unifiedCandidates: StateFlow<List<com.example.resolver.SourceCandidate>> = _unifiedCandidates.asStateFlow()

    val activeSourceCandidate: StateFlow<com.example.resolver.SourceCandidate?> = unifiedPlayback.activeCandidate
    val isResolvingUnifiedPlayback: StateFlow<Boolean> = unifiedPlayback.isResolving

    private val _isResolvingUnifiedSources = MutableStateFlow(false)
    val isResolvingUnifiedSources: StateFlow<Boolean> = _isResolvingUnifiedSources.asStateFlow()

    private val _unifiedStatusMessage = MutableStateFlow("")
    val unifiedStatusMessage: StateFlow<String> = _unifiedStatusMessage.asStateFlow()

    private var unifiedResolutionJob: Job? = null

    fun resolveUnifiedSourcesForMedia(identity: com.example.model.MediaIdentity, force: Boolean = false) {
        val isJav = com.example.metadata.JavIdParser.isJavCode(identity.title) || com.example.metadata.JavIdParser.isJavCode(identity.rawQueryOrUrl)

        unifiedResolutionJob?.cancel()
        _isResolvingUnifiedSources.value = true
        _unifiedCandidates.value = emptyList()
        _unifiedStatusMessage.value = if (isJav) "Resolving JAV streams..." else "Searching Butterfly-MediaServer & Direct sources..."

        unifiedResolutionJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val effectiveIdentity = if (identity.tmdbId.isNullOrBlank() && identity.imdbId.isNullOrBlank() && identity.title.isNotBlank()) {
                    val (tmdb, imdb) = com.example.util.TMDBHelper.resolveTmdbAndImdb(
                        title = identity.title,
                        mediaType = if (identity.mediaType == com.example.model.MediaType.TV) "tv" else "movie"
                    )
                    identity.copy(tmdbId = tmdb, imdbId = imdb)
                } else {
                    identity
                }
                unifiedResolver.resolveSources(effectiveIdentity).collect { candidates ->
                    _unifiedCandidates.value = candidates
                    if (candidates.isNotEmpty()) {
                        _unifiedStatusMessage.value = "Found ${candidates.size} sources"
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Unified source resolution failed: ${e.message}")
            } finally {
                _isResolvingUnifiedSources.value = false
            }
        }
    }

    fun switchUnifiedSource(candidate: com.example.resolver.SourceCandidate) {
        viewModelScope.launch {
            unifiedPlayback.switchSource(
                candidate = candidate,
                onStatus = { status ->
                    _unifiedStatusMessage.value = status
                }
            )
        }
    }

    private fun interleaveLists(lists: List<List<VideoItem>>): List<VideoItem> {
        val result = mutableListOf<VideoItem>()
        var maxLen = 0
        lists.forEach { if (it.size > maxLen) maxLen = it.size }

        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) {
                    result.add(list[i])
                }
            }
        }
        return result
    }
}
