# Timed acquisition protocol

The New Acquisition page saves a start countdown (0–120 s; default 10 s) and
an acquisition duration (manual or 1–30 min; default 10 min). Pressing Start on
the camera page begins the countdown. Camera preview remains visible, but the
analyzer does not admit experiment frames. Local LiteRT initialization and
warm-up run concurrently with the countdown. If warm-up takes longer, the app
waits for it; the experiment starts only when both are complete. Stop during
preparation cancels the pending session and produces no experiment ZIP.

Successful session start creates the recovery journal, opens the measured
window, starts the battery sample stream, and flashes START on screen. A
monotonic `elapsedRealtimeNanos` deadline controls automatic Stop. No new frame
is admitted at or after the deadline. Already admitted attempts may be
recorded as `CANCELLED` when Stop closes the session. The end flash appears
before ZIP export, which runs in the background. Start remains disabled until
that export completes. Manual Stop can terminate a session early.

`metadata.json` contains the configured `countdownSeconds` and
`durationSeconds` (null for manual), actual `sessionStartElapsedNs`,
`sessionStopElapsedNs`, `sessionDurationElapsedMs`, and `stopReason`
(`MANUAL`/`DURATION_REACHED`). The wall-clock `startTime`/`finishTime` remain for
human-readable timestamps; use the monotonic duration for comparisons.
The visible flash is an operator cue, not a calibrated display-presentation
timestamp. Camera preview, countdown, and warm-up are outside the recorded
acquisition and its battery stream. A session ending after a configured
duration may differ by scheduler latency; inspect the recorded actual duration.
