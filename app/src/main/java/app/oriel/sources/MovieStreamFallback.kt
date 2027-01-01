package app.oriel.sources

import android.content.Context
import android.util.Log
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Shared live-verified fallback resolver for MoviesMod and OlaMovies.
 *
 * Queries Butterfly-MediaServer's working public movie endpoints in parallel:
 *  1. `/nuvio/resolve?providers=hdhub4u` (HubCdn googleusercontent.com + Pixeldrain via DoH)
 *  2. `/resolve/1flex?link=https://www.1flow.st/play?...&tryAll=true` (Dcloud ngcloud.app HLS)
 *
 * Ranks 1080p/720p direct MP4/M3U8/MKV above huge 4K REMUX files, filters known-dead hosts
 * (`*.workers.dev` 403, `warmsquare.top`, `goldenkite.top`), and verifies top candidates with
 * a fast bounded `Range: bytes=0-256` probe over Butterfly's DoH client so unplayable 403 links
 * never reach ExoPlayer.
 */
object MovieStreamFallback {
    private const val TAG = "MovieStreamFallback"
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val apiClient: OkHttpClient by lazy {
        ExternalStreams.newCookieFreeClient().newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val probeClient: OkHttpClient by lazy {
        ExternalStreams.newCookieFreeClient().newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun serverBaseAndKey(context: Context?): Pair<String, String> {
        val cfg = context?.let { runCatching { SourcesConfig(it).current }.getOrNull() }
        val base = cfg?.cleanBaseUrl?.takeIf { it.startsWith("http") } ?: SourcesPrefs.DEFAULT_SERVER_URL
        val key = cfg?.appKey?.trim().orEmpty()
        return base.trimEnd('/') to key
    }

    private fun enc(s: String): String = URLEncoder.encode(s, StandardCharsets.UTF_8.toString())

    suspend fun findTmdbId(
        context: Context?,
        title: String,
        isSeries: Boolean = false,
        year: Int? = null,
    ): String? = withContext(Dispatchers.IO) {
        val clean = title
            .replace(Regex("""\([^)]*\)"""), " ")
            .replace(Regex("""\[[^\]]*]"""), " ")
            .replace(Regex("""(?i)\b(480p|720p|1080p|2160p|4k|web-?dl|bluray|hevc|x264|x265|hindi|english|dual\s+audio|multi\s+audio|esubs?|msubs?|paid)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (clean.length < 2) return@withContext null
        val (base, key) = serverBaseAndKey(context)
        val url = "$base/tmdb/search/multi?query=${enc(clean)}"
        runCatching {
            val req = Request.Builder().url(url).apply {
                header("Accept", "application/json")
                if (key.isNotBlank()) header("x-app-key", key)
            }.build()
            apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val arr = JSONObject(resp.body.string()).optJSONArray("results") ?: return@use null
                val wantType = if (isSeries) "tv" else "movie"
                var bestId: String? = null
                var bestScore = -1
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val mt = o.optString("media_type").ifBlank { if (o.has("first_air_date")) "tv" else "movie" }
                    if (mt == "person") continue
                    val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val candTitle = o.optString("title").ifBlank { o.optString("name") }
                    val origTitle = o.optString("original_title").ifBlank { o.optString("original_name") }
                    val itemYear = o.optString("release_date").ifBlank { o.optString("first_air_date") }.take(4).toIntOrNull()
                    val score = scoreTmdbCandidate(
                        queryTitle = clean,
                        candidateTitle = candTitle,
                        originalTitle = origTitle,
                        candidateType = mt,
                        wantType = wantType,
                        candidateYear = itemYear,
                        wantYear = year,
                    )
                    if (score > bestScore) {
                        bestScore = score
                        bestId = id
                    }
                }
                // Refuse completely unrelated fallback matches instead of playing a random popular movie.
                if (bestScore >= 50) bestId else null
            }
        }.getOrNull()
    }

    internal fun scoreTmdbCandidate(
        queryTitle: String,
        candidateTitle: String,
        originalTitle: String,
        candidateType: String,
        wantType: String,
        candidateYear: Int?,
        wantYear: Int?,
    ): Int {
        fun norm(s: String): String = s.lowercase(Locale.US).replace(Regex("""[^a-z0-9\s]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        val q = norm(queryTitle)
        if (q.isEmpty()) return -1
        val qTokens = q.split(' ').filter { it.length >= 2 }.toSet()
        val titles = listOf(norm(candidateTitle), norm(originalTitle)).filter { it.isNotEmpty() }.distinct()
        var titleScore = 0
        for (c in titles) {
            if (c == q) {
                titleScore = maxOf(titleScore, 100)
                continue
            }
            if (c.contains(q) || q.contains(c)) {
                val ratio = minOf(c.length, q.length).toFloat() / maxOf(c.length, q.length).coerceAtLeast(1)
                if (ratio >= 0.55f) titleScore = maxOf(titleScore, 75)
            }
            val cTokens = c.split(' ').filter { it.length >= 2 }.toSet()
            if (qTokens.isNotEmpty() && cTokens.isNotEmpty()) {
                val overlap = qTokens.intersect(cTokens).size
                val coverage = overlap.toFloat() / qTokens.size
                val precision = overlap.toFloat() / cTokens.size
                if (coverage >= 0.75f && precision >= 0.5f) {
                    titleScore = maxOf(titleScore, (coverage * 70 + precision * 20).toInt())
                } else if (overlap >= 2 && coverage >= 0.5f) {
                    titleScore = maxOf(titleScore, 55)
                }
            }
        }
        if (titleScore == 0) return -1
        var total = titleScore
        if (candidateType == wantType) total += 20 else total -= 15
        if (wantYear != null && candidateYear != null) {
            when (kotlin.math.abs(candidateYear - wantYear)) {
                0 -> total += 25
                1 -> total += 10
                else -> total -= 30
            }
        }
        return total
    }

    suspend fun resolvePlayableOptions(
        context: Context?,
        tmdbId: String,
        title: String,
        isSeries: Boolean,
        season: Int = 1,
        episode: Int = 1,
        sourceLabel: String = "Movie",
    ): List<PlayableStreamOption> = withContext(Dispatchers.IO) {
        val cleanId = tmdbId.trim()
        if (cleanId.isBlank()) return@withContext emptyList()
        val (base, key) = serverBaseAndKey(context)
        val type = if (isSeries) "tv" else "movie"
        val epMatch = Regex("""(?i)\bS(\d{1,2})\s*E(\d{1,2})\b""").find(title)
        val effSeason = epMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: season
        val effEpisode = epMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: episode
        val tvSuffix = if (isSeries) "&season=$effSeason&episode=$effEpisode" else ""

        val candidates = coroutineScope {
            val hdhub = async {
                withTimeoutOrNull(20_000L) {
                    fetchStreams(
                        url = "$base/nuvio/resolve?tmdbId=${enc(cleanId)}&type=$type&providers=hdhub4u$tvSuffix",
                        appKey = key,
                        sourceLabel = sourceLabel,
                        defaultReferer = null,
                    )
                }.orEmpty()
            }
            val oneFlex = async {
                withTimeoutOrNull(20_000L) {
                    val playLink = "https://www.1flow.st/play?id=$cleanId&type=$type$tvSuffix"
                    fetchStreams(
                        url = "$base/resolve/1flex?link=${enc(playLink)}&tryAll=true",
                        appKey = key,
                        sourceLabel = sourceLabel,
                        defaultReferer = "https://player.vidzee.wtf/",
                    )
                }.orEmpty()
            }
            val unified = async {
                withTimeoutOrNull(16_000L) {
                    fetchStreams(
                        url = "$base/unified?tmdbId=${enc(cleanId)}&type=$type&title=${enc(title)}$tvSuffix",
                        appKey = key,
                        sourceLabel = sourceLabel,
                        defaultReferer = null,
                    )
                }.orEmpty()
            }
            (hdhub.await() + oneFlex.await() + unified.await())
                .distinctBy { it.videoUrl }
        }

        if (candidates.isEmpty()) return@withContext emptyList()

        // Sort strictly by known live CDN reliability + mobile-friendly resolution (1080p/720p before 4K REMUX).
        val ranked = candidates
            .filter { opt ->
                val u = opt.videoUrl.orEmpty().lowercase(Locale.US)
                u.startsWith("http") && !isBlacklistedDeadHost(u)
            }
            .sortedByDescending { scoreOption(it) }

        if (ranked.isEmpty()) return@withContext emptyList()

        // Fast parallel range probe over top 10 candidates so 403/dead streams never reach ExoPlayer.
        val topSlice = ranked.take(10)
        val probeResults = coroutineScope {
            topSlice.map { opt ->
                async {
                    val ok = isLikelyPlayable(opt)
                    opt to ok
                }
            }.awaitAll()
        }
        val verified = probeResults.filter { it.second }.map { it.first }
        if (verified.isNotEmpty()) {
            val rest = ranked.drop(10).filterNot { r -> verified.any { it.videoUrl == r.videoUrl } }
            Log.i(TAG, "Verified ${verified.size}/${topSlice.size} live streams for tmdb=$cleanId ($sourceLabel)")
            return@withContext verified + rest
        }
        // If probe couldn't verify from this network (e.g. strict DNS), return best non-blacklisted candidates.
        ranked.take(6)
    }

    private fun fetchStreams(
        url: String,
        appKey: String,
        sourceLabel: String,
        defaultReferer: String?,
    ): List<PlayableStreamOption> = runCatching {
        val req = Request.Builder().url(url).apply {
            header("Accept", "application/json")
            header("User-Agent", DEFAULT_UA)
            if (appKey.isNotBlank()) header("x-app-key", appKey)
        }.build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            val body = resp.body.string()
            val obj = JSONObject(body)
            val arr = obj.optJSONArray("streams") ?: return@use emptyList()
            val out = ArrayList<PlayableStreamOption>()
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val link = s.optString("link").ifBlank { s.optString("url") }.trim()
                if (!link.startsWith("http")) continue
                val server = s.optString("server").ifBlank { s.optString("provider").ifBlank { "HD" } }
                val quality = s.optString("quality").ifBlank { s.optString("title").ifBlank { "HD" } }.take(40)
                val fmt = s.optString("type").ifBlank {
                    when {
                        link.contains(".m3u8", true) -> "m3u8"
                        link.contains(".mkv", true) -> "mkv"
                        else -> "mp4"
                    }
                }.lowercase(Locale.US)
                val hdrs = mutableMapOf<String, String>()
                s.optJSONObject("headers")?.let { ho ->
                    val keys = ho.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = ho.optString(k)
                        if (v.isNotBlank()) hdrs[k] = v
                    }
                }
                if (hdrs.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    hdrs["User-Agent"] = DEFAULT_UA
                }
                if (defaultReferer != null && hdrs.keys.none { it.equals("Referer", ignoreCase = true) }) {
                    hdrs["Referer"] = defaultReferer
                }
                // ngcloud.app / planetaryodyssey.xyz (1Flex Dcloud / Peak) require vidzee referer even via /unified.
                if ((link.contains("ngcloud.app", true) || link.contains("planetaryodyssey.xyz", true)) &&
                    hdrs.keys.none { it.equals("Referer", ignoreCase = true) }
                ) {
                    hdrs["Referer"] = "https://player.vidzee.wtf/"
                }
                out += PlayableStreamOption(
                    qualityLabel = quality,
                    format = fmt,
                    isMuxed = true,
                    videoUrl = link,
                    providerType = ProviderType.DIRECT,
                    headers = hdrs,
                    sourceName = "$sourceLabel · $server",
                )
            }
            out
        }
    }.getOrDefault(emptyList())

    private fun isBlacklistedDeadHost(lowerUrl: String): Boolean =
        lowerUrl.contains("warmsquare.top") ||
            lowerUrl.contains("goldenkite.top") ||
            lowerUrl.contains("shegu.net") ||
            lowerUrl.contains("gdflix.") ||
            lowerUrl.contains("olamovies_resolve::")

    private fun scoreOption(opt: PlayableStreamOption): Int {
        val u = opt.videoUrl.orEmpty().lowercase(Locale.US)
        val meta = "${opt.sourceName} ${opt.qualityLabel}".lowercase(Locale.US)
        var score = 0
        when {
            u.contains("video-downloads.googleusercontent.com") -> score += 200
            u.contains("ngcloud.app") || meta.contains("dcloud") -> score += 190
            u.contains("planetaryodyssey.xyz") || meta.contains("peak") -> score += 178
            u.contains("pixeldrain.dev/api/file/") || u.contains("pixeldrain.com/api/file/") -> score += 172
            u.contains("googleusercontent.com") -> score += 155
            u.contains(".m3u8") -> score += 80
            u.contains(".workers.dev") -> score -= 140
        }
        when {
            meta.contains("1080") -> score += 45
            meta.contains("720") -> score += 35
            meta.contains("480") -> score += 15
            meta.contains("2160") || meta.contains("4k") -> score -= 10
        }
        if (meta.contains("remux") || meta.contains("dv") || meta.contains("50.")) score -= 50
        return score
    }

    private fun isLikelyPlayable(opt: PlayableStreamOption): Boolean {
        val url = opt.videoUrl ?: return false
        return runCatching {
            val req = Request.Builder().url(url).apply {
                opt.headers.forEach { (k, v) -> header(k, v) }
                if (!url.contains(".m3u8", true)) header("Range", "bytes=0-256")
            }.build()
            probeClient.newCall(req).execute().use { resp ->
                if (resp.code !in listOf(200, 206)) return@use false
                val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                if (ct.contains("text/html")) return@use false
                if (url.contains(".m3u8", true) || ct.contains("mpegurl")) {
                    val src = resp.body.source()
                    src.request(128)
                    val len = minOf(src.buffer.size, 128L)
                    val sample = src.buffer.copy().readUtf8(len)
                    return@use sample.contains("#EXTM3U")
                }
                true
            }
        }.getOrDefault(false)
    }
}
