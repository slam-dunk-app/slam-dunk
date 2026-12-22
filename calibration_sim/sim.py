# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy", "opencv-python-headless"]
# ///
"""Simulates a phone being calibrated the way the app asks for it, and writes what the phone
would hand the app: camera frames with their metadata and IMU samples. Nothing else.

    uv run sim.py phone-a --out out/phone-a --board out/board.png

writes

    out/phone-a/recording/   what the phone gives: frames/*.png, frames.csv, imu.csv, phone.txt
    out/phone-a/truth/       what is true: truth.json, corners.csv, path.csv

The calibration is only ever pointed at `recording/`. `truth/` is read by evaluate.py alone.

How it is simulated
- A hand moves the phone over a printed board on a table: first from view to view, holding still
  at each (the app takes a view by itself); then, for 60 s, turning and shifting it briskly, the
  first 3 s still. The hand trembles and drifts a little all the time.
- The IMU's samples follow from that path exactly (the path's own derivatives at the IMU's place
  in the phone), plus noise, biases that drift, and timestamp jitter.
- Each frame is ray-traced: every image row at its own time (rolling shutter), through the lens's
  distortion, over the exposure time (motion blur), onto the board's print and the table, then
  blurred as a lens does, with sensor noise, as 8-bit gray.

The path is a sum of sines and smooth steps, not a B-spline, so the calibration's own model of
the path is not the one the data were made with.
"""

import argparse
import json
import math
import os
import sys
import multiprocessing
from pathlib import Path

import cv2
import numpy as np

from phones import GRAVITY, HARDER, MARKER_RATIO, NOMINAL_IMU_FROM_CAMERA, PHONES, SQUARES_X, SQUARES_Y

# --- Rotations ---------------------------------------------------------------------------------


def hat(v):
    z = np.zeros(v.shape[:-1])
    return np.stack(
        [np.stack([z, -v[..., 2], v[..., 1]], -1), np.stack([v[..., 2], z, -v[..., 0]], -1), np.stack([-v[..., 1], v[..., 0], z], -1)], -2
    )


def exp_so3(r):
    """Rotation vectors (..., 3) to matrices (..., 3, 3)."""
    r = np.asarray(r, float)
    th = np.linalg.norm(r, axis=-1)
    small = th < 1e-7
    safe = np.where(small, 1.0, th)
    a = np.where(small, 1 - th**2 / 6, np.sin(safe) / safe)[..., None, None]
    b = np.where(small, 0.5 - th**2 / 24, (1 - np.cos(safe)) / safe**2)[..., None, None]
    k = hat(r)
    return np.eye(3) + a * k + b * (k @ k)


def log_so3(m):
    """Matrices (..., 3, 3) to rotation vectors; for rotations well below 180°."""
    th = np.arccos(np.clip((np.trace(m, axis1=-2, axis2=-1) - 1) / 2, -1, 1))
    small = th < 1e-7
    f = np.where(small, 0.5 + th**2 / 12, th / (2 * np.sin(np.where(small, 1.0, th))))[..., None]
    return f * np.stack([m[..., 2, 1] - m[..., 1, 2], m[..., 0, 2] - m[..., 2, 0], m[..., 1, 0] - m[..., 0, 1]], -1)


def rot_x(a):
    return exp_so3(np.stack([a, np.zeros_like(a), np.zeros_like(a)], -1))


def rot_y(a):
    return exp_so3(np.stack([np.zeros_like(a), a, np.zeros_like(a)], -1))


def rot_z(a):
    return exp_so3(np.stack([np.zeros_like(a), np.zeros_like(a), a], -1))


# The camera looking straight down at the table: its x along the world's -y (the board's long
# side), its y along -x, looking along -z. Columns are the camera's axes in the world.
R_DOWN = np.array([[0.0, -1.0, 0.0], [-1.0, 0.0, 0.0], [0.0, 0.0, -1.0]])

# --- Lens --------------------------------------------------------------------------------------


def project(lens, p):
    """Points in the camera frame (..., 3) to pixels (..., 2)."""
    x, y, z = p[..., 0], p[..., 1], p[..., 2]
    if lens["model"] == "radtan":
        x, y = x / z, y / z
        r2 = x * x + y * y
        radial = 1 + lens["k1"] * r2 + lens["k2"] * r2**2 + lens.get("k3", 0.0) * r2**3
        xd = x * radial + 2 * lens["p1"] * x * y + lens["p2"] * (r2 + 2 * x * x)
        yd = y * radial + lens["p1"] * (r2 + 2 * y * y) + 2 * lens["p2"] * x * y
    else:
        r = np.hypot(x, y)
        th = np.arctan2(r, z)
        thd = th * (1 + lens["k1"] * th**2 + lens["k2"] * th**4 + lens["k3"] * th**6 + lens["k4"] * th**8)
        s = np.where(r > 1e-12, thd / np.where(r > 1e-12, r, 1.0), 1.0 / np.maximum(z, 1e-12))
        xd, yd = x * s, y * s
    return np.stack([lens["fx"] * xd + lens["cx"], lens["fy"] * yd + lens["cy"]], -1)


