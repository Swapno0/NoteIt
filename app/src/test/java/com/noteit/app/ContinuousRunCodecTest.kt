package com.noteit.app

import android.text.Spanned
import com.noteit.app.documents.*
import org.junit.Assert.*
import org.junit.Test

class ContinuousRunCodecTest {

    @Test
    fun partitionGroupsConsecutiveTextBlocksAndSplitsAtCards() {
        val blocks = listOf(
            TextBlock(id = "h1", kind = TextBlockKind.H1, text = "Title"),
            TextBlock(id = "p1", kind = TextBlockKind.TEXT, text = "Line 1"),
            TextBlock(id = "q1", kind = TextBlockKind.QUOTE, text = "Quote"),
            TextBlock(id = "img", kind = TextBlockKind.IMAGE, attachment = "a.jpg"),
            TextBlock(id = "p2", kind = TextBlockKind.BULLET, text = "Item"),
            TextBlock(id = "div", kind = TextBlockKind.DIVIDER),
            TextBlock(id = "p3", kind = TextBlockKind.CODE, text = "val x = 1")
        )
        val segments = ContinuousRunCodec.partition(blocks)
        assertEquals(5, segments.size)
        assertTrue(segments[0] is EditorSegment.TextRun)
        assertEquals(3, (segments[0] as EditorSegment.TextRun).blocks.size)
        assertEquals("img", (segments[1] as EditorSegment.CardBlock).block.id)
        assertEquals(1, (segments[2] as EditorSegment.TextRun).blocks.size)
        assertEquals("div", (segments[3] as EditorSegment.CardBlock).block.id)
        assertEquals(1, (segments[4] as EditorSegment.TextRun).blocks.size)
    }

    @Test
    fun joinAndSingleParagraphEditAndPropertiesTrigger() {
        val initial = listOf(TextBlock(id = "b1", kind = TextBlockKind.TEXT, text = "--"))
        val res = ContinuousRunCodec.applyTextChange(
            oldBlocks = initial,
            oldText = "--",
            newText = "---",
            newCursor = 3,
            activeStyle = InlineStyle(),
            isFirstBlockInDoc = true,
            hasExistingProperties = false
        )
        assertEquals(RunSpecialAction.OpenProperties, res.specialAction)
        assertEquals("", res.blocks[0].text)

        // Typing --- on a non-first line produces a DIVIDER conversion action.
        val bodyRes = ContinuousRunCodec.applyTextChange(
            oldBlocks = listOf(
                TextBlock(id = "b1", text = "Intro"),
                TextBlock(id = "b2", text = "--")
            ),
            oldText = "Intro\n--",
            newText = "Intro\n---",
            newCursor = 9,
            activeStyle = InlineStyle(),
            isFirstBlockInDoc = true,
            hasExistingProperties = false
        )
        assertEquals(RunSpecialAction.ConvertBlockKind("b2", TextBlockKind.DIVIDER), bodyRes.specialAction)
    }

    @Test
    fun enterSplitsParagraphAndExitsEmptyList() {
        val blocks = listOf(
            TextBlock(
                id = "b1",
                kind = TextBlockKind.BULLET,
                text = "Hello world",
                spans = listOf(InlineSpan(6, 11, bold = true))
            )
        )
        val split = ContinuousRunCodec.applyTextChange(
            oldBlocks = blocks,
            oldText = "Hello world",
            newText = "Hello \nworld",
            newCursor = 7,
            activeStyle = InlineStyle(),
            isFirstBlockInDoc = true,
            hasExistingProperties = false
        )
        assertEquals(2, split.blocks.size)
        assertEquals("Hello ", split.blocks[0].text)
        assertEquals("world", split.blocks[1].text)
        assertEquals(TextBlockKind.BULLET, split.blocks[1].kind)
        assertEquals(listOf(InlineSpan(0, 5, bold = true)), split.blocks[1].spans)

        val emptyBullet = listOf(TextBlock(id = "b2", kind = TextBlockKind.BULLET, text = "", depth = 2))
        val exit = ContinuousRunCodec.applyTextChange(
            oldBlocks = emptyBullet,
            oldText = "",
            newText = "\n",
            newCursor = 1,
            activeStyle = InlineStyle(),
            isFirstBlockInDoc = false,
            hasExistingProperties = false
        )
        assertEquals(1, exit.blocks.size)
        assertEquals(TextBlockKind.TEXT, exit.blocks[0].kind)
        assertEquals(0, exit.blocks[0].depth)
    }

