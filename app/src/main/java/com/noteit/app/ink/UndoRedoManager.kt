package com.noteit.app.ink

import com.noteit.app.model.PageContent

/**
 * Bounded per-page undo/redo manager storing immutable [PageContent] snapshots.
 */
class UndoRedoManager(private val maxHistory: Int = 60) {
    private val undoStack = ArrayDeque<PageContent>()
    private val redoStack = ArrayDeque<PageContent>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoSize: Int get() = undoStack.size
    val redoSize: Int get() = redoStack.size

    fun record(previousState: PageContent) {
        undoStack.addLast(previousState)
        while (undoStack.size > maxHistory) {
            undoStack.removeFirst()
        }
        redoStack.clear()
    }

    fun undo(currentState: PageContent): PageContent? {
        if (undoStack.isEmpty()) return null
        redoStack.addLast(currentState)
        return undoStack.removeLast()
    }

    fun redo(currentState: PageContent): PageContent? {
        if (redoStack.isEmpty()) return null
        undoStack.addLast(currentState)
        return redoStack.removeLast()
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
