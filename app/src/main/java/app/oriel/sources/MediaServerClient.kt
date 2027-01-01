package app.oriel.sources

import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Pure REST client for Butterfly-MediaServer (https://github.com/Morningstar-1-star/Butterfly-MediaServer).
 * Uses a dedicated cookie-free OkHttpClient so YouTube credentials never leave YouTube hosts.
 */
class MediaServerClient(
    private val config: SourcesConfig,
    baseClient: OkHttpClient = ExternalStreams.newCookieFreeClient(),
) {
    private val http: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun getText(path: String): String = withContext(Dispatchers.IO) {
        val prefs = config.current
        val url = "${prefs.cleanBaseUrl}$path"
        val req = Request.Builder().url(url).apply {
            if (prefs.appKey.isNotBlank()) header("x-app-key", prefs.appKey.trim())
            header("Accept", "application/json")
        }.build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                val msg = runCatching {
                    (json.parseToJsonElement(body) as? JsonObject)?.str("error")
                }.getOrNull() ?: "HTTP ${resp.code}"
                throw IOException(msg)
            }
            body
        }
    }

    private suspend fun getJson(path: String): JsonElement = json.parseToJsonElement(getText(path))

    suspend fun checkStatus(): ServerStatus = runCatching {
        val healthOk = runCatching { getJson("/health") }.isSuccess
        val statusObj = runCatching { getJson("/status") as? JsonObject }.getOrNull()
        val providersCount = runCatching { fetchProviders().size }.getOrDefault(0)
        if (!healthOk && statusObj == null) {
            return@runCatching ServerStatus(false, "Server unreachable (may be waking up on Render)")
        }
        ServerStatus(
            online = true,
            message = "Connected to ${config.current.cleanBaseUrl}",
            ytdlpReady = statusObj?.bool("ytdlpInstalled") == true,
            tmdbReady = statusObj?.bool("tmdbKey") == true,
            nuvioReady = statusObj?.bool("nuvioInstalled") == true,
            sextbReady = statusObj?.bool("sextbEnabled") ?: true,
            providerCount = providersCount,
        )
    }.getOrElse { e ->
        ServerStatus(false, e.message ?: "Connection failed")
    }

    suspend fun fetchProviders(): List<SourceProvider> {
        val root = runCatching { getJson("/providers") }.getOrNull() ?: return DEFAULT_PROVIDERS
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> root["providers"] as? JsonArray ?: root["data"] as? JsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val parsed = arr.mapNotNull { elem ->
            when (elem) {
                is JsonObject -> {
                    val id = elem.str("id") ?: elem.str("value") ?: elem.str("name") ?: return@mapNotNull null
                    val name = elem.str("displayName") ?: elem.str("name") ?: elem.str("title") ?: id
                    val cat = elem.str("category") ?: elem.str("type") ?: "Movies/TV"
                    if (elem.bool("isDisabled") == true) return@mapNotNull null
                    SourceProvider(id, name, cat)
                }
                else -> elem.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let { SourceProvider(it, it) }
            }
        }
        val preferred = listOf("4khdhub", "hdhub4u", "olamovies", "mod", "vega", "drive")
        val sorted = parsed.sortedWith(compareBy({ val i = preferred.indexOf(it.id.lowercase()); if (i >= 0) i else 99 }, { it.name.lowercase() }))
        return sorted.ifEmpty { DEFAULT_PROVIDERS }
    }

    suspend fun tmdbTrending(): List<SourceMediaItem> {
        val root = getJson("/tmdb/trending/all/week") as? JsonObject ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { parseTmdbItem(it as? JsonObject ?: return@mapNotNull null) }
    }

    suspend fun tmdbSearch(query: String): List<SourceMediaItem> {
        val root = getJson("/tmdb/search/multi?query=${enc(query)}") as? JsonObject ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { parseTmdbItem(it as? JsonObject ?: return@mapNotNull null) }
    }

    private fun parseTmdbItem(o: JsonObject): SourceMediaItem? {
        val mediaType = o.str("media_type") ?: if (o.str("first_air_date") != null) "tv" else "movie"
        if (mediaType == "person") return null
        val tmdbId = o.str("id") ?: return null
        val title = o.str("title") ?: o.str("name") ?: return null
        val year = (o.str("release_date") ?: o.str("first_air_date")).orEmpty().take(4)
        val poster = o.str("backdrop_path") ?: o.str("poster_path")
        val rating = o.str("vote_average")?.toFloatOrNull()?.takeIf { it > 0f }?.let { "%.1f".format(it) }
        val subtitle = listOfNotNull(if (mediaType == "tv") "Series" else "Movie", year.ifBlank { null }, rating?.let { "★ $it" }).joinToString(" · ")
        return SourceMediaItem(
            id = "tmdb:$mediaType:$tmdbId",
            provider = "unified",
            title = title,
            image = poster?.let { "https://image.tmdb.org/t/p/w780$it" },
            subtitle = subtitle,
            type = mediaType,
            tmdbId = tmdbId,
        )
    }

    suspend fun searchProvider(provider: String, query: String, page: Int = 1): List<SourceMediaItem> {
        val root = getJson("/search/${enc(provider)}?q=${enc(query)}&page=$page")
        val arr = extractArray(root, "results", "items", "data", "posts")
        return arr.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val title = o.str("title") ?: o.str("name") ?: return@mapNotNull null
            val link = o.str("link") ?: o.str("url") ?: o.str("href") ?: return@mapNotNull null
            val img = o.str("image") ?: o.str("poster") ?: o.str("thumbnail")
            val type = (o.str("type") ?: "movie").lowercase()
            SourceMediaItem(
                id = "$provider:${link.hashCode()}",
                provider = provider,
                title = title,
                link = link,
                image = img,
                subtitle = o.str("quality") ?: provider,
                type = if (type.contains("series") || type.contains("tv")) "series" else "movie",
            )
        }
    }

    suspend fun fetchEpisodes(provider: String, link: String): List<SourceEpisode> {
        val meta = runCatching { getJson("/meta/${enc(provider)}?link=${enc(link)}") as? JsonObject }.getOrNull()
        val directList = meta?.let { extractArray(it, "episodes", "linkList") }.orEmpty()
        val parsedMeta = directList.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val epLink = o.str("episodesLink") ?: o.str("link") ?: o.str("url") ?: return@mapNotNull null
            val title = o.str("title") ?: o.str("name") ?: "Episode"
            if (o.str("episodesLink") != null) {
                return@mapNotNull SourceEpisode("SEASON:$title", epLink)
            }
            SourceEpisode(title, epLink)
        }
        val firstSeason = parsedMeta.firstOrNull { it.title.startsWith("SEASON:") }
        val targetEpisodes = if (firstSeason != null) {
            val epsJson = runCatching { getJson("/episodes/${enc(provider)}?url=${enc(firstSeason.link)}") }.getOrNull()
            val arr = epsJson?.let { extractArray(it, "episodes", "items", "data") }.orEmpty()
            arr.mapNotNull { elem ->
                val o = elem as? JsonObject ?: return@mapNotNull null
                val epLink = o.str("link") ?: o.str("url") ?: return@mapNotNull null
                SourceEpisode(o.str("title") ?: o.str("name") ?: "Episode", epLink)
            }
        } else {
            parsedMeta
        }
        return targetEpisodes
    }

    suspend fun resolveProviderStreams(provider: String, link: String, type: String): List<SourceStreamOption> {
        val path = "/resolve/${enc(provider)}?link=${enc(link)}&type=${enc(type)}&episodeIndex=0&tryAll=true"
        val root = runCatching { getJson(path) }.getOrElse {
            getJson("/stream/${enc(provider)}?link=${enc(link)}&type=${enc(type)}")
        }
        return parseStreams(root, provider)
    }

    suspend fun resolveUnified(item: SourceMediaItem, season: Int = 1, episode: Int = 1): List<SourceStreamOption> {
        val tmdbId = item.tmdbId ?: return resolveProviderStreams(item.provider, item.link, item.type)
        val q = buildString {
            append("/unified?tmdbId=").append(enc(tmdbId))
            append("&type=").append(if (item.type == "tv" || item.type == "series") "tv" else "movie")
            append("&title=").append(enc(item.title))
            if (item.type == "tv" || item.type == "series") {
                append("&season=").append(season).append("&episode=").append(episode)
            }
        }
        return parseStreams(getJson(q), "Unified")
    }

    suspend fun ytdlpSearch(query: String, source: String = "youtube"): List<SourceMediaItem> {
        val root = getJson("/ytdlp/search?q=${enc(query)}&source=${enc(source)}&limit=20")
        val arr = extractArray(root, "results", "entries")
        return arr.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val url = o.str("url") ?: return@mapNotNull null
            val title = o.str("title") ?: url
            SourceMediaItem(
                id = "ytdlp:${o.str("id") ?: url.hashCode()}",
                provider = "ytdlp",
                title = title,
                link = url,
                image = o.str("thumbnail"),
                subtitle = o.str("uploader") ?: source,
                type = "video",
            )
        }
    }

    suspend fun ytdlpExtract(url: String): List<SourceStreamOption> {
        val root = getJson("/ytdlp/extract?url=${enc(url)}") as? JsonObject ?: return emptyList()
        val ipBound = root.bool("ipBound") == true
        val channelName = root.str("uploader")
        val description = root.str("description")
        val viewsText = root.str("viewCount")?.toLongOrNull()?.takeIf { it > 0 }?.let { "${app.oriel.util.Format.compact(it)} views" }
        val likesText = root.str("likeCount")?.toLongOrNull()?.takeIf { it > 0 }?.let(app.oriel.util.Format::compact)
        val publishedText = root.str("uploadDate")?.takeIf { it.length == 8 }?.let { "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}" }
        val durationSec = root.int("duration")
        val tags = (root["tags"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val out = mutableListOf<SourceStreamOption>()
        (root["best"] as? JsonObject)?.let { best ->
            best.str("url")?.let { u ->
                val note = if (ipBound) " (server-IP bound)" else ""
                out += SourceStreamOption(
                    "Best$note", u, best.int("height")?.let { "${it}p" } ?: "Best",
                    ExternalStreams.looksLikeHls(u), best.headersMap(),
                    channelName = channelName, description = description,
                    viewsText = viewsText, likesText = likesText, publishedText = publishedText,
                    durationSec = durationSec, tags = tags,
                )
            }
        }
        (root["formats"] as? JsonArray)?.forEach { elem ->
            val f = elem as? JsonObject ?: return@forEach
            val u = f.str("url") ?: return@forEach
            if (f.bool("hasVideo") == false && f.bool("hasAudio") == false) return@forEach
            if (out.any { it.url == u }) return@forEach
            val q = f.int("height")?.let { "${it}p" } ?: if (f.bool("hasAudio") == true && f.bool("hasVideo") != true) "Audio" else "Stream"
            val tag = buildString {
                append(f.str("ext") ?: "mp4")
                if (f.bool("hasVideo") == true && f.bool("hasAudio") == false) append(" · video only")
            }
            out += SourceStreamOption(
                tag, u, q, ExternalStreams.looksLikeHls(u) || f.str("protocol")?.contains("m3u8") == true, f.headersMap(),
                channelName = channelName, description = description,
                viewsText = viewsText, likesText = likesText, publishedText = publishedText,
                durationSec = durationSec, tags = tags,
            )
        }
        return out.take(20)
    }

    suspend fun sextbFeed(page: Int = 1): List<SourceMediaItem> {
        val root = getJson("/sextb/feed?page=$page")
        return parseSextbList(root)
    }

    suspend fun sextbSearch(query: String, page: Int = 1): List<SourceMediaItem> {
        val root = getJson("/sextb/search?q=${enc(query)}&page=$page")
        return parseSextbList(root)
    }

    private fun parseSextbList(root: JsonElement): List<SourceMediaItem> {
        val arr = extractArray(root, "items", "results", "videos", "data")
        return arr.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val title = o.str("title") ?: o.str("name") ?: return@mapNotNull null
            val link = o.str("url") ?: o.str("link") ?: o.str("href") ?: return@mapNotNull null
            SourceMediaItem(
                id = "sextb:${link.hashCode()}",
                provider = "sextb",
                title = title,
                link = link,
                image = o.str("thumbnail") ?: o.str("image") ?: o.str("poster"),
                subtitle = o.str("duration") ?: "Sextb",
                type = "video",
            )
        }
    }

    suspend fun resolveSextb(url: String): List<SourceStreamOption> {
        val root = getJson("/sextb/resolve?url=${enc(url)}")
        val options = parseStreams(root, "Sextb", proxyFallbackBase = config.current.cleanBaseUrl)
        val pageDurationSec = (root as? JsonObject)?.int("durationSec")
        return if (pageDurationSec != null && pageDurationSec >= 20 * 60) {
            options.filter { it.durationSec == null || it.durationSec >= (pageDurationSec * 0.55).toInt() }
        } else options
    }

    private fun parseStreams(root: JsonElement, fallbackName: String, proxyFallbackBase: String? = null): List<SourceStreamOption> {
        val arr = extractArray(root, "streams", "sources", "links", "data")
        val out = mutableListOf<SourceStreamOption>()
        arr.forEach { elem ->
            val o = elem as? JsonObject ?: return@forEach
            val rawUrl = o.str("hlsProxyUrl") ?: o.str("proxyUrl") ?: o.str("link") ?: o.str("url") ?: return@forEach
            val finalUrl = if (rawUrl.startsWith("/") && proxyFallbackBase != null) "$proxyFallbackBase$rawUrl" else rawUrl
            if (!finalUrl.startsWith("http://") && !finalUrl.startsWith("https://")) return@forEach
            val quality = o.str("quality") ?: o.str("label") ?: "Auto"
            val server = o.str("server") ?: o.str("name") ?: o.str("provider") ?: fallbackName
            val type = o.str("type").orEmpty().lowercase()
            val isHls = type == "m3u8" || type == "hls" || ExternalStreams.looksLikeHls(finalUrl)
            out += SourceStreamOption(
                server = server,
                url = finalUrl,
                quality = quality,
                isHls = isHls,
                headers = o.headersMap(),
                durationSec = o.int("durationSec")
            )
        }
        return out.distinctBy { it.url }
    }

    private fun extractArray(root: JsonElement, vararg keys: String): JsonArray {
        if (root is JsonArray) return root
        if (root is JsonObject) {
            keys.forEach { k -> (root[k] as? JsonArray)?.let { return it } }
        }
        return JsonArray(emptyList())
    }

    private fun JsonObject.str(key: String): String? = runCatching { this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } }.getOrNull()
    private fun JsonObject.int(key: String): Int? = runCatching { this[key]?.jsonPrimitive?.intOrNull }.getOrNull()
    private fun JsonObject.bool(key: String): Boolean? = runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull()
    private fun JsonObject.headersMap(): Map<String, String> = (this["headers"] as? JsonObject)?.mapNotNull { (k, v) ->
        runCatching { v.jsonPrimitive.contentOrNull?.let { k to it } }.getOrNull()
    }?.toMap().orEmpty()

    companion object {
        val DEFAULT_PROVIDERS = listOf(
            SourceProvider("moviesmod", "MoviesMod", "Movies/TV"),
            SourceProvider("olamovies", "OlaMovies", "Movies/TV"),
            SourceProvider("bilibili", "Bilibili", "Video"),
            SourceProvider("dailymotion", "Dailymotion", "Video"),
            SourceProvider("archiveorg", "Archive.org", "Video"),
            SourceProvider("sextb", "Sextb", "18+"),
            SourceProvider("pornhub", "Pornhub", "18+"),
            SourceProvider("xhamster", "xHamster", "18+"),
            SourceProvider("eporner", "Eporner", "18+"),
            SourceProvider("beeg", "Beeg", "18+"),
        )
    }
}
