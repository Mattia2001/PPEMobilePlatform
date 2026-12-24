package it.polito.ppemobile.domain

import android.os.Build
import android.os.SystemClock
import it.polito.ppemobile.models.Acquisition
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.AcquisitionSummary
import it.polito.ppemobile.models.FrameResult
import it.polito.ppemobile.models.FrameOutcome
import it.polito.ppemobile.models.MetricsSnapshot
import it.polito.ppemobile.models.DecisionContext
import it.polito.ppemobile.models.enums.ProcessingSegment
import java.util.UUID

class AcquisitionManager {

    private var acquisitionId: String? = null
    private var startTime: Long? = null
    private var configuration: AcquisitionConfig? = null
    private val tracker = FrameAttemptTracker()

    fun start(config: AcquisitionConfig, sessionKey: Long = System.nanoTime()): Acquisition {
        acquisitionId = "EXP_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        startTime = System.currentTimeMillis()
        configuration = config
        tracker.start(sessionKey)
        return Acquisition(
            acquisitionId = requireNotNull(acquisitionId),
            startTime = requireNotNull(startTime),
            finishTime = null,
            deviceName = Build.MODEL ?: "Unknown Android device",
            configuration = config,
            summary = null
        )
    }

    fun beginAttempt(segment: ProcessingSegment, metrics: MetricsSnapshot, expectedSession: Long? = null,
        sensorTimestampNs: Long? = null, analyzerArrivalElapsedNs: Long? = null,
        decisionContext: DecisionContext? = null): FrameAttempt? =
        tracker.begin(segment, metrics, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos(), expectedSession,
            sensorTimestampNs, analyzerArrivalElapsedNs, decisionContext)

    fun completeAttempt(attempt: FrameAttempt, result: FrameResult): Boolean = tracker.complete(attempt, result)

    fun recordAnalyzerDecision(passedRateGate: Boolean) = tracker.recordAnalyzerDecision(passedRateGate)

    fun recordRemoteInFlightSkip(expectedSession: Long) = tracker.recordRemoteInFlightSkip(expectedSession)

    fun recordOtherPreAdmissionSkip(expectedSession: Long) = tracker.recordOtherPreAdmissionSkip(expectedSession)

    fun stop(): Acquisition? {
        val id = acquisitionId ?: return null
        val start = startTime ?: return null
        val config = configuration ?: return null

        val finishTime = System.currentTimeMillis()
        tracker.stop(finishTime, SystemClock.elapsedRealtimeNanos())

        return Acquisition(
            acquisitionId = id,
            startTime = start,
            finishTime = finishTime,
            deviceName = Build.MODEL ?: "Unknown Android device",
            configuration = config,
            summary = buildSummary(tracker.frames(), finishTime - start)
        )
    }

    fun getFrameCount(): Int {
        return tracker.frames().size
    }

    fun getFrames(): List<FrameResult> {
        return tracker.frames()
    }

    private fun buildSummary(frames: List<FrameResult>, durationMs: Long): AcquisitionSummary {
        val counts = tracker.deliveryCounts()
        if (frames.isEmpty()) {
            return AcquisitionSummary(
                averageFps = null,
                averageCpu = null,
                averageRam = null,
                average5GSignal = null,
                averageRtt = null,
                averageBattery = null,
                averageTemperature = null,
                totalBatteryConsumption = null,
                averagePpeConfidence = null,
                averageComplexity = null,
                averageLatency = null,
                totalUplinkData = 0L,
                totalDownlinkData = 0L,
                offloadedFrames = 0,
                discardedFrames = 0,
                analyzerCallbacks = counts[0],
                rateLimitedCallbacks = counts[1],
                remoteInFlightCallbacks = counts[2],
                otherPreAdmissionCallbacks = counts[3]
            )
        }

        val successes = frames.filter { it.outcome == FrameOutcome.SUCCESS }
        return AcquisitionSummary(
            averageFps = if (durationMs > 0) successes.size * 1000f / durationMs else null,
            averageCpu = frames.mapNotNull { it.metricsSnapshot.cpuUsage }.averageOrNull(),
            averageRam = frames.mapNotNull { it.metricsSnapshot.ramUsage }.averageOrNull(),
            average5GSignal = null,
            averageRtt = frames.mapNotNull { it.metricsSnapshot.networkStatus.rtt }.averageOrNull(),
            averageBattery = frames.mapNotNull { it.metricsSnapshot.batteryLevel }.averageOrNull(),
            averageTemperature = frames.mapNotNull { it.metricsSnapshot.batteryTemperature }.averageOrNull(),
            totalBatteryConsumption = computeBatteryConsumption(frames),
            averagePpeConfidence = computeAveragePpeConfidence(successes),
            averageComplexity = frames.mapNotNull { it.complexity }.averageOrNull(),
            averageLatency = successes.mapNotNull { it.inferenceTime?.toFloat() }.averageOrNull(),
            totalUplinkData = successes.sumOf { it.metricsSnapshot.networkStatus.uploadedBytes },
            totalDownlinkData = successes.sumOf { it.metricsSnapshot.networkStatus.downloadedBytes },
            offloadedFrames = successes.count { it.processingSegment.name == "REMOTE" },
            discardedFrames = frames.count { !it.inOrder },
            attemptedFrames = frames.size,
            successfulFrames = successes.size,
            failedFrames = frames.count { it.outcome == FrameOutcome.ERROR || it.outcome == FrameOutcome.TIMEOUT },
            timeoutFrames = frames.count { it.outcome == FrameOutcome.TIMEOUT },
            cancelledFrames = frames.count { it.outcome == FrameOutcome.CANCELLED },
            outcomes = FrameOutcome.entries.associate { outcome -> outcome.name to frames.count { it.outcome == outcome } },
            analyzerCallbacks = counts[0],
            rateLimitedCallbacks = counts[1],
            remoteInFlightCallbacks = counts[2],
            otherPreAdmissionCallbacks = counts[3]
        )
    }

    private fun computeBatteryConsumption(frames: List<FrameResult>): Float? {
        val batteryValues = frames.mapNotNull { it.metricsSnapshot.batteryLevel }
        if (batteryValues.size < 2) return null
        return batteryValues.first() - batteryValues.last()
    }

    private fun computeAveragePpeConfidence(frames: List<FrameResult>): Float? {
        val confidences = frames.flatMap { frame ->
            frame.detectionResult?.persons.orEmpty().flatMap { person ->
                person.ppeDetections.map { ppe -> ppe.confidence }
            }
        }

        return confidences.averageOrNull()
    }

    private fun List<Float>.averageOrNull(): Float? {
        if (isEmpty()) return null
        return average().toFloat()
    }
}
