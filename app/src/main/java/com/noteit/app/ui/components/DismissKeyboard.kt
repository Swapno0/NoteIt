package com.noteit.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

private class FocusBounds {
    var parent: LayoutCoordinates? = null
    var focused: LayoutCoordinates? = null
}

/** Observe the down event without consuming it, so the same tap can activate another field or tool. */
@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.dismissKeyboardOnOutsideTouch(): Modifier = composed {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val bounds = remember { FocusBounds() }
    this.onGloballyPositioned { bounds.parent = it }
        .onFocusedBoundsChanged { bounds.focused = it }
        .pointerInput(focus, keyboard) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val parent = bounds.parent ?: return@awaitEachGesture
                val field = bounds.focused ?: return@awaitEachGesture
                if (parent.isAttached && field.isAttached && down.position !in parent.localBoundingBoxOf(field)) {
                    focus.clearFocus()
                    keyboard?.hide()
                }
            }
        }
}
