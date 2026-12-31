package app.oriel.ui.screens

import app.oriel.core.model.Video
import app.oriel.sources.ExternalStreams
import app.oriel.sources.HomeSourceMixer

/**
 * High-precision category + channel tag classifier for Watch Later & Playlists (scales cleanly to 5,000+ videos).
 * Uses strict word-boundary scoring and domain-specific terms so unrelated videos stop getting random tags.
 */
object VideoTagClassifier {

    private data class Rule(val tag: String, val strong: Regex, val weak: Regex? = null)

    private val RULES: List<Rule> = listOf(
        Rule(
            tag = "AI",
            strong = Regex("""\b(artificial intelligence|machine learning|deep learning|neural network|chatgpt|gpt-?[45o]|claude|gemini ai|openai|anthropic|deepmind|llm|llms|stable diffusion|midjourney|agentic|copilot|ai agent)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(ai|prompt engineering|transformer model|fine-?tun\w+|rag)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Tech",
            strong = Regex("""\b(smartphone|iphone|pixel \d|galaxy s\d|macbook|laptop review|graphics card|nvidia|rtx \d|geforce|ryzen|intel core|linux|ubuntu|android \d+|ios \d+|programming|coding tutorial|kotlin|python|javascript|typescript|react|rust lang|github|docker|cybersecurity|unboxing|teardown)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(tech|software|hardware|gpu|cpu|processor|motherboard|ssd|ram|apk|developer|coding|gadget|specs|benchmark)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Gaming",
            strong = Regex("""\b(gameplay|walkthrough|playthrough|let'?s play|boss fight|speedrun|esports|ps5|playstation|xbox|nintendo switch|steam deck|gta\s*[56v]|minecraft|fortnite|valorant|elden ring|cyberpunk 2077|call of duty|warzone|genshin|honkai|pubg|free fire|red dead|zelda|pokemon)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(gaming|gamer|multiplayer|singleplayer|no commentary|campaign|rank push|clutch)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Trailer",
            strong = Regex("""\b(official trailer|teaser trailer|final trailer|launch trailer|gameplay trailer|reveal trailer|first look|official teaser|sneak peek)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(trailer|teaser)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Movie",
            strong = Regex("""\b(full movie|hindi dubbed|dual audio|web[\s-]?dl|bluray|blu-?ray|hevc|x265|bollywood|hollywood|movie recap|movie explained|ending explained|short film|box office|season \d+ episode \d+)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(movie|film|cinema|documentary|web series)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Music",
            strong = Regex("""\b(official music video|official audio|lyric video|lyrics|full album|music video|lo-?fi beats?|lofi hip hop|ost|soundtrack|live concert|acoustic cover|piano cover|guitar cover|remix|vevo|feat\.|ft\.|prod\. by)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(song|songs|music|album|rap|hip[\s-]?hop|beat|singer|vocal|melody|ballad|playlist|jukebox|bass boosted)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Anime",
            strong = Regex("""\b(anime|manga|crunchyroll|naruto|one piece|bleach|jujutsu kaisen|attack on titan|demon slayer|dragon ball|solo leveling|my hero academia|chainsaw man|amv|english sub|english dub|episode \d+ sub)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(donghua|isekai|shonen|seinen|ova|op \d+|ed \d+)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Comedy",
            strong = Regex("""\b(stand[\s-]?up comedy|try not to laugh|comedy sketch|funny moments|parody|roast battle|taarak mehta|kapil sharma|prank video|instant karma|epic fails)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(funny|comedy|hilarious|meme|memes|prank|sitcom|blooper|bloopers|skit)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "News",
            strong = Regex("""\b(breaking news|live news|news update|press conference|world news|prime minister|president|parliament|election|geopolitics|stock market|inflation|gdp|supreme court|police report|investigation|latest news)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(headline|headlines|briefing|journalist|reporter|debate|summit|treaty|economy|crisis|war update)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Sports",
            strong = Regex("""\b(highlights|full match|formula 1|f1\b|champions league|premier league|ipl|world cup|t20|test match|odi|nba|nfl|ufc|wwe|olympics|wimbledon|grand prix|hat[\s-]?trick|penalty shootout|knockout|ko\b)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(cricket|football|soccer|basketball|tennis|boxing|mma|racing|motorsport|stadium|wicket|century|goal|ferrari|lamborghini|porsche|supercar|motogp)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Tutorial",
            strong = Regex("""\b(how to|step by step|full course|crash course|beginner'?s? guide|complete guide|tutorial for beginners|explained in \d+ minutes|deep dive|setup guide|fix error|diy project)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(tutorial|explained|course|lesson|masterclass|workshop|roadmap|lecture|tips and tricks)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Podcast",
            strong = Regex("""\b(full podcast|podcast episode|full interview|fireside chat|q&a session|audio book|audiobook|ep\.\s*\d+)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(podcast|interview|conversation|roundtable|monologue)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Food",
            strong = Regex("""\b(recipe|street food|mukbang|cooking tutorial|baking|restaurant review|food tour|easy dinner|meal prep|biryani|pasta recipe|ramen)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(cooking|chef|kitchen|cuisine|taste test|buffet|dessert|breakfast|lunch)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Travel",
            strong = Regex("""\b(travel vlog|solo travel|city tour|walking tour|4k walking|road trip|van life|backpacking|hotel tour|first class flight)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(vlog|travel|explore|itinerary|airport|flight review)\b""", RegexOption.IGNORE_CASE),
        ),
    )

    private val NOISE_TOKENS = Regex("""\b(official|video|hd|4k|1080p|720p|new|latest|202\d|best|top \d+|part \d+|full|live)\b""", RegexOption.IGNORE_CASE)

    /** Scores each category cleanly and returns at most 2 high-confidence categories + structural flags. */
    fun categoriesOf(video: Video): List<String> {
        val cleanedTitle = video.title.replace(NOISE_TOKENS, " ")
        val channel = video.channel?.name.orEmpty()
        val snippet = video.snippet.orEmpty().take(180)
        val combined = "$cleanedTitle $snippet"
        val tags = ArrayList<String>(4)
        if (video.isShort) tags += "Shorts"
        if (video.isLive) tags += "Live"
        if (ExternalStreams.isExternalId(video.id) || HomeSourceMixer.isMixedId(video.id)) tags += "Sources"

        val scored = ArrayList<Pair<String, Int>>(4)
        for (rule in RULES) {
            var score = 0
            if (rule.strong.containsMatchIn(cleanedTitle)) score += 4
            if (rule.strong.containsMatchIn(channel)) score += 3
            if (rule.strong.containsMatchIn(snippet)) score += 2
            rule.weak?.let { w ->
                val titleHits = w.findAll(cleanedTitle).count()
                if (titleHits >= 2) score += 3
                else if (titleHits == 1) score += 2
                if (w.containsMatchIn(channel)) score += 2
                if (w.containsMatchIn(combined) && score == 0) score += 1
            }
            if (score >= 2) scored += rule.tag to score
        }
        scored.sortByDescending { it.second }
        scored.take(2).forEach { (t, _) -> if (t !in tags) tags += t }
        return tags
    }

    /** Builds stable ordered filter chips: All, top categories (min 1 hit), then top channels (appearing 2+ times). */
    fun buildFilterTags(videos: List<Video>, maxCategories: Int = 10, maxChannels: Int = 8): List<String> {
        if (videos.isEmpty()) return emptyList()
        val categoryCounts = LinkedHashMap<String, Int>()
        val channelCounts = LinkedHashMap<String, Int>()
        videos.forEach { v ->
            categoriesOf(v).forEach { cat -> categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1 }
            v.channel?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { ch ->
                channelCounts[ch] = (channelCounts[ch] ?: 0) + 1
            }
        }
        val minChannelHits = if (videos.size >= 12) 2 else 1
        return buildList {
            add("All")
            addAll(categoryCounts.entries.sortedByDescending { it.value }.take(maxCategories).map { it.key })
            addAll(
                channelCounts.entries
                    .filter { it.value >= minChannelHits }
                    .sortedByDescending { it.value }
                    .take(maxChannels)
                    .map { it.key },
            )
        }.distinct()
    }

    fun matches(video: Video, tag: String, query: String = ""): Boolean {
        val tagOk = tag == "All" ||
            video.channel?.name?.equals(tag, ignoreCase = true) == true ||
            tag in categoriesOf(video)
        if (!tagOk) return false
        val q = query.trim()
        if (q.isEmpty()) return true
        val lower = q.lowercase()
        if (video.title.lowercase().contains(lower)) return true
        if (video.channel?.name?.lowercase()?.contains(lower) == true) return true
        return categoriesOf(video).any { it.lowercase().contains(lower) }
    }

    /** Pre-indexes videos once off the main thread for instant filtering/search across 5,000+ entries. */
    class Index(val videos: List<Video>) {
        val tagsById: Map<String, Set<String>> = HashMap<String, Set<String>>(videos.size).apply {
            videos.forEach { v -> put(v.id, categoriesOf(v).toHashSet()) }
        }
        val filterTags: List<String> = buildFilterTags(videos)

        fun filter(tag: String, query: String): List<Video> {
            val q = query.trim().lowercase()
            if (tag == "All" && q.isEmpty()) return videos
            return videos.filter { v ->
                val cats = tagsById[v.id].orEmpty()
                val tagOk = tag == "All" ||
                    v.channel?.name?.equals(tag, ignoreCase = true) == true ||
                    tag in cats
                if (!tagOk) return@filter false
                if (q.isEmpty()) return@filter true
                v.title.contains(q, ignoreCase = true) ||
                    v.channel?.name?.contains(q, ignoreCase = true) == true ||
                    cats.any { it.lowercase().contains(q) }
            }
        }
    }
}
