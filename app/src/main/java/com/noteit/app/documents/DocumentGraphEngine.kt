package com.noteit.app.documents

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class GraphNodeKind { DOCUMENT, TAG, UNRESOLVED }

enum class GraphColorMode(val label: String) {
    FOLDER("Folder"),
    TAG("Tag"),
    THEME("Theme")
}

enum class GraphScopeMode(val label: String) {
    GLOBAL("Global"),
    LOCAL("Local")
}

data class GraphFilterSettings(
    val scope: GraphScopeMode = GraphScopeMode.GLOBAL,
    val localCenterDocId: String? = null,
    val localDepth: Int = 1,
    val query: String = "",
    val showTags: Boolean = false,
    val showOrphans: Boolean = true,
    val showUnresolved: Boolean = true,
    val showArrows: Boolean = false,
    val colorMode: GraphColorMode = GraphColorMode.FOLDER,
    val nodeSizeScale: Float = 1.0f,
    val textFadeThreshold: Float = 0.78f,
    val centerForce: Float = 0.45f,
    val repelForce: Float = 0.70f,
    val linkForce: Float = 0.60f,
    val linkDistance: Float = 115f
)

data class GraphNode(
    val id: String,
    val rawId: String,
    val label: String,
    val kind: GraphNodeKind,
    val folderId: String? = null,
    val folderName: String? = null,
    val folderColorHex: String? = null,
    val primaryTag: String? = null,
    val tags: List<String> = emptyList(),
    val isFavorite: Boolean = false,
    val isActiveDoc: Boolean = false,
    val incomingCount: Int = 0,
    val outgoingCount: Int = 0,
    val degree: Int = 0,
    val baseRadius: Float = 6f
)

data class GraphEdge(
    val sourceIndex: Int,
    val targetIndex: Int,
    val isTagEdge: Boolean
)

data class GraphBounds(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float
)

class GraphData(
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
    val adjacency: Array<IntArray>,
    val idToIndex: Map<String, Int>
) {
    fun neighborsOf(index: Int): IntArray = adjacency.getOrElse(index) { EMPTY_INT_ARRAY }

    companion object {
        private val EMPTY_INT_ARRAY = IntArray(0)
        val EMPTY = GraphData(emptyList(), emptyList(), emptyArray(), emptyMap())
    }
}

/**
 * Pure Kotlin graph builder converting active documents, wikilinks, unresolved links,
 * and hierarchical tags into a compact indexed graph for Global and Local Graph views.
 */
object DocumentGraphBuilder {
    private data class CandidateNode(
        val id: String,
        val rawId: String,
        val label: String,
        val kind: GraphNodeKind,
        val folderId: String? = null,
        val folderName: String? = null,
        val folderColorHex: String? = null,
        val primaryTag: String? = null,
        val tags: List<String> = emptyList(),
        val isFavorite: Boolean = false,
        val isActiveDoc: Boolean = false
    )

    private data class RawEdge(
        val sourceId: String,
        val targetId: String,
        val isTagEdge: Boolean
    )

