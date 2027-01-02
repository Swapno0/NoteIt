package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContent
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
        val looksLikePurge = parts.size >= 2 && parts[0] == "state" && parts[1] == PURGE
        if (looksLikePurge) {
            require(parts.size == 3 && parts[2].isNotBlank() && !item.noteItId.isNullOrBlank()) {
                "Unreadable notebook history. Sync paused."
            }
            return NotebookEvent(item.noteItId, PURGE, parts[2])
        }
        val valid = parts.size == 3 &&
            parts[0] == "state" &&
            parts[1] in setOf(TRASH, RESTORE) &&
            parts[2].isNotBlank() &&
            !item.noteItId.isNullOrBlank()
        if (!valid) return null
        return NotebookEvent(item.noteItId!!, parts[1], parts[2])
    }

    fun isCoveredByArchive(event: NotebookEvent, archive: SyncHistoryArchivePayload): Boolean {
        if (event.notebookId in archive.purgedNotebookIds) return true
        if (event.operation == TRASH || event.operation == RESTORE) {
            if (event.tag in archive.resolvedNotebookRestores[event.notebookId].orEmpty()) return true
        }
        return false
    }

    suspend fun reconcile(
        local: Set<NotebookEvent>,
        items: List<RemoteDriveItem>,
        archive: SyncHistoryArchivePayload = SyncHistoryArchivePayload.EMPTY,
        publish: suspend (NotebookEvent) -> Unit
    ): Set<NotebookEvent> {
        val remote = items.mapNotNullTo(mutableSetOf(), ::parse)
        // Publish restorations first so a locally undone deletion never briefly hides the notebook.
        (local - remote)
            .filterNot { isCoveredByArchive(it, archive) }
            .sortedBy { it.operation == TRASH }
            .forEach { publish(it) }
        return local + remote
    }
}

internal enum class NotebookState { ACTIVE, TRASHED, PURGED }
internal enum class ContentAction { SKIP, UPLOAD, DOWNLOAD, COMPARE, MISSING }

