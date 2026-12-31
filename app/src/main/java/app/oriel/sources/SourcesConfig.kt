package app.oriel.sources

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SourcesPrefs(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val appKey: String = "",
    val sextbEnabled: Boolean = false,
    val selectedProvider: String = "olamovies",
    /** Sources pinned to mix directly into the Home feed with source thumbnail badges. */
    val homeFeedSources: Set<String> = emptySet(),
) {
    val cleanBaseUrl: String
        get() = serverUrl.trim().trimEnd('/').ifBlank { DEFAULT_SERVER_URL }

    companion object {
        const val DEFAULT_SERVER_URL = "https://butterfly-mediaserver-1.onrender.com"
    }
}

class SourcesConfig(context: Context) {
    private val prefs = context.getSharedPreferences("butterfly_sources", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SourcesPrefs> = _state.asStateFlow()

    val current: SourcesPrefs get() = _state.value

    private fun load(): SourcesPrefs = SourcesPrefs(
        serverUrl = prefs.getString(KEY_SERVER_URL, SourcesPrefs.DEFAULT_SERVER_URL) ?: SourcesPrefs.DEFAULT_SERVER_URL,
        appKey = prefs.getString(KEY_APP_KEY, "") ?: "",
        sextbEnabled = prefs.getBoolean(KEY_SEXTB, false),
        selectedProvider = prefs.getString(KEY_PROVIDER, "olamovies") ?: "olamovies",
        homeFeedSources = prefs.getStringSet(KEY_HOME_SOURCES, emptySet())?.toSet().orEmpty(),
    )

    fun update(transform: (SourcesPrefs) -> SourcesPrefs) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit {
            putString(KEY_SERVER_URL, next.serverUrl.trim())
            putString(KEY_APP_KEY, next.appKey.trim())
            putBoolean(KEY_SEXTB, next.sextbEnabled)
            putString(KEY_PROVIDER, next.selectedProvider)
            putStringSet(KEY_HOME_SOURCES, next.homeFeedSources)
        }
    }

    private companion object {
        const val KEY_SERVER_URL = "server_url"
        const val KEY_APP_KEY = "app_key"
        const val KEY_SEXTB = "sextb_enabled"
        const val KEY_PROVIDER = "selected_provider"
        const val KEY_HOME_SOURCES = "home_feed_sources"
    }
}
