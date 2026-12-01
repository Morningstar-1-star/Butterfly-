package com.example.extractor

import android.content.Context
import android.util.Log
import android.util.LruCache
import com.example.extractor.sextb.SextbError
import com.example.extractor.sextb.SextbException
import com.example.extractor.sextb.SextbNetwork
import com.example.extractor.sextb.SextbParser
import com.example.extractor.sextb.SextbResolver
import com.example.extractor.sextb.SextbVideoDetails
import com.example.extractor.sextb.SextbWebViewFallback
import com.example.extractor.sextb.VideoSource
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.util.SecureDnsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Authoritative Native SEXТB Source / Provider for Butterfly.
 *
 * Implements the real upstream CloudStream 18+ pipeline:
 * 1. Category/Catalog: `/uncensored/pg-{page}`, `/censored/pg-{page}`, etc.
 * 2. Search: `/search/{query}/pg-{page}`
 * 3. Scoped card parsing: `.tray-item`, `.tray-item-title`, `.tray-item-thumbnail`
 * 4. Video Details: `.episode-list .btn-player` (data-id & data-source)
 * 5. Player Resolution: POST `/ajax/player` → iframe → Stbturbo (`#video_player[data-hash]`) → HLS
 * 6. Butterfly ExoPlayer integration.
 *
 * No fake mirrors or unrequested cross-provider fallbacks.
 */
object SextbProvider {

    private const val TAG = "SextbProvider"
    const val PROVIDER_ID = "sextb"
    const val DISPLAY_NAME = "SEXТB"

    const val DEFAULT_BASE_URL = "https://sextb.net"

    private val httpClient get() = SextbNetwork.httpClient

    // Safe In-memory Caching: Metadata & Search ONLY (Stream URLs are NEVER cached)
    private val searchCache = LruCache<String, List<VideoItem>>(50)
    private val detailsCache = LruCache<String, SextbVideoDetails>(100)
    private val knownPageUrlMap = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun registerPageUrl(idOrSlug: String, pageUrl: String) {
        if (idOrSlug.isNotBlank() && pageUrl.isNotBlank() && pageUrl.startsWith("http")) {
            knownPageUrlMap[idOrSlug.trim()] = pageUrl.trim()
            val slug = SextbParser.extractVideoIdFromUrl(pageUrl)
            if (slug.isNotBlank()) {
                knownPageUrlMap[slug] = pageUrl.trim()
            }
        }
    }

    /**
     * 1. search(query)
     * Upstream: GET https://sextb.net/search/{query}/pg-{page}
     * Enhanced with multi-format query fallbacks (hyphen slug, %20 encoded, JAV code normalization, actress slug, and direct slug page probe).
     */
    suspend fun search(
        query: String,
        limit: Int = 20,
        page: Int = 1,
        context: Context? = null
    ): List<VideoItem> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext emptyList()

        val cacheKey = "search:${cleanQuery.lowercase()}:page:$page:limit:$limit"
        searchCache.get(cacheKey)?.let {
            Log.d(TAG, "SEXТB search: Serving from cache for '$cleanQuery'")
            return@withContext it
        }

        Log.i(TAG, "SEXТB search: Querying '$cleanQuery' (page $page)")
        val candidateSearchUrls = buildSearchCandidateUrls(cleanQuery, page)
        val aggregated = LinkedHashMap<String, VideoItem>()

        // 1. Native HTTP requests across candidate search URL formats
        for (searchUrl in candidateSearchUrls) {
            try {
                val req = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", SextbResolver.DEFAULT_UA)
                    .header("Referer", "$DEFAULT_BASE_URL/")
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val html = resp.body?.string() ?: ""
                        // Check if SEXTB redirected the search directly to a single video details page
                        val finalUrl = resp.request.url.toString().ifBlank { searchUrl }
                        val items = SextbParser.parseSearchResults(html, DEFAULT_BASE_URL)
                        if (items.isNotEmpty()) {
                            items.forEach { item ->
                                item.uploaderUrl?.let { registerPageUrl(item.id, it) }
                                if (!aggregated.containsKey(item.id)) {
                                    aggregated[item.id] = item
                                }
                            }
                        } else if (page == 1 && (html.contains("btn-player") || html.contains("window.__pt") || html.contains("video_player"))) {
                            val details = SextbParser.parseDetailsPage(html, finalUrl)
                            if (details.title.isNotBlank() && !SextbParser.isAdOrPromoCard(details.title, finalUrl)) {
                                registerPageUrl(details.id, finalUrl)
                                aggregated[details.id] = details.toVideoItem()
                            }
                        }
                    } else {
                        Log.w(TAG, "SEXТB search: HTTP error ${resp.code} for $searchUrl")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "SEXТB search: HTTP exception for $searchUrl: ${e.message}")
            }

