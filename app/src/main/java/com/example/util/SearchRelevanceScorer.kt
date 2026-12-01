package com.example.util

import com.example.metadata.JavIdParser
import com.example.model.VideoItem
import java.util.Locale

object SearchRelevanceScorer {

    /**
     * Compute a search relevance score for a VideoItem given the user query and optional corrected query.
     * Higher score means higher relevance. Unrelated items receive negative scores.
     */
    fun computeRelevanceScore(
        item: VideoItem,
        query: String,
        correctedQuery: String? = null,
        userTasteVector: com.example.recommendation.SmartRecommendationEngine.TasteVector? = null
    ): Double {
        val rawTitle = item.title.lowercase(Locale.ROOT)
        val enTitle = (item.translatedTitleEN ?: "").lowercase(Locale.ROOT)
        val origTitle = (item.originalTitle ?: "").lowercase(Locale.ROOT)
        val title = listOf(rawTitle, enTitle, origTitle).filter { it.isNotBlank() }.distinct().joinToString(" ")
        val channel = (item.uploaderName ?: "").lowercase(Locale.ROOT)
        val desc = (item.description ?: "").lowercase(Locale.ROOT)
        val id = item.id.lowercase(Locale.ROOT)
        val tagsText = item.tags.joinToString(" ").lowercase(Locale.ROOT)
        val urlText = (item.uploaderUrl ?: "").lowercase(Locale.ROOT)
        val combined = "$title $channel $desc $id $tagsText $urlText"
        val combinedCompact = combined.replace("-", "").replace("_", "").replace(" ", "")

        val qClean = query.lowercase(Locale.ROOT).trim()
        val cClean = correctedQuery?.lowercase(Locale.ROOT)?.trim()

        var score = 0.0

        // 1. Specialized JAV Code Matching (Highest Precision)
        val javCode = JavIdParser.parse(query) ?: (if (cClean != null) JavIdParser.parse(cClean) else null)
        if (javCode != null) {
            val codeNorm = javCode.lowercase(Locale.ROOT)
            val codeCompact = codeNorm.replace("-", "")
            val codeSpace = codeNorm.replace("-", " ")
            val codeUnder = codeNorm.replace("-", "_")

            val matchesJav = combined.contains(codeNorm) ||
                    combined.contains(codeCompact) ||
                    combined.contains(codeSpace) ||
                    combined.contains(codeUnder) ||
                    combinedCompact.contains(codeCompact)

            if (matchesJav) {
                // Massive bonus for exact JAV code match
                score += 10000.0
                if (title.contains(codeNorm) || title.contains(codeCompact) || tagsText.contains(codeNorm) || id.contains(codeNorm)) {
                    score += 2000.0
                }
            } else {
                // If query is specifically a JAV code, penalize any non-matching video
                val isStrictJavQuery = qClean == codeNorm || qClean == codeCompact || qClean.length <= codeNorm.length + 3
                if (isStrictJavQuery) {
                    return -10000.0
                }
            }
        }

        // 2. Specialized Adult Performer / Model Matching
        val detectedModel = AdultModelMatcher.findModel(query) ?: (if (cClean != null) AdultModelMatcher.findModel(cClean) else null)
        if (detectedModel != null) {
            val matchesModel = AdultModelMatcher.matchesModel(item, detectedModel)
            if (matchesModel) {
                score += 8000.0
                if (title.contains(detectedModel.primaryName.lowercase(Locale.ROOT))) {
                    score += 1500.0
                }
            } else {
                // If the user query was basically just the model name, only discard unrelated videos if not from a dedicated JAV/adult catalog search
                val isPureModelQuery = detectedModel.aliases.any { alias ->
                    qClean == alias || SmartSearchSanitizer.levenshteinDistance(qClean, alias) <= 1
                }
                if (isPureModelQuery && item.providerId !in setOf("sextb", "supjav", "123av", "javtiful")) {
                    return -8000.0
                }
            }
        }

        // 3. Exact & Prefix Phrase Matches
        if (rawTitle == qClean || enTitle == qClean || (cClean != null && (rawTitle == cClean || enTitle == cClean))) {
            score += 5000.0
        } else if (rawTitle.startsWith(qClean) || enTitle.startsWith(qClean) || (cClean != null && (rawTitle.startsWith(cClean) || enTitle.startsWith(cClean)))) {
            score += 2500.0
        } else if (title.contains(qClean)) {
            score += 1800.0
        } else if (cClean != null && title.contains(cClean)) {
            score += 1500.0
        } else if (tagsText.contains(qClean) || id.contains(qClean) || urlText.contains(qClean.replace(" ", "-"))) {
            score += 1400.0
        }

        // 4. Token-level & Fuzzy matching (Supporting Multi-Language / CJK + Damerau-Levenshtein)
        val stopWords = setOf("the", "a", "an", "of", "in", "on", "to", "for", "and", "or", "with", "by", "at", "from")
        val rawTokens = qClean.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val queryTokens = rawTokens.filter { it.length >= 2 && it !in stopWords }.ifEmpty { rawTokens }
        val cRaw = cClean?.split(Regex("[^\\p{L}\\p{N}]+"))?.filter { it.isNotEmpty() } ?: emptyList()
        val correctedTokens = cRaw.filter { it.length >= 2 && it !in stopWords }.ifEmpty { cRaw }
        val activeTargetTokens = if (correctedTokens.isNotEmpty()) correctedTokens else queryTokens
        val allTokens = (queryTokens + correctedTokens).distinct()

        var hasDirectQueryMatch = score > 0.0
        var matchedCoreTokens = 0

        if (allTokens.isNotEmpty()) {
            val titleWords = title.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.toSet()
            val channelWords = channel.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.toSet()
            val tagAndSlugWords = "$tagsText $id $urlText".split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.toSet()

            for (token in allTokens) {
                val isCore = activeTargetTokens.contains(token)
                var tokenMatched = false
                if (titleWords.contains(token)) {
                    score += 420.0
                    tokenMatched = true
                } else if (titleWords.any { it.startsWith(token) && token.length >= 3 }) {
                    score += 340.0
                    tokenMatched = true
                } else if (title.contains(token)) {
                    score += 260.0
                    tokenMatched = true
                } else if (tagAndSlugWords.contains(token) || tagsText.contains(token) || id.contains(token)) {
                    score += 320.0
                    tokenMatched = true
                } else if (channelWords.contains(token) || channel.contains(token)) {
                    score += 220.0
                    tokenMatched = true
                } else if (desc.contains(token)) {
                    score += 80.0
                    tokenMatched = true
                } else if (token.length >= 4) {
                    val hasFuzzy = titleWords.any { w ->
                        if (w.length >= 4 && kotlin.math.abs(w.length - token.length) <= 2) {
                            val dist = SmartSearchSanitizer.damerauLevenshteinDistance(w, token)
                            dist <= 1 || (dist <= 2 && (w.length >= 7 || token.length >= 7))
                        } else false
                    } || channelWords.any { w ->
                        if (w.length >= 4 && kotlin.math.abs(w.length - token.length) <= 1) {
                            SmartSearchSanitizer.damerauLevenshteinDistance(w, token) <= 1
                        } else false
                    } || tagAndSlugWords.any { w ->
                        if (w.length >= 4 && kotlin.math.abs(w.length - token.length) <= 1) {
                            SmartSearchSanitizer.damerauLevenshteinDistance(w, token) <= 1
                        } else false
                    }
                    if (hasFuzzy) {
                        score += 180.0
                        tokenMatched = true
                    }
                }
                if (tokenMatched) {
                    hasDirectQueryMatch = true
                    if (isCore) matchedCoreTokens++
                }
            }

            // Coverage ratio bonus: videos matching ALL or MOST query words strongly outrank partial matches
            val targetCount = activeTargetTokens.size.coerceAtLeast(1)
            val coverage = (matchedCoreTokens.toDouble() / targetCount.toDouble()).coerceIn(0.0, 1.0)
            if (coverage >= 0.999) {
                score += 1400.0
            } else if (coverage >= 0.65) {
                score += 650.0 * coverage
            } else if (matchedCoreTokens == 0 && !hasDirectQueryMatch && javCode == null && detectedModel == null) {
                // Zero query match: strictly penalize so taste/thumbnail/views NEVER promote unrelated spam
                score -= 900.0
            }
        }

        // 5. Popularity & thumbnail tie-breaker (ONLY for items that actually matched the query)
        if (hasDirectQueryMatch) {
            val views = item.viewCount
            if (views > 0) {
                val viewBonus = kotlin.math.log10(views.toDouble().coerceAtLeast(1.0)) * 6.0
                score += viewBonus.coerceIn(0.0, 55.0)
            }
            if (!item.thumbnailUrl.isNullOrBlank()) {
                score += 20.0
            }
            // Prefer YouTube & primary clean results slightly on identical lexical ties
            if (item.providerId.isNullOrBlank() || item.providerId.equals("youtube", ignoreCase = true)) {
                score += 35.0
            }
        }

        // 6. Disliked check (always respected) & modest taste tie-breaker ONLY for matching results
        if (userTasteVector != null) {
            val vid = item.id.trim()
            if (userTasteVector.dislikedVideoIds.contains(vid) || com.example.recommendation.UserActivityMemory.isDisliked(vid)) {
                return -99999.0
            }
            if (channel.isNotBlank() && (userTasteVector.dislikedChannels.contains(channel) || com.example.recommendation.UserActivityMemory.getDislikedChannels().contains(channel))) {
                return -99999.0
            }

            if (hasDirectQueryMatch) {
                var tasteBonus = 0.0
                if (channel.isNotBlank()) {
                    val chanAff = userTasteVector.channelScores[channel] ?: 0f
                    if (chanAff > 0f) tasteBonus += (chanAff * 3.0).coerceIn(0.0, 65.0)
                }
                val lang = com.example.recommendation.SmartRecommendationEngine.detectLanguage(item)
                val langAff = userTasteVector.languageScores[lang.code] ?: 0f
                if (langAff > 10.0f) {
                    tasteBonus += ((langAff - 8.0f) * 2.0).coerceIn(0.0, 35.0)
                }
                score += tasteBonus.coerceIn(0.0, 100.0)
            }
        }

        return score
    }

