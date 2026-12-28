# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy", "opencv-python-headless"]
# ///
"""Scores what the app's calibration worked out for each simulated phone against what was
simulated, and writes the benchmark's results.

    uv run evaluate.py out-report     # every out-report/<run>/ with a result

A run is a phone's folder (`phone-2`), or another draw of its noise (`phone-2-draw-3`): the
draws of a phone are scored one by one and summed up as their mean and their worst.

Reads   <out>/<run>/result/result.json   what the app worked out (SimulatedPhoneTest)
        <out>/<run>/result/runs/*/       the app's own record of the run: the corners it found
        <out>/<run>/truth/               what was simulated
Writes  <out>/table.md: the tables for a report, errors only. A short one, one row a phone, and
        a full one, one row a run; each with its rows as LaTeX, to copy by hand;
        <out>/table.csv (the short table's numbers) and draws.csv (the full one's);
        <out>/results.md and results.json: every number, one column a phone.
"""

import argparse
import csv
import glob
import json
import math
import os
import re
import sys

import numpy as np

from sim import exp_so3, log_so3, project, rays

csv.field_size_limit(10**9)


def lens_of(result):
    """The lens the app found, as sim.py's lens models take it."""
    fx, fy, cx, cy = result["intrinsics"]
    d = result["distortion"]
    if result["distortion_model"] == "equidistant":
        return dict(model="equidistant", fx=fx, fy=fy, cx=cx, cy=cy, k1=d[0], k2=d[1], k3=d[2], k4=d[3])
    return dict(model="radtan", fx=fx, fy=fy, cx=cx, cy=cy, k1=d[0], k2=d[1], p1=d[2], p2=d[3])


def lens_error(found, true, width, height, shown=None):
    """How far apart the two lenses put the same ray in the image: RMS and largest, in pixels, over
    the whole image and over the part of it the board's corners were shown in (`shown`: their x, y)."""
    u, v = np.meshgrid(np.arange(8.0, width, 16.0), np.arange(8.0, height, 16.0))
    try:
        d = rays(found, u, v)
    except AssertionError:
        return None
    off = np.linalg.norm(project(true, d) - np.stack([u, v], -1), axis=-1)
    out = dict(rms_px=float(np.sqrt((off**2).mean())), max_px=float(off.max()))
    if shown is not None and len(shown):
        # Within a twentieth of the image's width of a corner of some view.
        near = np.zeros(u.shape, bool)
        for x, y in shown:
            near |= (u - x) ** 2 + (v - y) ** 2 < (0.05 * width) ** 2
        if near.any():
            out.update(shown_rms_px=float(np.sqrt((off[near] ** 2).mean())), shown_max_px=float(off[near].max()), shown_part=float(near.mean()))
    return out


def view_corners(run):
    """Every corner of the still views the app took: (N, 2)."""
    points = []
    with open(os.path.join(run, "views.csv")) as f:
        for row in csv.DictReader(f):
            points.append(np.array(row["points"].split(), float).reshape(-1, 2))
    return np.concatenate(points) if points else np.zeros((0, 2))


def detection_error(run, truth_dir):
    """How far the corners the app found in the moving frames lie from where they truly were: RMS in pixels, and how many."""
    truth = {}
    with open(os.path.join(truth_dir, "corners.csv")) as f:
        for row in csv.DictReader(f):
            if row["clip"] == "move":
                points = np.array(row["points"].split(), float).reshape(-1, 2)
                truth[int(row["time_ns"])] = dict(zip(map(int, row["ids"].split()), points))
    squares, count = 0.0, 0
    with open(os.path.join(run, "frames.csv")) as f:
        for row in csv.DictReader(f):
            true = truth.get(int(row["frame_ns"]))
            if true is None:
                continue
            points = np.array(row["points"].split(), float).reshape(-1, 2)
            for corner, point in zip(map(int, row["ids"].split()), points):
                if corner in true:
                    squares += float(((point - true[corner]) ** 2).sum())
                    count += 1
    return (math.sqrt(squares / count) if count else None), count


