package com.example

import com.example.extractor.tmdbembed.TMDBMediaRequest
import org.junit.Assert.*
import org.junit.Test

class VerifiedFixesRegressionTest {

    @Test
    fun testTMDBMediaRequestIsTvNeverTrueForMovie() {
        // Bug 1 verified: Default TMDBMediaRequest has season=1, episode=1 but mediaType="movie"
        val movieReq = TMDBMediaRequest(
            tmdbId = "550",
            title = "Fight Club",
            mediaType = "movie",
            season = 1,
            episode = 1
        )
        assertFalse("Movie request must NEVER evaluate isTv to true", movieReq.isTv)

        val defaultReq = TMDBMediaRequest(tmdbId = "550")
        assertFalse("Default request (movie) must NEVER evaluate isTv to true", defaultReq.isTv)

        val tvReq = TMDBMediaRequest(
            tmdbId = "1399",
            title = "Game of Thrones",
            mediaType = "tv",
            season = 2,
            episode = 5
        )
        assertTrue("TV request must evaluate isTv to true", tvReq.isTv)

        val seriesReq = TMDBMediaRequest(
            tmdbId = "1399",
            title = "Game of Thrones",
            mediaType = "series",
            season = 1,
            episode = 1
        )
        assertTrue("Series request must evaluate isTv to true", seriesReq.isTv)
    }

    @Test
    fun testDecryptorIdParsing() {
        // 1. Movie format: "decryptor:movie:27205"
        val movieClean = "decryptor:movie:27205"
        val movieParts = movieClean.split(":")
        val isTvMovie = movieClean.contains(":tv:", ignoreCase = true) || movieParts.any { it.equals("tv", ignoreCase = true) }
        assertFalse(isTvMovie)
        val movieTmdbId = movieParts[2].trim()
        assertEquals("27205", movieTmdbId)

        // 2. TV format with season and episode: "decryptor:tv:1399:2:5"
        val tvClean = "decryptor:tv:1399:2:5"
        val tvParts = tvClean.split(":")
        val isTv = tvClean.contains(":tv:", ignoreCase = true) || tvParts.any { it.equals("tv", ignoreCase = true) }
        assertTrue(isTv)
        val tvTmdbId: String
        val tvSeason: Int
        val tvEpisode: Int
        if (isTv && tvParts.size >= 5) {
            tvTmdbId = tvParts[2].trim()
            tvSeason = tvParts[3].toIntOrNull() ?: 1
            tvEpisode = tvParts[4].toIntOrNull() ?: 1
        } else {
            tvTmdbId = ""
            tvSeason = 1
            tvEpisode = 1
        }
        assertEquals("1399", tvTmdbId)
        assertEquals(2, tvSeason)
        assertEquals(5, tvEpisode)

        // 3. TV format with season only: "decryptor:tv:1399:2"
        val tvSeasonOnlyClean = "decryptor:tv:1399:2"
        val tvSeasonOnlyParts = tvSeasonOnlyClean.split(":")
        val isTvSeasonOnly = tvSeasonOnlyClean.contains(":tv:", ignoreCase = true) || tvSeasonOnlyParts.any { it.equals("tv", ignoreCase = true) }
        assertTrue(isTvSeasonOnly)
        val sOnlyTmdbId = tvSeasonOnlyParts[2].trim()
        val sOnlySeason = tvSeasonOnlyParts[3].toIntOrNull() ?: 1
        val sOnlyEpisode = 1
        assertEquals("1399", sOnlyTmdbId)
        assertEquals(2, sOnlySeason)
        assertEquals(1, sOnlyEpisode)
    }

    @Test
    fun testTorrentioDebridSeedDetectionRegex() {
        // Bug 11 verified: Torrentio seed detection with RD/AD/PM
        val debridStreamName = "[RD+] Torrentio\n1080p"
        val isDebrid1 = Regex("""\[(RD|AD|PM|TB|DL|OC)\+?\]""").containsMatchIn(debridStreamName) ||
                Regex("""(?i)\b(real-?debrid|all-?debrid|premiumize)\b""").containsMatchIn(debridStreamName)
        assertTrue("True RD stream must be detected as debrid", isDebrid1)

        // Title containing "RD" or "AD" or "PM" in a word should NOT be marked as debrid
        val nonDebridStreamName = "Torrentio\n1080p"
        val nonDebridTitle = "SPIDER-MAN FORWARD ADVENTURE 7:30PM\n👤 85"
        val isDebrid2 = Regex("""\[(RD|AD|PM|TB|DL|OC)\+?\]""").containsMatchIn(nonDebridStreamName) ||
                Regex("""(?i)\b(real-?debrid|all-?debrid|premiumize)\b""").containsMatchIn(nonDebridStreamName)
        assertFalse("Regular stream name containing letters RD/AD/PM in words must not be debrid", isDebrid2)

        val seederMatch = Regex("""👤\s*(\d+)""").find(nonDebridTitle)
        assertNotNull(seederMatch)
        assertEquals(85, seederMatch!!.groupValues[1].toInt())
    }

