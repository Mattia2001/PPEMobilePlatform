# Pilot Android: RecurrentPPO 21f + Lucas–Kanade

Date: 2026-11-24. This is an experimental integration, not a field-validated deployment.

## Frozen identity

- RecurrentPPO MlpLstmPolicy, seed 10, 21 observations, price 0.040 per remote decision interval, actor checkpoint SHA-256 `802216ee8a4973720cd880e79a33eeb13627cac2db3a12909c65a1412495b130`.
- Frozen VecNormalize observation statistics SHA-256 `aba0cd6e6576aae499921f0edbe6cbca117cb1a87153eb3378e5ea85eab7080b`. Reward normalization and critic are not used at inference.
- Local YOLO26n-v2 640 FP32, NPU preferred; remote `yolo26n-ppe-v2-960` SHA-256 `1d2aa9e26452c7413c279a018f050ef291f42b8d67dd60defc48161dc9a8b540`; PPE: helmet, safety vest, gloves. Analysis 720p/30 FPS cap, JPEG80.
- First interval LOCAL, later decisions at approximately 1 Hz. The selected route remains fixed between decisions; remote admission is work-conserving (one request in flight). The 48-camera-callback LK buffer is causal. An expired response is not displayed.

The actor and normalizer are exported from the frozen Python files by `Baseline_tests/rl_simulator/export_android_policy.py`. The JSON and golden sequence live in `app/src/main/assets/policy`. `RecurrentRoutingPolicyParityTest` compares eight successive recurrent probabilities and actions against PyTorch on the Motorola. `AdaptiveRoutingControllerTest` checks the causal feature order and that OpenCV is packaged in the main APK.

## Test boundary and known differences

- The offline replay used measured Wi-Fi latency profiles; the live SmartVPN path can be much slower. A response older than the 48-frame LK ring is discarded. An absence of remote publications under VPN must not be interpreted as an RL decision failure.
- CameraX uses `STRATEGY_KEEP_ONLY_LATEST`; actual analyzer callbacks can be far below 30 FPS during synchronous NPU work. The 1 Hz routing clock uses Android elapsed realtime, but the LK ring holds *callbacks*, not a guaranteed 1.6 seconds.
- Routing probabilities, current route and LK timings are written into the per-attempt decision context in schema 11 exports. A logcat `PPE-Inference` record is also emitted at each policy decision. Attempts skipped while the remote backend is busy have no per-attempt record; their aggregate count is in the summary.
- The Lucas–Kanade checkbox is on by default for adaptive mode and can be disabled for an A/B pilot. Disabling it changes the environment from the one used for the frozen policy training, so such runs are diagnostic only.
- A continuous torch during REMOTE and sound cues for test start/end are intentionally deferred until the routing/tracker pilot is verified, so those UI/energy effects do not confound this test.

## Initial verification

- Android debug build and unit tests passed on 2026-11-24.
- On-device instrumentation: recurrent actor parity, controller observation causality and OpenCV load passed (3 tests). A live end-to-end capture is still required before declaring the pilot operational.
