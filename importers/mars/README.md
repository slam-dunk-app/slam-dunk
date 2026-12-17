# MARS importer

Converts recordings from the [MARS logger](https://github.com/OSUPCVLab/marslogger_android)
Android app into the project's [dataset format](../../docs/dataset-format.md),
then checks the result.

MARS is our first recorder, not a permanent part of the pipeline. No other
code depends on it. To remove it, delete this directory, run `uv lock`, and
drop its tests from `.github/workflows/ci.yml` and its commands from the
top-level README.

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
- **GPS**: `all_gps.csv` becomes `/gps/fix`. MARS stamps each fix with
  `SystemClock.uptimeMillis()` when it arrives (monotonic clock, ms); the
  importer converts that to the boot clock with the clock pairs in
  `edge_epochs.txt`. MARS writes no line breaks between fixes, but each field
  has a fixed number of decimals, so they're still separable. Android reports
  altitude 0 when a fix has none; that becomes NaN. MARS records neither the
  fix's source (GNSS or network) nor its accuracy, so the covariance is
  unknown. (`gps.csv` is always empty in MARS v3.)
- **Not used**: MARS's focal length estimate (`fx`, `fy`).

## What ends up in the dataset

- `/camera/image_raw`, `/imu/data_raw`, `/camera/frame_metadata` (exposure,
  rolling-shutter readout, ISO and focus distance of every frame, from
  `movie_metadata.csv`), and `/gps/fix` if MARS recorded any fixes.
- `recording.yaml`:
  - `camera.facing`, `camera.id` (logical and physical Camera2 IDs),
    `camera.timestamp_refers_to: start_of_exposure` (MARS uses Camera2
    `SENSOR_TIMESTAMP`), `camera.rolling_shutter_readout_s` (median per-frame
    value).
  - `imu.bias_corrected: true`: MARS records Android's bias-corrected
    `TYPE_GYROSCOPE` / `TYPE_ACCELEROMETER`.
  - No `camera.device` intrinsics: MARS's `fx`/`fy` is either the factory
    value at full sensor resolution or an estimate for the video, and the
    files don't say which. Principal point and distortion aren't recorded.
  - `extra.mars`: original recording name, camera timestamp source, pixel
    array and camera output size, sensor orientation, the texture transform
    MARS used to render frames into the video (relates image axes to sensor
    axes), and the number of frames dropped for lack of IMU data.

## Tests

`uv run pytest importers/mars/tests`. The tests generate small synthetic MARS
recordings, so no real data is needed.
