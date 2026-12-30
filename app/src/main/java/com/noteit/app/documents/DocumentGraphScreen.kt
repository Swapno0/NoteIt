package com.noteit.app.documents

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import com.noteit.app.R
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.DocumentThemeTokens
import com.noteit.app.ui.theme.LocalDocumentTheme
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private class GraphDrawScratch {
    var normalEdges = FloatArray(0)
    var highlightEdges = FloatArray(0)
    var neighborFlags = BooleanArray(0)
    var nodeColors = IntArray(0)
    var labelIndices = IntArray(0)
    var labelScores = FloatArray(0)

    fun ensureEdgeBuffers(edgeCount: Int) {
        val needed = maxOf(16, edgeCount * 4)
        if (normalEdges.size < needed) normalEdges = FloatArray(needed)
        if (highlightEdges.size < needed) highlightEdges = FloatArray(needed)
    }

    fun ensureNodeBuffers(nodeCount: Int) {
        if (neighborFlags.size < nodeCount) neighborFlags = BooleanArray(nodeCount)
        if (nodeColors.size < nodeCount) nodeColors = IntArray(nodeCount)
        if (labelIndices.size < nodeCount) labelIndices = IntArray(nodeCount)
        if (labelScores.size < nodeCount) labelScores = FloatArray(nodeCount)
    }
}

private val tagColorPalette: List<Color> by lazy {
    documentColors.values.toList()
}

private fun resolveNodeColor(
    node: GraphNode,
    colorMode: GraphColorMode,
    docTheme: DocumentThemeTokens
): Color {
    return when (node.kind) {
        GraphNodeKind.UNRESOLVED -> docTheme.mutedTextColor.copy(alpha = 0.45f)
        GraphNodeKind.TAG -> docTheme.completedTaskColor
        GraphNodeKind.DOCUMENT -> {
            if (node.isActiveDoc) return docTheme.linkColor
            when (colorMode) {
                GraphColorMode.FOLDER -> {
                    val hex = node.folderColorHex
                    if (!hex.isNullOrBlank()) parseHexColor(hex)
                    else docTheme.bodyTextColor.copy(alpha = 0.80f)
                }
                GraphColorMode.TAG -> {
                    val tag = node.primaryTag
                    if (!tag.isNullOrBlank() && tagColorPalette.isNotEmpty()) {
                        val idx = (tag.hashCode() and 0x7FFFFFFF) % tagColorPalette.size
                        tagColorPalette[idx]
                    } else {
                        docTheme.mutedTextColor.copy(alpha = 0.65f)
                    }
                }
                GraphColorMode.THEME -> {
                    if (node.degree >= 4) docTheme.linkColor.copy(alpha = 0.90f)
                    else docTheme.bodyTextColor.copy(alpha = 0.78f)
                }
            }
        }
    }
}