    @Test
    fun crossParagraphSelectionFormattingAppliesToEveryOverlappedBlock() {
        val blocks = listOf(
            TextBlock(id = "a", text = "Hello"),
            TextBlock(id = "b", text = "World")
        )
        // Joined: "Hello\nWorld" -> select "lo\nWo" (3..8)
        val bolded = ContinuousRunCodec.applyFormatToRange(blocks, 3, 8, RunFormatOp.BOLD)
        assertEquals(listOf(InlineSpan(3, 5, bold = true)), bolded[0].spans)
        assertEquals(listOf(InlineSpan(0, 2, bold = true)), bolded[1].spans)

        // Highlight & link & alignment across both paragraphs
        val aligned = ContinuousRunCodec.applyFormatToRange(bolded, 3, 8, RunFormatOp.ALIGN_CENTER)
        assertEquals("center", aligned[0].alignment)
        assertEquals("center", aligned[1].alignment)

        // Toggling bold again turns it off across both blocks
        val unbolded = ContinuousRunCodec.applyFormatToRange(bolded, 3, 8, RunFormatOp.BOLD)
        assertTrue(unbolded[0].spans.isEmpty())
        assertTrue(unbolded[1].spans.isEmpty())
    }

    @Test
    fun liveInlineMarkdownConvertsAllSupportedTokens() {
        val bold = RichText.convertInlineMarkdown("Say **hi**", emptyList(), 10)!!
        assertEquals("Say hi", bold.text)
        assertEquals(listOf(InlineSpan(4, 6, bold = true)), bold.spans)

        val italic = RichText.convertInlineMarkdown("A *word*", emptyList(), 8)!!
        assertEquals("A word", italic.text)
        assertEquals(listOf(InlineSpan(2, 6, italic = true)), italic.spans)

        val strike = RichText.convertInlineMarkdown("~~old~~", emptyList(), 7)!!
        assertEquals("old", strike.text)
        assertEquals(listOf(InlineSpan(0, 3, strikethrough = true)), strike.spans)

        val code = RichText.convertInlineMarkdown("Use `val x`", emptyList(), 11)!!
        assertEquals("Use val x", code.text)
        assertEquals(listOf(InlineSpan(4, 9, code = true)), code.spans)

        val hl = RichText.convertInlineMarkdown("==key==", emptyList(), 7)!!
        assertEquals("key", hl.text)
        assertEquals(listOf(InlineSpan(0, 3, highlight = "yellow")), hl.spans)

        val link = RichText.convertInlineMarkdown("Go [Docs](https://example.com)", emptyList(), 30)!!
        assertEquals("Go Docs", link.text)
        assertEquals(listOf(InlineSpan(3, 7, linkUrl = "https://example.com")), link.spans)
    }

    @Test
    fun headingsDoNotHideFollowingBlocksEvenIfCollapsed() {
        val blocks = listOf(
            TextBlock(id = "h1", kind = TextBlockKind.H1, text = "One", collapsed = true),
            TextBlock(id = "h2", kind = TextBlockKind.H2, text = "Sub"),
            TextBlock(id = "p1", text = "Inside"),
            TextBlock(id = "h1b", kind = TextBlockKind.H1, text = "Two"),
            TextBlock(id = "p2", text = "Visible")
        )
        assertEquals(listOf("h1", "h2", "p1", "h1b", "p2"), TextEditing.visible(blocks).map { it.id })
    }

