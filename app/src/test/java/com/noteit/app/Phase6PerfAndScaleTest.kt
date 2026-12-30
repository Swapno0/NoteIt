package com.noteit.app

import com.noteit.app.documents.DocumentIndexBuilder
import com.noteit.app.documents.DocumentStats
import com.noteit.app.documents.InlineSpan
import com.noteit.app.documents.RichText
import com.noteit.app.documents.TextBlock
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.documents.TextDocument
import com.noteit.app.documents.TextEditing
import com.noteit.app.ink.ChunkSyncOp
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.StrokeChunkReconciler
import com.noteit.app.ink.StrokeSpatialIndex
import com.noteit.app.model.CellValue
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseSortRule
import com.noteit.app.model.InkStroke
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RowModel
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.NotebookFingerprint
import com.noteit.app.sync.PageManifestEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase6PerfAndScaleTest {

    private fun stroke(id: String, x0: Float, y0: Float, x1: Float, y1: Float, width: Float = 4f) = InkStroke(
        id = id,
        toolType = ToolType.FOUNTAIN,
        colorArgb = 0xFF000000,
        strokeWidth = width,
        points = listOf(StrokePoint(x0, y0, 0.5f, 1L), StrokePoint(x1, y1, 0.5f, 2L))
    )

    @Test
    fun richTextNormalizeSweepLinePreservesSemanticsAndHandlesManyOverlaps() {
        // Overlapping color/bold/italic spans: later span wins for color, booleans OR together, adjacent identical merge.
        val spans = listOf(
            InlineSpan(0, 6, bold = true, color = "red"),
            InlineSpan(2, 8, italic = true, color = "blue"),
            InlineSpan(8, 10, italic = true, color = "blue")
        )
        val out = RichText.normalize(spans, 10)
        assertEquals(3, out.size)
        assertEquals(InlineSpan(0, 2, bold = true, color = "red"), out[0])
        assertEquals(InlineSpan(2, 6, bold = true, italic = true, color = "blue"), out[1])
        assertEquals(InlineSpan(6, 10, italic = true, color = "blue"), out[2])

        // 500 overlapping spans must normalize cleanly without quadratic slowdown.
        val many = (0 until 500).map { i ->
            InlineSpan(i, i + 10, bold = (i % 2 == 0), italic = (i % 3 == 0), color = if (i % 5 == 0) "green" else null)
        }
        val normalized = RichText.normalize(many, 510)
        assertTrue(normalized.isNotEmpty())
        assertTrue(normalized.zipWithNext().all { (a, b) -> a.end <= b.start })
        assertTrue(normalized.all { it.start < it.end })
    }

    @Test
    fun computeListNumbersMatchesPerBlockNumberingAcrossNestedMixedLists() {
        val blocks = listOf(
            TextBlock(id = "n1", kind = TextBlockKind.NUMBER, text = "One", depth = 0),
            TextBlock(id = "n2", kind = TextBlockKind.NUMBER, text = "Two", depth = 0),
            TextBlock(id = "n2a", kind = TextBlockKind.NUMBER, text = "Sub 1", depth = 1),
            TextBlock(id = "n2b", kind = TextBlockKind.NUMBER, text = "Sub 2", depth = 1),
            TextBlock(id = "n3", kind = TextBlockKind.NUMBER, text = "Three", depth = 0),
            TextBlock(id = "p", kind = TextBlockKind.TEXT, text = "Break", depth = 0),
            TextBlock(id = "n4", kind = TextBlockKind.NUMBER, text = "Restart 1", depth = 0),
            TextBlock(id = "n4a", kind = TextBlockKind.NUMBER, text = "Sub Restart 1", depth = 1)
        )
        val map = TextEditing.computeListNumbers(blocks)
        for (b in blocks) {
            if (b.kind == TextBlockKind.NUMBER) {
                assertEquals("Mismatch for ${b.id}", TextEditing.number(blocks, b.id), map[b.id])
            } else {
                assertNull(map[b.id])
            }
        }
    }

    @Test
    fun documentStatsCountsTitleBlocksAndColumnsWithoutRegex() {
        val doc = TextDocument(
            title = "  Hello world  ",
            blocks = listOf(
                TextBlock(kind = TextBlockKind.TEXT, text = "One\ttwo   three\nfour"),
                TextBlock(kind = TextBlockKind.COLUMNS_2, text = "", columns = listOf("alpha beta", "gamma")),
                TextBlock(kind = TextBlockKind.TABLE, text = "ignored table text")
            )
        )
        val stats = DocumentStats.compute(doc)
        assertEquals(9, stats.words)
        assertTrue(stats.chars > 0)
        assertEquals(1, stats.readingMinutes)

        val empty = DocumentStats.compute(TextDocument(title = "", blocks = emptyList()))
        assertEquals(0, empty.words)
        assertEquals(0, empty.chars)
        assertEquals(0, empty.readingMinutes)
    }

    @Test
    fun documentIndexPutIfChangedSkipsBodyOnlyEdits() {
        val builder = DocumentIndexBuilder()
        val initial = TextDocument(
            id = "d1",
            title = "Plan",
            blocks = listOf(TextBlock(kind = TextBlockKind.TEXT, text = "Draft #work"))
        )
        assertNotNull(builder.putIfChanged(initial))

        // Body edit that does not change title, tags, or links returns null (no vault rebuild).
        val bodyOnly = initial.copy(
            blocks = listOf(TextBlock(kind = TextBlockKind.TEXT, text = "Updated draft prose #work"))
        )
        assertNull(builder.putIfChanged(bodyOnly))

        // Adding a tag triggers an incremental snapshot update.
        val tagAdded = bodyOnly.copy(
            blocks = listOf(TextBlock(kind = TextBlockKind.TEXT, text = "Updated draft prose #work #urgent"))
        )
        val updated = builder.putIfChanged(tagAdded)
        assertNotNull(updated)
        assertEquals(setOf("d1"), updated!!.docIdsByTag["urgent"])
    }

    @Test
    fun strokeSpatialIndexAndLassoBboxFilterMatchExpectedStrokes() {
        val s0 = stroke("s0", 10f, 10f, 40f, 40f)
        val s1 = stroke("s1", 500f, 500f, 540f, 540f)
        val s2 = stroke("s2", 150f, 150f, 180f, 180f)
        val strokes = listOf(s0, s1, s2)

        val index = StrokeSpatialIndex(cellSize = 128f)
        index.build(strokes)
        assertEquals(listOf(0), index.queryCircle(25f, 25f, 10f).toList())
        assertEquals(listOf(1), index.queryBounds(495f, 495f, 550f, 550f).toList())
        assertEquals(listOf(0, 2), index.queryBounds(0f, 0f, 200f, 200f).toList())
        assertTrue(index.queryCircle(900f, 900f, 5f).isEmpty())

        val poly = listOf(0f to 0f, 80f to 0f, 80f to 80f, 0f to 80f)
        val sel = LassoGeometry.findSelectedIds(PageContent(strokes = strokes), poly)
        assertEquals(setOf("s0"), sel.strokeIds)
    }

    @Test
    fun strokeChunkReconcilerPreservesDownstreamChunksWhenFirstStrokeErased() {
        val chunk0 = (0 until 4).map { stroke("c0-$it", it * 10f, 0f, it * 10f + 5f, 5f) }
        val chunk1 = (0 until 4).map { stroke("c1-$it", it * 10f, 50f, it * 10f + 5f, 55f) }
        val existing = listOf(chunk0, chunk1)

        // Erase very first stroke in chunk 0: chunk 1 must be reused untouched!
        val afterEraseFirst = chunk0.drop(1) + chunk1
        val opsErase = StrokeChunkReconciler.plan(existing, afterEraseFirst, maxChunkSize = 4)
        assertEquals(listOf(ChunkSyncOp.Record(0, 3), ChunkSyncOp.Reuse(1)), opsErase)

        // Append a new stroke at the tail: both chunk 0 and chunk 1 reused!
        val appended = stroke("tail", 90f, 90f, 95f, 95f)
        val opsAppend = StrokeChunkReconciler.plan(existing, chunk0 + chunk1 + appended, maxChunkSize = 4)
        assertEquals(listOf(ChunkSyncOp.Reuse(0), ChunkSyncOp.Reuse(1), ChunkSyncOp.Record(8, 9)), opsAppend)
    }

    @Test
    fun deviceMemoryBudgetsRespectMemoryClassCap() {
        val constrainedHeap = DeviceMemoryProfile(totalRamMb = 8192L, memoryClassMb = 192)
        assertEquals(MemoryTier.LOW, DeviceMemoryBudgets.effectiveTier(constrainedHeap))

        val midHeap = DeviceMemoryProfile(totalRamMb = 12288L, memoryClassMb = 256)
        assertEquals(MemoryTier.MID, DeviceMemoryBudgets.effectiveTier(midHeap))
        val mb = 1024 * 1024
        assertTrue(DeviceMemoryBudgets.sharedPageContentBudgetBytes(midHeap) <= 64 * mb)

        // High-memory tablet keeps ULTRA budgets intact.
        val ultra = DeviceMemoryProfile(totalRamMb = 12288L, memoryClassMb = 512)
        assertEquals(MemoryTier.ULTRA, DeviceMemoryBudgets.effectiveTier(ultra))
        assertEquals(25_000, DeviceMemoryBudgets.nativeInkStrokeCacheEntries(ultra))
    }

    @Test
    fun plannerEnginePrecomputedSortMatchesSelectMultiSelectDateAndDueCountdown() {
        val optHigh = PropertyOption("hi", "High", NotionColor.RED)
        val optLow = PropertyOption("lo", "Low", NotionColor.GREEN)
        val pStatus = DatabaseProperty("st", "Priority", PropertyType.STATUS, options = listOf(optHigh, optLow))
        val pTags = DatabaseProperty(
            "tg", "Tags", PropertyType.MULTI_SELECT,
            options = listOf(PropertyOption("b", "Beta", NotionColor.GRAY), PropertyOption("a", "Alpha", NotionColor.GRAY))
        )
        val pDate = DatabaseProperty("dt", "Date", PropertyType.DATE)
        val pDue = DatabaseProperty("due", "Due", PropertyType.DUE_COUNTDOWN, targetDatePropertyId = "dt")
        val schema = DatabaseSchema(properties = listOf(pStatus, pTags, pDate, pDue))

        val r1 = RowModel("r1", "db", "One", props = mapOf("st" to CellValue(optionId = "lo"), "tg" to CellValue(optionIds = listOf("b")), "dt" to CellValue(dateEpochDay = 12)))
        val r2 = RowModel("r2", "db", "Two", props = mapOf("st" to CellValue(optionId = "hi"), "tg" to CellValue(optionIds = listOf("a")), "dt" to CellValue(dateEpochDay = 10)))
        val r3 = RowModel("r3", "db", "Three", props = mapOf("st" to CellValue(optionId = "hi"), "tg" to CellValue(optionIds = listOf("b")), "dt" to CellValue(dateEpochDay = 11)))
        val rows = listOf(r1, r2, r3)

        val byStatusThenTags = PlannerEngine.applySorts(
            rows, schema,
            listOf(DatabaseSortRule("st", ascending = true), DatabaseSortRule("tg", ascending = true)),
            todayEpochDay = 10
        )
        assertEquals(listOf("r2", "r3", "r1"), byStatusThenTags.map { it.id })

        val byDateDesc = PlannerEngine.applySorts(rows, schema, listOf(DatabaseSortRule("dt", ascending = false)), todayEpochDay = 10)
        assertEquals(listOf("r1", "r3", "r2"), byDateDesc.map { it.id })

        val byDueAsc = PlannerEngine.applySorts(rows, schema, listOf(DatabaseSortRule("due", ascending = true)), todayEpochDay = 10)
        assertEquals(listOf("r2", "r3", "r1"), byDueAsc.map { it.id })
    }

    @Test
    fun pageHashIsStableAcrossPageIndexAndAcceptsLegacyIndexedHash() {
        val content = PageContent(strokes = listOf(stroke("s1", 0f, 0f, 10f, 10f)))
        val p0 = PageExportBundle(
            id = "pg-1",
            pageIndex = 0,
            widthPt = 1200f,
            heightPt = 1697f,
            template = "BLANK",
            paperColorHex = "#FFFFFF",
            pdfPageIndex = null,
            content = content,
            updatedAt = 100L
        )
        val p5 = p0.copy(pageIndex = 5, updatedAt = 999L)

        // Pure content-addressed hash ignores pageIndex and updatedAt.
        assertEquals(NotebookFingerprint.pageHash(p0), NotebookFingerprint.pageHash(p5))
        assertEquals(NotebookFingerprint.pageHash(p5), NotebookFingerprint.pageContentHash(p5))

        // Legacy index-sensitive manifest hash still validates via matchesPageHash.
        val legacyHash = NotebookFingerprint.legacyPageHashWithIndex(p5)
        val entry = PageManifestEntry(
            id = "pg-1",
            pageIndex = 5,
            widthPt = 1200f,
            heightPt = 1697f,
            template = "BLANK",
            paperColorHex = "#FFFFFF",
            updatedAt = 0L,
            pageHash = legacyHash
        )
        assertTrue(NotebookFingerprint.matchesPageHash(entry, content, legacyHash))
        assertTrue(NotebookFingerprint.matchesPageHash(entry, content, NotebookFingerprint.pageHash(p5)))
    }

    @Test
    fun driveRetryBackoffRespectsAttemptAndRetryAfterHeader() {
        assertEquals(550L, GoogleDriveApiClient.computeRetryDelayMs(0, null, jitterMs = 50L))
        assertEquals(1_600L, GoogleDriveApiClient.computeRetryDelayMs(1, null, jitterMs = 100L))
        assertEquals(3_700L, GoogleDriveApiClient.computeRetryDelayMs(2, null, jitterMs = 200L))
        assertEquals(4_000L, GoogleDriveApiClient.computeRetryDelayMs(0, "4", jitterMs = 999L))
        assertEquals(15_000L, GoogleDriveApiClient.computeRetryDelayMs(0, "120", jitterMs = 0L))
        assertTrue(GoogleDriveApiClient.isRetryableHttpCode(429))
        assertTrue(GoogleDriveApiClient.isRetryableHttpCode(503))
        assertTrue(!GoogleDriveApiClient.isRetryableHttpCode(401))
        assertTrue(!GoogleDriveApiClient.isRetryableHttpCode(412))
    }
}
