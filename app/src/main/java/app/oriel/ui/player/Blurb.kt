package app.oriel.ui.player



/**
 * A video's description taken apart: what it says ([body]), the links its author listed, each
 * with its label, and whatever follows those (credits, gear, tags) as [smallPrint].
 */
data class Blurb(val body: String, val links: List<BlurbLink>, val smallPrint: String)

data class BlurbLink(val label: String, val url: String)

private val URL = Regex("""https?://\S+""")
private val CHAPTER_LINE = Regex("""^\W*(?:\d{1,2}:)?\d{1,2}:\d{2}\b.*""")
private val EDGES = Regex("""^[\s\-–—•►▶→:|()]+|[\s\-–—•►▶→:|()]+$""")
private const val LONGEST_LABEL = 60

/** The label of a line that's only a link and its name, or null for running text. */
private fun linkOf(line: String): BlurbLink? {
    val url = URL.findAll(line).singleOrNull()?.value?.trimEnd('.', ',', ')') ?: return null
    val label = line.replace(url, " ").replace(EDGES, "")
    if (label.length > LONGEST_LABEL) return null
    return BlurbLink(label.ifEmpty { url.substringAfter("://").removePrefix("www.").trimEnd('/') }, url)
}

/** [chapters]: the page lists them as pictures, so the description's own lines of them are left out. */
fun blurb(description: String, chapters: Boolean): Blurb {
    val links = ArrayList<BlurbLink>()
    val before = StringBuilder()
    val after = StringBuilder()
    description.lineSequence().forEach { raw ->
        val line = raw.trim()
        val link = linkOf(line)
        when {
            link != null -> if (links.none { it.url == link.url }) links += link
            chapters && CHAPTER_LINE.matches(line) -> Unit
            else -> (if (links.isEmpty()) before else after).append(raw.trimEnd()).append('\n')
        }
    }
    val body = before.tidy()
    val rest = after.tidy()
    return if (body.isEmpty()) Blurb(rest, links, "") else Blurb(body, links, rest)
}

private fun StringBuilder.tidy(): String = toString().replace(Regex("\n{3,}"), "\n\n").trim()

private const val SHORTEST_LEAD = 24

/** What [description] opens with once its adverts are passed over: a line that holds a link, or stands right above a bare one, is there for the link. */
fun lead(description: String): String {
    val lines = description.lines().map(String::trim)
    fun speaks(i: Int): Boolean {
        val line = lines[i]
        val next = lines.getOrNull(i + 1)?.let(URL::find)
        return line.isNotEmpty() && !URL.containsMatchIn(line) && next?.range?.first != 0 &&
            !line.startsWith('#') && !line.endsWith(':') && !CHAPTER_LINE.matches(line)
    }
    val first = lines.indices.firstOrNull { lines[it].length >= SHORTEST_LEAD && speaks(it) } ?: return ""
    return (first..lines.lastIndex).takeWhile(::speaks).joinToString(" ") { lines[it] }
}

private val BARE_COUNT = Regex("""[\d.,]+\s?\p{L}?""")

/** YouTube sometimes sends the count alone ("1.4K"); then it's given its word. */
fun audience(count: String, live: Boolean): String = if (BARE_COUNT.matches(count)) "$count ${if (live) "watching" else "views"}" else count

private val AGO = Regex("""(\d+)\s+(second|minute|hour|day|week|month|year)s?\s+ago""")
private val UNITS = mapOf("second" to "s", "minute" to "m", "hour" to "h", "day" to "d", "week" to "w", "month" to "mo", "year" to "y")

/** "2 hours ago" as "2h"; null for a date that isn't written that way. */
fun shortAge(relative: String?): String? = relative?.let(AGO::find)?.destructured?.let { (n, unit) -> n + UNITS[unit] }
