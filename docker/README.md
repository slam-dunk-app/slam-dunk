# Dockerized ROS 2 Multi-Backend Image

Runs the `source` (`slam_dunk_player`), a SLAM backend (`slam_dunk_openvins` or headless
`slam_dunk_orbslam3`), and browser visualization bridge (`foxglove_bridge`) defined
in [`docs/backend-interface.md`](../docs/backend-interface.md).

For a full walkthrough (including downloading and converting a public UZH demo
dataset), see [`docs/backend-tutorial.md`](../docs/backend-tutorial.md).

The same image also runs the hub (the `hub` service in
[`docker-compose.yml`](docker-compose.yml), started by `scripts/hub.sh`; see
[`hub/README.md`](../hub/README.md)).

## Prerequisites

- **macOS (Apple Silicon or Intel):** Install [OrbStack](https://orbstack.dev/)
  (`brew install --cask orbstack`) or [Docker Desktop](https://www.docker.com/products/docker-desktop/).
- **Linux:** Install Docker Engine and the Docker Compose plugin.

## Running a dataset

```sh
./scripts/run_demo.sh /path/to/your/recording [playback-rate] [--backend openvins|orbslam3|orbslam3-mono] [--record [<output-dir>]] [--no-bridge]
```

To compare multiple backends on the same dataset:

```sh
./scripts/compare_backends.sh /path/to/your/recording --backends openvins,orbslam3,orbslam3-mono --rate 0.5
```

`--record` saves the run (default `./runs/`): the output topics as an MCAP bag
and `result.json` saying whether the backend processed the whole recording. It
stops once the backend has, and exits with an error if it couldn't.

The first run pulls the pre-built multi-arch image
(`ghcr.io/slam-dunk-app/slam-dunk:latest`, supporting both `linux/amd64` and
`linux/arm64`) so setup typically finishes in under a minute, falling back to a
local build if the registry image isn't reachable.

- Pass `--build` to build locally (for example after editing `ros2_ws/` or
  `hub/`), or `--pull` to refresh the pre-built image.
- Override the image name or tag with `SLAM_DUNK_IMAGE` (e.g.
  `SLAM_DUNK_IMAGE=slam-dunk-backend:local ./scripts/run_demo.sh ... --build`).

> **Maintainer note:** After the first `Backend image` workflow run publishes
> the package to GHCR, set the `slam-dunk` package visibility to
> **Public** in GitHub Packages so anyone can pull without `docker login`.

### Viewing in the browser (Lichtblick / Foxglove)

1. Open [Lichtblick](https://app.lichtblick.dev/) in your browser (or desktop app).
2. Choose **Open connection** → **Foxglove WebSocket** → `ws://localhost:8765`.
3. Add panels for:
   - **3D** (`world` frame, `/slam/pose`, `/slam/path`, `/slam/landmarks`)
   - **Image** (`/camera/image_raw` or `/ov_msckf/trackhist`)

## Running unit tests

```sh
./scripts/run_tests.sh
```

runs the tests of the ROS 2 packages (`slam_dunk_player`, `slam_dunk_bringup`,
`slam_dunk_openvins`, `slam_dunk_orbslam3`), the hub, and the comparison scripts
inside the image, with the Python packages they actually use.
