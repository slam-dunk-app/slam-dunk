# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy", "opencv-python-headless"]
# ///
"""Scores what the app's calibration worked out for each simulated phone against what was
simulated, and writes the benchmark's results.

    uv run evaluate.py out            # every out/<phone>/ with a result
    uv run evaluate.py out --tex ../../slam_smartphone_report/sections/calibration-benchmark.tex

Reads   out/<phone>/result/result.json   what the app worked out (SimulatedPhoneTest)
        out/<phone>/result/runs/*/       the app's own record of the run: the corners it found
        out/<phone>/truth/               what was simulated
Writes  out/results.json, out/results.md and, with --tex, a table for the report.
"""

import argparse
import csv
import glob
import json
import math
import os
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


def expected_time_offset(truth):
    """The time offset in the app's terms. The app places a frame by its middle row, which it
    reaches with the readout time the phone reports (as Kalibr does); so the offset it should find
    is the clocks' offset plus half of what the reported readout time is off by."""
    return truth["time_offset_s"] + (truth["readout_s"] - truth["reported_readout_s"]) / 2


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
        time_offset_error_ms=1000 * (fit["time_offset_s"] - expected_time_offset(truth)),
    )
    if "translation_std_m" in fit:
        out["translation_std_mm"] = [1000 * v for v in fit["translation_std_m"]]
        out["rotation_std_deg"] = fit["rotation_std_deg"]
        out["time_offset_std_ms"] = 1000 * fit["time_offset_std_s"]
        out["translation_observable"] = fit["translation_observable"]
        out["reprojection_rms_px"] = fit["reprojection_rms_px"]
        out["seconds"] = fit["seconds"]
        out["frames"], out["corners"] = fit["frames"], fit["corners"]
        line = fit.get("extras", {}).get("line_delay_s")
        if line is not None:
            out["readout_ms"] = 1000 * line * truth["height"]
            out["readout_error_ms"] = 1000 * (line * truth["height"] - truth["readout_s"])
    return out


