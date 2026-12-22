#!/usr/bin/env python3
"""Summarize and compare recorded SLAM Dunk backend runs.

Pure math/TUM helpers can be imported and tested without ROS 2. Reading MCAP
bags lazily imports ``rosbag2_py`` and ``rclpy.serialization`` (available inside
the SLAM Dunk backend Docker image).
"""

from __future__ import annotations

import argparse
import json
import math
import struct
import sys
from pathlib import Path
from typing import Any

import numpy as np


# --- TUM trajectory I/O -------------------------------------------------------


def write_tum_trajectory(
    path: Path,
    stamps_s: np.ndarray,
    positions: np.ndarray,
    quats: np.ndarray,
) -> None:
    """Write a trajectory in TUM format: ``timestamp tx ty tz qx qy qz qw``."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for t, p, q in zip(stamps_s, positions, quats):
            f.write(
                f"{float(t):.9f} "
                f"{float(p[0]):.6f} {float(p[1]):.6f} {float(p[2]):.6f} "
                f"{float(q[0]):.6f} {float(q[1]):.6f} {float(q[2]):.6f} {float(q[3]):.6f}\n"
            )


def read_tum_trajectory(path: Path) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Read a TUM trajectory file into ``(stamps_s, positions[N,3], quats[N,4])``."""
    stamps: list[float] = []
    positions: list[list[float]] = []
    quats: list[list[float]] = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) < 8:
            continue
        stamps.append(float(parts[0]))
        positions.append([float(parts[1]), float(parts[2]), float(parts[3])])
        quats.append([float(parts[4]), float(parts[5]), float(parts[6]), float(parts[7])])
    if not stamps:
        return (
            np.empty((0,), dtype=np.float64),
            np.empty((0, 3), dtype=np.float64),
            np.empty((0, 4), dtype=np.float64),
        )
    return (
        np.asarray(stamps, dtype=np.float64),
        np.asarray(positions, dtype=np.float64),
        np.asarray(quats, dtype=np.float64),
    )


# --- Alignment & metrics ------------------------------------------------------


def umeyama_alignment(
    src: np.ndarray,
    dst: np.ndarray,
    with_scale: bool = False,
) -> tuple[float, np.ndarray, np.ndarray]:
    """Compute optimal ``s, R, t`` minimizing ``||s * (R @ src_i) + t - dst_i||^2``.

    Uses Shinji Umeyama's closed-form SVD method (1991) with ``det(R) = +1``.
    ``src`` and ``dst`` have shape ``(N, 3)`` with ``N >= 3``.
    """
    src = np.asarray(src, dtype=np.float64)
    dst = np.asarray(dst, dtype=np.float64)
    if src.shape != dst.shape or src.ndim != 2 or src.shape[1] != 3:
        raise ValueError(f"Expected matching (N, 3) arrays, got {src.shape} and {dst.shape}.")
    n = src.shape[0]
    if n < 3:
        raise ValueError(f"Need at least 3 correspondences for Umeyama alignment, got {n}.")

    mu_src = src.mean(axis=0)
    mu_dst = dst.mean(axis=0)
    src_c = src - mu_src
    dst_c = dst - mu_dst

    cov = (dst_c.T @ src_c) / float(n)
    u, d, vt = np.linalg.svd(cov)

    s_diag = np.ones(3, dtype=np.float64)
    if np.linalg.det(u) * np.linalg.det(vt) < 0.0:
        s_diag[2] = -1.0

    r = u @ np.diag(s_diag) @ vt
    if with_scale:
        var_src = float(np.sum(src_c * src_c) / float(n))
        if var_src <= 1e-15:
            scale = 1.0
        else:
            scale = float(np.sum(d * s_diag) / var_src)
    else:
        scale = 1.0

    t = mu_dst - scale * (r @ mu_src)
    return scale, r, t


