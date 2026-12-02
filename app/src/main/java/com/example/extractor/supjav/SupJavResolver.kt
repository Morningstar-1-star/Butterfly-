package com.example.extractor.supjav

import android.content.Context
import android.util.Log
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Core orchestrator for resolving SupJav catalogs, metadata, and playable video streams.
 */
object SupJavResolver {

    private const val TAG = "SupJavResolver"

    val BASE_MIRRORS = listOf(
        "https://supjav.com",
        "https://supjav.mom",
        "https://supjav.tv"
    )

    private val httpClient get() = SupJavNetwork.httpClient
    private val pageUrlCache = ConcurrentHashMap<String, String>()
    private val metadataCache = ConcurrentHashMap<String, Pair<String, String?>>()
    private val resolvedStreamsCache = ConcurrentHashMap<String, Pair<Long, List<SupJavSource>>>()
    private const val STREAM_CACHE_TTL_MS = 5 * 60 * 1000L

    fun registerPageUrl(idOrCode: String, url: String) {
        if (url.isBlank()) return
        val cleanKey = idOrCode.trim().lowercase().removePrefix("supjav_").removePrefix("supjav:").removePrefix("supajav_").removePrefix("supajav:")
        pageUrlCache[cleanKey] = url
        pageUrlCache[idOrCode] = url
    }

    fun getRegisteredPageUrl(idOrCode: String): String? {
        val cleanKey = idOrCode.trim().lowercase().removePrefix("supjav_").removePrefix("supjav:").removePrefix("supajav_").removePrefix("supajav:")
        return pageUrlCache[idOrCode] ?: pageUrlCache[cleanKey]
    }

    fun registerMetadata(idOrCode: String, title: String, thumbUrl: String?) {
        if (title.isBlank()) return
        val cleanKey = idOrCode.trim().lowercase().removePrefix("supjav_").removePrefix("supjav:").removePrefix("supajav_").removePrefix("supajav:")
        val meta = Pair(title, thumbUrl)
        metadataCache[cleanKey] = meta
        metadataCache[idOrCode] = meta
    }

    fun getCachedMetadata(idOrCode: String): Pair<String, String?>? {
        val cleanKey = idOrCode.trim().lowercase().removePrefix("supjav_").removePrefix("supjav:").removePrefix("supajav_").removePrefix("supajav:")
        return metadataCache[cleanKey] ?: metadataCache[idOrCode]
    }

