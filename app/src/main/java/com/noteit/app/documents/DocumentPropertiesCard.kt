package com.noteit.app.documents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.ui.theme.LocalDocumentTheme
import java.time.LocalDate

@Composable
fun DocumentPropertiesCard(
    properties: List<DocumentProperty>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPropertiesChanged: (List<DocumentProperty>) -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = docTheme.elevatedSurface.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, docTheme.hairlineBorder),
        modifier = modifier.fillMaxWidth().padding(bottom = 12.dp)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onExpandedChange(!expanded) }
                    .padding(vertical = 2.dp)
            ) {
                Icon(
                    if (expanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                    contentDescription = "Toggle properties",
                    tint = docTheme.mutedTextColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Properties",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.mutedTextColor,
                    modifier = Modifier.weight(1f)
                )
                if (!expanded && properties.isNotEmpty()) {
                    Text(
                        "${properties.size}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                        color = docTheme.mutedTextColor
                    )
                }
            }

            if (expanded) {
                Spacer(Modifier.height(6.dp))
                properties.forEachIndexed { idx, prop ->
                    PropertyRow(
                        property = prop,
                        onChange = { updated ->
                            onPropertiesChanged(properties.toMutableList().apply { set(idx, updated) })
                        },
                        onDelete = {
                            onPropertiesChanged(properties.toMutableList().apply { removeAt(idx) })
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            onPropertiesChanged(
                                properties + DocumentProperty(key = "property", value = "", type = DocumentPropertyType.TEXT)
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp), tint = docTheme.linkColor)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Add property",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.linkColor
                        )
                    }
                    if (properties.none { it.key.equals("tags", ignoreCase = true) }) {
                        TextButton(
                            onClick = {
                                onPropertiesChanged(
                                    properties + DocumentProperty(key = "tags", value = "", type = DocumentPropertyType.LIST)
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                "+ tags",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.mutedTextColor
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PropertyRow(
    property: DocumentProperty,
    onChange: (DocumentProperty) -> Unit,
    onDelete: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var typeMenu by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box {
            IconButton(onClick = { typeMenu = true }, modifier = Modifier.size(24.dp)) {
                Icon(
                    imageVector = when (property.type) {
                        DocumentPropertyType.TEXT -> Icons.Default.ShortText
                        DocumentPropertyType.NUMBER -> Icons.Default.Tag
                        DocumentPropertyType.DATE -> Icons.Default.CalendarToday
                        DocumentPropertyType.CHECKBOX -> Icons.Default.CheckBox
                        DocumentPropertyType.LIST -> Icons.Default.FormatListBulleted
                    },
                    contentDescription = "Property type",
                    tint = docTheme.mutedTextColor,
                    modifier = Modifier.size(14.dp)
                )
            }
            DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                DocumentPropertyType.entries.forEach { t ->
                    DropdownMenuItem(
                        text = { Text(t.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        onClick = {
                            typeMenu = false
                            val nextVal = if (t == DocumentPropertyType.CHECKBOX && property.value !in listOf("true", "false")) "false" else property.value
                            onChange(property.copy(type = t, value = nextVal))
                        }
                    )
                }
            }
        }

        BasicTextField(
            value = property.key,
            onValueChange = { onChange(property.copy(key = it.replace("\n", ""))) },
            singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(
                fontFamily = docTheme.editorFontFamily,
                color = docTheme.mutedTextColor
            ),
            cursorBrush = SolidColor(docTheme.linkColor),
            modifier = Modifier.widthIn(min = 76.dp, max = 120.dp),
            decorationBox = { inner ->
                Box {
                    if (property.key.isEmpty()) {
                        Text(
                            "key",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily),
                            color = docTheme.mutedTextColor.copy(alpha = 0.45f)
                        )
                    }
                    inner()
                }
            }
        )

        Box(modifier = Modifier.weight(1f)) {
            when (property.type) {
                DocumentPropertyType.CHECKBOX -> {
                    val checked = property.value.equals("true", ignoreCase = true)
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { onChange(property.copy(value = if (it) "true" else "false")) },
                        colors = CheckboxDefaults.colors(
                            checkedColor = docTheme.completedTaskColor,
                            uncheckedColor = docTheme.mutedTextColor
                        ),
                        modifier = Modifier.size(26.dp)
                    )
                }
                DocumentPropertyType.LIST -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val chips = property.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        if (chips.isNotEmpty()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                chips.take(6).forEach { tag ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = docTheme.activePillBackground,
                                        modifier = Modifier.clickable {
                                            val remaining = chips.filterNot { it == tag }
                                            onChange(property.copy(value = remaining.joinToString(", ")))
                                        }
                                    ) {
                                        Text(
                                            tag,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = docTheme.editorFontFamily,
                                                fontSize = 10.sp
                                            ),
                                            color = docTheme.activePillContent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                        BasicTextField(
                            value = property.value,
                            onValueChange = { onChange(property.copy(value = it.replace("\n", ""))) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = docTheme.editorFontFamily,
                                color = docTheme.bodyTextColor
                            ),
                            cursorBrush = SolidColor(docTheme.linkColor),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                Box {
                                    if (property.value.isEmpty()) {
                                        Text(
                                            "comma-separated values…",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.mutedTextColor.copy(alpha = 0.5f)
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                }
                DocumentPropertyType.DATE -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BasicTextField(
                            value = property.value,
                            onValueChange = { onChange(property.copy(value = it.replace("\n", ""))) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = docTheme.editorFontFamily,
                                color = docTheme.bodyTextColor
                            ),
                            cursorBrush = SolidColor(docTheme.linkColor),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                Box {
                                    if (property.value.isEmpty()) {
                                        Text(
                                            "YYYY-MM-DD",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                            color = docTheme.mutedTextColor.copy(alpha = 0.5f)
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                        Text(
                            "Today",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.linkColor,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { onChange(property.copy(value = LocalDate.now().toString())) }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                DocumentPropertyType.NUMBER,
                DocumentPropertyType.TEXT -> {
                    BasicTextField(
                        value = property.value,
                        onValueChange = { onChange(property.copy(value = it.replace("\n", ""))) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = docTheme.editorFontFamily,
                            color = docTheme.bodyTextColor
                        ),
                        cursorBrush = SolidColor(docTheme.linkColor),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            Box {
                                if (property.value.isEmpty()) {
                                    Text(
                                        if (property.type == DocumentPropertyType.NUMBER) "0" else "Empty",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                        color = docTheme.mutedTextColor.copy(alpha = 0.5f)
                                    )
                                }
                                inner()
                            }
                        }
                    )
                }
            }
        }

        IconButton(onClick = onDelete, modifier = Modifier.size(22.dp)) {
            Icon(Icons.Default.Close, "Remove property", tint = docTheme.mutedTextColor, modifier = Modifier.size(13.dp))
        }
    }
}
