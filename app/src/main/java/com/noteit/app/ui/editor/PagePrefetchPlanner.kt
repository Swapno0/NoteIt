package com.noteit.app.ui.editor

import kotlinx.coroutines.Job

enum class ScrollDirection {
    FORWARD,
    BACKWARD,
    NONE
}

/**
 * Computes directional, active-first page decode windows shared by both the primary editor
 * and split/popup secondary editors.
 */
object PagePrefetchPlanner {

    fun computeDirection(previousIndex: Int, currentIndex: Int): ScrollDirection = when {
        currentIndex > previousIndex -> ScrollDirection.FORWARD
        currentIndex < previousIndex -> ScrollDirection.BACKWARD
        else -> ScrollDirection.NONE
    }

    fun planDecodeWindow(
        totalPages: Int,
        activeIndex: Int,
        direction: ScrollDirection,
        aheadRadius: Int,
        behindRadius: Int
    ): List<Int> {
        if (totalPages <= 0) return emptyList()
        val safeActive = activeIndex.coerceIn(0, totalPages - 1)
        val ahead = aheadRadius.coerceAtLeast(0)
        val behind = behindRadius.coerceAtLeast(0)
        val result = ArrayList<Int>(1 + ahead + behind)
        result.add(safeActive)

        when (direction) {
            ScrollDirection.FORWARD -> {
                for (d in 1..ahead) {
                    val idx = safeActive + d
                    if (idx < totalPages) result.add(idx)
                }
                for (d in 1..behind) {
                    val idx = safeActive - d
                    if (idx >= 0) result.add(idx)
                }
            }

            ScrollDirection.BACKWARD -> {
                for (d in 1..ahead) {
                    val idx = safeActive - d
                    if (idx >= 0) result.add(idx)
                }
                for (d in 1..behind) {
                    val idx = safeActive + d
                    if (idx < totalPages) result.add(idx)
                }
            }

            ScrollDirection.NONE -> {
                val maxDist = maxOf(ahead, behind)
                for (d in 1..maxDist) {
                    if (d <= ahead) {
                        val fwd = safeActive + d
                        if (fwd < totalPages) result.add(fwd)
                    }
                    if (d <= behind) {
                        val bwd = safeActive - d
                        if (bwd >= 0) result.add(bwd)
                    }
                }
            }
        }
        return result
    }
}

/**
 * Tracks in-flight page JSON decode jobs and lower-priority native ink mesh warm-up jobs so
 * skipped pages are cancelled immediately when the user fast-flings past them.
 */
internal class PageDecodeJobTracker {
    private val lock = Any()
    private val decodeJobs = HashMap<String, Job>()
    private val warmJobs = HashMap<String, Job>()

    fun isDecoding(pageId: String): Boolean = synchronized(lock) {
        decodeJobs[pageId]?.isActive == true
    }

    fun isWarming(pageId: String): Boolean = synchronized(lock) {
        warmJobs[pageId]?.isActive == true
    }

    fun registerDecode(pageId: String, job: Job) {
        synchronized(lock) {
            decodeJobs[pageId] = job
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (decodeJobs[pageId] === job) {
                    decodeJobs.remove(pageId)
                }
            }
        }
    }

    fun registerWarm(pageId: String, job: Job) {
        synchronized(lock) {
            warmJobs[pageId]?.cancel()
            warmJobs[pageId] = job
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (warmJobs[pageId] === job) {
                    warmJobs.remove(pageId)
                }
            }
        }
    }

    fun cancelOutsideWindow(keepPageIds: Set<String>) {
        val toCancel = ArrayList<Job>()
        synchronized(lock) {
            val decodeIt = decodeJobs.entries.iterator()
            while (decodeIt.hasNext()) {
                val entry = decodeIt.next()
                if (entry.key !in keepPageIds) {
                    toCancel.add(entry.value)
                    decodeIt.remove()
                }
            }
            val warmIt = warmJobs.entries.iterator()
            while (warmIt.hasNext()) {
                val entry = warmIt.next()
                if (entry.key !in keepPageIds) {
                    toCancel.add(entry.value)
                    warmIt.remove()
                }
            }
        }
        for (job in toCancel) {
            job.cancel()
        }
    }

    fun cancelAll() {
        val toCancel = ArrayList<Job>()
        synchronized(lock) {
            toCancel.addAll(decodeJobs.values)
            toCancel.addAll(warmJobs.values)
            decodeJobs.clear()
            warmJobs.clear()
        }
        for (job in toCancel) {
            job.cancel()
        }
    }
}
