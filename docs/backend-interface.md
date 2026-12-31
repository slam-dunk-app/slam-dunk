# Backend interface

Implemented by the dataset player (`ros2_ws/src/slam_dunk_player`), the shared
launch pipeline (`ros2_ws/src/slam_dunk_bringup`), and the backend wrappers
(`ros2_ws/src/slam_dunk_openvins`, `ros2_ws/src/slam_dunk_orbslam3`); the hub's
viewer reads it.

A backend is a SLAM or VIO system (OpenVINS, for example) wrapped so that it
fits into our system. This document defines what a backend receives and what it
publishes. Everything else (where the data comes from,
how it is shown, how it is evaluated) only relies on this interface, so
backends can be swapped without touching anything else.

## Overview

Source and backend are ROS 2 nodes that talk to each other only through
topics, and viewing uses only those topics:

```
 source                     backend                   viewing
┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐
│ dataset player   │      │ OpenVINS, …      │      │ hub viewer       │
│   or             │─────►│                  │─────►│ bridge → browser │
│ live phone (*)   │      │                  │      │ recorder         │
└──────────────────┘      └──────────────────┘      └──────────────────┘
      input topics              output topics
```

- **Source:** publishes the input topics. The dataset player replays a
  [dataset](dataset-format.md) in real time. A receiver publishing what a
  phone streams live (*: not built yet) would take its place; a backend
  can't tell the two apart, so live operation and replay are the same thing
  with a different source.
