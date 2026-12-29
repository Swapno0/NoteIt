package com.noteit.app

import com.noteit.app.documents.*
import org.junit.Assert.*
import org.junit.Test

class DocumentFindReplaceAndPropertiesTest {

    @Test
    fun findAndReplaceWorksAcrossTextColumnsAndTablesAndPreservesSpans() {
        val blocks = listOf(
            TextBlock(
                id = "b1",
                text = "Hello alpha and Alpha!",
                spans = listOf(InlineSpan(6, 11, bold = true))
            ),
            TextBlock(
                id = "b2",
                kind = TextBlockKind.COLUMNS_2,
                columns = listOf("alpha col", "other")
            ),
            TextBlock(
                id = "b3",
                kind = TextBlockKind.TABLE,
                tableRows = listOf(listOf("Header", "alpha"), listOf("a", "b"))
            )
        )
        val matches = DocumentFindReplace.findMatches(blocks, "alpha", ignoreCase = true)
        assertEquals(4, matches.size)

        val (replaced, count) = DocumentFindReplace.replaceAll(blocks, "alpha", "beta", ignoreCase = true)
        assertEquals(4, count)
        assertEquals("Hello beta and beta!", replaced[0].text)
        assertEquals(listOf(InlineSpan(6, 10, bold = true)), replaced[0].spans)
        assertEquals("beta col", replaced[1].columns[0])
        assertEquals("beta", replaced[2].tableRows[0][1])
    }

    @Test
    fun statsAndPropertyTagSyncWorkProperly() {
        val props = listOf(
            DocumentProperty(key = "tags", value = "#android, kotlin, android", type = DocumentPropertyType.LIST),
            DocumentProperty(key = "date", value = "2026-12-29", type = DocumentPropertyType.DATE)
        )
        assertEquals(listOf("android", "kotlin"), DocumentPropertiesLogic.extractTags(props))
        val doc = DocumentPropertiesLogic.withProperties(
            TextDocument(
                title = "Note Title",
                blocks = listOf(
                    TextBlock(text = "One two three"),
                    TextBlock(kind = TextBlockKind.TABLE, tableRows = listOf(listOf("Four", "Five")))
                )
            ),
            props
        )
        assertEquals(listOf("android", "kotlin"), doc.tags)
        val stats = DocumentStats.compute(doc)
        assertEquals(7, stats.words)
        assertTrue(stats.chars > 0)
        assertEquals(1, stats.readingMinutes)
    }

    @Test
    fun markdownRoundTripPreservesFrontmatterQuoteCodeCalloutTableAndInlineSpans() {
        val original = TextDocument(
            title = "Spec",
            properties = listOf(
                DocumentProperty(key = "tags", value = "work, notes", type = DocumentPropertyType.LIST),
                DocumentProperty(key = "done", value = "true", type = DocumentPropertyType.CHECKBOX)
            ),
            tags = listOf("work", "notes"),
            blocks = listOf(
                TextBlock(kind = TextBlockKind.QUOTE, text = "Quoted wisdom"),
                TextBlock(kind = TextBlockKind.CALLOUT, text = "Important tip", language = "tip"),
                TextBlock(kind = TextBlockKind.CODE, text = "fun main() = Unit", language = "kotlin"),
                TextBlock(kind = TextBlockKind.TABLE, tableRows = listOf(listOf("A", "B"), listOf("1", "2"))),
                TextBlock(
                    kind = TextBlockKind.TEXT,
                    text = "strike code highlight link",
                    spans = listOf(
                        InlineSpan(0, 6, strikethrough = true),
                        InlineSpan(7, 11, code = true),
                        InlineSpan(12, 21, highlight = "yellow"),
                        InlineSpan(22, 26, linkUrl = "https://example.com")
                    )
                )
            )
        )

        val md = DocumentMarkdownExporter.renderMarkdown(original)
        assertTrue(md.startsWith("---\n"))
        assertTrue(md.contains("  - work"))
        assertTrue(md.contains("> Quoted wisdom"))
        assertTrue(md.contains("> [!TIP]"))
        assertTrue(md.contains("```kotlin"))
        assertTrue(md.contains("| A | B |"))
        assertTrue(md.contains("~~strike~~"))
        assertTrue(md.contains("`code`"))
        assertTrue(md.contains("==highlight=="))
        assertTrue(md.contains("[link](https://example.com)"))

        val reimported = DocumentMarkdownImporter.parseMarkdown(md)
        assertEquals("Spec", reimported.title)
        assertEquals(listOf("work", "notes"), reimported.tags)
        assertTrue(reimported.properties.any { it.key == "done" && it.value == "true" && it.type == DocumentPropertyType.CHECKBOX })
        assertTrue(reimported.blocks.any { it.kind == TextBlockKind.QUOTE && it.text == "Quoted wisdom" })
        assertTrue(reimported.blocks.any { it.kind == TextBlockKind.CALLOUT && it.text == "Important tip" && it.language == "tip" })
        assertTrue(reimported.blocks.any { it.kind == TextBlockKind.CODE && it.text == "fun main() = Unit" && it.language == "kotlin" })
        assertTrue(reimported.blocks.any { it.kind == TextBlockKind.TABLE && it.tableRows == listOf(listOf("A", "B"), listOf("1", "2")) })
        val rich = reimported.blocks.first { it.kind == TextBlockKind.TEXT && it.text.contains("strike") }
        assertTrue(rich.spans.any { it.strikethrough })
        assertTrue(rich.spans.any { it.code })
        assertTrue(rich.spans.any { it.highlight == "yellow" })
        assertTrue(rich.spans.any { it.linkUrl == "https://example.com" })
    }
}