    @Test
    fun replaceRunBlocksPreservesCollapsedHiddenDescendants() {
        val all = listOf(
            TextBlock(id = "t1", kind = TextBlockKind.TOGGLE, text = "Toggle", depth = 0, collapsed = true),
            TextBlock(id = "hidden1", text = "Secret child 1", depth = 1),
            TextBlock(id = "hidden2", text = "Secret child 2", depth = 1),
            TextBlock(id = "sibling", kind = TextBlockKind.TEXT, text = "Next", depth = 0),
            TextBlock(id = "p2", text = "Body", depth = 0)
        )
        val visible = TextEditing.visible(all)
        assertEquals(listOf("t1", "sibling", "p2"), visible.map { it.id })

        val updatedRun = visible.map { if (it.id == "sibling") it.copy(text = "Next edited") else it }
        val spliced = ContinuousRunCodec.replaceRunBlocks(all, visible, updatedRun)
        assertEquals(listOf("t1", "hidden1", "hidden2", "sibling", "p2"), spliced.map { it.id })
        assertEquals("Secret child 1", spliced[1].text)
        assertEquals("Next edited", spliced[3].text)
    }

    @Test
    fun ensureTrailingEditableBlockDoesNotAppendBlankLineAfterText() {
        val textKinds = listOf(
            listOf(TextBlock(id = "a", kind = TextBlockKind.TEXT, text = "Hello")),
            listOf(TextBlock(id = "h", kind = TextBlockKind.H1, text = "Title")),
            listOf(TextBlock(id = "b", kind = TextBlockKind.BULLET, text = "Item"))
        )
        for (blocks in textKinds) {
            assertSame(blocks, TextEditing.ensureTrailingEditableBlock(blocks))
        }

        val nonEditableCases = listOf(
            emptyList(),
            listOf(TextBlock(id = "i", kind = TextBlockKind.IMAGE, attachment = "a.jpg")),
            listOf(TextBlock(id = "p", kind = TextBlockKind.PDF, attachment = "a.pdf")),
            listOf(TextBlock(id = "d", kind = TextBlockKind.DIVIDER))
        )
        for (blocks in nonEditableCases) {
            val ensured = TextEditing.ensureTrailingEditableBlock(blocks)
            assertEquals(blocks.size + 1, ensured.size)
            assertEquals(TextBlockKind.TEXT, ensured.last().kind)
            assertEquals("", ensured.last().text)
        }
    }

    @Test
    fun rapidSequentialTypingOnFirstLineStaysOnFirstLine() {
        var blocks = listOf(
            TextBlock(id = "l1", kind = TextBlockKind.TEXT, text = ""),
            TextBlock(id = "l2", kind = TextBlockKind.TEXT, text = "Second")
        )
        var text = ContinuousRunCodec.join(blocks).text
        val typed = "abcd"
        for (i in typed.indices) {
            val ch = typed[i]
            val nextText = text.substring(0, i) + ch + text.substring(i)
            val result = ContinuousRunCodec.applyTextChange(
                oldBlocks = blocks,
                oldText = text,
                newText = nextText,
                newCursor = i + 1,
                activeStyle = InlineStyle(),
                isFirstBlockInDoc = true,
                hasExistingProperties = false
            )
            blocks = result.blocks
            text = ContinuousRunCodec.join(blocks).text
        }
        assertEquals(2, blocks.size)
        assertEquals("abcd", blocks[0].text)
        assertEquals("Second", blocks[1].text)
    }

    @Test
    fun typingStyleAtCursorReturnsEmptyAtSpanBoundariesAndStyleInside() {
        val spans = listOf(InlineSpan(start = 2, end = 6, bold = true, italic = true))
        assertEquals(InlineStyle(), RichText.typingStyleAtCursor(spans, 0))
        assertEquals(InlineStyle(), RichText.typingStyleAtCursor(spans, 2))
        assertEquals(InlineStyle(bold = true, italic = true), RichText.typingStyleAtCursor(spans, 3))
        assertEquals(InlineStyle(bold = true, italic = true), RichText.typingStyleAtCursor(spans, 5))
        assertEquals(InlineStyle(), RichText.typingStyleAtCursor(spans, 6))
        assertEquals(InlineStyle(), RichText.typingStyleAtCursor(spans, 8))

        val blocks = listOf(TextBlock(id = "p1", text = "a bold word", spans = spans))
        assertEquals(InlineStyle(), ContinuousRunCodec.styleForGlobalRange(blocks, 6, 6))
        assertEquals(InlineStyle(bold = true, italic = true), ContinuousRunCodec.styleForGlobalRange(blocks, 4, 4))
    }

