package it.polito.ppemobile

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.metrics.DeviceMetricsSampler
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BatteryTelemetryTest {
    @Test fun samplesBatteryPropertiesWithoutInventingEnergy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val snapshot = DeviceMetricsSampler(context).sample()
        Log.i("PPE_BATTERY_PROBE", "battery status=${snapshot.batteryStatus} plugged=${snapshot.batteryPlugged} " +
            "currentNowMicroAmps=${snapshot.batteryCurrentNowMicroAmps} " +
            "currentAverageMicroAmps=${snapshot.batteryCurrentAverageMicroAmps} " +
            "chargeCounterMicroAmpHours=${snapshot.batteryChargeCounterMicroAmpHours} " +
            "voltageMilliVolts=${snapshot.batteryVoltageMilliVolts} " +
            "elapsedMs=${snapshot.sampleElapsedRealtimeMs}")
        assertNotNull(snapshot.sampleElapsedRealtimeMs)
        assertTrue((snapshot.sampleElapsedRealtimeMs ?: 0) > 0)
        assertNotNull(snapshot.batteryStatus)
        assertNotNull(snapshot.batteryPlugged)
        assertNotNull(snapshot.batteryChargeCounterMicroAmpHours)
        assertNotNull(snapshot.batteryVoltageMilliVolts)
    }
}
