# Calibrating the camera

SLAM needs to know how the camera's lens maps the world to pixels: its
intrinsics and its distortion. Some phones report these themselves
([recorder](recorder.md#camera): "Parameters from the phone"); many don't, at
least not for the ultra-wide, and what they report was measured at the
factory for the model, not for this phone. So the recording app can measure
them: print a board, show it to the camera, and the app works out the values
on the phone. Nothing but the phone and a printer is needed.

As an option, chosen at the start, the same run goes on to measure how the
camera sits to the IMU: the rotation between them, the offset between their
clocks and, if the motion allows, the distance between them. What it doesn't
find, recordings take from the phone; see [Camera to IMU](#camera-to-imu).
The IMU's noise isn't measured (that takes hours of lying still); backends
use typical values for phones.

## In the app

1. **Settings → Calibrate → Print board.** The board goes to the
   system's print dialog, which also saves it as a PDF. For the camera alone
   any size works: the values don't depend on how large the board is, only
   on its squares being square. Fix the print on something flat; a board that
   bends gives wrong values.
2. **Camera**, or **Camera and IMU**. The second is there only if the IMU can
   be used: it is on, the phone has one, motion sensors are allowed, and its
   timestamps are on the camera's clock. It needs the board's true size:
   measure a square of the print with a ruler (printers scale a little; on
   A4 at its size it is 35 mm) and enter it under **Square size (mm)**. The
   app keeps it for the next time.
3. **Show the board** to the camera from many sides: near and far, tilted,
   and in every part of the picture, the edges too (that is where distortion
   shows). While calibrating the screen shows the camera's whole image, not
   the cut that otherwise fills the screen, so the board is seen wherever
   the camera sees it. A hint says what to do next, and a dot stays on every
   corner of the board in the views taken, so the parts of the image the
   board hasn't been in yet stand out.
4. **Hold still** for each view. The app takes a view by itself when the
   board is still and somewhere it hasn't been yet, 30 in all. The record
   button ends earlier (with at least 15 views), and back gives up.
5. **Camera and IMU only: then move** for 60 seconds, the board in view. The
   pill counts the seconds down; the record button ends earlier. Hold the
   phone still for the first 3 seconds, which tell the gyroscope's bias and
   which way gravity points. Then turn the phone about each of its axes and
   shift it to and fro, briskly but smoothly: the green dots must stay on the
   board, and if they go, slow down. While moving, the exposure time is at
   most 3 ms, so the board stays sharp. That needs an exposure time set in
   the settings (the default): with Automatic exposure or At start the phone
   exposes, and the app can't shorten it.
6. **Name and save.** The page shows the accuracy, which is the reprojection
   error: how far the board's corners lie from where the values put them
   (below 0.5 px is good, below 1 px usable). It is measured on views that
   were kept out of the calibration (see below). Where the phone reports
   values of its own, it shows how those do on the same views, and then the
   values that were found (see below). If the moving didn't tell the
   distance to the IMU, or nothing about the IMU at all, it says so, and why:
   the board was seen in too few frames, the phone turned too little about
   some axis, or the camera's turning and the gyroscope's didn't agree. The
   camera's calibration is good in each case. **Move again** does the 60
   seconds again with the views as they are; what the first time found is
   kept unless the second finds more.

The values are shown again on the settings page, below the calibration that
is chosen. With "Phone's own values" chosen, what the phone itself reports is
shown there instead, and what it doesn't report is named: a phone may report
how the camera sits to the IMU and nothing of the lens.

- **The lens:** its model, focal length, optical centre and distortion; the
  number of views it was calibrated with and tested on; and how well it fits
  the views it was calibrated with.
- **Camera axes along the IMU's**, such as "x = -y, y = -x, z = -z (0.3°
  off)", if the calibration measured the rotation or the phone reports one.
  Camera and IMU are both mounted square to the phone, so each of the
  camera's axes must lie along one of the IMU's. More than a fraction of a
  degree off means the values are wrong.
- **Against the phone's rotation**, such as "0.4° apart": how far the
  measured rotation is from the one the phone reports, if it reports one.
  Both describe the same phone, so more than a degree or two means one of
  them is wrong.
- **Camera from IMU**, in centimetres: a few, never more than the phone is
  large. For the phone's own values, only if it gives it from the gyroscope;
  otherwise "not reported".
- **Time offset**, in milliseconds: a few, or a few tens.
- **Board squares:** the square size the calibration was made with.

Calibrating twice should give nearly the same values.

Recordings carry the calibration chosen on the settings page: a saved one, or
the phone's own values. The newest saved calibration is chosen when it is
saved. A phone that reports nothing and has no calibration chosen shows
"Camera not calibrated" as a problem, but still records; its recordings carry
a rough estimate of the intrinsics ([recorder](recorder.md#camera)).

Deleting a calibration asks first. Recordings made with it keep their values.

## How it works

- **The board** is a ChArUco board: a 5 × 7 chessboard with an ArUco marker
  (`DICT_4X4_50`) in each white square. The markers tell which part of the
  board is in view, so it needn't be seen whole; the chessboard's inner
  corners are what is measured. The app draws the board itself, so the print
  can't differ from what it looks for.
- **Finding it.** OpenCV finds the markers and, between them, the corners.
  It refines each corner in a window large enough to take in the neighbouring
  markers, which pulls corners up to half a pixel off; the app refines them
  again in a window that stays between the markers (to about 0.05 px on a
  clean image). A board too small in the picture for that is ignored.
- **Taking views.** A frame becomes a view if it shows at least 8 corners,
  the corners moved less than 2 % of the image's width per second since the
  frame before (phone cameras read a frame out row by row, so a moving board
  comes out bent), and they lie at least 8 % of the width from where they
  were in every view taken so far.
- **Working it out.** Both lens models of the
  [dataset format](dataset-format.md#recordingyaml) are fitted, each with four
  distortion values, which is what OpenVINS, VINS-Mono and Kalibr take:
  `radtan` (OpenCV's `calibrateCamera` without `k3`) and `equidistant`
  (OpenCV's fisheye model). `equidistant` is taken if its error is clearly
  smaller (below 90 % of `radtan`'s), as it is for a wide lens; otherwise
  `radtan`, the model every tool reads.
- **Testing it.** Every sixth view is kept out of the calibration: of 30
  views, 25 are calibrated with and 5 are tested on. The accuracy the app
  shows and judges by is the reprojection error on those 5, with the board
  placed anew in each. Values always fit the views they were made from; how
  they do on views they have never seen is the fairer measure. The fit to
  the 25 is shown beside it (`error_px` in the file; `test_error_px` and
  `test_views` are the test's).

### Camera to IMU

While the phone is moved about, every frame's board corners and every IMU
sample are kept. Three fits are made of them; the first is what a
calibration keeps, the other two are shown beside it on the result page
while the methods are compared:

- **Kalibr-faithful fit** (`KalibrFit`, `SplineCalibration.Settings.kalibr()`),
  the one kept. The method of Kalibr's camera–IMU calibration (Furgale,
  Rehder, Siegwart 2013) with rolling shutter (Huai et al. 2022, the
  JzHuai0108/kalibr fork), written from the papers and the fork's
  description: one smooth path of the phone through the whole run (a
  B-spline of order 6, 100 control points a second), slowly drifting IMU
  biases, every IMU sample, and every board corner at its own time (its
  image row, for the rolling shutter, whose readout time is estimated too).
  It finds the rotation, the time offset and the distance at once, each with
  its uncertainty; the distance is only kept where it is pinned down. About
  half a minute on a Pixel 9 Pro for a minute of moving. If it finds
  nothing, the pose fit's values are kept instead.
- **Spline fit**, the same idea made fast: a coarser path, every fourth IMU
  sample, constant biases.
- **Pose fit** (`ImuAlignment`): the camera's rotation in each frame from
  the board, against the gyroscope over the whole run. Rotation and time
  offset only; it also gives the others their start.

On a Pixel 9 Pro with an A4 board the three agree on the rotation within a
few tenths of a degree (and lie 0.7–0.8° from the phone's own value) and on
the time offset within 0.2 ms (about 1.4 ms). The distance is the weakest
value: with a printed board it came out 1–2 cm too far along the optical
axis, which a board bent by a millimetre or so explains (the still views
take the bend for a slightly shorter focal length). **Show the board on a
screen, or mount the print on glass.**

A frame's time is taken as the middle of its exposure in the rows the board
is in (the sensor reads its rows out one after another), using the frame's
exposure and readout times. `time_offset_s` is therefore the offset between
the two clocks alone: a backend that takes a frame as one instant adds half
the exposure and half the readout time itself.

The code is in [`android/calibration`](../android/calibration). Its tests
calibrate cameras with known values, find the board the app prints in
pictures where its place is known, and move a phone with a known camera–IMU
transform along a made-up path, with and without noise, to find the
transform again. No code of Kalibr's was copied, so its licence doesn't
apply; the papers are cited above and in
[SOURCES_AND_LICENSES.md](../SOURCES_AND_LICENSES.md).

## The file

A saved calibration is one JSON file in `Documents/VAMR Calibrations/` on the
phone (on Android 10, in the app's own folder under `Android/data`), named by
when it was saved:

```json
{
    "format": "vamr-calibration",
    "format_version": 1,
    "name": "Pixel 9 Pro, desk",
    "created": "2026-11-16T11:41:24.715Z",
    "device": "Google Pixel 9 Pro",
    "camera": "back ultra-wide (3)",
    "image_size": [1024, 768],
    "intrinsics": [358.2137, 357.9051, 511.6204, 383.1187],
    "distortion": { "model": "equidistant", "values": [0.012004, -0.004117, 0.001302, -0.000214] },
    "error_px": 0.27,
    "views": 30,
    "test_error_px": 0.31,
    "test_views": 5,
    "T_imu_camera": [[0.0021, -1.0, -0.0041, 0.0118], [-1.0, -0.002, -0.0008, -0.0342], [0.0008, 0.0041, -1.0, 0.0021], [0, 0, 0, 1]],
    "time_offset_s": 0.0031,
    "imu_distance_measured": true,
    "gyro_residual": 0.021,
    "board_square_m": 0.0351
}
```

`device`, `camera` and `image_size` are recording.yaml's `device.model`,
`camera.id` and the size of the recorded images: a calibration holds for that
camera at that size only, and the app lists only those that fit. `intrinsics`
and `distortion` are as in recording.yaml. `device_error_px`, if present, is
the error of the phone's own values on the same views. The last five are
there only if the calibration found how the camera sits to the IMU (a
calibration of the camera alone has none of them): `T_imu_camera` and
`time_offset_s` as in recording.yaml, `imu_distance_measured` (if false, the
transform's translation is zero), `gyro_residual`, how far the camera's and
the gyroscope's turning rates stayed apart (rad/s, RMS), and
`board_square_m`, the square size it was made with.

**Import** on the settings page takes such a file from anywhere on the phone:
one made on another phone of the same model, or one from before a reinstall
(Android doesn't let a reinstalled app see the files of the old install, but
the file picker does).

### Looking into a calibration

Debug builds also keep all that went into each calibration worked out, in a
folder of its own, `Documents/VAMR Calibrations/runs/<date>_<time>/`, so that
it can be worked out again on a computer (a folder of its own because Android
doesn't let a reinstalled app overwrite files an earlier install wrote):

- `views.csv`: the still views, one per line: `view` (its number; every sixth
  is a test view), `ids` (the corners seen, space-separated, numbered row by
  row from the board's top left inner corner) and `points` (their x y in
  pixels, space-separated pairs).
- `frames.csv`, after moving: each frame with the board. What tells when it
  saw the board: `frame_ns` (start of exposure, camera clock),
  `exposure_s`, `readout_s`, `rows` (the image's height), `mean_row` (the
  board's) and the result, `time_ns`; then its corners as in `views.csv`
  (`corners` is how many), and `pose`: the camera's rotation (3 × 3, by rows,
  camera to board) and position (in squares) by the board, empty if the frame
  didn't tell.
- `imu.csv`: the IMU's samples while moving, `time_ns,gx,gy,gz,ax,ay,az`, on
  the camera's clock (boot time).
- `result.txt`: the image size, the board, the camera values found and their
  errors, the phone's own `T_imu_camera` and time offset if it reports them,
  the square size entered, and what the IMU's fit came to: not moved, a
  problem and which, or a fit and its values.

## In a recording

The chosen calibration goes into recording.yaml as `camera.calibration`,
next to the phone's own values in `camera.device`, and where it came from
into `extra.calibration`:

```yaml
camera:
  device:
    intrinsics: [357.4333, 357.4333, 512.1899, 384.7658]
    T_imu_camera: [...]          # the phone's rotation, if it reports one
  calibration:
    intrinsics: [358.2137, 357.9051, 511.6204, 383.1187]
    distortion:
      model: equidistant
      values: [0.012004, -0.004117, 0.001302, -0.000214]
    T_imu_camera:                # only from Camera and IMU, if it was found
      - [0.0021, -1.0, -0.0041, 0.0118]
      - [-1.0, -0.002, -0.0008, -0.0342]
      - [0.0008, 0.0041, -1.0, 0.0021]
      - [0.0, 0.0, 0.0, 1.0]
    time_offset_s: 0.0031
extra:
  calibration:
    name: "Pixel 9 Pro, desk"
    created: "2026-11-16T11:41:24.715Z"
    error_px: 0.27
    views: 30
    test_error_px: 0.31
    imu_distance_measured: true
```

`extra.calibration.source` says where the lens's values come from:
`calibration` (with the lines above), `phone`, `estimate` (the phone reports
no intrinsics, and `camera.device.intrinsics` is a rough pinhole from the
lens's focal length and the sensor's size) or `none`.

Users of the data take each value from `calibration` if it is there and from
`device` otherwise ([dataset format](dataset-format.md#camera)): what a
calibration didn't measure comes from the phone.

## Camera to IMU

A visual-inertial backend also needs how the camera sits to the IMU: the
rotation between them, the distance between them, and the offset between
their clocks. What a recording carries:

| Value | From |
|---|---|
| Rotation | The calibration, if it was made with the IMU and found it. Otherwise the phone (`LENS_POSE_ROTATION`, in `camera.device`), where it reports one. Camera and IMU are mounted square to the phone, so it is an exchange of axes, as on the Pixel 9 Pro ("x = -y, y = -x, z = -z", 0.6° off). |
| Distance | The calibration, if it found the rotation; it is zero there unless `imu_distance_measured`. Otherwise the phone (`LENS_POSE_TRANSLATION`), only where it gives it from the gyroscope; otherwise none, and the backend starts from zero. It is a few centimetres. |
| Time offset | The calibration, if it found the rotation. Otherwise none: the app puts the IMU's timestamps on the camera's clock, so what is left is a few milliseconds. |
| Rolling shutter | `rolling_shutter_readout_s`, from the phone. |

VINS-Mono and OpenVINS refine the distance and the time offset while they
run, starting from these values; tools that can't (ORB-SLAM3, Basalt) take
them as they are, and a few centimetres and milliseconds off cost them some
accuracy but not tracking.

Why the measurement is an option and not part of every calibration: an
earlier build moved the phone about for 20 seconds after every calibration,
and the board's size came from the accelerometer. On a Pixel 9 Pro with an
A4 board, the twist about the optical axis matched the gyroscope well and
gave a steady time offset (about −5 ms), but the two tilts didn't: a flat
board seen from a hand's length tells the camera's tilt poorly, and
sometimes flipped. The rotation came out 3–5° off square, worse than the
phone's own, and the distance never passed its checks. Published
camera–IMU calibrations (Kalibr and the like) use a large target, a minute
or more of motion and a fit over the whole path. So the moving now lasts a
minute, starts still, and the board is measured; and since it may still do
worse than the phone, **Against the phone's rotation** shows how far the two
are apart, and a calibration of the camera alone leaves all of it to the
phone.

## Checked on simulated phones

On a real phone nobody knows the true values, so the calibration is checked
on simulated ones ([calibration_sim](../calibration_sim/README.md)). A
simulated phone is calibrated the way the app asks for it, with a lens with
distortion, a rolling shutter, motion blur, a hand's tremor and a noisy IMU;
the app's own `CalibrationSession` then works from the frames and the IMU's
samples alone, and what it finds is compared with what was simulated.

Five phones were run once each (14 December 2026). Phones A to C are tidy
and differ in lens, IMU place (2.3, 6.7 and 2.9 cm from the lens), time
offset and IMU. Phone D is modelled on a real calibration run with a Pixel 9
Pro's ultra-wide camera: that phone's lens and IMU noise, a hand that shakes
the phone as much as that run's IMU shows, accelerometer and gyroscope read
at different instants, a print whose corners curl 2.5 mm up, and 12 % of the
frames dropped. By the fit's own residuals it is as hard as the real run or
harder. Phone E is the worst case: three times that IMU noise at half the
rate, a quarter of the frames dropped, a noisy picture, a print curled 3 mm,
and the IMU mounted 10° off the axis swap the calibration starts from.

| Largest error | Phones A to C | Phone D | Phone E |
|---|---|---|---|
| Where the IMU sits | 0.3 mm | 0.6 mm | 5.7 mm |
| Rotation (A to D: 0.7 to 1.3° off nominal; E: 10°) | 0.04° | 0.27° | 0.37° |
| Time offset | under 0.01 ms | 0.01 ms | 0.03 ms |
| Rolling-shutter readout time | 0.02 ms | 0.31 ms | 0.29 ms |
| Focal length | 0.1 % | 0.3 % | 1.6 % |

The calibration gets a simulated phone's recording and nothing else: the
benchmark locks the folders with the true values while it runs, and a
calibration from a copy of a recording alone gives the same result.

With Phone D's IMU noise and bias drift multiplied by 3, 10 and 30, the IMU's
position came out 0.7, 1.4 and 3.1 mm off. A control run with Phone A's
frames and IMU data simulated for another place found that other place, so
the position follows from the data.

What it showed beyond that:

- **The time offset is tied to the readout time the phone reports.** The fit
  times a frame by its middle row, which it reaches with the reported readout
  time (as Kalibr does). So the offset it stores is the clocks' offset plus
  half of what the reported readout time is off by: right for a backend that
  uses the same reported readout time, 0.4 ms off the clocks' offset where
  the phone reports the readout 0.8 ms wrong. The readout time the fit finds
  itself is not saved.
- **The app's test error flatters the lens.** With the board placed anew in
  each test view, the error was 0.03 to 0.07 px on phones A to C, while the
  lens itself was 0.2 to 0.9 px RMS off the true one where the board had been
  shown, and up to 11 px in image corners it never reached.
- **A print that isn't flat shifts the lens centre, and the rotation with
  it.** On Phone D the lens centre came out 2.2 px off, which looks like the
  camera turned by 0.37°. The camera–IMU fit turns the camera to make up for
  it: of its rotation error of 0.27°, 0.11° is left without that part. The
  two errors largely cancel when lens and rotation are used together.
- **A focal length that is off pushes the IMU along the lens's axis.** On
  Phone E the still views put the focal length 1.6 % off, and the kept fit's
  IMU position is 5.6 mm off along the lens's axis, 0.9 mm at most sideways.
  Across the phones that forward error grows with the focal length's error
  (0.3 mm at 0.1 %, 0.5 mm at 0.3 %). The spline fit was 0.9 mm off on the
  same run. Reruns with a third of the IMU noise and without the
  accelerometer's lag changed nothing. Why the two fits differ here is not
  yet known.
- **The fit's own uncertainty doesn't see the noise.** At 30 times the IMU
  noise it still reports ±0.7 mm for a position that is 3.1 mm off: the
  uncertainty comes from the noise the app assumes, not from the data.

A simulation shows that the method and its code are right, not everything a
real phone does (optical stabilisation, a lens that refocuses, temperature
drift, a print bent in some other way than an even bowl).

## Limits

- The values hold for one phone. Another phone of the same model is close,
  not equal (the optical centre differs by a few pixels); importing its
  calibration is better than none.
- The error says how well the values explain views of the board, also those
  kept out of the calibration. If the board never reached the edges of the
  picture in any view, a small error says nothing about the edges.
- Tested on the emulator's rendered camera, an ideal lens. On real phones,
  and on an ultra-wide in particular, it hasn't been measured yet how large
  the board has to appear to be found.
- The camera–IMU distance is the weakest result: on simulated phones within
  a millimetre (see above), on a real phone off by a centimetre or two with
  a board that isn't flat. It hasn't been compared with Kalibr, or with a measurement of
  the phone, on a real phone. For SLAM it matters least of the camera–IMU
  values: a centimetre off costs little, and VINS-Mono and OpenVINS refine it.
- The rotation and distance are those of the IMU as Android reports it: if
  the phone turns the IMU's axes itself, that is what is measured.
- On a phone that reports no camera-to-IMU rotation, a recording made with a
  calibration of the camera alone carries the one the camera's facing and
  sensor orientation give, which is right to within the lens's mounting, a
  degree or so.
