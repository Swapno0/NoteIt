package com.noteit.app

import com.noteit.app.data.local.PageEntity
import com.noteit.app.ink.AlignmentOptions
import com.noteit.app.ink.HandwritingAlignment
import com.noteit.app.ink.PaperRuling
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.*
import com.noteit.app.ui.editor.AlignmentRequest
import com.noteit.app.ui.editor.AlignmentPicker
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
        ruling: PaperRuling? = null, ids: Set<String> = page.strokes.map { it.id }.toSet()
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
            updated.strokes.zip(page.strokes).forEach { (after, before) ->
                val dy = after.base - before.base
                before.points.zip(after.points).forEach { (p, q) ->
                    assertEquals(p.x, q.x, 0f)
                    assertEquals(dy, q.y - p.y, .0001f)
                }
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

    @Test fun looseLetterAndLateDotMoveWithTheWordWithoutChangingVerticalAlignment() {
        val xs = listOf(30f, 40f, 70f, 80f, 100f, 110f, 150f, 160f)
        val row = xs.mapIndexed { i, x -> stroke("x$i", x, 100f + x / 10) }
        val page = PageContent(strokes = row + stroke("dot", 100f, 84f, 2f))
        for (fineTune in listOf(false, true)) {
            val vertical = AlignmentOptions(alignLetters = fineTune)
            val before = align(page, vertical)
            val after = align(page, vertical.copy(wordSpacing = true))
            before.strokes.zip(after.strokes).forEachIndexed { i, (a, b) ->
                val dx = if (i in 2..5 || a.id == "dot") 5f else 0f
                assertEquals(a.points.map { it.copy(x = it.x + dx) }, b.points)
            }
        }
    }

    @Test fun quickPenLiftKeepsAmbiguousLettersTogether() {
        val xs = listOf(30f, 40f, 67f, 77f, 100f, 110f, 144f, 154f)
        val times = listOf(100L, 300L, 500L, 700L, 800L, 1000L, 1200L, 1400L)
        val page = PageContent(strokes = xs.mapIndexed { i, x ->
            val body = stroke("x$i", x, 100f)
            body.copy(points = body.points.map { it.copy(timestampMs = it.timestampMs + times[i]) })
        })
        val after = align(page, off.copy(wordSpacing = true))
        assertEquals(listOf(30f, 40f, 70.5f, 80.5f, 103.5f, 113.5f, 144f, 154f),
            after.strokes.map { it.points.first().x })
    }

    @Test fun previewCanJoinAndRestoreAnAmbiguousGapAcrossStrengthChanges() {
        val xs = listOf(30f, 40f, 67f, 77f, 100f, 110f, 144f, 154f)
        val page = PageContent(strokes = xs.mapIndexed { i, x -> stroke("x$i", x, 100f) })
        val ids = page.strokes.map { it.id }.toSet()
        fun plan(options: AlignmentOptions) = HandwritingAlignment.plan(page, ids, 1200f, 1697f, null, options)
        val spacing = off.copy(wordSpacing = true)
        val original = plan(spacing)
        val divider = original.wordGaps.single { it.rightId == "x4" }
        assertFalse(divider.joined)
        assertEquals(divider, original.nearestGap(95f, 90f, 5f))
        assertNull(original.nearestGap(95f, 130f, 5f))
        val joined = spacing.toggleGap(divider).copy(strength = .5f)
        val updated = plan(joined)
        val dot = updated.wordGaps.single { it.joined }
        assertEquals(92.75f, dot.x, .001f)
        for (i in 2..5) assertEquals(1.75f, updated.transforms.getValue("x$i").tx, .001f)
        assertEquals(original, plan(joined.toggleGap(dot).copy(strength = 1f)))
    }

    @Test fun spacingSkipsAmbiguousLooseLettersAndSpacesAcrossColumns() {
        for (xs in listOf(
            listOf(30f, 53f, 78f, 101f, 125f),
            listOf(30f, 40f, 70f, 80f, 160f, 170f, 210f, 220f)
        )) {
            val page = PageContent(strokes = xs.mapIndexed { i, x -> stroke("x$i", x, 100f) })
            val plan = HandwritingAlignment.plan(page, page.strokes.map { it.id }.toSet(),
                1200f, 1697f, null, off.copy(wordSpacing = true))
            assertEquals(1, plan.lines)
            assertTrue(plan.wordGaps.isEmpty())
            assertSame(page, plan.apply(page))
        }
    }

    @Test fun spacesSingleStrokeCursiveWordsUsingVisibleEdges() {
        val row = listOf(30f, 78f, 138f).mapIndexed { i, x ->
            stroke("word$i", x, 100f).copy(strokeWidth = if (i == 0) 8f else 4f, points = listOf(
                StrokePoint(x, 80f), StrokePoint(x + 10, 100f), StrokePoint(x + 30, 90f)
            ))
        }
        val after = align(PageContent(strokes = row), off.copy(wordSpacing = true))
        // Visible gaps of 12 and 26 become 19, with the two outer words anchored.
        assertEquals(listOf(30f, 85f, 138f), after.strokes.map { it.points.first().x })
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
        val edge = PageContent(strokes = line(28f, 3f).toMutableList().apply {
            this[5] = stroke("a5", 140f, 43f, 40f)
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

    @Test fun toolbarArmsLassoAndCannotFallBackToTheWholePage() {
        val page = PageContent(strokes = line(100f, 2f))
        val entity = PageEntity("page1", "book", 0)
        val picker = AlignmentPicker()
        picker.start(entity, page, 1L, emptySet())
        assertTrue(picker.selecting)
        assertNull(picker.request)
        picker.finish(entity, page, 1L, emptySet())
        assertTrue(picker.missed)
        assertNull(picker.request)
        val ids = setOf("a0", "a1", "a2")
        picker.finish(entity, page, 1L, ids)
        assertFalse(picker.selecting)
        assertEquals(ids, picker.request!!.ids)
        picker.cancel()
        assertNull(picker.request)
        picker.start(entity, page, 1L, ids)
        assertEquals(ids, picker.request!!.ids)
        picker.reselect()
        assertTrue(picker.selecting)
        assertNull(picker.request)
        picker.cancel()
        picker.start(entity, page, 1L, setOf("unknown"))
        assertTrue(picker.selecting)
        assertNull(picker.request)
    }

    @Test fun dedicatedLassoIgnoresGrazedInkAndUnselectedRows() {
        val page = PageContent(strokes = line(100f, 2f) + line(128f, 2f, "b") +
            stroke("marker", 50f, 100f).copy(toolType = ToolType.HIGHLIGHTER))
        val polygon = listOf(30f to 70f, 102f to 70f, 102f to 112f, 30f to 112f)
        val ids = HandwritingAlignment.enclosedIds(page, polygon)
        assertEquals(setOf("a0", "a1", "a2"), ids)
        val moved = align(page, ids = ids)
        assertNotSame(page, moved)
        page.strokes.forEachIndexed { i, ink ->
            if (ink.id !in ids) assertSame(ink, moved.strokes[i])
        }
        assertTrue(HandwritingAlignment.enclosedIds(page, polygon.take(2)).isEmpty())
    }

    @Test fun preservesWholeWordsAndLateAccentsByDefault() {
        val xs = listOf(30f, 40f, 50f, 80f, 90f, 100f, 135f, 145f, 155f)
        val bodies = xs.mapIndexed { i, x -> stroke("body$i", x, 100f + x / 8) }
        val page = PageContent(strokes = bodies + stroke("dot", 40f, 78f, 2f) + stroke("overlap", 33f, 104f))
        val moved = align(page)
        val shifts = page.strokes.zip(moved.strokes).map { (a, b) -> b.base - a.base }
        assertTrue(shifts.first() > 5f)
        assertTrue(shifts[8] < -5f)
        for (i in listOf(0, 3, 6)) {
            for (j in i..i+2) assertEquals(shifts[i], shifts[j], .001f)
        }
        assertEquals(shifts.first(), shifts[9], .001f)
        assertEquals(shifts.first(), shifts[10], .001f)
        assertEquals(page.strokes.flatMap { it.points }.map { it.x }, moved.strokes.flatMap { it.points }.map { it.x })
    }

    @Test fun skipsARowThatWouldMoveIntoUnselectedInk() {
        val selected = line(100f, 3f)
        val page = PageContent(strokes = selected + stroke("other", 40f, 124f))
        assertSame(page, align(page, ids = selected.map { it.id }.toSet()))
    }

    @Test fun longParallelRowsCanMoveThroughEachOthersOldPositions() {
        val strokes = (0..2).flatMap { row ->
            List(32) { i -> stroke("$row-$i", 50f + i * 20f, 100f + row * 32f + i * 2f) }
        }
        val aligned = align(PageContent(strokes = strokes))
        aligned.strokes.chunked(32).forEachIndexed { i, row ->
            for (s in row) assertEquals(131f + i * 32f, s.base, .001f)
        }
    }

    @Test fun keepsAHorizontalHeadlineAttachedToAllItsLetters() {
        val xs = listOf(30f, 40f, 50f, 90f, 100f, 110f)
        val row = xs.mapIndexed { i, x -> stroke("letter$i", x, 100f + x / 10f) }
        val bar = stroke("bar", 30f, 83f).copy(points = listOf(StrokePoint(30f, 83f), StrokePoint(55f, 85f)))
        val page = PageContent(strokes = row + bar)
        val moved = align(page, AlignmentOptions(alignLetters = true))
        val shift = moved.strokes.last().base - bar.base
        assertTrue(shift > 1f)
        for (i in 0..2) assertEquals(shift, moved.strokes[i].base - row[i].base, .001f)
    }

    @Test fun twoJoinedUpWordsRemainIntactAndInOrder() {
        val words = listOf(40f, 115f).mapIndexed { i, x ->
            val y = 120f + i * 8f
            stroke("cursive$i", x, y).copy(points = listOf(
                StrokePoint(x, y-20f), StrokePoint(x+12, y), StrokePoint(x+30, y-16f), StrokePoint(x+55, y)
            ))
        }
        val moved = align(PageContent(strokes = words))
        assertEquals(moved.strokes.first().base, moved.strokes.last().base, .001f)
        for ((a, b) in words.zip(moved.strokes)) {
            assertEquals(a.id, b.id)
            for ((p,q) in a.points.zip(b.points)) assertEquals(p.copy(y = p.y + (b.base - a.base)), q)
        }
    }

    @Test fun tallCapitalAndItsSeparateStemMoveAsOneWithTheWord() {
        // Different height strokes can have the same baseline but very different centers.
        val capital = stroke("loop", 50f, 110f, 38f)
        val stem = stroke("stem", 51f, 108f, 24f)
        val first = listOf(capital, stem, stroke("u", 61f, 110f, 14f), stroke("t", 73f, 111f, 22f))
        val rest = List(9) { stroke("body$it", 110f + it * 22, 114f + it, 14f) }
        val page = PageContent(strokes = first + rest)
        val result = align(page)
        val dy = result.strokes.first().base - capital.base
        assertTrue(dy > 2f)
        first.forEachIndexed { i, original ->
            assertEquals(dy, result.strokes[i].base - original.base, .001f)
        }
    }

    @Test fun smallUnevenWordBeforeWideSpaceDoesNotSplitARow() {
        val row = listOf(stroke("a", 50f, 100f, 16f), stroke("b", 66f, 100f, 14f),
            stroke("c", 84f, 96f, 13f), stroke("tail", 94f, 128f, 40f)) +
            List(9) { stroke("body$it", 127f + it * 14, 104f + it * .8f, 15f) }
        val page = PageContent(strokes = row)
        val plan = HandwritingAlignment.plan(page, row.map { it.id }.toSet(), 1200f, 1697f, null, AlignmentOptions())
        assertEquals(1, plan.lines)
        assertNotNull(plan.transforms["c"])
        assertEquals(plan.transforms["c"], plan.transforms["tail"])
        assertTrue(plan.transforms.getValue("a").ty > 0f)
    }

    @Test fun terminalPeriodFollowsLastWordButDistantSpeckStaysPut() {
        val row = line(100f, 2f)
        val period = stroke("period", 177f, 112f, 1f)
        val speck = stroke("speck", 300f, 111f, 1f)
        val page = PageContent(strokes = row + period + speck)
        val result = align(page)
        val lastShift = result.strokes[5].base - row.last().base
        assertEquals(-5f, lastShift, .001f)
        assertEquals(lastShift, result.strokes[6].base - period.base, .001f)
        assertSame(speck, result.strokes[7])
    }

    @Test fun staleRequestAndLowMemoryAreRejected() {
        val page = PageContent(strokes = line(120f, 2f))
        val entity = PageEntity("page1", "book", 0)
        val ids = page.strokes.map { it.id }.toSet()
        val request = AlignmentRequest(entity, page, 9L, ids)
        assertTrue(request.matches(entity, page, 9L))
        assertFalse(request.matches(entity.copy(id = "page2"), page, 9L))
        assertFalse(request.matches(entity, page, 10L))
        assertFalse(request.matches(entity, page.copy(), 9L))
        assertFalse(request.matches(entity.copy(template = "GRID"), page, 9L))
        assertFalse(HandwritingAlignment.fitsBudget(page, ids, 1024L))
        assertTrue(HandwritingAlignment.fitsBudget(page, ids, 128L * 1024 * 1024))
    }
}
