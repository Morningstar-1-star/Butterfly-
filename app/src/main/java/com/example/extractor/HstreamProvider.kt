package com.example.extractor

import android.content.Context
import com.example.extractor.hanime.HstreamResolver
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.util.NetworkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Native Hstream.moe hentai catalog + stream provider.
 * Uses direct HTML listing + existing [HstreamResolver] (/player/api) returning
 * 1080p MP4, 720p MP4, and Adaptive DASH with no Cloudflare challenge.
 */
object HstreamProvider {
    const val PROVIDER_ID = "hstream"
    const val BASE_URL = "https://hstream.moe"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val client = NetworkManager.scraperClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun getHome(limit: Int = 24, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/search?order=recently-uploaded&page=${page.coerceAtLeast(1)}"
        fetchListing(url, limit)
    }

    suspend fun search(query: String, limit: Int = 24, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext getHome(limit, page)
        val enc = URLEncoder.encode(q, "UTF-8")
        val url = "$BASE_URL/search?search=$enc&page=${page.coerceAtLeast(1)}"
        fetchListing(url, limit)
    }

    private fun fetchListing(url: String, limit: Int): List<VideoItem> = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", "$BASE_URL/")
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            .build()
        val html = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body.string()
        }
        val doc = Jsoup.parse(html, BASE_URL)
        val seen = HashSet<String>()
        val items = mutableListOf<VideoItem>()
        for (a in doc.select("a[href*='/hentai/']")) {
            val href = a.attr("abs:href").ifBlank { a.attr("href") }.trim()
            if (href.isBlank()) continue
            val fullUrl = when {
                href.startsWith("http") -> href
                href.startsWith("/") -> "$BASE_URL$href"
                else -> "$BASE_URL/$href"
            }
            val slug = fullUrl.substringAfter("/hentai/").substringBefore('?').trim('/')
            if (slug.isBlank() || !seen.add(slug)) continue

            val img = a.selectFirst("img")
            val rawThumb = img?.attr("src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("data-src")?.takeIf { it.isNotBlank() }
            val thumb = rawThumb?.let {
                when {
                    it.startsWith("http") -> it
                    it.startsWith("//") -> "https:$it"
                    it.startsWith("/") -> "$BASE_URL$it"
                    else -> "$BASE_URL/$it"
                }
            }
            val title = img?.attr("alt")?.trim().takeUnless { it.isNullOrBlank() }
                ?: a.attr("title").trim().takeUnless { it.isBlank() }
                ?: slug.replace('-', ' ').replaceFirstChar { it.uppercase() }

            items += VideoItem(
                id = fullUrl,
                title = title,
                uploaderName = "Hstream",
                uploaderUrl = fullUrl,
                thumbnailUrl = thumb,
                providerId = PROVIDER_ID,
                tags = listOf("Hentai", "HD"),
            )
            if (items.size >= limit) break
        }
        items
    }.getOrDefault(emptyList())

    suspend fun getStreamData(urlOrSlug: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val slug = urlOrSlug.substringAfter("/hentai/").substringBefore('?').trim('/')
        if (slug.isBlank()) return@withContext null
        HstreamResolver.resolveStream(slug)
    }
}
