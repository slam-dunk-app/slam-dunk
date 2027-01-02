# Hub

A web app to collect recordings from the phone, process them with SLAM
backends and look at the results, one backend at a time or side by side.

```sh
./scripts/hub.sh
```

pulls the pre-built backend Docker image on first run (pass `--build` to build
locally after edits, or `--pull` to refresh), starts the hub and opens
<http://localhost:8080>. Ctrl-C stops it.

The page is the library: the recordings, newest first, by day. The chip at
the top right shows the phone's connection; click it for the details.

1. **Pair your phone** (once). Click *Pair a phone*, turn on the phone's
   hotspot and connect the laptop to it, then point the recording app's
   camera at the code and tap *Pair*. The steps tick off as they happen.
2. **Recordings come over by themselves.** Whenever the laptop is on the
   paired phone's hotspot and the app is open, the hub fetches new
   recordings and checks them. Older recordings, from before pairing, are
   in the phone's panel with a *Fetch* button. How it works:
   [docs/phone-transfer.md](../docs/phone-transfer.md).

   You can also import a recording: drop its folder (`recording.yaml` and
   `bag/`) or the `.zip` the app shares anywhere on the page, or use
   *Import*.
3. **Open it.** A card opens its recording in the viewer, before any backend
   has processed it too: the camera images, and in the 3D view's place the
   backends, to process it with.
4. **Process it.** The button at the top right (*Backends*, or the name of
   the result in focus) opens a row for each backend the hub can run
   (OpenVINS, ORB-SLAM3, ORB-SLAM3 mono). *Process* plays the recording
   through it, as `scripts/run_demo.sh --backend <name> --record` does; the
   row shows how far it is, and the result appears when it's done. That's the
   recording's result from that backend; processing it again with the same
   backend replaces it. Runs are processed one at a time, in real time: a
   1 minute recording takes a little over a minute per backend. A row's ⋯
   menu has *Process again*, the log and *Delete the result*.
5. **Compare.** In the same rows, the radio puts a result in focus and the eye
   shows or hides it. See [Comparing backends](#comparing-backends).

**Calibrating the camera.** *Calibration board* at the top right fills the
screen with the board the recording app calibrates the camera with, and keeps
the screen on. With the phone connected and the list of recordings open, the
board opens by itself when you open the calibration page in the app, and closes
when you're done. The hub also sends the phone the size of the board's squares,
and shows it; where it can't tell, it asks you to measure them. The calibration
itself runs on the phone: [docs/calibration.md](../docs/calibration.md).

## Settings

| Variable | Default | |
|---|---|---|
| `SLAM_DUNK_HUB_PORT` | `8080` | port on `localhost` |
| `SLAM_DUNK_HUB_LIBRARY` | `./library` | where recordings and runs are kept |
| `SLAM_DUNK_HUB_NAME` | the computer's name | the name phones show for this laptop |
| `SLAM_DUNK_HUB_RATE` | `1.0` | playback speed for the backend; lower it if the computer can't keep up (the run then fails with a message saying so) |
| `SLAM_DUNK_IMAGE` | `ghcr.io/slam-dunk-app/slam-dunk:latest` | backend Docker image to pull or build |

## The viewer

Made for visual odometry and SLAM rather than general robotics data, so it
shows only what matters for that, with no setup:

- **3D view.** World frame z up (against gravity), 1 m grid on z = 0 and the
  origin's axes in red/green/blue (x/y/z), as in RViz. The trajectory so far
  and, faintly, the rest of it. The camera as a frustum showing its current
  image. Landmarks: those tracked in the current image in cyan, older ones
  grey, fading out. Optional rays from the camera to the landmarks it tracks.
- **Camera view.** The image as recorded, with the backend's features (hollow
  while young) and their tracks over the last frames. Hovering a feature
  highlights its landmark and ray in 3D.
- **Legend and status.** Each shown result's colour and name, with its status:
  Initializing / Tracking / Few features / Lost, and a hint what to do for the
  one in focus (highlighted). The interface has no status topic yet, so it is
  inferred: no pose yet is initializing, no pose for 0.3 s is lost, fewer than
  15 features is few.
- **Numbers.** Distance travelled, speed, features in the image, map points.
- **Timeline.** The status over the recording, a row per shown result marked
  with its colour (hover for its name), and the number of features of the one
  in focus; click or drag to seek.

