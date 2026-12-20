"""Unit tests for scripts/compare_runs.py alignment, metrics, and TUM I/O."""

from __future__ import annotations

from pathlib import Path

import numpy as np
import pytest

from compare_runs import (
    compute_ate,
    compute_rpe,
    match_timestamps,
    read_tum_trajectory,
    umeyama_alignment,
    write_tum_trajectory,
)


def _rot_z(angle_rad: float) -> np.ndarray:
    c, s = np.cos(angle_rad), np.sin(angle_rad)
    return np.array([[c, -s, 0.0], [s, c, 0.0], [0.0, 0.0, 1.0]], dtype=np.float64)


def test_umeyama_se3_exact_recovery() -> None:
    rng = np.random.default_rng(42)
    dst = rng.normal(size=(50, 3))
    r_true = _rot_z(0.7)
    t_true = np.array([1.5, -2.3, 0.4])
    # dst = r_true @ src + t_true  =>  src = (dst - t_true) @ r_true
    src = (dst - t_true) @ r_true

    scale, r_est, t_est = umeyama_alignment(src, dst, with_scale=False)
    assert scale == pytest.approx(1.0)
    assert np.linalg.det(r_est) == pytest.approx(1.0, abs=1e-9)
    assert np.allclose(r_est, r_true, atol=1e-6)
    assert np.allclose(t_est, t_true, atol=1e-6)


def test_umeyama_sim3_exact_recovery() -> None:
    rng = np.random.default_rng(7)
    src = rng.normal(size=(40, 3))
    s_true = 2.75
    r_true = _rot_z(-1.1)
    t_true = np.array([-0.5, 3.2, 1.1])
    dst = s_true * (src @ r_true.T) + t_true

    s_est, r_est, t_est = umeyama_alignment(src, dst, with_scale=True)
    assert s_est == pytest.approx(s_true, abs=1e-6)
    assert np.linalg.det(r_est) == pytest.approx(1.0, abs=1e-9)
    assert np.allclose(r_est, r_true, atol=1e-6)
    assert np.allclose(t_est, t_true, atol=1e-6)


def test_match_timestamps_tolerance_and_uniqueness() -> None:
    t_a = np.array([0.0, 0.1, 0.2, 1.0])
    t_b = np.array([0.01, 0.02, 0.21, 5.0])
    idx_a, idx_b = match_timestamps(t_a, t_b, max_diff_s=0.05)
    assert list(idx_a) == [0, 2]
    assert list(idx_b) == [0, 2]


def test_compute_ate_and_rpe_on_transformed_trajectory() -> None:
    t = np.linspace(0.0, 5.0, 51)
    pos_a = np.stack([t, np.sin(t), 0.2 * np.cos(t)], axis=1)
    r = _rot_z(0.5)
    offset = np.array([3.0, -1.0, 2.0])
    pos_b = 0.5 * ((pos_a - offset) @ r)

    ate_se3 = compute_ate(t, pos_a, t, pos_b, with_scale=False)
    ate_sim3 = compute_ate(t, pos_a, t, pos_b, with_scale=True)
    assert ate_sim3["matched"] == 51
    assert ate_sim3["scale"] == pytest.approx(2.0, abs=1e-5)
    assert ate_sim3["rmse_m"] == pytest.approx(0.0, abs=1e-6)
    assert ate_se3["rmse_m"] > 0.1

    rpe_sim3 = compute_rpe(t, pos_a, t, pos_b, delta_s=1.0, with_scale=True)
    assert rpe_sim3["pairs"] > 0
    assert rpe_sim3["rmse_m"] == pytest.approx(0.0, abs=1e-6)


def test_tum_round_trip(tmp_path: Path) -> None:
    stamps = np.array([1.25, 1.35, 1.45])
    pos = np.array([[0.0, 1.0, 2.0], [0.5, 1.5, 2.5], [1.0, 2.0, 3.0]])
    quats = np.array([[0.0, 0.0, 0.0, 1.0], [0.0, 0.0, 0.0, 1.0], [0.0, 0.0, 0.0, 1.0]])
    tum_path = tmp_path / "traj.tum"
    write_tum_trajectory(tum_path, stamps, pos, quats)
    t_out, p_out, q_out = read_tum_trajectory(tum_path)
    assert np.allclose(t_out, stamps, atol=1e-9)
    assert np.allclose(p_out, pos, atol=1e-6)
    assert np.allclose(q_out, quats, atol=1e-6)
