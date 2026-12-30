package com.noteit.app.documents

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.noteit.app.pdf.PdfExportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream

/**
 * Clean Markdown (.md) exporter for typed [TextDocument]s.
 */
class DocumentMarkdownExporter(private val context: Context) {

    suspend fun exportToStream(document: TextDocument, outputStream: OutputStream): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val markdown = renderMarkdown(document)
                outputStream.write(markdown.toByteArray(Charsets.UTF_8))
                outputStream.flush()
                true
            }.getOrDefault(false)
        }

    suspend fun exportToCacheFile(document: TextDocument): File? = withContext(Dispatchers.IO) {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val fileName = suggestedMarkdownFileName(document.title, fallback = "document")
        val outFile = File(exportDir, fileName)
        val ok = runCatching {
            BufferedOutputStream(outFile.outputStream()).use { exportToStream(document, it) }
        }.getOrDefault(false)
        if (ok && outFile.exists() && outFile.length() > 0L) {
            outFile
        } else {
            runCatching { outFile.delete() }
            null
        }
    }

    suspend fun exportToUri(document: TextDocument, uri: Uri): Boolean =
        PdfExportManager.writeToUri(context, uri) { exportToStream(document, it) }

    companion object {
        private val INVALID_FILE_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")
        private val WHITESPACE_RUN = Regex("\\s+")

        fun suggestedMarkdownFileName(title: String, fallback: String = "document"): String {
            val trimmed = title.trim()
                .removeSuffix(".md")
                .removeSuffix(".MD")
                .removeSuffix(".pdf")
                .removeSuffix(".PDF")
            val sanitized = trimmed
                .replace(INVALID_FILE_CHARS, " ")
                .replace(WHITESPACE_RUN, " ")
                .trim()
                .trimEnd('.')
                .trim()
            val base = sanitized.ifEmpty { fallback }
            return "$base.md"
        }

        fun shareMarkdownFile(context: Context, file: File) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Export Markdown"))
        }

        fun renderMarkdown(document: TextDocument): String {
            val blocks = DocumentPdfExporter.prepareBlocksForExport(document.blocks)
            val headings = blocks.filter {
                it.kind == TextBlockKind.H1 || it.kind == TextBlockKind.H2 || it.kind == TextBlockKind.H3
            }
            val lines = mutableListOf<String>()
            if (document.properties.isNotEmpty()) {
                lines.add("---")
                for (prop in document.properties) {
                    val key = prop.key.trim()
                    if (key.isEmpty()) continue
                    if (prop.type == DocumentPropertyType.LIST) {
                        val values = prop.value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                        if (values.isEmpty()) {
                            lines.add("$key: []")
                        } else {
                            lines.add("$key:")
                            values.forEach { lines.add("  - ${escapeYamlScalar(it)}") }
                        }
                    } else {
                        lines.add("$key: ${escapeYamlScalar(prop.value.trim())}")
                    }
                }
                lines.add("---")
                lines.add("")
            }
            val title = document.title.trim()
            if (title.isNotEmpty()) {
                lines.add("# $title")
                lines.add("")
            }

            val numberCounters = mutableMapOf<Int, Int>()
            for (block in blocks) {
                val depth = block.depth.coerceAtLeast(0)
                val indent = "  ".repeat(depth)
                if (block.kind != TextBlockKind.NUMBER) {
                    if (block.kind == TextBlockKind.H1 || block.kind == TextBlockKind.H2 ||
                        block.kind == TextBlockKind.H3 || block.kind == TextBlockKind.DIVIDER ||
                        block.kind == TextBlockKind.TEXT
                    ) {
                        numberCounters.clear()
                    }
                } else {
                    numberCounters.keys.filter { it > depth }.toList().forEach { numberCounters.remove(it) }
                }

                when (block.kind) {
                    TextBlockKind.TEXT -> {
                        val content = renderRichText(block.text, block.spans)
                        lines.add(if (depth > 0) "$indent$content" else content)
                        lines.add("")
                    }
                    TextBlockKind.H1 -> {
                        lines.add("# ${renderRichText(block.text, block.spans)}")
                        lines.add("")
                    }
                    TextBlockKind.H2 -> {
                        lines.add("## ${renderRichText(block.text, block.spans)}")
                        lines.add("")
                    }
                    TextBlockKind.H3 -> {
                        lines.add("### ${renderRichText(block.text, block.spans)}")
                        lines.add("")
                    }
                    TextBlockKind.BULLET -> {
                        lines.add("$indent- ${renderRichText(block.text, block.spans)}")
                    }
                    TextBlockKind.NUMBER -> {
                        val next = (numberCounters[depth] ?: 0) + 1
                        numberCounters[depth] = next
                        lines.add("$indent$next. ${renderRichText(block.text, block.spans)}")
                    }
                    TextBlockKind.TODO -> {
                        val mark = if (block.checked) "x" else " "
                        lines.add("$indent- [$mark] ${renderRichText(block.text, block.spans)}")
                    }
                    TextBlockKind.TOGGLE -> {
                        lines.add("$indent- ${renderRichText(block.text, block.spans)}")
                    }
                    TextBlockKind.QUOTE -> {
                        renderRichText(block.text, block.spans).split('\n').forEach { qLine ->
                            lines.add("$indent> $qLine")
                        }
                        lines.add("")
                    }
                    TextBlockKind.CALLOUT -> {
                        val typeTag = block.language.ifBlank { "note" }.uppercase()
                        lines.add("$indent> [!$typeTag]")
                        renderRichText(block.text, block.spans).split('\n').forEach { cLine ->
                            lines.add("$indent> $cLine")
                        }
                        lines.add("")
                    }
                    TextBlockKind.CODE -> {
                        val longestRun = Regex("`+").findAll(block.text).maxOfOrNull { it.value.length } ?: 0
                        val fence = "`".repeat(maxOf(3, longestRun + 1))
                        lines.add("$fence${block.language.trim()}")
                        lines.add(block.text)
                        lines.add(fence)
                        lines.add("")
                    }
                    TextBlockKind.TABLE -> Unit
                    TextBlockKind.PDF -> {
                        val target = block.attachment.orEmpty()
                        val label = block.text.trim().ifEmpty { "PDF attachment" }
                        val pageNote = if (block.pdfPageCount > 0) " (${block.pdfPageCount} pages)" else ""
                        lines.add("[$label$pageNote]($target)")
                        lines.add("")
                    }
                    TextBlockKind.DIVIDER -> {
                        if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines.add("")
                        lines.add("---")
                        lines.add("")
                    }
                    TextBlockKind.TOC -> {
                        if (headings.isNotEmpty()) {
                            for (h in headings) {
                                val hIndent = when (h.kind) {
                                    TextBlockKind.H1 -> ""
                                    TextBlockKind.H2 -> "  "
                                    else -> "    "
                                }
                                lines.add("$hIndent- ${h.text.trim()}")
                            }
                            lines.add("")
                        }
                    }
                    TextBlockKind.IMAGE -> {
                        val target = block.attachment.orEmpty()
                        val caption = block.text.trim().ifEmpty { "Image" }
                        lines.add("![$caption]($target)")
                        lines.add("")
                    }
                    TextBlockKind.AUDIO -> {
                        val target = block.attachment.orEmpty()
                        val duration = DocumentPdfExporter.formatDuration(block.durationMs)
                        val label = block.text.trim().ifEmpty { "Audio recording" }
                        lines.add("[$label ($duration)]($target)")
                        lines.add("")
                    }
                    TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> {
                        val count = TextEditing.columnCount(block.kind)
                        val texts = TextEditing.normalizeColumnTexts(block.columns, count)
                        val cells = (0 until count).map { idx ->
                            val raw = texts[idx]
                            val spans = block.columnSpans.getOrNull(idx).orEmpty()
                            renderRichText(raw, spans)
                                .replace("|", "\\|")
                                .replace("\r\n", "<br>")
                                .replace("\n", "<br>")
                        }
                        lines.add("| " + cells.joinToString(" | ") + " |")
                        lines.add("| " + List(count) { "---" }.joinToString(" | ") + " |")
                        lines.add("")
                    }
                }
            }
            return lines.joinToString("\n").trimEnd() + "\n"
        }

        private fun escapeYamlScalar(value: String): String {
            if (value.isEmpty()) return ""
            val needsQuote = value.contains(": ") ||
                value.contains(" #") ||
                value.contains('\n') ||
                value.contains('\r') ||
                value.first().isWhitespace() ||
                value.last().isWhitespace() ||
                value.startsWith("- ") ||
                value.first() in charArrayOf('[', '{', '"', '\'', '*', '&', '!', '>', '|', '%', '@', '`')
            if (!needsQuote) return value
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r\n", "\\n")
                .replace("\n", "\\n")
                .replace("\r", "\\n")
            return "\"$escaped\""
        }

        private fun renderRichText(text: String, spans: List<InlineSpan>): String {
            if (text.isEmpty() || spans.isEmpty()) return text
            val normalized = RichText.normalize(spans, text.length)
            if (normalized.isEmpty()) return text
            val sb = StringBuilder(text.length + normalized.size * 6)
            var cursor = 0
            for (sp in normalized) {
                if (sp.start > cursor) {
                    sb.append(text, cursor, sp.start)
                }
                val segment = text.substring(sp.start, sp.end)
                val styled = if (sp.code) {
                    "`$segment`"
                } else {
                    val marker = when {
                        sp.bold && sp.italic -> "***"
                        sp.bold -> "**"
                        sp.italic -> "*"
                        else -> ""
                    }
                    var inner = if (marker.isEmpty()) {
                        segment
                    } else {
                        val leadingCount = segment.indexOfFirst { !it.isWhitespace() }
                        if (leadingCount == -1) {
                            segment
                        } else {
                            val trailingCount = segment.length - 1 - segment.indexOfLast { !it.isWhitespace() }
                            val leading = segment.substring(0, leadingCount)
                            val core = segment.substring(leadingCount, segment.length - trailingCount)
                            val trailing = segment.substring(segment.length - trailingCount)
                            "$leading$marker$core$marker$trailing"
                        }
                    }
                    if (sp.strikethrough && inner.isNotBlank()) inner = "~~$inner~~"
                    if (sp.highlight != null && inner.isNotBlank()) inner = "==$inner=="
                    if (sp.underline && inner.isNotBlank() && sp.linkUrl.isNullOrBlank()) inner = "<u>$inner</u>"
                    inner
                }
                if (!sp.linkedDocId.isNullOrBlank()) {
                    sb.append("[[").append(segment).append("]]")
                } else if (!sp.linkUrl.isNullOrBlank()) {
                    sb.append('[').append(styled).append("](").append(sp.linkUrl).append(')')
                } else {
                    sb.append(styled)
                }
                cursor = sp.end
            }
            if (cursor < text.length) {
                sb.append(text, cursor, text.length)
            }
            return sb.toString()
        }
    }
}
