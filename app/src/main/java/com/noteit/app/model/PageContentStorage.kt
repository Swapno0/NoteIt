package com.noteit.app.model

import com.noteit.app.sync.GzipCodec
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Externalized crash-safe storage for serialized [PageContent] payloads.
 *
 * Android's SQLite `CursorWindow` enforces a hard ~2 MB row limit: if a single page's
 * `contentJson` exceeds that threshold, `SELECT * FROM pages` throws `SQLiteBlobTooBigException`.
 *
 * New saves write compact GZIP-compressed `NIB1` binary files (`filesDir/pages/<pageId>.nbin.gz`)
 * atomically (temp file + `fd.sync()` + atomic rename — never deleting the target first).
 * Legacy inline JSON and `.json.gz` references continue to decode transparently.
 */
object PageContentStorage {
    const val FILE_PREFIX = "@file:"
    const val EXTERNALIZE_THRESHOLD_CHARS = 180_000
    internal const val BINARY_GZIP_EXT = ".nbin.gz"
    internal const val JSON_GZIP_EXT = ".json.gz"

    @Volatile
    private var pagesDir: File? = null

    fun init(filesDir: File) {
        pagesDir = File(filesDir, "pages").apply { mkdirs() }
    }

    private fun safePageFileName(pageId: String): String =
        pageId.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    fun isExternalRef(stored: String): Boolean = stored.startsWith(FILE_PREFIX)

    fun isBinaryRef(stored: String): Boolean =
        isExternalRef(stored) && fileNameFromRef(stored).endsWith(BINARY_GZIP_EXT)

    internal fun isSafeFileName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && !name.contains('/') && !name.contains('\\')

    fun fileNameFromRef(stored: String): String =
        stored.removePrefix(FILE_PREFIX).substringBefore("?")

    fun resolveExternalFile(stored: String): File? {
        if (!isExternalRef(stored)) return null
        val dir = pagesDir ?: return null
        val name = fileNameFromRef(stored)
        if (!isSafeFileName(name)) return null
        return File(dir, name)
    }

    fun externalFileExists(stored: String): Boolean =
        resolveExternalFile(stored)?.let { it.isFile && it.length() > 0L } == true