def rays(lens, u, v):
    """Unit rays in the camera frame through pixels (u, v): the lens model inverted numerically."""
    xd = (u - lens["cx"]) / lens["fx"]
    yd = (v - lens["cy"]) / lens["fy"]
    if lens["model"] == "radtan":
        x, y = xd.copy(), yd.copy()
        for _ in range(500):
            r2 = x * x + y * y
            radial = 1 + lens["k1"] * r2 + lens["k2"] * r2**2 + lens.get("k3", 0.0) * r2**3
            dx = 2 * lens["p1"] * x * y + lens["p2"] * (r2 + 2 * x * x)
            dy = lens["p1"] * (r2 + 2 * y * y) + 2 * lens["p2"] * x * y
            before = x
            x, y = (xd - dx) / radial, (yd - dy) / radial
            if np.abs(x - before).max() < 1e-13:
                break
        d = np.stack([x, y, np.ones_like(x)], -1)
    else:
        rd = np.hypot(xd, yd)
        th = rd.copy()
        for _ in range(50):
            f = th * (1 + lens["k1"] * th**2 + lens["k2"] * th**4 + lens["k3"] * th**6 + lens["k4"] * th**8) - rd
            df = 1 + 3 * lens["k1"] * th**2 + 5 * lens["k2"] * th**4 + 7 * lens["k3"] * th**6 + 9 * lens["k4"] * th**8
            th = th - f / df
            if np.abs(f).max() < 1e-13:
                break
        s = np.where(rd > 1e-12, np.sin(th) / np.where(rd > 1e-12, rd, 1.0), 1.0)
        d = np.stack([xd * s, yd * s, np.cos(th)], -1)
    d = d / np.linalg.norm(d, axis=-1, keepdims=True)
    back = project(lens, d)
    error = np.abs(back - np.stack([u, v], -1)).max()
    assert error < 1e-6, f"the lens model doesn't invert over the image ({error} px)"
    return d


# --- The hand's path -----------------------------------------------------------------------------

# A pose of the phone over the table, as the hand would think of it:
TILT_X, TILT_Y, ROLL, PAN_A, PAN_B, DIST, AT_X, AT_Y = range(8)
# tilt: which way and how far the phone is tilted off looking straight down (a 2-vector, radians);
# roll: about the camera's axis; pan: small turns that shift the board in the image;
# dist: from the camera to the point on the table it looks at; at: that point.


def step5(u):
    """A smooth step from 0 to 1 with no jerk at either end."""
    u = np.clip(u, 0.0, 1.0)
    return u**3 * (10 - 15 * u + 6 * u**2)


class Sines:
    """A sum of sines per channel: amplitude a, frequency f (Hz), phase p; shape (channels, terms)."""

    def __init__(self, a, f, p):
        self.a, self.f, self.p = np.asarray(a), np.asarray(f), np.asarray(p)

    def __call__(self, t):
        return (self.a * np.sin(2 * math.pi * self.f * t[:, None, None] + self.p)).sum(-1)


