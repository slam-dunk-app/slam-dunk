# Calibrating the camera

SLAM needs to know how the camera's lens maps the world to pixels: its
intrinsics and its distortion. Some phones report these themselves
([recorder](recorder.md#camera): "Parameters from the phone"); many don't, at
least not for the ultra-wide, and what they report was measured at the
factory for the model, not for this phone. So the recording app can measure
them: show the camera a board on a laptop's screen, and the app works out the
values on the phone.

As an option, chosen at the start, the same run goes on to measure how the
camera sits to the IMU: the rotation between them, the offset between their
clocks and, if the motion allows, the distance between them. What it doesn't
find, recordings take from the phone; see [Camera to IMU](#camera-to-imu).
The IMU's noise isn't measured (that takes hours of lying still); backends
use typical values for phones.

## In the app

In the app, open **Settings → Calibration**. It lists the phone's cameras, the
one in use first, each with its saved calibrations and its factory
calibration, which is what the phone itself reports. **Calibrate** starts a
new one for that camera; if the camera isn't the one in use, the app switches
to it until you're done.

1. **Camera**, or **Camera and IMU**. The second is there only if the IMU can
   be used: it is on, the phone has one, motion sensors are allowed, and its
   timestamps are on the camera's clock.
2. **Show the board on a laptop or PC.** In the [hub](../hub/README.md),
   click **Calibration board**: it fills the screen. With the phone connected
   to the hub, the board opens by itself when you tap Calibrate in the app,
   and closes when you're done (or a minute after losing the phone).
   Click **Full screen** there for the largest board: browsers allow that
   only after a click. A screen is flat by
   itself; a board that bends gives wrong values. Without the hub, **Print it
   instead** in the app opens the system's print dialog,
   which also saves the board as a PDF. Open that full screen, or print it
   and fix the print on something flat. For the camera alone any size works:
   the values don't depend on how large the board is, only on its squares
   being square.
3. **Camera and IMU only: the square size.** The IMU needs the board's true
   size. With the phone connected, the hub fills it in
   ([below](#how-it-works)); if its page still asks you to measure, or for a
   print, measure the side of one of the large black squares with a ruler, on
   the screen or the print (printers scale a little; on A4 at its size it is
   35 mm), and enter it in mm. The app keeps it for the next time.
4. **Start**, and point the camera at the board.
5. **Take 30 views** of the board from many sides: near and far, tilted,
   and in every part of the picture, the edges too (that is where distortion
   shows). Hold still for each: the app takes a view by itself when the board
   is still and somewhere it hasn't been yet. While calibrating the screen
   shows the camera's whole image, not
   the cut that otherwise fills the screen, so the board is seen wherever
   the camera sees it. A hint says what to do next, and a dot stays on every
   corner of the board in the views taken, so the parts of the image the
   board hasn't been in yet stand out. The record
   button ends earlier (with at least 15 views), and back gives up.
6. **Camera and IMU only: then move** for 60 seconds, the board in view. The
   pill counts the seconds down; the record button ends earlier. Hold the
   phone still for the first 3 seconds, which tell the gyroscope's bias and
   which way gravity points. Then turn the phone about each of its axes and
   shift it to and fro, briskly but smoothly: the green dots must stay on the
   board, and if they go, slow down. While moving, the exposure time is at
   most 3 ms, so the board stays sharp. That needs an exposure time set in
   the settings (the default): with Automatic exposure or At start the phone
   exposes, and the app can't shorten it.
7. **Name and save.** The page shows the accuracy, which is the reprojection
   error: how far the board's corners lie from where the values put them
   (below 0.5 px is good, below 1 px usable). It is measured on views that
   were kept out of the calibration (see below). Where the phone has a
   factory calibration, it shows how that does on the same views. **Details**
   has the values that were found (see below). If the moving didn't tell the
   distance to the IMU, or nothing about the IMU at all, it says so, and why:
   the board was seen in too few frames, the phone turned too little about
   some axis, or the camera's turning and the gyroscope's didn't agree. The
   camera's calibration is good in each case. **Move again** does the 60
   seconds again with the views as they are; what the first time found is
   kept unless the second finds more.

The chevron beside a calibration on the calibration page shows its values,
next to those of the factory calibration if there is one, to compare. The
factory calibration's own details name what the phone doesn't report: it may
report how the camera sits to the IMU and nothing of the lens.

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
  large. For the factory calibration, only if the phone gives it from the gyroscope;
  otherwise "not reported".
- **Time offset**, in milliseconds: a few, or a few tens.
- **Board squares:** the square size the calibration was made with.

Calibrating twice should give nearly the same values.

Recordings carry the calibration chosen for their camera: a saved one, or the
factory calibration. The app keeps a choice for each camera, and chooses a
calibration when it is saved. A phone that reports nothing and has no calibration chosen shows
"Camera not calibrated" as a problem, but still records; its recordings carry
a rough estimate of the intrinsics ([recorder](recorder.md#camera)).

Deleting a calibration asks first. Recordings made with it keep their values.

## How it works

- **The board** is a ChArUco board: a 5 × 7 chessboard with an ArUco marker
  (`DICT_4X4_50`) in each white square. The markers tell which part of the
  board is in view, so it needn't be seen whole; the chessboard's inner
  corners are what is measured. The app draws the board to print itself, so
  the print can't differ from what it looks for; the hub draws the same board
  (`hub/app/src/board.ts`), so a change to one needs the same in the other.
- **Its size on a screen.** The browser knows a square's size in pixels but not
  the screen's in millimetres. On Linux the hub reads that from the screen's
  own description (EDID) and sends the phone the square size. Where it can't
  (on macOS and Windows, with a screen that doesn't say, or with several it
  can't tell apart), it isn't sure. Without the screen's size it assumes a
  typical laptop's screen, 310 mm wide: within about a tenth for a 13 to 16
  inch one, far off for a large monitor. Whenever it isn't sure, the hub's page
  still asks for a measurement, and its guess never replaces a size you
  entered. The app shows an exact size with one decimal (28.0) and a guess
  without (28).
- **Finding it.** OpenCV finds the markers and, between them, the corners.
  It refines each corner in a window large enough to take in the neighbouring
  markers, which pulls corners up to half a pixel off; the app refines them
  again in a window that stays between the markers (to about 0.05 px on a
  clean image). A board too small in the picture for that is ignored. A main
  camera, focused far away, shows a board nearby blurred. So that its markers
  can still be read, only the middle of each of their cells is looked at, and a
  corner that the second refining moves by more than a pixel is dropped: it was
  drawn to the edge of a blurred marker.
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
sample are kept, and one fit is made of them (`SplineCalibration`). It is
the method of Kalibr's camera–IMU calibration (Furgale, Rehder, Siegwart
2013), with each corner at its own time for the rolling shutter (Huai et al.
2022), cut down to what a phone needs: one smooth path of the phone through
the whole run (a B-spline of order 4, a control point every 40 ms), constant
IMU biases, the IMU's samples averaged in fours, and every board corner at
the time of its image row, by the readout time the phone reports. Corners
far off count less. It finds the rotation, the time offset and the distance
at once, each with its uncertainty; the distance is only kept where it is
pinned down. If it finds nothing, the calibration is of the camera alone,
and the result page says why.

The fit starts from the camera's axes along the IMU's as the phone reports
them, rounded to a plain exchange of axes, and from the time offset of a
quick fit of the camera's turning in each frame against the gyroscope
(`ImuAlignment`). That quick fit also gives the axes where the phone reports
none, and the reason when a run can't tell how the camera sits to the IMU.

Two other fits were tried beside this one and dropped: one that followed the
Kalibr fork's settings closely (a finer path, drifting biases, the readout
time estimated too), and the quick fit as a result of its own. On simulated
phones, the fit kept was as close or closer in seven of nine runs and three
times as fast; the quick fit never found the distance.

On a Pixel 9 Pro with an A4 board the fits tried agreed on the rotation
within a few tenths of a degree (0.7–0.8° from the phone's own value) and on
the time offset within 0.2 ms (about 1.4 ms). The distance is the weakest
value: with a printed board it came out 1–2 cm too far along the optical
axis, which a board bent by a millimetre or so explains (the still views
take the bend for a slightly shorter focal length). **Show the board on a
screen, or mount the print on glass.**

A frame's time is taken as the middle of its exposure in the rows the board
is in (the sensor reads its rows out one after another), using the frame's
exposure and readout times. What the fit finds is therefore the offset
between the two clocks alone, and that is what a saved calibration holds. It
isn't what a backend needs. A backend takes a frame as one instant at its
timestamp, the start of its exposure, while the frame stands for the scene
half an exposure and half a readout later. So a recording carries the whole
of it ([In a recording](#in-a-recording)):

    time_offset_s = clocks' offset + exposure / 2 + readout / 2

with the exposure and readout times of that recording's frames. On a Pixel 9
Pro's ultra-wide camera at 10 ms exposure that is 1.5 + 5 + 12.9 = 19.4 ms.

The code is in [`android/calibration`](../android/calibration). Its tests
calibrate cameras with known values, find the board the app prints in
pictures where its place is known, and move a phone with a known camera–IMU
transform along a made-up path, with and without noise, to find the
transform again. The papers it follows are cited above; the licences of the
libraries the app ships are in
[THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md).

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
camera at that size only, and the app lists it with the camera it fits. `intrinsics`
and `distortion` are as in recording.yaml. `device_error_px`, if present, is
the error of the factory calibration on the same views. The last five are
there only if the calibration found how the camera sits to the IMU (a
calibration of the camera alone has none of them): `T_imu_camera` as in
recording.yaml, `time_offset_s`, `imu_distance_measured` (if false, the
transform's translation is zero), `gyro_residual`, how far the gyroscope's
rates stayed from the fitted motion's (rad/s, RMS), and
`board_square_m`, the square size it was made with.

`time_offset_s` here is the offset between the camera's and the IMU's clocks
alone (`t_imu = t_camera + time_offset_s`, with a frame timed at the middle
of its exposure and by its rows). It doesn't depend on the exposure, so one
calibration serves recordings at any exposure. It is not recording.yaml's
`time_offset_s`, which the app works out from it for each recording
([In a recording](#in-a-recording)). A file made elsewhere and imported has
to hold the same.

**Share**, among a calibration's details, hands this file to another app,
named like the calibration; **Save** in the share sheet puts it in a folder of
your choice. The factory calibration can be shared too, if the
phone reports both intrinsics and distortion. Its file has only what the phone
really reports: no `error_px`, `views` or `time_offset_s`, and `T_imu_camera`
only if the phone gives the rotation, with `imu_distance_measured` saying
whether it gives the position as well.

**Import** on the calibration page takes such a file from anywhere on the
phone: one made on another phone of the same model, or one from before a
reinstall (Android doesn't let a reinstalled app see the files of the old
install, but the file picker does). The app finds the camera it is for by
`device`, `camera` and `image_size`, and refuses a file that fits none. These
name a phone model, not one phone: on another phone of the model the values
are close, but not its own.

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
next to the factory calibration in `camera.device`, and where it came from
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
    time_offset_s: 0.021         # 0.0031 + 0.01 / 2 + 0.0258 / 2
extra:
  calibration:
    name: "Pixel 9 Pro, desk"
    created: "2026-11-16T11:41:24.715Z"
    error_px: 0.27
    views: 30
    test_error_px: 0.31
    imu_distance_measured: true
    time_offset:                 # what camera.calibration.time_offset_s is made of
      clocks_s: 0.0031           # the calibration's: the two clocks alone
      exposure_s: 0.01
      readout_s: 0.0258
      exposure: fixed            # fixed | mean | at_start
```

The calibration's values go in as they were saved, except the time offset.
A recording's `time_offset_s` is for its frames as they are stamped, at the
start of their exposure, taken as one instant: the calibration's offset
between the clocks, plus half the exposure time, plus half the readout time.
A backend uses it as it is and adds nothing. `extra.calibration.time_offset`
says what went into it; a recording made with a Camera and IMU calibration
that has no `time_offset` there is from before this, and its `time_offset_s`
is the clocks' offset alone. `exposure` says how the exposure time is known:

| `exposure` | |
|---|---|
| `fixed` | Every frame had this exposure time (within 0.2 ms): the offset is right for all of them. |
| `mean` | The exposure changed over the recording (**Adaptive**, or a camera that can't fix it), and this is the mean of the frames' exposure times. The offset is off by half of what a frame's exposure differs from it; `/camera/frame_metadata` has each frame's. |
| `at_start` | The recording wasn't finished (the app was stopped, and the recording recovered): the exposure the camera reported just before it. |

A time the phone doesn't report adds nothing and is left out: without
`readout_s` no readout half is in the offset, without `exposure_s` no
exposure half.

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
| Time offset | The calibration's offset between the clocks, if it found the rotation, plus half the recording's exposure and readout times ([In a recording](#in-a-recording)). Otherwise none: the app puts the IMU's timestamps on the camera's clock, so what is left of the clocks' offset is a few milliseconds, and the backend adds the readout half itself. |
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
simulated phone follows a scripted path over the board; its pictures are
ray-traced through a lens with distortion, each image row at its own time,
and its IMU's samples follow from the same path. The app's own
`CalibrationSession` then works from the frames and the IMU's samples alone,
and what it finds is compared with what was simulated. It gets a simulated
phone's recording and nothing else: the benchmark locks the folders with the
true values while it runs.

Three phones are simulated (28 December 2026). Phone 1 is the ideal
reference: an ordinary lens, no rolling shutter, an IMU that reads exactly
what happens to it. Phone 2 is the same phone, moved in exactly the same way,
with a rolling shutter of 25.8 ms and the noise of a smartphone's IMU (the
Bosch BMI260's published 0.008 °/s/√Hz and 160 µg/√Hz, with assumed biases
that drift). Phone 3 is another phone with the same rolling shutter and IMU
noise: an ultra-wide, fisheye lens, the IMU 6.7 cm from the lens in place of
2.3 cm, the clocks off the other way. No phone has sensor noise or motion
blur in its pictures. Phones 2 and 3 are calibrated five times, each time
with the IMU's noise drawn anew. `./benchmark.sh` in `calibration_sim/` runs
all of it again and prints this table, the errors of what the app found: for
Phones 2 and 3 the mean of the five draws, with the worst draw in brackets.

| Phone | Lens model | Rolling shutter | IMU noise | Focal length (%) | IMU position (mm) | Rotation (°) | Time offset (ms) |
|---|---|---|---|---|---|---|---|
| Phone 1 | radial-tangential | no | no | 0.000 | 0.01 | 0.009 | 0.000 |
| Phone 2 | radial-tangential | 25.8 ms | yes | +0.051 | 0.19 (0.28) | 0.015 (0.015) | -0.002 (-0.013) |
| Phone 3 | fisheye | 25.8 ms | yes | +0.029 | 0.10 (0.15) | 0.026 (0.027) | -0.003 (-0.014) |

The time offset is measured against the offset between the two clocks that
was simulated. Every draw, with the optical centre and the lens error, is in
[calibration_sim/results/2026-12-28.md](../calibration_sim/results/2026-12-28.md).

Without noise or a rolling shutter the calibration finds what was simulated
(Phone 1); what is left is what finding corners in pixels costs. With a
rolling shutter and IMU noise it stays within 0.06 % in the focal length,
0.3 mm in the IMU's position, 0.03° in the rotation and 0.02 ms in the time
offset, on both lenses. On Phone 3 the app chose the fisheye model by itself.

The focal length's error on Phone 2 is the rolling shutter's: the lens fit
takes each view as taken at one instant, and a view is taken while the board
may still move slowly (here up to 15 px/s, which shifts a corner by up to
0.25 px). With exact corners that alone gives +0.025 % in the focal length
and 0.19 px in the centre. The pictures have no noise, so the lens found is
the same in all five draws; the IMU's noise moves the IMU's position by
about 0.1 mm from draw to draw and the time offset by about 0.01 ms.
Phone 3's rotation error is its optical centre's: a centre 0.28 px off looks
like the camera turned by 0.029°, and the fit turns the camera to make up
for it; 0.004° is left without that part.

This shows that the method and its code are right. It doesn't show how
accurate the calibration is on a particular real phone: not simulated are a
print that isn't flat, noise and blur in the pictures, a hand's tremor,
dropped frames, optical stabilisation, a lens that refocuses and temperature
drift.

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
  a millimetre, on a real phone off by a centimetre or two with a board that
  isn't flat. It hasn't been compared with Kalibr, or with a measurement of
  the phone, on a real phone. For SLAM it matters least of the camera–IMU
  values: a centimetre off costs little, and VINS-Mono and OpenVINS refine it.
- A recording's time offset holds one exposure time. With **Adaptive**
  exposure that is the mean over the recording, and the offset is off by half
  of what a frame's exposure differs from it: little under steady light,
  several milliseconds in a recording that goes from sunlight into the dark
  (half the exposure is 0.5 ms at 1 ms and 16 ms at 33 ms). Fix the exposure
  where the offset matters.
- Recordings made before the app wrote `extra.calibration.time_offset` carry
  the clocks' offset alone as `time_offset_s`, about 18 ms short on a Pixel 9
  Pro at 10 ms exposure. They can be put right by hand: add half the
  exposure (`/camera/frame_metadata`) and half `rolling_shutter_readout_s`.
- The exposure and readout halves have been checked on one simulated phone
  (a fit that takes each frame as one instant at its timestamp found
  15.54 ms, the recording would carry 15.49 ms, the clocks' offset alone is
  1.06 ms) and against what the OpenVINS and ORB-SLAM3 wrappers make of the
  header, not yet by a backend's own estimate on a real recording.
- The rotation and distance are those of the IMU as Android reports it: if
  the phone turns the IMU's axes itself, that is what is measured.
- On a phone that reports no camera-to-IMU rotation, a recording made with a
  calibration of the camera alone carries the one the camera's facing and
  sensor orientation give, which is right to within the lens's mounting, a
  degree or so.
