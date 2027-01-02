package com.noteit.app.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.ink.authoring.ExperimentalInkHandoffApi
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.EraserMode
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.ui.theme.ThemeTypefaces
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Hosts the dry vector [HandwritingCanvasView] beneath an optional transparent front-buffered Jetpack Ink
 * [InProgressStrokesView] overlay so wet S Pen ink draws with minimal latency and zero Compose
 * recomposition during active writing. When [enableFrontBuffer] is false (used for secondary split/popup
 * panes so only one front-buffered SurfaceView competes for HWC scanout), live ink runs on the fast
 * 120 Hz unbuffered vector path with motion prediction.
 */
class HandwritingCanvasContainer(
    context: Context,
    private val enableFrontBuffer: Boolean = true
) : FrameLayout(context) {
    val canvasView = HandwritingCanvasView(context)
    var onPaneInteraction: (() -> Unit)? = null
    val inProgressStrokesView: InProgressStrokesView? = if (enableFrontBuffer) {
        InProgressStrokesView(context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    } else {
        null
    }

    init {
        canvasView.setMaxCachedPageNodes(if (enableFrontBuffer) 5 else 4)
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        inProgressStrokesView?.let { wetView ->
            addView(
                wetView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
            canvasView.attachInProgressStrokesView(wetView)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            onPaneInteraction?.invoke()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        return canvasView.onHoverEvent(event) || super.dispatchHoverEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val wetView = inProgressStrokesView ?: return
        if (InkRuntime.isAvailable) {
            runCatching { wetView.eagerInit() }
        }
    }
}

@Composable
fun HandwritingCanvas(
    modifier: Modifier = Modifier,
    pageAt: (Int) -> PagePreviewData?,
    onFocusPage: (Int, PageContent) -> Unit,
    imageDir: File?,
    content: PageContent,
    contentVersion: Long,
    discardPendingStrokesToken: Long = 0L,
    toolConfig: CanvasToolConfig,
    selection: SelectionSet,
    selectedBlockId: String? = null,
    selectedImageId: String? = null,
    resetZoomTrigger: Int = 0,
    sessionKey: String = "",
    initialZoomPercent: Int = 100,
    currentPageIndex: Int = 0,
    pageJumpToken: Int = 0,
    cacheWarmVersion: Long = 0L,
    memoryTrimGeneration: Int = 0,
    onScrollPageHint: ((Int) -> Unit)? = null,
    registerCacheInvalidator: ((() -> Unit) -> (() -> Unit))? = null,
    onContentMutated: (previous: PageContent, updated: PageContent) -> Unit,
    onStrokesCommittedToPage: (pageIndex: Int, pageId: String?, strokes: List<InkStroke>) -> Unit = { _, _, _ -> },
    onSelectionChanged: (SelectionSet) -> Unit,
    onAlignmentLasso: ((List<Pair<Float, Float>>) -> Unit)? = null,
    onRequestTextInput: (pageX: Float, pageY: Float, existing: CanvasTextBox?) -> Unit,
    onZoomChanged: (Int) -> Unit,
    onBlockSelected: (String?) -> Unit = {},
    onImageSelected: (String?) -> Unit = {},
    onRequestEditBlock: (CanvasBlock) -> Unit = {},
    onToggleBlockTab: (blockId: String, tabIndex: Int) -> Unit = { _, _ -> },
    onToggleBlockExpand: (blockId: String) -> Unit = {},
    onReferenceLinkClicked: (notebookId: String, pageIndex: Int) -> Unit = { _, _ -> },
    onPullAddPage: (PaperTemplate, String) -> Unit = { _, _ -> },
    onMoveSelectionToPage: (Int, Int, SelectionSet, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onMoveBlockToPage: (Int, Int, String, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onMoveImageToPage: (Int, Int, String, Float, Float) -> Unit = { _, _, _, _, _ -> },
    clearCaptureToken: Int = 0,
    onCapturedRegionChanged: (CapturedRegion?) -> Unit = {},
    onCaptureDragStart: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragMove: (Float, Float) -> Unit = { _, _ -> },
    onCaptureDragEnd: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragCancel: () -> Unit = {},
    enableFrontBuffer: Boolean = true,
    onPaneInteraction: (() -> Unit)? = null,
    pageTileCache: PageTileCache? = null,
    showTileGridOverlay: Boolean = false,
    pdfDarkMode: Boolean = false,
    themeFontTag: String = ThemeTypefaces.currentFontTag,
    pdfTextOverlay: com.noteit.app.pdf.PdfTextOverlay? = null,
    onPdfPageTap: ((pageId: String, normX: Float, normY: Float) -> Unit)? = null,
    onPdfSelectionHandleDrag: ((isStartHandle: Boolean, normX: Float, normY: Float) -> Unit)? = null,
    onPdfLongPressDrag: ((normX: Float, normY: Float) -> Unit)? = null,
    onPdfSelectionDragStateChanged: ((dragging: Boolean) -> Unit)? = null,
    onPdfSelectionDismiss: (() -> Unit)? = null,
    onPdfSelectionAnchorChanged: ((RectF?) -> Unit)? = null,
    onPageHold: ((PagePress) -> Unit)? = null,
) {
    val containerRef = androidx.compose.runtime.remember { arrayOfNulls<HandwritingCanvasContainer>(1) }
    androidx.compose.runtime.DisposableEffect(registerCacheInvalidator) {
        val unregister = registerCacheInvalidator?.invoke {
            containerRef[0]?.canvasView?.onBackgroundPageCacheUpdated()
        }
        onDispose { unregister?.invoke() }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            HandwritingCanvasContainer(ctx, enableFrontBuffer = enableFrontBuffer).apply {
                canvasView.tag = resetZoomTrigger
                containerRef[0] = this
            }
        },
        update = { container ->
            containerRef[0] = container
            container.onPaneInteraction = onPaneInteraction
            val view = container.canvasView
            view.onFocusPage = onFocusPage
            view.onScrollPageHint = onScrollPageHint
            view.onContentMutated = onContentMutated
            view.onStrokesCommittedToPage = onStrokesCommittedToPage
            view.applySavedZoomForSession(sessionKey, initialZoomPercent)
            val pageAccepted = view.setPages(currentPageIndex, pageAt, imageDir, pageJumpToken)
            view.pageTileCache = pageTileCache
            view.showTileGridOverlay = showTileGridOverlay
            view.setPdfDarkMode(pdfDarkMode)
            view.setThemeFontTag(themeFontTag)
            view.setCacheWarmVersion(cacheWarmVersion)
            view.onMemoryTrimmed(memoryTrimGeneration)
            view.setToolConfig(toolConfig)
            if (pageAccepted) {
                view.setContent(content, contentVersion, discardPendingStrokesToken)
            }
            view.setSelection(selection)
            view.setSelectedBlockId(selectedBlockId)
            view.setSelectedImageId(selectedImageId)
            view.onSelectionChanged = onSelectionChanged
            view.onAlignmentLasso = onAlignmentLasso
            view.pdfTextOverlay = pdfTextOverlay
            view.onPdfPageTap = onPdfPageTap
            view.onPdfSelectionHandleDrag = onPdfSelectionHandleDrag
            view.onPdfLongPressDrag = onPdfLongPressDrag
            view.onPdfSelectionDragStateChanged = onPdfSelectionDragStateChanged
            view.onPdfSelectionDismiss = onPdfSelectionDismiss
            view.onPdfSelectionAnchorChanged = onPdfSelectionAnchorChanged
            view.onPageHold = onPageHold
            view.onRequestTextInput = onRequestTextInput
            view.onZoomChanged = onZoomChanged
            view.onBlockSelected = onBlockSelected
            view.onImageSelected = onImageSelected
            view.onRequestEditBlock = onRequestEditBlock
            view.onToggleBlockTab = onToggleBlockTab
            view.onToggleBlockExpand = onToggleBlockExpand
            view.onReferenceLinkClicked = onReferenceLinkClicked
            view.onPullAddPage = onPullAddPage
            view.onMoveSelectionToPage = onMoveSelectionToPage
            view.onMoveBlockToPage = onMoveBlockToPage
            view.onMoveImageToPage = onMoveImageToPage
            view.onCapturedRegionChanged = onCapturedRegionChanged
            view.onCaptureDragStart = onCaptureDragStart
            view.onCaptureDragMove = onCaptureDragMove
            view.onCaptureDragEnd = onCaptureDragEnd
            view.onCaptureDragCancel = onCaptureDragCancel
            view.clearCapturedRegion(clearCaptureToken)
            if (view.tag != resetZoomTrigger) {
                view.tag = resetZoomTrigger
                view.resetZoom()
            }
        }
    )
}
