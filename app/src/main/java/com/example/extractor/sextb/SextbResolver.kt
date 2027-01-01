package com.example.extractor.sextb

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.extractor.supjav.SupJavEmbedResolvers
import com.example.model.CaptionOption
import com.example.util.JsUnpacker
import com.example.util.SecureDnsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

data class SextbPlayerTokens(
    val filmId: String,
    val pt: String,
    val pk: String
)

data class AjaxPlayerDecryptResult(
    val iframes: List<String>,
    val nextPt: String? = null,
    val nextPk: String? = null
)

/**
 * Resolves SEXТB page and iframe embed endpoints using the real upstream pipeline:
 *
 * Details Page
 *   → `.episode-list .btn-player` (data-id & data-source)
 *   → POST `/ajax/player`
 *   → Extract returned iframe URL
 *   → Stbturbo extractor (`#video_player[data-hash]`) or StreamTape extractor
 *   → HLS (.m3u8) / MP4 streams for Butterfly ExoPlayer.
 *
 * WebView fallback is strictly retained for when native HTTP/JS resolution fails (e.g. anti-bot challenge).
 */
object SextbResolver {

    private const val TAG = "SextbResolver"
    const val DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val MAIN_URL = "https://sextb.net"
    const val AJAX_PLAYER_URL = "https://sextb.net/ajax/player"

    private val httpClient get() = SextbNetwork.httpClient

    private val M3U8_URL_REGEX = Pattern.compile("""https?://[^"'\s<>]+\.m3u8(?:[^"'\s<>]*)?""", Pattern.CASE_INSENSITIVE)
    private val MP4_URL_REGEX = Pattern.compile("""https?://[^"'\s<>]+\.mp4(?:[^"'\s<>]*)?""", Pattern.CASE_INSENSITIVE)
    private val SOURCES_REGEX = Pattern.compile("""sources\s*:\s*(\[[^\]]+\])""", Pattern.CASE_INSENSITIVE)

