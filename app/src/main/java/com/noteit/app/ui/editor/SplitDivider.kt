package com.noteit.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val SplitDividerSeamWidth = 1.dp

// Keep both editors in their original composition slots, including their measured widths.
// Only the Row placement changes. Text and toolbar direction inside each pane stay unchanged.
internal enum class SplitPaneOrder : Arrangement.Horizontal {
    Normal, Swapped;

    internal fun primaryOnRight(direction: LayoutDirection) =
        (direction == LayoutDirection.Rtl) xor (this == Swapped)

    override fun Density.arrange(
        totalSize: Int, sizes: IntArray, layoutDirection: LayoutDirection, outPositions: IntArray
    ) {
        val direction = if (primaryOnRight(layoutDirection)) LayoutDirection.Rtl else LayoutDirection.Ltr
        with(Arrangement.Start) { arrange(totalSize, sizes, direction, outPositions) }
    }

    fun primaryWidthChange(dragPx: Float, direction: LayoutDirection): Float =
        if (primaryOnRight(direction)) -dragPx else dragPx

    fun seamCenterX(
        workspaceWidthPx: Float,
        seamWidthPx: Float,
        primaryRatio: Float,
        direction: LayoutDirection
    ): Float {
        val available = (workspaceWidthPx - seamWidthPx).coerceAtLeast(1f)
        val leftFraction = if (primaryOnRight(direction)) 1f - primaryRatio else primaryRatio
        return leftFraction * available + seamWidthPx * 0.5f
    }
}

@Composable
internal fun SplitDividerLine(
    isDragging: Boolean,
    modifier: Modifier = Modifier
) {
    val seamColor = if (isDragging) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    }
    Box(
        modifier = modifier
            .width(SplitDividerSeamWidth)
            .fillMaxHeight()
            .background(seamColor)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SplitDividerHandle(
    order: SplitPaneOrder,
    workspaceWidthPx: Float,
    primaryRatio: Float,
    isDragging: Boolean,
    onDraggingChanged: (Boolean) -> Unit,
    onSwap: () -> Unit,
    onReset: () -> Unit,
    onResize: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val seamWidthPx = with(density) { SplitDividerSeamWidth.roundToPx().toFloat() }
    val available = (workspaceWidthPx - seamWidthPx).coerceAtLeast(1f)
    val handleTouchWidth = 24.dp
    val handleTouchHeight = 56.dp
    val handleTouchWidthPx = with(density) { handleTouchWidth.toPx() }
    val direction = LocalLayoutDirection.current
    val seamX = order.seamCenterX(workspaceWidthPx, seamWidthPx, primaryRatio, direction)
    val resize by rememberUpdatedState(onResize)
    val draggingChanged by rememberUpdatedState(onDraggingChanged)
    val seamColor = if (isDragging) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    }
    val dotColor = if (isDragging) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    }

    Box(
        modifier = modifier
            .offset { IntOffset((seamX - handleTouchWidthPx * 0.5f).roundToInt(), 0) }
            .size(width = handleTouchWidth, height = handleTouchHeight)
            .combinedClickable(
                onClickLabel = "Swap editor sides",
                onClick = onSwap,
                onDoubleClick = onReset
            )
            .pointerInput(order, direction, available) {
                detectHorizontalDragGestures(
                    onDragStart = { draggingChanged(true) },
                    onDragEnd = { draggingChanged(false) },
                    onDragCancel = { draggingChanged(false) },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        resize(order.primaryWidthChange(amount, direction) / available)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // Compact centered floating capsule grip handle
        Surface(
            modifier = Modifier
                .width(10.dp)
                .height(44.dp),
            shape = CircleShape,
            color = if (isDragging) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            shadowElevation = 2.dp,
            border = BorderStroke(1.dp, seamColor)
        ) {
            Column(
                modifier = Modifier.fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                repeat(3) {
                    Box(
                        modifier = Modifier
                            .size(3.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }
            }
        }
    }
}
