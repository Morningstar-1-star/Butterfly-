package com.example.vega

import android.util.Log
import com.example.extractor.nuvio.NuvioHubCloudResolver
import com.example.util.NetworkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * On-device ToonWorld4All provider.
 * Runs directly on the user's phone IP because toonworld4all.me blocks
 * Render and Cloudflare Worker datacenter IPs with HTTP 403.
 */
object ToonWorld4AllProvider {
    private const val TAG = "ToonWorld4AllProvider"
    const val PROVIDER_ID = "toonworld4all"
    const val BASE_URL = "https://toonworld4all.me"

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val client: OkHttpClient = NetworkManager.scraperClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun fetchString(url: String, referer: String = "$BASE_URL/"): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_UA)
                .header("Accept", "text/html,application/json,application/xhtml+xml,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", referer)
                .build()
            client.newCall(req).execute().use { resp ->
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
            for ((index, el) in doc.select("article").withIndex()) {
                val a = el.selectFirst("a[href]") ?: continue
                val href = a.attr("abs:href").ifBlank { resolveUrl("$BASE_URL/", a.attr("href")) }
                val title = el.selectFirst("h1, h2, h3, h4")?.text()?.trim()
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

    private fun unpackArchiveLinks(archiveUrl: String): List<String> {
        val html = fetchString(archiveUrl, "$BASE_URL/") ?: return emptyList()
        val doc = Jsoup.parse(html, archiveUrl)
        val redirUrls = doc.select("a[href]")
            .mapNotNull { el ->
                val raw = el.attr("href")
                if (raw.contains("/redirect/")) resolveUrl(archiveUrl, raw) else null
            }
            .distinct()
            .take(6)

        val hostUrls = mutableListOf<String>()
        val propsRegex = Regex("""window\.__PROPS__\s*=\s*(\{.*?\});""")
        for (redir in redirUrls) {
            val rHtml = fetchString(redir, archiveUrl) ?: continue
            val m = propsRegex.find(rHtml) ?: continue
            try {
                val props = JSONObject(m.groupValues[1])
                val linkObj = props.optJSONObject("link")
                val domain = linkObj?.optString("domain").orEmpty().trimEnd('/')
                val hidden = linkObj?.optString("hidden").orEmpty().trimStart('/')
                if (domain.isNotBlank() && hidden.isNotBlank()) {
                    hostUrls.add("$domain/$hidden")
                } else {
                    val dest = props.optString("destination").trim()
                    if (dest.isNotBlank()) hostUrls.add(dest)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing __PROPS__ from $redir: ${e.message}")
            }
        }
        return hostUrls
    }

    suspend fun getStream(link: String): List<VegaStreamResult> = withContext(Dispatchers.IO) {
        val hostUrls = if (link.contains("archive.toonworld4all", ignoreCase = true)) {
            unpackArchiveLinks(link)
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

    suspend fun resolveFullPlayback(
        linkOrQuery: String,
        episodeIndex: Int = 0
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
            ?: return@withContext VegaPlaybackResolution(
                success = false,
                meta = meta,
                stageReached = "EPISODES_EMPTY",
                errorMessage = "No episodes found on ToonWorld4All"
            )

        val streams = getStream(selected.link)
        if (streams.isNotEmpty()) {
            VegaPlaybackResolution(
                success = true,
                streams = streams,
                meta = meta,
                stageReached = "STREAM_FOUND"
            )
        } else {
            VegaPlaybackResolution(
                success = false,
                meta = meta,
                stageReached = "STREAM_EMPTY",
                errorMessage = "Could not resolve playable stream from ${selected.title}"
            )
        }
    }
}
