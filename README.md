# Zero-Friction Smartphone VIO / SLAM

> **Vision Algorithms for Mobile Robotics (VAMR) — UZH (Fall 2026)**  
> *“It’s 2026—why can’t I just record a dataset with my smartphone and demonstrate visual odometry/SLAM in five minutes?”*

**[📲 Download the Android recording app](https://github.com/VAMR-Team/slam_smartphone/releases/latest/download/vamr-recorder.apk)** (latest release, Android 10+)

---

## 🎯 Project Overview

This project builds an end-to-end, zero-friction pipeline enabling anyone with a standard smartphone and a laptop to:
1. Capture synchronized camera frames (with locked focus & exposure) and high-rate IMU streams.
2. Transfer or stream the dataset directly to a laptop via a simple QR code pairing mechanism.
3. Automatically calibrate or use pre-calibrated sensor profiles via Kalibr.
4. Execute and benchmark state-of-the-art Visual-Inertial Odometry / SLAM backends (**OpenVINS**, **ORB-SLAM3**, **VINS-Mono**) inside a containerized ROS 2 environment with a single command.
5. Quantitatively evaluate trajectory accuracy (ATE / RPE) using [`evo`](https://github.com/MichaelGrupp/evo).

---

## 📖 Key Documentation

For the full architectural blueprint, technical specifications, roadmap, and reference catalog, see:
👉 **[PROJECT_PLAN.md](PROJECT_PLAN.md)**

The plan covers:
- **System Architecture**: High-level flow, phone sensor interface, transfer layer, ROS 2 data backbone, and web dashboard.
- **VIO/SLAM Challenges**: Rolling shutter compensation, camera-IMU hardware synchronization, auto-focus/exposure locks, and coordinate frame alignment.
- **Backends**: Comparison between OpenVINS (filter-based, native rolling shutter), ORB-SLAM3 (graph-based optimization), and VINS-Mono.
- **Phased Checklist**: Pragmatic, milestone-driven steps from initial prototype to final benchmark.
- **LLM Context & Guidelines**: Explicit instructions for AI agents working in this codebase.

---

## 🚀 Vision: Target User Workflow

```
[ Laptop: ./quickstart.sh ]  -->  Opens Web Dashboard with QR Code
              |
[ Smartphone Scans QR ]     -->  Connects to Local Bridge
              |
[ Capture / Stream Run ]    -->  Synced frames (30fps) + IMU (200Hz)
              |
[ Dockerized ROS 2 Stack ]  -->  Runs Kalibr (if needed) & SLAM Backend
              |
[ Interactive Output ]      -->  Real-time 3D trajectory in Foxglove / Web UI
```

---

## 🛠️ Development environment

Install what the part you work on needs:

| Part | Needs |
|---|---|
| Python tools ([`vamr_dataset/`](vamr_dataset), [`importers/`](importers)) | [uv](https://docs.astral.sh/uv/) (it fetches Python and the packages in `uv.lock`) |
| Design system ([`design/`](design)) | Node.js 24; Chromium and ffmpeg for the smoke test, stills and videos |
| Android app ([`android/`](android)) | JDK 21, the Android SDK (platform 37, build-tools 36.0.0); uv and Node.js for some tests |
| Backend and hub ([`ros2_ws/`](ros2_ws), [`hub/`](hub)) | Docker; Node.js 22+ only to work on the hub's web app |

Libraries are pinned by each part's lock file (`uv.lock`,
`design/package-lock.json`, the Gradle version catalog and wrapper).

**With Nix (optional).** [`flake.nix`](flake.nix) provides all of the above
at pinned versions: run `nix develop`, or `direnv allow` once with
[nix-direnv](https://github.com/nix-community/nix-direnv). The commands in
the READMEs then work unchanged. Nix is never required.

---

## 🛰️ Processing and viewing a recording

```sh
./scripts/hub.sh
```

pulls the pre-built multi-arch Docker image on first run (typically under a
minute; pass `--build` to build locally) and opens the hub in the browser. Drop
a recording from the recording app onto it (the folder or the `.zip` the app
shares): it is played through OpenVINS and then opens in a viewer made for
SLAM, with the trajectory, the map, the camera image with the tracked features,
and the tracking status. Earlier runs stay listed. See
[`hub/README.md`](hub/README.md); to run the backend from the command line or
with Lichtblick, see [`docs/backend-tutorial.md`](docs/backend-tutorial.md).

---

## 🧰 Converting a recording

All recordings are converted into one [dataset format](docs/dataset-format.md)
(rosbag2 with `/camera/image_raw` and `/imu/data_raw`, plus `recording.yaml`)
before anything else touches them. The Python tools need
[uv](https://docs.astral.sh/uv/getting-started/installation/):

```sh
uv run mars2dataset <mars-recording-dir> <dataset-dir>   # MARS logger (Android)
uv run check-dataset <dataset-dir>                       # check any dataset
uv run pytest vamr_dataset/tests importers/mars/tests    # tests
```

- [`vamr_dataset/`](vamr_dataset): writes and checks the format.
- [`importers/mars/`](importers/mars): MARS logger importer. Removable by deleting the directory.

---

## 🎨 Recording app design

The recording app's design system lives in [`design/`](design): design tokens,
the behaviour of every screen, the liquid glass, icons, and an interactive
reference mock with stills and videos built from them. Android, iOS and the
web read it at build time. Start with [`design/README.md`](design/README.md).

---

## 📱 Recording app

The Android app in [`android/`](android) records camera, IMU and GPS straight
into the dataset format, with the ultra-wide lens, fixed focus and exposure
capped at 10 ms. It runs on Android 10 and later.
[Download the latest release](https://github.com/VAMR-Team/slam_smartphone/releases/latest/download/vamr-recorder.apk) ([all releases](https://github.com/VAMR-Team/slam_smartphone/releases)).
Build, test, install and release:
[`android/README.md`](android/README.md). How it records:
[`docs/recorder.md`](docs/recorder.md).

The app also calibrates the camera (intrinsics and distortion) on the phone:
print the board from the app, show it to the camera, and every recording
carries the result. As an option it then measures how the camera sits to the
IMU (rotation, time offset and, with brisk motion, distance) from a minute of
moving the phone; otherwise that comes from the phone, and the backend
refines it. See [`docs/calibration.md`](docs/calibration.md).

---

## 📚 Core References & Useful Links

- **Course Project Brief**: [project_description.md](project_description.md)
- **Supervisor's Project Description & FAQ** (living Google Doc, updated as questions come up): [Google Doc](https://docs.google.com/document/d/1UZMFMlPbsW2nUMbi_L9CFvf7PW4Wn4dcIYOyNWpaLNY/edit)
- **Sensor Logging**: [Mobile AR Sensor Logger](https://github.com/OSUPCVLab/mobile-ar-sensor-logger) (Huai et al., IEEE SENSORS 2019)
- **Calibration**: [Kalibr](https://github.com/ethz-asl/kalibr) (ROS 1, in Docker; why not a ROS 2 port: see [PROJECT_PLAN.md](PROJECT_PLAN.md#kalibr-choice-checked-2026-11-12))
- **SLAM Backends**:
  - [OpenVINS (Documentation & Install)](https://docs.openvins.com/gs-installing.html)
  - [ORB-SLAM3 ROS 2](https://github.com/Mechazo11/ros2_orb_slam3)
  - [VINS-MONO ROS 2](https://github.com/dongbo19/VINS-MONO-ROS2)
- **Prior Art / Prototypes**:
  - [visloc-rs](https://rsasaki0109.github.io/visloc-rs/) (Visual localization in Rust / WebAssembly)
  - [Apple ARKit](https://developer.apple.com/documentation/arkit) & [Google ARCore](https://developers.google.com/ar)
  - [ros2-mobile-sensor-bridge](https://github.com/VedantC2307/ros2-mobile-sensor-bridge)
