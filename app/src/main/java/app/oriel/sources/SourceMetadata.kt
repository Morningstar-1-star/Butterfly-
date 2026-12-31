package app.oriel.sources

import app.oriel.core.model.Comment
import app.oriel.util.Format
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches rich public metadata & comments for non-YouTube sources using isolated cookie-free REST APIs:
 * - Dailymotion: api.dailymotion.com/video/<id>
 * - Bilibili: api.bilibili.com/x/web-interface/view + /x/v2/reply
 * - Archive.org: archive.org/metadata/<id> (description, creator, downloads, reviews as comments)
 * Falls back cleanly to whatever StreamData already extracted for other sources.
 */
object SourceMetadata {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    data class EnrichedMeta(
        val channelName: String? = null,
        val channelAvatar: String? = null,
        val description: String? = null,
        val viewsText: String? = null,
        val likesText: String? = null,
        val publishedText: String? = null,
        val durationSec: Int? = null,
        val tags: List<String> = emptyList(),
        val comments: List<Comment> = emptyList(),
    )

    suspend fun enrich(http: OkHttpClient, entry: ExternalStreams.Entry): EnrichedMeta? = withContext(Dispatchers.IO) {
        val pid = entry.providerId?.lowercase().orEmpty()
        val link = entry.sourceLink.orEmpty().ifBlank { entry.url }
        runCatching {
            when {
                pid == "dailymotion" || link.contains("dailymotion.com", true) -> fetchDailymotion(http, link)
                pid == "bilibili" || link.contains("bilibili.com", true) || link.contains("BV", true) -> fetchBilibili(http, link)
                pid == "archiveorg" || pid == "archive_org" || link.contains("archive.org", true) -> fetchArchiveOrg(http, link)
                else -> null
            }
        }.getOrNull()
    }