class Path:
    """Where the camera is at any time: a still part (views) and a moving part."""

    STILL_S = 3.0  # of the moving part, as the app asks
    MOVING_S = 60.0
    VIEWS = 36  # poses the hand goes through; the app stops at 30 views

    def __init__(self, phone, seed):
        rng = np.random.default_rng(seed)
        lens, w, h = phone["lens"], phone["width"], phone["height"]
        focal = lens["fx"]
        long_side = SQUARES_Y * phone["square_mm"] / 1000

        def distance(fill):
            """How far away the board's long side fills this part of the image's width."""
            return focal * long_side / (fill * w)

        # The views: near and far, tilted, in every part of the picture. As someone watching the
        # app's dots does, the hand goes only where the board hasn't been yet: a pose whose
        # corners lie near those of an earlier one is passed over for another.
        corners = corner_world(phone)

        def sight(q):
            r, p = self.still_pose(q[None])
            uv = project(lens, (corners - p[0]) @ r[0])
            inside = (uv[:, 0] > 0) & (uv[:, 0] < w - 1) & (uv[:, 1] > 0) & (uv[:, 1] < h - 1)
            return {i: uv[i] for i in np.flatnonzero(inside)}

        def new(seen, earlier):
            for other in earlier:
                shared = set(seen) & set(other)
                if len(shared) >= 4 and np.mean([np.hypot(*(seen[i] - other[i])) for i in shared]) < 0.11 * w:
                    return False
            return len(seen) >= 12

        views = np.zeros((self.VIEWS, 8))
        sights = []
        for n, q in enumerate(views):
            for _ in range(400):
                self.sample_view(q, rng, phone, distance)
                if n == 0:
                    # The first view: the board in the middle, as one starts.
                    q[:] = [0.05, -0.03, 0.02, 0.0, 0.0, distance(phone.get("moving_fill", 0.55) + 0.05), 0.0, 0.0]
                seen = sight(q)
                if new(seen, sights):
                    break
            sights.append(seen)
        self.views = views
        hold = rng.uniform(0.8, 1.1, self.VIEWS)
        change = np.abs(np.diff(views, axis=0)) / np.array([0.5, 0.5, 0.4, 0.4, 0.4, 0.2, 0.05, 0.05])
        move = np.clip(0.7 + 0.5 * change.max(1), 0.9, 1.9)
        self.arrive = np.concatenate([[0.6], 0.6 + np.cumsum(hold[:-1] + move)])
        self.leave = self.arrive + hold
        self.still_end = self.leave[-1]

        # Then to where the moving starts, and hold.
        self.base = np.array([0.0, 0.0, 0.0, 0.0, 0.0, distance(phone.get("moving_fill", 0.55)), 0.0, 0.0])
        self.move_start = self.still_end + 3.0
        self.move_end = self.move_start + self.MOVING_S

        def sines(amplitudes, frequencies):
            a = np.array(amplitudes)[None, :] * rng.uniform(0.8, 1.2, (1, len(amplitudes)))
            f = np.array(frequencies)[None, :] * rng.uniform(0.85, 1.15, (1, len(frequencies)))
            return a[0], f[0], rng.uniform(0, 2 * math.pi, len(amplitudes))

        # Turning about each axis and shifting to and fro, briskly but smoothly.
        a, f, p = np.zeros((8, 3)), np.ones((8, 3)), np.zeros((8, 3))
        a[TILT_X], f[TILT_X], p[TILT_X] = sines([0.20, 0.12, 0.06], [0.31, 0.62, 1.05])
        a[TILT_Y], f[TILT_Y], p[TILT_Y] = sines([0.20, 0.12, 0.06], [0.27, 0.55, 1.15])
        a[ROLL], f[ROLL], p[ROLL] = sines([0.30, 0.15, 0.06], [0.24, 0.71, 1.2])
        a[PAN_A], f[PAN_A], p[PAN_A] = sines([0.06, 0.035, 0.02], [0.45, 0.9, 1.4])
        a[PAN_B], f[PAN_B], p[PAN_B] = sines([0.06, 0.035, 0.02], [0.4, 0.8, 1.5])
        a[DIST], f[DIST], p[DIST] = sines([0.2 * self.base[DIST], 0.08 * self.base[DIST], 0.0], [0.23, 0.57, 1.0])
        a[AT_X], f[AT_X], p[AT_X] = sines([0.03, 0.015, 0.0], [0.37, 0.8, 1.0])
        a[AT_Y], f[AT_Y], p[AT_Y] = sines([0.03, 0.015, 0.0], [0.33, 0.75, 1.0])
        self.moving = Sines(a, f, p)

        # The hand: a tremor of a few hertz and a slow drift, in the camera's turning and its place.
        def band(terms, low, high, rms):
            a = rng.uniform(0.5, 1.0, (6, terms))
            a *= np.array(rms)[:, None] / np.sqrt((a**2).sum(1, keepdims=True) / 2)
            return Sines(a, rng.uniform(low, high, (6, terms)), rng.uniform(0, 2 * math.pi, (6, terms)))

        shaky = phone.get("harder", {}).get("tremor", 1.0)
        turn, shift = math.radians(0.010) * shaky, 0.00007 * shaky
        self.tremor = band(12, 2.5, 9.0, [turn] * 3 + [shift] * 3)
        self.drift = band(4, 0.08, 0.4, [10 * turn] * 3 + [10 * shift] * 3)

        # A hand that moves a phone about briskly also shakes it. Per band of frequencies: how fast
        # the phone turns about the camera's axes (rad/s RMS) and how hard it is pushed about (m/s²
        # RMS), as a real run's IMU shows them. Only while moving.
        self.shake = []
        for low, high, turning, pushing in phone.get("harder", {}).get("hand", []):
            terms = 16
            f = rng.uniform(low, high, (6, terms))
            a = rng.uniform(0.5, 1.0, (6, terms))
            a *= np.array(list(turning) + list(pushing))[:, None] / np.sqrt((a**2).sum(1, keepdims=True) / 2)
            a[:3] /= 2 * math.pi * f[:3]
            a[3:] /= (2 * math.pi * f[3:]) ** 2
            self.shake.append(Sines(a, f, rng.uniform(0, 2 * math.pi, (6, terms))))

    @staticmethod
    def sample_view(q, rng, phone, distance):
        """Fills q with a pose to show the board from."""
        w, h, focal = phone["width"], phone["height"], phone["lens"]["fx"]
        fill = rng.uniform(*phone.get("fill", (0.42, 0.9)))
        tilt = rng.uniform(0.0, math.radians(40)) if rng.random() < 0.85 else rng.uniform(0.0, math.radians(8))
        way = rng.uniform(0, 2 * math.pi)
        q[TILT_X], q[TILT_Y] = tilt * math.cos(way), tilt * math.sin(way)
        q[ROLL] = np.clip(rng.normal(0, math.radians(10)), -math.radians(25), math.radians(25))
        # Shift the board about in the image, up to partly out of it.
        reach_x = (w - fill * w) / 2 + 0.12 * fill * w
        reach_y = max(0.0, (h - fill * w * SQUARES_X / SQUARES_Y) / 2) + 0.12 * fill * w
        q[PAN_B] = rng.uniform(-1, 1) * reach_x / focal
        q[PAN_A] = rng.uniform(-1, 1) * reach_y / focal
        q[DIST] = distance(fill)
        q[AT_X], q[AT_Y] = rng.uniform(-0.015, 0.015, 2)

    @staticmethod
    def still_pose(q):
        """The camera in the world for poses q (N, 8), without the hand's tremor."""
        n = len(q)
        tilt = exp_so3(np.stack([-q[:, TILT_Y], q[:, TILT_X], np.zeros(n)], -1))
        at = np.stack([q[:, AT_X], q[:, AT_Y], np.zeros(n)], -1)
        position = at + q[:, DIST, None] * tilt[:, :, 2]
        return tilt @ R_DOWN @ rot_z(q[:, ROLL]) @ rot_y(q[:, PAN_B]) @ rot_x(q[:, PAN_A]), position

    def parameters(self, t):
        t = np.atleast_1d(np.asarray(t, float))
        k = np.clip(np.searchsorted(self.arrive, t, side="right") - 1, 0, self.VIEWS - 1)
        nxt = np.minimum(k + 1, self.VIEWS - 1)
        span = np.where(nxt > k, self.arrive[nxt] - self.leave[k], 1.0)
        q = self.views[k] + (self.views[nxt] - self.views[k]) * step5((t - self.leave[k]) / span)[:, None]
        # From the last view to where the moving starts.
        to_base = step5((t - self.still_end) / 2.0)[:, None]
        q = q + (self.base - self.views[-1]) * to_base
        # Moving: nothing for the first 3 s, then it sets in.
        s = t - self.move_start
        return q + self.moving(s).reshape(len(t), 8) * step5((s - self.STILL_S) / 1.5)[:, None]

    def pose(self, t):
        """The camera in the world at times t: rotation (N, 3, 3), camera axes in columns, and position (N, 3)."""
        t = np.atleast_1d(np.asarray(t, float))
        rotation, position = self.still_pose(self.parameters(t))
        hand = (self.tremor(t) + self.drift(t)).reshape(len(t), 6)
        if self.shake:
            setting_in = step5((t - self.move_start - self.STILL_S) / 1.5)[:, None]
            hand = hand + sum(part(t).reshape(len(t), 6) for part in self.shake) * setting_in
        return rotation @ exp_so3(hand[:, :3]), position + hand[:, 3:]


