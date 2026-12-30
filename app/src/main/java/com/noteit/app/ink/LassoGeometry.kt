package com.noteit.app.ink

import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.BlockType
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class SelectionSet(
    val strokeIds: Set<String> = emptySet(),
    val shapeIds: Set<String> = emptySet(),
    val textBoxIds: Set<String> = emptySet(),
    val imageIds: Set<String> = emptySet(),
    val blockIds: Set<String> = emptySet()
) {
    val isEmpty: Boolean
        get() = strokeIds.isEmpty() && shapeIds.isEmpty() && textBoxIds.isEmpty() && imageIds.isEmpty() && blockIds.isEmpty()

    val totalCount: Int
        get() = strokeIds.size + shapeIds.size + textBoxIds.size + imageIds.size + blockIds.size
}

data class BoundingBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float, padding: Float = 0f): Boolean {
        return x >= left - padding && x <= right + padding && y >= top - padding && y <= bottom + padding
    }
}

object LassoGeometry {

    /**
     * Standard ray-casting point-in-polygon check.
     */
    fun fitCapturedImageBounds(
        srcWidthPt: Float,
        srcHeightPt: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        centerNormX: Float = 0.5f,
        centerNormY: Float = 0.42f
    ): BoundingBox {
        val safeSrcW = srcWidthPt.coerceAtLeast(24f)
        val safeSrcH = srcHeightPt.coerceAtLeast(24f)
        val maxW = (pageWidthPt * 0.75f).coerceAtLeast(40f)
        val maxH = (pageHeightPt * 0.75f).coerceAtLeast(40f)
        var scale = 1f
        if (safeSrcW > maxW || safeSrcH > maxH) {
            scale = min(maxW / safeSrcW, maxH / safeSrcH)
        } else if (safeSrcW < 120f && safeSrcH < 120f) {
            val targetMin = 120f
            scale = min(max(targetMin / safeSrcW, targetMin / safeSrcH), min(maxW / safeSrcW, maxH / safeSrcH))
        }
        val w = (safeSrcW * scale).coerceAtMost(maxW)
        val h = (safeSrcH * scale).coerceAtMost(maxH)
        val cx = centerNormX.coerceIn(0.05f, 0.95f) * pageWidthPt
        val cy = centerNormY.coerceIn(0.05f, 0.95f) * pageHeightPt
        val left = (cx - w * 0.5f).coerceIn(24f, (pageWidthPt - w - 24f).coerceAtLeast(24f))
        val top = (cy - h * 0.5f).coerceIn(24f, (pageHeightPt - h - 24f).coerceAtLeast(24f))
        return BoundingBox(left, top, left + w, top + h)
    }

    fun isPointInPolygon(x: Float, y: Float, polygon: List<Pair<Float, Float>>): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val xi = polygon[i].first
            val yi = polygon[i].second
            val xj = polygon[j].first
            val yj = polygon[j].second

