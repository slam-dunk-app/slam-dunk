# The recording app for Android

Records camera, IMU, GPS, magnetometer and barometer into the project's
[dataset format](../docs/dataset-format.md), straight on the phone. It looks
and behaves as the [design](../design/README.md) describes, and records as
[docs/recorder.md](../docs/recorder.md) describes.

Android 10 (API 29) or later, with OpenGL ES 3. Tested on a Pixel 9a
(Android 17).

## Building

Needs JDK 21 and the Android SDK (platform 37, build-tools 36.0.0). Gradle
comes with the wrapper. The optional Nix shell provides them (see
"Development environment" in the [top-level README](../README.md)).

```sh
cd android
echo "sdk.dir=$ANDROID_HOME" > local.properties   # once, if ANDROID_HOME isn't set
./gradlew assembleDebug                            # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug                             # onto a connected phone
./gradlew test                                     # unit tests (see below)
./gradlew lint
```

The build reads [`../design`](../design) directly: nothing generated is
committed, except the launcher icon's PNGs in `app/src/main/res/mipmap-*`
(see [`design/app-icon`](../design/app-icon)).

| From `design/` | Becomes | Where |
|---|---|---|
| `tokens.json` | `Tokens.kt`: every token as a constant | `build-logic`, task `:core:generateTokens` |
| `icons/*.svg` | `Icons.kt`: path data, drawn at the stroke width each place asks for | task `:app:generateIcons` |
| `src/render/gl/*.glsl` | the glass shaders, used unchanged | task `:app:copyShaders` (assets) |
| `scenes/*.jpg`, `scenarios.json` | the scenario mode (debug builds) | task `:app:copyScenes` (assets) |

## Releases

Pushing a version tag builds a signed release and publishes it on GitHub as
`slam-dunk.apk` ([workflow](../.github/workflows/release-android.yml)):

```sh
git tag v1.2.3 && git push origin v1.2.3
```

The tag sets the version: `versionName` 1.2.3, `versionCode` 10203 (major ×
10000 + minor × 100 + patch), so each release installs as an update of the one before. Local builds
are `0.0.0-dev`, and recordings name the version that made them. To install a
release, download the APK on the phone and open it (allow installing from the
browser when asked).

