package com.noteit.app.documents

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Parses Markdown (`.md`) files (including YAML frontmatter properties, wikilinks, quotes, callouts,
 * fenced code blocks, and inline formatting) into typed [TextDocument] instances.
 */
class DocumentMarkdownImporter(private val context: Context) {

    suspend fun importFromUri(
        uri: Uri,
        folderId: String? = null,
        titleToDocId: Map<String, String> = emptyMap(),
        attachmentExists: (String) -> Boolean = { false }
    ): TextDocument? =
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
                    val buffer = ByteArray(8 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        require(total <= MAX_IMPORT_BYTES) { "Markdown file is too large (max 4 MB)" }
                        out.write(buffer, 0, read)
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: return@runCatching null
                parseMarkdown(
                    markdown = content,
                    fallbackTitle = fallbackTitle,
                    folderId = folderId,
                    titleToDocId = titleToDocId,
                    attachmentExists = attachmentExists
                )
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
        private val TOGGLE_REGEX = Regex("^(\\s*)>>\\s+(.*)$")
        private val DETAILS_SUMMARY_REGEX = Regex("^<summary>(.*)</summary>$", RegexOption.IGNORE_CASE)
        private val TABLE_SEP_CELL_REGEX = Regex("^:?-{3,}:?$")
        private val CALLOUT_HEADER_REGEX = Regex("^>\\s*\\[!([A-Za-z]+)]\\s*(.*)$")

        private fun splitPipeCells(line: String): List<String>? {
            val trimmed = line.trim()
            if (!trimmed.startsWith("|") || !trimmed.endsWith("|") || trimmed.length < 2) return null
            val inner = trimmed.substring(1, trimmed.length - 1)
            val cells = mutableListOf<String>()
            val sb = StringBuilder()
            var escaped = false
            for (ch in inner) {
                if (escaped) {
                    if (ch == '|') sb.append('|') else { sb.append('\\'); sb.append(ch) }
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '|') {
                    cells.add(sb.toString().trim())
                    sb.clear()
                } else {
                    sb.append(ch)
                }
            }
            if (escaped) sb.append('\\')
            cells.add(sb.toString().trim())
            return cells
        }

        private fun isColumnSeparatorRow(line: String, expectedCount: Int): Boolean {
            if (expectedCount !in 2..3) return false
            val cells = splitPipeCells(line) ?: return false
            return cells.size == expectedCount && cells.all { TABLE_SEP_CELL_REGEX.matches(it) }
        }

        fun parseMarkdown(
            markdown: String,
            fallbackTitle: String = "Untitled document",
            folderId: String? = null,
            titleToDocId: Map<String, String> = emptyMap(),
            attachmentExists: (String) -> Boolean = { true }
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
            var blankRunCount = 0
            val blocks = mutableListOf<TextBlock>()

            while (lineIdx < lines.size) {
                val rawLine = lines[lineIdx]
                val trimmed = rawLine.trim()

                // Fenced code block: dynamic backtick count (3+)
                val fenceLen = trimmed.takeWhile { it == '`' }.length
                if (fenceLen >= 3) {
                    val lang = trimmed.drop(fenceLen).trim()
                    val codeLines = mutableListOf<String>()
                    lineIdx++
                    while (lineIdx < lines.size) {
                        val candidate = lines[lineIdx].trim()
                        val closeLen = candidate.takeWhile { it == '`' }.length
                        if (closeLen >= fenceLen && candidate.drop(closeLen).isEmpty()) {
                            lineIdx++
                            break
                        }
                        codeLines.add(lines[lineIdx])
                        lineIdx++
                    }
                    blocks.add(TextBlock(kind = TextBlockKind.CODE, text = codeLines.joinToString("\n"), language = lang))
                    blankRunCount = 0
                    titleConsumed = true
                    continue
                }

                // HTML <details><summary>...</summary>...</details> toggle block
                if (trimmed.equals("<details>", ignoreCase = true)) {
                    lineIdx++
                    var summaryText = "Toggle"
                    val summaryLine = lines.getOrNull(lineIdx)?.trim().orEmpty()
                    val sumMatch = DETAILS_SUMMARY_REGEX.matchEntire(summaryLine)
                    if (sumMatch != null) {
                        summaryText = sumMatch.groupValues[1].trim().ifEmpty { "Toggle" }
                        lineIdx++
                    }
                    val (tText, tSpans) = parseInlineSpans(summaryText, titleToDocId)
                    blocks.add(TextBlock(kind = TextBlockKind.TOGGLE, text = tText, spans = tSpans))
                    while (lineIdx < lines.size && !lines[lineIdx].trim().equals("</details>", ignoreCase = true)) {
                        val childRaw = lines[lineIdx].trim()
                        if (childRaw.isNotEmpty()) {
                            val (cText, cSpans) = parseInlineSpans(childRaw, titleToDocId)
                            blocks.add(TextBlock(kind = TextBlockKind.TEXT, text = cText, depth = 1, spans = cSpans))
                        }
                        lineIdx++
                    }
                    if (lineIdx < lines.size) lineIdx++ // consume </details>
                    blankRunCount = 0
                    titleConsumed = true
                    continue
                }

                // 2/3-column pipe table exported from COLUMNS_2 / COLUMNS_3
                if (trimmed.startsWith("|") && trimmed.endsWith("|") && lineIdx + 1 < lines.size) {
                    val cells = splitPipeCells(trimmed)
                    if (cells != null && cells.size in 2..3 && isColumnSeparatorRow(lines[lineIdx + 1], cells.size)) {
                        val parsedTexts = ArrayList<String>(cells.size)
                        val parsedSpans = ArrayList<List<InlineSpan>>(cells.size)
                        for (cell in cells) {
                            val unescaped = cell.replace("<br>", "\n", ignoreCase = true)
                            val (ct, cs) = parseInlineSpans(unescaped, titleToDocId)
                            parsedTexts.add(ct)
                            parsedSpans.add(cs)
                        }
                        val colKind = if (cells.size == 2) TextBlockKind.COLUMNS_2 else TextBlockKind.COLUMNS_3
                        blocks.add(TextBlock(kind = colKind, columns = parsedTexts, columnSpans = parsedSpans))
                        lineIdx += 2
                        blankRunCount = 0
                        titleConsumed = true
                        continue
                    }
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
                    val (text, spans) = parseInlineSpans(bodyLines.joinToString("\n"), titleToDocId)
                    blocks.add(TextBlock(kind = TextBlockKind.CALLOUT, text = text, language = calloutType, spans = spans))
                    blankRunCount = 0
                    titleConsumed = true
                    continue
                }

                if (trimmed.isEmpty()) {
                    blankRunCount++
                    if (blocks.isNotEmpty() && blankRunCount >= 2) {
                        blocks.add(TextBlock(kind = TextBlockKind.TEXT, text = ""))
                    }
                    lineIdx++
                    continue
                }
                blankRunCount = 0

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
                        val (text, spans) = parseInlineSpans(trimmed.removePrefix("### ").trim(), titleToDocId)
                        blocks.add(TextBlock(kind = TextBlockKind.H3, text = text, spans = spans))
                    }
                    trimmed.startsWith("## ") -> {
                        val (text, spans) = parseInlineSpans(trimmed.removePrefix("## ").trim(), titleToDocId)
                        blocks.add(TextBlock(kind = TextBlockKind.H2, text = text, spans = spans))
                    }
                    trimmed.startsWith("# ") -> {
                        val (text, spans) = parseInlineSpans(trimmed.removePrefix("# ").trim(), titleToDocId)
                        blocks.add(TextBlock(kind = TextBlockKind.H1, text = text, spans = spans))
                    }
                    TOGGLE_REGEX.matches(rawLine) -> {
                        val toggle = TOGGLE_REGEX.matchEntire(rawLine)!!
                        val depth = (toggle.groupValues[1].length / 2).coerceIn(0, 6)
                        val (text, spans) = parseInlineSpans(toggle.groupValues[2], titleToDocId)
                        blocks.add(TextBlock(kind = TextBlockKind.TOGGLE, text = text, depth = depth, spans = spans))
                    }
                    trimmed.startsWith("> ") || trimmed == ">" -> {
                        val leadingSpaces = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                        val depth = (leadingSpaces / 2).coerceIn(0, 6)
                        val qText = trimmed.removePrefix(">").trimStart()
                        val (text, spans) = parseInlineSpans(qText, titleToDocId)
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
                                val (text, spans) = parseInlineSpans(todoDone.groupValues[2], titleToDocId)
                                blocks.add(TextBlock(kind = TextBlockKind.TODO, text = text, depth = depth, checked = true, spans = spans))
                            }
                            todoOpen != null -> {
                                val depth = (todoOpen.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(todoOpen.groupValues[2], titleToDocId)
                                blocks.add(TextBlock(kind = TextBlockKind.TODO, text = text, depth = depth, checked = false, spans = spans))
                            }
                            bullet != null -> {
                                val depth = (bullet.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(bullet.groupValues[2], titleToDocId)
                                blocks.add(TextBlock(kind = TextBlockKind.BULLET, text = text, depth = depth, spans = spans))
                            }
                            numbered != null -> {
                                val depth = (numbered.groupValues[1].length / 2).coerceIn(0, 6)
                                val (text, spans) = parseInlineSpans(numbered.groupValues[3], titleToDocId)
                                blocks.add(TextBlock(kind = TextBlockKind.NUMBER, text = text, depth = depth, spans = spans))
                            }
                            image != null -> {
                                val caption = image.groupValues[1].trim()
                                val target = image.groupValues[2].trim()
                                if (SAFE_ATTACHMENT_REGEX.matches(target) && attachmentExists(target)) {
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
                                val (text, spans) = parseInlineSpans(rawLine.trimStart(), titleToDocId)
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

        private fun unquoteYamlScalar(raw: String): String {
            val s = raw.trim()
            if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) {
                val inner = s.substring(1, s.length - 1)
                val sb = StringBuilder(inner.length)
                var i = 0
                while (i < inner.length) {
                    val ch = inner[i]
                    if (ch == '\\' && i + 1 < inner.length) {
                        when (val next = inner[i + 1]) {
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            else -> sb.append(next)
                        }
                        i += 2
                    } else {
                        sb.append(ch)
                        i++
                    }
                }
                return sb.toString()
            }
            if (s.length >= 2 && s.startsWith('\'') && s.endsWith('\'')) {
                return s.substring(1, s.length - 1).replace("''", "'")
            }
            return s
        }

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
                        items.add(unquoteYamlScalar(lines[j].trimStart().removePrefix("- ")))
                        j++
                    }
                    if (items.isNotEmpty() || rawValue == "[]" || key.equals("tags", ignoreCase = true)) {
                        out.add(DocumentProperty(key = key, value = items.joinToString(", "), type = DocumentPropertyType.LIST))
                        i = j
                        continue
                    }
                }
                val unquoted = unquoteYamlScalar(rawValue)
                val inferredType = when {
                    rawValue.startsWith("[") && rawValue.endsWith("]") -> DocumentPropertyType.LIST
                    unquoted.equals("true", true) || unquoted.equals("false", true) -> DocumentPropertyType.CHECKBOX
                    unquoted.matches(Regex("^\\d{4}-\\d{2}-\\d{2}$")) -> DocumentPropertyType.DATE
                    unquoted.toDoubleOrNull() != null -> DocumentPropertyType.NUMBER
                    else -> DocumentPropertyType.TEXT
                }
                val cleanVal = if (inferredType == DocumentPropertyType.LIST && rawValue.startsWith("[") && rawValue.endsWith("]")) {
                    rawValue.removePrefix("[").removeSuffix("]").split(',').map { unquoteYamlScalar(it) }.filter { it.isNotEmpty() }.joinToString(", ")
                } else unquoted
                out.add(DocumentProperty(key = key, value = cleanVal, type = inferredType))
                i++
            }
            return out
        }

        private val EXTENDED_INLINE = Regex(
            """\[\[([^\]\n|]+)(?:\|([^\]\n]+))?]]|\[([^\]\n]+)\]\((https?://[^\s)]+)\)|`([^`\n]+)`|==([^=\n]+)==|~~([^~\n]+)~~|<u>([^<\n]+)</u>|(\*\*\*|\*\*|\*)(?!\s)((?:(?!\9)[^\n])+?)(?<!\s)\9"""
        )

        private fun parseInlineSpans(
            source: String,
            titleToDocId: Map<String, String> = emptyMap(),
            depth: Int = 0
        ): Pair<String, List<InlineSpan>> {
            if (source.isEmpty()) return "" to emptyList()
            val sb = StringBuilder(source.length)
            val spans = mutableListOf<InlineSpan>()
            var cursor = 0

            fun appendNested(innerSource: String, styleApply: (InlineStyle) -> InlineStyle) {
                val start = sb.length
                if (depth < 6) {
                    val (nestedText, nestedSpans) = parseInlineSpans(innerSource, titleToDocId, depth + 1)
                    sb.append(nestedText)
                    val end = sb.length
                    if (end > start) {
                        val shifted = nestedSpans.map { it.copy(start = it.start + start, end = it.end + start) }
                        val merged = RichText.transformRange(shifted, start, end, end, styleApply)
                        spans.addAll(merged)
                    }
                } else {
                    sb.append(innerSource)
                    val end = sb.length
                    if (end > start) {
                        spans.addAll(RichText.transformRange(emptyList(), start, end, end, styleApply))
                    }
                }
            }

            for (m in EXTENDED_INLINE.findAll(source)) {
                if (m.range.first < cursor) continue
                sb.append(source, cursor, m.range.first)
                val start = sb.length
                when {
                    m.groupValues[1].isNotEmpty() -> {
                        val target = m.groupValues[1].trim()
                        val display = m.groupValues[2].trim().ifEmpty { target }
                        val resolvedId = titleToDocId[target.lowercase()]
                        if (resolvedId != null) {
                            sb.append(display)
                            spans.add(InlineSpan(start, sb.length, linkedDocId = resolvedId))
                        } else {
                            sb.append(m.value)
                        }
                    }
                    m.groupValues[3].isNotEmpty() -> {
                        val label = m.groupValues[3]
                        val url = m.groupValues[4]
                        appendNested(label) { it.copy(linkUrl = url) }
                    }
                    m.groupValues[5].isNotEmpty() -> {
                        sb.append(m.groupValues[5])
                        spans.add(InlineSpan(start, sb.length, code = true))
                    }
                    m.groupValues[6].isNotEmpty() -> {
                        appendNested(m.groupValues[6]) { it.copy(highlight = "yellow") }
                    }
                    m.groupValues[7].isNotEmpty() -> {
                        appendNested(m.groupValues[7]) { it.copy(strikethrough = true) }
                    }
                    m.groupValues[8].isNotEmpty() -> {
                        appendNested(m.groupValues[8]) { it.copy(underline = true) }
                    }
                    m.groupValues[9].isNotEmpty() -> {
                        val marker = m.groupValues[9]
                        val wantBold = marker.length >= 2
                        val wantItalic = marker.length == 1 || marker.length == 3
                        appendNested(m.groupValues[10]) {
                            it.copy(bold = it.bold || wantBold, italic = it.italic || wantItalic)
                        }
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
