package app.oriel.playback

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import app.oriel.core.stream.AudioPreference

/**
 * Sound-only items play as one progressive stream. Video items (`oriel://av/…`)
 * merge two, since googlevideo serves picture and sound separately above 360p,
 * so the player buffers and seeks them as one; the picture steps between the
 * video's heights as the line allows ([RungsMediaSource]). Live items play their HLS
 * manifest, and Auto items (`oriel://abr/…`) the video's HLS ladder.
 */
@OptIn(UnstableApi::class)
class OrielMediaSourceFactory(
    private val dataSourceFactory: DataSource.Factory,
    liveDataSourceFactory: DataSource.Factory,
    adaptiveDataSourceFactory: DataSource.Factory = liveDataSourceFactory,
    /** Which language's sound HLS starts in; see [AudioRenditionOrder]. */
    audioPreference: () -> AudioPreference = { AudioPreference() },
    /** The heights a fixed-quality item can step between ([RungsMediaSource]); without it, it plays the one. */
    private val rungs: RungStreams? = null,
    private val openingSpeed: () -> Float = { 1f },
    /** HE-AAC over AAC-LC when HLS offers both; see [AudioRenditionOrder]. */
    preferLowAudio: () -> Boolean = { false },
    /** Cookie-free data source for Butterfly-MediaServer external streams. */
    externalDataSourceFactory: DataSource.Factory? = null,
    /** Bandwidth estimate for StartupHlsPlaylistParserFactory (Litube fast-start optimization). */
    startupBandwidth: (() -> Long)? = null,
) : MediaSource.Factory {
    private val progressive = ProgressiveMediaSource.Factory(
        dataSourceFactory,
        DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true),
    )
    private val externalProgressive = externalDataSourceFactory?.let {
        ProgressiveMediaSource.Factory(it, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
    }
    private val externalHls = externalDataSourceFactory?.let {
        HlsMediaSource.Factory(it).setAllowChunklessPreparation(true)
    }
    private val audioOrder = AudioRenditionOrder(audioPreference, preferLowAudio)
    private val adaptiveOrder = if (startupBandwidth != null) StartupHlsPlaylistParserFactory(audioOrder, startupBandwidth) else audioOrder
    private val hls = HlsMediaSource.Factory(liveDataSourceFactory).setAllowChunklessPreparation(true).setPlaylistParserFactory(audioOrder)
    private val adaptive = HlsMediaSource.Factory(adaptiveDataSourceFactory).setAllowChunklessPreparation(true).setPlaylistParserFactory(adaptiveOrder)

    private var drm: DrmSessionManagerProvider? = null
    private var errors: LoadErrorHandlingPolicy = OrielLoadErrorPolicy()

    init { setLoadErrorHandlingPolicy(errors) }

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        drm = drmSessionManagerProvider
        progressive.setDrmSessionManagerProvider(drmSessionManagerProvider)
        hls.setDrmSessionManagerProvider(drmSessionManagerProvider)
        adaptive.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        errors = loadErrorHandlingPolicy
        progressive.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        hls.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        adaptive.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = intArrayOf(C.CONTENT_TYPE_OTHER, C.CONTENT_TYPE_HLS)

    /** Share the opening resolve with video while keeping the original item and ceiling in the queue. */
    private fun audio(item: MediaItem, id: String, height: Int): MediaSource {
        val uri = "oriel://av/$id?h=$height".toUri()
        val source = ResolvingDataSource.Factory(dataSourceFactory) { spec -> spec.buildUpon().setUri(uri).build() }
        val factory = ProgressiveMediaSource.Factory(source, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
        drm?.let(factory::setDrmSessionManagerProvider)
        return factory.setLoadErrorHandlingPolicy(errors).createMediaSource(item)
    }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = mediaItem.localConfiguration?.uri
        val externalUri = uri?.scheme == app.oriel.sources.ExternalStreams.URI_SCHEME
        if (externalUri) {
            val token = uri.pathSegments.firstOrNull()
            val entry = token?.let(app.oriel.sources.ExternalStreams::lookup)
            val videoSource = if (uri.host == app.oriel.sources.ExternalStreams.KIND_HLS) {
                (externalHls ?: hls).createMediaSource(mediaItem)
            } else {
                (externalProgressive ?: progressive).createMediaSource(mediaItem)
            }
            val audioToken = entry?.let(app.oriel.sources.ExternalStreams::registerAudioTrack)
            return if (audioToken != null) {
                val audioUri = "${app.oriel.sources.ExternalStreams.URI_SCHEME}://${app.oriel.sources.ExternalStreams.KIND_PROGRESSIVE}/$audioToken".toUri()
                val audioItem = mediaItem.buildUpon().setUri(audioUri).build()
                val audioSource = (externalProgressive ?: progressive).createMediaSource(audioItem)
                MergingMediaSource(true, true, videoSource, audioSource)
            } else {
                videoSource
            }
        }
        if (uri?.scheme != "oriel") return progressive.createMediaSource(mediaItem)
        val id = uri.pathSegments.first()
        return when (uri.host) {
            MediaItems.KIND_HLS -> hls.createMediaSource(mediaItem)
            MediaItems.KIND_ABR -> adaptive.createMediaSource(mediaItem)
            MediaItems.KIND_AV -> {
                val top = MediaItems.height(mediaItem) ?: MediaItems.DEFAULT_HEIGHT
                val speed = openingSpeed()
                val height = rungs?.openingHeight(id, top, speed, MediaItems.restarted(mediaItem)) ?: top
                val audio = if (height == top) progressive.createMediaSource(mediaItem) else audio(mediaItem, id, height)
                val picture = MediaItem.Builder().setMediaId("$id#video").setUri(Rungs.uri(id, height)).build()
                val flat = progressive.createMediaSource(picture.buildUpon().setUri(Rungs.uri(id, top)).build())
                val video = rungs?.let { RungsMediaSource(picture, height, dataSourceFactory, it, flat, errors, speed, top) } ?: flat
                MergingMediaSource(true, true, audio, video)
            }
            else -> progressive.createMediaSource(mediaItem)
        }
    }
}
