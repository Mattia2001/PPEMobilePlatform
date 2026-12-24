package it.polito.ppemobile

import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.FrameProcessor
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** Exercises the production model-selection and warm-up path, not the diagnostic source set. */
class W8A32BackendResolutionTest {
    @Test fun everyLocalModelSelectsBackendSpecificVerifiedArtifact() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        FrameProcessor(context).use { processor ->
            for (base in listOf(CVModel.YOLO26N_V2, CVModel.YOLO11N_V2, CVModel.YOLO26N_V2_960)) {
              for ((accelerator, expectedBackend) in listOf(
                LocalAcceleration.CPU to "CPU",
                LocalAcceleration.GPU to "GPU",
                LocalAcceleration.NPU to "NPU"
              )) {
                val model = LocalModelCatalog.resolve(base, LocalQuantization.W8A32_DYNAMIC, accelerator)
                val definition = LocalModelCatalog.require(model)
                val hash = MessageDigest.getInstance("SHA-256")
                    .digest(context.assets.open(definition.assetPath).use { it.readBytes() })
                    .joinToString("") { "%02x".format(it) }
                assertEquals(definition.artifactSha256, hash)
                processor.selectModel(model, accelerator, LocalQuantization.W8A32_DYNAMIC)
                processor.warmUp()
                val info = requireNotNull(processor.executionInfo())
                assertEquals(expectedBackend, info.configuredBackend)
                assertEquals(hash, info.modelSha256)
                assertEquals(definition.assetPath, info.modelAssetPath)
                assertTrue(info.runtimeApi.contains("2.2.0"))
              }
            }
        }
    }
}
