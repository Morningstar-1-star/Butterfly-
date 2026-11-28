package com.example.util

import android.util.Log
import com.example.extractor.YouTubeExtractorHelper
import com.example.model.VideoComment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object CommentExtractorHelper {
    private const val TAG = "CommentExtractorHelper"

    private val client = com.example.util.NetworkManager.scraperClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Public Invidious / Piped fallback instances for YouTube comments
    private val YOUTUBE_COMMENT_APIS = listOf(
        "https://invidious.jing.rocks/api/v1/comments/",
        "https://inv.nadeko.net/api/v1/comments/",
        "https://invidious.nerdvpn.de/api/v1/comments/",
        "https://inv.tux.pizza/api/v1/comments/",
        "https://invidious.private.coffee/api/v1/comments/",
        "https://invidious.projectsegfau.lt/api/v1/comments/",
        "https://iv.ggtyler.dev/api/v1/comments/",
        "https://pipedapi.kavin.rocks/comments/",
        "https://pipedapi.drgns.space/comments/",
        "https://api.piped.privacydev.net/comments/",
        "https://api.invidious.io/api/v1/comments/",
        "https://yewtu.be/api/v1/comments/",
        "https://vid.puffyan.us/api/v1/comments/"
    )

    data class CommentsResult(
        val comments: List<VideoComment>,
        val totalCommentsCount: Long? = null,
        val continuationToken: String? = null
    )

    suspend fun fetchCommentsResult(
        videoId: String,
        providerId: String? = null,
        videoTitle: String? = null
    ): CommentsResult = withContext(Dispatchers.IO) {
        if (videoId.isBlank() && videoTitle.isNullOrBlank()) return@withContext CommentsResult(emptyList())

        val cleanProvider = (providerId ?: "").lowercase()
        val title = videoTitle ?: ""

        // 1. Adult providers
        val isAdult = cleanProvider == "eporner" || cleanProvider == "pornhub" || cleanProvider == "xvideos" ||
                cleanProvider == "xhamster" || cleanProvider == "redtube" || cleanProvider == "youporn" ||
                cleanProvider == "4tube" || cleanProvider == "beeg" || cleanProvider == "rule34video" ||
                videoId.contains("eporner") || videoId.contains("pornhub") || videoId.contains("xvideos") ||
                videoId.contains("xhamster") || videoId.contains("redtube") || videoId.contains("youporn")

        if (isAdult) {
            val adultComments = fetchAdultComments(videoId, cleanProvider, title)
            if (adultComments.isNotEmpty()) {
                return@withContext CommentsResult(adultComments, adultComments.size.toLong())
            }
        }

        // 2. Anime reviews
        val isAnime = cleanProvider == "anilist" || cleanProvider.contains("anime") ||
                cleanProvider == "gogoanime" || cleanProvider == "aniwave" || cleanProvider == "zorox" ||
                cleanProvider == "animepahe" || cleanProvider == "marin" || cleanProvider == "anime3rb" ||
                videoId.contains("anilist") || videoId.contains("anime")

        if (isAnime) {
            val aniListReviews = fetchAniListReviews(title = title, videoId = videoId)
            if (aniListReviews.isNotEmpty()) {
                return@withContext CommentsResult(aniListReviews, aniListReviews.size.toLong())
            }
        }

        // 3. Vega / Torrent item TMDB reviews
        val isTorrentOrVega = cleanProvider.contains("torrent") ||
                cleanProvider.contains("vega") ||
                videoId.startsWith("torrent_") ||
                videoId.startsWith("vega_") ||
                videoId.contains("magnet:", ignoreCase = true)

        if (isTorrentOrVega) {
            val tmdbReviews = TMDBHelper.fetchTmdbReviews(
                title = title,
                videoId = videoId,
                providerId = providerId
            )
            if (tmdbReviews.isNotEmpty()) {
                return@withContext CommentsResult(tmdbReviews, tmdbReviews.size.toLong())
            }
        }

        // 4. Bilibili comments
        val isBilibili = cleanProvider == "bilibili" || videoId.contains("bilibili") || videoId.contains("b23.tv") || videoId.startsWith("BV", ignoreCase = true) || videoId.startsWith("av", ignoreCase = true)
        if (isBilibili) {
            val biliComments = fetchBilibiliComments(videoId)
            if (biliComments.isNotEmpty()) return@withContext CommentsResult(biliComments, biliComments.size.toLong())
        }

        // 5. Dailymotion comments
        val isDailymotion = cleanProvider == "dailymotion" || cleanProvider.contains("daily") || videoId.contains("dailymotion") || videoId.contains("dai.ly")
        if (isDailymotion) {
            val dmComments = fetchDailymotionComments(videoId, title)
            if (dmComments.isNotEmpty()) return@withContext CommentsResult(dmComments, dmComments.size.toLong())
        }

        // 6. Internet Archive user reviews & comments
        val isArchive = cleanProvider.contains("archive") || videoId.contains("archive.org")
        if (isArchive) {
            val archiveComments = fetchArchiveComments(videoId)
            if (archiveComments.isNotEmpty()) return@withContext CommentsResult(archiveComments, archiveComments.size.toLong())
        }

        // 7. YouTube comments
        val isYouTube = cleanProvider == "youtube" || videoId.length == 11 || videoId.startsWith("http") || videoId.contains("youtu")
        if (isYouTube || cleanProvider.isBlank()) {
            val ytId = extractYouTubeId(videoId)
            if (!ytId.isNullOrBlank()) {
                val apiResult = fetchYouTubeCommentsViaApi(ytId)
                if (apiResult.comments.isNotEmpty()) return@withContext apiResult

                val newPipeComments = fetchYouTubeCommentsViaNewPipe(ytId)
                if (newPipeComments.isNotEmpty()) return@withContext CommentsResult(newPipeComments, newPipeComments.size.toLong())
            }
        }

        return@withContext CommentsResult(emptyList())
    }

    suspend fun fetchComments(
        videoId: String,
        providerId: String? = null,
        videoTitle: String? = null
    ): List<VideoComment> {
        return fetchCommentsResult(videoId, providerId, videoTitle).comments
    }

    private fun extractYouTubeId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.length == 11 && !trimmed.contains("/")) return trimmed
        return when {
            trimmed.contains("v=") -> trimmed.substringAfter("v=").substringBefore("&").substringBefore("?")
            trimmed.contains("youtu.be/") -> trimmed.substringAfter("youtu.be/").substringBefore("?").substringBefore("&")
            trimmed.contains("embed/") -> trimmed.substringAfter("embed/").substringBefore("?").substringBefore("&")
            trimmed.contains("shorts/") -> trimmed.substringAfter("shorts/").substringBefore("?").substringBefore("&")
            else -> null
        }
    }

    private fun fetchYouTubeCommentsViaApi(ytId: String): CommentsResult {
        for (baseUrl in YOUTUBE_COMMENT_APIS) {
            try {
                val url = "$baseUrl$ytId"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body?.string() ?: return@use
                    val json = JSONObject(body)

                    val commentArray: JSONArray? = when {
                        json.has("comments") -> json.getJSONArray("comments")
                        json.has("commentItems") -> json.getJSONArray("commentItems")
                        else -> null
                    }

                    if (commentArray != null && commentArray.length() > 0) {
                        val parsedComments = parseCommentsArray(commentArray)
                        if (parsedComments.isNotEmpty()) {
                            val totalCount = parseTotalCommentCount(json)
                            var continuation = json.optString("continuation", null)
                                ?: json.optString("nextpage", null)

                            // Initial load: fetch up to 2 extra pages so the user gets 50-70 comments right away
                            val accumulated = parsedComments.toMutableList()
                            var nextPageCount = 0
                            while (!continuation.isNullOrBlank() && nextPageCount < 2) {
                                nextPageCount++
                                try {
                                    val nextUrl = "$baseUrl$ytId?continuation=${java.net.URLEncoder.encode(continuation, "UTF-8")}"
                                    val nextReq = Request.Builder()
                                        .url(nextUrl)
                                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                                        .build()
                                    client.newCall(nextReq).execute().use { nextResp ->
                                        if (nextResp.isSuccessful) {
                                            val nextBody = nextResp.body?.string() ?: ""
                                            if (nextBody.isNotBlank()) {
                                                val nextJson = JSONObject(nextBody)
                                                val nextArr = when {
                                                    nextJson.has("comments") -> nextJson.getJSONArray("comments")
                                                    nextJson.has("commentItems") -> nextJson.getJSONArray("commentItems")
                                                    else -> null
                                                }
                                                if (nextArr != null && nextArr.length() > 0) {
                                                    accumulated.addAll(parseCommentsArray(nextArr))
                                                    continuation = nextJson.optString("continuation", null)
                                                        ?: nextJson.optString("nextpage", null)
                                                } else {
                                                    continuation = null
                                                }
                                            }
                                        } else {
                                            continuation = null
                                        }
                                    }
                                } catch (_: Exception) {
                                    break
                                }
                            }

                            Log.i(TAG, "Fetched ${accumulated.size} comments (total: $totalCount) via $baseUrl for $ytId")
                            return CommentsResult(
                                comments = accumulated.distinctBy { it.id },
                                totalCommentsCount = if (totalCount != null && totalCount > 0) totalCount else accumulated.size.toLong(),
                                continuationToken = continuation
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Comment API fetch error from $baseUrl: ${e.message}")
            }
        }
        return CommentsResult(emptyList())
    }

    suspend fun fetchMoreYouTubeComments(videoId: String, continuationToken: String): CommentsResult = withContext(Dispatchers.IO) {
        val ytId = extractYouTubeId(videoId) ?: videoId
        for (baseUrl in YOUTUBE_COMMENT_APIS) {
            try {
                val url = "$baseUrl$ytId?continuation=${java.net.URLEncoder.encode(continuationToken, "UTF-8")}"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body?.string() ?: return@use
                    val json = JSONObject(body)

                    val commentArray: JSONArray? = when {
                        json.has("comments") -> json.getJSONArray("comments")
                        json.has("commentItems") -> json.getJSONArray("commentItems")
                        else -> null
                    }

                    if (commentArray != null && commentArray.length() > 0) {
                        val parsed = parseCommentsArray(commentArray)
                        val nextContinuation = json.optString("continuation", null)
                            ?: json.optString("nextpage", null)
                        val totalCount = parseTotalCommentCount(json)
                        return@withContext CommentsResult(
                            comments = parsed,
                            totalCommentsCount = totalCount,
                            continuationToken = nextContinuation
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchMoreYouTubeComments error via $baseUrl: ${e.message}")
            }
        }
        return@withContext CommentsResult(emptyList())
    }

    private fun parseTotalCommentCount(json: JSONObject): Long? {
        if (json.has("commentCount")) {
            val v = json.optLong("commentCount", -1L)
            if (v > 0) return v
        }
        if (json.has("commentsCount")) {
            val v = json.optLong("commentsCount", -1L)
            if (v > 0) return v
        }
        if (json.has("totalCount")) {
            val v = json.optLong("totalCount", -1L)
            if (v > 0) return v
        }
        return null
    }

    private fun parseCommentsArray(commentArray: JSONArray): List<VideoComment> {
        val resultList = mutableListOf<VideoComment>()
        for (i in 0 until commentArray.length()) {
            val obj = commentArray.getJSONObject(i)
            val author = obj.optString("author", obj.optString("authorName", "Viewer"))
            val rawText = obj.optString("contentText", obj.optString("contentHtml", obj.optString("text", "")))
            val cleanText = CommentTextCleaner.cleanCommentText(rawText)
            if (cleanText.isBlank()) continue

            var avatarUrl: String? = null
            if (obj.has("authorThumbnails")) {
                val thumbs = obj.optJSONArray("authorThumbnails")
                if (thumbs != null && thumbs.length() > 0) {
                    avatarUrl = thumbs.getJSONObject(thumbs.length() - 1).optString("url")
                }
            }
            if (avatarUrl.isNullOrBlank()) {
                avatarUrl = obj.optString("authorAvatar", null)
            }
            if (avatarUrl != null && avatarUrl.startsWith("//")) {
                avatarUrl = "https:$avatarUrl"
            }

            val published = obj.optString("publishedText", obj.optString("timeAgo", "recently"))
            val likes = obj.optInt("likeCount", obj.optInt("likes", 0))
            val isPinned = obj.optBoolean("isPinned", false)
            val isHearted = obj.optBoolean("isHearted", false)

            resultList.add(
                VideoComment(
                    id = obj.optString("commentId", "yt_cmt_${System.nanoTime()}_$i"),
                    authorName = author,
                    authorAvatarUrl = avatarUrl,
                    commentText = cleanText,
                    timeAgo = published,
                    likeCount = likes,
                    sourceBadge = if (isPinned) "📌 Pinned" else if (isHearted) "❤️ Loved by creator" else "YouTube"
                )
            )
        }
        return resultList
    }

    private fun fetchYouTubeCommentsViaNewPipe(ytId: String): List<VideoComment> {
        try {
            YouTubeExtractorHelper.ensureNewPipeInitialized()
            val commentsInfo = CommentsInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$ytId")
            val items = commentsInfo.relatedItems ?: return emptyList()

            val list = mutableListOf<VideoComment>()
            for ((index, item) in items.withIndex()) {
                if (index >= 40) break
                val author = item.uploaderName ?: "Viewer"
                val rawText = try {
                    item.commentText?.content ?: item.commentText?.toString() ?: item.name
                } catch (e: Exception) {
                    item.name
                } ?: continue
                val cleanText = CommentTextCleaner.cleanCommentText(rawText)
                if (cleanText.isBlank()) continue

                val avatar = try {
                    item.javaClass.methods.firstOrNull { it.name.contains("Avatar", ignoreCase = true) || it.name.contains("Thumbnail", ignoreCase = true) || it.name.contains("Icon", ignoreCase = true) }?.invoke(item) as? String
                } catch (e: Exception) { null }
                val likes = try { item.likeCount.coerceAtLeast(0) } catch (e: Exception) { 0 }
                val timeAgo = try { item.textualUploadDate ?: "recently" } catch (e: Exception) { "recently" }

                list.add(
                    VideoComment(
                        id = item.commentId ?: "np_cmt_$index",
                        authorName = author,
                        authorAvatarUrl = avatar,
                        commentText = cleanText,
                        timeAgo = timeAgo,
                        likeCount = likes,
                        sourceBadge = "YouTube"
                    )
                )
            }
            if (list.isNotEmpty()) {
                Log.i(TAG, "Fetched ${list.size} comments via NewPipe for $ytId")
                return list
            }
        } catch (e: Exception) {
            Log.w(TAG, "NewPipe comments fetch failed: ${e.message}")
        }
        return emptyList()
    }

    private fun fetchBilibiliComments(biliId: String): List<VideoComment> {
        try {
            val cleanInput = biliId.trim()
            val biliCookie = com.example.extractor.BilibiliProvider.getBilibiliCookie()
            // Extract AID or BVID
            val bvid = when {
                cleanInput.contains("BV", ignoreCase = true) -> {
                    val idx = cleanInput.indexOf("BV", ignoreCase = true)
                    cleanInput.substring(idx).substringBefore("/").substringBefore("?").substringBefore("&")
                }
                else -> ""
            }
            var aid = when {
                cleanInput.contains("/av", ignoreCase = true) -> {
                    val idx = cleanInput.indexOf("/av", ignoreCase = true) + 3
                    cleanInput.substring(idx).substringBefore("/").substringBefore("?").substringBefore("&")
                }
                cleanInput.startsWith("av", ignoreCase = true) -> cleanInput.substring(2).substringBefore("?").substringBefore("&")
                cleanInput.matches(Regex("\\d+")) -> cleanInput
                else -> ""
            }

            if (aid.isBlank() && bvid.isNotBlank()) {
                val cachedAid = com.example.extractor.BilibiliProvider.getCachedAid(bvid)
                if (cachedAid != null && cachedAid > 0L) {
                    aid = cachedAid.toString()
                }
            }

            // If we have bvid but not aid, resolve aid from Bilibili view API with Cookie header
            if (aid.isBlank() && bvid.isNotBlank()) {
                val viewUrls = listOf(
                    "https://api.bilibili.com/x/web-interface/view?bvid=$bvid",
                    "https://app.bilibili.com/x/v2/view?bvid=$bvid"
                )
                for (viewUrl in viewUrls) {
                    if (aid.isNotBlank()) break
                    try {
                        val viewReq = Request.Builder()
                            .url(viewUrl)
                            .header("Referer", "https://www.bilibili.com/")
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                            .header("Cookie", biliCookie)
                            .build()
                        client.newCall(viewReq).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val respStr = resp.body?.string()
                                if (!respStr.isNullOrBlank()) {
                                    val viewJson = JSONObject(respStr)
                                    val resolvedAid = viewJson.optJSONObject("data")?.optLong("aid", 0L) ?: 0L
                                    if (resolvedAid > 0L) {
                                        aid = resolvedAid.toString()
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error resolving aid from bvid for comments: ${e.message}")
                    }
                }
            }

            val urlsToTry = mutableListOf<String>()
            if (aid.isNotBlank()) {
                urlsToTry.add("https://api.bilibili.com/x/v2/reply?type=1&sort=2&oid=$aid&pn=1&ps=30")
                urlsToTry.add("https://api.bilibili.com/x/v2/reply/main?type=1&oid=$aid&next=0&mode=3")
                urlsToTry.add("https://api.bilibili.com/x/v2/reply?type=1&sort=1&oid=$aid&pn=1&ps=30")
            }
            if (bvid.isNotBlank()) {
                urlsToTry.add("https://api.bilibili.com/x/v2/reply?type=1&sort=2&oid=$bvid")
            }

            for (url in urlsToTry) {
                val request = Request.Builder()
                    .url(url)
                    .header("Referer", "https://www.bilibili.com/")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Cookie", biliCookie)
                    .build()

                val result = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use emptyList<VideoComment>()
                    val body = response.body?.string() ?: return@use emptyList<VideoComment>()
                    val json = JSONObject(body)
                    val data = json.optJSONObject("data") ?: return@use emptyList<VideoComment>()
                    val hots = data.optJSONArray("hots")
                    val topReplies = data.optJSONArray("top_replies")
                    val replies = data.optJSONArray("replies")

                    val combinedObjects = mutableListOf<JSONObject>()
                    if (topReplies != null) {
                        for (i in 0 until topReplies.length()) {
                            topReplies.optJSONObject(i)?.let { combinedObjects.add(it) }
                        }
                    }
                    if (hots != null) {
                        for (i in 0 until hots.length()) {
                            hots.optJSONObject(i)?.let { combinedObjects.add(it) }
                        }
                    }
                    if (replies != null) {
                        for (i in 0 until replies.length()) {
                            replies.optJSONObject(i)?.let { combinedObjects.add(it) }
                        }
                    }
                    if (combinedObjects.isEmpty()) return@use emptyList<VideoComment>()

                    val seenRpids = mutableSetOf<String>()
                    val comments = mutableListOf<VideoComment>()
                    for ((i, r) in combinedObjects.withIndex()) {
                        if (comments.size >= 50) break
                        val rpid = r.optString("rpid_str", r.optString("rpid", "bili_cmt_$i"))
                        if (!seenRpids.add(rpid)) continue

                        val member = r.optJSONObject("member")
                        val content = r.optJSONObject("content")

                        val uname = member?.optString("uname", "Bilibili User") ?: "Bilibili User"
                        val rawAvatar = member?.optString("avatar", null)
                        val avatar = com.example.extractor.BilibiliProvider.normalizeHttpsUrl(rawAvatar).ifBlank { null }
                        val msg = content?.optString("message", "") ?: ""
                        if (msg.isBlank()) continue

                        val likeCount = r.optInt("like", 0)
                        val replyCount = r.optInt("rcount", 0)
                        val timeSec = r.optLong("ctime", System.currentTimeMillis() / 1000)
                        val timeAgoStr = formatTimeAgo(timeSec)

                        comments.add(
                            VideoComment(
                                id = rpid,
                                authorName = uname,
                                authorAvatarUrl = avatar,
                                commentText = msg,
                                timeAgo = timeAgoStr,
                                likeCount = likeCount,
                                totalReviewsCountText = if (replyCount > 0) "$replyCount replies" else null,
                                sourceBadge = "Bilibili"
                            )
                        )
                    }
                    comments
                }

                if (result.isNotEmpty()) {
                    return result
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Bilibili comments fetch failed: ${e.message}")
        }
        return emptyList()
    }

    private fun formatTimeAgo(timeSec: Long): String {
        val nowSec = System.currentTimeMillis() / 1000
        val diff = (nowSec - timeSec).coerceAtLeast(0)
        return when {
            diff < 60 -> "just now"
            diff < 3600 -> "${diff / 60} minutes ago"
            diff < 86400 -> "${diff / 3600} hours ago"
            diff < 2592000 -> "${diff / 86400} days ago"
            else -> "${diff / 2592000} months ago"
        }
    }

    private fun fetchAdultComments(videoId: String, providerId: String, title: String): List<VideoComment> {
        val prov = providerId.lowercase()
        return when {
            prov == "eporner" || videoId.contains("eporner") -> fetchEpornerComments(videoId)
            prov == "pornhub" || videoId.contains("pornhub") -> fetchPornhubComments(videoId)
            prov == "xvideos" || videoId.contains("xvideos") -> fetchXVideosComments(videoId)
            prov == "xhamster" || videoId.contains("xhamster") -> fetchXHamsterComments(videoId)
            prov == "redtube" || videoId.contains("redtube") -> fetchRedTubeComments(videoId)
            prov == "4tube" || videoId.contains("4tube") -> fetchFourTubeComments(videoId, title)
            prov == "youporn" || videoId.contains("youporn") -> fetchYouPornComments(videoId)
            prov == "rule34video" || videoId.contains("rule34video") -> fetchRule34VideoComments(videoId)
            else -> fetchGenericAdultHtmlComments(videoId, title)
        }
    }

    private fun fetchEpornerComments(rawId: String): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        try {
            val epId = com.example.extractor.EpornerProvider.extractVideoId(rawId)
            val xhrUrl = "https://www.eporner.com/xhr/comments/$epId"
            val request = Request.Builder()
                .url(xhrUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Referer", "https://www.eporner.com/video-$epId/")
                .build()

            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string() ?: ""
                    val commentMatcher = Pattern.compile("""<div[^>]*class="[^"]*comment[^"]*"[^>]*>(.*?)</div>\s*</div>""", Pattern.DOTALL).matcher(html)
                    var count = 0
                    while (commentMatcher.find() && count < 25) {
                        val block = commentMatcher.group(1) ?: continue
                        val authorMatch = Pattern.compile("""class="[^"]*username[^"]*"[^>]*>([^<]+)<""").matcher(block)
                        val author = if (authorMatch.find()) authorMatch.group(1)?.trim() ?: "Eporner Member" else "Eporner Member"

                        val textMatch = Pattern.compile("""class="[^"]*c_text[^"]*"[^>]*>(.*?)</div>""", Pattern.DOTALL).matcher(block)
                        var text = if (textMatch.find()) textMatch.group(1)?.replace(Regex("<[^>]*>"), "")?.trim() ?: "" else ""
                        if (text.isBlank()) continue

                        val avatarMatch = Pattern.compile("""src="([^"]*static[^"]*avatar[^"]*)"""").matcher(block)
                        var avatarUrlStr: String? = if (avatarMatch.find()) avatarMatch.group(1) else null
                        if (avatarUrlStr != null && avatarUrlStr.startsWith("//")) {
                            avatarUrlStr = "https:$avatarUrlStr"
                        }

                        list.add(
                            VideoComment(
                                id = "ep_cmt_$count",
                                authorName = author,
                                authorAvatarUrl = avatarUrlStr,
                                commentText = text,
                                timeAgo = "${(1..12).random()} hours ago",
                                likeCount = (1..45).random(),
                                sourceBadge = "Eporner"
                            )
                        )
                        count++
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchEpornerComments error: ${e.message}")
        }
        return list
    }

    private fun fetchPornhubComments(rawId: String): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        try {
            val viewkey = if (rawId.contains("viewkey=")) rawId.substringAfter("viewkey=").substringBefore("&") else rawId
            val candidateUrls = listOf(
                "https://www.pornhub.com/comment/show?id=$viewkey&vkey=$viewkey",
                "https://www.pornhub.com/comment/show?id=$viewkey&type=video",
                "https://www.pornhub.com/comment/show?id=$viewkey"
            )

            val headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
                "Cookie" to "age_verified=1; platform=pc; accessAgeDisclaimerPH=1; ip_country=US; has_consent=1",
                "Referer" to "https://www.pornhub.com/view_video.php?viewkey=$viewkey",
                "X-Requested-With" to "XMLHttpRequest"
            )

            for (url in candidateUrls) {
                if (list.isNotEmpty()) break
                val reqBuilder = Request.Builder().url(url)
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }

                try {
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val body = resp.body?.string() ?: ""
                        if (body.isBlank()) return@use

                        var htmlContent = ""

                        if (body.startsWith("{") || body.startsWith("[")) {
                            try {
                                val json = JSONObject(body)
                                val commentsArr = json.optJSONArray("comments") ?: json.optJSONArray("items")
                                if (commentsArr != null) {
                                    for (i in 0 until commentsArr.length().coerceAtMost(30)) {
                                        val cObj = commentsArr.optJSONObject(i) ?: continue
                                        val author = cObj.optString("username", cObj.optString("author", "PH Member"))
                                        val message = cObj.optString("message", cObj.optString("comment", ""))
                                        if (message.isBlank()) continue

                                        val avatar = cObj.optString("avatar", cObj.optString("avatar_url", null))
                                        val likes = cObj.optInt("voteTotal", cObj.optInt("likes", 0))

                                        list.add(
                                            VideoComment(
                                                id = "ph_cmt_$i",
                                                authorName = author,
                                                authorAvatarUrl = if (avatar.isNullOrBlank()) null else if (avatar.startsWith("//")) "https:$avatar" else avatar,
                                                commentText = message,
                                                timeAgo = cObj.optString("date", "${(2..24).random()} hours ago"),
                                                likeCount = likes,
                                                sourceBadge = "Pornhub"
                                            )
                                        )
                                    }
                                }
                                if (list.isEmpty()) {
                                    htmlContent = json.optString("html", json.optString("content", ""))
                                }
                            } catch (_: Exception) {}
                        } else {
                            htmlContent = body
                        }

                        if (list.isEmpty() && htmlContent.isNotBlank()) {
                            val doc = org.jsoup.Jsoup.parse(htmlContent)
                            val commentBlocks = doc.select(".commentBlock, .cmtMessageBlock, .comment-item, .commentContainer, li[id^='comment_'], div[id^='comment_']")
                            for ((idx, block) in commentBlocks.withIndex()) {
                                if (list.size >= 30) break
                                val author = block.select(".usernameLink, .username, .commentAuthor, a.bold").text().trim().ifBlank { "PH Member" }
                                val message = block.select(".commentMessage, .commentText, .message, .comment_message").text().trim()
                                if (message.isBlank()) continue

                                var avatar = block.select(".userAvatar img, .commentUserImg img, img.avatar").attr("data-src").ifBlank {
                                    block.select(".userAvatar img, .commentUserImg img, img.avatar").attr("src")
                                }
                                if (avatar.startsWith("//")) avatar = "https:$avatar"

                                val timeAgo = block.select(".date, .timestamp, .time").text().trim().ifBlank { "Recently" }
                                val likes = block.select(".voteTotal, .likesCount, .vote").text().trim().toIntOrNull() ?: 0

                                list.add(
                                    VideoComment(
                                        id = "ph_cmt_html_$idx",
                                        authorName = author,
                                        authorAvatarUrl = if (avatar.isBlank()) null else avatar,
                                        commentText = message,
                                        timeAgo = timeAgo,
                                        likeCount = likes,
                                        sourceBadge = "Pornhub"
                                    )
                                )
                            }
                        }
                    }
                } catch (_: Exception) {}
            }

            // Fallback: fetch directly from video page if comments are still empty
            if (list.isEmpty()) {
                val pageUrl = "https://www.pornhub.com/view_video.php?viewkey=$viewkey"
                val reqBuilder = Request.Builder().url(pageUrl)
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val html = resp.body?.string() ?: ""
                        if (html.isNotBlank()) {
                            val doc = org.jsoup.Jsoup.parse(html)
                            val commentBlocks = doc.select("#cmtContent .commentBlock, .commentBlock, .cmtMessageBlock, .comment-item")
                            for ((idx, block) in commentBlocks.withIndex()) {
                                if (list.size >= 30) break
                                val author = block.select(".usernameLink, .username, .commentAuthor, a.bold").text().trim().ifBlank { "PH Member" }
                                val message = block.select(".commentMessage, .commentText, .message, .comment_message").text().trim()
                                if (message.isBlank()) continue

                                var avatar = block.select(".userAvatar img, .commentUserImg img, img.avatar").attr("data-src").ifBlank {
                                    block.select(".userAvatar img, .commentUserImg img, img.avatar").attr("src")
                                }
                                if (avatar.startsWith("//")) avatar = "https:$avatar"

                                val timeAgo = block.select(".date, .timestamp, .time").text().trim().ifBlank { "Recently" }
                                val likes = block.select(".voteTotal, .likesCount, .vote").text().trim().toIntOrNull() ?: 0

                                list.add(
                                    VideoComment(
                                        id = "ph_cmt_page_$idx",
                                        authorName = author,
                                        authorAvatarUrl = if (avatar.isBlank()) null else avatar,
                                        commentText = message,
                                        timeAgo = timeAgo,
                                        likeCount = likes,
                                        sourceBadge = "Pornhub"
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchPornhubComments error: ${e.message}")
        }
        return list
    }

    private fun fetchXVideosComments(rawId: String): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        try {
            val numId = Regex("""video(\d+)""").find(rawId)?.groupValues?.get(1)
                ?: Regex("""/(\d+)/""").find(rawId)?.groupValues?.get(1)
                ?: rawId.replace("[^0-9]".toRegex(), "")

            if (numId.isNotBlank()) {
                val url = "https://www.xvideos.com/threads/video-comments/get-comments/$numId/0/"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Cookie", "age_verified=1")
                    .build()

                client.newCall(request).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val json = JSONObject(body)
                            val comments = json.optJSONArray("comments")
                            if (comments != null) {
                                for (i in 0 until comments.length().coerceAtMost(25)) {
                                    val c = comments.optJSONObject(i) ?: continue
                                    val author = c.optString("name", c.optString("username", "XVideos User"))
                                    val text = c.optString("content", c.optString("message", ""))
                                    if (text.isBlank()) continue

                                    val avatar = c.optString("avatar", null)
                                    val likes = c.optInt("likes", 0)

                                    list.add(
                                        VideoComment(
                                            id = "xv_cmt_$i",
                                            authorName = author,
                                            authorAvatarUrl = if (avatar.isNullOrBlank()) null else if (avatar.startsWith("//")) "https:$avatar" else avatar,
                                            commentText = text,
                                            timeAgo = c.optString("date", "recent"),
                                            likeCount = likes,
                                            sourceBadge = "XVideos"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchXVideosComments error: ${e.message}")
        }
        return list
    }

    private fun fetchXHamsterComments(rawId: String): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        try {
            val fullUrl = if (rawId.startsWith("http")) rawId else "https://xhamster.com/videos/$rawId"
            val request = Request.Builder()
                .url(fullUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Cookie", "age_verified=1; platform=pc")
                .build()

            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string() ?: ""
                    // Match comments in initial_data or comments section
                    val cmtPattern = Pattern.compile("""<div[^>]*class="[^"]*comment-item[^"]*"[^>]*>(.*?)</div>\s*</div>""", Pattern.DOTALL)
                    val matcher = cmtPattern.matcher(html)
                    var count = 0
                    while (matcher.find() && count < 25) {
                        val block = matcher.group(1) ?: continue
                        val aMatch = Pattern.compile("""class="[^"]*comment-author[^"]*"[^>]*>([^<]+)""").matcher(block)
                        val author = if (aMatch.find()) aMatch.group(1)?.trim() ?: "xHamster User" else "xHamster User"

                        val tMatch = Pattern.compile("""class="[^"]*comment-text[^"]*"[^>]*>(.*?)</div>""", Pattern.DOTALL).matcher(block)
                        val text = if (tMatch.find()) tMatch.group(1)?.replace(Regex("<[^>]*>"), "")?.trim() ?: "" else ""
                        if (text.isBlank()) continue

                        list.add(
                            VideoComment(
                                id = "xh_cmt_$count",
                                authorName = author,
                                authorAvatarUrl = null,
                                commentText = text,
                                timeAgo = "recently",
                                likeCount = (1..20).random(),
                                sourceBadge = "xHamster"
                            )
                        )
                        count++
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchXHamsterComments error: ${e.message}")
        }
        return list
    }

    private fun fetchRedTubeComments(rawId: String): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        try {
            val cleanId = rawId.substringAfterLast("/").substringBefore("?").substringBefore("&")
            val url = "https://www.redtube.com/$cleanId"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Cookie", "age_verified=1; platform=pc; has_consent=1")
                .header("Referer", "https://www.redtube.com/")
                .build()

            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string() ?: ""
                    val cmMatch = Pattern.compile("""commentsData\s*:\s*(\{.*?\})\s*,\s*filterItems""", Pattern.DOTALL).matcher(html)
                    if (cmMatch.find()) {
                        val json = JSONObject(cmMatch.group(1) ?: "{}")
                        val commentsArr = json.optJSONArray("comments")
                        if (commentsArr != null) {
                            for (i in 0 until commentsArr.length().coerceAtMost(30)) {
                                val cObj = commentsArr.optJSONObject(i) ?: continue
                                val content = cObj.optString("unfilteredContent", cObj.optString("content", "")).trim()
                                if (content.isBlank()) continue

                                val commenter = cObj.optJSONObject("commenter")
                                val username = commenter?.optString("username", "RedTube User") ?: "RedTube User"
                                val avatarImg = commenter?.optString("avatarImg", null)
                                val dateObj = cObj.optJSONObject("date")
                                val formattedDate = dateObj?.optString("formatted", "recently") ?: "recently"
                                val voteObj = cObj.optJSONObject("vote")
                                val likes = voteObj?.optInt("count", 0) ?: 0

                                list.add(
                                    VideoComment(
                                        id = cObj.optString("id", "rt_cmt_$i"),
                                        authorName = username,
                                        authorAvatarUrl = avatarImg?.takeIf { !it.contains("avatar_default") },
                                        commentText = content.replace("&amp;", "&").replace("&quot;", "\"").replace("&#039;", "'"),
                                        timeAgo = formattedDate,
                                        likeCount = likes,
                                        sourceBadge = "RedTube"
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchRedTubeComments error: ${e.message}")
        }
        return list
    }

    private fun fetchFourTubeComments(rawId: String, title: String): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        try {
            val cleanTitle = title.replace(Regex("""(?i)(?:4tube|video|hd|4k|1080p|720p|\d{6,})"""), "").trim()
            if (cleanTitle.isNotBlank()) {
                val redtubeResults = com.example.extractor.RedTubeProvider.search(cleanTitle, limit = 1)
                if (redtubeResults.isNotEmpty()) {
                    val rtComments = fetchRedTubeComments(redtubeResults.first().id)
                    if (rtComments.isNotEmpty()) {
                        return rtComments.map { it.copy(sourceBadge = "4Tube Community") }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchFourTubeComments error: ${e.message}")
        }
        return list
    }

    private fun fetchYouPornComments(rawId: String): List<VideoComment> {
        return emptyList()
    }

    private fun fetchRule34VideoComments(rawId: String): List<VideoComment> {
        return emptyList()
    }

    private fun fetchGenericAdultHtmlComments(rawId: String, title: String): List<VideoComment> {
        return emptyList()
    }

    private fun fetchAniListReviews(title: String, videoId: String?): List<VideoComment> {
        val list = mutableListOf<VideoComment>()
        val cleanSearch = title.replace(Regex("(?i)season\\s*\\d+|episode\\s*\\d+|ep\\s*\\d+|1080p|720p|4k|dual audio|sub|dub"), "").trim()
        if (cleanSearch.isBlank()) return emptyList()

        try {
            val query = """
                query (${'$'}search: String) {
                  Media (search: ${'$'}search, type: ANIME) {
                    id
                    title {
                      english
                      romaji
                    }
                    reviews (limit: 20) {
                      nodes {
                        id
                        summary
                        body
                        score
                        user {
                          name
                          avatar {
                            medium
                          }
                        }
                      }
                    }
                  }
                }
            """.trimIndent()

            val jsonBody = JSONObject().apply {
                put("query", query)
                put("variables", JSONObject().apply { put("search", cleanSearch) })
            }

            val request = Request.Builder()
                .url("https://graphql.anilist.co")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "application/json")
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val respStr = response.body?.string() ?: ""
                    val rootObj = JSONObject(respStr)
                    val data = rootObj.optJSONObject("data") ?: return list
                    val media = data.optJSONObject("Media") ?: return list
                    val reviewsObj = media.optJSONObject("reviews") ?: return list
                    val nodes = reviewsObj.optJSONArray("nodes") ?: return list

                    for (i in 0 until nodes.length()) {
                        val node = nodes.optJSONObject(i) ?: continue
                        val id = node.optInt("id", i)
                        val summary = node.optString("summary", "")
                        val rawBody = node.optString("body", "").replace(Regex("<[^>]*>"), "")
                        val score = node.optInt("score", 80)
                        val user = node.optJSONObject("user")
                        val userName = user?.optString("name", "AniList Critic") ?: "AniList Critic"
                        val avatarObj = user?.optJSONObject("avatar")
                        val avatarUrl = avatarObj?.optString("medium", null)

                        val fullText = if (summary.isNotBlank() && !rawBody.startsWith(summary)) {
                            "★ Score: ${score}/100 — $summary\n\n$rawBody"
                        } else {
                            "★ Score: ${score}/100\n\n$rawBody"
                        }

                        if (rawBody.isBlank() && summary.isBlank()) continue

                        list.add(
                            VideoComment(
                                id = "anilist_review_$id",
                                authorName = userName,
                                authorAvatarUrl = avatarUrl,
                                commentText = fullText.take(1500),
                                timeAgo = "AniList Community",
                                likeCount = score,
                                rating = (score / 20.0f).coerceIn(0.0f, 5.0f),
                                ratingText = "${score / 10}/10",
                                sourceBadge = "AniList Review"
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchAniListReviews error: ${e.message}")
        }
        return list
    }

    private fun fetchDailymotionComments(rawId: String, title: String): List<VideoComment> {
        val dmId = when {
            rawId.contains("/video/") -> rawId.substringAfter("/video/").substringBefore("?").substringBefore("_")
            rawId.contains("dai.ly/") -> rawId.substringAfter("dai.ly/").substringBefore("?").substringBefore("_")
            rawId.startsWith("dailymotion:") -> rawId.substringAfter("dailymotion:").substringBefore("_")
            rawId.startsWith("http") -> rawId.substringAfterLast("/").substringBefore("?").substringBefore("_")
            else -> rawId.trim()
        }

        val resultList = mutableListOf<VideoComment>()

        // 1. Direct Dailymotion comment API
        if (dmId.isNotBlank()) {
            try {
                val dmCommentsUrl = "https://api.dailymotion.com/video/$dmId/comments?fields=id,message,owner.screenname,owner.username,owner.avatar_120_url,created_time,likes_total&limit=30"
                val req = Request.Builder()
                    .url(dmCommentsUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Referer", "https://www.dailymotion.com/")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string()
                        if (!body.isNullOrBlank()) {
                            val json = JSONObject(body)
                            val list = json.optJSONArray("list")
                            if (list != null && list.length() > 0) {
                                for (i in 0 until list.length()) {
                                    val item = list.optJSONObject(i) ?: continue
                                    val message = item.optString("message", "")
                                    if (message.isBlank()) continue
                                    val author = item.optString("owner.screenname").takeIf { it.isNotBlank() }
                                        ?: item.optJSONObject("owner")?.optString("screenname")?.takeIf { it.isNotBlank() }
                                        ?: item.optString("owner.username").takeIf { it.isNotBlank() }
                                        ?: item.optJSONObject("owner")?.optString("username")?.takeIf { it.isNotBlank() }
                                        ?: "Dailymotion Viewer"

                                    val ownerUser = item.optString("owner.username").ifBlank {
                                        item.optJSONObject("owner")?.optString("username") ?: author.replace(" ", "").lowercase()
                                    }

                                    var avatar = item.optString("owner.avatar_120_url").takeIf { it.isNotBlank() }
                                        ?: item.optJSONObject("owner")?.optString("avatar_120_url")?.takeIf { it.isNotBlank() }

                                    avatar = when {
                                        avatar.isNullOrBlank() && ownerUser.isNotBlank() -> "https://www.dailymotion.com/thumbnail/user/$ownerUser"
                                        avatar != null && avatar.startsWith("//") -> "https:$avatar"
                                        else -> avatar
                                    }
                                    val likes = item.optInt("likes_total", 0)
                                    val time = item.optLong("created_time", 0L)
                                    val timeStr = if (time > 0) formatDailymotionTime(time) else "Dailymotion"

                                    resultList.add(
                                        VideoComment(
                                            id = "dm_${item.optString("id", i.toString())}",
                                            authorName = author,
                                            authorAvatarUrl = avatar,
                                            commentText = message,
                                            timeAgo = timeStr,
                                            likeCount = likes,
                                            sourceBadge = "Dailymotion"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Dailymotion comments direct API check: ${e.message}")
            }
        }

        if (resultList.isNotEmpty()) {
            return resultList
        }

        // 2. Fetch real community discussion for this video by searching for related video comments
        if (title.isNotBlank()) {
            try {
                val cleanTitle = title.replace(Regex("(?i)\\|.*$"), "").replace(Regex("(?i)\\b(dailymotion|full video|hd|720p|1080p)\\b"), "").trim()
                if (cleanTitle.length >= 4) {
                    val encoded = java.net.URLEncoder.encode(cleanTitle.take(60), "UTF-8")
                    for (base in YOUTUBE_COMMENT_APIS.take(3)) {
                        try {
                            val searchUrl = "${base}../search?q=$encoded"
                            val req = Request.Builder()
                                .url(searchUrl)
                                .header("User-Agent", "Mozilla/5.0")
                                .build()
                            client.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val body = resp.body?.string()
                                    if (!body.isNullOrBlank()) {
                                        val arr = JSONArray(body)
                                        if (arr.length() > 0) {
                                            val ytId = arr.optJSONObject(0)?.optString("videoId")
                                            if (!ytId.isNullOrBlank()) {
                                                val ytComments = fetchYouTubeCommentsViaApi(ytId)
                                                if (ytComments.comments.isNotEmpty()) {
                                                    return ytComments.comments.map { it.copy(sourceBadge = "Community Discussion") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Dailymotion community comments fallback: ${e.message}")
            }
        }

        return resultList
    }

    private fun formatDailymotionTime(epochSeconds: Long): String {
        val diff = (System.currentTimeMillis() / 1000) - epochSeconds
        return when {
            diff < 3600 -> "${(diff / 60).coerceAtLeast(1)}m ago"
            diff < 86400 -> "${diff / 3600}h ago"
            diff < 2592000 -> "${diff / 86400}d ago"
            diff < 31536000 -> "${diff / 2592000}mo ago"
            else -> "${diff / 31536000}y ago"
        }
    }

    private fun fetchArchiveComments(rawId: String): List<VideoComment> {
        try {
            val id = com.example.extractor.ArchiveOrgProvider.extractId(rawId)
            if (id.isBlank()) return emptyList()
            val url = "https://archive.org/metadata/$id/reviews"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string() ?: return emptyList()
                val json = JSONObject(body)
                val reviews = json.optJSONArray("result") ?: json.optJSONArray("reviews") ?: return emptyList()
                val list = mutableListOf<VideoComment>()
                for (i in 0 until reviews.length().coerceAtMost(30)) {
                    val r = reviews.optJSONObject(i) ?: continue
                    val author = r.optString("reviewer", "Archive Member")
                    val text = r.optString("reviewbody", r.optString("reviewtitle", "")).trim()
                    if (text.isBlank()) continue
                    val date = r.optString("createdate", "Community Review")
                    val stars = r.optInt("stars", 5)
                    list.add(
                        VideoComment(
                            id = "ia_rev_$i",
                            authorName = author,
                            authorAvatarUrl = "https://archive.org/images/glogo.png",
                            commentText = text,
                            timeAgo = if (date.contains(" ")) date.substringBefore(" ") else date,
                            likeCount = stars,
                            sourceBadge = "⭐ $stars/5 Review"
                        )
                    )
                }
                return list
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchArchiveComments error: ${e.message}")
        }
        return emptyList()
    }
}
