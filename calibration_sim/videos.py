# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy", "opencv-python-headless"]
# ///
"""Makes a video of each simulated calibration: on the left what the phone's screen shows while
calibrating (the camera's image, the corners the app found, the views it took), on the right
the phone over the table, seen from outside.

    uv run videos.py out            # writes out/<phone>/video.mp4 and poster.jpg

The left half is drawn from the frames the app was given and from what the app reported for each
(result/progress.csv). The right half is drawn from the simulated path; the app never saw it.
Needs ffmpeg.
"""

import argparse
import csv
import glob
import json
import os
import subprocess
import sys

import cv2
import numpy as np

from phones import PHONES
from sim import PAPER_MM, Path, R_DOWN, Scene, exp_so3, imu_from_camera, rays

csv.field_size_limit(10**9)

HEIGHT = 480
OUTSIDE = 480
FPS = 30  # every frame, at its true speed
GREEN, AMBER, BLUE, RED = (90, 220, 120), (60, 190, 255), (255, 170, 60), (70, 70, 240)


def look_at(eye, target):
    """A camera at `eye` looking at `target`, z up: rotation (world from camera) and position."""
    z = (target - eye) / np.linalg.norm(target - eye)
    x = np.cross(z, [0.0, 0.0, 1.0])
    x /= np.linalg.norm(x)
    return np.stack([x, np.cross(z, x), z], 1), eye


