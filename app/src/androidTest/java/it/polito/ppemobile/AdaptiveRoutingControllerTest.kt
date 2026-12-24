package it.polito.ppemobile

import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.AdaptiveRoutingController
import it.polito.ppemobile.inference.RecurrentRoutingPolicy
import it.polito.ppemobile.inference.RemoteBoxFlow
import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.PostNmsDetection
import it.polito.ppemobile.models.enums.ProcessingSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveRoutingControllerTest {
    @Test fun observationIsCausalAndUsesOnlyPublishedBoxes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val controller = AdaptiveRoutingController(RecurrentRoutingPolicy.load(context))
        val t0 = 2_000_000_000L
        assertFalse(controller.tick(t0).remote)
        assertTrue(controller.observation(t0).all { it == 0.0 })

        val personBox = BoundingBox(.1f, .1f, .2f, .4f)
        val gloveBox = BoundingBox(.12f, .3f, .02f, .02f)
        val result = DetectionResult(persons = emptyList(), postNmsDetections = listOf(
            PostNmsDetection("person_0", "person", .9f, personBox, personBox),
            PostNmsDetection("glove_0", "gloves", .7f, gloveBox, gloveBox)
        ))
        assertTrue(controller.publish(t0 + 10_000_000L, t0 + 50_000_000L,
            ProcessingSegment.LOCAL, result))
        val observation = controller.observation(t0 + 1_000_000_000L)
        assertEquals(21, observation.size)
        assertEquals(1.0, observation[0], 1e-6)
        assertEquals(.99, observation[4], 1e-6)
        assertEquals(.95, observation[5], 1e-6)
        assertEquals(1.0 / 3.0, observation[7], 1e-6)
        assertEquals(.08, observation[8], 1e-5)
        assertEquals(.5, observation[17], 1e-6)
        assertEquals(.7, observation[18], 1e-5)
        assertFalse(controller.publish(t0, t0 + 1_100_000_000L,
            ProcessingSegment.LOCAL, result))
    }

    @Test fun opencvIsPackagedInTheMainApplication() {
        RemoteBoxFlow().close()
    }
}
