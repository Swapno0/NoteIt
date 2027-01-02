package com.noteit.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

@Serializable
enum class ToolType(val displayName: String, val binaryId: Int) {
    FOUNTAIN("Fountain", 0),
    FOUNTAIN_SOFT("Fountain 2", 1),
    BALLPOINT("Ballpoint", 2),
    BRUSH("Brush", 3),
    PENCIL("Pencil", 4),
    HIGHLIGHTER("Highlighter", 5),
    ERASER("Eraser", 6),
    LASSO("Lasso", 7),
    CAPTURE("Capture", 8),
    SHAPE("Shape", 9),
    TEXT("Text", 10),
    BLOCK("Blocks", 11),
    IMAGE("Image", 12),
    LASER("Laser", 13),
    HAND("Pan / Zoom", 14),
    CHANGE_STYLE("Change Style", 15);

    val isInkPen: Boolean
        get() = this == FOUNTAIN || this == FOUNTAIN_SOFT || this == BALLPOINT || this == BRUSH || this == PENCIL

    val isDrawingTool: Boolean
        get() = isInkPen || this == HIGHLIGHTER

    companion object {
        private val byBinaryId: Map<Int, ToolType> = entries.associateBy { it.binaryId }
        fun fromBinaryId(id: Int): ToolType = byBinaryId[id] ?: FOUNTAIN
    }
}

@Serializable
enum class ToolbarItem(val displayName: String, val toolType: ToolType? = null) {
    UNDO("Undo"),
    REDO("Redo"),
    NOTION_BLOCKS("Notion Blocks"),
    FOUNTAIN("Fountain", ToolType.FOUNTAIN),
    FOUNTAIN_SOFT("Fountain 2", ToolType.FOUNTAIN_SOFT),
    BALLPOINT("Ballpoint", ToolType.BALLPOINT),
    BRUSH("Brush", ToolType.BRUSH),
    PENCIL("Pencil", ToolType.PENCIL),
    HIGHLIGHTER("Highlighter", ToolType.HIGHLIGHTER),
    ERASER("Eraser", ToolType.ERASER),
    LASSO("Lasso", ToolType.LASSO),
    CAPTURE("Capture", ToolType.CAPTURE),
    SHAPE("Shape", ToolType.SHAPE),
    TEXT("Text", ToolType.TEXT),
    BLOCK("Blocks", ToolType.BLOCK),
    IMAGE("Image", ToolType.IMAGE),
    LASER("Laser", ToolType.LASER),
    HAND("Pan / Zoom", ToolType.HAND),
    CHANGE_STYLE("Change Style", ToolType.CHANGE_STYLE);

    companion object {
        fun fromTool(tool: ToolType): ToolbarItem = entries.first { it.toolType == tool }
    }
}

