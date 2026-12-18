<img src="design/app-icon/png/icon-graphite-256.png" alt="" width="96" align="right">

# SLAM Dunk

**SLAM demo in 5 minutes.** Record a dataset with your phone, then watch
visual-inertial SLAM run on it on your laptop. As simple as it gets.

[Website](https://slam-dunk-app.github.io) · A mini project for Vision
Algorithms for Mobile Robotics (UZH/ETH, fall 2026).

## Quick start

1. Install the [Android app](https://github.com/slam-dunk-app/slam-dunk/releases/latest/download/slam-dunk.apk)
   (Android 10 or later).
2. Start the hub on your laptop (needs Docker):

   ```sh
   ./scripts/hub.sh
   ```

3. Pair the phone in the hub, record, then *Process* and *Play* the recording.

The hub runs [OpenVINS](https://docs.openvins.com) in Docker through ROS 2.
The app can also calibrate the camera and how it sits to the IMU, from a
printed board: [`docs/calibration.md`](docs/calibration.md). Live streaming and
other backends are not built yet.

## Repository

| Directory | What | Docs |
|---|---|---|
| [`android/`](android) | The recording app, with its calibration | [`android/README.md`](android/README.md), [`docs/recorder.md`](docs/recorder.md), [`docs/calibration.md`](docs/calibration.md) |
| [`calibration_sim/`](calibration_sim) | Checks the app's calibration on simulated phones | [`calibration_sim/README.md`](calibration_sim/README.md) |
| [`design/`](design) | The app's design system and behaviour | [`design/README.md`](design/README.md) |
| [`hub/`](hub) | Web app: pairing, library, processing, viewer | [`hub/README.md`](hub/README.md), [`docs/phone-transfer.md`](docs/phone-transfer.md) |
| [`ros2_ws/`](ros2_ws), [`docker/`](docker) | Dataset player and OpenVINS backend | [`docs/backend-interface.md`](docs/backend-interface.md), [`docs/backend-tutorial.md`](docs/backend-tutorial.md) |
| [`vamr_dataset/`](vamr_dataset) | Writes and checks the dataset format | [`docs/dataset-format.md`](docs/dataset-format.md) |
| [`importers/mars/`](importers/mars) | Imports recordings from the MARS logger | [`importers/mars/README.md`](importers/mars/README.md) |

## Development

| Part | Needs |
|---|---|
| `vamr_dataset/`, `importers/` | [uv](https://docs.astral.sh/uv/) |
| `design/` | Node.js 24; Chromium and ffmpeg for the smoke test, stills and videos |
| `android/` | JDK 21, the Android SDK (platform 37, build-tools 36.0.0); uv and Node.js for some tests |
| `ros2_ws/`, `hub/` | Docker; Node.js 22+ to work on the hub's web app |

Lock files pin the libraries. [`flake.nix`](flake.nix) provides all of it for
Nix users (`nix develop`); Nix is optional.

```sh
uv run check-dataset <dataset-dir>                      # check a recording
uv run pytest vamr_dataset/tests importers/mars/tests   # Python tests
./scripts/run_tests.sh                                  # backend and hub tests, in Docker
```

## Course

- [Project brief](project_description.md)
- [Supervisor's project description and FAQ](https://docs.google.com/document/d/1UZMFMlPbsW2nUMbi_L9CFvf7PW4Wn4dcIYOyNWpaLNY/edit)
