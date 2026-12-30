package com.noteit.app

import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.ui.editor.PageContentCacheBudgets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoRedoManagerTest {

    private fun pageWithLabel(label: String): PageContent {
        return PageContent(
            textBoxes = listOf(CanvasTextBox(id = label, x = 0f, y = 0f, text = label))
        )
    }

    @Test
    fun undoAndRedoRoundTripCorrectly() {
        val manager = UndoRedoManager(maxHistory = 10)
        val s0 = PageContent()
        val s1 = pageWithLabel("v1")
        val s2 = pageWithLabel("v2")

        manager.record(s0)
        manager.record(s1)
        assertTrue(manager.canUndo)
        assertFalse(manager.canRedo)

        val afterUndo1 = manager.undo(s2)
        assertEquals(s1, afterUndo1)
        assertTrue(manager.canRedo)

        val afterUndo2 = manager.undo(afterUndo1!!)
        assertEquals(s0, afterUndo2)
        assertFalse(manager.canUndo)

        val afterRedo = manager.redo(afterUndo2!!)
        assertEquals(s1, afterRedo)
    }

    @Test
    fun recordingNewStateClearsRedoStackAndEnforcesBound() {
        val manager = UndoRedoManager(maxHistory = 3)
        manager.record(pageWithLabel("1"))
        manager.record(pageWithLabel("2"))
        manager.record(pageWithLabel("3"))
        manager.record(pageWithLabel("4"))
        assertEquals(3, manager.undoSize)

        val undone = manager.undo(pageWithLabel("5"))
        assertEquals("4", undone!!.textBoxes.first().text)
        assertTrue(manager.canRedo)

        manager.record(undone)
        assertFalse(manager.canRedo)
        assertNull(manager.redo(pageWithLabel("6")))
    }

    private fun makeStroke(id: String, pointsCount: Int = 20): InkStroke = InkStroke(
        id = id,
        toolType = ToolType.FOUNTAIN,
        colorArgb = 0xFF000000,
        strokeWidth = 4f,
        points = List(pointsCount) { i -> StrokePoint(i.toFloat(), i.toFloat(), 0.5f, i.toLong()) }
    )

    @Test
    fun appendStrokeDeltaUsesTinyFootprintAndRoundTrips() {
        val baseStrokes = List(50) { makeStroke("base-$it", 40) }
        val s0 = PageContent(strokes = baseStrokes)
        val newStroke = makeStroke("added", 10)
        val s1 = s0.copy(strokes = s0.strokes + newStroke)

        val manager = UndoRedoManager(maxHistory = 20)
        manager.recordTransition(s0, s1)

        val fullPageBytes = PageContentCacheBudgets.estimatePageContentBytes(s0).toLong()
        assertTrue(
            "Expected delta (${manager.estimatedBytes}) to be much smaller than full page ($fullPageBytes)",
            manager.estimatedBytes < fullPageBytes / 10
        )

        val undone = manager.undo(s1)
        assertEquals(s0, undone)
        val redone = manager.redo(undone!!)
        assertEquals(s1, redone)
    }

    @Test
    fun removeAtEraseDeltaRestoresNonContiguousIndicesInOrder() {
        val s = List(6) { makeStroke("k-$it", 8) }
        val before = PageContent(strokes = s)
        val after = PageContent(strokes = listOf(s[0], s[2], s[5]))

        val manager = UndoRedoManager(maxHistory = 10)
        manager.recordTransition(before, after)

        val undone = manager.undo(after)
        assertEquals(before, undone)
        val redone = manager.redo(undone!!)
        assertEquals(after, redone)
    }

    @Test
    fun replaceAtBlockEditDeltaDoesNotCopyStrokes() {
        val strokes = List(30) { makeStroke("st-$it", 30) }
        val t0 = CanvasTextBox(id = "t1", x = 10f, y = 20f, text = "Hello")
        val t1 = t0.copy(text = "Hello World")
        val before = PageContent(strokes = strokes, textBoxes = listOf(t0))
        val after = before.copy(textBoxes = listOf(t1))

        val manager = UndoRedoManager(maxHistory = 10)
        manager.recordTransition(before, after)
        assertTrue(manager.estimatedBytes < 2048L)

        val undone = manager.undo(after)
        assertEquals(before, undone)
        val redone = manager.redo(undone!!)
        assertEquals(after, redone)
    }

    @Test
    fun spliceDeltaHandlesPartialEraseReplacementInMiddle() {
        val s = List(5) { makeStroke("m-$it", 8) }
        val partA = makeStroke("m-2a", 4)
        val partB = makeStroke("m-2b", 4)
        val before = PageContent(strokes = s)
        val after = PageContent(strokes = listOf(s[0], s[1], partA, partB, s[3], s[4]))

        val manager = UndoRedoManager(maxHistory = 10)
        manager.recordTransition(before, after)

        val undone = manager.undo(after)
        assertEquals(before, undone)
        val redone = manager.redo(undone!!)
        assertEquals(after, redone)
    }

    @Test
    fun byteBudgetEvictsOldestEntriesAndRetainsSingleLargeUndo() {
        val manager = UndoRedoManager(maxHistory = 50, maxBudgetBytes = 5_000)
        var state = PageContent()
        for (i in 0 until 20) {
            val next = state.copy(strokes = state.strokes + makeStroke("b-$i", 40))
            manager.recordTransition(state, next)
            state = next
        }
        assertTrue("Expected eviction below maxHistory=50, got ${manager.undoSize}", manager.undoSize in 1..4)
        assertTrue(manager.estimatedBytes <= 5_000L)

        // Single huge clear-page exceeding budget must still be kept so user can undo it.
        val cleared = PageContent()
        manager.recordTransition(state, cleared)
        assertEquals(1, manager.undoSize)
        assertEquals(state, manager.undo(cleared))
    }

    @Test
    fun trimToBytesEvictsRedoFirstThenOldestUndo() {
        val manager = UndoRedoManager(maxHistory = 20, maxBudgetBytes = 1_000_000)
        val s0 = PageContent()
        val s1 = s0.copy(strokes = listOf(makeStroke("1", 40)))
        val s2 = s1.copy(strokes = s1.strokes + makeStroke("2", 40))
        val s3 = s2.copy(strokes = s2.strokes + makeStroke("3", 40))
        manager.recordTransition(s0, s1)
        manager.recordTransition(s1, s2)
        manager.recordTransition(s2, s3)

        val cur = manager.undo(s3)!! // redo has 1 entry, undo has 2
        assertEquals(1, manager.redoSize)
        assertEquals(2, manager.undoSize)

        manager.trimToBytes(0)
        assertEquals(0, manager.redoSize)
        assertEquals(1, manager.undoSize)
        assertEquals(s1, manager.undo(cur))
    }

    @Test
    fun trimToBytesEvictsOldestRedoAndPreservesTopRedoDeltaChain() {
        val manager = UndoRedoManager(maxHistory = 20, maxBudgetBytes = 1_000_000)
        val s0 = PageContent()
        val s1 = s0.copy(strokes = listOf(makeStroke("1", 40)))
        val s2 = s1.copy(strokes = s1.strokes + makeStroke("2", 40))
        val s3 = s2.copy(strokes = s2.strokes + makeStroke("3", 40))
        manager.recordTransition(s0, s1)
        manager.recordTransition(s1, s2)
        manager.recordTransition(s2, s3)

        var cur = manager.undo(s3)!! // cur=s2, redo=[delta(s2->s3)]
        cur = manager.undo(cur)!!    // cur=s1, redo=[delta(s2->s3), delta(s1->s2)]
        assertEquals(2, manager.redoSize)

        // Trim just below total bytes so 1 redo entry (the oldest: s2->s3) is evicted while s1->s2 stays valid.
        val target = (manager.estimatedBytes - 1L).toInt()
        manager.trimToBytes(target)
        assertEquals(1, manager.redoSize)
        assertEquals("Top redo delta must cleanly reconstruct s2 from s1", s2, manager.redo(cur))
    }
}
