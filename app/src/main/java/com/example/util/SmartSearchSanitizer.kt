package com.example.util

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.min

object SmartSearchSanitizer {

    private const val TAG = "SmartSearchSanitizer"

    data class CleanQueryResult(
        val originalQuery: String,
        val cleanQuery: String,
        val wasCleaned: Boolean,
        val didYouMean: String? = null,
        val noiseDescription: String? = null
    )

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .build()
    }

    // Comprehensive dictionary of popular movie, TV show, anime, music, and media titles for fuzzy matching
    private val POPULAR_TITLES = listOf(
        // Sci-Fi, Action & Blockbusters
        "Interstellar", "Inception", "Oppenheimer", "The Dark Knight", "The Dark Knight Rises", "Batman Begins",
        "Dune", "Dune Part Two", "Tenet", "The Matrix", "The Matrix Reloaded", "Avatar", "Avatar The Way of Water",
        "Gladiator", "Gladiator 2", "Titanic", "Fight Club", "Pulp Fiction", "Forrest Gump", "The Godfather",
        "Shawshank Redemption", "Blade Runner 2049", "Blade Runner", "Jurassic Park", "Jurassic World",
        "Ready Player One", "Spiderman", "Spider-Man", "Spider-Man Into the Spider-Verse",
        "Spider-Man Across the Spider-Verse", "Spider-Man No Way Home", "Spider-Man Far From Home", "Spider-Man Homecoming",
        "Avengers", "Avengers Endgame", "Avengers Infinity War", "Avengers Age of Ultron", "Iron Man", "Captain America",
        "Thor Ragnarok", "Thor Love and Thunder", "Guardians of the Galaxy", "Doctor Strange", "Doctor Strange in the Multiverse of Madness",
        "Deadpool", "Deadpool 2", "Deadpool & Wolverine", "Black Panther", "The Batman", "Joker", "Joker Folie a Deux",
        "John Wick", "John Wick Chapter 4", "Mission Impossible", "Mission Impossible Dead Reckoning", "Top Gun Maverick",
        "Mad Max Fury Road", "Furiosa A Mad Max Saga", "Everything Everywhere All at Once", "Alien Romulus",
        "Kingdom of the Planet of the Apes", "Planet of the Apes", "Transformers", "Godzilla x Kong", "Godzilla Minus One",
        "Star Wars", "Star Wars The Force Awakens", "Star Wars The Empire Strikes Back", "Star Wars Return of the Jedi",
        "Harry Potter", "Harry Potter and the Sorcerer's Stone", "Lord of the Rings", "The Hobbit",
        "Fast and Furious", "Fast X", "Oppenheimer", "Barbie", "Civil War", "Twisters", "Dune",

        // TV Series & Dramas
        "Outer Banks", "Stranger Things", "Breaking Bad", "Better Call Saul", "Game of Thrones",
        "House of the Dragon", "The Boys", "Squid Game", "Money Heist", "Wednesday", "Loki",
        "The Mandalorian", "The Witcher", "Peaky Blinders", "Sherlock", "Succession", "The Office",
        "Friends", "How I Met Your Mother", "The Big Bang Theory", "Dark", "Mindhunter",
        "Narcos", "Ozark", "The Crown", "True Detective", "Westworld", "Fargo", "Black Mirror",
        "Vikings", "Primal", "Ted Lasso", "The Bear", "Shogun", "Fallout", "The Last of Us",
        "Severance", "Silo", "Reacher", "Slow Horses", "Presumed Innocent", "The Penguin", "Invincible",
        "Dexter", "Lost", "Prison Break", "Suits", "Lucifer", "Supernatural", "The Walking Dead",
        "Euphoria", "White Lotus", "Yellowstone", "Mayor of Kingstown", "Cobra Kai",

        // Anime & Animation
        "Arcane", "Cyberpunk Edgerunners", "Attack on Titan", "Demon Slayer", "Demon Slayer Kimetsu no Yaiba",
        "Jujutsu Kaisen", "One Piece", "Naruto", "Naruto Shippuden", "Death Note", "Bleach",
        "Bleach Thousand-Year Blood War", "Dragon Ball Z", "Dragon Ball Super", "Solo Leveling",
        "Fullmetal Alchemist Brotherhood", "Hunter x Hunter", "My Hero Academia", "Vinland Saga",
        "Chainsaw Man", "Spy x Family", "Tokyo Ghoul", "Steins Gate", "Monster", "Code Geass",
        "Neon Genesis Evangelion", "Mob Psycho 100", "One Punch Man", "Frieren Beyond Journey's End",
        "Mashle Magic and Muscles", "Kaiju No 8", "Dandadan", "Blue Lock", "Haikyuu", "Baki Hanma",
        "Dr Stone", "Black Clover", "JoJo's Bizarre Adventure", "Cowboy Bebop", "Spirited Away",
        "Princess Mononoke", "Your Name", "Weathering With You", "Suzume", "A Silent Voice",

        // Popular Creators, Channels & Terms
        "MrBeast", "PewDiePie", "Markiplier", "Veritasium", "Kurzgesagt", "Vsauce",
        "TED", "National Geographic", "Discovery Channel", "BBC Earth"
    )

    // Patterns only for heavy torrent/release file noise (preserve user intent words like episode/season/4k/hindi/movie)
    private val NOISE_PATTERNS = listOf(
        Regex("(?i)\\b(free download|magnet|direct link|gdrive|mega link)\\b"),
        Regex("(?i)\\b(web-dl|webrip|hdrip|brrip|camrip|hdcam|dvdrip|bdrip|remux)\\b"),
        Regex("(?i)\\b(x264|x265|hevc|10bit|8bit|aac|ac3|flac|mkv)\\b"),
        Regex("(?i)\\b(\\d+(?:\\.\\d+)?\\s*(?:mb|gb))\\b"),
        Regex("[\\[\\{].*?[\\]\\}]"),
        Regex("\\|\\|")
    )

    // Common video/media vocabulary for instant per-word offline typo healing
    private val COMMON_VIDEO_TERMS = listOf(
        "trailer", "highlights", "gameplay", "episode", "season", "movie", "movies",
        "music", "official", "video", "songs", "review", "tutorial", "podcast",
        "interview", "unboxing", "comedy", "documentary", "animation", "anime",
        "cricket", "football", "soccer", "basketball", "highlights", "shorts",
        "recipe", "cooking", "workout", "fitness", "gaming", "walkthrough",
        "soundtrack", "remix", "concert", "live", "full", "hindi", "english",
        "dubbed", "subtitles", "explained", "ending", "reaction", "minecraft",
        "fortnite", "valorant", "gta", "iphone", "samsung", "android", "review"
    ).distinct()

    /**
     * Cleans raw input queries (strips release noise, torrent metadata, file sizes)
     * and performs synchronous fuzzy matching against known media titles & common video words.
     */
    fun sanitizeQuery(rawQuery: String): CleanQueryResult {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            return CleanQueryResult(rawQuery, rawQuery, false)
        }

        // If query starts with explicit extractor search prefixes or is a direct URL, preserve as-is
        if (trimmed.startsWith("bilisearch", ignoreCase = true) ||
            trimmed.startsWith("ytsearch", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            CategoryTagDetector.analyzeQuery(trimmed).isUrl
        ) {
            return CleanQueryResult(trimmed, trimmed, wasCleaned = false)
        }

        // Check if query is or contains a JAV code (e.g., "DDHZ-007", "SSIS-123", "FC2-PPV-123456")
        val detectedJavCode = com.example.metadata.JavIdParser.parse(trimmed)

        // Step 1: Strip Torrent & Technical Release Noise
        var cleaned = trimmed
        for (pattern in NOISE_PATTERNS) {
            cleaned = pattern.replace(cleaned, " ")
        }

        // Preserve hyphens inside alphanumeric codes like JAV IDs (e.g. DDHZ-007-RM, SSIS-123) while cleaning separators
        cleaned = cleaned
            .replace(Regex("[\\|_:;\t\r\n]+"), " ")
            .replace(Regex("(?<![A-Za-z0-9])-|-(?![A-Za-z0-9])"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.length < 2) {
            cleaned = trimmed.replace(Regex("[\\[\\]\\{\\}\\(\\)]"), "").trim()
        }

        // If the entire query was essentially a JAV code, ensure canonical hyphenated JAV code is preserved
        if (detectedJavCode != null && cleaned.replace("-", "").equals(detectedJavCode.replace("-", ""), ignoreCase = true)) {
            cleaned = detectedJavCode
        }

        val wasNoiseStripped = cleaned.lowercase(Locale.ROOT) != trimmed.lowercase(Locale.ROOT)

        // Skip offline word typo replacement for JAV codes, adult performer names, or single-token alphanumeric slugs
        val isSingleSlugOrCode = !cleaned.contains(" ") && cleaned.any { it.isDigit() }
        val isKnownAdultModel = AdultModelMatcher.findModel(cleaned) != null

        // Step 2: Intelligent Offline Fuzzy Typo Matching (full title first, then per-word common terms)
        val fuzzyTitleMatch = if (detectedJavCode == null && !isSingleSlugOrCode && !isKnownAdultModel) findFuzzyMatch(cleaned) else null
        val wordHealed = if (fuzzyTitleMatch == null && detectedJavCode == null && !isSingleSlugOrCode && !isKnownAdultModel) {
            healCommonVideoWordTypos(cleaned)
        } else null
        val fuzzyMatch = fuzzyTitleMatch ?: wordHealed

        val didYouMean = if (fuzzyMatch != null && !fuzzyMatch.equals(cleaned, ignoreCase = true)) {
            fuzzyMatch
        } else null

        val finalCleanQuery = fuzzyMatch ?: cleaned

        val noiseDesc = when {
            didYouMean != null -> "Auto-corrected spelling"
            wasNoiseStripped -> "Stripped release tags & technical info"
            else -> null
        }

        return CleanQueryResult(
            originalQuery = trimmed,
            cleanQuery = finalCleanQuery,
            wasCleaned = wasNoiseStripped || (didYouMean != null),
            didYouMean = didYouMean,
            noiseDescription = noiseDesc
        )
    }

    /**
     * Heals obvious spelling mistakes on common video search words (e.g., "crickt highligts" -> "cricket highlights",
     * "spidermn traler" -> "spidermn trailer") while leaving unknown names/brands untouched for online spell-check.
     */
    private fun healCommonVideoWordTypos(query: String): String? {
        val tokens = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        var changed = false
        val healed = tokens.map { rawToken ->
            val lower = rawToken.lowercase(Locale.ROOT)
            if (lower.length < 4 || !lower.all { it.isLetter() }) {
                rawToken
            } else if (COMMON_VIDEO_TERMS.contains(lower)) {
                rawToken
            } else {
                var bestTerm: String? = null
                var bestDist = Int.MAX_VALUE
                for (term in COMMON_VIDEO_TERMS) {
                    if (kotlin.math.abs(term.length - lower.length) > 2) continue
                    // First letter usually matches or is transposed with second letter
                    if (term[0] != lower[0] && !(lower.length >= 2 && term[0] == lower[1])) continue
                    val dist = damerauLevenshteinDistance(lower, term)
                    val maxAllowed = if (term.length >= 7) 2 else 1
                    val sim = 1.0 - (dist.toDouble() / maxOf(lower.length, term.length).toDouble())
                    if (dist in 1..maxAllowed && sim >= 0.72 && dist < bestDist) {
                        bestDist = dist
                        bestTerm = term
                    }
                }
                if (bestTerm != null) {
                    changed = true
                    bestTerm
                } else {
                    rawToken
                }
            }
        }
        return if (changed) healed.joinToString(" ") else null
    }

    /**
     * Resolves smart query with asynchronous online typo correction (YouTube Suggest -> Google -> DDG).
     * Evaluates the top 5 candidates using token-level Damerau-Levenshtein similarity so multi-word
     * misspellings ("crickt highligts", "iphoen 16 revw", "spidrman traler") auto-correct reliably.
     */
    suspend fun resolveSmartQuery(rawQuery: String): CleanQueryResult = withContext(Dispatchers.IO) {
        val syncResult = sanitizeQuery(rawQuery)
        val trimmedRaw = rawQuery.trim()
        if (trimmedRaw.startsWith("http", ignoreCase = true) ||
            trimmedRaw.startsWith("bili", ignoreCase = true) ||
            CategoryTagDetector.analyzeQuery(trimmedRaw).isUrl
        ) {
            return@withContext syncResult
        }

        // Never allow YouTube/Google Suggest to rewrite JAV codes, adult performer queries, or alphanumeric slugs
        val tagAnalysis = CategoryTagDetector.analyzeQuery(trimmedRaw)
        if (tagAnalysis.isAdultTagDetected ||
            com.example.metadata.JavIdParser.parse(trimmedRaw) != null ||
            AdultModelMatcher.findModel(trimmedRaw) != null ||
            (!trimmedRaw.contains(" ") && trimmedRaw.any { it.isDigit() })
        ) {
            return@withContext syncResult
        }

        // If full popular title already matched cleanly offline, return immediately
        if (syncResult.didYouMean != null && findFuzzyMatch(trimmedRaw) != null) {
            return@withContext syncResult
        }

        val target = syncResult.cleanQuery
        if (target.length < 3) return@withContext syncResult

        // Query YouTube & Google Suggest within 750ms for real-world spelling correction
        val onlineSuggestion = withTimeoutOrNull(750L) {
            fetchBestOnlineTypoCorrection(trimmedRaw, target)
        }

        if (onlineSuggestion != null && !onlineSuggestion.equals(trimmedRaw, ignoreCase = true)) {
            return@withContext CleanQueryResult(
                originalQuery = trimmedRaw,
                cleanQuery = onlineSuggestion,
                wasCleaned = true,
                didYouMean = onlineSuggestion,
                noiseDescription = "Smart spell-check"
            )
        }

        syncResult
    }

    private fun isGenuineTypoCorrection(query: String, candidate: String): Boolean {
        val q = query.lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
        val c = candidate.lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
        if (q == c || c.length < 3 || q.length < 3) return false
        // Never hijack a correctly spelled query by appending extra autocomplete words ("cats" -> "cats funny")
        if (c.startsWith("$q ") || c.endsWith(" $q")) return false

        val qWords = q.split(" ")
        val cWords = c.split(" ")
        if (kotlin.math.abs(qWords.size - cWords.size) > 1) return false

        val maxLen = maxOf(q.length, c.length).coerceAtLeast(1)
        val fullDist = damerauLevenshteinDistance(q, c)
        val fullSim = 1.0 - (fullDist.toDouble() / maxLen.toDouble())
        val maxAllowedDist = (maxLen * 0.36).toInt().coerceIn(1, 6)
        if (fullDist !in 1..maxAllowedDist || fullSim < 0.64) return false

        // When word counts match, verify each token is genuinely close (prevents swapping unrelated words)
        if (qWords.size == cWords.size) {
            var tokenSimSum = 0.0
            for (i in qWords.indices) {
                val qw = qWords[i]
                val cw = cWords[i]
                if (qw == cw) {
                    tokenSimSum += 1.0
                } else {
                    val td = damerauLevenshteinDistance(qw, cw)
                    val tMax = maxOf(qw.length, cw.length).coerceAtLeast(1)
                    val tSim = 1.0 - (td.toDouble() / tMax.toDouble())
                    if (tSim < 0.50) return false
                    tokenSimSum += tSim
                }
            }
            val avgTokenSim = tokenSimSum / qWords.size
            return avgTokenSim >= 0.68
        }

        // Different word count by 1 (e.g. "spider man" <-> "spiderman")
        val qCompact = q.replace(" ", "")
        val cCompact = c.replace(" ", "")
        val compactDist = damerauLevenshteinDistance(qCompact, cCompact)
        val compactSim = 1.0 - (compactDist.toDouble() / maxOf(qCompact.length, cCompact.length).coerceAtLeast(1).toDouble())
        return compactSim >= 0.72
    }

    /**
     * Fetches candidate suggestions from YouTube Suggest (primary for video queries),
     * then Google Suggest, then DuckDuckGo, and selects the closest genuine spelling correction.
     */
    private fun fetchBestOnlineTypoCorrection(originalQuery: String, preCleanedQuery: String): String? {
        val candidates = mutableListOf<String>()

        fun collectSuggestionsFromUrl(url: String) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return
                        val jsonArray = JSONArray(body)
                        if (jsonArray.length() > 1) {
                            val suggestions = jsonArray.getJSONArray(1)
                            val count = min(suggestions.length(), 6)
                            for (i in 0 until count) {
                                val s = suggestions.optString(i, "").trim()
                                if (s.isNotBlank() && !candidates.contains(s)) {
                                    candidates.add(s)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Suggest fetch note: ${e.message}")
            }
        }

        val encoded = URLEncoder.encode(originalQuery, "UTF-8")
        // 1. YouTube Suggest (best for video titles, creators, songs, movies, anime, sports)
        collectSuggestionsFromUrl("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded")

        // 2. General Google Suggest if YouTube had no close spell-check candidate
        val ytBest = pickBestCorrection(originalQuery, preCleanedQuery, candidates)
        if (ytBest != null) return ytBest

        collectSuggestionsFromUrl("https://suggestqueries.google.com/complete/search?client=chrome&q=$encoded")
        val googleBest = pickBestCorrection(originalQuery, preCleanedQuery, candidates)
        if (googleBest != null) return googleBest

        // 3. DuckDuckGo fallback
        collectSuggestionsFromUrl("https://duckduckgo.com/ac/?q=$encoded&type=list")
        return pickBestCorrection(originalQuery, preCleanedQuery, candidates)
    }

    private fun pickBestCorrection(originalQuery: String, preCleanedQuery: String, candidates: List<String>): String? {
        val qLower = originalQuery.lowercase(Locale.ROOT).trim()
        val preLower = preCleanedQuery.lowercase(Locale.ROOT).trim()
        // If an exact suggestion already matches what the user typed, their spelling is valid!
        if (candidates.any { it.equals(qLower, ignoreCase = true) }) {
            return null
        }

        var bestCandidate: String? = null
        var bestScore = -1.0

        for ((index, rawCandidate) in candidates.withIndex()) {
            val cleanedCandidate = rawCandidate.trim()
            if (isGenuineTypoCorrection(qLower, cleanedCandidate) ||
                (preLower != qLower && isGenuineTypoCorrection(preLower, cleanedCandidate))
            ) {
                val cLower = cleanedCandidate.lowercase(Locale.ROOT)
                val maxLen = maxOf(qLower.length, cLower.length).coerceAtLeast(1)
                val dist = damerauLevenshteinDistance(qLower, cLower)
                val sim = 1.0 - (dist.toDouble() / maxLen.toDouble())
                // Slight preference for higher-ranked YouTube/Google suggestions
                val rankBonus = (6 - index).coerceAtLeast(0) * 0.025
                val totalScore = sim + rankBonus
                if (totalScore > bestScore) {
                    bestScore = totalScore
                    bestCandidate = cleanedCandidate
                }
            }
        }
        return bestCandidate
    }

    /**
     * Finds fuzzy match for query in popular titles using Damerau-Levenshtein distance
     * and compound space joining ("inter stell" -> "Interstellar").
     */
    fun findFuzzyMatch(query: String): String? {
        val q = query.lowercase(Locale.ROOT).trim()
        if (q.length < 3) return null

        // 1. Direct case-insensitive match (no rewrite needed)
        for (title in POPULAR_TITLES) {
            if (title.equals(q, ignoreCase = true)) return title
        }

        if (q.length < 5) return null

        // 2. Space-removed / collapsed exact match (e.g. "inter stell" -> "Interstellar")
        val qNoSpace = q.replace(" ", "")
        for (title in POPULAR_TITLES) {
            val tNoSpace = title.lowercase(Locale.ROOT).replace(" ", "").replace("-", "")
            if (tNoSpace == qNoSpace) return title
        }

        // 3. Tight Damerau-Levenshtein typo check (>=74% similarity)
        var bestMatch: String? = null
        var minDistance = Int.MAX_VALUE

        for (title in POPULAR_TITLES) {
            val tLower = title.lowercase(Locale.ROOT)
            val tNoSpace = tLower.replace(" ", "").replace("-", "")
            val maxLen = maxOf(qNoSpace.length, tNoSpace.length).coerceAtLeast(1)
            if (kotlin.math.abs(qNoSpace.length - tNoSpace.length) > 3) continue

            val distance = damerauLevenshteinDistance(qNoSpace, tNoSpace)
            val maxAllowedDistance = when {
                qNoSpace.length <= 6 -> 1
                qNoSpace.length <= 10 -> 2
                else -> 3
            }

            val sim = 1.0 - (distance.toDouble() / maxLen.toDouble())
            if (distance in 1..maxAllowedDistance && sim >= 0.74 && distance < minDistance) {
                minDistance = distance
                bestMatch = title
            }
        }

        return bestMatch
    }

    /**
     * Optimal String Alignment (Damerau-Levenshtein) distance: treats adjacent character
     * transpositions (e.g. "moive" -> "movie", "gmae" -> "game") as a single edit.
     */
    fun damerauLevenshteinDistance(a: String, b: String): Int {
        val lenA = a.length
        val lenB = b.length
        if (lenA == 0) return lenB
        if (lenB == 0) return lenA
        val dp = Array(lenA + 1) { IntArray(lenB + 1) }
        for (i in 0..lenA) dp[i][0] = i
        for (j in 0..lenB) dp[0][j] = j

        for (i in 1..lenA) {
            for (j in 1..lenB) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = best
            }
        }
        return dp[lenA][lenB]
    }

    /**
     * Standard Levenshtein Distance implementation (kept for compatibility).
     */
    fun levenshteinDistance(a: String, b: String): Int = damerauLevenshteinDistance(a, b)
}
