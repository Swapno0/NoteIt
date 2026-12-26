package com.noteit.app.pdf

import android.graphics.RectF
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import kotlin.math.hypot

data class PdfOutlineEntry(
    val id: String,
    val title: String,
    val pdfFileName: String,
    val pdfPageIndex: Int,
    val notebookPageIndex: Int?,
    val depth: Int,
    val children: List<PdfOutlineEntry> = emptyList()
)

data class PdfFlatOutlineRow(
    val entry: PdfOutlineEntry,
    val hasChildren: Boolean,
    val isExpanded: Boolean
)

data class PdfPageLinkTarget(
    val boundsNorm: RectF,
    val destPdfPageIndex: Int?,
    val uri: String?
)

/**
 * Pure-Kotlin helpers for PDF table-of-contents flattening, active chapter tracking,
 * PDF-page-to-notebook mapping, external URI sanitization, and link hit-testing.
 */
object PdfNavigationHelper {

    fun mapPdfPageToNotebookIndex(
        pages: List<PageEntity>,
        fallbackPdfFileName: String?,
        pdfFileName: String,
        pdfPageIndex: Int
    ): Int? {
        if (pdfPageIndex < 0) return null
        for (i in pages.indices) {
            val page = pages[i]
            if (page.pdfPageIndex == pdfPageIndex && page.effectivePdfFileName(fallbackPdfFileName) == pdfFileName) {
                return i
            }
        }
        return null
    }

    fun flattenOutline(
        roots: List<PdfOutlineEntry>,
        expandedIds: Set<String>,
        filterQuery: String = ""
    ): List<PdfFlatOutlineRow> {
        val trimmed = filterQuery.trim()
        val hasFilter = trimmed.isNotEmpty()
        val out = ArrayList<PdfFlatOutlineRow>()

        fun appendAll(entries: List<PdfOutlineEntry>) {
            for (entry in entries) {
                val hasChildren = entry.children.isNotEmpty()
                val expanded = entry.id in expandedIds
                out.add(PdfFlatOutlineRow(entry = entry, hasChildren = hasChildren, isExpanded = expanded))
                if (hasChildren && expanded) {
                    appendAll(entry.children)
                }
            }
        }

        fun appendFiltered(entry: PdfOutlineEntry): Boolean {
            val selfMatches = entry.title.contains(trimmed, ignoreCase = true)
            val matchingChildren = ArrayList<PdfOutlineEntry>()
            for (child in entry.children) {
                if (subtreeMatches(child, trimmed)) {
                    matchingChildren.add(child)
                }
            }
            if (!selfMatches && matchingChildren.isEmpty()) return false
            val hasChildren = entry.children.isNotEmpty()
            val showChildren = if (hasChildren) {
                if (matchingChildren.isNotEmpty()) matchingChildren else emptyList()
            } else emptyList()
            out.add(
                PdfFlatOutlineRow(
                    entry = entry,
                    hasChildren = hasChildren,
                    isExpanded = showChildren.isNotEmpty()
                )
            )
            for (child in showChildren) {
                appendFiltered(child)
            }
            return true
        }

        if (!hasFilter) {
            appendAll(roots)
        } else {
            for (root in roots) {
                appendFiltered(root)
            }
        }
        return out
    }

    private fun subtreeMatches(entry: PdfOutlineEntry, query: String): Boolean {
        if (entry.title.contains(query, ignoreCase = true)) return true
        for (child in entry.children) {
            if (subtreeMatches(child, query)) return true
        }
        return false
    }

    fun findActiveOutlineId(
        roots: List<PdfOutlineEntry>,
        currentNotebookPageIndex: Int
    ): String? {
        var bestId: String? = null
        var bestPage = Int.MIN_VALUE
        var bestDepth = Int.MIN_VALUE

        fun visit(entries: List<PdfOutlineEntry>) {
            for (entry in entries) {
                val pageIdx = entry.notebookPageIndex
                if (pageIdx != null && pageIdx <= currentNotebookPageIndex) {
                    if (pageIdx > bestPage || (pageIdx == bestPage && entry.depth >= bestDepth)) {
                        bestPage = pageIdx
                        bestDepth = entry.depth
                        bestId = entry.id
                    }
                }
                if (entry.children.isNotEmpty()) {
                    visit(entry.children)
                }
            }
        }

        visit(roots)
        return bestId
    }

    /**
     * Finds ancestor entry IDs along the path to [targetId] so opening the TOC can auto-expand
     * the chapter containing the current page.
     */
    fun findAncestorIds(
        roots: List<PdfOutlineEntry>,
        targetId: String
    ): Set<String> {
        val path = ArrayList<String>()
        fun dfs(entries: List<PdfOutlineEntry>): Boolean {
            for (entry in entries) {
                if (entry.id == targetId) return true
                path.add(entry.id)
                if (entry.children.isNotEmpty() && dfs(entry.children)) {
                    return true
                }
                path.removeAt(path.lastIndex)
            }
            return false
        }
        return if (dfs(roots)) path.toHashSet() else emptySet()
    }

    fun normalizeExternalUri(rawUri: String?): String? {
        if (rawUri == null) return null
        val cleaned = rawUri.substringBefore('\u0000').trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()
        return when {
            lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower.startsWith("mailto:") -> cleaned
            lower.startsWith("www.") -> "https://$cleaned"
            else -> null
        }
    }

    fun hitTestPdfLink(
        links: List<PdfPageLinkTarget>,
        normX: Float,
        normY: Float,
        pad: Float = 0.008f
    ): PdfPageLinkTarget? {
        if (links.isEmpty()) return null
        var exactHit: PdfPageLinkTarget? = null
        var exactArea = Float.POSITIVE_INFINITY
        for (link in links) {
            val r = link.boundsNorm
            if (normX in r.left..r.right && normY in r.top..r.bottom) {
                val area = (r.right - r.left).coerceAtLeast(0f) * (r.bottom - r.top).coerceAtLeast(0f)
                if (area < exactArea) {
                    exactArea = area
                    exactHit = link
                }
            }
        }
        if (exactHit != null) return exactHit

        var paddedHit: PdfPageLinkTarget? = null
        var bestDist = Float.POSITIVE_INFINITY
        var bestArea = Float.POSITIVE_INFINITY
        for (link in links) {
            val r = link.boundsNorm
            val left = r.left - pad
            val top = r.top - pad
            val right = r.right + pad
            val bottom = r.bottom + pad
            if (normX in left..right && normY in top..bottom) {
                val cx = (r.left + r.right) * 0.5f
                val cy = (r.top + r.bottom) * 0.5f
                val dist = hypot(normX - cx, normY - cy)
                val area = (r.right - r.left).coerceAtLeast(0f) * (r.bottom - r.top).coerceAtLeast(0f)
                if (dist < bestDist - 1e-5f || (kotlin.math.abs(dist - bestDist) <= 1e-5f && area < bestArea)) {
                    bestDist = dist
                    bestArea = area
                    paddedHit = link
                }
            }
        }
        return paddedHit
    }
}
