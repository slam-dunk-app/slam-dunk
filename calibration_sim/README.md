# Calibration benchmark: simulated phones

Does the app's calibration find the right values? On a real phone nobody knows the right values:
where the IMU sits behind the lens isn't printed anywhere. Here they are known, because the phone
is simulated. The benchmark simulates a phone being calibrated the way the app asks for it, hands
the app's own calibration code what that phone would have recorded, and compares what the code
works out with what was simulated.

```sh
./build_opencv.sh ~/opencv-desktop                        # once, about ten minutes
export VAMR_OPENCV_NATIVE=~/opencv-desktop/native
./run.sh                                                  # phones A, B and C, about 15 minutes each
./run.sh phone-d phone-e                                  # the one closest to a real phone and the worst case, about 25 minutes each
./variant.sh phone-d phone-d-noise-3 --imu-noise 3        # its frames again with 3 times the IMU noise
uv run compare_real.py real/pixel-9-pro-2026-11-17 out/phone-d   # a real run beside the simulated one
uv run videos.py out                                      # a video of each run (needs ffmpeg)
uv run page.py out                                        # the results as a web page, out/page/
```

`run.sh` prints the results and writes them to `out/results.md` and `out/results.json`
(`out/` is not in git; results are kept in `results/`: `2026-12-18.md` for the fit the app keeps,
`2026-12-14.md` from when three camera–IMU fits were compared on the same runs).
`TEX=table.tex ./run.sh` also writes them as a LaTeX table, to copy into the report by hand.
`SEED=2 OUT=out-2 ./run.sh` repeats it with another hand motion and other noise. A render that
was stopped goes on where it left off.

## What the calibration is given, and what not

The app's code gets a folder, `out/<phone>/recording/`, with only what a phone gives the app:

- the camera's frames as 8-bit gray images, each with its timestamp, exposure time and the
  readout time the phone reports (a few percent off the true one, as on phones);
