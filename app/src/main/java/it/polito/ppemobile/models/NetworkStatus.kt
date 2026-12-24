package it.polito.ppemobile.models

data class NetworkStatus(
    val networkType: String,
    val signalStrength: Float?,
    val rtt: Float?,
    val uplinkThroughput: Float?,
    val downlinkThroughput: Float?,
    val uploadedBytes: Long,
    val downloadedBytes: Long,
    val vpnActive: Boolean? = null,
    val signalStrengthSource: String? = null,
    val estimatedUplinkKbps: Int? = null,
    val estimatedDownlinkKbps: Int? = null,
    val uidTxBytes: Long? = null,
    val uidRxBytes: Long? = null,
    val throughputSampleIntervalMs: Long? = null
)