    @Test
    fun liveInlineMarkdownResetsTypingStyleSoLaterTextStaysNormal() {
        val cases = listOf(
            "**hi**" to "hi",
            "*hi*" to "hi",
            "~~hi~~" to "hi",
            "`hi`" to "hi",
            "==hi==" to "hi",
            "[hi](https://example.com)" to "hi"
        )
        for ((token, expectedInner) in cases) {
            val prefix = token.dropLast(1)
            val blocks = listOf(TextBlock(id = "b1", text = prefix))
            val res = ContinuousRunCodec.applyTextChange(
                oldBlocks = blocks,
                oldText = prefix,
                newText = token,
                newCursor = token.length,
                activeStyle = InlineStyle(),
                isFirstBlockInDoc = true,
                hasExistingProperties = false
            )
            assertTrue("Expected resetTypingStyle for $token", res.resetTypingStyle)
            assertEquals(expectedInner, res.blocks[0].text)
            assertEquals(1, res.blocks[0].spans.size)

            // Next typed text with reset typing style stays plain normal text.
            val afterPos = res.newSelection!!.last
            val typed = res.blocks[0].text + " next"
            val afterRes = ContinuousRunCodec.applyTextChange(
                oldBlocks = res.blocks,
                oldText = res.blocks[0].text,
                newText = typed,
                newCursor = afterPos + 5,
                activeStyle = ContinuousRunCodec.styleForGlobalRange(res.blocks, afterPos, afterPos),
                isFirstBlockInDoc = true,
                hasExistingProperties = false
            )
            assertEquals(1, afterRes.blocks[0].spans.size)
            assertEquals(expectedInner.length, afterRes.blocks[0].spans[0].end)
        }
    }

    @Test
    fun explicitToolbarBoldContinuesAcrossWordsAndNewLinesUntilTurnedOff() {
        var blocks = listOf(TextBlock(id = "b1", text = ""))
        var text = ""
        val bold = InlineStyle(bold = true)

        val step1 = ContinuousRunCodec.applyTextChange(blocks, text, "hello ", 6, bold, true, false)
        blocks = step1.blocks
        text = ContinuousRunCodec.join(blocks).text
        assertEquals(listOf(InlineSpan(0, 6, bold = true)), blocks[0].spans)

        val step2 = ContinuousRunCodec.applyTextChange(blocks, text, "hello \n", 7, bold, true, false)
        blocks = step2.blocks
        text = ContinuousRunCodec.join(blocks).text
        assertEquals(2, blocks.size)

        val step3 = ContinuousRunCodec.applyTextChange(blocks, text, "hello \nworld", 12, bold, true, false)
        blocks = step3.blocks
        text = ContinuousRunCodec.join(blocks).text
        assertEquals(listOf(InlineSpan(0, 5, bold = true)), blocks[1].spans)

        // Turning bold off stops formatting subsequent words.
        val step4 = ContinuousRunCodec.applyTextChange(blocks, text, "hello \nworld plain", 18, InlineStyle(), true, false)
        assertEquals(listOf(InlineSpan(0, 5, bold = true)), step4.blocks[1].spans)
    }

