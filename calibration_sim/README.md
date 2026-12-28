# Calibration benchmark: simulated phones

On a real phone nobody knows the true calibration values. So the app's calibration is checked on
simulated phones, where they are known. Three phones are simulated being calibrated; the app's
own calibration code works from their pictures and IMU samples alone; a table shows how far what
it found is from what was simulated.

## Run it

```sh
cd calibration_sim
export VAMR_OPENCV_NATIVE=~/opencv-desktop/native
./benchmark.sh
```

It prints the tables below. On a laptop with eight cores the first run takes 47 minutes, most of
it rendering the pictures (10 to 13 minutes a phone). A second run takes 11 minutes, because
pictures that are already rendered are kept.

Needed once, on Linux (it has only been run on Ubuntu):

- **JDK 21 and the Android SDK**, as for building the app ([android/README.md](../android/README.md)).
  The benchmark runs the app's own code, so it builds it.
- **[uv](https://docs.astral.sh/uv/)**, which runs the Python scripts.
- **OpenCV for the computer**: `./build_opencv.sh ~/opencv-desktop` (about ten minutes, needs
  cmake and g++: `sudo apt install cmake g++`). `VAMR_OPENCV_NATIVE` is the folder it prints.
- **ffmpeg** (`sudo apt install ffmpeg`), only for a video of each phone's calibration:
  `uv run videos.py out-report`.

Everything it writes is in `out-report/`: the tables with their rows as LaTeX (`table.md`),
every number (`results.md`), and per phone the pictures, the true values and the result.

## What is simulated

There is no physics engine: a phone is moved along a scripted path over the app's ChArUco board.

1. **The movements** are those the app asks for: 30 still views of the board (near, far, at the
   picture's edges, tilted), then a minute of tilting, swinging, twisting and shifting.
2. **The camera's pictures** are ray-traced: for every pixel, a ray through the lens (a pinhole
   with OpenCV's distortion) onto the board. With a rolling shutter, each image row is taken at
   its own instant.
3. **The IMU's samples** (gyroscope and accelerometer, 400 a second) are computed from the same
   path, at the spot where the IMU sits in the phone, with gravity.
4. **The app's calibration code** then gets only the pictures and the IMU samples, as on a phone,
   and its result is compared with what was simulated.

## The three phones

| | Lens | Rolling shutter | IMU noise | IMU from the camera |
|---|---|---|---|---|
| **Phone 1**, the ideal reference | ordinary (radial-tangential), 70° wide | no | no | 2.3 cm away: 2.0 left, 1.2 down, 0.2 behind |
| **Phone 2**, an ordinary camera | the same | yes, 25.8 ms | yes | the same |
| **Phone 3**, an ultra-wide camera | ultra-wide (fisheye), 98° wide | yes, 25.8 ms | yes | 6.7 cm away: 5.8 right, 3.4 down, 0.4 behind |

- **IMU noise** is the published noise of a smartphone IMU, the Bosch BMI260 (0.008 °/s/√Hz and
  160 µg/√Hz), with biases that drift. Phones 2 and 3 are calibrated five times, each time with
  the noise drawn anew.
- **The movements** of Phones 1 and 2 are exactly the same. Phone 3 follows the same script,
  held nearer the board, as its wider lens needs.
- **The pictures** have no sensor noise and no motion blur on any phone.

## Results

Every number is an error: what the app's calibration found against what was simulated
(28 December 2026). For Phones 2 and 3 it is the mean of the five draws, with the worst draw in
brackets.

| Phone | Lens model | Rolling shutter | IMU noise | Focal length (%) | IMU position (mm) | Rotation (°) | Time offset (ms) |
|---|---|---|---|---|---|---|---|
| Phone 1 | radial-tangential | no | no | 0.000 | 0.01 | 0.009 | 0.000 |
| Phone 2 | radial-tangential | 25.8 ms | yes | +0.051 | 0.19 (0.28) | 0.015 (0.015) | -0.002 (-0.013) |
| Phone 3 | fisheye | 25.8 ms | yes | +0.029 | 0.10 (0.15) | 0.026 (0.027) | -0.003 (-0.014) |

- With nothing in its way (Phone 1) the calibration finds what was simulated.
- With a rolling shutter and IMU noise it finds the focal length within 0.06 %, the IMU within
  0.3 mm, the rotation within 0.03° and the time offset within 0.02 ms, on both lenses.
- On Phone 3 the app chose the fisheye lens model by itself.
- Running it again gives the same numbers. Every draw, with the optical centre and the lens
  error, is in the full table: `out-report/table.md`, [results/2026-12-28.md](results/2026-12-28.md).

**What this shows:** the method and its code are right. **What it doesn't show:** how accurate
the calibration is on a particular real phone. More on all of this: [DETAILS.md](DETAILS.md).
