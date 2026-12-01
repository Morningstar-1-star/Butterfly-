package com.example.subtitles.plugin.plugins

import android.util.Log
import com.example.subtitles.SubtitleFormat
import com.example.subtitles.SubtitleItem
import com.example.subtitles.SubtitleSearchQuery
import com.example.subtitles.SubtitleSourceType
import com.example.subtitles.plugin.SubtitlePlugin
import com.example.subtitles.plugin.SubtitlePluginInfo
import com.example.util.NetworkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * SubtitleCat Subtitle Provider Plugin.
 * Scrapes and streams multi-language subtitles from SubtitleCat.com without requiring any API keys.
 * Supports JAV code extraction (e.g., DDHZ-007-RM -> DDHZ-007), direct SubtitleCat URL lookup,
 * and automatic fallback between translated (-en.srt, -<lang>.srt) and original (-orig.srt) tracks.
 */
class SubtitleCatPlugin(
    override val info: SubtitlePluginInfo = SubtitlePluginInfo(
        id = "subtitlecat",
        name = "SubtitleCat",
        description = "Public multi-language subtitle library with JAV & movie support (100+ languages, zero API key).",
        author = "SubtitleCat Community",
        version = "2.0.0",
        requiresApiKey = false,
        supportsFps = false,
        supportsHi = false,
        websiteUrl = "https://www.subtitlecat.com"
    )
) : SubtitlePlugin {

    companion object {
        private const val TAG = "SubtitleCatPlugin"
        private const val BASE_URL = "https://www.subtitlecat.com"

        // Matches JAV / DVD codes like DDHZ-007, DDHZ-007-RM, MFYD-211, NSFS-324, SONE-123, FC2-PPV-1234567, 1PONDO-010124_001
        private val JAV_CODE_REGEX = Regex(
            """\b([A-Za-z]{2,6})\s*[-_]?\s*(\d{3,5})(?:\s*[-_]\s*(?:RM|UNCENSORED|U|C|CH|EN|SUB|FHD|HD|4K))?\b""",
            RegexOption.IGNORE_CASE
        )
        private val FC2_CODE_REGEX = Regex(
            """\b(FC2)\s*[-_]?\s*(?:PPV)?\s*[-_]?\s*(\d{5,8})\b""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Extracts candidate search queries ordered from highest precision (canonical JAV DVD code)
         * to cleaned title queries so SubtitleCat finds exact matches for SEXTB / SupJav / movie titles.
         */
        fun extractSearchCandidates(rawTitle: String, rawReleaseName: String? = null): List<String> {
            val combined = listOfNotNull(rawTitle.trim(), rawReleaseName?.trim())
                .filter { it.isNotBlank() }
                .joinToString(" ")
            if (combined.isBlank()) return emptyList()

            val candidates = LinkedHashSet<String>()

            // 1. Check for FC2-PPV-XXXXXXX
            FC2_CODE_REGEX.find(combined)?.let { match ->
                val digits = match.groupValues[2]
                candidates.add("FC2-PPV-$digits")
                candidates.add("FC2-$digits")
            }

            // 2. Check for standard JAV code (e.g. DDHZ-007-RM -> DDHZ-007)
            JAV_CODE_REGEX.findAll(combined).forEach { match ->
                val prefix = match.groupValues[1].uppercase()
                val number = match.groupValues[2]
                // Filter out common non-JAV resolution/codec tokens
                if (prefix !in setOf("HTTP", "HTTPS", "H264", "H265", "X264", "X265", "HEVC", "PART", "EPISODE", "YEAR")) {
                    val canonicalCode = "$prefix-$number"
                    candidates.add(canonicalCode)
                    candidates.add("$prefix$number")
                }
            }

            // 3. Clean bracketed tags like [LTX] [Reducing Mosaic] [Uncensored] (1080p)
            val cleanedTitle = rawTitle
                .replace(Regex("""\[[^\]]*]"""), " ")
                .replace(Regex("""\([^)]*\)"""), " ")
                .replace(Regex("""(?i)\b(reducing\s+mosaic|uncensored\s+leaked|uncensored|english\s+sub(?:titled|s)?|eng\s+sub|full\s+hd|1080p|720p|4k)\b"""), " ")
                .replace(Regex("""(?i)\b([A-Za-z]{2,6}-\d{3,5})-RM\b"""), "$1")
                .replace(Regex("""\s+"""), " ")
                .trim()

            if (cleanedTitle.isNotBlank()) {
                // If cleaned title starts with a JAV code + long English description, also add the short prefix
                val words = cleanedTitle.split(" ").filter { it.isNotBlank() }
                if (words.size > 6) {
                    candidates.add(words.take(5).joinToString(" "))
                }
                candidates.add(cleanedTitle)
            }

            // 4. Raw title if short
            if (rawTitle.trim().length <= 60) {
                candidates.add(rawTitle.trim())
            }

            return candidates.filter { it.length >= 2 }.take(4)
        }

        fun extractPrimaryJavCode(text: String): String? {
            FC2_CODE_REGEX.find(text)?.let { m ->
                return "FC2-PPV-${m.groupValues[2]}"
            }
            JAV_CODE_REGEX.findAll(text).forEach { m ->
                val prefix = m.groupValues[1].uppercase()
                val num = m.groupValues[2]
                if (prefix !in setOf("HTTP", "HTTPS", "H264", "H265", "X264", "X265", "HEVC", "PART", "YEAR")) {
                    return "$prefix-$num"
                }
            }
            return null
        }
    }

    private val okHttpClient: OkHttpClient by lazy {
        NetworkManager.scraperClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    override suspend fun search(query: SubtitleSearchQuery): List<SubtitleItem> = withContext(Dispatchers.IO) {
        val candidates = extractSearchCandidates(query.title, query.releaseName)
        if (candidates.isEmpty()) return@withContext emptyList()

        val targetLang = (query.languageCode ?: "en").lowercase().trim().ifBlank { "en" }
        val primaryJavCode = extractPrimaryJavCode("${query.title} ${query.releaseName.orEmpty()}")

        val allItems = mutableListOf<SubtitleItem>()
        val seenUrls = HashSet<String>()

        // Run top 2 candidates concurrently first (e.g. "DDHZ-007" and "DDHZ007" or cleaned title)
        val firstBatch = candidates.take(2)
        val firstResults = coroutineScope {
            firstBatch.map { term ->
                async { searchSingleTerm(term, targetLang, primaryJavCode, query) }
            }.flatMap { it.await() }
        }

        for (item in firstResults) {
            if (seenUrls.add(item.downloadUrl + "_" + item.languageCode)) {
                allItems.add(item)
            }
        }

        // If nothing found on primary candidates, try remaining fallback candidates
        if (allItems.isEmpty() && candidates.size > 2) {
            for (term in candidates.drop(2)) {
                val more = searchSingleTerm(term, targetLang, primaryJavCode, query)
                for (item in more) {
                    if (seenUrls.add(item.downloadUrl + "_" + item.languageCode)) {
                        allItems.add(item)
                    }
                }
                if (allItems.isNotEmpty()) break
            }
        }

        allItems.sortedByDescending { it.matchScore }
    }

    private fun searchSingleTerm(
        searchTerm: String,
        targetLang: String,
        primaryJavCode: String?,
        query: SubtitleSearchQuery
    ): List<SubtitleItem> {
        val results = mutableListOf<SubtitleItem>()
        try {
            val encoded = URLEncoder.encode(searchTerm, "UTF-8")
            val searchUrl = "$BASE_URL/index.php?search=$encoded"

            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", NetworkManager.DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "$BASE_URL/")
                .build()

            val html = okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return emptyList()

            val doc = Jsoup.parse(html, BASE_URL)
            val rows = doc.select("table.sub-table tbody tr, table.table tbody tr, .sub-table tr")
                .ifEmpty { doc.select("tr:has(a[href*='subs/'])") }

            val normJav = primaryJavCode?.lowercase()?.replace("-", "")

            for (row in rows.take(20)) {
                val link = row.selectFirst("td a[href*='subs/'], a[href*='subs/'], td:first-child a") ?: continue
                val href = link.attr("href").trim()
                if (href.isBlank() || !href.contains("subs/", ignoreCase = true)) continue

                val releaseName = link.text().trim().ifBlank {
                    href.substringAfterLast("/").removeSuffix(".html")
                }
                if (releaseName.isBlank()) continue

                val pageUrl = resolveAbsoluteUrl(href)
                val subId = href.substringAfter("subs/").substringBefore(".html").replace("/", "_")

                val normRelease = releaseName.lowercase().replace("-", "").replace("_", "")
                val isExactJavMatch = !normJav.isNullOrBlank() && normRelease.contains(normJav)
                val baseScore = if (isExactJavMatch) 98 else 84

                val langLabel = languageDisplayName(targetLang)

                // Primary target language entry (e.g. English)
                results.add(
                    SubtitleItem(
                        id = "cat_${subId}_$targetLang",
                        providerId = id,
                        providerName = name,
                        title = if (isExactJavMatch && primaryJavCode != null) "[$primaryJavCode] $releaseName" else releaseName,
                        languageCode = targetLang,
                        languageName = langLabel,
                        format = SubtitleFormat.SRT,
                        downloadUrl = pageUrl,
                        matchScore = baseScore,
                        sourceType = SubtitleSourceType.EXTERNAL_PROVIDER,
                        releaseInfo = releaseName,
                        resolution = extractResolution(releaseName),
                        season = query.season,
                        episode = query.episode
                    )
                )

                // If user target language isn't English, also expose English option from SubtitleCat
                if (targetLang != "en") {
                    results.add(
                        SubtitleItem(
                            id = "cat_${subId}_en",
                            providerId = id,
                            providerName = name,
                            title = if (isExactJavMatch && primaryJavCode != null) "[$primaryJavCode] $releaseName" else releaseName,
                            languageCode = "en",
                            languageName = "English",
                            format = SubtitleFormat.SRT,
                            downloadUrl = pageUrl,
                            matchScore = baseScore - 4,
                            sourceType = SubtitleSourceType.EXTERNAL_PROVIDER,
                            releaseInfo = releaseName,
                            resolution = extractResolution(releaseName),
                            season = query.season,
                            episode = query.episode
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SubtitleCat searchSingleTerm '$searchTerm' failed: ${e.message}")
        }
        return results
    }

    override suspend fun fetchContent(item: SubtitleItem): String? = withContext(Dispatchers.IO) {
        try {
            val pageUrl = item.downloadUrl.trim()
            if (pageUrl.endsWith(".srt", ignoreCase = true) || pageUrl.endsWith(".vtt", ignoreCase = true)) {
                return@withContext downloadDirectText(pageUrl)
            }

            val req = Request.Builder()
                .url(pageUrl)
                .header("User-Agent", NetworkManager.DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Referer", "$BASE_URL/")
                .build()

            val html = okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return@withContext null

            val doc = Jsoup.parse(html, pageUrl)
            val langCode = item.languageCode.lowercase().trim().ifBlank { "en" }

            // Collect candidate direct .srt links in priority order:
            // 1. Target language (e.g. a#download_en or a[href$="-en.srt"])
            // 2. English link (a#download_en or a[href$="-en.srt"])
            // 3. Any direct .srt download link on the page (including -orig.srt)
            // 4. Constructed -en.srt and -orig.srt from the detail page path (/subs/123/Code.html -> /subs/123/Code-en.srt, /subs/123/Code-orig.srt)
            val candidateUrls = LinkedHashSet<String>()

            doc.select("a#download_$langCode, a[id*='download_$langCode'], a[href$='-$langCode.srt']").forEach { el ->
                val h = el.attr("href").trim()
                if (h.isNotBlank() && h.endsWith(".srt", ignoreCase = true)) {
                    candidateUrls.add(resolveAbsoluteUrl(h, pageUrl))
                }
            }

            doc.select("a#download_en, a[href$='-en.srt']").forEach { el ->
                val h = el.attr("href").trim()
                if (h.isNotBlank() && h.endsWith(".srt", ignoreCase = true)) {
                    candidateUrls.add(resolveAbsoluteUrl(h, pageUrl))
                }
            }

            doc.select("a[href$='.srt'], a[id^='download_']").forEach { el ->
                val h = el.attr("href").trim()
                if (h.isNotBlank() && h.endsWith(".srt", ignoreCase = true)) {
                    candidateUrls.add(resolveAbsoluteUrl(h, pageUrl))
                }
            }

            // Check onclick buttons for -orig.srt or translate_from_server
            doc.select("button[onclick*='.srt'], a[onclick*='.srt']").forEach { btn ->
                val onclick = btn.attr("onclick")
                val filenameMatch = Regex("""'([^']+?\.srt)'""").find(onclick)?.groupValues?.getOrNull(1)
                val folderMatch = Regex("""'(/subs/[^']+?/)'""").find(onclick)?.groupValues?.getOrNull(1)
                if (filenameMatch != null && folderMatch != null) {
                    candidateUrls.add(resolveAbsoluteUrl("$folderMatch$filenameMatch", pageUrl))
                }
            }

            // Construct deterministic SubtitleCat URL conventions from the detail page URL
            if (pageUrl.endsWith(".html", ignoreCase = true)) {
                val baseNoExt = pageUrl.substringBeforeLast(".html")
                candidateUrls.add("$baseNoExt-$langCode.srt")
                if (langCode != "en") {
                    candidateUrls.add("$baseNoExt-en.srt")
                }
                candidateUrls.add("$baseNoExt-orig.srt")
            }

            for (srtUrl in candidateUrls) {
                val text = downloadDirectText(srtUrl)
                if (!text.isNullOrBlank() && isValidSubtitlePayload(text)) {
                    Log.i(TAG, "Successfully downloaded SubtitleCat SRT from $srtUrl")
                    return@withContext text
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SubtitleCat fetch failed: ${e.message}")
        }
        null
    }

    private fun resolveAbsoluteUrl(href: String, basePageUrl: String = BASE_URL): String {
        val trimmed = href.trim()
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$BASE_URL$trimmed"
            else -> {
                try {
                    java.net.URI(basePageUrl).resolve(trimmed).toString()
                } catch (_: Exception) {
                    "$BASE_URL/${trimmed.trimStart('/')}"
                }
            }
        }
    }

    private fun isValidSubtitlePayload(text: String): Boolean {
        val sample = text.trimStart()
        if (sample.startsWith("<!DOCTYPE", ignoreCase = true) || sample.startsWith("<html", ignoreCase = true)) {
            return false
        }
        return sample.contains("-->") || sample.contains("WEBVTT", ignoreCase = true) || sample.contains("[Script Info]", ignoreCase = true)
    }

    private fun downloadDirectText(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", NetworkManager.DEFAULT_USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .build()

            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "SubtitleCat downloadDirectText failed for $url: ${e.message}")
            null
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val req = Request.Builder()
                .url(BASE_URL)
                .header("User-Agent", NetworkManager.DEFAULT_USER_AGENT)
                .build()

            okHttpClient.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                if (resp.isSuccessful) {
                    Result.success("Connected (${elapsed}ms)")
                } else {
                    Result.failure(Exception("HTTP ${resp.code}"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun languageDisplayName(code: String): String {
        return when (code.lowercase()) {
            "en" -> "English"
            "hi" -> "Hindi"
            "ja" -> "Japanese"
            "zh" -> "Chinese"
            "ko" -> "Korean"
            "es" -> "Spanish"
            "fr" -> "French"
            "de" -> "German"
            "ru" -> "Russian"
            "pt" -> "Portuguese"
            "ar" -> "Arabic"
            "id" -> "Indonesian"
            "th" -> "Thai"
            "vi" -> "Vietnamese"
            else -> code.uppercase()
        }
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
}
