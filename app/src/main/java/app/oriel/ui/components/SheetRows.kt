package app.oriel.ui.components

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.motion

// The rows of a glass sheet: words and one control on the sheet itself, hairlines between them. A
// row that has a choice to make opens it in place, under itself, one at a time.

val SHEET_GUTTER = 20.dp

/** Which row of a sheet is open; the sheet provides one, so opening a row closes the last. */
val LocalUnfolded = compositionLocalOf<MutableState<String?>> { mutableStateOf(null) }

@Composable
internal fun quietInk(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.6f else 0.62f)

@Composable
internal fun veil(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.1f else 0.06f)

/** A hairline along the top, from the text's edge. */
@Composable
fun Modifier.rowLine(shown: Boolean = true, inset: Dp = SHEET_GUTTER): Modifier {
    if (!shown) return this
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    return drawBehind { drawRect(line, Offset(inset.toPx(), 0f), size.copy(width = size.width - 2 * inset.toPx(), height = 0.5.dp.toPx())) }
}

@Composable
private fun RowText(title: String, detail: String?, color: Color, modifier: Modifier) = Column(modifier) {
    Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W500), color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp), color = quietInk(), modifier = Modifier.padding(top = 2.dp)) }
}

@Composable
private fun RowIcon(icon: ImageVector) =
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(end = 14.dp).size(20.dp))

/** How tall a sheet's rows stand: less where the whole screen is short. */
internal val LocalRowHeight = compositionLocalOf { 54.dp }

@Composable
private fun Modifier.sheetRow(): Modifier = fillMaxWidth().heightIn(min = LocalRowHeight.current).padding(horizontal = SHEET_GUTTER, vertical = LocalRowHeight.current / 6)

@Composable
fun SheetSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit, detail: String? = null, line: Boolean = true, enabled: Boolean = true) {
    val haptics = rememberHaptics()
    val change = { on: Boolean -> haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff); onChange(on) }
    Row(
        Modifier.rowLine(line).toggleable(checked, enabled = enabled, role = Role.Switch) { change(it) }.graphicsLayer { alpha = if (enabled) 1f else 0.45f }.sheetRow(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, detail, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
        Spacer(Modifier.width(14.dp))
        IosSwitch(checked, enabled, onChange = if (enabled) change else null)
    }
}

/** A row that does something or goes somewhere; [value] says where things stand. */
@Composable
fun SheetRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, detail: String? = null, value: String? = null,
    line: Boolean = true, destructive: Boolean = false, enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, icon: ImageVector? = null,
) {
    val haptics = rememberHaptics()
    Row(
        modifier.rowLine(line).clickable(enabled = enabled, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.graphicsLayer { alpha = if (enabled) 1f else 0.45f }.sheetRow(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { RowIcon(it) }
        RowText(title, detail, if (destructive) DestructiveRed else MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
        value?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = quietInk(), maxLines = 1, modifier = Modifier.padding(start = 12.dp)) }
        trailing?.let { Spacer(Modifier.width(12.dp)); it() }
    }
}

/** A row that shows its [value] and opens [content] under itself when tapped. */
@Composable
fun SheetUnfold(title: String, value: String, detail: String? = null, line: Boolean = true, icon: ImageVector? = null, content: @Composable () -> Unit) {
    val haptics = rememberHaptics()
    val open = LocalUnfolded.current
    val here = open.value == title
    val turn = animateFloatAsState(if (here) -90f else 90f, motion(Sp.Snappy.unit), label = "unfold")
    val reduce = LocalReduceAnimation.current
    Column(Modifier.rowLine(line)) {
        Row(
            Modifier.clickable(role = Role.Button) { haptics.play(Haptic.Tap); open.value = if (here) null else title }
                .semantics { stateDescription = if (here) "Open" else "Closed" }.sheetRow(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let { RowIcon(it) }
            RowText(title, detail, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.bodyLarge, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
            Icon(OrielIcons.Chevron, null, tint = quietInk(), modifier = Modifier.padding(start = 6.dp).size(13.dp).graphicsLayer { rotationZ = turn.value })
        }
        AnimatedVisibility(
            here,
            enter = if (reduce) fadeIn() else expandVertically(Sp.Page.spec()) + fadeIn(),
            exit = if (reduce) fadeOut() else shrinkVertically(Sp.Page.spec()) + fadeOut(),
        ) { Box(Modifier.fillMaxWidth().padding(start = SHEET_GUTTER, end = SHEET_GUTTER, bottom = 12.dp)) { content() } }
    }
}

/** [SheetUnfold] over a handful of options as chips. */
@Composable
fun <T> SheetChoice(title: String, options: List<T>, selected: T, label: (T) -> String, detail: String? = null, line: Boolean = true, onSelect: (T) -> Unit) =
    SheetUnfold(title, label(selected), detail, line) {
        ChipFlow { options.forEach { o -> ChoiceChip(label(o), o == selected) { onSelect(o) } } }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipFlow(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

/** One option of several as a pill, the page's ink when it's the chosen one; [multi] when each stands alone. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, multi: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val on = animateFloatAsState(if (selected) 1f else 0f, motion(Sp.Snappy.unit), label = "chip")
    val ink = MaterialTheme.colorScheme.onSurface
    val rest = veil()
    val tap = { haptics.play(Haptic.Select); onClick() }
    Box(
        Modifier
            .then(
                if (multi) Modifier.toggleable(selected, null, TilePress, enabled, role = Role.Checkbox) { tap() }
                else Modifier.selectable(selected, null, TilePress, enabled, Role.RadioButton, tap),
            )
            .graphicsLayer { alpha = if (enabled) 1f else 0.35f }
            .heightIn(min = 40.dp).clip(CircleShape)
            .drawBehind {
                drawRect(rest)
                drawRect(ink, alpha = on.value.coerceIn(0f, 1f))
            }
            .padding(horizontal = 15.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = if (selected) MaterialTheme.colorScheme.surface else ink, maxLines = 1)
    }
}

/** A small heading between runs of rows. */
@Composable
fun SheetLabel(text: String, modifier: Modifier = Modifier) =
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = quietInk(),
        modifier = modifier.padding(start = SHEET_GUTTER, end = SHEET_GUTTER, top = 18.dp, bottom = 6.dp).semantics { heading() },
    )

/** Running text on a sheet. */
@Composable
fun SheetNote(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = quietInk(), modifier = modifier.padding(horizontal = SHEET_GUTTER, vertical = 8.dp))

/** A glyph in a quiet disc: a sheet's ✕, or its way back. */
@Composable
internal fun SheetCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, glyph: Dp, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(Modifier.size(44.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(veil()), contentAlignment = Alignment.Center) {
            Icon(icon, description, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(glyph))
        }
    }
}

/** What a sheet offers to do as bare words, side by side. */
@Composable
fun SheetActions(actions: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    ChipFlow(modifier.padding(horizontal = SHEET_GUTTER - 10.dp, vertical = 6.dp)) {
        actions.forEach { (label, onClick) ->
            Box(
                Modifier.heightIn(min = 44.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface) }
        }
    }
}