            val intersects = ((yi > y) != (yj > y)) &&
                (x < (xj - xi) * (y - yi) / ((yj - yi).takeIf { it != 0f } ?: 0.0001f) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    fun findSelectedIds(content: PageContent, polygon: List<Pair<Float, Float>>): SelectionSet {
        if (polygon.size < 3) return SelectionSet()

        var polyMinX = polygon[0].first
        var polyMaxX = polyMinX
        var polyMinY = polygon[0].second
        var polyMaxY = polyMinY
        for (i in 1 until polygon.size) {
            val pt = polygon[i]
            if (pt.first < polyMinX) polyMinX = pt.first
            if (pt.first > polyMaxX) polyMaxX = pt.first
            if (pt.second < polyMinY) polyMinY = pt.second
            if (pt.second > polyMaxY) polyMaxY = pt.second
        }

        val selectedStrokes = content.strokes.filter { stroke ->
            val pts = stroke.points
            if (pts.isEmpty()) return@filter false
            val compact = pts as? com.noteit.app.model.CompactStrokePointList
            if (compact != null && compact.hasBounds()) {
                if (compact.boundsRight < polyMinX || compact.boundsLeft > polyMaxX ||
                    compact.boundsBottom < polyMinY || compact.boundsTop > polyMaxY
                ) {
                    return@filter false
                }
            }
            pts.any { p ->
                p.x in polyMinX..polyMaxX && p.y in polyMinY..polyMaxY &&
                    isPointInPolygon(p.x, p.y, polygon)
            }
        }.map { it.id }.toSet()

        val selectedShapes = content.shapes.filter { shape ->
            val cx = (shape.startX + shape.endX) * 0.5f
            val cy = (shape.startY + shape.endY) * 0.5f
            isPointInPolygon(cx, cy, polygon) ||
                isPointInPolygon(shape.startX, shape.startY, polygon) ||
                isPointInPolygon(shape.endX, shape.endY, polygon)
        }.map { it.id }.toSet()

        val selectedText = content.textBoxes.filter { box ->
            val cx = box.x + box.width * 0.5f
            val cy = box.y + box.fontSizeSp * 0.8f
            isPointInPolygon(cx, cy, polygon) || isPointInPolygon(box.x, box.y, polygon)
        }.map { it.id }.toSet()

        val selectedImages = content.images.filter { img ->
            val cx = img.x + img.width * 0.5f
            val cy = img.y + img.height * 0.5f
            val right = img.x + img.width
            val bottom = img.y + img.height
            isPointInPolygon(cx, cy, polygon) ||
                isPointInPolygon(img.x, img.y, polygon) ||
                isPointInPolygon(right, img.y, polygon) ||
                isPointInPolygon(img.x, bottom, polygon) ||
                isPointInPolygon(right, bottom, polygon)
        }.map { it.id }.toSet()

        val selectedBlocks = content.blocks.filter { b ->
            val h = effectiveBlockHeight(b)
            val cx = b.x + b.width * 0.5f
            val cy = b.y + h * 0.5f
            isPointInPolygon(cx, cy, polygon) || isPointInPolygon(b.x, b.y, polygon)
        }.map { it.id }.toSet()

        return SelectionSet(selectedStrokes, selectedShapes, selectedText, selectedImages, selectedBlocks)
    }

    fun effectiveBlockHeight(block: CanvasBlock): Float {
        return if (block.blockType == BlockType.TOGGLE && !block.isExpanded) 62f else block.height
    }

    fun hitTestBlock(blocks: List<CanvasBlock>, x: Float, y: Float): CanvasBlock? {
        return blocks.lastOrNull { b ->
            val h = effectiveBlockHeight(b)
            x in b.x..(b.x + b.width) && y in b.y..(b.y + h)
        }
    }

    fun hitTestImage(images: List<CanvasImage>, x: Float, y: Float): CanvasImage? {
        return images.lastOrNull { img ->
            x in img.x..(img.x + img.width) && y in img.y..(img.y + img.height)
        }
    }

    /**
     * Resizes [image] proportionally from corner [corner] (`0=TL, 1=TR, 2=BL, 3=BR`),
     * anchoring the opposite corner and clamping safely inside `[0..pageWidth, 0..pageHeight]`.
     */
    fun resizeImageFromCorner(
        image: CanvasImage,
        corner: Int,
        pointerX: Float,
        pointerY: Float,
        pageWidth: Float,
        pageHeight: Float,
        minSide: Float = 48f
    ): CanvasImage {
        val safeW = image.width.coerceAtLeast(1f)
        val safeH = image.height.coerceAtLeast(1f)
        val aspect = safeW / safeH

        val anchorX = if (corner == 0 || corner == 2) image.x + image.width else image.x
        val anchorY = if (corner == 0 || corner == 1) image.y + image.height else image.y
        val clampedPx = pointerX.coerceIn(0f, pageWidth)
        val clampedPy = pointerY.coerceIn(0f, pageHeight)

        val rawW = if (corner == 0 || corner == 2) anchorX - clampedPx else clampedPx - anchorX
        val rawH = if (corner == 0 || corner == 1) anchorY - clampedPy else clampedPy - anchorY

        val maxW = (if (corner == 0 || corner == 2) anchorX else pageWidth - anchorX).coerceAtLeast(minSide)
        val maxH = (if (corner == 0 || corner == 1) anchorY else pageHeight - anchorY).coerceAtLeast(minSide)

        // Fit proportionally using whichever axis grew more relative to original size
        val scaleFromW = rawW / safeW
        val scaleFromH = rawH / safeH
        var scale = max(scaleFromW, scaleFromH)

        val minScale = max(minSide / safeW, minSide / safeH)
        val maxScale = min(maxW / safeW, maxH / safeH)
        scale = if (maxScale >= minScale) scale.coerceIn(minScale, maxScale) else maxScale.coerceAtLeast(0.1f)

        val newW = (safeW * scale).coerceAtLeast(1f)
        val newH = (safeH * scale).coerceAtLeast(1f)
        // Guard against drift
        val finalW = min(newW, maxW)
        val finalH = min(finalW / aspect, maxH).coerceAtLeast(1f)
        val correctedW = (finalH * aspect).coerceAtMost(maxW)

        val newX = if (corner == 0 || corner == 2) anchorX - correctedW else anchorX
        val newY = if (corner == 0 || corner == 1) anchorY - finalH else anchorY
        return image.copy(
            x = newX.coerceIn(0f, (pageWidth - correctedW).coerceAtLeast(0f)),
            y = newY.coerceIn(0f, (pageHeight - finalH).coerceAtLeast(0f)),
            width = correctedW,
            height = finalH
        )
    }

    fun hitTestTabHeaderIndex(block: CanvasBlock, x: Float, y: Float): Int? {
        if (block.blockType != BlockType.TABS || block.tabs.isEmpty()) return null
        if (y !in block.y..(block.y + 58f)) return null
        if (x !in block.x..(block.x + block.width)) return null
        val tabWidth = block.width / block.tabs.size.toFloat()
        val idx = ((x - block.x) / tabWidth).toInt()
        return idx.coerceIn(0, block.tabs.lastIndex)
    }

    fun isToggleHeaderHit(block: CanvasBlock, x: Float, y: Float): Boolean {
        if (block.blockType != BlockType.TOGGLE) return false
        return x in block.x..(block.x + block.width) && y in block.y..(block.y + 62f)
    }

    fun isReferenceLinkBadgeHit(block: CanvasBlock, x: Float, y: Float): Boolean {
        if (block.sourceNotebookId.isNullOrBlank()) return false
        val badgeLeft = (block.x + block.width - 250f).coerceAtLeast(block.x)
        val badgeRight = block.x + block.width
        return x in badgeLeft..badgeRight && y in block.y..(block.y + 44f)
    }

    fun hitTestText(boxes: List<CanvasTextBox>, x: Float, y: Float): CanvasTextBox? =
        boxes.lastOrNull { tb ->
            val height = max(60f, (1 + tb.text.count { it == '\n' }) * tb.fontSizeSp * 1.4f + 20f)
            x in (tb.x - 16f)..(tb.x + tb.width + 16f) && y in (tb.y - 16f)..(tb.y + height)
        }

    /** A null selection measures the whole clipboard without building a set of all IDs. */
    fun computeSelectionBounds(content: PageContent, selection: SelectionSet? = null): BoundingBox? {
        if (selection?.isEmpty == true) return null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        fun expand(x: Float, y: Float) {
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }

        for (s in content.strokes) {
            if (selection != null && s.id !in selection.strokeIds) continue
            val pad = s.strokeWidth * 0.5f + 4f
            s.points.forEach { p ->
                expand(p.x - pad, p.y - pad)
                expand(p.x + pad, p.y + pad)
            }
        }
        for (sh in content.shapes) {
            if (selection != null && sh.id !in selection.shapeIds) continue
            expand(min(sh.startX, sh.endX) - sh.strokeWidth, min(sh.startY, sh.endY) - sh.strokeWidth)
            expand(max(sh.startX, sh.endX) + sh.strokeWidth, max(sh.startY, sh.endY) + sh.strokeWidth)
        }
        for (tb in content.textBoxes) {
            if (selection != null && tb.id !in selection.textBoxIds) continue
            val estimatedH = max(tb.fontSizeSp * 1.6f, tb.text.lines().size * tb.fontSizeSp * 1.35f)
            expand(tb.x, tb.y)
            expand(tb.x + tb.width, tb.y + estimatedH)
        }
        for (img in content.images) {
            if (selection != null && img.id !in selection.imageIds) continue
            expand(img.x, img.y)
            expand(img.x + img.width, img.y + img.height)
        }
        for (b in content.blocks) {
            if (selection != null && b.id !in selection.blockIds) continue
            expand(b.x, b.y)
            expand(b.x + b.width, b.y + effectiveBlockHeight(b))
        }

        return if (minX.isFinite() && maxX.isFinite()) {
            BoundingBox(minX - 10f, minY - 10f, maxX + 10f, maxY + 10f)
        } else null
    }

    fun pointToSegmentDistance(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq < 0.0001f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot(px - projX, py - projY)
    }

    fun hitTestStroke(stroke: InkStroke, x: Float, y: Float, radius: Float): Boolean {
        val pts = stroke.points
        if (pts.isEmpty()) return false
        val hitRadius = radius + stroke.strokeWidth * 0.5f
        if (pts.size == 1) {
            return hypot(pts[0].x - x, pts[0].y - y) <= hitRadius
        }
        // Fast AABB rejection check before walking individual segments
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in pts) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        if (x < minX - hitRadius || x > maxX + hitRadius || y < minY - hitRadius || y > maxY + hitRadius) {
            return false
        }
        for (i in 1 until pts.size) {
            val d = pointToSegmentDistance(x, y, pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y)
            if (d <= hitRadius) return true
        }
        return false
    }

