package it.polito.ppemobile.models

/** Android elapsedRealtimeNanos milestones share one monotonic clock and can be subtracted. */
enum class TimingMark {
    ADMITTED, LOCAL_DISPATCH_START, LOCAL_PREPROCESS_START,
    LOCAL_BITMAP_READY, LOCAL_ROTATION_END, LOCAL_LETTERBOX_END,
    LOCAL_PIXEL_READ_END, LOCAL_PREPROCESS_END,
    LOCAL_INVOKE_START, LOCAL_INVOKE_END, LOCAL_POSTPROCESS_END,
    LOCAL_ASSOCIATION_END, JPEG_ENCODE_END, REQUEST_BUILD_END, HTTP_START,
    UPLOAD_END, RESPONSE_BODY_END, RESPONSE_PARSE_END, PIPELINE_COMPLETE,
    RESULT_PUBLISHED, TERMINAL
}

data class FrameTimingTrace(
    /** Camera timestamp is retained raw; its clock source has not been verified. */
    val sensorTimestampNs: Long?,
    val analyzerArrivalElapsedNs: Long?,
    val milestonesElapsedNs: Map<TimingMark, Long>
)
