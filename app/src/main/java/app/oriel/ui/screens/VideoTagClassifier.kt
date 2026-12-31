package app.oriel.ui.screens

import app.oriel.core.model.Video
import app.oriel.sources.ExternalStreams
import app.oriel.sources.HomeSourceMixer

/**
 * High-precision hierarchical category + expandable sub-tag + channel classifier for Watch Later & Playlists
 * (scales cleanly to 5,000+ videos).
 * Strict word-boundary scoring with negative guards eliminates random false positives (e.g. phone unboxings
 * and hardware news no longer leak into "Trailer"), and parent tags expand into fine-grained sub-tags.
 */
object VideoTagClassifier {

    private data class Rule(
        val tag: String,
        val strong: Regex,
        val weak: Regex? = null,
        val exclude: Regex? = null,
    )

    private data class SubRule(val name: String, val pattern: Regex)

    private val RULES: List<Rule> = listOf(
        Rule(
            tag = "Trailer",
            strong = Regex(
                """\b(official\s+(?:game\s+|movie\s+|gameplay\s+|launch\s+|reveal\s+|announcement\s+|final\s+|theatrical\s+)?trailer|official\s+teaser|teaser\s+trailer|launch\s+trailer|gameplay\s+trailer|reveal\s+trailer|announcement\s+trailer|trailer\s+hindi\s+dubbed|trailer\s+react(?:s|ion)?)\b""",
                RegexOption.IGNORE_CASE,
            ),
            weak = Regex("""\b(trailer|teaser)\b""", RegexOption.IGNORE_CASE),
            exclude = Regex("""\b(unboxing|wrx\d+|motherboard|gpu|cpu|one\s+ui\s+\d|iphone\s+\d|galaxy\s+s\d|iqoo\s+\d|realme\s+\d|redmi\s+\d|responded to my letter|camera\s+test|benchmark)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Tech",
            strong = Regex(
                """\b(smartphone|iphone\s*\d*|pixel\s*\d|galaxy\s*s\d|one\s+ui|iqoo\s*\d|realme\s*\d|xiaomi\s*\d|motorola\s+\w+|snapdragon|macbook|laptop\s+review|graphics\s+card|nvidia|rtx\s*\d|geforce|ryzen|intel\s+core|motherboard|wrx\d+|linux|ubuntu|android\s*\d+|ios\s*\d+|programming|coding\s+tutorial|kotlin|python|javascript|typescript|react|rust\s+lang|github|docker|cybersecurity|unboxing|teardown|first\s+look|india\s+launch)\b""",
                RegexOption.IGNORE_CASE,
            ),
            weak = Regex("""\b(tech|software|hardware|gpu|cpu|processor|ssd|ram|apk|developer|coding|gadget|specs|benchmark|camera)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "AI",
            strong = Regex("""\b(artificial intelligence|machine learning|deep learning|neural network|chatgpt|gpt-?[45o]|claude|gemini\s+ai|openai|anthropic|deepmind|llm|llms|stable diffusion|midjourney|agentic|copilot|ai agent)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(prompt engineering|transformer model|fine-?tun\w+)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Gaming",
            strong = Regex("""\b(gameplay|walkthrough|playthrough|let'?s play|boss fight|speedrun|esports|ps5|playstation|xbox|nintendo switch|steam deck|gta\s*[56v]|gtavi|minecraft|fortnite|valorant|elden ring|cyberpunk 2077|call of duty|warzone|genshin|honkai|pubg|free fire|red dead|zelda|pokemon|resident evil|space marine|warhammer|dawnwalker|tempest rising|game\s+awards)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(gaming|gamer|multiplayer|singleplayer|no commentary|campaign|rank push|clutch|console|mod\s+for\s+pc)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Movie",
            strong = Regex("""\b(full movie|hindi dubbed|dual audio|web[\s-]?dl|bluray|blu-?ray|hevc|x265|bollywood|hollywood|movie recap|movie explained|ending explained|short film|box office|ramayana|cinema|vfx\s+breakdown)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(movie|film|documentary|web series|theatre|theaters)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Music",
            strong = Regex("""\b(official music video|official audio|lyric video|lyrics|full album|music video|lo-?fi beats?|lofi hip hop|ost|soundtrack|live concert|acoustic cover|piano cover|guitar cover|remix|vevo|feat\.|ft\.|prod\. by)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(song|songs|music|album|rap|hip[\s-]?hop|beat|singer|vocal|melody|ballad|playlist|jukebox|bass boosted)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Anime",
            strong = Regex("""\b(anime|manga|crunchyroll|naruto|one piece|bleach|jujutsu kaisen|attack on titan|demon slayer|dragon ball|solo leveling|my hero academia|chainsaw man|ghost of tsushima legends|amv|english sub|english dub)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(donghua|isekai|shonen|seinen|ova)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Comedy",
            strong = Regex("""\b(stand[\s-]?up comedy|try not to laugh|comedy sketch|funny moments|parody|roast battle|taarak mehta|tarak mehta|kapil sharma|prank video|instant karma|epic fails)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(funny|comedy|hilarious|meme|memes|prank|sitcom|blooper|skit)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "News",
            strong = Regex("""\b(breaking news|live news|news update|press conference|world news|prime minister|president|parliament|election|geopolitics|stock market|inflation|gdp|supreme court|police report|latest news|tariff|tariffs|surrender|sanction)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(headline|headlines|briefing|journalist|reporter|debate|summit|treaty|economy|crisis|war update|newsroom|न्यूज़)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            tag = "Sports",
            strong = Regex("""\b(highlights|full match|formula 1|\bf1\b|champions league|premier league|ipl|world cup|t20|test match|odi|nba|nfl|ufc|wwe|olympics|wimbledon|grand prix|hat[\s-]?trick|penalty shootout|knockout|\bko\b)\b""", RegexOption.IGNORE_CASE),
            weak = Regex("""\b(cricket|football|soccer|basketball|tennis|boxing|mma|racing|motorsport|stadium|wicket|century|goal|squad|ferrari|motogp)\b""", RegexOption.IGNORE_CASE),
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
            weak = Regex("""\b(vlog|travel|itinerary|airport|flight review)\b""", RegexOption.IGNORE_CASE),
        ),
    )

    private val SUBTAGS: Map<String, List<SubRule>> = mapOf(
        "Trailer" to listOf(
            SubRule("Gameplay Trailer", Regex("""\b(gameplay\s+trailer|console\s+gameplay|in-?game\s+trailer|pc\s+gameplay\s+trailer)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Game Trailer", Regex("""\b(game\s+awards|ign|gametrailers|ps5|xbox|nintendo|gta\s*[56v]|gtavi|resident\s+evil|warhammer|dawnwalker|tempest\s+rising|rogue\s+carrier|announcement\s+trailer|launch\s+trailer|reveal\s+trailer|update\s+trailer|mod)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Movie Trailer", Regex("""\b(ramayana|movie|film|theatrical|in\s+theaters|hindi\s+dubbed|neon|a24|marvel|dc|disney|sony\s+pictures|warner|bollywood|hollywood|king|maatrubhumi|hope)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Official Teaser", Regex("""\b(teaser|sneak\s+peek)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Reaction", Regex("""\b(reacts|reacting|reaction|shoked|shocked|breakdown|न्यूज़|vfx)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Tech Teaser", Regex("""\b(ces\s+202\d|asus|samsung|apple|google|laptop|phone|duo)\b""", RegexOption.IGNORE_CASE)),
        ),
        "Gaming" to listOf(
            SubRule("Gameplay", Regex("""\b(gameplay|walkthrough|playthrough|let'?s play|no commentary|boss fight)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Game Trailer", Regex("""\b(trailer|teaser|announcement|reveal|launch)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Mods", Regex("""\b(mod|mods|modded|superpowers)\b""", RegexOption.IGNORE_CASE)),
            SubRule("GTA", Regex("""\b(gta\s*[56v]|gtavi)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Esports", Regex("""\b(esports|tournament|championship|lec|worlds|rank|clutch)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Review", Regex("""\b(review|worth it|analysis|comparison)\b""", RegexOption.IGNORE_CASE)),
        ),
        "Tech" to listOf(
            SubRule("Phones", Regex("""\b(iphone|pixel|galaxy|xiaomi|iqoo|realme|redmi|motorola|oneplus|smartphone|camera|snapdragon)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Unboxing", Regex("""\b(unboxing|hands[\s-]?on)\b""", RegexOption.IGNORE_CASE)),
            SubRule("First Look", Regex("""\b(first\s+look|preview|leak|leaked)\b""", RegexOption.IGNORE_CASE)),
            SubRule("PC / Hardware", Regex("""\b(gpu|cpu|motherboard|wrx\d+|ryzen|intel|nvidia|rtx|laptop|asus|gigabyte|ssd|ram|pc\s+build)\b""", RegexOption.IGNORE_CASE)),
            SubRule("OS / Software", Regex("""\b(one\s+ui|android|ios|linux|ubuntu|windows|software|app|update)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Launch", Regex("""\b(launch|ces\s+202\d|keynote|event|release)\b""", RegexOption.IGNORE_CASE)),
        ),
        "Movie" to listOf(
            SubRule("Movie Trailer", Regex("""\b(trailer|teaser)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Reaction", Regex("""\b(reacts|reacting|reaction|shoked|shocked)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Breakdown / VFX", Regex("""\b(vfx|breakdown|explained|ending|concept|review|budget)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Full Movie", Regex("""\b(full\s+movie|hindi\s+dubbed|bluray|web[\s-]?dl|dual\s+audio)\b""", RegexOption.IGNORE_CASE)),
        ),
        "News" to listOf(
            SubRule("Geopolitics", Regex("""\b(usa|trump|china|cuba|russia|iran|ukraine|israel|tariff|war|surrender|sanction|studyiq|adda247)\b""", RegexOption.IGNORE_CASE)),
            SubRule("India", Regex("""\b(india|indian|bjp|congress|parliament|modi|delhi|mumbai|pak\s+media|pakistani)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Economy", Regex("""\b(economy|stock|market|inflation|gdp|budget|tariff|tax)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Tech News", Regex("""\b(ai|apple|google|nvidia|launch|chip|cyber)\b""", RegexOption.IGNORE_CASE)),
        ),
        "Sports" to listOf(
            SubRule("Cricket", Regex("""\b(cricket|ipl|odi|t20|test\s+match|squad|ind\s+vs|zim|pak|aus|eng|wicket|century)\b""", RegexOption.IGNORE_CASE)),
            SubRule("F1 / Racing", Regex("""\b(formula\s*1|\bf1\b|grand\s+prix|ferrari|motogp|racing)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Football", Regex("""\b(football|soccer|champions\s+league|premier\s+league|goal|fifa)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Highlights", Regex("""\b(highlights|full\s+match|recap)\b""", RegexOption.IGNORE_CASE)),
        ),
        "Music" to listOf(
            SubRule("Songs", Regex("""\b(song|official\s+music\s+video|lyric|lyrics|audio)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Soundtrack / OST", Regex("""\b(ost|soundtrack|score|theme|zimmer)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Remix / Cover", Regex("""\b(remix|cover|acoustic|lofi|lo-?fi|mashup)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Live", Regex("""\b(live|concert|session|performance)\b""", RegexOption.IGNORE_CASE)),
        ),
        "AI" to listOf(
            SubRule("LLMs", Regex("""\b(chatgpt|gpt|claude|gemini|llm|openai|anthropic)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Agents & Coding", Regex("""\b(agent|agentic|copilot|coding|code|claude\s+code)\b""", RegexOption.IGNORE_CASE)),
            SubRule("Image / Video", Regex("""\b(midjourney|diffusion|sora|veo|video\s+gen)\b""", RegexOption.IGNORE_CASE)),
        ),
    )

    private val NOISE_TOKENS = Regex("""\b(official|video|hd|4k|1080p|720p|new|latest|202\d|best|top \d+|part \d+|full|live)\b""", RegexOption.IGNORE_CASE)

    /** Scores each parent category strictly and returns high-confidence categories + structural flags. */
    fun categoriesOf(video: Video): List<String> {
        val rawTitle = video.title
        val cleanedTitle = rawTitle.replace(NOISE_TOKENS, " ")
        val channel = video.channel?.name.orEmpty()
        val snippet = video.snippet.orEmpty().take(180)
        val fullText = "$rawTitle $channel $snippet"
        val tags = ArrayList<String>(4)
        if (video.isShort) tags += "Shorts"
        if (video.isLive) tags += "Live"
        if (ExternalStreams.isExternalId(video.id) || HomeSourceMixer.isMixedId(video.id)) tags += "Sources"

        val scored = ArrayList<Pair<String, Int>>(4)
        for (rule in RULES) {
            // Check negative guard against rawTitle + channel so e.g. hardware unboxing never matches "Trailer".
            if (rule.exclude != null && rule.exclude.containsMatchIn("$rawTitle $channel")) continue
            var score = 0
            if (rule.strong.containsMatchIn(rawTitle)) score += 5
            if (rule.strong.containsMatchIn(channel)) score += 4
            if (rule.strong.containsMatchIn(snippet)) score += 2
            rule.weak?.let { w ->
                val titleHits = w.findAll(cleanedTitle).count()
                if (titleHits >= 2) score += 4
                else if (titleHits == 1) score += 3
                if (w.containsMatchIn(channel)) score += 2
                if (score == 0 && w.containsMatchIn(fullText)) score += 1
            }
            // Require higher confidence for Trailer so stray mentions don't pollute it.
            val threshold = if (rule.tag == "Trailer") 3 else 2
            if (score >= threshold) scored += rule.tag to score
        }
        scored.sortByDescending { it.second }
        scored.take(2).forEach { (t, _) -> if (t !in tags) tags += t }
        return tags
    }

    /** Returns matching expandable sub-tags for a video under a given parent category. */
    fun subTagsOf(video: Video, parentTag: String): Set<String> {
        val rules = SUBTAGS[parentTag] ?: return emptySet()
        val text = "${video.title} ${video.channel?.name.orEmpty()} ${video.snippet.orEmpty().take(180)}"
        val matched = HashSet<String>(3)
        for (r in rules) {
            if (r.pattern.containsMatchIn(text)) matched += r.name
        }
        return matched
    }

    /** Builds stable ordered filter chips: All, top categories, then top channels (appearing 2+ times). */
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

    /** Pre-indexes videos once off the main thread for instant filtering, expandable sub-tags & search across 5,000+ entries. */
    class Index(val videos: List<Video>) {
        val tagsById: Map<String, Set<String>> = HashMap<String, Set<String>>(videos.size).apply {
            videos.forEach { v -> put(v.id, categoriesOf(v).toHashSet()) }
        }
        val filterTags: List<String> = buildFilterTags(videos)
        private val subTagCache = HashMap<String, List<String>>()

        /** Sub-tags that actually exist among the videos belonging to [parentTag] (always starts with "All"). */
        fun subTagsFor(parentTag: String): List<String> {
            if (parentTag == "All" || !SUBTAGS.containsKey(parentTag)) return emptyList()
            return subTagCache.getOrPut(parentTag) {
                val counts = LinkedHashMap<String, Int>()
                videos.forEach { v ->
                    if (parentTag in tagsById[v.id].orEmpty()) {
                        subTagsOf(v, parentTag).forEach { st -> counts[st] = (counts[st] ?: 0) + 1 }
                    }
                }
                if (counts.isEmpty()) emptyList()
                else listOf("All") + counts.entries.sortedByDescending { it.value }.map { it.key }
            }
        }

        fun filter(tag: String, query: String, subTag: String = "All"): List<Video> {
            val q = query.trim().lowercase()
            if (tag == "All" && q.isEmpty()) return videos
            return videos.filter { v ->
                val cats = tagsById[v.id].orEmpty()
                val tagOk = tag == "All" ||
                    v.channel?.name?.equals(tag, ignoreCase = true) == true ||
                    tag in cats
                if (!tagOk) return@filter false
                if (subTag != "All" && SUBTAGS.containsKey(tag)) {
                    if (subTag !in subTagsOf(v, tag)) return@filter false
                }
                if (q.isEmpty()) return@filter true
                v.title.contains(q, ignoreCase = true) ||
                    v.channel?.name?.contains(q, ignoreCase = true) == true ||
                    cats.any { it.lowercase().contains(q) } ||
                    (SUBTAGS.containsKey(tag) && subTagsOf(v, tag).any { it.lowercase().contains(q) })
            }
        }
    }
}
