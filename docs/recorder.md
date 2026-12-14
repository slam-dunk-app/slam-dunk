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
| Distortion correction | Off, where the camera allows it. | The recorded distortion must match the reported (or calibrated) one. |
| Edge enhancement | Off, where the camera allows it. | It creates false corners. |
| White balance | Automatic until it settles, then locked. | It shifts the gray levels. |
| Exposure | Our own auto-exposure (below), where the camera allows manual control; else the camera's, with the frame rate fixed at 30 fps. | |
| Frame rate | 30 fps. | |

**Exposure.** Phones' auto-exposure lets the exposure time grow to a whole
frame (33 ms) in dim light, which blurs images whenever the phone moves. Ours
keeps the exposure time at most **10 ms** and raises the sensitivity (ISO)
instead: a noisy image tracks better than a blurred one. 10 ms also spans a
whole number of 50 Hz flicker periods. It steers the image's mean brightness
towards a target, smoothly, and starts from where the last session ended.
Each frame's exposure time, ISO, focus distance and rolling-shutter readout
go into `/camera/frame_metadata`. In very dark scenes, images come out dark
rather than blurred.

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

## Writing

- Samples from the camera, IMU and GPS go to a writer thread, so capture never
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
would stop a recording early. Before the first recording it assumes 0.65
bytes per pixel. On a Pixel 9a two recordings took 0.56 (bright) and 0.62
(partly dark). While recording, the rate is this recording's own over the last
10 s whenever that is higher.

Recordings go to `Documents/VAMR Recorder/<yyyy-MM-dd_HH-mm-ss>/`, a shared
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
adb shell am start -n ch.vamr.recorder/.MainActivity \
  --ez manual_exposure false --ez boot_clock false
```

`manual_exposure false` uses the
camera's own auto-exposure, `boot_clock false` treats the camera's clock as
unknown and runs the detection above.