def match_timestamps(
    t_a: np.ndarray,
    t_b: np.ndarray,
    max_diff_s: float = 0.05,
) -> tuple[np.ndarray, np.ndarray]:
    """Greedy unique nearest-neighbor matching between two sorted timestamp arrays."""
    t_a = np.asarray(t_a, dtype=np.float64)
    t_b = np.asarray(t_b, dtype=np.float64)
    if len(t_a) == 0 or len(t_b) == 0:
        return np.empty((0,), dtype=np.int64), np.empty((0,), dtype=np.int64)

    pairs: list[tuple[float, int, int]] = []
    j = 0
    for i, ta in enumerate(t_a):
        while j + 1 < len(t_b) and abs(t_b[j + 1] - ta) <= abs(t_b[j] - ta):
            j += 1
        diff = abs(float(t_b[j] - ta))
        if diff <= max_diff_s:
            pairs.append((diff, i, j))
        # Also consider left neighbor if closer to another pair
        if j > 0:
            diff_l = abs(float(t_b[j - 1] - ta))
            if diff_l <= max_diff_s:
                pairs.append((diff_l, i, j - 1))

    pairs.sort(key=lambda item: item[0])
    used_a: set[int] = set()
    used_b: set[int] = set()
    matched: list[tuple[int, int]] = []
    for _, i, k in pairs:
        if i in used_a or k in used_b:
            continue
        used_a.add(i)
        used_b.add(k)
        matched.append((i, k))

    matched.sort(key=lambda pair: pair[0])
    if not matched:
        return np.empty((0,), dtype=np.int64), np.empty((0,), dtype=np.int64)
    idx_a = np.asarray([p[0] for p in matched], dtype=np.int64)
    idx_b = np.asarray([p[1] for p in matched], dtype=np.int64)
    return idx_a, idx_b


def compute_ate(
    t_a: np.ndarray,
    pos_a: np.ndarray,
    t_b: np.ndarray,
    pos_b: np.ndarray,
    *,
    with_scale: bool = False,
    max_diff_s: float = 0.05,
) -> dict[str, Any]:
    """Align trajectory ``b`` onto ``a`` and compute translational ATE statistics."""
    idx_a, idx_b = match_timestamps(t_a, t_b, max_diff_s=max_diff_s)
    if len(idx_a) < 3:
        return {
            "matched": int(len(idx_a)),
            "with_scale": bool(with_scale),
            "scale": None,
            "rmse_m": None,
            "mean_m": None,
            "median_m": None,
            "max_m": None,
        }

    dst = pos_a[idx_a]
    src = pos_b[idx_b]
    scale, r, t = umeyama_alignment(src, dst, with_scale=with_scale)
    aligned = scale * (src @ r.T) + t
    errs = np.linalg.norm(aligned - dst, axis=1)
    return {
        "matched": int(len(idx_a)),
        "with_scale": bool(with_scale),
        "scale": float(scale),
        "rmse_m": float(np.sqrt(np.mean(errs * errs))),
        "mean_m": float(np.mean(errs)),
        "median_m": float(np.median(errs)),
        "max_m": float(np.max(errs)),
    }


