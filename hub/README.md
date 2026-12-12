# Hub

A web app to process recordings with a SLAM backend and look at the results.

```sh
./scripts/hub.sh
```

pulls the pre-built backend Docker image on first run (pass `--build` to build
locally after edits, or `--pull` to refresh), starts the hub and opens
<http://localhost:8080>. Ctrl-C stops it.

1. **Add a recording.** Drop the recording's folder (`recording.yaml` and
   `bag/`) or the `.zip` the recording app shares onto the page, or choose
   one. It is uploaded and checked at once; a file that isn't a recording is
   refused with the reason.
2. **It is processed.** The hub plays the recording through OpenVINS, as
   `scripts/run_demo.sh --record` does, then makes the file the viewer opens.
   Runs are processed one at a time, in real time: a 1 minute recording takes
   a little over a minute.
3. **It opens in the viewer** when it's ready, if you added it in that tab.
   All runs stay in the list, where you can open them again or delete them.

## Settings

| Variable | Default | |
|---|---|---|
| `VAMR_HUB_PORT` | `8080` | port on `localhost` |
| `VAMR_HUB_LIBRARY` | `./library` | where runs are kept |
| `VAMR_HUB_RATE` | `1.0` | playback speed for the backend; lower it if the computer can't keep up (the run then fails with a message saying so) |
| `VAMR_IMAGE` | `ghcr.io/vamr-team/slam_smartphone:latest` | backend Docker image to pull or build |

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
- **Status.** Initializing / Tracking / Few features / Lost, with a hint what
  to do. The interface has no status topic yet, so it is inferred: no pose yet
  is initializing, no pose for 0.3 s is lost, fewer than 15 features is few.
- **Numbers.** Distance travelled, speed, features in the image, map points.
- **Timeline.** The status over the run, the number of features, click or drag
  to seek.

| Key | |
|---|---|
| Space | play / pause |
| ← → | one frame back / forward (Shift: one second) |
| 1 2 3 | layouts: map first, side by side, camera first |
| F, T, R | follow the camera, top view, whole path |

For anything else, open the run's `output/bag/` in
[Lichtblick](https://github.com/lichtblick-suite/lichtblick) or Foxglove.

## How it works

```
browser ──upload──► hub (Python, in the backend's image)
                     ├─ ros2 launch vamr_openvins demo.launch.py record:=… exit_at_end:=true
                     │     dataset player ─► OpenVINS wrapper ─► recorder
                     └─ viewer_file.py: recording + output ─► viewer/*.mcap
browser ◄─viewer.mcap── hub
```

- `vamr_hub/` is the server, standard library only: `server.py` (HTTP and
  the JSON API), `library.py` (runs on disk, uploads, the processing queue),
  `viewer_file.py` (the viewer's file).
- `app/` is the web app: Vite, TypeScript and three.js, no UI framework.
  `src/library.ts` is the list of runs and the upload; the rest is the
  viewer. The viewer only reads the [backend interface](../docs/backend-interface.md)'s
  topics plus `/camera/image_raw/compressed`, from an MCAP file decoded in the
  browser with the official libraries (`@mcap/core`,
  `@foxglove/rosmsg2-serialization`). So it works with any backend that
  implements the interface.

Each run is a directory in the library:

```
<id>/
  run.json     status, recording summary, statistics
  recording/   the uploaded recording
  output/      the backend's output: bag/ (MCAP) and result.json
  viewer/      the viewer's file: the output plus the images as JPEG
  log.txt      the backend's log
```

### Working on the web app

```sh
./scripts/hub.sh --no-browser   # a hub for the API, on port 8080
cd hub/app
npm install
npm run dev                     # the app with hot reload, using that hub
```

`npm run check` type-checks. The hub's tests run with the others in
`scripts/run_tests.sh`.
