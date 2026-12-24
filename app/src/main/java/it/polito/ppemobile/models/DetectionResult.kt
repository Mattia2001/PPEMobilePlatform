package it.polito.ppemobile.models

data class DetectionResult(
    val persons: List<PersonDetection>,
    val frameWidth: Int? = null,
    val frameHeight: Int? = null,
    val inferenceDiagnostics: InferenceDiagnostics? = null,
    val localExecution: LocalExecutionInfo? = null,
    val postNmsDetections: List<PostNmsDetection>? = null,
    val postNmsComplete: Boolean = false,
    val modelInputGeometry: ModelInputGeometry? = null,
    val personQuality: List<PersonQualityFeatures>? = null
)

data class InferenceDiagnostics(
    /** Maximum confidence among the post-NMS detections returned for selected classes. */
    val maxConfidenceByClass: Map<String, Float>,
    /** Pre-NMS candidate count, unavailable from the current remote API. */
    val candidatesAboveThreshold: Int?,
    /** Post-NMS detection count after the selected-class filter. */
    val detectionsAfterNms: Int,
    /** Maximum model-output score before thresholding, unavailable from the remote API. */
    val maxRawScoreByClass: Map<String, Float>? = null,
    val confidenceThreshold: Float? = null,
    val iouThreshold: Float? = null,
    val maxDetections: Int? = null,
    val outputLimitReached: Boolean? = null,
    val postNmsUncappedCount: Int? = null
)