def compute_rpe(
    t_a: np.ndarray,
    pos_a: np.ndarray,
    t_b: np.ndarray,
    pos_b: np.ndarray,
    *,
    delta_s: float = 1.0,
    max_diff_s: float = 0.05,
    with_scale: bool = False,
) -> dict[str, Any]:
    """Compute translational RPE over ``delta_s`` intervals after alignment."""
    idx_a, idx_b = match_timestamps(t_a, t_b, max_diff_s=max_diff_s)
    if len(idx_a) < 3:
        return {"pairs": 0, "delta_s": float(delta_s), "rmse_m": None, "mean_m": None}

    t_m = t_a[idx_a]
    dst = pos_a[idx_a]
    src = pos_b[idx_b]
    scale, r, t = umeyama_alignment(src, dst, with_scale=with_scale)
    aligned = scale * (src @ r.T) + t

    # Pair each sample i with the closest sample k near t_m[i] + delta_s
    errs: list[float] = []
    k = 0
    n = len(t_m)
    for i in range(n):
        target_t = t_m[i] + delta_s
        while k + 1 < n and abs(t_m[k + 1] - target_t) <= abs(t_m[k] - target_t):
            k += 1
        if k <= i:
            continue
        if abs(t_m[k] - target_t) > max(delta_s * 0.25, max_diff_s):
            continue
        disp_a = dst[k] - dst[i]
        disp_b = aligned[k] - aligned[i]
        errs.append(float(np.linalg.norm(disp_b - disp_a)))

    if not errs:
        return {"pairs": 0, "delta_s": float(delta_s), "rmse_m": None, "mean_m": None}

    arr = np.asarray(errs, dtype=np.float64)
    return {
        "pairs": int(len(arr)),
        "delta_s": float(delta_s),
        "rmse_m": float(np.sqrt(np.mean(arr * arr))),
        "mean_m": float(np.mean(arr)),
    }


def _trajectory_metrics(
    stamps_s: np.ndarray,
    positions: np.ndarray,
    dataset_t0_s: float | None,
    dataset_duration_s: float | None,
) -> dict[str, Any]:
    if len(stamps_s) == 0:
        return {
            "poses": 0,
            "init_delay_s": None,
            "span_s": 0.0,
            "coverage_pct": 0.0,
            "max_gap_s": None,
            "path_length_m": 0.0,
            "endpoint_drift_m": None,
        }

    diffs = np.diff(stamps_s)
    max_gap_s = float(np.max(diffs)) if len(diffs) > 0 else 0.0
    span_s = float(stamps_s[-1] - stamps_s[0])
    step_lengths = np.linalg.norm(np.diff(positions, axis=0), axis=1) if len(positions) > 1 else np.empty((0,))
    path_length_m = float(np.sum(step_lengths))
    endpoint_drift_m = float(np.linalg.norm(positions[-1] - positions[0]))

    init_delay_s = float(stamps_s[0] - dataset_t0_s) if dataset_t0_s is not None else None
    coverage_pct = (
        float(min(100.0, max(0.0, 100.0 * span_s / dataset_duration_s)))
        if dataset_duration_s and dataset_duration_s > 0.0
        else None
    )
    return {
        "poses": int(len(stamps_s)),
        "init_delay_s": init_delay_s,
        "span_s": span_s,
        "coverage_pct": coverage_pct,
        "max_gap_s": max_gap_s,
        "path_length_m": path_length_m,
        "endpoint_drift_m": endpoint_drift_m,
    }


# --- Bag reading (lazy ROS imports) ------------------------------------------


def _stamp_ns(stamp: Any) -> int:
    return int(stamp.sec) * 1_000_000_000 + int(stamp.nanosec)


def _read_dataset_timing(dataset_dir: Path | None) -> tuple[float | None, float | None]:
    if dataset_dir is None:
        return None, None
    meta_path = dataset_dir / "bag" / "metadata.yaml"
    if not meta_path.is_file():
        return None, None
    import yaml

    meta = yaml.safe_load(meta_path.read_text(encoding="utf-8"))
    info = meta.get("rosbag2_bagfile_information", {}) if isinstance(meta, dict) else {}
    start_ns = info.get("starting_time", {}).get("nanoseconds_since_epoch")
    dur_ns = info.get("duration", {}).get("nanoseconds")
    t0_s = float(start_ns) / 1e9 if start_ns is not None else None
    dur_s = float(dur_ns) / 1e9 if dur_ns is not None else None
    return t0_s, dur_s


def _extract_landmark_ids(cloud: Any) -> tuple[int, list[int]]:
    count = int(cloud.width) * int(cloud.height)
    id_field = next((f for f in cloud.fields if f.name == "id"), None)
    if id_field is None or count == 0:
        return count, []
    step = int(cloud.point_step)
    offset = int(id_field.offset)
    buf = memoryview(cloud.data)
    ids: list[int] = []
    for i in range(count):
        base = i * step + offset
        if base + 4 <= len(buf):
            ids.append(struct.unpack_from("<I", buf, base)[0])
    return count, ids


