package com.noteit.app.documents

import com.noteit.app.sync.RemoteDriveItem

/** Revision graph metadata is small; content is fetched only for current heads. */
internal object DocumentRevisions {
    const val PURGE_KIND = "document_purge"
    const val MAX_MERGE_PARENTS = 4

    fun purgeFileName(docId: String): String = "document.$docId.PURGE.json"

    fun boundedParentSegment(headRevisions: List<String>, maxParents: Int = MAX_MERGE_PARENTS): String {
        val cleaned = headRevisions.map { it.trim() }.filter { it.isNotBlank() && it != "root" }.distinct()
        if (cleaned.isEmpty()) return "root"
        val bounded = if (cleaned.size > maxParents.coerceAtLeast(1)) {
            cleaned.takeLast(maxParents.coerceAtLeast(1))
        } else cleaned
        return bounded.joinToString("+")
    }

    fun conflictCopyTitle(baseTitle: String, suffix: String): String {
        val clean = baseTitle.trimEnd()
        return if (clean.endsWith(suffix)) clean else "$clean$suffix"
    }

    fun parsePurgeDocId(name: String, itemKind: String?, noteItId: String?): String? {
        if (itemKind == PURGE_KIND && !noteItId.isNullOrBlank()) return noteItId
        val parts = name.split('.')
        return if (parts.size == 4 && parts[0] == "document" && parts[2] == "PURGE" &&
            parts[3] == "json" && parts[1].isNotBlank()
        ) parts[1] else null
    }

    fun parsePurgedIds(raw: String?): Set<String> =
        raw.orEmpty().lineSequence().filter { it.isNotBlank() }.toSet()

    fun appendPurgedId(existing: String?, docId: String): String {
        val entries = existing.orEmpty().lineSequence().filter { it.isNotBlank() }.toMutableList()
        if (docId.isNotBlank() && docId !in entries) entries.add(docId)
        return entries.joinToString("\n")
    }

    fun heads(names: List<String>): List<String> {
        val valid = names.filter { it.split('.').let { parts -> parts.size == 5 && parts[0] == "document" && parts[4] == "json" } }.distinct()
        val parents = valid.flatMap { it.split('.')[3].split('+') }.toSet()
        return valid.filter { it.split('.')[2] !in parents }.sorted()
    }

    /**
     * Returns remote revision items strictly older than a settled head and its immediate parent(s),
     * leaving a 1-generation safety buffer so in-flight downloads are not disrupted.
     */
    fun prunableAncestors(remoteItems: List<RemoteDriveItem>, settledHeadName: String): List<RemoteDriveItem> {
        val headParts = settledHeadName.split('.')
        if (headParts.size != 5 || headParts[0] != "document" || headParts[4] != "json") {
            return emptyList()
        }
        val keepRevs = headParts[3].split('+').filter { it.isNotBlank() && it != "root" }.toSet()
        return remoteItems.filter { item ->
            if (item.trashed || item.name == settledHeadName) return@filter false
            val parts = item.name.split('.')
            parts.size == 5 &&
                parts[0] == "document" &&
                parts[4] == "json" &&
                parts[2] !in keepRevs
        }
    }

    fun conflictId(name: String): String = java.util.UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8)).toString()
    fun appendHistory(existingCsv: String?, revision: String, maxEntries: Int = 32): String {
        val entries = existingCsv.orEmpty().split(',').filter { it.isNotBlank() && it != revision }.toMutableList()
        if (revision.isNotBlank()) entries.add(revision)
        val bounded = if (entries.size > maxEntries) entries.takeLast(maxEntries) else entries
        return bounded.joinToString(",")
    }
    fun parseHistory(csv: String?): Set<String> =
        csv.orEmpty().split(',').filterTo(mutableSetOf()) { it.isNotBlank() }
    fun isKnownAncestor(base: String?, winnerRevision: String?, localHistory: Set<String>): Boolean =
        winnerRevision != null && (base == winnerRevision || winnerRevision in localHistory)
}
