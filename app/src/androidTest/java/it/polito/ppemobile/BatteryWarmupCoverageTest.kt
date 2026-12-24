package it.polito.ppemobile

import android.app.Application
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.AcquisitionState
import it.polito.ppemobile.ui.viewmodel.AcquisitionViewModel
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class BatteryWarmupCoverageTest {
    @Test fun countdownAndTimedSessionExcludeWarmupAndSampleWithoutCameraFrames() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val viewModel = AcquisitionViewModel(app)
        viewModel.startAcquisition(AcquisitionConfig.default().copy(
            localAcceleration = LocalAcceleration.CPU, countdownSeconds = 2, durationSeconds = 3))
        assertEquals(AcquisitionState.COUNTDOWN, viewModel.acquisitionState)
        assertNull(viewModel.currentAcquisition)
        val deadline = SystemClock.elapsedRealtime() + 45_000L
        while (viewModel.acquisitionState != AcquisitionState.STOPPED &&
            SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        assertEquals("Acquisition did not auto-stop: ${viewModel.inferenceError}",
            AcquisitionState.STOPPED, viewModel.acquisitionState)
        while (viewModel.exportInProgress && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        val zip = viewModel.exportedZipFile
        assertNotNull("Acquisition export failed: ${viewModel.inferenceError}", zip)
        ZipFile(zip!!).use { archive ->
            val metadata = JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().readText())
            val rows = archive.getInputStream(archive.getEntry("battery_samples.jsonl"))
                .bufferedReader().readLines().filter { it.isNotBlank() }.map(::JSONObject)
            assertEquals("DURATION_REACHED", metadata.getString("stopReason"))
            assertEquals(2, metadata.getJSONObject("configuration").getInt("countdownSeconds"))
            assertEquals(3, metadata.getJSONObject("configuration").getInt("durationSeconds"))
            assertTrue("Expected 3-second monotonic session",
                metadata.getDouble("sessionDurationElapsedMs") in 3000.0..3500.0)
            assertTrue("Expected initial, periodic and final samples", rows.size >= 3)
            assertTrue("First sample missed acquisition start",
                rows.first().getLong("sampleTimestampMs") - metadata.getLong("startTime") < 1000L)
            assertTrue("Battery sample clock is not monotonic",
                rows.zipWithNext().all { (a, b) ->
                    b.getLong("sampleElapsedRealtimeMs") >= a.getLong("sampleElapsedRealtimeMs")
                })
            assertTrue("Last sample missed acquisition stop",
                metadata.getLong("finishTime") - rows.last().getLong("sampleTimestampMs") < 1000L)
        }
    }
}