def _read_run_bag(bag_dir: Path) -> dict[str, Any]:
    from rclpy.serialization import deserialize_message
    from rosbag2_py import ConverterOptions, SequentialReader, StorageOptions
    from rosidl_runtime_py.utilities import get_message

    reader = SequentialReader()
    reader.open(
        StorageOptions(uri=str(bag_dir), storage_id="mcap"),
        ConverterOptions(input_serialization_format="cdr", output_serialization_format="cdr"),
    )
    # Runs from before the project was called SLAM Dunk name our messages vamr_msgs.
    topic_types = {
        m.name: m.type.replace("vamr_msgs/", "slam_dunk_msgs/", 1)
        for m in reader.get_all_topics_and_types()
    }
    msg_classes: dict[str, Any] = {}
    for topic in ("/slam/pose", "/slam/features", "/slam/landmarks"):
        if topic in topic_types:
            msg_classes[topic] = get_message(topic_types[topic])

    stamps: list[float] = []
    positions: list[list[float]] = []
    quats: list[list[float]] = []
    feat_counts: list[int] = []
    lm_counts: list[int] = []
    unique_lm_ids: set[int] = set()

    while reader.has_next():
        topic, data, _ = reader.read_next()
        cls = msg_classes.get(topic)
        if cls is None:
            continue
        msg = deserialize_message(data, cls)
        if topic == "/slam/pose":
            stamps.append(_stamp_ns(msg.header.stamp) / 1e9)
            p = msg.pose.position
            q = msg.pose.orientation
            positions.append([float(p.x), float(p.y), float(p.z)])
            quats.append([float(q.x), float(q.y), float(q.z), float(q.w)])
        elif topic == "/slam/features":
            feat_counts.append(len(msg.u))
        elif topic == "/slam/landmarks":
            cnt, ids = _extract_landmark_ids(msg)
            lm_counts.append(cnt)
            unique_lm_ids.update(ids)

    return {
        "stamps_s": np.asarray(stamps, dtype=np.float64),
        "positions": np.asarray(positions, dtype=np.float64).reshape((-1, 3)),
        "quats": np.asarray(quats, dtype=np.float64).reshape((-1, 4)),
        "mean_features": float(np.mean(feat_counts)) if feat_counts else None,
        "mean_landmarks": float(np.mean(lm_counts)) if lm_counts else None,
        "unique_landmarks": int(len(unique_lm_ids)) if unique_lm_ids else 0,
        "topics": sorted(topic_types.keys()),
    }


def summarize_run(
    run_dir: Path,
    dataset_t0_s: float | None = None,
    dataset_duration_s: float | None = None,
) -> tuple[dict[str, Any], np.ndarray, np.ndarray]:
    """Summarize one backend run directory and export ``trajectory.tum``."""
    result_path = run_dir / "result.json"
    result: dict[str, Any] = {}
    if result_path.is_file():
        result = json.loads(result_path.read_text(encoding="utf-8"))

    bag_dir = run_dir / "bag"
    if not bag_dir.is_dir():
        summary = {
            "backend": run_dir.name,
            "ok": False,
            "message": result.get("message", "No output bag found."),
            "poses": 0,
            "topics": [],
            "mean_features": None,
            "mean_landmarks": None,
            "unique_landmarks": 0,
        }
        return summary, np.empty((0,), dtype=np.float64), np.empty((0, 3), dtype=np.float64)

    data = _read_run_bag(bag_dir)
    stamps_s = data["stamps_s"]
    positions = data["positions"]
    quats = data["quats"]

    if len(stamps_s) > 0:
        write_tum_trajectory(run_dir / "trajectory.tum", stamps_s, positions, quats)

    metrics = _trajectory_metrics(stamps_s, positions, dataset_t0_s, dataset_duration_s)
    summary = {
        "backend": run_dir.name,
        "ok": bool(result.get("ok", len(stamps_s) > 0)),
        "message": result.get("message", ""),
        **metrics,
        "mean_features": data["mean_features"],
        "mean_landmarks": data["mean_landmarks"],
        "unique_landmarks": data["unique_landmarks"],
        "topics": data["topics"],
    }
    return summary, stamps_s, positions