    /**
     * Crash-safe atomic file writer using `fsync` + POSIX atomic rename.
     * Works identically on Android API 26+ and JVM unit tests (no Android SDK stub issues).
     * Never deletes [target] before moving the completed temp file into place.
     */
    internal fun writeAtomically(target: File, write: (OutputStream) -> Unit) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(
            parent ?: File("."),
            "${target.name}.${Thread.currentThread().id}.${System.nanoTime()}.tmp"
        )
        try {
            FileOutputStream(tmp).use { fos ->
                val nonClosing = object : OutputStream() {
                    override fun write(b: Int) = fos.write(b)
                    override fun write(b: ByteArray) = fos.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) = fos.write(b, off, len)
                    override fun flush() = fos.flush()
                    override fun close() = fos.flush()
                }
                write(nonClosing)
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    // Stream large pages directly into the JSON decoder. Avoid simultaneous compressed,
    // expanded and string copies of the page. Missing or truncated files must fail the read.
    internal fun <T> readExternal(ref: String, read: (InputStream) -> T): T {
        val file = resolveExternalFile(ref)
            ?: throw IllegalArgumentException("Unsafe external ref: $ref")
        return file.inputStream().buffered().use { stream ->
            stream.mark(2)
            val gzipped = stream.read() == 0x1f && stream.read() == 0x8b
            stream.reset()
            if (gzipped) GZIPInputStream(stream).use(read) else read(stream)
        }
    }

    /**
     * Reads an externalized page file, auto-detecting GZIP wrapping and `NIB1` binary magic vs JSON.
     * Returns `null` on missing, truncated, or corrupted binary files (never confused with blank).
     */
    internal fun readExternalContent(ref: String, decodeJson: (InputStream) -> PageContent): PageContent? {
        val file = resolveExternalFile(ref) ?: return null
        return PushbackInputStream(BufferedInputStream(file.inputStream()), 4).use { outer ->
            val gzMagic = ByteArray(2)
            val gzRead = readUpTo(outer, gzMagic, 2)
            if (gzRead > 0) outer.unread(gzMagic, 0, gzRead)
            val isGzip = gzRead == 2 && gzMagic[0] == 0x1f.toByte() && gzMagic[1] == 0x8b.toByte()
            val payload: InputStream = if (isGzip) GZIPInputStream(outer) else outer
            payload.use { inner ->
                val pb = PushbackInputStream(inner, 4)
                val head = ByteArray(4)
                val headRead = readUpTo(pb, head, 4)
                if (headRead > 0) pb.unread(head, 0, headRead)
                val isBinary = headRead == 4 &&
                    head[0] == ((PageBinaryCache.BINARY_MAGIC ushr 24) and 0xFF).toByte() &&
                    head[1] == ((PageBinaryCache.BINARY_MAGIC ushr 16) and 0xFF).toByte() &&
                    head[2] == ((PageBinaryCache.BINARY_MAGIC ushr 8) and 0xFF).toByte() &&
                    head[3] == (PageBinaryCache.BINARY_MAGIC and 0xFF).toByte()
                if (isBinary) {
                    PageBinaryCache.readContentFromStream(pb, expectedStamp = null)
                } else {
                    decodeJson(pb)
                }
            }
        }
    }

    private fun readUpTo(stream: InputStream, buf: ByteArray, count: Int): Int {
        var total = 0
        while (total < count) {
            val r = stream.read(buf, total, count - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    // A download must never replace the bytes referenced by a committed Room row.
    fun stage(raw: String): String {
        if (raw.length < EXTERNALIZE_THRESHOLD_CHARS) return raw
        val name = "sync-${java.util.UUID.randomUUID()}$JSON_GZIP_EXT"
        val file = File(checkNotNull(pagesDir), name)
        writeAtomically(file) { out ->
            GZIPOutputStream(BufferedOutputStream(out)).writer(Charsets.UTF_8).use { it.write(raw) }
        }
        return "$FILE_PREFIX$name"
    }

    /**
     * Stages a downloaded or merged [PageContent] as a new immutable `sync-*.nbin.gz` file
     * without touching any currently committed Room row reference.
     */
    fun stageBinary(content: PageContent): String {
        if (content.isEmpty) return ""
        val name = "sync-${java.util.UUID.randomUUID()}$BINARY_GZIP_EXT"
        val file = File(checkNotNull(pagesDir), name)
        writeAtomically(file) { out ->
            GZIPOutputStream(BufferedOutputStream(out)).use { gz ->
                PageBinaryCache.writeContentToStream(gz, content)
                gz.finish()
            }
        }
        return "$FILE_PREFIX$name"
    }

    /**
     * Atomically copies an already-verified `.nbin.gz` file into `filesDir/pages/sync-<uuid>.nbin.gz`.
     */
    fun stageVerifiedBinaryFile(sourceFile: File): String {
        val name = "sync-${java.util.UUID.randomUUID()}$BINARY_GZIP_EXT"
        val file = File(checkNotNull(pagesDir), name)
        writeAtomically(file) { out ->
            sourceFile.inputStream().buffered().use { it.copyTo(out) }
        }
        return "$FILE_PREFIX$name"
    }

    // Only collect files created by stage()/stageBinary(). Normal page files have a different lifecycle.
    internal suspend fun collectStagedFiles(liveRefs: suspend () -> List<String>) {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        val candidates = pagesDir?.listFiles { file ->
            file.name.startsWith("sync-") &&
                (file.name.endsWith(JSON_GZIP_EXT) || file.name.endsWith(BINARY_GZIP_EXT)) &&
                file.lastModified() < cutoff
        } ?: return
        if (candidates.isEmpty()) return
        val live = liveRefs().mapTo(hashSetOf(), ::fileNameFromRef)
        candidates.filterNot { it.name in live }.forEach { it.delete() }
    }

    internal suspend fun collectOrphanedPageFiles(
        liveRefs: suspend () -> List<String>,
        maxAgeMs: Long = 24 * 60 * 60 * 1000L
    ): Int {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        val candidates = pagesDir?.listFiles { file ->
            file.isFile &&
                (file.name.endsWith(JSON_GZIP_EXT) || file.name.endsWith(BINARY_GZIP_EXT)) &&
                file.lastModified() < cutoff
        } ?: return 0
        if (candidates.isEmpty()) return 0
        val live = runCatching { liveRefs() }.getOrElse { return 0 }
            .mapTo(hashSetOf(), ::fileNameFromRef)
        var deleted = 0
        for (file in candidates) {
            if (file.name !in live && file.delete()) deleted++
        }
        return deleted
    }

    /**
     * Writes canonical page content directly as a crash-safe GZIP-compressed `NIB1` binary file.
     * Deletes any superseded legacy `.json.gz` only after the new binary file is atomically in place.
     */
    fun writeBinary(
        pageId: String,
        content: PageContent,
        versionNonce: Long = System.currentTimeMillis()
    ): String {
        val dir = pagesDir ?: return PageContentSerializer.encode(content)
        val safe = safePageFileName(pageId)
        val binName = "$safe$BINARY_GZIP_EXT"
        val binTarget = File(dir, binName)
        val legacyJson = File(dir, "$safe$JSON_GZIP_EXT")
        if (content.isEmpty) {
            if (binTarget.exists()) runCatching { binTarget.delete() }
            if (legacyJson.exists()) runCatching { legacyJson.delete() }
            return ""
        }
        if (!dir.exists()) dir.mkdirs()
        writeAtomically(binTarget) { out ->
            GZIPOutputStream(BufferedOutputStream(out)).use { gz ->
                PageBinaryCache.writeContentToStream(gz, content)
                gz.finish()
            }
        }
        if (legacyJson.exists()) {
            runCatching { legacyJson.delete() }
        }
        return "$FILE_PREFIX$binName?v=$versionNonce"
    }

    /**
     * Writes canonical page content to a fresh immutable versioned GZIP-compressed `NIB1` file.
     * Never deletes any existing file before the caller commits the new Room pointer.
     */
    fun writeBinaryVersioned(
        pageId: String,
        content: PageContent,
        versionNonce: Long = System.currentTimeMillis()
    ): String {
        if (content.isEmpty) return ""
        val dir = pagesDir ?: return PageContentSerializer.encode(content)
        val safe = safePageFileName(pageId)
        val shortId = java.util.UUID.randomUUID().toString().take(8)
        val binName = "${safe}_${versionNonce}_$shortId$BINARY_GZIP_EXT"
        val binTarget = File(dir, binName)
        if (!dir.exists()) dir.mkdirs()
        writeAtomically(binTarget) { out ->
            GZIPOutputStream(BufferedOutputStream(out)).use { gz ->
                PageBinaryCache.writeContentToStream(gz, content)
                gz.finish()
            }
        }
        return "$FILE_PREFIX$binName?v=$versionNonce"
    }

    /**
     * Writes an oversized raw JSON payload to a fresh immutable versioned `.json.gz` file
     * without deleting any previously committed file before the DB CAS update succeeds.
     */
    fun writeIfLargeVersioned(
        pageId: String,
        rawJson: String,
        versionNonce: Long = System.currentTimeMillis()
    ): String {
        val dir = pagesDir ?: return rawJson
        if (rawJson.length < EXTERNALIZE_THRESHOLD_CHARS) return rawJson
        val fileName = "${safePageFileName(pageId)}_ext_${versionNonce}$JSON_GZIP_EXT"
        val target = File(dir, fileName)
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            val compressed = GzipCodec.compress(rawJson.toByteArray(Charsets.UTF_8))
            writeAtomically(target) { out ->
                out.write(compressed)
            }
            "$FILE_PREFIX$fileName?v=$versionNonce"
        }.getOrDefault(rawJson)
    }

    fun writeIfLarge(
        pageId: String,
        rawJson: String,
        versionNonce: Long = System.currentTimeMillis()
    ): String {
        val dir = pagesDir ?: return rawJson
        val fileName = "$pageId$JSON_GZIP_EXT"
        val target = File(dir, fileName)
        if (rawJson.length < EXTERNALIZE_THRESHOLD_CHARS) {
            if (target.exists()) runCatching { target.delete() }
            return rawJson
        }
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            val compressed = GzipCodec.compress(rawJson.toByteArray(Charsets.UTF_8))
            writeAtomically(target) { out ->
                out.write(compressed)
            }
            "$FILE_PREFIX$fileName?v=$versionNonce"
        }.getOrDefault(rawJson)
    }

    fun cloneExternalIfNeeded(stored: String, newPageId: String): String {
        if (!isExternalRef(stored)) return stored
        val dir = pagesDir ?: return stored
        val srcName = fileNameFromRef(stored)
        val src = File(dir, srcName)
        if (!src.exists()) return ""
        val ext = if (srcName.endsWith(BINARY_GZIP_EXT)) BINARY_GZIP_EXT else JSON_GZIP_EXT
        val dstName = "${safePageFileName(newPageId)}$ext"
        val dst = File(dir, dstName)
        return runCatching {
            writeAtomically(dst) { out ->
                src.inputStream().buffered().use { it.copyTo(out) }
            }
            "$FILE_PREFIX$dstName?v=${System.currentTimeMillis()}"
        }.getOrDefault("")
    }

    fun deleteExternalFile(stored: String) {
        val file = resolveExternalFile(stored) ?: return
        runCatching { file.delete() }
    }
}