    fun build(
        activeDocs: List<DocumentSummary>,
        index: DocumentIndexSnapshot,
        foldersById: Map<String, DocumentFolder>,
        settings: GraphFilterSettings,
        activeDocId: String? = null
    ): GraphData {
        val liveDocs = activeDocs.filterNot { it.deleted }
        if (liveDocs.isEmpty()) return GraphData.EMPTY

        val effectiveCenterDocId = settings.localCenterDocId ?: activeDocId
        val candidateNodes = LinkedHashMap<String, CandidateNode>(liveDocs.size * 2)
        val rawEdges = ArrayList<RawEdge>(liveDocs.size * 2)
        val seenEdgeKeys = HashSet<String>(liveDocs.size * 2)

        fun addEdge(sourceId: String, targetId: String, isTagEdge: Boolean) {
            if (sourceId == targetId) return
            val key = "$sourceId->$targetId"
            if (seenEdgeKeys.add(key)) {
                rawEdges.add(RawEdge(sourceId, targetId, isTagEdge))
            }
        }

        // 1. Add document nodes.
        for (doc in liveDocs) {
            val nodeId = "doc:${doc.id}"
            val folder = doc.folderId?.let { foldersById[it] }
            val tags = index.tagsFor(doc.id)
            candidateNodes[nodeId] = CandidateNode(
                id = nodeId,
                rawId = doc.id,
                label = doc.title.ifBlank { "Untitled document" },
                kind = GraphNodeKind.DOCUMENT,
                folderId = doc.folderId,
                folderName = folder?.name,
                folderColorHex = folder?.colorHex,
                primaryTag = tags.firstOrNull(),
                tags = tags,
                isFavorite = doc.favorite,
                isActiveDoc = doc.id == effectiveCenterDocId
            )
        }

        // 2. Add document -> document and optional document -> unresolved links.
        for (doc in liveDocs) {
            val sourceId = "doc:${doc.id}"
            for (link in index.outgoingFor(doc.id)) {
                if (link.exists) {
                    val targetId = "doc:${link.targetDocId}"
                    if (targetId in candidateNodes) {
                        addEdge(sourceId, targetId, isTagEdge = false)
                    }
                } else if (settings.showUnresolved) {
                    val missingId = "missing:${link.targetDocId}"
                    if (missingId !in candidateNodes) {
                        candidateNodes[missingId] = CandidateNode(
                            id = missingId,
                            rawId = link.targetDocId,
                            label = link.displayLabel.ifBlank { "Untitled document" },
                            kind = GraphNodeKind.UNRESOLVED
                        )
                    }
                    addEdge(sourceId, missingId, isTagEdge = false)
                }
            }
        }

        // 3. Add optional tag nodes & doc -> tag edges.
        if (settings.showTags) {
            for ((tag, docIds) in index.docIdsByTag) {
                val tagNodeId = "tag:$tag"
                var addedAny = false
                for (docId in docIds) {
                    val docNodeId = "doc:$docId"
                    if (docNodeId in candidateNodes) {
                        if (!addedAny) {
                            candidateNodes[tagNodeId] = CandidateNode(
                                id = tagNodeId,
                                rawId = tag,
                                label = "#$tag",
                                kind = GraphNodeKind.TAG,
                                primaryTag = tag,
                                tags = listOf(tag)
                            )
                            addedAny = true
                        }
                        addEdge(docNodeId, tagNodeId, isTagEdge = true)
                    }
                }
            }
        }

        // 4. Filter by scope (LOCAL uses undirected BFS up to localDepth hops).
        var keptIds: Set<String> = candidateNodes.keys
        val centerNodeId = effectiveCenterDocId?.let { "doc:$it" }
        if (settings.scope == GraphScopeMode.LOCAL) {
            if (centerNodeId == null || centerNodeId !in candidateNodes) {
                return GraphData.EMPTY
            }
            val adjNames = HashMap<String, MutableList<String>>()
            for (e in rawEdges) {
                if (e.sourceId in candidateNodes && e.targetId in candidateNodes) {
                    adjNames.getOrPut(e.sourceId) { mutableListOf() }.add(e.targetId)
                    adjNames.getOrPut(e.targetId) { mutableListOf() }.add(e.sourceId)
                }
            }
            val maxDepth = settings.localDepth.coerceIn(1, 3)
            val visited = LinkedHashSet<String>()
            val queue = ArrayDeque<Pair<String, Int>>()
            visited.add(centerNodeId)
            queue.addLast(centerNodeId to 0)
            while (queue.isNotEmpty()) {
                val (current, depth) = queue.removeFirst()
                if (depth >= maxDepth) continue
                for (next in adjNames[current].orEmpty()) {
                    if (visited.add(next)) {
                        queue.addLast(next to depth + 1)
                    }
                }
            }
            keptIds = visited
        }

        // 5. Filter by search query (title, folder name, or #tag).
        val trimmedQuery = settings.query.trim().lowercase()
        if (trimmedQuery.isNotEmpty()) {
            val isTagQuery = trimmedQuery.startsWith("#")
            val tagTerm = trimmedQuery.removePrefix("#").trim()
            keptIds = keptIds.filterTo(LinkedHashSet()) { id ->
                val node = candidateNodes[id] ?: return@filterTo false
                if (isTagQuery) {
                    tagTerm.isEmpty() ||
                        (node.kind == GraphNodeKind.TAG && (node.rawId == tagTerm || node.rawId.startsWith("$tagTerm/") || node.rawId.contains(tagTerm))) ||
                        node.tags.any { it == tagTerm || it.startsWith("$tagTerm/") || it.contains(tagTerm) }
                } else {
                    node.label.lowercase().contains(trimmedQuery) ||
                        node.folderName?.lowercase()?.contains(trimmedQuery) == true ||
                        node.tags.any { it.contains(trimmedQuery) }
                }
            }
        }

        if (keptIds.isEmpty()) return GraphData.EMPTY

        // 6. Filter edges to kept nodes and optionally drop orphans.
        var activeEdges = rawEdges.filter { it.sourceId in keptIds && it.targetId in keptIds }
        if (!settings.showOrphans) {
            val connected = HashSet<String>(activeEdges.size * 2)
            for (e in activeEdges) {
                connected.add(e.sourceId)
                connected.add(e.targetId)
            }
            keptIds = keptIds.filterTo(LinkedHashSet()) { id ->
                id in connected || (settings.scope == GraphScopeMode.LOCAL && id == centerNodeId)
            }
            if (keptIds.isEmpty()) return GraphData.EMPTY
            activeEdges = activeEdges.filter { it.sourceId in keptIds && it.targetId in keptIds }
        }

        // 7. Build compact final indexed arrays.
        val idToIndex = LinkedHashMap<String, Int>(keptIds.size)
        val orderedIds = ArrayList<String>(keptIds.size)
        for (id in keptIds) {
            idToIndex[id] = orderedIds.size
            orderedIds.add(id)
        }

        val n = orderedIds.size
        val incoming = IntArray(n)
        val outgoing = IntArray(n)
        val neighborSets = Array(n) { LinkedHashSet<Int>() }
        val finalEdges = ArrayList<GraphEdge>(activeEdges.size)

        for (e in activeEdges) {
            val s = idToIndex[e.sourceId] ?: continue
            val t = idToIndex[e.targetId] ?: continue
            finalEdges.add(GraphEdge(s, t, e.isTagEdge))
            outgoing[s]++
            incoming[t]++
            neighborSets[s].add(t)
            neighborSets[t].add(s)
        }

        val adjacency = Array(n) { i ->
            val set = neighborSets[i]
            val arr = IntArray(set.size)
            var k = 0
            for (nb in set) arr[k++] = nb
            arr
        }

        val finalNodes = ArrayList<GraphNode>(n)
        for (i in 0 until n) {
            val c = candidateNodes[orderedIds[i]]!!
            val deg = adjacency[i].size
            val radius = when (c.kind) {
                GraphNodeKind.DOCUMENT -> (5.5f + sqrt(deg.toFloat()) * 2.8f).coerceIn(5.5f, 22f)
                GraphNodeKind.TAG -> (4.8f + sqrt(deg.toFloat()) * 2.0f).coerceIn(4.8f, 16f)
                GraphNodeKind.UNRESOLVED -> 5.0f
            }
            finalNodes.add(
                GraphNode(
                    id = c.id,
                    rawId = c.rawId,
                    label = c.label,
                    kind = c.kind,
                    folderId = c.folderId,
                    folderName = c.folderName,
                    folderColorHex = c.folderColorHex,
                    primaryTag = c.primaryTag,
                    tags = c.tags,
                    isFavorite = c.isFavorite,
                    isActiveDoc = c.isActiveDoc,
                    incomingCount = incoming[i],
                    outgoingCount = outgoing[i],
                    degree = deg,
                    baseRadius = radius
                )
            )
        }

        return GraphData(
            nodes = finalNodes,
            edges = finalEdges,
            adjacency = adjacency,
            idToIndex = idToIndex
        )
    }
}

