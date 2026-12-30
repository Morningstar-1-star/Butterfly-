package app.oriel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** How a home made on the device goes on past its first page. */
class HomeSeedsTest {
    @Test fun resumingAPageSkipsPreviouslyUsedSeeds() {
        val original = HomeSeeds(listOf("a", "b", "c", "d"), listOf("old"))
        val seeds = HomeSeeds.read(original.token!!)
        assertEquals(listOf("a", "b", "c"), seeds.now)
        assertEquals(listOf("d", "new"), seeds.after(listOf("new")).now)
        assertEquals(listOf("d"), seeds.after(listOf("old")).now)
        val last = seeds.after(listOf("a"))
        assertEquals(listOf("d"), last.now)
        assertNull(last.after(listOf("d")).token)
    }

    @Test fun theTokenStopsGrowingAsMorePagesArrive() {
        var seeds = HomeSeeds(listOf("s"), emptyList())
        fun advance(from: Int): Int {
            repeat(100) { page -> seeds = seeds.after(List(60) { "v${from + page}-$it" }) }
            return seeds.token!!.length
        }
        val length = advance(100)
        assertEquals(length, advance(200))
    }
}
