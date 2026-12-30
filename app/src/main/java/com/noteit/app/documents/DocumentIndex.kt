package com.noteit.app.documents

data class BacklinkEntry(
    val sourceDocId: String,
    val sourceTitle: String,
    val snippet: String,
    val blockId: String
)

data class OutgoingLinkEntry(
    val targetDocId: String,
    val displayLabel: String,
    val exists: Boolean
)

data class DocumentIndexSnapshot(
    val backlinksByDocId: Map<String, List<BacklinkEntry>> = emptyMap(),
    val outgoingByDocId: Map<String, List<OutgoingLinkEntry>> = emptyMap(),
    val docIdsByTag: Map<String, Set<String>> = emptyMap(),
    val tagsByDocId: Map<String, List<String>> = emptyMap()
) {
    fun backlinksFor(docId: String): List<BacklinkEntry> = backlinksByDocId[docId].orEmpty()
    fun outgoingFor(docId: String): List<OutgoingLinkEntry> = outgoingByDocId[docId].orEmpty()
    fun tagsFor(docId: String): List<String> = tagsByDocId[docId].orEmpty()

    /** Returns sorted (tag, count) pairs where count includes docs carrying this exact tag or nested subtags (`tag/...`). */
    fun tagCounts(): List<Pair<String, Int>> {
        val allTags = docIdsByTag.keys.sorted()
        return allTags.map { tag ->
            val docs = docIdsForTagPrefix(tag)
            tag to docs.size
        }
    }

    /** Returns all active doc IDs matching [tag] exactly or nested under `$tag/`. */
    fun docIdsForTagPrefix(tag: String): Set<String> {
        val normalized = DocumentIndexLogic.normalizeTag(tag) ?: return emptySet()
        val prefix = "$normalized/"
        val result = LinkedHashSet<String>()
        for ((k, ids) in docIdsByTag) {
            if (k == normalized || k.startsWith(prefix)) {
                result.addAll(ids)
            }
        }
        return result
    }

    companion object {
        val EMPTY = DocumentIndexSnapshot()
    }
}

internal data class ExtractedLink(
    val targetDocId: String,
    val displayLabel: String,
    val snippet: String,
    val blockId: String
)

internal data class IndexedDocData(
    val id: String,
    val title: String,
    val deleted: Boolean,
    val links: List<ExtractedLink>,
    val tags: Set<String>
)

/** Pure, JVM-testable indexing rules for wikilinks, backlinks, and hierarchical `#tags`. */
object DocumentIndexLogic {
    private val INLINE_TAG_REGEX = Regex("""(?<![\w/:#&])#([A-Za-z][A-Za-z0-9_/-]*)""")
    private val URL_REGEX = Regex("""https?://\S+""")
    private const val SNIPPET_RADIUS = 38

    fun normalizeTag(raw: String): String? {
        val cleaned = raw.trim()
            .removePrefix("#")
            .trim()
            .trim('/')
            .lowercase()
        if (cleaned.isEmpty()) return null
        if (!cleaned[0].isLetter()) return null
        return cleaned
    }

    fun buildSnippet(text: String, start: Int, end: Int): String {
        val len = text.length
        if (len == 0) return ""
        val s = start.coerceIn(0, len)
        val e = end.coerceIn(s, len)
        val rawStart = (s - SNIPPET_RADIUS).coerceAtLeast(0)
        val rawEnd = (e + SNIPPET_RADIUS).coerceAtMost(len)
        val prefix = if (rawStart > 0) "…" else ""
        val suffix = if (rawEnd < len) "…" else ""
        val core = text.substring(rawStart, rawEnd).replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        return "$prefix$core$suffix"
    }

    fun extractInlineTags(text: String): Set<String> {
        if (!text.contains('#')) return emptySet()
        // Blank out URLs so fragments like https://example.com/page#section aren't indexed as tags.
        val sanitized = if (text.contains("http")) {
            URL_REGEX.replace(text) { " ".repeat(it.value.length) }
        } else text
        val out = LinkedHashSet<String>()
        for (m in INLINE_TAG_REGEX.findAll(sanitized)) {
            normalizeTag(m.groupValues[1])?.let { out.add(it) }
        }
        return out
    }

