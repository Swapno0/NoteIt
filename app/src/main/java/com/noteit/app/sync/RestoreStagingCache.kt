package com.noteit.app.sync

import com.noteit.app.model.PageContentStorage
import java.io.File

/**
 * Persistent, content-addressed staging directory under `filesDir/restore_staging`
 * so interrupted notebook restores survive app restarts, cache eviction, and `sync_tmp` cleanups.
 */
internal class RestoreStagingCache(filesDir: File) {
    private val rootDir: File = File(filesDir, "restore_staging")

    companion object {
        const val DEFAULT_MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L

        private fun safeSegment(raw: String): String {
            val cleaned = raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "_" else cleaned
        }

        private fun baseAssetName(fileName: String): String = when {
            fileName.endsWith(".part.meta") -> fileName.removeSuffix(".part.meta")
            fileName.endsWith(".part") -> fileName.removeSuffix(".part")
            else -> fileName
        }

        fun pruneStalePartialDownloads(
            dir: File,
            maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
            nowMs: Long = System.currentTimeMillis()
        ): Int {
            if (!dir.isDirectory) return 0
            var deleted = 0
            dir.listFiles()?.forEach { file ->
                if (file.isFile &&
                    (file.name.endsWith(".part") || file.name.endsWith(".part.meta")) &&
                    nowMs - file.lastModified() > maxAgeMs
                ) {
                    if (file.delete()) deleted++
                }
            }
            return deleted
        }
    }

    fun notebookDir(notebookId: String): File = File(rootDir, safeSegment(notebookId))

    fun pageFile(notebookId: String, pageBlobName: String): File {
        require(PageContentStorage.isSafeFileName(pageBlobName)) { "Unsafe page blob name" }
        val pagesDir = File(notebookDir(notebookId), "pages").apply { mkdirs() }
        return File(pagesDir, pageBlobName)
    }

    fun imageFile(notebookId: String, imageName: String): File {
        require(PageContentStorage.isSafeFileName(imageName)) { "Unsafe image name" }
        val imagesDir = File(notebookDir(notebookId), "images").apply { mkdirs() }
        return File(imagesDir, imageName)
    }

    fun legacyBundleFile(remoteFileId: String): File {
        val legacyDir = File(rootDir, "_legacy").apply { mkdirs() }
        return File(legacyDir, "dl_${safeSegment(remoteFileId)}.noteit.gz")
    }

    fun uploadSessionFile(notebookId: String, driveFileName: String): File {
        val uploadsDir = File(notebookDir(notebookId), "uploads").apply { mkdirs() }
        return File(uploadsDir, "${safeSegment(driveFileName)}.upload.meta")
    }

    fun pruneNotebook(
        notebookId: String,
        validPageBlobs: Set<String>,
        validImageNames: Set<String>
    ) {
        val dir = notebookDir(notebookId)
        if (!dir.isDirectory) return
        File(dir, "pages").takeIf { it.isDirectory }?.listFiles()?.forEach { file ->
            if (file.isFile && baseAssetName(file.name) !in validPageBlobs) {
                runCatching { file.delete() }
            }
        }
        File(dir, "images").takeIf { it.isDirectory }?.listFiles()?.forEach { file ->
            if (file.isFile && baseAssetName(file.name) !in validImageNames) {
                runCatching { file.delete() }
            }
        }
    }

    fun clearNotebook(notebookId: String) {
        val dir = notebookDir(notebookId)
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
        }
    }

    fun clearAll() {
        if (rootDir.exists()) {
            runCatching { rootDir.deleteRecursively() }
        }
    }

    fun pruneStale(
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (!rootDir.isDirectory) return 0
        var deleted = 0
        fun clean(dir: File) {
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory) {
                    clean(child)
                    if (child.listFiles().isNullOrEmpty()) {
                        runCatching { child.delete() }
                    }
                } else if (child.isFile && nowMs - child.lastModified() > maxAgeMs) {
                    if (child.delete()) deleted++
                }
            }
        }
        clean(rootDir)
        return deleted
    }
}
