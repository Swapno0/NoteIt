package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageExportBundle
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

@Serializable
internal data class PageManifestEntry(
    val id: String,
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val template: String,
    val paperColorHex: String,
    val pdfPageIndex: Int? = null,
    val pdfFileName: String? = null,
    val bookmarkLabel: String? = null,
    val bookmarkColorHex: String? = null,
    val updatedAt: Long,
    val pageHash: String,
    val pageBlobName: String
)

@Serializable
internal data class NotebookManifestV2(
    val schemaVersion: Int = 2,
    val id: String,
    val title: String,
    val folderId: String? = null,
    val coverColorHex: String,
    val coverStyle: String,
    val defaultTemplate: String,
    val defaultPaperColorHex: String,
    val isFavorite: Boolean = false,
    val hasPdfBackground: Boolean = false,
    val pdfFileName: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val isDatabaseNotebook: Boolean = false,
    val pages: List<PageManifestEntry>,
    val images: List<String> = emptyList()
)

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

        /** Exact v1-compatible metadata digest so v1 <-> v2 migration never causes spurious conflicts. */
        fun metadataHash(bundleMetadata: NotebookExportBundle): String {
            val normalized = bundleMetadata.copy(
                schemaVersion = 1,
                updatedAt = 0,
                createdAt = 0,
                embeddedImagesBase64 = emptyMap(),
                pages = emptyList()
            )
            return digest(json.encodeToString(normalized))
        }

        fun metadataHash(manifest: NotebookManifestV2): String = metadataHash(
            NotebookExportBundle(
                schemaVersion = 1,
                id = manifest.id,
                title = manifest.title,
                folderId = manifest.folderId,
                coverColorHex = manifest.coverColorHex,
                coverStyle = manifest.coverStyle,
                defaultTemplate = manifest.defaultTemplate,
                defaultPaperColorHex = manifest.defaultPaperColorHex,
                isFavorite = manifest.isFavorite,
                hasPdfBackground = manifest.hasPdfBackground,
                pdfFileName = manifest.pdfFileName,
                createdAt = 0,
                updatedAt = 0,
                pages = emptyList(),
                embeddedImagesBase64 = emptyMap(),
                isDatabaseNotebook = manifest.isDatabaseNotebook
            )
        )

        /** Exact v1-compatible per-page digest. */
        fun pageHash(page: PageExportBundle): String =
            digest(json.encodeToString(page.copy(updatedAt = 0)))

        fun blobHexFromPageHash(pageHash: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(pageHash.toByteArray(Charsets.UTF_8))
            return buildString(24) {
                for (i in 0 until 12) {
                    val b = bytes[i].toInt() and 0xFF
                    append("0123456789abcdef"[b ushr 4])
                    append("0123456789abcdef"[b and 0x0F])
                }
            }
        }

        fun pageBlobName(notebookId: String, pageId: String, pageHash: String): String =
            "page.$notebookId.$pageId.${blobHexFromPageHash(pageHash)}.nbin.gz"

        fun imageBlobName(notebookId: String, fileName: String): String =
            "img.$notebookId.$fileName"

        fun of(bundle: NotebookExportBundle): NotebookFingerprint {
            return NotebookFingerprint(
                metadataHash(bundle),
                bundle.pages.associate { it.id to pageHash(it) }
            )
        }

        fun of(manifest: NotebookManifestV2): NotebookFingerprint {
            return NotebookFingerprint(
                metadataHash(manifest),
                manifest.pages.associate { it.id to it.pageHash }
            )
        }
    }
}

internal fun isV2ManifestItem(item: RemoteDriveItem): Boolean =
    item.itemKind == DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST ||
        item.name.endsWith(DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX)

internal data class RemoteNotebookSelection(
    val primary: RemoteDriveItem?,
    val supersededV1: List<RemoteDriveItem>,
    val hasDuplicateConflict: Boolean
)

/**
 * Prefers a single v2 manifest over any leftover v1 `.noteit.gz` bundle from an interrupted migration,
 * while failing closed on multiple manifests or multiple v1 bundles.
 */
internal fun selectCanonicalRemoteNotebook(candidates: List<RemoteDriveItem>): RemoteNotebookSelection {
    if (candidates.isEmpty()) return RemoteNotebookSelection(null, emptyList(), false)
    val manifests = candidates.filter(::isV2ManifestItem)
    val v1s = candidates.filterNot(::isV2ManifestItem)
    return when {
        manifests.size > 1 -> RemoteNotebookSelection(null, emptyList(), hasDuplicateConflict = true)
        manifests.size == 1 -> RemoteNotebookSelection(manifests.single(), v1s, hasDuplicateConflict = false)
        v1s.size > 1 -> RemoteNotebookSelection(null, emptyList(), hasDuplicateConflict = true)
        else -> RemoteNotebookSelection(v1s.singleOrNull(), emptyList(), hasDuplicateConflict = false)
    }
}

internal fun computePagesToUpload(
    manifest: NotebookManifestV2,
    existingPageBlobNames: Set<String>
): List<PageManifestEntry> = manifest.pages.filter { it.pageBlobName !in existingPageBlobNames }

internal fun computeImagesToUpload(
    notebookId: String,
    imageFileNames: Collection<String>,
    existingImageBlobNames: Set<String>
): List<String> = imageFileNames.distinct().filter {
    NotebookFingerprint.imageBlobName(notebookId, it) !in existingImageBlobNames
}

internal fun computeOrphanBlobsToDelete(
    manifest: NotebookManifestV2,
    remotePageBlobs: List<RemoteDriveItem>,
    remoteImageBlobs: List<RemoteDriveItem>,
    legacyV1Items: List<RemoteDriveItem>
): List<RemoteDriveItem> {
    val livePages = manifest.pages.mapTo(HashSet(manifest.pages.size)) { it.pageBlobName }
    val liveImages = manifest.images.mapTo(HashSet(manifest.images.size)) {
        NotebookFingerprint.imageBlobName(manifest.id, it)
    }
    return remotePageBlobs.filter { it.name !in livePages } +
        remoteImageBlobs.filter { it.name !in liveImages } +
        legacyV1Items
}

/** Three-way per-page merge for v2 manifests with the exact same fail-closed guarantees as v1. */
internal fun mergeManifests(
    base: NotebookFingerprint,
    local: NotebookManifestV2,
    remote: NotebookManifestV2,
    left: NotebookFingerprint = NotebookFingerprint.of(local),
    right: NotebookFingerprint = NotebookFingerprint.of(remote)
): NotebookManifestV2? {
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
    return meta.copy(
        pages = merged,
        updatedAt = maxOf(local.updatedAt, remote.updatedAt),
        images = (local.images + remote.images).distinct()
    )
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