Releases are signed with the project's release key; local builds with your
own debug key. Android only updates an app with one signed by the same key, so
switching between a release and a local build means uninstalling first. The
recordings stay in `Documents/SLAM Dunk/`, but the reinstalled app no
longer lists them (see [Known limits](#known-limits)).

Releases up to v0.4.0 used other app ids (`ch.vamr.recorder`, then
`ch.vamr.slamdunk`), so Android installs SLAM Dunk next to them instead of
updating them. Uninstall the old app once you no longer need its recordings.

The workflow reads the key from two repository secrets:

| Secret | Value |
|---|---|
| `VAMR_KEYSTORE_BASE64` | the PKCS12 keystore, base64-encoded (`base64 -w0 release.p12`) |
| `VAMR_KEYSTORE_PASSWORD` | its password, also the password of its key `vamr-recorder` |

To build a signed release locally, set `SLAM_DUNK_KEYSTORE_FILE` and
`SLAM_DUNK_KEYSTORE_PASSWORD` and run `./gradlew assembleRelease
-Pslamdunk.versionName=1.2.3`. Without them the release build is unsigned. If the
key is lost, a new one works, but every phone has to uninstall once.

## Modules

| Module | What | Mirrors in `design/` |
|---|---|---|
| [`core`](core) | The state machine, content (all text), layout, springs, stage, scenarios. Pure Kotlin, no Android. | `src/core`, `src/scenarios` |
| [`calibration`](calibration) | Calibrates the camera from views of a printed board, with OpenCV: draws and finds the board, picks the views, fits the lens models, reads and writes calibration files; and, from frames and IMU samples taken while the phone moves, how the camera sits to the IMU ([docs/calibration.md](../docs/calibration.md)). An Android library. | — |
| [`dataset`](dataset) | Writes datasets without ROS: MCAP (zstd chunks, summary), CDR messages, images lossless or as JPEG (the encoder comes from the app), rosbag2's `metadata.yaml`, `recording.yaml`; sorts samples into time order; repairs unfinished files; zips for sharing. Pure Kotlin. | — |
| [`app`](app) | Camera, IMU, GPS, magnetometer and barometer ([`capture`](app/src/main/kotlin/io/github/slam_dunk_app/slamdunk/capture)), the recorder and storage ([`recording`](app/src/main/kotlin/io/github/slam_dunk_app/slamdunk/recording)), pairing with laptops and serving them recordings ([`transfer`](app/src/main/kotlin/io/github/slam_dunk_app/slamdunk/transfer)), the glass renderer and the Compose UI ([`ui`](app/src/main/kotlin/io/github/slam_dunk_app/slamdunk/ui)), and the [`Controller`](app/src/main/kotlin/io/github/slam_dunk_app/slamdunk/Controller.kt) that connects them. | `src/render` |
| [`build-logic`](build-logic) | The Gradle plugin that reads `design/`. | `src/tokens/dtcg.ts` |

The glass is drawn with OpenGL ES 3 by the design's own WebGL 2 shaders; the
only Android-specific pass copies the camera's external texture into a
regular texture first. What moves with the drops (their icons, the status
dot, the record disc and timer) is drawn by the same renderer in the same
frame: drawn by views on top, it reached the screen a frame or two after the
glass and trailed its drop. Compose draws the rest (pages, cards, the camera
message) and holds the drops' touch targets and accessibility labels.

## Tests

`./gradlew test` runs:

- **core:** the design's behaviour scenarios ported from
  `design/src/core/*.test.ts`, and the **token conformance check**: the
  generated tokens, turned back into canonical form, must equal what the
  design's own resolver writes (`npm run tokens` in `design/`; the test runs
  it if Node is installed).
- **dataset:** writes synthetic recordings and checks them with the Python
  reference tools (`uv run check-dataset` and the official MCAP reader), cuts
  unfinished files at random points and checks that they're repaired, and
  unpacks the shared zip. These tests need [uv](https://docs.astral.sh/uv/)
  and skip themselves without it.

`./gradlew :calibration:connectedDebugAndroidTest` runs the calibration's tests
that need OpenCV, on a connected phone or a running emulator: cameras with
known values must be found again, and the board the app prints must be found
where a picture shows it.

## Emulator

The app carries OpenCV's native library for phones' processors only (it is
large). For an emulator on a PC, build with `-Pemulator`:

```sh
./gradlew installDebug -Pemulator
```

## Comparing with the design

Debug builds play the design's scenarios over the design's photo instead of
recording:

```sh
adb shell am start -n io.github.slam_dunk_app.slamdunk/.MainActivity --es scenario status
adb exec-out screencap -p > status.png
```

Compare with `design/out/stills/status.png` (`npm run stills` in `design/`).
Any name from `design/scenarios.json` works, stills and videos. The phone's
screen size differs from the scenarios' device, so compare side by side, not
pixel by pixel.

To test fallbacks other phones need (main camera, no manual exposure,
unknown camera clock) see [docs/recorder.md](../docs/recorder.md#testing-on-other-phones).

## Getting recordings off the phone

Recordings are in `Documents/SLAM Dunk/` on the phone: over USB, or from
the recordings page with Share (a zip). With adb:

```sh
adb pull "/sdcard/Documents/SLAM Dunk/2026-11-13_14-32-05" .
uv run check-dataset 2026-11-13_14-32-05
```

## Known limits

- A lens hidden behind a logical camera is offered only where the phone lets
  apps use it on its own.
- Recordings from before a reinstall are still on the phone, but Android
  doesn't let the reinstalled app list them (they belong to the old install).
  The file manager still sees them.
- Portrait only. Android 16 ignores this on large screens (tablets, unfolded
  foldables), where the preview isn't rotated to match.
- Sharing streams the zip while the receiving app reads it. Before the first
  bytes flow, the app reads each file once for its checksum, which takes a few
  seconds for long recordings. Apps that need to seek in a shared file can't
  read it.
