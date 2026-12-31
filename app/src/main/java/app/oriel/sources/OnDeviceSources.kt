package app.oriel.sources

import android.content.Context
import com.example.extractor.ArchiveOrgProvider
import com.example.extractor.BeegProvider
import com.example.extractor.BigoProvider
import com.example.extractor.BilibiliProvider
import com.example.extractor.CuriosityStreamProvider
import com.example.extractor.DailymotionProvider
import com.example.extractor.DecryptorProvider
import com.example.extractor.EpornerProvider
import com.example.extractor.GoogleDriveProvider
import com.example.extractor.Hanime1Provider
import com.example.extractor.ImdbProvider
import com.example.extractor.MultiSourceProvider
import com.example.extractor.MxPlayerProvider
import com.example.extractor.NoodleMagazineProvider
import com.example.extractor.NuvioProvider
import com.example.extractor.OlaMoviesProvider
import com.example.extractor.PopcornTvProvider
import com.example.extractor.PornhubProvider
import com.example.extractor.Rule34VideoProvider
import com.example.extractor.SextbProvider
import com.example.extractor.SpankBangProvider
import com.example.extractor.SupJavProvider
import com.example.extractor.TMDBEmbedProvider
import com.example.extractor.TencentProvider
import com.example.extractor.TnaFlixProvider
import com.example.extractor.TubiTvProvider
import com.example.extractor.TwitchProvider
import com.example.extractor.TxxxProvider
import com.example.extractor.VidSrcProvider
import com.example.extractor.VimeoProvider
import com.example.extractor.XHamsterProvider
import com.example.extractor.XVideosProvider
import com.example.extractor.XnxxProvider
import com.example.extractor.YouTubeExtractorHelper
import com.example.extractor.YtDlpResolver
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.vega.ToonWorld4AllProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clean bridge over all restored Butterfly v1 on-device extractors & engines.
 */
object OnDeviceSources {

    data class CatalogEntry(
        val id: String,
        val label: String,
        val adult: Boolean = false,
    )

    val CATALOG: List<CatalogEntry> = listOf(
        CatalogEntry("toonworld4all", "ToonWorld4All"),
        CatalogEntry("olamovies", "OlaMovies"),
        CatalogEntry("bilibili", "Bilibili"),
        CatalogEntry("twitch", "Twitch"),
        CatalogEntry("dailymotion", "Dailymotion"),
        CatalogEntry("vimeo", "Vimeo"),
        CatalogEntry("tencent", "Tencent"),
        CatalogEntry("tubitv", "Tubi TV"),
        CatalogEntry("mxplayer", "MX Player"),
        CatalogEntry("curiositystream", "Curiosity"),
        CatalogEntry("popcorntv", "PopcornTV"),
        CatalogEntry("googledrive", "Google Drive"),
        CatalogEntry("imdb", "IMDb"),
        CatalogEntry("nuvio", "Nuvio"),
        CatalogEntry("tmdb_embed", "TMDBEmbed"),
        CatalogEntry("vidsrc", "VidSrc"),
        CatalogEntry("decryptor", "Decryptor"),
        CatalogEntry("bigo", "Bigo Live"),
        CatalogEntry("sextb", "Sextb", adult = true),
        CatalogEntry("hanime1", "Hanime1", adult = true),
        CatalogEntry("supjav", "SupJav", adult = true),
        CatalogEntry("123av", "123AV", adult = true),
        CatalogEntry("jav_all", "JAV All", adult = true),
        CatalogEntry("pornhub", "Pornhub", adult = true),
        CatalogEntry("xvideos", "XVideos", adult = true),
        CatalogEntry("xhamster", "xHamster", adult = true),
        CatalogEntry("xnxx", "XNXX", adult = true),
        CatalogEntry("spankbang", "SpankBang", adult = true),
        CatalogEntry("eporner", "Eporner", adult = true),
        CatalogEntry("beeg", "Beeg", adult = true),
        CatalogEntry("rule34video", "Rule34", adult = true),
        CatalogEntry("tnaflix", "TnaFlix", adult = true),
        CatalogEntry("txxx", "Txxx", adult = true),
        CatalogEntry("noodlemagazine", "NoodleMag", adult = true),
    )

