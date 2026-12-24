# Contract for quality observations and future offloading state

Status: implemented in the mobile source as acquisition schema 10 on 2026-10-20;
device/export pilot and deployment of the matching remote API are separate gates.
This is an observation contract, not an implemented PPO routing policy. Schema 9
and earlier exports retain their original meaning; see
[inference-diagnostics-v9.md](inference-diagnostics-v9.md).

## Causal timing

Let `f` be the frame about to be admitted and routed to local or remote
inference. Its decision may use only observations whose results were published
before that decision. Save a `decisionContext` snapshot with the current frame:

| Field | Definition |
| --- | --- |
| `decisionElapsedNs` | `elapsedRealtimeNanos` when the route is selected. |
| `sourceFrameId` | Frame that produced the latest available quality observation, or `null`. |
| `sourceResultPublishedElapsedNs` | Publication time of that observation on the same monotonic clock, or `null`. |
| `sourceAgeMs` | `(decisionElapsedNs - sourceResultPublishedElapsedNs) / 1e6`, or `null`: result-availability age, **not** scene age. |
| `sourceAdmittedElapsedNs` | Monotonic admission time of the source frame, or `null`; this is later than sensor capture. |
| `sourceAdmissionAgeMs` | `(decisionElapsedNs - sourceAdmittedElapsedNs) / 1e6`, or `null`: conservative proxy for visual age, not exact sensor AoI. |
| `sourceProcessingSegment` | `LOCAL`/`REMOTE` of that observation, or `null`. |
| `observationAvailable` | Whether the observation meets the policy's declared freshness limit. |
| `observationMissingReason` | At least `NO_PREVIOUS_RESULT`, `STALE`, or `PREVIOUS_RESULT_FAILED` where applicable. |
| `stateFeatureVersion` | Version of the causal state extraction and missing-value rules. |

Feature version 2 adds source-admission age without changing the meaning of
`sourceAgeMs` from version 1. A strict Age-of-Information value from exposure
would require verified CameraX sensor-clock mapping; `sourceAdmissionAgeMs`
instead measures from the admitted frame and is a lower bound on exposure age.
Both ages use `elapsedRealtimeNanos`, so they remain comparable across local
and remote results on the phone.

The exact freshness limit is a versioned policy/configuration parameter, not an
implicit one-frame assumption. The mobile camera can produce approximately
30 frames/s while admitted results arrive less frequently; HTTP requests and
skipped callbacks make the gap especially variable. If the previous result
arrives after the decision for `f`, it is eligible only for later decisions.
Network, thermal, and energy values in a decision context must obey the same
cutoff. The result and reward for `f` belong to a later transition. Offline
reconstruction must use the recorded decision snapshot or replay events in
monotonic time order; it must never join a result to an earlier decision merely
because adjacent frame IDs look consecutive.

Temporal proximity is a hypothesis: a recent observation may approximate the
current scene when the camera and workers move slowly. It is not a guarantee of
the Markov property or of unchanged PPE. Measure its validity against elapsed
time, motion, occlusion, and the number of admitted/skipped frames. A recurrent
policy can retain history, but its inputs must still be causally available.

## Per-frame evidence to preserve

For every successful inference, preserve an unmodified list of all canonical
post-confidence-threshold and post-NMS detections before PPE selection,
person-to-PPE association, or temporal display filtering. Each item needs a
class, confidence, normalized box, model-input box dimensions (or the exact
transform needed to recover them), and a frame-local detection ID. Record the
configured confidence and NMS thresholds, model identity/hash, input dimensions,
source frame dimensions/orientation, and the actual resize/letterbox transform.
If an output is capped, record the uncapped count and an explicit truncation
flag. Do not silently discard unmatched PPE detections.

Schema 10 retains the local detector's complete post-NMS output separately from
the person-centric UI result. The updated remote API returns an additive
`allDetections` array and `postprocess` metadata, while its existing
`detections` array remains filtered to `selectedClasses`. Until that API change
is deployed on the server, old responses remain usable for display but export
`postNmsComplete=false` and no derived person-quality state. The user's selected PPE
classes should continue to control the experiment/UI behavior and be recorded
as a mask, independently of the preserved detection list. A missing class in
the post-NMS list means no returned detection at the configured threshold; it
does not prove that the PPE is physically absent.

Successful rows continue to carry their raw result. Failed, timed-out, or
cancelled attempts carry an explicit outcome and no fabricated detection or
zero confidence. Schema 9's `candidatesAboveThreshold` and
`maxRawScoreByClass` remain nullable for remote inference because the server
does not expose pre-NMS/model-output diagnostics; those values are not to be
reconstructed from final detections.

## Per-person features derived from that evidence

Use `persons[]` as the unit for multi-person quality features, retaining the
raw person and PPE boxes. The derived values may be exported alongside the raw
boxes for direct policy use; their definition is versioned and reproducible.

