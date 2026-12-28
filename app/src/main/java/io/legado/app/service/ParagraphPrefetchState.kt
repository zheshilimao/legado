package io.legado.app.service

internal const val TTS_PREFETCH_SEGMENT_LIMIT = 15
internal const val TTS_PREFETCH_PAGE_LIMIT = 2
internal const val NEXT_CHAPTER_TTS_PREFETCH_ITEM_LIMIT = TTS_PREFETCH_SEGMENT_LIMIT

/** How many upcoming segments remain in the lookahead window after the current segment. */
internal fun remainingPrefetchSegmentBudget(
    totalSegments: Int,
    currentIndex: Int,
    limit: Int = TTS_PREFETCH_SEGMENT_LIMIT,
): Int {
    if (limit <= 0) return 0
    if (totalSegments <= 0) return limit
    val afterCurrent = (totalSegments - currentIndex - 1).coerceAtLeast(0)
    return (limit - afterCurrent).coerceAtLeast(0)
}

internal data class NextChapterPrefetchWindow(
    val segmentLimit: Int,
    val pageLimit: Int,
) {
    val isAvailable: Boolean get() = segmentLimit > 0 && pageLimit > 0
}

/**
 * Lookahead window for the next chapter, measured from the current segment.
 * The 15-segment budget and the two-page budget both include the current
 * chapter's remaining tail, so speculative downloads never exceed the window.
 */
internal fun nextChapterPrefetchWindow(
    totalSegments: Int,
    currentIndex: Int,
    currentPageIndex: Int,
    pageSize: Int,
    segmentLimit: Int = TTS_PREFETCH_SEGMENT_LIMIT,
    pageLimit: Int = TTS_PREFETCH_PAGE_LIMIT,
): NextChapterPrefetchWindow {
    if (segmentLimit <= 0 || pageLimit <= 0 || pageSize <= 0 ||
        currentPageIndex !in 0 until pageSize
    ) return NextChapterPrefetchWindow(0, 0)
    val segmentBudget = remainingPrefetchSegmentBudget(totalSegments, currentIndex, segmentLimit)
    // The window covers the current page plus (pageLimit - 1) following pages.
    val currentChapterTailPages = pageSize - currentPageIndex
    val pageBudget = (pageLimit - currentChapterTailPages).coerceAtLeast(0)
    return NextChapterPrefetchWindow(segmentBudget, pageBudget)
}

/** Whether a segment index is inside the bounded current-chapter lookahead window. */
internal fun isWithinPrefetchWindow(
    currentIndex: Int,
    targetIndex: Int,
    currentPageIndex: Int,
    targetPageIndex: Int,
    segmentLimit: Int = TTS_PREFETCH_SEGMENT_LIMIT,
    pageLimit: Int = TTS_PREFETCH_PAGE_LIMIT,
): Boolean {
    if (targetIndex <= currentIndex) return true
    if (segmentLimit <= 0 || pageLimit <= 0) return false
    val segmentDistance = targetIndex - currentIndex
    if (segmentDistance > segmentLimit) return false
    if (currentPageIndex < 0 || targetPageIndex < 0) return false
    // Keep playback gapless when a single segment spans across page boundaries.
    if (segmentDistance == 1) return true
    return targetPageIndex - currentPageIndex <= pageLimit - 1
}

/** One event-driven attempt per target; waiting never schedules timers or retries. */
internal class ParagraphPrefetchState<K : Any> {
    private var target: K? = null
    private var attempted = false
    private var loading = false

    fun arm(key: K) {
        if (target == key) return
        target = key
        attempted = false
        loading = false
    }

    fun claimAttempt(key: K): Boolean {
        if (target != key || attempted) return false
        attempted = true
        return true
    }

    fun claimLoad(key: K): Boolean {
        if (target != key || attempted || loading) return false
        loading = true
        return true
    }

    fun isPending(key: K): Boolean = target == key && !attempted

    fun clear() {
        target = null
        attempted = false
        loading = false
    }
}
