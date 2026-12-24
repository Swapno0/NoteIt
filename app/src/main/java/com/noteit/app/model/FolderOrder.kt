package com.noteit.app.model

import kotlinx.serialization.Serializable

/** A single drag edits one sibling list, independently of names, moves and deletions. */
@Serializable
data class FolderOrder(
    val parentId: String?,
    val ids: List<String>,
    val updatedAt: Long
)

internal fun mergeFolderOrders(local: List<FolderOrder>, remote: List<FolderOrder>): List<FolderOrder> {
    val latest = linkedMapOf<String?, FolderOrder>()
    for (order in local.asSequence() + remote.asSequence()) {
        val previous = latest[order.parentId]
        if (previous == null || order.updatedAt > previous.updatedAt ||
            (order.updatedAt == previous.updatedAt && compareIds(order.ids, previous.ids) > 0)
        ) latest[order.parentId] = order
    }
    return latest.values.toList()
}

// Deterministic tie break when two devices reorder the same siblings in the same millisecond.
private fun compareIds(a: List<String>, b: List<String>): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val difference = a[i].compareTo(b[i])
        if (difference != 0) return difference
    }
    return a.size.compareTo(b.size)
}