    fun hitTestShape(shape: CanvasShape, x: Float, y: Float, radius: Float): Boolean {
        val left = min(shape.startX, shape.endX) - radius - shape.strokeWidth
        val right = max(shape.startX, shape.endX) + radius + shape.strokeWidth
        val top = min(shape.startY, shape.endY) - radius - shape.strokeWidth
        val bottom = max(shape.startY, shape.endY) + radius + shape.strokeWidth
        return x in left..right && y in top..bottom
    }

    /**
     * Removes points of [stroke] falling within [radius] of (x, y) and splits the
     * surviving segments into separate sub-strokes with fresh IDs.
     */
    fun eraseStrokePartially(stroke: InkStroke, x: Float, y: Float, radius: Float): List<InkStroke> {
        val pts = stroke.points
        if (pts.isEmpty()) return emptyList()
        val hitRadius = radius + stroke.strokeWidth * 0.45f

        val inside = BooleanArray(pts.size) { i ->
            hypot(pts[i].x - x, pts[i].y - y) <= hitRadius
        }
        if (inside.none { it }) {
            // Also check segments in case eraser jumped across a long straight segment
            val hitsSegment = (1 until pts.size).any { i ->
                pointToSegmentDistance(x, y, pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y) <= hitRadius
            }
            if (!hitsSegment) return listOf(stroke)
            // Split at closest segment
            val out = mutableListOf<InkStroke>()
            val current = mutableListOf<com.noteit.app.model.StrokePoint>()
            for (i in pts.indices) {
                if (i > 0 && pointToSegmentDistance(x, y, pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y) <= hitRadius) {
                    if (current.size >= 2) {
                        out.add(
                            stroke.copy(
                                id = UUID.randomUUID().toString(),
                                points = current.toList(),
                                inkInputBatchBase64 = null,
                                inkMeshBase64 = null
                            )
                        )
                    }
                    current.clear()
                }
                current.add(pts[i])
            }
            if (current.size >= 2) {
                out.add(
                    stroke.copy(
                        id = UUID.randomUUID().toString(),
                        points = current.toList(),
                        inkInputBatchBase64 = null,
                        inkMeshBase64 = null
                    )
                )
            }
            return out
        }

        val chunks = mutableListOf<List<com.noteit.app.model.StrokePoint>>()
        var current = mutableListOf<com.noteit.app.model.StrokePoint>()
        for (i in pts.indices) {
            if (!inside[i]) {
                current.add(pts[i])
            } else {
                if (current.size >= 2) chunks.add(current.toList())
                current = mutableListOf()
            }
        }
        if (current.size >= 2) chunks.add(current.toList())

        return chunks.map { chunk ->
            stroke.copy(
                id = UUID.randomUUID().toString(),
                points = chunk,
                inkInputBatchBase64 = null,
                inkMeshBase64 = null
            )
        }
    }

