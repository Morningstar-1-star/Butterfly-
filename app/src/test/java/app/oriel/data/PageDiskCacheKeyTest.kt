package app.oriel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page's key, whatever it holds, names a file inside the cache directory. */
class PageDiskCacheKeyTest {
    @Test fun unsafeKeysStayInsideTheCacheAndDoNotCollide() {
        val keys = listOf("../../shared_prefs/account", "a/b", "a_b", "", "x".repeat(300), "channel:UC fake")
        val names = keys.map { PageDiskCache.fileName(it) }
        assertEquals(keys.size, names.distinct().size)
        for (name in names) {
            assertTrue(name.length in 1..255)
            assertFalse(name, name.contains('/') || name.contains(".."))
        }
    }
}
