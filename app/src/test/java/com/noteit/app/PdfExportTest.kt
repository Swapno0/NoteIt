package com.noteit.app

import com.noteit.app.documents.DocumentPdfExporter
import com.noteit.app.documents.TextBlock
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.pdf.PdfExportManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PdfExportTest {

    @Test
    fun suggestedPdfFileNameSanitizesStripsExtAndFallsBack() {
        assertEquals("Biology Notes.pdf", PdfExportManager.suggestedPdfFileName("Biology Notes"))
        assertEquals("note.pdf", PdfExportManager.suggestedPdfFileName("   ", fallback = "note"))
        assertEquals("document.pdf", PdfExportManager.suggestedPdfFileName("", fallback = "document"))
        assertEquals("Report.pdf", PdfExportManager.suggestedPdfFileName("Report.pdf"))
        assertEquals("Report.pdf", PdfExportManager.suggestedPdfFileName("Report.PDF"))
        assertEquals("a_b_c_d_e_f_g_.pdf", PdfExportManager.suggestedPdfFileName("a/b:c*d?e<f>g|"))
        assertEquals("Trimmed.pdf", PdfExportManager.suggestedPdfFileName("  Trimmed...  "))
        assertEquals("note.pdf", PdfExportManager.suggestedPdfFileName(".pdf", fallback = "note"))
        assertEquals("note.pdf", PdfExportManager.suggestedPdfFileName("...", fallback = "note"))
    }

    @Test
    fun prepareBlocksForExportDropsOnlyTrailingBlankAndPreservesCollapsedToggleChildren() {
        val singleBlank = listOf(TextBlock(id = "only"))
        assertEquals(1, DocumentPdfExporter.prepareBlocksForExport(singleBlank).size)

        val blocks = listOf(
            TextBlock(id = "t1", kind = TextBlockKind.TEXT, text = "Intro"),
            TextBlock(id = "blank-mid", kind = TextBlockKind.TEXT, text = ""),
            TextBlock(id = "toggle", kind = TextBlockKind.TOGGLE, text = "Section", collapsed = true),
            TextBlock(id = "hidden", kind = TextBlockKind.TEXT, text = "Secret", depth = 1),
            TextBlock(id = "legacy-table", kind = TextBlockKind.TABLE),
            TextBlock(id = "t2", kind = TextBlockKind.TEXT, text = "Outro"),
            TextBlock(id = "blank-end", kind = TextBlockKind.TEXT, text = "")
        )
        val exported = DocumentPdfExporter.prepareBlocksForExport(blocks)
        assertEquals(listOf("t1", "blank-mid", "toggle", "hidden", "t2"), exported.map { it.id })
    }

    @Test
    fun formatDurationHandlesBoundsAndPadding() {
        assertEquals("0:00", DocumentPdfExporter.formatDuration(0L))
        assertEquals("0:00", DocumentPdfExporter.formatDuration(-5000L))
        assertEquals("0:05", DocumentPdfExporter.formatDuration(5_000L))
        assertEquals("1:05", DocumentPdfExporter.formatDuration(65_000L))
        assertEquals("12:30", DocumentPdfExporter.formatDuration(750_999L))
    }

    @Test
    fun computeImageDrawSizeFitsAndNeverUpscales() {
        val (lw, lh) = DocumentPdfExporter.computeImageDrawSize(1200, 600, 400f, 320f)
        assertEquals(400f, lw, 0.01f)
        assertEquals(200f, lh, 0.01f)

        val (pw, ph) = DocumentPdfExporter.computeImageDrawSize(600, 1200, 400f, 320f)
        assertEquals(160f, pw, 0.01f)
        assertEquals(320f, ph, 0.01f)

        val (sw, sh) = DocumentPdfExporter.computeImageDrawSize(100, 50, 400f, 320f)
        assertEquals(100f, sw, 0.01f)
        assertEquals(50f, sh, 0.01f)

        assertEquals(0f to 0f, DocumentPdfExporter.computeImageDrawSize(0, 100, 400f, 320f))
        assertEquals(0f to 0f, DocumentPdfExporter.computeImageDrawSize(100, -10, 400f, 320f))
    }

    @Test
    fun colorArgbAndTintOverWhiteWorkWithoutAndroidColorStaticMethods() {
        assertNotNull(DocumentPdfExporter.colorArgb("blue"))
        assertNotNull(DocumentPdfExporter.colorArgb("red"))
        assertNull(DocumentPdfExporter.colorArgb("default"))
        assertNull(DocumentPdfExporter.colorArgb("unknown"))
        assertNull(DocumentPdfExporter.colorArgb(null))

        val blue = DocumentPdfExporter.colorArgb("blue")!!
        assertEquals(0xFFFFFFFF.toInt(), DocumentPdfExporter.tintOverWhite(blue, 0f))
        assertEquals(blue, DocumentPdfExporter.tintOverWhite(blue, 1f))
        val lightBlue = DocumentPdfExporter.tintOverWhite(blue, 0.1f)
        assertEquals(0xFF, (lightBlue ushr 24) and 0xFF)
        assertEquals(true, ((lightBlue ushr 16) and 0xFF) > ((blue ushr 16) and 0xFF))
    }
}
