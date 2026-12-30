package com.noteit.app

/**
 * Memory tier derived from the device's physical RAM rather than only the ART heap limit.
 */
enum class MemoryTier {
    LOW,
    MID,
    HIGH,
    ULTRA
}

data class DeviceMemoryProfile(
    val totalRamMb: Long,
    val memoryClassMb: Int,
    val isLowRamDevice: Boolean = false
)

/**
 * Physical-RAM-aware cache and history budgets shared across ink, raster, PDF, image, page
 * content, and delta undo/redo caches.
 *
 * A 12 GB tablet (e.g. Galaxy Tab S9 Ultra) gets generous native/GPU cache budgets while a
 * 4 GB phone stays lean and safe.
 */
object DeviceMemoryBudgets {
    private const val MB = 1024 * 1024

    fun effectiveTier(profile: DeviceMemoryProfile): MemoryTier {
        if (profile.isLowRamDevice || profile.totalRamMb <= 4500L) return MemoryTier.LOW
        val ramTier = when {
            profile.totalRamMb >= 10240L -> MemoryTier.ULTRA
            profile.totalRamMb >= 7168L -> MemoryTier.HIGH
            else -> MemoryTier.MID
        }
        val mc = profile.memoryClassMb
        if (mc <= 0) return ramTier
        val heapCapTier = when {
            mc <= 192 -> MemoryTier.LOW
            mc <= 384 -> MemoryTier.MID
            else -> MemoryTier.ULTRA
        }
        return if (heapCapTier.ordinal < ramTier.ordinal) heapCapTier else ramTier
    }

    private fun clampToHeapFraction(bytes: Int, profile: DeviceMemoryProfile, fraction: Float): Int {
        val mc = profile.memoryClassMb
        if (mc <= 0) return bytes
        val cap = (mc.toLong() * MB * fraction).toInt().coerceAtLeast(2 * MB)
        return minOf(bytes, cap)
    }

    fun nativeInkStrokeCacheEntries(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 3_500
        MemoryTier.MID -> 8_000
        MemoryTier.HIGH -> 15_000
        MemoryTier.ULTRA -> 25_000
    }

    fun pageRasterCacheBytes(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 48 * MB
        MemoryTier.MID -> 128 * MB
        MemoryTier.HIGH -> 200 * MB
        MemoryTier.ULTRA -> 320 * MB
    }

    fun pdfPageCacheBytes(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 48 * MB
        MemoryTier.MID -> 112 * MB
        MemoryTier.HIGH -> 176 * MB
        MemoryTier.ULTRA -> 256 * MB
    }

    fun pageTileCacheBytes(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 48 * MB
        MemoryTier.MID -> 112 * MB
        MemoryTier.HIGH -> 176 * MB
        MemoryTier.ULTRA -> 256 * MB
    }

    fun imageBitmapCacheBytes(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 24 * MB
        MemoryTier.MID -> 48 * MB
        MemoryTier.HIGH -> 80 * MB
        MemoryTier.ULTRA -> 128 * MB
    }

    fun primaryPageContentBudgetBytes(profile: DeviceMemoryProfile): Int {
        val base = when (effectiveTier(profile)) {
            MemoryTier.LOW -> 24 * MB
            MemoryTier.MID -> 40 * MB
            MemoryTier.HIGH -> 56 * MB
            MemoryTier.ULTRA -> 72 * MB
        }
        return clampToHeapFraction(base, profile, 0.20f)
    }

    fun sharedPageContentBudgetBytes(profile: DeviceMemoryProfile): Int {
        val base = when (effectiveTier(profile)) {
            MemoryTier.LOW -> 32 * MB
            MemoryTier.MID -> 56 * MB
            MemoryTier.HIGH -> 80 * MB
            MemoryTier.ULTRA -> 104 * MB
        }
        return clampToHeapFraction(base, profile, 0.25f)
    }

    fun secondaryPageContentBudgetBytes(profile: DeviceMemoryProfile): Int {
        val base = when (effectiveTier(profile)) {
            MemoryTier.LOW -> 12 * MB
            MemoryTier.MID -> 20 * MB
            MemoryTier.HIGH -> 28 * MB
            MemoryTier.ULTRA -> 36 * MB
        }
        return clampToHeapFraction(base, profile, 0.10f)
    }

    fun undoBudgetBytesPerPage(profile: DeviceMemoryProfile): Int {
        val base = when (effectiveTier(profile)) {
            MemoryTier.LOW -> 4 * MB
            MemoryTier.MID -> 8 * MB
            MemoryTier.HIGH -> 16 * MB
            MemoryTier.ULTRA -> 24 * MB
        }
        return clampToHeapFraction(base, profile, 0.08f)
    }

    fun undoMaxSteps(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 40
        MemoryTier.MID -> 60
        MemoryTier.HIGH -> 80
        MemoryTier.ULTRA -> 100
    }

    fun maxUndoPages(profile: DeviceMemoryProfile): Int = when (effectiveTier(profile)) {
        MemoryTier.LOW -> 6
        MemoryTier.MID -> 10
        MemoryTier.HIGH -> 14
        MemoryTier.ULTRA -> 20
    }
}
