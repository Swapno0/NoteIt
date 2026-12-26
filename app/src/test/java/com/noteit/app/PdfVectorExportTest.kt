package com.noteit.app

import com.noteit.app.pdf.PdfOverlayTransform
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.util.Matrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class PdfVectorExportTest {

    @Test
    fun vectorImportAndOverlayPreservesOriginalContentAndAttachesFormXObject() {
        val markerText1 = "Chapter 1 Quantum Mechanics"
        val markerText2 = "Page Two Vector Text"

        // Build a 2-page source PDF with uncompressed vector text streams (no AssetManager needed on JVM)
        val sourceBytes = ByteArrayOutputStream().use { out ->
            PDDocument().use { src ->
                val p1 = PDPage(PDRectangle.LETTER)
                src.addPage(p1)
                // Directly replace content stream with raw PDF vector operators including marker text
                val s1 = src.document.createCOSStream()
                s1.createOutputStream().use { it.write("q 0 0 1 rg 72 700 100 20 re f Q\n% $markerText1\n".toByteArray(StandardCharsets.ISO_8859_1)) }
                p1.cosObject.setItem(com.tom_roush.pdfbox.cos.COSName.CONTENTS, s1)

                val p2 = PDPage(PDRectangle.LETTER).apply { rotation = 90 }
                src.addPage(p2)
                val s2 = src.document.createCOSStream()
                s2.createOutputStream().use { it.write("q 1 0 0 rg 50 50 40 40 re f Q\n% $markerText2\n".toByteArray(StandardCharsets.ISO_8859_1)) }
                p2.cosObject.setItem(com.tom_roush.pdfbox.cos.COSName.CONTENTS, s2)

                src.save(out)
            }
            out.toByteArray()
        }

        // Build a 1-page vector overlay drawing a stroke path
        val overlayBytes = ByteArrayOutputStream().use { out ->
            PDDocument().use { ov ->
                val p = PDPage(PDRectangle(800f, 600f))
                ov.addPage(p)
                PDPageContentStream(ov, p, PDPageContentStream.AppendMode.OVERWRITE, false).use { cs ->
                    cs.setStrokingColor(0, 0, 255)
                    cs.setLineWidth(3f)
                    cs.moveTo(10f, 10f)
                    cs.lineTo(200f, 150f)
                    cs.stroke()
                }
                ov.save(out)
            }
            out.toByteArray()
        }

        val exportedBytes = ByteArrayOutputStream().use { out ->
            val srcDoc = PDDocument.load(ByteArrayInputStream(sourceBytes))
            val ovDoc = PDDocument.load(ByteArrayInputStream(overlayBytes))
            val outDoc = PDDocument()
            try {
                val layerUtility = LayerUtility(outDoc)
                val imported1 = outDoc.importPage(srcDoc.getPage(0))
                val imported2 = outDoc.importPage(srcDoc.getPage(1))
                assertEquals(90, imported2.rotation)

                val form = layerUtility.importPageAsForm(ovDoc, 0)
                val crop = imported2.cropBox ?: imported2.mediaBox
                val m = PdfOverlayTransform.computeOverlayMatrix(
                    crop.lowerLeftX, crop.lowerLeftY, crop.upperRightX, crop.upperRightY, imported2.rotation
                )
                PDPageContentStream(outDoc, imported2, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.saveGraphicsState()
                    cs.transform(Matrix(m.a, m.b, m.c, m.d, m.e, m.f))
                    cs.drawForm(form)
                    cs.restoreGraphicsState()
                }

                // Touch imported1 so compiler keeps reference clean
                assertTrue(imported1.mediaBox.width > 0f)
                outDoc.save(out)
            } finally {
                outDoc.close()
                ovDoc.close()
                srcDoc.close()
            }
            out.toByteArray()
        }

        PDDocument.load(ByteArrayInputStream(exportedBytes)).use { reloaded ->
            assertEquals(2, reloaded.numberOfPages)

            val p1Content = readAllPageStreamText(reloaded.getPage(0))
            assertTrue("Expected marker text on page 1, got: $p1Content", p1Content.contains(markerText1))

            val p2 = reloaded.getPage(1)
            assertEquals(90, p2.rotation)
            val p2Content = readAllPageStreamText(p2)
            assertTrue("Expected marker text on page 2, got: $p2Content", p2Content.contains(markerText2))

            val xObjects = p2.resources?.xObjectNames?.toList().orEmpty()
            assertTrue("Expected Form XObject overlay attached to rotated page 2", xObjects.isNotEmpty())
        }
    }

    private fun readAllPageStreamText(page: PDPage): String {
        val sb = StringBuilder()
        val iter = page.contentStreams
        while (iter.hasNext()) {
            iter.next().createInputStream().use { input ->
                sb.append(String(input.readBytes(), StandardCharsets.ISO_8859_1))
            }
        }
        return sb.toString()
    }
}
