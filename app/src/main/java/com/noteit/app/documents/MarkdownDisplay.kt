package com.noteit.app.documents

/** Offset maps keep cursor/selection correct when hiding paired Markdown markers. */
internal data class MarkdownDisplay(val text: String, val spans: List<Span>, val toDisplay: IntArray, val toSource: IntArray) {
    data class Span(val start: Int, val end: Int, val bold: Boolean, val italic: Boolean = !bold)
    companion object {
        private val pairs = Regex(
            "(?<!\\*)(\\*\\*\\*|\\*\\*|\\*)(?!\\s)([^*\\n]+?)(?<!\\s)\\1(?!\\*)|(?<![\\p{L}\\p{N}_])(_)(?!\\s)([^_\\n]+?)(?<!\\s)\\3(?![\\p{L}\\p{N}_])"
        )
        fun parse(source: String): MarkdownDisplay {
            val hidden = BooleanArray(source.length)
            val matches = pairs.findAll(source).toList()
            matches.forEach { m ->
                val marker = m.groupValues[1].ifEmpty { m.groupValues[3] }
                val width = marker.length
                repeat(width) {
                    hidden[m.range.first + it] = true
                    hidden[m.range.last - it] = true
                }
            }
            val map = IntArray(source.length + 1)
            val text = StringBuilder()
            source.forEachIndexed { i, c -> if (!hidden[i]) text.append(c); map[i + 1] = text.length }
            val reverse = IntArray(text.length + 1)
            map.forEachIndexed { original, transformed -> reverse[transformed] = original }
            val spans = matches.map { m ->
                val marker = m.groupValues[1].ifEmpty { m.groupValues[3] }
                Span(
                    start = map[m.range.first],
                    end = map[m.range.last + 1],
                    bold = marker.length >= 2,
                    italic = marker == "_" || marker.length == 1 || marker.length == 3
                )
            }
            return MarkdownDisplay(text.toString(), spans, map, reverse)
        }
    }
}