class Outside:
    """The table from a fixed place beside it."""

    def __init__(self, phone, scene):
        self.phone = phone
        self.r, self.eye = look_at(np.array([0.55, -0.8, 0.8]), np.array([0.0, 0.0, 0.14]))
        self.focal = 520.0
        canvas = np.full((OUTSIDE, OUTSIDE, 3), (58, 54, 50), np.uint8)
        # The table and the paper on it, warped into the picture.
        half = 0.9
        table = np.array([[-half, half, 0], [half, half, 0], [half, -half, 0], [-half, -half, 0]])
        wood = cv2.cvtColor((255 * np.clip(scene.table, 0, 1) ** (1 / 2.2)).astype(np.uint8), cv2.COLOR_GRAY2BGR)
        wood = (wood * np.array([0.78, 0.9, 1.0])).astype(np.uint8)
        n = wood.shape[0]
        source = np.array([[n / 2 - half * 1000, n / 2 - half * 1000], [n / 2 + half * 1000, n / 2 - half * 1000], [n / 2 + half * 1000, n / 2 + half * 1000], [n / 2 - half * 1000, n / 2 + half * 1000]], np.float32)
        self._paste(canvas, wood, source, table)
        w, h = PAPER_MM[0] / 2000, PAPER_MM[1] / 2000
        paper = cv2.resize((255 * np.clip(scene.paper, 0, 1) ** (1 / 2.2)).astype(np.uint8), (420, 594), interpolation=cv2.INTER_AREA)
        paper = cv2.cvtColor(paper, cv2.COLOR_GRAY2BGR)
        self._paste(canvas, paper, np.array([[0, 0], [420, 0], [420, 594], [0, 594]], np.float32), np.array([[-w, h, 0], [w, h, 0], [w, -h, 0], [-w, -h, 0]]))
        self.background = canvas

        # The phone's body around its camera, in the phone's (the IMU's) axes: x right, y up, z out of the screen.
        r_ic = imu_from_camera(phone)
        self.r_ci = r_ic.T
        self.imu_in_camera = np.array(phone["imu_in_camera_m"])
        imu = r_ic @ self.imu_in_camera  # from the camera, in the phone's axes
        # The camera sits near the top of the phone, lower if the IMU sits above it.
        centre = np.array([np.clip(imu[0] / 2, -0.024, 0.024), -0.052 if imu[1] < 0.01 else -0.04 + imu[1], 0.004])
        sx, sy, sz = 0.037, 0.078, 0.0045
        self.body = centre + np.array([[x * sx, y * sy, z * sz] for z in (1, -1) for x, y in ((-1, 1), (1, 1), (1, -1), (-1, -1))])
        # The image's corners as rays, for the camera's view on the table.
        u = np.array([0.0, phone["width"] - 1.0, phone["width"] - 1.0, 0.0])
        v = np.array([0.0, 0.0, phone["height"] - 1.0, phone["height"] - 1.0])
        self.corner_rays = rays(phone["lens"], u, v)

    def pixels(self, points):
        cam = (points - self.eye) @ self.r
        return np.stack([OUTSIDE / 2 + self.focal * cam[:, 0] / cam[:, 2], OUTSIDE / 2 + self.focal * cam[:, 1] / cam[:, 2]], 1)

    def _paste(self, canvas, image, source, world):
        target = self.pixels(world).astype(np.float32)
        m = cv2.getPerspectiveTransform(source, target)
        warped = cv2.warpPerspective(image, m, (OUTSIDE, OUTSIDE), flags=cv2.INTER_AREA)
        mask = cv2.warpPerspective(np.full(image.shape[:2], 255, np.uint8), m, (OUTSIDE, OUTSIDE))
        canvas[mask > 127] = warped[mask > 127]

    def draw(self, r_wc, p_wc):
        canvas = self.background.copy()
        # What the camera sees of the table.
        d = self.corner_rays @ r_wc.T
        reach = np.where(d[:, 2] < -0.05, -p_wc[2] / np.minimum(d[:, 2], -0.05), 1.2)
        ground = p_wc + np.minimum(reach, 1.2)[:, None] * d
        foot = self.pixels(ground).astype(np.int32)
        shade = canvas.copy()
        cv2.fillPoly(shade, [foot], (235, 205, 120))
        canvas = cv2.addWeighted(shade, 0.22, canvas, 0.78, 0)
        cam_px = self.pixels(p_wc[None])[0].astype(int)
        for corner in foot:
            cv2.line(canvas, tuple(cam_px), tuple(int(c) for c in corner), (235, 205, 120), 1, cv2.LINE_AA)
        # The phone.
        r_wi = r_wc @ self.r_ci
        body = self.pixels(p_wc + self.body @ r_wi.T).astype(np.int32)
        front, back = body[:4], body[4:]
        # The screen faces the viewer when its normal points towards the eye.
        facing = float((self.eye - p_wc) @ r_wi[:, 2]) > 0
        for a, b in zip(front, back):
            cv2.line(canvas, tuple(int(c) for c in a), tuple(int(c) for c in b), (20, 20, 20), 2, cv2.LINE_AA)
        cv2.fillPoly(canvas, [back if facing else front], (30, 30, 30), cv2.LINE_AA)
        cv2.fillPoly(canvas, [front if facing else back], (62, 58, 56) if facing else (38, 36, 36), cv2.LINE_AA)
        cv2.polylines(canvas, [front if facing else back], True, (150, 150, 150), 1, cv2.LINE_AA)
        imu_px = self.pixels((p_wc + r_wc @ self.imu_in_camera)[None])[0].astype(int)
        cv2.circle(canvas, tuple(cam_px), 5, BLUE, -1, cv2.LINE_AA)
        cv2.circle(canvas, tuple(imu_px), 5, RED, -1, cv2.LINE_AA)
        cv2.circle(canvas, (18, OUTSIDE - 40), 5, BLUE, -1, cv2.LINE_AA)
        cv2.putText(canvas, "camera", (30, OUTSIDE - 35), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (235, 235, 235), 1, cv2.LINE_AA)
        cv2.circle(canvas, (18, OUTSIDE - 18), 5, RED, -1, cv2.LINE_AA)
        cv2.putText(canvas, "IMU (the app is not told where)", (30, OUTSIDE - 13), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (235, 235, 235), 1, cv2.LINE_AA)
        return canvas


def screen(image, taken, seen, label, scale):
    """The camera's image as the phone shows it upright, with the app's dots and a label."""
    small = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
    small = cv2.cvtColor(small, cv2.COLOR_GRAY2BGR)
    for x, y in taken:
        cv2.circle(small, (int(x * scale), int(y * scale)), 2, AMBER, -1, cv2.LINE_AA)
    for x, y in seen:
        cv2.circle(small, (int(x * scale), int(y * scale)), 3, GREEN, -1, cv2.LINE_AA)
    upright = np.ascontiguousarray(cv2.rotate(small, cv2.ROTATE_90_CLOCKWISE))
    cv2.rectangle(upright, (0, 0), (upright.shape[1], 30), (25, 25, 25), -1)
    cv2.putText(upright, label, (8, 21), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (240, 240, 240), 1, cv2.LINE_AA)
    return upright