    /**
     * Resolves all playable media sources for a SEXТB video page or direct embed URL.
     */
    suspend fun resolveVideoSources(
        pageOrEmbedUrl: String,
        pageHtml: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        context: Context? = null
    ): List<VideoSource> = withContext(Dispatchers.IO) {
        val resolvedSources = mutableListOf<VideoSource>()
        val startTime = System.currentTimeMillis()

        Log.d(TAG, "SEXТB resolver: Resolving sources for target $pageOrEmbedUrl")

        // 1. Direct embed check: if the URL itself is already an iframe player
        if (isEmbedPlayerUrl(pageOrEmbedUrl)) {
            val directEmbedSources = resolveIframeEmbed(pageOrEmbedUrl, "https://sextb.net/")
            if (directEmbedSources.isNotEmpty()) {
                return@withContext normalizeAndDeduplicateSources(directEmbedSources)
            }
        }

        // 2. Fetch page HTML if not provided (preserving final redirected URL for Referer & shortlinks like https://sextb.net/4sqc1n9ez)
        var effectivePageUrl = pageOrEmbedUrl
        var html = pageHtml
        if (html == null) {
            val fetched = fetchHtmlWithFinalUrl(pageOrEmbedUrl, customHeaders)
            if (fetched != null) {
                effectivePageUrl = fetched.first
                html = fetched.second
            }
        }

        // Handle HTML meta-refresh or canonical redirect stub if initial HTML has no player elements
        if (!html.isNullOrBlank() && !html.contains("btn-player") && !html.contains("video_player")) {
            val redirectTarget = extractHtmlRedirectOrCanonicalUrl(html, effectivePageUrl)
            if (!redirectTarget.isNullOrBlank() && redirectTarget != effectivePageUrl) {
                val redirected = fetchHtmlWithFinalUrl(redirectTarget, customHeaders)
                if (redirected != null && redirected.second.isNotBlank()) {
                    effectivePageUrl = redirected.first
                    html = redirected.second
                }
            }
        }

        // Check if native fetch failed or returned Cloudflare challenge / block / 404
        if (html == null || html.contains("<title>404") || html.contains("404 Page Not Found") || html.contains("Page Not Found | SEXTB") ||
            html.contains("Access Restricted", ignoreCase = true) || html.contains("Attention Required! | Cloudflare") || html.contains("Checking your browser")
        ) {
            Log.w(TAG, "SEXТB resolver: Native fetch blocked or failed for $effectivePageUrl, falling back to WebView resolution")
            if (context != null) {
                val fallbackSource = SextbWebViewFallback.resolveWithFallback(context, effectivePageUrl)
                if (fallbackSource != null) {
                    return@withContext listOf(fallbackSource)
                }
            }
            return@withContext emptyList()
        }

        val doc = Jsoup.parse(html, effectivePageUrl)

        // A details page with server buttons may also contain a separate preview player.
        // Do not treat its page-level data-hash/video element as the main movie source.
        val hasExplicitServerButtons = doc.select(
            ".episode-list .btn-player, .btn-player, .list-server [data-id], .player-servers [data-id], .server-item[data-id], .play-btn[data-id], .btn-play[data-id]"
        ).isNotEmpty()

        // 3. Direct #video_player is only a fallback on pages without selectable server buttons.
        val directPlayerEl = if (hasExplicitServerButtons) null else doc.selectFirst("#video_player[data-hash], [data-hash], .player-wrapper [data-hash]")
        val pageDataHash = directPlayerEl?.attr("data-hash")?.trim() ?: directPlayerEl?.attr("data-src")?.trim()
        if (!pageDataHash.isNullOrBlank()) {
            val hlsUrl = StbturboExtractor.httpsify(pageDataHash)
            if (hlsUrl.isNotBlank()) {
                val isHls = hlsUrl.contains(".m3u8") || !hlsUrl.contains(".mp4")
                val streamHost = StbturboExtractor.extractHost(hlsUrl)
                resolvedSources.add(
                    VideoSource(
                        url = hlsUrl,
                        mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                        quality = "Auto",
                        isHls = isHls,
                        headers = mapOf(
                            "User-Agent" to DEFAULT_UA,
                            "Referer" to effectivePageUrl,
                            "Origin" to "https://$streamHost"
                        ),
                        sourceName = "SEXTB Player"
                    )
                )
            }
        }

        // 4. Upstream SEXТB Pipeline:
        // Details page -> filmId / __pt / __pk tokens + .btn-player (data-id & data-source)
        //   -> POST /ajax/player (rotating pt/pk + XOR-encrypted player_enc) -> iframe (F4, Stbturbo, etc.)
        val tokens = extractPlayerTokens(html)
        var currentPt = tokens.pt
        var currentPk = tokens.pk

        // Strictly select actual player server buttons first so random non-player [data-id] elements
        // (comments, likes, related cards) never burn the single-use rotating window.__pt token!
        var btnPlayers = doc.select(".episode-list .btn-player, .btn-player, .list-server [data-id], .player-servers [data-id], .server-item[data-id], .play-btn[data-id], .btn-play[data-id]")
        if (btnPlayers.isEmpty()) {
            btnPlayers = doc.select("[data-source][data-id], [data-film][data-id], .server-item, .episode-item a[data-id]")
        }
        var globalFilmId = tokens.filmId

        if (globalFilmId.isBlank()) {
            globalFilmId = doc.selectFirst(".episode-list .btn-player, .btn-player, [data-source], [data-film], [data-film-id], #film_id, input[name=\"filmId\"]")?.let {
                it.attr("data-source").ifBlank { it.attr("data-film") }.ifBlank { it.attr("data-film-id") }.ifBlank { it.attr("value") }
            }?.ifBlank { "" } ?: ""
        }

        if (btnPlayers.isNotEmpty()) {
            Log.d(TAG, "SEXТB resolver: Found ${btnPlayers.size} player buttons in details page (filmId=$globalFilmId, hasToken=${currentPt.isNotBlank() && currentPk.isNotBlank()})")
            val seenEpisodes = mutableSetOf<String>()
            // Prefer full-length main servers (ST/SW/DD/FL) ahead of F4 (which often serves short ~2m previews),
            // and keep VIP/trailer/preview buttons strictly last.
            fun buttonLabel(btn: org.jsoup.nodes.Element): String =
                listOf(btn.text(), btn.attr("data-type"), btn.attr("data-server"), btn.attr("title"))
                    .filter { it.isNotBlank() }.joinToString(" ").lowercase()
            val orderedButtons = btnPlayers.sortedBy { btn ->
                buttonPriorityRank(buttonLabel(btn))
            }
            var successfulButtons = 0
            for (btn in orderedButtons) {
                val btnTextLower = buttonLabel(btn)
                if (btnTextLower.contains("vip") || listOf("trailer", "preview", "sample").any { btnTextLower.contains(it) }) continue
                val episode = btn.attr("data-id").ifBlank { btn.attr("data-episode") }.ifBlank { btn.attr("data-ep") }.trim()
                val episodeNum = episode.toLongOrNull()
                if (episode.isBlank() || (episodeNum != null && episodeNum <= 0L) || seenEpisodes.contains(episode)) continue
                val filmId = btn.attr("data-source").ifBlank { btn.attr("data-film") }.ifBlank { btn.attr("data-film-id") }.ifBlank { globalFilmId }.trim()
                if (filmId.isBlank()) continue
                seenEpisodes.add(episode)

                val ajaxResult = resolveAjaxPlayerEncrypted(
                    episode = episode,
                    filmId = filmId,
                    refererUrl = effectivePageUrl,
                    pt = currentPt,
                    pk = currentPk
                )
                if (!ajaxResult.nextPt.isNullOrBlank()) currentPt = ajaxResult.nextPt
                if (!ajaxResult.nextPk.isNullOrBlank()) currentPk = ajaxResult.nextPk

                var addedForBtn = false
                for (iframeUrl in ajaxResult.iframes) {
                    val iframeStreams = resolveIframeEmbed(iframeUrl, effectivePageUrl)
                    if (iframeStreams.isNotEmpty()) {
                        resolvedSources.addAll(iframeStreams)
                        addedForBtn = true
                    }
                }
                if (addedForBtn) successfulButtons++

                val nonTrailerCount = resolvedSources.count { src ->
                    val low = "${src.url} ${src.sourceName} ${src.quality}".lowercase()
                    !low.contains("trailer") && !low.contains("preview") && !low.contains("sample")
                }
                if (successfulButtons >= 4 || (nonTrailerCount >= 3 && System.currentTimeMillis() - startTime > 4_000L) || System.currentTimeMillis() - startTime > 14_000L) {
                    break
                }
            }
        }

        // 5. Fallback: direct iframes in page HTML
        if (resolvedSources.isEmpty() && !hasExplicitServerButtons) {
            val embedUrls = SextbParser.extractPlayerEmbedUrls(html, effectivePageUrl)
            for (embedUrl in embedUrls) {
                try {
                    val streams = resolveIframeEmbed(embedUrl, effectivePageUrl)
                    resolvedSources.addAll(streams)
                } catch (e: Exception) {
                    Log.w(TAG, "SEXТB resolver: Embed error for $embedUrl: ${e.message}")
                }
            }
        }

        // 6. Fallback: direct HTML5 video / script sources
        if (resolvedSources.isEmpty() && !hasExplicitServerButtons) {
            val directSources = SextbParser.parseDirectVideoSources(doc, effectivePageUrl)
            resolvedSources.addAll(directSources)

            val unpackedHtml = unpackAllScripts(html)
            val scriptSources = extractStreamUrlsFromText(unpackedHtml, effectivePageUrl)
            resolvedSources.addAll(scriptSources)
        }

        // 7. Final fallback: Headless WebView if native resolution produced no sources
        if (resolvedSources.isEmpty() && context != null) {
            Log.i(TAG, "SEXТB resolver: Native resolution empty, triggering WebView fallback")
            val fallbackSource = SextbWebViewFallback.resolveWithFallback(context, effectivePageUrl)
            if (fallbackSource != null) {
                resolvedSources.add(fallbackSource)
            }
        }

        val normalized = normalizeAndDeduplicateSources(resolvedSources)
        val elapsed = System.currentTimeMillis() - startTime
        Log.i(TAG, "SEXТB resolver: Completed in ${elapsed}ms. Found ${normalized.size} distinct stream variants.")
        normalized
    }

