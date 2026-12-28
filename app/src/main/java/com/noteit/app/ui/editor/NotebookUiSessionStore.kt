package com.noteit.app.ui.editor

import android.content.Context
import android.content.SharedPreferences
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.model.EraserMode
import com.noteit.app.model.ShapeType
import com.noteit.app.model.ToolType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight, strictly local per-notebook UI session state (never synced to Drive).
 * Remembers last viewed page, zoom level, and active pen/tool settings per notebook.
 */
@Serializable
data class NotebookUiSession(
    val lastPageIndex: Int = 0,
    val zoomPercent: Int = 100,
    val toolType: String? = null,
    val colorArgb: Long? = null,
    val strokeWidth: Float? = null,
    val opacity: Float? = null,
    val pressureSensitivity: Float? = null,
    val smoothing: Float? = null,
    val eraserMode: String? = null,
    val eraserRadius: Float? = null,
    val eraseHighlighterOnly: Boolean? = null,
    val shapeType: String? = null,
    val shapeFillEnabled: Boolean? = null,
    val shapeDashed: Boolean? = null,
    val stylePen: String? = null
)

internal object NotebookUiSessionCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    const val MIN_ZOOM_PERCENT = 60
    const val MAX_ZOOM_PERCENT = 500

    fun clampZoomPercent(percent: Int): Int = percent.coerceIn(MIN_ZOOM_PERCENT, MAX_ZOOM_PERCENT)

    fun applyToToolConfig(
        base: CanvasToolConfig,
        saved: NotebookUiSession,
        allowedTools: Set<ToolType>? = null,
        fallbackTool: ToolType? = null
    ): CanvasToolConfig {
        val parsedTool = saved.toolType?.let { raw ->
            runCatching { ToolType.valueOf(raw) }.getOrNull()
        }
        val resolvedTool = when {
            parsedTool == null -> fallbackTool ?: base.toolType
            allowedTools != null && parsedTool !in allowedTools -> fallbackTool ?: base.toolType
            else -> parsedTool
        }
        val resolvedEraserMode = saved.eraserMode?.let { raw ->
            runCatching { EraserMode.valueOf(raw) }.getOrNull()
        } ?: base.eraserMode
        val resolvedShapeType = saved.shapeType?.let { raw ->
            runCatching { ShapeType.valueOf(raw) }.getOrNull()
        } ?: base.shapeType

        return base.copy(
            toolType = resolvedTool,
            stylePen = ToolType.entries.firstOrNull { it.isInkPen && it.name == saved.stylePen } ?: base.stylePen,
            colorArgb = saved.colorArgb ?: base.colorArgb,
            strokeWidth = saved.strokeWidth?.takeIf { it.isFinite() && it > 0f } ?: base.strokeWidth,
            opacity = saved.opacity?.takeIf { it.isFinite() }?.coerceIn(0.05f, 1f) ?: base.opacity,
            pressureSensitivity = saved.pressureSensitivity?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                ?: base.pressureSensitivity,
            smoothing = saved.smoothing?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: base.smoothing,
            eraserMode = resolvedEraserMode,
            eraserRadius = saved.eraserRadius?.takeIf { it.isFinite() && it > 0f } ?: base.eraserRadius,
            eraseHighlighterOnly = saved.eraseHighlighterOnly ?: base.eraseHighlighterOnly,
            shapeType = resolvedShapeType,
            shapeFillEnabled = saved.shapeFillEnabled ?: base.shapeFillEnabled,
            shapeDashed = saved.shapeDashed ?: base.shapeDashed
        )
    }

    fun withToolConfig(existing: NotebookUiSession, config: CanvasToolConfig): NotebookUiSession {
        return existing.copy(
            toolType = config.toolType.name,
            stylePen = config.stylePen.name,
            colorArgb = config.colorArgb,
            strokeWidth = config.strokeWidth,
            opacity = config.opacity,
            pressureSensitivity = config.pressureSensitivity,
            smoothing = config.smoothing,
            eraserMode = config.eraserMode.name,
            eraserRadius = config.eraserRadius,
            eraseHighlighterOnly = config.eraseHighlighterOnly,
            shapeType = config.shapeType.name,
            shapeFillEnabled = config.shapeFillEnabled,
            shapeDashed = config.shapeDashed
        )
    }

    fun encode(session: NotebookUiSession): String = json.encodeToString(session)

    fun decodeOrNull(raw: String?): NotebookUiSession? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<NotebookUiSession>(raw) }.getOrNull()
    }

    fun encodeMap(map: Map<String, NotebookUiSession>): String = json.encodeToString(map)

    fun decodeMap(raw: String?): Map<String, NotebookUiSession> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, NotebookUiSession>>(raw) }.getOrDefault(emptyMap())
    }
}

class NotebookUiSessionStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cache = ConcurrentHashMap<String, NotebookUiSession>()

    init {
        for ((key, value) in prefs.all) {
            if (!key.startsWith(KEY_PREFIX)) continue
            val notebookId = key.removePrefix(KEY_PREFIX)
            val decoded = NotebookUiSessionCodec.decodeOrNull(value as? String)
            if (decoded != null) {
                cache[notebookId] = decoded
            }
        }
    }

    fun get(notebookId: String): NotebookUiSession {
        return cache[notebookId] ?: NotebookUiSession()
    }

    fun updatePageIndex(notebookId: String, pageIndex: Int) {
        val safePage = pageIndex.coerceAtLeast(0)
        update(notebookId) { current ->
            if (current.lastPageIndex == safePage) current
            else current.copy(lastPageIndex = safePage)
        }
    }

    fun updateZoomPercent(notebookId: String, zoomPercent: Int) {
        val clamped = NotebookUiSessionCodec.clampZoomPercent(zoomPercent)
        update(notebookId) { current ->
            if (current.zoomPercent == clamped) current
            else current.copy(zoomPercent = clamped)
        }
    }

    fun updateToolConfig(notebookId: String, config: CanvasToolConfig) {
        update(notebookId) { current ->
            NotebookUiSessionCodec.withToolConfig(current, config)
        }
    }

    private fun update(notebookId: String, transform: (NotebookUiSession) -> NotebookUiSession) {
        if (notebookId.isBlank()) return
        val next = synchronized(this) {
            val prev = cache[notebookId] ?: NotebookUiSession()
            val updated = transform(prev)
            if (updated == prev) return
            cache[notebookId] = updated
            updated
        }
        prefs.edit().putString("$KEY_PREFIX$notebookId", NotebookUiSessionCodec.encode(next)).apply()
    }

    companion object {
        private const val PREFS_NAME = "noteit_notebook_ui_session"
        private const val KEY_PREFIX = "nb_"
    }
}