- the IMU's samples with their timestamps;
- the image size, which way round the camera sits in the phone (one of 24 axis swaps, which the
  app derives from the camera's facing and sensor orientation), and the side of the board's
  squares, which the user measures with a ruler.

It is not given the lens's values, where the IMU sits, how the lens is turned off its nominal
mounting, the time offset between the clocks, the true readout time, or the phone's path. Those
are in `out/<phone>/truth/`, which only `evaluate.py` and `videos.py` read.

That it gets no more is checked in three ways:

- `run.sh` and `variant.sh` lock every `truth/` folder (`chmod 000`) while the app's calibration
  runs, so it could not read them if it tried;
- calibrating from a copy of a recording alone, somewhere else on the disk, gives the same
  result to the last digit (tried with Phone D on 14 December 2026);
- the frames are plain PNG images with nothing stored beside the pixels, and
  `SimulatedPhoneTest` reads four kinds of file, all listed above.

Two things are kinder than on a real phone: the square's side is exact, where a ruler is a few
tenths of a percent off (which scales the IMU's distance by as much), and the frames' timestamps
are exact. The test also tells the calibration when the still part ends and the moving starts,
as the app's own screen does on a phone.

The code that runs is the app's: `SimulatedPhoneTest` (in `android/app/src/test`) drives the
same `CalibrationSession` the app's controller drives, which finds the board in each frame with
OpenCV, takes the views, fits the lens, and fits camera to IMU. Nothing of it is reimplemented
for the benchmark. It runs on the computer's JVM instead of a phone, with OpenCV's native
library built for the computer from the same version of the same source.

## How a phone is simulated (`sim.py`)

- **The scene:** the board, drawn by the app's own code, as a print on an A4 sheet on a wooden
  table with a few things lying about.
- **The hand:** it goes through 36 poses, near and far, tilted, with the board in every part of
  the image, holding still about a second at each; the app takes its 30 views from these by
  itself. Then it holds still for 3 s and moves for 57 s: turning about all three axes and
  shifting to and fro, at the pace of a real run with a Pixel 9 Pro (0.5 to 0.8 rad/s RMS).
  The hand trembles and drifts all the time. The path is made of sines and smooth steps, not of
  the B-splines the calibration models it with.
- **The IMU:** its readings follow exactly from the path at the place the IMU has in the phone,
  with gravity, plus white noise, biases that drift, and jitter on the timestamps.
- **The camera:** every frame is ray-traced through the lens's distortion, each image row at its
  own time (rolling shutter), over the exposure time (motion blur; 10 ms for the views, 3 ms
  while moving, as the app sets it), then blurred as a lens does, with sensor noise. The frames'
  timestamps are on the camera's clock, which is off the IMU's by the time offset.

Corners the app finds in these frames lie about 0.05 px from where the simulation puts them,
which checks the renderer and the detector against each other.

## How it is scored (`evaluate.py`)

- **The lens** by how far the lens found and the true one put the same ray in the image: over
  the part of the image the board was shown in, and over the whole image. This is stricter than
  the app's own test error, where the board is placed anew in each view.
- **The IMU's place** as seen from the camera, per axis, with the fit's own uncertainty.
- **The rotation** as the angle between the one found and the true one.
- **The time offset** in the app's terms: the app times each corner by its image row, with the
  readout time the phone reports. The offset it should find is therefore the clocks' offset plus
  half of what the reported readout time is off by.

## The phones (`phones.py`)

| | Phone A | Phone B | Phone C |
|---|---|---|---|
| Image | 1024 × 768 | 960 × 720 | 1280 × 720 |
| Lens | 69° wide, mild distortion | ultra-wide, 122° diagonal, fisheye-like | 62° wide, strong barrel distortion |
| IMU as seen from the camera (right, down, forward), cm | −2.0, 1.2, −0.2 | 5.8, 3.4, −0.4 | 1.1, −2.7, −0.35 |
| Lens turned off its nominal mounting | 0.9° | 1.1° | 1.3° |
| Time offset, camera to IMU | 4.2 ms | −6.5 ms | 11.8 ms |
| Rolling-shutter readout | 25.8 ms | 31.5 ms | 16.6 ms |
| IMU | 401 Hz | 208 Hz, noisier, accelerometer scale 0.2 % off | 500 Hz, quieter |

Add a phone by adding an entry to `PHONES`.

### Phone D: closer to a real phone

Phones A to C are tidy: a flat board, one clock for the whole IMU, every frame arrives, and a hand
that moves smoothly. Phone D is modelled on a real one, a Pixel 9 Pro's ultra-wide camera, from a
calibration run of 17 November 2026 (what the app saved of the run) and two recordings of that
phone lying still. The run itself is not in git: to compare a run of your own, copy its folder
from the phone (`Documents/VAMR Calibrations/runs/<time>/`, kept by debug builds) to `real/`.

- the lens, image size, frame rate, exposure and reported readout time are that phone's;
- the IMU's noise is as measured with the phone lying still, per axis, with how much one sample
  resembles the last;
- the hand shakes the phone while moving it as much as the real run's IMU shows, band by band
  from 2 to 50 Hz (the smooth phones have a tenth of it);
- the accelerometer is read at other instants than the gyroscope and paired by the app's own
  `ImuInterpolator`, its readings lag by 2 ms, its axes sit 0.3° off the gyroscope's, and both
  sensors' scales are 0.1 to 0.3 % off;
- the print isn't flat (its corners curl 2.5 mm up, which makes the still views fit about as
  well as on the real phone), 12 % of the frames are dropped while moving, and there is more
  sensor noise and the phone's shadow.

`compare_real.py` measures the real run and the simulated one the same way, from the files the
app's calibration saves of a run, and the page shows the two side by side. `variant.sh` runs a
phone's frames again with other IMU data, without rendering: with more IMU noise (`--imu-noise`),
or with the IMU somewhere else (`--imu-in-camera`), which is the control that shows the answer
follows the IMU's data.

### Phone E: the worst case

Everything Phone D has, and more of it: three times the real phone's IMU noise at half its rate,
timestamps that jitter by 0.12 ms, a quarter of the frames dropped, 2.5 times the sensor noise,
a print curled 3 mm, the clocks 14 ms apart. And the IMU is mounted 10° askew, where the
calibration starts from the plain axis swap the phone reports.

## What it doesn't cover

A simulation shows that the method and its code are right; it doesn't show everything a real
phone does. Still not simulated, also for Phone D: a lens that refocuses or stabilises optically
while calibrating, temperature drift, flickering light, and a print bent in some other way than an
even bowl. Phone D's true IMU position, mounting and time offset are made up (on the real phone
nobody knows them); only what can be measured from outside is the real phone's. The real-phone
checks in [docs/calibration.md](../docs/calibration.md) cover the rest.
