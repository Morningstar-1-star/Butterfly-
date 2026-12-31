package com.example.subtitles.plugin.plugins

import android.util.Log
import com.example.subtitles.SubtitleFormat
import com.example.subtitles.SubtitleItem
import com.example.subtitles.SubtitleSearchQuery
import com.example.subtitles.SubtitleSourceType
import com.example.subtitles.plugin.SubtitlePlugin
import com.example.subtitles.plugin.SubtitlePluginInfo
import com.example.util.NetworkManager
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup

/**
 * SubtitleCat Subtitle Provider Plugin.
 * Searches and downloads multi-language subtitles from SubtitleCat.com with zero API keys.
 * Properly percent-encodes paths with spaces/Unicode (e.g. "/subs/1015/Code HD.ja-en.srt"),
 * extracts release codes cleanly without noise tokens, and prefers exact English tracks.
 */
class SubtitleCatPlugin(
    override val info: SubtitlePluginInfo = SubtitlePluginInfo(
        id = "subtitlecat",
        name = "SubtitleCat",
        description = "Public multi-language subtitle library with release-code & movie support (zero API key).",
        author = "SubtitleCat Community",
        version = "2.1.0",
        requiresApiKey = false,
        supportsFps = false,
        supportsHi = false,
        websiteUrl = "https://www.subtitlecat.com",
    ),
) : SubtitlePlugin {

    companion object {
        private const val TAG = "SubtitleCatPlugin"
        private const val BASE_URL = "https://www.subtitlecat.com"

        private val JAV_CODE_REGEX = Regex(
            """\b([A-Za-z]{2,6})\s*[-_]?\s*(\d{3,5})(?:\s*[-_]\s*(?:RM|UNCENSORED|U|C|CH|EN|SUB|FHD|HD|4K))?\b""",
            RegexOption.IGNORE_CASE,
        )
        private val FC2_CODE_REGEX = Regex(
            """\b(FC2)\s*[-_]?\s*(?:PPV)?\s*[-_]?\s*(\d{5,8})\b""",
            RegexOption.IGNORE_CASE,
        )

        private val IGNORED_PREFIXES = setOf(
            "HTTP", "HTTPS", "H264", "H265", "X264", "X265", "HEVC", "PART", "EPISODE", "YEAR",
            "SEASON", "EP", "NO", "IN", "OF", "BY", "ON", "TO", "AT", "AS", "OR", "ID", "AV",
            "RM", "VR", "AI", "WEB", "SUB", "VER", "VOL", "RAW", "STD", "MAX", "MIN", "PRO",
            "TOP", "NEW", "OLD", "DAY", "SEC", "MP", "HD", "FHD", "UHD", "COM", "NET", "ORG",
            "SEX", "SEXTB", "FAN", "FPS", "MB", "GB", "KB", "AGE", "CUP", "BTN", "SRC", "URL",
        )

        fun extractSearchCandidates(rawTitle: String, rawReleaseName: String? = null): List<String> {
            val combined = listOfNotNull(rawTitle.trim(), rawReleaseName?.trim())
                .filter { it.isNotBlank() }
                .joinToString(" ")
            if (combined.isBlank()) return emptyList()

            val candidates = LinkedHashSet<String>()

            FC2_CODE_REGEX.find(combined)?.let { match ->
                val digits = match.groupValues[2]
                candidates.add("FC2-PPV-$digits")
                candidates.add("FC2-$digits")
            }

            JAV_CODE_REGEX.findAll(combined).forEach { match ->
                val prefix = match.groupValues[1].uppercase()
                val number = match.groupValues[2]
                if (prefix !in IGNORED_PREFIXES) {
                    candidates.add("$prefix-$number")
                    candidates.add("$prefix$number")
                }
            }

            val cleanedTitle = rawTitle
                .replace(Regex("""\[[^\]]*]"""), " ")
                .replace(Regex("""\([^)]*\)"""), " ")
                .replace(Regex("""(?i)\b(reducing\s+mosaic|uncensored\s+leaked|uncensored|english\s+sub(?:titled|s)?|eng\s+sub|full\s+hd|1080p|720p|4k)\b"""), " ")
                .replace(Regex("""(?i)\b([A-Za-z]{2,6}-\d{3,5})-RM\b"""), "$1")
                .replace(Regex("""\s+"""), " ")
                .trim()

            if (cleanedTitle.isNotBlank()) {
                val words = cleanedTitle.split(" ").filter { it.isNotBlank() }
                if (words.size > 6) {
                    candidates.add(words.take(5).joinToString(" "))
                }
                candidates.add(cleanedTitle)
            }

            if (rawTitle.trim().length in 2..60) {
                candidates.add(rawTitle.trim())
            }

            return candidates.filter { it.length >= 2 }.take(4)
        }

        fun extractPrimaryJavCode(text: String): String? {
            if (text.isBlank()) return null
            FC2_CODE_REGEX.find(text)?.let { m ->
                return "FC2-PPV-${m.groupValues[2]}"
            }
            JAV_CODE_REGEX.findAll(text).forEach { m ->
                val prefix = m.groupValues[1].uppercase()
                val num = m.groupValues[2]
                if (prefix !in IGNORED_PREFIXES && !(prefix.length == 2 && num.length == 4 && (num.startsWith("19") || num.startsWith("20")))) {
                    return "$prefix-$num"
                }
            }
            return null
        }

        /** Safely percent-encodes spaces and non-ASCII characters in SubtitleCat paths without double-encoding existing %XX. */
        fun encodeUrlSafely(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return trimmed
            val encoded = buildString(trimmed.length + 16) {
                var i = 0
                while (i < trimmed.length) {
                    val ch = trimmed[i]
                    when {
                        ch == '%' && i + 2 < trimmed.length &&
                            trimmed[i + 1].isHexDigit() && trimmed[i + 2].isHexDigit() -> {
                            append(trimmed, i, i + 3)
                            i += 3
                            continue
                        }
                        ch == ' ' -> append("%20")
                        ch == '+' && trimmed.contains("/subs/") -> append("%2B")
                        ch.code > 127 || ch in "<>\"{}|\\^`" -> {
                            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                            for (b in bytes) {
                                append('%')
                                append("0123456789ABCDEF"[(b.toInt() ushr 4) and 0xF])
                                append("0123456789ABCDEF"[b.toInt() and 0xF])
                            }
                        }
                        else -> append(ch)
                    }
                    i++
                }
            }
            return encoded.toHttpUrlOrNull()?.toString() ?: encoded
        }

        private fun Char.isHexDigit(): Boolean =
            this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }

    private val okHttpClient: OkHttpClient by lazy {
        NetworkManager.scraperClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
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

        val firstResults = coroutineScope {
            candidates.take(2).map { term ->
                async { searchSingleTerm(term, targetLang, primaryJavCode, query) }
            }.flatMap { it.await() }
        }

        for (item in firstResults) {
            if (seenUrls.add(item.downloadUrl + "_" + item.languageCode)) {
                allItems.add(item)
            }
        }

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

        allItems.sortedWith(
            compareByDescending<SubtitleItem> { it.matchScore }
                .thenByDescending { it.languageCode.equals("en", ignoreCase = true) },
        )
    }

    private fun searchSingleTerm(
        searchTerm: String,
        targetLang: String,
        primaryJavCode: String?,
        query: SubtitleSearchQuery,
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
                val baseScore = (if (isExactJavMatch) 98 else 84) +
                    when {
                        releaseName.contains("HD", ignoreCase = true) -> 2
                        releaseName.contains("en", ignoreCase = true) -> 1
                        releaseName.startsWith("zh", ignoreCase = true) || releaseName.contains(".cn", ignoreCase = true) -> -2
                        else -> 0
                    }

                val langLabel = languageDisplayName(targetLang)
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
                        episode = query.episode,
                    ),
                )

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
                            episode = query.episode,
                        ),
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
            val pageUrl = encodeUrlSafely(item.downloadUrl)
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
            val candidateUrls = LinkedHashSet<String>()

            // 1. Exact target language link (e.g. a#download_en -> /subs/1388/CAWD-797%20jp-en.srt)
            doc.select("a#download_$langCode, a[id='download_$langCode'], a[href$='-$langCode.srt']").forEach { el ->
                val h = el.attr("href").trim()
                if (h.endsWith(".srt", ignoreCase = true)) candidateUrls.add(resolveAbsoluteUrl(h, pageUrl))
            }

            // 2. Explicit English link (SubtitleCat often hosts English in a different /subs/<id>/ folder!)
            doc.select("a#download_en, a[href$='-en.srt']").forEach { el ->
                val h = el.attr("href").trim()
                if (h.endsWith(".srt", ignoreCase = true)) candidateUrls.add(resolveAbsoluteUrl(h, pageUrl))
            }

            // 3. Constructed deterministic English SRT URLs
            if (pageUrl.endsWith(".html", ignoreCase = true)) {
                val baseNoExt = pageUrl.substringBeforeLast(".html")
                candidateUrls.add(encodeUrlSafely("$baseNoExt-$langCode.srt"))
                if (langCode != "en") candidateUrls.add(encodeUrlSafely("$baseNoExt-en.srt"))
            }

            // 4. Original/other SRT links only as last resort
            doc.select("a[href$='-orig.srt'], button[onclick*='-orig.srt'], a[onclick*='-orig.srt']").forEach { el ->
                val href = el.attr("href").trim()
                if (href.endsWith(".srt", ignoreCase = true)) {
                    candidateUrls.add(resolveAbsoluteUrl(href, pageUrl))
                } else {
                    val onclick = el.attr("onclick")
                    val fn = Regex("""'([^']+?\.srt)'""").find(onclick)?.groupValues?.getOrNull(1)
                    val dir = Regex("""'(/subs/[^']+?/)'""").find(onclick)?.groupValues?.getOrNull(1)
                    if (fn != null && dir != null) candidateUrls.add(resolveAbsoluteUrl("$dir$fn", pageUrl))
                }
            }
            if (pageUrl.endsWith(".html", ignoreCase = true)) {
                candidateUrls.add(encodeUrlSafely("${pageUrl.substringBeforeLast(".html")}-orig.srt"))
            }

            for (srtUrl in candidateUrls.take(5)) {
                val text = downloadDirectText(srtUrl)
                if (!text.isNullOrBlank() && isValidSubtitlePayload(text)) {
                    Log.i(TAG, "Loaded SubtitleCat SRT: $srtUrl (${text.length} chars)")
                    return@withContext text
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SubtitleCat fetch failed: ${e.message}")
        }
        null
    }

    private fun resolveAbsoluteUrl(href: String, basePageUrl: String = BASE_URL): String {
        val safeHref = encodeUrlSafely(href)
        return when {
            safeHref.startsWith("http://") || safeHref.startsWith("https://") -> safeHref
            safeHref.startsWith("//") -> "https:$safeHref"
            safeHref.startsWith("/") -> encodeUrlSafely("$BASE_URL$safeHref")
            else -> {
                runCatching { URI(encodeUrlSafely(basePageUrl)).resolve(safeHref).toString() }
                    .getOrElse { encodeUrlSafely("$BASE_URL/${safeHref.trimStart('/')}") }
            }
        }
    }

    private fun isValidSubtitlePayload(text: String): Boolean {
        val sample = text.removePrefix("\uFEFF").trimStart()
        if (sample.startsWith("<!DOCTYPE", ignoreCase = true) || sample.startsWith("<html", ignoreCase = true)) {
            return false
        }
        return sample.contains("-->") || sample.contains("WEBVTT", ignoreCase = true) || sample.contains("[Script Info]", ignoreCase = true)
    }

    private fun downloadDirectText(url: String): String? {
        return try {
            val safeUrl = encodeUrlSafely(url)
            val req = Request.Builder()
                .url(safeUrl)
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
                if (resp.isSuccessful) Result.success("Connected (${elapsed}ms)")
                else Result.failure(Exception("HTTP ${resp.code}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun languageDisplayName(code: String): String = when (code.lowercase()) {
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