    fun extractPlayerTokens(html: String): SextbPlayerTokens {
        val filmId = Regex("""(?:var|let|const)?\s*(?:filmId|film_id|film)\s*[:=]\s*["']?(\d+)["']?""")
            .find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val pt = Regex("""(?:window\.__pt|var\s+__pt|let\s+__pt|const\s+__pt|__pt)\s*=\s*["']([^"']+)["']""")
            .find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val pk = Regex("""(?:window\.__pk|var\s+__pk|let\s+__pk|const\s+__pk|__pk)\s*=\s*["']([^"']+)["']""")
            .find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return SextbPlayerTokens(filmId = filmId, pt = pt, pk = pk)
    }

    fun decryptPlayerPayload(encryptedBase64: String, key: String): String {
        if (encryptedBase64.isBlank() || key.isBlank()) return ""
        return try {
            val raw = Base64.decode(encryptedBase64.trim(), Base64.DEFAULT)
            val keyBytes = key.toByteArray(Charsets.UTF_8)
            if (keyBytes.isEmpty()) return ""
            val out = ByteArray(raw.size)
            for (i in raw.indices) {
                out[i] = (raw[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
            }
            String(out, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed decrypting SEXTB player payload: ${e.message}")
            ""
        }
    }

    /**
     * Executes the upstream POST /ajax/player call.
     * Supports both legacy plain HTML responses and encrypted `player_enc` + rotating `pt`/`pk` responses.
     */
    suspend fun resolveAjaxPlayerIframes(
        episode: String,
        filmId: String,
        refererUrl: String
    ): List<String> = resolveAjaxPlayerEncrypted(
        episode = episode,
        filmId = filmId,
        refererUrl = refererUrl,
        pt = "",
        pk = ""
    ).iframes

    suspend fun resolveAjaxPlayerEncrypted(
        episode: String,
        filmId: String,
        refererUrl: String,
        pt: String,
        pk: String
    ): AjaxPlayerDecryptResult = withContext(Dispatchers.IO) {
        try {
            val formBuilder = FormBody.Builder()
                .add("episode", episode)
                .add("filmId", filmId)
            if (pt.isNotBlank()) {
                formBuilder.add("pt", pt)
            } else {
                // Legacy mock/mirror compatibility when no session token exists
                formBuilder
                    .add("film_id", filmId)
                    .add("id", episode)
                    .add("source", filmId)
                    .add("server", "1")
            }

            val req = Request.Builder()
                .url(AJAX_PLAYER_URL)
                .post(formBuilder.build())
                .header("User-Agent", DEFAULT_UA)
                .header("Referer", refererUrl)
                .header("Origin", MAIN_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Accept", "*/*")
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val responseBody = resp.body?.string() ?: ""
                    val result = extractEncryptedAjaxResponse(responseBody, pk)
                    Log.d(TAG, "POST /ajax/player extracted ${result.iframes.size} iframes: ${result.iframes}")
                    return@withContext result
                }
                Log.w(TAG, "POST /ajax/player returned HTTP ${resp.code}, trying GET fallback")
            }

            val getUrl = "$AJAX_PLAYER_URL?episode=$episode&filmId=$filmId&film_id=$filmId"
            val getReq = Request.Builder()
                .url(getUrl)
                .header("User-Agent", DEFAULT_UA)
                .header("Referer", refererUrl)
                .header("X-Requested-With", "XMLHttpRequest")
                .build()
            httpClient.newCall(getReq).execute().use { getResp ->
                if (getResp.isSuccessful) {
                    val responseBody = getResp.body?.string() ?: ""
                    return@withContext extractEncryptedAjaxResponse(responseBody, pk)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed POST to /ajax/player (episode=$episode, filmId=$filmId): ${e.message}")
        }
        AjaxPlayerDecryptResult(emptyList())
    }

    fun extractEncryptedAjaxResponse(responseBody: String, currentPk: String): AjaxPlayerDecryptResult {
        val trimmed = responseBody.trim()
        if (trimmed.startsWith("{")) {
            try {
                val json = JSONObject(trimmed)
                val nextPt = json.optString("next_pt").ifBlank { null }
                val nextPk = json.optString("next_pk").ifBlank { null }
                val playerEnc = json.optString("player_enc")
                val decodedSnippet = if (playerEnc.isNotBlank() && currentPk.isNotBlank()) {
                    decryptPlayerPayload(playerEnc, currentPk)
                } else {
                    json.optString("html").ifBlank { json.optString("player").ifBlank { json.optString("iframe") } }
                }
                if (decodedSnippet.isNotBlank()) {
                    val iframes = extractIframeUrlsPreservingQuery(decodedSnippet)
                    return AjaxPlayerDecryptResult(iframes = iframes, nextPt = nextPt, nextPk = nextPk)
                }
                val directUrl = json.optString("url")
                if (directUrl.startsWith("http")) {
                    return AjaxPlayerDecryptResult(
                        iframes = listOf(normalizeEmbedUrlPreservingQuery(directUrl)),
                        nextPt = nextPt,
                        nextPk = nextPk
                    )
                }
                return AjaxPlayerDecryptResult(emptyList(), nextPt = nextPt, nextPk = nextPk)
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing JSON from /ajax/player: ${e.message}")
            }
        }

        val iframes = extractIframeUrlsPreservingQuery(responseBody)
        return AjaxPlayerDecryptResult(iframes = iframes)
    }

    private fun extractIframeUrlsPreservingQuery(snippet: String): List<String> {
        val list = mutableListOf<String>()
        val doc = Jsoup.parse(snippet)
        for (iframe in doc.select("iframe")) {
            val src = iframe.attr("src").ifBlank { iframe.attr("data-src") }
            if (src.isNotBlank()) {
                val normalized = normalizeEmbedUrlPreservingQuery(src)
                if (normalized.isNotBlank() && !list.contains(normalized)) {
                    list.add(normalized)
                }
            }
        }
        val iframeRegex = Regex("""(?:<iframe[^>]+src=|"iframe"\s*:\s*|src=)\\?["']([^"'\\]+)\\?["']""", RegexOption.IGNORE_CASE)
        for (match in iframeRegex.findAll(snippet)) {
            val normalized = normalizeEmbedUrlPreservingQuery(match.groupValues[1])
            if (normalized.isNotBlank() && !list.contains(normalized)) {
                list.add(normalized)
            }
        }
        return list
    }

    /**
     * Extracts iframe URLs from the AJAX response body (HTML snippet or JSON).
     */
    fun extractIframeUrlsFromAjaxResponse(responseBody: String): List<String> {
        val list = mutableListOf<String>()

        // 1. DOM parse with Jsoup
        val doc = Jsoup.parse(responseBody)
        val iframeElements = doc.select("iframe")
        for (iframe in iframeElements) {
            val src = iframe.attr("src").ifBlank { iframe.attr("data-src") }
            if (src.isNotBlank()) {
                val cleaned = normalizeEmbedUrlPreservingQuery(src)
                if (cleaned.isNotBlank() && !list.contains(cleaned)) {
                    list.add(cleaned)
                }
            }
        }

        // 2. Regex fallback for escaped HTML/JSON responses
        val iframeRegex = Regex("""(?:<iframe[^>]+src=|"iframe"\s*:\s*|src=)\\?["']([^"'\\]+)\\?["']""", RegexOption.IGNORE_CASE)
        for (match in iframeRegex.findAll(responseBody)) {
            val src = match.groupValues[1]
            val cleaned = normalizeEmbedUrlPreservingQuery(src)
            if (cleaned.isNotBlank() && !list.contains(cleaned)) {
                list.add(cleaned)
            }
        }

        // 3. Direct embed player URLs anywhere in response
        val embedRegex = Regex(
            """https?://[^"'\s<>]*(?:stbturbo|streamtape|streamtb|f4scdn|f4splay|f4stream|hglink|ryderjet|playmogo|audinifer|vidhide|streamhg|flaswish|streamwish|wishembed)[^"'\s<>]*""",
            RegexOption.IGNORE_CASE
        )
        for (match in embedRegex.findAll(responseBody)) {
            val src = match.groupValues[0].replace("\\/", "/").trim()
            val cleaned = normalizeEmbedUrlPreservingQuery(src)
            if (cleaned.isNotBlank() && !list.contains(cleaned)) {
                list.add(cleaned)
            }
        }

        return list
    }

    /**
     * Resolves an iframe embed URL using the appropriate extractor (Stbturbo, StreamTape, or fallback).
     */
    suspend fun resolveIframeEmbed(iframeUrl: String, parentReferer: String = "https://sextb.net/"): List<VideoSource> = withContext(Dispatchers.IO) {
        val lower = iframeUrl.lowercase()
        when {
            isF4EmbedUrl(lower) -> {
                extractF4Stream(iframeUrl, parentReferer)
            }
            StbturboExtractor.canHandle(iframeUrl) -> {
                StbturboExtractor.extractStream(iframeUrl, parentReferer)
            }
            StreamTapeExtractor.canHandle(iframeUrl) -> {
                StreamTapeExtractor.extractStream(iframeUrl, parentReferer)
            }
            isSupJavSupportedEmbed(lower) -> {
                resolveViaSupJavBridge(iframeUrl, parentReferer)
            }
            else -> {
                val stbStreams = StbturboExtractor.extractStream(iframeUrl, parentReferer)
                if (stbStreams.isNotEmpty()) {
                    stbStreams
                } else {
                    val generic = resolveGenericEmbed(iframeUrl, parentReferer)
                    if (generic.isNotEmpty()) generic else resolveViaSupJavBridge(iframeUrl, parentReferer)
                }
            }
        }
    }

    fun isF4EmbedUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("f4scdn.") || lower.contains("f4splay.") || lower.contains("f4stream.")
    }

    internal fun buttonPriorityRank(label: String): Int {
        val low = label.lowercase()
        fun hasToken(token: String): Boolean =
            Regex("(?:^|[^a-z])" + Regex.escape(token) + "(?:$|[^a-z])", RegexOption.IGNORE_CASE).containsMatchIn(low)
        return when {
            listOf("trailer", "preview", "sample", "teaser").any { low.contains(it) } -> 99
            low.contains("vip") -> 50
            listOf("st", "stb", "streamtape", "streamtb").any { hasToken(it) } -> 0
            listOf("sw", "streamwish", "wish").any { hasToken(it) } -> 1
            listOf("dd", "dood", "doodstream").any { hasToken(it) } -> 2
            listOf("fl", "flaswish", "filelions").any { hasToken(it) } -> 3
            hasToken("f4") || Regex("(?:^|[^a-z])f4(?:hd|sd|cam|\\d+)(?:$|[^a-z])").containsMatchIn(low) -> 4
            else -> 5
        }
    }

    private fun isSupJavSupportedEmbed(lower: String): Boolean {
        return lower.contains("hglink") || lower.contains("hgcloud") || lower.contains("ryderjet") ||
            lower.contains("playmogo") || lower.contains("streamwish") || lower.contains("wishembed") ||
            lower.contains("awish") || lower.contains("dwish") || lower.contains("embedwish") ||
            lower.contains("strwish") || lower.contains("cdnwish") || lower.contains("sfastwish") ||
            lower.contains("hlswish") || lower.contains("playerwish") || lower.contains("streamhls") ||
            lower.contains("wishfast") || lower.contains("obeywish") || lower.contains("jodwish") ||
            lower.contains("swhoi") || lower.contains("asnwish") || lower.contains("nekowish") ||
            lower.contains("mwish") || lower.contains("swdyu") || lower.contains("multimovies") ||
            lower.contains("filelions") || lower.contains("dood") || lower.contains("ds2play") ||
            lower.contains("d000d") || lower.contains("d0000d") || lower.contains("voe.sx") ||
            lower.contains("audinifer.com") || lower.contains("vidhide") || lower.contains("streamhg") ||
            lower.contains("flaswish") || lower.contains("smoothpre") || lower.contains("dhtpre") ||
            lower.contains("peytonepre") || lower.contains("earnvids") || lower.contains("minochinos") ||
            lower.contains("cybervynx") || lower.contains("movearnpre")
    }

    private suspend fun resolveViaSupJavBridge(embedUrl: String, parentReferer: String): List<VideoSource> {
        return try {
            SupJavEmbedResolvers.resolveEmbed(embedUrl, parentReferer).map { sup ->
                VideoSource(
                    url = sup.url,
                    mimeType = sup.mimeType,
                    quality = normalizeQualityFromText(sup.quality),
                    isHls = sup.isHls,
                    headers = sup.headers,
                    sourceName = sup.sourceName
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "SupJav embed bridge failed for $embedUrl: ${e.message}")
            emptyList()
        }
    }

    private fun normalizeQualityFromText(text: String): String {
        val lower = text.lowercase()
        return when {
            lower.contains("2160") || lower.contains("4k") -> "4K"
            lower.contains("1080") -> "1080p"
            lower.contains("720") -> "720p"
            lower.contains("480") -> "480p"
            lower.contains("360") -> "360p"
            else -> "Auto"
        }
    }

    /**
     * Resolves SEXTB F4 server (`f4scdn.com` -> 302 -> `f4splay.vip/e/...` -> `data-api` JSON -> `/playlist.txt` HLS).
     */
    suspend fun extractF4Stream(embedUrl: String, parentReferer: String = "https://sextb.net/"): List<VideoSource> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", DEFAULT_UA)
                .header("Referer", parentReferer.ifBlank { "https://sextb.net/" })
                .header("Origin", extractOrigin(parentReferer.ifBlank { MAIN_URL }))
                .build()

            val (finalEmbedUrl, embedHtml) = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "F4 embed returned HTTP ${resp.code} for $embedUrl")
                    return@withContext emptyList()
                }
                resp.request.url.toString() to (resp.body?.string() ?: "")
            }

            val finalOrigin = extractOrigin(finalEmbedUrl)
            val doc = Jsoup.parse(embedHtml, finalEmbedUrl)
            val dataApi = doc.selectFirst("[data-api]")?.attr("data-api")?.trim()
                ?: Regex("""data-api\s*=\s*["']([^"']+)["']""").find(embedHtml)?.groupValues?.getOrNull(1)?.trim()

            if (!dataApi.isNullOrBlank()) {
                val baseApiUrl = when {
                    dataApi.startsWith("http") -> dataApi
                    dataApi.startsWith("/") -> "$finalOrigin$dataApi"
                    else -> "$finalOrigin/$dataApi"
                }
                val originReferer = extractOrigin(parentReferer.ifBlank { MAIN_URL }) + "/"
                val apiHttpUrl = baseApiUrl.toHttpUrlOrNull()?.newBuilder()
                    ?.addQueryParameter("ab", "0")
                    ?.addQueryParameter("r", originReferer)
                    ?.addQueryParameter("s", "0")
                    ?.build()

                if (apiHttpUrl != null) {
                    val apiReq = Request.Builder()
                        .url(apiHttpUrl)
                        .header("User-Agent", DEFAULT_UA)
                        .header("Referer", finalEmbedUrl)
                        .header("Origin", finalOrigin)
                        .header("Accept", "application/json, */*")
                        .build()

                    httpClient.newCall(apiReq).execute().use { apiResp ->
                        if (apiResp.isSuccessful) {
                            val jsonBody = apiResp.body?.string() ?: ""
                            val parsed = extractF4SourcesFromApiJson(
                                jsonBody = jsonBody,
                                finalEmbedUrl = finalEmbedUrl,
                                finalOrigin = finalOrigin
                            )
                            if (parsed.isNotEmpty()) {
                                return@withContext parsed
                            }
                        } else {
                            Log.w(TAG, "F4 data-api returned HTTP ${apiResp.code} for $apiHttpUrl")
                        }
                    }
                }
            }

            // Fallback: scan unpacked embed HTML directly
            val unpacked = unpackAllScripts(embedHtml)
            extractStreamUrlsFromText(unpacked, finalEmbedUrl)
        } catch (e: Exception) {
            Log.w(TAG, "Failed extracting F4 embed $embedUrl: ${e.message}")
            emptyList()
        }
    }

    fun extractF4SourcesFromApiJson(
        jsonBody: String,
        finalEmbedUrl: String,
        finalOrigin: String = extractOrigin(finalEmbedUrl)
    ): List<VideoSource> {
        if (jsonBody.isBlank()) return emptyList()
        return try {
            val json = Json { ignoreUnknownKeys = true; isLenient = true }
                .parseToJsonElement(jsonBody) as? JsonObject ?: return emptyList()
            fun strField(key: String): String =
                runCatching { json[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }.getOrDefault("")
            var streamUrl = strField("src")
            if (streamUrl.isBlank()) {
                streamUrl = strField("url")
            }
            if (streamUrl.startsWith("//")) streamUrl = "https:$streamUrl"
            else if (streamUrl.startsWith("/")) streamUrl = "$finalOrigin$streamUrl"
            if (streamUrl.isBlank() || (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://"))) return emptyList()

            val type = strField("type").lowercase()
            val isHls = type == "hls" ||
                streamUrl.contains(".m3u8", ignoreCase = true) ||
                streamUrl.contains("playlist.txt", ignoreCase = true) ||
                streamUrl.contains("/index.txt", ignoreCase = true)
            val declaredQuality = listOf("quality", "label", "resolution")
                .firstNotNullOfOrNull { key -> strField(key).takeIf { it.isNotBlank() && it != "null" } }
                ?: "Auto"

            listOf(
                VideoSource(
                    url = streamUrl,
                    mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                    quality = normalizeQualityFromText(declaredQuality),
                    isHls = isHls,
                    headers = mapOf(
                        "User-Agent" to DEFAULT_UA,
                        "Referer" to finalEmbedUrl,
                        "Origin" to finalOrigin
                    ),
                    sourceName = "SEXTB F4"
                )
            )
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed parsing F4 API JSON: ${e.message}") }
            emptyList()
        }
    }

    private suspend fun resolveGenericEmbed(embedUrl: String, parentReferer: String): List<VideoSource> = withContext(Dispatchers.IO) {
        val sources = mutableListOf<VideoSource>()
        val embedHost = extractHost(embedUrl)

        val headers = mapOf(
            "User-Agent" to DEFAULT_UA,
            "Referer" to parentReferer,
            "Origin" to "https://$embedHost",
            "Accept" to "*/*"
        )

        val embedHtml = fetchHtmlSafely(embedUrl, headers) ?: return@withContext emptyList()
        val unpackedEmbed = unpackAllScripts(embedHtml)

        // Extract direct stream URLs from embed HTML/JS
        val streamUrls = extractStreamUrlsFromText(unpackedEmbed, embedUrl)
        sources.addAll(streamUrls)

        val playbackHeaders = mapOf(
            "User-Agent" to DEFAULT_UA,
            "Referer" to embedUrl,
            "Origin" to "https://$embedHost"
        )

        sources.map { it.copy(headers = playbackHeaders) }
    }

    /**
     * Extracts HLS (.m3u8) and MP4 URLs from text or unpacked scripts.
     */
    fun extractStreamUrlsFromText(text: String, referer: String): List<VideoSource> {
        val sources = mutableListOf<VideoSource>()
        val host = extractHost(referer)
        val scheme = runCatching { URI(referer).scheme ?: "https" }.getOrDefault("https")
        val playbackHeaders = mapOf(
            "User-Agent" to DEFAULT_UA,
            "Referer" to referer,
            "Origin" to "$scheme://$host"
        )
        val normalizedText = SupJavEmbedResolvers.unescapeEmbeddedUrl(text)

        // 1. VidHide/StreamHG/FileLions hls4/hls2/hls3/hls declarations + file/src + relative /stream/...
        val supSources = SupJavEmbedResolvers.extractSourcesFromPlayerScript(
            rawText = normalizedText,
            baseUrl = referer,
            headers = playbackHeaders,
            providerLabel = "SEXTB Player"
        )
        supSources.forEach { sup ->
            sources.add(
                VideoSource(
                    url = sup.url,
                    mimeType = sup.mimeType,
                    quality = normalizeQualityFromText(sup.quality),
                    isHls = sup.isHls,
                    headers = playbackHeaders,
                    sourceName = if (sup.isHls) "SEXTB HLS Master" else "SEXTB Direct MP4"
                )
            )
        }

        // 2. JSON sources block: sources: [{ file: "...", label: "1080p", type: "hls" }]
        val sourcesMatcher = SOURCES_REGEX.matcher(normalizedText)
        if (sourcesMatcher.find()) {
            val jsonText = sourcesMatcher.group(1)
            if (jsonText != null) {
                try {
                    val arr = JSONArray(jsonText)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val rawFile = obj.optString("file").ifBlank { obj.optString("src") }
                        val file = SupJavEmbedResolvers.resolveHttpUrl(rawFile, referer) ?: continue
                        if (SupJavEmbedResolvers.isPreviewOrAssetUrl(file)) continue
                        val label = obj.optString("label", "Auto")
                        val type = obj.optString("type")
                        if (!sources.any { it.url == file }) {
                            val isHls = SupJavEmbedResolvers.isHlsLikeUrl(file) || type.equals("hls", ignoreCase = true)
                            sources.add(
                                VideoSource(
                                    url = file,
                                    mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                                    quality = SextbParser.normalizeQualityLabel(label),
                                    isHls = isHls,
                                    headers = playbackHeaders,
                                    sourceName = "SEXTB Player"
                                )
                            )
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        return sources.distinctBy { it.url }
    }

    fun cleanIframeUrl(raw: String): String {
        val cleaned = raw.replace("\\\"", "").replace("\\/", "/").substringBefore("?").trim()
        return StbturboExtractor.httpsify(cleaned)
    }

    fun normalizeEmbedUrlPreservingQuery(raw: String): String {
        val cleaned = raw.replace("\\\"", "").replace("\\/", "/").trim()
        return StbturboExtractor.httpsify(cleaned)
    }

    fun isEmbedPlayerUrl(url: String): Boolean {
        val lower = url.lowercase()
        return isF4EmbedUrl(lower) ||
                StbturboExtractor.canHandle(lower) ||
                StreamTapeExtractor.canHandle(lower) ||
                isSupJavSupportedEmbed(lower) ||
                lower.contains("/embed/") ||
                lower.contains("/e/") ||
                lower.contains("streamtb") ||
                lower.contains("stbturbo")
    }

    private fun normalizeAndDeduplicateSources(sources: List<VideoSource>): List<VideoSource> {
        if (sources.isEmpty()) return emptyList()

        val qualityOrder = listOf("4K", "1080p", "720p", "480p", "360p", "Auto")
        return sources.distinctBy { it.url }
            .sortedWith(
                compareByDescending<VideoSource> { it.isHls }
                    .thenBy { qualityOrder.indexOf(it.quality).let { idx -> if (idx >= 0) idx else 99 } }
            )
    }

    fun unpackAllScripts(html: String): String {
        val sb = StringBuilder(html)
        val scriptPattern = Pattern.compile("""<script[^>]*>(.*?)</script>""", Pattern.DOTALL or Pattern.CASE_INSENSITIVE)
        val matcher = scriptPattern.matcher(html)

        while (matcher.find()) {
            val code = matcher.group(1) ?: continue
            if (JsUnpacker.isPacked(code)) {
                val unpacked = JsUnpacker.unpack(code)
                sb.append("\n").append(unpacked)
            }
        }
        return sb.toString()
    }

    fun fetchHtmlSafely(url: String, headers: Map<String, String> = emptyMap()): String? {
        return fetchHtmlWithFinalUrl(url, headers)?.second
    }

    fun fetchHtmlWithFinalUrl(url: String, headers: Map<String, String> = emptyMap()): Pair<String, String>? {
        return try {
            val reqBuilder = Request.Builder().url(url)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            if (!headers.containsKey("User-Agent")) reqBuilder.header("User-Agent", DEFAULT_UA)
            if (!headers.containsKey("Accept")) {
                reqBuilder.header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            }
            if (!headers.containsKey("Accept-Language")) reqBuilder.header("Accept-Language", "en-US,en;q=0.9")
            if (!headers.containsKey("Upgrade-Insecure-Requests")) reqBuilder.header("Upgrade-Insecure-Requests", "1")

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bodyStr = resp.body?.string() ?: return null
                    val finalUrl = resp.request.url.toString().ifBlank { url }
                    Pair(finalUrl, bodyStr)
                } else {
                    Log.w(TAG, "HTTP fetch failed for $url: HTTP ${resp.code}")
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Network exception fetching $url: ${e.message}")
            null
        }
    }

    fun extractHtmlRedirectOrCanonicalUrl(html: String, baseUrl: String): String? {
        return try {
            val doc = Jsoup.parse(html, baseUrl)
            val metaRefresh = doc.selectFirst("meta[http-equiv~=(?i)refresh]")?.attr("content").orEmpty()
            val refreshUrl = Regex("""(?i)url\s*=\s*['"]?([^'">\s]+)""").find(metaRefresh)?.groupValues?.getOrNull(1)
            if (!refreshUrl.isNullOrBlank()) {
                return if (refreshUrl.startsWith("http")) refreshUrl else "${MAIN_URL.removeSuffix("/")}/${refreshUrl.removePrefix("/")}"
            }
            val jsRedirect = Regex("""(?:window\.)?location(?:\.href|\.replace)?\s*(?:=|\()\s*["'](https?://[^"']*sextb[^"']+)["']""")
                .find(html)?.groupValues?.getOrNull(1)
            if (!jsRedirect.isNullOrBlank()) return jsRedirect
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractOrigin(url: String): String {
        return try {
            val uri = URI(url)
            val scheme = uri.scheme ?: "https"
            val host = uri.host ?: return MAIN_URL
            "$scheme://$host"
        } catch (_: Exception) {
            MAIN_URL
        }
    }

    private fun extractHost(url: String): String {
        return try {
            URI(url).host ?: "stbturbo.xyz"
        } catch (_: Exception) {
            "stbturbo.xyz"
        }
    }
}
