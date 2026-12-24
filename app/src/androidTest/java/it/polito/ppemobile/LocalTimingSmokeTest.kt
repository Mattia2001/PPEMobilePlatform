package it.polito.ppemobile

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.models.enums.Runtime
import it.polito.ppemobile.ui.screens.AcquisitionScreen
import it.polito.ppemobile.ui.viewmodel.AcquisitionViewModel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Uses the real camera and local LiteRT path to check the timing boundaries, not accuracy. */
class LocalTimingSmokeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localPipelineReportsPreprocessInvokeAndPostprocess() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ViewModelStore()
        lateinit var vm: AcquisitionViewModel
        try {
            compose.runOnUiThread {
                vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(context.applicationContext as Application))[AcquisitionViewModel::class.java]
            }
            val config = AcquisitionConfig.default().copy(
                offloadingStrategy = OffloadingStrategy.ALWAYS_LOCAL,
                runtime = Runtime.TFLITE,
                localAcceleration = LocalAcceleration.CPU,
                countdownSeconds = 0,
                durationSeconds = null
            )
            compose.setContent { AcquisitionScreen(config, viewModel = vm) }
            compose.onNodeWithText("Start").performClick()
            compose.waitUntil(45000) { vm.frameCounter >= 3 }
            compose.onNodeWithText("Stop").performClick()
            val id = vm.currentAcquisition!!.acquisitionId
            compose.waitUntil(15000) { !vm.exportInProgress && File(context.filesDir, "exports/$id/frames.jsonl").isFile }
            val rows = File(context.filesDir, "exports/$id/frames.jsonl").readLines().map(::JSONObject)
            val success = rows.first { it.getString("outcome") == "SUCCESS" }
            val trace = success.getJSONObject("timingTrace")
            val marks = trace.getJSONObject("milestonesElapsedNs")
            for (name in listOf("LOCAL_PREPROCESS_START", "LOCAL_BITMAP_READY", "LOCAL_ROTATION_END",
                "LOCAL_LETTERBOX_END", "LOCAL_PIXEL_READ_END", "LOCAL_PREPROCESS_END", "LOCAL_INVOKE_START",
                "LOCAL_INVOKE_END", "LOCAL_POSTPROCESS_END", "LOCAL_ASSOCIATION_END", "RESULT_PUBLISHED")) {
                assertFalse("$name missing", marks.isNull(name))
            }
            val durations = trace.getJSONObject("stageDurationsMs")
            assertTrue(durations.getDouble("localPreprocess") >= 0)
            val components = listOf("localBitmapConversion", "localRotation", "localLetterbox",
                "localPixelRead", "localTensorWrite")
            val componentTotal = components.sumOf { durations.getDouble(it) }
            assertEquals(durations.getDouble("localPreprocess"), componentTotal, 0.001)
            assertEquals(durations.getDouble("localGeometryTransform"),
                durations.getDouble("localRotation") + durations.getDouble("localLetterbox"), 0.001)
            assertTrue(durations.getDouble("localInvoke") > 0)
            assertTrue(durations.getDouble("localPostprocess") >= 0)
            File(context.filesDir, "diagnostics").apply { mkdirs() }
            File(context.filesDir, "diagnostics/local_timing_smoke.json").writeText(
                JSONObject().put("acquisitionId", id).put("successes", vm.frameCounter).toString(2)
            )
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }
}
