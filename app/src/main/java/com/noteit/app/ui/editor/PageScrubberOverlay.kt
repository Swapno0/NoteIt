package com.noteit.app.ui.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noteit.app.model.PageScrollDirection
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure math and pointer-filtering rules for the palm-safe fast-scroll page scrubber.
 */
object PageScrubberMath {

    fun shouldShow(pageCount: Int): Boolean = pageCount > 2

    fun pageIndexToFraction(pageIndex: Int, pageCount: Int): Float {
        if (pageCount <= 1) return 0f
        return (pageIndex.coerceIn(0, pageCount - 1).toFloat() / (pageCount - 1).toFloat())
            .coerceIn(0f, 1f)
    }

    fun fractionToPageIndex(fraction: Float, pageCount: Int): Int {
        if (pageCount <= 1) return 0
        return (fraction.coerceIn(0f, 1f) * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
    }

    fun offsetToFraction(offsetPx: Float, trackStartPx: Float, trackLengthPx: Float): Float {
        if (trackLengthPx <= 0f) return 0f
        return ((offsetPx - trackStartPx) / trackLengthPx).coerceIn(0f, 1f)
    }

    fun isEligiblePointer(
        isStylus: Boolean,
        isEraser: Boolean,
        touchMajorPx: Float,
        palmThresholdPx: Float
    ): Boolean {
        if (isStylus || isEraser) return false
        if (palmThresholdPx > 0f && touchMajorPx >= palmThresholdPx) return false
        return true
    }
}

private const val SCRUBBER_IDLE_FADE_MS = 1500L
private const val SCRUBBER_PAUSE_PREVIEW_MS = 80L

/**
 * Lightweight, palm-safe, orientation-aware fast-scroll page scrubber shared by both
 * primary and split/popup secondary editors.
 *
 * - Hidden on notebooks with <= 2 pages.
 * - Ignores stylus, eraser, and multi-finger/palm touches so writing near margins is never disrupted.
 * - Uses GPU `graphicsLayer` transforms/alpha (zero layout passes during normal scrolling).
 * - Shows a crisp floating `Page X / N` bubble while scrubbing and commits jumps on brief pause (~80 ms)
 *   or finger release to avoid wasted intermediate page decodes.
 */
@Composable
internal fun PageScrubberOverlay(
    currentPageIndex: Int,
    pageCount: Int,
    direction: PageScrollDirection,
    onJumpToPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    avoidPopupResizeCorners: Boolean = false
) {
    if (!PageScrubberMath.shouldShow(pageCount)) return

    val density = LocalDensity.current
    val isHorizontal = direction == PageScrollDirection.HORIZONTAL
    val latestPageCount by rememberUpdatedState(pageCount)
    val latestCurrentIndex by rememberUpdatedState(currentPageIndex)
    val latestOnJump by rememberUpdatedState(onJumpToPage)

    var isDragging by remember { mutableStateOf(false) }
    var isRecentlyActive by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(PageScrubberMath.pageIndexToFraction(currentPageIndex, pageCount)) }
    var scrubPageIndex by remember { mutableIntStateOf(currentPageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))) }
    var lastCommittedPage by remember { mutableIntStateOf(-1) }
    var trackLengthPx by remember { mutableFloatStateOf(0f) }

    // Briefly highlight the scrubber whenever the active page changes, then fade to subtle idle hint.
    LaunchedEffect(currentPageIndex, pageCount) {
        if (!isDragging) {
            scrubPageIndex = currentPageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            dragFraction = PageScrubberMath.pageIndexToFraction(scrubPageIndex, pageCount)
            isRecentlyActive = true
            delay(SCRUBBER_IDLE_FADE_MS)
            isRecentlyActive = false
        }
    }

    // Commit a live preview jump only when the user briefly pauses (~80 ms) on a page while scrubbing.
    LaunchedEffect(isDragging, scrubPageIndex) {
        if (!isDragging) return@LaunchedEffect
        delay(SCRUBBER_PAUSE_PREVIEW_MS)
        if (isDragging && scrubPageIndex != lastCommittedPage) {
            lastCommittedPage = scrubPageIndex
            latestOnJump(scrubPageIndex)
        }
    }

    val targetAlpha = when {
        isDragging -> 1f
        isRecentlyActive -> 0.88f
        else -> 0.28f
    }
    val thumbAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (isDragging || isRecentlyActive) 120 else 360),
        label = "scrubberAlpha"
    )

    val thumbLengthDp = 46.dp
    val thumbThicknessDp = if (isDragging) 9.dp else 6.dp
    val thumbLengthPx = with(density) { thumbLengthDp.toPx() }
    val thumbGrabRadiusPx = with(density) { 36.dp.toPx() }
    val activeFraction = if (isDragging) {
        dragFraction
    } else {
        PageScrubberMath.pageIndexToFraction(currentPageIndex, pageCount)
    }
    val usableSpanPx = (trackLengthPx - thumbLengthPx).coerceAtLeast(0f)
    val thumbOffsetPx = activeFraction * usableSpanPx

    Box(modifier = modifier.fillMaxSize()) {
        if (!isHorizontal) {
            // Vertical scrubber rail inset from right edge (clear of system Back gesture & popup resize grip)
            val bottomInset = if (avoidPopupResizeCorners) 48.dp else 24.dp
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(top = 18.dp, bottom = bottomInset, end = 8.dp)
                    .width(28.dp)
                    .onSizeChanged { trackLengthPx = it.height.toFloat() }
                    .pointerInput(isHorizontal) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val eligible = PageScrubberMath.isEligiblePointer(
                                isStylus = down.type == PointerType.Stylus,
                                isEraser = down.type == PointerType.Eraser,
                                touchMajorPx = 0f,
                                palmThresholdPx = 0f
                            )
                            if (!eligible) return@awaitEachGesture
                            val currentSpan = (trackLengthPx - thumbLengthPx).coerceAtLeast(0f)
                            val currentThumbCenter =
                                PageScrubberMath.pageIndexToFraction(latestCurrentIndex, latestPageCount) * currentSpan +
                                    thumbLengthPx * 0.5f
                            if (abs(down.position.y - currentThumbCenter) > thumbGrabRadiusPx) {
                                return@awaitEachGesture
                            }
                            down.consume()
                            isDragging = true
                            lastCommittedPage = latestCurrentIndex
                            val activePointerId = down.id
                            var frac = PageScrubberMath.offsetToFraction(
                                offsetPx = down.position.y,
                                trackStartPx = thumbLengthPx * 0.5f,
                                trackLengthPx = currentSpan
                            )
                            dragFraction = frac
                            scrubPageIndex = PageScrubberMath.fractionToPageIndex(frac, latestPageCount)

                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) {
                                    // Multi-finger or palm landed — abort scrubber cleanly.
                                    isDragging = false
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == activePointerId }
                                    ?: event.changes.firstOrNull()
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    val finalTarget = scrubPageIndex
                                    isDragging = false
                                    if (finalTarget != lastCommittedPage) {
                                        lastCommittedPage = finalTarget
                                        latestOnJump(finalTarget)
                                    }
                                    break
                                }
                                change.consume()
                                val spanNow = (trackLengthPx - thumbLengthPx).coerceAtLeast(0f)
                                frac = PageScrubberMath.offsetToFraction(
                                    offsetPx = change.position.y,
                                    trackStartPx = thumbLengthPx * 0.5f,
                                    trackLengthPx = spanNow
                                )
                                dragFraction = frac
                                scrubPageIndex = PageScrubberMath.fractionToPageIndex(frac, latestPageCount)
                            }
                        }
                    }
            ) {
                // Subtle track line visible while dragging
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 3.dp)
                            .fillMaxHeight()
                            .width(3.dp)
                            .background(
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                                CircleShape
                            )
                    )
                }
                // Draggable thumb pill positioned via GPU graphicsLayer (zero relayout)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            translationY = thumbOffsetPx
                            alpha = thumbAlpha
                        }
                        .systemGestureExclusion()
                        .width(thumbThicknessDp)
                        .height(thumbLengthDp)
                        .background(
                            color = if (isDragging) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color(0xFF262626)
                            },
                            shape = CircleShape
                        )
                        .border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.38f),
                            shape = CircleShape
                        )
                )
            }

            // Floating "Page X / N" preview bubble beside the vertical thumb while scrubbing
            if (isDragging) {
                val bubbleOffsetY = (thumbOffsetPx + with(density) { 18.dp.toPx() })
                    .coerceIn(with(density) { 16.dp.toPx() }, (trackLengthPx).coerceAtLeast(with(density) { 16.dp.toPx() }))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 42.dp)
                        .graphicsLayer {
                            translationY = bubbleOffsetY
                        }
                ) {
                    Text(
                        text = "Page ${scrubPageIndex + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        } else {
            // Horizontal scrubber rail along bottom edge (staying clear of popup bottom-left & bottom-right grips)
            val sideInset = if (avoidPopupResizeCorners) 48.dp else 28.dp
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = sideInset, end = sideInset, bottom = 10.dp)
                    .height(28.dp)
                    .onSizeChanged { trackLengthPx = it.width.toFloat() }
                    .pointerInput(isHorizontal) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val eligible = PageScrubberMath.isEligiblePointer(
                                isStylus = down.type == PointerType.Stylus,
                                isEraser = down.type == PointerType.Eraser,
                                touchMajorPx = 0f,
                                palmThresholdPx = 0f
                            )
                            if (!eligible) return@awaitEachGesture
                            val currentSpan = (trackLengthPx - thumbLengthPx).coerceAtLeast(0f)
                            val currentThumbCenter =
                                PageScrubberMath.pageIndexToFraction(latestCurrentIndex, latestPageCount) * currentSpan +
                                    thumbLengthPx * 0.5f
                            if (abs(down.position.x - currentThumbCenter) > thumbGrabRadiusPx) {
                                return@awaitEachGesture
                            }
                            down.consume()
                            isDragging = true
                            lastCommittedPage = latestCurrentIndex
                            val activePointerId = down.id
                            var frac = PageScrubberMath.offsetToFraction(
                                offsetPx = down.position.x,
                                trackStartPx = thumbLengthPx * 0.5f,
                                trackLengthPx = currentSpan
                            )
                            dragFraction = frac
                            scrubPageIndex = PageScrubberMath.fractionToPageIndex(frac, latestPageCount)

                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) {
                                    isDragging = false
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == activePointerId }
                                    ?: event.changes.firstOrNull()
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    val finalTarget = scrubPageIndex
                                    isDragging = false
                                    if (finalTarget != lastCommittedPage) {
                                        lastCommittedPage = finalTarget
                                        latestOnJump(finalTarget)
                                    }
                                    break
                                }
                                change.consume()
                                val spanNow = (trackLengthPx - thumbLengthPx).coerceAtLeast(0f)
                                frac = PageScrubberMath.offsetToFraction(
                                    offsetPx = change.position.x,
                                    trackStartPx = thumbLengthPx * 0.5f,
                                    trackLengthPx = spanNow
                                )
                                dragFraction = frac
                                scrubPageIndex = PageScrubberMath.fractionToPageIndex(frac, latestPageCount)
                            }
                        }
                    }
            ) {
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 3.dp)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                                CircleShape
                            )
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .graphicsLayer {
                            translationX = thumbOffsetPx
                            alpha = thumbAlpha
                        }
                        .systemGestureExclusion()
                        .width(thumbLengthDp)
                        .height(thumbThicknessDp)
                        .background(
                            color = if (isDragging) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color(0xFF262626)
                            },
                            shape = CircleShape
                        )
                        .border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.38f),
                            shape = CircleShape
                        )
                )
            }

            if (isDragging) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 44.dp)
                ) {
                    Text(
                        text = "Page ${scrubPageIndex + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}
