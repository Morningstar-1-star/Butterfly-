package app.oriel.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

/** Live (-Plive=true): YouTube applies both filters together. */
class SearchFiltersLiveTest {
    @Test fun combinedFiltersApply() = runBlocking {
        assumeLive()
        val yt = YouTube().apply { setLocale("US", "en") }
        val plain = yt.search("lofi").filters
        val week = plain.first { it.label == "This week" }
        val videos = plain.first { it.label == "Videos" }
        val both = yt.search("lofi", SearchParams.combine(listOf(week.params!!, videos.params!!)))
        val on = both.filters.filter { it.selected }.map { it.label }
        assertTrue("This week" in on && "Videos" in on, "both filters applied: $on")
    }
}
