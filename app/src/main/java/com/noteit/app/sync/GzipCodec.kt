package com.noteit.app.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Wraps an [InputStream] and fails with [IOException] if more than [maxBytes] are read.
 */
class BoundedInputStream(
    private val delegate: InputStream,
    private val maxBytes: Long
) : InputStream() {
    private var bytesRead: Long = 0L

    override fun read(): Int {
        val value = delegate.read()
        if (value != -1) {
            bytesRead++
            if (bytesRead > maxBytes) {
                throw IOException("Decompressed payload exceeds safe limit ($maxBytes bytes)")
            }
        }
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val count = delegate.read(b, off, len)
        if (count > 0) {
            bytesRead += count
            if (bytesRead > maxBytes) {
                throw IOException("Decompressed payload exceeds safe limit ($maxBytes bytes)")
            }
        }
        return count
    }

    override fun close() {
        delegate.close()
    }
}

/**
 * GZIP helper for compact Google Drive AppData sync (~85-90% smaller for handwritten stroke JSON).
 * Automatically handles legacy uncompressed JSON payloads when reading.
 */
object GzipCodec {
    const val DEFAULT_MAX_DECOMPRESSED_BYTES = 32 * 1024 * 1024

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

    fun decompressIfGzipped(
        bytes: ByteArray,
        maxBytes: Int = DEFAULT_MAX_DECOMPRESSED_BYTES
    ): ByteArray {
        if (!isGzipped(bytes)) return bytes
        val baos = ByteArrayOutputStream(minOf(bytes.size * 4, maxBytes.coerceAtLeast(1024)))
        GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = gz.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes.toLong()) {
                    throw IOException("Decompressed payload exceeds safe limit ($maxBytes bytes)")
                }
                baos.write(buffer, 0, read)
            }
        }
        return baos.toByteArray()
    }
}
