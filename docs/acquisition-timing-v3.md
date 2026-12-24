# Per-frame timing contract (export schema 3)

Schema 3 extends the schema-2 terminal records with `timingTrace`. Existing
`inferenceTime`, `displayTime`, `attemptDurationMs` and server metrics retain
their earlier meanings. Existing exports remain unchanged, and the validator
accepts both schema 2 and 3. All new stage durations are milliseconds with
fractional precision; milestones are nanoseconds.

`timingTrace.milestonesElapsedNs` uses Android's
`SystemClock.elapsedRealtimeNanos()` on the phone. Only milestones from the same
phone boot may be subtracted. `ADMITTED` is when an attempt is registered. The
CameraX analyzer callback records `analyzerArrivalElapsedNs` on arrival. If an
image is discarded by rate limiting before admission, no per-attempt row exists.
`sensorTimestampNs` is the raw CameraX image timestamp; its timebase is
**unverified**, so neither sensor-to-analyzer nor sensor-to-publication latency
may be computed from it. `RESULT_PUBLISHED` marks the app's result-state update
boundary, not physical screen presentation. `TERMINAL` marks the accepted final
record or session Stop. The `null` value for a milestone or duration means that
the stage was not observed, not that it took zero time.

For LOCAL, the sequence is `ADMITTED`, `LOCAL_DISPATCH_START`,
`LOCAL_PREPROCESS_START`, `LOCAL_PREPROCESS_END`, `LOCAL_INVOKE_START`,
`LOCAL_INVOKE_END`, `LOCAL_POSTPROCESS_END`, `LOCAL_ASSOCIATION_END`,
`PIPELINE_COMPLETE`, `RESULT_PUBLISHED`, `TERMINAL`. Preprocessing includes
conversion from CameraX, rotation, letterbox and tensor filling. Runtime setup
and worker dispatch occur before `LOCAL_PREPROCESS_START`. The invoke interval
is the synchronous LiteRT call; postprocessing includes decode and NMS;
association maps PPE detections to people.

For REMOTE, the sequence is `ADMITTED`, `JPEG_ENCODE_END`,
`REQUEST_BUILD_END`, `HTTP_START`, `UPLOAD_END`, `RESPONSE_BODY_END`,
`RESPONSE_PARSE_END`, `PIPELINE_COMPLETE`, `RESULT_PUBLISHED`, `TERMINAL`.
`UPLOAD_END` is completion of the application's output-stream write, not proof
that the server received the final byte. `RESPONSE_BODY_END` follows receipt
of the complete HTTP response body. `HTTP_START` to `RESPONSE_BODY_END`
includes network, VPN, server work and HTTP overhead; it is **not** a pure RTT
or pure network delay. The server's `queueMs`, `decodeMs`, `preprocessMs`,
`inferenceMs`, `postprocessMs` and `totalServerMs` are server-side durations.
Do not subtract phone and server wall-clock timestamps or call
`roundTripMs - totalServerMs` pure network time.

The `stageDurationsMs` object supplies derived intervals for convenient
analysis. `admissionToJpegEncodeEnd` includes any overhead between registration
and entering the JPEG encoder; `analyzerToAdmission` includes admission and
metrics-sampling work. They are deliberately named for their boundaries rather
than presented as isolated codec or camera costs. Partial traces remain in
ERROR, TIMEOUT and CANCELLED rows; later stages are null. Session Stop can
finalize a request that is still running on the HTTP thread.

Use monotonic `ADMITTED` to `RESULT_PUBLISHED` as the current successful app
pipeline publication proxy. It does not include sensor exposure to analyzer
delivery, physical display scanout or later UI composition. A genuine
sensor-to-photon measurement needs a validated camera timestamp timebase and
display instrumentation or an external high-speed-camera test.
