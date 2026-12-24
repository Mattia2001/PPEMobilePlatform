package it.polito.ppemobile.domain

import it.polito.ppemobile.models.*
import it.polito.ppemobile.models.enums.ProcessingSegment
import org.junit.Assert.*
import org.junit.Test

class FrameAttemptTrackerTest {
    private val metrics = MetricsSnapshot(null, null, null, null, null,
        NetworkStatus("UNKNOWN", null, null, null, null, 0, 0))

    @Test fun stopFinalizesEveryPendingAttemptAndRejectsLateAndDuplicateResults() {
        val tracker = FrameAttemptTracker()
        tracker.start(10)
        val first = tracker.begin(ProcessingSegment.REMOTE, metrics, 1000, 1_000_000, 10)!!
        val second = tracker.begin(ProcessingSegment.REMOTE, metrics, 1001, 2_000_000, 10)!!
        val error = first.failed(FrameOutcome.TIMEOUT, FrameFailure("RESPONSE", "SOCKET_TIMEOUT", "test"), 1100, 101_000_000)
        assertTrue(tracker.complete(first, error))
        assertFalse(tracker.complete(first, error))
        tracker.stop(1200, 201_000_000)
        assertEquals(listOf(FrameOutcome.TIMEOUT, FrameOutcome.CANCELLED), tracker.frames().map { it.outcome })
        assertEquals(199L, tracker.frames()[1].attemptDurationMs)
        assertNull(tracker.begin(ProcessingSegment.LOCAL, metrics, 1201, 202_000_000))
        assertFalse(tracker.complete(second, second.failed(FrameOutcome.ERROR, FrameFailure("RESPONSE", "LATE", "late"), 1300, 301_000_000)))
        tracker.start(12)
        assertNull(tracker.begin(ProcessingSegment.REMOTE, metrics, 1400, 400_000_000, 10))
        val fresh = tracker.begin(ProcessingSegment.LOCAL, metrics, 1400, 400_000_000, 12)!!
        assertEquals("frame_000000", fresh.frameId)
        assertFalse(tracker.complete(first, error))
        tracker.stop(1500, 500_000_000)
        assertEquals(1, tracker.frames().size)
    }

    @Test fun analyzerAndInFlightSkipsAreDistinctFromAdmittedAttempts() {
        val tracker = FrameAttemptTracker()
        tracker.start(42)
        tracker.recordAnalyzerDecision(false)
        tracker.recordAnalyzerDecision(true)
        tracker.recordAnalyzerDecision(true)
        tracker.recordAnalyzerDecision(true)
        tracker.recordRemoteInFlightSkip(42)
        tracker.recordRemoteInFlightSkip(41)
        tracker.recordOtherPreAdmissionSkip(42)
        val attempt = tracker.begin(ProcessingSegment.REMOTE, metrics, 1000, 1_000_000, 42)!!
        assertArrayEquals(intArrayOf(4, 1, 1, 1), tracker.deliveryCounts())
        tracker.stop(1100, 2_000_000)
        assertEquals(1, tracker.frames().size)
        tracker.recordAnalyzerDecision(false)
        assertArrayEquals(intArrayOf(4, 1, 1, 1), tracker.deliveryCounts())
        tracker.start(43)
        assertArrayEquals(intArrayOf(0, 0, 0, 0), tracker.deliveryCounts())
    }
}
