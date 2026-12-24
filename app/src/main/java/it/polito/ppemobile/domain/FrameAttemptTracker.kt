package it.polito.ppemobile.domain

import it.polito.ppemobile.models.*
import it.polito.ppemobile.models.enums.ProcessingSegment

data class FrameAttempt(
    val session: Long,
    val sequence: Int,
    val timestampMs: Long,
    val startedNanos: Long,
    val segment: ProcessingSegment,
    val metrics: MetricsSnapshot,
    val timing: FrameTimingRecorder = FrameTimingRecorder(null, null, startedNanos),
    val decisionContext: DecisionContext? = null
) {
    val frameId get() = "frame_${sequence.toString().padStart(6, '0')}"

    fun failed(outcome: FrameOutcome, failure: FrameFailure, nowMs: Long, nowNanos: Long) = FrameResult(
        frameId, timestampMs, null, null, null, segment, null, null, true, metrics,
        outcome = outcome, failure = failure,
        attemptDurationMs = ((nowNanos - startedNanos) / 1_000_000L).coerceAtLeast(0),
        attemptCompletedTimestampMs = nowMs,
        timingTrace = timing.finish(nowNanos),
        decisionContext = decisionContext
    )
}

/** Exactly one terminal record per admitted attempt, including stop during processing. */
class FrameAttemptTracker {
    private var session = 0L
    private var active = false
    private var sequence = 0
    private val pending = linkedMapOf<Int, FrameAttempt>()
    private val completed = sortedMapOf<Int, FrameResult>()
    private var analyzerCallbacks = 0
    private var rateLimitedCallbacks = 0
    private var remoteInFlightCallbacks = 0
    private var otherPreAdmissionCallbacks = 0

    @Synchronized fun start(sessionKey: Long = session + 1) {
        session = sessionKey
        active = true
        sequence = 0
        pending.clear()
        completed.clear()
        analyzerCallbacks = 0
        rateLimitedCallbacks = 0
        remoteInFlightCallbacks = 0
        otherPreAdmissionCallbacks = 0
    }

    /** Counts callbacks actually delivered by CameraX, not sensor exposures it drops internally. */
    @Synchronized fun recordAnalyzerDecision(passedRateGate: Boolean) {
        if (!active) return
        analyzerCallbacks++
        if (!passedRateGate) rateLimitedCallbacks++
    }

    @Synchronized fun recordRemoteInFlightSkip(expectedSession: Long) {
        if (active && expectedSession == session) remoteInFlightCallbacks++
    }

    @Synchronized fun recordOtherPreAdmissionSkip(expectedSession: Long) {
        if (active && expectedSession == session) otherPreAdmissionCallbacks++
    }

    @Synchronized fun deliveryCounts() = intArrayOf(analyzerCallbacks, rateLimitedCallbacks,
        remoteInFlightCallbacks, otherPreAdmissionCallbacks)

    @Synchronized fun begin(segment: ProcessingSegment, metrics: MetricsSnapshot, nowMs: Long, nowNanos: Long, expectedSession: Long? = null,
        sensorTimestampNs: Long? = null, analyzerArrivalElapsedNs: Long? = null,
        decisionContext: DecisionContext? = null): FrameAttempt? {
        if (!active || (expectedSession != null && expectedSession != session)) return null
        return FrameAttempt(session, sequence++, nowMs, nowNanos, segment, metrics,
            FrameTimingRecorder(sensorTimestampNs, analyzerArrivalElapsedNs, nowNanos),
            decisionContext).also { pending[it.sequence] = it }
    }

    @Synchronized fun complete(attempt: FrameAttempt, result: FrameResult): Boolean {
        if (!active || attempt.session != session || pending[attempt.sequence] != attempt) return false
        require(result.frameId == attempt.frameId)
        require((result.outcome == FrameOutcome.SUCCESS) == (result.detectionResult != null))
        require((result.outcome == FrameOutcome.SUCCESS) == (result.failure == null))
        pending.remove(attempt.sequence)
        completed[attempt.sequence] = result
        return true
    }

    @Synchronized fun stop(nowMs: Long, nowNanos: Long) {
        active = false
        pending.values.forEach { attempt ->
            completed[attempt.sequence] = attempt.failed(
                FrameOutcome.CANCELLED,
                FrameFailure("SESSION", "SESSION_STOPPED", "Acquisition stopped before the result was accepted"),
                nowMs, nowNanos
            )
        }
        pending.clear()
    }

    @Synchronized fun frames(): List<FrameResult> = completed.values.toList()
}
