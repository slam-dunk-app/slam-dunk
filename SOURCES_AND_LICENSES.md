# Sources and licences

> **Drafted by an AI agent (Claude Code) on 2026-11-18, not yet checked by
> the team.** The licences named below were checked against the projects'
> licence files where noted, the rest are from memory. Verify them before
> relying on this file or before publishing the app.

This file lists what the project builds on: the published methods it
implements, the third-party code it ships, and what each licence asks of us.

## Methods implemented from papers (no code copied)

Methods are not covered by copyright; only code is. The code below was
written in this project from the papers (and, for settings such as defaults
and stopping rules, from reading the Kalibr fork's documentation and source).
No code was copied or translated line by line, so no third-party licence
applies to it. The papers are cited here and in the code.

| What | Where in the code | Source |
|---|---|---|
| Camera–IMU calibration as one continuous-time batch fit (B-spline trajectory, every board corner and IMU sample at once) | `android/calibration/.../SplineCalibration.kt`, `KalibrFit.kt`, `Spline.kt` | P. Furgale, J. Rehder, R. Siegwart, "Unified temporal and spatial calibration for multi-sensor systems", IROS 2013. The method of [Kalibr](https://github.com/ethz-asl/kalibr) (ETH Zurich, Autonomous Systems Lab). |
| Rolling-shutter camera–IMU calibration (each corner at its own row time, line delay estimated) | `KalibrFit.kt`, `SplineCalibration.kt` | J. Huai et al., "Continuous-time spatiotemporal calibration of a rolling shutter camera-IMU system", IEEE Sensors Journal 2022, [arXiv:2108.07200](https://arxiv.org/abs/2108.07200). The method of the [JzHuai0108/kalibr](https://github.com/JzHuai0108/kalibr) fork. |
| Weighting of corner errors by the image motion (rolling shutter) | `KalibrFit.kt` | L. Oth, P. Furgale, L. Kneip, R. Siegwart, "Rolling shutter camera calibration", CVPR 2013. |
| Derivatives of cumulative B-splines on rotations | `Spline.kt` | C. Sommer et al., "Efficient derivative computation for cumulative B-splines on Lie groups", CVPR 2020. |
| Camera–IMU rotation and time offset from per-frame board poses against the gyroscope ("pose fit") | `ImuAlignment.kt` | Written in this project (a hand-eye style rotation fit); no single source. |

Settings taken from the Kalibr fork (spline order 6, 100 knots per second,
bias splines at 50 knots per second, noise and stopping defaults) are facts,
not code. They are listed with file references in
`~/ETH/vamr_project/reports/Kalibr on the phone.md`, section 7 (outside
the repository).

## Methods used through OpenCV

The camera calibration calls OpenCV; these are the methods behind the calls.

| What | Source |
|---|---|
| Camera calibration from views of a planar target (`calibrateCamera`) | Z. Zhang, "A flexible new technique for camera calibration", IEEE TPAMI 2000. |
| Fisheye (equidistant) lens model (`fisheye::calibrate`) | J. Kannala, S. Brandt, "A generic camera model and calibration method for conventional, wide-angle, and fish-eye lenses", IEEE TPAMI 2006. |
| ArUco markers and the ChArUco board | S. Garrido-Jurado et al., "Automatic generation and detection of highly reliable fiducial markers under occlusion", Pattern Recognition 2014. |
| Pose of a planar target (`SOLVEPNP_IPPE`) | T. Collins, A. Bartoli, "Infinitesimal plane-based pose estimation", IJCV 2014. |

## Third-party code shipped in the Android app

These are linked into the APK, so their licences apply to the app as
distributed. Versions are those in `android/gradle/libs.versions.toml`.

| Library | Licence (to verify) | What it asks of us |
|---|---|---|
| OpenCV 4.14.0 (`org.opencv:opencv`) | Apache-2.0 (OpenCV 4.5 and later) | Ship the licence text and OpenCV's NOTICE content with the app. |
| AndroidX, Jetpack Compose, `androidx.print` | Apache-2.0 | As above. |
| Kotlin standard library, kotlinx.coroutines, kotlinx.serialization | Apache-2.0 | As above. |
| zstd-jni (`com.github.luben:zstd-jni`) | BSD-2-Clause (zstd itself BSD/GPLv2 dual) | Keep the copyright notice and licence text. |

Test-only libraries (JUnit, AndroidX Test, UI Automator) are not shipped.

**Open:** the app has no screen or file listing these licences yet. Apache-2.0
asks for one, so the OpenCV notice is already owed. A plugin such as
Google's `oss-licenses-plugin` or AboutLibraries can generate it.

## Code we must not copy

| Project | Licence | Why it matters |
|---|---|---|
| [Kalibr](https://github.com/ethz-asl/kalibr) and the [JzHuai0108 fork](https://github.com/JzHuai0108/kalibr) | BSD with an advertising clause (4-clause), checked against both LICENSE files | If code is ever copied: ship the licence text, keep the copyright notices, and any advertising of the feature must say "This product includes software developed by the Autonomous Systems Lab and Skybotix AG". Kalibr's solver also uses SuiteSparse, which is partly LGPL/GPL. |
| OpenVINS, open_vins_mobile | GPL-3.0 | Copying any of it would put the whole app under GPL-3.0. Using OpenVINS as a separate program on recordings is fine. |
| imu_tk mirrors without a licence file | none, so all rights reserved | Cannot be copied at all. |

## This repository

The repository has **no LICENSE file**, so nobody may legally reuse its code.
Apache-2.0 would fit everything above; this is for the team to decide.
