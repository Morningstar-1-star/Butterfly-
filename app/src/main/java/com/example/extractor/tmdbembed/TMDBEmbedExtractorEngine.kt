package com.example.extractor.tmdbembed

import android.content.Context
import android.util.Log
import com.example.extractor.tmdbembed.extractors.CastleTvExtractor
import com.example.extractor.tmdbembed.extractors.DahmerMoviesExtractor
import com.example.extractor.tmdbembed.extractors.FourKHDHubExtractor
import com.example.extractor.tmdbembed.extractors.HDGharTvExtractor
import com.example.extractor.tmdbembed.extractors.NetMirrorExtractor
import com.example.extractor.tmdbembed.extractors.OneTouchTvExtractor
import com.example.extractor.tmdbembed.extractors.ShowboxExtractor
import com.example.extractor.tmdbembed.extractors.StreamFlixExtractor
import com.example.extractor.tmdbembed.extractors.VaPlayerExtractor
import com.example.extractor.tmdbembed.extractors.VideasyExtractor
import com.example.extractor.tmdbembed.extractors.VidlinkExtractor
import com.example.extractor.tmdbembed.extractors.VixSrcExtractor
import com.example.extractor.tmdbembed.extractors.ZXCStreamsExtractor
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.util.StreamCategorizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

object TMDBEmbedExtractorEngine {
    private const val TAG = "TMDBEmbedExtractorEngine"