# --- The phone -----------------------------------------------------------------------------------


def imu_from_camera(phone):
    """The true rotation: the nominal mounting, turned by the lens's own."""
    return np.array(NOMINAL_IMU_FROM_CAMERA) @ exp_so3(np.radians(phone["mounting_deg"]))


def imu_truth(phone, path, t):
    """What an ideal IMU at its place in the phone would read at times t: turning rate and specific force, in its own axes."""
    r_ci = imu_from_camera(phone).T
    p_ci = np.array(phone["imu_in_camera_m"])
    h = 5e-4

    def imu_pose(times):
        r, p = path.pose(times)
        return r @ r_ci, p + r @ p_ci

    r0, p0 = imu_pose(t)
    rm, pm = imu_pose(t - h)
    rp, pp = imu_pose(t + h)
    rate = log_so3(np.swapaxes(rm, -1, -2) @ rp) / (2 * h)
    acceleration = (pp - 2 * p0 + pm) / h**2
    force = np.einsum("nji,nj->ni", r0, acceleration + np.array([0.0, 0.0, GRAVITY]))
    return rate, force


def imu_samples(phone, path, start, end, seed):
    """What the IMU reads from `start` to `end`: time (true), gyroscope, accelerometer."""
    rng = np.random.default_rng(seed + 1000)
    spec = phone["imu"]
    n = int((end - start) * spec["rate_hz"])
    t = start + np.arange(n) / spec["rate_hz"]
    rate, force = imu_truth(phone, path, t)
    dt = 1 / spec["rate_hz"]
    gyro_bias = np.array(spec["gyro_bias"]) + np.cumsum(rng.normal(0, spec["gyro_walk"] * math.sqrt(dt), (n, 3)), 0)
    accel_bias = np.array(spec["accel_bias"]) + np.cumsum(rng.normal(0, spec["accel_walk"] * math.sqrt(dt), (n, 3)), 0)
    gyro = rate + gyro_bias + rng.normal(0, spec["gyro_noise"], (n, 3))
    accel = force * np.array(spec["accel_scale"]) + accel_bias + rng.normal(0, spec["accel_noise"], (n, 3))
    # The stamps are a little off the instants the readings are of.
    stamps = t + rng.normal(0, 15e-6, n)
    return stamps, gyro, accel, dict(rate=rate, force=force)


def separate_sensors(phone, path, start, end, seed):
    """As imu_samples, for a phone whose accelerometer is read at its own instants, as Android
    delivers them: gyroscope stamps and readings, accelerometer stamps and readings."""
    rng = np.random.default_rng(seed + 1000)
    spec = phone["imu"]
    n = int((end - start) * spec["rate_hz"])
    dt = 1 / spec["rate_hz"]
    gyro_t = start + np.arange(n) * dt
    accel_t = gyro_t + spec["accel_phase_s"]
    rate, _ = imu_truth(phone, path, gyro_t)
    # The accelerometer's readings are of a little earlier than their stamps say.
    _, force = imu_truth(phone, path, accel_t - spec["accel_delay_s"])

    def noise(sigma, memory):
        """Noise of which a part stays from one sample to the next, as measured on a phone."""
        memory = np.array(memory)
        fresh = rng.standard_normal((n, 3))
        out = np.empty((n, 3))
        out[0] = fresh[0]
        for k in range(1, n):
            out[k] = memory * out[k - 1] + np.sqrt(1 - memory**2) * fresh[k]
        return out * np.array(sigma)

    gyro_bias = np.array(spec["gyro_bias"]) + np.cumsum(rng.normal(0, spec["gyro_walk"] * math.sqrt(dt), (n, 3)), 0)
    accel_bias = np.array(spec["accel_bias"]) + np.cumsum(rng.normal(0, spec["accel_walk"] * math.sqrt(dt), (n, 3)), 0)
    gyro = rate * np.array(spec["gyro_scale"]) + gyro_bias + noise(spec["gyro_noise"], spec["gyro_noise_memory"])
    off_axes = exp_so3(np.radians(spec["accel_axes_deg"]))
    accel = (force @ off_axes.T) * np.array(spec["accel_scale"]) + accel_bias + noise(spec["accel_noise"], spec["accel_noise_memory"])
    jitter = spec.get("stamp_jitter_s", 15e-6)
    return gyro_t + rng.normal(0, jitter, n), gyro, accel_t + rng.normal(0, jitter, n), accel, dict(rate=rate, force=force)


