# Battery telemetry (export schemas 7 and 8)

Schema 8 adds `battery_samples.jsonl` to every ZIP. This independent stream is
the primary source for whole-session energy analysis. The first sample is taken
after the recovery journal begins and **before model warm-up**. A background
worker samples approximately once per second even with no admitted frames; Stop
adds a final sample. The same durable journal retains samples in a recovered
partial export, where the true session end is still unknown. Older schema-7
exports have no such file and cannot reconstruct missing warm-up energy.

Each `frames.jsonl` record also carries the most recent approximately 1 Hz battery
sample in `metricsSnapshot`. The same sample can appear on multiple frames;
deduplicate by `sampleElapsedRealtimeMs` before any time integration. A frame
with no new battery sample is **not** an independent power observation. Samples
are attached only to admitted attempts, so intervals with no attempts are not
fully observable from `frames.jsonl`; use the schema-8 sidecar for session
analysis and never add the duplicate frame snapshots to the sidecar samples.

| Field | Unit and interpretation |
| --- | --- |
| `sampleElapsedRealtimeMs` | Android monotonic elapsed time of the sample (ms) |
| `batteryCurrentNowMicroAmps` | Signed instantaneous battery current (µA); negative means discharging |
| `batteryCurrentAverageMicroAmps` | Signed battery current averaged over a device-defined interval (µA); it may duplicate `currentNow` |
| `batteryChargeCounterMicroAmpHours` | Remaining battery charge (µAh), *not* energy or design capacity |
| `batteryVoltageMilliVolts` | Battery broadcast voltage (mV); its freshness is device-dependent |
| `batteryStatus` | Android `BatteryManager.BATTERY_STATUS_*` integer; `3` means discharging |
| `batteryPlugged` | Android `BatteryManager.BATTERY_PLUGGED_*` integer; `0` means unplugged |

Unavailable readings are explicit `null`, not zero. These are device-wide
battery readings, including display, radio, OS, and background tasks; they are
not app-, accelerator-, or frame-specific. The phone must be unplugged and in
`BATTERY_STATUS_DISCHARGING` for battery-drain comparisons. Check that charge
counter values decline and that voltage readings are fresh enough before
estimating power from current × voltage. The Motorola's energy counter reported
an implausible `100` in both plugged and unplugged diagnostics, so it is not
exported. The pre-existing `totalBatteryConsumption` summary field remains a
coarse percentage-point difference and is **not** energy.

For later analysis, compare whole-session discharge energy at controlled screen
brightness, radio state, and background workload. If the sample coverage is
sufficient, normalize session energy by successful frames and separately report
idle-subtracted results. Keep raw sensor series and missingness so uncertainty
and possible sensor artefacts remain visible.
