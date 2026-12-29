package com.noteit.app.documents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.ui.theme.LocalDocumentTheme
import java.time.LocalDate

@Composable
fun DocumentPropertiesCard(
    properties: List<DocumentProperty>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onAddProperty: (DocumentProperty) -> Unit,
    onUpdateProperty: (propId: String, transform: (DocumentProperty) -> DocumentProperty) -> Unit,
    onRemoveProperty: (propId: String) -> Unit,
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
                properties.forEach { prop ->
                    key(prop.id) {
                        PropertyRow(
                            property = prop,
                            onUpdate = { transform -> onUpdateProperty(prop.id, transform) },
                            onDelete = { onRemoveProperty(prop.id) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            onAddProperty(
                                DocumentProperty(key = "property", value = "", type = DocumentPropertyType.TEXT)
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
                                onAddProperty(
                                    DocumentProperty(key = "tags", value = "", type = DocumentPropertyType.LIST)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertyRow(
    property: DocumentProperty,
    onUpdate: ((DocumentProperty) -> DocumentProperty) -> Unit,
    onDelete: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var typeMenu by remember { mutableStateOf(false) }

    var keyField by remember(property.id) { mutableStateOf(TextFieldValue(property.key)) }
    var lastCommittedKey by remember(property.id) { mutableStateOf(property.key) }
    var keyFocused by remember(property.id) { mutableStateOf(false) }

    var valueField by remember(property.id) { mutableStateOf(TextFieldValue(property.value)) }
    var lastCommittedValue by remember(property.id) { mutableStateOf(property.value) }
    var valueFocused by remember(property.id) { mutableStateOf(false) }

    val latestOnUpdate by rememberUpdatedState(onUpdate)

    fun commitKeyIfDirty() {
        val cleaned = keyField.text.replace("\n", "")
        if (cleaned != lastCommittedKey) {
            lastCommittedKey = cleaned
            latestOnUpdate { it.copy(key = cleaned) }
        }
    }

    fun commitValueIfDirty() {
        val cleaned = valueField.text.replace("\n", "")
        if (cleaned != lastCommittedValue) {
            lastCommittedValue = cleaned
            latestOnUpdate { it.copy(value = cleaned) }
        }
    }

    LaunchedEffect(property.key) {
        if (!keyFocused || property.key != lastCommittedKey) {
            if (property.key != keyField.text) {
                keyField = TextFieldValue(property.key, selection = androidx.compose.ui.text.TextRange(property.key.length))
            }
            lastCommittedKey = property.key
        }
    }

    LaunchedEffect(property.value) {
        if (!valueFocused || property.value != lastCommittedValue) {
            if (property.value != valueField.text) {
                valueField = TextFieldValue(property.value, selection = androidx.compose.ui.text.TextRange(property.value.length))
            }
            lastCommittedValue = property.value
        }
    }

    DisposableEffect(property.id) {
        onDispose {
            commitKeyIfDirty()
            commitValueIfDirty()
        }
    }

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
                            commitKeyIfDirty()
                            commitValueIfDirty()
                            val nextVal = if (t == DocumentPropertyType.CHECKBOX && lastCommittedValue !in listOf("true", "false")) "false" else lastCommittedValue
                            lastCommittedValue = nextVal
                            valueField = TextFieldValue(nextVal, selection = androidx.compose.ui.text.TextRange(nextVal.length))
                            onUpdate { it.copy(type = t, value = nextVal) }
                        }
                    )
                }
            }
        }

        BasicTextField(
            value = keyField,
            onValueChange = { next ->
                val cleaned = next.text.replace("\n", "")
                keyField = if (cleaned == next.text) next else next.copy(text = cleaned)
                if (cleaned != lastCommittedKey) {
                    lastCommittedKey = cleaned
                    onUpdate { it.copy(key = cleaned) }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            textStyle = MaterialTheme.typography.labelMedium.copy(
                fontFamily = docTheme.editorFontFamily,
                color = docTheme.mutedTextColor
            ),
            cursorBrush = SolidColor(docTheme.linkColor),
            modifier = Modifier
                .widthIn(min = 76.dp, max = 120.dp)
                .onFocusChanged { state ->
                    val wasFocused = keyFocused
                    keyFocused = state.isFocused
                    if (wasFocused && !state.isFocused) commitKeyIfDirty()
                },
            decorationBox = { inner ->
                Box {
                    if (keyField.text.isEmpty()) {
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
                        onCheckedChange = { v ->
                            val nextVal = if (v) "true" else "false"
                            lastCommittedValue = nextVal
                            valueField = TextFieldValue(nextVal)
                            onUpdate { it.copy(value = nextVal) }
                        },
                        colors = CheckboxDefaults.colors(
                            checkedColor = docTheme.completedTaskColor,
                            uncheckedColor = docTheme.mutedTextColor
                        ),
                        modifier = Modifier.size(26.dp)
                    )
                }
                DocumentPropertyType.LIST -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val chips = valueField.text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        if (chips.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                chips.forEachIndexed { chipIdx, tag ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = docTheme.activePillBackground
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Text(
                                                tag,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = docTheme.editorFontFamily,
                                                    fontSize = 11.sp
                                                ),
                                                color = docTheme.activePillContent
                                            )
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove $tag",
                                                tint = docTheme.activePillContent.copy(alpha = 0.85f),
                                                modifier = Modifier
                                                    .size(16.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        val remaining = chips.filterIndexed { i, _ -> i != chipIdx }
                                                        val updated = remaining.joinToString(", ")
                                                        lastCommittedValue = updated
                                                        valueField = TextFieldValue(
                                                            updated,
                                                            selection = androidx.compose.ui.text.TextRange(updated.length)
                                                        )
                                                        onUpdate { it.copy(value = updated) }
                                                    }
                                                    .padding(1.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        BasicTextField(
                            value = valueField,
                            onValueChange = { next ->
                                val cleaned = next.text.replace("\n", "")
                                valueField = if (cleaned == next.text) next else next.copy(text = cleaned)
                                if (cleaned != lastCommittedValue) {
                                    lastCommittedValue = cleaned
                                    onUpdate { it.copy(value = cleaned) }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            textStyle = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = docTheme.editorFontFamily,
                                color = docTheme.bodyTextColor
                            ),
                            cursorBrush = SolidColor(docTheme.linkColor),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { state ->
                                    val wasFocused = valueFocused
                                    valueFocused = state.isFocused
                                    if (wasFocused && !state.isFocused) commitValueIfDirty()
                                },
                            decorationBox = { inner ->
                                Box {
                                    if (valueField.text.isEmpty()) {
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
                            value = valueField,
                            onValueChange = { next ->
                                val cleaned = next.text.replace("\n", "")
                                valueField = if (cleaned == next.text) next else next.copy(text = cleaned)
                                if (cleaned != lastCommittedValue) {
                                    lastCommittedValue = cleaned
                                    onUpdate { it.copy(value = cleaned) }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            textStyle = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = docTheme.editorFontFamily,
                                color = docTheme.bodyTextColor
                            ),
                            cursorBrush = SolidColor(docTheme.linkColor),
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { state ->
                                    val wasFocused = valueFocused
                                    valueFocused = state.isFocused
                                    if (wasFocused && !state.isFocused) commitValueIfDirty()
                                },
                            decorationBox = { inner ->
                                Box {
                                    if (valueField.text.isEmpty()) {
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
                                .clickable {
                                    val today = LocalDate.now().toString()
                                    lastCommittedValue = today
                                    valueField = TextFieldValue(today, selection = androidx.compose.ui.text.TextRange(today.length))
                                    onUpdate { it.copy(value = today) }
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                DocumentPropertyType.NUMBER,
                DocumentPropertyType.TEXT -> {
                    BasicTextField(
                        value = valueField,
                        onValueChange = { next ->
                            val cleaned = next.text.replace("\n", "")
                            valueField = if (cleaned == next.text) next else next.copy(text = cleaned)
                            if (cleaned != lastCommittedValue) {
                                lastCommittedValue = cleaned
                                onUpdate { it.copy(value = cleaned) }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        textStyle = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = docTheme.editorFontFamily,
                            color = docTheme.bodyTextColor
                        ),
                        cursorBrush = SolidColor(docTheme.linkColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                val wasFocused = valueFocused
                                valueFocused = state.isFocused
                                if (wasFocused && !state.isFocused) commitValueIfDirty()
                            },
                        decorationBox = { inner ->
                            Box {
                                if (valueField.text.isEmpty()) {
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
