package com.example.util

import com.example.model.VideoItem
import java.util.Locale

object SmartTagExtractor {

    const val CURRENT_SCHEMA_VERSION = 2

    data class TagInfo(
        val category: String,
        val displayName: String,
        val emoji: String,
        val priority: Int = 100
    )

    data class SmartTagChip(
        val key: String,
        val label: String,
        val emoji: String,
        val count: Int
    )

    data class VideoTagClassification(
        val primaryCategory: String,
        val subcategory: String?,
        val tagInfos: List<TagInfo>,
        val storedTags: List<String>,
        val source: String = "rule",
        val classifiedAt: Long = System.currentTimeMillis(),
        val schemaVersion: Int = CURRENT_SCHEMA_VERSION
    )

    private val HASHTAG_REGEX = Regex("""#([a-zA-Z0-9_\-]+)""")

    private val GENERIC_GARBAGE_TAGS = setOf(
        "video", "videos", "youtube", "youtuber", "official", "new", "full", "hd", "4k", "8k",
        "1080p", "720p", "60fps", "watch", "free", "online", "trending", "viral", "clip", "clips",
        "channel", "subscribe", "like", "share", "comment", "upload", "latest", "best", "top",
        "part", "episode", "ep", "season", "english", "hindi", "sub", "dub", "audio", "media",
        "stream", "streaming", "live", "2023", "2024", "2025", "2026", "with", "from", "that",
        "this", "what", "the", "and", "for", "you", "about", "are", "have", "more", "torrent",
        "magnet", "seeds", "seeders", "leechers", "infohash", "untagged", "entertainment"
    )

    private val CANONICAL_TAG_DEFS: Map<String, TagInfo> = mapOf(
        "trailer" to TagInfo("trailer", "Trailer", "🎬", 1),
        "movie_trailer" to TagInfo("movie_trailer", "Movie Trailer", "🎬", 1),
        "gameplay_trailer" to TagInfo("gameplay_trailer", "Game Trailer", "🎮", 1),
        "anime_trailer" to TagInfo("anime_trailer", "Anime Trailer", "🎌", 1),
        "gameplay" to TagInfo("gameplay", "Gameplay", "🕹️", 2),
        "gaming" to TagInfo("gaming", "Gaming", "🎮", 3),
        "esports" to TagInfo("esports", "Esports", "🏆", 3),
        "movie" to TagInfo("movie", "Movie", "🍿", 2),
        "short_film" to TagInfo("short_film", "Short Film", "🎬", 2),
        "classic_cinema" to TagInfo("classic_cinema", "Classic Film", "📽️", 2),
        "series" to TagInfo("series", "Series", "📺", 2),
        "kdrama" to TagInfo("kdrama", "K-Drama", "🇰🇷", 2),
        "cdrama" to TagInfo("cdrama", "C-Drama", "🇨🇳", 2),
        "anime" to TagInfo("anime", "Anime", "🎌", 2),
        "donghua" to TagInfo("donghua", "Donghua", "🎌", 2),
        "animation" to TagInfo("animation", "Animation", "🎨", 3),
        "funny" to TagInfo("funny", "Funny", "😂", 2),
        "comedy" to TagInfo("funny", "Funny", "😂", 2),
        "news" to TagInfo("news", "News", "📰", 2),
        "tech" to TagInfo("tech", "Tech & AI", "💻", 2),
        "song" to TagInfo("song", "Song", "🎵", 2),
        "music" to TagInfo("music", "Music", "🎧", 3),
        "lofi" to TagInfo("lofi", "Lo-Fi", "☕", 3),
        "hip_hop" to TagInfo("hip_hop", "Hip-Hop", "🎤", 3),
        "acoustic" to TagInfo("acoustic", "Acoustic", "🎻", 3),
        "soundtrack" to TagInfo("soundtrack", "Soundtrack", "🎼", 3),
        "edm" to TagInfo("edm", "EDM & Beats", "⚡", 3),
        "rock" to TagInfo("rock", "Rock", "🎸", 3),
        "kpop" to TagInfo("kpop", "K-Pop", "🌟", 3),
        "documentary" to TagInfo("documentary", "Documentary", "📽️", 2),
        "sports" to TagInfo("sports", "Sports", "⚽", 3),
        "education" to TagInfo("education", "Education", "🎓", 3),
        "tutorial" to TagInfo("tutorial", "Tutorial", "💡", 3),
        "review" to TagInfo("review", "Review", "⭐", 3),
        "unboxing" to TagInfo("unboxing", "Unboxing", "📦", 3),
        "podcast" to TagInfo("podcast", "Podcast", "🎙️", 3),
        "reaction" to TagInfo("reaction", "Reaction", "😲", 3),
        "compilation" to TagInfo("compilation", "Top 10 & Best", "🏆", 3),
        "vlog" to TagInfo("vlog", "Vlog", "📹", 4),
        "food" to TagInfo("food", "Food & Cooking", "🍳", 4),
        "shorts" to TagInfo("shorts", "Shorts", "⚡", 4),
        "live_stream" to TagInfo("live_stream", "Live Stream", "🔴", 2),
        "action" to TagInfo("action", "Action", "💥", 4),
        "scifi" to TagInfo("scifi", "Sci-Fi", "🚀", 4),
        "horror" to TagInfo("horror", "Horror", "👻", 4),
        "thriller" to TagInfo("thriller", "Thriller", "🔍", 4),
        "romance" to TagInfo("romance", "Romance", "💖", 4),
        "fantasy" to TagInfo("fantasy", "Fantasy", "🧙", 4),
        "hentai" to TagInfo("hentai", "Hentai & 2D", "🔞", 1),
        "jav" to TagInfo("jav", "JAV", "🎌", 1),
        "live_cams" to TagInfo("live_cams", "Live Cam", "📹", 1),
        "pmv" to TagInfo("pmv", "PMV & Music Edit", "🔥", 1),
        "fetish" to TagInfo("fetish", "Specialty", "🌶️", 1),
        "nsfw_adult" to TagInfo("nsfw_adult", "Adult 18+", "🔞", 1),
        "untagged" to TagInfo("untagged", "Untagged", "🏷️", 99)
    )

    fun getCanonicalTagInfo(categoryKey: String): TagInfo? {
        val norm = normalizeCategoryKey(categoryKey)
        return CANONICAL_TAG_DEFS[norm]
    }

    private fun normalizeCategoryKey(raw: String): String {
        val clean = raw.trim().lowercase(Locale.ROOT)
        return when (clean) {
            "comedy", "funny & comedy", "humor", "standup", "stand-up" -> "funny"
            "tech & ai", "technology", "science & technology" -> "tech"
            "sports & fitness" -> "sports"
            "food & cooking" -> "food"
            "top 10 & best" -> "compilation"
            "game trailer" -> "gameplay_trailer"
            "movie trailer" -> "movie_trailer"
            "anime trailer" -> "anime_trailer"
            else -> clean
        }
    }

    /**
     * Extracts hashtags from text.
     */
    fun extractHashtags(vararg texts: String?): Set<String> {
        val result = mutableSetOf<String>()
        for (text in texts) {
            if (!text.isNullOrBlank()) {
                HASHTAG_REGEX.findAll(text).forEach { match ->
                    val tag = match.groupValues[1].lowercase(Locale.ROOT)
                    if (tag.isNotBlank()) {
                        result.add(tag)
                    }
                }
            }
        }
        return result
    }

    private fun String.hasWord(vararg words: String): Boolean {
        return words.any { word ->
            Regex("""(?i)\b${Regex.escape(word)}\b""").containsMatchIn(this)
        }
    }

    private fun String.hasPhrase(vararg phrases: String): Boolean {
        return phrases.any { phrase ->
            Regex("""(?i)\b${Regex.escape(phrase)}\b""").containsMatchIn(this)
        }
    }

    /**
     * Classifies a video once and returns structured primaryCategory, subcategory, TagInfos, and storedTags
     * suitable for persisting in Room / playlist JSON so we never recompute on scroll.
     */
    fun classifyVideo(video: VideoItem, source: String = "rule"): VideoTagClassification {
        if (video.tagSource == "manual" && !video.primaryCategory.isNullOrBlank()) {
            val manualTags = extractTagsFromStored(video, maxTags = 6)
            return VideoTagClassification(
                primaryCategory = video.primaryCategory,
                subcategory = video.subcategory,
                tagInfos = manualTags,
                storedTags = video.tags,
                source = "manual",
                classifiedAt = if (video.classifiedAt > 0L) video.classifiedAt else System.currentTimeMillis(),
                schemaVersion = CURRENT_SCHEMA_VERSION
            )
        }

        val detected = detectAllCategories(video)
        val sortedInfos = filterAndSortTags(detected, maxTags = 6)
        val primary = sortedInfos.firstOrNull()?.category ?: "untagged"
        val sub = sortedInfos.getOrNull(1)?.category

        // Merge semantic category keys + clean specific named tags from YouTube streamInfo.tags
        val storedTags = mutableListOf<String>()
        sortedInfos.forEach { info ->
            if (info.category != "untagged") {
                storedTags.add(info.category)
            }
        }
        val specificNamedTags = extractSpecificNamedTags(video, sortedInfos)
        storedTags.addAll(specificNamedTags)

        return VideoTagClassification(
            primaryCategory = primary,
            subcategory = sub,
            tagInfos = sortedInfos,
            storedTags = storedTags.distinctBy { it.lowercase(Locale.ROOT) }.take(10),
            source = source,
            classifiedAt = System.currentTimeMillis(),
            schemaVersion = CURRENT_SCHEMA_VERSION
        )
    }

