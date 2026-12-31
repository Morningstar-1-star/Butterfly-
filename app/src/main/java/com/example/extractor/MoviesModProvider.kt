package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.util.SecureDnsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Self-contained on-device MoviesMod extractor (DoH-aware, zero Render dependency).
 * Supports catalog browsing, paginated search, and resolving post download links
 * (hubcloud, driveseed, modrefer, fastdl, pixeldrain, fsl, direct mp4/mkv/m3u8).
 */
object MoviesModProvider {
    private const val TAG = "MoviesModProvider"
    const val PROVIDER_ID = "moviesmod"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val DOMAINS = listOf(
        "https://moviesmod.chat",
        "https://moviesmod.ceo",
        "https://moviesmod.bot",
        "https://moviesmod.day",
        "https://moviesmod.zip",
        "https://moviesmod.info",
        "https://moviesmod.plus",
        "https://moviesmod.town",
        "https://moviesmod.red",
        "https://moviesmod.kids",
    )

    @Volatile
    private var activeDomain: String? = null

    @Volatile
    private var remoteDomainsFetched = false

    @Volatile
    private var remoteDomains: List<String> = emptyList()

    private val httpClient: OkHttpClient by lazy {
        com.example.util.NetworkManager.scraperClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun refreshRemoteDomain(): String? {
        if (remoteDomainsFetched) return remoteDomains.firstOrNull()
        remoteDomainsFetched = true
        return runCatching {
            val req = Request.Builder()
                .url("https://raw.githubusercontent.com/Zenda-Cross/vega-providers/refs/heads/main/urls.json")
                .header("User-Agent", UA)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = org.json.JSONObject(resp.body.string())
                val u = json.optJSONObject("Moviesmod")?.optString("url")?.trim()?.trimEnd('/')
                if (!u.isNullOrBlank() && u.startsWith("http")) {
                    remoteDomains = listOf(u)
                    u
                } else null
            }
        }.getOrNull()
    }

    private fun mediaServerFallbackList(context: Context?, query: String?, limit: Int): List<VideoItem> {
        val base = context?.let {
            runCatching { app.oriel.sources.SourcesConfig(it).current.cleanBaseUrl }.getOrNull()
        }?.takeIf { it.startsWith("http") } ?: app.oriel.sources.SourcesPrefs.DEFAULT_SERVER_URL
        val q = query?.trim().orEmpty()
        val enc = { s: String -> URLEncoder.encode(s, StandardCharsets.UTF_8.toString()) }
        val url = if (q.isNotBlank()) "$base/tmdb/search/multi?query=${enc(q)}" else "$base/tmdb/trending/all/week"
        return runCatching {
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val arr = org.json.JSONObject(resp.body.string()).optJSONArray("results") ?: return@use emptyList()
                val out = ArrayList<VideoItem>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val mt = o.optString("media_type").ifBlank { if (o.has("first_air_date")) "tv" else "movie" }
                    if (mt == "person") continue
                    val tmdbId = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val title = o.optString("title").ifBlank { o.optString("name") }.takeIf { it.isNotBlank() } ?: continue
                    val year = o.optString("release_date").ifBlank { o.optString("first_air_date") }.take(4)
                    val imgPath = o.optString("backdrop_path").ifBlank { o.optString("poster_path") }
                    val thumb = if (imgPath.isNotBlank()) "https://image.tmdb.org/t/p/w780$imgPath" else null
                    val desc = o.optString("overview").takeIf { it.isNotBlank() }
                    out += VideoItem(
                        id = "mmtmdb:$mt:$tmdbId:${enc(title)}",
                        title = if (year.isNotBlank()) "$title ($year)" else title,
                        uploaderName = "MoviesMod · ${if (mt == "tv") "Series" else "Movie"}",
                        uploaderUrl = "mmtmdb:$mt:$tmdbId:${enc(title)}",
                        thumbnailUrl = thumb,
                        description = desc,
                        providerId = PROVIDER_ID,
                    )
                    if (out.size >= limit) break
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun resolveViaMediaServerUnified(target: String, context: Context?): StreamData? {
        val parts = target.removePrefix("mmtmdb:").split(":", limit = 3)
        val mt = parts.getOrNull(0).orEmpty().ifBlank { "movie" }
        val tmdbId = parts.getOrNull(1).orEmpty()
        val title = runCatching { java.net.URLDecoder.decode(parts.getOrNull(2).orEmpty(), "UTF-8") }.getOrDefault("Movie")
        if (tmdbId.isBlank()) return null
        val base = context?.let {
            runCatching { app.oriel.sources.SourcesConfig(it).current.cleanBaseUrl }.getOrNull()
        }?.takeIf { it.startsWith("http") } ?: app.oriel.sources.SourcesPrefs.DEFAULT_SERVER_URL
        val enc = { s: String -> URLEncoder.encode(s, StandardCharsets.UTF_8.toString()) }
        val extra = if (mt == "tv") "&season=1&episode=1" else ""
        val url = "$base/unified?tmdbId=${enc(tmdbId)}&type=$mt&title=${enc(title)}$extra"
        return runCatching {
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val arr = org.json.JSONObject(resp.body.string()).optJSONArray("streams") ?: return@use null
                val opts = ArrayList<PlayableStreamOption>()
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    val link = s.optString("link").ifBlank { s.optString("url") }
                    if (!link.startsWith("http")) continue
                    val server = s.optString("server").ifBlank { "MediaServer" }
                    val q = s.optString("quality").ifBlank { "HD" }
                    val fmt = s.optString("type").ifBlank { if (link.contains(".m3u8", true)) "m3u8" else if (link.contains(".mkv", true)) "mkv" else "mp4" }
                    opts += PlayableStreamOption(
                        qualityLabel = q,
                        format = fmt,
                        isMuxed = true,
                        videoUrl = link,
                        providerType = ProviderType.DIRECT,
                        sourceName = "MoviesMod ($server)",
                    )
                }
                if (opts.isEmpty()) return@use null
                val best = opts.first()
                StreamData(
                    videoId = target,
                    videoUrl = best.videoUrl.orEmpty(),
                    title = title,
                    channelName = "MoviesMod",
                    availableStreamOptions = opts,
                    selectedStreamOption = best,
                    providerId = PROVIDER_ID,
                    providerType = ProviderType.DIRECT,
                )
            }
        }.getOrNull()
    }