    fun transformSelection(
        content: PageContent,
        selection: SelectionSet,
        dx: Float = 0f,
        dy: Float = 0f,
        scale: Float = 1f,
        pivotX: Float = 0f,
        pivotY: Float = 0f,
        recolorArgb: Long? = null
    ): PageContent {
        val safeScale = scale.coerceIn(0.2f, 5f)
        val geometryChanged = dx != 0f || dy != 0f || safeScale != 1f
        val newStrokes = content.strokes.map { s ->
            if (s.id in selection.strokeIds) {
                s.copy(
                    colorArgb = recolorArgb ?: s.colorArgb,
                    strokeWidth = (s.strokeWidth * safeScale).coerceIn(1f, 80f),
                    points = if (geometryChanged) {
                        s.points.map { p ->
                            p.copy(
                                x = pivotX + (p.x - pivotX) * safeScale + dx,
                                y = pivotY + (p.y - pivotY) * safeScale + dy
                            )
                        }
                    } else {
                        s.points
                    },
                    inkInputBatchBase64 = if (geometryChanged) null else s.inkInputBatchBase64,
                    inkMeshBase64 = if (geometryChanged) null else s.inkMeshBase64
                )
            } else s
        }
        val newShapes = content.shapes.map { sh ->
            if (sh.id in selection.shapeIds) {
                sh.copy(
                    strokeColorArgb = recolorArgb ?: sh.strokeColorArgb,
                    strokeWidth = (sh.strokeWidth * safeScale).coerceIn(1f, 40f),
                    startX = pivotX + (sh.startX - pivotX) * safeScale + dx,
                    startY = pivotY + (sh.startY - pivotY) * safeScale + dy,
                    endX = pivotX + (sh.endX - pivotX) * safeScale + dx,
                    endY = pivotY + (sh.endY - pivotY) * safeScale + dy
                )
            } else sh
        }
        val newText = content.textBoxes.map { tb ->
            if (tb.id in selection.textBoxIds) {
                tb.copy(
                    colorArgb = recolorArgb ?: tb.colorArgb,
                    x = pivotX + (tb.x - pivotX) * safeScale + dx,
                    y = pivotY + (tb.y - pivotY) * safeScale + dy,
                    width = (tb.width * safeScale).coerceAtLeast(80f),
                    fontSizeSp = (tb.fontSizeSp * safeScale).coerceIn(10f, 96f)
                )
            } else tb
        }
        val newImages = content.images.map { img ->
            if (img.id in selection.imageIds) {
                img.copy(
                    x = pivotX + (img.x - pivotX) * safeScale + dx,
                    y = pivotY + (img.y - pivotY) * safeScale + dy,
                    width = (img.width * safeScale).coerceAtLeast(40f),
                    height = (img.height * safeScale).coerceAtLeast(40f)
                )
            } else img
        }
        val newBlocks = content.blocks.map { b ->
            if (b.id in selection.blockIds) {
                b.copy(
                    x = pivotX + (b.x - pivotX) * safeScale + dx,
                    y = pivotY + (b.y - pivotY) * safeScale + dy,
                    width = (b.width * safeScale).coerceAtLeast(160f),
                    height = (b.height * safeScale).coerceAtLeast(64f)
                )
            } else b
        }
        return PageContent(newStrokes, newShapes, newText, newImages, newBlocks)
    }

