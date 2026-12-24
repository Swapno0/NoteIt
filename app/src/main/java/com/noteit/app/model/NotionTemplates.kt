package com.noteit.app.model

import java.util.UUID

enum class NotionPageTemplate(
    val displayName: String,
    val description: String,
    val paperColorHex: String
) {
    STUDY_GUIDE(
        displayName = "Study Guide",
        description = "H1 banner, key callout, 2-column notes & interactive study tabs",
        paperColorHex = "#FFFFFF"
    ),
    MEETING_NOTES(
        displayName = "Meeting Notes",
        description = "Header, info callout, 2-column agenda/actions & decision quote",
        paperColorHex = "#FFFFFF"
    ),
    CORNELL_NOTION(
        displayName = "Cornell + Callouts",
        description = "Header, 2-column cues & notes + yellow summary callout",
        paperColorHex = "#FAF6EE"
    ),
    COMPARISON_3COL(
        displayName = "3-Column Board",
        description = "Header, 3 colored Notion columns & takeaway quote",
        paperColorHex = "#FFFFFF"
    ),
    TABBED_HUB(
        displayName = "Tabbed Project Hub",
        description = "Header, interactive 3-tab workspace, toggle checklist & color box",
        paperColorHex = "#F6F3F9"
    ),
    READING_QUOTES(
        displayName = "Reading & Quotes",
        description = "Title header, highlight quote, reflection callout & 2-column notes",
        paperColorHex = "#FAF6EE"
    )
}

object NotionTemplates {

    val quickIcons = listOf("💡", "📌", "⚠️", "✅", "🔥", "📖", "🎯", "⭐", "📝", "❓")

