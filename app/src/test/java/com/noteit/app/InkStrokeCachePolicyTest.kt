package com.noteit.app

import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.model.InkStroke
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InkStrokeCachePolicyTest {

    @Test
    fun recommendsHandwritingFirstCacheTiersByMemoryClass() {
        assertEquals(2000, InkStrokeBridge.computeRecommendedCacheSize(128))
        assertEquals(2000, InkStrokeBridge.computeRecommendedCacheSize(191))
        assertEquals(3500, InkStrokeBridge.computeRecommendedCacheSize(192))
        assertEquals(6000, InkStrokeBridge.computeRecommendedCacheSize(256))
        assertEquals(6000, InkStrokeBridge.computeRecommendedCacheSize(511))
        assertEquals(10000, InkStrokeBridge.computeRecommendedCacheSize(512))
        assertEquals(10000, InkStrokeBridge.computeRecommendedCacheSize(1024))
    }

    @Test
    fun getCachedNativeStroke_returnsNullWithoutBuildingWhenCold() {
        val stroke = InkStroke(
            id = "cold-stroke",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = emptyList()
        )
        assertNull(InkStrokeBridge.getCachedNativeStroke(stroke, isDarkPaper = false))
    }
}
