package com.noteit.app.documents

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class TextBlockKind {
    TEXT, H1, H2, H3, BULLET, NUMBER, TODO, TOGGLE,
    QUOTE, CODE, CALLOUT, TABLE, PDF,
    DIVIDER, IMAGE, AUDIO, TOC, COLUMNS_2, COLUMNS_3
}

@Serializable
enum class DocumentPropertyType { TEXT, NUMBER, DATE, CHECKBOX, LIST }

@Serializable
data class DocumentProperty(
    val id: String = UUID.randomUUID().toString(),
    val key: String = "",
    val value: String = "",
    val type: DocumentPropertyType = DocumentPropertyType.TEXT
)

@Serializable
data class InlineSpan(
    val start: Int,
    val end: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: String? = null,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val code: Boolean = false,
    val highlight: String? = null,
    val linkUrl: String? = null,
    val linkedDocId: String? = null
)

@Serializable
data class TextBlock(
    val id: String = UUID.randomUUID().toString(),
    val kind: TextBlockKind = TextBlockKind.TEXT,
    val text: String = "",
    val depth: Int = 0,
    val checked: Boolean = false,
    val collapsed: Boolean = false,
    val attachment: String? = null,
    val durationMs: Long = 0,
    val textColor: String = "default",
    val background: String = "default",
    val columns: List<String> = emptyList(),
    val columnWeights: List<Float> = emptyList(),
    val spans: List<InlineSpan> = emptyList(),
    val columnSpans: List<List<InlineSpan>> = emptyList(),
    val alignment: String = "left",
    // Legacy JSON deserialization only — tables removed from Documents UI.
    val tableRows: List<List<String>> = emptyList(),
    val pdfPageCount: Int = 0,
    val language: String = ""
)

@Serializable
data class TextDocument(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "Untitled document",
    val blocks: List<TextBlock> = listOf(TextBlock()),
    val revision: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
    val coverColor: String = "blue",
    val background: String = "default",
    val folderId: String? = null,
    val favorite: Boolean = false,
    val tags: List<String> = emptyList(),
    val properties: List<DocumentProperty> = emptyList()
) {
    fun sameContentAs(other: TextDocument): Boolean =
        title == other.title &&
            blocks == other.blocks &&
            deleted == other.deleted &&
            coverColor == other.coverColor &&
            background == other.background &&
            folderId == other.folderId &&
            favorite == other.favorite &&
            tags == other.tags &&
            properties == other.properties
}

