# Local preprocessing timing (export schema 5)

Schema 5 adds five monotonic durations inside the existing `localPreprocess`
interval in `timingTrace.stageDurationsMs`. No pixel operation or model input is
changed by this instrumentation. The sum of the five durations equals
`localPreprocess` (allowing for JSON rounding). Successful local records contain
all five values; remote records and stages not reached by a failed attempt use
`null`.

| Field | Start and end |
| --- | --- |
| `localBitmapConversion` | `LOCAL_PREPROCESS_START` to completion of `ImageProxy.toBitmap()` |
| `localRotation` | bitmap ready to completion of orientation correction (possibly no-op) |
| `localLetterbox` | rotation end to completion of drawing the padded square bitmap |
| `localPixelRead` | letterbox end to completion of `Bitmap.getPixels()` |
| `localTensorWrite` | pixel read end to completion of RGB/NCHW float tensor writing |

The CameraX YUV-to-RGBA conversion, camera delivery, runtime initialization,
and worker dispatch happen outside this interval. `RESULT_PUBLISHED` denotes
the app state update, not physical display scanout. The raw CameraX sensor
timestamp still has an unverified timebase. Compare distributions within the
same model, input resolution and camera configuration; report p50/p95 and
record the actual frame dimensions and accelerator.