def evaluate(folder):
    with open(os.path.join(folder, "truth", "truth.json")) as f:
        truth = json.load(f)
    with open(os.path.join(folder, "result", "result.json")) as f:
        result = json.load(f)
    lens = truth["lens"]
    out = dict(
        phone=os.path.basename(os.path.normpath(folder)), control=truth.get("control", False), imu_noise=truth.get("imu_noise"),
        harder=truth.get("harder", []), title=truth["title"] + (f", IMU noise × {truth['imu_noise']:g}" if truth.get("imu_noise") else ""), about=truth["about"], seed=truth["seed"], calibrated=result.get("calibrated", False),
        truth=dict(
            image=[truth["width"], truth["height"]], lens_model=lens["model"], intrinsics=[lens["fx"], lens["fy"], lens["cx"], lens["cy"]],
            distortion={k: lens[k] for k in ("k1", "k2", "p1", "p2", "k3", "k4") if k in lens},
            imu_in_camera_cm=[100 * v for v in truth["imu_in_camera_m"]], mounting_deg=float(np.degrees(np.linalg.norm(np.radians(truth["mounting_deg"])))),
            time_offset_ms=1000 * truth["time_offset_s"], time_offset_expected_ms=1000 * expected_time_offset(truth), readout_ms=1000 * truth["readout_s"], reported_readout_ms=1000 * truth["reported_readout_s"],
            square_mm=truth["square_mm"], imu_rate_hz=truth["imu"]["rate_hz"], moving_gyro_rms=truth["moving_gyro_rms"],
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
    out["kept"] = imu_fit(dict(T_imu_camera=result["T_imu_camera"], time_offset_s=result["time_offset_s"]), truth) if result["T_imu_camera"] else None
    out["distance_kept"] = result["distance_measured"]
    out["imu_problem"] = result["imu_problem"]
    out["kalibr"] = imu_fit(result["kalibr"], truth)
    out["spline"] = imu_fit(result["spline"], truth)
    out["pose_fit"] = imu_fit(result["pose_fit"], truth)
    # A lens centre that is off looks like the camera turned, and a fit turns the camera to make up
    # for it: how much of a turn the centre's error is, and each fit's rotation error without it.
    centre_turn = np.array([(result["intrinsics"][3] - lens["cy"]) / lens["fy"], -(result["intrinsics"][2] - lens["cx"]) / lens["fx"], 0.0])
    out["camera"]["centre_as_turn_deg"] = float(np.degrees(np.linalg.norm(centre_turn)))
    for key in ("kalibr", "spline", "pose_fit"):
        if out[key]:
            turn = log_so3(np.array(result[key]["T_imu_camera"])[:3, :3].T @ np.array(truth["T_imu_camera"])[:3, :3])
            out[key]["rotation_error_beyond_centre_deg"] = float(np.degrees(np.linalg.norm(np.ravel(turn) - centre_turn)))
    out["seconds"] = result["seconds"]
    return out


def fmt(v, digits=2):
    return "–" if v is None else f"{v:.{digits}f}"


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
    row("Views taken / tested on", lambda r: f"{r['camera']['views']} / {r['camera']['test_views']}")
    row("Lens model found (true)", lambda r: f"{r['camera']['lens_model']} ({r['truth']['lens_model']})")
    row("Focal length found (true), px", lambda r: f"{r['camera']['intrinsics'][0]:.1f} ({r['truth']['intrinsics'][0]:.1f}), {r['camera']['focal_error_percent']:+.2f} %")
    row("Optical centre off by, px", lambda r: vec(r["camera"]["intrinsics_error_px"][2:], 2))
    row("Lens off where the board was shown, px RMS (max)", lambda r: f"{fmt(r['camera']['lens_error_shown_rms_px'])} ({fmt(r['camera']['lens_error_shown_max_px'])}), {100 * r['camera']['shown_part']:.0f} % of the image")
    row("Lens off over the whole image, px RMS (max)", lambda r: f"{fmt(r['camera']['lens_error_rms_px'])} ({fmt(r['camera']['lens_error_max_px'])})")
    row("Reprojection error on test views, px", lambda r: fmt(r["camera"]["test_error_px"], 3))
    row("Corners found while moving off by, px RMS", lambda r: fmt(r["corners"]["error_rms_px"], 3))
    row("**IMU from camera, true, cm**", lambda r: vec(r["truth"]["imu_in_camera_cm"], 2))
    row("**IMU from camera, found, cm**", lambda r: vec(r["kalibr"]["imu_in_camera_cm"], 2))
    row("Off by, mm (the fit's own ± 1σ)", lambda r: f"{vec(r['kalibr']['imu_in_camera_error_mm'])} (± {', '.join(fmt(v, 1) for v in r['kalibr']['translation_std_mm'])})")
    row("Distance kept by the app", lambda r: "yes" if r["distance_kept"] else "no")
    row("Rotation off by, ° (lens mounted this far off nominal)", lambda r: f"{fmt(r['kalibr']['rotation_error_deg'], 3)} ({fmt(r['truth']['mounting_deg'], 2)})")
    row("Time offset found (expected; clocks alone), ms", lambda r: f"{fmt(r['kalibr']['time_offset_ms'])} ({fmt(r['truth']['time_offset_expected_ms'])}; {fmt(r['truth']['time_offset_ms'])})")
    row("Readout time found (true; phone reported), ms", lambda r: f"{fmt(r['kalibr']['readout_ms'])} ({fmt(r['truth']['readout_ms'])}; {fmt(r['truth']['reported_readout_ms'])})")
    row("Fit time on this computer, s", lambda r: fmt(r["kalibr"]["seconds"], 0))
    row("Spline fit: IMU off by, mm; rotation, °; offset, ms", lambda r: f"{fmt(r['spline']['distance_error_mm'], 1)}; {fmt(r['spline']['rotation_error_deg'], 3)}; {fmt(r['spline']['time_offset_error_ms'])}")
    row("Pose fit: rotation off by, °; offset, ms", lambda r: f"{fmt(r['pose_fit']['rotation_error_deg'], 3)}; {fmt(r['pose_fit']['time_offset_error_ms'])}")
    return "\n".join(lines) + "\n"


def tex(results):
    def cells(get):
        out = []
        for r in results:
            try:
                out.append(get(r))
            except (KeyError, TypeError):
                out.append("--")
        return " & ".join(out) + r" \\"

    def triple(v, digits):
        return "$(" + ",\\,".join(f"{x:+.{digits}f}" for x in v) + ")$"

    return "\n".join(
        [
            "% Written by calibration_sim/evaluate.py in the code repository. Don't edit by hand: rerun it.",
            r"\begin{tabular}{l" + "c" * len(results) + "}",
            r"  \toprule",
            "   & " + " & ".join(r["title"] for r in results) + r" \\",
            r"  \midrule",
            "  Focal length error (\\si{\\percent}) & " + cells(lambda r: f"{r['camera']['focal_error_percent']:+.2f}"),
            "  Lens error where the board was shown, RMS (px) & " + cells(lambda r: fmt(r["camera"]["lens_error_shown_rms_px"])),
            "  Test reprojection error (px) & " + cells(lambda r: fmt(r["camera"]["test_error_px"])),
            r"  \midrule",
            "  IMU from camera, true (cm) & " + cells(lambda r: triple(r["truth"]["imu_in_camera_cm"], 2)),
            "  IMU from camera, found (cm) & " + cells(lambda r: triple(r["kalibr"]["imu_in_camera_cm"], 2)),
            "  Position error (mm) & " + cells(lambda r: fmt(r["kalibr"]["distance_error_mm"], 1)),
            "  Rotation error (\\si{\\degree}) & " + cells(lambda r: fmt(r["kalibr"]["rotation_error_deg"], 3)),
            "  Time offset error (ms) & " + cells(lambda r: f"{r['kalibr']['time_offset_error_ms']:+.2f}"),
            "  Readout time error (ms) & " + cells(lambda r: f"{r['kalibr']['readout_error_ms']:+.2f}"),
            r"  \bottomrule",
            r"\end{tabular}",
            "",
        ]
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("out")
    parser.add_argument("--tex", default=None, help="also write the table for the report here")
    args = parser.parse_args()
    folders = sorted(d for d in glob.glob(os.path.join(args.out, "*")) if os.path.exists(os.path.join(d, "result", "result.json")))
    if not folders:
        sys.exit(f"no results under {args.out}")
    # The phones first, then the same phones with more IMU noise, then the controls.
    results = sorted((evaluate(d) for d in folders), key=lambda r: (r["control"], r["imu_noise"] is not None, r["imu_noise"] or 0, r["phone"]))
    with open(os.path.join(args.out, "results.json"), "w") as f:
        json.dump(results, f, indent=1)
    text = markdown(results)
    with open(os.path.join(args.out, "results.md"), "w") as f:
        f.write(text)
    if args.tex:
        with open(args.tex, "w") as f:
            f.write(tex(results))
    print(text)


if __name__ == "__main__":
    main()
