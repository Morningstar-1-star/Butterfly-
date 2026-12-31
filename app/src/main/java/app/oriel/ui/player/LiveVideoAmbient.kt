package app.oriel.ui.player

import android.graphics.Bitmap
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.oriel.data.AmbientMode
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalReduceAnimation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Clean-room live cinematic ambient glow that samples the playing TextureView directly
 * (96x54 -> 32x18 box-blurred bitmap at ~3 fps, crossfading over 420 ms).
 * Automatically stops sampling whenever paused, hidden, off-screen, or mode == OFF.
 */
object LiveTextureRegistry {
    @Volatile
    private var ref: WeakReference<TextureView>? = null

    fun set(view: TextureView?) {
        ref = view?.let(::WeakReference)
    }

    fun get(): TextureView? = ref?.get()?.takeIf { it.isAttachedToWindow && it.isAvailable }

    fun findTextureView(root: View?): TextureView? {
        if (root == null) return null
        if (root is TextureView && root.isAvailable && root.width > 0 && root.height > 0) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findTextureView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}

private const val SAMPLE_W = 96
private const val SAMPLE_H = 54
private const val BLUR_W = 32
private const val BLUR_H = 18
private const val SAMPLE_INTERVAL_MS = 340L // ~3 fps: smooth, very low CPU/battery cost

@Composable
fun LiveVideoAmbient(
    mode: AmbientMode,
    playing: Boolean,
    active: Boolean,
    page: Color,
    scrolled: () -> Float,
    modifier: Modifier = Modifier,
) {
    if (mode == AmbientMode.OFF || !active) return
    val rootView = LocalView.current.rootView
    val dark = LocalIsDark.current
    val reduce = LocalReduceAnimation.current
    val baseAlpha = when (mode) {
        AmbientMode.CINEMA_GLOW -> if (dark) 0.58f else 0.36f
        AmbientMode.AMBILIGHT -> if (dark) 0.72f else 0.45f
        AmbientMode.FRAME_EXTEND -> if (dark) 0.65f else 0.40f
        AmbientMode.SUBTLE -> if (dark) 0.32f else 0.22f
        AmbientMode.OFF -> 0f
    }
    var current by remember { mutableStateOf<ImageBitmap?>(null) }
    var previous by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(1f) }

    // Reusable scratch buffers to avoid GC pressure during playback.
    val sampleBitmap = remember { Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888) }
    val blurBitmap = remember { Bitmap.createBitmap(BLUR_W, BLUR_H, Bitmap.Config.ARGB_8888) }

    LaunchedEffect(playing, active, mode, rootView) {
        if (!playing || !active || mode == AmbientMode.OFF) return@LaunchedEffect
        var cachedTv: TextureView? = LiveTextureRegistry.get()
        while (isActive) {
            val tv = cachedTv?.takeIf { it.isAttachedToWindow && it.isAvailable }
                ?: (LiveTextureRegistry.get() ?: LiveTextureRegistry.findTextureView(rootView))?.also {
                    cachedTv = it
                    LiveTextureRegistry.set(it)
                }
            if (tv != null && tv.width > 0 && tv.height > 0) {
                val grabbed = runCatching { tv.getBitmap(sampleBitmap) }.getOrNull()
                if (grabbed != null) {
                    val softened = withContext(Dispatchers.Default) {
                        softenFrame(sampleBitmap, blurBitmap, mode)
                    }
                    previous = current
                    current = softened
                    if (reduce) {
                        fade.snapTo(1f)
                    } else {
                        fade.snapTo(0f)
                        fade.animateTo(1f, tween(420))
                    }
                }
            }
            delay(SAMPLE_INTERVAL_MS)
        }
    }

    Spacer(
        modifier.fillMaxSize().drawWithCache {
            val h = when (mode) {
                AmbientMode.AMBILIGHT -> minOf(size.height * 0.92f, size.width * 1.65f)
                AmbientMode.FRAME_EXTEND -> minOf(size.height * 0.72f, size.width * 1.25f)
                else -> minOf(size.height * 0.80f, size.width * 1.45f)
            }
            val verticalFade = Brush.verticalGradient(
                0f to page.copy(alpha = 0f),
                0.22f to page.copy(alpha = 0.08f),
                0.62f to page.copy(alpha = 0.68f),
                1f to page,
                endY = h,
            )
            val vignette = Brush.radialGradient(
                colors = listOf(Color.Transparent, page.copy(alpha = if (dark) 0.35f else 0.2f)),
                center = Offset(size.width / 2f, h * 0.18f),
                radius = maxOf(size.width * 0.85f, h * 0.75f),
            )
            val spread = IntSize((size.width * 1.26f).toInt(), (h * 1.05f).toInt())
            val at = IntOffset((-size.width * 0.13f).toInt(), (-h * 0.05f).toInt())
            onDrawBehind {
                val y = scrolled()
                val now = current ?: return@onDrawBehind
                if (y >= h || baseAlpha <= 0f) return@onDrawBehind
                translate(0f, -y) {
                    previous?.let { prev ->
                        drawImage(prev, IntOffset.Zero, IntSize(prev.width, prev.height), at, spread, alpha = baseAlpha * (1f - fade.value * 0.6f))
                    }
                    drawImage(now, IntOffset.Zero, IntSize(now.width, now.height), at, spread, alpha = baseAlpha * fade.value)
                    drawRect(vignette, size = Size(size.width, h))
                    drawRect(verticalFade, size = Size(size.width, h * 1.04f))
                }
            }
        },
    )
}

