package com.noteit.app

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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

    @Test
    fun writeBinaryRoundTripsCleansLegacyJsonAndHandlesEmpty() {
        val tempDir = Files.createTempDirectory("noteit_binary_storage_test").toFile()
        try {
            PageContentStorage.init(tempDir)
            val legacyFile = File(tempDir, "pages/p-bin.json.gz").apply {
                parentFile?.mkdirs()
                writeText("{}")
            }
            val content = PageContent(
                strokes = listOf(
                    InkStroke(
                        id = "s-1",
                        toolType = ToolType.FOUNTAIN,
                        colorArgb = 0xFF0F172A,
                        strokeWidth = 3.5f,
                        points = listOf(
                            StrokePoint(10f, 20f, 0.5f, 1000L, 0.1f, 0.2f),
                            StrokePoint(50f, 60f, 0.8f, 1010L, 0.3f, 0.4f)
                        )
                    )
                )
            )
            val ref = PageContentStorage.writeBinary("p-bin", content, versionNonce = 77L)
            assertTrue(PageContentStorage.isBinaryRef(ref))
            assertTrue(ref.endsWith(".nbin.gz?v=77"))
            assertFalse("Legacy .json.gz should be removed after atomic swap", legacyFile.exists())
            assertEquals(content, PageContentSerializer.decodeOrNull(ref))
            assertEquals(content, PageContentSerializer.decodeFast("p-bin", ref))

            val cloned = PageContentStorage.cloneExternalIfNeeded(ref, "p-bin-copy")
            assertTrue(PageContentStorage.isBinaryRef(cloned))
            assertEquals(content, PageContentSerializer.decodeOrNull(cloned))

            // Corrupt binary file must return null (never blank page)
            File(tempDir, "pages/p-bin.nbin.gz").writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x08))
            assertNull(PageContentSerializer.decodeOrNull(ref))

            // Empty write clears files and returns ""
            assertEquals("", PageContentStorage.writeBinary("p-bin-copy", PageContent(), versionNonce = 78L))
            assertFalse(File(tempDir, "pages/p-bin-copy.nbin.gz").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun writeAtomicallyPreservesPreviousFileAndLeavesNoTmpOnFailure() {
        val tempDir = Files.createTempDirectory("noteit_atomic_write_test").toFile()
        try {
            val target = File(tempDir, "page.nbin.gz")
            PageContentStorage.writeAtomically(target) { it.write("original-good-data".toByteArray()) }
            val result = runCatching {
                PageContentStorage.writeAtomically(target) { out ->
                    out.write("partial".toByteArray())
                    throw IllegalStateException("simulated crash")
                }
            }
            assertTrue(result.isFailure)
            assertEquals("original-good-data", target.readText())
            val leftovers = tempDir.listFiles { f -> f.name.endsWith(".tmp") }.orEmpty()
            assertEquals(0, leftovers.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun stageBinaryAndCollectStagedFilesHandleNbinGzSafely() = runBlocking {
        val tempDir = Files.createTempDirectory("noteit_stage_binary_test").toFile()
        try {
            PageContentStorage.init(tempDir)
            val content = PageContent(
                strokes = listOf(
                    InkStroke(
                        id = "s-stage",
                        toolType = ToolType.BALLPOINT,
                        colorArgb = 0xFF1D4ED8,
                        strokeWidth = 2f,
                        points = listOf(StrokePoint(1f, 2f, 0.5f, 10L))
                    )
                )
            )
            val liveRef = PageContentStorage.stageBinary(content)
            val staleRef = PageContentStorage.stageBinary(content)
            assertTrue(PageContentStorage.isBinaryRef(liveRef))
            assertTrue(liveRef.startsWith("@file:sync-"))
            assertEquals(content, PageContentSerializer.decodeOrNull(liveRef))

            val pagesDir = File(tempDir, "pages")
            val oldTime = System.currentTimeMillis() - 48L * 60L * 60L * 1000L
            val liveFile = File(pagesDir, PageContentStorage.fileNameFromRef(liveRef))
            val staleFile = File(pagesDir, PageContentStorage.fileNameFromRef(staleRef))
            liveFile.setLastModified(oldTime)
            staleFile.setLastModified(oldTime)

            PageContentStorage.collectStagedFiles { listOf(liveRef) }
            assertTrue("Live staged binary must be preserved", liveFile.exists())
            assertFalse("Unreferenced old staged binary must be collected", staleFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun writeBinaryVersionedPreservesPreviousFileAndRejectsPathTraversal() {
        val tempDir = Files.createTempDirectory("noteit_versioned_storage_test").toFile()
        try {
            PageContentStorage.init(tempDir)
            val content = PageContent(
                strokes = listOf(
                    InkStroke(
                        id = "s-v1",
                        toolType = ToolType.FOUNTAIN,
                        colorArgb = 0xFF000000,
                        strokeWidth = 3f,
                        points = listOf(StrokePoint(5f, 5f, 0.5f, 1L))
                    )
                )
            )
            val ref1 = PageContentStorage.writeBinaryVersioned("p-ver", content, versionNonce = 100L)
            val file1 = PageContentStorage.resolveExternalFile(ref1)!!
            assertTrue(file1.exists())

            val ref2 = PageContentStorage.writeBinaryVersioned("p-ver", content, versionNonce = 200L)
            val file2 = PageContentStorage.resolveExternalFile(ref2)!!
            assertTrue(file2.exists())
            assertTrue("Versioned write must keep prior file intact until DB commit", file1.exists())
            assertEquals("", PageContentStorage.writeBinaryVersioned("p-ver", PageContent(), versionNonce = 300L))
            assertTrue("Empty versioned write must not delete existing file before DB commit", file2.exists())

            assertNull(PageContentStorage.resolveExternalFile("@file:.."))
            assertNull(PageContentStorage.resolveExternalFile("@file:."))
            assertNull(PageContentStorage.resolveExternalFile("@file:../secret.nbin.gz"))
            assertNull(PageContentStorage.resolveExternalFile("@file:sub/page.nbin.gz"))
            assertNull(PageContentStorage.resolveExternalFile("@file:sub\\page.nbin.gz"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
