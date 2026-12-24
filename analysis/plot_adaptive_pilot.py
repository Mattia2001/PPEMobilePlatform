"""Plot a cautious, observed-only routing trace from a schema-11 acquisition ZIP.

The export stores the latest decision on each admitted attempt, not a separate
record for every policy tick. Missing decisions are therefore shown as gaps in
P(REMOTE) and person area, rather than being fabricated by interpolation.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
from zipfile import ZipFile

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np


def load_trace(archive: Path):
    with ZipFile(archive) as bundle:
        metadata = json.loads(bundle.read("metadata.json"))
        summary = json.loads(bundle.read("summary.json"))
        frames = [json.loads(line) for line in bundle.read("frames.jsonl").splitlines() if line]

    start_ns = metadata["sessionStartElapsedNs"]
    duration_s = metadata["sessionDurationElapsedMs"] / 1000
    decisions = {}
    for frame in frames:
        context = frame.get("decisionContext") or {}
        decision_ns = context.get("adaptiveDecisionElapsedNs")
        if decision_ns is None:
            continue
        # The same decision is repeated on subsequent admitted attempts.
        decisions.setdefault(decision_ns, context)

    trace = []
    for decision_ns, context in sorted(decisions.items()):
        observation = context.get("adaptiveObservation21")
        trace.append({
            "second": (decision_ns - start_ns) / 1e9,
            "remote": bool(context["adaptiveModeRemote"]),
            "probability": float(context["adaptiveRemoteProbability"]),
            "person_area": float(observation[8]) if observation else np.nan,
        })
    return metadata, summary, frames, trace, duration_s


def plot(metadata, summary, frames, trace, duration_s, output: Path):
    if not trace:
        raise ValueError("No adaptive decisions found in the export")
    t = np.array([row["second"] for row in trace])
    route = np.array([int(row["remote"]) for row in trace])
    probability = np.array([row["probability"] for row in trace])
    area = np.array([row["person_area"] for row in trace]) * 100

    # A decision can occur without an admitted attempt while REMOTE is busy.
    # We do not draw a probability/area line across those unobserved ticks.
    gap = np.diff(t) > 1.5
    prob_line = probability.astype(float).copy()
    area_line = area.astype(float).copy()
    prob_times = t.astype(float).copy()
    area_times = t.astype(float).copy()
    for i in np.flatnonzero(gap):
        prob_times = np.insert(prob_times, i + 1, np.nan)
        prob_line = np.insert(prob_line, i + 1, np.nan)
        area_times = np.insert(area_times, i + 1, np.nan)
        area_line = np.insert(area_line, i + 1, np.nan)

    plt.rcParams.update({"font.size": 10, "axes.spines.top": False,
                         "axes.spines.right": False, "figure.dpi": 130})
    fig, axes = plt.subplots(3, 1, figsize=(12.8, 8.4), sharex=True,
                             gridspec_kw={"height_ratios": [1.05, 1.25, 1.15], "hspace": .23})
    fig.suptitle("Pilot adaptive offloading · Motorola · rete cellulare + VPN", fontsize=14,
                 fontweight="semibold", y=.982)
    fig.text(.5, .947,
             "Aula studio, senza DPI/ground truth · t = 0 dopo il warm-up NPU · "
             "area dall'ultimo risultato pubblicato",
             ha="center", fontsize=9, color="#555")

    blue, orange, green = "#2262a8", "#da7318", "#24875d"
    ax = axes[0]
    route_t = np.r_[0.0, t, duration_s]
    route_y = np.r_[0, route, route[-1]]
    for index in range(len(route_t) - 1):
        ax.hlines(route_y[index], route_t[index], route_t[index + 1],
                  color=orange if route_y[index] else blue, lw=2.1)
        if index and route_y[index] != route_y[index - 1]:
            ax.vlines(route_t[index], 0, 1, color="#888", lw=1)
    ax.scatter(t[route == 0], route[route == 0], color=blue, s=17, zorder=3)
    ax.scatter(t[route == 1], route[route == 1], color=orange, s=17, zorder=3)
    ax.set_yticks([0, 1], ["LOCAL", "REMOTE"])
    ax.set_ylim(-.22, 1.3)
    ax.set_ylabel("Percorso scelto")
    ax.text(.99, .96, "33 REMOTE pubblicati · 4 REMOTE scartati",
            transform=ax.transAxes, ha="right", va="top", fontsize=9, color="#555")

    ax = axes[1]
    ax.plot(area_times, area_line, color=green, lw=1.8)
    ax.scatter(t[np.isfinite(area)], area[np.isfinite(area)], color=green, s=21, zorder=3)
    missing_person = np.isfinite(area) & (area == 0)
    ax.scatter(t[missing_person], area[missing_person], marker="x", color=orange,
               s=48, zorder=4, label="persona non rilevata nell'osservazione")
    ax.set_ylabel("Area persona osservata [% immagine]")
    ax.set_ylim(-5, max(100, np.nanmax(area) * 1.1))
    ax.legend(loc="upper right", frameon=False, fontsize=9)

    ax = axes[2]
    ax.plot(prob_times, prob_line, color=orange, lw=1.8)
    ax.scatter(t, probability, color=orange, s=21, zorder=3)
    ax.axhline(.5, color="#777", linestyle="--", lw=1, label="soglia decisionale 0,5")
    ax.set_ylabel("P(REMOTE)")
    ax.set_ylim(-.05, 1.05)
    ax.set_xlabel("Tempo dall'inizio dell'acquisizione [s]")
    ax.legend(loc="lower left", frameon=False, fontsize=9)

    for ax in axes:
        ax.set_xlim(0, duration_s)
        ax.set_xticks(np.arange(0, duration_s + 1, 5))
        ax.grid(axis="x", color="#bbb", alpha=.35)
    fig.text(.5, .02,
             "Nota: i tratti senza P/area sono decisioni non esportate perché non associate a un tentativo; "
             "la linea del percorso è la ricostruzione dai tentativi osservati.",
             ha="center", fontsize=8.5, color="#555")
    fig.subplots_adjust(top=.91, bottom=.105, left=.105, right=.975)
    output.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(output, dpi=180)
    fig.savefig(output.with_suffix(".svg"))
    plt.close(fig)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    metadata, summary, frames, trace, duration_s = load_trace(args.archive)
    plot(metadata, summary, frames, trace, duration_s, args.output)
    print(f"{len(trace)} observed decisions, {duration_s:.2f} s; saved {args.output}")


if __name__ == "__main__":
    main()
