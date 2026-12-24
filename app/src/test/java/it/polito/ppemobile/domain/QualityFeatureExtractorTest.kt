package it.polito.ppemobile.domain

import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.PostNmsDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityFeatureExtractorTest {
    @Test fun selectedMaskDoesNotRemoveRawPpeAndGeometryIsPixelBased() {
        val geometry = QualityFeatureExtractor.squareGeometry(100, 200, 640, "TEST")
        val personBox = BoundingBox(0f, 0.1f, 0.8f, 0.8f)
        val helmetBox = BoundingBox(0.2f, 0.15f, 0.2f, 0.1f)
        val unmatchedBox = BoundingBox(0.91f, 0.91f, 0.05f, 0.05f)
        fun raw(id: String, kind: String, box: BoundingBox) = PostNmsDetection(
            id, kind, 0.7f, box, QualityFeatureExtractor.modelBox(box, 100, 200, geometry))
        val result = QualityFeatureExtractor.attach(DetectionResult(
            persons = emptyList(), frameWidth = 100, frameHeight = 200,
            postNmsDetections = listOf(raw("person_0", "person", personBox),
                raw("helmet_0", "helmet", helmetBox), raw("gloves_0", "gloves", unmatchedBox)),
            postNmsComplete = true, modelInputGeometry = geometry))
        assertEquals(3, result.postNmsDetections!!.size)
        val person = result.personQuality!!.single()
        assertEquals(0.64f, person.personAreaFraction!!, 0.0001f)
        assertEquals(0.5f, person.personAspectRatioPixels!!, 0.0001f)
        assertTrue(person.personTouchesFrameEdge!!.left)
        assertFalse(person.personTouchesFrameEdge.right)
        assertEquals(1, person.ppeByClass.getValue("helmet").detectedCount)
        assertEquals(0, person.ppeByClass.getValue("gloves").detectedCount)
        assertNull(result.postNmsDetections!!.last().associatedPersonId)
    }
}
