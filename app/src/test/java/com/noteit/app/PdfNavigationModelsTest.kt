package com.noteit.app

import android.graphics.RectF
import com.noteit.app.data.local.PageEntity
import com.noteit.app.pdf.PdfNavigationHelper
import com.noteit.app.pdf.PdfOutlineEntry
import com.noteit.app.pdf.PdfPageLinkTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfNavigationModelsTest {

    private fun rect(l: Float, t: Float, r: Float, b: Float) = RectF().apply {
        left = l
        top = t
        right = r
        bottom = b
    }

    private fun page(
        id: String,
        index: Int,
        pdfFileName: String? = null,
        pdfPageIndex: Int? = null
    ) = PageEntity(
        id = id,
        notebookId = "nb-1",
        pageIndex = index,
        template = "BLANK",
        paperColorHex = "#FFFFFF",
        widthPt = 1200f,
        heightPt = 1600f,
        pdfPageIndex = pdfPageIndex,
        pdfFileName = pdfFileName,
        contentJson = "{}",
        updatedAt = 0L
    )

    private val sampleOutline = listOf(
        PdfOutlineEntry(
            id = "ch1",
            title = "Chapter 1: Kinematics",
            pdfFileName = "book.pdf",
            pdfPageIndex = 0,
            notebookPageIndex = 0,
            depth = 0,
            children = listOf(
                PdfOutlineEntry(
                    id = "s1_1",
                    title = "Velocity and Speed",
                    pdfFileName = "book.pdf",
                    pdfPageIndex = 2,
                    notebookPageIndex = 3,
                    depth = 1
                ),
                PdfOutlineEntry(
                    id = "s1_2",
                    title = "Acceleration",
                    pdfFileName = "book.pdf",
                    pdfPageIndex = 5,
                    notebookPageIndex = 6,
                    depth = 1
                )
            )
        ),
        PdfOutlineEntry(
            id = "ch2",
            title = "Chapter 2: Thermodynamics",
            pdfFileName = "book.pdf",
            pdfPageIndex = 10,
            notebookPageIndex = 11,
            depth = 0,
            children = listOf(
                PdfOutlineEntry(
                    id = "s2_1",
                    title = "Entropy Basics",
                    pdfFileName = "book.pdf",
                    pdfPageIndex = 12,
                    notebookPageIndex = 13,
                    depth = 1
                )
            )
        )
    )

    @Test
    fun flattenOutlineRespectsExpandCollapseState() {
        val collapsed = PdfNavigationHelper.flattenOutline(sampleOutline, emptySet())
        assertEquals(listOf("ch1", "ch2"), collapsed.map { it.entry.id })
        assertTrue(collapsed.all { it.hasChildren && !it.isExpanded })

        val expanded = PdfNavigationHelper.flattenOutline(sampleOutline, setOf("ch1"))
        assertEquals(listOf("ch1", "s1_1", "s1_2", "ch2"), expanded.map { it.entry.id })
    }

    @Test
    fun flattenOutlineFilterKeepsMatchingChildAndAncestorChain() {
        val filtered = PdfNavigationHelper.flattenOutline(sampleOutline, emptySet(), filterQuery = "entropy")
        assertEquals(listOf("ch2", "s2_1"), filtered.map { it.entry.id })
        assertTrue(filtered.first().isExpanded)

        val chapterMatch = PdfNavigationHelper.flattenOutline(sampleOutline, emptySet(), filterQuery = "THERMO")
        assertEquals(listOf("ch2"), chapterMatch.map { it.entry.id })
    }

    @Test
    fun findActiveOutlineIdReturnsDeepestMatchingChapter() {
        assertEquals("ch1", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 0))
        assertEquals("ch1", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 2))
        assertEquals("s1_1", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 3))
        assertEquals("s1_1", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 5))
        assertEquals("s1_2", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 10))
        assertEquals("ch2", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 11))
        assertEquals("s2_1", PdfNavigationHelper.findActiveOutlineId(sampleOutline, 25))
    }

    @Test
    fun mapPdfPageToNotebookIndexHandlesMixedReorderedAndDeletedPages() {
        val pages = listOf(
            page("p0", 0, pdfFileName = null, pdfPageIndex = 0), // fallback -> main.pdf
            page("p1", 1, pdfFileName = null, pdfPageIndex = null), // inserted blank note page
            page("p2", 2, pdfFileName = "extra.pdf", pdfPageIndex = 0), // second inserted PDF
            page("p3", 3, pdfFileName = null, pdfPageIndex = 2) // pdf page 1 was deleted
        )
        assertEquals(0, PdfNavigationHelper.mapPdfPageToNotebookIndex(pages, "main.pdf", "main.pdf", 0))
        assertNull(PdfNavigationHelper.mapPdfPageToNotebookIndex(pages, "main.pdf", "main.pdf", 1))
        assertEquals(3, PdfNavigationHelper.mapPdfPageToNotebookIndex(pages, "main.pdf", "main.pdf", 2))
        assertEquals(2, PdfNavigationHelper.mapPdfPageToNotebookIndex(pages, "main.pdf", "extra.pdf", 0))
    }

    @Test
    fun normalizeExternalUriAllowsSafeSchemesAndStripsNulls() {
        assertEquals("https://example.com/a", PdfNavigationHelper.normalizeExternalUri("https://example.com/a\u0000\u0000 "))
        assertEquals("http://example.com", PdfNavigationHelper.normalizeExternalUri("  http://example.com  "))
        assertEquals("mailto:prof@univ.edu", PdfNavigationHelper.normalizeExternalUri("mailto:prof@univ.edu"))
        assertEquals("https://www.arxiv.org", PdfNavigationHelper.normalizeExternalUri("www.arxiv.org"))

        assertNull(PdfNavigationHelper.normalizeExternalUri("javascript:alert(1)"))
        assertNull(PdfNavigationHelper.normalizeExternalUri("file:///etc/passwd"))
        assertNull(PdfNavigationHelper.normalizeExternalUri("content://com.noteit.app/secret"))
        assertNull(PdfNavigationHelper.normalizeExternalUri("   \u0000"))
        assertNull(PdfNavigationHelper.normalizeExternalUri(null))
    }

    @Test
    fun hitTestPdfLinkPrefersExactSmallestAndSupportsTouchPadding() {
        val outer = PdfPageLinkTarget(rect(0.10f, 0.10f, 0.50f, 0.30f), destPdfPageIndex = 5, uri = null)
        val inner = PdfPageLinkTarget(rect(0.20f, 0.15f, 0.30f, 0.22f), destPdfPageIndex = 12, uri = null)
        val tinyFootnote = PdfPageLinkTarget(rect(0.70f, 0.40f, 0.72f, 0.42f), destPdfPageIndex = null, uri = "https://example.com")

        val links = listOf(outer, inner, tinyFootnote)
        assertEquals(inner, PdfNavigationHelper.hitTestPdfLink(links, 0.25f, 0.18f))
        assertEquals(outer, PdfNavigationHelper.hitTestPdfLink(links, 0.45f, 0.25f))
        // Slightly outside tinyFootnote within default 0.008 pad
        assertEquals(tinyFootnote, PdfNavigationHelper.hitTestPdfLink(links, 0.725f, 0.41f))
        // Far away from all links
        assertNull(PdfNavigationHelper.hitTestPdfLink(links, 0.90f, 0.90f))
    }
}
