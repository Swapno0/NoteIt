package com.noteit.app.ink

import android.view.MotionEvent

internal fun extractPressure(event: MotionEvent, pointerIndex: Int): Float {
    return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
        InkBrushFactory.normalizePressure(event.getPressure(pointerIndex))
    } else {
        0.55f
    }
}

internal fun extractHistoricalPressure(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
    return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
        InkBrushFactory.normalizePressure(event.getHistoricalPressure(pointerIndex, historyPos))
    } else {
        0.55f
    }
}

internal fun extractTilt(event: MotionEvent, pointerIndex: Int): Float {
    return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
        InkBrushFactory.normalizeTiltRadians(event.getAxisValue(MotionEvent.AXIS_TILT, pointerIndex))
    } else {
        0f
    }
}

internal fun extractHistoricalTilt(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
    return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
        InkBrushFactory.normalizeTiltRadians(
            event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, pointerIndex, historyPos)
        )
    } else {
        0f
    }
}

internal fun extractOrientation(event: MotionEvent, pointerIndex: Int): Float {
    return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
        InkBrushFactory.normalizeAxisOrientationToRadians(
            event.getAxisValue(MotionEvent.AXIS_ORIENTATION, pointerIndex)
        )
    } else {
        0f
    }
}

internal fun extractHistoricalOrientation(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
    return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
        InkBrushFactory.normalizeAxisOrientationToRadians(
            event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, pointerIndex, historyPos)
        )
    } else {
        0f
    }
}

internal fun focusX(event: MotionEvent): Float {
    var sum = 0f
    for (i in 0 until event.pointerCount) sum += event.getX(i)
    return sum / event.pointerCount
}

internal fun focusY(event: MotionEvent): Float {
    var sum = 0f
    for (i in 0 until event.pointerCount) sum += event.getY(i)
    return sum / event.pointerCount
}

internal fun applyAlpha(argb: Long, opacity: Float): Long {
    val a = (opacity.coerceIn(0f, 1f) * 255).toLong() shl 24
    return a or (argb and 0x00FFFFFFL)
}
