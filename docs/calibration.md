# Calibrating the camera

SLAM needs to know how the camera's lens maps the world to pixels: its
intrinsics and its distortion. Some phones report these themselves
([recorder](recorder.md#camera): "Parameters from the phone"); many don't, at
least not for the ultra-wide, and what they report was measured at the
factory for the model, not for this phone. So the recording app can measure
them: print a board, show it to the camera, and the app works out the values
on the phone. Nothing but the phone and a printer is needed.

How the camera sits to the IMU is not measured in the app; see
[Camera to IMU](#camera-to-imu) for why, and where those values come from.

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
4. **Name and save.** The page shows the accuracy, which is the reprojection
   error: how far the board's corners lie from where the values put them
   (below 0.5 px is good, below 1 px usable). It is measured on views that
   were kept out of the calibration (see below). Where the phone reports
   values of its own, it shows how those do on the same views, and then the
   values that were found (see below).

The values are shown again on the settings page, below the calibration that
is chosen: the lens model, focal length, optical centre and distortion; the
number of views it was calibrated with and tested on; and how well it fits
the views it was calibrated with. With "Phone's own values" chosen, what the
phone itself reports is shown there instead, and what it doesn't report is
named: a phone may report how the camera sits to the IMU and nothing of the
lens.

- **Camera axes along the IMU's**, such as "x = -y, y = -x, z = -z (0.3°
  off)", if the phone reports the rotation. Camera and IMU are both mounted
  square to the phone, so each of the camera's axes lies along one of the
  IMU's.
- **Camera from IMU**, in centimetres, if the phone reports where the camera
  is from the gyroscope; otherwise "not reported".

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

The code is in [`android/calibration`](../android/calibration). Its tests
calibrate cameras with known values and find the board the app prints in
pictures where its place is known.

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
    "test_views": 5
}
```

`device`, `camera` and `image_size` are recording.yaml's `device.model`,
`camera.id` and the size of the recorded images: a calibration holds for that
camera at that size only, and the app lists only those that fit. `intrinsics`
and `distortion` are as in recording.yaml. `device_error_px`, if present, is
the error of the phone's own values on the same views. Files saved by
earlier builds may also hold `T_imu_camera`, `time_offset_s` and a few more
fields from the camera–IMU step those builds had; they are ignored.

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
  device:
    intrinsics: [357.4333, 357.4333, 512.1899, 384.7658]
    T_imu_camera: [...]          # the phone's rotation, if it reports one
  calibration:
    intrinsics: [358.2137, 357.9051, 511.6204, 383.1187]
    distortion:
      model: equidistant
      values: [0.012004, -0.004117, 0.001302, -0.000214]
extra:
  calibration:
    name: "Pixel 9 Pro, desk"
    created: "2026-11-16T11:41:24.715Z"
    error_px: 0.27
    views: 30
    test_error_px: 0.31
```

A calibration holds the lens only. Users of the data take each value from
`calibration` if it is there and from `device` otherwise
([dataset format](dataset-format.md#camera)), so `T_imu_camera` still comes
from the phone.

## Camera to IMU

A visual-inertial backend also needs how the camera sits to the IMU: the
rotation between them, the distance between them, and the offset between
their clocks. The app doesn't measure these; what a recording carries is:

| Value | From |
|---|---|
| Rotation | The phone (`LENS_POSE_ROTATION`, in `camera.device`), where it reports one. Camera and IMU are mounted square to the phone, so it is an exchange of axes, as on the Pixel 9 Pro ("x = -y, y = -x, z = -z", 0.6° off). |
| Distance | The phone (`LENS_POSE_TRANSLATION`), only where it gives it from the gyroscope; otherwise none, and the backend starts from zero. It is a few centimetres. |
| Time offset | None. The app puts the IMU's timestamps on the camera's clock, so what is left is a few milliseconds. |
| Rolling shutter | `rolling_shutter_readout_s`, from the phone. |

VINS-Mono and OpenVINS refine the distance and the time offset while they
run, starting from these values; tools that can't (ORB-SLAM3, Basalt) take
them as they are, and a few centimetres and milliseconds off cost them some
accuracy but not tracking.

An earlier build did measure camera to IMU in the app: after the views, the
phone was moved about for 20 seconds with the board in view, and the
camera's turning (from the board) was matched against the gyroscope's. On a
Pixel 9 Pro with an A4 board, the twist about the optical axis matched well
and gave a steady time offset (about −5 ms), but the two tilts didn't: a
flat board seen from a hand's length tells the camera's tilt poorly, and
sometimes flipped. The rotation came out 3–5° off square, worse than the
phone's own, and the distance never passed its checks. Published
camera–IMU calibrations (Kalibr and the like) use a large target, a minute
or more of motion and a fit over the whole path; nothing we found does it
with an A4 board in 20 seconds. So that step was taken out, and the
distance and time offset are left to the backend.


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
- On a phone that reports no camera-to-IMU rotation, a recording carries
  none, and a backend has to be given one or find it itself.
