package it.polito.ppemobile.metrics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Process
import android.os.PowerManager
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import it.polito.ppemobile.models.MetricsSnapshot
import it.polito.ppemobile.models.NetworkStatus
import it.polito.ppemobile.models.BatterySample

class DeviceMetricsSampler(
    private val context: Context
) {
    private val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private var lastCpuTimeMs: Long = Process.getElapsedCpuTime()
    private var lastWallTimeMs: Long = SystemClock.elapsedRealtime()
    private var lastTxBytes: Long? = null
    private var lastRxBytes: Long? = null
    private var lastNetworkSampleMs: Long? = null

    /** Independent of the UI metrics loop, so it can run during blocking model warm-up. */
    fun sampleBattery(): BatterySample {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        fun property(id: Int): Int? = runCatching { batteryManager.getIntProperty(id) }
            .getOrNull()?.takeUnless { it == Int.MIN_VALUE }
        val level = batteryIntent?.let {
            val raw = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (raw >= 0 && scale > 0) raw * 100f / scale else null
        }
        val temperature = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            ?.takeIf { it >= 0 }?.div(10f)
        val currentNow = property(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val currentAverage = property(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        val chargeCounter = property(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it >= 0 }
        return BatterySample(
            sampleTimestampMs = System.currentTimeMillis(),
            sampleElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            batteryLevel = level,
            batteryTemperature = temperature,
            batteryCurrentNowMicroAmps = currentNow,
            batteryCurrentAverageMicroAmps = currentAverage,
            batteryChargeCounterMicroAmpHours = chargeCounter,
            batteryVoltageMilliVolts = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                ?.takeIf { it > 0 },
            batteryStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                ?.takeIf { it > 0 },
            batteryPlugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
                ?.takeIf { it >= 0 }
        )
    }

    fun sample(): MetricsSnapshot {
        val nowCpuTimeMs = Process.getElapsedCpuTime()
        val nowWallTimeMs = SystemClock.elapsedRealtime()

        val cpuDelta = nowCpuTimeMs - lastCpuTimeMs
        val wallDelta = nowWallTimeMs - lastWallTimeMs

        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val cpuUsage = if (wallDelta > 0) {
            ((cpuDelta.toFloat() / wallDelta.toFloat()) * 100f / cores)
                .coerceIn(0f, 100f)
        } else {
            null
        }

        lastCpuTimeMs = nowCpuTimeMs
        lastWallTimeMs = nowWallTimeMs

        val runtime = Runtime.getRuntime()
        val usedRamMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024f * 1024f)

        val battery = sampleBattery()

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermalStatus = powerManager.currentThermalStatus
        val thermalHeadroom = if (android.os.Build.VERSION.SDK_INT >= 30) {
            runCatching { powerManager.getThermalHeadroom(0) }
                .getOrNull()?.takeIf { it.isFinite() && it >= 0f }
        } else null

        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeCapabilities = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
        val vpnActive = activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val transportCapabilities = if (vpnActive == true) {
            connectivity.allNetworks.asSequence()
                .mapNotNull(connectivity::getNetworkCapabilities)
                .filter { capabilities ->
                    !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }.toList().singleOrNull()
        } else activeCapabilities
        val transport = when {
            transportCapabilities == null -> if (vpnActive == true) "VPN_UNKNOWN" else "Unknown"
            transportCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            transportCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            transportCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "OTHER"
        }
        val signal = transportCapabilities?.signalStrength
            ?.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }
            ?.toFloat()
        val tx = TrafficStats.getUidTxBytes(Process.myUid()).takeIf { it != TrafficStats.UNSUPPORTED.toLong() }
        val rx = TrafficStats.getUidRxBytes(Process.myUid()).takeIf { it != TrafficStats.UNSUPPORTED.toLong() }
        val sampleInterval = lastNetworkSampleMs?.let { nowWallTimeMs - it }?.takeIf { it > 0L }
        val uplinkKbps = if (tx != null && lastTxBytes != null && sampleInterval != null && tx >= lastTxBytes!!) {
            (tx - lastTxBytes!!) * 8f / sampleInterval
        } else null
        val downlinkKbps = if (rx != null && lastRxBytes != null && sampleInterval != null && rx >= lastRxBytes!!) {
            (rx - lastRxBytes!!) * 8f / sampleInterval
        } else null
        lastTxBytes = tx
        lastRxBytes = rx
        lastNetworkSampleMs = nowWallTimeMs

        return MetricsSnapshot(
            cpuUsage = cpuUsage,
            ramUsage = usedRamMb,
            batteryLevel = battery.batteryLevel,
            batteryTemperature = battery.batteryTemperature,
            deviceTemperature = null,
            networkStatus = NetworkStatus(
                networkType = transport,
                signalStrength = signal,
                rtt = null,
                uplinkThroughput = uplinkKbps,
                downlinkThroughput = downlinkKbps,
                uploadedBytes = 0L,
                downloadedBytes = 0L,
                vpnActive = vpnActive,
                signalStrengthSource = if (signal != null) "NetworkCapabilities" else null,
                estimatedUplinkKbps = transportCapabilities?.linkUpstreamBandwidthKbps?.takeIf { it > 0 },
                estimatedDownlinkKbps = transportCapabilities?.linkDownstreamBandwidthKbps?.takeIf { it > 0 },
                uidTxBytes = tx,
                uidRxBytes = rx,
                throughputSampleIntervalMs = sampleInterval
            ),
            sampleTimestampMs = battery.sampleTimestampMs,
            thermalStatus = thermalStatus,
            thermalHeadroom = thermalHeadroom,
            sampleElapsedRealtimeMs = battery.sampleElapsedRealtimeMs,
            batteryCurrentNowMicroAmps = battery.batteryCurrentNowMicroAmps,
            batteryCurrentAverageMicroAmps = battery.batteryCurrentAverageMicroAmps,
            batteryChargeCounterMicroAmpHours = battery.batteryChargeCounterMicroAmpHours,
            batteryVoltageMilliVolts = battery.batteryVoltageMilliVolts,
            batteryStatus = battery.batteryStatus,
            batteryPlugged = battery.batteryPlugged
        )
    }
}
