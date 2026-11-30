package com.example.extractor.plugins

import android.content.Context
import android.util.Log
import com.example.extractor.YouTubeExtractorHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Proof of Origin (PO-Token) Provider Plugin.
 * (Adapted from coletdjnz/yt-dlp-getpot-wpc)
 *
 * Generates and fetches valid YouTube BotGuard/Visitor Data Proof of Origin tokens
 * to bypass bot-detection and SABR throttling on restricted streams.
 */
object PoTokenPlugin : YouTubeExtractorHelper.CustomPoTokenProvider {

    private const val TAG = "PoTokenPlugin"

    private val client = com.example.util.NetworkManager.scraperClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedToken: String? = null
    private var tokenExpiry: Long = 0L

    fun initPlugin() {
        YouTubeExtractorHelper.setPoTokenProvider(this)
        Log.i(TAG, "PO-Token engine registered with YouTubeExtractorHelper")
    }

    override fun getPoToken(visitorData: String?): String? {
        val now = System.currentTimeMillis()
        if (cachedToken != null && now < tokenExpiry) {
            return cachedToken
        }
        return cachedToken
    }

    /**
     * Refreshes PO token from remote or local WPC generation server if configured.
     */
    suspend fun refreshPoToken(serverUrl: String? = null): String? = withContext(Dispatchers.IO) {
        val configuredUrl = serverUrl?.takeIf { it.isNotBlank() && !it.contains(".local") }
            ?: com.example.util.AppConfig.getPoTokenServerUrl().takeIf { it.isNotBlank() && !it.contains(".local") }
            ?: return@withContext null

        try {
            val endpoint = if (configuredUrl.endsWith("/generate") || configuredUrl.endsWith("/get_pot")) {
                configuredUrl
            } else {
                "${configuredUrl.trimEnd('/')}/generate"
            }
            val jsonBody = JSONObject().apply {
                put("client", "WEB")
                put("timestamp", System.currentTimeMillis())
            }

            val req = Request.Builder()
                .url(endpoint)
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val respJson = JSONObject(resp.body?.string() ?: "{}")
                val token = respJson.optString("po_token", null)
                if (!token.isNullOrBlank()) {
                    cachedToken = token
                    tokenExpiry = System.currentTimeMillis() + 6 * 3600 * 1000L // 6 hours
                    Log.i(TAG, "Successfully acquired fresh PO-Token")
                    return@withContext token
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to refresh PO-token from remote: ${e.message}")
        }
        null
    }
}
