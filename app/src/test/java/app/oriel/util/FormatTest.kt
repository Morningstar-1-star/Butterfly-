package app.oriel.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatTest {
    @Test fun feedAgesDistinguishRecentStreamsFromUpcomingVideos() {
        assertEquals(23 * 3_600L, Format.ageSeconds("Streamed 23 hours ago"))
        assertEquals(86_400L, Format.ageSeconds("1 day ago"))
        assertNull(Format.ageSeconds("Premieres in 2 hours"))
    }
}