@Serializable
data class ToolbarConfig(
    val toolOrder: List<ToolType> = DEFAULT_TOOL_ORDER,
    val hiddenTools: Set<ToolType> = DEFAULT_HIDDEN_TOOLS,
    val itemOrder: List<ToolbarItem> = emptyList(),
    val hiddenItems: Set<ToolbarItem> = emptySet(),
    val showQuickColors: Boolean = true,
    val showQuickThicknesses: Boolean = true,
    val showSavedPresets: Boolean = true,
    val showColorPalette: Boolean = false,
    val showHandwritingAlignment: Boolean = true
) {
    fun normalizedOrder(): List<ToolType> {
        val ordered = LinkedHashSet<ToolType>()
        toolOrder.forEach { ordered.add(it) }
        DEFAULT_TOOL_ORDER.forEach { ordered.add(it) }
        ToolType.entries.forEach { ordered.add(it) }
        return ordered.toList()
    }

    fun visibleTools(): List<ToolType> {
        return normalizedOrder()
            .filterNot { it in hiddenTools }
            .ifEmpty { listOf(ToolType.FOUNTAIN) }
    }

    fun moveTool(tool: ToolType, delta: Int): ToolbarConfig {
        val list = normalizedOrder().toMutableList()
        val idx = list.indexOf(tool)
        if (idx == -1 || delta == 0) return this
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return this
        val item = list.removeAt(idx)
        list.add(target, item)
        return copy(toolOrder = list)
    }

    fun setToolVisible(tool: ToolType, visible: Boolean): ToolbarConfig {
        val nextHidden = hiddenTools.toMutableSet()
        if (visible) {
            nextHidden.remove(tool)
        } else {
            val currentlyVisible = normalizedOrder().filterNot { it in hiddenTools }
            if (currentlyVisible.size <= 1 && tool in currentlyVisible) {
                return this
            }
            nextHidden.add(tool)
        }
        return copy(toolOrder = normalizedOrder(), hiddenTools = nextHidden)
    }

    fun effectiveHiddenItems(): Set<ToolbarItem> {
        return if (itemOrder.isNotEmpty() || hiddenItems.isNotEmpty()) {
            hiddenItems
        } else {
            hiddenTools.map(ToolbarItem::fromTool).toSet()
        }
    }

    fun normalizedItems(allowedItems: Set<ToolbarItem>? = null): List<ToolbarItem> {
        val ordered = LinkedHashSet<ToolbarItem>()
        if (itemOrder.isNotEmpty()) {
            itemOrder.forEach { ordered.add(it) }
        } else {
            ordered.add(ToolbarItem.UNDO)
            ordered.add(ToolbarItem.REDO)
            ordered.add(ToolbarItem.NOTION_BLOCKS)
            toolOrder.forEach { ordered.add(ToolbarItem.fromTool(it)) }
        }
        DEFAULT_ITEM_ORDER.forEach { ordered.add(it) }
        ToolbarItem.entries.forEach { ordered.add(it) }
        val result = ordered.toList()
        return if (allowedItems != null) result.filter { it in allowedItems } else result
    }

    fun visibleItems(allowedItems: Set<ToolbarItem>? = null): List<ToolbarItem> {
        val hidden = effectiveHiddenItems()
        val scoped = normalizedItems(allowedItems)
        return scoped
            .filterNot { it in hidden }
            .ifEmpty { listOf(scoped.firstOrNull() ?: ToolbarItem.BALLPOINT) }
    }

    fun moveItem(
        item: ToolbarItem,
        delta: Int,
        allowedItems: Set<ToolbarItem>? = null
    ): ToolbarConfig {
        val scoped = normalizedItems(allowedItems).toMutableList()
        val idx = scoped.indexOf(item)
        if (idx == -1 || delta == 0) return this
        val target = (idx + delta).coerceIn(0, scoped.lastIndex)
        if (target == idx) return this
        val moved = scoped.removeAt(idx)
        scoped.add(target, moved)
        val fullOrder = if (allowedItems != null) {
            scoped + normalizedItems().filterNot { it in allowedItems }
        } else {
            scoped
        }
        return copy(
            itemOrder = fullOrder,
            hiddenItems = effectiveHiddenItems(),
            toolOrder = fullOrder.mapNotNull { it.toolType }
        )
    }

    fun reorderItems(
        orderedScopedItems: List<ToolbarItem>,
        allowedItems: Set<ToolbarItem>? = null
    ): ToolbarConfig {
        val baselineScoped = normalizedItems(allowedItems)
        val validNewScoped = LinkedHashSet<ToolbarItem>()
        orderedScopedItems.forEach { item ->
            if (allowedItems == null || item in allowedItems) {
                validNewScoped.add(item)
            }
        }
        baselineScoped.forEach { validNewScoped.add(it) }
        val fullOrder = if (allowedItems != null) {
            validNewScoped.toList() + normalizedItems().filterNot { it in allowedItems }
        } else {
            validNewScoped.toList()
        }
        return copy(
            itemOrder = fullOrder,
            hiddenItems = effectiveHiddenItems(),
            toolOrder = fullOrder.mapNotNull { it.toolType }
        )
    }

    fun setItemVisible(
        item: ToolbarItem,
        visible: Boolean,
        allowedItems: Set<ToolbarItem>? = null
    ): ToolbarConfig {
        val scoped = normalizedItems(allowedItems)
        val fullOrder = if (allowedItems != null) {
            scoped + normalizedItems().filterNot { it in allowedItems }
        } else {
            scoped
        }
        val nextHidden = effectiveHiddenItems().toMutableSet()
        if (visible) {
            nextHidden.remove(item)
        } else {
            val currentlyVisible = scoped.filterNot { it in nextHidden }
            if (currentlyVisible.size <= 1 && item in currentlyVisible) {
                return this
            }
            nextHidden.add(item)
        }
        return copy(
            itemOrder = fullOrder,
            hiddenItems = nextHidden,
            toolOrder = fullOrder.mapNotNull { it.toolType },
            hiddenTools = nextHidden.mapNotNull { it.toolType }.toSet()
        )
    }

    companion object {
        val DEFAULT_TOOL_ORDER: List<ToolType> = listOf(
            ToolType.FOUNTAIN,
            ToolType.FOUNTAIN_SOFT,
            ToolType.BALLPOINT,
            ToolType.BRUSH,
            ToolType.PENCIL,
            ToolType.HIGHLIGHTER,
            ToolType.ERASER,
            ToolType.CHANGE_STYLE,
            ToolType.LASSO,
            ToolType.CAPTURE,
            ToolType.SHAPE,
            ToolType.TEXT,
            ToolType.BLOCK,
            ToolType.IMAGE,
            ToolType.LASER,
            ToolType.HAND
        )

        val DEFAULT_HIDDEN_TOOLS: Set<ToolType> = setOf(ToolType.PENCIL)

        val DEFAULT_ITEM_ORDER: List<ToolbarItem> =
            listOf(ToolbarItem.UNDO, ToolbarItem.REDO, ToolbarItem.NOTION_BLOCKS) +
                DEFAULT_TOOL_ORDER.map(ToolbarItem::fromTool)

        val PRIMARY_DEFAULT_ITEM_ORDER: List<ToolbarItem> = listOf(
            ToolbarItem.UNDO,
            ToolbarItem.REDO,
            ToolbarItem.BALLPOINT,
            ToolbarItem.HIGHLIGHTER,
            ToolbarItem.ERASER,
            ToolbarItem.LASSO,
            ToolbarItem.CAPTURE,
            ToolbarItem.SHAPE,
            ToolbarItem.TEXT,
            ToolbarItem.IMAGE,
            ToolbarItem.LASER,
            ToolbarItem.HAND
        )
        val PRIMARY_ALLOWED_ITEMS: Set<ToolbarItem> = PRIMARY_DEFAULT_ITEM_ORDER.toSet()
        val PRIMARY_ALLOWED_TOOLS: Set<ToolType> =
            PRIMARY_DEFAULT_ITEM_ORDER.mapNotNull { it.toolType }.toSet()

        val SECONDARY_DEFAULT_ITEM_ORDER: List<ToolbarItem> = listOf(
            ToolbarItem.UNDO,
            ToolbarItem.REDO,
            ToolbarItem.BALLPOINT,
            ToolbarItem.HIGHLIGHTER,
            ToolbarItem.ERASER,
            ToolbarItem.LASSO,
            ToolbarItem.CAPTURE,
            ToolbarItem.SHAPE,
            ToolbarItem.IMAGE,
            ToolbarItem.LASER
        )
        val SECONDARY_ALLOWED_ITEMS: Set<ToolbarItem> = SECONDARY_DEFAULT_ITEM_ORDER.toSet()
        val SECONDARY_ALLOWED_TOOLS: Set<ToolType> =
            SECONDARY_DEFAULT_ITEM_ORDER.mapNotNull { it.toolType }.toSet()

        fun secondaryDefault(): ToolbarConfig {
            val visibleTools = SECONDARY_DEFAULT_ITEM_ORDER.mapNotNull { it.toolType }
            val hiddenToolSet = DEFAULT_TOOL_ORDER.filterNot { it in SECONDARY_ALLOWED_TOOLS }.toSet()
            val order = SECONDARY_DEFAULT_ITEM_ORDER +
                DEFAULT_ITEM_ORDER.filterNot { it in SECONDARY_ALLOWED_ITEMS }
            return ToolbarConfig(
                toolOrder = visibleTools + DEFAULT_TOOL_ORDER.filterNot { it in visibleTools },
                hiddenTools = hiddenToolSet,
                itemOrder = order,
                hiddenItems = hiddenToolSet.map(ToolbarItem::fromTool).toSet() + ToolbarItem.NOTION_BLOCKS,
                showQuickColors = false,
                showQuickThicknesses = false,
                showSavedPresets = true,
                showColorPalette = false,
                showHandwritingAlignment = true
            )
        }
    }
}