object DocumentPropertiesLogic {
    fun extractTags(properties: List<DocumentProperty>): List<String> {
        val result = LinkedHashSet<String>()
        for (prop in properties) {
            if (prop.key.trim().equals("tags", ignoreCase = true)) {
                prop.value.split(',', '\n')
                    .map { it.trim().removePrefix("#").trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { result.add(it) }
            }
        }
        return result.toList()
    }

    fun syncTags(doc: TextDocument): TextDocument {
        val hasTagsProp = doc.properties.any { it.key.trim().equals("tags", ignoreCase = true) }
        return if (hasTagsProp) {
            doc.copy(tags = extractTags(doc.properties))
        } else {
            doc
        }
    }

    fun withProperties(doc: TextDocument, newProperties: List<DocumentProperty>): TextDocument {
        val hadTagsProp = doc.properties.any { it.key.trim().equals("tags", ignoreCase = true) }
        val hasTagsProp = newProperties.any { it.key.trim().equals("tags", ignoreCase = true) }
        val nextTags = if (hasTagsProp || hadTagsProp) extractTags(newProperties) else doc.tags
        return doc.copy(properties = newProperties, tags = nextTags)
    }
}

data class DocumentSummary(
    val id: String,
    val title: String,
    val revision: String,
    val deleted: Boolean,
    val folderId: String? = null,
    val coverColor: String = "blue",
    val updatedAt: Long = 0L,
    val syncedRevision: String? = null,
    val favorite: Boolean = false,
    val tags: List<String> = emptyList()
) {
    val isSynced: Boolean get() = revision == syncedRevision
}

data class SlashCommand(
    val key: String,
    val label: String,
    val kind: TextBlockKind,
    val aliases: List<String> = emptyList()
)

/** Pure editing rules shared by touch and hardware-keyboard commands. */
object TextEditing {
    val slashCommands: List<SlashCommand> = listOf(
        SlashCommand("text", "Text", TextBlockKind.TEXT),
        SlashCommand("h1", "Heading 1", TextBlockKind.H1, listOf("heading1")),
        SlashCommand("h2", "Heading 2", TextBlockKind.H2, listOf("heading2")),
        SlashCommand("h3", "Heading 3", TextBlockKind.H3, listOf("heading3")),
        SlashCommand("bullet", "Bulleted list", TextBlockKind.BULLET, listOf("ul", "list")),
        SlashCommand("number", "Numbered list", TextBlockKind.NUMBER, listOf("ol", "numbered")),
        SlashCommand("todo", "To-do list", TextBlockKind.TODO, listOf("check", "checkbox")),
        SlashCommand("toggle", "Toggle list", TextBlockKind.TOGGLE),
        SlashCommand("quote", "Quote", TextBlockKind.QUOTE, listOf("blockquote")),
        SlashCommand("code", "Code block", TextBlockKind.CODE, listOf("codeblock")),
        SlashCommand("callout", "Callout", TextBlockKind.CALLOUT, listOf("note", "tip", "warning")),
        SlashCommand("divider", "Divider", TextBlockKind.DIVIDER, listOf("hr", "line")),
        SlashCommand("image", "Image", TextBlockKind.IMAGE, listOf("img", "photo")),
        SlashCommand("audio", "Audio recording", TextBlockKind.AUDIO, listOf("voice", "record")),
        SlashCommand("pdf", "PDF attachment", TextBlockKind.PDF, listOf("file")),
        SlashCommand("toc", "Table of contents", TextBlockKind.TOC, listOf("contents")),
        SlashCommand("2col", "2 columns", TextBlockKind.COLUMNS_2, listOf("2columns", "columns", "col2")),
        SlashCommand("3col", "3 columns", TextBlockKind.COLUMNS_3, listOf("3columns", "col3"))
    )
    val commands = linkedMapOf(
        "text" to TextBlockKind.TEXT, "h1" to TextBlockKind.H1, "h2" to TextBlockKind.H2,
        "h3" to TextBlockKind.H3, "bullet" to TextBlockKind.BULLET, "number" to TextBlockKind.NUMBER,
        "todo" to TextBlockKind.TODO, "toggle" to TextBlockKind.TOGGLE,
        "quote" to TextBlockKind.QUOTE, "code" to TextBlockKind.CODE,
        "callout" to TextBlockKind.CALLOUT,
        "divider" to TextBlockKind.DIVIDER, "image" to TextBlockKind.IMAGE,
        "audio" to TextBlockKind.AUDIO, "pdf" to TextBlockKind.PDF, "toc" to TextBlockKind.TOC,
        "2col" to TextBlockKind.COLUMNS_2, "3col" to TextBlockKind.COLUMNS_3
    )
    fun isContinuousTextKind(kind: TextBlockKind): Boolean = when (kind) {
        TextBlockKind.TEXT,
        TextBlockKind.H1,
        TextBlockKind.H2,
        TextBlockKind.H3,
        TextBlockKind.BULLET,
        TextBlockKind.NUMBER,
        TextBlockKind.TODO,
        TextBlockKind.TOGGLE,
        TextBlockKind.QUOTE,
        TextBlockKind.CODE,
        TextBlockKind.CALLOUT -> true
        TextBlockKind.TABLE,
        TextBlockKind.PDF,
        TextBlockKind.DIVIDER,
        TextBlockKind.IMAGE,
        TextBlockKind.AUDIO,
        TextBlockKind.TOC,
        TextBlockKind.COLUMNS_2,
        TextBlockKind.COLUMNS_3 -> false
    }
    fun headingLevel(kind: TextBlockKind): Int? = when (kind) {
        TextBlockKind.H1 -> 1
        TextBlockKind.H2 -> 2
        TextBlockKind.H3 -> 3
        else -> null
    }
    fun shouldOpenProperties(
        blockIndex: Int,
        rawText: String,
        existingProperties: List<DocumentProperty>
    ): Boolean = blockIndex == 0 && rawText == "---" && existingProperties.isEmpty()
    fun columnCount(kind: TextBlockKind): Int = when (kind) {
        TextBlockKind.COLUMNS_2 -> 2
        TextBlockKind.COLUMNS_3 -> 3
        else -> 0
    }
    fun defaultColumnWeights(count: Int): List<Float> =
        if (count <= 0) emptyList() else List(count) { 1f / count }
    fun normalizeColumnTexts(columns: List<String>, count: Int): List<String> =
        if (count <= 0) emptyList() else List(count) { idx -> columns.getOrElse(idx) { "" } }
    fun normalizeColumnWeights(weights: List<Float>, count: Int, minWeight: Float = 0.18f): List<Float> {
        if (count <= 0) return emptyList()
        if (weights.size != count || weights.any { !it.isFinite() || it <= 0f }) {
            return defaultColumnWeights(count)
        }
        val clamped = weights.map { it.coerceAtLeast(minWeight) }
        val sum = clamped.sum()
        return if (sum <= 0f || !sum.isFinite()) defaultColumnWeights(count) else clamped.map { it / sum }
    }
    fun adjustColumnWeights(
        weights: List<Float>,
        dividerIndex: Int,
        deltaFraction: Float,
        minWeight: Float = 0.18f
    ): List<Float> {
        val count = weights.size
        if (count < 2 || dividerIndex !in 0 until (count - 1) || !deltaFraction.isFinite()) {
            return weights
        }
        val normalized = normalizeColumnWeights(weights, count, minWeight).toMutableList()
        val left = normalized[dividerIndex]
        val right = normalized[dividerIndex + 1]
        val pairSum = left + right
        val effectiveMin = minWeight.coerceAtMost(pairSum / 2f)
        val newLeft = (left + deltaFraction).coerceIn(effectiveMin, pairSum - effectiveMin)
        normalized[dividerIndex] = newLeft
        normalized[dividerIndex + 1] = pairSum - newLeft
        return normalized
    }
    fun filterCommands(rawText: String): List<SlashCommand> {
        if (!rawText.startsWith('/') || rawText.contains(' ') || rawText.length > 20) return emptyList()
        val query = rawText.drop(1).lowercase()
        return slashCommands.filter { cmd ->
            cmd.key.startsWith(query) ||
                cmd.aliases.any { it.startsWith(query) } ||
                cmd.label.lowercase().startsWith(query)
        }
    }
    fun matchCommand(rawText: String): TextBlockKind? = filterCommands(rawText).firstOrNull()?.kind
    fun bulletSymbol(depth: Int): String = when (depth.coerceAtLeast(0) % 3) {
        0 -> "•"
        1 -> "◦"
        else -> "▪"
    }
    fun toggleInlineFormat(text: String, selectionStart: Int, selectionEnd: Int, marker: String): Pair<String, IntRange> {
        val start = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val end = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val width = marker.length
        return when {
            start >= width && end + width <= text.length &&
                text.substring(start - width, start) == marker &&
                text.substring(end, end + width) == marker -> {
                val updated = text.substring(0, start - width) + text.substring(start, end) + text.substring(end + width)
                updated to (start - width)..(end - width)
            }
            start >= width && end - start >= width &&
                text.substring(start - width, start) == marker &&
                text.substring(end - width, end) == marker -> {
                val updated = text.substring(0, start - width) + text.substring(start, end - width) + text.substring(end)
                updated to (start - width)..(end - 2 * width)
            }
            end - start >= 2 * width &&
                text.substring(start, start + width) == marker &&
                text.substring(end - width, end) == marker -> {
                val updated = text.substring(0, start) + text.substring(start + width, end - width) + text.substring(end)
                updated to start..(end - 2 * width)
            }
            else -> {
                var wrapStart = start
                var wrapEnd = end
                if (wrapStart < wrapEnd) {
                    while (wrapStart < wrapEnd && text[wrapStart].isWhitespace()) wrapStart++
                    while (wrapEnd > wrapStart && text[wrapEnd - 1].isWhitespace()) wrapEnd--
                    if (wrapStart == wrapEnd) {
                        wrapStart = start
                        wrapEnd = end
                    }
                }
                val updated = text.substring(0, wrapStart) + marker + text.substring(wrapStart, wrapEnd) + marker + text.substring(wrapEnd)
                updated to (wrapStart + width)..(wrapEnd + width)
            }
        }
    }
    fun markdown(text: String): TextBlockKind? = when (text) {
        "# " -> TextBlockKind.H1; "## " -> TextBlockKind.H2; "### " -> TextBlockKind.H3
        "- ", "* ", "+ " -> TextBlockKind.BULLET; "1. " -> TextBlockKind.NUMBER
        "[] ", "[ ] " -> TextBlockKind.TODO
        "> " -> TextBlockKind.QUOTE
        ">> " -> TextBlockKind.TOGGLE
        "```" -> TextBlockKind.CODE
        "!> " -> TextBlockKind.CALLOUT
        "---" -> TextBlockKind.DIVIDER
        else -> null
    }
    fun isTrailingBlankTextBlock(block: TextBlock): Boolean =
        block.kind == TextBlockKind.TEXT &&
            block.depth == 0 &&
            block.text.isEmpty() &&
            block.spans.isEmpty() &&
            block.attachment == null

