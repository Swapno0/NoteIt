package com.noteit.app.model

internal data class BlockCommand(
    val name: String,
    val label: String,
    val type: BlockType,
    val columns: Int = 2,
    val prefix: String? = null
)

internal object BlockShortcuts {
    private val commands = listOf(
        BlockCommand("h1", "Heading 1", BlockType.HEADER_1),
        BlockCommand("h2", "Heading 2", BlockType.HEADER_2),
        BlockCommand("h3", "Heading 3", BlockType.HEADER_3),
        BlockCommand("quote", "Quote", BlockType.QUOTE),
        BlockCommand("callout", "Callout", BlockType.CALLOUT),
        BlockCommand("toggle", "Toggle", BlockType.TOGGLE),
        BlockCommand("color", "Color box", BlockType.COLOR_SECTION),
        BlockCommand("tabs", "Tabs", BlockType.TABS),
        BlockCommand("columns", "2 columns", BlockType.COLUMNS),
        BlockCommand("3columns", "3 columns", BlockType.COLUMNS, columns = 3),
        BlockCommand("bullet", "Bulleted list", BlockType.COLOR_SECTION, prefix = "• "),
        BlockCommand("number", "Numbered list", BlockType.COLOR_SECTION, prefix = "1. "),
        BlockCommand("todo", "To-do", BlockType.COLOR_SECTION, prefix = "☐ "),
        BlockCommand("divider", "Divider", BlockType.COLOR_SECTION, prefix = "────────────")
    )
    private val byName = commands.associateBy { it.name }
    private val markdown = mapOf(
        "#" to "h1", "##" to "h2", "###" to "h3", ">" to "toggle", "\"" to "quote",
        "-" to "bullet", "*" to "bullet", "+" to "bullet", "1." to "number",
        "[]" to "todo", "[ ]" to "todo", "---" to "divider"
    )

    // Changing the type of an existing tab/column would hide its nested contents.
    private fun allowed(command: BlockCommand, editing: BlockType?): Boolean {
        if (editing == null || command.prefix != null) return true
        return editing != BlockType.COLUMNS && editing != BlockType.TABS &&
            command.type != BlockType.COLUMNS && command.type != BlockType.TABS
    }

    fun matches(input: String, editing: BlockType?): List<BlockCommand> {
        if (input.length > 18 || !input.startsWith('/') || input.any { it.isWhitespace() }) return emptyList()
        val query = input.drop(1)
        return commands.filter {
            allowed(it, editing) && (it.name.startsWith(query, true) || it.label.startsWith(query, true))
        }
    }

    fun completed(input: String, editing: BlockType?): BlockCommand? {
        if (input.length > 20 || !(input.endsWith(' ') || input.endsWith('\n') || input == "---")) return null
        val token = if (input == "---") input else input.dropLast(1)
        if (input.endsWith('\n') && !token.startsWith('/')) return null
        val key = if (token.startsWith('/')) token.drop(1).lowercase() else markdown[token]
        return byName[key]?.takeIf { allowed(it, editing) }
    }

    // Only a newly typed return at the end of the field should continue a list.
    // Pasting multiple lines or deleting part of a line must leave literal text alone.
    private val numbered = Regex("""^([0-9]{1,8})[.] """)
    fun edit(previous: String, value: String): String {
        if (!value.endsWith(' ') && !value.endsWith('-') && !value.endsWith('\n')) return value
        if (value.length != previous.length + 1 || !value.startsWith(previous)) return value
        if (!value.endsWith('\n')) return lineShortcut(value)
        val start = previous.lastIndexOf('\n') + 1
        val line = previous.substring(start)
        val next = when {
            line.startsWith("• ") -> "• "
            line.startsWith("☐ ") || line.startsWith("☑ ") -> "☐ "
            else -> {
                val number = numbered.find(line) ?: return value
                if (line.length == number.value.length) return previous.substring(0, start)
                return value + (number.groupValues[1].toInt() + 1) + ". "
            }
        }
        return if (line.length == next.length) previous.substring(0, start) else value + next
    }

    fun lineShortcut(value: String): String {
        if (!value.endsWith(' ') && !value.endsWith("---")) return value
        val start = value.lastIndexOf('\n') + 1
        if (value.length - start > 20) return value
        val line = value.substring(start)
        val prefix = if (line.equals("[x] ", true)) "☑ " else completed(line, null)?.prefix ?: return value
        return value.substring(0, start) + prefix
    }
}

// Preserve the user's source when reopening a block. Only complete, bounded pairs
// are interpreted, so ordinary multiplication and unmatched punctuation stay literal.
internal object InlineMarkdown {
    private val pairs = Regex("""(?<![\p{L}\p{N}*~])(\*\*|~~|\*)(?!\s)([^*~\n]+?)(?<!\s)\1(?![\p{L}\p{N}*~])""")

    fun render(source: String, onSpan: (marker: String, start: Int, end: Int) -> Unit): String {
        val result = StringBuilder()
        var end = 0
        for (match in pairs.findAll(source)) {
            result.append(source, end, match.range.first)
            val start = result.length
            result.append(match.groupValues[2])
            onSpan(match.groupValues[1], start, result.length)
            end = match.range.last + 1
        }
        return if (end == 0) source else result.append(source, end, source.length).toString()
    }
}
