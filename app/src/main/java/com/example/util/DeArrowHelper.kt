package com.example.util

import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Fetches crowd-sourced non-clickbait titles and thumbnail timestamps via DeArrow
 * (https://sponsor.ajay.app/api/branding) using the DoH-protected scraper client.
 */
object DeArrowHelper {

    data class BrandingResult(
        val cleanTitle: String?,
        val thumbnailUrl: String?
    )

    private val brandingCache = ConcurrentHashMap<String, BrandingResult>()

    fun getCached(videoId: String): BrandingResult? = brandingCache[videoId]

    fun fetchBranding(videoId: String): BrandingResult? {
        val cleanId = videoId.trim()
        if (cleanId.length != 11 || cleanId.contains("/")) return null
        brandingCache[cleanId]?.let { return it }

        return try {
            val client = NetworkManager.scraperClient.newBuilder()
                .callTimeout(1200L, java.util.concurrent.TimeUnit.MILLISECONDS)
                .connectTimeout(900L, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(1000L, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("https://sponsor.ajay.app/api/branding?videoID=$cleanId")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)

                var pickedTitle: String? = null
                val titles = json.optJSONArray("titles")
                if (titles != null && titles.length() > 0) {
                    var bestScore = Int.MIN_VALUE
                    for (i in 0 until titles.length()) {
                        val obj = titles.optJSONObject(i) ?: continue
                        val original = obj.optBoolean("original", false)
                        val locked = obj.optBoolean("locked", false)
                        val votes = obj.optInt("votes", 0)
                        val rawTitle = obj.optString("title", "").trim()
                        if (!original && rawTitle.isNotBlank() && (locked || votes >= 0)) {
                            val score = if (locked) Int.MAX_VALUE else votes
                            if (score > bestScore) {
                                bestScore = score
                                pickedTitle = formatDeArrowTitle(rawTitle)
                            }
                        }
                    }
                }

                val res = BrandingResult(cleanTitle = pickedTitle, thumbnailUrl = null)
                if (brandingCache.size > 250) brandingCache.clear()
                brandingCache[cleanId] = res
                res
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun formatDeArrowTitle(raw: String): String {
        // DeArrow uses '>' prefix on explicitly formatted words; strip formatting markers cleanly.
        return raw.replace(Regex("(?<=^|\\s)>"), "").trim()
    }
}
