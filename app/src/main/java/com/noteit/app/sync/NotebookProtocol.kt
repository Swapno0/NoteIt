package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.SyncStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.security.MessageDigest
import java.util.UUID

/** Immutable, individually named records in appData. A restore cancels only observed trash tags.
 * Set union is independent of delivery order, device clocks, retries and concurrent writers. */
internal object NotebookHistory {
    const val KIND = "notebook_state"
    const val TRASH = "TRASH"
    const val RESTORE = "RESTORE"
    const val PURGE = "PURGE"

    fun trash(id: String) = NotebookEvent(id, TRASH, UUID.randomUUID().toString())
    fun purge(id: String) = NotebookEvent(id, PURGE, "permanent")

    fun outstanding(events: Collection<NotebookEvent>): List<NotebookEvent> {
        val restored = events.filter { it.operation == RESTORE }.mapTo(hashSetOf()) { it.tag }
        return events.filter { it.operation == TRASH && it.tag !in restored }
    }

    fun state(events: Collection<NotebookEvent>): NotebookState = when {
        events.any { it.operation == PURGE } -> NotebookState.PURGED
        outstanding(events).isNotEmpty() -> NotebookState.TRASHED
        else -> NotebookState.ACTIVE
    }

    fun name(event: NotebookEvent) = "state.${event.operation}.${event.tag}"

    fun parse(item: RemoteDriveItem): NotebookEvent? {
        if (item.trashed || item.itemKind != KIND && !item.name.startsWith("state.")) return null
        val parts = item.name.split('.')
        require(parts.size == 3 && parts[0] == "state" && parts[1] in setOf(TRASH, RESTORE, PURGE) &&
            parts[2].isNotBlank() && !item.noteItId.isNullOrBlank()) { "Unreadable notebook history. Sync paused." }
        return NotebookEvent(item.noteItId, parts[1], parts[2])
    }

    suspend fun reconcile(
        local: Set<NotebookEvent>,
        items: List<RemoteDriveItem>,
        publish: suspend (NotebookEvent) -> Unit
    ): Set<NotebookEvent> {
        val remote = items.mapNotNullTo(mutableSetOf(), ::parse)
        // Publish restorations first so a locally undone deletion never briefly hides the notebook.
        (local - remote).sortedBy { it.operation == TRASH }.forEach { publish(it) }
        return local + remote
    }
}

internal enum class NotebookState { ACTIVE, TRASHED, PURGED }
internal enum class ContentAction { SKIP, UPLOAD, DOWNLOAD, COMPARE, MISSING }

internal val RemoteDriveItem.revision: String get() = "$id:${version ?: "time-$modifiedTimeMs"}"

internal val NotebookEntity.dirty: Boolean get() =
    syncStatus == SyncStatus.DIRTY.name || (syncStatus == SyncStatus.LOCAL_ONLY.name &&
        !(id == "notebook-welcome" && localRevision == 0L && createdAt == updatedAt && driveFileId == null))

/** A compact common ancestor. No handwriting or image data is retained here. */
@Serializable
internal data class NotebookFingerprint(val metadata: String, val pages: Map<String, String>) {
    fun digest(): String = Companion.digest(
        buildString {
            append(metadata)
            for ((id, hash) in pages.entries.sortedBy { it.key }) {
                append('\n').append(id).append('=').append(hash)
            }
        }
    )

    companion object {
        private val json = PageContentSerializer.json
        private fun digest(raw: String): String = java.util.Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        )

        fun of(bundle: NotebookExportBundle): NotebookFingerprint {
            val metadata = bundle.copy(updatedAt = 0, createdAt = 0, embeddedImagesBase64 = emptyMap(), pages = emptyList())
            return NotebookFingerprint(
                digest(json.encodeToString(metadata)),
                bundle.pages.associate { it.id to digest(json.encodeToString(it.copy(updatedAt = 0))) }
            )
        }
    }
}

internal enum class CompareResolution { ACKNOWLEDGE_EQUAL, UPLOAD_LOCAL, APPLY_REMOTE, MERGE_OR_CONFLICT }

internal object PendingUploadHistory {
    const val MAX_ENTRIES = 16

    fun parse(raw: String?): Set<String> =
        raw.orEmpty().lineSequence().filter { it.isNotBlank() }.toSet()

    fun append(existing: String?, digest: String, maxEntries: Int = MAX_ENTRIES): String {
        val entries = existing.orEmpty().lineSequence().filter { it.isNotBlank() }.toMutableList()
        entries.remove(digest)
        entries.add(digest)
        return entries.takeLast(maxEntries).joinToString("\n")
    }
}

internal fun resolveCompare(
    left: NotebookFingerprint,
    right: NotebookFingerprint,
    base: NotebookFingerprint?,
    pendingSelfUploads: Set<String>
): CompareResolution = when {
    left == right -> CompareResolution.ACKNOWLEDGE_EQUAL
    right == base -> CompareResolution.UPLOAD_LOCAL
    right.digest() in pendingSelfUploads -> CompareResolution.UPLOAD_LOCAL
    left == base -> CompareResolution.APPLY_REMOTE
    else -> CompareResolution.MERGE_OR_CONFLICT
}

/** Only merge when both devices retained the same page identities. A reorder changes
 * pageIndex, so competing reorders or a reorder against a changed page fail closed. */
internal fun mergeIndependentPages(
    base: NotebookFingerprint,
    local: NotebookExportBundle,
    remote: NotebookExportBundle,
    left: NotebookFingerprint = NotebookFingerprint.of(local),
    right: NotebookFingerprint = NotebookFingerprint.of(remote)
): NotebookExportBundle? {
    if (local.id != remote.id || left.pages.keys != base.pages.keys || right.pages.keys != base.pages.keys) return null
    fun takeLeft(a: String?, b: String?, original: String?): Boolean? = when {
        a == b || a == original -> false
        b == original -> true
        else -> null
    }
    val meta = if (takeLeft(left.metadata, right.metadata, base.metadata) ?: return null) local else remote
    val byId = local.pages.associateBy { it.id }
    val merged = remote.pages.map { p ->
        if (takeLeft(left.pages[p.id], right.pages[p.id], base.pages[p.id]) ?: return null) byId.getValue(p.id) else p
    }.sortedBy { it.pageIndex }
    if (merged.indices.any { merged[it].pageIndex != it }) return null
    return meta.copy(pages = merged, updatedAt = maxOf(local.updatedAt, remote.updatedAt),
        embeddedImagesBase64 = remote.embeddedImagesBase64 + local.embeddedImagesBase64)
}
