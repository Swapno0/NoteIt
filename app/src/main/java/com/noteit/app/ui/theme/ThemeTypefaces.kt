package com.noteit.app.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.core.content.res.ResourcesCompat
import com.noteit.app.R
import com.noteit.app.model.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Bridges [ThemeMode] to cached Android [Typeface] instances for Canvas drawing
 * (Notion blocks, text boxes, paper template labels, pull-to-add pill) and PDF export.
 */
object ThemeTypefaces {
    const val FONT_TAG_SANS = "sans"
    const val FONT_TAG_JETBRAINS_MONO = "jetbrains_mono"
    const val FONT_TAG_MONOSPACE = "monospace"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    var currentThemeMode: ThemeMode = ThemeMode.DARK
        private set

    private val _fontTagFlow = MutableStateFlow(fontTagFor(currentThemeMode))
    val fontTagFlow: StateFlow<String> = _fontTagFlow.asStateFlow()

    val currentFontTag: String
        get() = fontTagFor(currentThemeMode)

    private val sansVariants = AtomicReferenceArray<Typeface?>(4)
    private val monoVariants = AtomicReferenceArray<Typeface?>(4)
    private val jetBrainsMonoVariants = AtomicReferenceArray<Typeface?>(4)
    private val cacheLock = Any()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun setThemeMode(mode: ThemeMode) {
        currentThemeMode = mode
        _fontTagFlow.value = fontTagFor(mode)
    }

    fun preload() {
        for (style in 0..3) {
            resolveSystemFamily(sansVariants, Typeface.SANS_SERIF, style)
            resolveSystemFamily(monoVariants, Typeface.MONOSPACE, style)
            resolveJetBrainsMono(style)
        }
    }

    fun fontTagFor(mode: ThemeMode): String = when (mode) {
        ThemeMode.OBSIDIAN -> FONT_TAG_JETBRAINS_MONO
        ThemeMode.CIRCUIT -> FONT_TAG_MONOSPACE
        else -> FONT_TAG_SANS
    }

    fun resolve(isBold: Boolean, isItalic: Boolean, fontTag: String = currentFontTag): Typeface {
        val style = when {
            isBold && isItalic -> Typeface.BOLD_ITALIC
            isBold -> Typeface.BOLD
            isItalic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return resolve(style, fontTag)
    }

    fun resolve(style: Int = Typeface.NORMAL, fontTag: String = currentFontTag): Typeface {
        val idx = style.coerceIn(0, 3)
        return when (fontTag) {
            FONT_TAG_JETBRAINS_MONO -> resolveJetBrainsMono(idx)
            FONT_TAG_MONOSPACE -> resolveSystemFamily(monoVariants, Typeface.MONOSPACE, idx)
            else -> resolveSystemFamily(sansVariants, Typeface.SANS_SERIF, idx)
        }
    }

    private fun resolveSystemFamily(cache: AtomicReferenceArray<Typeface?>, base: Typeface?, style: Int): Typeface {
        cache.get(style)?.let { return it }
        synchronized(cacheLock) {
            cache.get(style)?.let { return it }
            val created = Typeface.create(base, style)
            cache.set(style, created)
            return created
        }
    }

    private fun resolveJetBrainsMono(style: Int): Typeface {
        jetBrainsMonoVariants.get(style)?.let { return it }
        synchronized(cacheLock) {
            jetBrainsMonoVariants.get(style)?.let { return it }
            val ctx = appContext ?: return resolveSystemFamily(monoVariants, Typeface.MONOSPACE, style)
            val loaded = runCatching {
                when (style) {
                    Typeface.BOLD -> ResourcesCompat.getFont(ctx, R.font.jetbrains_mono_bold)
                    Typeface.ITALIC -> ResourcesCompat.getFont(ctx, R.font.jetbrains_mono_italic)
                    Typeface.BOLD_ITALIC -> {
                        val boldFace = ResourcesCompat.getFont(ctx, R.font.jetbrains_mono_bold)
                            ?: return@runCatching null
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            Typeface.create(boldFace, 700, true)
                        } else {
                            Typeface.create(boldFace, Typeface.BOLD_ITALIC)
                        }
                    }
                    else -> ResourcesCompat.getFont(ctx, R.font.jetbrains_mono_regular)
                }
            }.getOrNull()
            if (loaded != null) {
                jetBrainsMonoVariants.set(style, loaded)
                return loaded
            }
            return resolveSystemFamily(monoVariants, Typeface.MONOSPACE, style)
        }
    }
}
