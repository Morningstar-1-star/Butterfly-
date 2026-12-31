/*
 * The glass rendering itself is Kyant0/backdrop (Apache-2.0), vendored at
 * [app.oriel.ui.glass.backdrop]. This integration glue is adapted from
 * BitChord's LiquidGlass.kt (GPL-3.0), itself from EchoMusicApp/Echo-Music's
 * GlassEffectConfig (GPL-3.0).
 */
package app.oriel.ui.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.oriel.ui.glass.backdrop.Backdrop
import app.oriel.ui.glass.backdrop.backdrops.emptyBackdrop
import app.oriel.ui.glass.backdrop.drawBackdrop
import app.oriel.ui.glass.backdrop.effects.InnerLens
import app.oriel.ui.glass.backdrop.effects.blur
import app.oriel.ui.glass.backdrop.effects.colorControls
import app.oriel.ui.glass.backdrop.effects.lens
import app.oriel.ui.glass.backdrop.highlight.Highlight
import app.oriel.ui.glass.backdrop.highlight.HighlightStyle
import app.oriel.ui.glass.backdrop.shadow.Shadow
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalLiquidGlassEnabled
import app.oriel.ui.theme.LocalReduceBlur

/** The page content (recorded once per frame) that every glass surface samples. */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** RenderEffect on a RenderNode: Android 12 and up. Lens refraction needs 13 (RuntimeShader). */
fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

/**
 * A thickness of glass: how far its edge bends the page and over what width, how deep the page is
 * blurred behind it, and how much of the page's own tone lies on top (light needs more to read on).
 */
private class Glass(val bend: Dp, val bezel: Dp, val frost: Dp, private val tint: Float, private val lightTint: Float) {
    fun color(dark: Boolean) = if (dark) Color(0xFF0E0E10).copy(alpha = tint) else Color(0xFFF9F9F9).copy(alpha = lightTint)
}

// High-clarity Apple-style liquid glass: crisp 0.5x backdrop scale, lighter transparent tint, tight optical frost, vibrant refraction.
private val BAR_GLASS = Glass(bend = 26.dp, bezel = 18.dp, frost = 1.0.dp, tint = 0.13f, lightTint = 0.26f)
private val CIRCLE_GLASS = Glass(bend = 20.dp, bezel = 14.dp, frost = 0.8.dp, tint = 0.10f, lightTint = 0.22f)
/** Read from rather than tapped: deeper frost & contrast so sheets (Comments, About, Settings) read effortlessly. */
private val PANEL_GLASS = Glass(bend = 28.dp, bezel = 22.dp, frost = 10.dp, tint = 0.52f, lightTint = 0.62f)

/** Half-scale backdrop eliminates blocky/muddy glass refraction while staying light on GPU/battery. */
private const val GLASS_RESOLUTION_SCALE = 0.50f

/** Vivid saturation boost inside optical glass gives Apple-style liquid refraction depth. */
private const val GLASS_SATURATION = 1.85f

/** The hairline along every floating surface, and what stands in for the rim where glass isn't drawn. */
val GLASS_EDGE_WIDTH = 0.5.dp

/** The edge's colour: white on dark, and black on light, where a white hairline vanishes against the page. */
@Composable
fun glassEdgeColor(): Color = if (LocalIsDark.current) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f)

/** Black or white off the theme's luminance: the only tint that holds against arbitrary content behind glass. */
@Composable
fun glassContentColor(): Color = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color.Black else Color.White

/** What a glass surface falls back to: the theme surface, nearly opaque, plus the edge. */
@Composable
fun glassFallbackColor(): Color = MaterialTheme.colorScheme.surface.copy(alpha = if (LocalReduceBlur.current) 1f else 0.94f)

/** The frosted material that stands in for glass when it's off: a deep blur under the surface colour, as BitChord's bar has it. */
private const val FROST_BLUR_DP = 16f
private const val FROST_LIGHT_ALPHA = 0.60f
private const val FROST_DARK_ALPHA = 0.66f

/**
 * Whether pages record a backdrop for floating surfaces to sample: for liquid
 * glass, or for the frosted blur that stands in for it. Not under "reduce
 * transparency", nor where RenderEffect isn't available.
 */
@Composable
fun backdropWanted(): Boolean = LocalLiquidGlassEnabled.current || (!LocalReduceBlur.current && isGlassSupported())

/**
 * A floating surface: liquid glass sampling [LocalAppBackdrop]; with glass off, frosted glass (no
 * lens, no rim light); under "reduce transparency", a solid surface. [shape] must be
 * corner-based: the lens throws for anything else. [panel] is glass that's read from rather
 * than tapped: blurred deeper and tinted heavier than the bars, so its text holds over anything.
 * [lens] places a second, smaller glass inside it, over whatever is chosen; the state it reads moves it without recomposing.
 */
