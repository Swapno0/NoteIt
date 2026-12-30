package com.noteit.app.ink

import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.ui.editor.PageContentCacheBudgets

/**
 * Bounded, byte-capped per-page undo/redo manager storing compact structural deltas
 * ([recordTransition]) while keeping full backward compatibility with snapshot [record].
 *
 * For typical pen-up, erase, or block-edit operations, a delta stores only the changed item(s)
 * (~1 KB) instead of duplicating the entire [PageContent] list (often several MB).
 */
class UndoRedoManager(
    private val maxHistory: Int = 60,
    private val maxBudgetBytes: Int = DEFAULT_BUDGET_BYTES
) {
    companion object {
        const val DEFAULT_BUDGET_BYTES: Int = 16 * 1024 * 1024
        private const val BASE_ENTRY_OVERHEAD_BYTES: Long = 128L
    }

    private data class IndexedItem<T>(val index: Int, val item: T)
    private data class ReplacedItem<T>(val index: Int, val before: T, val after: T)

    private sealed class ListDelta<T> {
        abstract fun applyForward(list: List<T>): List<T>
        abstract fun applyBackward(list: List<T>): List<T>
        abstract fun estimateBytes(itemWeight: (T) -> Long): Long

        class NoOp<T> : ListDelta<T>() {
            override fun applyForward(list: List<T>): List<T> = list
            override fun applyBackward(list: List<T>): List<T> = list
            override fun estimateBytes(itemWeight: (T) -> Long): Long = 0L
        }

        class Append<T>(private val added: List<T>) : ListDelta<T>() {
            override fun applyForward(list: List<T>): List<T> = list + added
            override fun applyBackward(list: List<T>): List<T> {
                val keep = (list.size - added.size).coerceAtLeast(0)
                return list.subList(0, keep).toList()
            }
            override fun estimateBytes(itemWeight: (T) -> Long): Long =
                64L + added.sumOf(itemWeight)
        }

        class RemoveAt<T>(private val removed: List<IndexedItem<T>>) : ListDelta<T>() {
            override fun applyForward(list: List<T>): List<T> {
                val removedIndices = HashSet<Int>(removed.size * 2)
                for (r in removed) removedIndices.add(r.index)
                val out = ArrayList<T>((list.size - removed.size).coerceAtLeast(0))
                for (i in list.indices) {
                    if (i !in removedIndices) out.add(list[i])
                }
                return out
            }
            override fun applyBackward(list: List<T>): List<T> {
                val out = ArrayList<T>(list.size + removed.size)
                var srcIdx = 0
                var remIdx = 0
                val total = list.size + removed.size
                for (targetIdx in 0 until total) {
                    if (remIdx < removed.size && removed[remIdx].index == targetIdx) {
                        out.add(removed[remIdx].item)
                        remIdx++
                    } else if (srcIdx < list.size) {
                        out.add(list[srcIdx])
                        srcIdx++
                    }
                }
                while (remIdx < removed.size) {
                    out.add(removed[remIdx++].item)
                }
                while (srcIdx < list.size) {
                    out.add(list[srcIdx++])
                }
                return out
            }
            override fun estimateBytes(itemWeight: (T) -> Long): Long =
                64L + removed.sumOf { 32L + itemWeight(it.item) }
        }

        class ReplaceAt<T>(private val changes: List<ReplacedItem<T>>) : ListDelta<T>() {
            override fun applyForward(list: List<T>): List<T> {
                val out = ArrayList<T>(list)
                for (c in changes) {
                    if (c.index in out.indices) out[c.index] = c.after
                }
                return out
            }
            override fun applyBackward(list: List<T>): List<T> {
                val out = ArrayList<T>(list)
                for (c in changes) {
                    if (c.index in out.indices) out[c.index] = c.before
                }
                return out
            }
            override fun estimateBytes(itemWeight: (T) -> Long): Long =
                64L + changes.sumOf { 48L + itemWeight(it.before) + itemWeight(it.after) }
        }

        class Splice<T>(
            private val prefixLen: Int,
            private val removed: List<T>,
            private val added: List<T>
        ) : ListDelta<T>() {
            override fun applyForward(list: List<T>): List<T> {
                val safePrefix = prefixLen.coerceIn(0, list.size)
                val suffixStart = (safePrefix + removed.size).coerceIn(safePrefix, list.size)
                val out = ArrayList<T>(safePrefix + added.size + (list.size - suffixStart))
                for (i in 0 until safePrefix) out.add(list[i])
                out.addAll(added)
                for (i in suffixStart until list.size) out.add(list[i])
                return out
            }
            override fun applyBackward(list: List<T>): List<T> {
                val safePrefix = prefixLen.coerceIn(0, list.size)
                val suffixStart = (safePrefix + added.size).coerceIn(safePrefix, list.size)
                val out = ArrayList<T>(safePrefix + removed.size + (list.size - suffixStart))
                for (i in 0 until safePrefix) out.add(list[i])
                out.addAll(removed)
                for (i in suffixStart until list.size) out.add(list[i])
                return out
            }
            override fun estimateBytes(itemWeight: (T) -> Long): Long =
                64L + removed.sumOf(itemWeight) + added.sumOf(itemWeight)
        }
    }

    private data class PageDelta(
        val strokes: ListDelta<InkStroke>,
        val shapes: ListDelta<CanvasShape>,
        val textBoxes: ListDelta<CanvasTextBox>,
        val images: ListDelta<CanvasImage>,
        val blocks: ListDelta<CanvasBlock>,
        val bytes: Long
    ) {
        val isNoOp: Boolean
            get() = strokes is ListDelta.NoOp &&
                shapes is ListDelta.NoOp &&
                textBoxes is ListDelta.NoOp &&
                images is ListDelta.NoOp &&
                blocks is ListDelta.NoOp

        fun applyForward(state: PageContent): PageContent = PageContent(
            strokes = strokes.applyForward(state.strokes),
            shapes = shapes.applyForward(state.shapes),
            textBoxes = textBoxes.applyForward(state.textBoxes),
            images = images.applyForward(state.images),
            blocks = blocks.applyForward(state.blocks)
        )

        fun applyBackward(state: PageContent): PageContent = PageContent(
            strokes = strokes.applyBackward(state.strokes),
            shapes = shapes.applyBackward(state.shapes),
            textBoxes = textBoxes.applyBackward(state.textBoxes),
            images = images.applyBackward(state.images),
            blocks = blocks.applyBackward(state.blocks)
        )
    }

    private sealed class UndoEntry(val bytes: Long) {
        class Delta(val delta: PageDelta) : UndoEntry(delta.bytes)
        class Snapshot(val state: PageContent, bytes: Long) : UndoEntry(bytes)
    }

    private val undoStack = ArrayDeque<UndoEntry>()
    private val redoStack = ArrayDeque<UndoEntry>()
    private var currentBytes: Long = 0L

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoSize: Int get() = undoStack.size
    val redoSize: Int get() = redoStack.size
    val estimatedBytes: Long get() = currentBytes

    /**
     * Records a full snapshot of [previousState]. Prefer [recordTransition] for delta efficiency.
     */
    fun record(previousState: PageContent) {
        val bytes = PageContentCacheBudgets.estimatePageContentBytes(previousState).toLong()
        clearRedo()
        undoStack.addLast(UndoEntry.Snapshot(previousState, bytes))
        currentBytes += bytes
        enforceLimits()
    }

    /**
     * Computes and records a compact structural delta from [previousState] to [nextState].
     * No-op transitions are ignored.
     */
    fun recordTransition(previousState: PageContent, nextState: PageContent) {
        val strokeDelta = computeListDelta(previousState.strokes, nextState.strokes)
        val shapeDelta = computeListDelta(previousState.shapes, nextState.shapes)
        val textDelta = computeListDelta(previousState.textBoxes, nextState.textBoxes)
        val imageDelta = computeListDelta(previousState.images, nextState.images)
        val blockDelta = computeListDelta(previousState.blocks, nextState.blocks)

        val isNoOp = strokeDelta is ListDelta.NoOp &&
            shapeDelta is ListDelta.NoOp &&
            textDelta is ListDelta.NoOp &&
            imageDelta is ListDelta.NoOp &&
            blockDelta is ListDelta.NoOp
        if (isNoOp) return

        val deltaBytes = BASE_ENTRY_OVERHEAD_BYTES +
            strokeDelta.estimateBytes(PageContentCacheBudgets::estimateStrokeBytes) +
            shapeDelta.estimateBytes { 128L } +
            textDelta.estimateBytes { 256L + it.text.length * 2L } +
            imageDelta.estimateBytes { 256L } +
            blockDelta.estimateBytes(PageContentCacheBudgets::estimateBlockBytes)

        val pageDelta = PageDelta(strokeDelta, shapeDelta, textDelta, imageDelta, blockDelta, deltaBytes)
        clearRedo()
        undoStack.addLast(UndoEntry.Delta(pageDelta))
        currentBytes += deltaBytes
        enforceLimits()
    }

    fun undo(currentState: PageContent): PageContent? {
        if (undoStack.isEmpty()) return null
        val entry = undoStack.removeLast()
        currentBytes = (currentBytes - entry.bytes).coerceAtLeast(0L)
        return when (entry) {
            is UndoEntry.Delta -> {
                redoStack.addLast(entry)
                currentBytes += entry.bytes
                entry.delta.applyBackward(currentState)
            }
            is UndoEntry.Snapshot -> {
                val redoBytes = PageContentCacheBudgets.estimatePageContentBytes(currentState).toLong()
                redoStack.addLast(UndoEntry.Snapshot(currentState, redoBytes))
                currentBytes += redoBytes
                entry.state
            }
        }
    }

    fun redo(currentState: PageContent): PageContent? {
        if (redoStack.isEmpty()) return null
        val entry = redoStack.removeLast()
        currentBytes = (currentBytes - entry.bytes).coerceAtLeast(0L)
        return when (entry) {
            is UndoEntry.Delta -> {
                undoStack.addLast(entry)
                currentBytes += entry.bytes
                entry.delta.applyForward(currentState)
            }
            is UndoEntry.Snapshot -> {
                val undoBytes = PageContentCacheBudgets.estimatePageContentBytes(currentState).toLong()
                undoStack.addLast(UndoEntry.Snapshot(currentState, undoBytes))
                currentBytes += undoBytes
                entry.state
            }
        }
    }

    /**
     * Evicts oldest redo entries first, then oldest undo entries (always keeping at least 1 undo
     * entry when non-empty) until total memory footprint is at or below [targetBytes].
     */
    fun trimToBytes(targetBytes: Int) {
        val limit = targetBytes.coerceAtLeast(0).toLong()
        while (currentBytes > limit && redoStack.isNotEmpty()) {
            val evicted = redoStack.removeFirst()
            currentBytes = (currentBytes - evicted.bytes).coerceAtLeast(0L)
        }
        while (currentBytes > limit && undoStack.size > 1) {
            val evicted = undoStack.removeFirst()
            currentBytes = (currentBytes - evicted.bytes).coerceAtLeast(0L)
        }
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        currentBytes = 0L
    }

    private fun clearRedo() {
        while (redoStack.isNotEmpty()) {
            val removed = redoStack.removeLast()
            currentBytes = (currentBytes - removed.bytes).coerceAtLeast(0L)
        }
    }

    private fun enforceLimits() {
        val safeMaxHistory = maxHistory.coerceAtLeast(1)
        while (undoStack.size > safeMaxHistory) {
            val evicted = undoStack.removeFirst()
            currentBytes = (currentBytes - evicted.bytes).coerceAtLeast(0L)
        }
        trimToBytes(maxBudgetBytes)
    }

    private fun <T> computeListDelta(before: List<T>, after: List<T>): ListDelta<T> {
        if (before === after) return ListDelta.NoOp()
        val beforeSize = before.size
        val afterSize = after.size

        // Fast path: pure append (most common: pen-up stroke commit)
        if (afterSize > beforeSize) {
            var allPrefixSame = true
            for (i in 0 until beforeSize) {
                if (before[i] !== after[i]) {
                    allPrefixSame = false
                    break
                }
            }
            if (allPrefixSame) {
                return ListDelta.Append(after.subList(beforeSize, afterSize).toList())
            }
        }

        // Fast path: pure deletion subsequence (most common: whole-stroke eraser)
        if (afterSize < beforeSize) {
            var bi = 0
            var ai = 0
            var removed: MutableList<IndexedItem<T>>? = null
            while (bi < beforeSize && ai < afterSize) {
                if (before[bi] === after[ai]) {
                    bi++
                    ai++
                } else {
                    if (removed == null) removed = ArrayList(beforeSize - afterSize)
                    removed.add(IndexedItem(bi, before[bi]))
                    bi++
                }
            }
            if (ai == afterSize) {
                if (removed == null) removed = ArrayList(beforeSize - bi)
                while (bi < beforeSize) {
                    removed.add(IndexedItem(bi, before[bi]))
                    bi++
                }
                return if (removed.isEmpty()) ListDelta.NoOp() else ListDelta.RemoveAt(removed)
            }
        }

        // Fast path: same-length replacement (block/textbox/image edits, lasso move)
        if (beforeSize == afterSize) {
            var changes: MutableList<ReplacedItem<T>>? = null
            for (i in 0 until beforeSize) {
                val b = before[i]
                val a = after[i]
                if (b !== a && b != a) {
                    if (changes == null) changes = ArrayList()
                    changes.add(ReplacedItem(i, b, a))
                }
            }
            return if (changes == null) ListDelta.NoOp() else ListDelta.ReplaceAt(changes)
        }

        // General lossless splice (partial erase, reorder, clear, mixed edits)
        var prefix = 0
        val minSize = minOf(beforeSize, afterSize)
        while (prefix < minSize && before[prefix] === after[prefix]) {
            prefix++
        }
        var suffix = 0
        val maxSuffix = minSize - prefix
        while (suffix < maxSuffix && before[beforeSize - 1 - suffix] === after[afterSize - 1 - suffix]) {
            suffix++
        }
        val removed = before.subList(prefix, beforeSize - suffix).toList()
        val added = after.subList(prefix, afterSize - suffix).toList()
        return if (removed.isEmpty() && added.isEmpty()) {
            ListDelta.NoOp()
        } else {
            ListDelta.Splice(prefix, removed, added)
        }
    }
}
