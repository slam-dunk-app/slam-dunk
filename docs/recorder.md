# The recorder

How the recording app captures a dataset: which camera and settings, how the
sensors' timestamps meet, what happens when something goes wrong. The
[dataset format](dataset-format.md) says what a dataset contains; this says
how our app fills it. The [design](../design/README.md) says how the app
looks and behaves.

The reference implementation is the Android app ([`android/`](../android)).
Other platforms should follow the same rules, or document where they can't.

## Camera

**Which camera.** With Automatic on (the default), the widest back camera the
app can use: the ultra-wide where there is one (a wide view gives odometry more
to track), otherwise the main camera. In the settings the user can pick any
other camera, front ones included; the choice is kept until changed, and a
recording keeps its camera to the end. Phones often expose the ultra-wide and
telephoto only as *physical cameras* behind a logical back camera; the app
then asks for that physical camera's streams explicitly (Android 9+). The
logical camera itself isn't offered, as it switches lenses on its own; only if
none of its lenses can be used is it offered rather than no camera. The field
of view is computed from each camera's focal length and sensor size. The
status page names the camera in use.

**Size and rate.** At the sensor's aspect ratio (or within 0.05 of it), the
smallest size with at least 720 rows that the camera can deliver at 30 fps,
for both recording and preview. On the Pixel 9a's ultra-wide (4:3 sensor)
that's 1024 × 768. Using the sensor's aspect ratio keeps the whole field of
view; a 16:9 1280 × 720 would crop it.

**What is recorded.** The Y plane of `YUV_420_888`: grayscale, as the sensor
reads it out (not rotated, so rolling shutter runs along the rows), copied row
by row without its padding.

**Settings, fixed for the recording:**

