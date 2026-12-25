package com.noteit.app.documents

/** Revision graph metadata is small; content is fetched only for current heads. */
internal object DocumentRevisions {
    const val PURGE_KIND = "document_purge"

    fun purgeFileName(docId: String): String = "document.$docId.PURGE.json"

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