    @Test
    fun enterContinuesIndentedListsAndExitsEmptyListsEvenWithLinesBelow() {
        val listKinds = listOf(TextBlockKind.BULLET, TextBlockKind.NUMBER, TextBlockKind.TODO)
        for (kind in listKinds) {
            val nonEmpty = listOf(TextBlock(id = "l1", kind = kind, text = "Item", depth = 2))
            val continued = ContinuousRunCodec.applyTextChange(
                oldBlocks = nonEmpty,
                oldText = "Item",
                newText = "Item\n",
                newCursor = 5,
                activeStyle = InlineStyle(),
                isFirstBlockInDoc = false,
                hasExistingProperties = false
            )
            assertEquals(2, continued.blocks.size)
            assertEquals(kind, continued.blocks[1].kind)
            assertEquals(2, continued.blocks[1].depth)
        }

        val exitKinds = listOf(
            TextBlockKind.BULLET, TextBlockKind.NUMBER, TextBlockKind.TODO,
            TextBlockKind.TOGGLE, TextBlockKind.QUOTE, TextBlockKind.CALLOUT
        )
        for (kind in exitKinds) {
            // At end of document
            val atEnd = listOf(TextBlock(id = "e1", kind = kind, text = "", depth = 2))
            val exitEnd = ContinuousRunCodec.applyTextChange(atEnd, "", "\n", 1, InlineStyle(), false, false)
            assertEquals(1, exitEnd.blocks.size)
            assertEquals(TextBlockKind.TEXT, exitEnd.blocks[0].kind)
            assertEquals(0, exitEnd.blocks[0].depth)

            // In the middle with another empty line below it
            val middle = listOf(
                TextBlock(id = "top", kind = kind, text = "First"),
                TextBlock(id = "cur", kind = kind, text = "", depth = 1),
                TextBlock(id = "bot", kind = TextBlockKind.TEXT, text = "")
            )
            val oldText = ContinuousRunCodec.join(middle).text // "First\n\n"
            val exitMiddle = ContinuousRunCodec.applyTextChange(
                oldBlocks = middle,
                oldText = oldText,
                newText = "First\n\n\n",
                newCursor = 7, // right after inserting \n on "cur" (offset 6)
                activeStyle = InlineStyle(),
                isFirstBlockInDoc = false,
                hasExistingProperties = false
            )
            assertEquals(3, exitMiddle.blocks.size)
            assertEquals(kind, exitMiddle.blocks[0].kind)
            assertEquals(TextBlockKind.TEXT, exitMiddle.blocks[1].kind)
            assertEquals(0, exitMiddle.blocks[1].depth)
            assertEquals(TextBlockKind.TEXT, exitMiddle.blocks[2].kind)
        }
    }

    @Test
    fun deletingDividerMergesAdjacentTextRuns() {
        val before = listOf(
            TextBlock(id = "a", kind = TextBlockKind.TEXT, text = "Above"),
            TextBlock(id = "div", kind = TextBlockKind.DIVIDER),
            TextBlock(id = "b", kind = TextBlockKind.TEXT, text = "Below")
        )
        val beforeSegments = ContinuousRunCodec.partition(before)
        assertEquals(3, beforeSegments.size)

        val after = before.filterNot { it.id == "div" }
        val afterSegments = ContinuousRunCodec.partition(after)
        assertEquals(1, afterSegments.size)
        val merged = afterSegments[0] as EditorSegment.TextRun
        assertEquals(listOf("a", "b"), merged.blocks.map { it.id })
    }

    @Test
    fun paragraphSpanRangesIsolateAdjacentBlankAndEmptyBlocks() {
        // Single empty block "" -> 0..0 INCLUSIVE_INCLUSIVE
        assertEquals(
            ParagraphSpanRange(0, 0, Spanned.SPAN_INCLUSIVE_INCLUSIVE),
            computeParagraphSpanRange(blockIndex = 0, blockCount = 1, blockRange = 0..0, textLength = 0)
        )

        // Blank line above empty list at end "\n" -> block 0 gets 0..1, block 1 gets null
        assertEquals(
            ParagraphSpanRange(0, 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE),
            computeParagraphSpanRange(blockIndex = 0, blockCount = 2, blockRange = 0..0, textLength = 1)
        )
        assertNull(
            computeParagraphSpanRange(blockIndex = 1, blockCount = 2, blockRange = 1..1, textLength = 1)
        )

        // Blank line above empty list with blank line below "\n\n" -> 0..1, 1..2, null
        assertEquals(
            ParagraphSpanRange(0, 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE),
            computeParagraphSpanRange(blockIndex = 0, blockCount = 3, blockRange = 0..0, textLength = 2)
        )
        assertEquals(
            ParagraphSpanRange(1, 2, Spanned.SPAN_INCLUSIVE_EXCLUSIVE),
            computeParagraphSpanRange(blockIndex = 1, blockCount = 3, blockRange = 1..1, textLength = 2)
        )
        assertNull(
            computeParagraphSpanRange(blockIndex = 2, blockCount = 3, blockRange = 2..2, textLength = 2)
        )

        // Blank line above non-empty list "\nHi" -> 0..1, 1..3
        assertEquals(
            ParagraphSpanRange(0, 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE),
            computeParagraphSpanRange(blockIndex = 0, blockCount = 2, blockRange = 0..0, textLength = 3)
        )
        assertEquals(
            ParagraphSpanRange(1, 3, Spanned.SPAN_INCLUSIVE_EXCLUSIVE),
            computeParagraphSpanRange(blockIndex = 1, blockCount = 2, blockRange = 1..3, textLength = 3)
        )

        // Non-empty list above blank line "Hi\n" -> 0..3, null
        assertEquals(
            ParagraphSpanRange(0, 3, Spanned.SPAN_INCLUSIVE_EXCLUSIVE),
            computeParagraphSpanRange(blockIndex = 0, blockCount = 2, blockRange = 0..2, textLength = 3)
        )
        assertNull(
            computeParagraphSpanRange(blockIndex = 1, blockCount = 2, blockRange = 3..3, textLength = 3)
        )
    }