@Serializable
enum class EraserMode(val displayName: String) {
    STROKE("Whole Stroke"),
    PARTIAL("Partial")
}

@Serializable
enum class ShapeType(val displayName: String) {
    LINE("Line"),
    ARROW("Arrow"),
    RECTANGLE("Rectangle"),
    ROUNDED_RECT("Rounded"),
    OVAL("Circle"),
    TRIANGLE("Triangle"),
    STAR("Star")
}

@Serializable
enum class PaperTemplate(val displayName: String) {
    BLANK("Blank"),
    RULED("Lined"),
    GRID("Grid"),
    DOTTED("Dotted"),
    CORNELL("Cornell"),
    TODO_LIST("To-Do")
}

@Serializable
enum class CoverStyle(val displayName: String) {
    MINIMAL("Minimal"),
    LEATHER("Leather"),
    GRADIENT("Gradient"),
    LINEN("Linen")
}

@Serializable
enum class SyncStatus {
    LOCAL_ONLY,
    SYNCED,
    DIRTY,
    CONFLICT,
    PENDING_DELETE
}

@Serializable
enum class ThemeMode(val displayName: String) {
    LIGHT("Light"),
    DARK("Dark"),
    NARUTO("Naruto"),
    AURORA("Aurora"),
    OBSIDIAN("Obsidian"),
    CIRCUIT("Circuit")
}

