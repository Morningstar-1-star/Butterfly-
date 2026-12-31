package com.example.resolver.providers

import android.util.Log
import com.example.extractor.JavVideoExtractor
import com.example.metadata.JavIdParser
import com.example.model.MediaIdentity
import com.example.resolver.PlaybackCapabilities
import com.example.resolver.SourceCandidate
import com.example.resolver.SourceProvider
import com.example.resolver.SourceStreamType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

/**
 * 123AV & JAVPlayer HLS Stream Provider.
 * Extracts fast m3u8/mp4 streams across 123AV mirrors via AJAX server API & JAVPlayer resolution.
 */
class Av123SourceProvider(
    private val client: OkHttpClient = com.example.util.NetworkManager.scraperClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
) : SourceProvider {

    companion object {
        private const val TAG = "Av123SourceProvider"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
    }

    override val id: String = "123av"
    override val displayName: String = "123AV & JAVPlayer CDN"
    override val isEnabled: Boolean = true
    override val priority: Int = 94

    override fun searchSources(identity: MediaIdentity): Flow<List<SourceCandidate>> = flow {
        val candidates = mutableListOf<SourceCandidate>()
        val rawCode = identity.rawQueryOrUrl.ifBlank { identity.title }
        val slug = rawCode.removePrefix("123av_").substringAfter("/v/").substringBefore("?").trim('/', ' ')
        val javCode = JavIdParser.parse(slug) ?: JavIdParser.parse(identity.title) ?: slug

        if (slug.isBlank() && javCode.isBlank()) {
            emit(emptyList())
            return@flow
        }

        try {
            var detailHtml: String? = null
            var activeMirror: String = JavVideoExtractor.AV123_MIRRORS.first()
            var sourcePageUrl: String = "$activeMirror/en"

            for (mirror in JavVideoExtractor.AV123_MIRRORS) {
                val urlsToTry = mutableListOf<String>()
                if (slug.isNotBlank() && !slug.contains(" ")) {
                    urlsToTry.add("$mirror/en/v/$slug")
                }
                if (javCode.isNotBlank() && !javCode.equals(slug, ignoreCase = true) && !javCode.contains(" ")) {
                    urlsToTry.add("$mirror/en/v/${javCode.lowercase()}")
                }
                for (targetUrl in urlsToTry) {
                    try {
                        val req = Request.Builder()
                            .url(targetUrl)
                            .header("User-Agent", USER_AGENT)
                            .header("Referer", "$mirror/en")
                            .build()
                        val body = client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.string() else null
                        }
                        if (!body.isNullOrBlank() && (body.contains("javplayer.cc") || body.contains("Movie(") || body.contains("watch__main") || body.contains("data-id="))) {
                            detailHtml = body
                            activeMirror = mirror
                            sourcePageUrl = targetUrl
                            break
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Direct lookup error for $targetUrl: ${e.message}")
                    }
                }
                if (detailHtml != null) break
            }

            // Fallback to search if direct page not matched
            if (detailHtml == null && javCode.isNotBlank()) {
                for (mirror in JavVideoExtractor.AV123_MIRRORS.take(2)) {
                    try {
                        val searchUrl = "$mirror/en/search?keyword=$javCode"
                        val req = Request.Builder()
                            .url(searchUrl)
                            .header("User-Agent", USER_AGENT)
                            .header("Referer", "$mirror/en")
                            .build()

                        val html = client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.string() else null
                        } ?: continue

                        val doc = Jsoup.parse(html, mirror)
                        val videoLinks = doc.select("a.card__cover, a.card__link, .box-item a[href*='/v/'], a[href*='/en/v/'], a[href*='/v/']")
                        val targetHref = videoLinks.firstOrNull { elem ->
                            val href = elem.attr("href")
                            val text = elem.text()
                            href.contains(javCode, ignoreCase = true) || text.contains(javCode, ignoreCase = true)
                        }?.attr("abs:href") ?: videoLinks.firstOrNull()?.attr("abs:href")

                        if (!targetHref.isNullOrBlank()) {
                            val detailReq = Request.Builder()
                                .url(targetHref)
                                .header("User-Agent", USER_AGENT)
                                .header("Referer", searchUrl)
                                .build()

                            val body = client.newCall(detailReq).execute().use { detailResp ->
                                if (detailResp.isSuccessful) detailResp.body?.string() else null
                            }
                            if (!body.isNullOrBlank()) {
                                detailHtml = body
                                activeMirror = mirror
                                sourcePageUrl = targetHref
                                break
                            }
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Search fallback error on $mirror: ${e.message}")
                    }
                }
            }

            if (!detailHtml.isNullOrBlank()) {
                val pageDoc = Jsoup.parse(detailHtml, activeMirror)
                val pageTitle = pageDoc.select("h1, .watch__title, .vdetail__title, title").firstOrNull()?.text()
                    ?: "[$javCode] 123AV Stream"

                val options = JavVideoExtractor.resolve123AvOptionsFromHtml(detailHtml, activeMirror, sourcePageUrl)
                options.forEachIndexed { idx, opt ->
                    val streamUrl = opt.videoUrl ?: return@forEachIndexed
                    val isHls = opt.format == "m3u8" || streamUrl.contains(".m3u8", ignoreCase = true)
                    candidates.add(
                        SourceCandidate(
                            id = "123av_${slug}_$idx",
                            providerId = id,
                            providerName = "123AV",
                            serverName = opt.sourceName ?: "123AV Fast CDN",
                            type = if (isHls) SourceStreamType.HLS else SourceStreamType.DIRECT,
                            title = pageTitle,
                            urlOrMagnet = streamUrl,
                            quality = opt.qualityLabel.ifBlank { "1080p FHD" },
                            qualityScore = 1080,
                            format = if (isHls) "m3u8" else "mp4",
                            headers = opt.headers,
                            healthScore = 96,
                            capabilities = PlaybackCapabilities(
                                supportsSeeking = true,
                                supportsTrackSelection = true
                            )
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "123AV extraction failed for $javCode: ${e.message}")
        }

        emit(candidates)
    }.flowOn(Dispatchers.IO)
}
