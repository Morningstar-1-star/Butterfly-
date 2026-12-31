package app.oriel.ui.player

import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.oriel.ui.components.panelColor
import app.oriel.ui.components.rememberCardTint
import app.oriel.ui.theme.LocalReduceBlur
import app.oriel.util.Thumbnails

private val UNLIT = panelColor(Color.DarkGray.toArgb(), dark = true)

/** What the player's own surfaces are made of: the colour of the video's picture, as its card's panel is. */
internal val LocalPlayerTint = staticCompositionLocalOf<State<Color>> { mutableStateOf(UNLIT) }

/** The colour of [videoId]'s picture; the poster it's read from is on disk already. */
@Composable
internal fun rememberPlayerTint(videoId: String?, dark: Boolean = true): State<Color> =
    rememberCardTint(videoId?.let { Thumbnails.frame(it, 720) }, loaded = true, dark = dark, neutral = if (dark) UNLIT else panelColor(Color.LightGray.toArgb(), dark = false))

/** A control's surface over the video: tinted, clear enough to see the picture move under it, or solid under Reduce transparency. */
@Composable
internal fun Modifier.playerGlass(shape: Shape, alpha: Float = 0.42f): Modifier {
    val tint = LocalPlayerTint.current
    val solid = LocalReduceBlur.current
    return clip(shape)
        .drawBehind { drawRect(tint.value, alpha = if (solid) 1f else alpha) }
        .border(0.6.dp, Color.White.copy(alpha = if (solid) 0.30f else 0.26f), shape)
}
