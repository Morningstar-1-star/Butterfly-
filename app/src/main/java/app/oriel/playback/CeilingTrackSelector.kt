package app.oriel.playback

import android.content.Context
import android.util.Pair
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.ExoTrackSelection.Definition
import java.util.WeakHashMap

/** Changing an HLS selection's track set resets its sample queues. Keep the supported set stable
 * and apply Media3's size and viewport limits to future VOD chunks instead. */
@OptIn(UnstableApi::class)
internal class CeilingTrackSelector(
    context: Context,
    private val ceilings: Ceilings,
    factory: ExoTrackSelection.Factory,
) : DefaultTrackSelector(context, factory) {
    override fun selectVideoTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        mixedMimeTypeSupports: IntArray,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): Pair<Definition, Int>? {
        fun select(parameters: Parameters) =
            super.selectVideoTrack(mappedTrackInfo, rendererFormatSupports, mixedMimeTypeSupports, parameters, selectedAudioLanguage)

        val capped = select(params) ?: return null
        val full = select(params.buildUpon().setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).clearViewportSizeConstraints().build())
        if (full != null && full.second == capped.second) ceilings.record(capped.first, full.first)
        return capped
    }
}

@OptIn(UnstableApi::class)
internal class Ceilings {
    private var capped: Definition? = null
    private var full: Definition? = null
    private val limits = WeakHashMap<TrackGroup, Limit>()

    class Limit {
        var tracks: IntArray? = null
    }

    fun limit(group: TrackGroup) = limits.getOrPut(group) { Limit() }

    fun record(choice: Definition, supported: Definition) {
        if (choice.group !== supported.group || supported.tracks.size < 2 || !choice.tracks.all { it in supported.tracks }) return
        capped = choice
        full = supported
    }

    fun expand(definition: Definition?): Definition? {
        // Explicit track overrides replace the definition chosen by selectVideoTrack.
        if (definition == null || definition.group.type != C.TRACK_TYPE_VIDEO) return definition
        val expand = definition === capped
        limit(definition.group).tracks = if (expand) definition.tracks else null
        return if (expand) full else definition
    }
}
