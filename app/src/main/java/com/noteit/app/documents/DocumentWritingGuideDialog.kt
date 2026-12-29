package com.noteit.app.documents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noteit.app.ui.theme.LocalDocumentTheme

@Composable
fun DocumentWritingGuideDialog(onDismiss: () -> Unit) {
    val docTheme = LocalDocumentTheme.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Text(
                "Writing guide & shortcuts",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = docTheme.chromeFontFamily,
                    fontWeight = FontWeight.SemiBold
                ),
                color = docTheme.headingPrimaryColor
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GuideSection("1. Inline formatting") {
                    GuideNote("Typing Markdown styles ONLY the text inside the markers — later text returns to normal automatically.")
                    GuideRow("**text**", "Bold")
                    GuideRow("*text*", "Italic")
                    GuideRow("~~text~~", "Strikethrough")
                    GuideRow("`text`", "Inline code")
                    GuideRow("==text==", "Highlight")
                    GuideRow("[label](https://url)", "Clickable link")
                    GuideRow("[[note", "Link to another document (wikilink)")
                    GuideRow("#tag  #work/project", "Inline or nested tag")
                    GuideNote("Toolbar buttons (B / I / U / S / </>) stay active across words and multiple lines until you tap them off.")
                }

                HorizontalDivider(color = docTheme.hairlineBorder)

                GuideSection("2. Line-start shortcuts") {
                    GuideRow("# / ## / ### + Space", "Heading 1 / 2 / 3")
                    GuideRow("- / * / + + Space", "Bullet list")
                    GuideRow("1. + Space", "Numbered list")
                    GuideRow("[] / [ ] + Space", "To-do checklist")
                    GuideRow("> + Space", "Quote")
                    GuideRow(">> + Space", "Toggle (collapsible)")
                    GuideRow("```", "Code block")
                    GuideRow("!> + Space", "Callout box")
                    GuideRow("--- (line 1)", "Open Properties (YAML)")
                    GuideRow("--- (in body)", "Horizontal divider")
                }

                HorizontalDivider(color = docTheme.hairlineBorder)

                GuideSection("3. Slash commands (type /)") {
                    GuideRow("/text  /h1  /h2  /h3", "Paragraph & headings")
                    GuideRow("/bullet  /number  /todo", "Lists & checklist")
                    GuideRow("/toggle  /quote  /code", "Toggle, quote & code")
                    GuideRow("/callout  /divider", "Callout & divider")
                    GuideRow("/image  /audio", "Image & audio")
                    GuideRow("/pdf  /toc", "PDF & table of contents")
                    GuideRow("/2col  /3col", "2- or 3-column layout")
                }

                HorizontalDivider(color = docTheme.hairlineBorder)

                GuideSection("4. Touch gestures & lists") {
                    GuideNote("• Swipe right across a line to indent (levels 0–6); swipe left to outdent.")
                    GuideNote("• Select multiple lines and swipe right or left to indent or outdent all selected lines together.")
                    GuideNote("• In a list: press Enter after text to continue the list at the same indent.")
                    GuideNote("• In an empty list line: press Enter to remove the bullet/number and return to plain text.")
                    GuideNote("• Backspace at the start of a line outdents first, then clears the heading/list style.")
                    GuideNote("• Tap a divider to select and delete it, or press Backspace at the start of the line right below it.")
                    GuideNote("• Deleting media, columns, dividers, or TOC blocks always asks for confirmation first (Undo restores them).")
                    GuideNote("• Tap a to-do checkbox to check/uncheck it, or tap ▸/▾ beside a Toggle to fold/unfold.")
                    GuideNote("• Drag column dividers to resize columns; double-tap a divider to reset widths.")
                }

                HorizontalDivider(color = docTheme.hairlineBorder)

                GuideSection("5. Bottom toolbar options") {
                    GuideNote("• + inserts Properties or any block/media card.")
                    GuideNote("• Undo / Redo and Indent / Outdent buttons (work on single or multiple selected lines).")
                    GuideNote("• B, I, U, S, </> toggle inline styles for your selection or upcoming typing.")
                    GuideNote("• Highlight, Text color, and Block background let you pick theme/none or custom colors.")
                    GuideNote("• Link adds/edits/removes URLs on selected text (tap a link to Open or Edit).")
                    GuideNote("• Alignment cycles Left → Center → Right.")
                    GuideNote("• Quick-insert buttons for To-do, Bullet, Quote, Code, Callout, Image, Audio, PDF.")
                    GuideNote("• Use Split Pane to open two documents side by side; the shared tab bar opens tabs in whichever pane you tapped last.")
                }

                HorizontalDivider(color = docTheme.hairlineBorder)

                GuideSection("6. Hardware keyboard") {
                    GuideRow("Ctrl/Cmd + B / I / U", "Bold / Italic / Underline")
                    GuideRow("Ctrl/Cmd + K", "Add or edit link")
                    GuideRow("Ctrl/Cmd + F", "Find & replace")
                    GuideRow("Ctrl/Cmd + P / O", "Quick Switcher")
                    GuideRow("Ctrl/Cmd + Z", "Undo")
                    GuideRow("Ctrl/Cmd + Shift+Z / Y", "Redo")
                    GuideRow("Tab / Shift+Tab", "Indent / Outdent")
                    GuideRow("Ctrl/Cmd + Alt + 0–3", "Text / Heading 1–3")
                    GuideRow("Ctrl/Cmd + Shift + 4", "Checklist")
                    GuideRow("Ctrl/Cmd + Shift + 7/8/9", "Number / Bullet / Toggle")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
private fun GuideSection(title: String, content: @Composable () -> Unit) {
    val docTheme = LocalDocumentTheme.current
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(
                fontFamily = docTheme.chromeFontFamily,
                fontWeight = FontWeight.SemiBold
            ),
            color = docTheme.headingPrimaryColor,
            modifier = Modifier.padding(bottom = 2.dp)
        )
        content()
    }
}

@Composable
private fun GuideRow(shortcut: String, description: String) {
    val docTheme = LocalDocumentTheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = shortcut,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = docTheme.editorFontFamily,
                fontWeight = FontWeight.Medium
            ),
            color = docTheme.linkColor,
            modifier = Modifier.weight(0.52f)
        )
        Text(
            text = description,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
            color = docTheme.bodyTextColor,
            modifier = Modifier.weight(0.48f)
        )
    }
}

@Composable
private fun GuideNote(text: String) {
    val docTheme = LocalDocumentTheme.current
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
        color = docTheme.mutedTextColor
    )
}
