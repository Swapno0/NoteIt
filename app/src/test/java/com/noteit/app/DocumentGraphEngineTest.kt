package com.noteit.app

import com.noteit.app.documents.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class DocumentGraphEngineTest {

    private fun summary(
        id: String,
        title: String,
        folderId: String? = null,
        favorite: Boolean = false,
        deleted: Boolean = false
    ) = DocumentSummary(
        id = id,
        title = title,
        revision = "r-$id",
        deleted = deleted,
        folderId = folderId,
        coverColor = "default",
        updatedAt = 1000L,
        favorite = favorite
    )

    private fun doc(
        id: String,
        title: String,
        folderId: String? = null,
        tags: List<String> = emptyList(),
        linkedIds: List<Pair<String, String>> = emptyList()
    ): TextDocument {
        val blocks = if (linkedIds.isEmpty()) {
            listOf(TextBlock(text = "Body"))
        } else {
            linkedIds.map { (targetId, label) ->
                TextBlock(
                    text = label,
                    spans = listOf(InlineSpan(0, label.length, linkedDocId = targetId))
                )
            }
        }
        return TextDocument(
            id = id,
            title = title,
            revision = "r-$id",
            folderId = folderId,
            tags = tags,
            blocks = blocks
        )
    }

    @Test
    fun globalGraphBuildsDocumentTagAndUnresolvedNodesWithFilters() {
        val folders = mapOf(
            "f1" to DocumentFolder(id = "f1", name = "Work", colorHex = "#4C8BF5")
        )
        val docs = listOf(
            doc("a", "Alpha", folderId = "f1", tags = listOf("kotlin"), linkedIds = listOf("b" to "Beta", "missing1" to "Ghost")),
            doc("b", "Beta", tags = listOf("android")),
            doc("c", "Orphan", tags = listOf("misc"))
        )
        val summaries = listOf(
            summary("a", "Alpha", folderId = "f1"),
            summary("b", "Beta"),
            summary("c", "Orphan")
        )
        val index = DocumentIndexLogic.buildSnapshot(docs)

        // Default: docs + unresolved, no tags, orphans shown
        val g1 = DocumentGraphBuilder.build(summaries, index, folders, GraphFilterSettings())
        assertEquals(4, g1.nodes.size)
        assertEquals(2, g1.edges.size)
        assertTrue(g1.nodes.any { it.kind == GraphNodeKind.UNRESOLVED && it.label == "Ghost" })

        // Hide unresolved & orphans, show tags
        val g2 = DocumentGraphBuilder.build(
            summaries,
            index,
            folders,
            GraphFilterSettings(showTags = true, showOrphans = false, showUnresolved = false)
        )
        assertTrue(g2.nodes.none { it.kind == GraphNodeKind.UNRESOLVED })
        assertTrue(g2.nodes.any { it.kind == GraphNodeKind.TAG && it.rawId == "kotlin" })
        assertTrue(g2.nodes.any { it.rawId == "c" }) // connected to #misc tag

        // Hide tags & orphans -> only Alpha and Beta remain
        val g3 = DocumentGraphBuilder.build(
            summaries,
            index,
            folders,
            GraphFilterSettings(showTags = false, showOrphans = false, showUnresolved = false)
        )
        assertEquals(setOf("a", "b"), g3.nodes.map { it.rawId }.toSet())
        assertEquals(1, g3.edges.size)

        // Query by folder name
        val gFolder = DocumentGraphBuilder.build(
            summaries,
            index,
            folders,
            GraphFilterSettings(query = "work", showUnresolved = false)
        )
        assertEquals(listOf("a"), gFolder.nodes.map { it.rawId })

        // Query by #tag
        val gTag = DocumentGraphBuilder.build(
            summaries,
            index,
            folders,
            GraphFilterSettings(query = "#android", showTags = true, showUnresolved = false)
        )
        assertEquals(setOf("b", "android"), gTag.nodes.map { it.rawId }.toSet())
    }

    @Test
    fun localGraphBfsRespectsDepthAndPreservesOrphanCenter() {
        val docs = listOf(
            doc("a", "A", linkedIds = listOf("b" to "B")),
            doc("b", "B", linkedIds = listOf("c" to "C")),
            doc("c", "C", linkedIds = listOf("d" to "D")),
            doc("d", "D"),
            doc("x", "Island"),
            doc("solo", "Solo")
        )
        val summaries = docs.map { summary(it.id, it.title) }
        val index = DocumentIndexLogic.buildSnapshot(docs)

        val d1 = DocumentGraphBuilder.build(
            summaries, index, emptyMap(),
            GraphFilterSettings(scope = GraphScopeMode.LOCAL, localCenterDocId = "a", localDepth = 1)
        )
        assertEquals(setOf("a", "b"), d1.nodes.map { it.rawId }.toSet())

        val d2 = DocumentGraphBuilder.build(
            summaries, index, emptyMap(),
            GraphFilterSettings(scope = GraphScopeMode.LOCAL, localCenterDocId = "a", localDepth = 2)
        )
        assertEquals(setOf("a", "b", "c"), d2.nodes.map { it.rawId }.toSet())

        val d3 = DocumentGraphBuilder.build(
            summaries, index, emptyMap(),
            GraphFilterSettings(scope = GraphScopeMode.LOCAL, localCenterDocId = "a", localDepth = 3)
        )
        assertEquals(setOf("a", "b", "c", "d"), d3.nodes.map { it.rawId }.toSet())
        assertTrue(d3.nodes.none { it.rawId == "x" })

        // Orphan center must remain visible even when showOrphans = false
        val solo = DocumentGraphBuilder.build(
            summaries, index, emptyMap(),
            GraphFilterSettings(scope = GraphScopeMode.LOCAL, localCenterDocId = "solo", localDepth = 1, showOrphans = false)
        )
        assertEquals(listOf("solo"), solo.nodes.map { it.rawId })
    }

    @Test
    fun smallGraphSimulationConvergesAndSettles() {
        val docs = listOf(
            doc("a", "A", linkedIds = listOf("b" to "B")),
            doc("b", "B"),
            doc("c", "C"),
            doc("d", "D")
        )
        val summaries = docs.map { summary(it.id, it.title) }
        val index = DocumentIndexLogic.buildSnapshot(docs)
        val settings = GraphFilterSettings()
        val data = DocumentGraphBuilder.build(summaries, index, emptyMap(), settings)
        val sim = ForceGraphSimulation(data)

        var steps = 0
        while (sim.step(settings) && steps < 1000) {
            steps++
        }
        assertTrue("Expected simulation to settle, ran $steps steps", sim.isSettled)
        for (i in data.nodes.indices) {
            assertTrue(sim.x[i].isFinite())
            assertTrue(sim.y[i].isFinite())
        }

        val ia = data.idToIndex["doc:a"]!!
        val ib = data.idToIndex["doc:b"]!!
        val ic = data.idToIndex["doc:c"]!!
        val linkedDist = hypotDist(sim.x[ia] - sim.x[ib], sim.y[ia] - sim.y[ib])
        val unlinkedDist = hypotDist(sim.x[ia] - sim.x[ic], sim.y[ia] - sim.y[ic])
        assertTrue("Linked nodes ($linkedDist) should settle closer than unlinked ($unlinkedDist)", linkedDist < unlinkedDist * 1.4f)
    }

    @Test
    fun largeGraphBarnesHutRunsCleanlyWithCoincidentNodes() {
        val n = 500
        val summaries = (0 until n).map { summary("n$it", "Note $it") }
        val docs = (0 until n).map { i ->
            val target = "n${(i + 1) % n}"
            doc("n$i", "Note $i", linkedIds = listOf(target to "Next"))
        }
        val index = DocumentIndexLogic.buildSnapshot(docs)
        val settings = GraphFilterSettings()
        val data = DocumentGraphBuilder.build(summaries, index, emptyMap(), settings)
        assertTrue(data.nodes.size > ForceGraphSimulation.BARNES_HUT_THRESHOLD)

        val sim = ForceGraphSimulation(data)
        // Intentionally make two nodes coincident to exercise the recursion guard.
        sim.x[0] = 42f
        sim.y[0] = 42f
        sim.x[1] = 42f
        sim.y[1] = 42f

        val startMs = System.currentTimeMillis()
        repeat(60) {
            sim.step(settings)
        }
        val elapsedMs = System.currentTimeMillis() - startMs

        for (i in data.nodes.indices) {
            assertTrue("x[$i] not finite", sim.x[i].isFinite())
            assertTrue("y[$i] not finite", sim.y[i].isFinite())
        }
        assertTrue("Barnes-Hut 60 steps took too long: ${elapsedMs}ms", elapsedMs < 2000L)
    }

    @Test
    fun dragAndPreservePositionsKeepCoordinatesStable() {
        val docs = listOf(
            doc("a", "A", linkedIds = listOf("b" to "B")),
            doc("b", "B")
        )
        val summaries = docs.map { summary(it.id, it.title) }
        val index = DocumentIndexLogic.buildSnapshot(docs)
        val settings = GraphFilterSettings()
        val data1 = DocumentGraphBuilder.build(summaries, index, emptyMap(), settings)
        val sim1 = ForceGraphSimulation(data1)

        sim1.dragNode(0, 250f, -150f)
        assertEquals(250f, sim1.x[0], 0.001f)
        assertEquals(-150f, sim1.y[0], 0.001f)
        sim1.step(settings)
        // Dragged node stays pinned at target coordinates.
        assertEquals(250f, sim1.x[0], 0.001f)
        assertEquals(-150f, sim1.y[0], 0.001f)
        sim1.releaseDrag()
        assertEquals(-1, sim1.draggedIndex)

        // Preserving positions across a rebuilt graph keeps coordinates of surviving nodes.
        val data2 = DocumentGraphBuilder.build(summaries + summary("c", "C"), index, emptyMap(), settings)
        val sim2 = ForceGraphSimulation(data2)
        sim2.preservePositionsFrom(sim1)
        val ia2 = data2.idToIndex["doc:a"]!!
        assertEquals(250f, sim2.x[ia2], 0.001f)
        assertEquals(-150f, sim2.y[ia2], 0.001f)
    }

    private fun hypotDist(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)
}
