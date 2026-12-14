# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy"]
# ///
"""Is a simulated phone moved, and does it measure, like a real one?

Puts a real calibration run beside a simulated one. Both are the folders the app's calibration
writes for a run (frames.csv, imu.csv, result.txt): on the phone under the app's files in
calibration/runs/<time>/, in the benchmark under out/<phone>/result/runs/<time>/.

    uv run compare_real.py real/pixel-9-pro-2026-11-17 out/phone-d

Writes out/<phone>/real.json, which page.py shows, and prints the table.
"""
import argparse
import csv
import glob
import json
import os

import numpy as np

BANDS = [(0, 2), (2, 5), (5, 15), (15, 50), (50, 200)]
MOVING = (6.0, 58.0)  # seconds into the moving part: past the still start and the setting in


def run_folder(folder):
    """The run's own folder: `folder` itself, or the one the benchmark wrote under it."""
    if os.path.exists(os.path.join(folder, "imu.csv")):
        return folder
    found = sorted(glob.glob(os.path.join(folder, "result", "runs", "*", "imu.csv")))
    if not found:
        raise SystemExit(f"no run in {folder}")
    return os.path.dirname(found[-1])


def band_rms(t, values, low, high):
    """RMS of what `values` (N, 3) hold between `low` and `high` Hz, all three axes together."""
    n = len(t)
    rate = (n - 1) / (t[-1] - t[0])
    even = t[0] + np.arange(n) / rate
    total = 0.0
    for i in range(values.shape[1]):
        x = np.interp(even, t, values[:, i])
        spectrum = np.fft.rfft(x - x.mean())
        f = np.fft.rfftfreq(n, 1 / rate)
        total += 2 * np.sum(np.abs(spectrum[(f >= low) & (f < high)]) ** 2) / n**2
    return float(np.sqrt(total))


def measure(folder):
    folder = run_folder(folder)
    imu = np.genfromtxt(os.path.join(folder, "imu.csv"), delimiter=",", skip_header=1)
    csv.field_size_limit(10**9)
    with open(os.path.join(folder, "frames.csv")) as f:
        frames = list(csv.DictReader(f))
    result = {}
    with open(os.path.join(folder, "result.txt")) as f:
        for line in f:
            key, _, value = line.strip().partition(" ")
            result[key] = value
    square = float(result["square_m"])
    start = int(frames[0]["frame_ns"])
    t = (imu[:, 0] - start) * 1e-9
    on = (t >= MOVING[0]) & (t < MOVING[1])
    gyro, accel = imu[on, 1:4], imu[on, 4:7]
    out = dict(
        imu_rate_hz=float((len(t) - 1) / (t[-1] - t[0])),
        gyro_rms=float(np.sqrt((gyro**2).sum(1).mean())),
        gyro_max=float(np.sqrt((gyro**2).sum(1)).max()),
        gyro_bands=[band_rms(t[on], gyro, *b) for b in BANDS],
        accel_bands=[band_rms(t[on], accel, *b) for b in BANDS],
    )
    # The frames: how many came, how fast the corners moved in the image, how far the board was.
    times = np.array([int(r["frame_ns"]) for r in frames]) * 1e-9
    speeds, distances, counts = [], [], []
    before = None
    for r, time in zip(frames, times):
        ids = [int(i) for i in r["ids"].split()]
        points = np.array(r["points"].split(), float).reshape(-1, 2)
        here = dict(zip(ids, points))
        counts.append(len(ids))
        pose = np.array(r["pose"].split(), float) if r["pose"] else None
        if pose is not None and len(pose) == 12:
            distances.append(float(np.linalg.norm(pose[9:])) * square)
        if before and 0 < time - before[0] < 0.05:
            common = [i for i in ids if i in before[1]]
            if common:
                moved = np.array([here[i] - before[1][i] for i in common])
                speeds.append(float(np.hypot(moved[:, 0], moved[:, 1]).mean() / (time - before[0])))
        before = (time, here)
    out.update(
        frames=len(frames),
        seconds=float(times[-1] - times[0]),
        exposure_ms=float(np.median([float(r["exposure_s"]) for r in frames]) * 1000),
        readout_reported_ms=float(frames[0]["readout_s"]) * 1000,
        corners_per_frame=float(np.mean(counts)),
        image_speed_median=float(np.median(speeds)),
        image_speed_p95=float(np.percentile(speeds, 95)),
        distance_cm=[float(np.percentile(distances, 2) * 100), float(np.percentile(distances, 98) * 100)],
        still_error_px=float(result["error_px"]),
        test_error_px=float(result["test_error_px"]),
    )
    for key in ("spline_reprojection_rms_px", "spline_gyro_rms", "spline_accel_rms"):
        out[key] = float(result[key]) if key in result else None
    return out


