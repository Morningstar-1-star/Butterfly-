package app.oriel.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
    private fun shape(lines: List<NoteLine>) = lines.map { it.kind.name.first() + " " + it.text }

    @Test fun markdownBecomesLines() {
        val md = "## What’s new\r\n\r\n- **Faster** start, see [the issue](https://github.com/khush2003/oriel/issues/1)\n  and more\n* `Shorts` *resume*\n\n## Fixes ##\nOne line\nof words\n\nAnother"
        val lines = ReleaseNotes.parse(md)
        assertEquals(listOf("B Faster start, see the issue and more", "B Shorts resume", "H Fixes", "T One line of words", "T Another"), shape(lines))
        assertEquals(listOf(NoteLine.Run("Faster", strong = true), NoteLine.Run(" start, see the issue and more")), lines.first().runs)
    }

    @Test fun theFilesAndTheirChecksumsAreLeftOut() {
        val files = "Most phones: **arm64-v8a**.\n\nSHA-256 of each file:\n\n```\nabc  Oriel.apk\n```"
        assertEquals(listOf("B New"), shape(ReleaseNotes.parse("- New\n\n$files")))
        assertEquals(listOf("B New"), shape(ReleaseNotes.parse("- New\n\n## Download\n\n$files")))
        assertTrue(ReleaseNotes.parse(files).isEmpty())
    }

    @Test fun longNotesKeepTheStartOfEverySection() {
        val md = (1..8).joinToString("\n") { "- New $it" } + "\n## Fixes\n- F1\n- F2\n- F3\n## Known issues\n- K1"
        assertEquals(
            listOf("B New 1", "B New 2", "B New 3", "B New 4", "H Fixes", "B F1", "B F2", "H Known issues", "B K1"),
            shape(ReleaseNotes.brief(ReleaseNotes.parse(md))),
        )
        val short = ReleaseNotes.parse("- One\n- Two")
        assertEquals(short, ReleaseNotes.brief(short))
    }

    @Test fun passedOverReleasesAreTheOnesBetween() {
        val all = listOf("1.0.0", "1.2.0-beta.1", "1.1.0", "1.2.0", "1.3.0-beta.1").map { Release("v$it", it, '-' in it, "", emptyList()) }
        fun between(from: String, to: String, betas: Boolean) = ReleaseNotes.between(all, SemVer.parse(from)!!, SemVer.parse(to)!!, betas).map { it.version }
        assertEquals(listOf("1.2.0", "1.1.0"), between("1.0.0", "1.2.0", betas = false))
        assertEquals(listOf("1.2.0", "1.2.0-beta.1", "1.1.0"), between("1.0.0", "1.2.0", betas = true))
        assertEquals(listOf("1.3.0-beta.1", "1.2.0"), between("1.1.0", "1.3.0-beta.1", betas = false))
    }
}
