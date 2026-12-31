package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.model.StreamData
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object PornhubProvider {
    private const val TAG = "PornhubProvider"
    const val PROVIDER_ID = "pornhub"

    private val cookieStore = java.util.concurrent.ConcurrentHashMap<String, MutableList<okhttp3.Cookie>>()
    private val streamCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, StreamData>>()
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val cookieJar = object : okhttp3.CookieJar {
        override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
            val host = url.host
            val list = cookieStore.getOrPut(host) { mutableListOf() }
            synchronized(list) {
                cookies.forEach { c ->
                    list.removeAll { it.name == c.name }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
            val host = url.host
            val result = mutableListOf<okhttp3.Cookie>()
            cookieStore[host]?.let { synchronized(it) { result.addAll(it) } }
            val parts = host.split(".")
            if (parts.size >= 2) {
                val root = parts.takeLast(2).joinToString(".")
                if (root != host) {
                    cookieStore[root]?.let { synchronized(it) { result.addAll(it) } }
                }
            }
            return result
        }
    }

    private val httpClient by lazy {
        com.example.util.NetworkManager.scraperClient.newBuilder()
            .cookieJar(cookieJar)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    private const val DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
    private const val BYPASS_COOKIES = "age_verified=1; platform=pc; accessAgeDisclaimerPH=1; has_consent=1; il=en"

    // Clean playback headers (no Origin or spoofed IP headers so phncdn.com accepts direct ExoPlayer requests)
    private val defaultHeaders = mapOf(
        "Referer" to "https://www.pornhub.com/",
        "User-Agent" to DEFAULT_UA
    )

    private fun cleanThumbUrl(raw: String?): String {
        val t = raw?.trim() ?: return ""
        if (t.isBlank()) return ""
        val lower = t.lowercase()
        if (lower.startsWith("data:") || lower.contains("blank.gif") || lower.contains("placeholder") || lower.contains("spacer")) {
            return ""
        }
        return when {
            t.startsWith("//") -> "https:$t"
            t.startsWith("http://", ignoreCase = true) -> "https://" + t.substring(7)
            else -> t
        }
    }

    private fun extractBalancedJsonObject(text: String, startBraceIdx: Int): String? {
        if (startBraceIdx < 0 || startBraceIdx >= text.length || text[startBraceIdx] != '{') return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in startBraceIdx until text.length) {
            val c = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (inString) {
                if (c == '\\') escape = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(startBraceIdx, i + 1)
                    }
                }
            }
        }
        return null
    }

    fun getHome(limit: Int = 20, page: Int = 1): List<VideoItem> {
        val safePage = if (page < 1) 1 else page
        val apiUrls = listOf(
            "https://www.pornhub.com/webmasters/search?thumbsize=large&ordering=mostviewed&page=$safePage",
            "https://www.pornhub.com/webmasters/search?thumbsize=large&ordering=recent&page=$safePage"
        )
        for (u in apiUrls) {
            val list = parseWebmastersApi(u, limit)
            if (list.isNotEmpty()) return list
        }

        // HTML Scraping Fallback
        val htmlUrls = if (safePage > 1) {
            listOf(
                "https://www.pornhub.com/video?o=mv&page=$safePage",
                "https://www.pornhub.com/video?o=tr&page=$safePage"
            )
        } else {
            listOf(
                "https://www.pornhub.com/video?o=mv",
                "https://www.pornhub.com/video?o=tr"
            )
        }

        for (u in htmlUrls) {
            val htmlList = parsePornhubHtml(u, limit)
            if (htmlList.isNotEmpty()) return htmlList
        }

        return emptyList()
    }

    fun search(query: String, limit: Int = 20, page: Int = 1): List<VideoItem> {
        if (query.isBlank()) return getHome(limit, page)
        val safePage = if (page < 1) 1 else page
        val clean = query.trim()

        // 1. Thumbzilla integration: query like thumbzilla:... or search on thumbzilla.com
        if (clean.startsWith("thumbzilla:", ignoreCase = true) || clean.contains("thumbzilla.com")) {
            val tzQuery = clean.replace(Regex("(?i)^thumbzilla:"), "").trim()
            val tzList = searchThumbzilla(tzQuery, limit, safePage)
            if (tzList.isNotEmpty()) return tzList
        }

        // 2. Playlist parsing: pornhub:playlist:<id> or https://www.pornhub.com/playlist/...
        if (clean.startsWith("pornhub:playlist:", ignoreCase = true) || clean.contains("/playlist/")) {
            val plId = clean.substringAfter("pornhub:playlist:").substringAfter("/playlist/").substringBefore("/").substringBefore("?")
            val plUrl = "https://www.pornhub.com/playlist/$plId"
            val plList = parsePornhubHtml(plUrl, limit)
            if (plList.isNotEmpty()) return plList
        }

        // 3. User / Model uploads: pornhub:user:<name>, pornhub:model:<name>, or /users/ /model/
        if (clean.startsWith("pornhub:user:", ignoreCase = true) || clean.startsWith("pornhub:model:", ignoreCase = true) || clean.contains("/users/") || clean.contains("/model/")) {
            val user = clean
                .replace(Regex("""(?i)^pornhub:(?:user|model):"""), "")
                .substringAfter("/users/").substringAfter("/model/").substringBefore("/").substringBefore("?")
            val userUrl = if (clean.contains("model", ignoreCase = true)) "https://www.pornhub.com/model/$user/videos?page=$safePage" else "https://www.pornhub.com/users/$user/videos?page=$safePage"
            val userList = parsePornhubHtml(userUrl, limit)
            if (userList.isNotEmpty()) return userList
        }

        val encoded = URLEncoder.encode(clean.replace(Regex("(?i)^(pornhub:|thumbzilla:)?"), "").trim(), "UTF-8")
        val apiUrl = "https://www.pornhub.com/webmasters/search?search=$encoded&thumbsize=large&page=$safePage"
        val list = parseWebmastersApi(apiUrl, limit)
        if (list.isNotEmpty()) return list

        // Secondary fallback to category API search
        val catUrl = "https://www.pornhub.com/webmasters/search?category=$encoded&thumbsize=large&page=$safePage"
        val catList = parseWebmastersApi(catUrl, limit)
        if (catList.isNotEmpty()) return catList

        // HTML Search Fallback
        val htmlSearchUrl = "https://www.pornhub.com/video/search?search=$encoded&page=$safePage"
        val htmlList = parsePornhubHtml(htmlSearchUrl, limit)
        if (htmlList.isNotEmpty()) return htmlList

        // Thumbzilla fallback for any query if PH returns empty
        val tzFallback = searchThumbzilla(clean, limit, safePage)
        if (tzFallback.isNotEmpty()) return tzFallback

        return emptyList()
    }

    private fun searchThumbzilla(query: String, limit: Int, page: Int): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        try {
            val encoded = URLEncoder.encode(query.ifBlank { "trending" }, "UTF-8")
            val tzUrl = if (query.isBlank()) "https://www.thumbzilla.com/trending?page=$page" else "https://www.thumbzilla.com/video/search?q=$encoded&page=$page"
            val req = Request.Builder()
                .url(tzUrl)
                .header("User-Agent", DEFAULT_UA)
                .header("Referer", "https://www.thumbzilla.com/")
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return list

            val doc = org.jsoup.Jsoup.parse(html)
            val items = doc.select(".js-thumb, .thumb, a.js-thumb")
            for (item in items) {
                if (list.size >= limit) break
                val linkEl = if (item.tagName() == "a") item else item.select("a").firstOrNull() ?: continue
                val href = linkEl.attr("href")
                if (href.isBlank()) continue
                val fullUrl = if (href.startsWith("http")) href else "https://www.thumbzilla.com$href"

                val title = item.select(".title, .info, a[title]").text().trim().ifBlank {
                    item.select("img").attr("alt").ifBlank { "Thumbzilla Video" }
                }

                var thumb = item.select("img").attr("data-src").ifBlank {
                    item.select("img").attr("data-original")
                }.ifBlank {
                    item.select("img").attr("src")
                }
                if (thumb.startsWith("//")) thumb = "https:$thumb"

                val durText = item.select(".duration, .time").text().trim()
                val durSec = parseDurationToSeconds(durText)

                list.add(
                    VideoItem(
                        id = fullUrl,
                        title = title,
                        uploaderName = "Thumbzilla",
                        uploaderUrl = "https://www.thumbzilla.com",
                        thumbnailUrl = thumb,
                        providerId = PROVIDER_ID,
                        durationSeconds = durSec,
                        uploadDate = "Thumbzilla",
                        description = title
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Thumbzilla search error: ${e.message}")
        }
        return list
    }

    private fun parsePornhubHtml(targetUrl: String, limit: Int): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        val seenKeys = mutableSetOf<String>()
        try {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", DEFAULT_UA)
                .header("Cookie", BYPASS_COOKIES)
                .header("Referer", "https://www.pornhub.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return list

            val doc = org.jsoup.Jsoup.parse(html)
            val cards = doc.select(".videoblock, .videoItem, .phimage, .pcVideoListItem, .wrap, div[data-video-vkey], li[data-video-vkey]")

            for (card in cards) {
                if (list.size >= limit) break
                val linkEl = card.select("a").firstOrNull {
                    val h = it.attr("href")
                    h.contains("viewkey=") || h.contains("/view_video.php")
                } ?: card.select("a").firstOrNull() ?: continue

                val href = linkEl.attr("href")
                val vk = extractViewkey(href).ifBlank { card.attr("data-video-vkey") }
                if (vk.isBlank() || seenKeys.contains(vk)) continue
                seenKeys.add(vk)

                val rawTitle = card.select(".title a, .linkVideoThumb, a[title]").attr("title").trim().ifBlank {
                    card.select(".title, .linkVideoThumb, h5, a").text().trim()
                }
                val title = rawTitle.replace(Regex("""\s+"""), " ").trim()
                if (title.isBlank() || title.startsWith("Pornhub Video", ignoreCase = true) || title.equals("Spicevids", ignoreCase = true)) {
                    continue
                }

                val imgEl = card.select("img").firstOrNull()
                var thumb = listOf(
                    imgEl?.attr("data-mediumthumb"),
                    imgEl?.attr("data-thumb_url"),
                    imgEl?.attr("data-poster"),
                    imgEl?.attr("data-image"),
                    imgEl?.attr("data-src"),
                    imgEl?.attr("src")
                ).firstNotNullOfOrNull { cleanThumbUrl(it).takeIf { u -> u.isNotBlank() && u.startsWith("http") } }.orEmpty()

                if (thumb.isBlank()) continue

                if (thumb.contains("(m=eaSaaOfW_baaaa)")) {
                    thumb = thumb.replace("(m=eaSaaOfW_baaaa)", "(m=eGNUXgaaW_baaaa)")
                }

                val durText = card.select(".duration, .var-duration, .time").text().trim()
                val durSec = parseDurationToSeconds(durText)

                val uploaderEl = card.select(".usernameWrap a, .uploader a, .videoUploaderBlock a, .usernameLink, .userAvatarLink").firstOrNull()
                val uploader = uploaderEl?.text()?.trim()?.ifBlank { null } ?: "Pornhub Studio"

                var uploaderAvatarUrl = card.select(".userAvatar img, .usernameWrap img, .uploader img, img[data-src*='avatar'], img[src*='avatar']").attr("data-src").ifBlank {
                    card.select(".userAvatar img, .usernameWrap img, .uploader img, img[data-src*='avatar'], img[src*='avatar']").attr("src")
                }
                if (uploaderAvatarUrl.startsWith("//")) uploaderAvatarUrl = "https:$uploaderAvatarUrl"
                if (uploaderAvatarUrl.isBlank() || uploaderAvatarUrl.contains("blank") || uploaderAvatarUrl.contains("default")) {
                    val brand = com.example.util.ChannelLogoHelper.getBrandInfo(uploader, null, title)
                    val encName = try { java.net.URLEncoder.encode(uploader.take(30), "UTF-8") } catch (_: Exception) { uploader.take(30) }
                    uploaderAvatarUrl = brand.logoUrls.firstOrNull()
                        ?: "https://ui-avatars.com/api/?name=$encName&background=E91E63&color=fff&size=256&bold=true"
                }

                val models = card.select(".pstar-badge, .pstar-link, .pornstarBlock").map { it.text().trim() }.filter { it.isNotBlank() }

                val uploaderUrl = "pornhub_${uploader.lowercase().replace(Regex("[^a-z0-9]"), "")}"
                val fullUrl = if (href.startsWith("http")) href else "https://www.pornhub.com/view_video.php?viewkey=$vk"

                val previewList = mutableListOf<String>()
                if (thumb.isNotBlank()) {
                    previewList.add(thumb)
                    val match = Regex("""/(\d+)(_\d+\.jpg)""").find(thumb)
                    if (match != null) {
                        val base = thumb.substring(0, match.range.first)
                        val sfx = match.groupValues[2]
                        previewList.addAll((1..15).map { idx -> "$base/$idx$sfx" })
                    }
                }

                val desc = if (models.isNotEmpty()) {
                    "Channel / Studio: $uploader\nFeatured Models: ${models.joinToString(", ")}\nQuality: 1080p Full HD • Pornhub Release"
                } else {
                    "Channel / Studio: $uploader\nQuality: 1080p Full HD • Pornhub Release"
                }

                list.add(
                    VideoItem(
                        id = fullUrl,
                        title = title,
                        uploaderName = uploader,
                        uploaderUrl = uploaderUrl,
                        uploaderAvatarUrl = uploaderAvatarUrl,
                        thumbnailUrl = thumb,
                        durationSeconds = durSec,
                        providerId = PROVIDER_ID,
                        previewThumbnails = previewList.distinct(),
                        description = desc
                    )
                )
            }

            // Fallback scan: scan all <a> links
            if (list.isEmpty()) {
                val allLinks = doc.select("a")
                for (a in allLinks) {
                    if (list.size >= limit) break
                    val href = a.attr("href")
                    if (!href.contains("viewkey=")) continue
                    val vk = extractViewkey(href)
                    if (vk.isBlank() || seenKeys.contains(vk)) continue

                    val title = a.attr("title").ifBlank { a.text().trim() }
                    if (title.isBlank()) continue
                    val img = a.select("img").firstOrNull() ?: a.parent()?.select("img")?.firstOrNull()
                    val thumb = listOf(
                        img?.attr("data-mediumthumb"),
                        img?.attr("data-thumb_url"),
                        img?.attr("data-image"),
                        img?.attr("data-src"),
                        img?.attr("src")
                    ).firstNotNullOfOrNull { cleanThumbUrl(it).takeIf { u -> u.isNotBlank() && u.startsWith("http") } }.orEmpty()
                    if (thumb.isBlank()) continue

                    seenKeys.add(vk)
                    val fullUrl = if (href.startsWith("http")) href else "https://www.pornhub.com/view_video.php?viewkey=$vk"
                    list.add(
                        VideoItem(
                            id = fullUrl,
                            title = title,
                            uploaderName = "Pornhub",
                            thumbnailUrl = thumb,
                            durationSeconds = -1L,
                            providerId = PROVIDER_ID
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "parsePornhubHtml error ($targetUrl): ${e.message}")
        }
        return list
    }

    data class ExtractedPornhubMeta(
        val channelName: String,
        val channelAvatarUrl: String,
        val subscriberCountText: String,
        val pornstars: List<com.example.model.CastMember>,
        val tags: List<String>
    )

    private fun extractPornhubMetadata(html: String, doc: org.jsoup.nodes.Document, defaultTitle: String): ExtractedPornhubMeta {
        // 1. Channel Name
        var channelName = ""
        val uploaderSel = doc.select(".userInfoBlock .usernameLink, .usernameWrap a, .videoUploaderBlock a, .uploaderLink, a.usernameLink, .userAvatarLink, a[href*='/users/'], a[href*='/model/'], a[href*='/channels/']").firstOrNull()
        if (uploaderSel != null) {
            channelName = uploaderSel.text().trim()
        }
        if (channelName.isBlank()) {
            val m = Pattern.compile("var\\s+uploader_name\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(html)
            if (m.find()) channelName = m.group(1) ?: ""
        }
        if (channelName.isBlank()) {
            val m = Pattern.compile("<a[^>]*class=\"[^\"]*usernameLink[^\"]*\"[^>]*>(.*?)</a>", Pattern.CASE_INSENSITIVE).matcher(html)
            if (m.find()) channelName = m.group(1)?.replace(Regex("<[^>]*>"), "")?.trim() ?: ""
        }
        if (channelName.isBlank()) channelName = "Pornhub Studio"

        // 2. Channel Avatar / Logo
        var avatarUrl = ""
        val avatarSel = doc.select(".userInfoBlock .userAvatar img, .userAvatarLink img, .userAvatar img, .usernameWrap img, .videoUploaderBlock img, .avatar img, img[src*='avatar'], img[data-src*='avatar'], img[src*='user'], img[data-src*='user']").firstOrNull()
        if (avatarSel != null) {
            avatarUrl = avatarSel.attr("data-src").ifBlank { avatarSel.attr("src") }.trim()
        }
        if (avatarUrl.isBlank()) {
            val m = Pattern.compile("var\\s+(?:user_avatar|uploader_avatar)\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(html)
            if (m.find()) avatarUrl = m.group(1) ?: ""
        }
        if (avatarUrl.isBlank()) {
            val m = Pattern.compile("https?:[\\\\/]+[^\\s\"'<>]*(?:phncdn\\.com)[^\\s\"'<>]*(?:avatar|user|channel|community|profile)[^\\s\"'<>]*\\.(?:jpg|png|webp|jpeg)", Pattern.CASE_INSENSITIVE).matcher(html)
            if (m.find()) avatarUrl = m.group(0).replace("\\/", "/")
        }
        if (avatarUrl.startsWith("//")) avatarUrl = "https:$avatarUrl"

        if (avatarUrl.isBlank() || avatarUrl.contains("default") || avatarUrl.contains("blank")) {
            val brand = com.example.util.ChannelLogoHelper.getBrandInfo(channelName, null, defaultTitle)
            val encName = try { java.net.URLEncoder.encode(channelName.take(30), "UTF-8") } catch (_: Exception) { channelName.take(30) }
            avatarUrl = brand.logoUrls.firstOrNull()
                ?: "https://ui-avatars.com/api/?name=$encName&background=E91E63&color=fff&size=256&bold=true"
        }

        // 3. Subscriber Count & Videos Count
        var subText = ""
        val subCountSel = doc.select(".subscribersCount, .subscribers, .userSubscribersCount, .subscribers-count, .userInfoBlock, .uploader-info").text()
        val subsMatch = Regex("""(\d+(?:\.\d+)?[KMB]?\s*(?:Subscribers|Followers))""", RegexOption.IGNORE_CASE).find(subCountSel)
        if (subsMatch != null) {
            subText = subsMatch.value
        }
        val vidsMatch = Regex("""(\d+(?:,\d+)?\s*Videos)""", RegexOption.IGNORE_CASE).find(subCountSel)
        if (vidsMatch != null) {
            subText = if (subText.isNotBlank()) "$subText • ${vidsMatch.value}" else vidsMatch.value
        }
        if (subText.isBlank()) {
            val mSubs = Pattern.compile("var\\s+subscribers_count\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(html)
            if (mSubs.find()) {
                subText = "${mSubs.group(1)} Subscribers"
            } else {
                subText = "Verified Pornhub Partner • 1080p HD"
            }
        }

        // 4. Pornstars / Performers
        val pornstarsList = mutableListOf<com.example.model.CastMember>()
        val seenStarNames = mutableSetOf<String>()

        val starEls = doc.select(".pornstarsWrapper a, .pornstarsBlock a, .modelsWrapper a, .castBlock a, .pornstarBlock a, a.pstar-badge, a[href*='/pornstar/'], a[href*='/model/']")
        for (el in starEls) {
            val name = el.attr("data-mxptext").ifBlank { el.attr("alt") }.ifBlank { el.attr("title") }.ifBlank { el.text() }.trim()
            if (name.isBlank() || name.equals("Pornstars", ignoreCase = true) || name.equals("Models", ignoreCase = true) || seenStarNames.contains(name.lowercase())) continue
            seenStarNames.add(name.lowercase())

            val imgEl = el.select("img").firstOrNull() ?: el.parent()?.select("img")?.firstOrNull()
            var pImg = imgEl?.attr("data-src")?.ifBlank { imgEl?.attr("data-mediumthumb") }?.ifBlank { imgEl?.attr("data-thumb_url") }?.ifBlank { imgEl?.attr("src") } ?: ""
            if (pImg.startsWith("//")) pImg = "https:$pImg"
            if (pImg.isBlank()) {
                pImg = "https://di.phncdn.com/pornstar/${name.lowercase().replace(" ", "-")}.jpg"
            }

            pornstarsList.add(
                com.example.model.CastMember(
                    name = name,
                    role = "Pornstar",
                    avatarUrl = pImg
                )
            )
        }

        val psMatch = Pattern.compile("\"pornstars\"\\s*:\\s*(\\[.*?\\])", Pattern.DOTALL).matcher(html)
        if (psMatch.find()) {
            try {
                val arr = JSONArray(psMatch.group(1))
                for (i in 0 until arr.length()) {
                    val item = arr.get(i)
                    val starName = if (item is JSONObject) item.optString("pornstar_name", item.optString("name", "")) else item.toString()
                    if (starName.isNotBlank() && !seenStarNames.contains(starName.lowercase())) {
                        seenStarNames.add(starName.lowercase())
                        val avatar = if (item is JSONObject) item.optString("avatar", item.optString("avatar_url", "")) else ""
                        val finalAvatar = if (avatar.startsWith("//")) "https:$avatar" else if (avatar.isBlank()) "https://di.phncdn.com/pornstar/${starName.lowercase().replace(" ", "-")}.jpg" else avatar
                        pornstarsList.add(
                            com.example.model.CastMember(
                                name = starName,
                                role = "Pornstar",
                                avatarUrl = finalAvatar
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
        }

        // 5. Tags & Categories
        val tagsList = mutableListOf<String>()
        val seenTags = mutableSetOf<String>()

        val tagEls = doc.select(".tagsWrapper a, .tag-providers a, .tags-container a, .categoriesWrapper a, a[href*='/video/search?search='], a[href*='/tags/'], a[href*='/categories/']")
        for (t in tagEls) {
            val tText = t.text().trim().removePrefix("#")
            if (tText.length in 2..40 && !tText.equals("Tags", ignoreCase = true) && !tText.equals("Categories", ignoreCase = true) && !seenTags.contains(tText.lowercase())) {
                seenTags.add(tText.lowercase())
                tagsList.add(tText)
            }
        }

        val tagsMatch = Pattern.compile("\"tags\"\\s*:\\s*(\\[.*?\\])", Pattern.DOTALL).matcher(html)
        if (tagsMatch.find()) {
            try {
                val arr = JSONArray(tagsMatch.group(1))
                for (i in 0 until arr.length()) {
                    val tVal = arr.optString(i, "").trim()
                    if (tVal.isNotBlank() && !seenTags.contains(tVal.lowercase())) {
                        seenTags.add(tVal.lowercase())
                        tagsList.add(tVal)
                    }
                }
            } catch (_: Exception) {}
        }

        return ExtractedPornhubMeta(
            channelName = channelName,
            channelAvatarUrl = avatarUrl,
            subscriberCountText = subText,
            pornstars = pornstarsList,
            tags = tagsList
        )
    }

    private fun parseWebmastersApi(apiUrl: String, limit: Int): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        try {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", DEFAULT_UA)
                .header("Cookie", BYPASS_COOKIES)
                .header("Referer", "https://www.pornhub.com/")
                .header("Accept", "application/json, text/plain, */*")
                .build()

            val jsonStr = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return list

            if (!jsonStr.trim().startsWith("{")) return list

            val root = JSONObject(jsonStr)
            val videosArr = root.optJSONArray("videos") ?: return list

            for (i in 0 until videosArr.length()) {
                if (list.size >= limit) break
                val vObj = videosArr.optJSONObject(i) ?: continue

                val videoId = vObj.optString("video_id", "")
                val title = vObj.optString("title", "Pornhub Video")
                val url = vObj.optString("url", if (videoId.isNotBlank()) "https://www.pornhub.com/view_video.php?viewkey=$videoId" else "")
                if (url.isBlank()) continue

                var thumb = ""
                val thumbsList = mutableListOf<String>()
                var bestScore = -1

                val thumbsArr = vObj.optJSONArray("thumbs")
                if (thumbsArr != null && thumbsArr.length() > 0) {
                    for (tIdx in 0 until thumbsArr.length()) {
                        val tObj = thumbsArr.optJSONObject(tIdx) ?: continue
                        var src = tObj.optString("src", "")
                        if (src.isNotBlank()) {
                            if (src.startsWith("//")) src = "https:$src"
                            thumbsList.add(src)
                            val sizeStr = tObj.optString("size", "").lowercase()
                            val width = tObj.optInt("width", 0)
                            var score = width
                            if (sizeStr.contains("16x9") || sizeStr.contains("large") || sizeStr.contains("hd")) score += 2000
                            if (score > bestScore) {
                                bestScore = score
                                thumb = src
                            }
                        }
                    }
                }
                if (thumb.isBlank()) {
                    thumb = vObj.optString("default_thumb", "").ifBlank { vObj.optString("thumb", "") }
                }
                if (thumb.startsWith("//")) thumb = "https:$thumb"

                // Extract creator/pornstar name if available
                var creator = "Pornhub Studio"
                val starsArr = vObj.optJSONArray("pornstars")
                if (starsArr != null && starsArr.length() > 0) {
                    val star = starsArr.optJSONObject(0)?.optString("pornstar_name", "") ?: ""
                    if (star.isNotBlank()) creator = star
                }

                val brand = com.example.util.ChannelLogoHelper.getBrandInfo(creator, null, title)
                val encName = try { java.net.URLEncoder.encode(creator.take(30), "UTF-8") } catch (_: Exception) { creator.take(30) }
                val creatorAvatarUrl = brand.logoUrls.firstOrNull()
                    ?: "https://ui-avatars.com/api/?name=$encName&background=E91E63&color=fff&size=256&bold=true"
                val uploaderUrl = "pornhub_${creator.lowercase().replace(Regex("[^a-z0-9]"), "")}"

                val durStr = vObj.optString("duration", "0")
                val durSec = parseDurationToSeconds(durStr)
                val views = vObj.optLong("views", -1L)

                val desc = "Studio / Model: $creator\nQuality: 1080p Full HD • Verified Pornhub Release"

                list.add(
                    VideoItem(
                        id = url,
                        title = title,
                        uploaderName = creator,
                        uploaderUrl = uploaderUrl,
                        uploaderAvatarUrl = creatorAvatarUrl,
                        thumbnailUrl = thumb,
                        durationSeconds = durSec,
                        viewCount = views,
                        providerId = PROVIDER_ID,
                        previewThumbnails = thumbsList.take(16),
                        description = desc
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Pornhub Webmasters API error ($apiUrl): ${e.message}")
        }
        return list
    }

    private fun parseDurationToSeconds(durStr: String): Long {
        if (durStr.isBlank()) return 0L
        val parts = durStr.split(":")
        var total = 0L
        for (p in parts) {
            total = total * 60 + (p.toLongOrNull() ?: 0L)
        }
        return total
    }

    fun extractViewkey(urlOrId: String): String {
        val trimmed = urlOrId.trim()
        val vkMatcher = Pattern.compile("(?:viewkey=|/embed/|/view_video\\.php\\?viewkey=)([a-zA-Z0-9_-]+)", Pattern.CASE_INSENSITIVE).matcher(trimmed)
        if (vkMatcher.find()) {
            return vkMatcher.group(1) ?: trimmed
        }
        val prefixMatcher = Pattern.compile("^(ph[a-zA-Z0-9_-]+)$", Pattern.CASE_INSENSITIVE).matcher(trimmed)
        if (prefixMatcher.find()) {
            return prefixMatcher.group(1) ?: trimmed
        }
        return trimmed
    }

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val vk = extractViewkey(urlOrId)
        val cached = streamCache[vk]
        if (cached != null && System.currentTimeMillis() - cached.first < CACHE_TTL_MS) {
            return@withContext cached.second
        }

        val isExternalHttpUrl = urlOrId.startsWith("http", ignoreCase = true) && !urlOrId.contains("pornhub.", ignoreCase = true)
        val candidateUrls = if (isExternalHttpUrl) {
            listOf(urlOrId)
        } else {
            listOfNotNull(
                if (urlOrId.startsWith("http")) urlOrId else "https://www.pornhub.com/view_video.php?viewkey=$vk",
                if (!vk.startsWith("http")) "https://www.pornhub.org/view_video.php?viewkey=$vk" else null
            ).distinct()
        }

        Log.d(TAG, "Fetching Pornhub stream data (viewkey: $vk)")

        for (targetUrl in candidateUrls) {
            try {
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", DEFAULT_UA)
                    .header("Cookie", BYPASS_COOKIES)
                    .header("Referer", "https://www.pornhub.com/")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .build()

                var mergedCookies = BYPASS_COOKIES
                val html = httpClient.newCall(req).execute().use { resp ->
                    val setCookies = resp.headers("Set-Cookie")
                        .mapNotNull { it.substringBefore(";").trim().takeIf { kv -> kv.contains("=") } }
                    if (setCookies.isNotEmpty()) {
                        mergedCookies = (BYPASS_COOKIES.split(";").map { it.trim() } + setCookies)
                            .filter { it.isNotBlank() }
                            .distinctBy { it.substringBefore("=") }
                            .joinToString("; ")
                    }
                    if (resp.isSuccessful) resp.body?.string() else null
                }

                if (html.isNullOrEmpty() || html.length < 500) {
                    continue
                }

                val sessionHeaders = defaultHeaders + ("Cookie" to mergedCookies)

                // Extract Title
                var title = "Pornhub Video"
                val titlePattern = Pattern.compile("<h1[^>]*class=\"[^\"]*inlineFree[^\"]*\"[^>]*>(.*?)</h1>", Pattern.DOTALL or Pattern.CASE_INSENSITIVE)
                val titleMatcher = titlePattern.matcher(html)
                if (titleMatcher.find()) {
                    title = titleMatcher.group(1)?.replace(Regex("<[^>]*>"), "")?.trim() ?: title
                } else {
                    val metaTitle = Pattern.compile("<meta\\s+property=\"og:title\"\\s+content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(html)
                    if (metaTitle.find()) {
                        title = metaTitle.group(1)?.trim() ?: title
                    }
                }

                // Extract Thumbnail
                var thumb = ""
                val metaThumb = Pattern.compile("<meta\\s+property=\"og:image\"\\s+content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(html)
                if (metaThumb.find()) {
                    thumb = metaThumb.group(1)?.trim() ?: ""
                }

                // Extract flashvars JSON using balanced-brace extraction so embedded '};' strings never break parsing
                var fvJsonStr = ""
                val fvHeaderMatcher = Pattern.compile("var\\s+flashvars(?:_\\d+)?\\s*=\\s*\\{").matcher(html)
                if (fvHeaderMatcher.find()) {
                    val braceIdx = html.indexOf('{', fvHeaderMatcher.start())
                    fvJsonStr = extractBalancedJsonObject(html, braceIdx).orEmpty()
                }
                if (fvJsonStr.isBlank()) {
                    val mediaDefMatcher = Pattern.compile("\"mediaDefinitions\"\\s*:\\s*(\\[.*?\\])", Pattern.DOTALL).matcher(html)
                    if (mediaDefMatcher.find()) {
                        fvJsonStr = "{\"mediaDefinitions\":" + (mediaDefMatcher.group(1) ?: "[]") + "}"
                    }
                }

                val streamOptions = mutableListOf<PlayableStreamOption>()
                var durationSeconds = 0L
                var heatmapData: com.example.model.VideoHeatmap? = null

                if (fvJsonStr.isNotBlank()) {
                    try {
                        val fvObj = JSONObject(fvJsonStr)

                        val fvTitle = fvObj.optString("video_title", "")
                        if (fvTitle.isNotBlank()) title = fvTitle

                        val fvThumb = fvObj.optString("image_url", "")
                        if (fvThumb.isNotBlank()) thumb = fvThumb

                        durationSeconds = fvObj.optLong("video_duration", 0L)

                        val hsArr = fvObj.optJSONArray("hotspots")
                        if (hsArr != null && hsArr.length() > 0) {
                            heatmapData = com.example.util.HeatmapHelper.fromJSONArray(hsArr, durationSeconds * 1000L)
                        }

                        fun formatPhQuality(rawQ: Any?, fallback: String = ""): String {
                            val qNum = when (rawQ) {
                                is org.json.JSONArray -> (0 until rawQ.length()).mapNotNull { rawQ.opt(it)?.toString()?.toIntOrNull() }.maxOrNull()?.toString().orEmpty()
                                else -> Regex("""\d+""").find(rawQ?.toString().orEmpty())?.value.orEmpty()
                            }
                            return qNum.ifBlank { fallback }
                        }

                        if (fvObj.has("mediaDefinitions")) {
                            val mediaArr = fvObj.getJSONArray("mediaDefinitions")
                            for (i in 0 until mediaArr.length()) {
                                val item = mediaArr.getJSONObject(i)
                                val rawUrl = item.optString("videoUrl", "").replace("\\/", "/")
                                if (rawUrl.isBlank() || !rawUrl.startsWith("http")) continue

                                val quality = formatPhQuality(item.opt("quality"), "720")
                                val format = item.optString("format", "hls")
                                val isHls = format.equals("hls", ignoreCase = true) || rawUrl.contains(".m3u8")

                                val isDirectMedia = rawUrl.contains(".m3u8") || rawUrl.contains(".mp4")
                                if (!isDirectMedia && (rawUrl.contains("pornhub.") || rawUrl.contains("/video/get_media"))) {
                                    // Resolve /video/get_media JSON endpoint using the active page cookies
                                    try {
                                        val subReq = Request.Builder()
                                            .url(rawUrl)
                                            .header("User-Agent", DEFAULT_UA)
                                            .header("Cookie", mergedCookies)
                                            .header("Referer", targetUrl)
                                            .header("X-Requested-With", "XMLHttpRequest")
                                            .header("Accept", "application/json, text/plain, */*")
                                            .build()
                                        val subResp = httpClient.newCall(subReq).execute().use { r ->
                                            if (r.isSuccessful) r.body?.string()?.trim() else null
                                        }
                                        if (!subResp.isNullOrBlank() && (subResp.startsWith("[") || subResp.startsWith("{"))) {
                                            val subArray = if (subResp.startsWith("[")) JSONArray(subResp) else JSONArray().put(JSONObject(subResp))
                                            for (k in 0 until subArray.length()) {
                                                val subItem = subArray.optJSONObject(k) ?: continue
                                                val subVideoUrl = subItem.optString("videoUrl", "").replace("\\/", "/")
                                                if (subVideoUrl.isNotBlank() && subVideoUrl.startsWith("http")) {
                                                    val subQual = formatPhQuality(subItem.opt("quality"), quality)
                                                    val subFmt = subItem.optString("format", format)
                                                    val subIsHls = subFmt.equals("hls", ignoreCase = true) || subVideoUrl.contains(".m3u8")
                                                    streamOptions.add(
                                                        PlayableStreamOption(
                                                            qualityLabel = if (subQual.isNotBlank()) "${subQual}p (${subFmt.uppercase()})" else subFmt.uppercase(),
                                                            format = if (subIsHls) "m3u8" else "mp4",
                                                            isMuxed = true,
                                                            videoUrl = subVideoUrl,
                                                            providerType = ProviderType.DIRECT,
                                                            headers = sessionHeaders,
                                                            sourceName = "Pornhub"
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Failed resolving sub media definition: ${e.message}")
                                    }
                                    continue
                                }

                                val qualityLabel = if (quality.isNotBlank()) "${quality}p (${format.uppercase()})" else format.uppercase()

                                streamOptions.add(
                                    PlayableStreamOption(
                                        qualityLabel = qualityLabel,
                                        format = if (isHls) "m3u8" else "mp4",
                                        isMuxed = true,
                                        videoUrl = rawUrl,
                                        providerType = ProviderType.DIRECT,
                                        headers = sessionHeaders,
                                        sourceName = "Pornhub"
                                    )
                                )
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error parsing flashvars JSON: ${e.message}")
                    }
                }

                // Fallback A: Decode Pornhub JS variable concatenation (var media_0 = /*...*/ + ...)
                if (streamOptions.isEmpty()) {
                    try {
                        val jsVars = mutableMapOf<String, String>()
                        val varPattern = Pattern.compile("""var\s+([a-zA-Z0-9_]+)\s*=\s*["']([^"']*)["']\s*;""")
                        val vm = varPattern.matcher(html)
                        while (vm.find()) {
                            val k = vm.group(1) ?: continue
                            val v = vm.group(2) ?: continue
                            jsVars[k] = v
                        }
                        val mediaPattern = Pattern.compile("""var\s+media_\d+\s*=\s*([^;]+);""")
                        val mm = mediaPattern.matcher(html)
                        while (mm.find()) {
                            val expr = mm.group(1)?.replace(Regex("""/\*.*?\*/"""), "") ?: continue
                            val assembled = expr.split("+").joinToString("") { token ->
                                val t = token.trim().trim('"', '\'')
                                jsVars[t] ?: t
                            }.replace("\\/", "/").trim()
                            if (assembled.startsWith("http") && (assembled.contains(".mp4") || assembled.contains(".m3u8"))) {
                                val isHls = assembled.contains(".m3u8")
                                val qMatch = Regex("""(\d{3,4})P""", RegexOption.IGNORE_CASE).find(assembled)?.groupValues?.get(1) ?: "720"
                                streamOptions.add(
                                    PlayableStreamOption(
                                        qualityLabel = "${qMatch}p (${if (isHls) "HLS" else "MP4"})",
                                        format = if (isHls) "m3u8" else "mp4",
                                        isMuxed = true,
                                        videoUrl = assembled,
                                        providerType = ProviderType.DIRECT,
                                        headers = sessionHeaders,
                                        sourceName = "Pornhub"
                                    )
                                )
                            }
                        }
                    } catch (_: Exception) {}
                }

                // Fallback B: If flashvars didn't yield options, regex search for mediaUrl / m3u8 in html
                if (streamOptions.isEmpty()) {
                    val urlPattern = Pattern.compile("https?:[\\\\/]+[^\\s\"'<>]+\\.(?:mp4|m3u8)[^\\s\"'<>]*", Pattern.CASE_INSENSITIVE)
                    val matcher = urlPattern.matcher(html)
                    val seenUrls = mutableSetOf<String>()
                    while (matcher.find()) {
                        val rawUrl = matcher.group(0).replace("\\/", "/")
                        if (seenUrls.contains(rawUrl) || rawUrl.contains("phncdn.com/c6371/videos") || rawUrl.contains("vtt:")) continue
                        seenUrls.add(rawUrl)

                        val isHls = rawUrl.contains(".m3u8")
                        streamOptions.add(
                            PlayableStreamOption(
                                qualityLabel = if (isHls) "HLS Auto" else "MP4 Direct",
                                format = if (isHls) "m3u8" else "mp4",
                                isMuxed = true,
                                videoUrl = rawUrl,
                                providerType = ProviderType.OTHER,
                                headers = sessionHeaders
                            )
                        )
                    }
                }

                if (streamOptions.isNotEmpty()) {
                    // Prefer MP4 (ev.phncdn.com with video-page cookies) over HLS, and avoid hv-h.phncdn.com
                    // (which returns HTTP 410 whenever Range is sent) unless no other option exists.
                    val sortedOptions = streamOptions.distinctBy { it.videoUrl ?: "" }.sortedWith(
                        compareByDescending<PlayableStreamOption> { it.format == "mp4" }
                            .thenBy { (it.videoUrl ?: "").contains("hv-h.phncdn.com", ignoreCase = true) }
                            .thenByDescending {
                                val num = Regex("""\d+""").find(it.qualityLabel)?.value?.toIntOrNull() ?: 0
                                num
                            }
                    )

                    Log.i(TAG, "Successfully extracted ${sortedOptions.size} Pornhub stream options for $vk")
                    val firstOption = sortedOptions.firstOrNull()
                    val firstUrl = firstOption?.videoUrl ?: ""
                    val hlsUrl = sortedOptions.firstOrNull { it.format == "m3u8" }?.videoUrl
                    val effectiveHeaders = firstOption?.headers?.takeIf { it.isNotEmpty() } ?: defaultHeaders

                    if (heatmapData == null) {
                        heatmapData = com.example.util.HeatmapHelper.extractFromHtml(html, durationSeconds * 1000L)
                    }

                    val doc = org.jsoup.Jsoup.parse(html)
                    val meta = extractPornhubMetadata(html, doc, title)
                    val finalThumb = thumb.trim().let {
                        when {
                            it.startsWith("//") -> "https:$it"
                            it.startsWith("/") -> "https://www.pornhub.com$it"
                            else -> it
                        }
                    }.ifBlank { null }

                    val descBuilder = StringBuilder()
                    descBuilder.append("Channel / Studio: ${meta.channelName}\n")
                    if (meta.pornstars.isNotEmpty()) {
                        descBuilder.append("Featured Models: ${meta.pornstars.joinToString(", ") { it.name }}\n")
                    }
                    if (meta.tags.isNotEmpty()) {
                        descBuilder.append("Tags: ${meta.tags.joinToString(", ")}\n")
                    }
                    descBuilder.append("Quality: 1080p Full HD • Pornhub Release")

                    val result = StreamData(
                        videoId = vk,
                        videoUrl = firstUrl,
                        title = title,
                        channelName = meta.channelName,
                        channelAvatarUrl = meta.channelAvatarUrl,
                        subscriberCountText = meta.subscriberCountText,
                        thumbnailUrl = finalThumb,
                        description = descBuilder.toString(),
                        availableStreamOptions = sortedOptions,
                        selectedStreamOption = sortedOptions.firstOrNull(),
                        hlsUrl = hlsUrl,
                        relatedVideos = emptyList(),
                        providerId = PROVIDER_ID,
                        providerType = ProviderType.DIRECT,
                        headers = effectiveHeaders,
                        heatmap = heatmapData,
                        cast = meta.pornstars,
                        tags = meta.tags
                    )
                    streamCache[vk] = System.currentTimeMillis() to result
                    return@withContext result
                }
            } catch (e: Exception) {
                Log.w(TAG, "Pornhub stream extraction error for $targetUrl: ${e.message}")
            }
        }

        // Fallback to YtDlpResolver (bounded)
        if (context != null) {
            try {
                val targetUrl = if (isExternalHttpUrl) urlOrId else "https://www.pornhub.com/view_video.php?viewkey=$vk"
                Log.i(TAG, "Resolving Pornhub video via YtDlpResolver: $vk ($targetUrl)")
                val ytDlpRes = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (ytDlpRes is YouTubeExtractorHelper.ExtractionResult.Success) {
                    return@withContext ytDlpRes.streamData.copy(
                        providerId = PROVIDER_ID,
                        headers = defaultHeaders
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "YtDlpResolver Pornhub fallback failed: ${e.message}")
            }
        }

        null
    }
}
