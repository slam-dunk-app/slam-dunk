<img src="design/app-icon/png/icon-graphite-256.png" alt="" width="96" align="right">

# SLAM Dunk

Zero-friction smartphone VIO / SLAM: record with your phone, see SLAM run on
your laptop.

> **Vision Algorithms for Mobile Robotics (VAMR) — UZH (Fall 2026)**  
> *“It’s 2026—why can’t I just record a dataset with my smartphone and demonstrate visual odometry/SLAM in five minutes?”*

**[📲 Download the Android recording app](https://github.com/slam-dunk-app/slam-dunk/releases/latest/download/slam-dunk.apk)** (latest release, Android 10+)

---

## 🎯 Project Overview

Record a dataset with an Android phone and watch visual-inertial SLAM run on
it on your laptop, with as little setup as possible:

1. **Record** with the SLAM Dunk app: camera frames with their exposure
   metadata, the IMU, GPS, magnetometer and barometer (each sensor can be
   switched off), written straight into one
   [dataset format](docs/dataset-format.md). Focus is
   fixed; exposure is held at one flicker period of the local lights by
   default.
2. **Transfer:** pair the phone with the laptop once by scanning a QR code.
   From then on, whenever the laptop is on the phone's hotspot and the app is
   open, the laptop fetches new recordings by itself.
3. **Process and view:** the hub on the laptop plays a recording through
   [OpenVINS](https://docs.openvins.com) in a ROS 2 Docker image and shows the
   result in a viewer made for SLAM.

Not built yet: live streaming, calibration (the app records the phone's own
factory calibration), other backends such as ORB-SLAM3 or VINS-Mono, and
trajectory evaluation. The [backend interface](docs/backend-interface.md) is
designed so other backends can be added.

```
[ Laptop: ./scripts/hub.sh ]  -->  Hub opens in the browser, shows a pairing code
              |
[ Phone: scan the code ]      -->  Paired, with the laptop on the phone's hotspot
              |
[ Phone: record ]             -->  The hub fetches the recording by itself
              |
[ Hub: Process ]              -->  OpenVINS in Docker, through ROS 2
              |
[ Hub: Play ]                 -->  Trajectory, map, features and status in the viewer
```

---

## 📖 Documentation

- [`docs/dataset-format.md`](docs/dataset-format.md): the dataset format every
  recording is stored in.
- [`docs/recorder.md`](docs/recorder.md): how the app records, and why.
- [`docs/phone-transfer.md`](docs/phone-transfer.md): pairing and the
  phone-to-laptop protocol.
- [`docs/backend-interface.md`](docs/backend-interface.md) and
  [`docs/backend-tutorial.md`](docs/backend-tutorial.md): the ROS 2 topics a
  backend uses, and how to run one.
- [`hub/README.md`](hub/README.md), [`android/README.md`](android/README.md),
  [`design/README.md`](design/README.md),
  [`docker/README.md`](docker/README.md): the parts.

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
minute; pass `--build` to build locally) and opens the hub in the browser.
Pair the phone there, or drop a recording onto the page (the folder or the
`.zip` the app shares). *Process* plays it through OpenVINS; *Play* opens the
result in a viewer made for SLAM, with the trajectory, the map, the camera
image with the tracked features, and the tracking status. See
[`hub/README.md`](hub/README.md); to run the backend from the command line or
with Lichtblick, see [`docs/backend-tutorial.md`](docs/backend-tutorial.md).

---

## 🧰 Converting a recording

All recordings are converted into one [dataset format](docs/dataset-format.md)
(rosbag2 with camera images, lossless or JPEG, and `/imu/data_raw`, plus
`recording.yaml`)
before anything else touches them. The Python tools need
[uv](https://docs.astral.sh/uv/getting-started/installation/):

```sh
uv run mars2dataset <mars-recording-dir> <dataset-dir>   # MARS logger (Android)
uv run check-dataset <dataset-dir>                       # check any dataset
uv run pytest vamr_dataset/tests importers/mars/tests    # tests
```

- [`vamr_dataset/`](vamr_dataset): writes and checks the format.
- [`importers/mars/`](importers/mars): importer for the MARS logger, our
  first recorder.

---

## 🎨 Recording app design

The recording app's design system lives in [`design/`](design): design tokens,
the behaviour of every screen, the liquid glass, icons, and an interactive
reference mock with stills and videos built from them. The Android app reads
it at build time; it is meant to serve iOS and web apps as well. Start with [`design/README.md`](design/README.md).

---

## 📱 Recording app

The Android app in [`android/`](android) records camera, IMU, GPS,
magnetometer and barometer straight into the dataset format, with fixed focus.
By default it uses the widest back camera and holds exposure at one flicker
period of the local lights (10 ms on a 50 Hz grid); camera, frame rate,
exposure and power grid are settings. It runs on Android 10 and later.
[Download the latest release](https://github.com/slam-dunk-app/slam-dunk/releases/latest/download/slam-dunk.apk) ([all releases](https://github.com/slam-dunk-app/slam-dunk/releases)).
Build, test, install and release:
[`android/README.md`](android/README.md). How it records:
[`docs/recorder.md`](docs/recorder.md).

---

## 📚 Core References & Useful Links

- **Course Project Brief**: [project_description.md](project_description.md)
- **Supervisor's Project Description & FAQ** (living Google Doc, updated as questions come up): [Google Doc](https://docs.google.com/document/d/1UZMFMlPbsW2nUMbi_L9CFvf7PW4Wn4dcIYOyNWpaLNY/edit)
- **Sensor Logging**: [Mobile AR Sensor Logger](https://github.com/OSUPCVLab/mobile-ar-sensor-logger) (Huai et al., IEEE SENSORS 2019)
- **Calibration**: [Kalibr](https://github.com/ethz-asl/kalibr) | [Kalibr ROS 2](https://github.com/roboticsmick/kalibr_ros2)
- **SLAM Backends**:
  - [OpenVINS (Documentation & Install)](https://docs.openvins.com/gs-installing.html)
  - [ORB-SLAM3 ROS 2](https://github.com/Mechazo11/ros2_orb_slam3)
  - [VINS-MONO ROS 2](https://github.com/dongbo19/VINS-MONO-ROS2)
- **Prior Art / Prototypes**:
  - [visloc-rs](https://rsasaki0109.github.io/visloc-rs/) (Visual localization in Rust / WebAssembly)
  - [Apple ARKit](https://developer.apple.com/documentation/arkit) & [Google ARCore](https://developers.google.com/ar)
  - [ros2-mobile-sensor-bridge](https://github.com/VedantC2307/ros2-mobile-sensor-bridge)