def _fmt(val: float | int | None, spec: str = ".2f", suffix: str = "") -> str:
    if val is None:
        return "n/a"
    if isinstance(val, int):
        return f"{val}{suffix}"
    if not math.isfinite(val):
        return "n/a"
    return f"{val:{spec}}{suffix}"


def _print_summary(report: dict[str, Any]) -> None:
    print("\n=== Backend Summary ===")
    header = (
        f"{'Backend':<16} {'OK':<4} {'Poses':>6} {'Init(s)':>8} {'Cov(%)':>7} "
        f"{'Gap(s)':>7} {'Len(m)':>8} {'Drift(m)':>9} {'Feats':>7} {'LMs':>6} {'UniqLM':>7}"
    )
    print(header)
    print("-" * len(header))
    for r in report["runs"]:
        print(
            f"{r['backend']:<16} "
            f"{'yes' if r.get('ok') else 'NO':<4} "
            f"{r.get('poses', 0):>6d} "
            f"{_fmt(r.get('init_delay_s'), '.2f'):>8} "
            f"{_fmt(r.get('coverage_pct'), '.1f'):>7} "
            f"{_fmt(r.get('max_gap_s'), '.2f'):>7} "
            f"{_fmt(r.get('path_length_m'), '.2f'):>8} "
            f"{_fmt(r.get('endpoint_drift_m'), '.2f'):>9} "
            f"{_fmt(r.get('mean_features'), '.1f'):>7} "
            f"{_fmt(r.get('mean_landmarks'), '.1f'):>6} "
            f"{r.get('unique_landmarks', 0):>7d}"
        )

    if report.get("pairwise"):
        print("\n=== Pairwise Trajectory Agreement ===")
        p_header = (
            f"{'Pair (ref vs est)':<32} {'Match':>6} {'SE3 ATE(m)':>11} "
            f"{'Sim3 ATE(m)':>12} {'Scale':>7} {'SE3 RPE(m)':>11}"
        )
        print(p_header)
        print("-" * len(p_header))
        for p in report["pairwise"]:
            name = f"{p['ref']} vs {p['est']}"
            print(
                f"{name:<32} "
                f"{p['se3_ate']['matched']:>6d} "
                f"{_fmt(p['se3_ate']['rmse_m'], '.3f'):>11} "
                f"{_fmt(p['sim3_ate']['rmse_m'], '.3f'):>12} "
                f"{_fmt(p['sim3_ate']['scale'], '.3f'):>7} "
                f"{_fmt(p['se3_rpe']['rmse_m'], '.3f'):>11}"
            )

    if report.get("ground_truth"):
        print("\n=== Ground-Truth Accuracy ===")
        g_header = (
            f"{'Backend':<16} {'Match':>6} {'SE3 ATE(m)':>11} "
            f"{'Sim3 ATE(m)':>12} {'Scale':>7} {'SE3 RPE(m)':>11}"
        )
        print(g_header)
        print("-" * len(g_header))
        for g in report["ground_truth"]:
            print(
                f"{g['backend']:<16} "
                f"{g['se3_ate']['matched']:>6d} "
                f"{_fmt(g['se3_ate']['rmse_m'], '.3f'):>11} "
                f"{_fmt(g['sim3_ate']['rmse_m'], '.3f'):>12} "
                f"{_fmt(g['sim3_ate']['scale'], '.3f'):>7} "
                f"{_fmt(g['se3_rpe']['rmse_m'], '.3f'):>11}"
            )
    print()