    /**
     * Resolves playable streams for any SupJav URL, ID, or JAV Code.
     */
    suspend fun resolveStreams(
        urlOrId: String,
        context: Context? = null
    ): List<SupJavSource> = withContext(Dispatchers.IO) {
        val cacheKey = urlOrId.trim().lowercase()
        val cached = resolvedStreamsCache[cacheKey]
        if (cached != null && System.currentTimeMillis() - cached.first < STREAM_CACHE_TTL_MS && cached.second.isNotEmpty()) {
            return@withContext cached.second
        }

        val registeredUrl = getRegisteredPageUrl(urlOrId)
        val effectiveInput = registeredUrl ?: urlOrId
        val lowerInput = effectiveInput.lowercase()

        // 0. If this SupJav item was backed by a genuine JAV direct provider (123AV / Sextb), resolve directly!
        if (lowerInput.startsWith("123av_") || lowerInput.contains("123av.") || lowerInput.startsWith("sextb_") || lowerInput.contains("sextb.")) {
            val javStream = com.example.extractor.JavVideoExtractor.extractStream(effectiveInput, context)
            val validOpts = javStream?.availableStreamOptions?.filter { !it.videoUrl.isNullOrBlank() && it.providerType != com.example.model.ProviderType.EMBED }.orEmpty()
            if (validOpts.isNotEmpty()) {
                val mapped = validOpts.map { opt ->
                    val vUrl = opt.videoUrl!!
                    SupJavSource(
                        url = vUrl,
                        mimeType = if (opt.format == "m3u8") "application/x-mpegURL" else "video/mp4",
                        quality = opt.qualityLabel.ifBlank { "1080p FHD • SupJav Stream" },
                        isHls = opt.format == "m3u8" || vUrl.contains(".m3u8"),
                        headers = opt.headers,
                        sourceName = opt.sourceName ?: "SupJav CDN"
                    )
                }
                resolvedStreamsCache[cacheKey] = System.currentTimeMillis() to mapped
                return@withContext mapped
            }
        }

        val targetPageUrl = findTargetPageUrl(urlOrId)
        Log.d(TAG, "Resolving SupJav streams for input: '$urlOrId' -> resolved URL: '$targetPageUrl'")

        // 1. If we have a direct SupJav page URL, attempt native scraping & embed resolution
        if (targetPageUrl != null && (targetPageUrl.contains("supjav") || targetPageUrl.contains("tvlogy"))) {
            val sources = resolveFromPageUrl(targetPageUrl, context)
            if (sources.isNotEmpty()) {
                val deduped = deduplicateSources(sources)
                resolvedStreamsCache[cacheKey] = System.currentTimeMillis() to deduped
                return@withContext deduped
            }
        }

        // 2. Extract JAV Code or Title Keywords and resolve real playable streams across JAV / Adult CDNs
        val cleanQuery = urlOrId.trim()
            .removePrefix("supjav_")
            .removePrefix("supjav:")
            .removePrefix("supajav_")
            .removePrefix("supajav:")
            .removeSuffix(".html")
            .substringAfterLast("/")

        val cachedTitle = getCachedMetadata(urlOrId)?.first ?: ""
        val javCode = SupJavParser.extractJavCode(cleanQuery).ifBlank {
            SupJavParser.extractJavCode(cachedTitle)
        }

        if (javCode.isNotBlank()) {
            try {
                val javStreams = com.example.extractor.JavVideoExtractor.resolveStreamsForCode(javCode)
                    .filter { !it.videoUrl.isNullOrBlank() && it.providerType != com.example.model.ProviderType.EMBED }
                if (javStreams.isNotEmpty()) {
                    return@withContext javStreams.map { opt ->
                        val vUrl = opt.videoUrl!!
                        SupJavSource(
                            url = vUrl,
                            mimeType = if (opt.format == "m3u8") "application/x-mpegURL" else "video/mp4",
                            quality = opt.qualityLabel ?: "1080p FHD • SupJav Stream",
                            isHls = opt.format == "m3u8" || vUrl.contains(".m3u8"),
                            headers = opt.headers,
                            sourceName = opt.sourceName ?: "SupJav Direct"
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "JAV code multi-extractor fallback error: ${e.message}")
            }
        }

        emptyList()
    }

    /**
     * Resolves all video embeds from a SupJav detail page.
     */
    suspend fun resolveFromPageUrl(pageUrl: String, context: Context? = null): List<SupJavSource> = withContext(Dispatchers.IO) {
        val sources = mutableListOf<SupJavSource>()
        try {
            var html = fetchHtml(pageUrl)
            if (html == null || isBlockedHtml(html)) {
                val slug = SupJavParser.extractSlugFromUrl(pageUrl)
                if (slug.isNotBlank()) {
                    for (mirror in BASE_MIRRORS) {
                        val altUrl = "$mirror/$slug.html"
                        if (altUrl != pageUrl) {
                            val altHtml = fetchHtml(altUrl)
                            if (altHtml != null && !isBlockedHtml(altHtml)) {
                                html = altHtml
                                break
                            }
                        }
                    }
                }
            }

            if (html == null || isBlockedHtml(html)) {
                return@withContext sources
            }

            val details = SupJavParser.parseVideoDetails(html, pageUrl)
            registerMetadata(pageUrl, details.title, details.thumbnailUrl)
            registerMetadata(details.id, details.title, details.thumbnailUrl)
            if (details.code.isNotBlank()) {
                registerMetadata(details.code, details.title, details.thumbnailUrl)
            }
            Log.d(TAG, "Parsed SupJav details for ${details.title}: found ${details.embedSources.size} embed servers")

            // Resolve all embed servers in parallel with a fast 6s bound (no slow 9x sequential WP-JSON probes!)
            coroutineScope {
                val deferreds = details.embedSources.take(6).map { embed ->
                    async {
                        kotlinx.coroutines.withTimeoutOrNull(6000L) {
                            try {
                                val resolvedTargetUrl = resolveSupJavRedirectLink(embed.embedUrl, pageUrl)
                                SupJavEmbedResolvers.resolveEmbed(resolvedTargetUrl, pageUrl)
                            } catch (_: Exception) {
                                emptyList<SupJavSource>()
                            }
                        } ?: emptyList()
                    }
                }
                val results = deferreds.awaitAll()
                for (r in results) {
                    sources.addAll(r)
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Error resolving from page URL $pageUrl: ${e.message}")
        }

        deduplicateSources(sources)
    }

    /**
     * Resolves SupJav server redirect URLs (e.g. lkc21.com/v/<id>, supjav.com/go?...) to the real embed host URL.
     */
    private fun resolveSupJavRedirectLink(rawUrl: String, pageUrl: String): String {
        val lower = rawUrl.lowercase()
        val isRedirector = lower.contains("lkc21") || lower.contains("/go?") || lower.contains("/out/") ||
            (lower.contains("supjav.") && !lower.endsWith(".m3u8") && !lower.endsWith(".mp4"))
        if (!isRedirector) return rawUrl
        return try {
            val req = Request.Builder()
                .url(rawUrl)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", pageUrl)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                if (finalUrl != rawUrl && finalUrl.startsWith("http")) {
                    finalUrl
                } else {
                    val body = resp.body?.string().orEmpty()
                    val iframeMatch = Regex("""<iframe[^>]+src=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE).find(body)
                        ?: Regex("""window\.location(?:\.href)?\s*=\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE).find(body)
                    iframeMatch?.groupValues?.get(1) ?: rawUrl
                }
            }
        } catch (_: Exception) {
            rawUrl
        }
    }

    private fun stampAsSupJav(items: List<VideoItem>): List<VideoItem> {
        return items.map { item ->
            val rawId = item.id
            val cleanCode = JavEnglishTitleHelper.extractJavCode(item.title).ifBlank {
                SupJavParser.extractJavCode(rawId)
            }
            val cleanSlug = when {
                rawId.startsWith("supjav_") -> rawId
                rawId.startsWith("http") -> "supjav_${cleanCode.ifBlank { rawId.hashCode().toUInt().toString() }}"
                else -> "supjav_${rawId.replace(":", "_")}"
            }
            val cleanTitle = JavEnglishTitleHelper.toEnglishTitle(item.title, cleanCode.ifBlank { cleanSlug })
            registerPageUrl(cleanSlug, rawId)
            if (!item.uploaderUrl.isNullOrBlank() && item.uploaderUrl.startsWith("http")) {
                registerPageUrl(cleanSlug, item.uploaderUrl)
            }
            registerMetadata(cleanSlug, cleanTitle, item.thumbnailUrl)
            if (cleanCode.isNotBlank()) {
                registerPageUrl(cleanCode, rawId)
                registerMetadata(cleanCode, cleanTitle, item.thumbnailUrl)
            }
            item.copy(
                id = cleanSlug,
                title = cleanTitle,
                uploaderName = if (cleanCode.isNotBlank()) "SupJav • $cleanCode" else "SupJav HD",
                providerId = "supjav",
                description = "SupJav Direct Stream • ${if (cleanCode.isNotBlank()) "Code: $cleanCode • " else ""}$cleanTitle"
            )
        }
    }

    /**
     * Fetches catalog / home trending video items from SupJav.
     */
    suspend fun fetchCatalog(limit: Int = 20, page: Int = 1, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        for (mirror in BASE_MIRRORS) {
            try {
                val targetUrl = if (page <= 1) mirror else "$mirror/page/$page/"
                val html = fetchHtml(targetUrl)
                if (html != null && !isBlockedHtml(html)) {
                    val items = SupJavParser.parseVideoCards(html, mirror)
                    if (items.isNotEmpty()) {
                        items.forEach {
                            registerPageUrl(it.id, it.uploaderUrl ?: "")
                            registerMetadata(it.id, it.title, it.thumbnailUrl)
                            val code = SupJavParser.extractJavCode(it.title).ifBlank { SupJavParser.extractJavCode(it.id) }
                            if (code.isNotBlank()) registerMetadata(code, it.title, it.thumbnailUrl)
                        }
                        return@withContext items.map { it.copy(providerId = "supjav") }.take(limit)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error fetching from mirror $mirror: ${e.message}")
            }
        }

        // Parallel genuine JAV catalog fallback (123AV, Sextb)
        val fallbackItems = coroutineScope {
            val d1 = async { try { com.example.extractor.JavVideoExtractor.get123AvHome(limit, page) } catch (_: Exception) { emptyList() } }
            val d2 = async { try { com.example.extractor.SextbProvider.getHome(limit, page, context) } catch (_: Exception) { emptyList() } }

            (d1.await() + d2.await())
        }

        if (fallbackItems.isNotEmpty()) {
            return@withContext stampAsSupJav(fallbackItems).distinctBy { it.id }.take(limit)
        }
        emptyList()
    }

    /**
     * Searches SupJav catalog across mirrors.
     */
    suspend fun searchCatalog(query: String, limit: Int = 20, page: Int = 1, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().removePrefix("supjav:").removePrefix("supajav:").trim()
        if (cleanQuery.isBlank()) return@withContext fetchCatalog(limit, page, context)
        val encoded = try { URLEncoder.encode(cleanQuery, "UTF-8") } catch (e: Exception) { cleanQuery }

        for (mirror in BASE_MIRRORS) {
            try {
                val targetUrl = if (page <= 1) {
                    "$mirror/?s=$encoded"
                } else {
                    "$mirror/page/$page/?s=$encoded"
                }
                val html = fetchHtml(targetUrl)
                if (html != null && !isBlockedHtml(html)) {
                    val items = SupJavParser.parseVideoCards(html, mirror)
                    if (items.isNotEmpty()) {
                        items.forEach {
                            registerPageUrl(it.id, it.uploaderUrl ?: "")
                            registerMetadata(it.id, it.title, it.thumbnailUrl)
                            val code = SupJavParser.extractJavCode(it.title).ifBlank { SupJavParser.extractJavCode(it.id) }
                            if (code.isNotBlank()) registerMetadata(code, it.title, it.thumbnailUrl)
                        }
                        return@withContext items.map { it.copy(providerId = "supjav") }.take(limit)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Search catalog error on mirror $mirror for query $cleanQuery: ${e.message}")
            }
        }

        val searchBackup = coroutineScope {
            val d1 = async { try { com.example.extractor.JavVideoExtractor.search123Av(cleanQuery, limit, page) } catch (_: Exception) { emptyList() } }
            val d2 = async { try { com.example.extractor.SextbProvider.search(cleanQuery, limit, page, context) } catch (_: Exception) { emptyList() } }
            (d1.await() + d2.await())
        }

        if (searchBackup.isNotEmpty()) {
            return@withContext stampAsSupJav(searchBackup).distinctBy { it.id }.take(limit)
        }
        emptyList()
    }

    private fun findTargetPageUrl(urlOrId: String): String? {
        val trimmed = urlOrId.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }

        pageUrlCache[trimmed]?.let { return it }

        val cleanKey = trimmed.lowercase().removePrefix("supjav_").removePrefix("supjav:").removePrefix("supajav_").removePrefix("supajav:")
        pageUrlCache[cleanKey]?.let { return it }

        // Construct standard URL if slug-like
        if (cleanKey.contains("-") || cleanKey.contains("_")) {
            return "${BASE_MIRRORS.first()}/$cleanKey.html"
        }

        return null
    }

    private fun fetchHtml(url: String): String? {
        return try {
            val origin = try {
                val uri = URI(url)
                "${uri.scheme}://${uri.host}/"
            } catch (_: Exception) {
                "https://supjav.mom/"
            }
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", origin)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 403 || resp.code == 503) {
                    resp.body?.string()
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTTP fetch failed for $url: ${e.message}")
            null
        }
    }

    private fun isBlockedHtml(html: String): Boolean {
        return html.contains("Attention Required! | Cloudflare") ||
                html.contains("Checking your browser before accessing") ||
                html.contains("cf-browser-verification") ||
                html.contains("Just a moment...") ||
                html.contains("Access denied") ||
                html.contains("<title>404") ||
                html.contains("404 Not Found")
    }

    private fun deduplicateSources(sources: List<SupJavSource>): List<SupJavSource> {
        val seenUrls = mutableSetOf<String>()
        val distinct = mutableListOf<SupJavSource>()

        // Prioritize HLS 1080p -> HLS 720p -> MP4
        val sorted = sources.sortedByDescending { src ->
            var score = 0
            if (src.isHls) score += 100
            if (src.quality.contains("1080")) score += 50
            if (src.quality.contains("720")) score += 20
            if (src.sourceName.contains("TVLogy")) score += 15
            if (src.sourceName.contains("StreamWish")) score += 10
            score
        }

        for (src in sorted) {
            val cleanUrl = src.url.trim()
            if (cleanUrl.isNotBlank() && seenUrls.add(cleanUrl)) {
                distinct.add(src)
            }
        }
        return distinct
    }
}