    /**
     * Returns a copy of [video] with permanently populated classification fields.
     */
    fun applyClassification(video: VideoItem, source: String = "rule"): VideoItem {
        if (video.tagSource == "manual" && !video.primaryCategory.isNullOrBlank()) {
            return video
        }
        val classification = classifyVideo(video, source = source)
        return video.copy(
            primaryCategory = classification.primaryCategory,
            subcategory = classification.subcategory,
            tags = classification.storedTags,
            tagSource = classification.source,
            classifiedAt = classification.classifiedAt,
            tagSchemaVersion = classification.schemaVersion
        )
    }

    /**
     * Fast path: reconstructs TagInfo list from stored fields if the video was already classified
     * with the current schema version. Avoids running regexes while scrolling large lists.
     */
    private fun extractTagsFromStored(video: VideoItem, maxTags: Int): List<TagInfo> {
        val result = mutableListOf<TagInfo>()
        video.primaryCategory?.takeIf { it.isNotBlank() }?.let { pri ->
            getCanonicalTagInfo(pri)?.let { result.add(it) }
        }
        video.subcategory?.takeIf { it.isNotBlank() }?.let { sub ->
            getCanonicalTagInfo(sub)?.let { info ->
                if (result.none { it.category == info.category }) {
                    result.add(info)
                }
            }
        }
        for (rawTag in video.tags) {
            val clean = rawTag.replace("#", "").trim()
            if (clean.isBlank()) continue
            val canonical = getCanonicalTagInfo(clean) ?: mapExplicitTagToCategory(clean.lowercase(Locale.ROOT))
            if (canonical != null) {
                if (result.none { it.category == canonical.category }) {
                    result.add(canonical)
                }
            } else if (clean.length in 3..24 && clean.lowercase(Locale.ROOT) !in GENERIC_GARBAGE_TAGS) {
                // Specific named entity tag (e.g., "GTA 6", "Marvel", "Elden Ring", "PS5")
                val key = clean.lowercase(Locale.ROOT)
                if (result.none { it.category.equals(key, ignoreCase = true) || it.displayName.equals(clean, ignoreCase = true) }) {
                    result.add(
                        TagInfo(
                            category = key,
                            displayName = formatNamedTagDisplay(clean),
                            emoji = "🏷️",
                            priority = 50
                        )
                    )
                }
            }
        }
        val filtered = result.filter { it.category != "untagged" }
        if (filtered.isNotEmpty()) {
            return filtered.take(maxTags)
        }
        return listOf(CANONICAL_TAG_DEFS.getValue("untagged"))
    }

