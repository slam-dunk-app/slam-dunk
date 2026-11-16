# Calibrating the camera

SLAM needs to know how the camera's lens maps the world to pixels: its
intrinsics and its distortion. Some phones report these themselves
([recorder](recorder.md#camera): "Parameters from the phone"); many don't, at
least not for the ultra-wide, and what they report was measured at the
factory for the model, not for this phone. So the recording app can measure
them: print a board, show it to the camera, and the app works out the values
on the phone. Nothing but the phone and a printer is needed.

On a phone whose IMU the app can use, the same run goes on to measure how
the camera sits to the IMU: the rotation between them, the offset between
their clocks and, if the motion allows, the distance between them. The IMU's
noise isn't measured (that takes hours of lying still); backends use typical
values for phones.

## In the app

1. **Settings → Calibrate → Print board.** The board goes to the
   system's print dialog, which also saves it as a PDF. Any size works: the
   values don't depend on how large the board is, only on its squares being
   square, so nothing has to be measured. Fix the print on something flat; a
   board that bends gives wrong values.
2. **Start**, and show the board to the camera from many sides: near and far,
   tilted, and in every part of the picture, the edges too (that is where
   distortion shows). While calibrating the screen shows the camera's whole
   image, not the cut that otherwise fills the screen, so the board is seen
   wherever the camera sees it. A hint says what to do next, and a dot stays
   on every corner of the board in the views taken, so the parts of the image
   the board hasn't been in yet stand out.
3. **Hold still** for each view. The app takes a view by itself when the
   board is still and somewhere it hasn't been yet, 30 in all. The record
   button ends earlier (with at least 15 views), and back gives up.
4. **Then keep moving** for 20 seconds, the board in view: tilt, swing and
   twist the phone, and shift it to and fro. Smoothly: the green dots must
   stay on the board, and if they go, slow down. For these 20 seconds the
   exposure is at most 3 ms instead of 10, so the board stays sharp. The pill
   counts the seconds down; the record button ends earlier. This step is left
   out if the IMU is off, missing, or not on the camera's clock.
5. **Name and save.** The page shows the accuracy, which is the reprojection
   error: how far the board's corners lie from where the values put them
   (below 0.5 px is good, below 1 px usable). It is measured on views that
   were kept out of the calibration (see below), where the phone reports values of its own how
   those do on the same views, and the values that were found (see below).
   If the motion didn't tell the distance to the IMU, or nothing about the
   IMU at all, it says so, and why: the board was seen in too few frames,
   the phone turned too little about some axis, or the camera's turning and
   the gyroscope's didn't agree. The camera's calibration is good in each
   case. **Move again** does the 20 seconds again with the views as they
   are; what the first time found is kept unless the second finds more.

The values are shown again on the settings page, below the calibration that
is chosen. With "Phone's own values" chosen, what the phone itself reports is
shown there instead, and what it doesn't report is named: a phone may report
how the camera sits to the IMU and nothing of the lens.

- **The lens:** its model, focal length, optical centre and distortion; the
  number of views it was calibrated with and tested on; and how well it fits
  the views it was calibrated with.
- **Camera axes along the IMU's**, such as "x = -y, y = -x, z = -z (0.3°
  off)". Camera and IMU are both mounted square to the phone, so each of the
  camera's axes must lie along one of the IMU's. More than a fraction of a
  degree off means the calibration is wrong.
- **Camera from IMU**, in centimetres: a few, never more than the phone is
  large.
- **Time offset**, in milliseconds: a few, or a few tens.
- **Board squares:** how large the accelerometer says the board's squares
  are. Measure one with a ruler: if the two agree, the distance can be
  trusted too, since both come from the same fit.

Calibrating twice should give nearly the same values.

Recordings carry the calibration chosen on the settings page: a saved one, or
the phone's own values. The newest saved calibration is chosen when it is
saved. A phone that reports nothing and has no calibration chosen shows
"Camera not calibrated" as a problem, but still records.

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

While the phone is moved about, every frame that shows the board gives the
camera's position and rotation against it (now that the camera is
calibrated), and the IMU's samples are kept alongside. Two least-squares
fits follow, each run twice, the second time without what missed the first
(a flat board is sometimes seen flipped):

