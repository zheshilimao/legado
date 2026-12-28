package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParagraphPrefetchStateTest {
    @Test fun prefetchWindowLimitsNextChapterToRemainingSegmentsAndTwoPages() {
        assertEquals(6, remainingPrefetchSegmentBudget(10, 0))
        assertEquals(0, remainingPrefetchSegmentBudget(16, 0))
        assertEquals(15, remainingPrefetchSegmentBudget(10, 9))
        assertEquals(11, remainingPrefetchSegmentBudget(40, 35))
        assertEquals(0, remainingPrefetchSegmentBudget(10, 0, limit = 0))

        // One-page current chapter leaves one of the two pages for the next chapter.
        val singlePage = nextChapterPrefetchWindow(10, 9, 0, 1)
        assertEquals(15, singlePage.segmentLimit)
        assertEquals(1, singlePage.pageLimit)
        assertTrue(singlePage.isAvailable)

        // Starting on page 0 of a two-page chapter consumes both pages before the next chapter.
        val twoPagesFromStart = nextChapterPrefetchWindow(5, 4, 0, 2)
        assertEquals(15, twoPagesFromStart.segmentLimit)
        assertEquals(0, twoPagesFromStart.pageLimit)
        assertFalse(twoPagesFromStart.isAvailable)

        // On the last page of a multi-page chapter only one tail page remains in the window.
        val lastPage = nextChapterPrefetchWindow(5, 4, 1, 2)
        assertEquals(15, lastPage.segmentLimit)
        assertEquals(1, lastPage.pageLimit)
        val middlePage = nextChapterPrefetchWindow(5, 4, 1, 3)
        assertEquals(0, middlePage.pageLimit)
        val threePageLast = nextChapterPrefetchWindow(5, 4, 2, 3)
        assertEquals(1, threePageLast.pageLimit)

        // Remaining current-chapter segments share the 15-segment window with the next chapter.
        val partialSegments = nextChapterPrefetchWindow(3, 0, 0, 1)
        assertEquals(13, partialSegments.segmentLimit)
        assertEquals(1, partialSegments.pageLimit)
        val overSegments = nextChapterPrefetchWindow(20, 0, 0, 1)
        assertEquals(0, overSegments.segmentLimit)
        assertEquals(1, overSegments.pageLimit)
        assertFalse(overSegments.isAvailable)

        assertFalse(nextChapterPrefetchWindow(5, 4, -1, 1).isAvailable)
        assertFalse(nextChapterPrefetchWindow(5, 4, 0, 0).isAvailable)
        assertFalse(nextChapterPrefetchWindow(5, 4, 2, 2).isAvailable)
        assertFalse(nextChapterPrefetchWindow(5, 4, 0, 1, segmentLimit = 0).isAvailable)
        assertFalse(nextChapterPrefetchWindow(5, 4, 0, 1, pageLimit = 0).isAvailable)
    }

    @Test fun currentChapterLookaheadHonorsSegmentAndPageCaps() {
        assertTrue(isWithinPrefetchWindow(0, 0, 0, 0))
        assertTrue(isWithinPrefetchWindow(0, 1, 0, 1))
        // The immediate next segment is allowed so long paragraphs cannot stall playback.
        assertTrue(isWithinPrefetchWindow(0, 1, 0, 2))
        assertTrue(isWithinPrefetchWindow(0, 15, 0, 1))
        assertFalse(isWithinPrefetchWindow(0, 16, 0, 1))
        assertTrue(isWithinPrefetchWindow(0, 2, 0, 1))
        assertFalse(isWithinPrefetchWindow(0, 2, 0, 2))
        assertFalse(isWithinPrefetchWindow(0, 2, 1, 3))
        assertTrue(isWithinPrefetchWindow(3, 2, 5, 0))
        assertFalse(isWithinPrefetchWindow(0, 2, 0, 1, segmentLimit = 0))
        assertFalse(isWithinPrefetchWindow(0, 2, 0, 1, pageLimit = 0))
    }

    @Test fun readyTargetAndDuplicateLayoutNotificationsStartOnlyOneAttempt() {
        val state = ParagraphPrefetchState<String>()
        state.arm("book:chapter:session")
        assertTrue(state.claimAttempt("book:chapter:session"))
        repeat(100) {
            state.arm("book:chapter:session")
            assertFalse(state.claimAttempt("book:chapter:session"))
        }
    }

    @Test fun waitingDoesNotStartAnAttemptUntilAReadyEventArrives() {
        val state = ParagraphPrefetchState<String>()
        state.arm("next")
        repeat(100) { assertTrue(state.isPending("next")) }
        assertTrue(state.claimAttempt("next"))
        assertFalse(state.isPending("next"))
    }

    @Test fun sharedAndPrivateLayoutRaceStillStartsOnlyOneDownload() {
        val state = ParagraphPrefetchState<String>()
        state.arm("next")
        assertTrue(state.claimLoad("next"))
        assertFalse(state.claimLoad("next"))
        assertTrue(state.claimAttempt("next"))
        assertFalse(state.claimAttempt("next"))
        assertFalse(state.claimLoad("next"))
    }

    @Test fun failureDoesNotRearmTheSameTarget() {
        val state = ParagraphPrefetchState<String>()
        state.arm("next")
        assertTrue(state.claimAttempt("next"))
        state.arm("next")
        assertFalse(state.claimAttempt("next"))
    }

    @Test fun newSessionDiscardsLateResultsButAllowsItsOwnAttempt() {
        val state = ParagraphPrefetchState<String>()
        state.arm("old-session")
        state.arm("new-session")
        assertFalse(state.claimAttempt("old-session"))
        assertFalse(state.claimLoad("old-session"))
        assertTrue(state.claimAttempt("new-session"))
    }

    @Test fun stoppingDiscardsWaitingAndAlreadyLoadingTargets() {
        val state = ParagraphPrefetchState<String>()
        state.arm("next")
        state.claimLoad("next")
        state.clear()
        assertFalse(state.isPending("next"))
        assertFalse(state.claimAttempt("next"))
        assertFalse(state.claimLoad("next"))
    }
}
