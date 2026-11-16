# Dockerized ROS 2 + OpenVINS Backend

Runs the `source` (`vamr_player`), `backend` (`vamr_openvins` wrapping OpenVINS),
and browser visualization bridge (`foxglove_bridge`) defined in
[`docs/backend-interface.md`](../docs/backend-interface.md).

For a full walkthrough (including downloading and converting a public UZH demo
dataset), see [`docs/backend-tutorial.md`](../docs/backend-tutorial.md).

## Prerequisites

- **macOS (Apple Silicon or Intel):** Install [OrbStack](https://orbstack.dev/)
  (`brew install --cask orbstack`) or [Docker Desktop](https://www.docker.com/products/docker-desktop/).
- **Linux:** Install Docker Engine and the Docker Compose plugin.

## Running a dataset

```sh
./scripts/run_demo.sh /path/to/your/recording
```

The first run builds the ROS 2 Humble + OpenVINS container image (which takes a
few minutes on first build and is cached afterward).

### Viewing in the browser (Lichtblick / Foxglove)

1. Open [Lichtblick](https://app.lichtblick.dev/) in your browser (or desktop app).
2. Choose **Open connection** → **Foxglove WebSocket** → `ws://localhost:8765`.
3. Add panels for:
   - **3D** (`world` frame, `/slam/pose`, `/slam/path`, `/slam/landmarks`)
   - **Image** (`/camera/image_raw` or `/ov_msckf/trackhist`)

## Running unit tests locally

The config-generation and dataset-validation unit tests do not require ROS 2 or Docker:

```sh
PYTHONPATH=ros2_ws/src/vamr_player:ros2_ws/src/vamr_openvins \
  pytest ros2_ws/src/vamr_player/test ros2_ws/src/vamr_openvins/test
```
