package com.noteit.app.pdf

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import kotlin.math.roundToInt

/**
 * Hue-preserving 180° smart-invert + soft charcoal contrast filter for Dark Mode PDF reading.
 *
 * Maps pure white (255,255,255) -> soft charcoal #17191D (23,25,29) and pure black (0,0,0) ->
 * soft off-white #E6E8EC (230,232,236) while keeping red/green/blue diagrams true to their hues.
 * Applied strictly to PDF page backgrounds — never to user ink, highlights, blocks, or exports.
 */
object PdfDarkModeFilter {
    const val DARK_BG_COLOR: Int = 0xFF17191D.toInt()

    private const val SCALE = 0.812f
    private const val OFF_R = 23f
    private const val OFF_G = 25f
    private const val OFF_B = 29f

    private const val DIAG = SCALE / 3f
    private const val OFF_DIAG = -2f * SCALE / 3f
    private const val BASE_BIAS = SCALE * 255f

    val MATRIX_VALUES: FloatArray = floatArrayOf(
        DIAG, OFF_DIAG, OFF_DIAG, 0f, OFF_R + BASE_BIAS,
        OFF_DIAG, DIAG, OFF_DIAG, 0f, OFF_G + BASE_BIAS,
        OFF_DIAG, OFF_DIAG, DIAG, 0f, OFF_B + BASE_BIAS,
        0f, 0f, 0f, 1f, 0f
    )

    val colorFilter: ColorMatrixColorFilter by lazy {
        ColorMatrixColorFilter(ColorMatrix(MATRIX_VALUES.copyOf()))
    }

    val composeColorFilter: androidx.compose.ui.graphics.ColorFilter by lazy {
        androidx.compose.ui.graphics.ColorFilter.colorMatrix(
            androidx.compose.ui.graphics.ColorMatrix(MATRIX_VALUES.copyOf())
        )
    }

    fun applyToRgb(r: Int, g: Int, b: Int): Triple<Int, Int, Int> {
        val rf = r.toFloat()
        val gf = g.toFloat()
        val bf = b.toFloat()
        val m = MATRIX_VALUES
        val outR = (m[0] * rf + m[1] * gf + m[2] * bf + m[4]).roundToInt().coerceIn(0, 255)
        val outG = (m[5] * rf + m[6] * gf + m[7] * bf + m[9]).roundToInt().coerceIn(0, 255)
        val outB = (m[10] * rf + m[11] * gf + m[12] * bf + m[14]).roundToInt().coerceIn(0, 255)
        return Triple(outR, outG, outB)
    }
}
