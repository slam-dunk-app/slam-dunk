# MARS importer

Converts recordings from the [MARS logger](https://github.com/OSUPCVLab/marslogger_android)
Android app into the project's [dataset format](../../docs/dataset-format.md),
then checks the result.

MARS is our first recorder, not a permanent part of the pipeline. Nothing
outside this directory depends on it, so it can be removed by deleting this
directory.

## Usage

```sh
uv run mars2dataset <recording-dir> <dataset-dir> [--overwrite]
```

`<recording-dir>` is one MARS recording, the folder named like
`2026_11_12_10_23_50` that contains `movie.mp4`. On the phone, MARS stores
recordings under `Android/data/edu.osu.pcv.marslogger/files/data/`; v3
can also copy one to `Documents/MarsLogger/` (Settings → *Export Recording
Data*).

Exit codes: 0 converted and checked OK, 1 converted but the check found
errors, 2 couldn't convert.

## Supported recordings

Only the **v3 file layout**, written by MARS v3.x (timestamps as seconds with
9 decimals, columns named `sensor_timestamp_monotonic[sec]`). Older v2
recordings are rejected with a message saying so.

The camera must report `SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME` in
`edge_epochs.txt`, meaning camera and IMU share a clock. Otherwise the
importer refuses, since it doesn't correct clock offsets yet.

## What it does

- **Frames**: decodes `movie.mp4` to grayscale. `frame_timestamps.txt` lists
  the frames in the video, but only to the microsecond; the exact nanosecond
  time comes from the matching row of `movie_metadata.csv`. The video's own
  presentation times are checked against these, so a frame is never paired
  with the wrong timestamp.
- **IMU**: `gyro_accel.csv` as is. MARS has already interpolated the
  accelerometer to the gyro timestamps. The magnetometer columns are ignored.
- **Trimming**: frames outside the IMU time range are dropped (typically one
  at the start), and the number is reported.
- **Not used**: GPS files, MARS's focal length estimate (`fx`, `fy`).

## recording.yaml fields

Besides the common fields:

- `camera.rolling_shutter_readout_s`: median `Frame readout time` (Camera2
  `SENSOR_ROLLING_SHUTTER_SKEW`)
- `camera.exposure_s`, `camera.iso`: min / median / max
- `camera.focus_locked`: autofocus off for the whole recording
- `recorder_details`: camera IDs, sensor orientation, pixel array size,
  camera output size, and the texture transform MARS used to render frames
  into the video (relates image axes to sensor axes)
- `conversion.frames_dropped_without_imu`

## Tests

`uv run pytest importers/mars/tests`. The tests generate small synthetic MARS
recordings, so no real data is needed.