internal val RemoteDriveItem.revision: String
    get() = "$id:${md5Checksum?.takeIf { it.isNotBlank() }?.let { "md5-$it" } ?: version ?: "time-$modifiedTimeMs"}"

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
    val pageBlobName: String? = null,
    val contentHash: String? = null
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
internal data class NotebookFingerprint(
    val metadata: String,
    val pages: Map<String, String>,
    val metadataFields: Map<String, String>? = null,
    val pageOrder: List<String>? = null,
    val pageContentHashes: Map<String, String>? = null
) {
    fun digest(): String = Companion.digest(
        buildString {
            append(metadata)
            for ((id, hash) in pages.entries.sortedBy { it.key }) {
                append('\n').append(id).append('=').append(hash)
            }
            if (pageOrder != null) {
                append("\norder=").append(pageOrder.joinToString(","))
            }
        }
    )

    fun sameContentAs(other: NotebookFingerprint?): Boolean {
        if (other == null || metadata != other.metadata || pages != other.pages) return false
        if (pageOrder != null && other.pageOrder != null && pageOrder != other.pageOrder) return false
        return true
    }

    companion object {
        private val json = PageContentSerializer.json
        private val EMPTY_PAGE_CONTENT = PageContent()
        private val sha256 = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

        private fun sha256Bytes(bytes: ByteArray): ByteArray {
            val md = checkNotNull(sha256.get())
            md.reset()
            return md.digest(bytes)
        }

        private fun digest(raw: String): String = java.util.Base64.getEncoder().encodeToString(
            sha256Bytes(raw.toByteArray())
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

        fun metadataFields(manifest: NotebookManifestV2): Map<String, String> = linkedMapOf(
            "title" to manifest.title,
            "folderId" to json.encodeToString(manifest.folderId),
            "coverColorHex" to manifest.coverColorHex,
            "coverStyle" to manifest.coverStyle,
            "defaultTemplate" to manifest.defaultTemplate,
            "defaultPaperColorHex" to manifest.defaultPaperColorHex,
            "isFavorite" to manifest.isFavorite.toString(),
            "pdfFileName" to json.encodeToString(manifest.pdfFileName),
            "isDatabaseNotebook" to manifest.isDatabaseNotebook.toString()
        )

        fun metadataFields(bundle: NotebookExportBundle): Map<String, String> = linkedMapOf(
            "title" to bundle.title,
            "folderId" to json.encodeToString(bundle.folderId),
            "coverColorHex" to bundle.coverColorHex,
            "coverStyle" to bundle.coverStyle,
            "defaultTemplate" to bundle.defaultTemplate,
            "defaultPaperColorHex" to bundle.defaultPaperColorHex,
            "isFavorite" to bundle.isFavorite.toString(),
            "pdfFileName" to json.encodeToString(bundle.pdfFileName),
            "isDatabaseNotebook" to bundle.isDatabaseNotebook.toString()
        )

        /** Content-addressed per-page digest (independent of `pageIndex` and `updatedAt`). */
        fun pageHash(page: PageExportBundle): String =
            digest(json.encodeToString(page.copy(pageIndex = 0, updatedAt = 0)))

        fun pageHash(entry: PageManifestEntry, content: PageContent): String =
            pageHash(
                PageExportBundle(
                    id = entry.id,
                    pageIndex = 0,
                    widthPt = entry.widthPt,
                    heightPt = entry.heightPt,
                    template = entry.template,
                    paperColorHex = entry.paperColorHex,
                    pdfPageIndex = entry.pdfPageIndex,
                    pdfFileName = entry.pdfFileName,
                    content = content,
                    updatedAt = 0L,
                    bookmarkLabel = entry.bookmarkLabel,
                    bookmarkColorHex = entry.bookmarkColorHex
                )
            )

        /** Legacy v1/early-v2 digest that included `pageIndex`, kept for reading older Drive manifests. */
        fun legacyPageHashWithIndex(page: PageExportBundle): String =
            digest(json.encodeToString(page.copy(updatedAt = 0)))

        fun legacyPageHashWithIndex(entry: PageManifestEntry, content: PageContent): String =
            legacyPageHashWithIndex(
                PageExportBundle(
                    id = entry.id,
                    pageIndex = entry.pageIndex,
                    widthPt = entry.widthPt,
                    heightPt = entry.heightPt,
                    template = entry.template,
                    paperColorHex = entry.paperColorHex,
                    pdfPageIndex = entry.pdfPageIndex,
                    pdfFileName = entry.pdfFileName,
                    content = content,
                    updatedAt = 0L,
                    bookmarkLabel = entry.bookmarkLabel,
                    bookmarkColorHex = entry.bookmarkColorHex
                )
            )

        fun pageContentHash(page: PageExportBundle): String = pageHash(page)

        fun pageContentHash(entry: PageManifestEntry, content: PageContent): String = pageHash(entry, content)

        fun pageHashes(page: PageExportBundle): Pair<String, String> {
            val h = pageHash(page)
            return h to h
        }

        fun emptyPageHash(entry: PageManifestEntry): String = pageHash(entry, EMPTY_PAGE_CONTENT)

        fun legacyEmptyPageHash(entry: PageManifestEntry): String = legacyPageHashWithIndex(entry, EMPTY_PAGE_CONTENT)

        fun emptyPageContentHash(entry: PageManifestEntry): String = emptyPageHash(entry)

        fun matchesPageHash(entry: PageManifestEntry, content: PageContent, expectedHash: String): Boolean {
            if (pageHash(entry, content) == expectedHash) return true
            return entry.pageIndex != 0 && legacyPageHashWithIndex(entry, content) == expectedHash
        }

        fun matchesEmptyPageHash(entry: PageManifestEntry): Boolean {
            if (entry.pageHash == emptyPageHash(entry)) return true
            return entry.pageIndex != 0 && entry.pageHash == legacyEmptyPageHash(entry)
        }

        fun blobHexFromPageHash(pageHash: String): String {
            val bytes = sha256Bytes(pageHash.toByteArray(Charsets.UTF_8))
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
            val sorted = bundle.pages.sortedBy { it.pageIndex }
            return NotebookFingerprint(
                metadata = metadataHash(bundle),
                pages = bundle.pages.associate { it.id to pageHash(it) },
                metadataFields = metadataFields(bundle),
                pageOrder = sorted.map { it.id },
                pageContentHashes = sorted.associate { it.id to pageContentHash(it) }
            )
        }

        fun of(manifest: NotebookManifestV2): NotebookFingerprint {
            val sorted = manifest.pages.sortedBy { it.pageIndex }
            val resolvedContentHashes = sorted.mapNotNull { entry ->
                entry.effectiveContentHash()?.let { entry.id to it }
            }
            val pageContentHashes = if (resolvedContentHashes.size == sorted.size) {
                resolvedContentHashes.toMap()
            } else {
                null
            }
            return NotebookFingerprint(
                metadata = metadataHash(manifest),
                pages = manifest.pages.associate { it.id to it.pageHash },
                metadataFields = metadataFields(manifest),
                pageOrder = sorted.map { it.id },
                pageContentHashes = pageContentHashes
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
    val hasDuplicateConflict: Boolean,
    val duplicateManifests: List<RemoteDriveItem> = emptyList()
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
        manifests.size > 1 -> RemoteNotebookSelection(null, v1s, hasDuplicateConflict = true, duplicateManifests = manifests)
        manifests.size == 1 -> RemoteNotebookSelection(manifests.single(), v1s, hasDuplicateConflict = false)
        v1s.size > 1 -> RemoteNotebookSelection(null, emptyList(), hasDuplicateConflict = true)
        else -> RemoteNotebookSelection(v1s.singleOrNull(), emptyList(), hasDuplicateConflict = false)
    }
}

internal data class DuplicateManifestResolution(
    val winner: Pair<RemoteDriveItem, NotebookManifestV2>,
    val identicalExtras: List<RemoteDriveItem>,
    val divergentExtras: List<Pair<RemoteDriveItem, NotebookManifestV2>>
)

internal fun duplicateManifestConflictId(
    notebookId: String,
    loserDriveItemId: String,
    loserFingerprintDigest: String
): String = UUID.nameUUIDFromBytes(
    "dup-manifest:$notebookId:$loserDriveItemId:$loserFingerprintDigest".toByteArray(Charsets.UTF_8)
).toString()

internal fun classifyDuplicateManifests(
    candidates: List<Pair<RemoteDriveItem, NotebookManifestV2>>
): DuplicateManifestResolution {
    require(candidates.isNotEmpty()) { "At least one duplicate manifest candidate is required." }
    val ordered = candidates.sortedWith(
        compareByDescending<Pair<RemoteDriveItem, NotebookManifestV2>> { it.second.updatedAt }
            .thenByDescending { it.first.modifiedTimeMs }
            .thenBy { it.first.id }
    )
    val winner = ordered.first()
    val winnerFp = NotebookFingerprint.of(winner.second)
    val seenFingerprints = hashSetOf(winnerFp)
    val identicalExtras = mutableListOf<RemoteDriveItem>()
    val divergentExtras = mutableListOf<Pair<RemoteDriveItem, NotebookManifestV2>>()
    for (candidate in ordered.drop(1)) {
        val fp = NotebookFingerprint.of(candidate.second)
        if (!seenFingerprints.add(fp)) {
            identicalExtras.add(candidate.first)
        } else {
            divergentExtras.add(candidate)
        }
    }
    return DuplicateManifestResolution(
        winner = winner,
        identicalExtras = identicalExtras,
        divergentExtras = divergentExtras
    )
}

internal fun shouldAbortSyncPass(error: Throwable, canApply: () -> Boolean): Boolean {
    if (!canApply()) return true
    if (error is kotlinx.coroutines.CancellationException) return true
    if (error is Error) return true
    if (error is DriveApiException && (error.code == 401 || error.code == 429 || error.code >= 500)) return true
    if (error is java.io.IOException && error !is java.io.FileNotFoundException) return true
    return false
}

internal fun drivePdfName(notebookId: String, mainPdfName: String?, name: String): String =
    if (name == mainPdfName) "$notebookId.source.pdf" else name

internal fun liveDrivePdfNames(manifest: NotebookManifestV2): Set<String> =
    (listOfNotNull(manifest.pdfFileName) + manifest.pages.mapNotNull { it.pdfFileName })
        .filter { it.isNotBlank() }
        .mapTo(HashSet()) { drivePdfName(manifest.id, manifest.pdfFileName, it) }

internal fun PageManifestEntry.isSparseEmpty(): Boolean =
    pageBlobName.isNullOrBlank() || NotebookFingerprint.matchesEmptyPageHash(this)

internal fun PageManifestEntry.effectiveContentHash(): String? =
    contentHash?.takeIf { it.isNotBlank() }
        ?: if (isSparseEmpty()) NotebookFingerprint.emptyPageContentHash(this) else null

internal fun computePagesToUpload(
    manifest: NotebookManifestV2,
    existingPageBlobNames: Set<String>
): List<PageManifestEntry> = manifest.pages.filter { entry ->
    val blobName = entry.pageBlobName
    !blobName.isNullOrBlank() && blobName !in existingPageBlobNames
}

internal fun computeImagesToUpload(
    notebookId: String,
    imageFileNames: Collection<String>,
    existingImageBlobNames: Set<String>
): List<String> = imageFileNames.distinct().filter {
    NotebookFingerprint.imageBlobName(notebookId, it) !in existingImageBlobNames
}

internal const val ORPHAN_BLOB_GRACE_PERIOD_MS = 24L * 60L * 60L * 1000L

internal fun computeOrphanBlobsToDelete(
    manifest: NotebookManifestV2,
    remotePageBlobs: List<RemoteDriveItem>,
    remoteImageBlobs: List<RemoteDriveItem>,
    legacyV1Items: List<RemoteDriveItem>,
    remotePdfBlobs: List<RemoteDriveItem> = emptyList(),
    minAgeMs: Long = ORPHAN_BLOB_GRACE_PERIOD_MS,
    nowMs: Long = System.currentTimeMillis()
): List<RemoteDriveItem> {
    fun isOldEnough(item: RemoteDriveItem): Boolean =
        minAgeMs <= 0L || (item.modifiedTimeMs > 0L && (nowMs - item.modifiedTimeMs) >= minAgeMs)

    val livePages = manifest.pages.mapNotNullTo(HashSet(manifest.pages.size)) {
        it.pageBlobName?.takeIf(String::isNotBlank)
    }
    val liveImages = manifest.images.mapTo(HashSet(manifest.images.size)) {
        NotebookFingerprint.imageBlobName(manifest.id, it)
    }
    val livePdfs = liveDrivePdfNames(manifest)
    return remotePageBlobs.filter { it.name !in livePages && isOldEnough(it) } +
        remoteImageBlobs.filter { it.name !in liveImages && isOldEnough(it) } +
        legacyV1Items +
        remotePdfBlobs.filter { it.name !in livePdfs && isOldEnough(it) }
}

internal const val CONFLICT_BOOKMARK_COLOR_HEX = "#EF4444"

internal fun conflictCopyBookmarkLabel(existing: String?): String = when {
    existing.isNullOrBlank() -> "Conflict copy"
    existing.contains("(Conflict)") -> existing
    else -> "$existing (Conflict)"
}

internal fun sortNotebookIdsLightFirst(
    ids: Collection<String>,
    localById: Map<String, NotebookEntity>,
    remotePdfNotebookIds: Set<String>
): List<String> = ids.sortedWith(
    compareBy<String>(
        { id ->
            val nb = localById[id]
            val hasPdf = nb?.pdfFileName != null || id in remotePdfNotebookIds
            val heavyPages = (nb?.pageCount ?: 0) > 50
            when {
                nb != null && !hasPdf && !heavyPages -> 0
                nb == null && !hasPdf -> 1
                else -> 2
            }
        },
        { id -> localById[id]?.pageCount ?: 0 },
        { id -> id }
    )
)

internal enum class MergedPageOrigin { LOCAL, REMOTE }

internal data class MergedPagePlan(
    val entry: PageManifestEntry,
    val origin: MergedPageOrigin,
    val sourceEntry: PageManifestEntry,
    val isConflictCopy: Boolean = false
)

internal data class ManifestMergePlan(
    val manifest: NotebookManifestV2,
    val pages: List<MergedPagePlan>,
    val conflictPageCount: Int
)

/**
 * Structural + per-field metadata 3-way merge for v2 manifests.
 * - Independent metadata fields merge cleanly (ignoring derived `hasPdfBackground`).
 * - Page additions, inserted PDFs, untouched deletes, and single-side reorders merge cleanly.
 * - Competing edits to the same page (or delete-vs-edit) emit a sibling conflict copy
 *   right after the preserved page with a conflict bookmark, sharing the same PDF.
 * - Competing edits to the same metadata field, competing reorders, or 0-page outcomes fail closed (`null`).
 */
internal fun mergeManifestsDetailed(
    base: NotebookFingerprint,
    local: NotebookManifestV2,
    remote: NotebookManifestV2,
    left: NotebookFingerprint = NotebookFingerprint.of(local),
    right: NotebookFingerprint = NotebookFingerprint.of(remote),
    idGenerator: () -> String = { UUID.randomUUID().toString() }
): ManifestMergePlan? {
    if (local.id != remote.id || local.pages.isEmpty() || remote.pages.isEmpty()) return null
    if (local.pages.map { it.id }.distinct().size != local.pages.size) return null
    if (remote.pages.map { it.id }.distinct().size != remote.pages.size) return null

    fun takeLeft(a: String?, b: String?, original: String?): Boolean? = when {
        a == b || a == original -> false
        b == original -> true
        else -> null
    }

    val mergedMeta: NotebookManifestV2
    val baseMetaFields = base.metadataFields
    if (baseMetaFields != null) {
        val leftFields = left.metadataFields ?: NotebookFingerprint.metadataFields(local)
        val rightFields = right.metadataFields ?: NotebookFingerprint.metadataFields(remote)

        fun <T> mergeField(key: String, localVal: T, remoteVal: T): Pair<Boolean, T>? {
            val pickLeft = takeLeft(leftFields[key], rightFields[key], baseMetaFields[key]) ?: return null
            return pickLeft to if (pickLeft) localVal else remoteVal
        }

        val title = (mergeField("title", local.title, remote.title) ?: return null).second
        val folderId = (mergeField("folderId", local.folderId, remote.folderId) ?: return null).second
        val coverColorHex = (mergeField("coverColorHex", local.coverColorHex, remote.coverColorHex) ?: return null).second
        val coverStyle = (mergeField("coverStyle", local.coverStyle, remote.coverStyle) ?: return null).second
        val defaultTemplate = (mergeField("defaultTemplate", local.defaultTemplate, remote.defaultTemplate) ?: return null).second
        val defaultPaperColorHex = (mergeField("defaultPaperColorHex", local.defaultPaperColorHex, remote.defaultPaperColorHex) ?: return null).second
        val isFavorite = (mergeField("isFavorite", local.isFavorite, remote.isFavorite) ?: return null).second
        val pdfFileName = (mergeField("pdfFileName", local.pdfFileName, remote.pdfFileName) ?: return null).second
        val isDatabaseNotebook = (mergeField("isDatabaseNotebook", local.isDatabaseNotebook, remote.isDatabaseNotebook) ?: return null).second

        mergedMeta = remote.copy(
            title = title,
            folderId = folderId,
            coverColorHex = coverColorHex,
            coverStyle = coverStyle,
            defaultTemplate = defaultTemplate,
            defaultPaperColorHex = defaultPaperColorHex,
            isFavorite = isFavorite,
            pdfFileName = pdfFileName,
            isDatabaseNotebook = isDatabaseNotebook
        )
    } else {
        mergedMeta = if (takeLeft(left.metadata, right.metadata, base.metadata) ?: return null) local else remote
    }

    val localSorted = local.pages.sortedBy { it.pageIndex }
    val remoteSorted = remote.pages.sortedBy { it.pageIndex }
    val localById = localSorted.associateBy { it.id }
    val remoteById = remoteSorted.associateBy { it.id }
    val basePageIds = base.pages.keys

    fun isEdited(entry: PageManifestEntry, pageId: String): Boolean {
        val baseContent = base.pageContentHashes?.get(pageId)
        val entryContent = entry.effectiveContentHash()
        return if (baseContent != null && entryContent != null) {
            entryContent != baseContent
        } else {
            entry.pageHash != base.pages[pageId]
        }
    }

    fun samePageContent(l: PageManifestEntry, r: PageManifestEntry): Boolean {
        val lContent = l.effectiveContentHash()
        val rContent = r.effectiveContentHash()
        return if (lContent != null && rContent != null) {
            lContent == rContent
        } else {
            l.pageHash == r.pageHash
        }
    }

    val commonBaseIds = (basePageIds intersect localById.keys) intersect remoteById.keys
    val localCommon = localSorted.map { it.id }.filter { it in commonBaseIds }
    val remoteCommon = remoteSorted.map { it.id }.filter { it in commonBaseIds }

    val spineOrder: List<String> = if (base.pageOrder != null) {
        val baseCommon = base.pageOrder.filter { it in commonBaseIds }
        if (baseCommon.size != commonBaseIds.size) return null
        val localReordered = localCommon != baseCommon
        val remoteReordered = remoteCommon != baseCommon
        if (localReordered && remoteReordered && localCommon != remoteCommon) return null
        when {
            localReordered -> localCommon
            remoteReordered -> remoteCommon
            else -> baseCommon
        }
    } else {
        if (localCommon != remoteCommon) return null
        localCommon
    }

    val usedIds = (localById.keys + remoteById.keys).toMutableSet()
    fun nextUniqueId(): String {
        while (true) {
            val candidate = idGenerator()
            if (usedIds.add(candidate)) return candidate
        }
    }

    fun markConflictBookmark(e: PageManifestEntry): PageManifestEntry = e.copy(
        bookmarkLabel = conflictCopyBookmarkLabel(e.bookmarkLabel),
        bookmarkColorHex = e.bookmarkColorHex ?: CONFLICT_BOOKMARK_COLOR_HEX
    )

    var conflictPageCount = 0

    val remoteAfterAnchor = LinkedHashMap<String?, MutableList<MergedPagePlan>>()
    run {
        var anchor: String? = null
        for (p in remoteSorted) {
            if (p.id in commonBaseIds) {
                anchor = p.id
            } else if (p.id in basePageIds) {
                if (isEdited(p, p.id)) {
                    conflictPageCount++
                    remoteAfterAnchor.getOrPut(anchor) { mutableListOf() }.add(
                        MergedPagePlan(
                            entry = markConflictBookmark(p),
                            origin = MergedPageOrigin.REMOTE,
                            sourceEntry = p,
                            isConflictCopy = true
                        )
                    )
                }
            } else {
                val bucket = remoteAfterAnchor.getOrPut(anchor) { mutableListOf() }
                bucket.add(
                    MergedPagePlan(
                        entry = p,
                        origin = MergedPageOrigin.REMOTE,
                        sourceEntry = p
                    )
                )
                val lp = localById[p.id]
                if (lp != null && !samePageContent(lp, p)) {
                    conflictPageCount++
                    bucket.add(
                        MergedPagePlan(
                            entry = markConflictBookmark(lp).copy(id = nextUniqueId()),
                            origin = MergedPageOrigin.LOCAL,
                            sourceEntry = lp,
                            isConflictCopy = true
                        )
                    )
                }
            }
        }
    }

    val localAfterAnchor = LinkedHashMap<String?, MutableList<MergedPagePlan>>()
    run {
        var anchor: String? = null
        for (p in localSorted) {
            if (p.id in commonBaseIds) {
                anchor = p.id
            } else if (p.id in basePageIds) {
                if (isEdited(p, p.id)) {
                    conflictPageCount++
                    localAfterAnchor.getOrPut(anchor) { mutableListOf() }.add(
                        MergedPagePlan(
                            entry = markConflictBookmark(p),
                            origin = MergedPageOrigin.LOCAL,
                            sourceEntry = p,
                            isConflictCopy = true
                        )
                    )
                }
            } else if (p.id !in remoteById) {
                localAfterAnchor.getOrPut(anchor) { mutableListOf() }.add(
                    MergedPagePlan(
                        entry = p,
                        origin = MergedPageOrigin.LOCAL,
                        sourceEntry = p
                    )
                )
            }
        }
    }

    val emitted = mutableListOf<MergedPagePlan>()
    remoteAfterAnchor[null]?.let { emitted.addAll(it) }
    localAfterAnchor[null]?.let { emitted.addAll(it) }

    for (id in spineOrder) {
        val l = localById.getValue(id)
        val r = remoteById.getValue(id)
        if (samePageContent(l, r)) {
            emitted.add(MergedPagePlan(entry = r, origin = MergedPageOrigin.REMOTE, sourceEntry = r))
        } else {
            val lEdited = isEdited(l, id)
            val rEdited = isEdited(r, id)
            when {
                !lEdited && rEdited -> {
                    emitted.add(MergedPagePlan(entry = r, origin = MergedPageOrigin.REMOTE, sourceEntry = r))
                }
                lEdited && !rEdited -> {
                    emitted.add(MergedPagePlan(entry = l, origin = MergedPageOrigin.LOCAL, sourceEntry = l))
                }
                else -> {
                    emitted.add(MergedPagePlan(entry = r, origin = MergedPageOrigin.REMOTE, sourceEntry = r))
                    conflictPageCount++
                    emitted.add(
                        MergedPagePlan(
                            entry = markConflictBookmark(l).copy(id = nextUniqueId()),
                            origin = MergedPageOrigin.LOCAL,
                            sourceEntry = l,
                            isConflictCopy = true
                        )
                    )
                }
            }
        }
        remoteAfterAnchor[id]?.let { emitted.addAll(it) }
        localAfterAnchor[id]?.let { emitted.addAll(it) }
    }

    if (emitted.isEmpty()) return null

    val reindexed = emitted.mapIndexed { idx, item ->
        item.copy(entry = item.entry.copy(pageIndex = idx))
    }
    val mergedEntries = reindexed.map { it.entry }
    val mergedManifest = mergedMeta.copy(
        hasPdfBackground = mergedMeta.pdfFileName != null || mergedEntries.any { it.pdfFileName != null },
        pages = mergedEntries,
        updatedAt = maxOf(local.updatedAt, remote.updatedAt),
        images = (local.images + remote.images).distinct()
    )
    return ManifestMergePlan(
        manifest = mergedManifest,
        pages = reindexed,
        conflictPageCount = conflictPageCount
    )
}

/** Three-way per-page merge for v2 manifests; returns null when any page conflict copy is needed. */
internal fun mergeManifests(
    base: NotebookFingerprint,
    local: NotebookManifestV2,
    remote: NotebookManifestV2,
    left: NotebookFingerprint = NotebookFingerprint.of(local),
    right: NotebookFingerprint = NotebookFingerprint.of(remote)
): NotebookManifestV2? =
    mergeManifestsDetailed(base, local, remote, left, right)
        ?.takeIf { it.conflictPageCount == 0 }
        ?.manifest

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
    left.sameContentAs(right) -> CompareResolution.ACKNOWLEDGE_EQUAL
    right.sameContentAs(base) -> CompareResolution.UPLOAD_LOCAL
    right.digest() in pendingSelfUploads -> CompareResolution.UPLOAD_LOCAL
    left.sameContentAs(base) -> CompareResolution.APPLY_REMOTE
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