@Serializable
enum class PalmRejectionMode(val displayName: String) {
    AUTO_STYLUS_PRIORITY("Auto (Stylus Priority)"),
    STYLUS_ONLY("Stylus Only"),
    OFF("Allow Finger & Stylus")
}

@Serializable
enum class ToolbarDockPosition(val displayName: String) {
    TOP("Top"),
    LEFT("Left"),
    RIGHT("Right"),
    FLOATING("Floating")
}

@Serializable
enum class PageScrollDirection(val displayName: String) {
    HORIZONTAL("Horizontal"),
    VERTICAL("Vertical")
}

@Serializable
data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 0.5f,
    val timestampMs: Long = 0L,
    val tilt: Float = 0f,
    val orientation: Float = 0f
)

@Serializable
data class InkStroke(
    val id: String,
    val toolType: ToolType,
    val colorArgb: Long,
    val strokeWidth: Float,
    val opacity: Float = 1f,
    val pressureSensitivity: Float = 0.65f,
    val smoothing: Float = 0.45f,
    val points: List<StrokePoint>,
    val inkInputBatchBase64: String? = null,
    val inkMeshBase64: String? = null
)

@Serializable
data class CanvasShape(
    val id: String,
    val shapeType: ShapeType,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val strokeColorArgb: Long,
    val fillColorArgb: Long? = null,
    val strokeWidth: Float = 4f,
    val opacity: Float = 1f,
    val dashed: Boolean = false
)

@Serializable
data class CanvasTextBox(
    val id: String,
    val x: Float,
    val y: Float,
    val width: Float = 360f,
    val text: String,
    val fontSizeSp: Float = 22f,
    val colorArgb: Long = 0xFF1E293B,
    val backgroundColorArgb: Long? = null,
    val isBold: Boolean = false,
    val isItalic: Boolean = false
)

@Serializable
data class CanvasImage(
    val id: String,
    val fileName: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f
)

@Serializable
enum class BlockType(val displayName: String) {
    HEADER_1("Heading 1"),
    HEADER_2("Heading 2"),
    HEADER_3("Heading 3"),
    CALLOUT("Callout"),
    QUOTE("Quote"),
    TABS("Tabs"),
    COLUMNS("Columns"),
    TOGGLE("Toggle"),
    COLOR_SECTION("Color Box")
}

