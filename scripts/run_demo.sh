#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
source "${REPO_ROOT}/scripts/_backend_image.sh"

usage() {
  cat <<USAGE
Usage: $0 <path-to-slam-dunk-dataset> [playback-rate] [--backend <name>] [--record [<output-dir>]] [--run-name <name>] [--no-bridge] [--build | --pull]

Replays the dataset through a SLAM backend and serves the result to Lichtblick
or Foxglove on ws://localhost:8765. Pulls the pre-built backend image on first
run unless --build is passed.

  playback-rate   speed multiplier, default 1.0 (use e.g. 0.5 if the computer
                  can't keep up in real time)
  --backend       backend to run: openvins (default), orbslam3 (auto IMU-mono
                  or mono), or orbslam3-mono (forced monocular)
  --record        save the run in a new directory in <output-dir> (default:
                  ./runs): the output topics (/slam/pose, /slam/landmarks, ...)
                  as an MCAP bag in bag/, and result.json saying whether the
                  backend processed the whole recording. Stops once it has.
  --run-name      override the recorded run directory name inside <output-dir>
  --no-bridge     do not start foxglove_bridge
  --build         build the backend image locally instead of pulling
  --pull          pull the latest pre-built backend image before running

Environment:
  ROS_DOMAIN_ID   set to run several stacks on one host without crosstalk
  SLAM_DUNK_IMAGE      Docker image to use (default ${SLAM_DUNK_IMAGE})

Example:
  $0 ./datasets/2026-11-13_14-32-05 --backend orbslam3 --record
USAGE
}

DATASET_ARG=""
PLAYBACK_RATE="1.0"
BACKEND="openvins"
RECORD=false
RUN_NAME_OVERRIDE=""
OUTPUT_DIR="${REPO_ROOT}/runs"
BRIDGE=true
IMAGE_MODE="auto"
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --backend)
      if [ "$#" -lt 2 ]; then echo "Error: --backend requires a value."; exit 1; fi
      BACKEND="$2"; shift ;;
    --run-name)
      if [ "$#" -lt 2 ]; then echo "Error: --run-name requires a value."; exit 1; fi
      RUN_NAME_OVERRIDE="$2"; shift ;;
    --no-bridge) BRIDGE=false ;;
    --record)
      RECORD=true
      if [ "$#" -gt 1 ] && [ "${2#-}" = "$2" ]; then OUTPUT_DIR="$2"; shift; fi ;;
    --build) IMAGE_MODE="build" ;;
    --pull) IMAGE_MODE="pull" ;;
    *)
      if [ -z "${DATASET_ARG}" ]; then DATASET_ARG="$1"; else PLAYBACK_RATE="$1"; fi ;;
  esac
  shift
done

case "${BACKEND}" in
  openvins)
    export SLAM_DUNK_BACKEND_PKG="slam_dunk_openvins"
    export SLAM_DUNK_BACKEND_LAUNCH="demo.launch.py"
    ;;
  orbslam3)
    export SLAM_DUNK_BACKEND_PKG="slam_dunk_orbslam3"
    export SLAM_DUNK_BACKEND_LAUNCH="demo.launch.py"
    ;;
  orbslam3-mono)
    export SLAM_DUNK_BACKEND_PKG="slam_dunk_orbslam3"
    export SLAM_DUNK_BACKEND_LAUNCH="demo_mono.launch.py"
    ;;
  *)
    echo "Error: unknown backend '${BACKEND}' (expected: openvins, orbslam3, orbslam3-mono)."
    exit 1
    ;;
esac
export SLAM_DUNK_BRIDGE="${BRIDGE}"

if [ -z "${DATASET_ARG}" ]; then
  usage
  exit 1
fi

DATASET_HOST_PATH="$(cd "${DATASET_ARG}" && pwd)"

if [ ! -f "${DATASET_HOST_PATH}/recording.yaml" ]; then
  echo "Error: '${DATASET_HOST_PATH}/recording.yaml' not found."
  exit 1
fi

if [ ! -d "${DATASET_HOST_PATH}/bag" ]; then
  echo "Error: '${DATASET_HOST_PATH}/bag' directory not found."
  exit 1
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "Error: 'docker' CLI not found."
  echo "On macOS, install OrbStack (recommended: 'brew install --cask orbstack') or Docker Desktop."
  exit 1
fi

if ! docker info >/dev/null 2>&1; then
  echo "Error: Docker daemon is not running. Start OrbStack or Docker Desktop and retry."
  exit 1
fi

DATASET_PARENT="$(dirname "${DATASET_HOST_PATH}")"
DATASET_NAME="$(basename "${DATASET_HOST_PATH}")"

export SLAM_DUNK_DATASET_DIR="${DATASET_PARENT}"
export DATASET_PATH="/datasets/${DATASET_NAME}"
export PLAYBACK_RATE
# Run the container as the calling user, so that recorded runs belong to them.
# Rootless Docker already maps the container's root to the calling user.
if docker info --format '{{.SecurityOptions}}' 2>/dev/null | grep -q rootless; then
  export SLAM_DUNK_UID=0 SLAM_DUNK_GID=0
else
  export SLAM_DUNK_UID="$(id -u)" SLAM_DUNK_GID="$(id -g)"
fi
export RECORD_PATH=""
export EXIT_AT_END=false
if [ "${RECORD}" = true ]; then
  mkdir -p "${OUTPUT_DIR}"
  if [ -n "${RUN_NAME_OVERRIDE}" ]; then
    RUN_NAME="${RUN_NAME_OVERRIDE}"
  else
    RUN_NAME="${DATASET_NAME}_${BACKEND}_$(date +%Y-%m-%d_%H-%M-%S)"
  fi
  export SLAM_DUNK_OUTPUT_DIR="$(cd "${OUTPUT_DIR}" && pwd)"
  export RECORD_PATH="/output/${RUN_NAME}"
  export EXIT_AT_END=true
fi

echo "============================================================"
echo " SLAM Dunk Backend Demo (${BACKEND})"
echo " Dataset : ${DATASET_HOST_PATH}"
echo " Rate    : ${PLAYBACK_RATE}x"
if [ "${RECORD}" = true ]; then
  echo " Output  : ${SLAM_DUNK_OUTPUT_DIR}/${RUN_NAME}"
fi
if [ "${BRIDGE}" = true ]; then
  echo " Viewer  : Open https://app.lichtblick.dev (or Foxglove)"
  echo "           Connect -> Foxglove WebSocket -> ws://localhost:8765"
fi
echo "============================================================"

ensure_backend_image "${IMAGE_MODE}"
docker compose -f "${REPO_ROOT}/docker/docker-compose.yml" up --no-build --abort-on-container-exit --exit-code-from slam_dunk_backend

if [ "${RECORD}" = true ]; then
  # The backend writes result.json when it has processed the whole recording
  # (ros2 launch's exit code doesn't say whether it did).
  RESULT="${SLAM_DUNK_OUTPUT_DIR}/${RUN_NAME}/result.json"
  if [ ! -f "${RESULT}" ]; then
    echo "The run didn't finish (no ${RESULT}); see the log above."
    exit 1
  fi
  python3 -c 'import json, sys; r = json.load(open(sys.argv[1])); print(r["message"]); sys.exit(0 if r["ok"] else 1)' "${RESULT}"
fi
