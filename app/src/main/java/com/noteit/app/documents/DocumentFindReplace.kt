package com.noteit.app.documents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.ui.theme.LocalDocumentTheme
import kotlin.math.ceil

data class FindMatch(
    val blockId: String,
    val start: Int,
    val end: Int,
    val columnIndex: Int? = null,
    val tableRow: Int? = null,
    val tableCol: Int? = null
)

object DocumentFindReplace {
    fun findMatches(blocks: List<TextBlock>, query: String, ignoreCase: Boolean = true): List<FindMatch> {
        if (query.isEmpty()) return emptyList()
        val matches = ArrayList<FindMatch>()
        for (block in blocks) {
            scanText(block.text, query, ignoreCase) { s, e ->
                matches.add(FindMatch(block.id, s, e))
            }
            block.columns.forEachIndexed { colIdx, colText ->
                scanText(colText, query, ignoreCase) { s, e ->
                    matches.add(FindMatch(block.id, s, e, columnIndex = colIdx))
                }
            }
            block.tableRows.forEachIndexed { rIdx, row ->
                row.forEachIndexed { cIdx, cell ->
                    scanText(cell, query, ignoreCase) { s, e ->
                        matches.add(FindMatch(block.id, s, e, tableRow = rIdx, tableCol = cIdx))
                    }
                }
            }
        }
        return matches
    }

    private fun scanText(source: String, query: String, ignoreCase: Boolean, onMatch: (Int, Int) -> Unit) {
        if (source.isEmpty() || query.isEmpty()) return
        var from = 0
        while (from <= source.length - query.length) {
            val idx = source.indexOf(query, startIndex = from, ignoreCase = ignoreCase)
            if (idx < 0) break
            onMatch(idx, idx + query.length)
            from = idx + query.length
        }
    }

    fun replaceOne(blocks: List<TextBlock>, match: FindMatch, replacement: String): List<TextBlock> {
        return blocks.map { block ->
            if (block.id != match.blockId) return@map block
            when {
                match.columnIndex != null -> {
                    val colIdx = match.columnIndex
                    val cols = block.columns.toMutableList()
                    if (colIdx !in cols.indices) return@map block
                    val oldText = cols[colIdx]
                    val s = match.start.coerceIn(0, oldText.length)
                    val e = match.end.coerceIn(s, oldText.length)
                    val newText = oldText.substring(0, s) + replacement + oldText.substring(e)
                    cols[colIdx] = newText
                    val colSpans = block.columnSpans.toMutableList()
                    while (colSpans.size < cols.size) colSpans.add(emptyList())
                    colSpans[colIdx] = RichText.applyEdit(
                        oldText,
                        colSpans[colIdx],
                        newText,
                        if (e > s) RichText.styleAt(colSpans[colIdx], s + 1) else RichText.styleAt(colSpans[colIdx], s)
                    )
                    block.copy(columns = cols, columnSpans = colSpans)
                }
                match.tableRow != null && match.tableCol != null -> {
                    val rIdx = match.tableRow
                    val cIdx = match.tableCol
                    if (rIdx !in block.tableRows.indices) return@map block
                    val rows = block.tableRows.map { it.toMutableList() }.toMutableList()
                    if (cIdx !in rows[rIdx].indices) return@map block
                    val oldCell = rows[rIdx][cIdx]
                    val s = match.start.coerceIn(0, oldCell.length)
                    val e = match.end.coerceIn(s, oldCell.length)
                    rows[rIdx][cIdx] = oldCell.substring(0, s) + replacement + oldCell.substring(e)
                    block.copy(tableRows = rows)
                }
                else -> {
                    val oldText = block.text
                    val s = match.start.coerceIn(0, oldText.length)
                    val e = match.end.coerceIn(s, oldText.length)
                    val newText = oldText.substring(0, s) + replacement + oldText.substring(e)
                    val newSpans = RichText.applyEdit(
                        oldText,
                        block.spans,
                        newText,
                        if (e > s) RichText.styleAt(block.spans, s + 1) else RichText.styleAt(block.spans, s)
                    )
                    block.copy(text = newText, spans = newSpans)
                }
            }
        }
    }

