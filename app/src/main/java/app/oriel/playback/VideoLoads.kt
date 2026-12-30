package app.oriel.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData

internal fun shortEdge(width: Int, height: Int) = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)

/** A seek can keep a read alive, and the next period can start loading before it becomes current. */
@OptIn(UnstableApi::class)
internal class VideoLoads : AnalyticsListener {
    class Load {
        var address: String? = null
        var bitrate = 0
        var rawHeight = 0
        var height = 0
        var task = -1L
        var completeUntilMs = C.TIME_UNSET
    }

    private val periods = object : LinkedHashMap<Any, Load>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Load>?) = size > 4
    }

    operator fun get(uid: Any) = periods[uid]

    override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, retryCount: Int) {
        val uid = eventTime.mediaPeriodId?.periodUid ?: return
        val uri = loadEventInfo.dataSpec.uri
        val format = mediaLoadData.trackFormat
        if (mediaLoadData.dataType != C.DATA_TYPE_MEDIA) return
        if (mediaLoadData.trackType != C.TRACK_TYPE_VIDEO && (format?.height ?: 0) <= 0 && uri.host != "video") return
        val load = periods.getOrPut(uid) { Load() }
        load.address = uri.toString()
        load.bitrate = format?.bitrate ?: 0
        load.rawHeight = format?.height ?: 0
        load.height = format?.let { shortEdge(it.width, it.height) } ?: 0
        load.task = loadEventInfo.loadTaskId
        if (mediaLoadData.mediaStartTimeMs < load.completeUntilMs) load.completeUntilMs = C.TIME_UNSET
    }

    override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        val load = periods[eventTime.mediaPeriodId?.periodUid] ?: return
        if (load.task != loadEventInfo.loadTaskId) return
        load.completeUntilMs = mediaLoadData.mediaEndTimeMs
        load.address = null
    }

    override fun onLoadCanceled(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        val load = periods[eventTime.mediaPeriodId?.periodUid] ?: return
        if (load.task == loadEventInfo.loadTaskId) load.address = null
    }
}