# --- The scene -----------------------------------------------------------------------------------

PAPER_MM = (210.0, 297.0)  # A4
PAPER_PX_MM = 10.0  # the print, in pixels per millimetre
TABLE_PX_MM = 1.0
WHITE, BLACK = 0.86, 0.06


def board_image(path, square_px):
    """The board's squares as an image, `square_px` pixels a square: the app's own drawing if exported, else OpenCV's."""
    if path and os.path.exists(path):
        image = cv2.imread(str(path), cv2.IMREAD_GRAYSCALE)
        # The export has half a square of white around the squares.
        per = image.shape[1] / (SQUARES_X + 1)
        margin = int(round(per / 2))
        image = image[margin : image.shape[0] - margin, margin : image.shape[1] - margin]
    else:
        per = 420
        board = cv2.aruco.CharucoBoard((SQUARES_X, SQUARES_Y), 1.0, MARKER_RATIO, cv2.aruco.getPredefinedDictionary(cv2.aruco.DICT_4X4_50))
        image = board.generateImage((SQUARES_X * per, SQUARES_Y * per), marginSize=0)
    return cv2.resize(image, (SQUARES_X * square_px, SQUARES_Y * square_px), interpolation=cv2.INTER_AREA)


class Scene:
    """A print of the board on a sheet of paper, on a table. World: z up, the table at z = 0, the board's centre at the origin."""

    def __init__(self, phone, board_path, seed):
        rng = np.random.default_rng(seed + 2000)
        square_px = int(round(phone["square_mm"] * PAPER_PX_MM))
        board = board_image(board_path, square_px).astype(np.float32) / 255
        w, h = int(PAPER_MM[0] * PAPER_PX_MM), int(PAPER_MM[1] * PAPER_PX_MM)
        paper = np.ones((h, w), np.float32)
        x0, y0 = (w - board.shape[1]) // 2, (h - board.shape[0]) // 2
        paper[y0 : y0 + board.shape[0], x0 : x0 + board.shape[1]] = board
        # Ink spreads a little; paper isn't perfectly even.
        paper = cv2.GaussianBlur(paper, (0, 0), 0.8)
        paper = BLACK + (WHITE - BLACK) * paper
        paper *= 1 + 0.01 * cv2.GaussianBlur(rng.standard_normal((h, w)).astype(np.float32), (0, 0), 6)
        self.paper = paper
        self.paper_size = (w, h)
        self.bow = phone.get("harder", {}).get("board_bow_m", 0.0)

        # The table: wood, with a few things lying on it.
        n = 2048
        grain = cv2.GaussianBlur(rng.standard_normal((n, n)).astype(np.float32), (0, 0), sigmaX=40, sigmaY=3)
        blotch = cv2.GaussianBlur(rng.standard_normal((n, n)).astype(np.float32), (0, 0), 60)
        table = 0.36 + 0.9 * grain + 2.5 * blotch
        cv2.rectangle(table, (1250, 700), (1420, 1040), 0.07, -1)  # a notebook
        cv2.rectangle(table, (1262, 712), (1408, 1028), 0.11, -1)
        cv2.circle(table, (700, 760), 46, 0.75, -1)  # a cup
        cv2.circle(table, (700, 760), 36, 0.22, -1)
        cv2.line(table, (800, 1290), (1010, 1330), 0.1, 7)  # a pen
        cv2.rectangle(table, (560, 1180), (690, 1260), 0.6, -1)  # a sticky note
        self.table = np.clip(cv2.GaussianBlur(table, (0, 0), 0.7), 0.03, 0.9).astype(np.float32)

    def reflectance(self, x, y):
        """How bright the table (or the paper on it) is at world x, y (metres); float32 arrays."""
        w, h = self.paper_size
        # The board's x is the world's x, its y the world's -y; pixel centres sit at half pixels.
        px = (x * 1000 + PAPER_MM[0] / 2) * PAPER_PX_MM - 0.5
        py = (-y * 1000 + PAPER_MM[1] / 2) * PAPER_PX_MM - 0.5
        on_paper = cv2.remap(self.paper, px, py, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=-1.0)
        n = self.table.shape[0]
        tx = x * 1000 * TABLE_PX_MM + n / 2
        ty = -y * 1000 * TABLE_PX_MM + n / 2
        table = cv2.remap(self.table, tx, ty, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT_101)
        inside = (px >= 0) & (px <= w - 1) & (py >= 0) & (py <= h - 1)
        return np.where(inside, on_paper, table)


def paper_height(phone, x, y):
    """How high the print lies above the table at x, y, where it isn't flat: a bowl, its rim at the
    board's corners `board_bow_m` up. Zero off the paper."""
    bow = phone.get("harder", {}).get("board_bow_m", 0.0)
    s = phone["square_mm"] / 1000
    rim = (SQUARES_X / 2 * s) ** 2 + (SQUARES_Y / 2 * s) ** 2
    on_paper = (np.abs(x) <= PAPER_MM[0] / 2000) & (np.abs(y) <= PAPER_MM[1] / 2000)
    return np.where(on_paper, bow * (x * x + y * y) / rim, 0.0)


