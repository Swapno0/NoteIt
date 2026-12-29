package com.noteit.app.documents

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Parses Markdown (`.md`) files (including YAML frontmatter properties, tables, quotes, callouts,
 * fenced code blocks, and inline formatting) into typed [TextDocument] instances.
 */
class DocumentMarkdownImporter(private val context: Context) {

    suspend fun importFromUri(uri: Uri, folderId: String? = null): TextDocument? =
        withContext(Dispatchers.IO) {
            runCatching {
                val displayName = queryDisplayName(uri)
                val fallbackTitle = displayName
                    ?.removeSuffix(".md")
                    ?.removeSuffix(".MD")
                    ?.removeSuffix(".markdown")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "Imported document"
                val content = context.contentResolver.openInputStream(uri)?.use { stream ->
                    val buffer = ByteArray(MAX_IMPORT_BYTES + 1)
                    var total = 0
                    while (total < buffer.size) {
                        val read = stream.read(buffer, total, buffer.size - total)
                        if (read <= 0) break
                        total += read
                    }
                    require(total <= MAX_IMPORT_BYTES) { "Markdown file is too large (max 4 MB)" }
                    String(buffer, 0, total, Charsets.UTF_8)
                } ?: return@runCatching null
                parseMarkdown(content, fallbackTitle = fallbackTitle, folderId = folderId)
            }.getOrNull()
        }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    companion object {
        private const val MAX_IMPORT_BYTES = 4 * 1024 * 1024
        private val NUMBERED_REGEX = Regex("^(\\s*)(\\d+)\\.\\s+(.*)$")
        private val IMAGE_REGEX = Regex("^!\\[([^\\]]*)]\\(([^)]*)\\)\\s*$")
        private val DIVIDER_REGEX = Regex("^(-{3,}|\\*{3,}|_{3,})\\s*$")
        private val SAFE_ATTACHMENT_REGEX = Regex("^[a-zA-Z0-9-]+\\.(m4a|mp3|wav|ogg|aac|jpg|png|webp|pdf)$")
        private val TODO_CHECKED_REGEX = Regex("^(\\s*)[-*+]\\s+\\[[xX]]\\s+(.*)$")
        private val TODO_OPEN_REGEX = Regex("^(\\s*)[-*+]\\s+\\[\\s?]\\s+(.*)$")
        private val BULLET_REGEX = Regex("^(\\s*)[-*+]\\s+(.*)$")
        private val CALLOUT_HEADER_REGEX = Regex("^>\\s*\\[!([A-Za-z]+)]\\s*(.*)$")
        private val TABLE_SEP_REGEX = Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$")

        fun parseMarkdown(
            markdown: String,
            fallbackTitle: String = "Untitled document",
            folderId: String? = null
        ): TextDocument {
            val cleaned = markdown
                .removePrefix("\uFEFF")
                .replace("\r\n", "\n")
                .replace("\r", "\n")
            val lines = cleaned.split('\n')

            var lineIdx = 0
            val properties = mutableListOf<DocumentProperty>()
            if (lines.firstOrNull()?.trim() == "---") {
                val closeIdx = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
                if (closeIdx != null) {
                    properties.addAll(parseFrontmatter(lines.subList(1, closeIdx)))
                    lineIdx = closeIdx + 1
                    while (lineIdx < lines.size && lines[lineIdx].trim().isEmpty()) lineIdx++
                }
            }

            var title = fallbackTitle.trim().ifEmpty { "Untitled document" }
            var titleConsumed = false
            var lastWasBlank = false
            val blocks = mutableListOf<TextBlock>()

            while (lineIdx < lines.size) {
                val rawLine = lines[lineIdx]
                val trimmed = rawLine.trim()

                // Fenced code block: ```lang ... ```
                if (trimmed.startsWith("```")) {
                    val lang = trimmed.removePrefix("```").trim()
                    val codeLines = mutableListOf<String>()
                    lineIdx++
                    while (lineIdx < lines.size && !lines[lineIdx].trim().startsWith("```")) {
                        codeLines.add(lines[lineIdx])
                        lineIdx++
                    }
                    if (lineIdx < lines.size) lineIdx++ // consume closing fence
                    blocks.add(TextBlock(kind = TextBlockKind.CODE, text = codeLines.joinToString("\n"), language = lang))
                    lastWasBlank = false
                    titleConsumed = true
                    continue
                }

                // GFM Pipe Table
                if (trimmed.startsWith("|") && lineIdx + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[lineIdx + 1].trim())) {
                    val tableRows = mutableListOf<List<String>>()
                    tableRows.add(splitTableRow(trimmed))
                    lineIdx += 2 // skip separator
                    while (lineIdx < lines.size && lines[lineIdx].trim().startsWith("|")) {
                        tableRows.add(splitTableRow(lines[lineIdx].trim()))
                        lineIdx++
                    }
                    blocks.add(TextBlock(kind = TextBlockKind.TABLE, tableRows = tableRows))
                    lastWasBlank = false
                    titleConsumed = true
                    continue
                }

                // Callout: > [!TYPE]
                val calloutMatch = CALLOUT_HEADER_REGEX.matchEntire(trimmed)
                if (calloutMatch != null) {
                    val calloutType = calloutMatch.groupValues[1].lowercase()
                    val bodyLines = mutableListOf<String>()
                    calloutMatch.groupValues[2].trim().takeIf { it.isNotEmpty() }?.let { bodyLines.add(it) }
                    lineIdx++
                    while (lineIdx < lines.size && lines[lineIdx].trim().startsWith(">")) {
                        bodyLines.add(lines[lineIdx].trim().removePrefix(">").trimStart())
                        lineIdx++
                    }
                    val (text, spans) = parseInlineSpans(bodyLines.joinToString("\n"))
                    blocks.add(TextBlock(kind = TextBlockKind.CALLOUT, text = text, language = calloutType, spans = spans))
                    lastWasBlank = false
                    titleConsumed = true
                    continue
                }

                if (trimmed.isEmpty()) {
                    if (blocks.isNotEmpty() && !lastWasBlank) {
                        blocks.add(TextBlock(kind = TextBlockKind.TEXT, text = ""))
                        lastWasBlank = true
                    }
                    lineIdx++
                    continue
                }
                lastWasBlank = false

                // First top-level `# Title` becomes the document title.
                if (!titleConsumed && blocks.isEmpty() && trimmed.startsWith("# ") && !trimmed.startsWith("## ")) {
                    title = trimmed.removePrefix("# ").trim().ifEmpty { title }
                    titleConsumed = true
                    lineIdx++
                    continue
                }
                titleConsumed = true

                when {
                    DIVIDER_REGEX.matches(trimmed) -> {
                        blocks.add(TextBlock(kind = TextBlockKind.DIVIDER))
                    }
                    trimmed.startsWith("### ") -> {
                        val (text, spans) = parseInlineSpans(trimmed.removePrefix("### ").trim())
                        blocks.add(TextBlock(kind = TextBlockKind.H3, text = text, spans = spans))
                    }
                    trimmed.startsWith("## ") -> {
                        val (text, spans) = parseInlineSpans(trimmed.removePrefix("## ").trim())
                        blocks.add(TextBlock(kind = TextBlockKind.H2, text = text, spans = spans))
                    }
                    trimmed.startsWith("# ") -> {
                        val (text, spans) = parseInlineSpans(trimmed.removePrefix("# ").trim())
                        blocks.add(TextBlock(kind = TextBlockKind.H1, text = text, spans = spans))
                    }
                    trimmed.startsWith("> ") || trimmed == ">" -> {
                        val leadingSpaces = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                        val depth = (leadingSpaces / 2).coerceIn(0, 6)
                        val qText = trimmed.removePrefix(">").trimStart()
                        val (text, spans) = parseInlineSpans(qText)
                        blocks.add(TextBlock(kind = TextBlockKind.QUOTE, text = text, depth = depth, spans = spans))
                    }
                    else -> {
                        val todoDone = TODO_CHECKED_REGEX.matchEntire(rawLine)
                        val todoOpen = TODO_OPEN_REGEX.matchEntire(rawLine)
                        val bullet = BULLET_REGEX.matchEntire(rawLine)
                        val numbered = NUMBERED_REGEX.matchEntire(rawLine)
                        val image = IMAGE_REGEX.matchEntire(trimmed)
                        when {
                            todoDone != null -> {
                                val depth = (todoDone.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(todoDone.groupValues[2])
                                blocks.add(TextBlock(kind = TextBlockKind.TODO, text = text, depth = depth, checked = true, spans = spans))
                            }
                            todoOpen != null -> {
                                val depth = (todoOpen.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(todoOpen.groupValues[2])
                                blocks.add(TextBlock(kind = TextBlockKind.TODO, text = text, depth = depth, checked = false, spans = spans))
                            }
                            bullet != null -> {
                                val depth = (bullet.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(bullet.groupValues[2])
                                blocks.add(TextBlock(kind = TextBlockKind.BULLET, text = text, depth = depth, spans = spans))
                            }
                            numbered != null -> {
                                val depth = (numbered.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(numbered.groupValues[3])
                                blocks.add(TextBlock(kind = TextBlockKind.NUMBER, text = text, depth = depth, spans = spans))
                            }
                            image != null -> {
                                val caption = image.groupValues[1].trim()
                                val target = image.groupValues[2].trim()
                                if (SAFE_ATTACHMENT_REGEX.matches(target)) {
                                    blocks.add(TextBlock(kind = TextBlockKind.IMAGE, text = caption, attachment = target))
                                } else {
                                    val fallback = if (caption.isNotEmpty() && target.isNotEmpty()) "$caption ($target)"
                                    else caption.ifEmpty { target }
                                    blocks.add(TextBlock(kind = TextBlockKind.TEXT, text = fallback))
                                }
                            }
                            else -> {
                                val leadingSpaces = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                                val depth = (leadingSpaces / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(rawLine.trimStart())
                                blocks.add(TextBlock(kind = TextBlockKind.TEXT, text = text, depth = depth, spans = spans))
                            }
                        }
                    }
                }
                lineIdx++
            }

            // Trim trailing empty placeholder blocks before ensuring a single trailing blank block.
            while (blocks.size > 1 && TextEditing.isTrailingBlankTextBlock(blocks.last())) {
                blocks.removeAt(blocks.lastIndex)
            }
            val finalBlocks = TextEditing.ensureTrailingBlankBlock(blocks.ifEmpty { listOf(TextBlock()) })
            val baseDoc = TextDocument(
                title = title,
                blocks = finalBlocks,
                folderId = folderId,
                properties = properties
            )
            return DocumentPropertiesLogic.syncTags(baseDoc)
        }

        private fun splitTableRow(rowLine: String): List<String> =
            rowLine.trim().removePrefix("|").removeSuffix("|")
                .split(Regex("(?<!\\\\)\\|"))
                .map { it.trim().replace("\\|", "|").replace("<br>", "\n") }

        private fun parseFrontmatter(lines: List<String>): List<DocumentProperty> {
            val out = mutableListOf<DocumentProperty>()
            var i = 0
            while (i < lines.size) {
                val raw = lines[i]
                val colon = raw.indexOf(':')
                if (colon <= 0 || raw.startsWith(" ") || raw.startsWith("\t")) {
                    i++
                    continue
                }
                val key = raw.substring(0, colon).trim()
                val rawValue = raw.substring(colon + 1).trim()
                if (rawValue.isEmpty() || rawValue == "[]") {
                    val items = mutableListOf<String>()
                    var j = i + 1
                    while (j < lines.size && lines[j].trimStart().startsWith("- ")) {
                        items.add(lines[j].trimStart().removePrefix("- ").trim())
                        j++
                    }
                    if (items.isNotEmpty() || rawValue == "[]" || key.equals("tags", ignoreCase = true)) {
                        out.add(DocumentProperty(key = key, value = items.joinToString(", "), type = DocumentPropertyType.LIST))
                        i = j
                        continue
                    }
                }
                val inferredType = when {
                    rawValue.startsWith("[") && rawValue.endsWith("]") -> DocumentPropertyType.LIST
                    rawValue.equals("true", true) || rawValue.equals("false", true) -> DocumentPropertyType.CHECKBOX
                    rawValue.matches(Regex("^\\d{4}-\\d{2}-\\d{2}$")) -> DocumentPropertyType.DATE
                    rawValue.toDoubleOrNull() != null -> DocumentPropertyType.NUMBER
                    else -> DocumentPropertyType.TEXT
                }
                val cleanVal = if (inferredType == DocumentPropertyType.LIST && rawValue.startsWith("[") && rawValue.endsWith("]")) {
                    rawValue.removePrefix("[").removeSuffix("]").split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
                } else rawValue
                out.add(DocumentProperty(key = key, value = cleanVal, type = inferredType))
                i++
            }
            return out
        }

        private val EXTENDED_INLINE = Regex(
            """\[([^\]\n]+)\]\((https?://[^\s)]+)\)|`([^`\n]+)`|==([^=\n]+)==|~~([^~\n]+)~~|<u>([^<\n]+)</u>|(\*\*\*|\*\*|\*)(?!\s)([^*]+?)(?<!\s)\7"""
        )

        private fun parseInlineSpans(source: String): Pair<String, List<InlineSpan>> {
            if (source.isEmpty()) return "" to emptyList()
            val sb = StringBuilder(source.length)
            val spans = mutableListOf<InlineSpan>()
            var cursor = 0
            for (m in EXTENDED_INLINE.findAll(source)) {
                if (m.range.first < cursor) continue
                sb.append(source, cursor, m.range.first)
                val start = sb.length
                when {
                    m.groupValues[1].isNotEmpty() -> {
                        val label = m.groupValues[1]
                        val url = m.groupValues[2]
                        sb.append(label)
                        spans.add(InlineSpan(start, sb.length, linkUrl = url))
                    }
                    m.groupValues[3].isNotEmpty() -> {
                        sb.append(m.groupValues[3])
                        spans.add(InlineSpan(start, sb.length, code = true))
                    }
                    m.groupValues[4].isNotEmpty() -> {
                        sb.append(m.groupValues[4])
                        spans.add(InlineSpan(start, sb.length, highlight = "yellow"))
                    }
                    m.groupValues[5].isNotEmpty() -> {
                        sb.append(m.groupValues[5])
                        spans.add(InlineSpan(start, sb.length, strikethrough = true))
                    }
                    m.groupValues[6].isNotEmpty() -> {
                        sb.append(m.groupValues[6])
                        spans.add(InlineSpan(start, sb.length, underline = true))
                    }
                    m.groupValues[7].isNotEmpty() -> {
                        val marker = m.groupValues[7]
                        sb.append(m.groupValues[8])
                        spans.add(
                            InlineSpan(
                                start = start,
                                end = sb.length,
                                bold = marker.length >= 2,
                                italic = marker.length == 1 || marker.length == 3
                            )
                        )
                    }
                }
                cursor = m.range.last + 1
            }
            if (cursor < source.length) sb.append(source, cursor, source.length)
            val outText = sb.toString()
            return outText to RichText.normalize(spans, outText.length)
        }
    }
}
