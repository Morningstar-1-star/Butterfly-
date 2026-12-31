package app.oriel.ui.player

import android.graphics.Bitmap
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Clean-room live cinematic ambient glow inspired by MIT-licensed android-ambient-light techniques:
 * - Zero-alloc reusable buffers (sample bitmap, glow bitmap, separable blur scratch arrays, EMA FloatArray).
 * - Automatic letterbox/pillarbox scanline exclusion so dark cinema bars never mute the glow.
 * - HSV vibrance boost + OLED near-black cutoff for rich, clean colour bleed.
 * - Continuous exponential temporal smoothing (eliminates snap-reset flicker completely).
 * - Strictly clipped to the watch-page bounds starting at y = 0 so it never bleeds into the top bar.
 * - Stops sampling immediately when paused, hidden, fullscreen, or mode == OFF.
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

private class AmbientScratch {
    val sampleBitmap: Bitmap = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
    val glowBitmap: Bitmap = Bitmap.createBitmap(BLUR_W, BLUR_H, Bitmap.Config.ARGB_8888)
    val glowImage = glowBitmap.asImageBitmap()
    val samplePixels = IntArray(SAMPLE_W * SAMPLE_H)
    val smallPixels = IntArray(BLUR_W * BLUR_H)
    val blurTemp = IntArray(BLUR_W * BLUR_H)
    val emaRgb = FloatArray(BLUR_W * BLUR_H * 3)
    val outPixels = IntArray(BLUR_W * BLUR_H)
    var initialized = false
    var lastSignature = 0L
}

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
        AmbientMode.CINEMA_GLOW -> if (dark) 0.56f else 0.34f
        AmbientMode.AMBILIGHT -> if (dark) 0.72f else 0.44f
        AmbientMode.FRAME_EXTEND -> if (dark) 0.64f else 0.38f
        AmbientMode.SUBTLE -> if (dark) 0.30f else 0.20f
        AmbientMode.OFF -> 0f
    }
    val intervalMs = when {
        reduce -> 600L
        mode == AmbientMode.SUBTLE -> 220L
        else -> 150L
    }
    val smoothingAlpha = when {
        reduce -> 1.0f
        mode == AmbientMode.SUBTLE -> 0.16f
        mode == AmbientMode.AMBILIGHT -> 0.28f
        else -> 0.22f
    }

    val scratch = remember { AmbientScratch() }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(playing, active, mode, rootView) {
        if (!active || mode == AmbientMode.OFF) return@LaunchedEffect
        var cachedTv: TextureView? = LiveTextureRegistry.get()
        // Run once even if paused so the initial frame lights up immediately, then pause polling.
        var didInitial = false
        while (isActive && (playing || !didInitial)) {
            didInitial = true
            val tv = cachedTv?.takeIf { it.isAttachedToWindow && it.isAvailable }
                ?: (LiveTextureRegistry.get() ?: LiveTextureRegistry.findTextureView(rootView))?.also {
                    cachedTv = it
                    LiveTextureRegistry.set(it)
                }
            if (tv != null && tv.width > 0 && tv.height > 0) {
                val grabbed = runCatching { tv.getBitmap(scratch.sampleBitmap) }.getOrNull()
                if (grabbed != null) {
                    val changed = withContext(Dispatchers.Default) {
                        processAmbientFrame(scratch, mode, smoothingAlpha, dark)
                    }
                    if (changed) {
                        scratch.glowBitmap.setPixels(scratch.outPixels, 0, BLUR_W, 0, 0, BLUR_W, BLUR_H)
                        frameTick++
                    }
                }
            }
            if (!playing) break
            delay(intervalMs)
        }
    }

    Spacer(
        modifier.fillMaxSize().clipToBounds().drawWithCache {
            val h = when (mode) {
                AmbientMode.AMBILIGHT -> minOf(size.height * 0.90f, size.width * 1.55f)
                AmbientMode.FRAME_EXTEND -> minOf(size.height * 0.72f, size.width * 1.25f)
                else -> minOf(size.height * 0.78f, size.width * 1.40f)
            }
            val verticalFade = Brush.verticalGradient(
                0f to page.copy(alpha = 0f),
                0.24f to page.copy(alpha = 0.08f),
                0.60f to page.copy(alpha = 0.72f),
                1f to page,
                endY = h,
            )
            val vignette = Brush.radialGradient(
                colors = listOf(Color.Transparent, page.copy(alpha = if (dark) 0.36f else 0.22f)),
                center = Offset(size.width / 2f, h * 0.16f),
                radius = maxOf(size.width * 0.85f, h * 0.75f),
            )
            // Keep top Y strictly at 0 so the glow never leaks upward over the video or top bar.
            val spread = IntSize((size.width * 1.20f).toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1))
            val at = IntOffset((-size.width * 0.10f).toInt(), 0)
            val srcSize = IntSize(BLUR_W, BLUR_H)
            onDrawBehind {
                // Read frameTick so Canvas invalidates without recomposing WatchContent.
                val tick = frameTick
                val y = scrolled()
                if (tick == 0 || y >= h || baseAlpha <= 0f) return@onDrawBehind
                translate(0f, (-y).coerceAtMost(0f)) {
                    drawImage(scratch.glowImage, IntOffset.Zero, srcSize, at, spread, alpha = baseAlpha)
                    drawRect(vignette, size = Size(size.width, h))
                    drawRect(verticalFade, size = Size(size.width, h * 1.02f))
                }
            }
        },
    )
}

