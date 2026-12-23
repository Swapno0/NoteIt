package com.noteit.app

import com.noteit.app.data.local.PageEntity
import com.noteit.app.ink.AlignmentOptions
import com.noteit.app.ink.HandwritingAlignment
import com.noteit.app.ink.PaperRuling
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.*
import com.noteit.app.ui.editor.AlignmentRequest
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class HandwritingAlignmentTest {
    private val off = AlignmentOptions(straighten = false, alignLetters = false)

    private fun stroke(id: String, x: Float, base: Float, h: Float = 20f) = InkStroke(
        id, ToolType.FOUNTAIN, 0xff123456, 4f, .78f,
        points = listOf(
            StrokePoint(x, base - h, .4f, 123L, .5f, .6f),
            StrokePoint(x + 5f, base - h / 2, .8f, 135L, .4f, .8f),
            StrokePoint(x, base, .3f, 170L, .3f, 1f)
        ),
        inkInputBatchBase64 = "old inputs", inkMeshBase64 = "old mesh"
    )

    private fun line(y: Float, tilt: Float = 0f, name: String = "a") =
        List(6) { stroke("$name$it", 40f + it * 20, y + it * tilt) }

    private fun align(
        page: PageContent, options: AlignmentOptions = AlignmentOptions(),
        ruling: PaperRuling? = null, ids: Set<String>? = null
    ) = HandwritingAlignment.plan(page, ids, 1200f, 1697f, ruling, options).apply(page)

    private val InkStroke.base get() = points.last().y

    @Test fun straightensParallelRowsInBothDirectionsAndPreservesInputProperties() {
        for (tilt in listOf(-3f, 3f)) {
            val page = PageContent(strokes = line(120f, tilt) + line(155f, tilt, "b"))
            val updated = align(page)
            assertNotSame(page, updated)
            for (row in updated.strokes.chunked(6)) {
                assertTrue(row.maxOf { it.base } - row.minOf { it.base } < .01f)
            }
            page.strokes.zip(updated.strokes).forEach { (before, after) ->
                assertEquals(before.copy(points = after.points, inkInputBatchBase64 = null, inkMeshBase64 = null), after)
                before.points.zip(after.points).forEach { (p, q) -> assertEquals(p.copy(x = q.x, y = q.y), q) }
                assertEquals(20f, hypot(after.points.last().x - after.points.first().x, after.base - after.points.first().y), .001f)
            }
            assertEquals(updated, PageContentSerializer.decodeOrNull(PageContentSerializer.encode(updated)))
        }
    }

    @Test fun selectionExcludesOtherInkHighlighterAndNonInkContent() {
        val selected = line(120f, 2f)
        val excluded = line(200f, -2f, "b") + stroke("marker", 50f, 120f).copy(toolType = ToolType.HIGHLIGHTER)
        val page = PageContent(strokes = selected + excluded,
            shapes = listOf(CanvasShape("s", ShapeType.LINE, 0f, 0f, 80f, 80f, 0xff123456, strokeWidth = 3f)))
        val result = align(page, ids = selected.map { it.id }.toSet() + "marker")
        assertNotSame(selected.first(), result.strokes.first())
        excluded.forEachIndexed { i, ink -> assertSame(ink, result.strokes[i + selected.size]) }
        assertSame(page.shapes, result.shapes)
        assertSame(page, align(page, ids = emptySet()))
    }

    @Test fun alignsLetterAndItsDotTogetherWithoutStraighteningTheLine() {
        val row = line(120f, 2f).toMutableList()
        row[2] = stroke("a2", 80f, 128f)
        val dot = stroke("dot", 80f, 101f, 2f)
        val page = PageContent(strokes = row + dot)
        val corrected = align(page, off.copy(alignLetters = true))
        assertEquals(124f, corrected.strokes[2].base, .01f)
        assertEquals(97f, corrected.strokes.last().base, .01f)
        assertEquals(130f, corrected.strokes[5].base, .01f)
    }

    @Test fun adjustsOnlyGapsBetweenWords() {
        val xs = listOf(30f, 40f, 60f, 70f, 110f, 120f)
        val page = PageContent(strokes = xs.mapIndexed { i, x -> stroke("x$i", x, 100f) })
        val result = align(page, off.copy(wordSpacing = true))
        assertEquals(listOf(30f, 40f, 70f, 80f, 110f, 120f), result.strokes.map { it.points.first().x })
    }

    @Test fun evenlySpacesLinesAndKeepsParagraphEndpoints() {
        val page = PageContent(strokes = line(100f) + line(130f, name = "b") + line(190f, name = "c"))
        val result = align(page, off.copy(lineSpacing = true))
        assertEquals(listOf(100f, 145f, 190f), result.strokes.chunked(6).map { it.first().base })
    }

    @Test fun paperRulesMatchTemplatesAndAreDisabledOnPdfs() {
        val page = PageContent(strokes = line(104f))
        val snap = off.copy(snap = true)
        assertEquals(110f, align(page, snap, PaperRuling.RULED).strokes.first().base, .01f)
        assertEquals(96f, align(page, snap, PaperRuling.GRID).strokes.first().base, .01f)
        assertEquals(107f, align(page, snap.copy(strength = .5f), PaperRuling.RULED).strokes.first().base, .01f)
        assertNull(PaperRuling.forPage("RULED", true))
        assertNull(PaperRuling.forPage("BLANK", false))
        assertEquals(PaperRuling.GRID, PaperRuling.forPage("GRID", false))
        assertSame(page, align(page, snap))
    }

    @Test fun skipsAmbiguousAndOutOfPageChanges() {
        val page = PageContent(strokes = line(120f, 2f))
        assertSame(page, align(page, off))
        assertSame(page, align(page, AlignmentOptions(strength = 0f)))
        val isolated = PageContent(strokes = listOf(stroke("drawing", 30f, 90f)))
        assertSame(isolated, align(isolated))
        val edge = PageContent(strokes = line(1680f, 0f))
        assertSame(edge, align(edge, off.copy(snap = true), PaperRuling.RULED))
        val longLine = stroke("rule", 12f, 130f).copy(points = listOf(StrokePoint(12f, 130f), StrokePoint(600f, 130f)))
        val withRule = page.copy(strokes = page.strokes + longLine)
        assertSame(longLine, align(withRule).strokes.last())
    }

    @Test fun skipsEntireLineIfStraighteningWouldClipOneLetter() {
        val edge = PageContent(strokes = line(120f, -3f).map { ink ->
            ink.copy(points = ink.points.map { it.copy(x = it.x + 1055f) })
        })
        assertSame(edge, align(edge))
    }

    @Test fun halfStrengthReducesTiltAndUndoRestoresExactSource() {
        val page = PageContent(strokes = line(120f, 2f))
        val changed = align(page, AlignmentOptions(strength = .5f))
        assertEquals(5f, abs(changed.strokes.last().base - changed.strokes.first().base), .05f)
        val undo = UndoRedoManager(40)
        undo.record(page)
        assertSame(page, undo.undo(changed))
        assertFalse(undo.canUndo)
        assertSame(changed, undo.redo(page))
    }

    @Test fun staleRequestAndLowMemoryAreRejected() {
        val page = PageContent(strokes = line(120f, 2f))
        val entity = PageEntity("page1", "book", 0)
        val request = AlignmentRequest(entity, page, 9L, null)
        assertTrue(request.matches(entity, page, 9L))
        assertFalse(request.matches(entity.copy(id = "page2"), page, 9L))
        assertFalse(request.matches(entity, page, 10L))
        assertFalse(request.matches(entity, page.copy(), 9L))
        assertFalse(request.matches(entity.copy(template = "GRID"), page, 9L))
        assertFalse(HandwritingAlignment.fitsBudget(page, null, 1024L))
        assertTrue(HandwritingAlignment.fitsBudget(page, null, 128L * 1024 * 1024))
    }
}