    private fun getJsonObj(http: OkHttpClient, url: String, referer: String? = null): JsonObject? {
        val req = Request.Builder().url(url).header("User-Agent", UA).apply {
            if (!referer.isNullOrBlank()) header("Referer", referer)
        }.build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val txt = resp.body.string().trim()
            if (!txt.startsWith("{")) return@use null
            json.parseToJsonElement(txt) as? JsonObject
        }
    }

    private fun fetchDailymotion(http: OkHttpClient, link: String): EnrichedMeta? {
        val id = Regex("""/video/([A-Za-z0-9]+)""").find(link)?.groupValues?.getOrNull(1)
            ?: Regex("""dai\.ly/([A-Za-z0-9]+)""").find(link)?.groupValues?.getOrNull(1)
            ?: link.trimEnd('/').substringAfterLast('/').substringBefore('?').substringBefore('_')
        if (id.isBlank()) return null
        val url = "https://api.dailymotion.com/video/$id?fields=id,title,description,views_total,likes_total,created_time,duration,owner.screenname,owner.avatar_240_url,owner.avatar_120_url,tags"
        val obj = getJsonObj(http, url, "https://www.dailymotion.com/") ?: return null
        val views = obj.long("views_total")?.takeIf { it > 0 }?.let { "${Format.compact(it)} views" }
        val likes = obj.long("likes_total")?.takeIf { it > 0 }?.let(Format::compact)
        val created = obj.long("created_time")?.takeIf { it > 0 }?.let { formatDate(it * 1000L) }
        val tags = (obj["tags"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val desc = obj.str("description")?.replace(Regex("<[^>]+>"), " ")?.trim()?.takeIf { it.isNotBlank() }
        return EnrichedMeta(
            channelName = obj.str("owner.screenname"),
            channelAvatar = obj.str("owner.avatar_240_url") ?: obj.str("owner.avatar_120_url"),
            description = desc,
            viewsText = views,
            likesText = likes,
            publishedText = created,
            durationSec = obj.int("duration"),
            tags = tags,
        )
    }

    private fun fetchBilibili(http: OkHttpClient, link: String): EnrichedMeta? {
        val bvid = Regex("""(BV[A-Za-z0-9]{10})""").find(link)?.groupValues?.getOrNull(1) ?: return null
        val obj = getJsonObj(http, "https://api.bilibili.com/x/web-interface/view?bvid=$bvid", "https://www.bilibili.com/") ?: return null
        if (obj.int("code") != 0) return null
        val data = obj["data"] as? JsonObject ?: return null
        val aid = data.long("aid") ?: 0L
        val owner = data["owner"] as? JsonObject
        val stat = data["stat"] as? JsonObject
        val views = stat?.long("view")?.takeIf { it > 0 }?.let { "${Format.compact(it)} views" }
        val likes = stat?.long("like")?.takeIf { it > 0 }?.let(Format::compact)
        val pub = data.long("pubdate")?.takeIf { it > 0 }?.let { formatDate(it * 1000L) }
        val comments = if (aid > 0) fetchBilibiliComments(http, aid) else emptyList()
        return EnrichedMeta(
            channelName = owner?.str("name"),
            channelAvatar = owner?.str("face")?.replace("http://", "https://"),
            description = data.str("desc")?.takeIf { it.isNotBlank() },
            viewsText = views,
            likesText = likes,
            publishedText = pub,
            durationSec = data.int("duration"),
            tags = listOfNotNull(data.str("tname")),
            comments = comments,
        )
    }

    private fun fetchBilibiliComments(http: OkHttpClient, aid: Long): List<Comment> = runCatching {
        val obj = getJsonObj(http, "https://api.bilibili.com/x/v2/reply?type=1&oid=$aid&sort=2&ps=20&pn=1", "https://www.bilibili.com/") ?: return@runCatching emptyList()
        val replies = (obj["data"] as? JsonObject)?.get("replies") as? JsonArray ?: return@runCatching emptyList()
        replies.mapNotNull { elem ->
            val r = elem as? JsonObject ?: return@mapNotNull null
            val member = r["member"] as? JsonObject
            val content = (r["content"] as? JsonObject)?.str("message") ?: return@mapNotNull null
            val rpid = r.str("rpid") ?: return@mapNotNull null
            Comment(
                id = "bili:$rpid",
                author = member?.str("uname") ?: "Bilibili User",
                authorAvatar = member?.str("avatar")?.replace("http://", "https://"),
                text = content,
                published = r.long("ctime")?.let { formatDate(it * 1000L) },
                likes = r.long("like")?.takeIf { it > 0 }?.let(Format::compact),
                replyCount = r.int("rcount") ?: 0,
            )
        }
    }.getOrDefault(emptyList())

    private fun fetchArchiveOrg(http: OkHttpClient, link: String): EnrichedMeta? {
        val id = Regex("""/(?:details|download)/([^/?#]+)""").find(link)?.groupValues?.getOrNull(1)
            ?: link.trimEnd('/').substringAfterLast('/').substringBefore('?')
        if (id.isBlank()) return null
        val obj = getJsonObj(http, "https://archive.org/metadata/$id", "https://archive.org/") ?: return null
        val meta = obj["metadata"] as? JsonObject
        val reviews = obj["reviews"] as? JsonArray
        val comments = reviews?.mapIndexedNotNull { idx, elem ->
            val r = elem as? JsonObject ?: return@mapIndexedNotNull null
            val title = r.str("reviewtitle").orEmpty()
            val body = r.str("reviewbody").orEmpty()
            val text = listOf(title, body).filter { it.isNotBlank() }.joinToString("\n")
            if (text.isBlank()) return@mapIndexedNotNull null
            Comment(
                id = "ia:$id:$idx",
                author = r.str("reviewer") ?: "Archive Reviewer",
                text = text,
                published = r.str("reviewdate")?.take(10),
                likes = r.str("stars")?.let { "★ $it" },
            )
        }.orEmpty()
        val rawDesc = meta?.str("description")?.replace(Regex("<[^>]+>"), " ")?.trim()
        val creator = meta?.get("creator")?.let {
            when (it) {
                is JsonArray -> it.firstOrNull()?.jsonPrimitive?.contentOrNull
                else -> it.jsonPrimitive.contentOrNull
            }
        }
        val subject = meta?.get("subject")?.let {
            when (it) {
                is JsonArray -> it.mapNotNull { e -> e.jsonPrimitive.contentOrNull }.take(6)
                else -> it.jsonPrimitive.contentOrNull?.split(',', ';')?.map { s -> s.trim() }?.filter { s -> s.isNotEmpty() }.orEmpty()
            }
        }.orEmpty()
        return EnrichedMeta(
            channelName = creator,
            description = rawDesc,
            viewsText = meta?.long("downloads")?.let { "${Format.compact(it)} downloads" },
            publishedText = meta?.str("publicdate")?.take(10) ?: meta?.str("year"),
            tags = subject,
            comments = comments,
        )
    }

    private fun formatDate(ms: Long): String = runCatching {
        SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(ms))
    }.getOrDefault("")

    private fun JsonObject.str(key: String): String? = runCatching { this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } }.getOrNull()
    private fun JsonObject.int(key: String): Int? = runCatching { this[key]?.jsonPrimitive?.intOrNull }.getOrNull()
    private fun JsonObject.long(key: String): Long? = runCatching { this[key]?.jsonPrimitive?.longOrNull }.getOrNull()
}
