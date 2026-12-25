# Dataset format

Version 5.

Every recording we process, whichever phone app made it, is in this format.
Calibration, the SLAM backends and evaluation only read this format, so a new
recorder only has to write it (or have an importer that converts to it).

The reference implementation is [`slam_dunk_dataset`](../slam_dunk_dataset): it writes
datasets and checks them (`check-dataset <dataset>`). The schema of
`recording.yaml` is
[`recording.schema.json`](../slam_dunk_dataset/src/slam_dunk_dataset/recording.schema.json);
examples are in [`examples/`](examples).

## Overview

A dataset is a directory:

```
<dataset>/
  recording.yaml     information that is fixed for the whole recording
  bag/               rosbag2 with MCAP storage: everything measured over time
    bag.mcap
    metadata.yaml    (rosbag2's own index)
```

Only images are required. IMU data is optional: visual-inertial odometry
needs it, visual odometry doesn't. Everything else is optional too, because
different phones and platforms can provide different things. Anything that can
change during a recording is a topic in the bag; anything fixed is in
`recording.yaml`.

## Conventions

- **One clock.** All timestamps in the bag, on every topic, are on the same
  clock, in nanoseconds, in the message header (`header.stamp`). A recorder
  that gets camera and IMU timestamps on different clocks must convert them,
  or not produce a dataset. The clock itself is arbitrary (e.g. time since
  boot); only differences matter.
- **Units** are SI: metres, seconds, radians.
- **Camera frame:** x right, y down, z forward along the optical axis, for the
  images as stored.
- **IMU frame:** the axes of the IMU data as recorded, i.e. the phone's own
  sensor axes (on Android and iOS: x right, y up, z out of the screen, with the
  phone in its natural orientation).
- **Intrinsics** are in pixels of the images as stored, after any cropping,
  scaling or rotation the recorder applied. Pixel (0, 0) is the centre of the
  top-left pixel (OpenCV convention).
