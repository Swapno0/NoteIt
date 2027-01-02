package com.noteit.app

import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.ThemeMode
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.ui.databases.parseDatabaseNumberInput
import com.noteit.app.ui.editor.computeContentFingerprint
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceAndSafetyTest {

    @Test
    fun contentFingerprint_isDeterministicAndDistinguishesEdits() {
        val sampleA = """{"strokes":[{"id":"s1","points":[{"x":1.0,"y":2.0}]}]}"""
        val sampleB = """{"strokes":[{"id":"s1","points":[{"x":1.0,"y":2.5}]}]}"""

        val fpA1 = computeContentFingerprint(sampleA)
        val fpA2 = computeContentFingerprint(sampleA)
        val fpB = computeContentFingerprint(sampleB)

        assertEquals(fpA1, fpA2)
        assertNotEquals(fpA1, fpB)
        assertEquals("0:", computeContentFingerprint(""))
        assertTrue(fpA1.startsWith("${sampleA.length}:"))
        assertTrue(fpA1.length < 80)
    }

    @Test
    fun pdfPageCacheBudget_scalesWithinSafeBounds() {
        val lowRam = PdfPageCache.computeRecommendedCacheBytes(128)
        val midRam = PdfPageCache.computeRecommendedCacheBytes(384)
        val highRam = PdfPageCache.computeRecommendedCacheBytes(1024)

        assertEquals(48 * 1024 * 1024, lowRam)
        assertEquals(64 * 1024 * 1024, midRam)
        assertEquals(112 * 1024 * 1024, highRam)
    }

    @Test
    fun imageCacheBudget_scalesWithinSafeBounds() {
        val lowRamKb = StrokeCanvasRenderer.computeRecommendedImageCacheKb(128)
        val midRamKb = StrokeCanvasRenderer.computeRecommendedImageCacheKb(384)
        val highRamKb = StrokeCanvasRenderer.computeRecommendedImageCacheKb(1024)

        assertEquals(24 * 1024, lowRamKb)
        assertTrue(midRamKb in (24 * 1024)..(64 * 1024))
        assertEquals(64 * 1024, highRamKb)
    }

    @Test
    fun numberNormalization_handlesCommasSpacesAndBlanks() {
        assertEquals(12.5, parseDatabaseNumberInput("12,5")!!, 0.0001)
        assertEquals(42.0, parseDatabaseNumberInput("  42  ")!!, 0.0001)
        assertEquals(-3.25, parseDatabaseNumberInput("-3.25")!!, 0.0001)
        assertNull(parseDatabaseNumberInput(""))
        assertNull(parseDatabaseNumberInput("   "))
        assertNull(parseDatabaseNumberInput("12.3.4"))
        assertNull(parseDatabaseNumberInput("NaN"))
        assertNull(parseDatabaseNumberInput("Infinity"))
        assertNull(parseDatabaseNumberInput("-Infinity"))
    }

    @Test
    fun effectivePdfFileName_supportsMixedMultiPdfAndLegacyPages() {
        val normalPage = PageEntity(id = "p1", notebookId = "nb", pageIndex = 0, pdfFileName = null, pdfPageIndex = null)
        val legacyPdfPage = PageEntity(id = "p2", notebookId = "nb", pageIndex = 1, pdfFileName = null, pdfPageIndex = 0)
        val insertedPdfPage = PageEntity(id = "p3", notebookId = "nb", pageIndex = 2, pdfFileName = "nb_pdf_extra.pdf", pdfPageIndex = 3)

        assertNull(normalPage.effectivePdfFileName("nb.pdf"))
        assertEquals("nb.pdf", legacyPdfPage.effectivePdfFileName("nb.pdf"))
        assertEquals("nb_pdf_extra.pdf", insertedPdfPage.effectivePdfFileName("nb.pdf"))
        assertEquals("nb_pdf_extra.pdf", insertedPdfPage.effectivePdfFileName(null))
    }

    @Test
    fun themeMode_replacesInkwellWithObsidian() {
        val names = ThemeMode.entries.map { it.name }
        assertTrue("NARUTO" in names)
        assertTrue("OBSIDIAN" in names)
        assertFalse("INKWELL" in names)
        assertFalse("SYSTEM" in names)
        assertEquals("Naruto", ThemeMode.NARUTO.displayName)
        assertEquals("Obsidian", ThemeMode.OBSIDIAN.displayName)
        assertEquals(6, ThemeMode.entries.size)
    }

    @Test
    fun pageExportBundle_isBackwardCompatibleWithoutPdfFileName() {
        val legacyJson = """
            {"id":"p1","pageIndex":0,"widthPt":1200.0,"heightPt":1600.0,"template":"BLANK","paperColorHex":"#FFFFFF","pdfPageIndex":0,"content":{},"updatedAt":123}
        """.trimIndent()
        val decodedLegacy = PageContentSerializer.json.decodeFromString<PageExportBundle>(legacyJson)
        assertNull(decodedLegacy.pdfFileName)

        val multiPdfBundle = PageExportBundle(
            id = "p2",
            pageIndex = 1,
            widthPt = 1200f,
            heightPt = 1600f,
            template = "BLANK",
            paperColorHex = "#FFFFFF",
            pdfPageIndex = 2,
            pdfFileName = "nb_pdf_2.pdf",
            content = PageContent(),
            updatedAt = 456L
        )
        val encoded = PageContentSerializer.json.encodeToString(multiPdfBundle)
        val decodedMulti = PageContentSerializer.json.decodeFromString<PageExportBundle>(encoded)
        assertEquals("nb_pdf_2.pdf", decodedMulti.pdfFileName)
        assertEquals(2, decodedMulti.pdfPageIndex)
    }
}
