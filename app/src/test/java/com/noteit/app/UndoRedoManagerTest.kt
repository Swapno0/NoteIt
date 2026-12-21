package com.noteit.app

import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.PageContent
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
}
