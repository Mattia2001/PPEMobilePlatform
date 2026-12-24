package it.polito.ppemobile.models

/** Raw, device-wide battery reading. Neither power nor per-frame energy is inferred here. */
data class BatterySample(
    val sampleTimestampMs: Long,
    val sampleElapsedRealtimeMs: Long,
    val batteryLevel: Float?,
    val batteryTemperature: Float?,
    val batteryCurrentNowMicroAmps: Int?,
    val batteryCurrentAverageMicroAmps: Int?,
    val batteryChargeCounterMicroAmpHours: Int?,
    val batteryVoltageMilliVolts: Int?,
    val batteryStatus: Int?,
    val batteryPlugged: Int?
)