def imu_fit(fit, truth):
    """One fit's camera–IMU values against the truth."""
    if fit is None:
        return None
    t = np.array(fit["T_imu_camera"])
    true = np.array(truth["T_imu_camera"])
    r, r_true = t[:3, :3], true[:3, :3]
    # Where the IMU sits as seen from the camera: the terms the phones are described in.
    imu_in_camera = -r.T @ t[:3, 3]
    true_in_camera = np.array(truth["imu_in_camera_m"])
    out = dict(
        rotation_error_deg=float(np.degrees(np.linalg.norm(log_so3(r_true.T @ r)))),
        imu_in_camera_cm=(100 * imu_in_camera).tolist(),
        imu_in_camera_error_mm=(1000 * (imu_in_camera - true_in_camera)).tolist(),
        distance_error_mm=float(1000 * np.linalg.norm(imu_in_camera - true_in_camera)),
        time_offset_ms=1000 * fit["time_offset_s"],
        time_offset_error_ms=1000 * (fit["time_offset_s"] - truth["time_offset_s"]),
    )
    if "translation_std_m" in fit:
        out["translation_std_mm"] = [1000 * v for v in fit["translation_std_m"]]
        out["rotation_std_deg"] = fit["rotation_std_deg"]
        out["time_offset_std_ms"] = 1000 * fit["time_offset_std_s"]
        out["translation_observable"] = fit["translation_observable"]
        out["reprojection_rms_px"] = fit["reprojection_rms_px"]
        out["seconds"] = fit["seconds"]
        out["frames"], out["corners"] = fit["frames"], fit["corners"]
    return out


def evaluate(folder):
    with open(os.path.join(folder, "truth", "truth.json")) as f:
        truth = json.load(f)
    with open(os.path.join(folder, "result", "result.json")) as f:
        result = json.load(f)
    lens = truth["lens"]
    out = dict(
        phone=os.path.basename(os.path.normpath(folder)), group=re.sub(r"-draw-\d+$", "", os.path.basename(os.path.normpath(folder))), draw=truth["draw"],
        title=truth["title"], about=truth["about"], seed=truth["seed"], calibrated=result.get("calibrated", False),
        truth=dict(
            image=[truth["width"], truth["height"]], lens_model=lens["model"], intrinsics=[lens["fx"], lens["fy"], lens["cx"], lens["cy"]],
            distortion={k: lens[k] for k in ("k1", "k2", "p1", "p2", "k3", "k4") if k in lens},
            imu_in_camera_cm=[100 * v for v in truth["imu_in_camera_m"]], mounting_deg=float(np.degrees(np.linalg.norm(np.radians(truth["mounting_deg"])))),
            time_offset_ms=1000 * truth["time_offset_s"], readout_ms=1000 * truth["readout_s"],
            square_mm=truth["square_mm"], imu_rate_hz=truth["imu"]["rate_hz"], moving_gyro_rms=truth["moving_gyro_rms"],
            noise=bool(np.any(np.ravel(truth["imu"]["gyro_noise"]) != 0)),
        ),
    )
    if not out["calibrated"]:
        return out
    runs = sorted(glob.glob(os.path.join(folder, "result", "runs", "*")))
    lens_off = lens_error(lens_of(result), lens, truth["width"], truth["height"], view_corners(runs[-1]) if runs else None) or {}
    out["camera"] = dict(
        lens_model=result["distortion_model"], intrinsics=result["intrinsics"], distortion=result["distortion"],
        intrinsics_error_px=[a - b for a, b in zip(result["intrinsics"], out["truth"]["intrinsics"])],
        focal_error_percent=100 * (result["intrinsics"][0] / lens["fx"] - 1),
        lens_error_rms_px=lens_off.get("rms_px"), lens_error_max_px=lens_off.get("max_px"),
        lens_error_shown_rms_px=lens_off.get("shown_rms_px"), lens_error_shown_max_px=lens_off.get("shown_max_px"), shown_part=lens_off.get("shown_part"),
        views=result["views"], test_views=result["test_views"], error_px=result["error_px"], test_error_px=result["test_error_px"],
        still_frames=result["still_frames"],
    )
    if runs:
        rms, count = detection_error(runs[-1], os.path.join(folder, "truth"))
        out["corners"] = dict(error_rms_px=rms, count=count)
    # The app keeps the spline fit's values, its distance only where the motion pinned it down.
    out["spline"] = imu_fit(result["spline"], truth)
    out["distance_kept"] = bool(result["spline"] and result["spline"]["translation_observable"])
    out["imu_problem"] = result["imu_problem"] if result["spline"] is None else None
    # A lens centre that is off looks like the camera turned, and a fit turns the camera to make up
    # for it: how much of a turn the centre's error is, and each fit's rotation error without it.
    centre_turn = np.array([(result["intrinsics"][3] - lens["cy"]) / lens["fy"], -(result["intrinsics"][2] - lens["cx"]) / lens["fx"], 0.0])
    out["camera"]["centre_as_turn_deg"] = float(np.degrees(np.linalg.norm(centre_turn)))
    if out["spline"]:
        turn = log_so3(np.array(result["spline"]["T_imu_camera"])[:3, :3].T @ np.array(truth["T_imu_camera"])[:3, :3])
        out["spline"]["rotation_error_beyond_centre_deg"] = float(np.degrees(np.linalg.norm(np.ravel(turn) - centre_turn)))
    out["seconds"] = result["seconds"]
    return out


