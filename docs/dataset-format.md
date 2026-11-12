# Dataset format

Every recording we process, whichever phone app made it, is first turned into
this format. Calibration, the SLAM backends and evaluation only ever read this
format, so supporting a new recorder means writing one importer and nothing
else.

Version 1. The reference implementation is [`vamr_dataset`](../vamr_dataset).

## Layout

A dataset is a directory:

```
<dataset>/
  recording.yaml     metadata (see below)
  bag/               rosbag2, MCAP storage
    bag.mcap
    metadata.yaml
```

## Topics

| Topic | Type | Content |
|---|---|---|
| `/camera/image_raw` | `sensor_msgs/msg/Image` | `mono8` frames, `frame_id: camera` |
| `/imu/data_raw` | `sensor_msgs/msg/Imu` | gyro (rad/s) and accelerometer (m/s², gravity included), `frame_id: imu` |

## Rules

- **Timestamps** are the sensors' own capture times, in the header stamp. In
  datasets written by `vamr_dataset` the bag's receive time is set to the
  same value.
- **One clock.** Camera and IMU stamps are on the same clock. An importer that
  can't guarantee this must correct it or refuse to convert. A small constant
  offset between the two sensors remains; calibration (Kalibr) estimates it.
- **The IMU covers every frame**: the first IMU sample is no later than the
  first frame, the last no earlier than the last frame.
- **Images are as the recorder stored them**: not rotated or undistorted, and
  the same size throughout. Note that phone apps often store frames rotated
  relative to the sensor (e.g. portrait), so the rolling-shutter readout
  direction isn't necessarily along image rows. `recording.yaml` records what
  the importer knows about this.
- **IMU axes are the phone's own.** The IMU message's orientation is unset
  (`orientation_covariance[0] = -1`) and the other covariances are zero
  (unknown). Calibration estimates the camera–IMU transform.
- No intrinsics are included. Values reported by phone apps can't be trusted
  enough; calibration provides them.

## recording.yaml

`bag/metadata.yaml` is rosbag2's own index of the bag (storage, topics,
message types and counts, time range). `recording.yaml` holds what the bag
can't: what the dataset is, where it came from, and facts about the sensors
that ROS messages don't carry. It doesn't repeat anything from the bag index.

Fields every dataset has:

```yaml
format: vamr-dataset
format_version: 1
image_size: {width: 720, height: 1280}
source:
  recorder: MARS logger (Android)   # which app recorded it
  converter: mars-importer 0.1.0    # which importer wrote this dataset
```

Importers add what they know, for example `camera.rolling_shutter_readout_s`,
`camera.exposure_s`, `camera.focus_locked`, and recorder-specific details
under `recorder_details`. Read the importer's README for its fields.

## Checking a dataset

```sh
uv run check-dataset <dataset>
```

It reports rates, gaps, timestamp order, IMU coverage of the frames and a
gravity sanity check. Exit code 1 means errors that would break calibration or
VIO; warnings don't fail.

## Compatibility

The bag is written with [`rosbags`](https://gitlab.com/ternaris/rosbags)
(rosbag2 metadata version 8, MCAP storage). ROS 2 Jazzy and newer read MCAP
out of the box; Humble needs the `ros-humble-rosbag2-storage-mcap` package.
Foxglove opens `bag.mcap` directly.
