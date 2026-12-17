# Running the Backend Pipeline

## Prerequisites

- Docker (OrbStack / Docker Desktop on macOS or Windows, Docker Engine + Compose on Linux) with ~10 GB free disk space
- `uv` and `curl` (only if converting the sample demo dataset)

## 1. Get the repository

```sh
git clone https://github.com/slam-dunk-app/slam-dunk.git
cd slam-dunk
```

In an existing clone, `git checkout main && git pull` instead.

## 2. Get a dataset

**Option A — Phone recording:** place your recording folder (`recording.yaml` + `bag/`) in `./datasets/<name>/`.

**Option B — Public UZH demo dataset:**

```sh
mkdir -p datasets/raw
curl -L https://download.ifi.uzh.ch/rpg/web/datasets/davis/shapes_translation.zip \
  -o datasets/raw/shapes_translation.zip

PYTHONPATH=vamr_dataset/src uv run --with av python \
  scripts/import_davis.py \
  datasets/raw/shapes_translation.zip \
  datasets/shapes_translation \
  --overwrite

rm -rf datasets/raw
```

## 3. Run the stack

```sh
./scripts/run_demo.sh ./datasets/shapes_translation
```

On first run, this pulls the pre-built multi-arch Docker image (typically under
2 minutes; falls back to a local build if offline). Pass `--build` after local
backend edits or `--pull` to fetch the latest published image.

Optional playback speed multiplier, e.g. `0.5` if the computer can't run
OpenVINS in real time (OpenVINS's results get worse when it falls behind or
competes for the CPU):

```sh
./scripts/run_demo.sh ./datasets/shapes_translation 0.5
```

The player waits until OpenVINS is subscribed before it starts, so no data is
lost at the start. To run several stacks on one host, give each a different
`ROS_DOMAIN_ID` (ROS 2 nodes on one host find each other otherwise).

## 4. Save a run

```sh
./scripts/run_demo.sh ./datasets/shapes_translation --record [<output-dir>]
```

saves the run in `<output-dir>/<dataset>_<date>/` (default `./runs/`):

- `bag/`: the output topics (`/slam/pose`, `/slam/features`, `/slam/landmarks`)
  and `/recording/info` as an MCAP bag. Open it in Lichtblick or Foxglove, or
  read it with `rosbags` or `rosbag2_py` to compare trajectories.
- `result.json`: whether OpenVINS processed the whole recording, e.g.
  `{"ok": true, "message": "...", "poses": 956}`.

It stops once OpenVINS has processed everything it was sent, and exits with an
error if the recording is incomplete, the backend didn't start, OpenVINS never
initialized, or OpenVINS couldn't keep up (then try a lower playback rate).

## 5. View in the browser

1. Open [https://app.lichtblick.dev](https://app.lichtblick.dev/).
2. **Open connection** → **Foxglove WebSocket** → `ws://localhost:8765`.
3. Add panels:
   - **3D**: fixed frame `world`, enable `/slam/pose`, `/slam/path`, `/slam/landmarks`
   - **Image**: `/camera/image_raw` or `/ov_msckf/trackhist`

## How OpenVINS is configured

The wrapper writes OpenVINS's config from `/recording/info` and the image size
(`ros2_ws/src/vamr_openvins/vamr_openvins/config_gen.py`). Everything not
derived from the recording is OpenVINS's default, except for the settings
below; the generated `estimator_config.yaml` repeats the reasons as comments.

| Setting | Value | Why |
|---|---|---|
| distortion | 4-coefficient radtan fit | OpenVINS's radtan has no `k3`; a 5-coefficient model is refit by least squares over the image (dropping `k3` moves wide-angle corners by tens of pixels). The fit error is logged. |
| `timeshift_cam_imu` | `time_offset_s`, else half the rolling-shutter readout | With `start_of_exposure` timestamps, the middle image row is read half a readout later. Refined online. |
| `up_*_sigma_px` | √(1 + (fx·ω·readout/√12)²) | OpenVINS doesn't model rolling shutter; this adds the spread of row displacements while turning at ω = 1 rad/s. 1 px for a global shutter. |
| `init_dyn_use` | `true` | Hand-held recordings often start moving; the static initializer needs a rest followed by a jolt. |
| `init_window_time` | 2 s | The dynamic initializer needs each feature seen `int(init_window_time)` times; at the default 1 s that is once, and it fails. |
| `init_max_disparity` | 10 px at fx = 458 px, scaled to fx | A hand-held phone is never perfectly still. |
| `calib_cam_timeoffset` | `true` | Phone camera and IMU aren't calibrated against each other. |
| `calib_cam_extrinsics` | `true` unless calibrated | The phone's `T_imu_camera` has no lever arm. |
| `use_stereo`, `use_aruco` | `false` | One camera, no tags. |

IMU noise comes from `imu.calibration` or, without it, from generic phone
values (`DEFAULT_IMU_CALIBRATION`).

### Limitations

- OpenVINS's results vary from run to run (it is multi-threaded) and get worse
  when the CPU is busy. Compare several runs before drawing conclusions.
- The dynamic initializer needs the camera to turn by 45° within 2 s. A
  recording that only translates (like `shapes_translation`) initializes late,
  once it jolts the static initializer.
- The rolling-shutter noise model assumes a typical hand-held angular rate;
  fast turns still produce larger errors than OpenVINS expects.

## Unit tests

```sh
./scripts/run_tests.sh
```

runs them inside the Docker image, with the Python packages the nodes run with
(ROS 2 Humble's are older than a typical development environment's).
