package com.noteit.app.model

import com.noteit.app.sync.GzipCodec
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Spillover storage for large serialized [PageContent] JSON strings.
 *
 * Android's SQLite `CursorWindow` enforces a hard ~2 MB row limit: if a single page's
 * `contentJson` exceeds that threshold (e.g., after duplicating lots of handwritten strokes),
 * `SELECT * FROM pages` throws `SQLiteBlobTooBigException` and permanently locks the notebook.
 *
 * Pages >= [EXTERNALIZE_THRESHOLD_CHARS] are stored GZIP-compressed under `filesDir/pages/<pageId>.json.gz`,
 * while the Room column holds only a tiny `"@file:<pageId>.json.gz?v=<nonce>"` pointer (which still
 * triggers Room's `Flow` updates when changed).
 */
object PageContentStorage {
    const val FILE_PREFIX = "@file:"
    const val EXTERNALIZE_THRESHOLD_CHARS = 180_000

    @Volatile
    private var pagesDir: File? = null

    fun init(filesDir: File) {
        pagesDir = File(filesDir, "pages").apply { mkdirs() }
    }

    fun isExternalRef(stored: String): Boolean = stored.startsWith(FILE_PREFIX)

    fun fileNameFromRef(stored: String): String =
        stored.removePrefix(FILE_PREFIX).substringBefore("?")

    // Stream large pages directly into the JSON decoder. Avoid simultaneous compressed,
    // expanded and string copies of the page. Missing or truncated files must fail the read.
    internal fun <T> readExternal(ref: String, read: (InputStream) -> T): T {
        val file = File(checkNotNull(pagesDir), fileNameFromRef(ref))
        return file.inputStream().buffered().use { stream ->
            stream.mark(2)
            val gzipped = stream.read() == 0x1f && stream.read() == 0x8b
            stream.reset()
            if (gzipped) GZIPInputStream(stream).use(read) else read(stream)
        }
    }

    fun writeIfLarge(
        pageId: String,
        rawJson: String,
        versionNonce: Long = System.currentTimeMillis()
    ): String {
        val dir = pagesDir ?: return rawJson
        val fileName = "$pageId.json.gz"
        val target = File(dir, fileName)
        if (rawJson.length < EXTERNALIZE_THRESHOLD_CHARS) {
            if (target.exists()) runCatching { target.delete() }
            return rawJson
        }
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            val compressed = GzipCodec.compress(rawJson.toByteArray(Charsets.UTF_8))
            val tmp = File(dir, "$fileName.tmp")
            tmp.writeBytes(compressed)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(compressed)
                tmp.delete()
            }
            "$FILE_PREFIX$fileName?v=$versionNonce"
        }.getOrDefault(rawJson)
    }

    fun cloneExternalIfNeeded(stored: String, newPageId: String): String {
        if (!isExternalRef(stored)) return stored
        val dir = pagesDir ?: return stored
        val src = File(dir, fileNameFromRef(stored))
        if (!src.exists()) return ""
        val dstName = "$newPageId.json.gz"
        val dst = File(dir, dstName)
        return runCatching {
            src.copyTo(dst, overwrite = true)
            "$FILE_PREFIX$dstName?v=${System.currentTimeMillis()}"
        }.getOrDefault("")
    }

    fun deleteExternalFile(stored: String) {
        if (!isExternalRef(stored)) return
        val dir = pagesDir ?: return
        runCatching {
            File(dir, fileNameFromRef(stored)).delete()
        }
    }
}
