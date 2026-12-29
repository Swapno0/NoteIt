package com.noteit.app

import com.noteit.app.documents.DocumentMarkdownImporter
import com.noteit.app.documents.InlineSpan
import com.noteit.app.documents.TextBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentMarkdownImporterTest {

    @Test
    fun parseMarkdownExtractsTitleBlocksNestedListsTodosAndInlineSpans() {
        val md = """
            # Weekly Notes
            
            ## Summary
            Hello **bold** and *italic* and ***both***!
            
            - Item A
              - Nested B
            1. First
            2. Second
            - [x] Done
            - [ ] Pending
            ---
            ### Ref
            ![Diagram](https://example.com/pic.png)
            ![Local](12345678-1234-1234-1234-1234567890ab.png)
        """.trimIndent()

        val doc = DocumentMarkdownImporter.parseMarkdown(md, fallbackTitle = "Fallback", folderId = "f1")
        assertEquals("Weekly Notes", doc.title)
        assertEquals("f1", doc.folderId)

        val nonEmpty = doc.blocks.filterNot { it.kind == TextBlockKind.TEXT && it.text.isEmpty() }
        assertEquals(TextBlockKind.H2, nonEmpty[0].kind)
        assertEquals("Summary", nonEmpty[0].text)

        val para = nonEmpty[1]
        assertEquals("Hello bold and italic and both!", para.text)
        assertTrue(para.spans.contains(InlineSpan(6, 10, bold = true)))
        assertTrue(para.spans.contains(InlineSpan(15, 21, italic = true)))
        assertTrue(para.spans.contains(InlineSpan(26, 30, bold = true, italic = true)))

        assertEquals(TextBlockKind.BULLET, nonEmpty[2].kind)
        assertEquals(0, nonEmpty[2].depth)
        assertEquals(TextBlockKind.BULLET, nonEmpty[3].kind)
        assertEquals(1, nonEmpty[3].depth)

        assertEquals(TextBlockKind.NUMBER, nonEmpty[4].kind)
        assertEquals(TextBlockKind.NUMBER, nonEmpty[5].kind)

        assertEquals(TextBlockKind.TODO, nonEmpty[6].kind)
        assertTrue(nonEmpty[6].checked)
        assertEquals(TextBlockKind.TODO, nonEmpty[7].kind)
        assertTrue(!nonEmpty[7].checked)

        assertEquals(TextBlockKind.DIVIDER, nonEmpty[8].kind)
        assertEquals(TextBlockKind.H3, nonEmpty[9].kind)

        // External image URLs must never enter TextBlock.attachment (strict filename regex in DocumentStore).
        assertEquals(TextBlockKind.TEXT, nonEmpty[10].kind)
        assertNull(nonEmpty[10].attachment)
        assertTrue(nonEmpty[10].text.contains("https://example.com/pic.png"))

        // Valid UUID-like local attachment filename is preserved.
        assertEquals(TextBlockKind.IMAGE, nonEmpty[11].kind)
        assertEquals("12345678-1234-1234-1234-1234567890ab.png", nonEmpty[11].attachment)
    }

    @Test
    fun parseMarkdownUsesFallbackTitleWhenNoLeadingH1() {
        val doc = DocumentMarkdownImporter.parseMarkdown("Just a paragraph.", fallbackTitle = "Quick Note")
        assertEquals("Quick Note", doc.title)
        assertEquals("Just a paragraph.", doc.blocks.first().text)
    }
}
