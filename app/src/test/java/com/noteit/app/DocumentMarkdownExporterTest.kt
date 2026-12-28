package com.noteit.app

import com.noteit.app.documents.DocumentMarkdownExporter
import com.noteit.app.documents.InlineSpan
import com.noteit.app.documents.TextBlock
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.documents.TextDocument
import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentMarkdownExporterTest {

    @Test
    fun suggestedMarkdownFileName_sanitizesAndUsesMdExtension() {
        assertEquals("Meeting Notes.md", DocumentMarkdownExporter.suggestedMarkdownFileName("Meeting Notes"))
        assertEquals("Draft.md", DocumentMarkdownExporter.suggestedMarkdownFileName("Draft.pdf"))
        assertEquals("Plan.md", DocumentMarkdownExporter.suggestedMarkdownFileName("Plan.md"))
        assertEquals("A B C.md", DocumentMarkdownExporter.suggestedMarkdownFileName("A/B:C*?"))
        assertEquals("document.md", DocumentMarkdownExporter.suggestedMarkdownFileName("   ...  "))
    }

    @Test
    fun renderMarkdown_convertsAllBlockTypesAndInlineSpans() {
        val doc = TextDocument(
            title = "Project Plan",
            blocks = listOf(
                TextBlock(kind = TextBlockKind.TOC),
                TextBlock(kind = TextBlockKind.H1, text = "Overview"),
                TextBlock(
                    kind = TextBlockKind.TEXT,
                    text = "Hello bold italic both!",
                    spans = listOf(
                        InlineSpan(6, 11, bold = true),
                        InlineSpan(11, 17, italic = true),
                        InlineSpan(18, 22, bold = true, italic = true)
                    )
                ),
                TextBlock(kind = TextBlockKind.H2, text = "Checklist"),
                TextBlock(kind = TextBlockKind.BULLET, text = "Root item", depth = 0),
                TextBlock(kind = TextBlockKind.BULLET, text = "Nested item", depth = 1),
                TextBlock(kind = TextBlockKind.NUMBER, text = "First", depth = 0),
                TextBlock(kind = TextBlockKind.NUMBER, text = "Second", depth = 0),
                TextBlock(kind = TextBlockKind.TODO, text = "Done task", checked = true),
                TextBlock(kind = TextBlockKind.TODO, text = "Open task", checked = false),
                TextBlock(kind = TextBlockKind.TOGGLE, text = "Details"),
                TextBlock(kind = TextBlockKind.DIVIDER),
                TextBlock(kind = TextBlockKind.H3, text = "Media"),
                TextBlock(kind = TextBlockKind.IMAGE, text = "Diagram", attachment = "img-1.png"),
                TextBlock(kind = TextBlockKind.AUDIO, text = "Memo", attachment = "aud-1.m4a", durationMs = 65_000L),
                TextBlock(
                    kind = TextBlockKind.COLUMNS_2,
                    columns = listOf("Left|A\nLine2", "Right B"),
                    columnSpans = listOf(listOf(InlineSpan(0, 4, bold = true)), emptyList())
                ),
                TextBlock(kind = TextBlockKind.TEXT, text = "")
            )
        )

        val expected = """
            # Project Plan

            - Overview
              - Checklist
                - Media

            # Overview

            Hello **bold** *italic* ***both***!

            ## Checklist

            - Root item
              - Nested item
            1. First
            2. Second
            - [x] Done task
            - [ ] Open task
            - Details

            ---

            ### Media

            ![Diagram](img-1.png)

            [Memo (1:05)](aud-1.m4a)

            | **Left**\|A<br>Line2 | Right B |
            | --- | --- |
            
        """.trimIndent()

        assertEquals(expected, DocumentMarkdownExporter.renderMarkdown(doc))
    }
}
