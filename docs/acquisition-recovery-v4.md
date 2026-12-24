# Acquisition coverage and recovery (export schema 4)

Schema 4 retains the schema-3 per-attempt timing contract and adds observable
pre-admission counts to `summary.json`. `analyzerCallbacks` is the number of
CameraX analyzer callbacks delivered while the acquisition was active.
`rateLimitedCallbacks` counts callbacks rejected by the FPS gate;
`remoteInFlightCallbacks` counts callbacks rejected while a remote request was
already in flight. `otherPreAdmissionCallbacks` counts callbacks that passed
the FPS gate but could not be admitted for another app-side reason. The normal
export should normally satisfy the following accounting identity:

`analyzerCallbacks = rateLimitedCallbacks + remoteInFlightCallbacks + otherPreAdmissionCallbacks + attemptedFrames`

A callback concurrent with Stop can appear in `analyzerCallbacks` without an
admitted attempt or classified skip; the validator therefore requires only
that classified skips do not exceed delivered callbacks. Do not interpret a
small residual as a sensor-level drop count.

`cameraXInternalDrops` is always `null`: `STRATEGY_KEEP_ONLY_LATEST` may drop
sensor exposures before the analyzer callback, so they cannot be counted from
these callbacks. None of these counters are a camera sensor frame rate. The
`attemptedFrames` count still refers only to admitted attempts with one
terminal SUCCESS, ERROR, TIMEOUT or CANCELLED record in `frames.jsonl`.

At session start, the app creates an app-private journal under
`files/recovery/<acquisitionId>/`. Every accepted terminal record is queued to
a single writer and synced to disk. Camera callbacks do not wait for this I/O.
At Stop, the app finalizes pending attempts as CANCELLED, flushes the journal,
and writes a ZIP via a temporary file before publishing it. After a successful
export with no journal error, the journal is removed. If export fails, it is
retained for recovery.

At the next app launch, a journal without a corresponding complete ZIP becomes
a recovered ZIP with `recoveryState=PARTIAL_PROCESS_TERMINATED`. A complete
normal export has `recoveryState=COMPLETE`. In a recovered ZIP, `finishTime`,
`averageFps`, and all pre-admission counts are `null`: the process did not
record a reliable session end or final counter snapshot. Only durably synced
terminal attempts are present. In-flight attempts and an unsynced tail may be
missing; frame IDs may therefore have gaps. A malformed final JSONL line is
discarded, whereas an earlier corrupt line prevents recovery and leaves the
raw journal in place. An existing complete ZIP is never overwritten during
recovery.

The journal improves resilience; it does not make the export a lossless record
of every camera exposure. For baseline analysis, report the coverage counters
separately from admitted-attempt outcomes and exclude or explicitly stratify
partial sessions. The validator in `tools/validate_acquisition_export.py`
accepts schemas 2–5 and checks the schema-4-and-later coverage/recovery rules.
