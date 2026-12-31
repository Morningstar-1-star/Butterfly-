package app.oriel.playback

import android.os.Bundle
import android.util.LruCache
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import app.oriel.core.model.ChannelRef
import app.oriel.core.model.Video
import app.oriel.util.AppJson
import app.oriel.util.Thumbnails

/**
 * Video ⇄ MediaItem.
 *
 * The URI names what to play, not where; it's resolved to googlevideo URLs
 * only when the player opens it (see [StreamDataSources]), so a playlist of a
 * thousand videos costs nothing until each one is reached:
 *
 * - `oriel://abr/<id>?h=1080`: YouTube's HLS ladder, the picture adapting to the connection up
 *   to 1080p (see [AdaptiveSources]): Auto, and a picked height the ladder has;
 * - `oriel://av/<id>?h=1440`: the fixed-quality streams, picture at up to 1440p merged with the best
 *   audio ([RungsMediaSource]): a height above the ladder's, or a video with no ladder;
 * - `oriel://audio/<id>`: sound only, for listening in the background;
 * - `oriel://hls/<id>`: a live stream's HLS manifest.
 */
object MediaItems {
    const val EXTRA_VIDEO = "oriel.video"

    /** The URI host naming each kind of item; see the class comment. */
    const val KIND_ABR = "abr"
    const val KIND_AV = "av"
    const val KIND_AUDIO = "audio"
    const val KIND_HLS = "hls"

    /** The picture's height when an item names none. */
    const val DEFAULT_HEIGHT = 720

    /**
     * Decoded extras by their JSON. [video] is asked for on the main thread many times a second
     * (the queue, the transition listener, every recomposition that reads the current item), and
     * decoding the same string each time showed up as jank.
     */
    private val decoded = LruCache<String, Video>(512)

    fun build(video: Video, height: Int?, adaptive: Boolean = false): MediaItem {
        val effective = if (app.oriel.sources.HomeSourceMixer.isMixedId(video.id)) {
            app.oriel.sources.HomeSourceMixer.resolvedOf(video.id) ?: video
        } else video
        val builder = MediaItem.Builder().setMediaId(effective.id).setMediaMetadata(metadata(effective))
        if (app.oriel.sources.ExternalStreams.isExternalId(effective.id)) {
            val token = app.oriel.sources.ExternalStreams.tokenOf(effective.id)
            val entry = app.oriel.sources.ExternalStreams.lookup(token)
            val isHls = entry?.isHls == true
            val kind = if (isHls) app.oriel.sources.ExternalStreams.KIND_HLS else app.oriel.sources.ExternalStreams.KIND_PROGRESSIVE
            builder.setUri("${app.oriel.sources.ExternalStreams.URI_SCHEME}://$kind/$token".toUri())
            if (isHls) builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            return builder.build()
        }
        if (app.oriel.sources.HomeSourceMixer.isMixedId(effective.id)) {
            // Unresolved mixed source placeholder; QueueController swaps it once background prefetch finishes.
            val slug = effective.id.removePrefix(app.oriel.sources.HomeSourceMixer.ID_PREFIX)
            builder.setUri("${app.oriel.sources.ExternalStreams.URI_SCHEME}://pending/$slug".toUri())
            return builder.build()
        }
        when {
            effective.isLive -> builder.setUri("oriel://$KIND_HLS/${effective.id}${height?.let { "?h=$it" } ?: ""}".toUri()).setMimeType(MimeTypes.APPLICATION_M3U8)
            height != null && adaptive -> builder.setUri("oriel://$KIND_ABR/${effective.id}?h=$height".toUri()).setMimeType(MimeTypes.APPLICATION_M3U8)
            height != null -> builder.setUri("oriel://$KIND_AV/${effective.id}?h=$height".toUri())
            else -> builder.setUri("oriel://$KIND_AUDIO/${effective.id}".toUri())
        }
        return builder.build()
    }

    /** The same item, switched to its live HLS manifest (a progressive request found it live). */
    fun asLive(item: MediaItem): MediaItem {
        val video = video(item)?.copy(isLive = true) ?: return item
        val height = item.localConfiguration?.uri?.getQueryParameter("h")?.toIntOrNull()
        return build(video, height)
    }

    /** The same item on the fixed-quality streams (its HLS ladder wasn't offered or was refused). */
    fun asProgressive(item: MediaItem): MediaItem {
        val video = video(item) ?: return item
        return build(video, height(item) ?: DEFAULT_HEIGHT)
    }

    /**
     * The same item under an address of its own, for putting in place of itself: the player takes an
     * item with the address it already plays as that item renamed, and keeps what it was loading.
     */
    fun again(item: MediaItem): MediaItem {
        val uri = item.localConfiguration?.uri ?: return item
        val fresh = uri.buildUpon().clearQuery()
        uri.queryParameterNames.filter { it != "again" }.forEach { fresh.appendQueryParameter(it, uri.getQueryParameter(it)) }
        return item.buildUpon().setUri(fresh.appendQueryParameter("again", ((uri.getQueryParameter("again")?.toIntOrNull() ?: 0) + 1).toString()).build()).build()
    }

    internal fun restarted(item: MediaItem?) = item?.localConfiguration?.uri?.getQueryParameter("again") != null

    fun metadata(video: Video): MediaMetadata = MediaMetadata.Builder()
        .setTitle(video.title)
        .setArtist(video.channel?.name)
        .setDisplayTitle(video.title)
        .setSubtitle(video.channel?.name)
        .setArtworkUri((if (app.oriel.sources.ExternalStreams.isExternalId(video.id)) video.thumbnail else Thumbnails.frame(video.id, 720))?.toUri())
        .setDurationMs(video.durationSec?.let { it * 1000L })
        .setIsPlayable(true)
        .setIsBrowsable(false)
        .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
        .setExtras(Bundle().apply { putString(EXTRA_VIDEO, AppJson.encodeToString(Video.serializer(), video)) })
        .build()

    fun video(item: MediaItem?): Video? {
        item ?: return null
        item.mediaMetadata.extras?.getString(EXTRA_VIDEO)?.let { json ->
            decoded.get(json)?.let { return it }
            runCatching { AppJson.decodeFromString(Video.serializer(), json) }.getOrNull()?.let { decoded.put(json, it); return it }
        }
        if (item.mediaId.isBlank()) return null
        return Video(
            id = item.mediaId,
            title = item.mediaMetadata.title?.toString() ?: "",
            channel = item.mediaMetadata.artist?.toString()?.let { ChannelRef(it) },
        )
    }

    fun kind(item: MediaItem?): String? = item?.localConfiguration?.uri?.host

    fun hasPicture(item: MediaItem?): Boolean = kind(item).let {
        it == KIND_AV || it == KIND_HLS || it == KIND_ABR || it == app.oriel.sources.ExternalStreams.KIND_PROGRESSIVE
    }

    fun height(item: MediaItem?): Int? = item?.localConfiguration?.uri?.getQueryParameter("h")?.toIntOrNull()
}
