package it.polito.ppemobile.models

/** A post-NMS model detection, retained before user selection and person association. */
data class PostNmsDetection(
    val detectionId: String,
    val className: String,
    val confidence: Float,
    val boxNormalized: BoundingBox,
    val boxModelPixels: BoundingBox,
    val associatedPersonId: String? = null
)

data class ModelInputGeometry(
    val inputWidth: Int,
    val inputHeight: Int,
    val scaleX: Float,
    val scaleY: Float,
    val paddingX: Float,
    val paddingY: Float,
    /** LOCAL_EXACT or REMOTE_DERIVED_SQUARE; remote transforms are inferred from rect=false. */
    val method: String
)

data class FrameEdgeContact(
    val left: Boolean,
    val top: Boolean,
    val right: Boolean,
    val bottom: Boolean
)

data class PpeClassQuality(
    val detectedCount: Int,
    val maxConfidence: Float?,
    val minBoxAreaModelPx2: Float?,
    val medianBoxAreaModelPx2: Float?,
    val minAreaRatioToPerson: Float?
)

data class PpeTemporalQuality(
    val validConfidenceSamples: Int,
    val eligibleObservations: Int,
    val confidenceVariance: Double?,
    val presenceRate: Double?,
    val disappearanceEvents: Int,
    val msSinceLastSeen: Double?
)

data class PersonQualityFeatures(
    val personId: String,
    val trackId: String? = null,
    val trackStatus: String? = null,
    val trackMatchIou: Float? = null,
    val trackAgeMs: Double? = null,
    val trackGapMs: Double? = null,
    val personAreaFraction: Float?,
    val personAspectRatioPixels: Float?,
    val personTouchesFrameEdge: FrameEdgeContact?,
    val ppeByClass: Map<String, PpeClassQuality>,
    val temporalByClass: Map<String, PpeTemporalQuality>? = null
)

data class DecisionContext(
    val decisionElapsedNs: Long,
    val sourceFrameId: String?,
    val sourceResultPublishedElapsedNs: Long?,
    val sourceAgeMs: Double?,
    val sourceProcessingSegment: String?,
    val observationAvailable: Boolean,
    val observationMissingReason: String?,
    val lastTerminalOutcome: String?,
    val freshnessLimitMs: Long,
    val stateFeatureVersion: Int,
    val sourcePersonCount: Int?,
    val sourcePersons: List<PersonQualityFeatures>?,
    /** Admission time of the source frame, on elapsedRealtimeNanos (not sensor capture time). */
    val sourceAdmittedElapsedNs: Long? = null,
    /** Time since source admission; a lower-bound proxy for visual age, not exact sensor AoI. */
    val sourceAdmissionAgeMs: Double? = null,
    val adaptiveDecisionElapsedNs: Long? = null,
    val adaptiveRemoteProbability: Double? = null,
    val adaptiveModeRemote: Boolean? = null,
    val adaptiveObservation21: List<Double>? = null,
    val lkEnabled: Boolean? = null,
    val lkStepMs: Double? = null,
    val lkCatchupMs: Double? = null,
    val lkExpiredResponses: Int? = null
)
