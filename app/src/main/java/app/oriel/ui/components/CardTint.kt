package app.oriel.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.fade
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The colour of a picture's lower half, by URL: what a card's panel is made of. */
private object TintCache {
    private val seen = object : LinkedHashMap<String, Int>(0, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Int>) = size > 600
    }

    @Synchronized operator fun get(url: String): Int? = seen[url]
    @Synchronized operator fun set(url: String, argb: Int) { seen[url] = argb }
}

/** A side this small decodes in a moment and is all an average needs. */
private const val TINT_PX = 24

/**
 * The panel colour for the picture at [url]: its own hue brought to one depth, so words on it
 * always read. Neutral until [loaded], when the picture is on disk and reading it again fetches
 * nothing. Read the value while drawing, not in composition.
 */
@Composable
internal fun rememberCardTint(url: String?, loaded: Boolean, dark: Boolean = LocalIsDark.current, neutral: Color = MaterialTheme.colorScheme.surfaceVariant): State<Color> {
    val context = LocalContext.current
    var seed by remember(url) { mutableStateOf(url?.let { TintCache[it] }) }
    LaunchedEffect(url, loaded) {
        if (url == null || !loaded || seed != null) return@LaunchedEffect
        val request = ImageRequest.Builder(context).data(url).size(TINT_PX).allowHardware(false).memoryCachePolicy(CachePolicy.DISABLED).build()
        val bitmap = ((SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image as? BitmapImage)?.bitmap ?: return@LaunchedEffect
        seed = withContext(Dispatchers.Default) { lowerHalf(bitmap) }.also { TintCache[url] = it }
    }
    return animateColorAsState(seed?.let { panelColor(it, dark) } ?: neutral, fade(260), label = "cardTint")
}

private fun lowerHalf(bitmap: Bitmap): Int {
    val top = bitmap.height / 2
    val step = (bitmap.width / TINT_PX).coerceAtLeast(1)
    var r = 0
    var g = 0
    var b = 0
    var n = 0
    for (y in top until bitmap.height step step) for (x in 0 until bitmap.width step step) {
        val p = bitmap.getPixel(x, y)
        r += (p shr 16) and 0xFF
        g += (p shr 8) and 0xFF
        b += p and 0xFF
        n++
    }
    if (n == 0) return Color.DarkGray.toArgb()
    return Color(r / n, g / n, b / n).toArgb()
}

/** One lightness per theme; a near-grey picture keeps a near-grey panel. */
internal fun panelColor(argb: Int, dark: Boolean): Color {
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(argb, it) }
    val chroma = if (hsl[1] < 0.06f) hsl[1] * 0.5f else hsl[1]
    hsl[1] = if (dark) (0.07f + chroma * 0.85f).coerceAtMost(0.52f) else (chroma * 0.9f).coerceAtMost(0.5f)
    hsl[2] = if (dark) 0.165f else 0.905f
    return Color(ColorUtils.HSLToColor(hsl))
}
