package app.oriel.ui

import app.oriel.ui.player.BlurbLink
import app.oriel.ui.player.blurb
import app.oriel.ui.player.lead
import org.junit.Assert.assertEquals
import org.junit.Test

class BlurbTest {
    private val text = """
        We built a cabin over one winter.

        0:00 The plan
        4:20 The roof

        The drawings: https://example.com/drawings
        https://www.example.com/tools/
        Read https://example.com/essay before you start, it is the longest and the most useful thing on this list.
        Music by a friend.
    """.trimIndent()

    @Test fun takesTheAuthorsLinksOut() {
        val b = blurb(text, chapters = true)
        assertEquals("We built a cabin over one winter.", b.body)
        assertEquals(listOf(BlurbLink("The drawings", "https://example.com/drawings"), BlurbLink("example.com/tools", "https://www.example.com/tools/")), b.links)
        assertEquals("Read https://example.com/essay before you start, it is the longest and the most useful thing on this list.\nMusic by a friend.", b.smallPrint)
    }

    @Test fun keepsChapterLinesThePageHasNoPicturesFor() =
        assertEquals("We built a cabin over one winter.\n\n0:00 The plan\n4:20 The roof", blurb(text, chapters = false).body)

    @Test fun wordsAfterTheLinksAreTheBodyWhenThereAreNoneBefore() =
        assertEquals("Hello there.", blurb("Shop: https://example.com\nHello there.", chapters = false).body)

    @Test fun leadPassesOverAdverts() {
        assertEquals("We built a cabin over one winter.", lead(text))
        assertEquals(
            "In this video we test the saw on oak. It went badly.",
            lead("Get 7 days free of the best saw there is\nhttps://example.com/saw\n\nMy links, all in one place:\nUse code CABIN at https://example.com\n#cabin #saw #winter #woodwork\n\nIn this video we test the saw on oak.\nIt went badly.\n0:00 The plan and the saw we chose"),
        )
        assertEquals("", lead("Shop: https://example.com"))
    }
}
