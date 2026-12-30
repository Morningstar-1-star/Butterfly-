/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
package app.oriel.ui.glass.backdrop.effects

import androidx.annotation.FloatRange
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceAtMost
import app.oriel.ui.glass.backdrop.BackdropEffectScope
import app.oriel.ui.glass.backdrop.internal.RoundedRectRefractionShaderString
import app.oriel.ui.glass.backdrop.internal.RoundedRectRefractionWithDispersionShaderString
import app.oriel.ui.glass.backdrop.internal.RuntimeShaderEffect
import app.oriel.ui.glass.backdrop.isRuntimeShaderSupported

/** Where the lens inside a surface lies: its centre, half size and corner radius, in the surface's px; no width, no lens. */
class InnerLens {
    var x = 0f
    var y = 0f
    var halfWidth = 0f
    var halfHeight = 0f
    var radius = 0f

    fun set(left: Float, top: Float, right: Float, bottom: Float) {
        x = (left + right) / 2f
        y = (top + bottom) / 2f
        halfWidth = (right - left) / 2f
        halfHeight = (bottom - top) / 2f
        radius = minOf(halfWidth, halfHeight)
    }

    fun clear() { halfWidth = 0f }
}

fun BackdropEffectScope.lens(
    @FloatRange(from = 0.0) refractionHeight: Float,
    @FloatRange(from = 0.0) refractionAmount: Float,
    chromaticAberration: Boolean = false,
    // Vendored addition: a second lens inside the first, null for none.
    inner: InnerLens? = null,
    // Vendored addition: applied with the refraction; only the dispersion shader has it.
    saturation: Float = 1f
) {
    if (!isRuntimeShaderSupported()) return
    if (refractionHeight <= 0f || refractionAmount <= 0f) return

    if (padding > 0f) {
        padding = (padding - refractionHeight).fastCoerceAtLeast(0f)
    }

    val cornerRadii = cornerRadii
    val effect =
        if (cornerRadii != null) {
            val shader =
                if (!chromaticAberration) {
                    obtainRuntimeShader(
                        "Refraction",
                        RoundedRectRefractionShaderString
                    )
                } else {
                    obtainRuntimeShader(
                        "RefractionWithDispersion",
                        RoundedRectRefractionWithDispersionShaderString
                    )
                }
            shader.apply {
                setFloatUniform("size", size.width, size.height)
                setFloatUniform("offset", -padding, -padding)
                setFloatUniform("cornerRadii", cornerRadii)
                setFloatUniform("refractionHeight", refractionHeight)
                setFloatUniform("refractionAmount", -refractionAmount)
                if (chromaticAberration) {
                    val k = contentScale
                    setFloatUniform("lens", (inner?.x ?: 0f) * k, (inner?.y ?: 0f) * k, (inner?.halfWidth ?: 0f) * k, (inner?.halfHeight ?: 0f) * k)
                    setFloatUniform("lensRadius", (inner?.radius ?: 0f) * k)
                    setFloatUniform("lensBezel", 13f * density * k)
                    setFloatUniform("saturation", saturation)
                } else {
                    setFloatUniform("depthEffect", 0f)
                }
            }
            RuntimeShaderEffect(shader, "content")
        } else {
            throwUnsupportedSDFException()
        }
    effect(effect)
}

// Vendored change: support for io.github.kyant0:shapes' RoundedRectangularShape was
// dropped so the vendored sources have no external dependency; this app only passes
// CornerBasedShape here.
private val BackdropEffectScope.cornerRadii: FloatArray?
    get() = when (val shape = shape) {
        is AbsoluteRoundedCornerShape -> {
            val size = size / contentScale
            val maxRadius = size.minDimension / 2f
            val topLeft = shape.topStart.toPx(size, this)
            val topRight = shape.topEnd.toPx(size, this)
            val bottomRight = shape.bottomEnd.toPx(size, this)
            val bottomLeft = shape.bottomStart.toPx(size, this)
            floatArrayOf(
                topLeft.fastCoerceAtMost(maxRadius) * contentScale,
                topRight.fastCoerceAtMost(maxRadius) * contentScale,
                bottomRight.fastCoerceAtMost(maxRadius) * contentScale,
                bottomLeft.fastCoerceAtMost(maxRadius) * contentScale
            )
        }

        is CornerBasedShape -> {
            val size = size / contentScale
            val maxRadius = size.minDimension / 2f
            val isLtr = layoutDirection == LayoutDirection.Ltr
            val topLeft =
                if (isLtr) shape.topStart.toPx(size, this)
                else shape.topEnd.toPx(size, this)
            val topRight =
                if (isLtr) shape.topEnd.toPx(size, this)
                else shape.topStart.toPx(size, this)
            val bottomRight =
                if (isLtr) shape.bottomEnd.toPx(size, this)
                else shape.bottomStart.toPx(size, this)
            val bottomLeft =
                if (isLtr) shape.bottomStart.toPx(size, this)
                else shape.bottomEnd.toPx(size, this)
            floatArrayOf(
                topLeft.fastCoerceAtMost(maxRadius) * contentScale,
                topRight.fastCoerceAtMost(maxRadius) * contentScale,
                bottomRight.fastCoerceAtMost(maxRadius) * contentScale,
                bottomLeft.fastCoerceAtMost(maxRadius) * contentScale
            )
        }

        else -> null
    }

private fun throwUnsupportedSDFException(): Nothing {
    throw UnsupportedOperationException(
        "Only RoundedRectangularShape or CornerBasedShape is supported in lens effects."
    )
}