def rows(real, sim):
    def both(label, unit, get, digits):
        a, b = get(real), get(sim)
        return dict(label=label, unit=unit, real=None if a is None else round(a, digits), sim=None if b is None else round(b, digits))

    table = [
        both("Frames that reached the calibration in the minute", "", lambda m: m["frames"], 0),
        both("Exposure", "ms", lambda m: m["exposure_ms"], 1),
        both("Readout time the phone reports", "ms", lambda m: m["readout_reported_ms"], 1),
        both("IMU samples a second", "", lambda m: m["imu_rate_hz"], 0),
        both("Turning speed", "rad/s RMS", lambda m: m["gyro_rms"], 2),
        both("Fastest turning", "rad/s", lambda m: m["gyro_max"], 2),
        both("Corners' speed in the image, typical", "px/s", lambda m: m["image_speed_median"], 0),
        both("Corners' speed in the image, fast (95 % are slower)", "px/s", lambda m: m["image_speed_p95"], 0),
        both("Board from the camera, nearest", "cm", lambda m: m["distance_cm"][0], 0),
        both("Board from the camera, farthest", "cm", lambda m: m["distance_cm"][1], 0),
        both("Corners found in a frame", "", lambda m: m["corners_per_frame"], 1),
    ]
    for k, (low, high) in enumerate(BANDS):
        what = "the movement itself" if high <= 2 else "sensor noise" if low >= 50 else "the hand's shake"
        table.append(both(f"Gyroscope, {low} to {high} Hz ({what})", "rad/s RMS", lambda m, k=k: m["gyro_bands"][k], 4 if low >= 15 else 3))
    for k, (low, high) in enumerate(BANDS):
        table.append(both(f"Accelerometer, {low} to {high} Hz", "m/s² RMS", lambda m, k=k: m["accel_bands"][k], 3 if low >= 2 else 2))
    table += [
        both("Still views: how well the lens fits", "px", lambda m: m["still_error_px"], 2),
        both("Still views: error on the test views", "px", lambda m: m["test_error_px"], 2),
        both("Spline fit: corners left unexplained", "px RMS", lambda m: m["spline_reprojection_rms_px"], 2),
        both("Spline fit: gyroscope left unexplained", "rad/s RMS", lambda m: m["spline_gyro_rms"], 4),
        both("Spline fit: accelerometer left unexplained", "m/s² RMS", lambda m: m["spline_accel_rms"], 3),
    ]
    return table


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("real", help="a real run's folder")
    parser.add_argument("simulated", help="a simulated phone's folder, as in out/phone-d")
    parser.add_argument("--name", default=None, help="what to call the real run (default: its folder's name)")
    args = parser.parse_args()
    table = rows(measure(args.real), measure(args.simulated))
    name = args.name or os.path.basename(os.path.normpath(args.real))
    with open(os.path.join(args.simulated, "real.json"), "w") as f:
        json.dump(dict(real=name, rows=table), f, indent=1)
    print(f"| | {name} | simulated |\n|---|---|---|")
    for r in table:
        unit = f" ({r['unit']})" if r["unit"] else ""
        print(f"| {r['label']}{unit} | {r['real']} | {r['sim']} |")


if __name__ == "__main__":
    main()