    fun replaceAll(
        blocks: List<TextBlock>,
        query: String,
        replacement: String,
        ignoreCase: Boolean = true
    ): Pair<List<TextBlock>, Int> {
        val matches = findMatches(blocks, query, ignoreCase)
        if (matches.isEmpty()) return blocks to 0
        var current = blocks
        // Apply from end to start so earlier offsets remain valid inside every block/column/cell.
        for (match in matches.asReversed()) {
            current = replaceOne(current, match, replacement)
        }
        return current to matches.size
    }
}

data class DocumentWordStats(
    val words: Int,
    val chars: Int,
    val readingMinutes: Int
)

object DocumentStats {
    private val WORD_SPLIT = Regex("\\s+")

    fun compute(doc: TextDocument): DocumentWordStats {
        var words = 0
        var chars = 0
        fun tally(text: String) {
            if (text.isEmpty()) return
            chars += text.length
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) {
                words += trimmed.split(WORD_SPLIT).count { it.isNotEmpty() }
            }
        }
        tally(doc.title)
        for (block in doc.blocks) {
            tally(block.text)
            for (col in block.columns) tally(col)
            for (row in block.tableRows) {
                for (cell in row) tally(cell)
            }
        }
        val reading = if (words == 0) 0 else ceil(words / 220.0).toInt().coerceAtLeast(1)
        return DocumentWordStats(words = words, chars = chars, readingMinutes = reading)
    }
}

@Composable
fun DocumentFindReplaceBar(
    query: String,
    onQueryChange: (String) -> Unit,
    replaceText: String,
    onReplaceTextChange: (String) -> Unit,
    matchCount: Int,
    currentIndex: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onReplaceOne: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    var showReplace by remember { mutableStateOf(false) }

    Surface(
        color = docTheme.railBackground,
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = { showReplace = !showReplace }, modifier = Modifier.size(28.dp)) {
                    Icon(
                        if (showReplace) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        "Toggle replace",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = docTheme.elevatedSurface,
                    border = BorderStroke(1.dp, docTheme.hairlineBorder),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Search, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = docTheme.chromeFontFamily,
                                color = docTheme.bodyTextColor
                            ),
                            cursorBrush = SolidColor(docTheme.linkColor),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                Box {
                                    if (query.isEmpty()) {
                                        Text(
                                            "Find in document…",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.mutedTextColor
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                        if (query.isNotEmpty()) {
                            Text(
                                if (matchCount == 0) "0/0" else "${currentIndex + 1}/$matchCount",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = docTheme.editorFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = docTheme.mutedTextColor,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
                IconButton(enabled = matchCount > 0, onClick = onPrev, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.KeyboardArrowUp, "Previous match", tint = if (matchCount > 0) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                }
                IconButton(enabled = matchCount > 0, onClick = onNext, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.KeyboardArrowDown, "Next match", tint = if (matchCount > 0) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, "Close find", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
            }
            if (showReplace) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 42.dp, end = 8.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = docTheme.elevatedSurface,
                        border = BorderStroke(1.dp, docTheme.hairlineBorder),
                        modifier = Modifier.weight(1f)
                    ) {
                        BasicTextField(
                            value = replaceText,
                            onValueChange = onReplaceTextChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = docTheme.chromeFontFamily,
                                color = docTheme.bodyTextColor
                            ),
                            cursorBrush = SolidColor(docTheme.linkColor),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (replaceText.isEmpty()) {
                                        Text(
                                            "Replace with…",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.mutedTextColor
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                    TextButton(
                        enabled = matchCount > 0,
                        onClick = onReplaceOne,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Replace", style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontWeight = FontWeight.Medium))
                    }
                    TextButton(
                        enabled = matchCount > 0,
                        onClick = onReplaceAll,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("All", style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontWeight = FontWeight.Medium))
                    }
                }
            }
            HorizontalDivider(color = docTheme.hairlineBorder)
        }
    }
}
