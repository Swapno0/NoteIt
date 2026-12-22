package com.noteit.app.ink

import android.util.LruCache
import androidx.ink.brush.Brush
import androidx.ink.brush.BrushBehavior
import androidx.ink.brush.BrushCoat
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.BrushPaint
import androidx.ink.brush.BrushTip
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.brush.SelfOverlap
import androidx.ink.brush.StockBrushes
import androidx.ink.brush.behavior.DampingNode
import androidx.ink.brush.behavior.EasingFunction
import androidx.ink.brush.behavior.ProgressDomain
import androidx.ink.brush.behavior.ResponseNode
import androidx.ink.brush.behavior.SourceNode
import androidx.ink.brush.behavior.TargetNode
import com.noteit.app.model.ToolType
import kotlin.math.PI
import kotlin.math.roundToLong

/**
 * Safely checks whether Jetpack Ink native libraries (`libink.so`) are available in the
 * current runtime. On Android devices this is true; in plain JVM unit tests it falls back to false
 * without crashing with [UnsatisfiedLinkError].
 */
object InkRuntime {
    val isAvailable: Boolean by lazy {
        runCatching {
            StockBrushes.marker(StockBrushes.MarkerVersion.V1)
            true
        }.getOrDefault(false)
    }
}

/**
 * Single source of truth for all S Pen brush physics, pressure mapping, tilt/orientation
 * response curves, smoothing windows, and mesh fidelity parameters.
 */
object InkBrushTuning {
    /** Mesh fidelity in logical stroke units (smaller = crisper zoom, larger = lighter meshes). */
    const val EPSILON = 0.1f
    const val ERASER_EPSILON = 0.25f

    /** Natural S Pen pressure curve window mapped to brush size multiplier. */
    const val PRESSURE_RANGE_START = 0.05f
    const val PRESSURE_RANGE_END = 0.70f
    const val PRESSURE_SIZE_MIN = 0.30f
    const val PRESSURE_SIZE_MAX = 1.80f

    /** Time-domain damping for silky pressure/angle response (~15 ms). */
    const val PRESSURE_DAMPING_SECONDS = 0.015f
    const val ORIENTATION_DAMPING_SECONDS = 0.012f
    const val TILT_DAMPING_SECONDS = 0.018f

    /** Stylus tilt window in radians for pencil shading and brush swell. */
    const val TILT_RANGE_START_RAD = 0.20f
    const val TILT_RANGE_END_RAD = 1.25f

    /** Sliding-window input model bounds. Default smoothing (0.42f) lands around ~15 ms. */
    const val SMOOTHING_MIN_WINDOW_MS = 4L
    const val SMOOTHING_MAX_WINDOW_MS = 28L
    const val INPUT_UPSAMPLING_HZ = 240

    /** Fountain pen calligraphic nib & velocity thinning. */
    const val FOUNTAIN_SCALE_X = 0.55f
    const val FOUNTAIN_SCALE_Y = 1.15f
    const val FOUNTAIN_CORNER_ROUNDING = 0.75f
    const val FOUNTAIN_ROTATION_DEG = 38f
    const val FOUNTAIN_ORIENTATION_SWING_RAD = 0.45f
    const val FOUNTAIN_SPEED_MIN_MULTIPLIER = 0.74f
    const val FOUNTAIN_SPEED_MAX_BRUSHES_PER_SEC = 48f

    /** Fountain Pen 2: rounder smooth hybrid of fountain pen and ballpoint. */
    const val FOUNTAIN_SOFT_SCALE_X = 0.92f
    const val FOUNTAIN_SOFT_SCALE_Y = 1.04f
    const val FOUNTAIN_SOFT_CORNER_ROUNDING = 1.0f
    const val FOUNTAIN_SOFT_ROTATION_DEG = 25f
    const val FOUNTAIN_SOFT_ORIENTATION_SWING_RAD = 0.18f
    const val FOUNTAIN_SOFT_SIZE_MIN = 0.58f
    const val FOUNTAIN_SOFT_SIZE_MAX = 1.48f
    const val FOUNTAIN_SOFT_SPEED_MIN_MULTIPLIER = 0.86f
    const val FOUNTAIN_SOFT_SPEED_MAX_BRUSHES_PER_SEC = 52f
    const val FOUNTAIN_SOFT_PRESSURE_DAMPING_SECONDS = 0.018f

