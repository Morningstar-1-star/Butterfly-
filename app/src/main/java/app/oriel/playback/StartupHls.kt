/*
 * Adapted from Litube's PlaybackStartup.kt (https://github.com/HydeYYHH/Litube), GPL-3.0.
 */
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.oriel.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.InputStream

/**
 * Reorders HLS multivariant playlists so the predicted starting variant is listed first.
 * Media3 fetches the first listed variant's media playlist before finalizing track selection,
 * so matching the estimate avoids a wasted serial playlist round-trip on video open.
 */
internal class StartupHlsPlaylistParserFactory(
    private val delegate: HlsPlaylistParserFactory,
    private val bandwidth: () -> Long,
) : HlsPlaylistParserFactory {
    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> {
        val parser = delegate.createPlaylistParser()
        return ParsingLoadable.Parser { uri: Uri, input: InputStream ->
            startVariantFirst(parser.parse(uri, input), bandwidth())
        }
    }

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> =
        delegate.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist)

    companion object {
        private const val FRACTION = AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION

        fun startFormat(formats: List<Format>, estimate: Long): Format? {
            val video = formats.filter { it.bitrate > 0 && it.height > 0 }
                .groupBy { MimeTypes.getMediaMimeType(Util.getCodecsOfType(it.codecs, C.TRACK_TYPE_VIDEO)) }
                .values.maxByOrNull { it.size } ?: return null
            val allocated = (estimate * FRACTION).toLong()
            return video.filter { it.bitrate <= allocated }.maxByOrNull { it.bitrate }
                ?: video.minByOrNull { it.bitrate }
        }

        fun startVariantFirst(playlist: HlsPlaylist, estimate: Long): HlsPlaylist {
            val multi = playlist as? HlsMultivariantPlaylist ?: return playlist
            if (multi.variants.size < 2 || estimate <= 0L) return playlist
            val start = startFormat(multi.variants.map { it.format }, estimate) ?: return playlist
            val index = multi.variants.indexOfFirst { it.format === start }
            if (index <= 0) return playlist
            return HlsMultivariantPlaylist(
                multi.baseUri,
                multi.tags,
                listOf(multi.variants[index]) + multi.variants.filterIndexed { i, _ -> i != index },
                multi.videos,
                multi.audios,
                multi.subtitles,
                multi.closedCaptions,
                multi.muxedAudioFormat,
                multi.muxedCaptionFormats,
                multi.hasIndependentSegments,
                multi.variableDefinitions,
                multi.sessionKeyDrmInitData,
                multi.contentSteeringInfo,
            )
        }
    }
}
