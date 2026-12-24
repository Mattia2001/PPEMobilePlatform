package it.polito.ppemobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.domain.AcquisitionManager
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.BatterySample
import it.polito.ppemobile.storage.StorageManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class BatteryStreamExportTest {
    @Test fun batterySamplesSurviveNormalExportWithoutAnyFrames() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = AcquisitionManager()
        val acquisition = manager.start(AcquisitionConfig.default())
        val storage = StorageManager(context)
        storage.beginRecoveryJournal(acquisition)
        storage.appendRecoveryBatterySample(BatterySample(1000L, 100L, 90f, 30f,
            -200000, null, 5900000, 4500, 3, 0))
        storage.appendRecoveryBatterySample(BatterySample(2000L, 1100L, 90f, 30f,
            -220000, null, 5899000, 4500, 3, 0))
        val completed = manager.stop()!!
        assertNull(storage.flushRecoveryJournal())
        val zip = storage.exportAcquisition(completed, manager.getFrames())
        storage.releaseRecoveryJournal(exportSucceeded = true)
        ZipFile(zip).use { archive ->
            val rows = archive.getInputStream(archive.getEntry("battery_samples.jsonl"))
                .bufferedReader().readLines().map(::JSONObject)
            assertEquals(2, rows.size)
            assertEquals(100L, rows[0].getLong("sampleElapsedRealtimeMs"))
            assertEquals(-220000, rows[1].getInt("batteryCurrentNowMicroAmps"))
            assertEquals(0, archive.getInputStream(archive.getEntry("frames.jsonl")).bufferedReader().readLines().size)
        }
    }
}
