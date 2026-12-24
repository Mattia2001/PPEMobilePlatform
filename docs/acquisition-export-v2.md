# Acquisition export schema 2

New exports now use schema 3, which adds per-frame monotonic timing milestones.
This page records the schema-2 contract for historical exports; see
`acquisition-timing-v3.md` for the additive timing fields and their limits.

The export comprises metadata.json, summary.json and frames.jsonl, also packaged
in the existing ZIP. Schema 2 / telemetry revision 3 records one terminal row
per **admitted processing attempt**, in sequence order. Existing exports are
not rewritten. Consumers of legacy success-only files must not infer zero
failures from discardedFrames=0 or missing outcome fields.

## Identity

configuration.executionTarget selects LOCAL or REMOTE. configuredLocalModel and
configuredLocalAcceleration retain the user's local preferences. localModel and
localAcceleration are null, and localExecutionEnabled is false, in Always
Offload. The ambiguous cvModel export key is removed. The internal preference
and UI selection remain available. Remote ID/version/checkpoint SHA-256 are
the selection in metadata and the verified response identity in each successful
remoteInference object. A model or frame identity mismatch rejects the response.
The Results screen can read both legacy and schema-2 exports.

## Terminal outcomes

| outcome | Meaning |
|---|---|
| SUCCESS | A result was accepted in the current session, including an empty detection list. |
| ERROR | Encoding, local pipeline, network, HTTP or response validation failed. |
| TIMEOUT | A SocketTimeoutException was observed in the request/cause chain. |
| CANCELLED | Stop ended the session before the result was accepted. |

Unsuccessful rows have explicit null detectionResult, remoteInference,
inferenceTime and displayTime. failure contains stage, code, message (bounded to
512 characters), exceptionType and optional HTTP status. No missing detection
is fabricated as an empty successful result. attemptDurationMs uses a monotonic
clock from admission to completion/cancellation; attemptCompletedTimestampMs is
a wall-clock timestamp. HTTP failures remain ERROR even for HTTP 408/504; the
HTTP status and API code carry those details.

Stop synchronously finalizes pending attempts before export. Responses arriving
after Stop or in a new session cannot append a second record or contaminate the
new acquisition. Cancellation denotes local acceptance ending; it does not prove
that an already transmitted server request was stopped. Blocking network I/O may
finish later. A fresh session can therefore briefly overlap server work from a
cancelled request.

## Summary definitions

attemptedFrames = successfulFrames + failedFrames + cancelledFrames.
failedFrames counts ERROR + TIMEOUT; timeoutFrames is its TIMEOUT subset, not an
additional category. outcomes gives all four mutually exclusive counts.
offloadedFrames counts successful remote results. discardedFrames retains its
legacy out-of-order definition and is not an error counter.

averageLatency and averagePpeConfidence use successes only. averageFps counts
successes over the entire start-to-stop interval (including waits/errors).
Hardware averages remain averages over recorded attempts, not time-weighted
independent hardware samples. totalUplinkData/totalDownlinkData sum successful
application payloads only. Failed transfer byte counts are unknown/null; these
totals exclude failed traffic, headers, VPN overhead and retransmissions. UID
counters remain separate observations.

## Scope still pending before the full baseline matrix

- CameraX backpressure and frames skipped before admission (rate/in-flight)
  are not enumerated as attempts. This is not a count of every camera exposure.
- Abrupt process death still loses the in-memory session; durable incremental
  logging and recovery are not implemented by this change.
- inferenceTime/displayTime retain the existing pipeline/publication semantics;
  sensor-to-physical-display E2E measurement is not established.
- Full preprocessing/color parity, raw unassociated detections, radio RAT and
  long-duration memory validation remain separate work.

Validate schema-2 exports read-only with:

```text
python tools/validate_acquisition_export.py PATH_TO_EXPORT_DIRECTORY
```

Unit tests cover terminal-record uniqueness and stale callbacks. Device tests in
AttemptExportTest exercise mixed-outcome export and loopback HTTP error, socket
timeout and identity mismatch. These fixtures are not model latency benchmarks.
