package com.noteit.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.noteit.app.model.BlockCommand
import com.noteit.app.model.BlockShortcuts
import com.noteit.app.model.BlockType

@Composable
internal fun BlockShortcutField(
    value: String,
    onValueChange: (String) -> Unit,
    label: @Composable () -> Unit,
    editing: BlockType? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1,
    modifier: Modifier = Modifier,
    onCommand: (BlockCommand) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    var dismissed by remember(value) { mutableStateOf(false) }
    val suggestions = remember(value, editing) { BlockShortcuts.matches(value, editing) }
    var index by remember(value, editing) { mutableIntStateOf(0) }
    val expanded = focused && !dismissed && suggestions.isNotEmpty()
    val scroll = rememberScrollState()
    val rowHeight = with(LocalDensity.current) { 48.dp.roundToPx() }
    LaunchedEffect(index, expanded) {
        if (expanded) scroll.scrollTo((index - 2).coerceAtLeast(0) * rowHeight)
    }
    fun choose(command: BlockCommand) {
        dismissed = true
        onValueChange(command.prefix.orEmpty())
        onCommand(command)
    }

    Box(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = { next ->
                val command = if (!dismissed && next.length <= 20 && next.length == value.length + 1 && next.startsWith(value)) {
                    BlockShortcuts.completed(next, editing)
                } else null
                if (command != null) choose(command)
                else onValueChange(if (editing == null || dismissed) next else BlockShortcuts.edit(value, next))
            },
            label = label,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            keyboardOptions = KeyboardOptions(imeAction = if (expanded) ImeAction.Done else ImeAction.Default),
            keyboardActions = KeyboardActions(onDone = {
                if (expanded) choose(suggestions[index]) else defaultKeyboardAction(ImeAction.Done)
            }),
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    if (!expanded || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> index = (index + 1) % suggestions.size
                        Key.DirectionUp -> index = (index + suggestions.lastIndex) % suggestions.size
                        Key.Enter, Key.NumPadEnter -> choose(suggestions[index])
                        Key.Escape -> dismissed = true
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { dismissed = true },
            properties = PopupProperties(focusable = false),
            scrollState = scroll,
            modifier = Modifier.heightIn(max = 240.dp)
        ) {
            suggestions.forEachIndexed { i, command ->
                DropdownMenuItem(
                    text = { Text("/${command.name}   ${command.label}") },
                    modifier = if (i == index) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier,
                    onClick = { choose(command) }
                )
            }
        }
    }
}