@Serializable
enum class NotionColor(
    val displayName: String,
    val lightBgArgb: Long,
    val darkBgArgb: Long,
    val accentArgb: Long,
    val borderArgb: Long
) {
    DEFAULT("Default", 0xFFF8FAFC, 0xFF1F2430, 0xFF475569, 0xFFE2E8F0),
    GRAY("Gray", 0xFFF1F1EF, 0xFF2D3139, 0xFF787774, 0xFFDADAD6),
    BROWN("Brown", 0xFFF4EEEE, 0xFF3E2D26, 0xFF9F6B53, 0xFFE3D2CC),
    ORANGE("Orange", 0xFFFBECDD, 0xFF47301F, 0xFFD9730D, 0xFFF3CFA8),
    YELLOW("Yellow", 0xFFFBF3DB, 0xFF463B22, 0xFFCB912F, 0xFFF2DC9B),
    GREEN("Green", 0xFFEDF3EC, 0xFF21382C, 0xFF448361, 0xFFC5DFC2),
    BLUE("Blue", 0xFFE7F3F8, 0xFF1D3347, 0xFF337EA9, 0xFFB8DDF0),
    PURPLE("Purple", 0xFFF6F3F9, 0xFF342742, 0xFF9065B0, 0xFFDACAE8),
    PINK("Pink", 0xFFFAF1F5, 0xFF432535, 0xFFC14C8A, 0xFFECBDD3),
    RED("Red", 0xFFFDEBEC, 0xFF472726, 0xFFD44C47, 0xFFF5BFC2)
}

@Serializable
data class TabItem(
    val id: String,
    val title: String,
    val body: String = ""
)

@Serializable
data class ColumnItem(
    val id: String,
    val header: String = "",
    val body: String = "",
    val color: NotionColor = NotionColor.DEFAULT
)

@Serializable
data class CanvasBlock(
    val id: String,
    val blockType: BlockType,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val title: String = "",
    val body: String = "",
    val icon: String = "💡",
    val color: NotionColor = NotionColor.BLUE,
    val tabs: List<TabItem> = emptyList(),
    val activeTabIndex: Int = 0,
    val columns: List<ColumnItem> = emptyList(),
    val isExpanded: Boolean = true,
    val syncGroupId: String? = null,
    val sourceNotebookId: String? = null,
    val sourceNotebookTitle: String? = null,
    val sourcePageIndex: Int? = null
)

@Serializable
data class PenPresetBundle(
    val id: String,
    val label: String,
    val toolType: String,
    val colorArgb: Long,
    val strokeWidth: Float,
    val opacity: Float,
    val pressureSensitivity: Float,
    val smoothing: Float,
    val sortOrder: Int
)

@Serializable
data class AccountPresetsPayload(
    val updatedAt: Long,
    val presets: List<PenPresetBundle>
)

@Serializable
data class SyncedBlockPayload(
    val blockType: BlockType,
    val title: String = "",
    val body: String = "",
    val icon: String = "💡",
    val color: NotionColor = NotionColor.BLUE,
    val tabs: List<TabItem> = emptyList(),
    val activeTabIndex: Int = 0,
    val columns: List<ColumnItem> = emptyList(),
    val isExpanded: Boolean = true
)

@Serializable
data class SyncedBlockRecord(
    val syncGroupId: String,
    val payload: SyncedBlockPayload,
    val updatedAt: Long
)

@Serializable
data class AccountSyncedBlocksPayload(
    val updatedAt: Long,
    val items: List<SyncedBlockRecord>
)