            if (aggregated.isNotEmpty()) {
                val bounded = aggregated.values.take(limit)
                searchCache.put(cacheKey, bounded)
                Log.i(TAG, "SEXТB search: Native HTTP found ${bounded.size} results for '$cleanQuery' via $searchUrl")
                return@withContext bounded
            }
        }

        // 2. Direct page probe if page == 1 and query looks like a video slug or JAV code (e.g. "4sqc1n9ez" or "ddhz-007-rm")
        if (page == 1 && !cleanQuery.contains(" ") && cleanQuery.length in 4..48) {
            val slugCandidate = cleanQuery.lowercase().trim('/')
            if (!SextbParser.isNonVideoPath("$DEFAULT_BASE_URL/$slugCandidate")) {
                val directUrl = "$DEFAULT_BASE_URL/$slugCandidate"
                val fetched = SextbResolver.fetchHtmlWithFinalUrl(
                    directUrl,
                    mapOf("User-Agent" to SextbResolver.DEFAULT_UA, "Referer" to "$DEFAULT_BASE_URL/")
                )
                if (fetched != null && !isBlockedOrNotFoundHtml(fetched.second) &&
                    (fetched.second.contains("btn-player") || fetched.second.contains("window.__pt") || fetched.second.contains("video_player"))
                ) {
                    val details = SextbParser.parseDetailsPage(fetched.second, fetched.first)
                    if (details.title.isNotBlank() && !details.title.contains("404")) {
                        registerPageUrl(details.id, fetched.first)
                        registerPageUrl(slugCandidate, fetched.first)
                        val directItem = details.toVideoItem()
                        val list = listOf(directItem)
                        searchCache.put(cacheKey, list)
                        return@withContext list
                    }
                }
            }
        }

        // 3. Headless WebView catalog fallback only when Android context is provided
        if (context != null) {
            val primarySearchUrl = candidateSearchUrls.firstOrNull() ?: "$DEFAULT_BASE_URL/"
            try {
                val webItems = SextbWebViewFallback.scrapeCatalog(context, primarySearchUrl)
                if (webItems.isNotEmpty()) {
                    webItems.forEach { item ->
                        item.uploaderUrl?.let { registerPageUrl(item.id, it) }
                    }
                    val bounded = webItems.take(limit)
                    searchCache.put(cacheKey, bounded)
                    return@withContext bounded
                }
            } catch (e: Exception) {
                Log.w(TAG, "SEXТB search WebView fallback error: ${e.message}")
            }
        }

        Log.w(TAG, "SEXТB search: Search yielded no items (${SextbError.SEARCH_FAILED.code})")
        emptyList()
    }

    internal fun buildSearchCandidateUrls(rawQuery: String, page: Int = 1): List<String> {
        val cleanQuery = rawQuery.trim()
        if (cleanQuery.isBlank()) return emptyList()

        val urls = LinkedHashSet<String>()
        val hyphenNormalized = cleanQuery
            .replace(Regex("""[^\p{L}\p{N}\s\-]+"""), " ")
            .trim()
            .replace(Regex("""\s+"""), "-")
            .replace(Regex("""-+"""), "-")
        val slugEncoded = URLEncoder.encode(hyphenNormalized, "UTF-8")
        val spaceEncoded = URLEncoder.encode(cleanQuery.replace(Regex("""\s+"""), " "), "UTF-8").replace("+", "%20")

        if (page <= 1) {
            urls.add("$DEFAULT_BASE_URL/search/$slugEncoded")
            urls.add("$DEFAULT_BASE_URL/search/$slugEncoded/pg-1")
            if (spaceEncoded != slugEncoded) {
                urls.add("$DEFAULT_BASE_URL/search/$spaceEncoded")
            }
        } else {
            urls.add("$DEFAULT_BASE_URL/search/$slugEncoded/pg-$page")
            if (spaceEncoded != slugEncoded) {
                urls.add("$DEFAULT_BASE_URL/search/$spaceEncoded/pg-$page")
            }
        }

        // Check if query contains a JAV code (e.g. "DDHZ-007", "DDHZ 007", "ddhz007", "[LTX] DDHZ-007-RM")
        val javCode = com.example.metadata.JavIdParser.parse(cleanQuery)
        if (!javCode.isNullOrBlank()) {
            val javLower = javCode.lowercase()
            if (page <= 1) {
                urls.add("$DEFAULT_BASE_URL/search/$javLower")
            } else {
                urls.add("$DEFAULT_BASE_URL/search/$javLower/pg-$page")
            }
        }

        // If query looks like a 2-3 word actress/performer name, also try /actress/{slug}
        val words = cleanQuery.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size in 2..3 && words.all { w -> w.all { it.isLetter() } }) {
            val actressSlug = words.joinToString("-") { it.lowercase() }
            if (page <= 1) {
                urls.add("$DEFAULT_BASE_URL/actress/$actressSlug")
                // Also try reversed Japanese family/given name order (e.g. "Mio Ichijo" <-> "Ichijo Mio")
                if (words.size == 2) {
                    val reversedSlug = "${words[1].lowercase()}-${words[0].lowercase()}"
                    urls.add("$DEFAULT_BASE_URL/search/$reversedSlug")
                    urls.add("$DEFAULT_BASE_URL/actress/$reversedSlug")
                }
            } else {
                urls.add("$DEFAULT_BASE_URL/actress/$actressSlug/pg-$page")
            }
        }

        return urls.toList()
    }

    /**
     * Home / Popular catalog feed.
     */
    suspend fun getHome(
        limit: Int = 20,
        page: Int = 1,
        context: Context? = null
    ): List<VideoItem> = withContext(Dispatchers.IO) {
        val cacheKey = "home:page:$page:limit:$limit"
        searchCache.get(cacheKey)?.let { return@withContext it }

        val categoryPaths = buildList {
            if (page == 1) add("$DEFAULT_BASE_URL/")
            add("$DEFAULT_BASE_URL/uncensored/pg-$page")
            add("$DEFAULT_BASE_URL/censored/pg-$page")
        }

        // 1. Native HTTP request to category endpoints
        for (url in categoryPaths) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", SextbResolver.DEFAULT_UA)
                    .header("Referer", "$DEFAULT_BASE_URL/")
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val html = resp.body?.string() ?: ""
                        val items = SextbParser.parseSearchResults(html, DEFAULT_BASE_URL)
                        if (items.isNotEmpty()) {
                            items.forEach { item ->
                                item.uploaderUrl?.let { registerPageUrl(item.id, it) }
                            }
                            val bounded = items.take(limit)
                            searchCache.put(cacheKey, bounded)
                            Log.i(TAG, "SEXТB home: Loaded ${bounded.size} items from $url")
                            return@withContext bounded
                        }
                    }
                }
            } catch (e: Exception) {
                Log.v(TAG, "SEXТB home: Failed $url: ${e.message}")
            }
        }

        // 2. WebView fallback if native HTTP returned nothing
        if (context != null) {
            try {
                val fallbackUrl = categoryPaths.first()
                val webItems = SextbWebViewFallback.scrapeCatalog(context, fallbackUrl)
                if (webItems.isNotEmpty()) {
                    webItems.forEach { item ->
                        item.uploaderUrl?.let { registerPageUrl(item.id, it) }
                    }
                    val bounded = webItems.take(limit)
                    searchCache.put(cacheKey, bounded)
                    return@withContext bounded
                }
            } catch (e: Exception) {
                Log.w(TAG, "SEXТB home WebView fallback error: ${e.message}")
            }
        }

        Log.w(TAG, "SEXТB home: No videos found for page $page")
        emptyList()
    }

    /**
     * 2. loadDetails(url)
     */
    suspend fun loadDetails(urlOrId: String, context: Context? = null): SextbVideoDetails = withContext(Dispatchers.IO) {
        val pageUrl = normalizePageUrl(urlOrId)
        val cacheKey = "details:$pageUrl"

        detailsCache.get(cacheKey)?.let {
            Log.d(TAG, "SEXТB details: Serving from cache for $pageUrl")
            return@withContext it
        }

        Log.i(TAG, "SEXТB details: Fetching details for $pageUrl")

        val candidateUrls = getCandidateUrls(urlOrId).filter { it.contains("sextb") }

        for (targetUrl in candidateUrls.take(4)) {
            val fetched = SextbResolver.fetchHtmlWithFinalUrl(
                targetUrl,
                mapOf("User-Agent" to SextbResolver.DEFAULT_UA, "Referer" to "$DEFAULT_BASE_URL/")
            )
            if (fetched != null) {
                val finalUrl = fetched.first
                val html = fetched.second
                if (!isBlockedOrNotFoundHtml(html)) {
                    val details = SextbParser.parseDetailsPage(html, finalUrl)
                    val hasPlayerNodes = html.contains("btn-player") || html.contains("window.__pt") || html.contains("video_player")
                    if ((details.title.isNotBlank() && !details.title.contains("404")) || hasPlayerNodes) {
                        val validDetails = if (details.title.isBlank() || details.title.contains("404")) {
                            val cleanSlug = SextbParser.extractVideoIdFromUrl(finalUrl).replace("-", " ").capitalizeWords()
                            details.copy(title = cleanSlug.ifBlank { "SEXТB Video" })
                        } else {
                            details
                        }
                        registerPageUrl(urlOrId, finalUrl)
                        registerPageUrl(validDetails.id, finalUrl)
                        detailsCache.put(cacheKey, validDetails)
                        detailsCache.put("details:$finalUrl", validDetails)
                        return@withContext validDetails
                    }
                }
            }
        }

        val id = SextbParser.extractVideoIdFromUrl(pageUrl)
        val cleanTitle = id.replace("-", " ").replace("_", " ").capitalizeWords()
        SextbVideoDetails(
            id = id,
            pageUrl = pageUrl,
            title = cleanTitle.ifBlank { "SEXТB Video" }
        )
    }

    private fun isBlockedOrNotFoundHtml(html: String): Boolean {
        return html.contains("404 Page Not Found") ||
            html.contains("Page Not Found | SEXTB") ||
            html.contains("Access Restricted", ignoreCase = true) ||
            html.contains("<title>404", ignoreCase = true)
    }

    /**
     * 3. loadEpisodes(url)
     */
    suspend fun loadEpisodes(urlOrId: String, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        val details = loadDetails(urlOrId, context)
        details.episodes.map { it.toVideoItem(details.title) }
    }

    /**
     * 4. loadVideo(url) - Returns primary standardized VideoSource
     */
    suspend fun loadVideo(urlOrId: String, context: Context? = null): VideoSource = withContext(Dispatchers.IO) {
        val sources = resolveSource(urlOrId, context)
        sources.firstOrNull() ?: throw SextbException(
            SextbError.SOURCE_NOT_FOUND,
            "No playable stream could be found for $urlOrId"
        )
    }

    /**
     * 5. resolveSource(url) - Returns all available VideoSource variants (1080p, 720p, etc.)
     */
    suspend fun resolveSource(urlOrId: String, context: Context? = null): List<VideoSource> = withContext(Dispatchers.IO) {
        val candidateUrls = getCandidateUrls(urlOrId).filter { it.contains("sextb") }
        Log.i(TAG, "SEXТB resolver: Resolving media sources for $urlOrId (candidates: ${candidateUrls.size})")

        for (targetUrl in candidateUrls.take(3)) {
            val sources = SextbResolver.resolveVideoSources(targetUrl, context = context)
            if (sources.isNotEmpty()) {
                registerPageUrl(urlOrId, targetUrl)
                Log.i(TAG, "SEXТB resolver: Successfully resolved ${sources.size} stream variants from $targetUrl")
                return@withContext sources
            }
        }

        Log.w(TAG, "SEXТB resolver: Failed to resolve media sources (${SextbError.SOURCE_NOT_FOUND.code})")
        emptyList()
    }

    /**
     * 6. Standardized Butterfly StreamData for direct player integration.
     */
    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val pageUrl = normalizePageUrl(urlOrId)
        Log.i(TAG, "SEXТB extractor: getStreamData for $urlOrId -> $pageUrl")

        // Fetch HTML once so both details parsing and encrypted player token extraction share the same response
        val candidateUrls = getCandidateUrls(urlOrId).filter { it.contains("sextb") }
        var resolvedTargetUrl: String? = null
        var fetchedHtml: String? = null
        var details: SextbVideoDetails? = null

        for (targetUrl in candidateUrls.take(3)) {
            val fetched = SextbResolver.fetchHtmlWithFinalUrl(
                targetUrl,
                mapOf("User-Agent" to SextbResolver.DEFAULT_UA, "Referer" to "$DEFAULT_BASE_URL/")
            )
            if (fetched != null) {
                val finalUrl = fetched.first
                val html = fetched.second
                if (html.isNotBlank() && !isBlockedOrNotFoundHtml(html)) {
                    val parsed = SextbParser.parseDetailsPage(html, finalUrl)
                    val hasPlayerElements = html.contains("btn-player") || html.contains("window.__pt") || html.contains("video_player") || html.contains("<iframe")
                    if ((parsed.title.isNotBlank() && !parsed.title.contains("404", ignoreCase = true)) || hasPlayerElements) {
                        resolvedTargetUrl = finalUrl
                        fetchedHtml = html
                        details = parsed
                        registerPageUrl(urlOrId, finalUrl)
                        registerPageUrl(parsed.id, finalUrl)
                        detailsCache.put("details:$finalUrl", parsed)
                        detailsCache.put("details:$targetUrl", parsed)
                        break
                    }
                }
            }
        }

        val sources = if (resolvedTargetUrl != null && fetchedHtml != null) {
            SextbResolver.resolveVideoSources(resolvedTargetUrl, pageHtml = fetchedHtml, context = context)
        } else {
            resolveSource(urlOrId, context)
        }

        if (sources.isNotEmpty()) {
            val resolvedDetails = details ?: loadDetails(resolvedTargetUrl ?: urlOrId, context)
            val effectiveUrl = resolvedTargetUrl ?: resolvedDetails.pageUrl.ifBlank { pageUrl }
            val validDetails = if (resolvedDetails.title.contains("404", ignoreCase = true) ||
                resolvedDetails.title.isBlank() ||
                resolvedDetails.title.equals("Video", ignoreCase = true)
            ) {
                val cleanSlug = SextbParser.extractVideoIdFromUrl(effectiveUrl)
                    .replace("-", " ")
                    .capitalizeWords()
                resolvedDetails.copy(
                    pageUrl = effectiveUrl,
                    title = cleanSlug.ifBlank { "SEXТB Video" }
                )
            } else {
                resolvedDetails.copy(pageUrl = effectiveUrl)
            }
            registerPageUrl(urlOrId, effectiveUrl)
            registerPageUrl(validDetails.id, effectiveUrl)
            val streamData = validDetails.toStreamData(sources)
            Log.i(TAG, "SEXТB extractor: StreamData ready with ${streamData.availableStreamOptions.size} playback options.")
            return@withContext streamData
        }

        Log.w(TAG, "SEXТB extractor: No stream sources returned for $urlOrId")
        null
    }

    fun getCandidateUrls(urlOrId: String): List<String> {
        val trimmed = urlOrId.trim().removePrefix("sextb:").trim()
        val list = mutableListOf<String>()

        // 1. Direct URL if already absolute (try exact URL first, then without/with trailing slash)
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            list.add(trimmed)
            val withoutSlash = trimmed.removeSuffix("/")
            if (!list.contains(withoutSlash)) list.add(withoutSlash)
            val withSlash = "$withoutSlash/"
            if (!list.contains(withSlash)) list.add(withSlash)
            return list
        }

        // 2. Look up in knownPageUrlMap
        knownPageUrlMap[trimmed]?.let { list.add(it) }

        val cleanId = trimmed
            .removePrefix("/")
            .removePrefix("video/")
            .removePrefix("watch/")
            .removePrefix("uncensored/")
            .removePrefix("censored/")
            .removeSuffix("/")
        knownPageUrlMap[cleanId]?.let { if (!list.contains(it)) list.add(it) }

        // 3. Primary canonical paths on sextb.net (both without and with trailing slash)
        val candidates = listOf(
            "$DEFAULT_BASE_URL/$cleanId",
            "$DEFAULT_BASE_URL/$cleanId/",
            "$DEFAULT_BASE_URL/uncensored/$cleanId/",
            "$DEFAULT_BASE_URL/censored/$cleanId/",
            "$DEFAULT_BASE_URL/watch/$cleanId/",
            "$DEFAULT_BASE_URL/$cleanId.html",
            "$DEFAULT_BASE_URL/video/$cleanId/"
        )
        for (c in candidates) {
            if (!list.contains(c)) list.add(c)
        }

        return list
    }

    fun normalizePageUrl(urlOrId: String): String {
        val candidates = getCandidateUrls(urlOrId)
        return candidates.firstOrNull() ?: "$DEFAULT_BASE_URL/${urlOrId.trim().removePrefix("sextb:").trim()}"
    }

    private fun String.capitalizeWords(): String {
        return split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
    }
}