    fun createSingleBlock(
        type: BlockType,
        color: NotionColor = NotionColor.BLUE,
        x: Float = 80f,
        y: Float = 140f,
        columnCount: Int = 2,
        prefix: String? = null
    ): CanvasBlock {
        val id = UUID.randomUUID().toString()
        return when (type) {
            BlockType.HEADER_1 -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 1040f,
                height = 112f,
                title = "Heading 1 Title",
                body = "Subtitle or date",
                icon = "📝",
                color = color
            )
            BlockType.HEADER_2 -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 1040f,
                height = 88f,
                title = "Section Heading",
                icon = "📌",
                color = color
            )
            BlockType.HEADER_3 -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 760f,
                height = 70f,
                title = "Subheading",
                icon = "",
                color = color
            )
            BlockType.CALLOUT -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 1040f,
                height = 160f,
                title = "Key Insight",
                body = "Write an important takeaway here, or handwrite directly on top of this callout.",
                icon = "💡",
                color = color
            )
            BlockType.QUOTE -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 980f,
                height = 150f,
                title = "— Author / Source",
                body = "\"Good notes turn fleeting thoughts into lasting understanding.\"",
                icon = "",
                color = color
            )
            BlockType.TABS -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 1040f,
                height = 380f,
                title = "Tabbed Notes",
                color = color,
                tabs = listOf(
                    TabItem(UUID.randomUUID().toString(), "Overview", "Capture your main summary here. Tap another tab above to switch!"),
                    TabItem(UUID.randomUUID().toString(), "Details", "Deep-dive points, formulas, or examples."),
                    TabItem(UUID.randomUUID().toString(), "Summary", "Review questions and key takeaways.")
                ),
                activeTabIndex = 0
            )
            BlockType.COLUMNS -> {
                val safeCols = columnCount.coerceIn(2, 3)
                val palette = if (safeCols == 3) {
                    listOf(NotionColor.BLUE, NotionColor.GREEN, NotionColor.ORANGE)
                } else {
                    listOf(color, NotionColor.GRAY)
                }
                val colItems = (0 until safeCols).map { idx ->
                    ColumnItem(
                        id = UUID.randomUUID().toString(),
                        header = "Column ${idx + 1}",
                        body = "Add typed notes or sketch freely in this column.",
                        color = palette.getOrElse(idx) { NotionColor.DEFAULT }
                    )
                }
                CanvasBlock(
                    id = id,
                    blockType = type,
                    x = x,
                    y = y,
                    width = 1040f,
                    height = 420f,
                    title = "Columns",
                    color = color,
                    columns = colItems
                )
            }
            BlockType.TOGGLE -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 1040f,
                height = 220f,
                title = "Toggle Section (tap to expand / collapse)",
                body = "Hidden details, answers, or checklists go inside this collapsible toggle.",
                color = color,
                isExpanded = true
            )
            BlockType.COLOR_SECTION -> CanvasBlock(
                id = id,
                blockType = type,
                x = x,
                y = y,
                width = 1040f,
                height = 320f,
                title = if (prefix == null) "NOTES AREA" else "",
                body = prefix.orEmpty(),
                color = color
            )
        }
    }

    fun createTemplateContent(template: NotionPageTemplate): PageContent {
        val blocks = when (template) {
            NotionPageTemplate.STUDY_GUIDE -> listOf(
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.HEADER_1,
                    x = 70f, y = 70f, width = 1060f, height = 120f,
                    title = "Topic Study Guide",
                    body = "Course / Chapter • Date",
                    icon = "📖",
                    color = NotionColor.BLUE
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.CALLOUT,
                    x = 70f, y = 216f, width = 1060f, height = 148f,
                    title = "Core Objective",
                    body = "Summarize the 1–2 essential concepts you must master from this chapter.",
                    icon = "🎯",
                    color = NotionColor.YELLOW
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLUMNS,
                    x = 70f, y = 392f, width = 1060f, height = 470f,
                    title = "Key Concepts & Examples",
                    color = NotionColor.DEFAULT,
                    columns = listOf(
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Key Definitions",
                            body = "• Concept A:\n• Concept B:\n• Concept C:",
                            color = NotionColor.GREEN
                        ),
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Formulas & Diagrams",
                            body = "Sketch or write worked examples below:",
                            color = NotionColor.PURPLE
                        )
                    )
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.TABS,
                    x = 70f, y = 890f, width = 1060f, height = 420f,
                    title = "Study Workspace",
                    color = NotionColor.BLUE,
                    tabs = listOf(
                        TabItem(UUID.randomUUID().toString(), "Questions", "Write practice quiz questions to test yourself later."),
                        TabItem(UUID.randomUUID().toString(), "Common Traps", "Note mistakes to avoid on the exam."),
                        TabItem(UUID.randomUUID().toString(), "Flash Summary", "Condense the entire lesson into 3 bullets.")
                    ),
                    activeTabIndex = 0
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.QUOTE,
                    x = 70f, y = 1340f, width = 1060f, height = 140f,
                    title = "— Exam Reminder",
                    body = "\"If you can explain it simply, you understand it well enough.\"",
                    color = NotionColor.GRAY
                )
            )

            NotionPageTemplate.MEETING_NOTES -> listOf(
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.HEADER_1,
                    x = 70f, y = 70f, width = 1060f, height = 120f,
                    title = "Meeting Notes",
                    body = "Date • Location / Link • Attendees",
                    icon = "🗓️",
                    color = NotionColor.PURPLE
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.CALLOUT,
                    x = 70f, y = 216f, width = 1060f, height = 130f,
                    title = "Meeting Goal",
                    body = "Align on priorities, resolve blockers, and confirm next milestones.",
                    icon = "📌",
                    color = NotionColor.BLUE
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLUMNS,
                    x = 70f, y = 374f, width = 1060f, height = 520f,
                    title = "Agenda & Action Items",
                    color = NotionColor.DEFAULT,
                    columns = listOf(
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Agenda",
                            body = "1. Quick status check\n2. Key decisions\n3. Open questions",
                            color = NotionColor.GRAY
                        ),
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Action Items",
                            body = "☐ Owner — Task\n☐ Owner — Task\n☐ Owner — Task",
                            color = NotionColor.ORANGE
                        )
                    )
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLOR_SECTION,
                    x = 70f, y = 924f, width = 1060f, height = 380f,
                    title = "DISCUSSION NOTES",
                    body = "",
                    color = NotionColor.DEFAULT
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.QUOTE,
                    x = 70f, y = 1332f, width = 1060f, height = 148f,
                    title = "— Key Decision",
                    body = "\"Capture the single most important decision agreed upon here.\"",
                    color = NotionColor.GREEN
                )
            )

            NotionPageTemplate.CORNELL_NOTION -> listOf(
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.HEADER_2,
                    x = 70f, y = 70f, width = 1060f, height = 96f,
                    title = "Lecture Title • Date",
                    icon = "📝",
                    color = NotionColor.BROWN
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLUMNS,
                    x = 70f, y = 192f, width = 1060f, height = 1040f,
                    title = "Cornell Layout",
                    color = NotionColor.DEFAULT,
                    columns = listOf(
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "CUES & QUESTIONS",
                            body = "• Key term\n• Prompt?\n• Why does it matter?",
                            color = NotionColor.ORANGE
                        ),
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "MAIN NOTES",
                            body = "Write detailed handwritten or typed notes in this zone.",
                            color = NotionColor.DEFAULT
                        )
                    )
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.CALLOUT,
                    x = 70f, y = 1262f, width = 1060f, height = 270f,
                    title = "Summary",
                    body = "Distill the entire page into 3–4 concise sentences.",
                    icon = "⭐",
                    color = NotionColor.YELLOW
                )
            )

            NotionPageTemplate.COMPARISON_3COL -> listOf(
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.HEADER_1,
                    x = 70f, y = 70f, width = 1060f, height = 116f,
                    title = "3-Column Comparison Board",
                    body = "Pros • Cons • Ideas  (or To Do • Doing • Done)",
                    icon = "📊",
                    color = NotionColor.DEFAULT
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLUMNS,
                    x = 70f, y = 216f, width = 1060f, height = 820f,
                    title = "Board Columns",
                    color = NotionColor.DEFAULT,
                    columns = listOf(
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "To Do",
                            body = "• Draft outline\n• Gather sources",
                            color = NotionColor.PINK
                        ),
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "In Progress",
                            body = "• Review notes\n• Sketch diagram",
                            color = NotionColor.BLUE
                        ),
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Done",
                            body = "• Initial setup\n• Sync to Drive",
                            color = NotionColor.GREEN
                        )
                    )
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.TOGGLE,
                    x = 70f, y = 1066f, width = 1060f, height = 220f,
                    title = "Extra Context & Notes",
                    body = "Tap this toggle header anytime to collapse or reveal extra notes.",
                    color = NotionColor.PURPLE,
                    isExpanded = true
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.QUOTE,
                    x = 70f, y = 1316f, width = 1060f, height = 148f,
                    title = "— Takeaway",
                    body = "\"Summarize which option wins and why.\"",
                    color = NotionColor.YELLOW
                )
            )

            NotionPageTemplate.TABBED_HUB -> listOf(
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.HEADER_1,
                    x = 70f, y = 70f, width = 1060f, height = 120f,
                    title = "Project Hub",
                    body = "Status: Active • Owner: Me",
                    icon = "🚀",
                    color = NotionColor.PURPLE
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.TABS,
                    x = 70f, y = 218f, width = 1060f, height = 470f,
                    title = "Project Tabs",
                    color = NotionColor.PURPLE,
                    tabs = listOf(
                        TabItem(UUID.randomUUID().toString(), "Overview", "Project vision, goals, and key success metrics."),
                        TabItem(UUID.randomUUID().toString(), "Roadmap", "Phase 1: Research\nPhase 2: Prototype\nPhase 3: Launch"),
                        TabItem(UUID.randomUUID().toString(), "Resources", "Links, papers, and reference PDFs.")
                    ),
                    activeTabIndex = 0
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.TOGGLE,
                    x = 70f, y = 716f, width = 1060f, height = 220f,
                    title = "Weekly Checklist",
                    body = "☐ Update specs\n☐ Sync sketches\n☐ Review feedback",
                    color = NotionColor.BLUE,
                    isExpanded = true
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLOR_SECTION,
                    x = 70f, y = 966f, width = 1060f, height = 520f,
                    title = "WHITEBOARD / SKETCH ZONE",
                    body = "",
                    color = NotionColor.DEFAULT
                )
            )

            NotionPageTemplate.READING_QUOTES -> listOf(
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.HEADER_1,
                    x = 70f, y = 70f, width = 1060f, height = 120f,
                    title = "Book / Article Notes",
                    body = "Author • Chapter / Pages • Rating",
                    icon = "📚",
                    color = NotionColor.ORANGE
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.QUOTE,
                    x = 70f, y = 220f, width = 1060f, height = 200f,
                    title = "— Favorite Passage, p. 42",
                    body = "\"Paste or write the quote that stood out most while reading.\"",
                    color = NotionColor.YELLOW
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.CALLOUT,
                    x = 70f, y = 450f, width = 1060f, height = 190f,
                    title = "Personal Reflection",
                    body = "How does this connect to what you already know or what you're building?",
                    icon = "💭",
                    color = NotionColor.PINK
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLUMNS,
                    x = 70f, y = 670f, width = 1060f, height = 560f,
                    title = "Key Ideas",
                    color = NotionColor.DEFAULT,
                    columns = listOf(
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Main Takeaways",
                            body = "1.\n2.\n3.",
                            color = NotionColor.GREEN
                        ),
                        ColumnItem(
                            id = UUID.randomUUID().toString(),
                            header = "Actionable Changes",
                            body = "What will I try this week?",
                            color = NotionColor.BLUE
                        )
                    )
                ),
                CanvasBlock(
                    id = UUID.randomUUID().toString(),
                    blockType = BlockType.COLOR_SECTION,
                    x = 70f, y = 1260f, width = 1060f, height = 260f,
                    title = "SKETCH & MIND MAP",
                    body = "",
                    color = NotionColor.GRAY
                )
            )
        }
        return PageContent(blocks = blocks)
    }
}
