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

3. Connect the laptop to your phone's hotspot and pair the two with
   **Pair a phone** in the hub.
4. Record. The recording comes over to the laptop by itself.
5. Open it in the hub, click **Process** next to a backend and press play.

The hub runs [OpenVINS](https://docs.openvins.com) and
[ORB-SLAM3](https://github.com/UZ-SLAMLab/ORB_SLAM3), the latter with or
without the IMU, in Docker through ROS 2, and shows their results side by side.
You can also [add your own backend](docs/backend-interface.md#adding-a-backend).

The app can calibrate the camera, and how it sits to the IMU, from a board on
the laptop's screen: [`docs/calibration.md`](docs/calibration.md). Live
streaming is not built yet.

## Repository

| Directory | What | Docs |
|---|---|---|
| [`android/`](android) | The recording app, with its calibration | [`android/README.md`](android/README.md), [`docs/recorder.md`](docs/recorder.md), [`docs/calibration.md`](docs/calibration.md) |
| [`calibration_sim/`](calibration_sim) | Checks the app's calibration on simulated phones | [`calibration_sim/README.md`](calibration_sim/README.md) |
| [`design/`](design) | The app's design system and behaviour | [`design/README.md`](design/README.md) |
| [`hub/`](hub) | Web app: pairing, library, processing, viewer | [`hub/README.md`](hub/README.md), [`docs/phone-transfer.md`](docs/phone-transfer.md) |
| [`ros2_ws/`](ros2_ws), [`docker/`](docker) | Dataset player and the SLAM backends | [`docs/backend-interface.md`](docs/backend-interface.md), [`docs/backend-tutorial.md`](docs/backend-tutorial.md) |
| [`slam_dunk_dataset/`](slam_dunk_dataset) | Writes and checks the dataset format | [`docs/dataset-format.md`](docs/dataset-format.md) |

## Development

| Part | Needs |
|---|---|
| `slam_dunk_dataset/` | [uv](https://docs.astral.sh/uv/) |
| `design/` | Node.js 24; Chromium and ffmpeg for the smoke test, stills and videos |
| `android/` | JDK 21, the Android SDK (platform 37, build-tools 36.0.0); uv and Node.js for some tests |
| `ros2_ws/`, `hub/` | Docker; Node.js 22+ to work on the hub's web app |

Lock files pin the libraries. [`flake.nix`](flake.nix) provides all of it for
Nix users (`nix develop`); Nix is optional.

```sh
uv run check-dataset <dataset-dir>                      # check a recording
uv run pytest slam_dunk_dataset/tests                   # Python tests
./scripts/run_tests.sh                                  # backend and hub tests, in Docker
```

## Course

- [Project brief](project_description.md)
- [Supervisor's project description and FAQ](https://docs.google.com/document/d/1UZMFMlPbsW2nUMbi_L9CFvf7PW4Wn4dcIYOyNWpaLNY/edit)
