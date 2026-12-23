package com.noteit.app

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PageContentStorageTest {

    @Test
    fun failedReadCannotBeConfusedWithBlankPageAndCanBeRetried() {
        val root = Files.createTempDirectory("noteit-page-retry").toFile()
        try {
            PageContentStorage.init(root)
            assertEquals(PageContent(), PageContentSerializer.decodeOrNull(""))
            assertEquals(PageContent(), PageContentSerializer.decodeOrNull("{}"))
            assertEquals(null, PageContentSerializer.decodeOrNull("{broken"))
            val ref = "@file:retry.json.gz?v=42"
            assertEquals(null, PageContentSerializer.decodeOrNull(ref))
            val file = root.resolve("pages/retry.json.gz")
            file.writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x08))
            assertEquals(null, PageContentSerializer.decodeOrNull(ref))
            file.writeText("{}")
            assertEquals(PageContent(), PageContentSerializer.decodeOrNull(ref))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun keepsSmallJsonInlineAndExternalizesLargeJsonTransparently() {
        val tempDir = Files.createTempDirectory("noteit_page_storage_test").toFile()
        try {
            PageContentStorage.init(tempDir)

            // Small page stays inline
            val smallContent = PageContent(
                strokes = listOf(
                    InkStroke(
                        id = "s-small",
                        toolType = ToolType.FOUNTAIN,
                        colorArgb = 0xFF1E293B,
                        strokeWidth = 4f,
                        points = listOf(StrokePoint(10f, 10f, 0.5f, 100L), StrokePoint(40f, 40f, 0.6f, 120L))
                    )
                )
            )
            val smallJson = PageContentSerializer.encode(smallContent)
            val storedSmall = PageContentStorage.writeIfLarge("page-small", smallJson, versionNonce = 1L)
            assertFalse(PageContentStorage.isExternalRef(storedSmall))
            assertEquals(smallContent, PageContentSerializer.decode(storedSmall))

            // Huge page (>= 180k chars) spills over to GZIP file and decodes identically
            val manyPoints = (0 until 3200).map { i ->
                StrokePoint(
                    x = i * 0.25f,
                    y = (i % 100) * 1.5f,
                    pressure = 0.5f,
                    timestampMs = 1000L + i * 4L
                )
            }
            val largeContent = PageContent(
                strokes = listOf(
                    InkStroke(
                        id = "s-large",
                        toolType = ToolType.BALLPOINT,
                        colorArgb = 0xFF2563EB,
                        strokeWidth = 3f,
                        points = manyPoints
                    )
                )
            )
            val largeJson = PageContentSerializer.encode(largeContent)
            assertTrue("Expected large JSON >= threshold, got ${largeJson.length}", largeJson.length >= PageContentStorage.EXTERNALIZE_THRESHOLD_CHARS)

            val storedLarge = PageContentStorage.writeIfLarge("page-large", largeJson, versionNonce = 42L)
            assertTrue(PageContentStorage.isExternalRef(storedLarge))
            assertEquals(largeContent, PageContentSerializer.decode(storedLarge))

            // Clone and delete behave independently
            val clonedRef = PageContentStorage.cloneExternalIfNeeded(storedLarge, "page-clone")
            assertTrue(PageContentStorage.isExternalRef(clonedRef))
            PageContentStorage.deleteExternalFile(storedLarge)
            assertEquals(PageContent(), PageContentSerializer.decode(storedLarge))
            assertEquals(largeContent, PageContentSerializer.decode(clonedRef))
            PageContentStorage.deleteExternalFile(clonedRef)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
