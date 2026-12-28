# Calibration benchmark: the details

The short version, with how to run it and the results, is in [README.md](README.md). This file
has the rest: how the simulator works, the three phones, the IMU's noise and where its values
come from, how the phones are moved, what the calibration is given, how it is scored, and what
a simulation doesn't show.

## What is simulated

The simulator is written for this benchmark (`sim.py`, with NumPy); there is no physics engine
in it, and none is needed for a phone moved over a flat board.

1. **The phone follows a prescribed smooth path**: where the camera is, and how it is turned, is
   a formula of time (see [The movements](#the-movements)).
2. **Each camera frame is ray-traced.** For every pixel a ray goes out through the lens model (a
   pinhole with OpenCV's distortion, ordinary or fisheye) and takes the brightness of what it
   meets: the app's ChArUco board, flat on a table. With a rolling shutter each image row is
   taken from where the camera is at that row's own instant.
3. **The IMU is simulated from the same path**, 400 samples a second. Since the path is a
   formula, how fast the phone turns and how it accelerates at any instant follow from it
   exactly. The gyroscope's sample is that turning rate. The accelerometer's sample is the
   acceleration at the spot where the IMU sits in the phone, a few centimetres from the camera,
   together with gravity, as a real accelerometer measures it. Each sample is stamped on the
   IMU's own clock, which runs a few milliseconds apart from the camera's. On Phone 1 the
   samples are exact; on Phones 2 and 3 they have noise and a slowly drifting bias
   (see [The IMU's noise](#the-imus-noise)).
4. **The app's own calibration code runs on the frames and the IMU's samples alone**
   (`SimulatedPhoneTest` drives the app's `CalibrationSession`), and `evaluate.py` compares what
   it finds with what was simulated.

Corners the app finds in the frames lie a few hundredths of a pixel from where the simulation
puts them, which checks the renderer and the detector against each other.

## The three phones

| | Phone 1 | Phone 2 | Phone 3 |
|---|---|---|---|
| What it is | the ideal reference | an ordinary camera | an ultra-wide camera, the IMU at another place |
| Lens | ordinary (OpenCV's radial and tangential model), 70° wide | the same | ultra-wide (OpenCV's fisheye model), 98° wide |
| Picture | 1024 × 768 | the same | 960 × 720 |
| Focal length, optical centre (px) | 742.0, (518.4, 377.2) | the same | 560.5, (474.3, 366.0) |
| Rolling shutter | no: the whole picture at one instant | 25.8 ms from the first row to the last | 25.8 ms |
| IMU noise | no | yes | yes, the same |
| IMU as seen from the camera (right, down, forward) | −2.0, 1.2, −0.2 cm: 2.3 cm away | the same | 5.8, 3.4, −0.4 cm: 6.7 cm away |
| Lens turned off its nominal mounting by | 0.9° | the same | 1.1°, another way |
| Camera's clock against the IMU's | +4.2 ms | the same | −6.5 ms |

- **Phone 1** shows what the method does with nothing in its way but the pixels themselves.
- **Phone 2** is Phone 1 with what a phone has: a rolling shutter and IMU noise. Any change
  from Phone 1 comes from these two.
- **Phone 3** shows that the method isn't fitted to one phone: another lens, of the other model
  the app can choose (it has to choose the fisheye one by itself), the IMU three times as far
  away and on the other side, the clocks off the other way.

The same on all three: 30 frames a second, the IMU at 400 samples a second, a flat board with
35 mm squares, no dropped frames, a readout time the phone reports as it is. No phone has sensor
noise or motion blur in its pictures (every pixel is taken at the middle of its exposure). Every
picture still goes through what makes it a picture: a lens that blurs by two thirds of a pixel,
less light towards the corners, 8 bits a pixel. So Phone 1's errors are not zero: they are what
finding corners in pixels costs.

Both lenses are ones the app's models hold exactly: the ordinary one has radial terms up to the
fourth order and tangential ones (it moves the picture's corners by 60 to 80 px), the fisheye
one four radial terms.

## The IMU's noise

Phones 2 and 3 have the white noise of an IMU made for smartphones, the Bosch BMI260, as its
[product flyer](https://www.bosch-sensortec.com/media/boschsensortec/downloads/product_flyer/bst-bmi260-fl000.pdf)
gives it:

| | Published noise density | A sample's noise at 400 Hz (1σ per axis) |
|---|---|---|
| Gyroscope | 0.008 °/s/√Hz | 0.0028 rad/s |
| Accelerometer | 160 µg/√Hz | 0.031 m/s² |

A sample's noise is the density times the square root of the sample rate (the rule Kalibr's
IMU noise model uses): 0.008 × π/180 × √400 and 160 × 10⁻⁶ × 9.807 × √400. The values are
written with this conversion in `phones.py`, and `check_phones.py` checks them.

- The flyer is marked preliminary. Bosch's BMI270 is given with nearly the same values
  (0.007 °/s/√Hz, 160 µg/√Hz); some IMUs are quieter (TDK's ICM-42688-P: 0.0028 °/s/√Hz,
  70 µg/√Hz).
- **The biases are assumed, not from the flyer**: constant offsets of up to 0.006 rad/s and
  0.09 m/s², which drift as a random walk (2 × 10⁻⁵ rad/s and 3 × 10⁻⁴ m/s² per √s). The
  calibration estimates the biases, so their size matters little.
- The timestamps are exact, and gyroscope and accelerometer have no scale error.

**Five draws.** One run with noise says how large the error was that once, not how much it
varies. So Phones 2 and 3 are calibrated five times, each time with the IMU's noise drawn anew
(`sim.py --draw 2` and so on, into `out-report/phone-2-draw-2/`). The pictures have no noise, so
all five draws use the phone's one set of pictures (a link to its folder, no copy), and nothing
is rendered again. The table gives the mean of the five and the worst of them.

## The movements

The movements are scripted. They follow the steps the app shows:

- **The views.** The phone goes through 36 poses over the board and holds still about a second
  at each; the app takes its 30 views from these by itself. The poses are near and far (the
  board's long side fills 42 to 90 % of the picture's width), with the board in every part of
  the picture and partly out of it, tilted up to 40° in any direction (so from the left, the
  right, above and below), and turned up to 25° about the camera's axis. A pose that shows the
  board where an earlier one did is passed over for another.
- **The moving.** The phone goes to the middle over the board, holds still for 3 s, and moves
  for 57 s: it tilts and swings (up to 31° off looking straight at the board on Phones 1 and 2,
  34° on Phone 3), twists (up to 28° and 31° about the camera's axis), and shifts along the
  board's two sides and to and fro. Briskly but smoothly: it turns at 0.5 to 0.7 rad/s RMS
  about each axis, 1.6 rad/s at most, and moves at up to 0.6 m/s. The board stays in view all
  the time.

**Phones 1 and 2 move identically**, to the last digit: `check_phones.py` compares the camera's
pose at every millisecond (142,931 instants) and the instants the frames are taken at.

**Phone 3 follows the same script from the same random seed, but its poses are its own.** The
script places the camera by what its lens sees: how far away the board fills a given part of
the picture, and whether a pose shows the board somewhere new. With the wider lens the same
script therefore holds the phone nearer the board (16 to 34 cm in the views against 20 to
42 cm; 18 to 34 cm while moving against 24 to 41 cm) and picks other poses. The same: 36 views
of which the app takes 30, how much of the picture the board fills, the tilts, 3 s still and
57 s of the same kinds of movement at the same pace. Going through the views takes 82.5 s on
Phone 3 and 79.4 s on Phones 1 and 2.

The path is a sum of sines and smooth steps, not the B-spline the calibration models it with.
It is not a recording of a hand: there is no tremor on it.

## What the calibration is given, and what not

The app's code gets a folder, `out-report/<run>/recording/`, with only what a phone gives the
app:

- the camera's frames as 8-bit gray images, each with its timestamp, exposure time and the
  readout time the phone reports;
- the IMU's samples with their timestamps;
- the image size, which way round the camera sits in the phone (one of 24 axis swaps, which the
  app derives from the camera's facing and sensor orientation), and the side of the board's
  squares, which the user measures with a ruler.

It is not given the lens's values, where the IMU sits, how the lens is turned off its nominal
mounting, the time offset between the clocks, the true readout time, or the phone's path. Those
are in `out-report/<run>/truth/`, which only `evaluate.py` and `videos.py` read.

That it gets no more is checked in two ways:

- `benchmark.sh` locks every `truth/` folder (`chmod 000`) while the app's calibration runs, so
  it could not read them if it tried;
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

## How it is scored (`evaluate.py`)

- **The focal length and the optical centre** against the true ones.
- **The lens** by how far the lens found and the true one put the same ray in the image: over
  the part of the image the board was shown in, and over the whole image. This is stricter than
  the app's own test error, where the board is placed anew in each view.
- **The IMU's place** as seen from the camera, per axis, with the fit's own uncertainty; the
  table has the distance between the place found and the true one.
- **The rotation** as the angle between the one found and the true one.
- **The time offset** against the offset between the two clocks that was simulated: +4.2 ms on
  Phones 1 and 2, −6.5 ms on Phone 3. The app times each corner by its image row with the
  readout time the phone reports, which the three phones report as it is.
- **Over the draws** of a phone with noise: the mean, and the worst (the one furthest from zero).

Every run looks at the same frames, so running the benchmark again gives the same numbers to
the last digit (tried on 28 December 2026 with all eleven runs, also from an empty folder in a
clean copy of the repository with OpenCV built anew).

`table.md` has two tables. The short one, for a report's main text, has one row a phone with the
four main errors. The full one has one row a run, with the optical centre, the lens error and
the lens model the app chose as well. `results.md` has every number of each phone's first draw.

## What it doesn't show

A simulation shows that the method and its code are right. It doesn't show how accurate the
calibration is on a particular real phone.

- Not simulated: a board that isn't flat, noise and blur in the pictures, a lens that refocuses
  or stabilises optically while calibrating, temperature drift, flickering light, a hand's
  tremor, dropped frames, and whether a real
  phone's timestamps and readout time mean what the app takes them to mean: the simulator and
  the app agree on that by construction. The real-phone checks in
  [docs/calibration.md](../docs/calibration.md) cover what there is of the rest.
- The five draws vary the IMU's noise alone. The movements and the pictures are the same in all
  five, so the lens found is the same too; another seed (`sim.py --seed`) would give other
  movements. Without IMU noise the IMU is found 0.17 mm off on Phone 2 and 0.05 mm on Phone 3,
  the lens and the rotation as with it ([results/2026-12-28.md](results/2026-12-28.md)): the
  noise moves the IMU's position by about 0.1 mm, and the rest of the error comes from the
  pictures.
- Phone 2's focal length error is the rolling shutter's: the lens fit takes each view as taken at
  one instant, while the board may still creep by up to 15 px/s. Phone 3's larger rotation error
  is its optical centre's: 0.28 px off looks like a turn of 0.029° at its shorter focal length.