- **Rotation and time offset**, from turning. How far the camera turned
  between two frames a tenth of a second apart must be what the gyroscope's
  rates add up to meanwhile, seen in the camera's frame. The shift in time
  that makes the two agree best is the offset between the clocks (searched
  up to 100 ms either way, to a fraction of a millisecond); the rotation and
  the gyroscope's bias then follow directly. It takes at least 60 pairs of
  frames, turning that varies by at least 0.1 rad/s about every axis, and a
  fit that explains the turning to within 30 %; otherwise nothing is
  reported, with the reason.
- **Distance**, from accelerating. The accelerometer, summed up twice
  between frames 0.3 s apart, must give the path of a point at a fixed place
  beside the camera: the IMU. The same fit finds gravity's direction, the
  accelerometer's bias, and how large the board's squares are, so the board
  still needn't be measured: the accelerometer knows what a metre is. The
  distance is only kept if the fit explains the path well, pins the place
  down to a centimetre, and finds gravity within 5 % of 9.81 m/s²; otherwise
  it is left at zero, for the backend to refine.

A frame's time is taken as the middle of its exposure in the rows the board
is in (the sensor reads its rows out one after another), using the frame's
exposure and readout times. `time_offset_s` is therefore the offset between
the two clocks alone: a backend that takes a frame as one instant adds half
the exposure and half the readout time itself.

The code is in [`android/calibration`](../android/calibration). Its tests
calibrate cameras with known values, find the board the app prints in
pictures where its place is known, and move a phone with a known camera–IMU
transform along a made-up path, with and without noise, to find the
transform again.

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
the error of the phone's own values on the same views. The last four are
there if the calibration found how the camera sits to the IMU:
`T_imu_camera` and `time_offset_s` as in recording.yaml,
`imu_distance_measured` (if false, the transform's translation is zero),
`gyro_residual`, how far the camera's and the gyroscope's turning rates
stayed apart (rad/s, RMS), and, with a measured distance, `board_square_m`,
the size of the board's squares that came out of the same fit.

Debug builds also keep what the last moving about gave, in
`Documents/VAMR Calibrations/last-run/`: `frames.csv` (each frame with the
board: its time, exposure and readout times, the board's mean row, and the
camera's rotation and position by it), `imu.csv` (the IMU's samples) and
`result.txt` (what came of it). With these the camera–IMU fit can be run
again on a PC, to look into a calibration that went wrong.

**Import** on the settings page takes such a file from anywhere on the phone:
one made on another phone of the same model, or one from before a reinstall
(Android doesn't let a reinstalled app see the files of the old install, but
the file picker does).

## In a recording

The chosen calibration goes into recording.yaml as `camera.calibration`,
next to the phone's own values in `camera.device`, and where it came from
into `extra.calibration`:

```yaml
camera:
  calibration:
    intrinsics: [358.2137, 357.9051, 511.6204, 383.1187]
    distortion:
      model: equidistant
      values: [0.012004, -0.004117, 0.001302, -0.000214]
    T_imu_camera:
      - [0.0021, -1.0, -0.0041, 0.0118]
      - [-1.0, -0.002, -0.0008, -0.0342]
      - [0.0008, 0.0041, -1.0, 0.0021]
      - [0.0, 0.0, 0.0, 1.0]
    time_offset_s: 0.0031
extra:
  calibration:
    name: "Pixel 9 Pro, desk"
    created: "2026-11-16T11:41:24.715Z"
    error_px: 0.31
    views: 30
    imu_distance_measured: true
```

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
- The camera–IMU distance is the weakest result. In simulation with noise as
  a sharp picture gives it, it comes out within a few millimetres; rougher
  positions pull it off by a centimetre and more, which is why it is only
  kept when the fit is good. On the emulator, whose frame times jitter by
  tens of milliseconds, the rotation came out to a quarter of a degree and
  the board's size and gravity to 1 %, and the distance was not kept. It has
  not been compared with Kalibr on a real phone.
- The rotation and distance are those of the IMU as Android reports it: if
  the phone turns the IMU's axes itself, that is what is measured.
