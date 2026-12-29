package com.noteit.app

import com.noteit.app.pdf.BatchExportDestination
import com.noteit.app.pdf.BatchExportNaming
import org.junit.Assert.assertEquals
import org.junit.Test

class BatchFileExporterTest {

    @Test
    fun uniqueFileNameDeduplicatesExtensionsAndCaseInsensitively() {
        val used = mutableSetOf<String>()
        assertEquals("Notes.pdf", BatchExportNaming.uniqueFileName("Notes.pdf", used))
        assertEquals("Notes (2).pdf", BatchExportNaming.uniqueFileName("Notes.pdf", used))
        assertEquals("notes (3).pdf", BatchExportNaming.uniqueFileName("notes.pdf", used))
        assertEquals("Notes (4).pdf", BatchExportNaming.uniqueFileName("Notes.pdf", used))
    }

    @Test
    fun uniqueFileNameHandlesPreExistingSuffixAndMarkdown() {
        val used = mutableSetOf<String>()
        assertEquals("Plan.md", BatchExportNaming.uniqueFileName("Plan.md", used))
        assertEquals("Plan (2).md", BatchExportNaming.uniqueFileName("Plan (2).md", used))
        assertEquals("Plan (3).md", BatchExportNaming.uniqueFileName("Plan.md", used))
    }

    @Test
    fun uniqueFileNameHandlesExtensionlessNamesAndLeadingDot() {
        val used = mutableSetOf<String>()
        assertEquals("README", BatchExportNaming.uniqueFileName("README", used))
        assertEquals("README (2)", BatchExportNaming.uniqueFileName("README", used))
        assertEquals(".hidden", BatchExportNaming.uniqueFileName(".hidden", used))
        assertEquals(".hidden (2)", BatchExportNaming.uniqueFileName(".hidden", used))
    }

    @Test
    fun formatSummaryCoversPdfAndMarkdownOutcomes() {
        assertEquals(
            "Saved 1 PDF to Downloads/NoteIt",
            BatchExportNaming.formatSummary(1, 1, "PDF", BatchExportDestination.DOWNLOADS, cancelled = false)
        )
        assertEquals(
            "Saved 3 PDFs to Downloads/NoteIt",
            BatchExportNaming.formatSummary(3, 3, "PDF", BatchExportDestination.DOWNLOADS, cancelled = false)
        )
        assertEquals(
            "Saved 2 PDFs",
            BatchExportNaming.formatSummary(2, 2, "PDF", BatchExportDestination.FOLDER, cancelled = false)
        )
        assertEquals(
            "Saved 1 Markdown file to Downloads/NoteIt",
            BatchExportNaming.formatSummary(1, 1, "Markdown", BatchExportDestination.DOWNLOADS, cancelled = false)
        )
        assertEquals(
            "Saved 2 of 3 Markdown files (1 failed)",
            BatchExportNaming.formatSummary(2, 3, "Markdown", BatchExportDestination.FOLDER, cancelled = false)
        )
        assertEquals(
            "Saved 2 of 3 PDFs to Downloads/NoteIt (1 failed)",
            BatchExportNaming.formatSummary(2, 3, "PDF", BatchExportDestination.DOWNLOADS, cancelled = false)
        )
        assertEquals(
            "Could not download PDFs",
            BatchExportNaming.formatSummary(0, 2, "PDF", BatchExportDestination.DOWNLOADS, cancelled = false)
        )
        assertEquals(
            "Could not download Markdown files",
            BatchExportNaming.formatSummary(0, 2, "Markdown", BatchExportDestination.FOLDER, cancelled = false)
        )
        assertEquals(
            "Export cancelled",
            BatchExportNaming.formatSummary(0, 3, "PDF", BatchExportDestination.DOWNLOADS, cancelled = true)
        )
        assertEquals(
            "Export cancelled (2 of 5 saved)",
            BatchExportNaming.formatSummary(2, 5, "Markdown", BatchExportDestination.DOWNLOADS, cancelled = true)
        )
    }
}
