package app.oriel.sources

import app.oriel.ui.components.hasInlinePreview
import com.example.extractor.OlaMoviesProvider
import com.example.extractor.sextb.SextbParser
import com.example.extractor.sextb.SextbResolver
import com.example.extractor.supjav.SupJavEmbedResolvers
import com.example.util.JsUnpacker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SextbSourceSelectionTest {
    @Test
    fun watchPageUrlIsNeverExposedAsPlayableAutoStream() {
        assertFalse(
            OnDeviceSources.shouldAddVideoUrlFallback(
                providerId = "sextb",
                videoUrl = "https://sextb.net/gk3jkmidd",
            ),
        )
        assertFalse(
            OnDeviceSources.shouldAddVideoUrlFallback(
                providerId = "sextb",
                videoUrl = "https://media.example.com/master.m3u8",
            ),
        )
        assertFalse(
            OnDeviceSources.shouldAddVideoUrlFallback(
                providerId = "other",
                videoUrl = "https://cdn.sextb.net/watch/preview.mp4",
            ),
        )
        assertTrue(
            OnDeviceSources.shouldAddVideoUrlFallback(
                providerId = "other",
                videoUrl = "https://media.example.com/video.mp4",
            ),
        )
    }

    @Test
    fun shortPlaylistIsRejectedAgainstFullFeatureRuntime() {
        // 2:31:01 page runtime versus a 1:48 preview playlist.
        assertFalse(OnDeviceSources.isLikelyFullLength(9_061L, 108))
        assertTrue(OnDeviceSources.isLikelyFullLength(9_061L, 9_000))
    }

    @Test
    fun invalidPlaylistIsRejectedButUnknownDurationIsKept() {
        assertFalse(OnDeviceSources.isLikelyFullLength(9_061L, -1))
        assertTrue(OnDeviceSources.isLikelyFullLength(9_061L, null))
        assertTrue(OnDeviceSources.isLikelyFullLength(null, 108))
        // Short-form videos are not subject to the feature-length filter.
        assertTrue(OnDeviceSources.isLikelyFullLength(300L, 108))
    }

    @Test
    fun jsUnpackerDecodesMultiplePackedBlocksAndEscapedQuotes() {
        val b1 = "eval(function(p,a,c,k,e,d){return p}('0 1={\\'2\\':\\'3://4.5/6/7.8\\'};',9,9,'var|links|hls2|https|audinifer|com|stream|master|m3u8'.split('|'),0,{}))"
        val b2 = "eval(function(p,a,c,k,e,d){return p}('0 1={\"2\":\"3://4.5/6/7.8\"};',9,9,'var|alt|hls4|https|flaswish|com|hls|index|m3u8'.split('|'),0,{}))"
        val unpacked = JsUnpacker.unpack("$b1\n$b2")
        assertTrue(unpacked.contains("'hls2':'https://audinifer.com/stream/master.m3u8'"))
        assertTrue(unpacked.contains("\"hls4\":\"https://flaswish.com/hls/index.m3u8\""))
    }

    @Test
    fun streamWishAndVidHideHelperExtractsHlsKeysRelativePathsAndSkipsPreviews() {
        val script = """
            var links = {
                "hls3": "https://cdn.example.com/trailer/preview.m3u8",
                "hls2": "/stream/abc/master.m3u8?t=1&amp;e=2",
                "hls4": "https:\/\/edge.example.com\/u\/vid\/playlist.txt?sig=xyz"
            };
        """.trimIndent()
        val found = SupJavEmbedResolvers.extractSourcesFromPlayerScript(
            rawText = script,
            baseUrl = "https://audinifer.com/v/abc",
            headers = emptyMap(),
            providerLabel = "VidHide/StreamHG",
        )
        assertEquals(2, found.size)
        assertEquals("https://edge.example.com/u/vid/playlist.txt?sig=xyz", found[0].url)
        assertEquals("https://audinifer.com/stream/abc/master.m3u8?t=1&e=2", found[1].url)
        assertTrue(found.all { it.isHls })
    }

    @Test
    fun f4ApiJsonResolvesRelativeSrcAndReportsAutoQualityWhenUnlabelled() {
        val parsed = SextbResolver.extractF4SourcesFromApiJson(
            jsonBody = """{"src":"/u/token/playlist.txt","type":"hls"}""",
            finalEmbedUrl = "https://2vgrzhtc.f4splay.vip/e/abc",
        )
        assertEquals(1, parsed.size)
        assertEquals("https://2vgrzhtc.f4splay.vip/u/token/playlist.txt", parsed[0].url)
        assertTrue(parsed[0].isHls)
        assertEquals("Auto", parsed[0].quality)
    }

    @Test
    fun masterPlaylistParserSelectsHighestResolutionVariant() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4200000,RESOLUTION=1280x720
            720/index.m3u8
        """.trimIndent()
        val info = OnDeviceSources.parseMasterPlaylistInfo(master, "https://cdn.example.com/v/master.m3u8")
        assertEquals("720p", info.qualityLabel)
        assertEquals("https://cdn.example.com/v/720/index.m3u8", info.bestVariantUrl)
    }

    @Test
    fun buttonPriorityHandlesNumberedLabelsAndFiltersVipAndTrailers() {
        assertTrue(SextbResolver.buttonPriorityRank("ST1") < SextbResolver.buttonPriorityRank("SW1"))
        assertTrue(SextbResolver.buttonPriorityRank("SW1") < SextbResolver.buttonPriorityRank("DD1"))
        assertTrue(SextbResolver.buttonPriorityRank("DD1") < SextbResolver.buttonPriorityRank("FL2"))
        assertTrue(SextbResolver.buttonPriorityRank("FL2") < SextbResolver.buttonPriorityRank("F4HD"))
        assertEquals(4, SextbResolver.buttonPriorityRank("F4HD"))
        assertEquals(50, SextbResolver.buttonPriorityRank("VIP1"))
        assertEquals(99, SextbResolver.buttonPriorityRank("Trailer"))
        assertEquals(9_061L, SextbParser.parseIsoDurationSeconds("PT2H31M1S"))
    }

    @Test
    fun olaMoviesImdbExtractionIgnoresUnrelatedSidebarIds() {
        // Bare page HTML / trending sidebar containing Spider-Man tt22084616 must never be picked.
        assertEquals(
            "",
            OlaMoviesProvider.extractScopedImdbId(
                posterUrl = "https://cdn.example.com/posters/generic.jpg",
                scopedLinksHtml = "",
                releaseJson = """{"kind":"release","heading":"1080p WEB-DL"}""",
            ),
        )
        assertEquals(
            "tt1375666",
            OlaMoviesProvider.extractScopedImdbId(
                posterUrl = "https://images.metahub.space/posters/tt1375666/img",
                scopedLinksHtml = "https://www.imdb.com/title/tt22084616/",
                releaseJson = "",
            ),
        )
        assertEquals(
            "tt0816692",
            OlaMoviesProvider.extractScopedImdbId(
                posterUrl = "",
                scopedLinksHtml = """<a href="https://www.imdb.com/title/tt0816692/">IMDb</a>""",
                releaseJson = "",
            ),
        )
    }

    @Test
    fun tmdbCandidateScoringRejectsUnrelatedPopularMovies() {
        val unrelated = MovieStreamFallback.scoreTmdbCandidate(
            queryTitle = "Inception",
            candidateTitle = "Spider-Man: Brand New Day",
            originalTitle = "Spider-Man: Brand New Day",
            candidateType = "movie",
            wantType = "movie",
            candidateYear = 2026,
            wantYear = 2010,
        )
        val exact = MovieStreamFallback.scoreTmdbCandidate(
            queryTitle = "Inception",
            candidateTitle = "Inception",
            originalTitle = "Inception",
            candidateType = "movie",
            wantType = "movie",
            candidateYear = 2010,
            wantYear = 2010,
        )
        assertTrue(unrelated < 50)
        assertTrue(exact >= 120)
    }

    @Test
    fun inlineSwipePreviewEnabledOnlyWhenSupported() {
        assertFalse(hasInlinePreview(emptyList(), null))
        assertFalse(hasInlinePreview(listOf("https://cdn.example.com/single.jpg"), ""))
        assertTrue(hasInlinePreview(listOf("https://cdn.example.com/1.jpg", "https://cdn.example.com/2.jpg"), null))
        assertTrue(hasInlinePreview(emptyList(), "https://cdn.example.com/preview.mp4"))
    }
}
