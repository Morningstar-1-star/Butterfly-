package app.oriel.ui.player

import app.oriel.core.Cue

/** A few captions run together into something to read, from the first one's start. */
internal data class TranscriptLine(val startMs: Long, val text: String)

private const val PAUSE_MS = 2_500L
private const val ENOUGH = 70
private const val PLENTY = 190

/** Captions as running text: a line ends at a pause, at a sentence's end once it's long enough, or when it's as long as reads well. */
internal fun transcriptLines(cues: List<Cue>): List<TranscriptLine> {
    val lines = ArrayList<TranscriptLine>()
    val words = StringBuilder()
    var start = 0L
    var end = 0L
    var last = ""
    fun finish() {
        if (words.isNotEmpty()) lines += TranscriptLine(start, words.toString())
        words.clear()
    }
    for (cue in cues) {
        val text = cue.text.replace(SPACES, " ").trim()
        // Automatic captions repeat a line as they roll it up; one said twice comes after the first is over.
        if (text.isEmpty() || (text == last && cue.startMs < end)) continue
        if (cue.startMs - end > PAUSE_MS || breaks(words, text)) finish()
        if (words.isEmpty()) start = cue.startMs else words.append(' ')
        words.append(text)
        end = cue.endMs
        last = text
    }
    finish()
    return lines
}

/** Whether [next] starts a line of its own after [words]. */
private fun breaks(words: CharSequence, next: String): Boolean {
    val sentence = words.length >= ENOUGH && words.last() in ".?!…。？！"
    val speaker = next.startsWith(">>") || next.startsWith("- ")
    return sentence || speaker || words.length + next.length > PLENTY
}

private val SPACES = Regex("\\s+")
