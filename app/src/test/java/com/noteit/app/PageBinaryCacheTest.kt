package com.noteit.app

import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkStroke
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class PageBinaryCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `round trips strokes points and non-stroke elements losslessly`() {
        val dir = tempFolder.newFolder("page_bin")
        PageBinaryCache.initForTest(dir)

        val content = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "s-1",
                    toolType = ToolType.FOUNTAIN,
                    colorArgb = 0xFF00FFAA,
                    strokeWidth = 3.25f,
                    opacity = 0.85f,
                    pressureSensitivity = 0.68f,
                    smoothing = 0.42f,
                    points = listOf(
                        StrokePoint(12.5f, 34.25f, 0.45f, 1700000001000L, 0.3f, 1.2f),
                        StrokePoint(18.75f, 40.5f, 0.62f, 1700000001008L, 0.31f, 1.22f)
                    ),
                    inkInputBatchBase64 = "AQID",
                    inkMeshBase64 = null
                ),
                InkStroke(
                    id = "s-2",
                    toolType = ToolType.HIGHLIGHTER,
                    colorArgb = 0xFFFDE047,
                    strokeWidth = 18f,
                    opacity = 0.4f,
                    pressureSensitivity = 0f,
                    smoothing = 0.2f,
                    points = listOf(
                        StrokePoint(100f, 200f, 0.5f, 1700000002000L, 0f, 0f)
                    )
                )
            ),
            shapes = listOf(
                CanvasShape(
                    id = "sh-1",
                    shapeType = ShapeType.ARROW,
                    startX = 10f,
                    startY = 20f,
                    endX = 100f,
                    endY = 200f,
                    strokeColorArgb = 0xFF2563EB,
                    fillColorArgb = null,
                    strokeWidth = 4f,
                    opacity = 1f,
                    dashed = true
                )
            ),
            textBoxes = listOf(
                CanvasTextBox(
                    id = "tb-1",
                    x = 50f,
                    y = 60f,
                    width = 300f,
                    text = "Hello binary cache",
                    colorArgb = 0xFFFFFFFF,
                    fontSizeSp = 24f
                )
            ),
            images = listOf(
                CanvasImage(
                    id = "img-1",
                    fileName = "photo.png",
                    x = 10f,
                    y = 10f,
                    width = 200f,
                    height = 150f
                )
            ),
            blocks = listOf(
                CanvasBlock(
                    id = "blk-1",
                    blockType = BlockType.CALLOUT,
                    x = 80f,
                    y = 120f,
                    width = 400f,
                    height = 140f,
                    title = "Note",
                    body = "Fast load",
                    color = NotionColor.BLUE
                )
            )
        )

        val ref = "@file:page-1.json.gz?v=123456"
        PageBinaryCache.write("page-1", ref, content)

        val loaded = PageBinaryCache.readIfFresh("page-1", ref)
        assertNotNull(loaded)
        assertEquals(content, loaded)
    }

    @Test
    fun `returns null when content reference version changes`() {
        val dir = tempFolder.newFolder("page_bin_stale")
        PageBinaryCache.initForTest(dir)

        val content = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "s-1",
                    toolType = ToolType.BALLPOINT,
                    colorArgb = 0xFFFFFFFF,
                    strokeWidth = 3f,
                    points = listOf(StrokePoint(1f, 2f, 0.5f, 100L))
                )
            )
        )

        PageBinaryCache.write("page-2", "@file:page-2.json.gz?v=100", content)
        assertNull(PageBinaryCache.readIfFresh("page-2", "@file:page-2.json.gz?v=101"))
    }

    @Test
    fun `returns null safely on corrupted or truncated binary file`() {
        val dir = tempFolder.newFolder("page_bin_corrupt")
        PageBinaryCache.initForTest(dir)

        val badFile = File(dir, "page-3.nbin")
        badFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05))

        assertNull(PageBinaryCache.readIfFresh("page-3", "@file:page-3.json.gz?v=1"))
    }

    @Test
    fun `stream codec round trips over gzip and rejects truncated stream`() {
        val content = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "s-gz",
                    toolType = ToolType.FOUNTAIN,
                    colorArgb = 0xFF112233,
                    strokeWidth = 2.5f,
                    points = listOf(
                        StrokePoint(5f, 6f, 0.4f, 1000L, 0.2f, 0.8f),
                        StrokePoint(15f, 26f, 0.7f, 1016L, 0.25f, 0.9f)
                    )
                )
            ),
            blocks = listOf(
                CanvasBlock(
                    id = "blk-gz",
                    blockType = BlockType.CALLOUT,
                    x = 10f,
                    y = 20f,
                    width = 300f,
                    height = 100f,
                    title = "Stream",
                    body = "Compressed binary",
                    color = NotionColor.BLUE
                )
            )
        )

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            PageBinaryCache.writeContentToStream(gz, content)
            gz.finish()
        }
        val bytes = baos.toByteArray()

        val decoded = GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            PageBinaryCache.readContentFromStream(gz, expectedStamp = null)
        }
        assertEquals(content, decoded)

        val truncated = bytes.copyOf(bytes.size / 2)
        val decodedBad = runCatching {
            GZIPInputStream(ByteArrayInputStream(truncated)).use { gz ->
                PageBinaryCache.readContentFromStream(gz, expectedStamp = null)
            }
        }.getOrNull()
        assertNull(decodedBad)
    }

    @Test
    fun toolTypeBinaryIdsAreUniqueAndRoundTripEveryTool() {
        val ids = ToolType.entries.map { it.binaryId }
        assertEquals("Every ToolType must have a unique binaryId", ToolType.entries.size, ids.toSet().size)
        for (tool in ToolType.entries) {
            assertEquals(tool, ToolType.fromBinaryId(tool.binaryId))
        }
        assertEquals(ToolType.FOUNTAIN, ToolType.fromBinaryId(999))
    }
}