| Setting | Value | Why |
|---|---|---|
| Focus | Fixed: infinity on the ultra-wide (usually fixed-focus anyway); on a main camera the hyperfocal distance the phone reports, if calibrated, else infinity. | Changing focus changes the intrinsics. |
| Optical stabilisation | Off, where the lens allows it. Otherwise the status page's "Stabilisation off" line says "Always on". | It moves the image against the IMU. |
| Video stabilisation | Off. | It warps the image. |
| Distortion correction | Off, where the camera allows it. The status page's "Distortion correction off" line says "Off" once the capture results show it off, "Always on" where the camera can't turn it off, "May be on" where it lists no modes to control it. | The recorded distortion must match the reported (or calibrated) one. |
| Edge enhancement | Off, where the camera allows it. The status page's "Edge enhancement off" line says "Off" once the capture results show it off, "Always on" where the camera can't turn it off, "May be on" where it lists no modes to control it. | Sharpening amplifies fine detail, and with it the noise. |
| White balance | Automatic until recording starts, then locked as it is, settled or not, where the camera allows it. The status page's "White balance locked" line says "At start", or "Automatic" where it can't be locked. | It shifts the gray levels; only that they stay the same matters, not that the balance is right. |
| Exposure | A setting (below): by default one period of the lights' flicker (10 ms on a 50 Hz grid, 8.3 ms on 60 Hz), with the ISO picked when recording starts, then fixed. | Exposure changes alter what the tracker sees; a whole flicker period shows no banding. |
| Images | JPEG of quality 90 (`/camera/image_raw/compressed`), or lossless (`/camera/image_raw`) with the setting Compression set to Lossless. See below. | JPEG takes about a sixth of the storage; at quality 90 it moves tracked features by a few hundredths of a pixel. |
| Frame rate | A setting: 10, 15, 30 or 60 fps, by default chosen automatically: the fastest the camera can do at the recording size that the exposure time fits (two flicker periods don't fit a 60 fps frame). See `design/behaviour.md`, "Frame rate". | More frames help tracking; the exposure time, not the rate, deals with flicker. |
| Power grid | A setting: 50 or 60 Hz, by default guessed from the country (mobile network, else SIM, else the language setting's region; 50 Hz without any). | The exposure times are whole periods of its lights' flicker. |

**Images.** The camera delivers YUV; the app records the luma (Y) plane, 8-bit
grayscale. By default it stores each image as a JPEG of quality 90, encoded
with Android's own encoder (`YuvImage`, native libjpeg-turbo) on the
dataset writer's thread. That encoder only takes colour images, so the
grayscale image goes in with neutral colour: the JPEG is YCbCr, about 5 %
larger than a grayscale one, and its luma is the image exactly. On a Pixel 9a
at 1024 × 768 and 30 fps, a bright scene takes about 2.3 MB/s instead of
13 MB/s lossless. On such a recording, re-encoded as JPEG of quality 90, KLT
tracking moved features by 0.02 px (median) against the lossless images, and
lost no more tracks. With **Compression** set to **Lossless**, the images are stored as they
are, and only the bag's zstd compression applies. If the writer can't keep up
(a slow phone), frames are dropped and counted in `recording.yaml`
(`extra.dropped.frames_writer_behind`), as before.

**Exposure.** Phones' auto-exposure lets the exposure time grow to a whole
frame (33 ms) in dim light, which blurs images whenever the phone moves. So by
default the app holds the exposure time at **one period of the lights'
flicker**, 10 ms on a 50 Hz grid (lights flicker at 100 Hz) and 8.3 ms on a
60 Hz grid (120 Hz), and picks the sensitivity (ISO) itself: a noisy image
tracks better than a blurred one, and an exposure of whole flicker periods
catches the same light in every row, so no bands show. It steers the middle of
the image to a middle grey, smoothly, and fixes the ISO when recording starts.
The settings offer two periods too (20 or 16.7 ms, for frame rates up to
30 fps), **Locked** (the phone's auto-exposure picks it when recording starts,
then it's fixed) and **Adaptive** (the phone adjusts it throughout, with
its own anti-banding); with the phone's auto-exposure, only the frame rates it
lists are possible, plus 10 and 15 fps made from 30 by keeping every third or
second frame. The power grid is a setting of its own. By default the app
guesses it: the grid whose flicker the camera reports (though not always from
a measurement); else the grid of the mobile network's country; else 50 Hz.
`recording.yaml` records the choice (`extra.recorder.exposure`:
`automatic` for Adaptive, `at_start` for Locked, or the time in ms such as `10` or `8.3`) and the grid
(`extra.recorder.power_grid_hz`; `extra.recorder.power_grid`: `automatic` or
`set`; and `extra.recorder.power_grid_guess`: `camera`, `country` or
`default`). Only light so bright that even the lowest ISO can't make up for it
shortens a set time, and then banding can show. Each
frame's exposure time, ISO (with any gain the phone adds after the
sensor), focus distance and rolling-shutter readout go
into `/camera/frame_metadata`. In very dark scenes, images come out dark
rather than blurred. See `design/behaviour.md`, "Exposure".

**Parameters from the phone.** `camera.device` in `recording.yaml` holds what
the phone reports, converted to the recorded images:

- **Intrinsics** from `LENS_INTRINSIC_CALIBRATION`, given in the
  pre-correction active array, cropped and scaled like the output (centred
  crop at the output's aspect ratio) and moved to OpenCV's pixel centres.
- **Distortion** from `LENS_DISTORTION`, reordered from Android's
  `[k1, k2, k3, p1, p2]` to radtan's `[k1, k2, p1, p2, k3]`.
- **`T_imu_camera`** from `LENS_POSE_ROTATION` (sensor axes to camera axes).
  The translation only if `LENS_POSE_REFERENCE` is the gyroscope; otherwise
  zero, a few centimetres off, which calibration corrects. Where the rotation
  is missing, or more than 30° from what the camera's facing and
  `SENSOR_ORIENTATION` give, it's taken from those instead: the Pixel 9a's
  front camera reports the identity, which would have it look out of the
  back.

Where the phone reports no intrinsics (many phones don't; the Galaxy S20 is
one) and no calibration is chosen, `camera.device.intrinsics` holds a rough
estimate instead: a pinhole with the lens's focal length
(`LENS_INFO_AVAILABLE_FOCAL_LENGTHS`) over the part of the sensor
(`SENSOR_INFO_PHYSICAL_SIZE`) the images show, the optical centre in the
middle of the image, and no distortion. `extra.calibration.source` is then
`estimate`. It gives a backend a start; the app still shows "Camera not
calibrated", since only a calibration measures the lens.

**Calibration.** Not every phone reports intrinsics and distortion, so the
app can measure them with a printed board and, as an option, how the camera
sits to the IMU: [calibration.md](calibration.md). The calibration chosen on
the settings page goes into `camera.calibration`; what it didn't measure
(`T_imu_camera`, for a calibration of the camera alone) still comes from
`camera.device`.

A calibration made with the IMU holds the offset between the camera's and
the IMU's clocks. `camera.calibration.time_offset_s` in `recording.yaml` is
that plus half the exposure time and half the readout time, since frames are
stamped at the start of their exposure
([calibration.md](calibration.md#in-a-recording)). It starts with the
exposure and readout times the camera reported just before the recording;
when the recording finishes they're replaced by the mean exposure time of its
frames and their readout time. `extra.calibration.time_offset` says what went
in.

## Timestamps

All timestamps in a dataset are on one clock. On Android that's boot time
(`SystemClock.elapsedRealtimeNanos`), the clock of sensor events and GPS
fixes.

- If the camera's timestamp source is `REALTIME`, frames are on boot time
  already.
- If it's `UNKNOWN` (common), the app watches the first ten frames: if they
  arrive a plausible time (0–1 s) after their timestamp on boot time, they
  are on it; if on the monotonic clock, they're converted by the measured
  offset between the two (constant while the phone is awake, which it is
  while recording); otherwise the camera's clock can't be related to the
  IMU's.
- In that last case the IMU isn't recorded at all (the format allows IMU data
  only on the camera's clock), and the status page's IMU row says so: "Can't
  sync", "Camera only".

A frame's timestamp is the start of its exposure (`timestamp_refers_to:
start_of_exposure`, as Android documents for `SENSOR_TIMESTAMP`).

## IMU

The gyroscope and accelerometer at their fastest rate (`SENSOR_DELAY_FASTEST`,
with `HIGH_SAMPLING_RATE_SENSORS` for more than 200 Hz), without batching.
The uncalibrated sensors where they exist (`imu.bias_corrected: false`): the
platform's bias estimate can jump, which odometry sees as a jump in rotation.
The two sensors deliver separately; each gyroscope sample is paired with the
accelerometer interpolated linearly to its timestamp.

The IMU runs whenever the app is open with the IMU on, and the app keeps its
last 1024 samples (about 2 s). Two things come from them:

- **The rate:** `imu.rate_hz` is the rate over those samples when the
  recording starts, not the sensor's nominal rate. They differ: the Pixel 9a's
  gyroscope says 480 Hz and delivers 463 Hz, steadily (over half a second,
  within 0.02 % of the rate over a minute). Measuring it before the start
  means `recording.yaml` can be written, or sent, first. With fewer than 250
  samples (the IMU was just turned on) it falls back to the nominal rate;
  `extra.recorder.imu_rate` says which (`measured` or `nominal`), and
  `extra.recorder.imu_nominal_rate_hz` has the nominal one.
- **The start:** a recording is given the IMU samples from the half second
  before it. A frame reaches the app about 100 ms after its timestamp (the
  start of its exposure), an IMU sample within a few ms, so the first frames a
  recording gets were taken before the first IMU sample it would otherwise get.
  The writer keeps only the samples from 50 ms before the first image on
  (beyond any plausible camera–IMU time offset), so the recording doesn't get
  longer (if no image comes within 2 s, it keeps all of the IMU). If the IMU
  was turned on too recently to cover the first frames, those are dropped and
  counted (`extra.dropped.frames_before_imu`), as before.

A phone without a gyroscope or accelerometer records the camera only and
says so.

## GPS

The GPS provider (not the fused one, which needs Google Play services and
mixes in network positions), about once a second, stamped with each fix's own
boot time. The covariance comes from the reported accuracies (approximated,
diagonal). Recorded whenever location is allowed and on, as the format
recommends; turned off in settings, it isn't.

## Magnetometer and barometer

Both at their fastest rate, without batching, while the app is open with
them on in settings (on by default; neither needs a permission). Phones
without one record without it, and settings doesn't offer its switch.

- **Magnetometer:** the uncalibrated sensor where it exists
  (`magnetometer.bias_corrected: false`), with the platform's hard-iron
  estimate in `/imu/mag_bias`; otherwise the calibrated one. Converted from
  µT to tesla.
- **Barometer:** converted from hPa to pascal.
- **The rates:** `recording.yaml` starts with the sensors' nominal rates; when
  the recording finishes they're replaced by the rates delivered over it. A
  recording cut off (the app killed) keeps the nominal ones. Which sensor
  recorded is in `extra.recorder.magnetometer_sensor` and
  `extra.recorder.barometer_sensor`.
- Like the IMU and GPS, only on the camera's clock (see Timestamps).

## Writing

- Samples from the camera and every sensor go to a writer thread, so capture never
  waits for the disk. If the writer falls behind by more than 8 frames, new
  frames are dropped and counted (`extra.dropped` in `recording.yaml`).
- The writer holds samples for half a second and writes them in timestamp
  order across all sources. GPS fixes arriving later than that are still
  written, out of order.
- Images before the first IMU sample and after the last one are dropped, so
  the IMU covers every image (none at the start, thanks to the IMU samples
  from before it; see IMU). At stop, the app waits (up to half a second)
  for the IMU to pass the last frame.
- The bag is MCAP with zstd-compressed chunks of about 4 MB, written as they
  fill. `recording.yaml` is written first, `bag/metadata.yaml` last: a
  dataset without it is unfinished.

## When things go wrong

| What | What happens |
|---|---|
| The user leaves the app (home, another app, screen off) | The recording stops cleanly: "Recording stopped: app closed. N s saved." |
| Storage nearly full | The recording stops cleanly when less than 2 s of recording fits besides a 300 MB reserve for the system: "Recording stopped: storage full." |
| A write fails otherwise | The recording stops: "Recording stopped: can't write to storage." What reached the disk is kept. |
| Another app takes the camera | "Camera in use", with Retry; a recording stops cleanly. |
| The app is killed while recording | On the next start, the unfinished dataset is repaired: every complete chunk is kept, images after the last IMU sample are dropped, and the summary and `metadata.yaml` are written. At most the last fraction of a second is lost. |

## Storage and sharing

The status page shows how much recording time is left: the free space, less
the 300 MB reserve, divided by the bytes a second of recording takes. That
rate comes from the camera settings (pixels per frame times frames per
second) and the bytes per pixel the last five recordings took, the largest of
them: dark, noisy scenes compress worse, and an estimate that is too long
would stop a recording early. JPEG and lossless recordings each have their
own estimate, learned from the recordings made that way. Before the first
recording it assumes 0.15 bytes per pixel for JPEG and 0.65 for lossless. On a
Pixel 9a a bright JPEG recording took 0.10, and two lossless ones took 0.56
(bright) and 0.62 (partly dark). While recording, the rate is this recording's own over the last
10 s whenever that is higher.

Recordings go to `Documents/SLAM Dunk/<yyyy-MM-dd_HH-mm-ss>/`, a shared
folder the file manager and a computer over USB can see. (Android 10: the
app's own folder under `Android/data`, since it can't write to shared
folders without a storage permission.) Share sends a zip of the dataset
folder, uncompressed (the bag is compressed already) and with Zip64 for
recordings over 4 GB. The zip is made while the receiving app reads it, so
the share sheet comes up at once and no copy is stored. Deleting a recording
can be undone for a few seconds; its files go after that, or when the page
closes.

## Testing on other phones

Debug builds take intent extras that make any phone behave like one lacking
something:

```sh
adb shell am start -n io.github.slam_dunk_app.slamdunk/.MainActivity \
  --ez manual_exposure false --ez boot_clock false
```

`manual_exposure false` uses the
camera's own auto-exposure, `boot_clock false` treats the camera's clock as
unknown and runs the detection above.
