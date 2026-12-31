package com.example.vega

import android.util.Log
import com.example.extractor.nuvio.NuvioHubCloudResolver
import com.example.util.NetworkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * On-device ToonWorld4All provider.
 *
 * - Runs directly on the user's phone IP because toonworld4all.me blocks
 *   Render and Cloudflare Worker datacenter IPs with HTTP 403.
 * - Uses cancellable OkHttp requests so coroutine timeouts cancel cleanly.
 * - Skips fake blurred `link.hidden` placeholders when `archive.toonworld4all.me`
 *   gates the real host link behind a 24-hour ad shortener (e.g. shrinki.cc).
 * - Hybrid playback fallback: strictly matches the same series/movie title
 *   and season/episode on AnimeSalt / RareAnimes before returning fallback streams.
 */
object ToonWorld4AllProvider {
    private const val TAG = "ToonWorld4AllProvider"
    const val PROVIDER_ID = "toonworld4all"
    const val BASE_URL = "https://toonworld4all.me"

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val FALLBACK_PROVIDERS = listOf("animesalt", "rareanimes")

    private val client: OkHttpClient = NetworkManager.scraperClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private suspend fun Call.executeCancellable(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            try {
                cancel()
            } catch (_: Throwable) {}
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }

    private suspend fun fetchString(url: String, referer: String = "$BASE_URL/"): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_UA)
                .header("Accept", "text/html,application/json,application/xhtml+xml,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", referer)
                .build()
            client.newCall(req).executeCancellable().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "HTTP ${resp.code} for $url")
                    return null
                }
                resp.body?.string()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Request failed for $url: ${e.message}")
            null
        }
    }

    private fun resolveUrl(base: String, href: String): String {
        return try {
            URI(base).resolve(href).toString()
        } catch (_: Exception) {
            href
        }
    }

    private fun parseWpJsonPosts(json: String): List<VegaSearchResult> {
        val list = mutableListOf<VegaSearchResult>()
        val seen = HashSet<String>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val link = obj.optString("link").trim()
                val rawTitle = obj.optJSONObject("title")?.optString("rendered").orEmpty()
                val title = Jsoup.parse(rawTitle).text().trim()
                if (link.isBlank() || title.isBlank() || !seen.add(link)) continue
                if (link.contains("how-to-download") || link.contains("anime-shows-list")) continue

                val contentHtml = obj.optJSONObject("content")?.optString("rendered").orEmpty()
                var image: String? = null
                val imgMatch = Regex("""<img[^>]+(?:data-lazy-src|data-src|src)="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(contentHtml)
                if (imgMatch != null) {
                    val src = imgMatch.groupValues[1].trim()
                    if (src.isNotBlank() && !src.startsWith("data:")) {
                        image = resolveUrl("$BASE_URL/", src)
                    }
                }

                list.add(
                    VegaSearchResult(
                        id = "${PROVIDER_ID}_$i",
                        title = title,
                        link = link,
                        imageUrl = image,
                        providerId = PROVIDER_ID
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "WP-JSON parse error: ${e.message}")
        }
        return list
    }

    private fun parseHtmlPosts(html: String): List<VegaSearchResult> {
        val list = mutableListOf<VegaSearchResult>()
        val seen = HashSet<String>()
        try {
            val doc = Jsoup.parse(html, BASE_URL)
            val cards = doc.select("article.herald-lay-b, article.herald-fa-item, article, div.post-item, li.post")
            for ((index, el) in cards.withIndex()) {
                val titleAnchor = el.selectFirst("h1 a[href], h2.entry-title a[href], h2 a[href], h3 a[href], a[rel=bookmark]")
                val a = titleAnchor ?: el.selectFirst("a[href]") ?: continue
                val href = a.attr("abs:href").ifBlank { resolveUrl("$BASE_URL/", a.attr("href")) }
                val title = titleAnchor?.text()?.trim()
                    ?.ifBlank { titleAnchor.attr("title").trim() }
                    ?: el.selectFirst("h1, h2, h3, h4")?.text()?.trim()
                    ?: a.attr("title").trim()
                if (href.isBlank() || title.isBlank() || !seen.add(href)) continue
                if (href.contains("how-to-download") || href.contains("anime-shows-list")) continue

                val img = el.selectFirst("img")
                var image = img?.attr("data-lazy-src")?.ifBlank { null }
                    ?: img?.attr("data-src")?.ifBlank { null }
                    ?: img?.attr("src")?.ifBlank { null }
                if (image != null && image.startsWith("data:")) image = null
                if (image != null) image = resolveUrl("$BASE_URL/", image)

                list.add(
                    VegaSearchResult(
                        id = "${PROVIDER_ID}_$index",
                        title = title,
                        link = href,
                        imageUrl = image,
                        providerId = PROVIDER_ID
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTML parse error: ${e.message}")
        }
        return list
    }

    suspend fun getHomeContent(page: Int = 1): List<VegaSearchResult> = withContext(Dispatchers.IO) {
        val wpUrl = "$BASE_URL/wp-json/wp/v2/posts?page=$page&per_page=15&_fields=id,title,link,content"
        val wpBody = fetchString(wpUrl)
        if (!wpBody.isNullOrBlank()) {
            val parsed = parseWpJsonPosts(wpBody)
            if (parsed.isNotEmpty()) return@withContext parsed
        }
        val htmlUrl = if (page > 1) "$BASE_URL/page/$page/" else "$BASE_URL/"
        val html = fetchString(htmlUrl) ?: return@withContext emptyList()
        parseHtmlPosts(html)
    }

    suspend fun search(query: String, page: Int = 1): List<VegaSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext getHomeContent(page)

        val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
        val wpUrl = "$BASE_URL/wp-json/wp/v2/posts?search=$encoded&page=$page&per_page=15&_fields=id,title,link,content"
        val wpBody = fetchString(wpUrl)
        if (!wpBody.isNullOrBlank()) {
            val parsed = parseWpJsonPosts(wpBody)
            if (parsed.isNotEmpty()) return@withContext parsed
        }

        val htmlUrl = if (page > 1) "$BASE_URL/page/$page/?s=$encoded" else "$BASE_URL/?s=$encoded"
        val html = fetchString(htmlUrl) ?: return@withContext emptyList()
        parseHtmlPosts(html)
    }

    suspend fun getMeta(link: String): VegaMetaResult? = withContext(Dispatchers.IO) {
        val url = if (link.startsWith("http")) link else resolveUrl("$BASE_URL/", link)
        val html = fetchString(url) ?: return@withContext null
        val doc = Jsoup.parse(html, url)

        val title = doc.selectFirst("h1.entry-title, h1.post-title, h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "ToonWorld4All"
        val image = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
            ?: doc.selectFirst(".entry-content img, .post-content img")?.attr("abs:src")
        val synopsis = doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
            ?: doc.selectFirst(".entry-content p")?.text()?.trim()

        val hasEpisodes = doc.select("a[href*=\"archive.toonworld4all\"]").isNotEmpty() ||
            Regex("""(?i)season|episode|\bs\d+""").containsMatchIn(title)
        val quality = Regex("""(?i)\b(480p|720p|1080p|2160p|4K)\b""").find(title)?.value ?: "HD"

        VegaMetaResult(
            title = title,
            synopsis = synopsis,
            image = image,
            poster = image,
            type = if (hasEpisodes) "series" else "movie",
            linkList = listOf(
                VegaLinkList(
                    title = if (hasEpisodes) "Episodes" else "Watch / Download",
                    quality = quality,
                    episodesLink = url
                )
            ),
            webUrl = url
        )
    }

    suspend fun getEpisodes(episodesUrl: String): List<VegaEpisode> = withContext(Dispatchers.IO) {
        val pageUrl = if (episodesUrl.startsWith("http")) episodesUrl else resolveUrl("$BASE_URL/", episodesUrl)
        val html = fetchString(pageUrl) ?: return@withContext emptyList()
        val doc = Jsoup.parse(html, pageUrl)
        val scope = doc.selectFirst(".entry-content, .post-content, article, main") ?: doc

        val episodes = mutableListOf<VegaEpisode>()
        val seen = HashSet<String>()
        val hostRegex = Regex("""(?i)(archive\.toonworld4all|hubcloud|gdflix|gdtot|filepress|streamwish|vidhide)""")

        for (a in scope.select("a[href]")) {
            val href = a.attr("abs:href").ifBlank { resolveUrl(pageUrl, a.attr("href")) }
            if (href.isBlank() || !hostRegex.containsMatchIn(href) || !seen.add(href)) continue

            val epMatch = Regex("""(?i)(\d+)x(\d+)""").find(href)
            val epTitle = if (epMatch != null) {
                "Episode ${epMatch.groupValues[1]}x${epMatch.groupValues[2]}"
            } else {
                a.text().replace(Regex("(?i)watch/download"), "").trim()
                    .ifBlank { "Episode ${episodes.size + 1}" }
            }
            val epNum = epMatch?.groupValues?.get(2)?.toIntOrNull() ?: (episodes.size + 1)
            val seasonNum = epMatch?.groupValues?.get(1)?.toIntOrNull()

            episodes.add(
                VegaEpisode(
                    title = epTitle,
                    link = href,
                    episodeNumber = epNum,
                    seasonNumber = seasonNum
                )
            )
        }
        episodes
    }

    private data class ArchiveUnpackResult(
        val directHostUrls: List<String>,
        val gatedByShortener: Boolean,
        val shortenerUrl: String?
    )

    private suspend fun unpackArchiveLinks(archiveUrl: String): ArchiveUnpackResult {
        val html = fetchString(archiveUrl, "$BASE_URL/")
            ?: return ArchiveUnpackResult(emptyList(), false, null)
        val doc = Jsoup.parse(html, archiveUrl)
        val redirUrls = doc.select("a[href]")
            .mapNotNull { el ->
                val raw = el.attr("href")
                if (raw.contains("/redirect/")) resolveUrl(archiveUrl, raw) else null
            }
            .distinct()
            .take(4)

        val hostUrls = mutableListOf<String>()
        var gated = false
        var shortener: String? = null
        val propsRegex = Regex("""window\.__PROPS__\s*=\s*(\{.*?\});""")

        for (redir in redirUrls) {
            val rHtml = fetchString(redir, archiveUrl) ?: continue
            val m = propsRegex.find(rHtml) ?: continue
            try {
                val props = JSONObject(m.groupValues[1])
                val dest = props.optString("destination").trim()
                val userSystem = props.optString("userSystem").trim()
                val isShortener = userSystem.equals("24hour", ignoreCase = true) ||
                    Regex("""(?i)(shrinki|link1s|rocklinks|droplink|shortxlinks|gplinks)""").containsMatchIn(dest) ||
                    rHtml.contains("blur-[3px]")

                if (isShortener) {
                    gated = true
                    if (shortener == null && dest.isNotBlank()) shortener = dest
                    // Do NOT use link.hidden here: it is a fake randomized placeholder when gated.
                    continue
                }

                val linkObj = props.optJSONObject("link")
                val domain = linkObj?.optString("domain").orEmpty().trimEnd('/')
                val hidden = linkObj?.optString("hidden").orEmpty().trimStart('/')
                if (domain.isNotBlank() && hidden.isNotBlank()) {
                    hostUrls.add("$domain/$hidden")
                } else if (dest.isNotBlank()) {
                    hostUrls.add(dest)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing __PROPS__ from $redir: ${e.message}")
            }
        }
        return ArchiveUnpackResult(hostUrls, gated, shortener)
    }

    suspend fun getStream(link: String): List<VegaStreamResult> = withContext(Dispatchers.IO) {
        val hostUrls = if (link.contains("archive.toonworld4all", ignoreCase = true)) {
            unpackArchiveLinks(link).directHostUrls
        } else {
            listOf(link)
        }

        val results = mutableListOf<VegaStreamResult>()
        val seen = HashSet<String>()

        for (hostUrl in hostUrls) {
            if (Regex("""(?i)\.(mp4|m3u8|mkv)(\?|$)""").containsMatchIn(hostUrl)) {
                if (seen.add(hostUrl)) {
                    val format = when {
                        hostUrl.contains(".m3u8", ignoreCase = true) -> "m3u8"
                        hostUrl.contains(".mkv", ignoreCase = true) -> "mkv"
                        else -> "mp4"
                    }
                    results.add(
                        VegaStreamResult(
                            server = "ToonWorld4All",
                            url = hostUrl,
                            quality = "HD",
                            format = format
                        )
                    )
                }
                continue
            }

            if (hostUrl.contains("hubcloud", ignoreCase = true) || hostUrl.contains("gdflix", ignoreCase = true)) {
                try {
                    val resolved = NuvioHubCloudResolver.resolveStreamUrl(hostUrl, "$BASE_URL/")
                    if (resolved != null && resolved.url.isNotBlank() && seen.add(resolved.url)) {
                        val format = when {
                            resolved.url.contains(".m3u8", ignoreCase = true) -> "m3u8"
                            resolved.url.contains(".mkv", ignoreCase = true) -> "mkv"
                            else -> "mp4"
                        }
                        results.add(
                            VegaStreamResult(
                                server = resolved.name.ifBlank { "ToonWorld4All" },
                                url = resolved.url,
                                quality = resolved.quality.ifBlank { "HD" },
                                format = format,
                                headers = resolved.headers
                            )
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Host resolve failed for $hostUrl: ${e.message}")
                }
            }
        }

        results
    }

    private fun cleanTitleForMatch(rawTitle: String): Pair<String, Int?> {
        val seasonMatch = Regex("""(?i)\b(?:season|s)\s*0*(\d{1,2})\b""").find(rawTitle)
        val season = seasonMatch?.groupValues?.get(1)?.toIntOrNull()

        var clean = rawTitle
            .replace(Regex("""\[[^\]]*]"""), " ")
            .replace(Regex("""(?i)\b(?:season\s*\d+|s\d{1,2}(?:e\d{1,3})?|episodes?|complete|bluray|web-dl|webrip|hdrip|dvdrip|10bit|8bit|hevc|x264|x265|ddp?\s*\d(?:\.\d)?|aac|atmos|multi\s*audio|dual\s*audio|hindi|tamil|telugu|malayalam|bengali|english|japanese|eng|hin|jap|esub|msub|hd|480p|720p|1080p|2160p|4k)\b"""), " ")
            .replace(Regex("""\(\s*\d{4}\s*\)"""), " ")
            .replace(Regex("""[^a-zA-Z0-9]+"""), " ")
            .trim()
        // If there is a subtitle/noise tail separated by multiple spaces, keep main words
        clean = clean.split(Regex("""\s+""")).filter { it.isNotBlank() }.take(6).joinToString(" ")
        return clean to season
    }

    private fun isStrictTitleMatch(wantClean: String, wantSeason: Int?, candidateTitle: String): Boolean {
        val (candClean, candSeason) = cleanTitleForMatch(candidateTitle)
        val stopWords = setOf("the", "and", "for", "with", "from", "all", "new", "movie", "series")
        val wantWords = wantClean.lowercase().split(" ").filter { it.length >= 2 && it !in stopWords }.toSet()
        val candWords = candClean.lowercase().split(" ").filter { it.length >= 2 && it !in stopWords }.toSet()
        if (wantWords.isEmpty() || candWords.isEmpty()) return false

        val overlap = wantWords.intersect(candWords).size.toDouble() / wantWords.size.toDouble()
        if (overlap < 0.75) return false

        // Never silently play a different season when a season number is specified.
        if (wantSeason != null && candSeason != null && wantSeason != candSeason) return false
        return true
    }

    private suspend fun resolveViaHybridFallback(
        rawTitle: String,
        episodeIndex: Int,
        serverUrl: String
    ): List<VegaStreamResult> {
        val (cleanTitle, wantSeason) = cleanTitleForMatch(rawTitle)
        if (cleanTitle.length < 2) return emptyList()

        for (fallbackId in FALLBACK_PROVIDERS) {
            try {
                val hits = VegaProviderClient.search(fallbackId, cleanTitle, serverUrl)
                val match = hits.firstOrNull { isStrictTitleMatch(cleanTitle, wantSeason, it.title) }
                    ?: continue
                val res = VegaProviderClient.resolveFullVegaPlayback(
                    providerId = fallbackId,
                    linkOrQuery = match.link,
                    serverUrl = serverUrl,
                    episodeIndex = episodeIndex
                )
                if (res.success && res.streams.isNotEmpty()) {
                    Log.i(TAG, "Hybrid fallback matched '$cleanTitle' (S${wantSeason ?: "?"}E${episodeIndex + 1}) on $fallbackId")
                    return res.streams.map {
                        it.copy(server = "${it.server} (${fallbackId.replaceFirstChar { c -> c.uppercase() }})")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Hybrid fallback $fallbackId failed for '$cleanTitle': ${e.message}")
            }
        }
        return emptyList()
    }

    suspend fun resolveFullPlayback(
        linkOrQuery: String,
        episodeIndex: Int = 0,
        serverUrl: String = VegaProviderClient.getDefaultServerUrl()
    ): VegaPlaybackResolution = withContext(Dispatchers.IO) {
        val clean = linkOrQuery.trim()
        val targetLink = if (!clean.startsWith("http://", ignoreCase = true) && !clean.startsWith("https://", ignoreCase = true)) {
            search(clean).firstOrNull()?.link ?: return@withContext VegaPlaybackResolution(
                success = false,
                stageReached = "SEARCH_EMPTY",
                errorMessage = "No ToonWorld4All results found for '$clean'"
            )
        } else {
            clean
        }

        val directStreams = getStream(targetLink)
        if (directStreams.isNotEmpty()) {
            return@withContext VegaPlaybackResolution(
                success = true,
                streams = directStreams,
                stageReached = "DIRECT_STREAM"
            )
        }

        val meta = getMeta(targetLink) ?: return@withContext VegaPlaybackResolution(
            success = false,
            stageReached = "META_EMPTY",
            errorMessage = "Could not load ToonWorld4All metadata"
        )

        val epUrl = meta.linkList.firstOrNull()?.episodesLink ?: targetLink
        val episodes = getEpisodes(epUrl)
        val selected = episodes.getOrNull(episodeIndex) ?: episodes.firstOrNull()

        var gatedByShortener = false
        var shortenerUrl: String? = null
        if (selected != null && selected.link.contains("archive.toonworld4all", ignoreCase = true)) {
            val unpacked = unpackArchiveLinks(selected.link)
            gatedByShortener = unpacked.gatedByShortener
            shortenerUrl = unpacked.shortenerUrl
            if (unpacked.directHostUrls.isNotEmpty()) {
                val streams = unpacked.directHostUrls.flatMap { getStream(it) }
                if (streams.isNotEmpty()) {
                    return@withContext VegaPlaybackResolution(
                        success = true,
                        streams = streams,
                        meta = meta,
                        stageReached = "STREAM_FOUND"
                    )
                }
            }
        }

        // Hybrid playback: strictly match the same title + season + episode on AnimeSalt / RareAnimes
        val fallbackStreams = resolveViaHybridFallback(meta.title, episodeIndex, serverUrl)
        if (fallbackStreams.isNotEmpty()) {
            return@withContext VegaPlaybackResolution(
                success = true,
                streams = fallbackStreams,
                meta = meta,
                stageReached = "HYBRID_FALLBACK"
            )
        }

        val reason = if (gatedByShortener) {
            "ToonWorld4All gates this episode behind a 24-hour ad shortener" +
                (if (!shortenerUrl.isNullOrBlank()) " ($shortenerUrl)" else "") +
                ", and no exact title/season match was found on AnimeSalt/RareAnimes."
        } else {
            "Could not resolve a playable stream for ${meta.title}"
        }

        VegaPlaybackResolution(
            success = false,
            meta = meta,
            stageReached = if (gatedByShortener) "SHORTENER_GATED" else "STREAM_EMPTY",
            errorMessage = reason,
            requiresWebView = gatedByShortener
        )
    }
}
