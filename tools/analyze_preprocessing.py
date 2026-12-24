"""Summarize schema-5/6 local preprocessing from frames.jsonl or an export ZIP.

Usage: python tools/analyze_preprocessing.py PATH_TO_FRAMES_JSONL_OR_ZIP
"""
import argparse
from collections import Counter
from io import BytesIO
import json
import math
from pathlib import Path
import re
import statistics
import subprocess
from zipfile import ZipFile

from validate_acquisition_export import validate


STAGES = (
    "localBitmapConversion", "localRotation", "localLetterbox",
    "localGeometryTransform", "localPixelRead", "localTensorWrite", "localPreprocess",
    "localInvoke", "localPostprocess", "admissionToPublication",
)


def percentile(values, percent):
    ordered = sorted(values)
    position = (len(ordered) - 1) * percent / 100
    lower = math.floor(position)
    upper = math.ceil(position)
    return ordered[lower] + (ordered[upper] - ordered[lower]) * (position - lower)


def summarize(path=None, archive_bytes=None):
    if archive_bytes is not None or path.suffix.lower() == ".zip":
        with ZipFile(BytesIO(archive_bytes) if archive_bytes is not None else path) as archive:
            raw = archive.read("frames.jsonl").decode("utf-8-sig")
            metadata = json.loads(archive.read("metadata.json"))
            summary = json.loads(archive.read("summary.json"))
    else:
        raw = path.read_text(encoding="utf-8-sig")
        metadata = summary = None
    rows = [json.loads(line) for line in raw.splitlines() if line.strip()]
    if metadata is not None:
        report = validate(metadata, summary, rows)
        if not report["valid"]:
            raise ValueError(f"Invalid export: {report['errors']}")
        elapsed_s = (metadata["finishTime"] - metadata["startTime"]) / 1000
        config = metadata["configuration"]
        print(f"Export valid; schema {metadata['schemaVersion']}; session {elapsed_s:.1f}s; "
              f"model={config.get('localModel')} quantization={config.get('localQuantization')} "
              f"accelerator={config.get('localAcceleration')} analysis={config.get('videoQuality')}")
    local = [row for row in rows if row.get("processingSegment") == "LOCAL" and row.get("outcome") == "SUCCESS"]
    if not local:
        raise ValueError("No successful local frame records")
    if any(row.get("schemaVersion", 0) < 5 for row in local):
        raise ValueError("Requires schema 5 local records")
    print(f"Records: {len(rows)}; successful local: {len(local)}; outcomes: "
          f"{dict(Counter(row.get('outcome') for row in rows))}")
    print("Model/accelerator/artifact SHA and frame size:")
    combinations = Counter((
        (row.get("detectionResult") or {}).get("localExecution", {}).get("configuredBackend"),
        (row.get("detectionResult") or {}).get("localExecution", {}).get("modelSha256"),
        (row.get("detectionResult") or {}).get("frameWidth"),
        (row.get("detectionResult") or {}).get("frameHeight"),
    ) for row in local)
    for combination, count in combinations.items():
        print(f"  {count}: {combination}")
    if len(combinations) > 1:
        print("WARNING: mixed configurations; inspect separately before comparison")
    print(f"{'stage':<28} {'n':>6} {'mean':>9} {'p50':>9} {'p95':>9} {'max':>9} ms")
    for stage in STAGES:
        values = [(row.get("timingTrace") or {}).get("stageDurationsMs", {}).get(stage) for row in local]
        values = [value for value in values if isinstance(value, (int, float)) and math.isfinite(value)]
        if values:
            print(f"{stage:<28} {len(values):>6} {statistics.mean(values):>9.2f} "
                  f"{percentile(values, 50):>9.2f} {percentile(values, 95):>9.2f} {max(values):>9.2f}")
    print("Three equal frame-count periods (p50 ms):")
    for index in range(3):
        period = local[len(local) * index // 3:len(local) * (index + 1) // 3]
        medians = {}
        for stage in ("localTensorWrite", "localRotation", "localPreprocess",
                      "localInvoke", "admissionToPublication"):
            values = [(row.get("timingTrace") or {}).get("stageDurationsMs", {}).get(stage) for row in period]
            values = [value for value in values if isinstance(value, (int, float))]
            medians[stage] = round(statistics.median(values), 2) if values else None
        battery = [row.get("metricsSnapshot", {}).get("batteryTemperature") for row in period]
        battery = [value for value in battery if isinstance(value, (int, float))]
        temperature_range = (battery[0], battery[-1]) if battery else None
        print(f"  {index + 1}: frames={len(period)} p50={medians} "
              f"battery_temp_first_last={temperature_range}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frames_jsonl", type=Path, nargs="?")
    parser.add_argument("--adb")
    parser.add_argument("--serial")
    parser.add_argument("--acquisition")
    args = parser.parse_args()
    if args.adb:
        if not args.serial or not re.fullmatch(r"[A-Za-z0-9_]+", args.acquisition or ""):
            parser.error("--adb requires --serial and a valid --acquisition")
        archive_bytes = subprocess.check_output([
            args.adb, "-s", args.serial, "exec-out", "run-as", "it.polito.ppemobile",
            "cat", f"files/exports/{args.acquisition}.zip",
        ])
        summarize(archive_bytes=archive_bytes)
    elif args.frames_jsonl:
        summarize(path=args.frames_jsonl)
    else:
        parser.error("provide frames.jsonl/ZIP, or --adb/--serial/--acquisition")
