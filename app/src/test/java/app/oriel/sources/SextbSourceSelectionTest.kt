package app.oriel.sources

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
}
