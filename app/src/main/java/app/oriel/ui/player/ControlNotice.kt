package app.oriel.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.oriel.core.extras.SponsorBlock
import app.oriel.playback.PlayerConnection
import app.oriel.ui.components.Glyphs
import app.oriel.ui.haptics.Haptic
import app.oriel.util.Format

/** One thing just done to the video, and the way to undo it. */
private class Undo(val said: String, val short: String?, val action: String?, val dot: Color?, val run: () -> Unit)

/**
 * The one place an undo is offered: a skipped segment, a speed just kept, or where a long seek
 * left from. [tight] shortens it to clear the play button on a small picture.
 */
@Composable
internal fun ControlNotice(connection: PlayerConnection, kept: Float?, undoKept: () -> Unit, tight: Boolean, shown: Boolean, modifier: Modifier = Modifier) {
    val skipped by connection.skipped.collectAsState()
    val left by connection.leftAt.collectAsState()
    val segment = skipped
    val from = left
    val undo = when {
        segment != null -> Undo("Skipped ${SponsorBlock.label(segment.category).lowercase()}", "Undo skip", "Undo", segmentColor(segment.category)) { connection.undoSkip() }
        kept != null -> Undo("Back to ${speedLabel(kept)}", null, null, null, undoKept)
        from != null -> Undo("Back to ${Format.durationMs(from)}", null, null, null) { connection.goBack() }
        else -> null
    }
    // Kept while it leaves.
    val last = remember { arrayOfNulls<Undo>(1) }
    if (undo != null) last[0] = undo
    AnimatedVisibility(
        undo != null && shown, modifier,
        enter = enterMotion(fadeIn() + scaleIn(initialScale = 0.9f)), exit = exitMotion(fadeOut() + scaleOut(targetScale = 0.9f)),
    ) { last[0]?.let { UndoPill(it, tight) } }
}

@Composable
private fun UndoPill(undo: Undo, tight: Boolean) {
    val style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    val short = undo.short.takeIf { tight }
    Box(
        Modifier.heightIn(min = 44.dp).pressClickable(undo.action, haptic = Haptic.Select, onClick = undo.run)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; contentDescription = undo.said },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.clearAndSetSemantics {}.playerGlass(CircleShape).heightIn(min = 38.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (undo.dot != null) Box(Modifier.size(8.dp).background(undo.dot, CircleShape))
            else Icon(Glyphs.SeekBack, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Text(short ?: undo.said, style = style, color = Color.White, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
            if (short == null && undo.action != null) Text(undo.action, style = style.copy(fontWeight = FontWeight.Bold), color = Color.White, maxLines = 1, modifier = Modifier.padding(start = 14.dp))
        }
    }
}