- **Calibration conventions follow [Kalibr](https://github.com/ethz-asl/kalibr)**
  (also used by OpenVINS), see the fields below.
- **Unknown values:** optional fields in `recording.yaml` are left out. In
  messages, which can't leave fields out, unknown floating-point values are
  NaN.

## recording.yaml

Only `format` and `format_version` are required.

```yaml
format: slam-dunk-dataset
format_version: 5

device:                         # who recorded it; for diagnosis only
  model: Google Pixel 9a
  platform: android 16
  recorder: slam-dunk 0.1.0

camera:
  id: back ultra-wide (3)       # which camera
  facing: back                  # back | front
  timestamp_refers_to: start_of_exposure
  rolling_shutter_readout_s: 0.018
  jpeg_quality: 90              # images are JPEGs of this quality
  device:                       # values the phone or platform provides
    intrinsics: [499.6, 499.6, 359.5, 639.5]
    distortion: {model: radtan, values: [0.0137, -0.0239, 0.00003, 0.00067]}
    T_imu_camera: [[1, 0, 0, 0], [0, -1, 0, 0], [0, 0, -1, 0], [0, 0, 0, 1]]
  calibration:                  # values from a calibration
    intrinsics: [501.7, 500.2, 359.5, 638.2]
    T_imu_camera: [[1, 0, 0, 0], [0, -1, 0, 0], [0, 0, -1, 0], [0, 0, 0, 1]]
    time_offset_s: 0.016

imu:
  rate_hz: 460
  bias_corrected: true
  calibration:
    accel_noise_density: 0.02
    accel_random_walk: 0.003
    gyro_noise_density: 0.002
    gyro_random_walk: 0.0002

magnetometer:
  rate_hz: 100
  bias_corrected: false

barometer:
  rate_hz: 25

extra: {}                       # anything recorder-specific
```

### device

Free text, all optional: `model` (phone model), `platform` (OS and version),
`recorder` (app or importer and its version).

### camera

| Field | Meaning |
|---|---|
| `id` | Which camera of the phone, free text, e.g. `back ultra-wide (3)`. A calibration applies to one camera only. |
| `facing` | `back` or `front`. |
| `timestamp_refers_to` | What an image's timestamp marks: `start_of_exposure`, `middle_of_exposure` or `unknown`. On Android it's `start_of_exposure` (documented for `CaptureResult.SENSOR_TIMESTAMP`). |
| `rolling_shutter_readout_s` | Nominal time from reading the first to the last image row, in seconds. Per-frame values, if any, are in `/camera/frame_metadata`. |
| `jpeg_quality` | The quality (1–100, as libjpeg counts it) the images were encoded with, if they are JPEGs (`/camera/image_raw/compressed`). Only with JPEG images, and optional there: an importer may not know it. |
| `device` | Camera parameters as the phone or platform provides them: factory calibration, platform defaults, or values derived from conventions. See below. |
| `calibration` | The same parameters, from a calibration. |

`device` and `calibration` have the same optional fields. Users of the data
take each value from `calibration` if present, otherwise from `device`,
otherwise they estimate it.

| Field | Meaning |
|---|---|
| `intrinsics` | `[fx, fy, cx, cy]` of a pinhole camera, in pixels. |
| `distortion` | `{model, values}`. `radtan`: `[k1, k2, p1, p2]` or `[k1, k2, p1, p2, k3]` (OpenCV order; note that Android's `LENS_DISTORTION` is ordered `[k1, k2, k3, p1, p2]`). `equidistant`: `[k1, k2, k3, k4]`. |
| `T_imu_camera` | 4×4 transform (list of rows) taking points from the camera frame to the IMU frame: `p_imu = T_imu_camera · p_camera`. Same as Kalibr's and OpenVINS's `T_imu_cam`. |
| `time_offset_s` | Offset between the camera and IMU timestamps: `t_imu = t_camera + time_offset_s`, where `t_camera` is a frame's stored timestamp and the frame is taken as one instant. It is the whole offset: with `start_of_exposure` timestamps it includes half the exposure time and, for a rolling shutter, half the readout time, on top of the offset between the two clocks. Use it as it is, as Kalibr's `timeshift_cam_imu`. |

### imu

Leave the whole section out if there's no IMU data.

| Field | Meaning |
|---|---|
| `rate_hz` | Sampling rate, in Hz. Measured where the recorder can (the Android app measures it before the recording starts), since the delivered rate can differ from the sensor's nominal one by a few percent. |
| `bias_corrected` | `true` if the platform already subtracted its own bias estimate (Android `TYPE_GYROSCOPE`), `false` for raw values (Android `TYPE_GYROSCOPE_UNCALIBRATED`). Raw values are preferable: the platform's bias estimate can change suddenly, which VIO sees as a jump. |
| `calibration` | IMU noise from a calibration (e.g. an Allan variance): `accel_noise_density` (m/s²/√Hz), `accel_random_walk` (m/s³/√Hz), `gyro_noise_density` (rad/s/√Hz), `gyro_random_walk` (rad/s²/√Hz). Phones don't report these. |

### magnetometer

Leave the whole section out if there's no magnetometer data.

| Field | Meaning |
|---|---|
| `rate_hz` | Sampling rate, in Hz, as delivered (the Android app measures it over the recording). |
| `bias_corrected` | `true` if the platform already subtracted its estimate of the phone's own field (hard-iron bias; Android `TYPE_MAGNETIC_FIELD`), `false` for raw values (Android `TYPE_MAGNETIC_FIELD_UNCALIBRATED`). Raw values are preferable, as for the IMU: the estimate can jump. The estimate itself, if the platform provides one, is in `/imu/mag_bias`. |

### barometer

Leave the whole section out if there's no barometer data.

| Field | Meaning |
|---|---|
| `rate_hz` | Sampling rate, in Hz, as delivered (the Android app measures it over the recording). |

### extra

Free-form, for anything recorder-specific that doesn't fit above. Nothing in
the pipeline relies on it.

## Topics

| Topic | Type | |
|---|---|---|
| `/camera/image_raw` | `sensor_msgs/msg/Image` | **Required:** exactly one of these two. |
| `/camera/image_raw/compressed` | `sensor_msgs/msg/CompressedImage` | |
| `/imu/data_raw` | `sensor_msgs/msg/Imu` | Optional. |
| `/camera/frame_metadata` | `slam_dunk_msgs/msg/FrameMetadata` | Optional. |
| `/gps/fix` | `sensor_msgs/msg/NavSatFix` | Optional. |
| `/imu/mag` | `sensor_msgs/msg/MagneticField` | Optional. |
| `/imu/mag_bias` | `sensor_msgs/msg/MagneticField` | Optional, only with `/imu/mag`. |
| `/baro/pressure` | `sensor_msgs/msg/FluidPressure` | Optional. |

### Images

A dataset stores its images one of two ways, on one of two topics:

- **Lossless** on `/camera/image_raw`: the pixels as the camera delivered
  them. Large: about 0.6 bytes per pixel after the bag's compression, so
  about 13 MB/s at 1024×768 and 30 fps.
- **JPEG** on `/camera/image_raw/compressed`: about 6 times smaller at quality
  90, which is what the Android app records by default. At that quality, JPEG
  moved tracked features by a few hundredths of a pixel in our tests, far
  below the noise odometry assumes for them (OpenVINS: 1 px by default, more
  with a rolling shutter).

Either way:

- 8-bit grayscale, `frame_id: camera`. All images have the same size; the
  intrinsics refer to it.
- `header.stamp` is the image's timestamp, see `camera.timestamp_refers_to`.
- Timestamps strictly increase.

### /camera/image_raw

`sensor_msgs/msg/Image` with encoding `mono8`.

### /camera/image_raw/compressed

`sensor_msgs/msg/CompressedImage` with `format: "mono8; jpeg compressed
mono8"`, the name ROS's `image_transport` gives a JPEG of a `mono8` image.
`data` is a baseline JPEG of 8 bits per sample, either:

- grayscale (one component), or
- YCbCr (three components) with neutral colour, as Android's built-in JPEG
  encoder writes it. It's about 5 % larger.

The image is the JPEG's luma: decode it as grayscale. `camera.jpeg_quality`
says the quality it was encoded with.

### /imu/data_raw

- `angular_velocity` in rad/s, `linear_acceleration` in m/s² including
  gravity, both in the IMU frame. `frame_id: imu`.
- Gyroscope and accelerometer in the same message, so both at the same
  timestamp. A recorder whose platform delivers them separately interpolates
  one onto the other's timestamps.
- `orientation` is not provided: `orientation_covariance[0] = -1`, the other
  covariances are zero (unknown).
- If present, IMU samples cover all images: the first sample is no later than
  the first image, the last no earlier than the last image.

### /camera/frame_metadata

One message per image, with the same `header.stamp` as the image it
describes; that's how the two are matched. Defined in
[`slam_dunk_msgs/msg/FrameMetadata.msg`](../slam_dunk_msgs/msg/FrameMetadata.msg):

```
std_msgs/Header header             # frame_id: camera
float64 exposure_time_s            # exposure time of this frame
float64 rolling_shutter_readout_s  # time from first to last image row
float32 iso                        # sensor sensitivity (ISO)
float32 focus_distance_diopters    # 1 / focus distance in m; 0 = infinity
float32 post_raw_gain              # gain the image processor adds after the sensor; 1 = none
```

`iso` is what the sensor reports; some phones' auto-exposure brightens the
image further after the sensor (Android's `CONTROL_POST_RAW_SENSITIVITY_BOOST`),
and `post_raw_gain` is that factor. The total gain is `iso × post_raw_gain`.
Unknown values are NaN. MCAP stores the message definition in the file, so
tools that don't know the type (e.g. Lichtblick) can still read it.

### /gps/fix

Standard `sensor_msgs/msg/NavSatFix`, `frame_id: gps`, stamped on the same
clock as everything else.

Recorders should record GPS by default whenever the platform has granted
location access: discovering after a recording that GPS is missing means
recording again. The platform's permission prompt is what protects the user,
as it is for the camera.

GPS reveals where a recording was made. Check that before publishing a
dataset.

### /imu/mag

- `magnetic_field` in tesla (Android reports µT: multiply by 1e-6), in the IMU
  frame: phones report the magnetometer in the same axes as the IMU.
  `frame_id: imu`.
- Raw or bias-corrected, see `magnetometer.bias_corrected`. Soft-iron effects
  (distortion of the field by the phone itself) are never corrected.
- `magnetic_field_covariance` is all zeros (unknown).
- Indoors, the field is distorted by steel, electronics and the phone's own
  magnets (speaker, lens stabilization). Treat the heading it gives with care.

### /imu/mag_bias

- The platform's estimate of the phone's own field (hard-iron bias) at the
  time of the `/imu/mag` message with the same `header.stamp`; one per
  `/imu/mag` message. Same units, frame and covariance as `/imu/mag`.
- Only with raw values (`magnetometer.bias_corrected: false`). The corrected
  field is `/imu/mag` minus `/imu/mag_bias`.

### /baro/pressure

- `fluid_pressure` in pascal (Android reports hPa: multiply by 100).
  `frame_id: barometer`. `variance` is 0 (unknown).
- Absolute pressure drifts with the weather; changes over minutes show
  changes in height, about 12 Pa per metre near sea level. Wind, air
  conditioning and closing doors disturb it too.

Magnetometer and barometer have no rule about covering the images: they're
extras, and nothing in the pipeline relies on them.

## Storage

- Storage plugin MCAP. Chunk compression with zstd is recommended: it roughly
  halves the size of lossless images, and every reader decompresses it
  transparently. (JPEG images hardly compress further, but the other topics
  still do.) `slam_dunk_dataset` writes zstd-compressed MCAP.
- rosbag2 metadata version 8 or later.
- Messages should be written in timestamp order across all topics, with the
  bag's receive time equal to `header.stamp`.

## Compatibility

- ROS 2 Jazzy and later read MCAP out of the box; Humble needs
  `ros-humble-rosbag2-storage-mcap`. Foxglove and Lichtblick open `bag.mcap`
  directly.
- ROS tools that publish or print `/camera/frame_metadata` need the
  `slam_dunk_msgs` package built. Backends don't use that topic; play only the
  topics they need (`ros2 bag play --topics ...`).
- Most ROS nodes subscribe to `sensor_msgs/Image`. Our dataset player
  decodes JPEG images and publishes them on `/camera/image_raw`, so backends
  get the same messages either way (see the
  [backend interface](backend-interface.md)). With `ros2 bag play`,
  `image_transport`'s `republish` node does the same.
- `convert-images` (in `slam_dunk_dataset`) stores a dataset's images the other
  way, e.g. to make a lossless recording smaller.
- Recordings from before the project was called SLAM Dunk have
  `format: vamr-dataset`, and their frame metadata is of type
  `vamr_msgs/msg/FrameMetadata`. Apart from these two names they are the same,
  and our tools read them as they are. `convert-images` writes them with the
  current names.

## Changes from version 4

- Images can be JPEGs, on `/camera/image_raw/compressed`
  (`sensor_msgs/msg/CompressedImage`), with their quality in
  `camera.jpeg_quality`. A dataset has exactly one of the two image topics.
- Tools read version 5 only. A version 4 dataset becomes a valid version 5
  dataset by changing `format_version` to 5 in `recording.yaml`, since its
  images are lossless, which version 5 still allows.

## Changes from version 3

- `/camera/frame_metadata` gains `post_raw_gain`, appended after the other
  fields.
- Tools read version 4 only. A version 3 dataset becomes a valid version 4
  dataset by changing `format_version` to 4 in `recording.yaml`; its frame
  metadata has no `post_raw_gain`, which reads as unknown.

## Changes from version 2

- New optional `magnetometer` and `barometer` sections, and topics
  `/imu/mag`, `/imu/mag_bias` and `/baro/pressure`.
- Tools read version 3 only. A version 2 dataset becomes a valid version 3
  dataset by changing `format_version` to 3 in `recording.yaml`.

## Changes from version 1

- `camera` and `imu` sections with optional device and calibration values
  replace version 1's free-form metadata.
- IMU data is optional.
- New optional topics `/camera/frame_metadata` and `/gps/fix`.
- zstd-compressed MCAP.
