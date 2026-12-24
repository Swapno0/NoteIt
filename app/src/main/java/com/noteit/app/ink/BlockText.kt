package com.noteit.app.ink

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.util.LruCache
import com.noteit.app.model.InlineMarkdown

/** Shared by block layout and PDF export. No page, bitmap or editor references. */
internal object BlockText {
    private val cache = object : LruCache<String, CharSequence>(32_768) {
        override fun sizeOf(key: String, value: CharSequence) = key.length + 128
    }

    fun styled(source: String): CharSequence {
        if ('*' !in source && "~~" !in source) return source
        cache.get(source)?.let { return it }
        val spans = mutableListOf<Triple<String, Int, Int>>()
        val text = InlineMarkdown.render(source) { marker, start, end ->
            spans.add(Triple(marker, start, end))
        }
        val result = if (spans.isEmpty()) source else SpannableString(text).apply {
            for ((marker, start, end) in spans) {
                val style = when (marker) {
                    "~~" -> StrikethroughSpan()
                    "**" -> StyleSpan(Typeface.BOLD)
                    else -> StyleSpan(Typeface.ITALIC)
                }
                setSpan(style, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        cache.put(source, result)
        return result
    }
}