@Serializable
data class FolderSyncRecord(
    val id: String,
    val name: String,
    val parentFolderId: String? = null,
    val colorHex: String = "#4F46E5",
    val iconName: String = "folder",
    val isDeleted: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@Serializable
data class FoldersIndexPayload(
    val updatedAt: Long,
    val folders: List<FolderSyncRecord>,
    val orders: List<FolderOrder> = emptyList()
)

@Serializable
enum class EditorTabKind { NOTEBOOK, DOCUMENT }

@Serializable
data class TabSplitConfig(
    val secondaryId: String,
    val secondaryKind: EditorTabKind = EditorTabKind.NOTEBOOK,
    val splitRatio: Float = 0.54f,
    val swapped: Boolean = false
)

@Serializable
data class EditorTab(
    val notebookId: String,
    val lastPageIndex: Int = 0,
    val kind: EditorTabKind = EditorTabKind.NOTEBOOK,
    val split: TabSplitConfig? = null
)

@Serializable
data class EditorTabsState(
    val tabs: List<EditorTab> = emptyList(),
    val activeNotebookId: String? = null
) {
    fun openTab(
        notebookId: String,
        kind: EditorTabKind = EditorTabKind.NOTEBOOK,
        initialSplit: TabSplitConfig? = null
    ): EditorTabsState {
        val existing = tabs.any { it.notebookId == notebookId }
        val nextTabs = if (existing) tabs else tabs + EditorTab(notebookId = notebookId, kind = kind, split = initialSplit)
        return EditorTabsState(tabs = nextTabs, activeNotebookId = notebookId)
    }

    fun selectTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK): EditorTabsState {
        if (tabs.none { it.notebookId == notebookId }) return openTab(notebookId, kind)
        return copy(activeNotebookId = notebookId)
    }

    fun tabKindFor(id: String): EditorTabKind =
        tabs.firstOrNull { it.notebookId == id }?.kind ?: EditorTabKind.NOTEBOOK

    fun activeTab(): EditorTab? =
        activeNotebookId?.let { id -> tabs.firstOrNull { it.notebookId == id } } ?: tabs.lastOrNull()

    fun splitFor(tabId: String): TabSplitConfig? =
        tabs.firstOrNull { it.notebookId == tabId }?.split

    fun updateSplit(tabId: String, split: TabSplitConfig?): EditorTabsState {
        var changed = false
        val nextTabs = tabs.map { tab ->
            if (tab.notebookId == tabId && tab.split != split) {
                changed = true
                tab.copy(split = split)
            } else {
                tab
            }
        }
        return if (changed) copy(tabs = nextTabs) else this
    }

    fun updatePageIndex(notebookId: String, pageIndex: Int): EditorTabsState {
        val safePage = pageIndex.coerceAtLeast(0)
        var changed = false
        val nextTabs = tabs.map { tab ->
            if (tab.notebookId == notebookId && tab.lastPageIndex != safePage) {
                changed = true
                tab.copy(lastPageIndex = safePage)
            } else {
                tab
            }
        }
        return if (changed) copy(tabs = nextTabs) else this
    }

    fun closeTab(notebookId: String): EditorTabsState {
        val idx = tabs.indexOfFirst { it.notebookId == notebookId }
        if (idx < 0) return this
        val remaining = tabs.filterNot { it.notebookId == notebookId }
        val nextActive = when {
            remaining.isEmpty() -> null
            activeNotebookId == notebookId -> remaining[idx.coerceAtMost(remaining.lastIndex)].notebookId
            else -> activeNotebookId
        }
        return EditorTabsState(tabs = remaining, activeNotebookId = nextActive)
    }

    fun pruneMissing(validNotebookIds: Set<String>, validDocumentIds: Set<String>? = null): EditorTabsState {
        var anySplitCleared = false
        val remaining = tabs.mapNotNull { tab ->
            val tabValid = (tab.kind == EditorTabKind.NOTEBOOK && tab.notebookId in validNotebookIds) ||
                (tab.kind == EditorTabKind.DOCUMENT && (validDocumentIds == null || tab.notebookId in validDocumentIds))
            if (!tabValid) return@mapNotNull null
            val split = tab.split
            val splitValid = split == null ||
                (split.secondaryKind == EditorTabKind.NOTEBOOK && split.secondaryId in validNotebookIds) ||
                (split.secondaryKind == EditorTabKind.DOCUMENT && (validDocumentIds == null || split.secondaryId in validDocumentIds))
            if (!splitValid) {
                anySplitCleared = true
                tab.copy(split = null)
            } else {
                tab
            }
        }
        if (!anySplitCleared &&
            remaining.size == tabs.size &&
            (activeNotebookId == null || remaining.any { it.notebookId == activeNotebookId })
        ) {
            return this
        }
        val nextActive = activeNotebookId?.takeIf { id -> remaining.any { it.notebookId == id } }
            ?: remaining.lastOrNull()?.notebookId
        return EditorTabsState(tabs = remaining, activeNotebookId = nextActive)
    }

    fun pageIndexFor(notebookId: String): Int {
        return tabs.firstOrNull { it.notebookId == notebookId }?.lastPageIndex ?: 0
    }

    fun reorderTab(fromIndex: Int, toIndex: Int): EditorTabsState {
        if (fromIndex == toIndex || fromIndex !in tabs.indices || toIndex !in tabs.indices) {
            return this
        }
        val reordered = tabs.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        return copy(tabs = reordered)
    }

    fun notebooksOnly(): EditorTabsState {
        val remaining = tabs.filter { it.kind == EditorTabKind.NOTEBOOK }
        if (remaining.size == tabs.size && (activeNotebookId == null || remaining.any { it.notebookId == activeNotebookId })) {
            return this
        }
        val nextActive = activeNotebookId?.takeIf { id -> remaining.any { it.notebookId == id } }
            ?: remaining.lastOrNull()?.notebookId
        return EditorTabsState(tabs = remaining, activeNotebookId = nextActive)
    }
}

