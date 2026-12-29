package com.noteit.app

import com.noteit.app.documents.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TextDocumentTest {
    private val lenientJson = Json { ignoreUnknownKeys = true }

    @Test fun nestedBulletsMoveTheirChildrenTogether() {
        val blocks = listOf(TextBlock(id = "a", kind = TextBlockKind.BULLET), TextBlock(id = "b", kind = TextBlockKind.BULLET),
            TextBlock(id = "c", kind = TextBlockKind.BULLET, depth = 1), TextBlock(id = "d", kind = TextBlockKind.BULLET))
        val indented = TextEditing.indent(blocks, "b", false)
        assertEquals(listOf(0, 1, 2, 0), indented.map { it.depth })
        assertEquals(blocks, TextEditing.indent(indented, "b", true))
        // Line 0 can now be freely indented via swipe-right/left (0..6).
        val firstIndented = TextEditing.indent(blocks, "a", false)
        assertEquals(listOf(1, 0, 1, 0), firstIndented.map { it.depth })
        assertEquals(blocks, TextEditing.indent(firstIndented, "a", true))
        // Clamps at maximum depth 6.
        var deep = blocks
        repeat(10) { deep = TextEditing.indent(deep, "a", false) }
        assertEquals(6, deep[0].depth)
    }
    @Test fun indentMultipleShiftsEachSelectedLineOnceWithoutDoubleIndentingChildren() {
        val blocks = listOf(
            TextBlock(id = "a", kind = TextBlockKind.BULLET, depth = 0),
            TextBlock(id = "b", kind = TextBlockKind.BULLET, depth = 1),
            TextBlock(id = "c", kind = TextBlockKind.TEXT, depth = 0),
            TextBlock(id = "d", kind = TextBlockKind.TEXT, depth = 2)
        )
        val indented = TextEditing.indentMultiple(blocks, listOf("a", "b", "c"), out = false)
        assertEquals(listOf(1, 2, 1, 2), indented.map { it.depth })

        val outdented = TextEditing.indentMultiple(indented, listOf("a", "b", "c"), out = true)
        assertEquals(listOf(0, 1, 0, 2), outdented.map { it.depth })

        // Clamps at 0 on outdent.
        val clampedLow = TextEditing.indentMultiple(outdented, listOf("a", "b", "c"), out = true)
        assertEquals(listOf(0, 0, 0, 2), clampedLow.map { it.depth })
    }
    @Test fun toggleHidesOnlyDescendantsAndPreservesTheirText() {
        val blocks = listOf(TextBlock(id = "a", kind = TextBlockKind.TOGGLE, collapsed = true),
            TextBlock(id = "b", text = "Do not lose this", depth = 1), TextBlock(id = "c", depth = 2), TextBlock(id = "d"))
        assertEquals(listOf("a", "d"), TextEditing.visible(blocks).map { it.id })
        assertEquals(4, TextEditing.visible(blocks.map { if (it.id == "a") it.copy(collapsed = false) else it }).size)
        assertEquals("Do not lose this", blocks[1].text)
    }
    @Test fun numberingRespectsNestedListsAndRestartsAfterParagraph() {
        val blocks = listOf(TextBlock(id = "a", kind = TextBlockKind.NUMBER), TextBlock(id = "b", kind = TextBlockKind.NUMBER, depth = 1),
            TextBlock(id = "c", kind = TextBlockKind.NUMBER), TextBlock(id = "d"), TextBlock(id = "e", kind = TextBlockKind.NUMBER))
        assertEquals(2, TextEditing.number(blocks, "c"))
        assertEquals(1, TextEditing.number(blocks, "b"))
        assertEquals(1, TextEditing.number(blocks, "e"))
    }
    @Test fun serializedDocumentRetainsColorsMediaAndBlockStructure() {
        val original = TextDocument(title = "Study", updatedAt = 1_700_000_000_000L, coverColor = "red", background = "yellow", blocks = listOf(
            TextBlock(kind = TextBlockKind.H1, text = "**Title**", textColor = "green", background = "blue"),
            TextBlock(kind = TextBlockKind.AUDIO, attachment = "recording.m4a", durationMs = 90_000),
            TextBlock(kind = TextBlockKind.IMAGE, attachment = "image.jpg"), TextBlock(kind = TextBlockKind.TOC)))
        val source = Json.encodeToString(original)
        assertEquals(original, Json.decodeFromString<TextDocument>(source))
        assertFalse(source.contains("base64"))
    }
    @Test fun markdownTriggersOnlyAtCompleteBlockPrefix() {
        assertEquals(TextBlockKind.H1, TextEditing.markdown("# "))
        assertEquals(TextBlockKind.QUOTE, TextEditing.markdown("> "))
        assertEquals(TextBlockKind.TOGGLE, TextEditing.markdown(">> "))
        assertEquals(TextBlockKind.CODE, TextEditing.markdown("```"))
        assertEquals(TextBlockKind.CALLOUT, TextEditing.markdown("!> "))
        assertEquals(TextBlockKind.DIVIDER, TextEditing.markdown("---"))
        assertNull(TextEditing.markdown("A # "))
        assertNull(TextEditing.markdown("1. Text"))
        assertTrue(TextEditing.commands.keys.containsAll(listOf("h1", "h2", "h3", "bullet", "number", "toggle", "quote", "code", "callout", "divider", "image", "audio", "pdf", "toc")))
        assertFalse("table" in TextEditing.commands.keys)
    }
    @Test fun inlineFormattingPreservesValidCursorOffsets() {
        val source = "A **bold** and *italic* word"
        val display = MarkdownDisplay.parse(source)
        assertEquals("A bold and italic word", display.text)
        assertEquals(2, display.spans.size)
        assertEquals("bold", display.text.substring(display.spans[0].start, display.spans[0].end))
        assertTrue(display.spans[0].bold)
        assertFalse(display.spans[1].bold)
        assertTrue(display.toDisplay.zipWithNextCompat().all { it.first <= it.second })
        for (i in display.toSource.indices) assertEquals(i, display.toDisplay[display.toSource[i]])
        assertEquals("2 * 3", MarkdownDisplay.parse("2 * 3").text)
        assertEquals("**incomplete", MarkdownDisplay.parse("**incomplete").text)
    }
    @Test fun slashCommandFilteringSupportsPrefixesAndAliases() {
        assertEquals(TextEditing.slashCommands.size, TextEditing.filterCommands("/").size)
        assertEquals(TextBlockKind.H1, TextEditing.matchCommand("/heading1"))
        assertEquals(TextBlockKind.H2, TextEditing.matchCommand("/H2"))
        assertEquals(TextBlockKind.BULLET, TextEditing.matchCommand("/ul"))
        assertEquals(TextBlockKind.DIVIDER, TextEditing.matchCommand("/hr"))
        assertEquals(TextBlockKind.AUDIO, TextEditing.matchCommand("/voice"))
        assertTrue(TextEditing.filterCommands("plain text").isEmpty())
        assertTrue(TextEditing.filterCommands("/h1 with space").isEmpty())
        assertNull(TextEditing.matchCommand("/unknown"))
    }
    @Test fun inlineFormatToggleHandlesWrappingAndAllUnwrapCases() {
        assertEquals("**word**" to 2..6, TextEditing.toggleInlineFormat("word", 0, 4, "**"))
        assertEquals("word" to 0..4, TextEditing.toggleInlineFormat("**word**", 2, 6, "**"))
        assertEquals("word" to 0..4, TextEditing.toggleInlineFormat("**word**", 2, 8, "**"))
        assertEquals("word" to 0..4, TextEditing.toggleInlineFormat("**word**", 0, 8, "**"))
        assertEquals("a *hi* b" to 3..5, TextEditing.toggleInlineFormat("a hi b", 2, 4, "*"))
        assertEquals("a hi b" to 2..4, TextEditing.toggleInlineFormat("a *hi* b", 3, 6, "*"))
        assertEquals("a hi b" to 2..4, TextEditing.toggleInlineFormat("a *hi* b", 6, 3, "*"))
    }
    @Test fun bulletSymbolsCycleAcrossNestingDepths() {
        assertEquals("•", TextEditing.bulletSymbol(0))
        assertEquals("◦", TextEditing.bulletSymbol(1))
        assertEquals("▪", TextEditing.bulletSymbol(2))
        assertEquals("•", TextEditing.bulletSymbol(3))
    }
    @Test fun folderIdRoundTripsAndDefaultsToNullForLegacyDocuments() {
        val withFolder = TextDocument(title = "Filed", folderId = "folder-123")
        val encoded = Json.encodeToString(withFolder)
        assertEquals("folder-123", Json.decodeFromString<TextDocument>(encoded).folderId)

        val legacyJson = """{"id":"doc-1","title":"Legacy","blocks":[],"revision":"r1","updatedAt":1}"""
        assertNull(lenientJson.decodeFromString<TextDocument>(legacyJson).folderId)
    }
    @Test fun italicBoldItalicAndUnderscoreKeepValidOffsets() {
        val source = "A *star* and _under_ and ***both*** keep snake_case_name and 2 * 3"
        val display = MarkdownDisplay.parse(source)
        assertEquals("A star and under and both keep snake_case_name and 2 * 3", display.text)
        assertEquals(3, display.spans.size)
        assertEquals("star", display.text.substring(display.spans[0].start, display.spans[0].end))
        assertFalse(display.spans[0].bold)
        assertTrue(display.spans[0].italic)
        assertEquals("under", display.text.substring(display.spans[1].start, display.spans[1].end))
        assertFalse(display.spans[1].bold)
        assertTrue(display.spans[1].italic)
        assertEquals("both", display.text.substring(display.spans[2].start, display.spans[2].end))
        assertTrue(display.spans[2].bold)
        assertTrue(display.spans[2].italic)
        assertTrue(display.toDisplay.zipWithNextCompat().all { it.first <= it.second })
        for (i in display.toSource.indices) assertEquals(i, display.toDisplay[display.toSource[i]])
    }
    @Test fun inlineFormatToggleTrimsWhitespaceWhenWrapping() {
        assertEquals("*hello* " to 1..6, TextEditing.toggleInlineFormat("hello ", 0, 6, "*"))
        assertEquals(" **hi** " to 3..5, TextEditing.toggleInlineFormat(" hi ", 0, 4, "**"))
    }
    @Test fun columnWeightsNormalizeClampAndPreserveThirdColumn() {
        assertEquals(listOf(0.5f, 0.5f), TextEditing.defaultColumnWeights(2))
        assertEquals(listOf(1f / 3f, 1f / 3f, 1f / 3f), TextEditing.defaultColumnWeights(3))
        assertEquals(listOf(0.5f, 0.5f), TextEditing.normalizeColumnWeights(listOf(Float.NaN, 1f), 2))
        val adjusted = TextEditing.adjustColumnWeights(listOf(0.3f, 0.3f, 0.4f), dividerIndex = 0, deltaFraction = 0.25f)
        assertEquals(1f, adjusted.sum(), 0.0001f)
        assertEquals(0.4f, adjusted[2], 0.0001f)
        assertTrue(adjusted[0] >= 0.18f && adjusted[1] >= 0.18f)
        assertEquals(0.18f, adjusted[1], 0.0001f)
        assertEquals(TextBlockKind.COLUMNS_2, TextEditing.matchCommand("/2col"))
        assertEquals(TextBlockKind.COLUMNS_3, TextEditing.matchCommand("/3col"))
        val block = TextBlock(kind = TextBlockKind.COLUMNS_2, columns = listOf("Left", "Right"), columnWeights = listOf(0.4f, 0.6f))
        assertEquals(block, lenientJson.decodeFromString<TextBlock>(Json.encodeToString(block)))
    }
    @Test fun richTextBoldKeepsActiveAcrossSpaceWithNoMarkers() {
        val boldStyle = InlineStyle(bold = true)
        val s1 = RichText.applyEdit("", emptyList(), "hello", boldStyle)
        assertEquals(listOf(InlineSpan(0, 5, bold = true)), s1)
        val s2 = RichText.applyEdit("hello", s1, "hello ", boldStyle)
        assertEquals(listOf(InlineSpan(0, 6, bold = true)), s2)
        val s3 = RichText.applyEdit("hello ", s2, "hello world", boldStyle)
        assertEquals(listOf(InlineSpan(0, 11, bold = true)), s3)
        // Switching back to normal typing leaves previous text bold.
        val s4 = RichText.applyEdit("hello world", s3, "hello world!", InlineStyle())
        assertEquals(listOf(InlineSpan(0, 11, bold = true)), s4)
    }
    @Test fun richTextTogglesBoldItalicAndColorIndependently() {
        var spans = RichText.toggleBold(emptyList(), 0, 5, 11)
        spans = RichText.toggleItalic(spans, 0, 5, 11)
        assertEquals(listOf(InlineSpan(0, 5, bold = true, italic = true)), spans)
        assertEquals(InlineStyle(bold = true, italic = true), RichText.styleForRange(spans, 0, 5))

        // Removing bold preserves italic.
        spans = RichText.toggleBold(spans, 0, 5, 11)
        assertEquals(listOf(InlineSpan(0, 5, bold = false, italic = true)), spans)

        // Applying color to a subrange leaves the rest uncolored.
        spans = RichText.applyColor(spans, 6, 11, "red", 11)
        assertEquals(
            listOf(
                InlineSpan(0, 5, italic = true, color = null),
                InlineSpan(6, 11, color = "red")
            ),
            spans
        )

        // "default" clears inline color while keeping bold/italic.
        val cleared = RichText.applyColor(spans, 6, 11, "default", 11)
        assertEquals(listOf(InlineSpan(0, 5, italic = true)), cleared)
    }
    @Test fun richTextEditShiftsShrinksAndSplitsSpansAndSerializesSafely() {
        val initial = listOf(InlineSpan(6, 11, bold = true, color = "blue"))
        // Inserting "oh " at start shifts span right by 3.
        val shifted = RichText.applyEdit("hello world", initial, "oh hello world", InlineStyle())
        assertEquals(listOf(InlineSpan(9, 14, bold = true, color = "blue")), shifted)
        // Deleting inside bold shrinks span cleanly.
        val shrunk = RichText.applyEdit("oh hello world", shifted, "oh hello wrld", InlineStyle())
        assertEquals(listOf(InlineSpan(9, 13, bold = true, color = "blue")), shrunk)
        // Splitting mid-span preserves both halves.
        val (before, after) = RichText.split(shrunk, splitAt = 11, afterLength = 2)
        assertEquals(listOf(InlineSpan(9, 11, bold = true, color = "blue")), before)
        assertEquals(listOf(InlineSpan(0, 2, bold = true, color = "blue")), after)

        val block = TextBlock(
            text = "hello world",
            spans = initial,
            columnSpans = listOf(listOf(InlineSpan(0, 2, italic = true)), emptyList())
        )
        assertEquals(block, lenientJson.decodeFromString<TextBlock>(Json.encodeToString(block)))
        val legacyBlock = """{"id":"b1","kind":"TEXT","text":"Old"}"""
        assertTrue(lenientJson.decodeFromString<TextBlock>(legacyBlock).spans.isEmpty())
    }
    @Test fun ensureTrailingBlankBlockAppendsWhenNeededAndIsIdempotent() {
        val cases = listOf(
            emptyList(),
            listOf(TextBlock(kind = TextBlockKind.TEXT, text = "Hello")),
            listOf(TextBlock(kind = TextBlockKind.H1)),
            listOf(TextBlock(kind = TextBlockKind.IMAGE, attachment = "img.jpg")),
            listOf(TextBlock(kind = TextBlockKind.DIVIDER)),
            listOf(TextBlock(kind = TextBlockKind.COLUMNS_2, columns = listOf("", ""))),
            listOf(TextBlock(kind = TextBlockKind.TEXT, depth = 1))
        )
        for (blocks in cases) {
            val ensured = TextEditing.ensureTrailingBlankBlock(blocks)
            assertEquals(blocks.size + 1, ensured.size)
            assertTrue(TextEditing.isTrailingBlankTextBlock(ensured.last()))
            assertSame(ensured, TextEditing.ensureTrailingBlankBlock(ensured))
        }
    }
    private fun IntArray.zipWithNextCompat() = toList().zipWithNext()
}