    private fun formatNamedTagDisplay(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.any { it.isUpperCase() }) return trimmed
        return trimmed.split(" ").joinToString(" ") { word ->
            word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        }
    }

    /**
     * Extracts ALL internal categories and semantic tags without arbitrary limits.
     * Uses stored classification if available so large lists remain fast.
     */
    fun extractInternalCategoryTags(video: VideoItem): List<TagInfo> {
        if (video.tagSchemaVersion >= CURRENT_SCHEMA_VERSION && !video.primaryCategory.isNullOrBlank()) {
            return extractTagsFromStored(video, maxTags = 8)
        }
        val detected = detectAllCategories(video)
        return filterAndSortTags(detected, maxTags = Int.MAX_VALUE)
    }

    /**
     * Extracts high-accuracy semantic tags for UI presentation (Watch Later, Playlists, Badges).
     * Uses stored classification if available; never returns random title words or fake "Trending".
     */
    fun extractTags(video: VideoItem, maxTags: Int = 4): List<TagInfo> {
        if (video.tagSchemaVersion >= CURRENT_SCHEMA_VERSION && !video.primaryCategory.isNullOrBlank()) {
            return extractTagsFromStored(video, maxTags = maxTags)
        }
        val detected = detectAllCategories(video)
        return filterAndSortTags(detected, maxTags = maxTags)
    }

    private val sourceKeywords = setOf(
        "youtube", "tencent", "bilibili", "dailymotion", "twitch", "hotstar", "sonyliv",
        "disney", "netflix", "crunchyroll", "v.qq.com", "v_qq_com", "qq", "vqqcom",
        "bunkr", "telegram", "mega", "bun-tel-meg", "xnxx", "hellporno", "stripchat",
        "chaturbate", "txxx", "pornhub", "xvideos", "spankbang", "supjav",
        "123av", "javtiful", "hanime1", "rule34video", "pmvhaven", "piped", "invidious",
        "hianime", "aniwatch", "popcorntv", "tubitv", "tubi", "amazonminitv", "bigo", "kick", "rumble",
        "vimeo", "soundcloud", "bandcamp", "tiktok"
    )

    private fun filterAndSortTags(detected: List<TagInfo>, maxTags: Int): List<TagInfo> {
        val distinct = detected.distinctBy { normalizeCategoryKey(it.category) }
            .filter {
                val cat = it.category.lowercase(Locale.ROOT)
                val disp = it.displayName.lowercase(Locale.ROOT)
                cat != "trending" &&
                cat != "entertainment" &&
                !cat.contains("torrent") &&
                !disp.contains("torrent") &&
                cat !in sourceKeywords &&
                disp !in sourceKeywords &&
                !cat.contains(".com") && !disp.contains(".com") &&
                !cat.contains(".org") && !disp.contains(".org") &&
                !cat.contains(".net") && !disp.contains(".net") &&
                !cat.contains("v.qq") && !disp.contains("v.qq")
            }

        val hasTrailer = distinct.any { it.category in setOf("trailer", "movie_trailer", "gameplay_trailer", "anime_trailer") }
        val hasSeries = distinct.any { it.category in setOf("series", "cdrama", "kdrama", "tv_series") }
        val hasGameplay = distinct.any { it.category == "gameplay" }
        val hasSong = distinct.any { it.category == "song" }
        val hasShortFilm = distinct.any { it.category == "short_film" }

        val filtered = distinct.filter { tag ->
            when {
                // If it's a trailer, it's not the full movie!
                hasTrailer && tag.category in setOf("movie", "classic_cinema") -> false
                // If it's a series / web series, it's not a standalone movie!
                hasSeries && tag.category in setOf("movie", "classic_cinema") -> false
                // If gameplay is present, drop generic gaming so Gameplay is front and center
                hasGameplay && tag.category == "gaming" -> false
                // If song is present, drop redundant generic "music" tag
                hasSong && tag.category == "music" -> false
                // If short film is present, drop generic movie tag
                hasShortFilm && tag.category == "movie" -> false
                else -> true
            }
        }

        if (filtered.isEmpty()) {
            return listOf(TagInfo("untagged", "Untagged", "🏷️", 99))
        }

        return filtered.sortedBy { it.priority }.take(maxTags)
    }

    /**
     * Extracts clean named tags (games, movies, franchises, people, tech topics) from explicit YouTube tags
     * without ever splitting the video title into random words.
     */
    private fun extractSpecificNamedTags(video: VideoItem, detectedCategories: List<TagInfo>): List<String> {
        val categoryKeys = detectedCategories.map { it.category.lowercase(Locale.ROOT) }.toSet()
        val categoryLabels = detectedCategories.map { it.displayName.lowercase(Locale.ROOT) }.toSet()
        val uploaderClean = (video.uploaderName ?: "").lowercase(Locale.ROOT).trim()

        val result = mutableListOf<String>()
        for (raw in video.tags) {
            val clean = raw.replace("#", "").trim()
            val lower = clean.lowercase(Locale.ROOT)
            if (clean.length !in 3..25) continue
            if (lower in GENERIC_GARBAGE_TAGS) continue
            if (lower in sourceKeywords) continue
            if (lower in categoryKeys || lower in categoryLabels) continue
            if (uploaderClean.isNotBlank() && lower == uploaderClean) continue
            if (clean.split(Regex("\\s+")).size > 3) continue
            if (!clean.any { it.isLetter() }) continue
            // Skip if it maps to an already-added broad category
            if (mapExplicitTagToCategory(lower) != null) continue
            result.add(clean)
            if (result.size >= 4) break
        }
        return result
    }

    /**
     * Core multi-signal detection engine combining:
     * Title + Uploader/Channel + Duration + Description + YouTube streamInfo.tags + YouTube streamInfo.category + Provider
     */
    private fun detectAllCategories(video: VideoItem): List<TagInfo> {
        val title = video.title ?: ""
        val titleLower = title.lowercase(Locale.ROOT)
        val uploaderLower = (video.uploaderName ?: "").lowercase(Locale.ROOT)
        val descriptionSnippet = (video.description ?: "").take(600).lowercase(Locale.ROOT)
        val providerLower = (video.providerId ?: "").lowercase(Locale.ROOT)
        val ytCategoryLower = (video.category ?: "").lowercase(Locale.ROOT).trim()
        val rawTagsString = video.tags.joinToString(" ").lowercase(Locale.ROOT)
        val combinedMetaText = "$titleLower $rawTagsString ${descriptionSnippet.take(300)}"
        val fullText = "$titleLower $uploaderLower $descriptionSnippet $rawTagsString $providerLower $ytCategoryLower"

        val hashtags = extractHashtags(title, video.description, rawTagsString)
        val detected = mutableListOf<TagInfo>()

        // 0. Adult / 18+ / Erotic Sources & Content
        val isAdultProvider = providerLower in setOf(
            "pornhub", "xvideos", "youporn", "xhamster",
            "rule34video", "hanime1", "redtube", "tube8", "coomer", "pmvhaven", "eporner", "txxx", "stripchat", "chaturbate", "sextb", "supjav", "123av", "hellporno"
        )
        val hasAdultKeywords = titleLower.hasWord("porn", "xxx", "hentai", "jav", "erotic", "nsfw", "uncensored", "creampie", "milf", "bdsm", "fetish", "pmv", "doujin", "lewd", "stripchat", "chaturbate") ||
                titleLower.contains("18+") || titleLower.contains("成人") || titleLower.contains("福利") || titleLower.contains("无码") ||
                hashtags.any { it in setOf("porn", "hentai", "nsfw", "erotic", "xxx", "18plus", "18+", "jav", "adult") }

        if (isAdultProvider || hasAdultKeywords) {
            when {
                titleLower.contains("hentai") || hashtags.contains("hentai") || providerLower in setOf("hanime1", "rule34video") -> {
                    detected.add(TagInfo("hentai", "Hentai & 2D", "🔞", 1))
                    detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 2))
                }
                titleLower.contains("pmv") || hashtags.contains("pmv") || providerLower == "pmvhaven" -> {
                    detected.add(TagInfo("pmv", "PMV & Music Edit", "🔥", 1))
                    detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 2))
                }
                titleLower.contains("bdsm") || titleLower.contains("fetish") || hashtags.any { it in setOf("fetish", "bdsm") } -> {
                    detected.add(TagInfo("fetish", "Specialty", "🌶️", 1))
                    detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 2))
                }
                else -> {
                    detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 1))
                }
            }
        }

        // ==========================================
        // 1. TRAILERS & TEASERS (Highest Priority Precision)
        // ==========================================
        val hasTrailerHashtag = hashtags.any {
            it in setOf(
                "trailer", "trailers", "officialtrailer", "teasertrailer", "teaser", "gametrailer",
                "movietrailer", "sneakpeek", "firstlook", "launchtrailer", "storytrailer", "tvspot",
                "announcementtrailer", "gameplaytrailer", "finaltrailer", "animetrailer", "reveal", "promo"
            )
        }

        val hasTrailerPhrase = combinedMetaText.hasPhrase(
            "official trailer", "teaser trailer", "final trailer", "main trailer",
            "launch trailer", "story trailer", "announcement trailer", "gameplay trailer",
            "reveal trailer", "cinematic trailer", "red band trailer", "green band trailer",
            "extended trailer", "exclusive trailer", "official teaser", "first look",
            "sneak peek", "tv spot", "exclusive preview", "official preview", "trailer 1",
            "trailer 2", "trailer 3", "trailer #1", "trailer #2", "official pv", "teaser pv",
            "main pv", "character pv", "new trailer", "full trailer", "movie trailer", "game trailer"
        ) || titleLower.contains("预告片") || titleLower.contains("片花") || titleLower.contains("预告")

        val hasTrailerWord = titleLower.hasWord("trailer", "teaser", "tvspot", "promo") ||
                (rawTagsString.hasWord("trailer", "teaser") && (video.durationSeconds in 1..330 || video.durationSeconds <= 0L)) ||
                (Regex("""(?i)\b(pv\s*\d+|pv\b)""").containsMatchIn(titleLower) && (titleLower.contains("anime") || titleLower.contains("official") || titleLower.contains("pv")))

        val isTrailer = (hasTrailerHashtag || hasTrailerPhrase || hasTrailerWord) &&
                !titleLower.hasWord("reaction", "reacts", "breakdown", "explained", "review")

        if (isTrailer) {
            val isGameRelated = combinedMetaText.hasWord("gameplay", "game", "ps5", "xbox", "pc", "switch", "nintendo", "playstation", "steam", "dlc", "IGN", "gamespot") ||
                    combinedMetaText.hasPhrase("game trailer", "launch trailer", "gameplay trailer", "story trailer", "state of play", "summer game fest") ||
                    ytCategoryLower == "gaming" ||
                    hashtags.any { it in setOf("gametrailer", "gameplaytrailer", "gaming") }

            val isAnimeRelated = combinedMetaText.hasWord("anime", "manga", "shonen", "pv", "crunchyroll", "mappa", "ufotable", "toei", "aniplex") ||
                    titleLower.contains("动漫") || titleLower.contains("动画") ||
                    hashtags.any { it in setOf("anime", "animetrailer", "pv") }

            val isMovieRelated = combinedMetaText.hasPhrase("movie trailer", "official movie trailer", "theatrical trailer", "in theaters", "in cinemas") ||
                    combinedMetaText.hasWord("movie", "film", "cinema", "theaters", "cinemas", "imax") ||
                    uploaderLower.contains("pictures") || uploaderLower.contains("studios") || uploaderLower.contains("entertainment") ||
                    uploaderLower.contains("marvel") || uploaderLower.contains("warner bros") || uploaderLower.contains("universal") ||
                    uploaderLower.contains("paramount") || uploaderLower.contains("sony") || uploaderLower.contains("a24") ||
                    uploaderLower.contains("netflix") || uploaderLower.contains("prime video") || uploaderLower.contains("rotten tomatoes") ||
                    ytCategoryLower.contains("film") ||
                    hashtags.any { it in setOf("movietrailer", "film") }

            detected.add(TagInfo("trailer", "Trailer", "🎬", 1))
            when {
                isGameRelated -> detected.add(TagInfo("gameplay_trailer", "Game Trailer", "🎮", 2))
                isAnimeRelated -> detected.add(TagInfo("anime_trailer", "Anime Trailer", "🎌", 2))
                isMovieRelated -> detected.add(TagInfo("movie_trailer", "Movie Trailer", "🎬", 2))
            }
        }

        // ==========================================
        // 2. REACTION & COMMENTARY
        // ==========================================
        val isNewsChannelOrCategory = ytCategoryLower.contains("news") ||
                uploaderLower.hasWord("news", "bbc", "cnn", "reuters", "bloomberg", "cnbc", "ndtv", "wion", "firstpost", "vox", "guardian", "telegraph")

        val isReaction = !isTrailer && !isNewsChannelOrCategory && (
            titleLower.hasPhrase("reaction", "reacts to", "reacting to", "first time watching", "first time hearing", "first time listening", "live reaction", "blind reaction", "commentary & reaction") ||
            titleLower.hasWord("reaction", "reacts", "reacting", "recap", "breakdown") ||
            titleLower.contains("反应") || titleLower.contains("解说") || titleLower.contains("吐槽") || titleLower.contains("锐评") || titleLower.contains("速看") ||
            hashtags.any { it in setOf("reaction", "reacts", "react", "breakdown", "recap", "commentary") }
        )
        if (isReaction) {
            detected.add(TagInfo("reaction", "Reaction", "😲", 3))
        }

        // ==========================================
        // 3. SERIES, TV SHOWS & EPISODES
        // ==========================================
        val hasEpisodePattern = Regex("""(?i)\b(ep\s*\d+|ep\.\s*\d+|episode\s*\d+|e\d{1,3}|s\d{1,2}\s*e\d{1,3}|s\d{1,2})\b""").containsMatchIn(titleLower)
        val hasChineseSeries = titleLower.contains("系列") || titleLower.contains("电视剧") || titleLower.contains("连续剧") || titleLower.contains("剧集") ||
                Regex("""(\d+-\d+集|\d+集|第\s*\d+\s*集|全集)""").containsMatchIn(titleLower)
        val isSeries = !isTrailer && (
            combinedMetaText.hasPhrase("web series", "tv series", "tv show", "original series", "mini series", "miniseries", "special series", "drama series", "k-drama", "c-drama", "j-drama", "complete series", "full episode") ||
            titleLower.hasWord("series", "episodes", "episode", "season", "seasons", "kdrama", "cdrama", "sitcom") ||
            hasEpisodePattern ||
            hasChineseSeries ||
            hashtags.any { it in setOf("series", "webseries", "tvseries", "tvshow", "episode", "season", "drama", "kdrama", "cdrama") }
        )
        if (isSeries) {
            detected.add(TagInfo("series", "Series", "📺", 2))
        }

        // ==========================================
        // 4. ANIME & DONGHUA
        // ==========================================
        val hasAnimeSignal = combinedMetaText.hasWord(
            "anime", "manga", "shonen", "seinen", "isekai", "amv", "otaku", "donghua",
            "crunchyroll", "hianime", "aniwatch", "frieren", "naruto", "bleach", "haikyuu", "boruto",
            "gintama", "inuyasha", "jojo", "evangelion", "pokemon", "digimon", "beyblade", "mappa", "ufotable"
        ) || combinedMetaText.hasPhrase(
            "soul land", "one piece", "jujutsu kaisen", "demon slayer", "chainsaw man",
            "solo leveling", "attack on titan", "dragon ball", "my hero academia", "death note",
            "hunter x hunter", "sword art online", "black clover", "fairy tail", "spy x family",
            "vinland saga", "blue lock", "kaiju no 8", "dan da dan", "eng sub", "muse asia", "ani-one"
        ) || titleLower.contains("斗罗大陆") || titleLower.contains("完美世界") || titleLower.contains("吞噬星空") ||
           titleLower.contains("遮天") || titleLower.contains("凡人修仙传") || titleLower.contains("画江湖") ||
           titleLower.contains("武动乾坤") || titleLower.contains("全职高手") || titleLower.contains("魔道祖师") ||
           titleLower.contains("天官赐福") || titleLower.contains("一人之下") || titleLower.contains("狐妖小红娘") ||
           titleLower.contains("刺客伍六七") || titleLower.contains("动漫") || titleLower.contains("国漫") || titleLower.contains("番剧")

        val isAnime = (hasAnimeSignal || providerLower in setOf("hianime", "aniwatch") || hashtags.any { it in setOf("anime", "manga", "amv", "otaku", "donghua") }) && !isTrailer
        if (isAnime) {
            detected.add(TagInfo("anime", "Anime", "🎌", 2))
        }

        // ==========================================
        // 5. ANIMATION & CARTOONS
        // ==========================================
        val isAnimation = !isTrailer && (
            combinedMetaText.hasWord("animation", "animated", "cartoon", "cartoons", "cgi", "pixar", "dreamworks", "illumination", "nickelodeon") ||
            combinedMetaText.hasPhrase("3d animation", "2d animation", "animated movie", "animated series", "stop motion", "cartoon network", "warner bros animation", "looney tunes", "tom and jerry", "spongebob", "rick and morty", "south park", "simpsons", "family guy", "spider-verse") ||
            titleLower.contains("动画") || titleLower.contains("动画片") || titleLower.contains("卡通") ||
            (ytCategoryLower.contains("film & animation") && !isAnime && combinedMetaText.hasWord("animated", "animation", "short", "3d", "2d")) ||
            hashtags.any { it in setOf("animation", "animated", "cartoon", "cartoons", "cgi") }
        )
        if (isAnimation) {
            detected.add(TagInfo("animation", "Animation", "🎨", 3))
        }

        // ==========================================
        // 6. TECH, AI & SOFTWARE
        // ==========================================
        val isTechChannel = uploaderLower.contains("marques brownlee") || uploaderLower.contains("mkbhd") ||
                uploaderLower.contains("linus tech") || uploaderLower.contains("mrwhosetheboss") ||
                uploaderLower.contains("dave2d") || uploaderLower.contains("fireship") ||
                uploaderLower.contains("the verge") || uploaderLower.contains("cnet") ||
                uploaderLower.contains("digital foundry") || uploaderLower.contains("gamers nexus") ||
                uploaderLower.contains("android authority") || uploaderLower.contains("9to5mac") ||
                uploaderLower.contains("two minute papers") || uploaderLower.contains("coldfusion") ||
                uploaderLower.contains("techburner") || uploaderLower.contains("trakin tech") ||
                uploaderLower.contains("geekyranjit") || uploaderLower.contains("beebom") ||
                uploaderLower.contains("unbox therapy") || uploaderLower.contains("jerryrigeverything")

        val hasTechKeyword = combinedMetaText.hasWord(
            "ai", "chatgpt", "gemini", "openai", "claude", "llm", "coding", "programming",
            "python", "kotlin", "javascript", "typescript", "rust", "golang", "developer",
            "software", "hardware", "gpu", "cpu", "nvidia", "intel", "amd", "snapdragon",
            "gadgets", "smartphone", "iphone", "galaxy", "pixel", "macbook", "laptop",
            "android", "ios", "windows", "linux", "cybersecurity", "robotics", "tech"
        ) || combinedMetaText.hasPhrase(
            "artificial intelligence", "machine learning", "deep learning", "software engineering",
            "tech review", "gadget review", "phone review", "camera test", "battery test", "benchmark"
        ) || titleLower.contains("【ai") || titleLower.contains("ai】") || titleLower.contains("科技") ||
           titleLower.contains("人工智能") || titleLower.contains("编程") || titleLower.contains("数码") ||
           ytCategoryLower.contains("science & technology") ||
           hashtags.any { it in setOf("tech", "technology", "ai", "coding", "programming", "gadgets", "software", "developer", "smartphone") }

        val isTech = !isTrailer && (isTechChannel || hasTechKeyword)
        if (isTech) {
            detected.add(TagInfo("tech", "Tech & AI", "💻", 2))
        }

        // ==========================================
        // 7. COMPILATIONS & TOP 10 / BEST OF
        // ==========================================
        val isCompilation = !isTrailer && (
            titleLower.hasPhrase("top 10", "top 5", "top 20", "top 50", "top 100", "best of", "countdown", "must watch", "must-watch", "all episodes") ||
            titleLower.hasWord("compilation", "countdown", "highlights") ||
            titleLower.contains("合集") || titleLower.contains("全集") || titleLower.contains("精选") || titleLower.contains("盘点") || titleLower.contains("榜单") ||
            hashtags.any { it in setOf("top10", "top5", "compilation", "bestof", "countdown") }
        )
        if (isCompilation) {
            detected.add(TagInfo("compilation", "Top 10 & Best", "🏆", 3))
        }

        // ==========================================
        // 8. NEWS & JOURNALISM
        // ==========================================
        val isJournalismChannel = uploaderLower.contains("new yorker") || uploaderLower.contains("bbc") ||
                uploaderLower.contains("cnn") || uploaderLower.contains("reuters") ||
                uploaderLower.contains("al jazeera") || uploaderLower.contains("bloomberg") ||
                uploaderLower.contains("guardian") || uploaderLower.contains("vox") ||
                uploaderLower.contains("vice") || uploaderLower.contains("associated press") ||
                uploaderLower.contains("dw news") || uploaderLower.contains("france 24") ||
                uploaderLower.contains("ndtv") || uploaderLower.contains("wion") ||
                uploaderLower.contains("firstpost") || uploaderLower.contains("india today") ||
                uploaderLower.contains("aaj tak") || uploaderLower.contains("abp") ||
                uploaderLower.contains("cnbc") || uploaderLower.contains("wall street journal") ||
                uploaderLower.contains("new york times") || uploaderLower.contains("washington post") ||
                uploaderLower.contains("sky news") || uploaderLower.contains("abc news") ||
                uploaderLower.contains("nbc news") || uploaderLower.contains("cbs news") ||
                uploaderLower.contains("fox news") || uploaderLower.contains("msnbc") ||
                uploaderLower.contains("telegraph") || uploaderLower.contains("economist") ||
                uploaderLower.hasWord("news", "journalism")

        val isNews = !isTrailer && (
            isJournalismChannel ||
            ytCategoryLower.contains("news & politics") ||
            combinedMetaText.hasPhrase("breaking news", "press conference", "live coverage", "special report", "world news", "current affairs", "geopolitics", "news report") ||
            titleLower.hasWord("news", "headline", "headlines", "geopolitics", "journalism", "election", "parliament", "senate") ||
            titleLower.contains("新闻") || titleLower.contains("时事") || titleLower.contains("报道") ||
            hashtags.any { it in setOf("news", "breakingnews", "worldnews", "journalism", "geopolitics") }
        )
        if (isNews) {
            detected.add(TagInfo("news", "News", "📰", 2))
        }

        // ==========================================
        // 9. GAMEPLAY & GAMING
        // ==========================================
        val hasGameplayHashtag = hashtags.any {
            it in setOf(
                "gameplay", "gameplaywalkthrough", "walkthrough", "playthrough", "letsplay",
                "speedrun", "bossfight", "nohit", "nocommentary", "gamestream", "ps5gameplay",
                "pcgameplay", "xboxgameplay", "longplay", "gaming", "gamer", "esports"
            )
        }

        val hasGameplayPhrase = combinedMetaText.hasPhrase(
            "gameplay walkthrough", "full walkthrough", "let's play", "lets play",
            "no commentary", "boss fight", "all bosses", "speedrun", "longplay", "playtest",
            "pc gameplay", "ps5 gameplay", "4k gameplay", "60fps gameplay", "ranked match",
            "multiplayer gameplay", "game test", "fps test", "graphics comparison", "full game",
            "walkthrough part", "playthrough part", "solo vs squad"
        ) || titleLower.contains("游戏实况") || titleLower.contains("通关") || titleLower.contains("无解说")

        val hasGameplayWord = combinedMetaText.hasWord(
            "gameplay", "walkthrough", "playthrough", "speedrun", "longplay", "playtest", "bossfight"
        )

        val isGamingTitle = combinedMetaText.hasWord(
            "minecraft", "gta", "gtav", "gta6", "fortnite", "roblox", "valorant", "apex", "zelda",
            "genshin", "pokemon", "dota", "overwatch", "cs2", "csgo", "pubg", "bgmi", "freefire",
            "bloodborne", "sekiro", "halo", "forza", "fifa", "pes", "tekken", "mortal kombat",
            "street fighter", "starfield", "skyrim", "fallout", "witcher", "doom", "assassin's creed",
            "spider-man", "helldivers", "palworld", "terraria", "stardew", "subnautica", "rust", "ark"
        ) || combinedMetaText.hasPhrase(
            "grand theft auto", "call of duty", "warzone", "elden ring", "dark souls",
            "cyberpunk 2077", "resident evil", "god of war", "ea sports fc", "league of legends",
            "counter-strike", "black myth wukong", "mobile legends", "red dead redemption",
            "baldur's gate", "ghost of tsushima", "final fantasy", "monster hunter", "silent hill",
            "devil may cry", "honkai star rail", "wuthering waves", "clash of clans", "brawl stars"
        ) || titleLower.contains("游戏")

        val isGamingChannel = uploaderLower.contains("gaming") || uploaderLower.contains("plays") ||
                uploaderLower.contains("theradbrad") || uploaderLower.contains("mkiceandfire") ||
                uploaderLower.contains("shirako") || uploaderLower.contains("jacksepticeye") ||
                uploaderLower.contains("markiplier") || uploaderLower.contains("pewdiepie") ||
                uploaderLower.contains("ign") || uploaderLower.contains("gamespot") ||
                uploaderLower.contains("gameranx") || uploaderLower.contains("techno gamerz") ||
                uploaderLower.contains("beastboyshub") || uploaderLower.contains("total gaming") ||
                uploaderLower.contains("carryislive") || uploaderLower.contains("mortal") ||
                uploaderLower.contains("scout") || uploaderLower.contains("shroud") ||
                uploaderLower.contains("ninja") || uploaderLower.contains("asmongold") ||
                uploaderLower.contains("penguinz0") || uploaderLower.contains("coryxkenshin")

        val isYouTubeGamingCategory = ytCategoryLower == "gaming"

        val isGameplay = !isTrailer && (
            hasGameplayHashtag || hasGameplayPhrase || hasGameplayWord ||
            isGamingTitle || isGamingChannel || isYouTubeGamingCategory
        )

        if (isGameplay) {
            val isExplicitGameplay = hasGameplayWord || hasGameplayPhrase ||
                    (isYouTubeGamingCategory && (isGamingTitle || video.durationSeconds >= 300 || titleLower.hasWord("part", "ep", "episode", "mission", "boss", "level", "live", "stream", "match", "ranked", "mod", "survival"))) ||
                    (isGamingTitle && !titleLower.hasWord("review", "news", "essay", "history", "explained")) ||
                    hashtags.any { it in setOf("gameplay", "walkthrough", "playthrough", "letsplay", "speedrun", "nocommentary") }

            if (isExplicitGameplay) {
                detected.add(TagInfo("gameplay", "Gameplay", "🕹️", 2))
            } else {
                detected.add(TagInfo("gaming", "Gaming", "🎮", 3))
            }

            if (combinedMetaText.hasWord("esports", "tournament", "championship", "vct", "worlds") || hashtags.contains("esports")) {
                detected.add(TagInfo("esports", "Esports", "🏆", 3))
            }
        }

        // ==========================================
        // 10. SONGS & MUSIC (High-Precision User Intent)
        // ==========================================
        val featRegex = Regex("""(?i)\b(ft\.?|feat\.?|featuring)\b""")
        val prodRegex = Regex("""(?i)\b(prod\.?|produced\s+by|prod\s+by)\b""")
        val hasFeat = featRegex.containsMatchIn(title) || featRegex.containsMatchIn(descriptionSnippet)
        val hasProd = prodRegex.containsMatchIn(title) || prodRegex.containsMatchIn(descriptionSnippet)
        val hasArtistDashTitle = title.contains(" - ") || title.contains(" – ") || title.contains(" — ")

        val hasSongHashtag = hashtags.any {
            it in setOf(
                "song", "songs", "newsong", "music", "musicvideo", "officialvideo",
                "officialmusicvideo", "officialaudio", "audio", "audiotrack", "lyrics",
                "lyricvideo", "soundtrack", "ost", "lofi", "lo-fi", "remix", "acoustic",
                "cover", "singing", "singer", "gana", "geet", "bhajan", "naat", "qawwali",
                "kpop", "hiphop", "rap", "rock", "edm", "beats", "trap", "phonk", "slowed"
            )
        }

        val hasMusicSuffix = combinedMetaText.hasPhrase(
            "official music video", "official video", "music video", "official audio",
            "audio track", "lyric video", "lyrics video", "official visualizer", "visualizer",
            "audio song", "video song", "new song", "full song", "title track", "full audio",
            "slowed + reverb", "slowed and reverb", "sped up", "nightcore", "bass boosted",
            "piano cover", "guitar cover", "live acoustic", "live concert", "live performance"
        ) || titleLower.contains("[mv]") || titleLower.contains("(mv)") ||
           titleLower.contains("[m/v]") || titleLower.contains("(m/v)") ||
           titleLower.contains("[audio]") || titleLower.contains("(audio)") ||
           titleLower.contains("[lyrics]") || titleLower.contains("(lyrics)") ||
           titleLower.contains("[official audio]") || titleLower.contains("[official video]") ||
           titleLower.contains("歌曲") || titleLower.contains("单曲")

        val hasMusicKeyword = combinedMetaText.hasWord(
            "song", "songs", "gana", "geet", "singing", "singer", "soundtrack",
            "ost", "album", "single", "lyrics", "remix", "acoustic", "unplugged",
            "lofi", "lo-fi", "synthwave", "phonk", "afrobeats", "afropop", "hip-hop",
            "rapper", "rnb", "kpop", "jpop", "reggae", "vocals", "mashup"
        ) || combinedMetaText.hasPhrase("hip hop", "chill beats", "live concert", "live session", "k-pop", "j-pop", "house music") ||
           titleLower.contains("音乐")

        val isMusicChannel = uploaderLower.endsWith(" - topic") || uploaderLower.contains("vevo") ||
                uploaderLower.hasWord("records", "music", "audio", "sound") ||
                uploaderLower.contains("t-series") || uploaderLower.contains("tseries") ||
                uploaderLower.contains("zee music") || uploaderLower.contains("sony music") ||
                uploaderLower.contains("speed records") || uploaderLower.contains("saregama") ||
                uploaderLower.contains("yrf") || uploaderLower.contains("spinnin") ||
                uploaderLower.contains("monstercat") || uploaderLower.contains("warner") ||
                uploaderLower.contains("atlantic") || uploaderLower.contains("interscope") ||
                uploaderLower.contains("hybe") || uploaderLower.contains("bighit") ||
                uploaderLower.contains("coke studio")

        val isKnownMusicArtist = titleLower.hasWord(
            "drake", "eminem", "kanye", "bts", "blackpink", "coldplay", "sza",
            "badshah", "diljit", "pritam", "anirudh", "adele", "marshmello"
        ) || titleLower.hasPhrase(
            "burna boy", "taylor swift", "the weeknd", "travis scott", "kendrick lamar",
            "billie eilish", "post malone", "dua lipa", "ed sheeran", "justin bieber",
            "arijit singh", "sidhu moose wala", "ar rahman", "shreya ghoshal", "karan aujla",
            "ap dhillon", "bruno mars", "alan walker"
        )

        val isSongStructural = hasArtistDashTitle && (
            hasFeat || hasProd || hasMusicSuffix || hasMusicKeyword || isMusicChannel || isKnownMusicArtist || ytCategoryLower == "music" ||
            (video.durationSeconds in 45..420 && !titleLower.hasWord("news", "review", "episode", "tutorial", "gameplay", "walkthrough", "analysis", "podcast", "trailer"))
        )

        val isMusicOrSong = !isTrailer && (
            ytCategoryLower == "music" || hasSongHashtag || hasMusicSuffix || hasMusicKeyword || isMusicChannel || isKnownMusicArtist || isSongStructural
        )

        if (isMusicOrSong) {
            val isExplicitSong = hasSongHashtag || hasMusicSuffix || titleLower.hasWord("song", "songs", "track", "single", "gana", "geet", "remix", "acoustic", "lofi") ||
                    hasFeat || hasProd || titleLower.contains("[mv]") || titleLower.contains("(mv)")

            if (isExplicitSong) {
                detected.add(TagInfo("song", "Song", "🎵", 2))
            } else {
                detected.add(TagInfo("music", "Music", "🎧", 3))
            }

            when {
                combinedMetaText.hasWord("lofi", "lo-fi") || combinedMetaText.hasPhrase("chill beats", "study beats") || hashtags.any { it in setOf("lofi", "lofitrack") } ->
                    detected.add(TagInfo("lofi", "Lo-Fi", "☕", 2))
                combinedMetaText.hasPhrase("hip hop", "hip-hop") || combinedMetaText.hasWord("rap", "trap", "freestyle", "drill") || hashtags.any { it in setOf("hiphop", "rap") } ->
                    detected.add(TagInfo("hip_hop", "Hip-Hop", "🎤", 2))
                combinedMetaText.hasWord("acoustic", "unplugged") || combinedMetaText.hasPhrase("piano cover", "guitar cover") || hashtags.contains("acoustic") ->
                    detected.add(TagInfo("acoustic", "Acoustic", "🎻", 2))
                combinedMetaText.hasWord("soundtrack", "ost", "score") || hashtags.any { it in setOf("soundtrack", "ost") } ->
                    detected.add(TagInfo("soundtrack", "Soundtrack", "🎼", 2))
                combinedMetaText.hasWord("edm", "techno", "phonk", "electronic") || combinedMetaText.hasPhrase("house music") || hashtags.any { it in setOf("edm", "phonk") } ->
                    detected.add(TagInfo("edm", "EDM & Beats", "⚡", 2))
                combinedMetaText.hasWord("rock", "metal", "punk", "grunge") || hashtags.contains("rock") ->
                    detected.add(TagInfo("rock", "Rock", "🎸", 2))
                combinedMetaText.hasWord("kpop", "bts", "blackpink", "twice", "newjeans") || combinedMetaText.hasPhrase("k-pop") || hashtags.contains("kpop") ->
                    detected.add(TagInfo("kpop", "K-Pop", "🌟", 2))
            }
        }

        // ==========================================
        // 11. MOVIES & CINEMA
        // ==========================================
        val hasMovieHashtag = hashtags.any {
            it in setOf(
                "movie", "movies", "fullmovie", "cinema", "film", "films", "shortfilm",
                "featurefilm", "fullfilm", "hindimovie", "telugumovie", "tamilmovie",
                "hollywoodmovie", "bollywoodmovie", "indiefilm"
            )
        }

        val hasMoviePhrase = combinedMetaText.hasPhrase(
            "full movie", "entire movie", "full length movie", "full film", "feature film",
            "motion picture", "short film", "independent film", "indie film",
            "complete movie", "dubbed movie", "hindi dubbed movie", "action movie", "horror movie", "sci-fi movie"
        ) || titleLower.contains("[full movie]") || titleLower.contains("(full movie)") ||
           titleLower.contains("[full hd movie]") || titleLower.contains("(full hd movie)") ||
           titleLower.contains("电影") || titleLower.contains("正片")

        val yearPattern = Regex("\\((19\\d{2}|20\\d{2})\\)")
        val hasYear = yearPattern.containsMatchIn(title)
        val isArchive = uploaderLower.contains("archive") || fullText.contains("internet archive")

        val hasMovieExclusions = isTrailer || isMusicOrSong || isSeries || isCompilation || isReaction ||
                titleLower.hasWord("review", "reaction", "scene", "clip", "breakdown", "recap", "ending", "explained", "web series", "series", "episode", "ep") ||
                titleLower.hasPhrase("behind the scenes", "blooper", "making of", "deleted scene", "top 10", "top 5", "special series")

        val isMovie = !hasMovieExclusions && (
            hasMoviePhrase ||
            (hasMovieHashtag && !titleLower.contains("series")) ||
            (isArchive && (titleLower.hasWord("movie", "film") || video.durationSeconds >= 2400)) ||
            (hasYear && (titleLower.hasWord("movie", "film", "cinema")) && (video.durationSeconds >= 1800 || video.durationSeconds <= 0L)) ||
            (ytCategoryLower.contains("film") && video.durationSeconds >= 3600)
        )

        if (isMovie) {
            if (combinedMetaText.hasPhrase("short film") || hashtags.contains("shortfilm")) {
                detected.add(TagInfo("short_film", "Short Film", "🎬", 2))
            } else {
                detected.add(TagInfo("movie", "Movie", "🍿", 2))
            }
        }

        // ==========================================
        // 12. FUNNY & COMEDY
        // ==========================================
        val isComedyChannel = uploaderLower.contains("comedy") || uploaderLower.contains("collegehumor") ||
                uploaderLower.contains("dropout") || uploaderLower.contains("key & peele") ||
                uploaderLower.contains("saturday night live") || uploaderLower.contains("snl") ||
                uploaderLower.contains("trevor noah") || uploaderLower.contains("dry bar") ||
                uploaderLower.contains("stand up") || uploaderLower.contains("smosh") ||
                uploaderLower.contains("nigahiga") || uploaderLower.contains("steven he") ||
                uploaderLower.contains("uncle roger") || uploaderLower.contains("calebcity") ||
                uploaderLower.contains("rdcworld") || uploaderLower.contains("longbeachgriffy") ||
                uploaderLower.contains("ryan george") || uploaderLower.contains("pitch meeting") ||
                uploaderLower.contains("honest trailers") || uploaderLower.contains("bb ki vines") ||
                uploaderLower.contains("ashish chanchlani") || uploaderLower.contains("harsh beniwal") ||
                uploaderLower.contains("zakir khan") || uploaderLower.contains("abhishek upmanyu") ||
                uploaderLower.contains("samay raina") || uploaderLower.contains("carryminati")

        val isComedy = !isTrailer && !isMusicOrSong && (
            isComedyChannel ||
            ytCategoryLower == "comedy" ||
            combinedMetaText.hasPhrase("stand up", "stand-up", "comedy sketch", "funny moments", "try not to laugh", "funny video", "comedy special", "skit") ||
            combinedMetaText.hasWord("comedy", "funny", "parody", "prank", "pranks", "roast", "meme", "memes", "hilarious", "bloopers", "fails", "humor", "humour", "satire", "spoof", "sketch", "comedian") ||
            titleLower.contains("搞笑") || titleLower.contains("幽默") || titleLower.contains("段子") || titleLower.contains("恶搞") || titleLower.contains("喜剧") ||
            hashtags.any { it in setOf("comedy", "standup", "funny", "meme", "memes", "prank", "humor", "skit") }
        )
        if (isComedy) {
            detected.add(TagInfo("funny", "Funny", "😂", 2))
        }

        // ==========================================
        // 13. DOCUMENTARY & KNOWLEDGE
        // ==========================================
        val isDocChannel = uploaderLower.contains("national geographic") || uploaderLower.contains("discovery") ||
                uploaderLower.contains("bbc earth") || uploaderLower.contains("lemmino") ||
                uploaderLower.contains("kurzgesagt") || uploaderLower.contains("veritasium") ||
                uploaderLower.contains("reallifelore") || uploaderLower.contains("wendover") ||
                uploaderLower.contains("fern") || uploaderLower.contains("frontline") ||
                uploaderLower.contains("dw documentary") || uploaderLower.contains("free documentary")

        val isDoc = !isTrailer && !isMusicOrSong && (
            isDocChannel ||
            combinedMetaText.hasWord("documentary", "docuseries", "investigation", "biography", "mini-documentary") ||
            combinedMetaText.hasPhrase("untold story", "the story of", "history of", "rise and fall", "the reality of", "true story") ||
            titleLower.contains("纪录片") || titleLower.contains("纪实") ||
            hashtags.any { it in setOf("documentary", "docuseries", "history", "biography") }
        )
        if (isDoc) {
            detected.add(TagInfo("documentary", "Documentary", "📽️", 2))
        }

        // ==========================================
        // 14. TUTORIALS, EDUCATION & HOW-TO
        // ==========================================
        val isTutorial = !isTrailer && !isMusicOrSong && (
            ytCategoryLower.contains("howto") ||
            combinedMetaText.hasPhrase("how to", "step by step", "beginner's guide", "beginners guide", "crash course", "tips & tricks", "tips and tricks", "complete guide", "for beginners", "full course") ||
            combinedMetaText.hasWord("tutorial", "guide", "masterclass", "walkthrough", "course") && !isGameplay ||
            titleLower.contains("教程") || titleLower.contains("教学") || titleLower.contains("指南") ||
            hashtags.any { it in setOf("tutorial", "howto", "guide", "learn", "stepbystep") }
        )
        if (isTutorial) {
            detected.add(TagInfo("tutorial", "Tutorial", "💡", 3))
        }

        val isEducation = !isTrailer && !isMusicOrSong && (
            ytCategoryLower == "education" ||
            combinedMetaText.hasWord("lecture", "lesson", "explained", "educational", "science", "physics", "mathematics", "astronomy", "biology", "psychology", "philosophy", "economics") ||
            hashtags.any { it in setOf("education", "educational", "science", "learning") }
        )
        if (isEducation) {
            detected.add(TagInfo("education", "Education", "🎓", 3))
        }

        // ==========================================
        // 15. REVIEWS & UNBOXING
        // ==========================================
        val isUnboxing = combinedMetaText.hasWord("unboxing") || titleLower.contains("开箱") || hashtags.contains("unboxing")
        val isReview = !isTrailer && (
            combinedMetaText.hasPhrase("before you buy", "hands on", "hands-on", "is it worth it", "worth buying", "in-depth review", "honest review", "movie review", "game review", "tech review", "long term review") ||
            titleLower.hasWord("review", "reviewed", "unboxing") ||
            titleLower.contains("测评") || titleLower.contains("评测") ||
            hashtags.any { it in setOf("review", "unboxing", "handson") }
        )
        if (isUnboxing) {
            detected.add(TagInfo("unboxing", "Unboxing", "📦", 3))
        }
        if (isReview) {
            detected.add(TagInfo("review", "Review", "⭐", 3))
        }

        // ==========================================
        // 16. PODCASTS & INTERVIEWS
        // ==========================================
        val isPodcast = !isTrailer && !isMusicOrSong && (
            combinedMetaText.hasWord("podcast", "interview", "podcasts") ||
            combinedMetaText.hasPhrase("talk show", "full interview", "in conversation with", "joe rogan", "lex fridman", "diary of a ceo", "trash taste") ||
            uploaderLower.contains("podcast") || uploaderLower.contains("clips") && combinedMetaText.hasWord("interview", "guest", "host") ||
            titleLower.contains("播客") || titleLower.contains("访谈") ||
            hashtags.any { it in setOf("podcast", "interview", "talkshow") }
        )
        if (isPodcast) {
            detected.add(TagInfo("podcast", "Podcast", "🎙️", 3))
        }

        // ==========================================
        // 17. SPORTS & FITNESS
        // ==========================================
        val isSports = !isTrailer && !isMusicOrSong && (
            ytCategoryLower == "sports" ||
            combinedMetaText.hasPhrase("match highlights", "full match", "full body workout", "home workout", "champions league", "premier league", "world cup") ||
            combinedMetaText.hasWord("cricket", "football", "soccer", "nba", "ufc", "mma", "wwe", "f1", "formula1", "tennis", "knockout", "workout", "fitness", "gym", "calisthenics") ||
            titleLower.contains("体育") || titleLower.contains("运动") || titleLower.contains("健身") ||
            hashtags.any { it in setOf("sports", "cricket", "football", "soccer", "nba", "ufc", "fitness", "workout") }
        )
        if (isSports) {
            detected.add(TagInfo("sports", "Sports", "⚽", 3))
        }

        // ==========================================
        // 18. COOKING & FOOD
        // ==========================================
        val isFood = !isTrailer && !isMusicOrSong && (
            combinedMetaText.hasPhrase("how to cook", "street food", "easy recipe", "food review") ||
            combinedMetaText.hasWord("recipe", "cooking", "baking", "chef", "foodie", "mukbang") ||
            titleLower.contains("美食") || titleLower.contains("做菜") || titleLower.contains("料理") ||
            hashtags.any { it in setOf("recipe", "cooking", "streetfood", "foodie", "food") }
        )
        if (isFood) {
            detected.add(TagInfo("food", "Food & Cooking", "🍳", 4))
        }

        // ==========================================
        // 19. VLOG & LIFESTYLE
        // ==========================================
        val isVlog = !isTrailer && !isMusicOrSong && (
            combinedMetaText.hasWord("vlog", "vlogs", "vlogging") ||
            combinedMetaText.hasPhrase("day in the life", "travel vlog", "daily vlog", "my morning routine", "room tour", "house tour") ||
            hashtags.any { it in setOf("vlog", "vlogs", "travelvlog", "dailyvlog", "lifestyle") }
        )
        if (isVlog) {
            detected.add(TagInfo("vlog", "Vlog", "📹", 4))
        }

        // ==========================================
        // 20. SHORTS
        // ==========================================
        if (titleLower.contains("#shorts") || titleLower.hasWord("shorts", "tiktok", "reels") || hashtags.contains("shorts") || (video.durationSeconds in 1..62 && detected.isEmpty())) {
            detected.add(TagInfo("shorts", "Shorts", "⚡", 4))
        }

        // Incorporate explicit video tags & custom user tags mapped to rich semantic categories
        for (explicitTag in video.tags) {
            val cleanExp = explicitTag.replace("#", "").trim().lowercase(Locale.ROOT)
            if (cleanExp.length >= 2) {
                val mapped = mapExplicitTagToCategory(cleanExp)
                if (mapped != null) {
                    detected.add(mapped)
                }
            }
        }

        // ==========================================
        // 21. INTELLIGENT MULTI-SOURCE DOMAIN INFERENCE
        // ==========================================
        when {
            providerLower.contains("tencent") || providerLower.contains("qq") || providerLower.contains("vqq") -> {
                when {
                    titleLower.contains("漫") || titleLower.contains("动画") || titleLower.contains("donghua") -> {
                        detected.add(TagInfo("donghua", "Donghua", "🎌", 1))
                    }
                    titleLower.contains("电影") || video.durationSeconds >= 4500 -> {
                        detected.add(TagInfo("movie", "Chinese Cinema", "🍿", 1))
                    }
                    else -> {
                        detected.add(TagInfo("cdrama", "C-Drama", "📺", 1))
                    }
                }
            }
            providerLower.contains("bilibili") -> {
                when {
                    titleLower.contains("番剧") || titleLower.contains("anime") || titleLower.contains("动画") -> {
                        detected.add(TagInfo("anime", "Anime & Donghua", "🎌", 1))
                    }
                    titleLower.contains("游戏") || titleLower.contains("game") -> {
                        detected.add(TagInfo("gaming", "Gaming", "🎮", 1))
                    }
                    titleLower.contains("音乐") || titleLower.contains("music") || titleLower.contains("mv") -> {
                        detected.add(TagInfo("music", "Music", "🎵", 1))
                    }
                    else -> {
                        detected.add(TagInfo("anime", "Anime & Danmaku", "🎌", 2))
                    }
                }
            }
            providerLower in setOf("animepahe", "gogoanime", "hianime", "aniwatch", "hanime1") -> {
                detected.add(TagInfo("anime", "Anime", "🎌", 1))
                if (titleLower.hasWord("movie") || video.durationSeconds >= 4200) {
                    detected.add(TagInfo("movie", "Anime Movie", "🍿", 2))
                } else {
                    detected.add(TagInfo("series", "Anime Series", "📺", 2))
                }
            }
            providerLower in setOf("vidsrc", "tmdb", "tmdb_embed", "decryptor", "torrentio", "1337x", "yts", "torrentgalaxy") || providerLower.startsWith("vega_") -> {
                if (titleLower.hasWord("s0", "s1", "s2", "s3", "s4", "s5", "episode", "season", "ep") || titleLower.contains("series")) {
                    detected.add(TagInfo("series", "TV Series", "📺", 1))
                } else {
                    detected.add(TagInfo("movie", "Movie", "🍿", 1))
                }
            }
            providerLower in setOf("twitch", "bigo") -> {
                detected.add(TagInfo("live_stream", "Live Stream", "🔴", 1))
                detected.add(TagInfo("gaming", "Gaming", "🎮", 2))
            }
            providerLower in setOf("archive", "archive_org") -> {
                if (video.durationSeconds >= 3000) {
                    detected.add(TagInfo("classic_cinema", "Classic Film", "📽️", 1))
                } else {
                    detected.add(TagInfo("documentary", "Archive & History", "🏛️", 2))
                }
            }
            isAdultProvider || providerLower in setOf("supjav", "123av", "javtiful", "sextb", "cam4", "cammodels", "noodlemagazine", "thisvid", "tnaflix", "eporner", "xnxx", "hellporno", "pornhub", "xvideos") -> {
                when {
                    providerLower in setOf("stripchat", "chaturbate", "cam4", "cammodels") -> {
                        detected.add(TagInfo("live_cams", "Live Cam", "📹", 1))
                        detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 2))
                    }
                    providerLower in setOf("supjav", "123av", "javtiful", "sextb") || com.example.metadata.JavIdParser.isJavCode(title) -> {
                        detected.add(TagInfo("jav", "JAV", "🎌", 1))
                        detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 2))
                    }
                    else -> {
                        detected.add(TagInfo("nsfw_adult", "Adult 18+", "🔞", 1))
                    }
                }
            }
        }

        return detected
    }

    private fun mapExplicitTagToCategory(tag: String): TagInfo? {
        val clean = tag.lowercase(Locale.ROOT).trim()
        return when {
            clean in setOf("trailer", "trailers", "officialtrailer", "teasertrailer", "teaser", "promo", "pv", "sneakpeek", "firstlook", "launchtrailer") -> TagInfo("trailer", "Trailer", "🎬", 1)
            clean in setOf("movietrailer", "movie_trailer", "filmtrailer") -> TagInfo("movie_trailer", "Movie Trailer", "🎬", 1)
            clean in setOf("gametrailer", "gameplaytrailer", "gameplay_trailer") -> TagInfo("gameplay_trailer", "Game Trailer", "🎮", 1)
            clean in setOf("animetrailer", "anime_trailer") -> TagInfo("anime_trailer", "Anime Trailer", "🎌", 1)
            clean in setOf("reaction", "reacts", "reacting", "react", "recap", "breakdown") -> TagInfo("reaction", "Reaction", "😲", 2)
            clean in setOf("series", "webseries", "tvseries", "tvshow", "episode", "season", "drama") -> TagInfo("series", "Series", "📺", 2)
            clean in setOf("kdrama", "k-drama") -> TagInfo("kdrama", "K-Drama", "🇰🇷", 2)
            clean in setOf("cdrama", "c-drama") -> TagInfo("cdrama", "C-Drama", "🇨🇳", 2)
            clean in setOf("gameplay", "walkthrough", "playthrough", "letsplay", "speedrun", "longplay") -> TagInfo("gameplay", "Gameplay", "🕹️", 2)
            clean in setOf("gaming", "game", "gamer", "videogames", "ps5", "xbox", "nintendo", "pcgaming") -> TagInfo("gaming", "Gaming", "🎮", 3)
            clean in setOf("esports") -> TagInfo("esports", "Esports", "🏆", 3)
            clean in setOf("movie", "movies", "film", "films", "cinema", "fullmovie", "shortfilm") -> TagInfo("movie", "Movie", "🍿", 2)
            clean in setOf("classic", "classic_cinema", "classic_film") -> TagInfo("classic_cinema", "Classic Film", "📽️", 3)
            clean in setOf("song", "songs", "gana", "geet", "newsong", "musicvideo", "track") -> TagInfo("song", "Song", "🎵", 2)
            clean in setOf("music", "soundtrack", "ost", "lofi", "remix", "acoustic", "lo-fi", "hiphop", "hip-hop", "rap", "pop", "rock", "edm", "kpop", "k-pop", "jpop") -> TagInfo("music", "Music", "🎧", 3)
            clean in setOf("tutorial", "howto", "guide", "stepbystep") -> TagInfo("tutorial", "Tutorial", "💡", 3)
            clean in setOf("education", "educational", "course", "lecture", "learning") -> TagInfo("education", "Education", "🎓", 3)
            clean in setOf("tech", "technology", "ai", "coding", "programming", "software", "gadgets", "smartphone") -> TagInfo("tech", "Tech & AI", "💻", 2)
            clean in setOf("review", "reviews", "handson") -> TagInfo("review", "Review", "⭐", 3)
            clean in setOf("unboxing") -> TagInfo("unboxing", "Unboxing", "📦", 3)
            clean in setOf("news", "breakingnews", "worldnews", "journalism", "geopolitics") -> TagInfo("news", "News", "📰", 2)
            clean in setOf("comedy", "funny", "humor", "humour", "standup", "stand-up", "prank", "meme", "memes", "skit", "parody", "hilarious") -> TagInfo("funny", "Funny", "😂", 2)
            clean in setOf("anime", "manga", "shonen", "otaku") -> TagInfo("anime", "Anime", "🎌", 2)
            clean in setOf("donghua") -> TagInfo("donghua", "Donghua", "🎌", 2)
            clean in setOf("animation", "animated", "cartoon", "cartoons", "cgi") -> TagInfo("animation", "Animation", "🎨", 3)
            clean in setOf("sports", "cricket", "football", "soccer", "nba", "ufc", "fitness", "workout", "f1", "wwe") -> TagInfo("sports", "Sports", "⚽", 3)
            clean in setOf("food", "cooking", "recipe", "streetfood", "foodie", "mukbang") -> TagInfo("food", "Food & Cooking", "🍳", 4)
            clean in setOf("documentary", "docuseries", "history", "investigation", "biography") -> TagInfo("documentary", "Documentary", "📽️", 2)
            clean in setOf("podcast", "interview", "talkshow") -> TagInfo("podcast", "Podcast", "🎙️", 3)
            clean in setOf("vlog", "vlogs", "travelvlog", "dailyvlog", "lifestyle") -> TagInfo("vlog", "Vlog", "📹", 4)
            clean in setOf("compilation", "top10", "bestof") -> TagInfo("compilation", "Top 10 & Best", "🏆", 3)
            clean in setOf("action") -> TagInfo("action", "Action", "💥", 4)
            clean in setOf("sci-fi", "scifi", "science fiction") -> TagInfo("scifi", "Sci-Fi", "🚀", 4)
            clean in setOf("horror", "spooky") -> TagInfo("horror", "Horror", "👻", 4)
            clean in setOf("thriller", "suspense", "mystery") -> TagInfo("thriller", "Thriller", "🔍", 4)
            clean in setOf("romance", "romantic") -> TagInfo("romance", "Romance", "💖", 4)
            clean in setOf("fantasy") -> TagInfo("fantasy", "Fantasy", "🧙", 4)
            clean in setOf("jav", "javtiful", "supjav") -> TagInfo("jav", "JAV", "🎌", 1)
            clean in setOf("stripchat", "chaturbate", "livecam", "webcam") -> TagInfo("live_cams", "Live Cam", "📹", 1)
            clean in setOf("hentai", "nsfw", "porn", "xxx", "erotic", "18+", "adult") -> TagInfo("nsfw_adult", "Adult 18+", "🔞", 1)
            clean in setOf("shorts", "tiktok", "reels") -> TagInfo("shorts", "Shorts", "⚡", 4)
            else -> null
        }
    }

    /**
     * Extracts clean, distinct keywords from a video for storage, search & recommendation matching.
     * Strictly uses validated semantic categories and clean named entities — never random title words.
     */
    fun extractSemanticKeywords(video: VideoItem): List<String> {
        val classification = classifyVideo(video)
        return classification.storedTags
    }

    /**
     * Helper to extract tags at playback/network resolution time from raw metadata.
     */
    fun extractTagsFromMetadata(
        title: String,
        description: String? = null,
        uploader: String? = null,
        explicitTags: List<String>? = null,
        providerId: String? = null,
        category: String? = null,
        durationSeconds: Long = -1L
    ): List<String> {
        val dummy = VideoItem(
            id = "meta",
            title = title,
            uploaderName = uploader ?: "",
            description = description,
            tags = explicitTags ?: emptyList(),
            category = category,
            durationSeconds = durationSeconds,
            providerId = providerId
        )
        return extractSemanticKeywords(dummy)
    }

    /**
     * Builds smart category chip items with counts for Watch Later or a playlist.
     */
    fun buildSmartTagChips(videos: List<VideoItem>): List<SmartTagChip> {
        val tagCountMap = mutableMapOf<String, Pair<TagInfo, Int>>()

        videos.forEach { video ->
            val tags = extractInternalCategoryTags(video)
            val seenForVideo = mutableSetOf<String>()
            tags.forEach { tagInfo ->
                val normKey = normalizeCategoryKey(tagInfo.category)
                if (normKey != "torrent" && normKey != "video" && normKey !in seenForVideo) {
                    seenForVideo.add(normKey)
                    val canonical = getCanonicalTagInfo(normKey) ?: tagInfo
                    val current = tagCountMap[normKey]
                    if (current == null) {
                        tagCountMap[normKey] = Pair(canonical, 1)
                    } else {
                        tagCountMap[normKey] = Pair(current.first, current.second + 1)
                    }
                    // Also count parent "trailer" if this is a specific trailer subtype
                    if (normKey in setOf("movie_trailer", "gameplay_trailer", "anime_trailer") && "trailer" !in seenForVideo) {
                        seenForVideo.add("trailer")
                        val trailerInfo = CANONICAL_TAG_DEFS.getValue("trailer")
                        val curTrailer = tagCountMap["trailer"]
                        if (curTrailer == null) {
                            tagCountMap["trailer"] = Pair(trailerInfo, 1)
                        } else {
                            tagCountMap["trailer"] = Pair(curTrailer.first, curTrailer.second + 1)
                        }
                    }
                }
            }
        }

        val result = mutableListOf<SmartTagChip>()
        result.add(SmartTagChip(key = "all", label = "All", emoji = "•", count = videos.size))

        val sortedTags = tagCountMap.values
            .sortedWith(
                compareBy<Pair<TagInfo, Int>> { it.first.category == "untagged" }
                    .thenByDescending { it.second }
                    .thenBy { it.first.priority }
            )

        for ((tagInfo, count) in sortedTags) {
            result.add(
                SmartTagChip(
                    key = tagInfo.category,
                    label = tagInfo.displayName,
                    emoji = tagInfo.emoji,
                    count = count
                )
            )
        }

        return result
    }

    /**
     * Matches a video against a smart tag filter key (handles synonyms like funny/comedy, trailer subtypes, etc.).
     */
    fun matchesTag(video: VideoItem, tagKey: String): Boolean {
        if (tagKey == "all" || tagKey.isBlank()) return true
        val normTarget = normalizeCategoryKey(tagKey)
        val tags = extractInternalCategoryTags(video)
        return tags.any { info ->
            val normCat = normalizeCategoryKey(info.category)
            normCat.equals(normTarget, ignoreCase = true) ||
                info.displayName.equals(tagKey, ignoreCase = true) ||
                (normTarget == "trailer" && normCat in setOf("trailer", "movie_trailer", "gameplay_trailer", "anime_trailer")) ||
                (normTarget == "gaming" && normCat in setOf("gaming", "gameplay", "esports")) ||
                (normTarget == "music" && normCat in setOf("music", "song", "lofi", "hip_hop", "acoustic", "soundtrack", "edm", "rock", "kpop"))
        } || video.tags.any { raw ->
            val clean = normalizeCategoryKey(raw.replace("#", "").trim())
            clean.equals(normTarget, ignoreCase = true)
        }
    }
}
