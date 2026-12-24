package com.noteit.app.ui.editor

import android.content.ClipboardManager
import android.content.ContentResolver
import android.net.Uri

/** Read the advertised formats when the menu opens. Fetch the payload only on a paste action. */
internal data class PageClipboardFormats(val image: Boolean = false, val text: Boolean = false) {
    companion object {
        fun from(types: List<String>): PageClipboardFormats {
            val image = types.any {
                it.startsWith("image/", ignoreCase = true) ||
                    it.equals("text/uri-list", ignoreCase = true) ||
                    it.equals("application/octet-stream", ignoreCase = true)
            }
            val text = types.any {
                it.equals("text/plain", ignoreCase = true) || it.equals("text/html", ignoreCase = true)
            }
            return PageClipboardFormats(image, text)
        }
    }
}

internal fun ClipboardManager.pageFormats(): PageClipboardFormats {
    val description = try {
        primaryClipDescription
    } catch (_: SecurityException) {
        null
    } ?: return PageClipboardFormats()
    return PageClipboardFormats.from(List(description.mimeTypeCount) { description.getMimeType(it) })
}

private fun ClipboardManager.readClip() = try {
    primaryClip
} catch (_: SecurityException) {
    null
}

internal fun ClipboardManager.imageUris(): List<Uri> {
    val clip = readClip() ?: return emptyList()
    // A clip can contain a text item followed by a provider-backed image. Never treat arbitrary
    // clipboard text, file paths or web addresses as sources for an image import.
    return (0 until clip.itemCount).mapNotNull { index ->
        clip.getItemAt(index).uri?.takeIf {
            it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrBlank()
        }
    }.distinct()
}

internal fun ClipboardManager.plainText(): String? {
    val clip = readClip() ?: return null
    for (index in 0 until clip.itemCount) {
        val text = clip.getItemAt(index).text
        if (!text.isNullOrBlank()) return text.toString()
    }
    return null
}
