package com.example

import com.example.downloader.HlsSegmentDownloader
import com.example.extractor.RutubeProvider
import com.example.firebase.FirebaseUserRepository
import com.example.firebase.TasteProfile
import com.example.firebase.UserVideoState
import com.example.model.VideoItem
import com.example.resolver.PlaybackCapabilities
import com.example.resolver.SourceCandidate
import com.example.resolver.SourceRankingEngine
import com.example.resolver.SourceStreamType
import com.example.resolver.health.FailureType
import com.example.resolver.health.HealthStatus
import com.example.resolver.health.ProviderHealthManager
import com.example.resolver.mirror.MirrorConfig
import com.example.resolver.mirror.MirrorManager
import com.example.util.SmartSearchSanitizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SourceAndDownloadEngineTest {

    @Before
    fun setUp() {
        ProviderHealthManager.resetHealth("test_provider")
        ProviderHealthManager.resetHealth("failing_provider")
        ProviderHealthManager.resetHealth("healthy_provider")
    }

    @Test
    fun testProviderHealthManager_SuccessAndFailureTracking() {
        // Initial health score should be 100
        assertEquals(100, ProviderHealthManager.getHealthScore("test_provider"))
        assertFalse(ProviderHealthManager.isQuarantined("test_provider"))

        // Record a success
        ProviderHealthManager.recordSuccess("test_provider", latencyMs = 200L)
        val stats1 = ProviderHealthManager.getStats("test_provider")
        assertEquals(1L, stats1.totalRequests)
        assertEquals(1L, stats1.successfulRequests)
        assertEquals(0, stats1.consecutiveFailures)
        assertEquals(HealthStatus.HEALTHY, stats1.healthStatus)

        // Record 1 failure -> DEGRADED
        ProviderHealthManager.recordFailure("test_provider", failureType = FailureType.HTTP_ERROR, httpCode = 503)
        val stats2 = ProviderHealthManager.getStats("test_provider")
        assertEquals(2L, stats2.totalRequests)
        assertEquals(1, stats2.consecutiveFailures)
        assertEquals(HealthStatus.DEGRADED, stats2.healthStatus)
        assertFalse(ProviderHealthManager.isQuarantined("test_provider"))

        // Record 2 more consecutive failures -> QUARANTINED (threshold = 3)
        ProviderHealthManager.recordFailure("test_provider", failureType = FailureType.TIMEOUT)
        ProviderHealthManager.recordFailure("test_provider", failureType = FailureType.DEAD_STREAM)
        val stats3 = ProviderHealthManager.getStats("test_provider")
        assertEquals(3, stats3.consecutiveFailures)
        assertEquals(HealthStatus.QUARANTINED, stats3.healthStatus)
        assertTrue(ProviderHealthManager.isQuarantined("test_provider"))
        assertTrue(stats3.healthScore <= 10)
    }

    @Test
    fun testMirrorManager_StickyMirrorAndFailover() {
        MirrorManager.registerMirror(
            MirrorConfig(
                providerId = "test_mirror_provider",
                primaryDomain = "https://mirror1.com",
                mirrors = listOf("https://mirror1.com", "https://mirror2.com", "https://mirror3.com")
            )
        )

        // Initially returns mirrors
        val initialMirrors = MirrorManager.getOrderedMirrors("test_mirror_provider")
        assertEquals(3, initialMirrors.size)
        assertEquals("https://mirror1.com", initialMirrors[0])

        // Record success on mirror 2 -> becomes sticky primary
        MirrorManager.recordMirrorSuccess("test_mirror_provider", "https://mirror2.com", latencyMs = 120L)
        val stickyMirrors = MirrorManager.getOrderedMirrors("test_mirror_provider")
        assertEquals("https://mirror2.com", stickyMirrors[0])

        // Mirror 2 fails 3 times -> quarantined, falls back to mirror 1 or 3
        MirrorManager.recordMirrorFailure("test_mirror_provider", "https://mirror2.com", FailureType.HTTP_ERROR, 500)
        MirrorManager.recordMirrorFailure("test_mirror_provider", "https://mirror2.com", FailureType.HTTP_ERROR, 500)
        MirrorManager.recordMirrorFailure("test_mirror_provider", "https://mirror2.com", FailureType.HTTP_ERROR, 500)

        val failoverMirrors = MirrorManager.getOrderedMirrors("test_mirror_provider")
        assertFalse(failoverMirrors[0].contains("mirror2.com"))
    }

    @Test
    fun testMirrorManager_CloudflareDetection() {
        val cloudflareHtml = "<html><head><title>Just a moment...</title></head><body><div class='cf-browser-verification'>Checking browser</div></body></html>"
        assertTrue(MirrorManager.isCloudflareBlock(cloudflareHtml))

        val cleanHtml = "<html><head><title>Clean Video Stream</title></head><body><h1>Watch Video</h1></body></html>"
        assertFalse(MirrorManager.isCloudflareBlock(cleanHtml))
    }

    @Test
    fun testIntelligentSourceRanking_Healthy720pOutranksFailing1080p() {
        // Record 3 failures for failing_provider
        ProviderHealthManager.recordFailure("failing_provider", failureType = FailureType.HTTP_ERROR, httpCode = 503)
        ProviderHealthManager.recordFailure("failing_provider", failureType = FailureType.HTTP_ERROR, httpCode = 503)
        ProviderHealthManager.recordFailure("failing_provider", failureType = FailureType.HTTP_ERROR, httpCode = 503)

        // Record successes for healthy_provider
        ProviderHealthManager.recordSuccess("healthy_provider", latencyMs = 150L)
        ProviderHealthManager.recordSuccess("healthy_provider", latencyMs = 150L)

        val failing1080p = SourceCandidate(
            id = "c1",
            providerId = "failing_provider",
            providerName = "Failing Source",
            serverName = "Server 1",
            type = SourceStreamType.DIRECT,
            title = "Sample Video",
            urlOrMagnet = "https://failing.com/video1080.mp4",
            quality = "1080p",
            qualityScore = 1080,
            format = "mp4",
            healthScore = 10
        )

        val healthy720p = SourceCandidate(
            id = "c2",
            providerId = "healthy_provider",
            providerName = "Healthy Source",
            serverName = "Server 2",
            type = SourceStreamType.DIRECT,
            title = "Sample Video",
            urlOrMagnet = "https://healthy.com/video720.mp4",
            quality = "720p",
            qualityScore = 720,
            format = "mp4",
            healthScore = 100
        )

        val scoreFailing = SourceRankingEngine.calculateCompositeScore(failing1080p)
        val scoreHealthy = SourceRankingEngine.calculateCompositeScore(healthy720p)

        assertTrue(
            "Healthy 720p score ($scoreHealthy) must be strictly greater than quarantined/failing 1080p score ($scoreFailing)",
            scoreHealthy > scoreFailing
        )

        val ranked = SourceRankingEngine.rank(listOf(failing1080p, healthy720p))
        assertEquals("c2", ranked.first().id)
    }

    @Test
    fun testFirebaseUserRepository_ScoreFilterAndDocIdSanitization() {
        val docId = FirebaseUserRepository.sanitizeDocId("https://rutube.ru/video/abc/123?foo=bar")
        assertTrue(docId.matches(Regex("^[a-zA-Z0-9_\\-]+$")))

        val blocked = VideoItem(id = "v_blocked", title = "Gaming Highlights", uploaderName = "SpamChannel")
        val completed = VideoItem(id = "v_done", title = "Gaming Deep Dive", uploaderName = "GoodChannel")
        val relevant = VideoItem(
            id = "v_good",
            title = "Android Compose Animations",
            uploaderName = "AndroidDevs",
            tags = listOf("android", "compose")
        )
        val neutral = VideoItem(id = "v_other", title = "Cooking Pasta", uploaderName = "ChefChannel")

        val ranked = FirebaseUserRepository.scoreAndFilterCandidates(
            candidates = listOf(blocked, completed, neutral, relevant),
            userVideosById = mapOf(
                "v_done" to UserVideoState(videoId = "v_done", title = "Gaming Deep Dive", watchProgress = 90)
            ),
            taste = TasteProfile(
                tagWeights = mapOf("android" to 5, "compose" to 3),
                blockedChannels = listOf("SpamChannel")
            ),
            limit = 10
        )

        assertEquals(listOf("v_good", "v_other"), ranked.map { it.id })
    }

    @Test
    fun testRutubeProvider_VideoIdAndDamerauDistance() {
        val sampleId = "c699b6a488707450a6950c9f9e9e3c1a"
        assertEquals(sampleId, RutubeProvider.extractVideoId("https://rutube.ru/video/$sampleId/"))
        assertEquals(sampleId, RutubeProvider.extractVideoId("rutube:video:$sampleId"))
        assertTrue(RutubeProvider.isRutubeIdentifier("https://rutube.ru/video/$sampleId/"))
        assertEquals(1, SmartSearchSanitizer.damerauLevenshteinDistance("moive", "movie"))
    }

    @Test
    fun testSupJavParser_VideoItemAndArtPlayerRegex() {
        val sampleHtml = """
            <div id="video-list">
                <div id="video-1710" class="video-item" itemscope itemtype="https://schema.org/VideoObject">
                    <a href="https://supjav.mom/phim-test-1710.html" itemprop="url">
                        <img data-src="https://supjav.mom/uploads/thumb.jpg" alt="SSIS-123 Test Video Title" />
                    </a>
                    <div class="video-name"><a href="https://supjav.mom/phim-test-1710.html">SSIS-123 Test Video Title</a></div>
                </div>
            </div>
        """.trimIndent()
        val items = com.example.extractor.supjav.SupJavParser.parseVideoCards(sampleHtml, "https://supjav.mom")
        assertEquals(1, items.size)
        assertEquals(com.example.extractor.supjav.SupJavParser.cleanTitle("SSIS-123 Test Video Title", "phim-test-1710"), items[0].title)
        assertEquals("https://supjav.mom/uploads/thumb.jpg", items[0].thumbnailUrl)

        val samplePlayerResponse = """{"success":true,"data":"var art = new Artplayer({ url: 'https:\/\/fqcdn.top\/videos\/388fa95aa970f2a2776ccd3ec6d32129\/index.m3u8' });"}"""
        val m3u8Match = Regex("""url:\s*'([^']+\.m3u8[^']*)'""").find(samplePlayerResponse)
        assertNotNull(m3u8Match)
        val extractedUrl = m3u8Match?.groupValues?.get(1)?.replace("\\/", "/")
        assertEquals("https://fqcdn.top/videos/388fa95aa970f2a2776ccd3ec6d32129/index.m3u8", extractedUrl)
    }

    @Test
    fun testSupJavParser_CleanTitleAndOgImageDetails() {
        val detailHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta property="og:title" content="MIDV-054 Beautiful Actress Scene - SupJav" />
                <meta property="og:image" content="https://supjav.mom/images/midv-054-full.jpg" />
                <title>MIDV-054 Beautiful Actress Scene - SupJav</title>
            </head>
            <body>
                <h1 class="post-title">MIDV-054 Beautiful Actress Scene - SupJav</h1>
                <div class="post-content">
                    <img class="wp-post-image" src="https://supjav.mom/images/midv-054-full.jpg" />
                </div>
            </body>
            </html>
        """.trimIndent()

        val details = com.example.extractor.supjav.SupJavParser.parseVideoDetails(detailHtml, "https://supjav.mom/midv-054.html")
        assertEquals(com.example.extractor.supjav.SupJavParser.cleanTitle("MIDV-054 Beautiful Actress Scene - SupJav", "midv-054"), details.title)
        assertEquals("MIDV-054", details.code)
        assertEquals("https://supjav.mom/images/midv-054-full.jpg", details.thumbnailUrl)
    }
}
