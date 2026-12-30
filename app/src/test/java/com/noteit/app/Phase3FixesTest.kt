package com.noteit.app

import com.noteit.app.data.repository.DeviceCalendarRepository
import com.noteit.app.documents.ContinuousRunCodec
import com.noteit.app.documents.DocumentFindReplace
import com.noteit.app.documents.DocumentMarkdownExporter
import com.noteit.app.documents.DocumentMarkdownImporter
import com.noteit.app.documents.InlineSpan
import com.noteit.app.documents.InlineStyle
import com.noteit.app.documents.RichText
import com.noteit.app.documents.TextBlock
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.documents.TextDocument
import com.noteit.app.documents.TextEditing
import com.noteit.app.ink.EraserSegment
import com.noteit.app.ink.InkGeometryEraser
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.model.CellValue
import com.noteit.app.model.ColumnCalculation
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.RowModel
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.pdf.isPdfWordChar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class Phase3FixesTest {

    @Test
    fun lassoPartialEraseClearsNativeInkBlobs() {
        val stroke = InkStroke(
            id = "s1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000L,
            strokeWidth = 4f,
            points = listOf(
                StrokePoint(0f, 0f, 0.5f, 0L),
                StrokePoint(20f, 0f, 0.5f, 5L),
                StrokePoint(50f, 0f, 0.5f, 10L),
                StrokePoint(80f, 0f, 0.5f, 15L),
                StrokePoint(100f, 0f, 0.5f, 20L)
            ),
            inkInputBatchBase64 = "batch",
            inkMeshBase64 = "mesh"
        )
        val fragments = LassoGeometry.eraseStrokePartially(stroke, 50f, 0f, 10f)
        assertEquals(2, fragments.size)
        fragments.forEach { frag ->
            assertEquals(null, frag.inkInputBatchBase64)
            assertEquals(null, frag.inkMeshBase64)
        }
    }

    @Test
    fun geometryEraserStitchesClosedLoopWithoutBridgingGap() {
        val cx = 50f
        val cy = 50f
        val r = 30f
        val count = 20
        val points = (0 until count).map { i ->
            val angle = (2.0 * Math.PI * i) / count
            StrokePoint(
                x = cx + (r * cos(angle)).toFloat(),
                y = cy + (r * sin(angle)).toFloat(),
                pressure = 0.5f,
                timestampMs = i * 10L
            )
        }
        // Cut straight through the left side of the circle near (20, 50).
        val surviving = InkGeometryEraser.filterSurvivingPointsForPart(
            points = points,
            partBoxMinX = 10f,
            partBoxMinY = 10f,
            partBoxMaxX = 90f,
            partBoxMaxY = 90f,
            pad = 2f,
            segments = listOf(EraserSegment(10f, 50f, 30f, 50f)),
            eraserRadius = 8f,
            strokeWidth = 2f
        )
        assertTrue(surviving.size >= 10)
        val maxStep = surviving.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.maxOrNull() ?: 0f
        assertTrue("Expected stitched loop with no jump across erased gap, got maxStep=$maxStep", maxStep < 25f)
    }

    @Test
    fun pdfBoundedRenderSizeCapsTallBannerPages() {
        val (w, h) = PdfPageCache.computeBoundedRenderSize(pageWidth = 100, pageHeight = 2000, targetWidthPx = 1000)
        assertEquals(4096, h)
        assertTrue("Expected aspect ratio preserved width in 200..210, got $w", w in 200..210)

        val (normalW, normalH) = PdfPageCache.computeBoundedRenderSize(pageWidth = 595, pageHeight = 842, targetWidthPx = 1000)
        assertEquals(1000, normalW)
        assertTrue("Expected normal A4 height ~1415, got $normalH", normalH in 1410..1420)
    }

    @Test
    fun pdfWordCharStopsAtPunctuation() {
        assertTrue(isPdfWordChar('a'))
        assertTrue(isPdfWordChar('5'))
        assertTrue(isPdfWordChar('_'))
        assertFalse(isPdfWordChar('.'))
        assertFalse(isPdfWordChar(','))
        assertFalse(isPdfWordChar('('))
        assertFalse(isPdfWordChar(' '))
    }

    @Test
    fun richTextCursorAwareEditDisambiguatesDuplicateCharacters() {
        val spans = RichText.applyEdit(
            oldText = "aaa",
            oldSpans = listOf(InlineSpan(0, 1, bold = true)),
            newText = "aaaa",
            activeStyle = InlineStyle(),
            newCursor = 1
        )
        assertEquals(listOf(InlineSpan(1, 2, bold = true)), spans)
    }

    @Test
    fun richTextConvertInlineMarkdownPreservesInnerSpans() {
        val result = RichText.convertInlineMarkdown(
            text = "**hello**",
            spans = listOf(InlineSpan(2, 7, italic = true)),
            cursorPos = 9
        )
        assertNotNull(result)
        assertEquals("hello", result!!.text)
        val span = result.spans.firstOrNull { it.start == 0 && it.end == 5 }
        assertNotNull(span)
        assertTrue(span!!.bold)
        assertTrue(span.italic)
    }

    @Test
    fun continuousRunCodecCodeBlockEnterAndReplaceRunRescue() {
        val codeBlock = TextBlock(id = "c1", kind = TextBlockKind.CODE, text = "val x = 1")
        val split = ContinuousRunCodec.applyTextChange(
            oldBlocks = listOf(codeBlock),
            oldText = "val x = 1",
            newText = "val x = 1\n",
            newCursor = 10,
            activeStyle = InlineStyle(),
            isFirstBlockInDoc = true,
            hasExistingProperties = false
        )
        assertEquals(2, split.blocks.size)
        assertEquals(TextBlockKind.CODE, split.blocks[0].kind)
        assertEquals(TextBlockKind.CODE, split.blocks[1].kind)

        val emptyCode = TextBlock(id = "c2", kind = TextBlockKind.CODE, text = "")
        val exited = ContinuousRunCodec.applyTextChange(
            oldBlocks = listOf(emptyCode),
            oldText = "",
            newText = "\n",
            newCursor = 1,
            activeStyle = InlineStyle(),
            isFirstBlockInDoc = true,
            hasExistingProperties = false
        )
        assertEquals(TextBlockKind.TEXT, exited.blocks.last().kind)

        val toggle = TextBlock(id = "t1", kind = TextBlockKind.TOGGLE, text = "Parent", collapsed = true, depth = 0)
        val hiddenChild = TextBlock(id = "t-child", kind = TextBlockKind.TEXT, text = "Secret", depth = 1)
        val heading = TextBlock(id = "h1", kind = TextBlockKind.H1, text = "Heading", collapsed = true, depth = 0)
        val headingChild = TextBlock(id = "h-child", kind = TextBlockKind.TEXT, text = "Visible", depth = 1)
        val all = listOf(toggle, hiddenChild, heading, headingChild)
        val replaced = ContinuousRunCodec.replaceRunBlocks(
            allBlocks = all,
            oldRunBlocks = listOf(toggle, heading, headingChild),
            newRunBlocks = listOf(toggle, heading.copy(text = "Updated"), headingChild)
        )
        assertTrue(replaced.any { it.id == "t-child" && it.text == "Secret" })
        assertTrue(replaced.any { it.id == "h1" && it.text == "Updated" })
        assertTrue(replaced.any { it.id == "h-child" && it.text == "Visible" })
    }

    @Test
    fun markdownRoundTripDynamicFenceAndNestedStyles() {
        val doc = TextDocument(
            title = "CodeFence",
            blocks = listOf(
                TextBlock(
                    kind = TextBlockKind.CODE,
                    language = "markdown",
                    text = "```\ninner\n```"
                )
            )
        )
        val exported = DocumentMarkdownExporter.renderMarkdown(doc)
        assertTrue("Expected 4-backtick fence in:\n$exported", exported.contains("````markdown"))
        val reimported = DocumentMarkdownImporter.parseMarkdown(exported)
        val codeBlock = reimported.blocks.firstOrNull { it.kind == TextBlockKind.CODE }
        assertNotNull(codeBlock)
        assertEquals("```\ninner\n```", codeBlock!!.text)

        val parsed = DocumentMarkdownImporter.parseMarkdown(
            """
            # Rich
            **bold *and italic* end**

            | Col A | Col B |
            | --- | --- |
            | One | Two |

            >> Toggle title
            """.trimIndent()
        )
        val richBlock = parsed.blocks.firstOrNull { it.text.contains("and italic") }
        assertNotNull(richBlock)
        assertTrue(richBlock!!.spans.any { it.bold && it.italic })
        assertTrue(parsed.blocks.any { it.kind == TextBlockKind.COLUMNS_2 })
        assertTrue(parsed.blocks.any { it.kind == TextBlockKind.TOGGLE && it.text == "Toggle title" })
    }

    @Test
    fun findReplaceCountMatchesAndExpandAncestors() {
        assertEquals(2, DocumentFindReplace.countMatches("aaaa", "aa"))
        assertEquals(2, DocumentFindReplace.countMatches("Alpha alpha", "alpha", ignoreCase = true))

        val blocks = listOf(
            TextBlock(id = "t0", kind = TextBlockKind.TOGGLE, text = "Outer", depth = 0, collapsed = true),
            TextBlock(id = "t1", kind = TextBlockKind.TOGGLE, text = "Inner", depth = 1, collapsed = true),
            TextBlock(id = "target", kind = TextBlockKind.TEXT, text = "Needle", depth = 2),
            TextBlock(id = "other", kind = TextBlockKind.TOGGLE, text = "Other", depth = 0, collapsed = true)
        )
        assertFalse(TextEditing.visible(blocks).any { it.id == "target" })
        val expanded = DocumentFindReplace.expandAncestorsForBlock(blocks, "target")
        assertFalse(expanded.first { it.id == "t0" }.collapsed)
        assertFalse(expanded.first { it.id == "t1" }.collapsed)
        assertTrue(expanded.first { it.id == "other" }.collapsed)
        assertTrue(TextEditing.visible(expanded).any { it.id == "target" })
    }

    @Test
    fun plannerDueCountdownColumnCalculationUsesTargetDate() {
        val dateProp = DatabaseProperty(id = "p-date", name = "Date", type = PropertyType.DATE)
        val dueProp = DatabaseProperty(
            id = "p-due",
            name = "Due",
            type = PropertyType.DUE_COUNTDOWN,
            targetDatePropertyId = "p-date"
        )
        val schema = DatabaseSchema(listOf(dateProp, dueProp))
        val rows = listOf(
            RowModel("r1", "db", "A", mapOf("p-date" to CellValue(dateEpochDay = 20_000))),
            RowModel("r2", "db", "B", mapOf("p-date" to CellValue(dateEpochDay = 20_005))),
            RowModel("r3", "db", "C", emptyMap())
        )
        assertEquals("2", PlannerEngine.computeColumnCalculation(rows, dueProp, ColumnCalculation.COUNT_VALUES, schema)?.formattedValue)
        assertEquals("1", PlannerEngine.computeColumnCalculation(rows, dueProp, ColumnCalculation.COUNT_EMPTY, schema)?.formattedValue)
    }

    @Test
    fun plannerRecurrenceSupportsBeyond400DaysAndApplyRecurringDelete() {
        val spec = RecurrenceSpec(rule = RecurrenceRule.DAILY, untilEpochDay = 20_600L)
        val occ = PlannerEngine.expandRecurrenceInWindow(
            startEpochDay = 20_000L,
            endEpochDay = 20_000L,
            recurrenceSpec = spec,
            windowStart = 20_000L,
            windowEnd = 20_600L
        )
        assertEquals(601, occ.size)

        val excludedFirst450 = (20_000L until 20_450L).toSet()
        val longSpec = RecurrenceSpec(
            rule = RecurrenceRule.DAILY,
            untilEpochDay = 20_600L,
            excludedEpochDays = excludedFirst450
        )
        val updated = PlannerEngine.applyRecurringDelete(
            startEpochDay = 20_000L,
            endEpochDay = 20_000L,
            spec = longSpec,
            occurrenceStartEpochDay = 20_450L,
            scope = RecurringDeleteScope.THIS_ONLY
        )
        assertNotNull("Expected series to remain alive when days 20451..20600 still exist", updated)
    }

    @Test
    fun plannerConvertAllDayUtcRangeHandlesExclusiveAndInclusiveEnds() {
        val may2 = LocalDate.of(2026, 5, 2).toEpochDay()
        val may3 = LocalDate.of(2026, 5, 3).toEpochDay()
        val begin = Instant.parse("2026-05-02T00:00:00Z").toEpochMilli()
        val exclusiveEnd = Instant.parse("2026-05-04T00:00:00Z").toEpochMilli()
        val inclusiveEnd = Instant.parse("2026-05-03T23:59:59Z").toEpochMilli()

        assertEquals(may2 to may3, PlannerEngine.convertAllDayUtcRangeToEpochDays(begin, exclusiveEnd))
        assertEquals(may2 to may3, PlannerEngine.convertAllDayUtcRangeToEpochDays(begin, inclusiveEnd))
        assertEquals(may2 to may2, PlannerEngine.convertAllDayUtcRangeToEpochDays(begin, begin))
    }

    @Test
    fun deviceCalendarRruleUntilFollowsRfc5545() {
        val startDay = LocalDate.of(2026, 5, 2).toEpochDay()
        val zone = ZoneId.of("America/Los_Angeles")

        val allDayRule = DeviceCalendarRepository.buildGoogleRrule(
            rule = RecurrenceRule.DAILY,
            startEpochDay = startDay,
            isAllDay = true,
            zone = zone
        )
        assertNotNull(allDayRule)
        val allDayUntil = allDayRule!!.substringAfter(";UNTIL=", missingDelimiterValue = "")
        assertTrue("Expected 8-digit DATE UNTIL, got '$allDayUntil'", Regex("^\\d{8}$").matches(allDayUntil))

        val timedRule = DeviceCalendarRepository.buildGoogleRrule(
            rule = RecurrenceRule.DAILY,
            startEpochDay = startDay,
            isAllDay = false,
            zone = zone
        )
        assertNotNull(timedRule)
        val timedUntil = timedRule!!.substringAfter(";UNTIL=", missingDelimiterValue = "")
        assertTrue("Expected UTC DATE-TIME UNTIL ending with Z, got '$timedUntil'", Regex("^\\d{8}T\\d{6}Z$").matches(timedUntil))
    }
}
