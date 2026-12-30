package app.oriel.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.toPx
import app.oriel.ui.components.veil
import app.oriel.ui.theme.TilePress

private val LINK = Regex("""https?://[^\s)]+|(?<![\d:])(?:\d{1,2}:)?\d{1,2}:\d{2}(?![\d:])""")

/** A timestamp as milliseconds: "1:02:03". */
private fun millis(stamp: String): Long = stamp.split(':').fold(0L) { acc, p -> acc * 60 + p.toLong() } * 1000

/** The moments [text] points at, in the order it names them. */
fun moments(text: String): List<Long> = LINK.findAll(text).map { it.value }.filterNot { it.startsWith("http") }.map(::millis).toList()

/** [text] with its URLs and timestamps tappable: a timestamp seeks, a link opens in-app when it can. */
fun linkify(text: String, color: Color, onTime: (Long) -> Unit, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    var last = 0
    val style = TextLinkStyles(SpanStyle(color = color, fontWeight = FontWeight.W600))
    LINK.findAll(text).forEach { m ->
        append(text.substring(last, m.range.first))
        val value = m.value
        val open = LinkInteractionListener { if (value.startsWith("http")) onLink(value) else onTime(millis(value)) }
        withLink(LinkAnnotation.Clickable(value, style, open)) { append(value) }
        last = m.range.last + 1
    }
    append(text.substring(last))
}

/** Where [LinkedText]'s timestamps lead, and its links. */
@Immutable
class TextTaps(val onTime: (Long) -> Unit, val onLink: (String) -> Unit)

/**
 * Words with their timestamps set as small chips and their links tappable, folded to
 * [foldAt] lines with More to open the rest.
 */
@Composable
fun LinkedText(text: String, taps: TextTaps, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, foldAt: Int = Int.MAX_VALUE) {
    val ink = MaterialTheme.colorScheme.onSurface
    val chip = veil()
    val words = remember(text, ink, taps) { linkify(text, ink, taps.onTime, taps.onLink) }
    val stamps = remember(words) { words.getLinkAnnotations(0, words.length).filterNot { (it.item as LinkAnnotation.Clickable).tag.startsWith("http") }.map { it.start until it.end } }
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var folded by remember(text) { mutableStateOf(false) }
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    Column(modifier) {
        Text(
            words, style = style, color = ink, maxLines = if (open) Int.MAX_VALUE else foldAt, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (stamps.isNotEmpty()) laid = it; if (!open) folded = it.hasVisualOverflow },
            modifier = if (stamps.isEmpty()) Modifier else Modifier.drawBehind { laid?.let { drawChips(it, stamps, chip) } },
        )
        if (folded && !open) {
            Text(
                "More", style = MaterialTheme.typography.labelLarge, color = quietInk(),
                modifier = Modifier.clickable(null, TilePress, role = Role.Button) { open = true }.padding(top = 4.dp, bottom = 8.dp, end = 16.dp),
            )
        }
    }
}

private fun DrawScope.drawChips(laid: TextLayoutResult, stamps: List<IntRange>, color: Color) {
    val out = 4.dp.toPx()
    val round = CornerRadius(8.dp.toPx())
    stamps.forEach { r ->
        if (r.last >= laid.layoutInput.text.length || laid.getLineForOffset(r.last) >= laid.lineCount) return@forEach
        val from = laid.getBoundingBox(r.first)
        val to = laid.getBoundingBox(r.last)
        val left = minOf(from.left, to.left) - out
        drawRoundRect(color, Offset(left, from.top), Size(maxOf(from.right, to.right) + out - left, from.height), round)
    }
}