    private fun fetchHtml(url: String, referer: String? = null): Pair<String, String>? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .apply { if (!referer.isNullOrBlank()) header("Referer", referer) }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body.string()
                if (body.length < 300 || body.contains("Just a moment...", ignoreCase = true)) return@use null
                resp.request.url.toString() to body
            }
        }.getOrNull()
    }

    private fun resolveWorkingDomain(): String? {
        activeDomain?.let { cached ->
            if (fetchHtml(cached) != null) return cached
        }
        val allDomains = buildList {
            refreshRemoteDomain()?.let(::add)
            addAll(DOMAINS)
        }.distinct()
        for (domain in allDomains) {
            val res = fetchHtml(domain)
            if (res != null) {
                val base = runCatching {
                    val u = java.net.URI(res.first)
                    "${u.scheme}://${u.host}"
                }.getOrDefault(domain)
                activeDomain = base
                return base
            }
        }
        return null
    }

    private fun parseListing(html: String, baseUrl: String, limit: Int): List<VideoItem> {
        val doc = Jsoup.parse(html, baseUrl)
        val seen = HashSet<String>()
        val out = ArrayList<VideoItem>()
        val cards = doc.select("article.latestPost, article, .post-item, .post-cards .post")
        for (card in cards) {
            val linkEl = card.selectFirst("h2 a, h3 a, .title a, a[href]") ?: continue
            val href = linkEl.attr("abs:href").trim()
            if (!href.startsWith("http") || href in seen) continue
            val title = (linkEl.attr("title").ifBlank { linkEl.text() })
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (title.length < 3) continue
            val img = card.selectFirst("img")
            val rawThumb = img?.attr("abs:data-src")?.ifBlank { null }
                ?: img?.attr("abs:data-lazy-src")?.ifBlank { null }
                ?: img?.attr("abs:src")?.ifBlank { null }
                ?: img?.attr("srcset")?.substringBefore(" ")?.trim()?.ifBlank { null }
            val thumb = rawThumb?.let {
                when {
                    it.startsWith("//") -> "https:$it"
                    it.startsWith("http://") -> "https://" + it.removePrefix("http://")
                    it.startsWith("http") -> it
                    else -> null
                }
            }
            seen += href
            out += VideoItem(
                id = href,
                title = title,
                uploaderName = "MoviesMod",
                uploaderUrl = href,
                thumbnailUrl = thumb,
                providerId = PROVIDER_ID,
            )
            if (out.size >= limit) break
        }
        return out
    }

    suspend fun getHome(page: Int = 1, limit: Int = 40, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        val domain = resolveWorkingDomain()
        if (domain != null) {
            val url = if (page <= 1) "$domain/" else "$domain/page/$page/"
            val res = fetchHtml(url, domain)
            if (res != null) {
                val parsed = parseListing(res.second, res.first, limit)
                if (parsed.isNotEmpty()) return@withContext parsed
            }
        }
        mediaServerFallbackList(context, null, limit)
    }

    suspend fun search(query: String, limit: Int = 40, page: Int = 1, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext getHome(page, limit, context)
        val domain = resolveWorkingDomain()
        if (domain != null) {
            val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.toString())
            val url = if (page <= 1) "$domain/?s=$encoded" else "$domain/page/$page/?s=$encoded"
            val res = fetchHtml(url, domain)
            if (res != null) {
                val parsed = parseListing(res.second, res.first, limit)
                if (parsed.isNotEmpty()) return@withContext parsed
            }
        }
        mediaServerFallbackList(context, clean, limit)
    }

    suspend fun getStreamData(targetUrl: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val url = targetUrl.trim()
        if (url.startsWith("mmtmdb:")) {
            return@withContext resolveViaMediaServerUnified(url, context)
        }
        if (!url.startsWith("http")) return@withContext null
        val pageRes = fetchHtml(url) ?: return@withContext null
        val doc = Jsoup.parse(pageRes.second, pageRes.first)
        val pageTitle = doc.selectFirst("h1, .single-title, title")?.text()
            ?.replace(Regex("""\s*-\s*MoviesMod.*""", RegexOption.IGNORE_CASE), "")
            ?.trim().orEmpty().ifBlank { "MoviesMod Video" }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.startsWith("http") }

        val candidateLinks = doc.select(
            "a[href*=/archives/], a[href*=/links/], a[href*=modrefer], a[href*=driveseed], " +
                "a[href*=hubcloud], a[href*=fastdl], a[href*=pixeldrain], a[href*=.m3u8], a[href*=.mp4], a[href*=.mkv], a.maxbutton"
        ).mapNotNull { el ->
            val href = el.attr("abs:href").trim()
            if (!href.startsWith("http")) return@mapNotNull null
            val label = "${el.text()} ${el.parent()?.text().orEmpty()}".take(160)
            href to label
        }.distinctBy { it.first }.take(10)

        val options = ArrayList<PlayableStreamOption>()
        for ((link, label) in candidateLinks) {
            val quality = when {
                label.contains("2160", true) || label.contains("4k", true) -> "4K"
                label.contains("1080", true) -> "1080p"
                label.contains("720", true) -> "720p"
                label.contains("480", true) -> "480p"
                else -> "HD"
            }
            val direct = resolveHoster(link, pageRes.first, depth = 0)
            if (direct != null) {
                options += PlayableStreamOption(
                    qualityLabel = quality,
                    format = if (direct.contains(".m3u8", true)) "m3u8" else if (direct.contains(".mkv", true)) "mkv" else "mp4",
                    isMuxed = true,
                    videoUrl = direct,
                    providerType = ProviderType.SCRAPER,
                    headers = mapOf("User-Agent" to UA, "Referer" to pageRes.first),
                    sourceName = "MoviesMod",
                )
            }
            if (options.size >= 5) break
        }
        if (options.isEmpty()) {
            Log.w(TAG, "No direct stream links resolved for $url")
            return@withContext null
        }
        val best = options.first()
        StreamData(
            videoId = url,
            videoUrl = best.videoUrl.orEmpty(),
            title = pageTitle,
            channelName = "MoviesMod",
            thumbnailUrl = poster,
            availableStreamOptions = options,
            selectedStreamOption = best,
            providerId = PROVIDER_ID,
            providerType = ProviderType.SCRAPER,
            headers = best.headers,
        )
    }

    private fun resolveHoster(url: String, referer: String, depth: Int): String? {
        if (depth > 3) return null
        val lower = url.lowercase()
        if (isDirectMedia(lower)) return url

        // Pixeldrain direct file endpoint
        Regex("""pixeldrain\.com/u/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.getOrNull(1)?.let { id ->
            return "https://pixeldrain.com/api/file/$id"
        }

        val page = fetchHtml(url, referer) ?: return null
        val finalUrl = page.first
        val html = page.second
        if (isDirectMedia(finalUrl.lowercase())) return finalUrl

        val doc = Jsoup.parse(html, finalUrl)
        // Direct download buttons on driveseed / hubcloud / fsl / fastdl
        val directAnchors = doc.select("a[href]")
            .mapNotNull { it.attr("abs:href").trim().takeIf { h -> h.startsWith("http") } }
        directAnchors.firstOrNull { isDirectMedia(it.lowercase()) }?.let { return it }
        directAnchors.firstOrNull { h ->
            h.contains("fsl", true) || h.contains("pixeldrain.com/api/file/", true) ||
                h.contains("workers.dev", true) && (h.contains(".mkv", true) || h.contains(".mp4", true) || h.contains("download", true))
        }?.let { return it }

        // Regex fallback for embedded m3u8/mp4/mkv in scripts
        Regex("""https?://[^\s"'<>]+?\.(?:m3u8|mp4|mkv)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)
            .find(html)?.value?.let { return it }

        // Follow one hop through modrefer / driveseed / hubcloud / archives / links
        val nextHop = directAnchors.firstOrNull { h ->
            h != url && h != finalUrl && (
                h.contains("hubcloud", true) || h.contains("driveseed", true) ||
                    h.contains("fastdl", true) || h.contains("pixeldrain.com/u/", true) ||
                    h.contains("modrefer", true) || h.contains("driveleech", true)
                )
        }
        return if (nextHop != null) resolveHoster(nextHop, finalUrl, depth + 1) else null
    }

    private fun isDirectMedia(lower: String): Boolean {
        val path = lower.substringBefore('?')
        return path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".m3u8") ||
            lower.contains("pixeldrain.com/api/file/")
    }
}