    internal fun extractDocData(doc: TextDocument): IndexedDocData {
        if (doc.deleted) {
            return IndexedDocData(doc.id, doc.title, deleted = true, links = emptyList(), tags = emptySet())
        }
        val links = ArrayList<ExtractedLink>()
        val tags = LinkedHashSet<String>()

        DocumentPropertiesLogic.extractTags(doc.properties).forEach { raw ->
            normalizeTag(raw)?.let { tags.add(it) }
        }
        doc.tags.forEach { raw ->
            normalizeTag(raw)?.let { tags.add(it) }
        }

        for (block in doc.blocks) {
            if (block.kind == TextBlockKind.TABLE) continue
            if (block.kind != TextBlockKind.CODE) {
                tags.addAll(extractInlineTags(block.text))
            }
            for (sp in block.spans) {
                val targetId = sp.linkedDocId?.takeIf { it.isNotBlank() } ?: continue
                val s = sp.start.coerceIn(0, block.text.length)
                val e = sp.end.coerceIn(s, block.text.length)
                val label = if (s < e) block.text.substring(s, e) else ""
                val snippet = buildSnippet(block.text, s, e)
                links.add(ExtractedLink(targetId, label, snippet, block.id))
            }
            block.columns.forEachIndexed { colIdx, colText ->
                if (block.kind != TextBlockKind.CODE) {
                    tags.addAll(extractInlineTags(colText))
                }
                val colSpans = block.columnSpans.getOrElse(colIdx) { emptyList() }
                for (sp in colSpans) {
                    val targetId = sp.linkedDocId?.takeIf { it.isNotBlank() } ?: continue
                    val s = sp.start.coerceIn(0, colText.length)
                    val e = sp.end.coerceIn(s, colText.length)
                    val label = if (s < e) colText.substring(s, e) else ""
                    val snippet = buildSnippet(colText, s, e)
                    links.add(ExtractedLink(targetId, label, snippet, block.id))
                }
            }
        }

        return IndexedDocData(
            id = doc.id,
            title = doc.title,
            deleted = false,
            links = links,
            tags = tags
        )
    }

    fun buildSnapshot(docs: Collection<TextDocument>): DocumentIndexSnapshot {
        val builder = DocumentIndexBuilder()
        for (doc in docs) {
            builder.put(doc)
        }
        return builder.snapshot()
    }
}

/**
 * Incremental map-backed index maintained on DocumentStore's IO worker.
 * Updating or removing a single document is O(links + tags of that doc).
 */
class DocumentIndexBuilder {
    private val docs = LinkedHashMap<String, IndexedDocData>()

    fun clear() {
        docs.clear()
    }

    fun replaceAll(documents: Collection<TextDocument>): DocumentIndexSnapshot {
        docs.clear()
        for (doc in documents) {
            if (!doc.deleted) {
                docs[doc.id] = DocumentIndexLogic.extractDocData(doc)
            }
        }
        return snapshot()
    }

    fun put(doc: TextDocument): DocumentIndexSnapshot {
        if (doc.deleted) {
            docs.remove(doc.id)
        } else {
            docs[doc.id] = DocumentIndexLogic.extractDocData(doc)
        }
        return snapshot()
    }

    /** Updates the index only when title, deleted flag, links, or tags actually changed; otherwise returns null. */
    fun putIfChanged(doc: TextDocument): DocumentIndexSnapshot? {
        if (doc.deleted) {
            return if (docs.remove(doc.id) != null) snapshot() else null
        }
        val next = DocumentIndexLogic.extractDocData(doc)
        val prev = docs[doc.id]
        if (prev == next) return null
        docs[doc.id] = next
        return snapshot()
    }

    fun remove(docId: String): DocumentIndexSnapshot {
        docs.remove(docId)
        return snapshot()
    }

    fun snapshot(): DocumentIndexSnapshot {
        if (docs.isEmpty()) return DocumentIndexSnapshot.EMPTY
        val activeIds = docs.keys
        val backlinks = HashMap<String, MutableList<BacklinkEntry>>()
        val outgoing = HashMap<String, MutableList<OutgoingLinkEntry>>()
        val byTag = HashMap<String, MutableSet<String>>()
        val tagsByDoc = HashMap<String, List<String>>(docs.size)

        for (entry in docs.values) {
            if (entry.deleted) continue
            val sortedTags = entry.tags.sorted()
            if (sortedTags.isNotEmpty()) {
                tagsByDoc[entry.id] = sortedTags
                for (tag in sortedTags) {
                    byTag.getOrPut(tag) { LinkedHashSet() }.add(entry.id)
                }
            }
            if (entry.links.isNotEmpty()) {
                val seenOutgoing = LinkedHashSet<String>()
                val outList = ArrayList<OutgoingLinkEntry>(entry.links.size)
                for (link in entry.links) {
                    val exists = link.targetDocId in activeIds
                    val liveTitle = docs[link.targetDocId]?.title?.takeIf { it.isNotBlank() }
                    val label = liveTitle ?: link.displayLabel.ifBlank { "Untitled document" }
                    if (seenOutgoing.add(link.targetDocId)) {
                        outList.add(OutgoingLinkEntry(link.targetDocId, label, exists))
                    }
                    if (exists && link.targetDocId != entry.id) {
                        val list = backlinks.getOrPut(link.targetDocId) { mutableListOf() }
                        val sourceTitle = entry.title.ifBlank { "Untitled document" }
                        list.add(
                            BacklinkEntry(
                                sourceDocId = entry.id,
                                sourceTitle = sourceTitle,
                                snippet = link.snippet,
                                blockId = link.blockId
                            )
                        )
                    }
                }
                if (outList.isNotEmpty()) {
                    outgoing[entry.id] = outList
                }
            }
        }

        val sortedBacklinks = backlinks.mapValues { (_, list) ->
            list.sortedBy { it.sourceTitle.lowercase() }
        }
        return DocumentIndexSnapshot(
            backlinksByDocId = sortedBacklinks,
            outgoingByDocId = outgoing,
            docIdsByTag = byTag,
            tagsByDocId = tagsByDoc
        )
    }
}
