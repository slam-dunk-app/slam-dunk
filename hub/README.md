# Hub

A web app to collect recordings from the phone, process them with a SLAM
backend and look at the results.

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
3. **Process a recording.** The hub plays it through OpenVINS, as
   `scripts/run_demo.sh --record` does, then makes the file the viewer opens.
   That's the recording's result; processing it again replaces it. Recordings
   are processed one at a time, in real time: a 1 minute recording takes a
   little over a minute.
4. **Play it.** *Play* on the card opens the result in the viewer. Processing
   again, the log and *Delete* are in the card's menu.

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
| 1 2 3 | layouts: map first, side by side (the default), camera first |
| F, T, R | follow the camera, top view, whole path |

For anything else, open the run's `output/bag/` in
[Lichtblick](https://github.com/lichtblick-suite/lichtblick) or Foxglove.

## How it works

```
phone ──recordings──► hub (Python, in the backend's image) ◄──upload── browser
                     ├─ ros2 launch slam_dunk_openvins demo.launch.py record:=… exit_at_end:=true
                     │     dataset player ─► OpenVINS wrapper ─► recorder
                     └─ viewer_file.py: recording + output ─► viewer/*.mcap
browser ◄─viewer.mcap── hub
```

- `slam_dunk_hub/` is the server, standard library only: `server.py` (HTTP and
  the JSON API), `library.py` (recordings and runs on disk, uploads, the
  processing queue), `phones.py` (pairing, fetching from phones),
  `viewer_file.py` (the viewer's file).
- `app/` is the web app: Vite, TypeScript and three.js, no UI framework.
  `src/library.ts` is the list of recordings and runs and the upload,
  `src/phone.ts` the phone card; the rest is the viewer. The viewer only reads the [backend interface](../docs/backend-interface.md)'s
  topics plus `/camera/image_raw/compressed`, from an MCAP file decoded in the
  browser with the official libraries (`@mcap/core`,
  `@foxglove/rosmsg2-serialization`). So it works with any backend that
  implements the interface.

The library:

```
hub.json              the hub's id and the paired phones with their keys (owner-only)
recordings/<id>/
  recording.json      status, where it came from, the check's summary
  data/               the recording (recording.yaml, bag/)
runs/<id>/
  run.json            status, statistics
  output/             the backend's output: bag/ (MCAP) and result.json
  viewer/             the viewer's file: the output plus the images as JPEG
  log.txt             the backend's log
```

Libraries from before recordings and runs were separate are converted when
the hub starts.

### Working on the web app

```sh
./scripts/hub.sh --no-browser   # a hub for the API, on port 8080
cd hub/app
npm install
npm run dev                     # the app with hot reload, using that hub
```

`npm run check` type-checks. The hub's tests run with the others in
`scripts/run_tests.sh`.
