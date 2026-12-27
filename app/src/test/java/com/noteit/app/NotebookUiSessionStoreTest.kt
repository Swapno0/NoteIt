package com.noteit.app

import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.model.EraserMode
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.ShapeType
import com.noteit.app.model.ToolType
import com.noteit.app.ui.editor.NotebookUiSession
import com.noteit.app.ui.editor.NotebookUiSessionCodec
import com.noteit.app.ui.editor.SecondaryTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotebookUiSessionStoreTest {

    @Test
    fun clampZoomPercent_clampsToSupportedRange() {
        assertEquals(60, NotebookUiSessionCodec.clampZoomPercent(10))
        assertEquals(60, NotebookUiSessionCodec.clampZoomPercent(60))
        assertEquals(135, NotebookUiSessionCodec.clampZoomPercent(135))
        assertEquals(500, NotebookUiSessionCodec.clampZoomPercent(500))
        assertEquals(500, NotebookUiSessionCodec.clampZoomPercent(999))
    }

    @Test
    fun toolConfig_roundTripPreservesToolAndLeavesGlobalPrefsUntouched() {
        val original = CanvasToolConfig(
            toolType = ToolType.BRUSH,
            colorArgb = 0xFFDC2626,
            strokeWidth = 7.5f,
            opacity = 0.65f,
            pressureSensitivity = 0.9f,
            smoothing = 0.2f,
            eraserMode = EraserMode.PARTIAL,
            eraserRadius = 22f,
            eraseHighlighterOnly = true,
            shapeType = ShapeType.OVAL,
            shapeFillEnabled = true,
            shapeDashed = true,
            autoShapeSnapEnabled = true,
            palmRejectionMode = PalmRejectionMode.AUTO_STYLUS_PRIORITY,
            pageScrollDirection = PageScrollDirection.VERTICAL,
            motionPredictionEnabled = true
        )

        val session = NotebookUiSessionCodec.withToolConfig(
            NotebookUiSession(lastPageIndex = 4, zoomPercent = 145),
            original
        )
        val decoded = NotebookUiSessionCodec.decodeOrNull(NotebookUiSessionCodec.encode(session))!!

        val globalBase = CanvasToolConfig(
            autoShapeSnapEnabled = false,
            palmRejectionMode = PalmRejectionMode.STYLUS_ONLY,
            pageScrollDirection = PageScrollDirection.HORIZONTAL,
            motionPredictionEnabled = false
        )
        val restored = NotebookUiSessionCodec.applyToToolConfig(globalBase, decoded)

        assertEquals(4, decoded.lastPageIndex)
        assertEquals(145, decoded.zoomPercent)
        assertEquals(ToolType.BRUSH, restored.toolType)
        assertEquals(0xFFDC2626, restored.colorArgb)
        assertEquals(7.5f, restored.strokeWidth, 0.001f)
        assertEquals(0.65f, restored.opacity, 0.001f)
        assertEquals(0.9f, restored.pressureSensitivity, 0.001f)
        assertEquals(0.2f, restored.smoothing, 0.001f)
        assertEquals(EraserMode.PARTIAL, restored.eraserMode)
        assertEquals(22f, restored.eraserRadius, 0.001f)
        assertTrue(restored.eraseHighlighterOnly)
        assertEquals(ShapeType.OVAL, restored.shapeType)
        assertTrue(restored.shapeFillEnabled)
        assertTrue(restored.shapeDashed)

        // Global preferences from base must never be overwritten by per-notebook session
        assertFalse(restored.autoShapeSnapEnabled)
        assertEquals(PalmRejectionMode.STYLUS_ONLY, restored.palmRejectionMode)
        assertEquals(PageScrollDirection.HORIZONTAL, restored.pageScrollDirection)
        assertFalse(restored.motionPredictionEnabled)
    }

    @Test
    fun secondaryTools_mapsUnsupportedPenToFallbackWhileKeepingColorAndWidth() {
        val savedFountain = NotebookUiSession(
            toolType = ToolType.FOUNTAIN.name,
            colorArgb = 0xFF2563EB,
            strokeWidth = 6f
        )
        val restoredFountain = NotebookUiSessionCodec.applyToToolConfig(
            base = CanvasToolConfig(toolType = SecondaryTools.pen),
            saved = savedFountain,
            allowedTools = SecondaryTools.toolbar.toSet(),
            fallbackTool = SecondaryTools.pen
        )
        assertEquals(ToolType.BALLPOINT, restoredFountain.toolType)
        assertEquals(0xFF2563EB, restoredFountain.colorArgb)
        assertEquals(6f, restoredFountain.strokeWidth, 0.001f)

        val savedHighlighter = NotebookUiSession(
            toolType = ToolType.HIGHLIGHTER.name,
            colorArgb = 0xFFFDE047,
            strokeWidth = 28f,
            opacity = 0.42f
        )
        val restoredHighlighter = NotebookUiSessionCodec.applyToToolConfig(
            base = CanvasToolConfig(toolType = SecondaryTools.pen),
            saved = savedHighlighter,
            allowedTools = SecondaryTools.toolbar.toSet(),
            fallbackTool = SecondaryTools.pen
        )
        assertEquals(ToolType.HIGHLIGHTER, restoredHighlighter.toolType)
        assertEquals(0xFFFDE047, restoredHighlighter.colorArgb)
        assertEquals(28f, restoredHighlighter.strokeWidth, 0.001f)
        assertEquals(0.42f, restoredHighlighter.opacity, 0.001f)
    }

    @Test
    fun encodeDecodeMap_handlesRoundTripAndCorruptInput() {
        val map = mapOf(
            "nb-1" to NotebookUiSession(lastPageIndex = 2, zoomPercent = 120, toolType = ToolType.BALLPOINT.name),
            "nb-2" to NotebookUiSession(lastPageIndex = 9, zoomPercent = 85, toolType = ToolType.ERASER.name)
        )
        val decoded = NotebookUiSessionCodec.decodeMap(NotebookUiSessionCodec.encodeMap(map))
        assertEquals(map, decoded)
        assertTrue(NotebookUiSessionCodec.decodeMap("{not-json").isEmpty())
    }
}
