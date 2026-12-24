package it.polito.ppemobile.models

data class MetricsSnapshot(
    val cpuUsage: Float?,
    val ramUsage: Float?,
    val batteryLevel: Float?,
    val batteryTemperature: Float?,
    val deviceTemperature: Float?,
    val networkStatus: NetworkStatus,
    val sampleTimestampMs: Long? = null,
    val thermalStatus: Int? = null,
    val thermalHeadroom: Float? = null,
    val sampleElapsedRealtimeMs: Long? = null,
    val batteryCurrentNowMicroAmps: Int? = null,
    val batteryCurrentAverageMicroAmps: Int? = null,
    val batteryChargeCounterMicroAmpHours: Int? = null,
    val batteryVoltageMilliVolts: Int? = null,
    val batteryStatus: Int? = null,
    val batteryPlugged: Int? = null
)