- **Backend:** subscribes to the input topics and publishes the output topics.
- **Viewing:** shared parts that work with every backend. A recorder saves
  the output (see [Recorded output](#recorded-output)), and the hub's viewer
  shows it, drawing the features and their tracks onto the camera image. A
  bridge forwards the topics live to
  [Lichtblick](https://github.com/lichtblick-suite/lichtblick) in the
  browser.

How a phone gets its stream to the laptop is not part of this interface.

## Conventions

The conventions of the [dataset format](dataset-format.md#conventions) apply:
one clock, SI units, the camera frame (x right, y down, z forward), and pixel
coordinates in the images as published, with pixel (0, 0) at the centre of the
top-left pixel.

In addition:

- **Timestamps on the recording's clock.** Every output message is stamped
  with a time on the clock of the input data, never with the time it was
  computed. That way, output lines up with the input and with other backends'
  output.
- **World frame** (`frame_id: world`): chosen by the backend. With IMU data,
  z points up, against gravity; origin and heading are the backend's choice.
  Without IMU data, the world frame is arbitrary and the scale unknown, so
  positions are not in metres.

## Input topics

| Topic | Type | Required |
|---|---|---|
| `/recording/info` | `std_msgs/String` | yes |
| `/camera/image_raw` | `sensor_msgs/Image` | yes |
| `/imu/data_raw` | `sensor_msgs/Imu` | no |
| `/camera/frame_metadata` | `slam_dunk_msgs/FrameMetadata` | no |
| `/gps/fix` | `sensor_msgs/NavSatFix` | no |
| `/imu/mag` | `sensor_msgs/MagneticField` | no |
| `/imu/mag_bias` | `sensor_msgs/MagneticField` | no |
| `/baro/pressure` | `sensor_msgs/FluidPressure` | no |

All topics except `/recording/info` are exactly the topics of the
[dataset format](dataset-format.md#topics), with the same contents, except
that images always come as `sensor_msgs/Image` on `/camera/image_raw`: a
dataset may store them as JPEG on `/camera/image_raw/compressed`, and the
dataset player decodes them. A backend never sees the difference.

### `/recording/info`

The information that is fixed for the whole recording: device, camera
intrinsics, camera–IMU transform, time offset, IMU noise. The message holds
the contents of a dataset's `recording.yaml` as a YAML string, so it is
defined by the same [schema](dataset-format.md#recordingyaml) and checked by
the same validator. The dataset player publishes the dataset's
`recording.yaml`; a live phone would send its own.

The source publishes it once, before any other input, with durability
`transient_local` and reliability `reliable`. Nodes that subscribe later
still receive it. A backend waits for it before processing images.

How a backend configures itself from it is up to the backend. A backend that
only reads config files at startup, as OpenVINS does, writes them from this
message and then starts.

## Output topics

| Topic | Type | Required |
|---|---|---|
| `/slam/pose` | `geometry_msgs/PoseStamped` | yes |
| `/slam/landmarks` | `sensor_msgs/PointCloud2` | no |
| `/slam/features` | `slam_dunk_msgs/Features` | no |

A backend that doesn't have the data for an optional topic doesn't publish it.

### `/slam/pose`

The pose of the camera in the world frame (`header.frame_id: world`), i.e.
the camera frame's position and orientation expressed in world coordinates.

- The camera, not the IMU, because every backend has a camera. The IMU pose
  follows from `T_imu_camera` where needed.
- The stamp is the time the pose refers to, e.g. the stamp of the image it
  was estimated from. Stamps increase.
- The rate is the backend's choice: per image, per IMU sample or per keyframe.

### `/slam/landmarks`

The 3D points (landmarks) the backend used for the latest frame, in the world
frame (`header.frame_id: world`), stamped with that frame. Only the current
ones, not a map: the message stays small, and a consumer that wants a map
accumulates them.

Fields per point:

| Field | Type | Required |
|---|---|---|
| `x`, `y`, `z` | `float32` | yes |
| `id` | `uint32` | no |

With ids, a consumer can keep a map of `id → position` that grows with new
landmarks and corrects old ones when the backend refines them.

### `/slam/features`

The 2D features the backend tracked in an image, published per processed
image and stamped exactly with that image's stamp. Defined in
[`slam_dunk_msgs/msg/Features.msg`](../slam_dunk_msgs/msg/Features.msg):

```
std_msgs/Header header   # stamp: of the image; frame_id: camera
uint32[] ids             # empty, or one per feature
float32[] u              # x pixel coordinate of each feature
float32[] v              # y pixel coordinate of each feature
```

- Pixel coordinates are in the image as published on `/camera/image_raw`
  (distorted). A backend that works in undistorted coordinates converts back.
- Published from the first image on, also before the backend has
  initialized, so that a viewer can show tracking start.
- Without ids, a viewer can draw the current features but can't connect them
  into tracks.

### Ids

`/slam/landmarks` and `/slam/features` can carry ids. Ids are optional, but
where they appear, they follow these rules:

1. **Stable:** a feature keeps its id for as long as the backend tracks it.
2. **Never reused** within a run.
3. **Shared:** if both topics carry ids, the same id means the same feature
   in both. A backend that can't guarantee this leaves the ids out of one of
   the two topics.

## Recorded output

A run started with `scripts/run_demo.sh --record` (which the hub uses) saves
`/slam/pose`, `/slam/features`, `/slam/landmarks` and `/recording/info` as an
MCAP bag in `bag/`, and `result.json`, which says whether the backend
processed the whole recording.

## Adding a backend

The shared launch pipeline (`ros2_ws/src/slam_dunk_bringup`), CLI scripts
(`scripts/run_demo.sh`, `scripts/compare_backends.sh`), and hub (`hub/`) all
read from a single registry:
[`ros2_ws/src/slam_dunk_bringup/slam_dunk_bringup/backends.py`](../ros2_ws/src/slam_dunk_bringup/slam_dunk_bringup/backends.py).

To plug in a new SLAM/VIO backend:

1. **Create a ROS 2 wrapper package** under `ros2_ws/src/slam_dunk_<name>/`
   (Python `ament_python` like `slam_dunk_openvins`, or C++ `ament_cmake` like
   `slam_dunk_orbslam3`):
   - Subscribe to `/recording/info` (`transient_local`, `reliable`) and
     `/camera/image_raw` (plus `/imu/data_raw` if visual-inertial), configure
     the estimator from `/recording/info`, and publish `/slam/pose` (plus
     optional `/slam/landmarks`, `/slam/features`, and `/slam/path` +
     `world -> camera` TF for Lichtblick).
   - **Startup handshake:** `slam_dunk_player` publishes `/recording/info`
     immediately, sends the first image once a subscriber connects to
     `/camera/image_raw` (so a wrapper can learn the image dimensions before
     starting its estimator), and starts full playback once every topic in
     `wait_for_topics` that exists in the bag has a subscriber.
2. **Support the run-completion contract** passed by
   `slam_dunk_bringup/launch/run.launch.py` (used by `--record`,
   `compare_backends.sh`, and the hub):
   - `exit_when_done` (`bool`, default `false`): when `true`, watch for the
     input publisher to disappear from `/camera/image_raw`, log a line
     containing `"Input ended"` (the hub uses it to switch status from
     *playing* to *finishing*), wait for the estimator to drain, and exit.
   - `result_file` (`string`, default `""`): if non-empty, write JSON
     `{"ok": bool, "message": str, "poses": int}` before exiting.
3. **Register the backend in one place:** add a `Backend` entry to `KNOWN` in
   `ros2_ws/src/slam_dunk_bringup/slam_dunk_bringup/backends.py`:
   - Set `imu` to `"required"`, `"optional"`, or `"unused"` (controls IMU
     checks in the hub and whether viewer alignment assumes z-up metres or
     arbitrary scale/orientation).
   - Set `wait_for_topics=("/camera/image_raw",)` for camera-only backends
     that never subscribe to `/imu/data_raw`.
   - Pass any backend-specific static ROS node parameters in `parameters`.
4. **Build and install it in [`docker/Dockerfile`](../docker/Dockerfile):**
   - Build the upstream library in its own multi-stage builder (following
     `openvins-builder` / `orbslam3-builder`) so it compiles in parallel for
     both `linux/amd64` and `linux/arm64`.
   - Copy `ros2_ws/src/slam_dunk_<name>` into `slam-dunk-builder` and add
     `slam_dunk_<name>` to `colcon build --packages-select ...`.
   - Copy its runtime libraries/assets into `runtime` and include it in the
     build verification check.
5. **Verify:**
   ```sh
   ./scripts/run_tests.sh --build
   ./scripts/run_demo.sh ./datasets/<recording> --backend <id> --record
   ./scripts/compare_backends.sh ./datasets/<recording> --backends openvins,<id>
   ```
   Once registered and installed in the image, the backend is automatically
   available in `run_demo.sh`, `compare_backends.sh`,
   `ros2 launch slam_dunk_bringup run.launch.py backend:=<id> ...`, and the
   Hub UI (the web app reads `GET /api/backends` and needs no changes).

## Not yet defined

These are left out until we need them:

- **A corrected trajectory** and **a persistent map**, for backends that
  correct past poses. The OpenVINS wrapper publishes its path on `/slam/path`
  for Lichtblick, but that's not part of this interface.
- **Tracking status** (initializing, tracking, lost).
- **Online calibration estimates**, which could be written back into the
  `calibration` part of `recording.yaml`.
- **Outlier flags** for features and **camera ids** for several cameras.