    fun catalog(includeAdult: Boolean): List<CatalogEntry> =
        CATALOG.filter { includeAdult || !it.adult }

    suspend fun loadHome(context: Context, providerId: String): List<SourceMediaItem> = withContext(Dispatchers.IO) {
        if (providerId == "toonworld4all") {
            return@withContext runCatching {
                ToonWorld4AllProvider.search("anime", page = 1).map { r ->
                    SourceMediaItem(
                        id = "od:tw4a:${r.link.hashCode()}",
                        provider = "ondevice:toonworld4all",
                        title = r.title,
                        link = r.link,
                        image = r.image,
                        subtitle = r.extraInfo ?: "ToonWorld4All (on-device)",
                        type = "video",
                    )
                }
            }.getOrDefault(emptyList())
        }
        MultiSourceProvider.getHome(context, providerId, limit = 24, page = 1).map { it.toSourceItem(providerId) }
    }

    suspend fun search(context: Context, providerId: String, query: String): List<SourceMediaItem> = withContext(Dispatchers.IO) {
        if (providerId == "toonworld4all") {
            return@withContext runCatching {
                ToonWorld4AllProvider.search(query, page = 1).map { r ->
                    SourceMediaItem(
                        id = "od:tw4a:${r.link.hashCode()}",
                        provider = "ondevice:toonworld4all",
                        title = r.title,
                        link = r.link,
                        image = r.image,
                        subtitle = r.extraInfo ?: "ToonWorld4All (on-device)",
                        type = "video",
                    )
                }
            }.getOrDefault(emptyList())
        }
        MultiSourceProvider.search(context, providerId, query, limit = 24, page = 1).map { it.toSourceItem(providerId) }
    }

    suspend fun ytdlpSearch(context: Context, query: String): List<SourceMediaItem> = withContext(Dispatchers.IO) {
        YtDlpResolver.ensureInitialized(context)
        YtDlpResolver.search(context, query, limit = 20, providerId = "youtube").map { it.toSourceItem("ytdlp_local") }
    }

    suspend fun ytdlpExtract(context: Context, url: String): List<SourceStreamOption> = withContext(Dispatchers.IO) {
        YtDlpResolver.ensureInitialized(context)
        when (val res = YtDlpResolver.extractStreamInfo(context, url)) {
            is YouTubeExtractorHelper.ExtractionResult.Success -> res.streamData.toStreamOptions("yt-dlp")
            is YouTubeExtractorHelper.ExtractionResult.Error -> emptyList()
        }
    }