    /** Ballpoint subtle pressure range. */
    const val BALLPOINT_SIZE_MIN = 0.82f
    const val BALLPOINT_SIZE_MAX = 1.20f

    /** Expressive brush pen range. */
    const val BRUSH_SIZE_MIN = 0.25f
    const val BRUSH_SIZE_MAX = 2.05f
    const val BRUSH_TILT_WIDTH_MAX = 1.35f
    const val BRUSH_SPEED_MIN_MULTIPLIER = 0.65f
    const val BRUSH_SPEED_MAX_BRUSHES_PER_SEC = 40f

    /** Graphite pencil shading & opacity response. */
    const val PENCIL_SCALE_X = 0.85f
    const val PENCIL_SCALE_Y = 1.15f
    const val PENCIL_CORNER_ROUNDING = 0.85f
    const val PENCIL_OPACITY_SCALE = 0.86f
    const val PENCIL_SIZE_MIN = 0.55f
    const val PENCIL_SIZE_MAX = 1.45f
    const val PENCIL_OPACITY_MIN = 0.45f
    const val PENCIL_TILT_WIDTH_MAX = 2.40f
    const val PENCIL_TILT_OPACITY_MIN = 0.55f

    /** Flat chisel highlighter tip & orientation swing. */
    const val HIGHLIGHTER_SCALE_X = 0.35f
    const val HIGHLIGHTER_SCALE_Y = 1.0f
    const val HIGHLIGHTER_CORNER_ROUNDING = 0.20f
    const val HIGHLIGHTER_ROTATION_DEG = 20f
    const val HIGHLIGHTER_ORIENTATION_SWING_RAD = 0.60f

    /** Minimum brush size allowed by Jetpack Ink (must be >= EPSILON). */
    const val MIN_BRUSH_SIZE = 0.5f
}

/**
 * Builds and caches shared [androidx.ink.brush.Brush] instances so wet (`InProgressStrokesView`)
 * and dry (`CanvasStrokeRenderer`) layers always render with the exact same [Brush] object.
 */
@OptIn(ExperimentalInkCustomBrushApi::class)
object InkBrushFactory {

    private const val HALF_PI = (PI / 2.0).toFloat()
    private const val TWO_PI = (PI * 2.0).toFloat()

    private data class BrushKey(
        val toolType: ToolType,
        val colorInt: Int,
        val sizeMilli: Int,
        val pressureMilli: Int,
        val windowMs: Long
    )

    private val brushCache = LruCache<BrushKey, Brush>(128)
    private val familyCache = mutableMapOf<Triple<ToolType, Int, Long>, BrushFamily>()

    /**
     * Normalizes and clamps raw hardware pressure values into `0f..1f`.
     * Guards against NaN/Infinity and out-of-range stylus drivers.
     */
    fun normalizePressure(raw: Float): Float {
        if (!raw.isFinite()) return 0.5f
        return raw.coerceIn(0f, 1f)
    }

    /**
     * Normalizes raw `MotionEvent.AXIS_TILT` values into `[0, π/2]` radians.
     */
    fun normalizeTiltRadians(raw: Float): Float {
        if (!raw.isFinite()) return 0f
        return raw.coerceIn(0f, HALF_PI)
    }

    /**
     * Converts Android `MotionEvent.AXIS_ORIENTATION` (`[-π, π]`) into Jetpack Ink's
     * `[0, 2π)` radian convention.
     */
    fun normalizeAxisOrientationToRadians(axisOrientation: Float): Float {
        if (!axisOrientation.isFinite()) return 0f
        val shifted = axisOrientation + 2.5f * PI.toFloat()
        return shifted.mod(TWO_PI)
    }

