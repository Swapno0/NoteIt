package com.noteit.app

import com.noteit.app.model.InkStroke
import com.noteit.app.model.NativePointSlabBuilder
import com.noteit.app.model.PackedStrokePoints
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.sync.NotebookFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class CompactStrokePointsTest {

    private fun samplePoints(count: Int, xOffset: Float = 0f): List<StrokePoint> =
        List(count) { i ->
            StrokePoint(
                x = xOffset + i * 2.5f,
                y = i * 1.25f + (i % 7),
                pressure = ((i % 10) + 1) / 10f,
                timestampMs = 1_700_000_000_000L + i * 8L,
                tilt = 0.25f,
                orientation = 1.1f
            )
        }

    @Test
    fun packedPointsMatchListRoundTripBoundsAndRawCopy() {
        val original = samplePoints(120, xOffset = 10f)
        val packed = PackedStrokePoints.fromList(original)

        assertEquals(original.size, packed.size)
        assertEquals(original, packed)
        assertTrue(packed.hasBounds())
        assertEquals(original.minOf { it.x }, packed.boundsLeft, 0.0001f)
        assertEquals(original.maxOf { it.x }, packed.boundsRight, 0.0001f)
        assertEquals(original.minOf { it.y }, packed.boundsTop, 0.0001f)
        assertEquals(original.maxOf { it.y }, packed.boundsBottom, 0.0001f)

        for (i in original.indices) {
            assertEquals(original[i].x, packed.getX(i), 0.0001f)
            assertEquals(original[i].y, packed.getY(i), 0.0001f)
            assertEquals(original[i].pressure, packed.getPressure(i), 0.0001f)
            assertEquals(original[i].timestampMs, packed.getTimestampMs(i))
            assertEquals(original[i].tilt, packed.getTilt(i), 0.0001f)
            assertEquals(original[i].orientation, packed.getOrientation(i), 0.0001f)
        }

        val raw = ByteArray(packed.size * PackedStrokePoints.POINT_BYTES)
        assertTrue(packed.copyRawNib1Bytes(raw, 0))
        val tooSmall = ByteArray(raw.size - 1)
        assertFalse(packed.copyRawNib1Bytes(tooSmall, 0))

        val slabbed = NativePointSlabBuilder(chunkBytes = 1024).allocateAndWrap(raw, packed.size)
        assertEquals(original, slabbed)
    }

    @Test
    fun packedPointsAreThreadSafeUnderConcurrentReads() {
        val original = samplePoints(500)
        val packed = PackedStrokePoints.fromList(original)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 8).map {
                Callable {
                    val buf = ByteArray(packed.size * PackedStrokePoints.POINT_BYTES)
                    for (round in 0 until 20) {
                        for (i in packed.indices) {
                            if (packed.getX(i) != original[i].x ||
                                packed.getTimestampMs(i) != original[i].timestampMs
                            ) {
                                return@Callable false
                            }
                        }
                        if (!packed.copyRawNib1Bytes(buf, 0)) return@Callable false
                    }
                    true
                }
            }
            val results = pool.invokeAll(tasks).map { it.get() }
            assertTrue(results.all { it })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun pageBinaryCacheDecodesPackedPointsWithExactJsonHashParity() {
        val originalContent = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "s1",
                    toolType = ToolType.FOUNTAIN,
                    colorArgb = 0xFF1E293B,
                    strokeWidth = 4.5f,
                    points = samplePoints(64, xOffset = 5f)
                ),
                InkStroke(
                    id = "s2",
                    toolType = ToolType.HIGHLIGHTER,
                    colorArgb = 0xFFFDE047,
                    strokeWidth = 24f,
                    opacity = 0.4f,
                    points = samplePoints(30, xOffset = 100f)
                )
            )
        )

        val baos = ByteArrayOutputStream()
        PageBinaryCache.writeContentToStream(baos, originalContent, stamp = "v1")
        val decoded = PageBinaryCache.readContentFromStream(ByteArrayInputStream(baos.toByteArray()), expectedStamp = "v1")
        assertNotNull(decoded)
        assertTrue(decoded!!.strokes.all { it.points is PackedStrokePoints })
        assertEquals(originalContent, decoded)

        // Re-encode from PackedStrokePoints fast path and verify byte/semantic parity
        val baos2 = ByteArrayOutputStream()
        PageBinaryCache.writeContentToStream(baos2, decoded, stamp = "v1")
        assertEquals(baos.toByteArray().toList(), baos2.toByteArray().toList())

        // Verify SHA-256 pageHash matches JSON-decoded PageContent identically
        val jsonRoundTrip = PageContentSerializer.decodeOrNull(PageContentSerializer.encode(originalContent))!!
        val packedBundle = PageExportBundle(
            id = "p1", pageIndex = 0, widthPt = 1200f, heightPt = 1697f,
            template = "RULED", paperColorHex = "#FFFFFF", pdfPageIndex = null,
            content = decoded, updatedAt = 0L
        )
        val jsonBundle = packedBundle.copy(content = jsonRoundTrip)
        assertEquals(
            NotebookFingerprint.pageHash(jsonBundle),
            NotebookFingerprint.pageHash(packedBundle)
        )
    }
}
