# Fused local orientation and letterbox (export schema 6)

Schema 6 identifies the direct orientation/resize pipeline. The local analyzer
still converts CameraX RGBA to a full-size raw bitmap, then writes the same
RGB/NCHW float tensor. The intermediate **full-size rotated bitmap** has been
removed: one Canvas transform draws the original pixels directly into the
letterboxed model-size bitmap. `frameWidth`, `frameHeight`, `scale`, and padding
retain the oriented-image geometry used for detection-box deprojection.

`localGeometryTransform` spans `LOCAL_BITMAP_READY` to `LOCAL_LETTERBOX_END`.
It is the comparable geometric cost across schema 5 and 6; for schema 5,
derive it as `localRotation + localLetterbox`. In schema 6, `localRotation`
contains only orientation/size calculation and `localLetterbox` contains the
combined rotation and resize drawing. Therefore, compare the sum rather than
each of those two fields across schema versions. The five component durations
still sum to `localPreprocess`.

The fused transform removes one full-resolution bitmap allocation and one
large pixel traversal. Pixel equivalence is checked against the former
rotate-then-letterbox implementation at 0°, 90°, 180°, 270° and model input
sizes 640 and 960. The application still needs a session with real CameraX
frames to measure sustained E2E latency. A different camera resolution,
non-right-angle orientation, or changed image filter would require renewed
quality checks.