    /**
     * Maps the UI smoothing slider (`0f..0.9f`) to the sliding-window input model duration in ms.
     * Default `0.42f` resolves to ~`15 ms`.
     */
    fun computeSlidingWindowMs(smoothing: Float): Long {
        val clamped = if (smoothing.isFinite()) smoothing.coerceIn(0f, 0.9f) else 0.42f
        val t = clamped / 0.9f
        val rawMs = InkBrushTuning.SMOOTHING_MIN_WINDOW_MS +
            t * (InkBrushTuning.SMOOTHING_MAX_WINDOW_MS - InkBrushTuning.SMOOTHING_MIN_WINDOW_MS)
        return rawMs.roundToLong().coerceIn(
            InkBrushTuning.SMOOTHING_MIN_WINDOW_MS,
            InkBrushTuning.SMOOTHING_MAX_WINDOW_MS
        )
    }

    /**
     * Computes the ARGB integer color after applying brush opacity (and pencil graphite attenuation).
     */
    fun computeEffectiveColorInt(colorArgb: Long, opacity: Float, toolType: ToolType): Int {
        val effectiveOpacity = if (toolType == ToolType.PENCIL) {
            opacity * InkBrushTuning.PENCIL_OPACITY_SCALE
        } else {
            opacity
        }
        val baseArgb = colorArgb.toInt()
        val baseAlpha = (baseArgb ushr 24) and 0xFF
        val combinedAlpha = (baseAlpha * effectiveOpacity.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (combinedAlpha shl 24) or (baseArgb and 0x00FFFFFF)
    }

    /**
     * Returns a cached [Brush] instance matching the tool configuration.
     * Callers on wet and dry layers receive the exact same instance for matching parameters.
     */
    fun createBrush(
        toolType: ToolType,
        colorArgb: Long,
        strokeWidth: Float,
        opacity: Float,
        pressureSensitivity: Float,
        smoothing: Float
    ): Brush {
        val safeWidth = if (strokeWidth.isFinite()) {
            strokeWidth.coerceAtLeast(InkBrushTuning.MIN_BRUSH_SIZE)
        } else {
            4.5f
        }
        val safePressure = if (pressureSensitivity.isFinite()) pressureSensitivity.coerceIn(0f, 1f) else 0.72f
        val windowMs = computeSlidingWindowMs(smoothing)
        val colorInt = computeEffectiveColorInt(colorArgb, opacity, toolType)
        // Quantize lightly so sliders/replays hit cache cleanly without exploding native allocations.
        val sizeMilli = (safeWidth * 100f).roundToLong().toInt()
        val pressureMilli = (safePressure * 50f).roundToLong().toInt() * 20

        val key = BrushKey(
            toolType = toolType,
            colorInt = colorInt,
            sizeMilli = sizeMilli,
            pressureMilli = pressureMilli,
            windowMs = windowMs
        )
        synchronized(brushCache) {
            brushCache.get(key)?.let { return it }
            val family = getOrBuildFamily(toolType, pressureMilli / 1000f, windowMs)
            val created = Brush.createWithColorIntArgb(
                family = family,
                colorIntArgb = colorInt,
                size = sizeMilli / 100f,
                epsilon = InkBrushTuning.EPSILON
            )
            brushCache.put(key, created)
            return created
        }
    }

    /**
     * Builds a smooth capsule brush used to construct native [androidx.ink.geometry.PartitionedMesh]
     * masks for off-thread partial erasing (`Stroke.subtract` / `Stroke.split`).
     */
    fun createEraserMaskBrush(radius: Float): Brush {
        val diameter = (radius * 2f).coerceAtLeast(InkBrushTuning.ERASER_EPSILON * 2f)
        return Brush.createWithColorIntArgb(
            family = StockBrushes.marker(StockBrushes.MarkerVersion.V1),
            colorIntArgb = 0xFF000000.toInt(),
            size = diameter,
            epsilon = InkBrushTuning.ERASER_EPSILON
        )
    }

    private fun getOrBuildFamily(
        toolType: ToolType,
        pressureSensitivity: Float,
        windowMs: Long
    ): BrushFamily {
        val pressureBucket = (pressureSensitivity.coerceIn(0f, 1f) * 50f).roundToLong().toInt()
        val key = Triple(toolType, pressureBucket, windowMs)
        familyCache[key]?.let { return it }

        val sens = pressureBucket / 50f
        val inputModel = BrushFamily.InputModel.SlidingWindowModel(
            windowDurationMillis = windowMs,
            upsamplingFrequencyHz = InkBrushTuning.INPUT_UPSAMPLING_HZ
        )

        val family = when (toolType) {
            ToolType.FOUNTAIN -> buildFountainFamily(sens, inputModel)
            ToolType.FOUNTAIN_SOFT -> buildFountainSoftFamily(sens, inputModel)
            ToolType.BALLPOINT -> buildBallpointFamily(sens, inputModel)
            ToolType.BRUSH -> buildBrushPenFamily(sens, inputModel)
            ToolType.PENCIL -> buildPencilFamily(sens, inputModel)
            ToolType.HIGHLIGHTER -> buildHighlighterFamily(inputModel)
            else -> StockBrushes.marker(StockBrushes.MarkerVersion.V1)
        }
        familyCache[key] = family
        return family
    }

    private fun scaledMultiplier(target: Float, sensitivity: Float): Float =
        1f + (target - 1f) * sensitivity

    private fun pressureSizeBehavior(
        minMultiplier: Float,
        maxMultiplier: Float,
        sensitivity: Float,
        easing: EasingFunction = EasingFunction.Predefined.EASE_IN_OUT
    ): BrushBehavior {
        val lo = scaledMultiplier(minMultiplier, sensitivity).coerceAtLeast(0.15f)
        val hi = scaledMultiplier(maxMultiplier, sensitivity).coerceAtLeast(lo + 0.01f)
        return BrushBehavior(
            TargetNode(
                target = TargetNode.Target.SIZE_MULTIPLIER,
                targetModifierRangeStart = lo,
                targetModifierRangeEnd = hi,
                input = DampingNode(
                    dampOver = ProgressDomain.TIME_IN_SECONDS,
                    strength = InkBrushTuning.PRESSURE_DAMPING_SECONDS,
                    input = ResponseNode(
                        responseCurve = easing,
                        input = SourceNode(
                            source = SourceNode.Source.NORMALIZED_PRESSURE,
                            sourceValueRangeStart = InkBrushTuning.PRESSURE_RANGE_START,
                            sourceValueRangeEnd = InkBrushTuning.PRESSURE_RANGE_END
                        )
                    )
                )
            )
        )
    }

    private fun buildFountainFamily(
        sensitivity: Float,
        inputModel: BrushFamily.InputModel
    ): BrushFamily {
        val effectiveSens = sensitivity.coerceAtLeast(0.35f)
        val behaviors = listOf(
            pressureSizeBehavior(
                minMultiplier = InkBrushTuning.PRESSURE_SIZE_MIN,
                maxMultiplier = InkBrushTuning.PRESSURE_SIZE_MAX,
                sensitivity = effectiveSens
            ),
            // Velocity thinning for crisp fast upstrokes and hairlines
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.SIZE_MULTIPLIER,
                    targetModifierRangeStart = 1.0f,
                    targetModifierRangeEnd = InkBrushTuning.FOUNTAIN_SPEED_MIN_MULTIPLIER,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.PRESSURE_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.SPEED_IN_MULTIPLES_OF_BRUSH_SIZE_PER_SECOND,
                            sourceValueRangeStart = 0f,
                            sourceValueRangeEnd = InkBrushTuning.FOUNTAIN_SPEED_MAX_BRUSHES_PER_SEC
                        )
                    )
                )
            ),
            // Calligraphy flat-nib orientation response
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.ROTATION_OFFSET_IN_RADIANS,
                    targetModifierRangeStart = -InkBrushTuning.FOUNTAIN_ORIENTATION_SWING_RAD,
                    targetModifierRangeEnd = InkBrushTuning.FOUNTAIN_ORIENTATION_SWING_RAD,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.ORIENTATION_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.ORIENTATION_ABOUT_ZERO_IN_RADIANS,
                            sourceValueRangeStart = -PI.toFloat(),
                            sourceValueRangeEnd = PI.toFloat()
                        )
                    )
                )
            ),
            StockBrushes.predictionFadeOutBehavior
        )
        val tip = BrushTip(
            scaleX = InkBrushTuning.FOUNTAIN_SCALE_X,
            scaleY = InkBrushTuning.FOUNTAIN_SCALE_Y,
            cornerRounding = InkBrushTuning.FOUNTAIN_CORNER_ROUNDING,
            rotationDegrees = InkBrushTuning.FOUNTAIN_ROTATION_DEG,
            behaviors = behaviors
        )
        return BrushFamily(
            coats = listOf(BrushCoat(tip, BrushPaint(selfOverlap = SelfOverlap.ANY))),
            inputModel = inputModel
        )
    }

    private fun buildFountainSoftFamily(
        sensitivity: Float,
        inputModel: BrushFamily.InputModel
    ): BrushFamily {
        val effectiveSens = sensitivity.coerceAtLeast(0.25f)
        val behaviors = listOf(
            pressureSizeBehavior(
                minMultiplier = InkBrushTuning.FOUNTAIN_SOFT_SIZE_MIN,
                maxMultiplier = InkBrushTuning.FOUNTAIN_SOFT_SIZE_MAX,
                sensitivity = effectiveSens,
                easing = EasingFunction.Predefined.EASE_IN_OUT
            ),
            // Gentle velocity thinning for smooth rounded strokes without sharp nib edges
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.SIZE_MULTIPLIER,
                    targetModifierRangeStart = 1.0f,
                    targetModifierRangeEnd = InkBrushTuning.FOUNTAIN_SOFT_SPEED_MIN_MULTIPLIER,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.FOUNTAIN_SOFT_PRESSURE_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.SPEED_IN_MULTIPLES_OF_BRUSH_SIZE_PER_SECOND,
                            sourceValueRangeStart = 0f,
                            sourceValueRangeEnd = InkBrushTuning.FOUNTAIN_SOFT_SPEED_MAX_BRUSHES_PER_SEC
                        )
                    )
                )
            ),
            // Subtle orientation swing keeping edges soft and balanced
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.ROTATION_OFFSET_IN_RADIANS,
                    targetModifierRangeStart = -InkBrushTuning.FOUNTAIN_SOFT_ORIENTATION_SWING_RAD,
                    targetModifierRangeEnd = InkBrushTuning.FOUNTAIN_SOFT_ORIENTATION_SWING_RAD,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.ORIENTATION_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.ORIENTATION_ABOUT_ZERO_IN_RADIANS,
                            sourceValueRangeStart = -PI.toFloat(),
                            sourceValueRangeEnd = PI.toFloat()
                        )
                    )
                )
            ),
            StockBrushes.predictionFadeOutBehavior
        )
        val tip = BrushTip(
            scaleX = InkBrushTuning.FOUNTAIN_SOFT_SCALE_X,
            scaleY = InkBrushTuning.FOUNTAIN_SOFT_SCALE_Y,
            cornerRounding = InkBrushTuning.FOUNTAIN_SOFT_CORNER_ROUNDING,
            rotationDegrees = InkBrushTuning.FOUNTAIN_SOFT_ROTATION_DEG,
            behaviors = behaviors
        )
        return BrushFamily(
            coats = listOf(BrushCoat(tip, BrushPaint(selfOverlap = SelfOverlap.ANY))),
            inputModel = inputModel
        )
    }

    private fun buildBallpointFamily(
        sensitivity: Float,
        inputModel: BrushFamily.InputModel
    ): BrushFamily {
        if (sensitivity < 0.05f) {
            return StockBrushes.marker(StockBrushes.MarkerVersion.V1)
        }
        val tip = BrushTip(
            scaleX = 1f,
            scaleY = 1f,
            cornerRounding = 1f,
            behaviors = listOf(
                pressureSizeBehavior(
                    minMultiplier = InkBrushTuning.BALLPOINT_SIZE_MIN,
                    maxMultiplier = InkBrushTuning.BALLPOINT_SIZE_MAX,
                    sensitivity = sensitivity,
                    easing = EasingFunction.Predefined.LINEAR
                ),
                StockBrushes.predictionFadeOutBehavior
            )
        )
        return BrushFamily(
            coats = listOf(BrushCoat(tip, BrushPaint(selfOverlap = SelfOverlap.ANY))),
            inputModel = inputModel
        )
    }

    private fun buildBrushPenFamily(
        sensitivity: Float,
        inputModel: BrushFamily.InputModel
    ): BrushFamily {
        val effectiveSens = sensitivity.coerceAtLeast(0.50f)
        val behaviors = listOf(
            pressureSizeBehavior(
                minMultiplier = InkBrushTuning.BRUSH_SIZE_MIN,
                maxMultiplier = InkBrushTuning.BRUSH_SIZE_MAX,
                sensitivity = effectiveSens
            ),
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.SIZE_MULTIPLIER,
                    targetModifierRangeStart = 1.0f,
                    targetModifierRangeEnd = InkBrushTuning.BRUSH_SPEED_MIN_MULTIPLIER,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.PRESSURE_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.SPEED_IN_MULTIPLES_OF_BRUSH_SIZE_PER_SECOND,
                            sourceValueRangeStart = 0f,
                            sourceValueRangeEnd = InkBrushTuning.BRUSH_SPEED_MAX_BRUSHES_PER_SEC
                        )
                    )
                )
            ),
            // Gentle tilt width expansion for expressive brushwork
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.WIDTH_MULTIPLIER,
                    targetModifierRangeStart = 1.0f,
                    targetModifierRangeEnd = InkBrushTuning.BRUSH_TILT_WIDTH_MAX,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.TILT_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.TILT_IN_RADIANS,
                            sourceValueRangeStart = InkBrushTuning.TILT_RANGE_START_RAD,
                            sourceValueRangeEnd = InkBrushTuning.TILT_RANGE_END_RAD
                        )
                    )
                )
            ),
            StockBrushes.predictionFadeOutBehavior
        )
        val tip = BrushTip(
            scaleX = 1f,
            scaleY = 1f,
            cornerRounding = 1f,
            behaviors = behaviors
        )
        return BrushFamily(
            coats = listOf(BrushCoat(tip, BrushPaint(selfOverlap = SelfOverlap.ANY))),
            inputModel = inputModel
        )
    }

    private fun buildPencilFamily(
        sensitivity: Float,
        inputModel: BrushFamily.InputModel
    ): BrushFamily {
        val behaviors = listOf(
            pressureSizeBehavior(
                minMultiplier = InkBrushTuning.PENCIL_SIZE_MIN,
                maxMultiplier = InkBrushTuning.PENCIL_SIZE_MAX,
                sensitivity = sensitivity,
                easing = EasingFunction.Predefined.EASE_OUT
            ),
            // Pressure-driven graphite density
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.OPACITY_MULTIPLIER,
                    targetModifierRangeStart = scaledMultiplier(
                        InkBrushTuning.PENCIL_OPACITY_MIN,
                        sensitivity.coerceAtLeast(0.4f)
                    ).coerceIn(0.25f, 1f),
                    targetModifierRangeEnd = 1.0f,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.PRESSURE_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.NORMALIZED_PRESSURE,
                            sourceValueRangeStart = InkBrushTuning.PRESSURE_RANGE_START,
                            sourceValueRangeEnd = InkBrushTuning.PRESSURE_RANGE_END
                        )
                    )
                )
            ),
            // S Pen tilt shading: widen graphite edge and soften opacity when tilted
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.WIDTH_MULTIPLIER,
                    targetModifierRangeStart = 1.0f,
                    targetModifierRangeEnd = InkBrushTuning.PENCIL_TILT_WIDTH_MAX,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.TILT_DAMPING_SECONDS,
                        input = ResponseNode(
                            responseCurve = EasingFunction.Predefined.EASE_IN,
                            input = SourceNode(
                                source = SourceNode.Source.TILT_IN_RADIANS,
                                sourceValueRangeStart = InkBrushTuning.TILT_RANGE_START_RAD,
                                sourceValueRangeEnd = InkBrushTuning.TILT_RANGE_END_RAD
                            )
                        )
                    )
                )
            ),
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.OPACITY_MULTIPLIER,
                    targetModifierRangeStart = 1.0f,
                    targetModifierRangeEnd = InkBrushTuning.PENCIL_TILT_OPACITY_MIN,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.TILT_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.TILT_IN_RADIANS,
                            sourceValueRangeStart = InkBrushTuning.TILT_RANGE_START_RAD,
                            sourceValueRangeEnd = InkBrushTuning.TILT_RANGE_END_RAD
                        )
                    )
                )
            ),
            StockBrushes.predictionFadeOutBehavior
        )
        val tip = BrushTip(
            scaleX = InkBrushTuning.PENCIL_SCALE_X,
            scaleY = InkBrushTuning.PENCIL_SCALE_Y,
            cornerRounding = InkBrushTuning.PENCIL_CORNER_ROUNDING,
            behaviors = behaviors
        )
        return BrushFamily(
            coats = listOf(BrushCoat(tip, BrushPaint(selfOverlap = SelfOverlap.ACCUMULATE))),
            inputModel = inputModel
        )
    }

    private fun buildHighlighterFamily(inputModel: BrushFamily.InputModel): BrushFamily {
        // Explicit DISCARD self-overlap keeps translucent highlighter uniform across overlapping loops.
        val behaviors = listOf(
            BrushBehavior(
                TargetNode(
                    target = TargetNode.Target.ROTATION_OFFSET_IN_RADIANS,
                    targetModifierRangeStart = -InkBrushTuning.HIGHLIGHTER_ORIENTATION_SWING_RAD,
                    targetModifierRangeEnd = InkBrushTuning.HIGHLIGHTER_ORIENTATION_SWING_RAD,
                    input = DampingNode(
                        dampOver = ProgressDomain.TIME_IN_SECONDS,
                        strength = InkBrushTuning.ORIENTATION_DAMPING_SECONDS,
                        input = SourceNode(
                            source = SourceNode.Source.ORIENTATION_ABOUT_ZERO_IN_RADIANS,
                            sourceValueRangeStart = -PI.toFloat(),
                            sourceValueRangeEnd = PI.toFloat()
                        )
                    )
                )
            ),
            StockBrushes.predictionFadeOutBehavior
        )
        val tip = BrushTip(
            scaleX = InkBrushTuning.HIGHLIGHTER_SCALE_X,
            scaleY = InkBrushTuning.HIGHLIGHTER_SCALE_Y,
            cornerRounding = InkBrushTuning.HIGHLIGHTER_CORNER_ROUNDING,
            rotationDegrees = InkBrushTuning.HIGHLIGHTER_ROTATION_DEG,
            behaviors = behaviors
        )
        return BrushFamily(
            coats = listOf(BrushCoat(tip, BrushPaint(selfOverlap = SelfOverlap.DISCARD))),
            inputModel = inputModel
        )
    }
}
