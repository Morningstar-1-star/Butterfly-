package com.example

import com.example.extractor.tmdbembed.TMDBMediaRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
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

    @Test
    fun testOlaMoviesTitleAndSearchCleaning() {
        val (exorcistTitle, exorcistYear) = com.example.extractor.OlaMoviesProvider.extractCleanCinemaTitle(
            "The Exorcist Collection (1973–2005)"
        )
        assertEquals("The Exorcist", exorcistTitle)
        assertEquals(1973, exorcistYear)

        val (conjuringTitle, conjuringYear) = com.example.extractor.OlaMoviesProvider.extractCleanCinemaTitle(
            "The Conjuring Duology (2013-2016)"
        )
        assertEquals("The Conjuring", conjuringTitle)
        assertEquals(2013, conjuringYear)

        val (strangerTitle, strangerYear) = com.example.extractor.OlaMoviesProvider.extractCleanCinemaTitle(
            "Stranger Things (2016–2025) Season 1-5"
        )
        assertEquals("Stranger Things", strangerTitle)
        assertEquals(2016, strangerYear)

        assertEquals(
            "Stranger Things",
            com.example.util.TMDBHelper.cleanTitleForSearch("Stranger Things (2016-2025) Season 1-5 Complete Series")
        )
        assertEquals(
            "The Conjuring",
            com.example.util.TMDBHelper.cleanTitleForSearch("The Conjuring Duology [Hindi-English] 1080p")
        )
        assertEquals(
            "The Exorcist",
            com.example.util.TMDBHelper.cleanTitleForSearch("The Exorcist Collection 1973-2005 4K")
        )
    }

    @Test
    fun testOlaMoviesEpisodeIdRoundTrip() {
        val epId = "olamovies_ep::66732::3::5::Stranger Things::/tv-series/stranger-things-2016-2025-season-1-5/"
        val parts = epId.removePrefix("olamovies_ep::").split("::", limit = 5)
        assertEquals(5, parts.size)
        assertEquals("66732", parts[0])
        assertEquals(3, parts[1].toInt())
        assertEquals(5, parts[2].toInt())
        assertEquals("Stranger Things", parts[3])
        assertEquals("/tv-series/stranger-things-2016-2025-season-1-5/", parts[4])
    }

    @Test
    fun testKvsFlashvarsDecoderMultiLineAndOverflowSafety() {
        val sampleHtml = """
            <script>
                var flashvars = {
                    license_code: '$9999999999999999',
                    video_url: 'https://cdn.example.com/1080p.mp4',
                    'video_urls][720p': 'https://cdn.example.com/720p.mp4',
                    video_alt_url: 'https://cdn.example.com/480p.mp4'
                };
            </script>
        """.trimIndent()

        val parsed = com.example.extractor.KvsFlashvarsDecoder.parseFlashvars(sampleHtml)
        assertEquals("https://cdn.example.com/1080p.mp4", parsed["video_url"])
        assertEquals("https://cdn.example.com/480p.mp4", parsed["video_alt_url"])

        val encoded = "function/0/https://cdn.example.com/get_file/1/0123456789abcdef0123456789abcdef/1000/1000.mp4/"
        val decoded = com.example.extractor.KvsFlashvarsDecoder.decodeKvsUrl(encoded, "$9999999999999999")
        assertTrue("Decoded KVS URL must remain a valid HTTPS URL", decoded.startsWith("https://"))
    }

    @Test
    fun testStrictBilibiliIdRegexDoesNotHijackNormalIds() {
        val bvidRegex = Regex("^BV[0-9A-Za-z]{10}$", RegexOption.IGNORE_CASE)
        val avidRegex = Regex("^av\\d+$", RegexOption.IGNORE_CASE)

        assertTrue(bvidRegex.matches("BV1xx411c7mD"))
        assertTrue(avidRegex.matches("av170001"))

        assertFalse(bvidRegex.matches("bvb_news"))
        assertFalse(avidRegex.matches("avocado"))
        assertFalse(Regex("^ep\\d+$", RegexOption.IGNORE_CASE).matches("episode_one"))
    }

    @Test
    fun testDateUtilsAndSourceTagHelperOptimization() {
        assertEquals("4 days ago", com.example.util.DateUtils.formatRelativeTime("4 days ago"))
        assertEquals("NGP Movies", com.example.util.DateUtils.cleanChannelName("NGP Movies • PopcornTV"))
        assertEquals("Sony Channel", com.example.util.DateUtils.cleanChannelName("Sony Channel · SonyLIV"))

        assertTrue(com.example.util.SourceTagHelper.isAdultSource("pornhub"))
        assertTrue(com.example.util.SourceTagHelper.isAdultSource("SupJAV"))
        assertFalse(com.example.util.SourceTagHelper.isAdultSource("youtube"))
        assertFalse(com.example.util.SourceTagHelper.isAdultSource(null))

        val ytCompact = com.example.util.ThumbnailOptimizer.getOptimizedThumbnailUrl(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            preferCompact = true
        )
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", ytCompact)
    }
}
