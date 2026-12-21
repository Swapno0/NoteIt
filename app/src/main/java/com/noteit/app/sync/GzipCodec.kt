package com.noteit.app.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * GZIP helper for compact Google Drive AppData sync (~85-90% smaller for handwritten stroke JSON).
 * Automatically handles legacy uncompressed JSON payloads when reading.
 */
object GzipCodec {

    fun compress(raw: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(raw.size / 4 + 32)
        GZIPOutputStream(baos).use { gz ->
            gz.write(raw)
        }
        return baos.toByteArray()
    }

    fun isGzipped(bytes: ByteArray): Boolean {
        return bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()
    }

    fun decompressIfGzipped(bytes: ByteArray): ByteArray {
        if (!isGzipped(bytes)) return bytes
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            gz.readBytes()
        }
    }
}
