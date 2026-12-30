package app.oriel.ui.components

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.scale
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.LocalWash
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The picture a page takes its light from; null for a plain page. */
val LocalAmbient = compositionLocalOf<String?> { null }

/** Pictures blurred down to a few pixels, by URL. */
private object AmbientCache {
    private val seen = object : LinkedHashMap<String, ImageBitmap>(0, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ImageBitmap>) = size > 24
    }

    @Synchronized operator fun get(url: String): ImageBitmap? = seen[url]
    @Synchronized operator fun set(url: String, image: ImageBitmap) { seen[url] = image }
}

private const val SIDE = 24

/**
 * The page's light: [url]'s picture spread out behind the top of the page and gone by a screen
 * further down. The picture is blurred once, at [SIDE] px, and stretched as it's drawn, so a
 * frame costs one small bitmap. [scrolled] (px down the page) is read while drawing.
 */
@Composable
fun AmbientLight(url: String?, page: Color, scrolled: () -> Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val dark = LocalIsDark.current
    val strength = (if (dark) 0.62f else 0.42f) * LocalWash.current
    var image by remember { mutableStateOf(url?.let { AmbientCache[it] }) }
    var before by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(if (image != null) 1f else 0f) }
    val reduce = LocalReduceAnimation.current
    LaunchedEffect(url) {
        val next = url?.let { AmbientCache[it] ?: load(context, it)?.also { b -> AmbientCache[url] = b } } ?: return@LaunchedEffect
        if (next === image) return@LaunchedEffect
        before = image
        image = next
        fade.snapTo(if (reduce) 1f else 0f)
        fade.animateTo(1f, tween(600))
        before = null
    }
    Spacer(
        modifier.fillMaxSize().drawWithCache {
            val h = minOf(size.width * 1.5f, size.height)
            val out = Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.28f to page.copy(alpha = 0f), 0.62f to page.copy(alpha = 0.62f), 1f to page, endY = h)
            val spread = IntSize((size.width * 1.2f).toInt(), (h * 1.05f).toInt())
            onDrawBehind {
                val y = scrolled()
                val now = image
                if (y >= h || strength <= 0f || now == null) return@onDrawBehind
                translate(0f, -y) {
                    val at = IntOffset((-size.width * 0.1f).toInt(), 0)
                    before?.let { drawImage(it, IntOffset.Zero, IntSize(it.width, it.height), at, spread, alpha = strength) }
                    drawImage(now, IntOffset.Zero, IntSize(now.width, now.height), at, spread, alpha = strength * fade.value)
                    drawRect(out, size = Size(size.width, h * 1.06f))
                }
            }
        },
    )
}

private suspend fun load(context: Context, url: String): ImageBitmap? {
    val request = ImageRequest.Builder(context).data(url).size(SIDE * 2).allowHardware(false).memoryCachePolicy(CachePolicy.DISABLED).build()
    val bitmap = ((SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image as? BitmapImage)?.bitmap ?: return null
    return withContext(Dispatchers.Default) { soften(bitmap).asImageBitmap() }
}

/** Shrunk to [SIDE] px and box-blurred twice, wide enough that no shape in it is left. */
private fun soften(source: Bitmap): Bitmap {
    val small = source.scale(SIDE, SIDE).copy(Bitmap.Config.ARGB_8888, true)
    var px = IntArray(SIDE * SIDE).also { small.getPixels(it, 0, SIDE, 0, 0, SIDE, SIDE) }
    repeat(2) { px = blurred(blurred(px, 1, SIDE), SIDE, 1) }
    small.setPixels(px, 0, SIDE, 0, 0, SIDE, SIDE)
    return small
}

private const val REACH = 4

private fun blurred(px: IntArray, step: Int, line: Int): IntArray {
    val out = IntArray(px.size)
    for (l in 0 until SIDE) for (i in 0 until SIDE) {
        var r = 0
        var g = 0
        var b = 0
        for (k in -REACH..REACH) {
            val p = px[l * line + (i + k).coerceIn(0, SIDE - 1) * step]
            r += (p shr 16) and 0xFF
            g += (p shr 8) and 0xFF
            b += p and 0xFF
        }
        val n = 2 * REACH + 1
        out[l * line + i * step] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
    }
    return out
}

/** How far a list has been scrolled, from the heights of the rows gone by. Call it while drawing. */
class ScrollMeter(private val state: LazyListState) {
    private val heights = HashMap<Int, Int>()

    fun px(): Float {
        val info = state.layoutInfo
        info.visibleItemsInfo.forEach { if (it.index < ROWS) heights[it.index] = it.size }
        val first = state.firstVisibleItemIndex
        if (first > ROWS) return Float.MAX_VALUE
        var y = state.firstVisibleItemScrollOffset.toFloat()
        for (i in 0 until first) y += heights[i] ?: return Float.MAX_VALUE
        return y
    }

    private companion object { const val ROWS = 16 }
}