    fun deleteSelection(content: PageContent, selection: SelectionSet): PageContent {
        return PageContent(
            strokes = content.strokes.filterNot { it.id in selection.strokeIds },
            shapes = content.shapes.filterNot { it.id in selection.shapeIds },
            textBoxes = content.textBoxes.filterNot { it.id in selection.textBoxIds },
            images = content.images.filterNot { it.id in selection.imageIds },
            blocks = content.blocks.filterNot { it.id in selection.blockIds }
        )
    }

    fun duplicateSelection(content: PageContent, selection: SelectionSet, offsetX: Float = 28f, offsetY: Float = 28f): Pair<PageContent, SelectionSet> {
        val dupStrokes = content.strokes.filter { it.id in selection.strokeIds }.map { s ->
            s.copy(
                id = UUID.randomUUID().toString(),
                points = s.points.map { p -> p.copy(x = p.x + offsetX, y = p.y + offsetY) },
                inkInputBatchBase64 = null,
                inkMeshBase64 = null
            )
        }
        val dupShapes = content.shapes.filter { it.id in selection.shapeIds }.map { sh ->
            sh.copy(
                id = UUID.randomUUID().toString(),
                startX = sh.startX + offsetX,
                startY = sh.startY + offsetY,
                endX = sh.endX + offsetX,
                endY = sh.endY + offsetY
            )
        }
        val dupText = content.textBoxes.filter { it.id in selection.textBoxIds }.map { tb ->
            tb.copy(id = UUID.randomUUID().toString(), x = tb.x + offsetX, y = tb.y + offsetY)
        }
        val dupImages = content.images.filter { it.id in selection.imageIds }.map { img ->
            img.copy(id = UUID.randomUUID().toString(), x = img.x + offsetX, y = img.y + offsetY)
        }
        val dupBlocks = content.blocks.filter { it.id in selection.blockIds }.map { b ->
            b.copy(id = UUID.randomUUID().toString(), x = b.x + offsetX, y = b.y + offsetY)
        }

        val updated = PageContent(
            strokes = content.strokes + dupStrokes,
            shapes = content.shapes + dupShapes,
            textBoxes = content.textBoxes + dupText,
            images = content.images + dupImages,
            blocks = content.blocks + dupBlocks
        )
        val newSel = SelectionSet(
            strokeIds = dupStrokes.map { it.id }.toSet(),
            shapeIds = dupShapes.map { it.id }.toSet(),
            textBoxIds = dupText.map { it.id }.toSet(),
            imageIds = dupImages.map { it.id }.toSet(),
            blockIds = dupBlocks.map { it.id }.toSet()
        )
        return updated to newSel
    }

