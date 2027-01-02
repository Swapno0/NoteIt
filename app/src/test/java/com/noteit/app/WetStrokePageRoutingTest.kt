package com.noteit.app

import com.noteit.app.ink.PagePendingStrokeBuffer
import com.noteit.app.ink.PageStrokeTarget
import com.noteit.app.ink.mergeEraseResultWithConcurrentShapes
import com.noteit.app.ink.mergeEraseResultWithConcurrentStrokes
import com.noteit.app.ink.partitionFinishedStrokesByPage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WetStrokePageRoutingTest {

    private fun stroke(id: String): InkStroke = InkStroke(
        id = id,
        toolType = ToolType.FOUNTAIN,
        colorArgb = 0xFF1E293B,
        strokeWidth = 4f,
        opacity = 1f,
        pressureSensitivity = 0.7f,
        smoothing = 0.4f,
        points = listOf(StrokePoint(10f, 20f, 0.5f, 1L), StrokePoint(30f, 40f, 0.6f, 2L))
    )

    @Test
    fun strokeStartedOnPage0RoutesToPage0AfterSwitchingToPage1() {
        val page0 = PageStrokeTarget(pageIndex = 0, pageId = "p0")
        val page1 = PageStrokeTarget(pageIndex = 1, pageId = "p1")

        val (currentModels, otherBatches) = partitionFinishedStrokesByPage(
            entries = listOf(page0 to stroke("s-from-p0")),
            currentTarget = page1
        )

        assertTrue(currentModels.isEmpty())
        assertEquals(1, otherBatches.size)
        assertEquals(page0, otherBatches[0].target)
        assertEquals(listOf("s-from-p0"), otherBatches[0].strokes.map { it.id })
    }

    @Test
    fun mixedFinishedBatchSplitsCleanlyWithoutCrossPageBleed() {
        val page0 = PageStrokeTarget(pageIndex = 0, pageId = "p0")
        val page1 = PageStrokeTarget(pageIndex = 1, pageId = "p1")
        val page2 = PageStrokeTarget(pageIndex = 2, pageId = "p2")

        val (currentModels, otherBatches) = partitionFinishedStrokesByPage(
            entries = listOf(
                page0 to stroke("s0a"),
                page1 to stroke("s1a"),
                page2 to stroke("s2a"),
                page0 to stroke("s0b"),
                page1 to stroke("s1b")
            ),
            currentTarget = page1
        )

        assertEquals(listOf("s1a", "s1b"), currentModels.map { it.id })
        assertEquals(2, otherBatches.size)
        assertEquals(page0, otherBatches[0].target)
        assertEquals(listOf("s0a", "s0b"), otherBatches[0].strokes.map { it.id })
        assertEquals(page2, otherBatches[1].target)
        assertEquals(listOf("s2a"), otherBatches[1].strokes.map { it.id })
    }

    @Test
    fun pendingStrokeBufferIsolatesPagesAndHandlesUndoPerPage() {
        val buffer = PagePendingStrokeBuffer()
        val s0 = stroke("s0")
        val s1 = stroke("s1")
        val committedA = stroke("committed-a")
        val committedB = stroke("committed-b")

        buffer.addAll("p0", listOf(s0))
        buffer.addAll("p1", listOf(s1))

        // Reconciling page 1 with a delayed echo keeps s1 and does NOT leak s0.
        val p1Reconciled = buffer.reconcileContent(
            pageKey = "p1",
            incoming = PageContent(strokes = listOf(committedA, committedB)),
            current = PageContent(strokes = listOf(committedA, committedB, s1)),
            versionChanged = true
        )
        assertEquals(listOf("committed-a", "committed-b", "s1"), p1Reconciled.strokes.map { it.id })

        // Undo on page 1 clears ONLY page 1's pending buffer.
        val p1Undone = buffer.reconcileContent(
            pageKey = "p1",
            incoming = PageContent(strokes = listOf(committedA)),
            current = PageContent(strokes = listOf(committedA, committedB, s1)),
            versionChanged = true
        )
        assertEquals(listOf("committed-a"), p1Undone.strokes.map { it.id })

        // Returning to page 0 still merges pending s0 cleanly until DB commits it.
        val p0Merged = buffer.mergeForPage("p0", PageContent(strokes = listOf(committedA)))
        assertEquals(listOf("committed-a", "s0"), p0Merged.strokes.map { it.id })

        // Once committed, s0 is pruned and not duplicated.
        val p0AfterCommit = buffer.mergeForPage("p0", PageContent(strokes = listOf(committedA, s0)))
        assertEquals(listOf("committed-a", "s0"), p0AfterCommit.strokes.map { it.id })
    }

    @Test
    fun authoritativeResetPreventsSingleStrokeUndoResurrection() {
        val buffer = PagePendingStrokeBuffer()
        val s1 = stroke("s1")
        val s2 = stroke("s2")
        val s3 = stroke("s3")
        val otherPageStroke = stroke("other")

        buffer.addAll("p-empty", listOf(s1))
        buffer.addAll("p-other", listOf(otherPageStroke))

        // Empty page -> draw 1 stroke -> undo: incoming is empty, must NOT resurrect s1.
        val undoneToEmpty = buffer.reconcileContent(
            pageKey = "p-empty",
            incoming = PageContent(),
            current = PageContent(strokes = listOf(s1)),
            versionChanged = true,
            isAuthoritativeReset = true
        )
        assertTrue(undoneToEmpty.strokes.isEmpty())
        assertTrue(!buffer.hasPendingForPage("p-empty"))

        // 2 strokes -> draw 1 stroke -> undo: incoming has 2 strokes, must NOT resurrect s3.
        buffer.addAll("p-two", listOf(s3))
        val undoneToTwo = buffer.reconcileContent(
            pageKey = "p-two",
            incoming = PageContent(strokes = listOf(s1, s2)),
            current = PageContent(strokes = listOf(s1, s2, s3)),
            versionChanged = true,
            isAuthoritativeReset = true
        )
        assertEquals(listOf("s1", "s2"), undoneToTwo.strokes.map { it.id })
        assertTrue(!buffer.hasPendingForPage("p-two"))

        // Another page's pending buffer remains untouched.
        assertTrue(buffer.hasPendingForPage("p-other"))
    }

    @Test
    fun mergeEraseResultPreservesConcurrentStrokesAndShapesWithoutDuplicates() {
        val s1 = stroke("s1")
        val s2 = stroke("s2")
        val sNew = stroke("s-new")

        val mergedStrokes = mergeEraseResultWithConcurrentStrokes(
            snapshotStrokes = listOf(s1, s2),
            erasedStrokes = listOf(s1),
            currentStrokes = listOf(s1, s2, sNew)
        )
        assertEquals(listOf("s1", "s-new"), mergedStrokes.map { it.id })

        // Already present in erasedStrokes -> not duplicated.
        val mergedNoDup = mergeEraseResultWithConcurrentStrokes(
            snapshotStrokes = listOf(s1),
            erasedStrokes = listOf(s1, sNew),
            currentStrokes = listOf(s1, sNew)
        )
        assertEquals(listOf("s1", "s-new"), mergedNoDup.map { it.id })

        val sh1 = CanvasShape("sh1", ShapeType.RECTANGLE, 0f, 0f, 10f, 10f, 0xFF000000, strokeWidth = 2f, opacity = 1f)
        val sh2 = CanvasShape("sh2", ShapeType.RECTANGLE, 10f, 10f, 20f, 20f, 0xFF000000, strokeWidth = 2f, opacity = 1f)
        val shNew = CanvasShape("sh-new", ShapeType.OVAL, 20f, 20f, 30f, 30f, 0xFF000000, strokeWidth = 2f, opacity = 1f)
        val mergedShapes = mergeEraseResultWithConcurrentShapes(
            snapshotShapes = listOf(sh1, sh2),
            erasedShapes = listOf(sh1),
            currentShapes = listOf(sh1, sh2, shNew)
        )
        assertEquals(listOf("sh1", "sh-new"), mergedShapes.map { it.id })
    }
}
