package com.noteit.app.pdf

/**
 * Pure affine transform math for stamping upright annotation overlay PDFs onto original
 * PDF pages that may carry arbitrary CropBox origins and /Rotate values (0/90/180/270).
 */
object PdfOverlayTransform {

    data class VisualPageSize(
        val widthPt: Float,
        val heightPt: Float
    )

    /** PDF affine transform coefficients: X = a*x + c*y + e, Y = b*x + d*y + f */
    data class OverlayMatrix(
        val a: Float,
        val b: Float,
        val c: Float,
        val d: Float,
        val e: Float,
        val f: Float
    )

    fun normalizeRotation(rotationDeg: Int): Int {
        val mod = ((rotationDeg % 360) + 360) % 360
        return when (mod) {
            90 -> 90
            180 -> 180
            270 -> 270
            else -> 0
        }
    }

    fun computeVisualSize(
        cropLeft: Float,
        cropBottom: Float,
        cropRight: Float,
        cropTop: Float,
        rotationDeg: Int
    ): VisualPageSize {
        val w = (cropRight - cropLeft).coerceAtLeast(1f)
        val h = (cropTop - cropBottom).coerceAtLeast(1f)
        return when (normalizeRotation(rotationDeg)) {
            90, 270 -> VisualPageSize(widthPt = h, heightPt = w)
            else -> VisualPageSize(widthPt = w, heightPt = h)
        }
    }

    fun computeOverlayMatrix(
        cropLeft: Float,
        cropBottom: Float,
        cropRight: Float,
        cropTop: Float,
        rotationDeg: Int
    ): OverlayMatrix = when (normalizeRotation(rotationDeg)) {
        90 -> OverlayMatrix(a = 0f, b = 1f, c = -1f, d = 0f, e = cropRight, f = cropBottom)
        180 -> OverlayMatrix(a = -1f, b = 0f, c = 0f, d = -1f, e = cropRight, f = cropTop)
        270 -> OverlayMatrix(a = 0f, b = -1f, c = 1f, d = 0f, e = cropLeft, f = cropTop)
        else -> OverlayMatrix(a = 1f, b = 0f, c = 0f, d = 1f, e = cropLeft, f = cropBottom)
    }

    fun mapPoint(m: OverlayMatrix, x: Float, y: Float): Pair<Float, Float> =
        (m.a * x + m.c * y + m.e) to (m.b * x + m.d * y + m.f)
}
