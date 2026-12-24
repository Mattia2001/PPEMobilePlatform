package it.polito.ppemobile.models

data class AcquisitionSummary(
    val averageFps: Float?,
    val averageCpu: Float?,
    val averageRam: Float?,
    val average5GSignal: Float?,
    val averageRtt: Float?,
    val averageBattery: Float?,
    val averageTemperature: Float?,
    val totalBatteryConsumption: Float?,
    val averagePpeConfidence: Float?,
    val averageComplexity: Float?,
    val averageLatency: Float?,
    val totalUplinkData: Long,
    val totalDownlinkData: Long,
    val offloadedFrames: Int,
    val discardedFrames: Int,
    val attemptedFrames: Int = 0,
    val successfulFrames: Int = 0,
    val failedFrames: Int = 0,
    val timeoutFrames: Int = 0,
    val cancelledFrames: Int = 0,
    val outcomes: Map<String, Int> = FrameOutcome.entries.associate { it.name to 0 },
    val analyzerCallbacks: Int = 0,
    val rateLimitedCallbacks: Int = 0,
    val remoteInFlightCallbacks: Int = 0,
    val otherPreAdmissionCallbacks: Int = 0
)
