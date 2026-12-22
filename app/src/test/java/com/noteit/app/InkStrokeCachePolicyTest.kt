package com.noteit.app

import com.noteit.app.ink.InkStrokeBridge
import org.junit.Assert.assertEquals
import org.junit.Test

class InkStrokeCachePolicyTest {

    @Test
    fun recommendsExpectedCacheTiersByMemoryClass() {
        assertEquals(1500, InkStrokeBridge.computeRecommendedCacheSize(128))
        assertEquals(1500, InkStrokeBridge.computeRecommendedCacheSize(191))
        assertEquals(2000, InkStrokeBridge.computeRecommendedCacheSize(192))
        assertEquals(2800, InkStrokeBridge.computeRecommendedCacheSize(256))
        assertEquals(2800, InkStrokeBridge.computeRecommendedCacheSize(511))
        assertEquals(4000, InkStrokeBridge.computeRecommendedCacheSize(512))
        assertEquals(4000, InkStrokeBridge.computeRecommendedCacheSize(1024))
    }
}