    suspend fun resolveStreamOptions(
        context: Context,
        request: TMDBMediaRequest,
        specificSource: TMDBEmbedSource? = null
    ): List<PlayableStreamOption> = withContext(Dispatchers.IO) {
        val basePrioritized = TMDBEmbedConfig.getPrioritizedSources(context)
        val prioritizedSources = if (specificSource != null) {
            val list = mutableListOf(specificSource)
            for (s in basePrioritized) {
                if (s != specificSource && !list.contains(s)) {
                    list.add(s)
                }
            }
            list
        } else {
            basePrioritized
        }

        val fallbackAllowed = TMDBEmbedConfig.isFallbackEnabled(context)
        val discoveredStreams = mutableListOf<ExtractedStream>()

        // Ensure VIDLINK is always in the attempt list if not already present
        val sourceOrder = prioritizedSources.toMutableList()
        if (!sourceOrder.contains(TMDBEmbedSource.VIDLINK)) {
            sourceOrder.add(0, TMDBEmbedSource.VIDLINK)
        }

        Log.d(TAG, "Starting TMDB Embed extraction for ${request.title} (${request.tmdbId}). Target: ${specificSource?.displayName ?: "Auto"}. Prioritized sources: ${sourceOrder.map { it.id }}")

        val extractedBySource = coroutineScope {
            sourceOrder.map { source ->
                async(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeoutOrNull(8500L) {
                        try {
                            val streams = when (source) {
                                TMDBEmbedSource.VIDLINK -> VidlinkExtractor.extract(request)
                                TMDBEmbedSource.SHOWBOX -> ShowboxExtractor.extract(request)
                                TMDBEmbedSource.VIDEASY -> VideasyExtractor.extract(request)
                                TMDBEmbedSource.NETMIRROR -> NetMirrorExtractor.extract(request)
                                TMDBEmbedSource.FOUR_K_HD_HUB -> FourKHDHubExtractor.extract(request)
                                TMDBEmbedSource.VIXSRC -> VixSrcExtractor.extract(request)
                                TMDBEmbedSource.STREAMFLIX -> StreamFlixExtractor.extract(request)
                                TMDBEmbedSource.CASTLE_TV -> CastleTvExtractor.extract(request)
                                TMDBEmbedSource.HDGHAR_TV -> HDGharTvExtractor.extract(request)
                                TMDBEmbedSource.ONETOUCH_TV -> OneTouchTvExtractor.extract(request)
                                TMDBEmbedSource.VAPLAYER -> VaPlayerExtractor.extract(request)
                                TMDBEmbedSource.DAHMER_MOVIES -> DahmerMoviesExtractor.extract(request)
                                TMDBEmbedSource.ZXCSTREAMS -> ZXCStreamsExtractor.extract(request)
                            }
                            if (streams.isNotEmpty()) {
                                TMDBEmbedConfig.markSuccess(source)
                                Log.i(TAG, "Source ${source.displayName} succeeded with ${streams.size} stream(s)")
                            } else {
                                TMDBEmbedConfig.markFailure(source, "No streams returned")
                            }
                            streams
                        } catch (e: Exception) {
                            TMDBEmbedConfig.markFailure(source, e.message ?: "Extraction error")
                            Log.w(TAG, "Note extracting from ${source.displayName}: ${e.message}")
                            emptyList()
                        }
                    } ?: run {
                        TMDBEmbedConfig.markFailure(source, "Timed out")
                        emptyList()
                    }
                }
            }.let { deferreds ->
                val out = mutableListOf<ExtractedStream>()
                for (d in deferreds) {
                    val res = try { d.await() } catch (_: Exception) { emptyList() }
                    out.addAll(res)
                }
                out
            }
        }
        discoveredStreams.addAll(extractedBySource)

        if (discoveredStreams.isEmpty() && request.tmdbId.isNotBlank()) {
            // Attempt 1: Authenticated On-Device WebAssembly ChaCha20 Decryption
            try {
                val wasmStreams = com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveViaWasmDecryption(
                    context = context,
                    tmdbId = request.tmdbId,
                    isTv = request.isTv,
                    season = request.season,
                    episode = request.episode,
                    title = request.title,
                    providerName = specificSource?.displayName ?: "TMDB Cloud"
                )
                for (ws in wasmStreams) {
                    val pUrl = ws.videoUrl ?: continue
                    discoveredStreams.add(
                        ExtractedStream(
                            title = ws.releaseTitle ?: "${request.title} [TMDB Cloud • ${ws.qualityCategory}]",
                            url = pUrl,
                            source = specificSource ?: TMDBEmbedSource.VIDLINK,
                            quality = ws.qualityCategory,
                            isHls = pUrl.contains(".m3u8") || ws.format.contains("m3u8", true),
                            headers = ws.headers,
                            subtitles = ws.subtitles
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "WASM stream decryption fallback note: ${e.message}")
            }
        }

        // Attempt 2: Headless multi-server embed sniffing (AutoEmbed & VidSrc & VidLink)
        if (discoveredStreams.isEmpty() && request.tmdbId.isNotBlank()) {
            val sniffCandidates = if (request.isTv) {
                listOf(
                    "https://autoembed.co/tv/tmdb/${request.tmdbId}-${request.season}-${request.episode}",
                    "https://vidsrc.to/embed/tv/${request.tmdbId}/${request.season}/${request.episode}",
                    "https://vidlink.pro/tv/${request.tmdbId}/${request.season}/${request.episode}",
                    "https://embed.smashystream.com/playere.php?tmdb=${request.tmdbId}&season=${request.season}&episode=${request.episode}"
                )
            } else {
                listOf(
                    "https://autoembed.co/movie/tmdb/${request.tmdbId}",
                    "https://vidsrc.to/embed/movie/${request.tmdbId}",
                    "https://vidlink.pro/movie/${request.tmdbId}",
                    "https://embed.smashystream.com/playere.php?tmdb=${request.tmdbId}"
                )
            }

            for (embedCandidate in sniffCandidates) {
                try {
                    val sniffed = com.example.extractor.vidsrc.VidSrcStreamExtractor.sniffEmbedUrl(context, embedCandidate, 6000L)
                    val sUrl = sniffed?.videoUrl
                    if (!sUrl.isNullOrBlank() && !sUrl.contains("/embed/") && (sUrl.contains(".m3u8") || sUrl.contains(".mp4") || sUrl.contains("/hls/"))) {
                        val sName = when {
                            embedCandidate.contains("autoembed") -> "AutoEmbed"
                            embedCandidate.contains("vidsrc") -> "VidSrc"
                            else -> "Cloud HLS"
                        }
                        discoveredStreams.add(
                            ExtractedStream(
                                title = "${request.title} [$sName • 1080p]",
                                url = sUrl,
                                source = specificSource ?: TMDBEmbedSource.VIDLINK,
                                quality = "1080p",
                                isHls = sUrl.contains(".m3u8") || sUrl.contains("/hls/"),
                                headers = sniffed.headers
                            )
                        )
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Embed sniff note: ${e.message}")
                }
            }
        }

        // Attempt 3: Butterfly-MediaServer Direct Stream Fallback
        if (discoveredStreams.isEmpty() && request.title.isNotBlank()) {
            val reqTitle = request.title.trim()
            try {
                val epIdx = if (request.isTv) ((request.episode ?: 1) - 1).coerceAtLeast(0) else 0
                val serverResolution = com.example.vega.VegaProviderClient.resolveFullVegaPlayback(
                    providerId = "autoEmbed",
                    linkOrQuery = reqTitle,
                    episodeIndex = epIdx
                )
                if (serverResolution.success && serverResolution.streams.isNotEmpty()) {
                    for (st in serverResolution.streams) {
                        discoveredStreams.add(
                            ExtractedStream(
                                title = "${reqTitle} [${st.server} • ${st.quality}]",
                                url = st.url,
                                source = specificSource ?: TMDBEmbedSource.SHOWBOX,
                                quality = st.quality,
                                isHls = st.format == "m3u8" || st.url.contains(".m3u8"),
                                headers = st.headers
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Butterfly-MediaServer fallback note for TMDB: ${e.message}")
            }
        }

        // Map ExtractedStream to real direct PlayableStreamOption (no webview embeds)
        discoveredStreams.map { stream ->
            val isDirectMedia = stream.url.contains(".m3u8", ignoreCase = true) || stream.url.contains(".mp4", ignoreCase = true)
            val isTorrent = stream.url.startsWith("magnet:") || (!isDirectMedia && !stream.isHls && stream.url.contains("/stream"))
            val qualitySuffix = if (stream.seeders > 0) " [${stream.seeders} seeds]" else ""
            PlayableStreamOption(
                qualityLabel = "${stream.source.displayName} • ${stream.quality}$qualitySuffix",
                format = if (stream.isHls) "hls" else if (isDirectMedia) "mp4" else if (isTorrent) "mkv" else "mp4",
                isMuxed = true,
                videoUrl = stream.url,
                audioUrl = null,
                providerType = if (isTorrent) ProviderType.TORRENT else ProviderType.DIRECT,
                headers = stream.headers.ifEmpty { mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36") },
                sourceName = stream.source.displayName,
                qualityCategory = StreamCategorizer.detectQualityFromText(stream.quality),
                sizeText = stream.sizeText,
                seeders = stream.seeders,
                releaseTitle = stream.title,
                subtitles = stream.subtitles,
                serverStatus = "Online"
            )
        }
    }
}