private fun softenFrame(src: Bitmap, dst: Bitmap, mode: AmbientMode): ImageBitmap {
    // Downsample 96x54 -> 32x18 and strip black letterbox rows before blurring.
    val pixels = IntArray(SAMPLE_W * SAMPLE_H)
    src.getPixels(pixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
    val small = IntArray(BLUR_W * BLUR_H)
    val boost = when (mode) {
        AmbientMode.AMBILIGHT -> 1.28f
        AmbientMode.CINEMA_GLOW -> 1.18f
        AmbientMode.FRAME_EXTEND -> 1.12f
        else -> 1.0f
    }
    for (y in 0 until BLUR_H) {
        val sy = (y * SAMPLE_H / BLUR_H).coerceIn(0, SAMPLE_H - 1)
        for (x in 0 until BLUR_W) {
            val sx = (x * SAMPLE_W / BLUR_W).coerceIn(0, SAMPLE_W - 1)
            val p = pixels[sy * SAMPLE_W + sx]
            var r = ((p shr 16) and 0xFF)
            var g = ((p shr 8) and 0xFF)
            var b = (p and 0xFF)
            val luma = (r * 3 + g * 6 + b) / 10
            // Ignore near-black letterbox pixels by pulling faintly from center row.
            if (luma < 14 && (y < 2 || y >= BLUR_H - 2)) {
                val midY = (SAMPLE_H / 2)
                val mp = pixels[midY * SAMPLE_W + sx]
                r = (mp shr 16) and 0xFF
                g = (mp shr 8) and 0xFF
                b = mp and 0xFF
            }
            val nr = (r * boost).toInt().coerceIn(0, 255)
            val ng = (g * boost).toInt().coerceIn(0, 255)
            val nb = (b * boost).toInt().coerceIn(0, 255)
            small[y * BLUR_W + x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }
    var cur = small
    repeat(2) {
        cur = boxBlur(cur, BLUR_W, BLUR_H, horizontal = true, radius = 3)
        cur = boxBlur(cur, BLUR_W, BLUR_H, horizontal = false, radius = 3)
    }
    val out = dst.copy(Bitmap.Config.ARGB_8888, true)
    out.setPixels(cur, 0, BLUR_W, 0, 0, BLUR_W, BLUR_H)
    return out.asImageBitmap()
}

private fun boxBlur(src: IntArray, w: Int, h: Int, horizontal: Boolean, radius: Int): IntArray {
    val out = IntArray(src.size)
    val count = radius * 2 + 1
    for (y in 0 until h) {
        for (x in 0 until w) {
            var r = 0
            var g = 0
            var b = 0
            for (k in -radius..radius) {
                val px = if (horizontal) (x + k).coerceIn(0, w - 1) else x
                val py = if (horizontal) y else (y + k).coerceIn(0, h - 1)
                val c = src[py * w + px]
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
            out[y * w + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }
    return out
}
