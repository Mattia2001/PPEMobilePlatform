package it.polito.ppemobile.storage

import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

data class ExportedAcquisitionInfo(
    val file: File,
    val acquisitionId: String,
    val deviceName: String,
    val startTime: Long,
    val finishTime: Long?,
    val model: String,
    val strategy: String,
    val runtime: String,
    val averageCpu: Float?,
    val averageRam: Float?,
    val averageLatency: Float?,
    val averagePpeConfidence: Float?,
    val frameCount: Int,
    val firstFrameTimestamp: Long?,
    val lastFrameTimestamp: Long?,
    val averageInferenceTimeFromFrames: Float?,
    val successfulFrames: Int,
    val failedFrames: Int?,
    val cancelledFrames: Int?,
    val recoveryState: String = "COMPLETE"
)

class AcquisitionImporter {

    fun readInfo(zipFile: File): ExportedAcquisitionInfo? {
        return try {
            ZipFile(zipFile).use { zip ->
                val metadataText = zip.getInputStream(zip.getEntry("metadata.json"))
                    .bufferedReader()
                    .readText()

                val summaryText = zip.getInputStream(zip.getEntry("summary.json"))
                    .bufferedReader()
                    .readText()

                val framesEntry = zip.getEntry("frames.jsonl")
                var frameCount = 0
                var successfulFrames = 0
                var firstFrameTimestamp: Long? = null
                var lastFrameTimestamp: Long? = null
                var latencySum = 0.0
                var latencyCount = 0
                if (framesEntry != null) {
                    zip.getInputStream(framesEntry).bufferedReader().useLines { lines ->
                        lines.filter { it.isNotBlank() }.forEach { line ->
                            val frame = try { JSONObject(line) } catch (_: Exception) { null }
                            if (frame != null) {
                                frameCount++
                                val timestamp = frame.optLongOrNull("timestampGeneration")
                                if (firstFrameTimestamp == null) firstFrameTimestamp = timestamp
                                lastFrameTimestamp = timestamp
                                if (frame.optString("outcome", "SUCCESS") == "SUCCESS") successfulFrames++
                                frame.optFloatOrNull("inferenceTime")?.let { latency ->
                                    latencySum += latency
                                    latencyCount++
                                }
                            }
                        }
                    }
                }
                val averageInferenceTimeFromFrames =
                    if (latencyCount == 0) null else (latencySum / latencyCount).toFloat()

                val metadata = JSONObject(metadataText)
                val summary = JSONObject(summaryText)
                val config = metadata.getJSONObject("configuration")

                ExportedAcquisitionInfo(
                    file = zipFile,
                    acquisitionId = metadata.getString("acquisitionId"),
                    deviceName = metadata.getString("deviceName"),
                    startTime = metadata.getLong("startTime"),
                    finishTime = if (metadata.isNull("finishTime")) null else metadata.getLong("finishTime"),
                    model = if (config.optString("offloadingStrategy") == "ALWAYS_OFFLOAD") {
                        config.optString("remoteModelId").takeIf { it.isNotBlank() && it != "null" }
                            ?: config.optString("cvModel", "Unknown remote model")
                    } else config.optString("localModel").takeIf { it.isNotBlank() && it != "null" }
                        ?: config.optString("cvModel", "Unknown local model"),
                    strategy = config.getString("offloadingStrategy"),
                    runtime = config.getString("runtime"),
                    averageCpu = summary.optFloatOrNull("averageCpu"),
                    averageRam = summary.optFloatOrNull("averageRam"),
                    averageLatency = summary.optFloatOrNull("averageLatency"),
                    averagePpeConfidence = summary.optFloatOrNull("averagePpeConfidence"),
                    frameCount = frameCount,
                    firstFrameTimestamp = firstFrameTimestamp,
                    lastFrameTimestamp = lastFrameTimestamp,
                    averageInferenceTimeFromFrames = averageInferenceTimeFromFrames,
                    successfulFrames = successfulFrames,
                    failedFrames = if (metadata.optInt("schemaVersion") >= 2) summary.getInt("failedFrames") else null,
                    cancelledFrames = if (metadata.optInt("schemaVersion") >= 2) summary.getInt("cancelledFrames") else null,
                    recoveryState = metadata.optString("recoveryState", "COMPLETE")
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun JSONObject.optFloatOrNull(name: String): Float? {
        return if (isNull(name)) null else optDouble(name).toFloat()
    }

    private fun JSONObject.optLongOrNull(name: String): Long? {
        return if (isNull(name)) null else optLong(name)
    }

}