    /**
     * Rank search results strictly by lexical + fuzzy accuracy.
     * Drops irrelevant zero-match spam in multi-source search whenever genuine relevant results exist,
     * while preserving server-matched results when searching a single dedicated source (e.g. SEXTB).
     */
    fun rankSearchResults(
        items: List<VideoItem>,
        query: String,
        correctedQuery: String? = null,
        userTasteVector: com.example.recommendation.SmartRecommendationEngine.TasteVector? = null,
        preserveProviderResults: Boolean = false
    ): List<VideoItem> {
        if (items.isEmpty() || query.isBlank()) return items

        val distinctProviders = items.mapNotNull { it.providerId?.lowercase(Locale.ROOT) }.toSet()
        val isSingleDedicatedCatalog = preserveProviderResults ||
            (distinctProviders.size == 1 && distinctProviders.first() in setOf("sextb", "supjav", "123av", "javtiful", "hanime"))

        val scored = items.map { item ->
            item to computeRelevanceScore(item, query, correctedQuery, userTasteVector)
        }

        val relevant = scored
            .filter { it.second >= 100.0 }
            .sortedByDescending { it.second }
            .map { it.first }

        if (!isSingleDedicatedCatalog && relevant.size >= 3) {
            return relevant.distinctBy { "${it.providerId}_${it.id}" }
        }

        // Include remaining non-disliked server results after high-relevance lexical matches
        val secondary = scored
            .filter { it.second < 100.0 && it.second > -2000.0 }
            .sortedByDescending { it.second }
            .map { it.first }

        return (relevant + secondary).distinctBy { "${it.providerId}_${it.id}" }
    }
}