def fmt(v, digits=2):
    return "–" if v is None else f"{v:.{digits}f}"


def signed(v, digits):
    """With its sign, but a plain zero where it rounds to none."""
    text = f"{v:+.{digits}f}"
    return text if float(text) else f"{0:.{digits}f}"


def vec(v, digits=1):
    return "–" if v is None else "(" + ", ".join(f"{x:+.{digits}f}" for x in v) + ")"


def markdown(results):
    lines = ["# Calibration benchmark: simulated phones", ""]
    lines += [
        "Each phone was simulated being calibrated as the app asks; the app's own calibration code then",
        "worked from the frames and IMU samples alone. Below: what was simulated, what the app found.",
        "IMU positions are as seen from the camera: x right in the image, y down, z out of the lens.",
        "",
        "| | " + " | ".join(r["title"] for r in results) + " |",
        "|---|" + "---|" * len(results),
    ]

    def row(name, get):
        cells = []
        for r in results:
            try:
                cells.append(get(r))
            except (KeyError, TypeError):
                cells.append("–")
        lines.append(f"| {name} | " + " | ".join(cells) + " |")

    row("Phone", lambda r: r["about"])
    row("IMU noise", lambda r: ("yes" if r["truth"]["noise"] else "no") + (f", draw {r['draw']} (the other draws: table.md)" if r["truth"]["noise"] and r["phone"] == r["group"] and r.get("draws", 1) > 1 else ""))
    row("Views taken / tested on", lambda r: f"{r['camera']['views']} / {r['camera']['test_views']}")
    row("Lens model found (true)", lambda r: f"{r['camera']['lens_model']} ({r['truth']['lens_model']})")
    row("Focal length found (true), px", lambda r: f"{r['camera']['intrinsics'][0]:.1f} ({r['truth']['intrinsics'][0]:.1f}), {r['camera']['focal_error_percent']:+.2f} %")
    row("Optical centre off by, px", lambda r: vec(r["camera"]["intrinsics_error_px"][2:], 2))
    row("Lens off where the board was shown, px RMS (max)", lambda r: f"{fmt(r['camera']['lens_error_shown_rms_px'])} ({fmt(r['camera']['lens_error_shown_max_px'])}), {100 * r['camera']['shown_part']:.0f} % of the image")
    row("Lens off over the whole image, px RMS (max)", lambda r: f"{fmt(r['camera']['lens_error_rms_px'])} ({fmt(r['camera']['lens_error_max_px'])})")
    row("Reprojection error on test views, px", lambda r: fmt(r["camera"]["test_error_px"], 3))
    row("Corners found while moving off by, px RMS", lambda r: fmt(r["corners"]["error_rms_px"], 3))
    row("**IMU from camera, true, cm**", lambda r: vec(r["truth"]["imu_in_camera_cm"], 2))
    row("**IMU from camera, found, cm**", lambda r: vec(r["spline"]["imu_in_camera_cm"], 2))
    row("Off by, mm (the fit's own ± 1σ)", lambda r: f"{vec(r['spline']['imu_in_camera_error_mm'])} (± {', '.join(fmt(v, 1) for v in r['spline']['translation_std_mm'])})")
    row("Distance kept by the app", lambda r: "yes" if r["distance_kept"] else "no")
    row("Rotation off by, ° (lens mounted this far off nominal)", lambda r: f"{fmt(r['spline']['rotation_error_deg'], 3)} ({fmt(r['truth']['mounting_deg'], 2)})")
    row("Time offset found (true), ms", lambda r: f"{fmt(r['spline']['time_offset_ms'])} ({fmt(r['truth']['time_offset_ms'])})")
    row("Fit time on this computer, s", lambda r: fmt(r["spline"]["seconds"], 0))
    return "\n".join(lines) + "\n"


