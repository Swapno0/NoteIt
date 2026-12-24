package com.noteit.app.ui.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// Keep both editors in their original composition slots, including their measured widths.
// Only the Row placement changes. Text and toolbar direction inside each pane stay unchanged.
internal enum class SplitPaneOrder : Arrangement.Horizontal {
    Normal, Swapped;

    private fun primaryOnRight(direction: LayoutDirection) =
        (direction == LayoutDirection.Rtl) xor (this == Swapped)

    override fun Density.arrange(
        totalSize: Int, sizes: IntArray, layoutDirection: LayoutDirection, outPositions: IntArray
    ) {
        val direction = if (primaryOnRight(layoutDirection)) LayoutDirection.Rtl else LayoutDirection.Ltr
        with(Arrangement.Start) { arrange(totalSize, sizes, direction, outPositions) }
    }

    fun primaryWidthChange(dragPx: Float, direction: LayoutDirection): Float =
        if (primaryOnRight(direction)) -dragPx else dragPx
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SplitDivider(
    order: SplitPaneOrder,
    workspaceWidthPx: Float,
    onSwap: () -> Unit,
    onReset: () -> Unit,
    onResize: (Float) -> Unit
) {
    val width = 16.dp
    val available = (workspaceWidthPx - with(LocalDensity.current) { width.roundToPx() }).coerceAtLeast(1f)
    val direction = LocalLayoutDirection.current
    val resize by rememberUpdatedState(onResize)
    var dragging by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .background(
                if (dragging) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            )
            .combinedClickable(
                onClickLabel = "Swap editor sides",
                onClick = onSwap,
                onDoubleClick = onReset
            )
            .pointerInput(order, direction, available) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        resize(order.primaryWidthChange(amount, direction) / available)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.width(4.dp).height(48.dp).clip(CircleShape).background(
                if (dragging) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            )
        )
    }
}