def compare_directory(
    compare_dir: Path,
    dataset_dir: Path | None = None,
    gt_tum: Path | None = None,
    max_diff_s: float = 0.05,
    rpe_delta_s: float = 1.0,
) -> dict[str, Any]:
    dataset_t0_s, dataset_duration_s = _read_dataset_timing(dataset_dir)

    subdirs = sorted(p for p in compare_dir.iterdir() if p.is_dir())
    runs: list[dict[str, Any]] = []
    trajs: dict[str, tuple[np.ndarray, np.ndarray]] = {}

    for sub in subdirs:
        summary, stamps_s, positions = summarize_run(sub, dataset_t0_s, dataset_duration_s)
        runs.append(summary)
        if len(stamps_s) >= 3:
            trajs[sub.name] = (stamps_s, positions)

    names = list(trajs.keys())
    pairwise: list[dict[str, Any]] = []
    for i in range(len(names)):
        for j in range(i + 1, len(names)):
            ref_name, est_name = names[i], names[j]
            t_ref, p_ref = trajs[ref_name]
            t_est, p_est = trajs[est_name]
            pairwise.append(
                {
                    "ref": ref_name,
                    "est": est_name,
                    "se3_ate": compute_ate(
                        t_ref, p_ref, t_est, p_est, with_scale=False, max_diff_s=max_diff_s
                    ),
                    "sim3_ate": compute_ate(
                        t_ref, p_ref, t_est, p_est, with_scale=True, max_diff_s=max_diff_s
                    ),
                    "se3_rpe": compute_rpe(
                        t_ref, p_ref, t_est, p_est, delta_s=rpe_delta_s, max_diff_s=max_diff_s
                    ),
                }
            )

    ground_truth_results: list[dict[str, Any]] = []
    if gt_tum is not None and gt_tum.is_file():
        gt_t, gt_p, _ = read_tum_trajectory(gt_tum)
        for name, (t_est, p_est) in trajs.items():
            ground_truth_results.append(
                {
                    "backend": name,
                    "se3_ate": compute_ate(
                        gt_t, gt_p, t_est, p_est, with_scale=False, max_diff_s=max_diff_s
                    ),
                    "sim3_ate": compute_ate(
                        gt_t, gt_p, t_est, p_est, with_scale=True, max_diff_s=max_diff_s
                    ),
                    "se3_rpe": compute_rpe(
                        gt_t, gt_p, t_est, p_est, delta_s=rpe_delta_s, max_diff_s=max_diff_s
                    ),
                }
            )

    report = {
        "compare_dir": str(compare_dir),
        "dataset_t0_s": dataset_t0_s,
        "dataset_duration_s": dataset_duration_s,
        "runs": runs,
        "pairwise": pairwise,
        "ground_truth": ground_truth_results,
    }
    (compare_dir / "summary.json").write_text(
        json.dumps(report, indent=2) + "\n", encoding="utf-8"
    )
    _print_summary(report)
    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Summarize and compare SLAM Dunk backend runs.")
    parser.add_argument("compare_dir", type=Path, help="Directory with one subdir per backend run")
    parser.add_argument("--dataset", type=Path, default=None, help="Optional source dataset dir")
    parser.add_argument(
        "--ground-truth", type=Path, default=None, help="Optional TUM ground-truth trajectory"
    )
    parser.add_argument(
        "--max-diff", type=float, default=0.05, help="Timestamp association tolerance (s)"
    )
    parser.add_argument("--rpe-delta", type=float, default=1.0, help="RPE interval (s)")
    args = parser.parse_args(argv)

    if not args.compare_dir.is_dir():
        print(f"Error: '{args.compare_dir}' is not a directory.", file=sys.stderr)
        return 1

    compare_directory(
        args.compare_dir,
        dataset_dir=args.dataset,
        gt_tum=args.ground_truth,
        max_diff_s=args.max_diff,
        rpe_delta_s=args.rpe_delta,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