TABLE_NOTE = """Every number is an error: what the app's calibration found against what was simulated.
Focal length: of fx. IMU position: the distance between where the IMU was found and where it
is. Rotation: the angle between the camera-to-IMU rotation found and the true one. Time offset:
against the offset between the two clocks that was simulated. Optical centre: the distance
between the centre found and the true one. Lens: how far apart the lens found and the true lens
put the same ray in the picture, RMS over the part of the picture the board's corners were
shown in."""

DRAWS_NOTE = """A phone with IMU noise is calibrated once per draw of the noise. The short table gives the
mean of the draws and, in brackets, the worst of them (the one furthest from zero). One number
means one run, or draws that all gave it: the pictures have no noise, so the lens found is the
same in every draw."""


def grouped(results):
    """The runs by phone, each phone's draws in order: {group: [runs]}."""
    out = {}
    for r in sorted(results, key=lambda r: r["draw"]):
        out.setdefault(r["group"], []).append(r)
    return {g: out[g] for g in dict.fromkeys(r["group"] for r in results)}


def spread(values, digits, sign=False):
    """Several draws' values as text: their mean and, in brackets, the one furthest from zero.
    One number where there is one run, or where the draws agree to the digits shown."""
    values = [v for v in values if v is not None]
    if not values:
        return "–"
    show = (lambda v: signed(v, digits)) if sign else (lambda v: f"{v:.{digits}f}")
    if len({show(v) for v in values}) == 1:
        return show(values[0])
    return f"{show(float(np.mean(values)))} ({show(max(values, key=abs))})"


def shutter(truth):
    return f"{truth['readout_ms']:.1f} ms" if truth["readout_ms"] else "no"


# OpenCV's two lens models, by name: the ordinary one and the fisheye one.
LENS_NAMES = {"radtan": "radial-tangential", "equidistant": "fisheye"}
SHORT_HEAD = ["Phone", "Lens model", "Rolling shutter", "IMU noise", "Focal length (%)", "IMU position (mm)", "Rotation (°)", "Time offset (ms)"]
FULL_HEAD = ["Phone", "Draw", "Rolling shutter", "IMU noise", "Lens found (true)", "Focal length (%)", "Optical centre (px)", "Lens (px RMS)", "IMU position (mm)", "Rotation (°)", "Time offset (ms)"]


def short_rows(results):
    """One row a phone: what it is, and its errors, over its draws."""
    rows = []
    for runs in grouped(results).values():
        t = runs[0]["truth"]
        cameras = [r["camera"] for r in runs if r.get("camera")]
        fits = [r["spline"] for r in runs if r.get("spline")]
        rows.append([
            runs[0]["title"], LENS_NAMES.get(t["lens_model"], t["lens_model"]), shutter(t), "yes" if t["noise"] else "no",
            spread([c["focal_error_percent"] for c in cameras], 3, sign=True),
            spread([s["distance_error_mm"] for s in fits], 2),
            spread([s["rotation_error_deg"] for s in fits], 3),
            spread([s["time_offset_error_ms"] for s in fits], 3, sign=True),
        ])
    return rows


def full_rows(results):
    """One row a run: every error, signed where a sign means something."""
    rows = []
    for runs in grouped(results).values():
        for r in runs:
            t, c, s = r["truth"], r.get("camera"), r.get("spline")
            rows.append([
                r["title"], str(r["draw"]) if len(runs) > 1 else "–", shutter(t), "yes" if t["noise"] else "no",
                f"{c['lens_model']} ({t['lens_model']})" if c else "–",
                signed(c["focal_error_percent"], 3) if c else "–",
                fmt(math.hypot(*c["intrinsics_error_px"][2:]), 2) if c else "–",
                fmt(c["lens_error_shown_rms_px"], 2) if c else "–",
                fmt(s["distance_error_mm"], 2) if s else "–",
                fmt(s["rotation_error_deg"], 3) if s else "–",
                signed(s["time_offset_error_ms"], 3) if s else "–",
            ])
    return rows


def as_markdown(head, rows):
    return ["| " + " | ".join(head) + " |", "|---|" + "---|" * (len(head) - 1)] + ["| " + " | ".join(row) + " |" for row in rows]


def as_latex(rows):
    return ["```latex"] + [" & ".join(cell.replace("–", "--") for cell in row) + r" \\" for row in rows] + ["```"]


