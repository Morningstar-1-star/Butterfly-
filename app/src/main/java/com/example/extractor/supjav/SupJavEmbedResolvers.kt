package com.example.extractor.supjav

import android.util.Base64
import android.util.Log
import com.example.extractor.sextb.StreamTapeExtractor
import com.example.util.JsUnpacker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.util.regex.Pattern

/**
 * High-performance native embed resolvers for video hosts used by SupJav:
 * - TVLogy / SupPlayer
 * - StreamWish / WishEmbed / AWish / DWish
 * - VOE
 * - DoodStream / DS2Play
 * - StreamTape
 * - Fembed / Fasting / Filelions / Mixdrop
 */
object SupJavEmbedResolvers {

    private const val TAG = "SupJavEmbedResolvers"
    private val httpClient get() = SupJavNetwork.httpClient

    private val M3U8_REGEX = Pattern.compile("""((?:https?://|/stream/)[^\s"'<>\\]+(?:\.m3u8|playlist\.txt|/index\.txt|/master\.txt)(?:[^\s"'<>\\]*)?)""", Pattern.CASE_INSENSITIVE)
    private val MP4_REGEX = Pattern.compile("""https?://[^\s"'<>\\]+\.mp4(?:[^\s"'<>\\]*)?""", Pattern.CASE_INSENSITIVE)
    private val SOURCES_FILE_REGEX = Pattern.compile("""["']?(?:file|source|src)["']?\s*[:=]\s*["']([^"']+)["']""", Pattern.CASE_INSENSITIVE)
    private val HLS_KEY_REGEX = Pattern.compile("""["']?(hls4|hls2|hls3|hls)["']?\s*[:=]\s*["']([^"']+)["']""", Pattern.CASE_INSENSITIVE)
    private val PREVIEW_PATH_REGEX = Regex("""(?:^|[/._-])(?:trailer|preview|sample|teaser|thumb|thumbnail|sprite|storyboard|poster)(?:$|[/._-])""", RegexOption.IGNORE_CASE)
    private val NON_MEDIA_EXT_REGEX = Regex("""\.(?:jpe?g|png|webp|gif|svg|ico|css|js|vtt|srt|ass)(?:$|[?#])""", RegexOption.IGNORE_CASE)

