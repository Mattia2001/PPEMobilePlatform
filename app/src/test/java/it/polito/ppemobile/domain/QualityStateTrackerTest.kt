package it.polito.ppemobile.domain

import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.FrameOutcome
import it.polito.ppemobile.models.PostNmsDetection
import it.polito.ppemobile.models.enums.ProcessingSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityStateTrackerTest {
    private val geometry = QualityFeatureExtractor.squareGeometry(100, 100, 640, "TEST")

    private fun detection(id: String, kind: String, score: Float, box: BoundingBox) =
        PostNmsDetection(id, kind, score, box,
            QualityFeatureExtractor.modelBox(box, 100, 100, geometry))

    private fun result(withHelmet: Boolean = true) : DetectionResult {
        val person = detection("person_0", "person", 0.9f, BoundingBox(0.1f, 0.1f, 0.8f, 0.8f))
        val helmet = detection("helmet_0", "helmet", 0.7f, BoundingBox(0.3f, 0.12f, 0.2f, 0.1f))
        return DetectionResult(emptyList(), 100, 100, postNmsDetections =
            if (withHelmet) listOf(person, helmet) else listOf(person),
            postNmsComplete = true, modelInputGeometry = geometry)
    }

    @Test fun snapshotUsesOnlyAlreadyPublishedObservations() {
        val tracker = QualityStateTracker()
        val before = tracker.snapshot(100_000_000L)
        assertFalse(before.observationAvailable)
        assertEquals("NO_PREVIOUS_RESULT", before.observationMissingReason)
        tracker.publish("late_remote", ProcessingSegment.REMOTE,
            150_000_000L, 200_000_000L, result())
        // The saved snapshot for the earlier decision must not change retroactively.
        assertNull(before.sourceFrameId)
        val after = tracker.snapshot(210_000_000L)
        assertTrue(after.observationAvailable)
        assertEquals("late_remote", after.sourceFrameId)
        assertEquals(10.0, after.sourceAgeMs!!, 0.001)
        assertEquals(150_000_000L, after.sourceAdmittedElapsedNs)
        assertEquals(60.0, after.sourceAdmissionAgeMs!!, 0.001)
        assertEquals(2, after.stateFeatureVersion)
        assertEquals(1, after.sourcePersonCount)
        assertEquals("track_0", after.sourcePersons!!.single().trackId)
    }

    @Test fun disappearanceIsNotAZeroConfidenceAndFailedFramesAreNotObservations() {
        val tracker = QualityStateTracker()
        tracker.publish("f0", ProcessingSegment.LOCAL, 90_000_000L, 100_000_000L, result())
        tracker.noteFailure(FrameOutcome.ERROR)
        val second = tracker.publish("f2", ProcessingSegment.LOCAL, 190_000_000L, 200_000_000L,
            result(withHelmet = false))
        val temporal = second.personQuality!!.single().temporalByClass!!.getValue("helmet")
        assertEquals(1, temporal.validConfidenceSamples)
        assertEquals(2, temporal.eligibleObservations)
        assertNull(temporal.confidenceVariance)
        assertEquals(0.5, temporal.presenceRate!!, 0.001)
        assertEquals(1, temporal.disappearanceEvents)
        assertEquals(100.0, temporal.msSinceLastSeen!!, 0.001)
    }

    @Test fun staleAndIncompleteEvidenceAreExplicitlyMissing() {
        val tracker = QualityStateTracker()
        tracker.publish("f0", ProcessingSegment.LOCAL, 90_000_000L, 100_000_000L, result())
        val stale = tracker.snapshot(1_101_000_000L)
        assertFalse(stale.observationAvailable)
        assertEquals("STALE", stale.observationMissingReason)
        assertNull(stale.sourcePersons)
        tracker.publish("old_server", ProcessingSegment.REMOTE, 1_190_000_000L, 1_200_000_000L,
            DetectionResult(emptyList(), 100, 100))
        val incomplete = tracker.snapshot(1_210_000_000L)
        assertFalse(incomplete.observationAvailable)
        assertEquals("RAW_DETECTIONS_UNAVAILABLE", incomplete.observationMissingReason)
        assertNotNull(incomplete.sourceFrameId)
    }
}
