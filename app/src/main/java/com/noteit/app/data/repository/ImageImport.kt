package com.noteit.app.data.repository

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.noteit.app.model.PageContentStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

internal data class ImportedImage(val fileName: String, val width: Int, val height: Int)

// Split panes can open separate pickers. Only one full decode/rotation may run at once.
internal object ImageImport {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)

    fun sampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0)
        var sample = 1
        while ((maxOf(width, height) - 1) / sample >= 2048) sample *= 2
        return sample
    }

    suspend fun read(resolver: ContentResolver, uri: Uri, directory: File): ImportedImage? =
        withContext(dispatcher) { decode(directory) { resolver.openInputStream(uri) } }

    // Clipboard providers may grant a temporary stream. Read it once, then do the bounds,
    // orientation and sampled pixel reads from an app-private file instead of a byte array.
    suspend fun readClipboard(
        resolver: ContentResolver, uris: List<Uri>, cacheDir: File, directory: File
    ): ImportedImage? = withContext(dispatcher) {
        for (uri in uris) {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) continue
            try {
                val temp = File.createTempFile("paste-", ".tmp", cacheDir)
                try {
                    val stream = resolver.openInputStream(uri) ?: continue
                    stream.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                    val image = decode(directory) { temp.inputStream() }
                    if (image != null) return@withContext image
                } finally {
                    temp.delete()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The provider may have revoked access. Try other items in the same clip.
            }
        }
        null
    }

    private fun decode(directory: File, open: () -> InputStream?): ImportedImage? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            // A bounds-only decode returns null even on success. Inspect outWidth/outHeight.
            val input = open() ?: return null
            input.use { BitmapFactory.decodeStream(it, null, bounds) }
            val sample = sampleSize(bounds.outWidth, bounds.outHeight)
            val orientation = try {
                open()?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }
            } catch (_: IOException) { null }

            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = open()?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return null
            try {
                val matrix = Matrix().apply {
                    when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                        ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                        ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                        ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                        ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f, 1f) }
                    }
                }
                val result = if (matrix.isIdentity) raw else
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                if (result !== raw) raw.recycle()
                try {
                    store(result, directory)
                } finally {
                    if (result !== raw) result.recycle()
                }
            } finally {
                if (!raw.isRecycled) raw.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun store(image: Bitmap, directory: File): ImportedImage {
        val alpha = image.hasAlpha()
        val format = if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val suffix = if (alpha) "png" else "jpg"
        val target = File(directory, "img_${UUID.randomUUID()}.$suffix")
        var complete = false
        try {
            PageContentStorage.writeAtomically(target) { out ->
                BufferedOutputStream(out).use { check(image.compress(format, 92, it)) }
            }
            check(target.length() > 0)
            complete = true
            return ImportedImage(target.name, image.width, image.height)
        } finally {
            if (!complete) target.delete()
        }
    }
}
