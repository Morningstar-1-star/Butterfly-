package app.oriel.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.ui.glass.GLASS_EDGE_WIDTH
import app.oriel.ui.glass.glassEdgeColor
import app.oriel.ui.glass.paneGlass
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalLiquidGlassEnabled
import app.oriel.ui.theme.LocalReduceBlur
import app.oriel.ui.theme.accent

// Pages made of glass panes: Settings is a control pane, not a list. A pane can't sample the page
// it's part of (the page is the backdrop the bars bend), so its glass is drawn: a translucent
// sheet with a lit rim over the page's wash. Under Reduce transparency it's a solid surface.

// One corner for panes and tiles, and the one that nests in it, so nothing reads as a pill beside a card.
val PaneShape = RoundedCornerShape(28.dp)

/**
 * The colour behind a page of panes: the accent as a glow from the top, with its neighbour on the
 * colour wheel beside it. One family of colour, gone by half way down, so the controls sit on calm.
 */
fun DrawScope.drawWash(accent: Color, dark: Boolean, strength: Float) {
    if (strength <= 0f) return
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(accent.toArgb(), it) }
    // A grey accent has no hue to turn; it washes as a cool grey.
    val tinted = hsv[1] > 0.12f
    fun turned(by: Float) = if (tinted) Color.hsv((hsv[0] + by + 360f) % 360f, (hsv[1] * 1.05f).coerceAtMost(1f), 1f) else Color(0xFF8E9BB8)
    fun blob(color: Color, x: Float, y: Float, radius: Float, alpha: Float) = drawRect(
        Brush.radialGradient(listOf(color.copy(alpha = (alpha * strength).coerceAtMost(0.9f)), Color.Transparent), center = Offset(size.width * x, size.height * y), radius = size.width * radius),
    )
    blob(turned(-10f), 0.08f, -0.04f, 1.0f, if (dark) 0.28f else 0.34f)
    blob(turned(-52f), 1.02f, 0.06f, 0.95f, if (dark) 0.24f else 0.28f)
    // Fainter down the page: glass with nothing behind it is only grey.
    blob(turned(-34f), 1.0f, 0.58f, 0.9f, if (dark) 0.11f else 0.13f)
    blob(turned(-4f), -0.05f, 0.92f, 0.95f, if (dark) 0.10f else 0.12f)
}

/** Drawn glass: a thin sheet, brighter at its top edge where light catches it. */
@Composable
fun Modifier.glassPane(shape: Shape = PaneShape): Modifier {
    val dark = LocalIsDark.current
    val solid = LocalReduceBlur.current
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val top = if (solid) surface else if (dark) Color.White.copy(alpha = 0.085f) else Color.White.copy(alpha = 0.72f)
    val bottom = if (solid) surface else if (dark) Color.White.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.64f)
    // With liquid glass, the bars' rim light and shadow; frosted, a plain veil and hairline, as the bars are then.
    val lit = if (solid || shape !is CornerBasedShape) null else paneGlass(shape, if (dark) Color.White.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.52f))
    return lit ?: clip(shape)
        .drawBehind { drawRect(Brush.verticalGradient(listOf(top, bottom))) }
        .then(if (solid) Modifier else Modifier.gloss(shape))
}

/** Whether what's composed sits on a glass card (a sheet, an alert): grouped rows there take the glass finish. */
val LocalOnGlass = staticCompositionLocalOf { false }

/**
 * The light on a glass edge, from the upper left: bright at that corner, nearly gone along the
 * sides, and caught again at the far one, as the tab bar's rim is. An even outline reads as a
 * box; this reads as a surface with light on it.
 */
@Composable
internal fun glossRim(): List<Color> =
    if (LocalIsDark.current) listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.07f), Color.White.copy(alpha = 0.04f), Color.White.copy(alpha = 0.20f))
    else listOf(Color.White, Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.35f), Color.White.copy(alpha = 0.9f))

/** The glass finish over a surface already filled and clipped to [shape]: a sheen across its top and the lit rim. */
@Composable
fun Modifier.gloss(shape: Shape): Modifier {
    // Frosted glass has no rim light anywhere in the app: the hairline alone.
    if (!LocalLiquidGlassEnabled.current) return border(GLASS_EDGE_WIDTH, glassEdgeColor(), shape)
    val rim = glossRim()
    val sheen = Color.White.copy(alpha = if (LocalIsDark.current) 0.055f else 0.30f)
    return drawWithContent {
        drawRect(Brush.verticalGradient(listOf(sheen, Color.Transparent), endY = size.height * 0.6f))
        drawContent()
        // Half the stroke falls outside the clip, so the rim that shows is half this wide.
        drawOutline(shape.createOutline(size, layoutDirection, this), Brush.linearGradient(rim, Offset.Zero, Offset(size.width, size.height)), style = Stroke(2.dp.toPx()))
    }
}

// The mockup's type, set here rather than taken from the app's scale: a tile's label is smaller
// and heavier than body text, and its state smaller again.
@Composable internal fun paneType(size: Float, weight: Int, line: Float = size * 1.25f): TextStyle =
    MaterialTheme.typography.bodyMedium.copy(fontSize = size.sp, fontWeight = FontWeight(weight), lineHeight = line.sp, letterSpacing = (-0.1).sp)

@Composable internal fun dim(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.58f else 0.55f)

/** A glyph in a soft disc, as the account card's actions wear theirs: what every row and tile leads with. */
@Composable
fun GlyphDisc(icon: ImageVector, size: Dp = 40.dp, tint: Color = MaterialTheme.colorScheme.onSurface) {
    val disc = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.09f else 0.06f)
    Box(Modifier.size(size).clip(RoundedCornerShape(50)).drawBehind { drawRect(disc) }, contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.54f))
    }
}