@Composable
fun DocumentGraphScreen(
    activeDocs: List<DocumentSummary>,
    docIndex: DocumentIndexSnapshot,
    foldersById: Map<String, DocumentFolder>,
    initialScope: GraphScopeMode = GraphScopeMode.GLOBAL,
    initialLocalDocId: String? = null,
    isWide: Boolean,
    onClose: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onOpenInSplit: (String) -> Unit,
    onCreateDocument: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()

    var settings by remember {
        mutableStateOf(
            GraphFilterSettings(
                scope = if (initialScope == GraphScopeMode.LOCAL && initialLocalDocId != null) {
                    GraphScopeMode.LOCAL
                } else {
                    GraphScopeMode.GLOBAL
                },
                localCenterDocId = initialLocalDocId
            )
        )
    }

    LaunchedEffect(initialScope, initialLocalDocId) {
        val nextScope = if (initialScope == GraphScopeMode.LOCAL && initialLocalDocId != null) {
            GraphScopeMode.LOCAL
        } else {
            initialScope
        }
        if (settings.scope != nextScope || (initialLocalDocId != null && settings.localCenterDocId != initialLocalDocId)) {
            settings = settings.copy(
                scope = nextScope,
                localCenterDocId = initialLocalDocId ?: settings.localCenterDocId
            )
        }
    }

    val effectiveLocalCenter = settings.localCenterDocId ?: initialLocalDocId ?: activeDocs.firstOrNull()?.id
    val graphData = remember(
        activeDocs,
        docIndex,
        foldersById,
        settings.scope,
        effectiveLocalCenter,
        settings.localDepth,
        settings.query,
        settings.showTags,
        settings.showOrphans,
        settings.showUnresolved
    ) {
        DocumentGraphBuilder.build(
            activeDocs = activeDocs,
            index = docIndex,
            foldersById = foldersById,
            settings = settings.copy(localCenterDocId = effectiveLocalCenter),
            activeDocId = effectiveLocalCenter
        )
    }

    val simLock = remember { Any() }
    val simHolder = remember { arrayOfNulls<ForceGraphSimulation>(1) }
    val simulation = remember(graphData) {
        val next = ForceGraphSimulation(graphData)
        simHolder[0]?.let { prev -> next.preservePositionsFrom(prev) }
        simHolder[0] = next
        next
    }
    val renderXState = remember(simulation) { mutableStateOf(simulation.x.copyOf()) }
    val renderYState = remember(simulation) { mutableStateOf(simulation.y.copyOf()) }

    val frameTickState = remember { mutableIntStateOf(0) }
    var reheatEpoch by remember { mutableIntStateOf(0) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var selectedNodeId by remember { mutableStateOf<String?>(null) }
    var hoveredNodeId by remember { mutableStateOf<String?>(null) }
    var draggedNodeIdx by remember { mutableIntStateOf(-1) }
    var controlsExpanded by remember { mutableStateOf(false) }
    var autoFitPending by remember(settings.scope, effectiveLocalCenter) { mutableStateOf(true) }

    val selectedIndex = remember(graphData, selectedNodeId) {
        selectedNodeId?.let { graphData.idToIndex[it] } ?: -1
    }
    val hoveredIndex = remember(graphData, hoveredNodeId) {
        hoveredNodeId?.let { graphData.idToIndex[it] } ?: -1
    }
    val focusIndex = when {
        draggedNodeIdx in graphData.nodes.indices -> draggedNodeIdx
        hoveredIndex in graphData.nodes.indices -> hoveredIndex
        selectedIndex in graphData.nodes.indices -> selectedIndex
        else -> -1
    }

    val spotlightStrength by animateFloatAsState(
        targetValue = if (focusIndex >= 0) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "graphSpotlight"
    )

    val camXState = remember { mutableFloatStateOf(0f) }
    val camYState = remember { mutableFloatStateOf(0f) }
    val camZoomState = remember { mutableFloatStateOf(1f) }
    val fitAnimJobHolder = remember { arrayOfNulls<Job>(1) }

    fun cancelFitAnim() {
        fitAnimJobHolder[0]?.cancel()
        fitAnimJobHolder[0] = null
    }

    fun fitToViewport(animated: Boolean = true) {
        val bounds = synchronized(simLock) { simulation.computeBounds() } ?: return
        val w = viewportSize.width.toFloat()
        val h = viewportSize.height.toFloat()
        if (w <= 1f || h <= 1f) return
        val contentW = (bounds.maxX - bounds.minX).coerceAtLeast(120f)
        val contentH = (bounds.maxY - bounds.minY).coerceAtLeast(120f)
        val padding = 0.78f
        val targetZoom = minOf((w * padding) / contentW, (h * padding) / contentH).coerceIn(0.18f, 2.2f)
        val targetX = (bounds.minX + bounds.maxX) * 0.5f
        val targetY = (bounds.minY + bounds.maxY) * 0.5f
        cancelFitAnim()
        if (animated) {
            val startX = camXState.floatValue
            val startY = camYState.floatValue
            val startZoom = camZoomState.floatValue
            fitAnimJobHolder[0] = scope.launch {
                animate(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = tween(340, easing = FastOutSlowInEasing)
                ) { frac, _ ->
                    camXState.floatValue = startX + (targetX - startX) * frac
                    camYState.floatValue = startY + (targetY - startY) * frac
                    camZoomState.floatValue = startZoom + (targetZoom - startZoom) * frac
                }
            }
        } else {
            camXState.floatValue = targetX
            camYState.floatValue = targetY
            camZoomState.floatValue = targetZoom
        }
    }

    // Reheat simulation whenever physics settings change.
    LaunchedEffect(
        settings.centerForce,
        settings.repelForce,
        settings.linkForce,
        settings.linkDistance
    ) {
        synchronized(simLock) { simulation.reheat(0.55f) }
        reheatEpoch++
        frameTickState.intValue++
    }

    // Tick physics off the Main thread ONLY while active; suspends cleanly to 0% CPU once settled.
    val latestSettings by rememberUpdatedState(settings)
    LaunchedEffect(simulation, draggedNodeIdx, reheatEpoch) {
        var stepsSinceBuild = 0
        while (true) {
            val keepRunning = synchronized(simLock) { !simulation.isSettled || draggedNodeIdx >= 0 }
            if (!keepRunning) break
            val snapshot = withContext(Dispatchers.Default) {
                synchronized(simLock) {
                    simulation.step(latestSettings)
                    Pair(simulation.x.copyOf(), simulation.y.copyOf())
                }
            }
            renderXState.value = snapshot.first
            renderYState.value = snapshot.second
            stepsSinceBuild++
            if (autoFitPending && stepsSinceBuild == 18 && viewportSize.width > 0 && viewportSize.height > 0) {
                autoFitPending = false
                fitToViewport(animated = true)
            }
            frameTickState.intValue++
            withFrameNanos { }
        }
        if (autoFitPending && viewportSize.width > 0 && viewportSize.height > 0) {
            autoFitPending = false
            fitToViewport(animated = false)
        }
    }

    val drawScratch = remember { GraphDrawScratch() }
    val fontTag = ThemeTypefaces.currentFontTag
    val edgePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
    }
    val labelPaint = remember(fontTag) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
        }
    }
    val ambientGlowBrush = remember(viewportSize, docTheme.linkColor) {
        val w = viewportSize.width.toFloat().coerceAtLeast(1f)
        val h = viewportSize.height.toFloat().coerceAtLeast(1f)
        Brush.radialGradient(
            colors = listOf(docTheme.linkColor.copy(alpha = 0.045f), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.5f),
            radius = maxOf(w, h) * 0.6f
        )
    }
    val unresolvedStroke = remember(density) { Stroke(width = 1.4f * density) }
    val focusedStroke = remember(density) { Stroke(width = 2.2f * density) }
    val activeStroke = remember(density) { Stroke(width = 1.4f * density) }

    // Precompute node colors whenever graph or color mode/theme changes.
    LaunchedEffect(graphData, settings.colorMode, docTheme) {
        drawScratch.ensureNodeBuffers(graphData.nodes.size)
        for (i in graphData.nodes.indices) {
            drawScratch.nodeColors[i] = resolveNodeColor(graphData.nodes[i], settings.colorMode, docTheme).toArgb()
        }
        frameTickState.intValue++
    }

    fun screenToWorldX(sx: Float): Float =
        (sx - viewportSize.width * 0.5f) / camZoomState.floatValue + camXState.floatValue

    fun screenToWorldY(sy: Float): Float =
        (sy - viewportSize.height * 0.5f) / camZoomState.floatValue + camYState.floatValue

    fun findNodeAtScreen(pos: Offset): Int {
        val nodes = graphData.nodes
        if (nodes.isEmpty()) return -1
        val cx = viewportSize.width * 0.5f
        val cy = viewportSize.height * 0.5f
        val zoom = camZoomState.floatValue
        val curCamX = camXState.floatValue
        val curCamY = camYState.floatValue
        val xs = renderXState.value
        val ys = renderYState.value
        val minHitPx = 22f * density
        val extraPadPx = 14f * density
        var bestIdx = -1
        var bestDistSq = Float.POSITIVE_INFINITY
        for (i in nodes.indices) {
            if (i >= xs.size || i >= ys.size) break
            val sx = (xs[i] - curCamX) * zoom + cx
            val sy = (ys[i] - curCamY) * zoom + cy
            val radiusPx = (nodes[i].baseRadius * settings.nodeSizeScale * zoom).coerceAtLeast(3.5f * density)
            val hitR = maxOf(radiusPx + extraPadPx, minHitPx)
            val dx = pos.x - sx
            val dy = pos.y - sy
            val dSq = dx * dx + dy * dy
            if (dSq <= hitR * hitR && dSq < bestDistSq) {
                bestDistSq = dSq
                bestIdx = i
            }
        }
        return bestIdx
    }

    val latestGraph by rememberUpdatedState(graphData)
    val latestSim by rememberUpdatedState(simulation)
    val latestSelectedId by rememberUpdatedState(selectedNodeId)
    val latestOnOpenDoc by rememberUpdatedState(onOpenDocument)

    val hoverModifier = Modifier.pointerInput(graphData) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                if (event.changes.any { it.pressed }) {
                    if (hoveredNodeId != null) hoveredNodeId = null
                    continue
                }
                when (event.type) {
                    PointerEventType.Move, PointerEventType.Enter -> {
                        val pos = event.changes.firstOrNull()?.position ?: continue
                        val idx = findNodeAtScreen(pos)
                        hoveredNodeId = if (idx in latestGraph.nodes.indices) latestGraph.nodes[idx].id else null
                    }
                    PointerEventType.Exit -> hoveredNodeId = null
                    else -> Unit
                }
            }
        }
    }

    val touchModifier = Modifier.pointerInput(simulation) {
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val firstDown = awaitFirstDown(requireUnconsumed = false)
            val downPos = firstDown.position
            val hitIdx = findNodeAtScreen(downPos)
            var isDraggingNode = false
            var isPanning = false
            var wasMultiTouch = false
            var prevCentroid = downPos
            var prevSpan = 0f

            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    if (isDraggingNode) {
                        synchronized(simLock) { latestSim.releaseDrag() }
                        draggedNodeIdx = -1
                        frameTickState.intValue++
                    } else if (!isPanning && !wasMultiTouch) {
                        if (hitIdx in latestGraph.nodes.indices) {
                            val node = latestGraph.nodes[hitIdx]
                            if (latestSelectedId == node.id && node.kind == GraphNodeKind.DOCUMENT) {
                                latestOnOpenDoc(node.rawId)
                            } else {
                                selectedNodeId = node.id
                            }
                        } else {
                            selectedNodeId = null
                        }
                    }
                    break
                }

                if (pressed.size >= 2) {
                    if (isDraggingNode) {
                        synchronized(simLock) { latestSim.releaseDrag() }
                        draggedNodeIdx = -1
                        isDraggingNode = false
                    }
                    val p0 = pressed[0].position
                    val p1 = pressed[1].position
                    val centroid = Offset((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
                    val span = (p0 - p1).getDistance().coerceAtLeast(1f)
                    if (!wasMultiTouch) {
                        wasMultiTouch = true
                        prevCentroid = centroid
                        prevSpan = span
                    } else {
                        cancelFitAnim()
                        val oldZoom = camZoomState.floatValue
                        val factor = (span / prevSpan).coerceIn(0.75f, 1.35f)
                        val newZoom = (oldZoom * factor).coerceIn(0.15f, 5.0f)
                        val halfW = viewportSize.width * 0.5f
                        val halfH = viewportSize.height * 0.5f
                        val worldAnchorX = (prevCentroid.x - halfW) / oldZoom + camXState.floatValue
                        val worldAnchorY = (prevCentroid.y - halfH) / oldZoom + camYState.floatValue
                        camZoomState.floatValue = newZoom
                        camXState.floatValue = worldAnchorX - (centroid.x - halfW) / newZoom
                        camYState.floatValue = worldAnchorY - (centroid.y - halfH) / newZoom
                        prevCentroid = centroid
                        prevSpan = span
                    }
                    pressed.forEach { it.consume() }
                    continue
                }

                if (wasMultiTouch) {
                    prevCentroid = pressed[0].position
                    continue
                }

                val cur = pressed[0]
                val curPos = cur.position
                val totalDx = curPos.x - downPos.x
                val totalDy = curPos.y - downPos.y
                val movedPastSlop = (totalDx * totalDx + totalDy * totalDy) > (touchSlop * touchSlop)

                if (hitIdx in latestGraph.nodes.indices) {
                    if (!isDraggingNode && movedPastSlop) {
                        isDraggingNode = true
                        draggedNodeIdx = hitIdx
                        selectedNodeId = latestGraph.nodes[hitIdx].id
                    }
                    if (isDraggingNode) {
                        val wx = screenToWorldX(curPos.x)
                        val wy = screenToWorldY(curPos.y)
                        synchronized(simLock) { latestSim.dragNode(hitIdx, wx, wy) }
                        val xs = renderXState.value
                        val ys = renderYState.value
                        if (hitIdx in xs.indices && hitIdx in ys.indices) {
                            xs[hitIdx] = wx
                            ys[hitIdx] = wy
                        }
                        frameTickState.intValue++
                        cur.consume()
                    }
                } else {
                    if (!isPanning && movedPastSlop) {
                        isPanning = true
                        prevCentroid = curPos
                    }
                    if (isPanning) {
                        cancelFitAnim()
                        val dx = curPos.x - prevCentroid.x
                        val dy = curPos.y - prevCentroid.y
                        prevCentroid = curPos
                        val z = camZoomState.floatValue
                        camXState.floatValue -= dx / z
                        camYState.floatValue -= dy / z
                        cur.consume()
                    }
                }

                if (cur.changedToUpIgnoreConsumed()) {
                    continue
                }
            }
        }
    }

    val selectedNode = if (selectedIndex in graphData.nodes.indices) graphData.nodes[selectedIndex] else null
    val docCount = remember(graphData) { graphData.nodes.count { it.kind == GraphNodeKind.DOCUMENT } }
    val drawEdges = remember(graphData) {
        val seen = HashSet<Long>(graphData.edges.size)
        ArrayList<GraphEdge>(graphData.edges.size).also { out ->
            for (e in graphData.edges) {
                val a = minOf(e.sourceIndex, e.targetIndex)
                val b = maxOf(e.sourceIndex, e.targetIndex)
                val key = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)
                if (seen.add(key)) out.add(e)
            }
        }
    }
    val edgeCount = drawEdges.size

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(docTheme.editorCanvas)
            .onSizeChanged { viewportSize = it }
    ) {
        // Full-bleed interactive hardware-accelerated Canvas.
        val graphCanvasDesc = stringResource(R.string.cd_graph_canvas, docCount, edgeCount)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = graphCanvasDesc }
                .then(hoverModifier)
                .then(touchModifier)
        ) {
            // Observe frameTickState strictly inside draw scope so HUD chrome never recomposes on physics ticks.
            val tick = frameTickState.intValue
            if (tick < 0) return@Canvas

            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@Canvas

            // Subtle Obsidian-like ambient glow behind center (pre-allocated brush).
            drawRect(brush = ambientGlowBrush)

            val nodes = graphData.nodes
            val edges = graphData.edges
            if (nodes.isEmpty()) return@Canvas

            drawScratch.ensureNodeBuffers(nodes.size)
            drawScratch.ensureEdgeBuffers(edges.size)
            if (drawScratch.nodeColors.size >= nodes.size) {
                // Ensure colors exist on very first frame before LaunchedEffect runs.
                for (i in nodes.indices) {
                    if (drawScratch.nodeColors[i] == 0) {
                        drawScratch.nodeColors[i] = resolveNodeColor(nodes[i], settings.colorMode, docTheme).toArgb()
                    }
                }
            }

            val cx = w * 0.5f
            val cy = h * 0.5f
            val zoom = camZoomState.floatValue
            val curCamX = camXState.floatValue
            val curCamY = camYState.floatValue
            val viewPad = 140f / zoom
            val viewMinX = curCamX - (cx / zoom) - viewPad
            val viewMaxX = curCamX + (cx / zoom) + viewPad
            val viewMinY = curCamY - (cy / zoom) - viewPad
            val viewMaxY = curCamY + (cy / zoom) + viewPad

            val neighborFlags = drawScratch.neighborFlags
            for (i in nodes.indices) neighborFlags[i] = false
            val hasFocus = focusIndex in nodes.indices
            if (hasFocus) {
                neighborFlags[focusIndex] = true
                val neighbors = graphData.neighborsOf(focusIndex)
                for (nb in neighbors) {
                    if (nb in neighborFlags.indices) neighborFlags[nb] = true
                }
            }

            // Dimming interpolation for silky spotlight transitions.
            val dimFactor = if (hasFocus) spotlightStrength else 0f
            val unrelatedEdgeAlpha = (0.28f * (1f - dimFactor) + 0.07f * dimFactor).coerceIn(0.05f, 0.35f)
            val relatedEdgeAlpha = (0.30f * (1f - dimFactor) + 0.85f * dimFactor).coerceIn(0.25f, 0.92f)
            val unrelatedNodeAlpha = (1f - 0.84f * dimFactor).coerceIn(0.14f, 1f)

            val normalLines = drawScratch.normalEdges
            val highlightLines = drawScratch.highlightEdges
            var normalLen = 0
            var highlightLen = 0

            val xs = renderXState.value
            val ys = renderYState.value
            for (e in drawEdges) {
                val s = e.sourceIndex
                val t = e.targetIndex
                if (s >= xs.size || t >= xs.size || s >= ys.size || t >= ys.size) continue
                val wx1 = xs[s]
                val wy1 = ys[s]
                val wx2 = xs[t]
                val wy2 = ys[t]
                if ((wx1 < viewMinX && wx2 < viewMinX) ||
                    (wx1 > viewMaxX && wx2 > viewMaxX) ||
                    (wy1 < viewMinY && wy2 < viewMinY) ||
                    (wy1 > viewMaxY && wy2 > viewMaxY)
                ) continue
                val sx1 = (wx1 - curCamX) * zoom + cx
                val sy1 = (wy1 - curCamY) * zoom + cy
                val sx2 = (wx2 - curCamX) * zoom + cx
                val sy2 = (wy2 - curCamY) * zoom + cy
                val isHighlighted = hasFocus && (s == focusIndex || t == focusIndex)
                if (isHighlighted) {
                    highlightLines[highlightLen++] = sx1
                    highlightLines[highlightLen++] = sy1
                    highlightLines[highlightLen++] = sx2
                    highlightLines[highlightLen++] = sy2
                } else {
                    normalLines[normalLen++] = sx1
                    normalLines[normalLen++] = sy1
                    normalLines[normalLen++] = sx2
                    normalLines[normalLen++] = sy2
                }
            }

            // 1. Batched edges (2 GPU draw calls total!).
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                if (normalLen > 0) {
                    edgePaint.color = docTheme.mutedTextColor.copy(alpha = unrelatedEdgeAlpha).toArgb()
                    edgePaint.strokeWidth = (1.0f * density).coerceAtLeast(1f)
                    native.drawLines(normalLines, 0, normalLen, edgePaint)
                }
                if (highlightLen > 0) {
                    edgePaint.color = docTheme.linkColor.copy(alpha = relatedEdgeAlpha).toArgb()
                    edgePaint.strokeWidth = (1.65f * density).coerceAtLeast(1.5f)
                    native.drawLines(highlightLines, 0, highlightLen, edgePaint)
                }

                // Optional directional arrows (always crisp on highlighted edges when enabled).
                if (settings.showArrows && zoom >= 0.35f) {
                    val arrowLen = 7.5f * density
                    val arrowAngle = 0.42f
                    for (e in edges) {
                        val s = e.sourceIndex
                        val t = e.targetIndex
                        val isHighlighted = hasFocus && (s == focusIndex || t == focusIndex)
                        if (hasFocus && !isHighlighted && zoom < 0.65f) continue
                        val wx1 = xs[s]
                        val wy1 = ys[s]
                        val wx2 = xs[t]
                        val wy2 = ys[t]
                        if (wx2 < viewMinX || wx2 > viewMaxX || wy2 < viewMinY || wy2 > viewMaxY) continue
                        val sx1 = (wx1 - curCamX) * zoom + cx
                        val sy1 = (wy1 - curCamY) * zoom + cy
                        val sx2 = (wx2 - curCamX) * zoom + cx
                        val sy2 = (wy2 - curCamY) * zoom + cy
                        val dx = sx2 - sx1
                        val dy = sy2 - sy1
                        val dist = sqrt(dx * dx + dy * dy)
                        val targetR = (nodes[t].baseRadius * settings.nodeSizeScale * zoom).coerceAtLeast(3.5f * density)
                        if (dist <= targetR + arrowLen + 2f) continue
                        val angle = atan2(dy, dx)
                        val tipX = sx2 - cos(angle) * (targetR + 2f * density)
                        val tipY = sy2 - sin(angle) * (targetR + 2f * density)
                        val ax1 = tipX - cos(angle - arrowAngle) * arrowLen
                        val ay1 = tipY - sin(angle - arrowAngle) * arrowLen
                        val ax2 = tipX - cos(angle + arrowAngle) * arrowLen
                        val ay2 = tipY - sin(angle + arrowAngle) * arrowLen
                        edgePaint.color = if (isHighlighted) {
                            docTheme.linkColor.copy(alpha = relatedEdgeAlpha).toArgb()
                        } else {
                            docTheme.mutedTextColor.copy(alpha = unrelatedEdgeAlpha * 1.4f).toArgb()
                        }
                        edgePaint.strokeWidth = if (isHighlighted) 1.5f * density else 1.0f * density
                        native.drawLine(tipX, tipY, ax1, ay1, edgePaint)
                        native.drawLine(tipX, tipY, ax2, ay2, edgePaint)
                    }
                }
            }

            // 2. Nodes (viewport culled).
            val minNodeRadius = 2.6f * density
            val linkAccent = docTheme.linkColor
            for (i in nodes.indices) {
                val wx = xs[i]
                val wy = ys[i]
                if (wx < viewMinX || wx > viewMaxX || wy < viewMinY || wy > viewMaxY) continue
                val sx = (wx - curCamX) * zoom + cx
                val sy = (wy - curCamY) * zoom + cy
                val node = nodes[i]
                val radiusPx = (node.baseRadius * settings.nodeSizeScale * zoom).coerceAtLeast(minNodeRadius)
                val isFocused = i == focusIndex
                val isNeighbor = hasFocus && neighborFlags[i]
                val nodeAlpha = when {
                    !hasFocus -> 1f
                    isFocused || isNeighbor -> 1f
                    else -> unrelatedNodeAlpha
                }
                val baseColor = Color(drawScratch.nodeColors[i])

                if (isFocused) {
                    // Obsidian-style soft 2-layer glow halo + accent ring.
                    drawCircle(
                        color = linkAccent.copy(alpha = 0.09f),
                        radius = radiusPx + 14f * density,
                        center = Offset(sx, sy)
                    )
                    drawCircle(
                        color = linkAccent.copy(alpha = 0.22f),
                        radius = radiusPx + 6.5f * density,
                        center = Offset(sx, sy)
                    )
                }

                when (node.kind) {
                    GraphNodeKind.UNRESOLVED -> {
                        drawCircle(
                            color = docTheme.editorCanvas,
                            radius = radiusPx,
                            center = Offset(sx, sy)
                        )
                        drawCircle(
                            color = baseColor.copy(alpha = baseColor.alpha * nodeAlpha),
                            radius = radiusPx,
                            center = Offset(sx, sy),
                            style = unresolvedStroke
                        )
                    }
                    GraphNodeKind.TAG -> {
                        drawCircle(
                            color = baseColor.copy(alpha = 0.24f * nodeAlpha),
                            radius = radiusPx + 1.5f * density,
                            center = Offset(sx, sy)
                        )
                        drawCircle(
                            color = baseColor.copy(alpha = nodeAlpha),
                            radius = radiusPx * 0.78f,
                            center = Offset(sx, sy)
                        )
                    }
                    GraphNodeKind.DOCUMENT -> {
                        drawCircle(
                            color = baseColor.copy(alpha = baseColor.alpha * nodeAlpha),
                            radius = radiusPx,
                            center = Offset(sx, sy)
                        )
                        if (node.isActiveDoc || isFocused || isNeighbor) {
                            drawCircle(
                                color = (if (isFocused) linkAccent else linkAccent.copy(alpha = 0.7f)).copy(alpha = nodeAlpha),
                                radius = radiusPx + 1.2f * density,
                                center = Offset(sx, sy),
                                style = if (isFocused) focusedStroke else activeStroke
                            )
                        }
                    }
                }
            }

            // 3. Priority-ranked, zoom-adaptive labels (capped at 80 for 5,000-node fluidity).
            val indices = drawScratch.labelIndices
            val scores = drawScratch.labelScores
            var labelCount = 0
            val textBasePx = 11.5f * density
            val textFade = settings.textFadeThreshold
            for (i in nodes.indices) {
                val wx = xs[i]
                val wy = ys[i]
                if (wx < viewMinX || wx > viewMaxX || wy < viewMinY || wy > viewMaxY) continue
                val node = nodes[i]
                val isFocused = i == focusIndex
                val isNeighbor = hasFocus && neighborFlags[i]
                val visibilityScore = when {
                    isFocused -> 1000f
                    isNeighbor -> 500f + node.degree
                    else -> {
                        val effectiveZoom = zoom * (1f + node.degree * 0.14f)
                        if (effectiveZoom < textFade * 0.72f) continue
                        effectiveZoom
                    }
                }
                if (labelCount < 80) {
                    indices[labelCount] = i
                    scores[labelCount] = visibilityScore
                    labelCount++
                } else {
                    // Replace the lowest-scoring candidate if this node has higher priority.
                    var minPos = 0
                    var minScore = scores[0]
                    for (k in 1 until 80) {
                        if (scores[k] < minScore) {
                            minScore = scores[k]
                            minPos = k
                        }
                    }
                    if (visibilityScore > minScore) {
                        indices[minPos] = i
                        scores[minPos] = visibilityScore
                    }
                }
            }

            if (labelCount > 0) {
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    val bodyArgb = docTheme.bodyTextColor.toArgb()
                    val mutedArgb = docTheme.mutedTextColor.toArgb()
                    val accentArgb = docTheme.linkColor.toArgb()
                    for (k in 0 until labelCount) {
                        val i = indices[k]
                        val node = nodes[i]
                        val sx = (xs[i] - curCamX) * zoom + cx
                        val sy = (ys[i] - curCamY) * zoom + cy
                        val radiusPx = (node.baseRadius * settings.nodeSizeScale * zoom).coerceAtLeast(minNodeRadius)
                        val isFocused = i == focusIndex
                        val isNeighbor = hasFocus && neighborFlags[i]
                        val rawAlpha = when {
                            isFocused -> 1f
                            isNeighbor -> 0.94f
                            hasFocus -> unrelatedNodeAlpha * 0.45f
                            else -> {
                                val eff = zoom * (1f + node.degree * 0.14f)
                                ((eff - textFade * 0.72f) / (textFade * 0.55f)).coerceIn(0f, 0.92f)
                            }
                        }
                        if (rawAlpha <= 0.03f) continue
                        val label = if (node.label.length > 26) node.label.take(25) + "…" else node.label
                        labelPaint.textSize = when {
                            isFocused -> textBasePx * 1.15f
                            isNeighbor -> textBasePx * 1.03f
                            else -> textBasePx
                        }
                        labelPaint.isFakeBoldText = isFocused || node.isActiveDoc
                        val baseArgb = when {
                            isFocused -> accentArgb
                            node.kind == GraphNodeKind.UNRESOLVED -> mutedArgb
                            else -> bodyArgb
                        }
                        labelPaint.color = (baseArgb and 0x00FFFFFF) or ((rawAlpha * 255f).toInt().coerceIn(0, 255) shl 24)
                        val textY = sy + radiusPx + labelPaint.textSize + (3f * density)
                        native.drawText(label, sx, textY, labelPaint)
                    }
                }
            }
        }

        // Empty state hint.
        if (graphData.nodes.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Hub,
                    contentDescription = null,
                    tint = docTheme.mutedTextColor.copy(alpha = 0.5f),
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    text = if (activeDocs.isEmpty()) {
                        "No documents yet"
                    } else if (settings.scope == GraphScopeMode.LOCAL && effectiveLocalCenter == null) {
                        "Open a document to inspect its local connections"
                    } else {
                        "No matching notes in this view"
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor
                )
                if (settings.query.isNotBlank() || !settings.showOrphans) {
                    TextButton(onClick = { settings = settings.copy(query = "", showOrphans = true) }) {
                        Text("Clear filters", color = docTheme.linkColor)
                    }
                }
            }
        }

        // Top-left floating HUD pill: Back, Global | Local toggle, node/link count.
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = docTheme.elevatedSurface.copy(alpha = 0.90f),
            border = BorderStroke(1.dp, docTheme.hairlineBorder),
            shadowElevation = 4.dp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Close graph view",
                        tint = docTheme.bodyTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
                GraphScopePill(
                    label = "Global",
                    selected = settings.scope == GraphScopeMode.GLOBAL,
                    enabled = true,
                    onClick = { settings = settings.copy(scope = GraphScopeMode.GLOBAL) }
                )
                Spacer(Modifier.width(4.dp))
                GraphScopePill(
                    label = "Local",
                    selected = settings.scope == GraphScopeMode.LOCAL,
                    enabled = effectiveLocalCenter != null,
                    onClick = {
                        val centerId = selectedNode?.takeIf { it.kind == GraphNodeKind.DOCUMENT }?.rawId
                            ?: effectiveLocalCenter
                        if (centerId != null) {
                            settings = settings.copy(scope = GraphScopeMode.LOCAL, localCenterDocId = centerId)
                        }
                    }
                )
                if (isWide) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "$docCount notes · $edgeCount links",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
            }
        }

        // Top-right floating action buttons: Fit/Recenter & Controls.
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = docTheme.elevatedSurface.copy(alpha = 0.90f),
                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                shadowElevation = 4.dp
            ) {
                IconButton(onClick = { fitToViewport(animated = true) }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = stringResource(R.string.cd_fit_graph),
                        tint = docTheme.bodyTextColor,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (controlsExpanded) docTheme.activePillBackground else docTheme.elevatedSurface.copy(alpha = 0.90f),
                border = BorderStroke(1.dp, if (controlsExpanded) docTheme.linkColor.copy(alpha = 0.5f) else docTheme.hairlineBorder),
                shadowElevation = 4.dp
            ) {
                IconButton(onClick = { controlsExpanded = !controlsExpanded }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = stringResource(R.string.cd_graph_controls),
                        tint = if (controlsExpanded) docTheme.linkColor else docTheme.bodyTextColor,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // Collapsible right-side floating settings panel.
        AnimatedVisibility(
            visible = controlsExpanded,
            enter = fadeIn(tween(150)) + slideInHorizontally(tween(180)) { it / 2 },
            exit = fadeOut(tween(130)) + slideOutHorizontally(tween(160)) { it / 2 },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 62.dp, end = 12.dp, bottom = 12.dp)
        ) {
            GraphControlsPanel(
                settings = settings,
                onSettingsChange = { settings = it },
                onResetForces = {
                    settings = settings.copy(
                        centerForce = 0.45f,
                        repelForce = 0.70f,
                        linkForce = 0.60f,
                        linkDistance = 115f,
                        nodeSizeScale = 1.0f,
                        textFadeThreshold = 0.78f
                    )
                    synchronized(simLock) { simulation.reheat(0.85f) }
                    reheatEpoch++
                    frameTickState.intValue++
                },
                onClose = { controlsExpanded = false }
            )
        }

        // Bottom floating selection card.
        AnimatedVisibility(
            visible = selectedNode != null,
            enter = fadeIn(tween(140)) + slideInVertically(tween(170)) { it / 2 },
            exit = fadeOut(tween(120)) + slideOutVertically(tween(150)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            val node = selectedNode ?: return@AnimatedVisibility
            val dotColor = resolveNodeColor(node, settings.colorMode, docTheme)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = docTheme.elevatedSurface.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                shadowElevation = 8.dp,
                modifier = Modifier.widthIn(max = 520.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (node.kind == GraphNodeKind.UNRESOLVED) Color.Transparent else dotColor)
                            .border(
                                width = if (node.kind == GraphNodeKind.UNRESOLVED) 1.5.dp else 0.dp,
                                color = dotColor,
                                shape = CircleShape
                            )
                    )
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = node.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = docTheme.editorFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = docTheme.bodyTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildString {
                            when (node.kind) {
                                GraphNodeKind.DOCUMENT -> {
                                    append(node.folderName ?: "Documents")
                                    append(" · ")
                                    append("${node.incomingCount} in · ${node.outgoingCount} out")
                                }
                                GraphNodeKind.TAG -> append("Tag · ${node.degree} notes")
                                GraphNodeKind.UNRESOLVED -> append("Missing note · ${node.incomingCount} ref")
                            }
                        }
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.mutedTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    when (node.kind) {
                        GraphNodeKind.DOCUMENT -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = { onOpenDocument(node.rawId) },
                                    contentPadding = ButtonDefaults.ContentPadding.let {
                                        androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    },
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Text("Open", fontSize = 12.sp)
                                }
                                if (isWide) {
                                    FilledTonalButton(
                                        onClick = { onOpenInSplit(node.rawId) },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Icon(Icons.Outlined.VerticalSplit, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Split", fontSize = 12.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        settings = settings.copy(
                                            scope = GraphScopeMode.LOCAL,
                                            localCenterDocId = node.rawId
                                        )
                                    },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Text("Local", fontSize = 12.sp)
                                }
                            }
                        }
                        GraphNodeKind.TAG -> {
                            FilledTonalButton(
                                onClick = {
                                    settings = settings.copy(
                                        scope = GraphScopeMode.GLOBAL,
                                        query = "#${node.rawId}",
                                        showTags = true
                                    )
                                },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Filter #${node.rawId}", fontSize = 12.sp, maxLines = 1)
                            }
                        }
                        GraphNodeKind.UNRESOLVED -> {
                            Button(
                                onClick = { onCreateDocument(node.label) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Create", fontSize = 12.sp)
                            }
                        }
                    }
                    IconButton(onClick = { selectedNodeId = null }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = docTheme.mutedTextColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GraphScopePill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val bg = when {
        selected -> docTheme.activePillBackground
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> docTheme.mutedTextColor.copy(alpha = 0.35f)
        selected -> docTheme.activePillContent
        else -> docTheme.mutedTextColor
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = docTheme.chromeFontFamily,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg
        )
    }
}