### Comparing backends

One result is in focus: the camera view shows its features, the 3D view its
landmarks and its world, and the status and numbers are its. Every other shown
result is drawn in its backend's colour, with a small frustum for its camera,
aligned to the focused one. Each backend chooses its own world frame, so the
viewer aligns them on the poses they have at the same times:

- Two results that used the IMU share "up" and metres. Only their heading and
  origin differ, so the alignment is a turn about z and a shift.
- If either didn't (ORB-SLAM3 mono, or ORB-SLAM3 on a recording without IMU
  data), orientation and scale are arbitrary too, so the alignment also
  rotates freely and scales (a similarity transform).

The rotation is Horn's closed form and the scale Umeyama's, as in
`scripts/compare_runs.py`. For numbers (absolute and relative pose error,
accuracy against ground truth), use `scripts/compare_backends.sh`.

| Key | |
|---|---|
| Space | play / pause |
| ← → | one frame back / forward (Shift: one second) |
| 1 2 3 | layouts: map first, side by side (the default), camera first |
| B | the backends |
| F, T, R | follow the camera, top view, whole path |

For anything else, open the run's `output/bag/` in
[Lichtblick](https://github.com/lichtblick-suite/lichtblick) or Foxglove.

## How it works

```
phone ──recordings──► hub (Python, in the backend's image) ◄──upload── browser
                     ├─ ros2 launch slam_dunk_bringup run.launch.py backend:=… record:=… exit_at_end:=true
                     │     dataset player ─► backend wrapper ─► recorder ─► output/bag/
                     └─ viewer_file.py: the recording's images ─► viewer/*.mcap
browser ◄─the recording's viewer.mcap, once─┬─ hub
        ◄─each run's output bag, as it is───┘
```

- `slam_dunk_hub/` is the server, standard library only: `server.py` (HTTP and
  the JSON API), `library.py` (recordings and runs on disk, uploads, the
  processing queue), `backends.py` (the backends and how to start each),
  `phones.py` (pairing, fetching from phones), `viewer_file.py` (the
  recording's file for the viewer, a run's statistics).
- `app/` is the web app: Vite, TypeScript and three.js, no UI framework.
  `src/library.ts` is the list of recordings and the upload, `src/phone.ts`
  the phone card, `src/board.ts` the calibration board, `src/viewer.ts` the
  viewer with its backends, and `src/data/align.ts` the alignment. The viewer reads a recording's images
  from its file, and each run's [backend interface](../docs/backend-interface.md)
  topics from the run's output bag as the backend's recorder wrote it, both
  MCAP files decoded in the browser with the official libraries
  (`@mcap/core`, `@foxglove/rosmsg2-serialization`). So the images are
  downloaded once however many backends ran, and the viewer works with any
  backend that implements the interface.

### Adding a backend

All backends are registered in one place: `KNOWN` in
`ros2_ws/src/slam_dunk_bringup/slam_dunk_bringup/backends.py` (which
`slam_dunk_hub/backends.py` re-exports). Adding a `Backend` entry there and
installing its ROS 2 wrapper package in the Docker image exposes it in the hub,
`scripts/run_demo.sh`, and `scripts/compare_backends.sh` automatically; the web
app knows the backends only from `GET /api/backends`, and the hub only offers
backends whose executable is installed. For the full checklist, see
[docs/backend-interface.md](../docs/backend-interface.md#adding-a-backend).

The library:

```
hub.json              the hub's id and the paired phones with their keys (owner-only)
recordings/<id>/
  recording.json      status, where it came from, the check's summary
  data/               the recording (recording.yaml, bag/)
  viewer/             its images as JPEG for the viewer, made when first opened
runs/<id>/
  run.json            the backend, status, statistics
  output/             the backend's output: bag/ (MCAP) and result.json
  log.txt             the backend's log
```

Libraries from before recordings and runs were separate are converted when
the hub starts. Runs from before there was a choice of backend are OpenVINS's;
their old viewer files, which held the images too, are deleted.

### Working on the web app

```sh
./scripts/hub.sh --no-browser   # a hub for the API, on port 8080
cd hub/app
npm install
npm run dev                     # the app with hot reload, using that hub
```

`npm run check` type-checks. The hub's tests run with the others in
`scripts/run_tests.sh`.