    fun extractClipboard(content: PageContent, selection: SelectionSet): PageContent {
        return PageContent(
            strokes = content.strokes.filter { it.id in selection.strokeIds },
            shapes = content.shapes.filter { it.id in selection.shapeIds },
            textBoxes = content.textBoxes.filter { it.id in selection.textBoxIds },
            images = content.images.filter { it.id in selection.imageIds },
            blocks = content.blocks.filter { it.id in selection.blockIds }
        )
    }

    fun pasteClipboard(target: PageContent, clipboard: PageContent, offsetX: Float = 24f, offsetY: Float = 24f): Pair<PageContent, SelectionSet> {
        val pastedStrokes: List<InkStroke> = clipboard.strokes.map { s ->
            s.copy(
                id = UUID.randomUUID().toString(),
                points = s.points.map { it.copy(x = it.x + offsetX, y = it.y + offsetY) },
                inkInputBatchBase64 = null,
                inkMeshBase64 = null
            )
        }
        val pastedShapes: List<CanvasShape> = clipboard.shapes.map { sh ->
            sh.copy(
                id = UUID.randomUUID().toString(),
                startX = sh.startX + offsetX,
                startY = sh.startY + offsetY,
                endX = sh.endX + offsetX,
                endY = sh.endY + offsetY
            )
        }
        val pastedText: List<CanvasTextBox> = clipboard.textBoxes.map { tb ->
            tb.copy(id = UUID.randomUUID().toString(), x = tb.x + offsetX, y = tb.y + offsetY)
        }
        val pastedImages: List<CanvasImage> = clipboard.images.map { img ->
            img.copy(id = UUID.randomUUID().toString(), x = img.x + offsetX, y = img.y + offsetY)
        }
        val pastedBlocks: List<CanvasBlock> = clipboard.blocks.map { b ->
            b.copy(id = UUID.randomUUID().toString(), x = b.x + offsetX, y = b.y + offsetY)
        }
        return PageContent(
            strokes = target.strokes + pastedStrokes,
            shapes = target.shapes + pastedShapes,
            textBoxes = target.textBoxes + pastedText,
            images = target.images + pastedImages,
            blocks = target.blocks + pastedBlocks
        ) to SelectionSet(
            strokeIds = pastedStrokes.map { it.id }.toSet(),
            shapeIds = pastedShapes.map { it.id }.toSet(),
            textBoxIds = pastedText.map { it.id }.toSet(),
            imageIds = pastedImages.map { it.id }.toSet(),
            blockIds = pastedBlocks.map { it.id }.toSet()
        )
    }
}
