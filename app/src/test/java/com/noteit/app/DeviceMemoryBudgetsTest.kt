package com.noteit.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMemoryBudgetsTest {

    @Test
    fun tiersClassifyPhysicalRamAndLowRamFlagAccurately() {
        val phone4gb = DeviceMemoryProfile(totalRamMb = 3900L, memoryClassMb = 256, isLowRamDevice = false)
        val lowFlagOnBigRam = DeviceMemoryProfile(totalRamMb = 12288L, memoryClassMb = 512, isLowRamDevice = true)
        val tablet6gb = DeviceMemoryProfile(totalRamMb = 6144L, memoryClassMb = 512, isLowRamDevice = false)
        val tablet8gb = DeviceMemoryProfile(totalRamMb = 8192L, memoryClassMb = 512, isLowRamDevice = false)
        val tabS9Ultra12gb = DeviceMemoryProfile(totalRamMb = 12288L, memoryClassMb = 512, isLowRamDevice = false)

        assertEquals(MemoryTier.LOW, DeviceMemoryBudgets.effectiveTier(phone4gb))
        assertEquals(MemoryTier.LOW, DeviceMemoryBudgets.effectiveTier(lowFlagOnBigRam))
        assertEquals(MemoryTier.MID, DeviceMemoryBudgets.effectiveTier(tablet6gb))
        assertEquals(MemoryTier.HIGH, DeviceMemoryBudgets.effectiveTier(tablet8gb))
        assertEquals(MemoryTier.ULTRA, DeviceMemoryBudgets.effectiveTier(tabS9Ultra12gb))
    }

    @Test
    fun budgetsScaleMonotonicallyAndHit12GbTargets() {
        val mb = 1024 * 1024
        val low = DeviceMemoryProfile(totalRamMb = 4096L, memoryClassMb = 256)
        val mid = DeviceMemoryProfile(totalRamMb = 6144L, memoryClassMb = 512)
        val high = DeviceMemoryProfile(totalRamMb = 8192L, memoryClassMb = 512)
        val ultra = DeviceMemoryProfile(totalRamMb = 12288L, memoryClassMb = 512)

        assertEquals(25_000, DeviceMemoryBudgets.nativeInkStrokeCacheEntries(ultra))
        assertEquals(320 * mb, DeviceMemoryBudgets.pageRasterCacheBytes(ultra))
        assertEquals(256 * mb, DeviceMemoryBudgets.pdfPageCacheBytes(ultra))
        assertEquals(256 * mb, DeviceMemoryBudgets.pageTileCacheBytes(ultra))
        assertEquals(48 * mb, DeviceMemoryBudgets.pageTileCacheBytes(low))
        assertEquals(128 * mb, DeviceMemoryBudgets.imageBitmapCacheBytes(ultra))
        assertEquals(24 * mb, DeviceMemoryBudgets.undoBudgetBytesPerPage(ultra))
        assertEquals(100, DeviceMemoryBudgets.undoMaxSteps(ultra))
        assertEquals(20, DeviceMemoryBudgets.maxUndoPages(ultra))

        assertTrue(DeviceMemoryBudgets.nativeInkStrokeCacheEntries(low) < DeviceMemoryBudgets.nativeInkStrokeCacheEntries(mid))
        assertTrue(DeviceMemoryBudgets.nativeInkStrokeCacheEntries(mid) < DeviceMemoryBudgets.nativeInkStrokeCacheEntries(high))
        assertTrue(DeviceMemoryBudgets.nativeInkStrokeCacheEntries(high) < DeviceMemoryBudgets.nativeInkStrokeCacheEntries(ultra))

        assertTrue(DeviceMemoryBudgets.pageRasterCacheBytes(low) < DeviceMemoryBudgets.pageRasterCacheBytes(mid))
        assertTrue(DeviceMemoryBudgets.pageRasterCacheBytes(mid) < DeviceMemoryBudgets.pageRasterCacheBytes(high))
        assertTrue(DeviceMemoryBudgets.pageRasterCacheBytes(high) < DeviceMemoryBudgets.pageRasterCacheBytes(ultra))

        assertTrue(DeviceMemoryBudgets.pdfPageCacheBytes(low) < DeviceMemoryBudgets.pdfPageCacheBytes(ultra))
        assertTrue(DeviceMemoryBudgets.undoBudgetBytesPerPage(low) < DeviceMemoryBudgets.undoBudgetBytesPerPage(ultra))
        assertTrue(DeviceMemoryBudgets.primaryPageContentBudgetBytes(low) < DeviceMemoryBudgets.primaryPageContentBudgetBytes(ultra))
        assertTrue(DeviceMemoryBudgets.sharedPageContentBudgetBytes(low) < DeviceMemoryBudgets.sharedPageContentBudgetBytes(ultra))
        assertTrue(DeviceMemoryBudgets.secondaryPageContentBudgetBytes(low) < DeviceMemoryBudgets.secondaryPageContentBudgetBytes(ultra))
    }
}