def table(results):
    """The tables for a report, as Markdown, each with its rows as LaTeX below."""
    short, full = short_rows(results), full_rows(results)
    lines = ["# Calibration benchmark: errors on simulated phones", "", "## The short table: one row a phone", ""]
    lines += as_markdown(SHORT_HEAD, short)
    lines += ["", TABLE_NOTE, "", DRAWS_NOTE, "", "Its rows as LaTeX, to copy into a table by hand:", ""] + as_latex(short)
    lines += ["", "## The full table: one row a run", ""]
    lines += as_markdown(FULL_HEAD, full)
    lines += ["", "Its rows as LaTeX:", ""] + as_latex(full) + [""]
    return "\n".join(lines)


def table_csv(results):
    """The short table's numbers: per phone, the mean and the worst of its draws."""
    head = ["phone", "lens_model", "rolling_shutter_readout_ms", "imu_noise", "draws"]
    kinds = ["focal_error_percent", "imu_position_error_mm", "rotation_error_deg", "time_offset_error_ms"]
    head += [f"{k}_{what}" for k in kinds for what in ("mean", "worst")]
    lines = [",".join(head)]
    for runs in grouped(results).values():
        t = runs[0]["truth"]
        cameras = [r["camera"] for r in runs if r.get("camera")]
        fits = [r["spline"] for r in runs if r.get("spline")]
        columns = [
            [c["focal_error_percent"] for c in cameras], [s["distance_error_mm"] for s in fits],
            [s["rotation_error_deg"] for s in fits], [s["time_offset_error_ms"] for s in fits],
        ]
        values = [runs[0]["title"], t["lens_model"], f"{t['readout_ms']:g}", "yes" if t["noise"] else "no", str(len(runs))]
        for column in columns:
            values += [f"{np.mean(column):.5f}", f"{max(column, key=abs):.5f}"] if column else ["", ""]
        lines.append(",".join(values))
    return "\n".join(lines) + "\n"


def draws_csv(results):
    """The full table's numbers: one row a run."""
    head = ["phone", "draw", "lens_model_found", "rolling_shutter_readout_ms", "imu_noise", "focal_error_percent", "centre_error_px", "lens_error_shown_rms_px", "imu_position_error_mm", "rotation_error_deg", "time_offset_error_ms"]
    lines = [",".join(head)]
    for runs in grouped(results).values():
        for r in runs:
            t, c, s = r["truth"], r.get("camera"), r.get("spline")
            values = [
                r["title"], str(r["draw"]), c and c["lens_model"], f"{t['readout_ms']:g}", "yes" if t["noise"] else "no",
                c and f"{c['focal_error_percent']:.5f}", c and f"{math.hypot(*c['intrinsics_error_px'][2:]):.4f}", c and f"{c['lens_error_shown_rms_px']:.4f}",
                s and f"{s['distance_error_mm']:.4f}", s and f"{s['rotation_error_deg']:.5f}", s and f"{s['time_offset_error_ms']:.5f}",
            ]
            lines.append(",".join(v or "" for v in values))
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("out")
    parser.add_argument("--tables-only", action="store_true", help="print the tables alone, not every number (results.md has them)")
    args = parser.parse_args()
    folders = sorted(d for d in glob.glob(os.path.join(args.out, "*")) if os.path.exists(os.path.join(d, "result", "result.json")))
    if not folders:
        sys.exit(f"no results under {args.out}")
    results = sorted((evaluate(d) for d in folders), key=lambda r: (r["group"], r["draw"]))
    with open(os.path.join(args.out, "results.json"), "w") as f:
        json.dump(results, f, indent=1)
    # Every number of each phone's first draw; the other draws are in the full table.
    firsts = [dict(runs[0], draws=len(runs)) for runs in grouped(results).values()]
    text = markdown(firsts)
    with open(os.path.join(args.out, "results.md"), "w") as f:
        f.write(text)
    tables = table(results)
    with open(os.path.join(args.out, "table.md"), "w") as f:
        f.write(tables)
    with open(os.path.join(args.out, "table.csv"), "w") as f:
        f.write(table_csv(results))
    with open(os.path.join(args.out, "draws.csv"), "w") as f:
        f.write(draws_csv(results))
    if not args.tables_only:
        print(text)
    print(tables)


if __name__ == "__main__":
    main()