    /**
     * Resolves a video embed URL or server link into playable SupJavSource instances.
     */
    suspend fun resolveEmbed(embedUrl: String, parentPageUrl: String): List<SupJavSource> = withContext(Dispatchers.IO) {
        val lower = embedUrl.lowercase()
        val sources = mutableListOf<SupJavSource>()

        try {
            when {
                // Direct stream URLs (including playlist.txt / index.txt) must not be fetched as HTML pages.
                looksLikeDirectMediaUrl(lower) -> {
                    val isHls = isHlsLikeUrl(lower)
                    sources.add(
                        SupJavSource(
                            url = embedUrl,
                            mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                            quality = "Auto",
                            isHls = isHls,
                            headers = mapOf(
                                "User-Agent" to SupJavNetwork.DEFAULT_USER_AGENT,
                                "Referer" to parentPageUrl
                            ),
                            sourceName = if (isHls) "Direct HLS" else "Direct MP4"
                        )
                    )
                }

                // 1. TVLogy / SupPlayer
                lower.contains("tvlogy") || lower.contains("play.supjav") -> {
                    sources.addAll(resolveTvlogy(embedUrl, parentPageUrl))
                }

                // 2. VidHide / StreamHG / FileLions family (including audinifer used by Sextb SW buttons).
                lower.contains("audinifer.com") || lower.contains("vidhide") || lower.contains("streamhg") ||
                        lower.contains("hglink") || lower.contains("hgcloud") || lower.contains("ryderjet") ||
                        lower.contains("playmogo") || lower.contains("filelions") || lower.contains("smoothpre") ||
                        lower.contains("dhtpre") || lower.contains("peytonepre") || lower.contains("earnvids") ||
                        lower.contains("minochinos") || lower.contains("cybervynx") || lower.contains("movearnpre") -> {
                    sources.addAll(resolveVidHideFamily(embedUrl, parentPageUrl))
                }

                // 3. StreamWish-compatible hosts, including Flaswish.
                lower.contains("streamwish") || lower.contains("wishembed") || lower.contains("awish") ||
                        lower.contains("dwish") || lower.contains("embedwish") || lower.contains("strwish") ||
                        lower.contains("flaswish") || lower.contains("cdnwish") || lower.contains("sfastwish") ||
                        lower.contains("hlswish") || lower.contains("playerwish") || lower.contains("streamhls") ||
                        lower.contains("wishfast") || lower.contains("obeywish") || lower.contains("jodwish") ||
                        lower.contains("swhoi") || lower.contains("asnwish") || lower.contains("nekowish") ||
                        lower.contains("mwish") || lower.contains("swdyu") || lower.contains("multimovies") -> {
                    sources.addAll(resolveStreamwish(embedUrl, parentPageUrl, if (lower.contains("flaswish")) "Flaswish" else "StreamWish"))
                }

                // 4. VOE
                lower.contains("voe.sx") || lower.contains("voe-unblock") || lower.contains("audaciousdefaulthouse") -> {
                    sources.addAll(resolveVoe(embedUrl, parentPageUrl))
                }

                // 4. DoodStream / DS2Play
                lower.contains("dood") || lower.contains("ds2play") || lower.contains("d000d") || lower.contains("d0000d") -> {
                    sources.addAll(resolveDoodStream(embedUrl, parentPageUrl))
                }

                // 5. StreamTape
                StreamTapeExtractor.canHandle(embedUrl) -> {
                    val stSources = StreamTapeExtractor.extractStream(embedUrl, parentPageUrl, SupJavNetwork.DEFAULT_USER_AGENT)
                    for (st in stSources) {
                        sources.add(
                            SupJavSource(
                                url = st.url,
                                mimeType = st.mimeType,
                                quality = st.quality,
                                isHls = st.isHls,
                                headers = st.headers,
                                sourceName = "SupJav (StreamTape)"
                            )
                        )
                    }
                }

                // 7. Generic HTML Scraper for other video hosts (Fembed, Fasting, Filelions, Mixdrop, etc.)
                else -> {
                    sources.addAll(resolveGenericHost(embedUrl, parentPageUrl))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error resolving embed $embedUrl: ${e.message}")
        }

        sources
    }

    // ----------------------------------------------------
    // TVLogy Extractor
    // ----------------------------------------------------
    private suspend fun resolveTvlogy(embedUrl: String, parentPageUrl: String): List<SupJavSource> = withContext(Dispatchers.IO) {
        val sources = mutableListOf<SupJavSource>()
        try {
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", parentPageUrl)
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return@withContext emptyList()
            var processed = html
            if (JsUnpacker.isPacked(html)) {
                processed = JsUnpacker.unpack(html)
            }
            processed = processed.replace("\\/", "/")

            val host = extractHost(embedUrl)
            val headers = mapOf(
                "User-Agent" to SupJavNetwork.DEFAULT_USER_AGENT,
                "Referer" to "https://$host/",
                "Origin" to "https://$host"
            )

            // 1. Check sources:[{file:"..."}] or file:"..."
            val fileMatcher = SOURCES_FILE_REGEX.matcher(processed)
            while (fileMatcher.find()) {
                val streamUrl = fileMatcher.group(1)
                val isHls = streamUrl.contains(".m3u8")
                sources.add(
                    SupJavSource(
                        url = streamUrl,
                        mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                        quality = "Auto",
                        isHls = isHls,
                        headers = headers,
                        sourceName = "TVLogy (SupJav Server)"
                    )
                )
            }

            // 2. Match m3u8 regex
            if (sources.isEmpty()) {
                val m3u8Matcher = M3U8_REGEX.matcher(processed)
                while (m3u8Matcher.find()) {
                    val streamUrl = m3u8Matcher.group()
                    sources.add(
                        SupJavSource(
                            url = streamUrl,
                            mimeType = "application/x-mpegURL",
                            quality = "Auto",
                            isHls = true,
                            headers = headers,
                            sourceName = "TVLogy (SupJav Master HLS)"
                        )
                    )
                }
            }

            // Fallback match MP4
            if (sources.isEmpty()) {
                val mp4Matcher = MP4_REGEX.matcher(processed)
                while (mp4Matcher.find()) {
                    val streamUrl = mp4Matcher.group()
                    sources.add(
                        SupJavSource(
                            url = streamUrl,
                            mimeType = "video/mp4",
                            quality = "Auto",
                            isHls = false,
                            headers = headers,
                            sourceName = "TVLogy (SupJav MP4)"
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "TVLogy resolution error for $embedUrl: ${e.message}")
        }
        sources
    }

    private fun normalizeVidHideEmbedUrl(rawUrl: String): String = runCatching {
        val uri = java.net.URI(rawUrl)
        val scheme = uri.scheme ?: return@runCatching rawUrl
        val authority = uri.rawAuthority ?: return@runCatching rawUrl
        val path = uri.rawPath ?: return@runCatching rawUrl
        val normalizedPath = when {
            path.contains("/download/") -> path.replaceFirst("/download/", "/v/")
            path.contains("/file/") -> path.replaceFirst("/file/", "/v/")
            path.contains("/d/") -> path.replaceFirst("/d/", "/v/")
            path.contains("/f/") -> path.replaceFirst("/f/", "/v/")
            else -> path
        }
        if (normalizedPath == path) rawUrl
        else buildString {
            append(scheme).append("://").append(authority).append(normalizedPath)
            uri.rawQuery?.let { append("?").append(it) }
            uri.rawFragment?.let { append("#").append(it) }
        }
    }.getOrDefault(rawUrl)

    private suspend fun resolveVidHideFamily(embedUrl: String, parentPageUrl: String): List<SupJavSource> {
        val normalized = normalizeVidHideEmbedUrl(embedUrl)
        return resolveStreamwish(normalized, parentPageUrl, "VidHide/StreamHG")
    }

    internal fun looksLikeDirectMediaUrl(url: String): Boolean {
        val clean = url.lowercase().substringBefore('?').substringBefore('#')
        return clean.endsWith(".m3u8") || clean.endsWith(".mp4") || clean.endsWith(".mpd") ||
            clean.endsWith("/playlist.txt") || clean.endsWith("playlist.txt") ||
            clean.endsWith("/index.txt") || clean.endsWith("/master.txt")
    }

    internal fun isHlsLikeUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains(".m3u8") || lower.contains("playlist.txt") ||
            lower.contains("/index.txt") || lower.contains("/master.txt")
    }

    internal fun unescapeEmbeddedUrl(raw: String): String = raw
        .trim()
        .replace("\\u002F", "/", ignoreCase = true)
        .replace("\\u0026", "&", ignoreCase = true)
        .replace("\\u003D", "=", ignoreCase = true)
        .replace("\\u003F", "?", ignoreCase = true)
        .replace("\\/", "/")
        .replace("&amp;", "&", ignoreCase = true)
        .trim()

    internal fun resolveHttpUrl(raw: String, baseUrl: String): String? {
        val cleaned = unescapeEmbeddedUrl(raw)
        if (cleaned.isBlank()) return null
        return runCatching {
            val resolved = URI(baseUrl).resolve(cleaned).toString()
            if (resolved.startsWith("http://") || resolved.startsWith("https://")) resolved else null
        }.getOrNull()
    }

    internal fun isPreviewOrAssetUrl(url: String): Boolean {
        if (NON_MEDIA_EXT_REGEX.containsMatchIn(url)) return true
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault(url)
        return PREVIEW_PATH_REGEX.containsMatchIn(path)
    }

    /**
     * Pure helper extracting openly declared streams from StreamWish/VidHide/FileLions scripts,
     * supporting `hls4`/`hls2`/`hls3`/`hls`, `file`/`src`/`source`, and relative `/stream/...` paths.
     */
    internal fun extractSourcesFromPlayerScript(
        rawText: String,
        baseUrl: String,
        headers: Map<String, String>,
        providerLabel: String
    ): List<SupJavSource> {
        val processed = unescapeEmbeddedUrl(rawText)
        val candidates = mutableListOf<Triple<Int, String, String>>() // priority, url, name

        val hlsMatcher = HLS_KEY_REGEX.matcher(processed)
        while (hlsMatcher.find()) {
            val key = hlsMatcher.group(1).lowercase()
            val value = hlsMatcher.group(2).orEmpty()
            if (value.isBlank() || value == "null" || value == "undefined") continue
            val priority = when (key) {
                "hls4" -> 0
                "hls2" -> 1
                "hls3" -> 2
                else -> 3
            }
            val resolved = resolveHttpUrl(value, baseUrl) ?: continue
            if (isPreviewOrAssetUrl(resolved) || !looksLikeDirectMediaUrl(resolved)) continue
            candidates.add(Triple(priority, resolved, "$providerLabel (HLS)"))
        }

        val fileMatcher = SOURCES_FILE_REGEX.matcher(processed)
        while (fileMatcher.find()) {
            val value = fileMatcher.group(1).orEmpty()
            val resolved = resolveHttpUrl(value, baseUrl) ?: continue
            if (isPreviewOrAssetUrl(resolved) || !looksLikeDirectMediaUrl(resolved)) continue
            candidates.add(Triple(4, resolved, "$providerLabel (Server)"))
        }

        val m3u8Matcher = M3U8_REGEX.matcher(processed)
        while (m3u8Matcher.find()) {
            val resolved = resolveHttpUrl(m3u8Matcher.group(1).orEmpty(), baseUrl) ?: continue
            if (isPreviewOrAssetUrl(resolved)) continue
            candidates.add(Triple(5, resolved, "$providerLabel (HLS)"))
        }

        val mp4Matcher = MP4_REGEX.matcher(processed)
        while (mp4Matcher.find()) {
            val resolved = resolveHttpUrl(mp4Matcher.group().orEmpty(), baseUrl) ?: continue
            if (isPreviewOrAssetUrl(resolved)) continue
            candidates.add(Triple(6, resolved, "$providerLabel (MP4)"))
        }

        return candidates
            .sortedWith(compareBy<Triple<Int, String, String>> { if (isHlsLikeUrl(it.second)) 0 else 1 }.thenBy { it.first })
            .distinctBy { it.second }
            .map { (_, streamUrl, srcName) ->
                val isHls = isHlsLikeUrl(streamUrl)
                SupJavSource(
                    url = streamUrl,
                    mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                    quality = "Auto",
                    isHls = isHls,
                    headers = headers,
                    sourceName = srcName
                )
            }
    }

    // ----------------------------------------------------
    // StreamWish / Wishembed / Awish / Dwish Extractor
    // ----------------------------------------------------
    private suspend fun resolveStreamwish(
        embedUrl: String,
        parentPageUrl: String,
        providerLabel: String = "StreamWish",
        depth: Int = 0
    ): List<SupJavSource> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", parentPageUrl)
                .build()

            val (finalEmbedUrl, html) = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string() ?: return@withContext emptyList()
                resp.request.url.toString().ifBlank { embedUrl } to body
            }
            var processed = html
            val unpacked = JsUnpacker.unpack(html)
            if (unpacked != html) {
                processed += "\n$unpacked"
            }

            val host = extractHost(finalEmbedUrl)
            val scheme = runCatching { URI(finalEmbedUrl).scheme ?: "https" }.getOrDefault("https")
            val headers = mapOf(
                "User-Agent" to SupJavNetwork.DEFAULT_USER_AGENT,
                "Referer" to finalEmbedUrl,
                "Origin" to "$scheme://$host"
            )

            val extracted = extractSourcesFromPlayerScript(processed, finalEmbedUrl, headers, providerLabel)
            if (extracted.isNotEmpty()) return@withContext extracted

            // Follow one nested iframe (common on StreamWish / FileLions mirrors).
            if (depth < 1) {
                val doc = Jsoup.parse(html, finalEmbedUrl)
                val nested = doc.selectFirst("iframe[src], iframe[data-src]")?.let {
                    it.attr("abs:src").ifBlank { it.attr("src").ifBlank { it.attr("data-src") } }
                }?.let { resolveHttpUrl(it, finalEmbedUrl) }
                if (!nested.isNullOrBlank() && nested != finalEmbedUrl) {
                    return@withContext resolveStreamwish(nested, finalEmbedUrl, providerLabel, depth + 1)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "StreamWish resolution error for $embedUrl: ${e.message}")
        }
        emptyList()
    }

    // ----------------------------------------------------
    // VOE Extractor
    // ----------------------------------------------------
    private suspend fun resolveVoe(embedUrl: String, parentPageUrl: String): List<SupJavSource> = withContext(Dispatchers.IO) {
        val sources = mutableListOf<SupJavSource>()
        try {
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", parentPageUrl)
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return@withContext emptyList()
            val host = extractHost(embedUrl)
            val headers = mapOf(
                "User-Agent" to SupJavNetwork.DEFAULT_USER_AGENT,
                "Referer" to embedUrl,
                "Origin" to "https://$host"
            )

            // Check for HLS source in VOE scripts: 'hls': '...' or "hls": "..."
            val hlsRegex = Pattern.compile("""['"]hls['"]\s*:\s*['"](https?://[^'"]+)['"]""")
            val hlsMatcher = hlsRegex.matcher(html)
            if (hlsMatcher.find()) {
                val streamUrl = hlsMatcher.group(1)
                sources.add(
                    SupJavSource(
                        url = streamUrl,
                        mimeType = "application/x-mpegURL",
                        quality = "Auto",
                        isHls = true,
                        headers = headers,
                        sourceName = "VOE (SupJav Server)"
                    )
                )
                return@withContext sources
            }

            // Check for base64 encoded stream token in VOE
            val b64Regex = Pattern.compile("""(?:sources|mp4|source)\s*=\s*\[?['"]([A-Za-z0-9+/=]{20,})['"]\]?""")
            val b64Matcher = b64Regex.matcher(html)
            if (b64Matcher.find()) {
                val decoded = try {
                    String(Base64.decode(b64Matcher.group(1), Base64.DEFAULT), Charsets.UTF_8)
                } catch (e: Exception) { "" }
                if (decoded.startsWith("http")) {
                    val isHls = decoded.contains(".m3u8")
                    sources.add(
                        SupJavSource(
                            url = decoded,
                            mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                            quality = "Auto",
                            isHls = isHls,
                            headers = headers,
                            sourceName = "VOE (SupJav Decoded)"
                        )
                    )
                    return@withContext sources
                }
            }

            // Standard m3u8 scan
            val m3u8Matcher = M3U8_REGEX.matcher(html)
            if (m3u8Matcher.find()) {
                sources.add(
                    SupJavSource(
                        url = m3u8Matcher.group(),
                        mimeType = "application/x-mpegURL",
                        quality = "Auto",
                        isHls = true,
                        headers = headers,
                        sourceName = "VOE (SupJav HLS)"
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "VOE resolution error for $embedUrl: ${e.message}")
        }
        sources
    }

    // ----------------------------------------------------
    // DoodStream / DS2Play Extractor
    // ----------------------------------------------------
    private suspend fun resolveDoodStream(embedUrl: String, parentPageUrl: String): List<SupJavSource> = withContext(Dispatchers.IO) {
        val sources = mutableListOf<SupJavSource>()
        try {
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", parentPageUrl)
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return@withContext emptyList()
            val host = extractHost(embedUrl)

            // DoodStream /pass_md5/ endpoint extraction
            val passMd5Regex = Pattern.compile("""/pass_md5/([a-zA-Z0-9_\-]+)""")
            val passMatcher = passMd5Regex.matcher(html)
            if (passMatcher.find()) {
                val token = passMatcher.group(1)
                val passUrl = "https://$host/pass_md5/$token"

                val passReq = Request.Builder()
                    .url(passUrl)
                    .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                    .header("Referer", embedUrl)
                    .build()

                val passBody = httpClient.newCall(passReq).execute().use { passResp ->
                    if (passResp.isSuccessful) passResp.body?.string() ?: "" else ""
                }
                if (passBody.isNotBlank()) {
                    val randomStr = generateRandomString(10)
                    val expiry = System.currentTimeMillis()
                    val streamUrl = "$passBody$randomStr?token=$token&expiry=$expiry"

                    sources.add(
                        SupJavSource(
                            url = streamUrl,
                            mimeType = "video/mp4",
                            quality = "Auto",
                            isHls = false,
                            headers = mapOf(
                                "User-Agent" to SupJavNetwork.DEFAULT_USER_AGENT,
                                "Referer" to embedUrl
                            ),
                            sourceName = "DoodStream (SupJav Server)"
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "DoodStream resolution error for $embedUrl: ${e.message}")
        }
        sources
    }

    // ----------------------------------------------------
    // Generic Video Host Extractor (Fembed, Fasting, Filelions, etc.)
    // ----------------------------------------------------
    private suspend fun resolveGenericHost(embedUrl: String, parentPageUrl: String): List<SupJavSource> = withContext(Dispatchers.IO) {
        val sources = mutableListOf<SupJavSource>()
        try {
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", SupJavNetwork.DEFAULT_USER_AGENT)
                .header("Referer", parentPageUrl)
                .build()

            val (finalEmbedUrl, html) = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string() ?: return@withContext emptyList()
                resp.request.url.toString().ifBlank { embedUrl } to body
            }
            var processed = html
            val unpacked = JsUnpacker.unpack(html)
            if (unpacked != html) processed += "\n$unpacked"

            val host = extractHost(finalEmbedUrl)
            val headers = mapOf(
                "User-Agent" to SupJavNetwork.DEFAULT_USER_AGENT,
                "Referer" to finalEmbedUrl,
                "Origin" to "https://$host"
            )

            sources.addAll(extractSourcesFromPlayerScript(processed, finalEmbedUrl, headers, "Host ($host)"))
        } catch (e: Exception) {
            Log.w(TAG, "Generic host resolution error for $embedUrl: ${e.message}")
        }
        sources
    }

    private fun extractHost(url: String): String {
        return try {
            URI(url).host ?: "supjav.com"
        } catch (e: Exception) {
            "supjav.com"
        }
    }

    private fun generateRandomString(length: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return (1..length).map { chars.random() }.joinToString("")
    }
}
