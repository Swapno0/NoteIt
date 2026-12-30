package com.noteit.app

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.ui.editor.SharedEditorResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedEditorResourcesTest {

    private fun newShared(): SharedEditorResources =
        SharedEditorResources(maxContentBytes = 1024 * 1024, onEvictDirtyPage = { _, _, _ -> })

    private fun strokeContent(id: String): PageContent = PageContent(
        strokes = listOf(
            InkStroke(
                id = id,
                toolType = ToolType.BALLPOINT,
                colorArgb = 0xFF000000,
                strokeWidth = 4f,
                opacity = 1f,
                pressureSensitivity = 0.5f,
                smoothing = 0.4f,
                points = listOf(StrokePoint(10f, 20f, 0.5f, 1L), StrokePoint(30f, 40f, 0.5f, 2L))
            )
        )
    )

    private fun twoStrokeContent(): PageContent = PageContent(
        strokes = strokeContent("s1").strokes + strokeContent("s2").strokes
    )

    @Test
    fun staleSyncRefAfterLocalSaveReturnsSavedContentAndBlocksCachePoisoning() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-1"
        val oldRef = "@file:sync-old.nbin.gz"
        val newRef = "@file:p1.nbin.gz?v=1"
        val empty = PageContent()
        val oneStroke = strokeContent("s1")

        shared.putClean(p, oldRef, empty, fingerprint = "fp-old")
        val rev = shared.putLiveEdit(nb, p, oneStroke, "pane-sec", previousContentJson = oldRef)
        shared.markSaved(p, newRef, oneStroke, rev, fingerprint = "fp-new")

        assertTrue(shared.isSupersededStamp(p, oldRef))
        assertEquals(oneStroke, shared.getCleanIfStampMatches(p, oldRef))

        // Stale pre-save decode must NOT overwrite the newly saved content or fingerprint.
        shared.putClean(p, oldRef, empty, fingerprint = "fp-old")
        assertEquals(oneStroke, shared.getCached(p))
        assertEquals("fp-new", shared.lastSavedFingerprint(p))

        shared.confirmPersistedStamp(p, newRef)
        assertFalse(shared.isSupersededStamp(p, oldRef))
    }

    @Test
    fun staleBlankPageAfterFirstSaveDoesNotPoisonCache() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-blank"
        val newRef = "@file:p1.nbin.gz?v=1"
        val empty = PageContent()
        val oneStroke = strokeContent("s1")

        val rev = shared.putLiveEdit(nb, p, oneStroke, "pane-sec", previousContentJson = "")
        shared.markSaved(p, newRef, oneStroke, rev, fingerprint = "fp-new")

        assertTrue(shared.isSupersededStamp(p, ""))
        assertEquals(oneStroke, shared.getCleanIfStampMatches(p, ""))

        shared.putClean(p, "", empty, fingerprint = "fp-empty")
        assertEquals(oneStroke, shared.getCached(p))
        assertEquals("fp-new", shared.lastSavedFingerprint(p))

        shared.confirmPersistedStamp(p, newRef)
        assertFalse(shared.isSupersededStamp(p, ""))
    }

    @Test
    fun backToBackSavesSupersedeBothOldAndIntermediateStamps() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-2"
        val stamp0 = "@file:sync-0.nbin.gz"
        val stamp1 = "@file:p2.nbin.gz?v=1"
        val stamp2 = "@file:p2.nbin.gz?v=2"
        val oneStroke = strokeContent("s1")
        val twoStrokes = twoStrokeContent()

        shared.putClean(p, stamp0, PageContent(), fingerprint = "fp-0")
        val rev1 = shared.putLiveEdit(nb, p, oneStroke, "pane-sec", previousContentJson = stamp0)
        shared.markSaved(p, stamp1, oneStroke, rev1, fingerprint = "fp-1")
        val rev2 = shared.putLiveEdit(nb, p, twoStrokes, "pane-sec", previousContentJson = stamp1)
        shared.markSaved(p, stamp2, twoStrokes, rev2, fingerprint = "fp-2")

        assertEquals(twoStrokes, shared.getCleanIfStampMatches(p, stamp0))
        assertEquals(twoStrokes, shared.getCleanIfStampMatches(p, stamp1))

        // Confirming an intermediate stamp must NOT clear the superseded set.
        shared.confirmPersistedStamp(p, stamp1)
        assertTrue(shared.isSupersededStamp(p, stamp0))
        assertTrue(shared.isSupersededStamp(p, stamp1))

        // Confirming the latest persisted stamp clears all superseded stamps for that page.
        shared.confirmPersistedStamp(p, stamp2)
        assertFalse(shared.isSupersededStamp(p, stamp0))
        assertFalse(shared.isSupersededStamp(p, stamp1))
    }

    @Test
    fun remoteSyncNewRefIsNotTreatedAsSuperseded() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-3"
        val stamp1 = "@file:p3.nbin.gz?v=1"
        val remoteRef = "@file:sync-remote-brand-new.nbin.gz"
        val oneStroke = strokeContent("s1")

        val rev = shared.putLiveEdit(nb, p, oneStroke, "pane-sec", previousContentJson = "")
        shared.markSaved(p, stamp1, oneStroke, rev, fingerprint = "fp-1")

        assertFalse(shared.isSupersededStamp(p, remoteRef))
        assertNull(shared.getCleanIfStampMatches(p, remoteRef))
    }

    @Test
    fun clearingPageBackToBlankMakesBlankCurrentAndOldRefSuperseded() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-4"
        val stamp1 = "@file:p4.nbin.gz?v=1"
        val empty = PageContent()
        val oneStroke = strokeContent("s1")

        val rev1 = shared.putLiveEdit(nb, p, oneStroke, "pane-sec", previousContentJson = "")
        shared.markSaved(p, stamp1, oneStroke, rev1, fingerprint = "fp-1")
        val rev2 = shared.putLiveEdit(nb, p, empty, "pane-sec", previousContentJson = stamp1)
        shared.markSaved(p, "", empty, rev2, fingerprint = "fp-empty")

        assertFalse(shared.isSupersededStamp(p, ""))
        assertTrue(shared.isSupersededStamp(p, stamp1))
        assertEquals(empty, shared.getCleanIfStampMatches(p, stamp1))
    }

    @Test
    fun removePageClearsSupersededStamps() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-5"
        val oldRef = "@file:sync-old.nbin.gz"
        val newRef = "@file:p5.nbin.gz?v=1"

        val rev = shared.putLiveEdit(nb, p, strokeContent("s1"), "pane-sec", previousContentJson = oldRef)
        shared.markSaved(p, newRef, strokeContent("s1"), rev, fingerprint = "fp-1")
        assertTrue(shared.isSupersededStamp(p, oldRef))

        shared.removePage(p)
        assertFalse(shared.isSupersededStamp(p, oldRef))
    }

    @Test
    fun outOfOrderMarkSavedDoesNotOverwriteNewerSavedRevision() {
        val shared = newShared()
        val nb = "nb-1"
        val p = "page-ooo"
        val oneStroke = strokeContent("s1")
        val twoStrokes = twoStrokeContent()

        val rev1 = shared.putLiveEdit(nb, p, oneStroke, "pane-1", previousContentJson = "")
        val rev2 = shared.putLiveEdit(nb, p, twoStrokes, "pane-1", previousContentJson = "")

        shared.markSaved(p, "@file:p_v2.nbin.gz?v=2", twoStrokes, rev2, fingerprint = "fp-2")
        assertFalse(shared.isDirty(p))
        assertEquals(twoStrokes, shared.getCached(p))
        assertEquals("fp-2", shared.lastSavedFingerprint(p))

        // Older rev1 completes late — must be ignored completely.
        shared.markSaved(p, "@file:p_v1.nbin.gz?v=1", oneStroke, rev1, fingerprint = "fp-1")
        assertEquals(twoStrokes, shared.getCached(p))
        assertEquals("fp-2", shared.lastSavedFingerprint(p))
    }

    @Test
    fun putExternalContentTracksRevisionAndProtectsDirtyEntriesDuringEviction() {
        val evicted = mutableListOf<String>()
        val shared = SharedEditorResources(
            maxContentBytes = 1024,
            onEvictDirtyPage = { _, pageId, _ -> evicted.add(pageId) }
        )
        val nb = "nb-1"
        val dirtyPage = "page-dirty"
        val rev1 = shared.putExternalContent(nb, dirtyPage, strokeContent("s1"), "pane-1")
        assertTrue(shared.isDirty(dirtyPage))

        // Inserting another heavy page must NOT evict the dirty page.
        shared.putClean("page-clean-1", "@file:c1.nbin.gz", twoStrokeContent())
        shared.putClean("page-clean-2", "@file:c2.nbin.gz", twoStrokeContent())
        assertTrue(evicted.isEmpty())
        assertTrue(shared.isDirty(dirtyPage))

        // A concurrent newer edit must survive rev1 finishing.
        val rev2 = shared.putLiveEdit(nb, dirtyPage, twoStrokeContent(), "pane-1")
        shared.markSaved(dirtyPage, "@file:d1.nbin.gz", strokeContent("s1"), rev1, fingerprint = "fp-1")
        assertTrue(shared.isDirty(dirtyPage))
        shared.markSaved(dirtyPage, "@file:d2.nbin.gz", twoStrokeContent(), rev2, fingerprint = "fp-2")
        assertFalse(shared.isDirty(dirtyPage))
    }
}