    @Test
    fun lineStartShortcutsBelowBlankLineConvertOnlyTargetBlock() {
        val shortcuts = listOf(
            "- " to TextBlockKind.BULLET,
            "* " to TextBlockKind.BULLET,
            "+ " to TextBlockKind.BULLET,
            "1. " to TextBlockKind.NUMBER,
            "[] " to TextBlockKind.TODO,
            "[ ] " to TextBlockKind.TODO,
            "> " to TextBlockKind.QUOTE,
            ">> " to TextBlockKind.TOGGLE,
            "!> " to TextBlockKind.CALLOUT,
            "# " to TextBlockKind.H1,
            "## " to TextBlockKind.H2,
            "### " to TextBlockKind.H3,
            "```" to TextBlockKind.CODE
        )
        for ((trigger, expectedKind) in shortcuts) {
            val prefix = trigger.dropLast(1)
            // Case 1: blank line above, target line at end of document
            val atEndBlocks = listOf(
                TextBlock(id = "blank-above", kind = TextBlockKind.TEXT, text = ""),
                TextBlock(id = "target", kind = TextBlockKind.TEXT, text = prefix)
            )
            val atEndOld = ContinuousRunCodec.join(atEndBlocks).text
            val atEndNew = "\n$trigger"
            val atEndRes = ContinuousRunCodec.applyTextChange(
                oldBlocks = atEndBlocks,
                oldText = atEndOld,
                newText = atEndNew,
                newCursor = atEndNew.length,
                activeStyle = InlineStyle(),
                isFirstBlockInDoc = false,
                hasExistingProperties = false
            )
            assertEquals("trigger=$trigger (end) blank above", TextBlockKind.TEXT, atEndRes.blocks[0].kind)
            assertEquals("trigger=$trigger (end) target kind", expectedKind, atEndRes.blocks[1].kind)
            assertEquals("trigger=$trigger (end) target text", "", atEndRes.blocks[1].text)
            assertEquals("trigger=$trigger (end) cursor", 1..1, atEndRes.newSelection)

            // Case 2: blank line above and blank line below
            val middleBlocks = listOf(
                TextBlock(id = "blank-above", kind = TextBlockKind.TEXT, text = ""),
                TextBlock(id = "target", kind = TextBlockKind.TEXT, text = prefix),
                TextBlock(id = "blank-below", kind = TextBlockKind.TEXT, text = "")
            )
            val middleOld = ContinuousRunCodec.join(middleBlocks).text
            val middleNew = "\n$trigger\n"
            val middleRes = ContinuousRunCodec.applyTextChange(
                oldBlocks = middleBlocks,
                oldText = middleOld,
                newText = middleNew,
                newCursor = 1 + trigger.length,
                activeStyle = InlineStyle(),
                isFirstBlockInDoc = false,
                hasExistingProperties = false
            )
            assertEquals("trigger=$trigger (middle) blank above", TextBlockKind.TEXT, middleRes.blocks[0].kind)
            assertEquals("trigger=$trigger (middle) target kind", expectedKind, middleRes.blocks[1].kind)
            assertEquals("trigger=$trigger (middle) target text", "", middleRes.blocks[1].text)
            assertEquals("trigger=$trigger (middle) blank below", TextBlockKind.TEXT, middleRes.blocks[2].kind)
            assertEquals("trigger=$trigger (middle) cursor", 1..1, middleRes.newSelection)
        }
    }
}
