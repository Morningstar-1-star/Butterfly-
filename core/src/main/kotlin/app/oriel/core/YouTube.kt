package app.oriel.core

import app.oriel.core.json.arr
import app.oriel.core.json.at
import app.oriel.core.json.findAll
import app.oriel.core.json.findFirst
import app.oriel.core.json.get
import app.oriel.core.json.int
import app.oriel.core.json.long
import app.oriel.core.json.string
import app.oriel.core.json.text
import app.oriel.core.model.AccountInfo
import app.oriel.core.model.ChannelAbout
import app.oriel.core.model.ChannelPage
import app.oriel.core.model.CommentsPage
import app.oriel.core.model.Feed
import app.oriel.core.model.InboxPage
import app.oriel.core.model.Item
import app.oriel.core.model.LikeStatus
import app.oriel.core.model.Playlist
import app.oriel.core.model.PlaylistPage
import app.oriel.core.model.SearchPage
import app.oriel.core.model.ShortInfo
import app.oriel.core.model.ShortSound
import app.oriel.core.model.ShortsBatch
import app.oriel.core.model.SoundPage
import app.oriel.core.model.Video
import app.oriel.core.model.WatchPage
import app.oriel.core.net.Answer
import app.oriel.core.net.Link
import app.oriel.core.net.pageClient
import app.oriel.core.net.streamingClient
import app.oriel.core.parse.CommentPages
import app.oriel.core.parse.Pages
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import com.metrolist.innertubex.utils.sanitizeCookieString
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.content.TextContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

/**
 * YouTube, as the app sees it: typed pages in, typed actions out.
 *
 * Browsing, search, the watch page and account actions speak the desktop WEB
 * client's InnerTube dialect directly, since that is the client whose
 * responses carry everything youtube.com shows (comments, chapters, Shorts,
 * channel tabs). Stream extraction stays with InnerTubeX, which owns the
 * player clients and cipher.
 *
 * Parsed pages sit in a small LRU with per-page expiry and in-flight
 * de-duplication, so going back never waits on the network twice.
 */
