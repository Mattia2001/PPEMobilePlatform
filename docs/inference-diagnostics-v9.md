# Inference diagnostics in acquisition schema 9

Schema 9 aligns the meaning of `detectionResult.inferenceDiagnostics` between
local and remote processing. The fields are present in both successful paths:

| Field | Meaning | Local | Remote |
| --- | --- | --- | --- |
| `maxConfidenceByClass` | Maximum confidence among post-NMS detections returned for `person` and the selected PPE classes; a missing class has no detection in the returned set. | Available | Available |
| `detectionsAfterNms` | Count of returned post-NMS detections, after selected-class filtering and before person-to-PPE association. | Available | Available |
| `candidatesAboveThreshold` | Count after the confidence threshold but before NMS, across all model classes. | Available | `null` (the API currently exposes only post-NMS results) |
| `maxRawScoreByClass` | Maximum model-output score before the confidence threshold, across all model classes. | Available | `null` (not exposed by the remote backend) |

The two nullable fields have the same names and types in both paths, but `null`
means unavailable, **not zero**. In particular, a remote result must not claim
that its returned detection count is a pre-NMS candidate count. The local
pre-NMS fields include classes not selected for display, so they are not
directly comparable with the returned-detection fields.

Older exports retain their original schema number. In schema 8 and earlier,
`maxConfidenceByClass` had different local and remote meanings and remote
`candidatesAboveThreshold` was copied from the post-NMS response count. An
analysis notebook must branch on `schemaVersion` and should not pool those
older diagnostics as if their semantics matched schema 9.

`persons[].personId` is assigned per frame; it is **not** a persistent track
identifier. Temporal metrics require an explicit association/tracking method,
a defined sampling window, and explicit treatment of skipped/failed frames.
