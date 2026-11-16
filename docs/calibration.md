# Calibrating the camera

SLAM needs to know how the camera's lens maps the world to pixels: its
intrinsics and its distortion. Some phones report these themselves
([recorder](recorder.md#camera): "Parameters from the phone"); many don't, at
least not for the ultra-wide, and what they report was measured at the
factory for the model, not for this phone. So the recording app can measure
them: print a board, show it to the camera, and the app works out the values
on the phone. Nothing but the phone and a printer is needed.

This calibrates the camera alone. The camera–IMU transform and time offset
are a different calibration ([Kalibr](https://github.com/ethz-asl/kalibr)),
which visual–inertial backends can also refine while they run.

## In the app

1. **Settings → Calibrate → Print board.** The board goes to the
   system's print dialog, which also saves it as a PDF. Any size works: the
   values don't depend on how large the board is, only on its squares being
   square, so nothing has to be measured. Fix the print on something flat; a
   board that bends gives wrong values.
2. **Start**, and show the board to the camera from many sides: near and far,
   tilted, and in every part of the picture, the edges too (that is where
   distortion shows). A hint says what to do next, and a small map of the
   camera's whole image shows where the board's corners have been seen: the
   live picture is cut to fill the screen, so only the map shows which parts
   of the image are still empty.
3. **Hold still** for each view. The app takes a view by itself when the
   board is still and somewhere it hasn't been yet. After 30 views it works
   out the calibration; the record button ends earlier (with at least 15
   views), and back gives up.
4. **Name and save.** The page shows the reprojection error (below 0.5 px is
   good, below 1 px usable) and, where the phone reports values of its own,
   how those do on the same views.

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

The code is in [`android/calibration`](../android/calibration). Its tests
calibrate cameras with known values, and find the board the app prints in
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
    "error_px": 0.31,
    "views": 30
}
```

`device`, `camera` and `image_size` are recording.yaml's `device.model`,
`camera.id` and the size of the recorded images: a calibration holds for that
camera at that size only, and the app lists only those that fit. `intrinsics`
and `distortion` are as in recording.yaml. `device_error_px`, if present, is
the error of the phone's own values on the same views.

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
extra:
  calibration:
    name: "Pixel 9 Pro, desk"
    created: "2026-11-16T11:41:24.715Z"
    error_px: 0.31
    views: 30
```

## Limits

- The values hold for one phone. Another phone of the same model is close,
  not equal (the optical centre differs by a few pixels); importing its
  calibration is better than none.
- The error says how well the values explain the views that were taken. If
  the board never reached the edges of the picture, a small error says
  nothing about the edges.
- Tested on the emulator's rendered camera, an ideal lens. On real phones,
  and on an ultra-wide in particular, it hasn't been measured yet how large
  the board has to appear to be found.