private fun processAmbientFrame(
    scratch: AmbientScratch,
    mode: AmbientMode,
    smoothAlpha: Float,
    dark: Boolean,
): Boolean {
    val px = scratch.samplePixels
    scratch.sampleBitmap.getPixels(px, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)

    // Detect top/bottom letterbox and left/right pillarbox edges up to 22% / 12%.
    var topRow = 0
    val maxCropY = SAMPLE_H * 22 / 100
    while (topRow < maxCropY && rowMaxLuma(px, topRow) < 18) topRow++
    var botRow = SAMPLE_H - 1
    while (botRow > SAMPLE_H - 1 - maxCropY && rowMaxLuma(px, botRow) < 18) botRow--
    if (botRow - topRow < SAMPLE_H / 3) {
        topRow = 0
        botRow = SAMPLE_H - 1
    }

    var leftCol = 0
    val maxCropX = SAMPLE_W * 12 / 100
    while (leftCol < maxCropX && colMaxLuma(px, leftCol, topRow, botRow) < 18) leftCol++
    var rightCol = SAMPLE_W - 1
    while (rightCol > SAMPLE_W - 1 - maxCropX && colMaxLuma(px, rightCol, topRow, botRow) < 18) rightCol--
    if (rightCol - leftCol < SAMPLE_W / 3) {
        leftCol = 0
        rightCol = SAMPLE_W - 1
    }

    val spanX = (rightCol - leftCol).coerceAtLeast(1)
    val spanY = (botRow - topRow).coerceAtLeast(1)
    val vibrance = when (mode) {
        AmbientMode.AMBILIGHT -> 1.38f
        AmbientMode.CINEMA_GLOW -> 1.24f
        AmbientMode.FRAME_EXTEND -> 1.15f
        else -> 1.05f
    }

    val small = scratch.smallPixels
    var sig = 0L
    for (y in 0 until BLUR_H) {
        val sy = (topRow + y * spanY / (BLUR_H - 1)).coerceIn(0, SAMPLE_H - 1)
        for (x in 0 until BLUR_W) {
            val sx = (leftCol + x * spanX / (BLUR_W - 1)).coerceIn(0, SAMPLE_W - 1)
            val c = px[sy * SAMPLE_W + sx]
            var r = ((c shr 16) and 0xFF) / 255f
            var g = ((c shr 8) and 0xFF) / 255f
            var b = (c and 0xFF) / 255f

            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            // OLED near-black cutoff prevents muddy grey haze behind dark scenes.
            if (dark && mx < 0.055f) {
                r = 0f; g = 0f; b = 0f
            } else if (mx > mn) {
                // Smooth HSV-like saturation/vibrance lift matching youtube-ambilight aesthetics.
                val sat = (mx - mn) / mx
                val boost = 1f + (vibrance - 1f) * (1f - sat * 0.45f)
                val mid = (r + g + b) / 3f
                r = (mid + (r - mid) * boost).coerceIn(0f, 1f)
                g = (mid + (g - mid) * boost).coerceIn(0f, 1f)
                b = (mid + (b - mid) * boost).coerceIn(0f, 1f)
                // Gentle highlight roll-off so HDR/bright flashes don't wash out controls.
                val peak = max(r, max(g, b))
                if (peak > 0.88f) {
                    val roll = 0.88f + (peak - 0.88f).pow(1.4f) * 0.45f
                    val scale = roll / peak
                    r *= scale; g *= scale; b *= scale
                }
            }
            val ri = (r * 255f).toInt().coerceIn(0, 255)
            val gi = (g * 255f).toInt().coerceIn(0, 255)
            val bi = (b * 255f).toInt().coerceIn(0, 255)
            val packed = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            small[y * BLUR_W + x] = packed
            if ((x + y) and 3 == 0) sig = sig * 31L + packed.toLong()
        }
    }

    // Two-pass separable box blur into reusable arrays.
    boxBlurInto(small, scratch.blurTemp, BLUR_W, BLUR_H, horizontal = true, radius = 3)
    boxBlurInto(scratch.blurTemp, small, BLUR_W, BLUR_H, horizontal = false, radius = 3)
    boxBlurInto(small, scratch.blurTemp, BLUR_W, BLUR_H, horizontal = true, radius = 3)
    boxBlurInto(scratch.blurTemp, small, BLUR_W, BLUR_H, horizontal = false, radius = 3)

    // Continuous EMA temporal filter — smooth transitions with zero flicker or snap-reset.
    val ema = scratch.emaRgb
    val out = scratch.outPixels
    val a = if (!scratch.initialized) 1f else smoothAlpha
    var maxDelta = 0f
    for (i in small.indices) {
        val c = small[i]
        val tr = ((c shr 16) and 0xFF).toFloat()
        val tg = ((c shr 8) and 0xFF).toFloat()
        val tb = (c and 0xFF).toFloat()
        val idx = i * 3
        val dr = tr - ema[idx]
        val dg = tg - ema[idx + 1]
        val db = tb - ema[idx + 2]
        val nr = ema[idx] + dr * a
        val ng = ema[idx + 1] + dg * a
        val nb = ema[idx + 2] + db * a
        ema[idx] = nr
        ema[idx + 1] = ng
        ema[idx + 2] = nb
        val d = max(kotlin.math.abs(dr), max(kotlin.math.abs(dg), kotlin.math.abs(db)))
        if (d > maxDelta) maxDelta = d
        out[i] = (0xFF shl 24) or
            (nr.toInt().coerceIn(0, 255) shl 16) or
            (ng.toInt().coerceIn(0, 255) shl 8) or
            nb.toInt().coerceIn(0, 255)
    }
    val shouldDraw = !scratch.initialized || sig != scratch.lastSignature || maxDelta > 1.2f
    scratch.initialized = true
    scratch.lastSignature = sig
    return shouldDraw
}

private fun rowMaxLuma(px: IntArray, row: Int): Int {
    val start = row * SAMPLE_W
    var maxL = 0
    var x = 2
    while (x < SAMPLE_W - 2) {
        val c = px[start + x]
        val l = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
        if (l > maxL) maxL = l
        x += 3
    }
    return maxL
}

private fun colMaxLuma(px: IntArray, col: Int, topRow: Int, botRow: Int): Int {
    var maxL = 0
    var y = topRow
    while (y <= botRow) {
        val c = px[y * SAMPLE_W + col]
        val l = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
        if (l > maxL) maxL = l
        y += 3
    }
    return maxL
}

private fun boxBlurInto(src: IntArray, dst: IntArray, w: Int, h: Int, horizontal: Boolean, radius: Int) {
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
            dst[y * w + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }
}