class YouTube(
    private val okHttp: OkHttpClient = OkHttpClient(),
    private val logger: InnerTubeLogger = InnerTubeLogger.NONE,
) {
    val http: HttpClient = pageClient(okHttp)

    /** Connections of its own, for asking again when [http]'s have gone quiet. */
    private val spareHttp by lazy { pageClient(okHttp.newBuilder().connectionPool(ConnectionPool(2, 1, TimeUnit.MINUTES)).build()) }
    val streamingHttp: HttpClient = streamingClient(okHttp)

    /** How the way to YouTube is doing. */
    val link = Link(onStall = ::dropConnections)

    /** Lets go of the connections not in use, which may be dead. */
    fun dropConnections() = okHttp.connectionPool.evictAll()

    /** InnerTubeX's session, shared with the stream resolver so both use one identity. */
    val innerTube = InnerTube(http, logger = logger)

    /** [innerTube]'s session over the spare connections. */
    private fun spareTube() = InnerTube(spareHttp, logger = logger).also { t ->
        synchronized(sessionLock) {
            t.locale = innerTube.locale
            t.cookie = innerTube.cookie
            t.dataSyncId = innerTube.dataSyncId
            t.visitorData = innerTube.visitorData
            t.useLoginForBrowse = innerTube.useLoginForBrowse
        }
    }

    private val cache = PageCache(capacity = 128)
    private val visitorMutex = Mutex()

    /**
     * Guards the session's parts (cookie, channel, visitor identity) so a request reads them
     * together: with several accounts, one read halfway through a switch would otherwise send
     * one account's cookie with another's channel or visitor id.
     */
    private val sessionLock = Any()

    /** Goes up with every change of session, so an answer to the old one can't write into the new. */
    @Volatile
    private var sessionGeneration = 0

    /** Raw cookie header of a signed-in youtube.com session, or null when signed out. */
    var cookie: String?
        get() = innerTube.cookie
        set(value) = synchronized(sessionLock) {
            sessionGeneration++
            putCookie(value)
            cache.clear()
        }

    var dataSyncId: String?
        get() = innerTube.dataSyncId
        set(value) = synchronized(sessionLock) { innerTube.dataSyncId = channelOf(value) }

    /**
     * Puts a whole session on the client at once: [cookie] (null for signed out), the account's
     * [dataSyncId] and the [visitorData] YouTube issued to it before (null to have a new one
     * issued). Cached pages of the old session are dropped.
     */
    fun setSession(cookie: String?, dataSyncId: String?, visitorData: String?) = synchronized(sessionLock) {
        sessionGeneration++
        // Signed out first, so that what the library's own requests read in between is never a
        // mix of the two sessions.
        putCookie(null)
        innerTube.dataSyncId = channelOf(dataSyncId)
        innerTube.visitorData = visitorData
        visitorRetryAt = 0L
        putCookie(cookie)
        cache.clear()
    }

    private fun putCookie(value: String?) {
        innerTube.cookie = value
        innerTube.useLoginForBrowse = !value.isNullOrBlank()
    }

    private fun channelOf(dataSyncId: String?) = dataSyncId?.substringBefore("||")?.ifBlank { null }

    private class SessionParts(val cookie: String?, val dataSyncId: String?, val visitorData: String?, val generation: Int)

    private fun sessionParts() = synchronized(sessionLock) {
        SessionParts(innerTube.cookie, innerTube.dataSyncId, innerTube.visitorData, sessionGeneration)
    }

    /** Keeps the visitor identity YouTube issued with an answer, unless the session changed since it was asked. */
    private fun adoptVisitor(visitorData: String, generation: Int) = synchronized(sessionLock) {
        if (generation == sessionGeneration && innerTube.visitorData == null) innerTube.visitorData = visitorData
    }

    private val sapisid: String? get() = sapisidOf(cookie)

    val isSignedIn: Boolean get() = sapisid != null

    fun setLocale(country: String, language: String) {
        val locale = YouTubeLocale(gl = country, hl = language)
        if (innerTube.locale != locale) {
            innerTube.locale = locale
            cache.clear()
        }
    }

    @Volatile
    private var visitorRetryAt = 0L

    /**
     * The session's visitor data, fetched once if there's none yet. A failed
     * fetch isn't tried again for [VISITOR_BACKOFF_MS]; callers go on without
     * it meanwhile instead of each queueing behind the same doomed fetch.
     */
    suspend fun ensureVisitorData(): String? {
        innerTube.visitorData?.let { return it }
        if (System.currentTimeMillis() < visitorRetryAt) return null
        return visitorMutex.withLock {
            innerTube.visitorData?.let { return@withLock it }
            if (System.currentTimeMillis() < visitorRetryAt) return@withLock null
            val generation = sessionGeneration
            val fetched = try {
                innerTube.fetchFreshVisitorData()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (fetched == null) visitorRetryAt = System.currentTimeMillis() + VISITOR_BACKOFF_MS
            else adoptVisitor(fetched, generation)
            fetched
        }
    }

    fun clearCache() = cache.clear()

    // ---- transport -----------------------------------------------------------------------

    private suspend fun HttpResponse.json(): JsonElement = parsed(status.value, bodyAsText())

    private fun parsed(status: Int, text: String): JsonElement {
        if (status !in 200..299) {
            val message = runCatching { Json.parseToJsonElement(text).at("error", "message").string }.getOrNull()
            throw YTException(status, message ?: "HTTP $status")
        }
        return Json.parseToJsonElement(text)
    }

    private fun sapisidHash(sapisid: String): String {
        val now = System.currentTimeMillis() / 1000
        val digest = MessageDigest.getInstance("SHA-1").digest("$now $sapisid $ORIGIN".toByteArray())
        return "SAPISIDHASH ${now}_" + digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * One WEB InnerTube call. [body] is merged after the client context.
     *
     * Reads are asked again on a dropped connection or YouTube saying it's
     * busy (408, 5xx, a short 429), twice, about 0.4 s and 1.2 s later: one
     * blip on a train shouldn't be an error screen. A timeout isn't asked
     * again: it already took its full time, and two more would keep an error
     * off the screen for a minute on a dead network. Nor is anything once the
     * call has been at it for [RETRY_BUDGET_MS]. Writes go once, since a
     * create that timed out may still have happened.
     */
    private suspend fun post(endpoint: String, body: JsonObjectBuilder.() -> Unit): JsonElement {
        val retries = if (endpoint in READS) RETRIES else 0
        val started = System.currentTimeMillis()
        fun canRetry(attempt: Int) = attempt < retries && System.currentTimeMillis() - started < RETRY_BUDGET_MS
        var attempt = 0
        // Each try goes as the session the call began in: a retry after a switch of account would
        // otherwise answer one account's page with another's.
        val session = sessionParts()
        while (true) {
            if (session.generation != sessionGeneration) throw IOException("The session changed during the request")
            val answer = try {
                link.ask(again = retries > 0) { spare, begun -> send(if (spare) spareHttp else http, endpoint, session, begun, body) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (isTimeout(e) || !canRetry(attempt)) throw e
                delay(backoff(attempt++))
                continue
            }
            val status = answer.status
            val retryAfter = answer.retryAfter
            val busy = status == 408 || status in 500..599 || (status == 429 && retryAfter != null && retryAfter <= 5)
            if (busy && canRetry(attempt)) {
                delay(maxOf(backoff(attempt++), (retryAfter ?: 0L) * 1_000))
                continue
            }
            val json = parsed(status, answer.text)
            if (session.visitorData == null) json.at("responseContext", "visitorData").string?.let { adoptVisitor(it, session.generation) }
            return json
        }
    }

    /** Ktor's request, connect and socket timeouts, and the JDK's own (all IOExceptions). */
    private fun isTimeout(e: IOException): Boolean =
        e is HttpRequestTimeoutException || e is InterruptedIOException || e.javaClass.simpleName.contains("Timeout")

    private fun backoff(attempt: Int): Long {
        val base = if (attempt == 0) 400L else 1_200L
        return base + Random.nextLong(base / 2)
    }

    private suspend fun send(on: HttpClient, endpoint: String, session: SessionParts, begun: () -> Unit, body: JsonObjectBuilder.() -> Unit): Answer {
        // Without visitor data yet, the call goes without; its answer carries one, which [post] keeps.
        val visitor = session.visitorData
        val locale = innerTube.locale
        val auth = sapisidOf(session.cookie)
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", WEB_VERSION)
                    put("hl", locale.hl)
                    put("gl", locale.gl)
                    put("platform", "DESKTOP")
                    put("userAgent", USER_AGENT)
                    visitor?.let { put("visitorData", it) }
                }
                putJsonObject("user") {
                    put("lockedSafetyMode", false)
                    if (auth != null) session.dataSyncId?.let { put("onBehalfOfUser", it) }
                }
            }
            body()
        }
        return on.preparePost("$API/$endpoint") {
            // [link] gives up on one that isn't answered; one that is may take its time over a slow line.
            timeout { requestTimeoutMillis = REQUEST_TIMEOUT_MS }
            parameter("prettyPrint", false)
            header("X-Youtube-Client-Name", "1")
            header("X-Youtube-Client-Version", WEB_VERSION)
            header("Origin", ORIGIN)
            header("X-Origin", ORIGIN)
            header(HttpHeaders.Referrer, "$ORIGIN/")
            header(HttpHeaders.UserAgent, USER_AGENT)
            header(HttpHeaders.AcceptLanguage, "${locale.hl},en;q=0.8")
            visitor?.let { header("X-Goog-Visitor-Id", it) }
            val prefs = "PREF=hl=${locale.hl}&gl=${locale.gl}"
            val cookie = session.cookie
            header(HttpHeaders.Cookie, if (cookie.isNullOrBlank() || auth == null) prefs else cookie)
            if (auth != null) {
                header(HttpHeaders.Authorization, sapisidHash(auth))
                header("X-Goog-AuthUser", "0")
            }
            setBody(TextContent(payload.toString(), ContentType.Application.Json))
        }.execute { begun(); Answer(it.status.value, it.headers[HttpHeaders.RetryAfter]?.toLongOrNull(), it.bodyAsText()) }
    }

    private suspend fun browseJson(browseId: String? = null, params: String? = null, continuation: String? = null) = post("browse") {
        browseId?.let { put("browseId", it) }
        params?.let { put("params", it) }
        continuation?.let { put("continuation", it) }
    }

    // ---- discovery -----------------------------------------------------------------------

    /**
     * YouTube's own home feed. Signed out, YouTube no longer serves one (it
     * returns "Your watch history is off"), so the [Feed.message] says so and
     * the app composes a home from local history, subscriptions and topics.
     */
    suspend fun home(): Feed = cache.get("home:$isSignedIn", ttlMs = 10 * MINUTE) { Pages.feed(browseJson(HOME)) }

    /** Any browse page as a feed: a topic channel, a "See all", a library list. */
    suspend fun browse(browseId: String, params: String? = null, fresh: Boolean = false): Feed {
        val key = "browse:$browseId:$params"
        if (fresh) cache.remove(key)
        return cache.get(key, ttlMs = 15 * MINUTE) { Pages.feed(browseJson(browseId, params)) }
    }

    /** The next page of any feed, or the reloaded feed for a chip. */
    suspend fun more(token: String): Feed = cache.get("more:$token", ttlMs = 5 * MINUTE) { Pages.continuation(browseJson(continuation = token)) }

    /** A refresh needs the current page's chip token, not the one issued with yesterday's recommendations. */
    suspend fun homeFilter(title: String, token: String, fresh: Boolean): Feed {
        if (!fresh) return more(token)
        val home = browse(HOME, fresh = true)
        val current = home.chips.firstOrNull { it.title == title }?.token
            ?: throw YTException(0, "This Home filter is no longer available")
        return more(current).copy(chips = home.chips.map { it.copy(selected = it.title == title) })
    }

    suspend fun topic(topic: Topic, fresh: Boolean = false): Feed {
        val key = "topic:${topic.name}"
        if (fresh) cache.remove(key)
        return cache.get(key, ttlMs = 30 * MINUTE) { Pages.feed(browseJson(topic.browseId, topic.params)) }
    }

    // ---- search --------------------------------------------------------------------------

    suspend fun search(query: String, params: String? = null): SearchPage =
        cache.get("search:$query:$params", ttlMs = 10 * MINUTE) {
            Pages.search(post("search") { put("query", query); params?.let { put("params", it) } })
        }

    suspend fun searchMore(token: String): Feed = cache.get("more:$token", ttlMs = 5 * MINUTE) { Pages.continuation(post("search") { put("continuation", token) }) }

    suspend fun suggestions(input: String): List<String> {
        if (input.isBlank()) return emptyList()
        val locale = innerTube.locale
        val response = http.get(SUGGEST) {
            parameter("client", "youtube")
            parameter("ds", "yt")
            parameter("hl", locale.hl)
            parameter("gl", locale.gl)
            parameter("q", input)
            header(HttpHeaders.UserAgent, USER_AGENT)
        }
        if (response.status.value !in 200..299) return emptyList()
        return Pages.suggestions(response.bodyAsText())
    }

    // ---- watching ------------------------------------------------------------------------

    /** The watch page: details, chapters, comments entry, related videos and the playlist panel. */
    suspend fun watch(videoId: String, playlistId: String? = null, index: Int? = null, origin: Video? = null, fresh: Boolean = false): WatchPage {
        val key = "watch:$videoId:$playlistId"
        if (fresh) cache.remove(key)
        return cache.get(key, ttlMs = 15 * MINUTE) {
            Pages.watch(
                videoId,
                post("next") {
                    put("videoId", videoId)
                    playlistId?.let { put("playlistId", it) }
                    index?.let { put("index", it) }
                    put("racyCheckOk", true)
                    put("contentCheckOk", true)
                },
                origin,
            )
        }
    }

    /** Related videos beyond the first page. */
    suspend fun relatedMore(token: String): Feed = Pages.continuation(post("next") { put("continuation", token) })

    /** Fetches video comments via /next, falling back to /browse for community post threads (CONTINUATION_REQUEST_TYPE_BROWSE). */
    suspend fun comments(token: String): CommentsPage {
        val primary = CommentPages.comments(post("next") { put("continuation", token) })
        if (primary.comments.isNotEmpty() || primary.disabledReason != null || primary.countText != null) return primary
        return CommentPages.comments(post("browse") { put("continuation", token) })
    }

    /** Community post comment threads, pagination & replies require /browse directly. */
    suspend fun postComments(token: String): CommentsPage =
        CommentPages.comments(post("browse") { put("continuation", token) })

    /** Resolves a community post's comments continuation token on demand when the feed card omitted it. */
    suspend fun postCommentsToken(postId: String): String? {
        val cacheKey = "post-comments:$postId"
        cache.get(cacheKey, ttlMs = 10 * MINUTE) { "" }.takeIf { it.isNotBlank() }?.let { return it }
        val url = "https://www.youtube.com/post/$postId"
        val resolved = runCatching {
            val endpoint = post("navigation/resolve_url") { put("url", url) }["endpoint"]
            val browse = endpoint["browseEndpoint"]
            val browseId = browse["browseId"].string
            val params = browse["params"].string
            if (browseId != null) {
                val page = browseJson(browseId, params)
                extractPostCommentsToken(page)
            } else null
        }.getOrNull()
        val finalToken = if (!resolved.isNullOrBlank()) resolved else runCatching {
            val html = http.get(url) {
                header(HttpHeaders.UserAgent, USER_AGENT)
                header(HttpHeaders.Cookie, "SOCS=CAI")
            }.bodyAsText()
            val marker = Regex("""var\s+ytInitialData\s*=\s*(\{.+?\});\s*</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1)
                ?: Regex("""ytInitialData"\s*:\s*(\{.+?\})\s*,""", RegexOption.DOT_MATCHES_ALL)
                    .find(html)?.groupValues?.getOrNull(1)
            if (marker != null) extractPostCommentsToken(Json.parseToJsonElement(marker)) else null
        }.getOrNull()
        if (!finalToken.isNullOrBlank()) {
            cache.remove(cacheKey)
            cache.get(cacheKey, ttlMs = 10 * MINUTE) { finalToken }
        }
        return finalToken
    }

    private fun extractPostCommentsToken(root: JsonElement): String? {
        root.findFirst("commentsEntryPointHeaderRenderer")
            ?.findFirst("continuationCommand")?.get("token")?.string
            ?.let { return it }
        val sections = root.findAll("itemSectionRenderer")
        for (sec in sections) {
            val secId = sec["sectionIdentifier"].string.orEmpty()
            val targetId = sec["targetId"].string.orEmpty()
            if (secId.contains("comment", ignoreCase = true) || targetId.contains("comment", ignoreCase = true)) {
                sec.findFirst("continuationCommand")?.get("token")?.string?.let { return it }
            }
        }
        return root.findFirst("commentSectionRenderer")?.findFirst("continuationCommand")?.get("token")?.string
            ?: root.findAll("continuationItemRenderer").firstNotNullOfOrNull { item ->
                item.at("continuationEndpoint", "continuationCommand", "token")?.string?.takeIf { t -> t.length > 24 }
            }
    }

    // ---- channels & playlists ------------------------------------------------------------

    suspend fun channel(channelId: String, params: String? = null, fresh: Boolean = false): ChannelPage {
        val key = "channel:$channelId:$params"
        if (fresh) cache.remove(key)
        return cache.get(key, ttlMs = 15 * MINUTE) { Pages.channel(channelId, browseJson(channelId, params)) }
    }

    /** The signed-in bell inbox; pass back [InboxPage.continuation] for older ones. */
    suspend fun inbox(continuation: String? = null): InboxPage = Pages.inbox(post("notification/get_notification_menu") {
        if (continuation != null) put("ctoken", continuation) else put("notificationsMenuRequestType", "NOTIFICATIONS_MENU_REQUEST_TYPE_INBOX")
    })

    /** How many notifications arrived since the inbox was last opened, as the bell's badge shows. */
    suspend fun unseenNotifications(): Int =
        post("notification/get_unseen_count") {}.findFirst("unseenCount").int ?: 0

    /** The channel's About panel, from [ChannelPage.aboutToken]. */
    suspend fun channelAbout(token: String): ChannelAbout =
        cache.get("about:$token", ttlMs = 60 * MINUTE) { Pages.channelAbout(post("browse") { put("continuation", token) }) }

    /** Searches inside a channel, as its search tab does. */
    suspend fun channelSearch(channelId: String, query: String): Feed = Pages.feed(post("browse") {
        put("browseId", channelId)
        put("params", CHANNEL_SEARCH_PARAMS)
        put("query", query)
    })

    suspend fun playlist(id: String, fresh: Boolean = false): PlaylistPage {
        val plain = id.removePrefix("VL")
        if (fresh) cache.remove("playlist:$plain")
        return cache.get("playlist:$plain", ttlMs = 15 * MINUTE) { Pages.playlist(plain, browseJson("VL$plain")) }
    }

    // ---- shorts --------------------------------------------------------------------------

    /** The next batch of the endless Shorts sequence, kept briefly; pass back [ShortsBatch.continuation] to continue. */
    suspend fun shorts(continuation: String? = null, fresh: Boolean = false): ShortsBatch =
        cache.apply { if (fresh) remove("shorts:$continuation") }.get("shorts:$continuation", ttlMs = 5 * MINUTE) { Pages.shortsSequence(shortsRaw(continuation)) }

    /** The raw Shorts sequence, for research probes. */
    internal suspend fun shortsRaw(continuation: String? = null): JsonElement =
        post("reel/reel_watch_sequence") { put("sequenceParams", continuation ?: SHORTS_SEED) }

    /** Any InnerTube endpoint, raw, for research probes. */
    internal suspend fun raw(endpoint: String, body: JsonObjectBuilder.() -> Unit): JsonElement = post(endpoint, body)

    suspend fun shortInfo(videoId: String): ShortInfo =
        cache.get("short:$videoId", ttlMs = 15 * MINUTE) {
            kotlinx.coroutines.coroutineScope {
                // The sound credit is only in the Shorts player's own overlay; asked alongside, and optional.
                val reel = async {
                    runCatching {
                        post("reel/reel_item_watch") {
                            put("playerRequest", kotlinx.serialization.json.buildJsonObject { put("videoId", videoId) })
                            put("disablePlayerResponse", true)
                        }
                    }.getOrNull()
                }
                val info = Pages.shortInfo(videoId, post("next") { put("videoId", videoId); put("racyCheckOk", true); put("contentCheckOk", true) })
                info.copy(sound = reel.await()?.let(Pages::shortSound))
            }
        }

    /** The shorts that use a sound, from its [ShortSound.token] (and then the page's own continuation). */
    suspend fun soundPage(token: String): SoundPage =
        cache.get("sound:$token", ttlMs = 30 * MINUTE) { Pages.soundPage(post("browse") { put("continuation", token) }) }

    // ---- captions ------------------------------------------------------------------------

    /** What a player response carries besides streams: the caption tracks and the scrub storyboard. */
    private class PlayerExtras(val captions: List<CaptionTrack>, val storyboard: Storyboard?)

    /**
     * The WEB player is bot-checked without a PO token, so this asks the
     * clients InnerTubeX keeps working for playback, in turn, until one
     * answers with the video playable (its captions are then the real list).
     * Each gets [PLAYER_CLIENT_TIMEOUT_MS], more over a slow line. When none answers at
     * all this throws, so the empty result of a network outage isn't kept for an hour.
     */
    private suspend fun playerExtras(videoId: String): PlayerExtras = cache.get("player:$videoId", ttlMs = 60 * MINUTE) {
        ensureVisitorData()
        var captions = emptyList<CaptionTrack>()
        var storyboard: Storyboard? = null
        var answered = false
        for (client in PLAYER_CLIENTS) {
            val root = withTimeoutOrNull(link.patient(PLAYER_CLIENT_TIMEOUT_MS)) {
                runCatching { innerTube.player(client, videoId).json() }.getOrNull()
            } ?: continue
            answered = true
            if (captions.isEmpty()) captions = root.at("captions", "playerCaptionsTracklistRenderer", "captionTracks").arr.mapNotNull { t ->
                val url = t["baseUrl"].string ?: return@mapNotNull null
                CaptionTrack(
                    languageCode = t["languageCode"].string ?: return@mapNotNull null,
                    name = t["name"].text ?: t["languageCode"].string.orEmpty(),
                    isAuto = t["kind"].string == "asr",
                    url = url,
                )
            }
            if (storyboard == null) storyboard = Storyboard.parse(
                root.at("storyboards", "playerStoryboardSpecRenderer", "spec").string,
                root.at("videoDetails", "lengthSeconds").long,
            )
            if (root.at("playabilityStatus", "status").string == "OK") break
        }
        if (!answered) throw IOException("No player client answered for $videoId")
        PlayerExtras(captions, storyboard)
    }

    /** Caption tracks for [videoId]. */
    suspend fun captionTracks(videoId: String): List<CaptionTrack> = playerExtras(videoId).captions

    /** The scrub-preview storyboard of [videoId], or null for live streams and videos without one. */
    suspend fun storyboard(videoId: String): Storyboard? = playerExtras(videoId).storyboard

    /**
     * The HLS master playlist of an on-demand video, for Auto quality, or
     * null when no client offers one (bot-checked, unplayable, or a format
     * only the progressive streams carry).
     *
     * YouTube's iOS-family clients answer every video with one: variants from
     * 144p to 2160p in H.264 and VP9, the sound as separate renditions, all
     * served without a PO token and without the warm-up refusal fresh
     * progressive URLs get (measured on dQw4w9WgXcQ: segment 200 in 84 ms
     * right after the player answer). So the player can move up and down the
     * ladder with the connection, as YouTube's own Auto does.
     */
    suspend fun adaptiveManifest(videoId: String): AdaptiveManifest? = try {
        cache.get("hls:$videoId", ttlMs = 60 * MINUTE) {
            ensureVisitorData()
            var offline: java.io.IOException? = null
            fun CoroutineScope.ask(client: YouTubeClient, tube: InnerTube) = async {
                val answer = runCatching { tube.player(client, videoId).json() }
                (answer.exceptionOrNull() as? java.io.IOException)?.let { offline = it }
                val root = answer.getOrNull() ?: return@async null
                if (root.at("playabilityStatus", "status").string != "OK") return@async null
                if (root.at("videoDetails", "isLive").string == "true") return@async null
                val url = root.at("streamingData", "hlsManifestUrl").string ?: return@async null
                AdaptiveManifest(url, client.userAgent)
            }
            // Hedged: the first client alone, the next joining if it hasn't answered in a moment
            // (or answered nothing), and the first manifest from either wins.
            // Boxed, so "every client answered, none with a ladder" isn't mistaken for running out of time.
            val outcome = kotlinx.coroutines.withTimeoutOrNull(link.patient(HLS_TIMEOUT_MS)) {
                kotlinx.coroutines.coroutineScope {
                    val pending = ArrayList<kotlinx.coroutines.Deferred<AdaptiveManifest?>>()
                    var result: AdaptiveManifest? = null
                    for ((i, client) in HLS_CLIENTS.withIndex()) {
                        // The second on a connection of its own: the first's may be what's gone quiet.
                        pending += ask(client, if (i == 0) innerTube else spareTube())
                        val last = i == HLS_CLIENTS.lastIndex
                        // Wait for an answer from those asked so far: briefly, unless no one else is left to ask.
                        val deadline = if (last) Long.MAX_VALUE else link.patient(HLS_HEDGE_MS)
                        result = kotlinx.coroutines.withTimeoutOrNull(deadline) {
                            while (pending.isNotEmpty()) {
                                val (done, value) = kotlinx.coroutines.selects.select { pending.forEach { d -> d.onAwait { d to it } } }
                                pending.remove(done)
                                if (value != null) return@withTimeoutOrNull value
                            }
                            null
                        }
                        if (result != null) break
                    }
                    pending.forEach { it.cancel() }
                    listOf(result)
                }
            }
            outcome?.first()?.let { return@get it }
            // Not reaching YouTube (or not in time) says nothing about the video; that's for the caller to retry.
            offline?.let { throw it }
            if (outcome == null) throw java.io.IOException("No manifest answer for $videoId in time")
            throw YTException(0, "no adaptive manifest")
        }
    } catch (e: YTException) {
        null
    }

    /** Forgets [videoId]'s manifest, so the next play asks again (after a refusal). */
    fun forgetAdaptiveManifest(videoId: String) = cache.remove("hls:$videoId")

    /** A raw /player answer from [client], for research probes and tests. */
    internal suspend fun rawPlayer(client: YouTubeClient, videoId: String): JsonElement {
        ensureVisitorData()
        return innerTube.player(client, videoId).json()
    }

    /** Cues of [track], optionally machine-translated to [translateTo]. */
    suspend fun captionCues(track: CaptionTrack, translateTo: String? = null): List<Cue> {
        // The track's URL comes from the player response; it's only ever fetched from YouTube.
        require(isYouTubeHttps(track.url)) { "Caption track URL isn't YouTube's" }
        val url = buildString {
            append(track.url.replace(Regex("[&?]fmt=[^&]*"), ""))
            append("&fmt=json3")
            translateTo?.let { append("&tlang=").append(it) }
        }
        val root = http.get(url) { header(HttpHeaders.UserAgent, USER_AGENT) }.json()
        return root["events"].arr.mapNotNull { e ->
            val text = e["segs"].arr.joinToString("") { it["utf8"].string.orEmpty() }.trim()
            if (text.isEmpty()) return@mapNotNull null
            val start = e["tStartMs"].long ?: return@mapNotNull null
            Cue(start, start + (e["dDurationMs"].long ?: 2000L), text)
        }
    }

    // ---- links ---------------------------------------------------------------------------

    /** What a youtube.com link points at (a video, a channel, a playlist), as the app's own links resolve. */
    suspend fun resolveUrl(url: String): ResolvedUrl? = cache.get("resolve:$url", ttlMs = 60 * MINUTE) {
        val endpoint = post("navigation/resolve_url") { put("url", url) }["endpoint"]
        val browse = endpoint["browseEndpoint"]
        val watch = endpoint["watchEndpoint"]
        when {
            watch != null -> ResolvedUrl(videoId = watch["videoId"].string, playlistId = watch["playlistId"].string)
            browse != null -> browse["browseId"].string?.let { id ->
                if (id.startsWith("VL")) ResolvedUrl(playlistId = id.removePrefix("VL")) else ResolvedUrl(browseId = id, params = browse["params"].string)
            }
            else -> null
        }
    }

    // ---- account & actions ---------------------------------------------------------------

    suspend fun account(): AccountInfo? {
        if (!isSignedIn) return null
        return Pages.accountInfo(post("account/account_menu") {})
    }

    suspend fun rate(videoId: String, status: LikeStatus) {
        val endpoint = when (status) {
            LikeStatus.LIKE -> "like/like"
            LikeStatus.DISLIKE -> "like/dislike"
            LikeStatus.INDIFFERENT -> "like/removelike"
        }
        post(endpoint) { putJsonObject("target") { put("videoId", videoId) } }
        cache.removeWhere { it.startsWith("watch:$videoId") || it.startsWith("short:$videoId") || it == "playlist:LL" }
    }

    suspend fun subscribe(channelId: String, subscribe: Boolean) {
        post(if (subscribe) "subscription/subscribe" else "subscription/unsubscribe") { putJsonArray("channelIds") { add(channelId) } }
        cache.removeWhere { it.startsWith("channel:$channelId") || it.startsWith("watch:") || it.startsWith("browse:$SUBSCRIPTIONS") }
    }

    /** Saves someone else's playlist to the library, or removes it. */
    suspend fun savePlaylist(playlistId: String, save: Boolean) {
        post(if (save) "like/like" else "like/removelike") { putJsonObject("target") { put("playlistId", playlistId.removePrefix("VL")) } }
    }

    /** Adds [videoId] to one of the user's playlists; [WATCH_LATER] works here too. */
    suspend fun addToPlaylist(playlistId: String, videoId: String) {
        post("browse/edit_playlist") {
            put("playlistId", playlistId)
            putJsonArray("actions") { add(buildJsonObject { put("addedVideoId", videoId); put("action", "ACTION_ADD_VIDEO") }) }
        }
        cache.remove("playlist:$playlistId")
    }

    suspend fun removeFromPlaylist(playlistId: String, videoId: String) {
        post("browse/edit_playlist") {
            put("playlistId", playlistId)
            putJsonArray("actions") { add(buildJsonObject { put("removedVideoId", videoId); put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID") }) }
        }
        cache.remove("playlist:$playlistId")
    }

    /** The user's playlists for the "Save to" sheet, each with whether it already holds [videoId]. */
    suspend fun saveToOptions(videoId: String): List<Pair<Playlist, Boolean>> =
        Pages.saveToOptions(post("playlist/get_add_to_playlist") { putJsonArray("videoIds") { add(videoId) }; put("excludeWatchLater", false) })

    /** Creates a playlist, optionally seeded with [videoId], and returns its id. */
    suspend fun createPlaylist(title: String, private: Boolean = true, videoId: String? = null): String? = post("playlist/create") {
        put("title", title)
        put("privacyStatus", if (private) "PRIVATE" else "PUBLIC")
        videoId?.let { id -> putJsonArray("videoIds") { add(id) } }
    }.at("playlistId").string

    // ---- playback reporting --------------------------------------------------------------

    /**
     * Where to report a signed-in viewing of [videoId], or null when signed
     * out or no player answered with the URLs.
     *
     * Streams come from clients that play without signing in, and the
     * tracking URLs in those answers file a viewing under nobody. So this
     * asks the player again as the account: as WEB, whose pings are the ones
     * history is built from, then as the TV client, which still answers when
     * WEB is bot-checked.
     */
    suspend fun playbackTracking(videoId: String): PlaybackTracking? {
        if (!isSignedIn) return null
        // A miss isn't kept: the next viewing asks again.
        return try {
            cache.get("tracking:$videoId", ttlMs = 30 * MINUTE) { lookUpTracking(videoId) ?: throw YTException(0, "no tracking") }
        } catch (_: YTException) {
            null
        }
    }

    private suspend fun lookUpTracking(videoId: String): PlaybackTracking? {
        val web = runCatching {
            post("player") { put("videoId", videoId); put("racyCheckOk", true); put("contentCheckOk", true) }
        }.getOrNull()
        tracking(web, YouTubeClient.WEB)?.let { return it }
        ensureVisitorData()
        val tv = runCatching { innerTube.player(YouTubeClient.TVHTML5, videoId).json() }.getOrNull()
        return tracking(tv, YouTubeClient.TVHTML5)
    }

    private fun tracking(root: JsonElement?, client: YouTubeClient): PlaybackTracking? {
        val tracking = root?.at("playbackTracking") ?: return null
        val playback = tracking.at("videostatsPlaybackUrl", "baseUrl").string ?: return null
        return PlaybackTracking(playback, tracking.at("videostatsWatchtimeUrl", "baseUrl").string, client)
    }

    /**
     * The start ping of [report]'s viewing, at [positionSec]. Returns the
     * HTTP status, or null if it couldn't be sent.
     */
    suspend fun reportStart(tracking: PlaybackTracking, report: WatchReport, positionSec: Double, short: Boolean): Int? =
        runCatching {
            innerTube.registerPlayback(tracking.client, statsUrl(tracking.playbackUrl, short), report.cpn, currentMediaTime = positionSec.fmt())
                .status.value
        }.getOrNull()

    /** One watch-time ping of [report]'s viewing. Returns the HTTP status, or null if it couldn't be sent. */
    suspend fun reportWatchtime(tracking: PlaybackTracking, report: WatchReport, ping: WatchPing, short: Boolean): Int? {
        val base = tracking.watchtimeUrl ?: return null
        val url = statsUrl(base, short) + "&state=" + if (ping.playing) "playing" else "paused"
        return runCatching {
            innerTube.registerWatchtimeWithSession(
                client = tracking.client,
                url = url,
                cpn = report.cpn,
                startTimes = ping.startTimes,
                endTimes = ping.endTimes,
                currentMediaTime = ping.currentMediaTime,
                realTime = ping.realTime,
                final = ping.final,
                format = null,
                requestSession = innerTube.sessionSnapshot(),
            ).status.value
        }.getOrNull()
    }

    /** Without `el`, YouTube files a viewing as a Short (yt-dlp found the same); a video says it was a watch page. */
    private fun statsUrl(base: String, short: Boolean): String =
        if (short || Regex("[?&]el=").containsMatchIn(base)) base else "$base&el=detailpage"

    companion object {
        /**
         * Whether [cookie] makes a signed-in session, as [isSignedIn] says once it's set: for
         * knowing at launch, before the client (and its HTTP stack) has been built.
         */
        fun isSignedInCookie(cookie: String?): Boolean = sapisidOf(cookie?.let(::sanitizeCookieString)) != null

        internal fun isYouTubeHttps(url: String): Boolean {
            val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val host = parsed.host?.lowercase() ?: return false
            return parsed.scheme.equals("https", ignoreCase = true) && parsed.userInfo == null &&
                (parsed.port == -1 || parsed.port == 443) && (host == "youtube.com" || host.endsWith(".youtube.com"))
        }

        private fun sapisidOf(cookie: String?): String? =
            cookie?.split(';')?.map { it.trim() }?.associate { it.substringBefore('=') to it.substringAfter('=', "") }?.let {
                it["SAPISID"] ?: it["__Secure-3PAPISID"] ?: it["__Secure-1PAPISID"]
            }?.ifBlank { null }

        private const val MINUTE = 60_000L
        private const val RETRIES = 2
        /** Past this, a failing read isn't asked again; it's been long enough to show the error. */
        private const val RETRY_BUDGET_MS = 20_000L
        private const val REQUEST_TIMEOUT_MS = 45_000L
        private const val PLAYER_CLIENT_TIMEOUT_MS = 3_500L
        private const val VISITOR_BACKOFF_MS = 30_000L

        /** Endpoints that only read, so asking again can't do anything twice. */
        private val READS = setOf(
            "browse", "next", "search", "player", "reel/reel_watch_sequence", "reel/reel_item_watch", "navigation/resolve_url",
            "account/account_menu", "playlist/get_add_to_playlist",
            "notification/get_notification_menu", "notification/get_unseen_count", "live_chat/get_live_chat",
        )
        private const val ORIGIN = "https://www.youtube.com"
        private const val API = "$ORIGIN/youtubei/v1"
        private const val SUGGEST = "https://suggestqueries-clients6.youtube.com/complete/search"
        const val WEB_VERSION = "2.20260708.05.00"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

        private const val SHORTS_SEED = "CA8%3D"
        private const val CHANNEL_SEARCH_PARAMS = "EgZzZWFyY2jyBgQKAloA"
        private val HLS_CLIENTS = listOf(YouTubeClient.VISIONOS, YouTubeClient.IOS)
        private const val HLS_HEDGE_MS = 250L
        private const val HLS_TIMEOUT_MS = 16_000L
        private val PLAYER_CLIENTS = listOf(YouTubeClient.VISIONOS, YouTubeClient.ANDROID_VR_1_65_10, YouTubeClient.IOS, YouTubeClient.TVHTML5, YouTubeClient.WEB_EMBEDDED_PLAYER)

        const val HOME = "FEwhat_to_watch"
        const val SUBSCRIPTIONS = "FEsubscriptions"
        const val SUBSCRIBED_CHANNELS = "FEchannels"
        const val HISTORY = "FEhistory"
        const val PLAYLISTS = "FEplaylist_aggregation"
        const val LIBRARY = "FElibrary"
        const val WATCH_LATER = "WL"
        const val LIKED_VIDEOS = "LL"

        fun shareUrl(item: Item): String = when (item) {
            is Video -> if (item.isShort) "https://youtube.com/shorts/${item.id}" else "https://youtu.be/${item.id}"
            is Playlist -> "https://www.youtube.com/playlist?list=${item.id}"
            is app.oriel.core.model.Channel -> "https://www.youtube.com/channel/${item.id}"
            is app.oriel.core.model.Post -> "https://www.youtube.com/post/${item.id}"
        }
    }
}