    suspend fun resolve(context: Context, providerRaw: String, link: String): List<SourceStreamOption> = withContext(Dispatchers.IO) {
        val pid = providerRaw.removePrefix("ondevice:").lowercase()
        if (pid == "ytdlp_local") return@withContext ytdlpExtract(context, link)
        if (pid == "toonworld4all") {
            val direct = runCatching {
                ToonWorld4AllProvider.getStream(link).map { s ->
                    SourceStreamOption(
                        server = s.server.ifBlank { "ToonWorld4All" },
                        url = s.url,
                        quality = s.quality.ifBlank { "Auto" },
                        isHls = ExternalStreams.looksLikeHls(s.url) || s.format.contains("m3u8", true),
                        headers = s.headers,
                    )
                }
            }.getOrDefault(emptyList())
            if (direct.isNotEmpty()) return@withContext direct
        }
        val sd: StreamData? = runCatching {
            when (pid) {
                "sextb" -> SextbProvider.getStreamData(link, context)
                "olamovies", "ola" -> OlaMoviesProvider.getStreamData(link, context)
                "bilibili" -> BilibiliProvider.getStreamData(link, context)
                "twitch" -> TwitchProvider.getStreamData(link, context)
                "dailymotion" -> DailymotionProvider.getStreamData(link, context)
                "vimeo" -> VimeoProvider.getStreamData(link, context)
                "tencent", "vqq", "qq", "wetv" -> TencentProvider.getStreamData(link, context)
                "tubitv", "tubi" -> TubiTvProvider.getStreamData(link, context)
                "mxplayer" -> MxPlayerProvider.getStreamData(link, context)
                "curiositystream", "curiosity" -> CuriosityStreamProvider.getStreamData(link, context)
                "popcorntv", "popcorn" -> PopcornTvProvider.getStreamData(link, context)
                "googledrive", "gdrive" -> GoogleDriveProvider.getStreamData(link, context)
                "imdb" -> ImdbProvider.getStreamData(link, context)
                "nuvio" -> NuvioProvider.getStreamData(link, context)
                "tmdb_embed", "tmdb" -> TMDBEmbedProvider.getStreamData(link, context)
                "vidsrc" -> VidSrcProvider.getStreamData(link, context)
                "decryptor" -> DecryptorProvider.getStreamData(link, context)
                "bigo", "bigolive" -> BigoProvider.getStreamData(link, context)
                "hanime1", "hanime" -> Hanime1Provider.getStreamData(link, context)
                "supjav" -> SupJavProvider.getStreamData(link, context)
                "pornhub" -> PornhubProvider.getStreamData(link, context)
                "xvideos" -> XVideosProvider.getStreamData(link, context)
                "xhamster" -> XHamsterProvider.getStreamData(link, context)
                "xnxx" -> XnxxProvider.getStreamData(link, context)
                "spankbang" -> SpankBangProvider.getStreamData(link, context)
                "eporner" -> EpornerProvider.getStreamData(link, context)
                "beeg" -> BeegProvider.getStreamData(link, context)
                "rule34video" -> Rule34VideoProvider.getStreamData(link, context)
                "tnaflix" -> TnaFlixProvider.getStreamData(link, context)
                "txxx" -> TxxxProvider.getStreamData(link, context)
                "noodlemagazine", "noodlemag" -> NoodleMagazineProvider.getStreamData(link, context)
                "archiveorg" -> ArchiveOrgProvider.getStreamData(link, context)
                else -> null
            }
        }.getOrNull()

        val options = sd?.toStreamOptions(pid).orEmpty()
        if (options.isNotEmpty()) options else ytdlpExtract(context, link)
    }

    private fun VideoItem.toSourceItem(providerId: String): SourceMediaItem = SourceMediaItem(
        id = "od:$providerId:${id.hashCode()}:${title.hashCode()}",
        provider = "ondevice:$providerId",
        title = title,
        link = id,
        image = thumbnailUrl,
        subtitle = uploaderName.ifBlank { providerId },
        type = "video",
    )

    private fun StreamData.toStreamOptions(defaultServer: String): List<SourceStreamOption> {
        val out = mutableListOf<SourceStreamOption>()
        availableStreamOptions.forEach { opt ->
            val u = opt.videoUrl ?: opt.videoStream?.content ?: return@forEach
            if (u.startsWith("http")) {
                out += SourceStreamOption(
                    server = opt.sourceName.ifBlank { defaultServer },
                    url = u,
                    quality = opt.qualityLabel.ifBlank { opt.format.ifBlank { "Auto" } },
                    isHls = ExternalStreams.looksLikeHls(u) || opt.format.contains("m3u8", true),
                    headers = opt.headers.ifEmpty { headers },
                )
            }
        }
        hlsUrl?.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption("$defaultServer (HLS)", u, "HLS", true, headers)
            }
        }
        progressiveStreams.forEach { s ->
            val u = s.content.orEmpty()
            if (u.startsWith("http") && out.none { it.url == u }) {
                out += SourceStreamOption(defaultServer, u, s.resolution.orEmpty().ifBlank { "Auto" }, ExternalStreams.looksLikeHls(u), headers)
            }
        }
        videoUrl.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption(defaultServer, u, "Auto", ExternalStreams.looksLikeHls(u), headers)
            }
        }
        return out.distinctBy { it.url }
    }
}
