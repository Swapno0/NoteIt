package com.noteit.app.documents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noteit.app.ui.theme.LocalDocumentTheme

@Composable
fun DocumentTableCard(
    block: TextBlock,
    isFocused: Boolean,
    onFocused: () -> Unit,
    onRowsChanged: (List<List<String>>) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val rows = remember(block.tableRows) {
        if (block.tableRows.isEmpty()) TextEditing.defaultTableRows()
        else {
            val colCount = block.tableRows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 2
            block.tableRows.map { r -> List(colCount) { idx -> r.getOrElse(idx) { "" } } }
        }
    }
    val colCount = rows.firstOrNull()?.size ?: 2

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = docTheme.editorCanvas,
        border = BorderStroke(1.dp, if (isFocused) docTheme.linkColor.copy(alpha = 0.65f) else docTheme.hairlineBorder),
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp)
    ) {
        Column {
            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                Column(Modifier.width(IntrinsicSize.Max)) {
                    rows.forEachIndexed { rIdx, row ->
                        val isHeader = rIdx == 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isHeader) docTheme.elevatedSurface.copy(alpha = 0.75f)
                                    else docTheme.editorCanvas
                                )
                        ) {
                            row.forEachIndexed { cIdx, cellText ->
                                Box(
                                    modifier = Modifier
                                        .widthIn(min = 110.dp, max = 240.dp)
                                        .border(0.5.dp, docTheme.hairlineBorder)
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    BasicTextField(
                                        value = cellText,
                                        onValueChange = { next ->
                                            val updated = rows.map { it.toMutableList() }.toMutableList()
                                            updated[rIdx][cIdx] = next
                                            onRowsChanged(updated)
                                        },
                                        textStyle = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = docTheme.editorFontFamily,
                                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isHeader) docTheme.headingTertiaryColor else docTheme.bodyTextColor
                                        ),
                                        cursorBrush = SolidColor(docTheme.linkColor),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onFocusChanged { if (it.isFocused) onFocused() },
                                        decorationBox = { inner ->
                                            Box {
                                                if (cellText.isEmpty()) {
                                                    Text(
                                                        if (isHeader) "Header" else "—",
                                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.editorFontFamily),
                                                        color = docTheme.mutedTextColor.copy(alpha = 0.4f)
                                                    )
                                                }
                                                inner()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (isFocused) {
                HorizontalDivider(color = docTheme.hairlineBorder)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(docTheme.railBackground)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    TableActionButton("+ Row") {
                        onRowsChanged(rows + listOf(List(colCount) { "" }))
                    }
                    if (rows.size > 1) {
                        TableActionButton("- Row") {
                            onRowsChanged(rows.dropLast(1))
                        }
                    }
                    TableActionButton("+ Col") {
                        onRowsChanged(rows.mapIndexed { r, row -> row + if (r == 0) "Column ${colCount + 1}" else "" })
                    }
                    if (colCount > 1) {
                        TableActionButton("- Col") {
                            onRowsChanged(rows.map { it.dropLast(1) })
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.DeleteOutline, "Delete table", tint = docTheme.dangerColor, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TableActionButton(label: String, onClick: () -> Unit) {
    val docTheme = LocalDocumentTheme.current
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
            color = docTheme.linkColor
        )
    }
}