def make(folder):
    with open(os.path.join(folder, "truth", "truth.json")) as f:
        truth = json.load(f)
    phone = PHONES[truth["phone"]]
    path = Path(phone, truth["seed"])
    board = os.path.join(os.path.dirname(folder), "board.png")
    outside = Outside(phone, Scene(phone, board, truth["seed"]))
    frames = {}
    with open(os.path.join(folder, "recording", "frames.csv")) as f:
        for row in csv.DictReader(f):
            frames[row["file"]] = row
    poses = {}
    with open(os.path.join(folder, "truth", "path.csv")) as f:
        for row in csv.DictReader(f):
            poses[f"frames/{row['clip']}_{int(row['index']):05d}.png"] = np.array([float(row[k]) for k in ("px", "py", "pz", "r00", "r01", "r02", "r10", "r11", "r12", "r20", "r21", "r22")])
    with open(os.path.join(folder, "result", "progress.csv")) as f:
        shown = list(csv.DictReader(f))

    scale = HEIGHT / phone["width"]
    left = int(round(phone["height"] * scale / 2)) * 2
    size = (left + OUTSIDE, HEIGHT)
    video = os.path.join(folder, "video.mp4")
    encoder = subprocess.Popen(
        ["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{size[0]}x{size[1]}", "-r", str(FPS), "-i", "-",
         # The sensor's noise costs most of the bits; a light denoise keeps the file small.
         "-vf", "hqdn3d=2:2:5:5", "-c:v", "libx264", "-preset", "slow", "-crf", "30", "-pix_fmt", "yuv420p", "-movflags", "+faststart", video],
        stdin=subprocess.PIPE,
    )
    taken = np.zeros((0, 2))
    views = 0
    first_move = None
    poster = None
    times = [int(frames[row["file"]]["time_ns"]) / 1e9 for row in shown]
    written = 0
    for n, row in enumerate(shown):
        seen = np.array(row["seen"].split(), float).reshape(-1, 2)
        if int(row["views"]) > views:
            views = int(row["views"])
            taken = np.concatenate([taken, seen])
        time_s = times[n]
        if row["clip"] == "move" and first_move is None:
            first_move = time_s
        # At true speed: a frame stays until the next one comes, also where frames were dropped.
        until = times[n + 1] if n + 1 < len(shown) else time_s + 1 / FPS
        repeats = int(round((until - times[0]) * FPS)) - written
        if repeats <= 0:
            continue
        if row["clip"] == "still":
            label = f"Views {views} / 30"
        else:
            since = time_s - first_move
            label = "Hold still" if since < Path.STILL_S else f"Move the phone  {max(0, int(Path.MOVING_S - since)):d} s"
        image = cv2.imread(os.path.join(folder, "recording", row["file"]), cv2.IMREAD_GRAYSCALE)
        pose = poses[row["file"]]
        frame = np.zeros((HEIGHT, size[0], 3), np.uint8)
        upright = screen(image, taken, seen, label, scale)
        frame[:, :left] = cv2.resize(upright, (left, HEIGHT))
        frame[:, left:] = outside.draw(pose[3:].reshape(3, 3), pose[:3])
        for _ in range(repeats):
            encoder.stdin.write(frame.tobytes())
        written += repeats
        if row["clip"] == "move" and poster is None and time_s - first_move > 20:
            poster = frame
    encoder.stdin.close()
    if encoder.wait() != 0:
        sys.exit("ffmpeg failed")
    if poster is not None:
        cv2.imwrite(os.path.join(folder, "poster.jpg"), poster, [cv2.IMWRITE_JPEG_QUALITY, 85])
    print(f"{video}: {os.path.getsize(video) / 1e6:.1f} MB, {written / FPS:.0f} s")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("out")
    parser.add_argument("phones", nargs="*")
    args = parser.parse_args()
    for folder in sorted(glob.glob(os.path.join(args.out, "*"))):
        if os.path.exists(os.path.join(folder, "result", "progress.csv")) and (not args.phones or os.path.basename(folder) in args.phones):
            make(folder)


if __name__ == "__main__":
    main()
