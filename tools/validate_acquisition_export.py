"""Read-only validation of acquisition export schemas 2 through 8 (stdlib only).

python tools/validate_acquisition_export.py PATH_TO_EXPORT_DIRECTORY
python tools/validate_acquisition_export.py --adb PATH_TO_ADB --serial SERIAL --acquisition EXP_ID
Legacy success-only exports are intentionally rejected, never rewritten.
"""
import argparse
from collections import Counter
import json
import math
from pathlib import Path
import re
import subprocess


def validate(metadata, summary, frames, battery_samples=None):
    errors = []

    def check(condition, message):
        if not condition:
            errors.append(message)

    version = metadata.get("schemaVersion")
    check(version in (2, 3, 4, 5, 6, 7, 8), "metadata schemaVersion must be between 2 and 8")
    check(summary.get("schemaVersion") == version, "summary schemaVersion mismatch")
    recovered = metadata.get("recoveryState") == "PARTIAL_PROCESS_TERMINATED"
    if version is not None and version >= 4:
        check(summary.get("cameraXInternalDrops") is None, "CameraX internal drops must remain unknown")
        for key in ("analyzerCallbacks", "rateLimitedCallbacks", "remoteInFlightCallbacks", "otherPreAdmissionCallbacks"):
            value = summary.get(key)
            check(value is None if recovered else isinstance(value, int) and value >= 0,
                  f"summary {key}: invalid observed counter")
        if not recovered:
            check((summary.get("rateLimitedCallbacks") or 0) + (summary.get("remoteInFlightCallbacks") or 0)
                  + (summary.get("otherPreAdmissionCallbacks") or 0)
                  <= (summary.get("analyzerCallbacks") or 0), "observed skips exceed callbacks")
        else:
            check(metadata.get("finishTime") is None and summary.get("averageFps") is None,
                  "recovered session must not invent stop time or FPS")
    config = metadata.get("configuration", {})
    check("cvModel" not in config, "ambiguous legacy cvModel still present")
    remote = config.get("executionTarget") == "REMOTE"
    if remote:
        check(config.get("localModel") is None and "localModel" in config, "remote session must have localModel=null")
        check(config.get("localExecutionEnabled") is False, "remote session must not claim local execution")
        check(config.get("localAcceleration") is None, "remote session must have localAcceleration=null")
        check(bool(re.fullmatch(r"[a-fA-F0-9]{64}", config.get("remoteModelSha256", "") or "")), "invalid expected remote hash")
    else:
        check(config.get("localModel") is not None, "local session missing localModel")

    if version == 8:
        check(battery_samples is not None, "schema 8 requires battery_samples.jsonl")
        battery_samples = battery_samples or []
        check(recovered or len(battery_samples) >= 2,
              "complete schema 8 export needs initial and final battery samples")
        previous_elapsed = None
        for index, sample in enumerate(battery_samples):
            prefix = f"battery sample {index}"
            check(sample.get("schemaVersion") == version, f"{prefix}: wrong schemaVersion")
            for name in ("sampleTimestampMs", "sampleElapsedRealtimeMs", "batteryCurrentNowMicroAmps",
                         "batteryCurrentAverageMicroAmps", "batteryChargeCounterMicroAmpHours",
                         "batteryVoltageMilliVolts", "batteryStatus", "batteryPlugged"):
                check(name in sample, f"{prefix}: missing {name}")
                value = sample.get(name)
                check(value is None or (isinstance(value, int) and not isinstance(value, bool)),
                      f"{prefix}: invalid {name}")
            elapsed = sample.get("sampleElapsedRealtimeMs")
            check(isinstance(elapsed, int) and elapsed >= 0 and
                  (previous_elapsed is None or elapsed >= previous_elapsed),
                  f"{prefix}: invalid or non-monotonic sample clock")
            if isinstance(elapsed, int):
                previous_elapsed = elapsed
    outcomes = Counter()
    successes = []
    for index, frame in enumerate(frames):
        prefix = f"record {index}"
        check(frame.get("schemaVersion") == version, f"{prefix}: wrong schemaVersion")
        if version >= 7:
            battery = frame.get("metricsSnapshot") or {}
            for name in ("sampleElapsedRealtimeMs", "batteryCurrentNowMicroAmps",
                         "batteryCurrentAverageMicroAmps", "batteryChargeCounterMicroAmpHours",
                         "batteryVoltageMilliVolts", "batteryStatus", "batteryPlugged"):
                check(name in battery, f"{prefix}: missing {name}")
                value = battery.get(name)
                check(value is None or (isinstance(value, int) and not isinstance(value, bool)),
                      f"{prefix}: invalid {name}")
            for name in ("sampleElapsedRealtimeMs", "batteryChargeCounterMicroAmpHours",
                         "batteryVoltageMilliVolts", "batteryPlugged"):
                value = battery.get(name)
                check(value is None or (isinstance(value, int) and value >= 0),
                      f"{prefix}: negative {name}")
        if version >= 3:
            trace = frame.get("timingTrace") or {}
            marks = trace.get("milestonesElapsedNs") or {}
            check(trace.get("clock") == "android.os.SystemClock.elapsedRealtimeNanos", f"{prefix}: clock mismatch")
            check(trace.get("sensorTimestampClock") == "UNVERIFIED_CAMERA_TIMEBASE", f"{prefix}: sensor clock claim is unsafe")
            admitted, terminal = marks.get("ADMITTED"), marks.get("TERMINAL")
            check(isinstance(admitted, int) and isinstance(terminal, int) and terminal >= admitted,
                  f"{prefix}: invalid monotonic admission/terminal")
            if isinstance(admitted, int) and isinstance(terminal, int):
                for name, stamp in marks.items():
                    check(stamp is None or (isinstance(stamp, int) and admitted <= stamp <= terminal),
                          f"{prefix}: invalid {name} milestone")
            if frame.get("outcome") == "SUCCESS":
                check(isinstance(marks.get("PIPELINE_COMPLETE"), int) and isinstance(marks.get("RESULT_PUBLISHED"), int),
                      f"{prefix}: success missing pipeline/publication milestone")
            for name, value in (trace.get("stageDurationsMs") or {}).items():
                check(value is None or (isinstance(value, (float, int)) and math.isfinite(value) and value >= 0),
                      f"{prefix}: invalid {name} duration")
            if version >= 5 and frame.get("processingSegment") == "LOCAL" and frame.get("outcome") == "SUCCESS":
                durations = trace.get("stageDurationsMs") or {}
                parts = ("localBitmapConversion", "localRotation", "localLetterbox",
                         "localPixelRead", "localTensorWrite")
                values = [durations.get(name) for name in parts]
                check(all(isinstance(value, (int, float)) for value in values),
                      f"{prefix}: local preprocessing components missing")
                if all(isinstance(value, (int, float)) for value in values):
                    check(math.isclose(sum(values), durations.get("localPreprocess", -1), abs_tol=.001),
                          f"{prefix}: local preprocessing components do not add up")
                if version >= 6:
                    geometry = durations.get("localGeometryTransform")
                    rotation = durations.get("localRotation")
                    letterbox = durations.get("localLetterbox")
                    check(all(isinstance(value, (int, float)) for value in (geometry, rotation, letterbox))
                          and math.isclose(geometry, rotation + letterbox, abs_tol=.001),
                          f"{prefix}: fused geometry duration is missing or inconsistent")
        if recovered:
            frame_id = frame.get("frameId")
            match = re.fullmatch(r"frame_(\d+)", frame_id) if isinstance(frame_id, str) else None
            previous = frames[index - 1].get("frameId") if index else None
            prior = re.fullmatch(r"frame_(\d+)", previous) if isinstance(previous, str) else None
            check(bool(match) and (prior is None or int(match.group(1)) > int(prior.group(1))),
                  f"{prefix}: recovered frameIds must increase without duplicates")
        else:
            check(frame.get("frameId") == f"frame_{index:06d}", f"{prefix}: non-contiguous or duplicate frameId")
        outcome = frame.get("outcome")
        check(outcome in {"SUCCESS", "ERROR", "TIMEOUT", "CANCELLED"}, f"{prefix}: unknown outcome")
        outcomes[outcome] += 1
        duration = frame.get("attemptDurationMs")
        check(isinstance(duration, (int, float)) and math.isfinite(duration) and duration >= 0, f"{prefix}: invalid attemptDurationMs")
        check(frame.get("attemptCompletedTimestampMs") is not None, f"{prefix}: missing terminal timestamp")
        if index:
            check(frame.get("timestampGeneration", 0) >= frames[index - 1].get("timestampGeneration", 0), f"{prefix}: non-monotonic wall timestamps")
        if outcome == "SUCCESS":
            successes.append(frame)
            check(isinstance(frame.get("detectionResult"), dict), f"{prefix}: success missing detection result")
            check(frame.get("failure") is None, f"{prefix}: success contains failure")
            check(frame.get("inferenceTime") is not None and frame.get("displayTime") is not None, f"{prefix}: success timing missing")
            if frame.get("processingSegment") == "REMOTE":
                actual = frame.get("remoteInference") or {}
                for key, expected in (("modelId", "remoteModelId"), ("modelVersion", "remoteModelVersion"), ("modelSha256", "remoteModelSha256")):
                    check(actual.get(key) == config.get(expected), f"{prefix}: remote {key} differs from selection")
        else:
            for key in ("detectionResult", "remoteInference", "inferenceTime", "displayTime"):
                check(key in frame and frame[key] is None, f"{prefix}: {key} must be explicit null for unsuccessful attempt")
            failure = frame.get("failure") or {}
            check(bool(failure.get("code")) and bool(failure.get("stage")), f"{prefix}: failure cause missing")
            network = frame.get("metricsSnapshot", {}).get("networkStatus", {})
            check("uploadedBytes" in network and network["uploadedBytes"] is None, f"{prefix}: unknown failed upload must be null")

    expected_counts = {
        "attemptedFrames": len(frames), "successfulFrames": outcomes["SUCCESS"],
        "failedFrames": outcomes["ERROR"] + outcomes["TIMEOUT"], "timeoutFrames": outcomes["TIMEOUT"],
        "cancelledFrames": outcomes["CANCELLED"],
        "offloadedFrames": sum(f.get("processingSegment") == "REMOTE" for f in successes),
    }
    for key, value in expected_counts.items():
        check(summary.get(key) == value, f"summary {key}: expected {value}, found {summary.get(key)}")
    for outcome in ("SUCCESS", "ERROR", "TIMEOUT", "CANCELLED"):
        check(summary.get("outcomes", {}).get(outcome) == outcomes[outcome], f"summary outcomes.{outcome} mismatch")
    latencies = [f["inferenceTime"] for f in successes if isinstance(f.get("inferenceTime"), (int, float))]
    if latencies:
        check(math.isclose(summary.get("averageLatency") or 0, sum(latencies) / len(latencies), rel_tol=1e-5, abs_tol=.01), "averageLatency is not success-only mean")
    else:
        check("averageLatency" in summary and summary["averageLatency"] is None, "all-failed session must have null averageLatency")
    for key, metric in (("totalUplinkData", "uploadedBytes"), ("totalDownlinkData", "downloadedBytes")):
        expected = sum(f.get("metricsSnapshot", {}).get("networkStatus", {}).get(metric) or 0 for f in successes)
        check(summary.get(key) == expected, f"{key}: successful-payload sum mismatch")
    finish, start = metadata.get("finishTime"), metadata.get("startTime")
    duration = (finish - start) / 1000 if isinstance(finish, (float, int)) and isinstance(start, (float, int)) else 0
    if frames and duration > 0:
        check(math.isclose(summary.get("averageFps") or 0, len(successes) / duration, rel_tol=1e-5, abs_tol=1e-6), "averageFps must include whole session duration")
    return {"valid": not errors, "acquisitionId": metadata.get("acquisitionId"), "records": len(frames),
            "outcomes": dict(outcomes), "errors": errors}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", nargs="?", type=Path)
    parser.add_argument("--adb")
    parser.add_argument("--serial")
    parser.add_argument("--acquisition")
    args = parser.parse_args()
    if args.adb:
        if not args.serial or not re.fullmatch(r"[A-Za-z0-9_]+", args.acquisition or ""):
            parser.error("--serial and a valid --acquisition are required for ADB")

        def read(name):
            return subprocess.check_output([args.adb, "-s", args.serial, "exec-out", "run-as", "it.polito.ppemobile", "cat",
                f"files/exports/{args.acquisition}/{name}"], text=True, encoding="utf-8")
    else:
        if not args.folder:
            parser.error("provide an export directory or --adb")

        def read(name):
            return (args.folder / name).read_text(encoding="utf-8-sig")

    metadata, summary = json.loads(read("metadata.json")), json.loads(read("summary.json"))
    frames = [json.loads(line) for line in read("frames.jsonl").splitlines() if line.strip()]
    battery_samples = ([json.loads(line) for line in read("battery_samples.jsonl").splitlines() if line.strip()]
                       if metadata.get("schemaVersion") == 8 else None)
    report = validate(metadata, summary, frames, battery_samples)
    print(json.dumps(report, indent=2))
    raise SystemExit(0 if report["valid"] else 1)


if __name__ == "__main__":
    main()