def corner_world(phone):
    """The board's inner corners in the world, by id (as io.github.slam_dunk_app.calibration.Board numbers them)."""
    s = phone["square_mm"] / 1000
    ids = np.arange((SQUARES_X - 1) * (SQUARES_Y - 1))
    x = (ids % (SQUARES_X - 1) + 1 - SQUARES_X / 2) * s
    y = -(ids // (SQUARES_X - 1) + 1 - SQUARES_Y / 2) * s
    return np.stack([x, y, paper_height(phone, x, y)], -1)


# --- The camera ----------------------------------------------------------------------------------

# Samples per pixel: each at its own spot in the pixel and its own instant of the exposure.
SUBSAMPLES = [(-0.375, -0.125, 0.125), (0.125, -0.375, 0.375), (-0.125, 0.375, 0.625), (0.375, 0.125, 0.875)]
LENS_BLUR_PX = 0.65


class Camera:
    def __init__(self, phone, path, scene):
        self.phone, self.path, self.scene = phone, path, scene
        self.w, self.h = phone["width"], phone["height"]
        u, v = np.meshgrid(np.arange(self.w, dtype=float), np.arange(self.h, dtype=float))
        self._grid = (u, v)
        self._rays = None
        # Less light towards the corners.
        lens = phone["lens"]
        r2 = ((u - lens["cx"]) ** 2 + (v - lens["cy"]) ** 2) / ((self.w / 2) ** 2 + (self.h / 2) ** 2)
        self.shade = (1 - 0.22 * r2).astype(np.float32)

    @property
    def rays(self):
        if self._rays is None:
            u, v = self._grid
            self._rays = [rays(self.phone["lens"], u + du, v + dv).astype(np.float32) for du, dv, _ in SUBSAMPLES]
        return self._rays

    def render(self, start, exposure, noise_seed):
        """The frame whose first row starts exposing at `start` (true time), as 8-bit gray."""
        phone = self.phone
        harder = phone.get("harder", {})
        rows = np.arange(self.h, dtype=float)
        total = np.zeros((self.h, self.w), np.float32)
        for (du, dv, when), d in zip(SUBSAMPLES, self.rays):
            t = start + phone["readout_s"] * (rows + dv) / self.h + exposure * when
            r, p = self.path.pose(t)
            ray = np.einsum("hij,hwj->hwi", r.astype(np.float32), d)
            down = np.minimum(ray[..., 2], -1e-3)
            reach = (-p[:, 2, None].astype(np.float32)) / down
            x = p[:, 0, None].astype(np.float32) + reach * ray[..., 0]
            y = p[:, 1, None].astype(np.float32) + reach * ray[..., 1]
            if self.scene.bow:
                # The print isn't flat: go on to where the ray meets it.
                for _ in range(3):
                    height = paper_height(phone, x, y).astype(np.float32)
                    reach = (height - p[:, 2, None].astype(np.float32)) / down
                    x = p[:, 0, None].astype(np.float32) + reach * ray[..., 0]
                    y = p[:, 1, None].astype(np.float32) + reach * ray[..., 1]
            light = 1.0 + 0.35 * x - 0.25 * y
            value = self.scene.reflectance(x, y) * np.clip(light, 0.6, 1.3)
            if harder.get("shadow"):
                # The phone keeps some of the light off the table below it.
                under = (x - p[:, 0, None].astype(np.float32)) ** 2 + (y - p[:, 1, None].astype(np.float32)) ** 2
                value = value * (1 - harder["shadow"] * np.exp(-under / (2 * 0.07**2)))
            # Above the table's edge: a wall.
            total += np.where((ray[..., 2] < -0.03) & (reach < 4.0), value, 0.45)
        image = total / len(SUBSAMPLES) * self.shade
        image = cv2.GaussianBlur(image, (0, 0), LENS_BLUR_PX)
        # A short exposure needs more gain, which shows as noise.
        rng = np.random.default_rng(noise_seed)
        gain = 0.010 / exposure
        sigma = np.sqrt(1.2e-4 * gain * np.maximum(image, 0) + (0.0035 * math.sqrt(gain)) ** 2) * harder.get("sensor_noise", 1.0)
        image = image + sigma * rng.standard_normal(image.shape).astype(np.float32)
        return (255 * np.clip(image, 0, 1) ** (1 / 2.2) + 0.5).astype(np.uint8)

    def corners(self, start, exposure):
        """Where the board's corners truly lie in that frame, each at the time its row is exposed: (ids, x, y)."""
        phone = self.phone
        world = corner_world(phone)
        v = np.full(len(world), self.h / 2.0)
        for _ in range(6):
            t = start + exposure / 2 + phone["readout_s"] * v / self.h
            r, p = self.path.pose(t)
            cam = np.einsum("nji,nj->ni", r, world - p)
            uv = project(phone["lens"], cam)
            v = uv[:, 1]
        seen = (cam[:, 2] > 0) & (uv[:, 0] >= 0) & (uv[:, 0] <= self.w - 1) & (uv[:, 1] >= 0) & (uv[:, 1] <= self.h - 1)
        return np.flatnonzero(seen), uv[seen, 0], uv[seen, 1]


# --- Writing a run -------------------------------------------------------------------------------

BOOT_NS = 5_123_456_789_000  # the phone has been on for a while
STILL_EXPOSURE_S = 0.010
MOVING_EXPOSURE_S = 0.003  # the app's cap while the phone moves

_camera = None


def _start(name, seed, board):
    global _camera
    cv2.setNumThreads(1)
    phone = PHONES[name]
    _camera = Camera(phone, Path(phone, seed), Scene(phone, board, seed))


def _render(job):
    file, start, exposure, noise_seed = job
    # A frame that is already there (from a run that was stopped) isn't rendered again.
    if os.path.exists(file) and cv2.imread(file, cv2.IMREAD_GRAYSCALE) is not None:
        return file
    partial = file + ".part.png"
    cv2.imwrite(partial, _camera.render(start, exposure, noise_seed), [cv2.IMWRITE_PNG_COMPRESSION, 1])
    os.replace(partial, file)
    return file


def frame_plan(phone, path, seed):
    """Every frame the camera takes: (clip, index, true start of exposure, exposure time)."""
    rng = np.random.default_rng(seed + 3000)
    plan = []
    for clip, begin, end in (("still", 0.0, path.still_end), ("move", path.move_start, path.move_end)):
        n = int((end - begin) * phone["fps"])
        starts = begin + np.arange(n) / phone["fps"] + rng.normal(0, 50e-6, n)
        lost = np.zeros(n, bool)
        dropped = phone.get("harder", {}).get("dropped_frames", 0.0)
        if clip == "move" and dropped:
            lost = np.random.default_rng(seed + 4000).random(n) < dropped
            lost[:10] = False
        for i, start in enumerate(starts):
            # The cap on the exposure takes a few frames to set in.
            exposure = MOVING_EXPOSURE_S if clip == "move" and i >= 4 else STILL_EXPOSURE_S
            if not lost[i]:
                plan.append((clip, i, float(start), exposure))
    return plan


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("phone", choices=sorted(PHONES))
    parser.add_argument("--out", required=True)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--board", default=None, help="the board as the app draws it (exported by the benchmark's test)")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--no-frames", action="store_true", help="write everything but the images")
    parser.add_argument("--only", default=None, help="render only frames whose file name contains this")
    parser.add_argument("--imu-in-camera", default=None, help="put the IMU elsewhere: x,y,z in metres (for a control; use with --no-frames)")
    parser.add_argument("--imu-noise", type=float, default=None, help="this many times the IMU's noise and bias drift (use with --no-frames)")
    parser.add_argument("--imu-set", action="append", default=[], metavar="KEY=VALUE", help="change one of the IMU's values, as in --imu-set accel_delay_s=0 (to find what an error comes from; use with --no-frames)")
    parser.add_argument("--title", default=None, help="what to call this run in the results")
    args = parser.parse_args()

    phone = dict(PHONES[args.phone])
    if args.imu_in_camera:
        phone["imu_in_camera_m"] = [float(v) for v in args.imu_in_camera.split(",")]
        if not args.no_frames:
            sys.exit("the frames don't depend on where the IMU is: use --no-frames and the phone's own frames")
    if args.title:
        phone["title"] = args.title
        phone["about"] = f"{PHONES[args.phone]['title']}'s frames again, with the IMU simulated at another place"
    if args.imu_set:
        if not args.no_frames:
            sys.exit("the frames don't depend on the IMU: use --no-frames and the phone's own frames")
        phone["imu"] = dict(phone["imu"])
        for change in args.imu_set:
            key, _, value = change.partition("=")
            if key not in phone["imu"]:
                sys.exit(f"the IMU has no value {key}")
            phone["imu"][key] = json.loads(value)
        phone["about"] = f"{PHONES[args.phone]['title']}'s frames again, with the IMU's {', '.join(args.imu_set)}"
    if args.imu_noise:
        if not args.no_frames:
            sys.exit("the frames don't depend on the IMU's noise: use --no-frames and the phone's own frames")
        phone["imu"] = dict(phone["imu"])
        for key in ("gyro_noise", "accel_noise", "gyro_walk", "accel_walk"):
            phone["imu"][key] = (np.array(phone["imu"][key]) * args.imu_noise).tolist()
        phone["about"] = f"{PHONES[args.phone]['title']}'s frames again, with {args.imu_noise:g} times the IMU noise and bias drift"
    path = Path(phone, args.seed)
    out = os.path.abspath(args.out)
    recording, truth = os.path.join(out, "recording"), os.path.join(out, "truth")
    os.makedirs(os.path.join(recording, "frames"), exist_ok=True)
    os.makedirs(truth, exist_ok=True)

    def stamp(t):
        return BOOT_NS + int(round(t * 1e9))

    # What the phone reports of itself: its image size and which way round the camera sits.
    nominal = " ".join(str(v) for row in NOMINAL_IMU_FROM_CAMERA for v in row)
    with open(os.path.join(recording, "phone.txt"), "w") as f:
        f.write(f"width {phone['width']}\nheight {phone['height']}\nsquare_mm {phone['square_mm']}\nimu_from_camera_nominal {nominal}\n")

    # Frames: stamped on the camera's clock, which is off the IMU's by the time offset.
    plan = frame_plan(phone, path, args.seed)
    camera = Camera(phone, path, Scene(phone, args.board, args.seed))
    with open(os.path.join(recording, "frames.csv"), "w") as f, open(os.path.join(truth, "corners.csv"), "w") as c:
        f.write("clip,file,time_ns,exposure_s,readout_s\n")
        c.write("clip,file,time_ns,ids,points\n")
        for clip, i, start, exposure in plan:
            file = f"frames/{clip}_{i:05d}.png"
            time_ns = stamp(start - phone["time_offset_s"])
            f.write(f"{clip},{file},{time_ns},{exposure},{phone['reported']['readout_s']}\n")
            ids, x, y = camera.corners(start, exposure)
            points = " ".join(f"{a:.4f} {b:.4f}" for a, b in zip(x, y))
            c.write(f"{clip},{file},{time_ns},{' '.join(map(str, ids))},{points}\n")

    # The IMU, while the phone is moved about (and a little around it).
    if "accel_phase_s" in phone["imu"]:
        # Gyroscope and accelerometer as Android delivers them, each at its own times; the app pairs them.
        stamps, gyro, accel_stamps, accel, clean = separate_sensors(phone, path, path.move_start - 0.5, path.move_end + 0.5, args.seed)
        for name, times, values in (("gyro.csv", stamps, gyro), ("accel.csv", accel_stamps, accel)):
            with open(os.path.join(recording, name), "w") as f:
                f.write("time_ns,x,y,z\n")
                for t, v in zip(times, values):
                    f.write(f"{stamp(t)},{v[0]:.9f},{v[1]:.9f},{v[2]:.9f}\n")
    else:
        stamps, gyro, accel, clean = imu_samples(phone, path, path.move_start - 0.5, path.move_end + 0.5, args.seed)
        with open(os.path.join(recording, "imu.csv"), "w") as f:
            f.write("time_ns,gx,gy,gz,ax,ay,az\n")
            for t, g, a in zip(stamps, gyro, accel):
                f.write(f"{stamp(t)},{g[0]:.9f},{g[1]:.9f},{g[2]:.9f},{a[0]:.9f},{a[1]:.9f},{a[2]:.9f}\n")

    # The truth, for scoring only.
    r_ic = imu_from_camera(phone)
    camera_in_imu = -r_ic @ np.array(phone["imu_in_camera_m"])
    t_imu_camera = np.eye(4)
    t_imu_camera[:3, :3], t_imu_camera[:3, 3] = r_ic, camera_in_imu
    with open(os.path.join(truth, "truth.json"), "w") as f:
        json.dump(
            dict(
                phone=args.phone, title=phone["title"], about=phone["about"], control=bool(args.imu_in_camera), imu_noise=args.imu_noise, experiment=bool(args.imu_set), harder=phone.get("harder_words", HARDER) if "harder" in phone else [], seed=args.seed, width=phone["width"], height=phone["height"],
                lens=phone["lens"], T_imu_camera=t_imu_camera.tolist(), imu_in_camera_m=phone["imu_in_camera_m"],
                mounting_deg=phone["mounting_deg"], time_offset_s=phone["time_offset_s"], readout_s=phone["readout_s"],
                reported_readout_s=phone["reported"]["readout_s"], square_mm=phone["square_mm"], imu=phone["imu"], gravity=GRAVITY,
                still_s=path.still_end, moving_s=Path.MOVING_S, fps=phone["fps"],
                moving_gyro_rms=np.sqrt((clean["rate"] ** 2).mean(0)).tolist(), moving_gyro_max=np.abs(clean["rate"]).max(0).tolist(),
                moving_force_std=clean["force"].std(0).tolist(),
            ),
            f, indent=1,
        )
    # The path, for the picture of the phone over the table.
    with open(os.path.join(truth, "path.csv"), "w") as f:
        f.write("clip,index,t,px,py,pz,r00,r01,r02,r10,r11,r12,r20,r21,r22\n")
        for clip, i, start, exposure in plan:
            r, p = path.pose(np.array([start + exposure / 2 + phone["readout_s"] / 2]))
            f.write(f"{clip},{i},{start:.6f}," + ",".join(f"{v:.6f}" for v in list(p[0]) + list(r[0].ravel())) + "\n")

    print(f"{args.phone}: {sum(1 for p in plan if p[0] == 'still')} still frames ({path.still_end:.1f} s), "
          f"{sum(1 for p in plan if p[0] == 'move')} moving frames, {len(stamps)} IMU samples; "
          f"turning while moving {np.sqrt((clean['rate'] ** 2).mean(0)).round(2)} rad/s RMS")
    if args.no_frames:
        return
    jobs = [(os.path.join(recording, f"frames/{clip}_{i:05d}.png"), start, exposure, args.seed * 1_000_003 + n)
            for n, (clip, i, start, exposure) in enumerate(plan)]
    if args.only:
        jobs = [j for j in jobs if args.only in j[0]]
    # Fresh processes: OpenCV's threads don't survive a fork.
    spawn = multiprocessing.get_context("spawn")
    with spawn.Pool(args.workers, initializer=_start, initargs=(args.phone, args.seed, args.board)) as pool:
        for n, _ in enumerate(pool.imap_unordered(_render, jobs, chunksize=8)):
            if n % 200 == 0:
                print(f"  rendered {n} of {len(jobs)}", flush=True)
    print(f"  rendered {len(jobs)} frames into {recording}/frames")


if __name__ == "__main__":
    sys.exit(main())
