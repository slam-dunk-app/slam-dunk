# Running the Backend Pipeline

## Prerequisites

- Docker (OrbStack / Docker Desktop on macOS or Windows, Docker Engine + Compose on Linux) with ~10 GB free disk space
- `uv` and `curl` (only if converting the sample demo dataset)

## 1. Check out the branch

```sh
git fetch origin
git checkout backend-pipeline
```

## 2. Get a dataset

**Option A — Phone recording:** place your recording folder (`recording.yaml` + `bag/`) in `./datasets/<name>/`.

**Option B — Public UZH demo dataset:**

```sh
mkdir -p datasets/raw
curl -L https://download.ifi.uzh.ch/rpg/web/datasets/davis/shapes_translation.zip \
  -o datasets/raw/shapes_translation.zip

PYTHONPATH=vamr_dataset/src uv run --with av python \
  scripts/import_davis.py \
  datasets/raw/shapes_translation.zip \
  datasets/shapes_translation \
  --overwrite

rm -rf datasets/raw
```

## 3. Run the stack

```sh
./scripts/run_demo.sh ./datasets/shapes_translation
```

Optional playback speed multiplier (e.g. `2.0`):

```sh
./scripts/run_demo.sh ./datasets/shapes_translation 2.0
```

## 4. View in the browser

1. Open [https://app.lichtblick.dev](https://app.lichtblick.dev/).
2. **Open connection** → **Foxglove WebSocket** → `ws://localhost:8765`.
3. Add panels:
   - **3D**: fixed frame `world`, enable `/slam/pose`, `/slam/path`, `/slam/landmarks`
   - **Image**: `/camera/image_raw` or `/ov_msckf/trackhist`

## Unit tests (optional)

```sh
PYTHONPATH=ros2_ws/src/vamr_player:ros2_ws/src/vamr_openvins \
  uv run pytest ros2_ws/src/vamr_player/test ros2_ws/src/vamr_openvins/test
```
