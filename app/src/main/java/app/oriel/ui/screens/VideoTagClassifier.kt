package app.oriel.ui.screens

import app.oriel.core.model.Video
import app.oriel.sources.ExternalStreams
import app.oriel.sources.HomeSourceMixer

/**
 * Smart category + channel tag classifier for Watch Later & Playlists,
 * inspired by Morphe patches' playlist tag filtering.
 */
object VideoTagClassifier {

    private val CATEGORY_RULES: List<Pair<String, Regex>> = listOf(
        "AI" to Regex("""\b(ai|llm|gpt|gemini|claude|openai|anthropic|deepmind|machine learning|neural|diffusion|agentic|transformer|muse spark)\b""", RegexOption.IGNORE_CASE),
        "Tech" to Regex("""\b(tech|android|ios|iphone|pixel|linux|windows|mac|laptop|gpu|cpu|nvidia|amd|intel|coding|programming|developer|software|app|review|unboxing|gadget|os|apk|github)\b""", RegexOption.IGNORE_CASE),
        "Gaming" to Regex("""\b(game|gaming|gameplay|walkthrough|playthrough|ps5|xbox|nintendo|switch|steam|gta|minecraft|fortnite|valorant|elden ring|boss fight|esports|mod)\b""", RegexOption.IGNORE_CASE),
        "Trailer" to Regex("""\b(trailer|teaser|first look|official look|sneak peek|promo|announcement)\b""", RegexOption.IGNORE_CASE),
        "Movie" to Regex("""\b(movie|full movie|film|cinema|web[\s-]?dl|bluray|hevc|season\s+\d+|episode\s+\d+|series|documentary|short film|hindi dubbed|dual audio)\b""", RegexOption.IGNORE_CASE),
        "Music" to Regex("""\b(music|song|audio|lyric|mv|official video|album|remix|lofi|lo-fi|ost|soundtrack|cover|rap|hip[\s-]?hop|beat|concert|live session|vevo)\b""", RegexOption.IGNORE_CASE),
        "Anime" to Regex("""\b(anime|manga|naruto|one piece|bleach|jujutsu|attack on titan|subbed|dubbed|crunchyroll|opening|ending)\b""", RegexOption.IGNORE_CASE),
        "Funny" to Regex("""\b(funny|comedy|meme|memes|prank|fail|fails|try not to laugh|hilarious|stand[\s-]?up|parody|roast|sketch)\b""", RegexOption.IGNORE_CASE),
        "News" to Regex("""\b(news|breaking|update|report|speech|politics|economy|election|world affairs|crisis|live news|interview|debate|analysis|collision|row)\b""", RegexOption.IGNORE_CASE),
        "Sports" to Regex("""\b(cricket|football|soccer|nba|f1|formula 1|ferrari|ufc|wwe|highlights|goal|match|tournament|olympics|tennis|racing|car|supercar)\b""", RegexOption.IGNORE_CASE),
        "Tutorial" to Regex("""\b(tutorial|how to|guide|explained|course|learn|lesson|tips|tricks|setup|fix|build|diy|step by step)\b""", RegexOption.IGNORE_CASE),
    )

    fun categoriesOf(video: Video): List<String> {
        val text = "${video.title} ${video.channel?.name.orEmpty()} ${video.snippet.orEmpty()}"
        val tags = ArrayList<String>(4)
        if (video.isShort) tags += "Shorts"
        if (video.isLive) tags += "Live"
        if (ExternalStreams.isExternalId(video.id) || HomeSourceMixer.isMixedId(video.id)) tags += "Sources"
        for ((tag, regex) in CATEGORY_RULES) {
            if (regex.containsMatchIn(text)) {
                tags += tag
                if (tags.size >= 4) break
            }
        }
        return tags
    }

    /** Returns ordered filter chips: All, top smart categories, then top channels. */
    fun buildFilterTags(videos: List<Video>, maxCategories: Int = 8, maxChannels: Int = 6): List<String> {
        if (videos.isEmpty()) return emptyList()
        val categoryCounts = LinkedHashMap<String, Int>()
        val channelCounts = LinkedHashMap<String, Int>()
        videos.forEach { v ->
            categoriesOf(v).forEach { cat -> categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1 }
            v.channel?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { ch ->
                channelCounts[ch] = (channelCounts[ch] ?: 0) + 1
            }
        }
        return buildList {
            add("All")
            addAll(categoryCounts.entries.sortedByDescending { it.value }.take(maxCategories).map { it.key })
            addAll(channelCounts.entries.sortedByDescending { it.value }.take(maxChannels).map { it.key })
        }.distinct()
    }

    fun matches(video: Video, tag: String): Boolean {
        if (tag == "All") return true
        if (video.channel?.name?.equals(tag, ignoreCase = true) == true) return true
        return tag in categoriesOf(video)
    }
}