sealed interface AppClipboardItem {
    data class Selection(val content: PageContent) : AppClipboardItem
    data class CapturedImage(
        val fileName: String,
        val widthPt: Float,
        val heightPt: Float
    ) : AppClipboardItem
}

@Serializable
data class PageContent(
    val strokes: List<InkStroke> = emptyList(),
    val shapes: List<CanvasShape> = emptyList(),
    val textBoxes: List<CanvasTextBox> = emptyList(),
    val images: List<CanvasImage> = emptyList(),
    val blocks: List<CanvasBlock> = emptyList()
) {
    val isEmpty: Boolean
        get() = strokes.isEmpty() && shapes.isEmpty() && textBoxes.isEmpty() && images.isEmpty() && blocks.isEmpty()
}

object PageContentSerializer {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encode(content: PageContent): String = json.encodeToString(content)

    /** Editors and data transfers must distinguish an unreadable page from a blank page. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun decodeOrNull(raw: String): PageContent? = try {
        when {
            raw.isBlank() -> PageContent()
            PageContentStorage.isExternalRef(raw) ->
                PageContentStorage.readExternalContent(raw) { json.decodeFromStream<PageContent>(it) }
            else -> json.decodeFromString<PageContent>(raw)
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    // Legacy best-effort reads only. Never use this fallback as the basis for a write.
    fun decode(raw: String): PageContent = decodeOrNull(raw) ?: PageContent()

    /**
     * High-speed page decode: tries the binary sidecar cache ([PageBinaryCache]) first (~15 ms
     * for 96k-point pages) and falls back transparently to canonical JSON decoding, populating
     * the sidecar for future loads when the page is externalized or stroke-heavy.
     */
    fun decodeFast(pageId: String, raw: String): PageContent? {
        if (raw.isEmpty() || raw == "{}") return PageContent()
        if (PageContentStorage.isBinaryRef(raw)) return decodeOrNull(raw)
        PageBinaryCache.readIfFresh(pageId, raw)?.let { return it }
        val decoded = decodeOrNull(raw) ?: return null
        if (PageContentStorage.isExternalRef(raw) || decoded.strokes.size >= 25) {
            PageBinaryCache.write(pageId, raw, decoded)
        }
        return decoded
    }
}

@Serializable
data class PageExportBundle(
    val id: String,
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val template: String,
    val paperColorHex: String,
    val pdfPageIndex: Int?,
    val pdfFileName: String? = null,
    val content: PageContent,
    val updatedAt: Long,
    val bookmarkLabel: String? = null,
    val bookmarkColorHex: String? = null
)

@Serializable
data class NotebookExportBundle(
    val schemaVersion: Int = 1,
    val id: String,
    val title: String,
    val folderId: String?,
    val coverColorHex: String,
    val coverStyle: String,
    val defaultTemplate: String,
    val defaultPaperColorHex: String,
    val isFavorite: Boolean,
    val hasPdfBackground: Boolean,
    val pdfFileName: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val pages: List<PageExportBundle>,
    val embeddedImagesBase64: Map<String, String> = emptyMap(),
    val isDatabaseNotebook: Boolean = false
)

object PaperColorPalette {
    const val PURE_BLACK_HEX = "#000000"
    private const val LEGACY_MIDNIGHT_HEX = "#12141A"

    /** Exact Samsung Notes notebook workspace gray (`RGB(115, 115, 115)` / `#737373`). */
    const val NOTEBOOK_CANVAS_BG_ARGB: Long = 0xFF737373L
    const val NOTEBOOK_CANVAS_BG_COLOR_INT: Int = 0xFF737373.toInt()

