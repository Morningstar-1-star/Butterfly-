package app.oriel.update

/** One line of release notes, its words in runs that are strong or not. */
data class NoteLine(val kind: Kind, val runs: List<Run>) {
    enum class Kind { HEADING, BULLET, TEXT }
    data class Run(val text: String, val strong: Boolean = false)

    val text: String get() = runs.joinToString("") { it.text }
}

/** GitHub's release notes as the app shows them: what changed, without the files and their checksums. */
object ReleaseNotes {
    private val HEADING = Regex("^#{1,6}\\s+(.*?)\\s*#*$")
    private val BULLET = Regex("^\\s*[-*+]\\s+(.*)$")
    private val STRONG = Regex("(\\*\\*|__)(.+?)\\1")
    private val PICTURE = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val EMPHASIS = Regex("(?<![\\w*])[*_]([^*_\\s][^*_]*?)[*_](?![\\w*])")

    /** Where the release workflow's own part starts; the second is how it began up to 1.0.0-beta.11. */
    private val FILES = Regex("^(#{1,6}\\s+Downloads?\\s*$|Most phones: )", RegexOption.IGNORE_CASE)

    fun parse(markdown: String): List<NoteLine> {
        val lines = ArrayList<Pair<NoteLine.Kind, String>>()
        var joins = false
        var fenced = false
        for (raw in markdown.replace("\r\n", "\n").replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "").lineSequence()) {
            if (raw.trimStart().startsWith("```")) { fenced = !fenced; joins = false; continue }
            if (fenced) continue
            if (FILES.containsMatchIn(raw)) break
            val line = raw.replace(PICTURE, "").trimEnd()
            val heading = HEADING.matchEntire(line)
            val bullet = BULLET.matchEntire(line)
            when {
                line.isBlank() -> joins = false
                heading != null -> { lines += NoteLine.Kind.HEADING to heading.groupValues[1]; joins = false }
                bullet != null -> { lines += NoteLine.Kind.BULLET to bullet.groupValues[1]; joins = true }
                // A paragraph or a bullet wrapped in the source is one line here.
                joins -> lines[lines.lastIndex] = lines.last().let { (kind, text) -> kind to "$text ${line.trim()}" }
                else -> { lines += NoteLine.Kind.TEXT to line.trim(); joins = true }
            }
        }
        return lines.map { (kind, text) -> NoteLine(kind, runs(text)) }.filter { it.text.isNotBlank() }.let { if (titled(it)) it.drop(1) else it }
    }

    /** Whether they open with "What's new", which is said above them. */
    private fun titled(lines: List<NoteLine>) =
        lines.firstOrNull()?.takeIf { it.kind == NoteLine.Kind.HEADING }?.text?.replace('’', '\'').equals("What's new", ignoreCase = true)

    private fun runs(text: String): List<NoteLine.Run> = buildList {
        var at = 0
        for (m in STRONG.findAll(text)) {
            if (m.range.first > at) add(NoteLine.Run(plain(text.substring(at, m.range.first))))
            add(NoteLine.Run(plain(m.groupValues[2]), strong = true))
            at = m.range.last + 1
        }
        if (at < text.length) add(NoteLine.Run(plain(text.substring(at))))
    }

    private fun plain(text: String) = text.replace(LINK, "$1").replace(EMPHASIS, "$1").replace("`", "")

    /** The start of every section, so a known issue at the end of long notes isn't what's cut; all of short ones. */
    fun brief(lines: List<NoteLine>): List<NoteLine> {
        if (lines.size <= SHORT) return lines
        var room = FIRST
        return lines.filterIndexed { i, line ->
            if (line.kind == NoteLine.Kind.HEADING) { if (i > 0) room = REST; true } else room-- > 0
        }
    }

    /** What came out after [from] up to [to], newest first; betas only when [betas] or when it's [to] itself. */
    fun between(releases: List<Release>, from: SemVer, to: SemVer, betas: Boolean): List<Release> = releases
        .filter { it.semVer > from && it.semVer <= to && (betas || !it.prerelease || it.semVer == to) }
        .sortedByDescending { it.semVer }

    private const val SHORT = 9
    private const val FIRST = 4
    private const val REST = 2
}