    fun ensureTrailingBlankBlock(blocks: List<TextBlock>): List<TextBlock> =
        if (blocks.lastOrNull()?.let(::isTrailingBlankTextBlock) == true) blocks
        else blocks + TextBlock()

    fun ensureTrailingEditableBlock(blocks: List<TextBlock>): List<TextBlock> {
        val last = blocks.lastOrNull()
        return if (last != null && isContinuousTextKind(last.kind)) blocks else blocks + TextBlock()
    }

    fun visible(blocks: List<TextBlock>): List<TextBlock> {
        var hiddenToggleDepth: Int? = null
        return blocks.filter { b ->
            if (b.kind == TextBlockKind.TABLE) return@filter false
            if (hiddenToggleDepth != null) {
                if (b.depth > hiddenToggleDepth!!) {
                    return@filter false
                } else {
                    hiddenToggleDepth = null
                }
            }
            if (b.kind == TextBlockKind.TOGGLE && b.collapsed) {
                hiddenToggleDepth = b.depth
            }
            true
        }
    }
    fun indent(blocks: List<TextBlock>, id: String, out: Boolean): List<TextBlock> {
        val i = blocks.indexOfFirst { it.id == id }
        if (i < 0) return blocks
        val current = blocks[i]
        val target = if (out) (current.depth - 1).coerceAtLeast(0)
            else (current.depth + 1).coerceAtMost(6)
        val delta = target - current.depth
        if (delta == 0) return blocks
        var end = i + 1
        while (end < blocks.size && blocks[end].depth > current.depth) end++
        return blocks.mapIndexed { j, b -> if (j in i until end) b.copy(depth = (b.depth + delta).coerceIn(0, 6)) else b }
    }
    fun indentMultiple(blocks: List<TextBlock>, ids: Collection<String>, out: Boolean): List<TextBlock> {
        if (ids.isEmpty()) return blocks
        val idSet = ids as? Set<String> ?: ids.toHashSet()
        val delta = if (out) -1 else 1
        var changed = false
        val updated = blocks.map { block ->
            if (block.id in idSet) {
                val nextDepth = (block.depth + delta).coerceIn(0, 6)
                if (nextDepth != block.depth) {
                    changed = true
                    block.copy(depth = nextDepth)
                } else block
            } else block
        }
        return if (changed) updated else blocks
    }
    fun number(blocks: List<TextBlock>, id: String): Int {
        val i = blocks.indexOfFirst { it.id == id }
        if (i < 0) return 1
        var n = 1
        for (j in i - 1 downTo 0) {
            val b = blocks[j]
            if (b.depth < blocks[i].depth) break
            if (b.depth == blocks[i].depth) { if (b.kind != TextBlockKind.NUMBER) break else n++ }
        }
        return n
    }

    /** Computes 1-based list numbers for every NUMBER block in a single O(N) pass. */
    fun computeListNumbers(blocks: List<TextBlock>): Map<String, Int> {
        if (blocks.isEmpty()) return emptyMap()
        val counters = IntArray(8)
        val result = HashMap<String, Int>()
        for (b in blocks) {
            val d = b.depth.coerceIn(0, counters.lastIndex)
            for (k in d + 1..counters.lastIndex) counters[k] = 0
            if (b.kind == TextBlockKind.NUMBER) {
                val n = counters[d] + 1
                counters[d] = n
                result[b.id] = n
            } else {
                counters[d] = 0
            }
        }
        return result
    }
}