@Composable
fun Modifier.glassSurface(shape: CornerBasedShape, panel: Boolean = false, lens: (InnerLens.() -> Unit)? = null): Modifier {
    val backdrop = LocalAppBackdrop.current
    if (backdrop == null || (!LocalLiquidGlassEnabled.current && LocalReduceBlur.current)) {
        return clip(shape).background(glassFallbackColor(), shape).border(GLASS_EDGE_WIDTH, glassEdgeColor(), shape)
    }
    if (!LocalLiquidGlassEnabled.current) return frostedSurface(backdrop, shape)
    val dark = LocalIsDark.current
    val glass = when {
        panel -> PANEL_GLASS
        shape === CircleShape -> CIRCLE_GLASS
        else -> BAR_GLASS
    }
    val tint = glass.color(dark)
    val inner = remember { InnerLens() }
    val sheen = Color.White.copy(alpha = if (dark) 0.12f else 0.22f)
    val midSheen = Color.White.copy(alpha = if (dark) 0.02f else 0.06f)
    val rimGlow = Color.White.copy(alpha = if (dark) 0.055f else 0.10f)
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            val bends = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            if (!bends) colorControls(saturation = GLASS_SATURATION)
            blur(glass.frost.toPx() * contentScale)
            if (bends) {
                val within = lens?.let { place -> inner.apply { place() } }
                lens(glass.bezel.toPx() * contentScale, glass.bend.toPx() * contentScale, chromaticAberration = true, inner = within, saturation = GLASS_SATURATION)
            }
        },
        highlight = { if (dark) DARK_RIM else LIGHT_RIM },
        shadow = { if (dark) DARK_SHADOW else LIGHT_SHADOW },
        onDrawSurface = {
            drawRect(tint)
            // Specular Fresnel curve: bright top meniscus, crystal-clear center, subtle bottom bounce.
            drawRect(
                Brush.verticalGradient(
                    0f to sheen,
                    0.18f to midSheen,
                    0.55f to Color.Transparent,
                    0.88f to Color.Transparent,
                    1f to rimGlow,
                ),
            )
        },
        backdropScale = GLASS_RESOLUTION_SCALE,
    )
}

private val DARK_RIM = Highlight(width = 0.9.dp, blurRadius = 0.35.dp, style = HighlightStyle.Rim(Color.White.copy(alpha = 0.62f)))
private val LIGHT_RIM = Highlight(width = 1.0.dp, blurRadius = 0.35.dp, style = HighlightStyle.Rim(Color.White.copy(alpha = 0.92f)))
private val DARK_SHADOW = Shadow(radius = 24.dp, offset = DpOffset(0.dp, 10.dp), color = Color.Black.copy(alpha = 0.28f))
private val LIGHT_SHADOW = Shadow(radius = 22.dp, offset = DpOffset(0.dp, 8.dp), color = Color.Black.copy(alpha = 0.12f))

private val PANE_RIM = Highlight(width = 1.dp, blurRadius = 0.35.dp, style = HighlightStyle.Rim(Color.White.copy(alpha = 0.3f)))

/**
 * A pane on a page: the bars' own rim light over a light veil ([veil]), with the
 * page's wash showing through it. Nothing is sampled or blurred: what's behind a pane is a
 * smooth wash that bending barely changes, and a page holds a dozen of them, redrawn as it
 * scrolls. Null with liquid glass off; the caller then draws the pane plainly.
 */
@Composable
fun Modifier.paneGlass(shape: CornerBasedShape, veil: Color): Modifier? {
    if (!LocalLiquidGlassEnabled.current) return null
    return drawBackdrop(
        backdrop = emptyBackdrop(),
        shape = { shape },
        effects = {},
        highlight = { PANE_RIM },
        shadow = null,
        onDrawSurface = { drawRect(color = veil, size = size) },
    ).border(GLASS_EDGE_WIDTH, glassEdgeColor(), shape)
}

@Composable
private fun Modifier.frostedSurface(backdrop: Backdrop, shape: CornerBasedShape): Modifier {
    val surface = MaterialTheme.colorScheme.surface
    val blurPx = with(LocalDensity.current) { FROST_BLUR_DP.dp.toPx() } * GLASS_RESOLUTION_SCALE
    val tint = surface.copy(alpha = if (surface.luminance() >= 0.5f) FROST_LIGHT_ALPHA else FROST_DARK_ALPHA)
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = { blur(blurPx) },
        highlight = null,
        shadow = null,
        onDrawSurface = { drawRect(color = tint, size = size) },
        backdropScale = GLASS_RESOLUTION_SCALE,
    ).border(GLASS_EDGE_WIDTH, glassEdgeColor(), shape)
}

/**
 * Glass over content that isn't in the page backdrop (video frames, which
 * draw in their own surface): a dark translucent disc with the rim, the way
 * iOS draws controls over a playing video.
 */
@Composable
fun Modifier.videoGlass(shape: CornerBasedShape, alpha: Float = 0.38f): Modifier =
    clip(shape).background(Color.Black.copy(alpha = alpha), shape).border(GLASS_EDGE_WIDTH, Color.White.copy(alpha = 0.14f), shape)
