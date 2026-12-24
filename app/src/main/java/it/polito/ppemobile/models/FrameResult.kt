package it.polito.ppemobile.models

import it.polito.ppemobile.models.enums.ProcessingSegment

data class FrameResult(
    val frameId: String,
    val timestampGeneration: Long,
    val inferenceTime: Long?,
    val displayTime: Long?,
    val imageReference: String?,
    val processingSegment: ProcessingSegment,
    val detectionResult: DetectionResult?,
    val complexity: Float?,
    val inOrder: Boolean,
    val metricsSnapshot: MetricsSnapshot,
    val remoteInference: RemoteInferenceMetrics? = null,
    val outcome: FrameOutcome = FrameOutcome.SUCCESS,
    val failure: FrameFailure? = null,
    val attemptDurationMs: Long? = null,
    val attemptCompletedTimestampMs: Long? = null,
    val timingTrace: FrameTimingTrace? = null,
    val decisionContext: DecisionContext? = null
)

enum class FrameOutcome { SUCCESS, ERROR, TIMEOUT, CANCELLED }

data class FrameFailure(
    val stage: String,
    val code: String,
    val message: String,
    val exceptionType: String? = null,
    val httpStatus: Int? = null
)