    val options = listOf(
        "#FFFFFF" to "Pure White",
        "#FAF6EE" to "Warm Cream",
        "#F1F1EF" to "Notion Gray",
        "#FBF3DB" to "Notion Yellow",
        "#EDF3EC" to "Notion Green",
        "#E7F3F8" to "Notion Blue",
        "#F6F3F9" to "Notion Purple",
        "#FAF1F5" to "Notion Pink",
        "#FBECDD" to "Notion Orange",
        "#1E222B" to "Dark Slate",
        PURE_BLACK_HEX to "Pure Black"
    )

    /**
     * Upgrades legacy `#12141A` ("Midnight") notebook pages/defaults to true `#000000` pure black
     * so existing dark notebooks match Samsung Notes without manual page-by-page edits.
     */
    fun normalizePaperColorHex(hex: String): String {
        val trimmed = hex.trim()
        return if (trimmed.equals(LEGACY_MIDNIGHT_HEX, ignoreCase = true)) {
            PURE_BLACK_HEX
        } else {
            trimmed
        }
    }

    fun isDarkPaper(hex: String): Boolean {
        return try {
            val clean = normalizePaperColorHex(hex).removePrefix("#")
            val rgb = clean.toLong(16)
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            val luminance = 0.299 * r + 0.587 * g + 0.114 * b
            luminance < 128.0
        } catch (_: Exception) {
            false
        }
    }
}

object CoverColorPalette {
    val options = listOf(
        "#4F46E5", // Indigo
        "#0EA5E9", // Sky
        "#10B981", // Emerald
        "#F59E0B", // Amber
        "#EF4444", // Coral Red
        "#8B5CF6", // Violet
        "#EC4899", // Rose
        "#334155", // Slate
        "#78350F", // Espresso
        "#0F766E"  // Teal
    )
}

object InkColorPalette {
    // Opacity belongs to the pen, including when a color comes from a translucent mark.
    fun hex(argb: Long): String = (argb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()

    fun parseHex(text: String): Long? {
        val rgb = text.removePrefix("#")
        if (rgb.length != 6 || rgb.any { it !in "0123456789abcdefABCDEF" }) return null
        return 0xFF000000 or rgb.toLong(16)
    }

    /** Interpolate sRGB channels with the slider specifying the second color's share. */
    fun mix(first: Long, second: Long, percent: Int): Long {
        val amount = percent.coerceIn(0, 100)
        fun channel(shift: Int): Long {
            val a = (first shr shift) and 255
            val b = (second shr shift) and 255
            return ((a * (100 - amount) + b * amount + 50) / 100) shl shift
        }
        return 0xFF000000 or channel(16) or channel(8) or channel(0)
    }

    fun quickSwatches(tool: ToolType, saved: List<Long>): List<Long> {
        val defaults = if (tool == ToolType.HIGHLIGHTER) highlighterColors.take(4) else quickColors
        return if (saved.isEmpty()) defaults else (saved + defaults).distinct()
    }

    val quickColors = listOf(
        0xFF1E293B, // Graphite Black
        0xFF2563EB, // Cobalt Blue
        0xFFDC2626, // Crimson
        0xFF16A34A, // Forest Green
        0xFF7C3AED  // Royal Purple
    )

    val fullColors = listOf(
        0xFF000000, 0xFF1E293B, 0xFF475569, 0xFF94A3B8, 0xFFFFFFFF,
        0xFFDC2626, 0xFFEA580C, 0xFFD97706, 0xFFEAB308, 0xFF65A30D,
        0xFF16A34A, 0xFF0D9488, 0xFF0284C7, 0xFF2563EB, 0xFF4F46E5,
        0xFF7C3AED, 0xFF9333EA, 0xFFC026D3, 0xFFDB2777, 0xFF92400E
    )

    val highlighterColors = listOf(
        0xFFFDE047, // Sunny Yellow
        0xFF86EFAC, // Mint Green
        0xFF93C5FD, // Sky Blue
        0xFFF9A8D4, // Soft Pink
        0xFFFDBA74, // Peach Orange
        0xFFC4B5FD  // Lavender
    )
}

object PageSizes {
    // Base logical canvas coordinates (A4 portrait ratio)
    const val A4_WIDTH = 1200f
    const val A4_HEIGHT = 1697f
    const val A4_LANDSCAPE_WIDTH = 1697f
    const val A4_LANDSCAPE_HEIGHT = 1200f
    const val LETTER_WIDTH = 1200f
    const val LETTER_HEIGHT = 1553f
}