/**
 * Zero-allocation force-directed graph simulation with flat-array Barnes-Hut quadtree
 * repulsion for O(N log N) scaling to thousands of documents.
 */
class ForceGraphSimulation(
    graph: GraphData
) {
    var graph: GraphData = graph
        private set

    var x: FloatArray = FloatArray(graph.nodes.size)
        private set
    var y: FloatArray = FloatArray(graph.nodes.size)
        private set
    private var vx: FloatArray = FloatArray(graph.nodes.size)
    private var vy: FloatArray = FloatArray(graph.nodes.size)
    private var fx: FloatArray = FloatArray(graph.nodes.size)
    private var fy: FloatArray = FloatArray(graph.nodes.size)
    private var pinned: BooleanArray = BooleanArray(graph.nodes.size)
    private val springEdges: List<GraphEdge> = run {
        val seen = HashSet<Long>(graph.edges.size)
        ArrayList<GraphEdge>(graph.edges.size).also { out ->
            for (e in graph.edges) {
                val a = minOf(e.sourceIndex, e.targetIndex)
                val b = maxOf(e.sourceIndex, e.targetIndex)
                val key = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)
                if (seen.add(key)) out.add(e)
            }
        }
    }

    var alpha: Float = 1.0f
        private set
    var isSettled: Boolean = graph.nodes.size <= 1
        private set
    var draggedIndex: Int = -1
        private set

    // Reusable flat Barnes-Hut quadtree pools (allocated lazily only when n > BARNES_HUT_THRESHOLD).
    private var qtCx = FloatArray(0)
    private var qtCy = FloatArray(0)
    private var qtMass = FloatArray(0)
    private var qtHalfSize = FloatArray(0)
    private var qtMinX = FloatArray(0)
    private var qtMinY = FloatArray(0)
    private var qtChild = IntArray(0)
    private var qtBody = IntArray(0)
    private var qtCount = 0
    private var qtStack = IntArray(0)

    init {
        placeInitialPositions()
    }

    private fun placeInitialPositions() {
        val nodes = graph.nodes
        val n = nodes.size
        if (n == 0) {
            isSettled = true
            return
        }
        val activeIdx = nodes.indexOfFirst { it.isActiveDoc }
        val goldenAngle = 2.3999632f
        for (i in 0 until n) {
            if (i == activeIdx && n > 1 && nodes.size <= 80) {
                x[i] = 0f
                y[i] = 0f
            } else {
                val r = 24f * sqrt((i + 1).toFloat())
                val angle = i * goldenAngle
                x[i] = r * cos(angle)
                y[i] = r * sin(angle)
            }
            vx[i] = 0f
            vy[i] = 0f
            pinned[i] = false
        }
        alpha = 1.0f
        isSettled = n <= 1
    }

    fun preservePositionsFrom(previous: ForceGraphSimulation) {
        val oldMap = previous.graph.idToIndex
        val nodes = graph.nodes
        var preserved = 0
        for (i in nodes.indices) {
            val oldIdx = oldMap[nodes[i].id] ?: continue
            if (oldIdx < previous.x.size) {
                val px = previous.x[oldIdx]
                val py = previous.y[oldIdx]
                if (px.isFinite() && py.isFinite()) {
                    x[i] = px
                    y[i] = py
                    preserved++
                }
            }
        }
        alpha = if (preserved > 0) 0.45f else 1.0f
        isSettled = nodes.size <= 1
    }

    fun reheat(targetAlpha: Float = 0.55f) {
        if (graph.nodes.size <= 1) return
        alpha = maxOf(alpha, targetAlpha.coerceIn(0.05f, 1.0f))
        isSettled = false
    }

    fun dragNode(index: Int, worldX: Float, worldY: Float) {
        if (index !in x.indices) return
        if (draggedIndex in pinned.indices && draggedIndex != index) {
            pinned[draggedIndex] = false
        }
        draggedIndex = index
        pinned[index] = true
        x[index] = if (worldX.isFinite()) worldX else x[index]
        y[index] = if (worldY.isFinite()) worldY else y[index]
        vx[index] = 0f
        vy[index] = 0f
        reheat(0.32f)
    }

    fun releaseDrag() {
        if (draggedIndex in pinned.indices) {
            pinned[draggedIndex] = false
        }
        draggedIndex = -1
        reheat(0.26f)
    }

    fun step(settings: GraphFilterSettings): Boolean {
        val n = graph.nodes.size
        if (n <= 1) {
            isSettled = true
            return false
        }
        if (isSettled && draggedIndex < 0) return false

        fx.fill(0f)
        fy.fill(0f)

        val nodes = graph.nodes

        // 1. Repulsion (pairwise for small graphs, flat Barnes-Hut quadtree for large graphs).
        val chargeStrength = settings.repelForce * 2600f
        if (n <= BARNES_HUT_THRESHOLD) {
            for (i in 0 until n) {
                val xi = x[i]
                val yi = y[i]
                for (j in i + 1 until n) {
                    val dx = xi - x[j]
                    val dy = yi - y[j]
                    val distSq = dx * dx + dy * dy + SOFTENING_SQ
                    val invDist = 1f / sqrt(distSq)
                    val force = chargeStrength / distSq
                    val fxij = dx * invDist * force
                    val fyij = dy * invDist * force
                    fx[i] += fxij
                    fy[i] += fyij
                    fx[j] -= fxij
                    fy[j] -= fyij
                }
            }
        } else {
            applyBarnesHutRepulsion(n, chargeStrength)
        }

        // 2. Link springs (deduplicated undirected pairs so bidirectional links apply 1x force).
        val baseLinkDist = settings.linkDistance
        val linkStrength = settings.linkForce * 0.095f
        for (e in springEdges) {
            val s = e.sourceIndex
            val t = e.targetIndex
            val dx = x[t] - x[s]
            val dy = y[t] - y[s]
            val dist = sqrt(dx * dx + dy * dy + 0.01f)
            val desiredDist = baseLinkDist * if (e.isTagEdge) 0.78f else 1.0f
            val degWeight = 1f / sqrt(maxOf(1, minOf(nodes[s].degree, nodes[t].degree)).toFloat())
            val displacement = dist - desiredDist
            val force = displacement * linkStrength * degWeight
            val nx = dx / dist
            val ny = dy / dist
            val fxs = nx * force
            val fys = ny * force
            fx[s] += fxs
            fy[s] += fys
            fx[t] -= fxs
            fy[t] -= fys
        }

        // 3. Center gravity (softer for orphans so they drift cleanly into an outer ring).
        val gravity = settings.centerForce * 0.045f
        for (i in 0 until n) {
            val factor = if (nodes[i].degree == 0) 0.45f else 1.0f
            fx[i] -= x[i] * gravity * factor
            fy[i] -= y[i] * gravity * factor
        }

        // 4. Velocity integration, damping & safety clamps.
        var maxSpeedSq = 0f
        val damping = 0.82f
        val maxSpeed = 48f
        val maxSpeedCapSq = maxSpeed * maxSpeed
        val stepScale = alpha.coerceIn(0.01f, 1.0f)

        for (i in 0 until n) {
            if (pinned[i]) {
                vx[i] = 0f
                vy[i] = 0f
                continue
            }
            var nvx = (vx[i] + fx[i] * stepScale) * damping
            var nvy = (vy[i] + fy[i] * stepScale) * damping
            if (!nvx.isFinite()) nvx = 0f
            if (!nvy.isFinite()) nvy = 0f
            val speedSq = nvx * nvx + nvy * nvy
            if (speedSq > maxSpeedCapSq) {
                val scale = maxSpeed / sqrt(speedSq)
                nvx *= scale
                nvy *= scale
            }
            vx[i] = nvx
            vy[i] = nvy
            var nx = x[i] + nvx
            var ny = y[i] + nvy
            if (!nx.isFinite() || !ny.isFinite()) {
                nx = 0f
                ny = 0f
                vx[i] = 0f
                vy[i] = 0f
            }
            x[i] = nx
            y[i] = ny
            val actualSpeedSq = nvx * nvx + nvy * nvy
            if (actualSpeedSq > maxSpeedSq) maxSpeedSq = actualSpeedSq
        }

        if (draggedIndex < 0) {
            alpha *= 0.985f
            if (alpha < 0.008f && maxSpeedSq < 0.01f) {
                alpha = 0f
                isSettled = true
                return false
            }
        } else {
            alpha = maxOf(alpha * 0.992f, 0.22f)
        }
        return true
    }

    private fun ensureQuadtreeCapacity(n: Int) {
        val neededNodes = maxOf(64, n * 6)
        if (qtMass.size < neededNodes) {
            qtCx = FloatArray(neededNodes)
            qtCy = FloatArray(neededNodes)
            qtMass = FloatArray(neededNodes)
            qtHalfSize = FloatArray(neededNodes)
            qtMinX = FloatArray(neededNodes)
            qtMinY = FloatArray(neededNodes)
            qtChild = IntArray(neededNodes * 4)
            qtBody = IntArray(neededNodes)
        }
        val neededStack = maxOf(128, n * 2)
        if (qtStack.size < neededStack) {
            qtStack = IntArray(neededStack)
        }
    }

    private fun allocQtNode(minX: Float, minY: Float, halfSize: Float): Int {
        if (qtCount >= qtMass.size) return -1
        val idx = qtCount++
        qtCx[idx] = 0f
        qtCy[idx] = 0f
        qtMass[idx] = 0f
        qtHalfSize[idx] = halfSize
        qtMinX[idx] = minX
        qtMinY[idx] = minY
        qtBody[idx] = -1
        val base = idx * 4
        qtChild[base] = -1
        qtChild[base + 1] = -1
        qtChild[base + 2] = -1
        qtChild[base + 3] = -1
        return idx
    }

    private fun applyBarnesHutRepulsion(n: Int, chargeStrength: Float) {
        ensureQuadtreeCapacity(n)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val xi = x[i]
            val yi = y[i]
            if (xi < minX) minX = xi
            if (xi > maxX) maxX = xi
            if (yi < minY) minY = yi
            if (yi > maxY) maxY = yi
        }
        val span = maxOf(maxX - minX, maxY - minY, 100f) + 20f
        val rootHalf = span * 0.5f
        val centerX = (minX + maxX) * 0.5f
        val centerY = (minY + maxY) * 0.5f

        qtCount = 0
        val root = allocQtNode(centerX - rootHalf, centerY - rootHalf, rootHalf)
        if (root < 0) return

        for (i in 0 until n) {
            insertBody(root, i, x[i], y[i], 0)
        }

        val thetaSq = BARNES_HUT_THETA * BARNES_HUT_THETA
        for (i in 0 until n) {
            val xi = x[i]
            val yi = y[i]
            var accX = 0f
            var accY = 0f
            var sp = 0
            qtStack[sp++] = root
            while (sp > 0) {
                val node = qtStack[--sp]
                val mass = qtMass[node]
                if (mass <= 0f) continue
                val body = qtBody[node]
                if (body == i && mass <= 1.001f) continue

                val dx = xi - qtCx[node]
                val dy = yi - qtCy[node]
                val distSq = dx * dx + dy * dy
                val base = node * 4
                val isLeaf = qtChild[base] < 0 && qtChild[base + 1] < 0 && qtChild[base + 2] < 0 && qtChild[base + 3] < 0
                val size = qtHalfSize[node] * 2f

                if (isLeaf || (size * size) < thetaSq * distSq) {
                    val softDistSq = distSq + SOFTENING_SQ
                    val invDist = 1f / sqrt(softDistSq)
                    val force = (chargeStrength * mass) / softDistSq
                    accX += dx * invDist * force
                    accY += dy * invDist * force
                } else {
                    for (q in 0..3) {
                        val child = qtChild[base + q]
                        if (child >= 0 && sp < qtStack.size) {
                            qtStack[sp++] = child
                        }
                    }
                }
            }
            fx[i] += accX
            fy[i] += accY
        }
    }

    private fun insertBody(root: Int, bodyIdx: Int, bx: Float, by: Float, startDepth: Int) {
        var node = root
        var depth = startDepth
        while (true) {
            val oldMass = qtMass[node]
            if (oldMass == 0f) {
                qtCx[node] = bx
                qtCy[node] = by
                qtMass[node] = 1f
                qtBody[node] = bodyIdx
                return
            }

            // Update node center of mass incrementally.
            val newMass = oldMass + 1f
            qtCx[node] = (qtCx[node] * oldMass + bx) / newMass
            qtCy[node] = (qtCy[node] * oldMass + by) / newMass
            qtMass[node] = newMass

            val base = node * 4
            val isLeaf = qtChild[base] < 0 && qtChild[base + 1] < 0 && qtChild[base + 2] < 0 && qtChild[base + 3] < 0

            // Safety cap: stop subdividing on max depth, pool limit, or coincident bodies.
            val existingBody = qtBody[node]
            if (depth >= MAX_QUADTREE_DEPTH || qtCount + 4 > qtMass.size) {
                return
            }
            if (isLeaf && existingBody >= 0) {
                val dx = x[existingBody] - bx
                val dy = y[existingBody] - by
                if (dx * dx + dy * dy < COINCIDENT_DIST_SQ) {
                    return
                }
                // Subdivide and push existing body into its quadrant first.
                val childHalf = qtHalfSize[node] * 0.5f
                val nodeMinX = qtMinX[node]
                val nodeMinY = qtMinY[node]
                val midX = nodeMinX + childHalf
                val midY = nodeMinY + childHalf

                val existingQuad = (if (x[existingBody] >= midX) 1 else 0) + (if (y[existingBody] >= midY) 2 else 0)
                val existingChild = ensureChild(node, existingQuad, nodeMinX, nodeMinY, childHalf)
                qtBody[node] = -1
                if (existingChild >= 0) {
                    qtCx[existingChild] = x[existingBody]
                    qtCy[existingChild] = y[existingBody]
                    qtMass[existingChild] = 1f
                    qtBody[existingChild] = existingBody
                }
            }

            val childHalf = qtHalfSize[node] * 0.5f
            val nodeMinX = qtMinX[node]
            val nodeMinY = qtMinY[node]
            val midX = nodeMinX + childHalf
            val midY = nodeMinY + childHalf
            val quad = (if (bx >= midX) 1 else 0) + (if (by >= midY) 2 else 0)
            val next = ensureChild(node, quad, nodeMinX, nodeMinY, childHalf)
            if (next < 0) return
            node = next
            depth++
        }
    }

    private fun ensureChild(node: Int, quad: Int, nodeMinX: Float, nodeMinY: Float, childHalf: Float): Int {
        val slot = node * 4 + quad
        val existing = qtChild[slot]
        if (existing >= 0) return existing
        val childMinX = if ((quad and 1) != 0) nodeMinX + childHalf else nodeMinX
        val childMinY = if ((quad and 2) != 0) nodeMinY + childHalf else nodeMinY
        val created = allocQtNode(childMinX, childMinY, childHalf)
        if (created >= 0) {
            qtChild[slot] = created
        }
        return created
    }

    fun computeBounds(): GraphBounds? {
        val n = graph.nodes.size
        if (n == 0) return null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val xi = x[i]
            val yi = y[i]
            if (!xi.isFinite() || !yi.isFinite()) continue
            val r = graph.nodes[i].baseRadius
            if (xi - r < minX) minX = xi - r
            if (xi + r > maxX) maxX = xi + r
            if (yi - r < minY) minY = yi - r
            if (yi + r > maxY) maxY = yi + r
        }
        if (!minX.isFinite()) return null
        return GraphBounds(minX, minY, maxX, maxY)
    }

    companion object {
        const val BARNES_HUT_THRESHOLD = 180
        private const val BARNES_HUT_THETA = 0.72f
        private const val SOFTENING_SQ = 25f
        private const val MAX_QUADTREE_DEPTH = 24
        private const val COINCIDENT_DIST_SQ = 0.0001f
    }
}