@Composable
private fun GraphControlsPanel(
    settings: GraphFilterSettings,
    onSettingsChange: (GraphFilterSettings) -> Unit,
    onResetForces: () -> Unit,
    onClose: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = docTheme.elevatedSurface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, docTheme.hairlineBorder),
        shadowElevation = 8.dp,
        modifier = Modifier
            .widthIn(min = 252.dp, max = 284.dp)
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Filters & Display",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.bodyTextColor,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, "Close panel", tint = docTheme.mutedTextColor, modifier = Modifier.size(16.dp))
                }
            }

            // Search input
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(docTheme.editorCanvas)
                    .border(1.dp, docTheme.hairlineBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp)
            ) {
                Icon(Icons.Default.Search, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = settings.query,
                    onValueChange = { onSettingsChange(settings.copy(query = it)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        color = docTheme.bodyTextColor,
                        fontFamily = docTheme.chromeFontFamily
                    ),
                    cursorBrush = SolidColor(docTheme.linkColor),
                    decorationBox = { inner ->
                        if (settings.query.isEmpty()) {
                            Text(
                                "Filter title, folder, or #tag",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.mutedTextColor.copy(alpha = 0.7f)
                            )
                        }
                        inner()
                    },
                    modifier = Modifier.weight(1f)
                )
                if (settings.query.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Clear filter",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier
                            .size(15.dp)
                            .clickable { onSettingsChange(settings.copy(query = "")) }
                    )
                }
            }

            if (settings.scope == GraphScopeMode.LOCAL) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Depth",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor,
                        modifier = Modifier.weight(1f)
                    )
                    listOf(1, 2, 3).forEach { hop ->
                        GraphScopePill(
                            label = "$hop",
                            selected = settings.localDepth == hop,
                            enabled = true,
                            onClick = { onSettingsChange(settings.copy(localDepth = hop)) }
                        )
                    }
                }
            }

            GraphToggleRow("Tags", settings.showTags) { onSettingsChange(settings.copy(showTags = it)) }
            GraphToggleRow("Orphans", settings.showOrphans) { onSettingsChange(settings.copy(showOrphans = it)) }
            GraphToggleRow("Unresolved links", settings.showUnresolved) { onSettingsChange(settings.copy(showUnresolved = it)) }

            HorizontalDivider(color = docTheme.hairlineBorder)

            Text(
                "Color by",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GraphColorMode.entries.forEach { mode ->
                    GraphScopePill(
                        label = mode.label,
                        selected = settings.colorMode == mode,
                        enabled = true,
                        onClick = { onSettingsChange(settings.copy(colorMode = mode)) }
                    )
                }
            }

            GraphToggleRow("Arrows", settings.showArrows) { onSettingsChange(settings.copy(showArrows = it)) }
            GraphSliderRow("Node size", settings.nodeSizeScale, 0.6f..1.6f) {
                onSettingsChange(settings.copy(nodeSizeScale = it))
            }
            GraphSliderRow("Label fade", settings.textFadeThreshold, 0.35f..1.8f) {
                onSettingsChange(settings.copy(textFadeThreshold = it))
            }

            HorizontalDivider(color = docTheme.hairlineBorder)

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Forces",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.bodyTextColor,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onResetForces,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(26.dp)
                ) {
                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Reset", fontSize = 11.sp)
                }
            }

            GraphSliderRow("Center", settings.centerForce, 0.05f..1.0f) {
                onSettingsChange(settings.copy(centerForce = it))
            }
            GraphSliderRow("Repel", settings.repelForce, 0.15f..1.6f) {
                onSettingsChange(settings.copy(repelForce = it))
            }
            GraphSliderRow("Link force", settings.linkForce, 0.10f..1.5f) {
                onSettingsChange(settings.copy(linkForce = it))
            }
            GraphSliderRow("Distance", settings.linkDistance, 55f..220f) {
                onSettingsChange(settings.copy(linkDistance = it))
            }
        }
    }
}

@Composable
private fun GraphToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
            color = docTheme.bodyTextColor,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = docTheme.activePillContent,
                checkedTrackColor = docTheme.linkColor
            )
        )
    }
}

@Composable
private fun GraphSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (range.endInclusive > 10f) "${value.toInt()}" else String.format("%.2f", value),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = docTheme.linkColor,
                activeTrackColor = docTheme.linkColor,
                inactiveTrackColor = docTheme.hairlineBorder
            ),
            modifier = Modifier.height(24.dp)
        )
    }
}
