package app.oriel.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.PageWidth
import app.oriel.ui.components.TopFadeScrim
import app.oriel.ui.components.bottomBarsPadding
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalWash
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.accent
import app.oriel.ui.theme.motion

/**
 * What Search has to offer before there are results, read up from the field at the bottom: the
 * nearest to it is the last thing searched, or the words being typed. [content] is listed from
 * the field up.
 */
@Composable
internal fun SearchDeck(state: LazyListState, focused: Boolean, typed: Int, content: LazyListScope.() -> Unit) {
    val app = LocalAppState.current
    DisposableEffect(app) {
        app.litBottom = true
        onDispose { app.litBottom = false }
    }
    val inset = LocalWindowLayout.current.inset(PageWidth.List)
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp
    Box(Modifier.fillMaxSize().searchGlow(focused, typed, fromTop = false)) {
        LazyColumn(
            state = state, reverseLayout = true, modifier = Modifier.fillMaxSize().imePadding(), content = content,
            contentPadding = PaddingValues(start = inset, end = inset, top = top, bottom = bottomBarsPadding(true)),
        )
        TopFadeScrim(Modifier.align(Alignment.TopCenter))
    }
}

/**
 * Search's own light, rising from its field (or, [fromTop], falling from it): the accent and the
 * hues either side of it. It swells as the field is taken up and leans along as words are typed.
 */
@Composable
internal fun Modifier.searchGlow(focused: Boolean, typed: Int, fromTop: Boolean): Modifier {
    val dark = LocalIsDark.current
    val strength = LocalWash.current
    val accent = accent()
    val swell = animateFloatAsState(if (focused) 1f else 0f, motion(Sp.Page.unit), label = "searchSwell")
    val lean = animateFloatAsState((typed / 18f).coerceAtMost(1f), motion(Sp.Page.unit), label = "searchLean")
    val page = MaterialTheme.colorScheme.background
    return background(page).drawWithCache {
        val r = size.width
        fun light(by: Float, alpha: Float): Brush {
            val c = turned(accent, by)
            val a = alpha * strength
            // Eased stops: a straight fade shows its rim.
            return Brush.radialGradient(0f to c.copy(alpha = a), 0.35f to c.copy(alpha = a * 0.62f), 0.7f to c.copy(alpha = a * 0.16f), 1f to c.copy(alpha = 0f), center = Offset.Zero, radius = r)
        }
        val near = light(0f, if (dark) 0.62f else 0.5f)
        val warm = light(38f, if (dark) 0.42f else 0.4f)
        val cool = light(-78f, if (dark) 0.5f else 0.36f)
        onDrawBehind {
            if (strength <= 0f) return@onDrawBehind
            val up = swell.value
            val along = lean.value
            fun blob(brush: Brush, x: Float, rise: Float, wide: Float, tall: Float) {
                val y = if (fromTop) size.height * rise else size.height * (1f - rise)
                withTransform({
                    translate(size.width * x, y)
                    scale(wide, tall, Offset.Zero)
                }) { drawCircle(brush, r, Offset.Zero) }
            }
            blob(cool, 0.95f - 0.3f * along, 0.12f + 0.1f * up, 1.05f, 0.95f + 0.35f * up)
            blob(warm, 0.02f + 0.18f * along, 0.02f + 0.06f * up, 0.95f, 0.8f + 0.3f * up)
            blob(near, 0.42f + 0.25f * along, -0.04f + 0.03f * up, 1.15f, 0.72f + 0.3f * up)
        }
    }
}

/** [accent] turned [by] degrees round the wheel; one with no hue to turn becomes a cool grey. */
private fun turned(accent: Color, by: Float): Color {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(accent.toArgb(), it) }
    return if (hsv[1] > 0.12f) Color.hsv((hsv[0] + by + 360f) % 360f, hsv[1], 1f) else Color(0xFF8E9BB8)
}
