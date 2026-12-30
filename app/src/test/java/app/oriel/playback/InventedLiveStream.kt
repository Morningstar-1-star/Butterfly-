package app.oriel.playback

import app.oriel.AppGraph
import app.oriel.OrielApp
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** The app on an [InventedLiveStream]. */
class InventedLiveApp : OrielApp() {
    val stream = InventedLiveStream()

    override fun onCreate() {
        AppGraph.testInterceptor = stream
        super.onCreate()
    }

    override fun startGraph(graph: AppGraph) = Unit
}

/** An invented YouTube with one stream: a ten-minute live window, or, [ended], a ten-minute recording. Its segments never arrive. */
class InventedLiveStream : Interceptor {
    @Volatile var ended = false
    @Volatile var offline = false
    /** Segments are refused, rather than never arriving. */
    @Volatile var refusing = false
    /** How often a player answer was asked for. */
    @Volatile var resolves = 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        val reply = when {
            offline -> throw IOException("invented outage")
            path == "/watch" -> """{"PLAYER_JS_URL":"/s/player/invented/player_ias.vflset/en_US/base.js","STS":20000,"INNERTUBE_CLIENT_VERSION":"1.0","visitorData":"invented"}"""
            path.endsWith("/player") -> PLAYER.also { resolves++ }
            path.endsWith("/index.m3u8") -> MASTER
            path.endsWith("/media.m3u8") -> media()
            path.startsWith("/segment/") && refusing -> ""
            else -> throw IOException("not invented")
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (reply.isEmpty()) 403 else 200).message("Invented")
            .body(reply.toResponseBody("application/json".toMediaType())).build()
    }

    private fun media() = buildString {
        appendLine("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$SEGMENT_S\n#EXT-X-MEDIA-SEQUENCE:100")
        repeat(WINDOW_S / SEGMENT_S) { appendLine("#EXTINF:$SEGMENT_S.0,\nhttps://invented.googlevideo.com/segment/$it.ts") }
        if (ended) appendLine("#EXT-X-ENDLIST")
    }

    companion object {
        const val WINDOW_S = 600
        private const val SEGMENT_S = 5
        private const val PLAYER = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"fakeVideo03","title":"Now","lengthSeconds":"0","isLive":true,"isLiveContent":true,"author":"Nobody","channelId":"UCinvented","viewCount":"1"},
             "streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[],"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/file/index.m3u8"}}"""
        private const val MASTER =
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.4d401f,mp4a.40.2\",RESOLUTION=1280x720\nhttps://manifest.googlevideo.com/api/manifest/hls_playlist/file/media.m3u8\n"
    }
}