| Proposed field | Definition and interpretation |
| --- | --- |
| `personAreaFraction` | Normalized person-box `width * height`; `null` with a geometry error flag if the box is invalid. A scale proxy, not metric distance. |
| `personAspectRatioPixels` | `(normalizedWidth * frameWidth) / (normalizedHeight * frameHeight)`; `null` for zero height. Pose, framing, and occlusion also affect it. |
| `personTouchesFrameEdge` | Four booleans, left/top/right/bottom, using a documented normalized tolerance against the original oriented frame, not letterbox padding. Indicates possible truncation. |
| `ppeByClass[canonicalClass].detectedCount` | Number of associated detections of that class in the preserved full output. `0` means none detected for a class supported by the model; an unsupported/unavailable class uses `null` plus a reason. The UI selection mask is separate. Do not merge two gloves or two boots into a binary compliance verdict. |
| `ppeByClass[canonicalClass].boxAreaModelPx2` | Per-detection area at the actual model input, derived from the recorded geometry transform; absent if no detection. Candidate aggregates are minimum and median area per class. |
| `ppeByClass[canonicalClass].areaRatioToPerson` | Optional per-detection PPE area divided by person area; `null` for zero person area or no PPE. A relative-scale/context feature, not a distance estimate. |

Box area at the model input is the primary small-object scale signal: an
8-pixel-wide helmet is harder to resolve than a 40-pixel-wide one. The
PPE/person area ratio may remain approximately constant as both move away, so
it cannot serve as the distance signal by itself. Retain normalized image-box
area as well for cross-resolution interpretation. When no person is detected,
there is no per-person zero vector: record scene `personCount=0` and explicit
missing per-person features.

`personId` in the current JSONL is frame-local (`person_0`, etc.; remote IDs
are also response-local). Add a separate acquisition-local `trackId` only after
associating persons across processed frames. Record match status, age/gap, and
tracker version; reset an uncertain track rather than silently transferring
history to another person. PPE continuity is scoped to a person track and
class; the handling of multiple gloves/boots must be specified. Tracking IDs
are algorithmic links, not verified identities.

## Temporal candidates

Compute these using only earlier published successful observations and the
current/previously available result as appropriate. Keep the raw time series
so window sizes and formulas can be changed in the notebook. An online policy
may receive cached features calculated with the same causal algorithm.

| Candidate | Definition / missingness |
| --- | --- |
| `confidenceVarianceByClass` | Sample variance of observed, associated confidences for one person track and class over a declared elapsed-time window; `null` for fewer than two valid confidence samples. Record the sample count. Do not replace missing detections with confidence zero. |
| `presenceRateByClass` | Number of eligible processed observations with at least one associated detection divided by eligible processed observations in the window; `null` if the denominator is zero. Keep an observation count and window coverage. |
| `disappearanceEventsByClass` | Count of observed-present to observed-missing transitions for the same person track/class. A failed frame, unavailable class, or excessive tracking gap is not an observed-missing transition. |
| `msSinceLastSeenByClass` | Time since the last valid associated detection, with `null` if never observed in this track. Accompany it with track age/availability. |

The initial implementation uses a 1 s elapsed-time window, a 1 s source
freshness limit, and a 1.5 s track gap; these are versioned by
`stateFeatureVersion=2` and must be treated as pilot settings, not learned
optima. It uses an acquisition-local IoU person tracker and resets ambiguous
matches. Track IDs are not person identities. The remote model-input box is
reconstructed from the square-letterbox preprocessing contract; the local
transform is taken from the mobile preprocessor. Any output capped by max
detections is flagged incomplete and withheld from causal quality state.
For multiple detections of one PPE class, the temporal confidence sample is
the maximum associated post-NMS confidence for that person and frame; count
and area features retain multiplicity. A missing detection is not entered as
zero in the variance series.

Use a configurable elapsed-time window (pilot candidate: 1 s) instead of a
fixed number of frames. A fixed frame count spans very different durations for
local inference and offloading. Record the window width and feature version.
Avoid naming this quantity `frameDropCountPPE`: an absent PPE detection is not
a dropped camera frame. The existing pre-admission skip counters remain
separate. Persistent false positives can have low variance; flicker can also
come from motion, lighting, or occlusion. These are quality indicators to test
against annotated sequences, not labels of correctness.

## Acceptance work before baseline

1. Specify and implement the equivalent raw post-NMS export for local and
   remote paths, including unmatched PPE and selected-class availability.
2. Implement person tracking with explicit gaps and ID-switch diagnostics;
   verify two-person crossings, entry/exit, and skipped/failed frames.
3. Export the per-person derived fields with formula/feature version and
   reconstruct them independently from the raw detections in a test notebook.
4. Implement causal decision snapshots and test that a late remote result never
   appears in an earlier frame's state.
5. Evaluate temporal features over annotated pilot sequences and report their
   missingness and predictive value. Select the final PPO/GRU state dimensions
   only after this analysis, then freeze the acquisition schema and campaign.

For legacy schema 8 and earlier, diagnostic meanings differ; schema 9 aligns
the previously available post-NMS values but does not include this contract.
The analysis notebook must retain separate parser branches rather than
reinterpret old files. Before the baseline, complete a device export pilot,
deploy and test the updated server on each endpoint, inspect crossing/entry/exit
videos, and decide whether these candidate features actually help the policy.