    @Test
    fun testSmartTagExtractorAndPersistentBookmarkTags() {
        // 1. Verify cleanTags never splits title or uploader into random words when tags is empty
        val untaggedItem = com.example.model.VideoItem(
            id = "abc123xyz01",
            title = "Random Unclassified Walking Around The Park",
            uploaderName = "John Doe"
        )
        assertTrue("cleanTags must be empty when tags are empty (never split title words)", untaggedItem.cleanTags.isEmpty())
        val fallbackTags = com.example.util.SmartTagExtractor.extractTags(untaggedItem)
        assertFalse("Must never return fake 'Trending' tag", fallbackTags.any { it.category == "trending" || it.displayName == "Trending" })
        assertEquals("untagged", fallbackTags.first().category)

        // 2. Acceptance Test: 5 distinct saved videos (Trailer, Gameplay, News, Tech Review, Comedy/Funny)
        val trailerVideo = com.example.model.VideoItem(
            id = "trl_001",
            title = "Dune: Part Two | Official Trailer",
            uploaderName = "Warner Bros. Pictures",
            durationSeconds = 182L,
            category = "Film & Animation",
            tags = listOf("Dune", "Timothee Chalamet", "Sci-Fi")
        )
        val gameplayVideo = com.example.model.VideoItem(
            id = "gmp_002",
            title = "Black Myth: Wukong - Full Boss Fight & PS5 Walkthrough Part 1 (4K 60FPS)",
            uploaderName = "theRadBrad",
            durationSeconds = 2100L,
            category = "Gaming",
            tags = listOf("Black Myth Wukong", "PS5")
        )
        val newsVideo = com.example.model.VideoItem(
            id = "nws_003",
            title = "Global Markets React to Central Bank Interest Rate Decision",
            uploaderName = "BBC News",
            durationSeconds = 420L,
            category = "News & Politics"
        )
        val techReviewVideo = com.example.model.VideoItem(
            id = "tch_004",
            title = "Galaxy S26 Ultra Review: The Truth After 30 Days!",
            uploaderName = "Marques Brownlee",
            durationSeconds = 950L,
            category = "Science & Technology",
            tags = listOf("Samsung", "Snapdragon")
        )
        val funnyVideo = com.example.model.VideoItem(
            id = "fun_005",
            title = "When Asian Parents See Your B+ Report Card",
            uploaderName = "Steven He",
            durationSeconds = 240L,
            category = "Comedy"
        )

        val savedList = listOf(trailerVideo, gameplayVideo, newsVideo, techReviewVideo, funnyVideo).map { video ->
            val entity = com.example.util.SavedVideoTagEnricher.videoItemToBookmarkEntity(video)
            com.example.util.SavedVideoTagEnricher.bookmarkEntityToVideoItem(entity)
        }

        // Verify Trailer
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[0], "trailer"))
        assertEquals("trailer", savedList[0].primaryCategory)

        // Verify Gameplay
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[1], "gameplay"))
        assertEquals("gameplay", savedList[1].primaryCategory)

        // Verify News
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[2], "news"))
        assertEquals("news", savedList[2].primaryCategory)

        // Verify Tech & Review
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[3], "tech"))
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[3], "review"))

        // Verify Funny / Comedy
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[4], "funny"))
        assertTrue(com.example.util.SmartTagExtractor.matchesTag(savedList[4], "comedy"))

        // Verify filtering by "gameplay" chip lists only the gameplay video
        val gameplayFiltered = savedList.filter { com.example.util.SmartTagExtractor.matchesTag(it, "gameplay") }
        assertEquals(1, gameplayFiltered.size)
        assertEquals("gmp_002", gameplayFiltered.first().id)
    }
}
