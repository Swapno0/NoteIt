package com.noteit.app

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.noteit.app.data.local.PageEntity
import com.noteit.app.pdf.PdfTextService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Uses a generated text PDF: no external documents, permissions, accounts or user data. */
@RunWith(AndroidJUnit4::class)
class PdfTextServiceDeviceTest {
    @Test fun boundedSearchAndLongPressUseSamePageCoordinates() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("pdf-text-test", ".pdf", context.cacheDir)
        try {
            val pdf = PdfDocument()
            try {
                repeat(55) { index ->
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(600, 800, index + 1).create())
                    page.canvas.drawText("Hello searchable world", 60f, 100f, Paint().apply { textSize = 24f })
                    pdf.finishPage(page)
                }
                file.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
            }
            val service = PdfTextService(context) { file }
            val pages = List(55) { PageEntity("p$it", "test", it, pdfFileName = file.name, pdfPageIndex = it, widthPt = 600f, heightPt = 800f) }
            val first = service.search(pages, null, "searchable", PdfTextService.Cursor())
            assertEquals(40, first.matches.size)
            assertEquals(40, first.next!!.page)
            val second = service.search(pages, null, "searchable", first.next!!)
            assertEquals(15, second.matches.size)
            assertNull(second.next)
            val bounds = first.matches.first().rects.first()
            assertTrue(bounds.left in 0f..1f && bounds.top in 0f..1f)
            val selected = service.select(pages[0], null, bounds.centerX(), bounds.centerY())
            assertNotNull(selected)
            assertTrue(selected!!.text.contains("searchable"))

            // Verify single-page drag selection session & extension across words.
            val started = service.startSelection(pages[0], null, bounds.centerX(), bounds.centerY())
            assertNotNull(started)
            assertTrue(started!!.text.contains("searchable"))
            val dragged = service.updateSelectionRange(
                pageEntity = pages[0],
                fallback = null,
                fixedStart = started.start,
                fixedEnd = started.end,
                mode = PdfTextService.DragSelectionMode.LONG_PRESS_DRAG,
                normX = 0.6f,
                normY = bounds.centerY()
            )
            assertNotNull(dragged)
            assertTrue(dragged!!.end >= started.end)
            assertTrue(dragged.text.length >= started.text.length)
            service.closeSelectionSession()
        } finally { file.delete() }
    }
}
