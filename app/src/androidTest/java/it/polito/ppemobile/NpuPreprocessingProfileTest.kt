package it.polito.ppemobile

import android.app.Application
import android.os.SystemClock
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Opt-in live CameraX profile; pass -e ppeProfileMs 60000 to run. */
class NpuPreprocessingProfileTest {
    @get:Rule val compose = createComposeRule()

    @Test fun captureNpuProfile() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val durationMs = InstrumentationRegistry.getArguments()
            .getString("ppeProfileMs")?.toLongOrNull() ?: 0L
        assumeTrue("Manual NPU profile only", durationMs in 1_000L..180_000L)
        val context = instrumentation.targetContext
        val store = ViewModelStore()
        lateinit var vm: AcquisitionViewModel
        try {
            compose.runOnUiThread {
                vm = ViewModelProvider(store,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(
                        context.applicationContext as Application))[AcquisitionViewModel::class.java]
            }
            val config = AcquisitionConfig.default().copy(
                offloadingStrategy = OffloadingStrategy.ALWAYS_LOCAL,
                runtime = Runtime.TFLITE,
                localAcceleration = LocalAcceleration.NPU
            )
            compose.setContent { AcquisitionScreen(config, viewModel = vm) }
            compose.onNodeWithText("Start").performClick()
            compose.waitUntil(60_000) { vm.frameCounter >= 3 }
            val steadyStart = SystemClock.elapsedRealtime()
            compose.waitUntil(durationMs + 30_000) {
                SystemClock.elapsedRealtime() - steadyStart >= durationMs
            }
            compose.onNodeWithText("Stop").performClick()
            val id = vm.currentAcquisition!!.acquisitionId
            assertTrue(vm.frameCounter > 10)
            val report = JSONObject().put("acquisitionId", id)
                .put("successes", vm.frameCounter)
                .put("steadyCaptureMs", SystemClock.elapsedRealtime() - steadyStart)
            File(context.filesDir, "diagnostics").mkdirs()
            File(context.filesDir, "diagnostics/npu_preprocessing_profile.json")
                .writeText(report.toString(2))
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }
}
